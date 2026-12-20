package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.*
import app.linkpoint.core.net.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Tests for monotonic-clock Circuit keepalive probing, wall-clock jump immunity,
 * watchdog ping-timeout escalation, rebind reset, and AgentPause/AgentResume background lifecycle.
 */
class MonotonicCircuitAndPauseTest {
    private val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }

    private fun login(port: Int, agent: UUID, seed: String = "") = LoginResult(
        agentId = agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 99,
        simIp = "127.0.0.1",
        simPort = port,
        seedCapability = seed,
        firstName = "Test",
        lastName = "Resident",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = null,
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun receiveMatching(peer: DatagramSocket, messageId: Int, timeoutMs: Long = 2_000): Packet {
        val deadline = System.currentTimeMillis() + timeoutMs
        val buf = ByteArray(2048)
        while (System.currentTimeMillis() < deadline) {
            peer.soTimeout = (deadline - System.currentTimeMillis()).coerceIn(50, 500).toInt()
            val dp = DatagramPacket(buf, buf.size)
            val received = try {
                peer.receive(dp)
                true
            } catch (_: java.net.SocketTimeoutException) {
                false
            }
            if (!received) continue
            val pkt = PacketCodec.decode(dp.data, dp.length)
            if (pkt.messageId == messageId) return pkt
        }
        throw AssertionError("Did not receive messageId=$messageId within ${timeoutMs}ms")
    }

    private fun assertNoPacket(peer: DatagramSocket, waitMs: Long = 180) {
        peer.soTimeout = waitMs.toInt()
        val dp = DatagramPacket(ByteArray(2048), 2048)
        try {
            peer.receive(dp)
            val pkt = PacketCodec.decode(dp.data, dp.length)
            fail("Expected no packet, but received messageId=${pkt.messageId}")
        } catch (_: java.net.SocketTimeoutException) {
            // Expected silence
        }
    }

    // ---- Wire encoding for AgentPause / AgentResume ------------------------------------------

    @Test
    fun agentPauseAndResumeWireEncodingAndReliability() {
        assertEquals((0xFFFF0000L or 78L).toInt(), Msg.AgentPause)
        assertEquals((0xFFFF0000L or 79L).toInt(), Msg.AgentResume)

        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()

        val pause = Messages.agentPause(agentId, sessionId, serialNum = 1)
        assertEquals(Msg.AgentPause, pause.id)
        assertTrue(pause.reliable)
        val pr = WireReader(pause.body)
        assertEquals(agentId, pr.uuid())
        assertEquals(sessionId, pr.uuid())
        assertEquals(1L, pr.u32())

        val resume = Messages.agentResume(agentId, sessionId, serialNum = 2)
        assertEquals(Msg.AgentResume, resume.id)
        assertTrue(resume.reliable)
        val rr = WireReader(resume.body)
        assertEquals(agentId, rr.uuid())
        assertEquals(sessionId, rr.uuid())
        assertEquals(2L, rr.u32())
    }

    // ---- Circuit active StartPingCheck probing at 10s, 15s, 20s & timeout at 25s -------------

    @Test
    fun circuitSendsStartPingCheckAt10s15s20sResetsOnPacketReceiptAndEmitsTimeoutAfter3Unanswered(): Unit = runBlocking {
        val peer = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val fakeMono = AtomicLong(1_000L)
        val sc = scope()
        val circuit = Circuit(
            scope = sc,
            remote = InetSocketAddress("127.0.0.1", peer.localPort),
            resendIntervalMs = 60_000, // keep resends out of the way of ping checks
            ackIntervalMs = 20,
            monotonicClock = fakeMono::get,
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        val timeoutEvents = circuit.timedOut.recordIn(sc)
        circuit.start()
        try {
            // Send one reliable packet so pending has an unacked sequence number (seq = 1).
            circuit.send(Messages.agentPause(UUID.randomUUID(), UUID.randomUUID(), 1))
            val firstReliable = receiveMatching(peer, Msg.AgentPause)
            val expectedOldestUnacked = firstReliable.sequence

            // Before 10s of silence: no StartPingCheck.
            fakeMono.set(1_000L + 9_999L)
            circuit.wakeMaintenance()
            assertNoPacket(peer, 120)

            // At 10s of silence: probe #1 with oldestUnacked.
            fakeMono.set(1_000L + 10_000L)
            circuit.wakeMaintenance()
            val ping1 = receiveMatching(peer, Msg.StartPingCheck)
            val r1 = WireReader(ping1.body)
            val pingId1 = r1.u8()
            assertEquals(expectedOldestUnacked.toLong(), r1.u32())
            assertEquals(0, timeoutEvents.value.size)

            // At 15s of silence: probe #2.
            fakeMono.set(1_000L + 15_000L)
            circuit.wakeMaintenance()
            val ping2 = receiveMatching(peer, Msg.StartPingCheck)
            val pingId2 = WireReader(ping2.body).u8()
            assertNotEquals(pingId1, pingId2)
            assertEquals(0, timeoutEvents.value.size)

            // Receive a valid reliable packet from peer -> resets silence timer and unanswered ping counter.
            val reply = PacketCodec.encode(1, PacketFlags.RELIABLE, Msg.CompletePingCheck, byteArrayOf(pingId2.toByte()))
            peer.send(DatagramPacket(reply, reply.size, InetAddress.getByName("127.0.0.1"), circuit.localPort))
            // Advance fakeMono past ackIntervalMs (20ms) so the deadline-driven ack flushes.
            delay(40)
            fakeMono.addAndGet(25L)
            circuit.wakeMaintenance()
            receiveMatching(peer, Msg.PacketAck)
            assertEquals(1_000L + 15_000L, circuit.lastReceivedAt)

            // 9.999s after reply: still no ping.
            fakeMono.set(1_000L + 15_000L + 9_999L)
            circuit.wakeMaintenance()
            assertNoPacket(peer, 120)

            // Now let 3 full probes go unanswered: +10s, +15s, +20s, then timeout at +25s.
            val base = 1_000L + 15_000L
            fakeMono.set(base + 10_000L)
            circuit.wakeMaintenance()
            receiveMatching(peer, Msg.StartPingCheck)
            assertEquals(0, timeoutEvents.value.size)

            fakeMono.set(base + 15_000L)
            circuit.wakeMaintenance()
            receiveMatching(peer, Msg.StartPingCheck)
            assertEquals(0, timeoutEvents.value.size)

            fakeMono.set(base + 20_000L)
            circuit.wakeMaintenance()
            receiveMatching(peer, Msg.StartPingCheck)
            assertEquals(0, timeoutEvents.value.size)

            // Still waiting for reply to 3rd probe at +24.999s.
            fakeMono.set(base + 24_999L)
            circuit.wakeMaintenance()
            delay(80)
            assertEquals(0, timeoutEvents.value.size)
            assertFalse(circuit.isTimedOut)

            // At +25s, 3rd probe has gone unanswered -> timeout event emitted once.
            fakeMono.set(base + 25_000L)
            circuit.wakeMaintenance()
            val _ = timeoutEvents.awaitState(what = "circuit timeout emitted") { it.size == 1 }
            assertTrue(circuit.isTimedOut)
            delay(100)
            assertEquals("Timeout should emit once until reset", 1, timeoutEvents.value.size)
        } finally {
            circuit.close()
            peer.close()
            sc.cancel()
        }
    }

    // ---- Wall-clock jump immunity (forward and backward by 1 hour) ---------------------------

    @Test
    fun wallClockJumpsDoNotTriggerCircuitResendsOrWatchdogDisconnect(): Unit = runBlocking {
        FakeSim("ClockSim").use { sim ->
            val fakeWall = AtomicLong(1_750_000_000_000L)
            val fakeMono = AtomicLong(10_000L)
            val sc = scope()
            val session = ViewerSession(
                http = noHttp,
                scope = sc,
                clock = fakeWall::get,
                monotonicClock = fakeMono::get,
                silenceTimeoutMs = 60_000L,
                watchdogIntervalMs = 50L,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            val notices = CopyOnWriteArrayList<ViewerNotice>()
            sc.launch(start = CoroutineStart.UNDISPATCHED) { session.notices.collect { notices += it } }

            try {
                session.connect(login(sim.socket.localPort, sim.agent))
                assertEquals(ConnectionState.CONNECTED, session.state.value)

                // Jump wall-clock forward by 1 hour.
                fakeWall.addAndGet(3_600_000L)
                delay(200)
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                assertTrue(notices.filterIsInstance<ViewerNotice.Disconnected>().isEmpty())

                // Jump wall-clock backward by 2 hours (-1 hour from start).
                fakeWall.addAndGet(-7_200_000L)
                delay(200)
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                assertTrue(notices.filterIsInstance<ViewerNotice.Disconnected>().isEmpty())
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun wallClockJumpDoesNotTriggerCircuitResends(): Unit = runBlocking {
        val peer = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val fakeMono = AtomicLong(5_000L)
        val sc = scope()
        val circuit = Circuit(
            scope = sc,
            remote = InetSocketAddress("127.0.0.1", peer.localPort),
            resendIntervalMs = 1_000,
            ackIntervalMs = 20,
            monotonicClock = fakeMono::get,
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        circuit.start()
        try {
            circuit.send(Messages.agentPause(UUID.randomUUID(), UUID.randomUUID(), 1))
            val first = receiveMatching(peer, Msg.AgentPause)
            assertEquals(0, first.flags and PacketFlags.RESENT)

            // Monotonic clock has NOT advanced -> even after real time passes, no resend fires.
            assertNoPacket(peer, 180)

            // Advance monotonic clock past resendIntervalMs -> resend fires with RESENT flag.
            fakeMono.addAndGet(1_000L)
            circuit.wakeMaintenance()
            val resent = receiveMatching(peer, Msg.AgentPause)
            assertNotEquals(0, resent.flags and PacketFlags.RESENT)
            assertEquals(first.sequence, resent.sequence)
        } finally {
            circuit.close()
            peer.close()
            sc.cancel()
        }
    }

    // ---- Circuit timeout triggers ViewerSession.watchdog disconnect/rebind -------------------

    @Test
    fun watchdogDisconnectsImmediatelyOnCircuitPingTimeoutBeforeSilenceTimeout(): Unit = runBlocking {
        val sim = FakeSim("TimeoutSim")
        val fakeMono = AtomicLong(1_000L)
        val sc = scope()
        lateinit var activeCircuit: Circuit
        val session = ViewerSession(
            http = noHttp,
            scope = sc,
            circuitFactory = { s, h, p ->
                Circuit(
                    scope = s,
                    remote = InetSocketAddress(InetAddress.getByName(h), p),
                    ackIntervalMs = 20,
                    monotonicClock = fakeMono::get,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                ).also { activeCircuit = it }
            },
            monotonicClock = fakeMono::get,
            silenceTimeoutMs = 60_000L, // 60s passive fallback
            watchdogIntervalMs = 5_000L,
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        val notices = session.notices.recordIn(sc)

        try {
            session.connect(login(sim.socket.localPort, sim.agent))
            assertEquals(ConnectionState.CONNECTED, session.state.value)
            // Wait for FakeSim's connect-time burst ("welcome" chat is the final packet sent on
            // CompleteAgentMovement), silence FakeSim, then inject a sentinel MoneyBalanceReply so
            // any datagram already sitting in the OS loopback receive buffer is strictly drained
            // before we advance fakeMono — otherwise draining it afterwards would refresh
            // activeCircuit.lastReceivedAt to the advanced clock and suppress StartPingCheck.
            val _ = session.chat.awaitState(what = "welcome chat") { it.any { c -> c.text == "welcome" } }
            sim.silent = true
            val sentinelBody = WireWriter()
                .uuid(sim.agent)
                .uuid(UUID(0, 0))
                .bool(true)
                .s32(777)
                .s32(0)
                .s32(0)
                .str1("drain")
                .toByteArray()
            sim.inject(Outgoing(Msg.MoneyBalanceReply, sentinelBody, reliable = false))
            val _ = session.balance.awaitState(what = "drained loopback buffer sentinel") { it == 777 }

            // Drive the 3 unanswered StartPingCheck probes (10s, 15s, 20s) + timeout at 25s (< 60s silenceTimeoutMs).
            val baselinePings = sim.pingChecksSeen.size
            for (expectedPings in 1..3) {
                val nextAt = activeCircuit.lastReceivedAt + 10_000L + (expectedPings - 1) * 5_000L
                if (fakeMono.get() < nextAt) fakeMono.set(nextAt)
                activeCircuit.wakeMaintenance()
                val _ = sim.awaitState(what = "StartPingCheck probe #$expectedPings") { f ->
                    (f.pingChecksSeen.size - baselinePings).takeIf { it >= expectedPings }
                }
            }
            assertEquals(ConnectionState.CONNECTED, session.state.value)

            fakeMono.set(activeCircuit.lastReceivedAt + 25_000L)
            activeCircuit.wakeMaintenance()
            assertTrue(
                "Ping timeout must fire well before the 60s passive silenceTimeoutMs fallback",
                fakeMono.get() - activeCircuit.lastReceivedAt < 60_000L,
            )
            val disconnected = notices.awaitStateValue(what = "Disconnected notice") {
                it.filterIsInstance<ViewerNotice.Disconnected>().firstOrNull()
            }
            assertTrue(disconnected.reason.contains("stopped responding"))
            val _ = session.state.awaitState(what = "DISCONNECTED state") { it == ConnectionState.DISCONNECTED }
        } finally {
            sim.close()
            sc.cancel()
        }
    }

    // ---- Circuit.rebind() & ViewerSession.rebindActiveTransport() reset ping counters --------

    @Test
    fun circuitRebindResetsPingCountersAndResumesKeepaliveProbing(): Unit = runBlocking {
        val peer = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val fakeMono = AtomicLong(1_000L)
        val sc = scope()
        val circuit = Circuit(
            scope = sc,
            remote = InetSocketAddress("127.0.0.1", peer.localPort),
            resendIntervalMs = 60_000,
            ackIntervalMs = 20,
            monotonicClock = fakeMono::get,
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        val timeoutEvents = circuit.timedOut.recordIn(sc)
        circuit.start()
        try {
            // Reach full timeout (3 unanswered pings at 10s, 15s, 20s -> timeout at 25s).
            fakeMono.set(11_000L)
            circuit.wakeMaintenance()
            receiveMatching(peer, Msg.StartPingCheck)
            fakeMono.set(16_000L)
            circuit.wakeMaintenance()
            receiveMatching(peer, Msg.StartPingCheck)
            fakeMono.set(21_000L)
            circuit.wakeMaintenance()
            receiveMatching(peer, Msg.StartPingCheck)
            fakeMono.set(26_000L)
            circuit.wakeMaintenance()
            val _ = timeoutEvents.awaitState(what = "circuit timeout emitted") { it.size == 1 }
            assertTrue(circuit.isTimedOut)

            // Rebind resets timeout flag and ping failure counters, and does NOT falsify lastReceivedAt.
            val lastRxBefore = circuit.lastReceivedAt
            assertTrue(circuit.rebind())
            assertFalse(circuit.isTimedOut)
            assertEquals(lastRxBefore, circuit.lastReceivedAt)

            // Normal keepalive probing resumes at +10s after rebind (not immediately).
            fakeMono.set(26_000L + 9_999L)
            circuit.wakeMaintenance()
            assertNoPacket(peer, 120)

            fakeMono.set(26_000L + 10_000L)
            circuit.wakeMaintenance()
            receiveMatching(peer, Msg.StartPingCheck)
            assertEquals(1, timeoutEvents.value.size)
        } finally {
            circuit.close()
            peer.close()
            sc.cancel()
        }
    }

    // ---- AgentPause / AgentResume background lifecycle & AgentUpdate throttling --------------

    @Test
    fun setForegroundSchedulesAgentPauseAfter10sSlowsAgentUpdatesAndResumesWithIncrementedSerial(): Unit = runBlocking {
        FakeSim("PauseSim").use { sim ->
            val fakeMono = FakeMonotonicClock(1_000L)
            val sc = scope()
            val session = ViewerSession(
                http = noHttp,
                scope = sc,
                circuitFactory = { s, h, p ->
                    Circuit(
                        scope = s,
                        remote = InetSocketAddress(InetAddress.getByName(h), p),
                        resendIntervalMs = 60_000L, // keep resends out of the way of fake monotonic clock jumps
                        ackIntervalMs = 20L,
                        monotonicClock = fakeMono::get,
                        endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                    )
                },
                monotonicClock = fakeMono::get,
                backgroundPauseDelayMs = 10_000L,
                backgroundPauseDelay = fakeMono::awaitDelay,
                foregroundIdleUpdateIntervalMs = 1_000L,
                backgroundIdleUpdateIntervalMs = 2_000L,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(login(sim.socket.localPort, sim.agent))
                assertTrue(session.inForeground.value)
                assertFalse(session.agentPaused.value)
                assertEquals(1_000L, session.idleAgentUpdateIntervalMs())

                // Backgrounding schedules pause for 10s; returning before 10s cancels it without sending AgentPause.
                session.setForeground(false)
                assertFalse(session.inForeground.value)
                fakeMono.awaitWaiter()
                fakeMono.advanceBy(5_000L)
                delay(120)
                assertFalse(session.agentPaused.value)
                assertEquals(0, sim.packets.count { it.first == Msg.AgentPause })

                session.setForeground(true)
                assertTrue(session.inForeground.value)
                fakeMono.awaitNoWaiters()
                fakeMono.advanceBy(15_000L)
                delay(120)
                assertFalse(session.agentPaused.value)
                assertEquals(0, sim.packets.count { it.first == Msg.AgentPause })
                assertEquals(0, sim.packets.count { it.first == Msg.AgentResume })

                // Backgrounding for full 10s sends AgentPause once with SerialNum=1 and slows idle AgentUpdate to 2000ms.
                session.setForeground(false)
                fakeMono.awaitWaiter()
                fakeMono.advanceBy(9_999L)
                delay(120)
                assertFalse(session.agentPaused.value)
                assertEquals(0, sim.packets.count { it.first == Msg.AgentPause })

                fakeMono.advanceBy(1L) // reaches +10,000ms
                val pauseBody = sim.awaitPacket(Msg.AgentPause)
                assertTrue(session.agentPaused.value)
                assertEquals(2_000L, session.idleAgentUpdateIntervalMs())
                val pauseReader = WireReader(pauseBody)
                assertEquals(sim.agent, pauseReader.uuid())
                pauseReader.uuid() // sessionId
                val pauseSerial1 = pauseReader.u32()
                assertEquals(1L, pauseSerial1)

                // Calling setForeground(false) again while already paused does not send a duplicate AgentPause.
                session.setForeground(false)
                delay(120)
                assertEquals(1, sim.packets.count { it.first == Msg.AgentPause })

                // Returning to foreground immediately sends AgentResume with incremented SerialNum=2 and restores 1000ms.
                session.setForeground(true)
                val resumeBody = sim.awaitPacket(Msg.AgentResume)
                assertFalse(session.agentPaused.value)
                assertEquals(1_000L, session.idleAgentUpdateIntervalMs())
                val resumeReader = WireReader(resumeBody)
                assertEquals(sim.agent, resumeReader.uuid())
                resumeReader.uuid() // sessionId
                val resumeSerial2 = resumeReader.u32()
                assertEquals(2L, resumeSerial2)

                // Background rebind preserves simulator pause parity; subsequent foreground return sends AgentResume with incremented serial.
                session.setForeground(false)
                fakeMono.awaitWaiter()
                fakeMono.advanceBy(10_000L)
                val _ = session.agentPaused.awaitState(what = "agentPaused true") { it }
                val _ = sim.awaitState(what = "2nd AgentPause") { f -> 3.takeIf { it in f.agentPauses } }
                val resumeSerialsBeforeRebind = sim.agentResumes.distinct()
                assertEquals(listOf(2), resumeSerialsBeforeRebind)
                assertTrue(session.rebindActiveTransport())
                assertTrue("background rebindActiveTransport must preserve agentPaused parity", session.agentPaused.value)
                assertEquals(2_000L, session.idleAgentUpdateIntervalMs())
                delay(120)
                // Circuit.rebind() retransmits any unacked reliable packets still in pending on the new socket,
                // so compare distinct serial numbers rather than raw UDP datagram count.
                assertEquals(resumeSerialsBeforeRebind, sim.agentResumes.distinct())

                session.setForeground(true)
                val resumeAfterRebindBody = sim.awaitState(what = "AgentResume after rebind") { f ->
                    f.packets
                        .filter { it.first == Msg.AgentResume }
                        .firstOrNull { (_, body) ->
                            val r = WireReader(body)
                            r.uuid()
                            r.uuid()
                            r.u32().toInt() !in resumeSerialsBeforeRebind
                        }
                        ?.second
                }
                assertFalse(session.agentPaused.value)
                assertEquals(1_000L, session.idleAgentUpdateIntervalMs())
                val resumeAfterRebindReader = WireReader(resumeAfterRebindBody)
                assertEquals(sim.agent, resumeAfterRebindReader.uuid())
                resumeAfterRebindReader.uuid() // sessionId
                assertEquals(4L, resumeAfterRebindReader.u32())
            } finally {
                session.logout()
                assertFalse("teardown must reset agentPaused flag", session.agentPaused.value)
                sc.cancel()
            }
        }
    }

    @Test
    fun backgroundPauseDelayIsSingleShotPerTransitionCleansUpOnCancelAndSkipsWhenZero(): Unit = runBlocking {
        FakeSim("SingleShotPauseSim").use { sim ->
            val fakeMono = FakeMonotonicClock(1_000L)
            val sc = scope()
            val session = ViewerSession(
                http = noHttp,
                scope = sc,
                monotonicClock = fakeMono::get,
                backgroundPauseDelayMs = 10_000L,
                backgroundPauseDelay = fakeMono::awaitDelay,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                logoutTimeoutMs = DEFAULT_TEST_LOGOUT_TIMEOUT_MS,
            )
            try {
                session.connect(login(sim.socket.localPort, sim.agent))
                assertEquals(0, fakeMono.delayInvocations)

                // First background transition invokes backgroundPauseDelay exactly once; foreground cancel cleans up waiter.
                session.setForeground(false)
                fakeMono.awaitWaiter()
                assertEquals(listOf(10_000L), fakeMono.recordedDelays)
                assertEquals(1, fakeMono.activeWaiters)

                session.setForeground(true)
                fakeMono.awaitNoWaiters()
                assertEquals(0, fakeMono.activeWaiters)
                assertFalse(session.agentPaused.value)
                assertEquals(0, sim.packets.count { it.first == Msg.AgentPause })

                // Second background transition invokes backgroundPauseDelay once more and pauses when clock advances.
                session.setForeground(false)
                fakeMono.awaitWaiter()
                assertEquals(listOf(10_000L, 10_000L), fakeMono.recordedDelays)
                fakeMono.advanceBy(10_000L)
                val _ = sim.awaitPacket(Msg.AgentPause)
                assertTrue(session.agentPaused.value)
                fakeMono.awaitNoWaiters()
                assertEquals(2, fakeMono.delayInvocations)
            } finally {
                session.logout()
                sc.cancel()
            }
        }

        // Zero-delay configuration must skip backgroundPauseDelay suspension and pause immediately.
        FakeSim("ZeroDelayPauseSim").use { sim ->
            val fakeMono = FakeMonotonicClock(1_000L)
            val sc = scope()
            val session = ViewerSession(
                http = noHttp,
                scope = sc,
                monotonicClock = fakeMono::get,
                backgroundPauseDelayMs = 0L,
                backgroundPauseDelay = fakeMono::awaitDelay,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                logoutTimeoutMs = DEFAULT_TEST_LOGOUT_TIMEOUT_MS,
            )
            try {
                session.connect(login(sim.socket.localPort, sim.agent))
                session.setForeground(false)
                val _ = sim.awaitPacket(Msg.AgentPause)
                assertTrue(session.agentPaused.value)
                assertEquals(
                    "backgroundPauseDelay must not be invoked when backgroundPauseDelayMs <= 0",
                    0,
                    fakeMono.delayInvocations,
                )
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun backgroundPauseReducesObservedAgentUpdatePacketRate(): Unit = runBlocking {
        FakeSim("CadenceSim").use { sim ->
            val fakeMono = FakeMonotonicClock(1_000L)
            val sc = scope()
            val session = ViewerSession(
                http = noHttp,
                scope = sc,
                monotonicClock = fakeMono::get,
                backgroundPauseDelayMs = 10_000L,
                backgroundPauseDelay = fakeMono::awaitDelay,
                foregroundIdleUpdateIntervalMs = 100L,
                backgroundIdleUpdateIntervalMs = 250L,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(login(sim.socket.localPort, sim.agent))
                sim.agentUpdates.clear()
                delay(550)
                val foregroundCount = sim.agentUpdates.size

                session.setForeground(false)
                fakeMono.awaitWaiter()
                fakeMono.advanceBy(10_000L)
                val _ = session.agentPaused.awaitState(what = "agentPaused true") { it }

                sim.agentUpdates.clear()
                delay(550)
                val pausedCount = sim.agentUpdates.size

                assertTrue(
                    "Expected paused AgentUpdate count ($pausedCount) to be strictly lower than foreground ($foregroundCount)",
                    pausedCount < foregroundCount,
                )
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun unconfirmedSitOnGroundAndStandUpRespectMonotonicClockAndThrottleWhenBackgroundPaused(): Unit = runBlocking {
        FakeSim("SitClockSim").use { sim ->
            val fakeWall = AtomicLong(1_750_000_000_000L)
            val fakeMono = FakeMonotonicClock(1_000L)
            val sc = scope()
            val session = ViewerSession(
                http = noHttp,
                scope = sc,
                clock = fakeWall::get,
                monotonicClock = fakeMono::get,
                backgroundPauseDelayMs = 10_000L,
                backgroundPauseDelay = fakeMono::awaitDelay,
                foregroundIdleUpdateIntervalMs = 1_000L,
                backgroundIdleUpdateIntervalMs = 2_000L,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(login(sim.socket.localPort, sim.agent))
                assertEquals(ConnectionState.CONNECTED, session.state.value)

                // Pause in background first.
                session.setForeground(false)
                fakeMono.awaitWaiter()
                fakeMono.advanceBy(10_000L)
                val _ = session.agentPaused.awaitState(what = "agentPaused true") { it }
                assertEquals(2_000L, session.agentUpdateDelayMs())

                // Unconfirmed sitOnGround(): latch must be stamped on monotonicClock() (~11,000ms), not epoch wall clock.
                assertTrue(session.sitOnGround())
                assertTrue(session.sitOnGroundLatchUntilMs > 0L)
                assertTrue(
                    "sitOnGroundLatchUntilMs must use monotonic clock, not wall epoch",
                    session.sitOnGroundLatchUntilMs < 1_000_000_000L,
                )
                assertEquals(100L, session.agentUpdateDelayMs())

                // After SIT_ON_GROUND_LATCH_MS (600ms) on monotonicClock(), agentUpdateDelayMs() must throttle back to paused interval.
                fakeMono.advanceBy(600L)
                assertEquals(2_000L, session.agentUpdateDelayMs())

                // After SIT_TRANSITION_GRACE_MS (3,000ms) without simulator confirmation, followOwnAvatar() resets sitOnGroundLatchUntilMs to 0L.
                fakeMono.advanceBy(2_400L)
                session.followOwnAvatar()
                assertEquals(0L, session.sitOnGroundLatchUntilMs)

                // Unconfirmed standUp(): latch must also expire on monotonicClock() and return to paused interval.
                assertTrue(session.standUp())
                assertEquals(100L, session.agentUpdateDelayMs())
                fakeMono.advanceBy(600L)
                assertEquals(2_000L, session.agentUpdateDelayMs())
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun returningFromReconnectingToConnectedWhileBackgroundedArmsBackgroundPauseTimer(): Unit = runBlocking {
        FakeSim("ReconnectPauseSim").use { sim ->
            val fakeMono = FakeMonotonicClock(1_000L)
            val sc = scope()
            val session = ViewerSession(
                http = noHttp,
                scope = sc,
                monotonicClock = fakeMono::get,
                backgroundPauseDelayMs = 10_000L,
                backgroundPauseDelay = fakeMono::awaitDelay,
                reconnectProbeMs = 200L,
                foregroundIdleUpdateIntervalMs = 1_000L,
                backgroundIdleUpdateIntervalMs = 2_000L,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(login(sim.socket.localPort, sim.agent))
                assertEquals(ConnectionState.CONNECTED, session.state.value)

                // Silence FakeSim during handover so probeOrReconnectAfterHandover() deterministically
                // enters RECONNECTING and remains there while we background the session, then re-enable
                // replies so the follow-up rebound socket transitions RECONNECTING -> CONNECTED.
                sim.silent = true
                val handoverJob = sc.launch { session.probeOrReconnectAfterHandover() }

                val _ = sim.awaitState(what = "2 distinct clients") { f -> f.distinctClients.takeIf { it >= 2 } }
                // Advance monotonic clock past the first probe deadline even if probeOrReconnectAfterHandover()
                // captures its deadline after the rebound socket's initial packet reaches FakeSim.
                val clockDriver = sc.launch {
                    while (session.state.value != ConnectionState.RECONNECTING) {
                        fakeMono.advanceBy(50L)
                        delay(20)
                    }
                }
                try {
                    val _ = session.state.awaitState(what = "RECONNECTING") { it == ConnectionState.RECONNECTING }
                } finally {
                    clockDriver.cancel()
                }

                // Background while RECONNECTING (when setForeground does not arm pauseTimerJob).
                assertEquals(ConnectionState.RECONNECTING, session.state.value)
                session.setForeground(false)
                assertFalse(session.inForeground.value)
                assertFalse(session.agentPaused.value)

                // Wait for the follow-up rebound socket to reach FakeSim, then reply to restore CONNECTED.
                val _ = sim.awaitState(what = "3 distinct clients") { f -> f.distinctClients.takeIf { it >= 3 } }
                sim.silent = false
                sim.inject(Outgoing(Msg.CompletePingCheck, byteArrayOf(0), reliable = false))

                // Wait for the follow-up rebind to succeed and restore CONNECTED.
                handoverJob.join()
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                assertFalse(session.agentPaused.value)
                assertEquals(0, sim.packets.count { it.first == Msg.AgentPause })

                // Advance monotonic clock by backgroundPauseDelayMs -> armed pauseTimerJob must send AgentPause.
                fakeMono.awaitWaiter()
                fakeMono.advanceBy(10_000L)
                val _ = sim.awaitPacket(Msg.AgentPause)
                assertTrue(session.agentPaused.value)
                assertEquals(2_000L, session.idleAgentUpdateIntervalMs())
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun passiveHoverAndMouselookThrottleInForegroundAndBackgroundPauseWhileActiveInputStaysAt100Ms(): Unit = runBlocking {
        FakeSim("PassiveFlagsSim").use { sim ->
            val fakeMono = FakeMonotonicClock(1_000L)
            val sc = scope()
            val session = ViewerSession(
                http = noHttp,
                scope = sc,
                monotonicClock = fakeMono::get,
                backgroundPauseDelayMs = 10_000L,
                backgroundPauseDelay = fakeMono::awaitDelay,
                foregroundIdleUpdateIntervalMs = 1_000L,
                backgroundIdleUpdateIntervalMs = 2_000L,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(login(sim.socket.localPort, sim.agent))
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                assertEquals(1_000L, session.agentUpdateDelayMs())

                // Foreground stationary hovering throttles to foreground idle cadence (1,000ms).
                session.setMovement(forward = 0, strafe = 0, fly = true)
                assertTrue(session.isFlying.value)
                assertEquals(1_000L, session.agentUpdateDelayMs())

                // Foreground stationary Mouselook (with or without FLY) throttles to foreground idle cadence (1,000ms).
                session.setMovement(forward = 0, strafe = 0, fly = false, mouselook = true)
                assertEquals(1_000L, session.agentUpdateDelayMs())
                session.setMovement(forward = 0, strafe = 0, fly = true, mouselook = true)
                assertEquals(1_000L, session.agentUpdateDelayMs())

                // Foreground active movement and primary fire (standard and Mouselook) keep 100ms cadence.
                session.setMovement(forward = 1, strafe = 0, fly = true)
                assertEquals(100L, session.agentUpdateDelayMs())
                session.setMovement(forward = 0, strafe = 0, fly = false, mouselook = false, primaryFire = true)
                assertEquals(100L, session.agentUpdateDelayMs())
                session.setMovement(forward = 0, strafe = 0, fly = false, mouselook = false, primaryFire = false)
                assertEquals(1_000L, session.agentUpdateDelayMs())
                session.setMovement(forward = 0, strafe = 0, fly = true, mouselook = true, primaryFire = true)
                assertEquals(100L, session.agentUpdateDelayMs())

                // After haltMovement while flying, hovering keeps FLY set and throttles to 1,000ms in foreground.
                session.haltMovement()
                assertTrue(session.isFlying.value)
                assertEquals(1_000L, session.agentUpdateDelayMs())

                // Background-paused hovering after haltMovement throttles to paused cadence (2,000ms).
                session.setForeground(false)
                fakeMono.awaitWaiter()
                fakeMono.advanceBy(10_000L)
                val _ = session.agentPaused.awaitState(what = "agentPaused") { it }
                assertEquals(2_000L, session.agentUpdateDelayMs())

                // Background-paused Mouselook (and even active movement flags while paused) throttle to 2,000ms.
                session.setMovement(forward = 0, strafe = 0, fly = false, mouselook = true)
                assertEquals(2_000L, session.agentUpdateDelayMs())
                session.setMovement(forward = 1, strafe = 0, fly = false, mouselook = true)
                assertEquals(2_000L, session.agentUpdateDelayMs())

                // Returning to foreground immediately restores active 100ms cadence when movement is active,
                // and 1,000ms idle cadence once halted.
                session.setForeground(true)
                assertFalse(session.agentPaused.value)
                assertEquals(100L, session.agentUpdateDelayMs())
                session.haltMovement()
                assertEquals(1_000L, session.agentUpdateDelayMs())
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun circuitScopeCancellationClosesSocketAndTerminatesReceiveLoop(): Unit = runBlocking {
        val peer = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val sc = scope()
        val circuit = Circuit(
            scope = sc,
            remote = InetSocketAddress("127.0.0.1", peer.localPort),
            ackIntervalMs = 20,
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        circuit.start()
        try {
            assertFalse(circuit.isClosed)
            assertFalse(circuit.isSocketClosed)

            sc.cancel()

            withTimeout(1_000L) { sc.coroutineContext[Job]!!.join() }
            assertTrue(circuit.isClosed)
            assertTrue(circuit.isSocketClosed)

            // Explicit close() and rebind() after scope cancellation remain safe and idempotent.
            circuit.close()
            assertFalse(circuit.rebind())
        } finally {
            circuit.close()
            peer.close()
            sc.cancel()
        }
    }

    @Test
    fun circuitExplicitCloseBeforeScopeCancellationIsIdempotent(): Unit = runBlocking {
        val peer = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val sc = scope()
        val circuit = Circuit(
            scope = sc,
            remote = InetSocketAddress("127.0.0.1", peer.localPort),
            ackIntervalMs = 20,
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        circuit.start()
        try {
            circuit.close()
            assertTrue(circuit.isClosed)
            assertTrue(circuit.isSocketClosed)

            sc.cancel()
            withTimeout(1_000L) { sc.coroutineContext[Job]!!.join() }
            assertTrue(circuit.isClosed)
            assertTrue(circuit.isSocketClosed)
        } finally {
            circuit.close()
            peer.close()
            sc.cancel()
        }
    }

    @Test
    fun circuitSetPingSilenceAdaptsDeadlineWakesOnResumeAndRepliesToSimPingWhilePaused(): Unit = runBlocking {
        val peer = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val fakeMono = AtomicLong(1_000L)
        val sc = scope()
        val circuit = Circuit(
            scope = sc,
            remote = InetSocketAddress("127.0.0.1", peer.localPort),
            resendIntervalMs = 60_000L,
            ackIntervalMs = 20L,
            monotonicClock = fakeMono::get,
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        circuit.start()
        try {
            assertEquals(1_000L + 10_000L, circuit.nextMaintenanceDeadlineAt())

            // Entering background pause extends nextMaintenanceDeadlineAt() to the 25s background silence window.
            circuit.setPingSilenceMs(BackgroundPowerProfile.BACKGROUND_CIRCUIT_PING_SILENCE_MS)
            assertEquals(
                1_000L + BackgroundPowerProfile.BACKGROUND_CIRCUIT_PING_SILENCE_MS,
                circuit.nextMaintenanceDeadlineAt(),
            )

            // At +15s (> foreground 10s, < background 25s), Circuit stays silent.
            fakeMono.set(1_000L + 15_000L)
            circuit.wakeMaintenance()
            assertNoPacket(peer, 120)

            // Simulator-initiated StartPingCheck while paused still receives an immediate CompletePingCheck reply.
            val simPing = PacketCodec.encode(1, 0, Msg.StartPingCheck, byteArrayOf(42, 0, 0, 0, 0))
            peer.send(DatagramPacket(simPing, simPing.size, InetAddress.getByName("127.0.0.1"), circuit.localPort))
            val pong = receiveMatching(peer, Msg.CompletePingCheck)
            assertEquals(42, pong.body[0].toInt() and 0xFF)
            assertEquals(1_000L + 15_000L, circuit.lastReceivedAt)
            assertEquals(
                circuit.lastReceivedAt + BackgroundPowerProfile.BACKGROUND_CIRCUIT_PING_SILENCE_MS,
                circuit.nextMaintenanceDeadlineAt(),
            )

            // Advance 12s past last reply (> foreground 10s, < background 25s), then restore foreground silence:
            // maintenanceLoop must wake immediately and emit StartPingCheck without waiting for the 25s deadline.
            fakeMono.set(circuit.lastReceivedAt + 12_000L)
            val wakesBeforeResume = circuit.maintenanceWakeCount
            circuit.setPingSilenceMs(null)
            assertEquals(BackgroundPowerProfile.FOREGROUND_CIRCUIT_PING_SILENCE_MS, circuit.currentPingSilenceMs)
            receiveMatching(peer, Msg.StartPingCheck)
            assertTrue(
                "Shrinking ping silence on foreground resume must wake maintenanceLoop immediately",
                circuit.maintenanceWakeCount > wakesBeforeResume,
            )
        } finally {
            circuit.close()
            peer.close()
            sc.cancel()
        }
    }

    @Test
    fun foregroundResumeImmediatelyWakesAgentUpdateLoopAndWatchdogFromBackgroundPause(): Unit = runBlocking {
        FakeSim("ImmediateWakeSim").use { sim ->
            val fakeMono = FakeMonotonicClock(1_000L)
            val sc = scope()
            val session = ViewerSession(
                http = noHttp,
                scope = sc,
                monotonicClock = fakeMono::get,
                backgroundPauseDelayMs = 10_000L,
                backgroundPauseDelay = fakeMono::awaitDelay,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                logoutTimeoutMs = DEFAULT_TEST_LOGOUT_TIMEOUT_MS,
            )
            try {
                session.connect(login(sim.socket.localPort, sim.agent))
                assertEquals(ConnectionState.CONNECTED, session.state.value)

                // Enter background pause with default 25s background intervals.
                session.setForeground(false)
                fakeMono.awaitWaiter()
                fakeMono.advanceBy(10_000L)
                val _ = session.agentPaused.awaitState(what = "agentPaused true") { it }
                assertEquals(BackgroundPowerProfile.BACKGROUND_IDLE_AGENT_UPDATE_INTERVAL_MS, session.idleAgentUpdateIntervalMs())
                assertEquals(BackgroundPowerProfile.BACKGROUND_WATCHDOG_INTERVAL_MS, session.activeWatchdogIntervalMs())

                // Capture loop wake counters while paused, then return to foreground.
                val agentWakesBefore = session.agentUpdateLoopWakeCount.value
                val watchdogWakesBefore = session.watchdogWakeCount.value

                session.setForeground(true)

                // Both loops must wake immediately (well under the 25s background timer) and restore foreground cadence.
                val _ = session.agentUpdateLoopWakeCount.awaitState(what = "agentUpdateLoop foreground wake", timeoutMs = 2_000L) {
                    it > agentWakesBefore
                }
                val _ = session.watchdogWakeCount.awaitState(what = "watchdog foreground wake", timeoutMs = 2_000L) {
                    it > watchdogWakesBefore
                }
                val _ = sim.awaitPacket(Msg.AgentResume)
                assertEquals(BackgroundPowerProfile.FOREGROUND_IDLE_AGENT_UPDATE_INTERVAL_MS, session.idleAgentUpdateIntervalMs())
                assertEquals(BackgroundPowerProfile.FOREGROUND_WATCHDOG_INTERVAL_MS, session.activeWatchdogIntervalMs())
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun backgroundPausedUnresponsiveSimulatorTriggersCircuitTimeoutWithinSilenceTimeout(): Unit = runBlocking {
        val sim = FakeSim("PausedTimeoutSim")
        val fakeMono = FakeMonotonicClock(1_000L)
        val sc = scope()
        lateinit var activeCircuit: Circuit
        val session = ViewerSession(
            http = noHttp,
            scope = sc,
            circuitFactory = { s, h, p ->
                Circuit(
                    scope = s,
                    remote = InetSocketAddress(InetAddress.getByName(h), p),
                    resendIntervalMs = 60_000L,
                    ackIntervalMs = 20L,
                    monotonicClock = fakeMono::get,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                ).also { activeCircuit = it }
            },
            monotonicClock = fakeMono::get,
            silenceTimeoutMs = 60_000L,
            backgroundPauseDelayMs = 10_000L,
            backgroundPauseDelay = fakeMono::awaitDelay,
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            logoutTimeoutMs = DEFAULT_TEST_LOGOUT_TIMEOUT_MS,
        )
        val notices = session.notices.recordIn(sc)
        try {
            session.connect(login(sim.socket.localPort, sim.agent))
            assertEquals(ConnectionState.CONNECTED, session.state.value)
            val _ = session.chat.awaitState(what = "welcome chat") { it.any { c -> c.text == "welcome" } }

            // Enter background pause -> Circuit ping silence adapts to 25s and watchdog adapts to 25s.
            session.setForeground(false)
            fakeMono.awaitWaiter()
            fakeMono.advanceBy(10_000L)
            val _ = session.agentPaused.awaitState(what = "agentPaused true") { it }
            assertEquals(BackgroundPowerProfile.BACKGROUND_CIRCUIT_PING_SILENCE_MS, activeCircuit.currentPingSilenceMs)
            assertEquals(BackgroundPowerProfile.BACKGROUND_WATCHDOG_INTERVAL_MS, session.activeWatchdogIntervalMs())

            // Silence FakeSim and drain loopback receive buffer with a sentinel packet.
            sim.silent = true
            val sentinelBody = WireWriter()
                .uuid(sim.agent)
                .uuid(UUID(0, 0))
                .bool(true)
                .s32(888)
                .s32(0)
                .s32(0)
                .str1("drain")
                .toByteArray()
            sim.inject(Outgoing(Msg.MoneyBalanceReply, sentinelBody, reliable = false))
            val _ = session.balance.awaitState(what = "drained loopback sentinel") { it == 888 }

            val bgSilence = BackgroundPowerProfile.BACKGROUND_CIRCUIT_PING_SILENCE_MS
            val baselinePings = sim.pingChecksSeen.size

            // Before 25s of silence (even past foreground 10s), no StartPingCheck is sent.
            fakeMono.set(activeCircuit.lastReceivedAt + bgSilence - 1L)
            activeCircuit.wakeMaintenance()
            delay(80)
            assertEquals(baselinePings, sim.pingChecksSeen.size)

            // Drive 3 unanswered StartPingCheck probes (25s, 30s, 35s) + timeout at 40s (< 60s silenceTimeoutMs).
            for (expectedPings in 1..3) {
                val nextAt = activeCircuit.lastReceivedAt + bgSilence + (expectedPings - 1) * 5_000L
                if (fakeMono.get() < nextAt) fakeMono.set(nextAt)
                activeCircuit.wakeMaintenance()
                val _ = sim.awaitState(what = "paused StartPingCheck probe #$expectedPings") { f ->
                    (f.pingChecksSeen.size - baselinePings).takeIf { it >= expectedPings }
                }
            }
            assertEquals(ConnectionState.CONNECTED, session.state.value)

            fakeMono.set(activeCircuit.lastReceivedAt + bgSilence + 15_000L)
            activeCircuit.wakeMaintenance()
            assertTrue(
                "Background ping timeout must fire strictly before 60s silenceTimeoutMs",
                fakeMono.get() - activeCircuit.lastReceivedAt < 60_000L,
            )
            val disconnected = notices.awaitStateValue(what = "Disconnected notice while paused") {
                it.filterIsInstance<ViewerNotice.Disconnected>().firstOrNull()
            }
            assertTrue(disconnected.reason.contains("stopped responding"))
            val _ = session.state.awaitState(what = "DISCONNECTED state") { it == ConnectionState.DISCONNECTED }
        } finally {
            sim.close()
            sc.cancel()
        }
    }

    @Test
    fun circuitTelemetrySnapshotTracksUdpKbpsResendsLossesAndSlidingWindowDecay(): Unit = runBlocking {
        val peer = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val fakeMono = AtomicLong(10_000L)
        val sc = scope()
        val circuit = Circuit(
            scope = sc,
            remote = InetSocketAddress("127.0.0.1", peer.localPort),
            resendIntervalMs = 100L,
            maxResends = 2,
            ackIntervalMs = 20L,
            monotonicClock = fakeMono::get,
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        circuit.start()
        try {
            // Send a reliable packet without peer ACK.
            circuit.send(Messages.agentPause(UUID.randomUUID(), UUID.randomUUID(), 1))
            val _ = receiveMatching(peer, Msg.AgentPause)

            val receivedByCircuit = CompletableDeferred<Received>()
            val collector = sc.launch(start = CoroutineStart.UNDISPATCHED) {
                circuit.messages.collect { pkt ->
                    if (pkt.id == Msg.MoneyBalanceReply) {
                        val _ = receivedByCircuit.complete(pkt)
                    }
                }
            }
            val inboundWire = PacketCodec.encode(1, 0, Msg.MoneyBalanceReply, byteArrayOf(1, 2, 3, 4))
            peer.send(DatagramPacket(inboundWire, inboundWire.size, InetAddress.getByName("127.0.0.1"), circuit.localPort))
            val _ = withTimeout(2_000L) { receivedByCircuit.await() }
            collector.cancel()

            // Drive 2 resends and then packet drop (loss) using deterministic fake monotonic clock.
            fakeMono.addAndGet(150L)
            circuit.wakeMaintenance()
            val _ = receiveMatching(peer, Msg.AgentPause)

            fakeMono.addAndGet(150L)
            circuit.wakeMaintenance()
            val _ = receiveMatching(peer, Msg.AgentPause)

            fakeMono.addAndGet(150L)
            circuit.wakeMaintenance()
            // Wait deterministically for the resend maintenance pass to process the drop.
            withTimeout(2_000L) {
                while (circuit.packetsLost == 0L) {
                    yield()
                }
            }

            val activeSnap = circuit.telemetrySnapshot(fakeMono.get())
            assertTrue("Expected positive outbound bytes, got ${activeSnap.bytesOut}", activeSnap.bytesOut > 0L)
            assertTrue("Expected positive inbound bytes, got ${activeSnap.bytesIn}", activeSnap.bytesIn > 0L)
            assertTrue("Expected positive outbound kbps, got ${activeSnap.udpOutKbps}", activeSnap.udpOutKbps > 0f)
            assertTrue("Expected positive inbound kbps, got ${activeSnap.udpInKbps}", activeSnap.udpInKbps > 0f)
            assertTrue("Expected >= 2 resends, got ${activeSnap.packetsResent}", activeSnap.packetsResent >= 2L)
            assertTrue("Expected >= 1 lost packet, got ${activeSnap.packetsLost}", activeSnap.packetsLost >= 1L)
            assertTrue("Expected positive lifetime packet loss ratio", activeSnap.packetLossRatio > 0f)
            assertTrue("Expected positive window packet loss ratio", activeSnap.windowPacketLossRatio > 0f)

            // Advance past the 10-second sliding window: window metrics decay to 0 while lifetime totals stay.
            fakeMono.addAndGet(12_000L)
            val decayedSnap = circuit.telemetrySnapshot(fakeMono.get())
            assertEquals("Window kbps out must decay to 0 after 10s", 0f, decayedSnap.udpOutKbps, 0.001f)
            assertEquals("Window kbps in must decay to 0 after 10s", 0f, decayedSnap.udpInKbps, 0.001f)
            assertEquals("Window loss ratio must decay to 0 after 10s", 0f, decayedSnap.windowPacketLossRatio, 0.001f)
            assertTrue("Lifetime packet loss must remain preserved", decayedSnap.packetsLost >= 1L)
            assertTrue("Lifetime loss ratio must remain positive", decayedSnap.packetLossRatio > 0f)
        } finally {
            circuit.close()
            peer.close()
            sc.cancel()
        }
    }
}
