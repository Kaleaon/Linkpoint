package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.AutoReconnectController
import app.linkpoint.core.net.AutoReconnectState
import app.linkpoint.core.net.BasicNetworkMonitor
import app.linkpoint.core.net.Circuit
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Packet
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.ReconnectAttemptResult
import app.linkpoint.core.net.SimEvent
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.voice.IceServerConfig
import app.linkpoint.core.voice.SlData
import app.linkpoint.core.voice.VoiceAvailability
import app.linkpoint.core.voice.VoiceChannelSession
import app.linkpoint.core.voice.VoiceChannelSpec
import app.linkpoint.core.voice.VoiceDataChannel
import app.linkpoint.core.voice.VoiceDataChannelListener
import app.linkpoint.core.voice.VoiceEngine
import app.linkpoint.core.voice.VoicePeerConnection
import app.linkpoint.core.voice.VoicePeerListener
import app.linkpoint.core.voice.VoiceSignaling
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class EventDrivenIdleAndDozeRecoveryTest {
    private val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }

    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)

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

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun circuitSocketsHaveZeroSoTimeoutAndMaintenanceLoopSleepsUntilDeadlineAndWakesOnEvents(): Unit = runBlocking {
        val peer = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val sc = scope()
        // Fake monotonic clock + virtual-time maintenance dispatcher: the loop's only timer
        // is its next deadline, so advancing virtual time to just before that deadline proves
        // there is no fixed-interval polling wakeup in between, with no wall-clock sleep.
        val scheduler = TestCoroutineScheduler()
        val fakeMono = AtomicLong(1_000L)
        val circuit = Circuit(
            scope = sc,
            remote = InetSocketAddress("127.0.0.1", peer.localPort),
            resendIntervalMs = 2_000L,
            ackIntervalMs = 100L,
            monotonicClock = fakeMono::get,
            pingIntervalMs = 5_000L,
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            maintenanceDispatcher = StandardTestDispatcher(scheduler),
        )
        try {
            assertEquals(0, circuit.currentSocketTimeoutMs)
            circuit.start()
            scheduler.runCurrent()

            // No pending/ack work: the only deadline is ping silence (2 x pingIntervalMs).
            assertEquals(11_000L, circuit.nextMaintenanceDeadlineAt())
            scheduler.advanceTimeBy(9_999L)
            scheduler.runCurrent()
            assertEquals(0L, circuit.maintenanceWakeRequestCount)
            assertEquals(0L, circuit.maintenanceWakeCount)

            // Queueing a reliable packet wakes maintenanceLoop immediately: the request is
            // recorded synchronously and processed with no virtual-time advance.
            circuit.send(Messages.agentPause(UUID.randomUUID(), UUID.randomUUID(), 1))
            assertEquals(1L, circuit.maintenanceWakeRequestCount)
            scheduler.runCurrent()
            val wokeAfterSend = circuit.maintenanceWakeCountFlow.awaitState(
                timeoutMs = 1_000L,
                what = "maintenance wakeup after reliable send",
            ) { it >= 1L }
            assertTrue("Expected reliable send to wake maintenanceLoop", wokeAfterSend >= 1L)
            assertEquals(1L, wokeAfterSend)

            // Rebinding creates a new socket with soTimeout == 0 and wakes maintenanceLoop immediately.
            val beforeRebind = circuit.maintenanceWakeCount
            assertTrue(circuit.rebind())
            assertEquals(0, circuit.currentSocketTimeoutMs)
            scheduler.runCurrent()
            val wokeAfterRebind = circuit.maintenanceWakeCountFlow.awaitState(
                timeoutMs = 1_000L,
                what = "maintenance wakeup after rebind",
            ) { it > beforeRebind }
            assertTrue("Expected rebind() to wake maintenanceLoop", wokeAfterRebind > beforeRebind)
            assertEquals(beforeRebind + 1L, wokeAfterRebind)
        } finally {
            circuit.close()
            peer.close()
            sc.cancel()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun circuitReceiveLoopSkipsWakeupsForUnreliablePacketsAndWakesOncePerAckWindow(): Unit = runBlocking {
        val peer = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val sc = scope()
        // Fake monotonic clock + virtual-time maintenance dispatcher, as above: the ack
        // deadline is arithmetic (first reliable packet + ackIntervalMs), not a sleep that
        // can race across it under load.
        val scheduler = TestCoroutineScheduler()
        val fakeMono = AtomicLong(1_000L)
        val circuit = Circuit(
            scope = sc,
            remote = InetSocketAddress("127.0.0.1", peer.localPort),
            resendIntervalMs = 60_000L,
            ackIntervalMs = 180L,
            monotonicClock = fakeMono::get,
            pingIntervalMs = 30_000L,
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            maintenanceDispatcher = StandardTestDispatcher(scheduler),
        )
        val received = circuit.messages.recordIn(sc)
        try {
            circuit.start()
            scheduler.runCurrent()
            val dest = InetAddress.getByName("127.0.0.1")

            // Unreliable packets and incoming PacketAcks must not wake maintenanceLoop.
            for (seq in 1..15) {
                val unreliable = PacketCodec.encode(seq, 0, Msg.ChatFromSimulator, byteArrayOf(seq.toByte()))
                peer.send(DatagramPacket(unreliable, unreliable.size, dest, circuit.localPort))
            }
            val ackBody = WireWriter().u8(1).u32(999L).toByteArray()
            val ackPacket = PacketCodec.encode(16, 0, Msg.PacketAck, ackBody)
            peer.send(DatagramPacket(ackPacket, ackPacket.size, dest, circuit.localPort))

            val _ = received.awaitState(what = "15 unreliable packets received") { it.size >= 15 }
            // Barrier: all 16 datagrams fully processed, wake decision included.
            val _ = circuit.inboundPacketCountFlow.awaitState(what = "16 inbound packets processed") { it == 16L }
            scheduler.runCurrent()
            assertEquals("Unreliable packets and PacketAck must not wake maintenanceLoop", 0L, circuit.maintenanceWakeRequestCount)
            assertEquals("Unreliable packets and PacketAck must not wake maintenanceLoop", 0L, circuit.maintenanceWakeCount)
            // No ack window was opened: the only deadline is still ping silence (2 x 30s).
            assertEquals(61_000L, circuit.nextMaintenanceDeadlineAt())

            // Multiple reliable packets in one ACK window must trigger only one wakeup (empty -> non-empty toAck).
            val reliableSeqs = (101..105).toList()
            for (seq in reliableSeqs) {
                val reliable = PacketCodec.encode(seq, PacketFlags.RELIABLE, Msg.ChatFromSimulator, byteArrayOf(seq.toByte()))
                peer.send(DatagramPacket(reliable, reliable.size, dest, circuit.localPort))
            }
            val _ = received.awaitState(what = "5 reliable packets received") { it.size >= 20 }
            val _ = circuit.inboundPacketCountFlow.awaitState(what = "21 inbound packets processed") { it == 21L }
            assertEquals("Expected exactly one wakeup request for the ACK window", 1L, circuit.maintenanceWakeRequestCount)
            scheduler.runCurrent()
            val wakesAfterBurst = circuit.maintenanceWakeCountFlow.awaitState(
                timeoutMs = 1_000L,
                what = "maintenance wakeup for ACK window",
            ) { it >= 1L }
            assertEquals("Expected exactly one wakeup for the ACK window", 1L, wakesAfterBurst)

            // The ACK is due exactly ackIntervalMs after the first reliable packet: a
            // maintenance tick 1ms before that deadline must not flush it, and a tick at
            // the deadline must. Explicit wakes are the processed-tick barrier.
            assertEquals(1_180L, circuit.nextMaintenanceDeadlineAt())
            fakeMono.set(1_179L)
            circuit.wakeMaintenance()
            scheduler.runCurrent()
            assertEquals(2L, circuit.maintenanceWakeCount)
            assertEquals(1_180L, circuit.nextMaintenanceDeadlineAt())
            fakeMono.set(1_180L)
            circuit.wakeMaintenance()
            scheduler.runCurrent()
            assertEquals(3L, circuit.maintenanceWakeCount)

            // Verify all 5 reliable sequences are acknowledged in the flushed PacketAck.
            val ackedSeqs = mutableSetOf<Int>()
            val deadline = System.currentTimeMillis() + 1_500L
            val buf = ByteArray(2048)
            while (ackedSeqs.size < reliableSeqs.size && System.currentTimeMillis() < deadline) {
                peer.soTimeout = (deadline - System.currentTimeMillis()).coerceIn(50L, 400L).toInt()
                val dp = DatagramPacket(buf, buf.size)
                val got = try {
                    peer.receive(dp)
                    true
                } catch (_: java.net.SocketTimeoutException) {
                    false
                }
                if (!got) continue
                val pkt: Packet = PacketCodec.decode(dp.data, dp.length)
                if (pkt.messageId == Msg.PacketAck) {
                    val r = WireReader(pkt.body)
                    repeat(r.u8()) { ackedSeqs += r.u32().toInt() }
                }
            }
            assertEquals(reliableSeqs.toSet(), ackedSeqs)
        } finally {
            circuit.close()
            peer.close()
            sc.cancel()
        }
    }

    @Test
    fun circuitReceiveLoopWakesMaintenanceLoopOnTimeoutRecoveryAndShortPingSilence(): Unit = runBlocking {
        val peer = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val fakeMono = AtomicLong(1_000L)
        val sc = scope()
        val circuit = Circuit(
            scope = sc,
            remote = InetSocketAddress("127.0.0.1", peer.localPort),
            resendIntervalMs = 60_000L,
            ackIntervalMs = 200L,
            monotonicClock = fakeMono::get,
            pingIntervalMs = 5_000L,
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        val timeoutEvents = circuit.timedOut.recordIn(sc)
        try {
            circuit.start()
            val dest = InetAddress.getByName("127.0.0.1")

            fun receivePing(): Int {
                val deadline = System.currentTimeMillis() + 1_500L
                val buf = ByteArray(2048)
                while (System.currentTimeMillis() < deadline) {
                    peer.soTimeout = (deadline - System.currentTimeMillis()).coerceIn(50L, 400L).toInt()
                    val dp = DatagramPacket(buf, buf.size)
                    val got = try {
                        peer.receive(dp)
                        true
                    } catch (_: java.net.SocketTimeoutException) {
                        false
                    }
                    if (!got) continue
                    val pkt = PacketCodec.decode(dp.data, dp.length)
                    if (pkt.messageId == Msg.StartPingCheck) {
                        return WireReader(pkt.body).u8()
                    }
                }
                throw AssertionError("Did not receive StartPingCheck")
            }

            // Reach timeout via 3 unanswered probes (+10s, +15s, +20s, timeout at +25s).
            fakeMono.set(11_000L)
            circuit.wakeMaintenance()
            val _ = receivePing()
            fakeMono.set(16_000L)
            circuit.wakeMaintenance()
            val _ = receivePing()
            fakeMono.set(21_000L)
            circuit.wakeMaintenance()
            val lastPingId = receivePing()
            fakeMono.set(26_000L)
            circuit.wakeMaintenance()
            val _ = timeoutEvents.awaitState(what = "first timeout") { it.size == 1 }
            assertTrue(circuit.isTimedOut)

            // Recovery via unreliable CompletePingCheck must clear isTimedOut and wake maintenanceLoop.
            val wakesBeforeCompletePing = circuit.maintenanceWakeCount
            val pong = PacketCodec.encode(1, 0, Msg.CompletePingCheck, byteArrayOf(lastPingId.toByte()))
            peer.send(DatagramPacket(pong, pong.size, dest, circuit.localPort))
            val wakesAfterCompletePing = circuit.maintenanceWakeCountFlow.awaitState(
                timeoutMs = 1_000L,
                what = "maintenance wakeup after CompletePingCheck recovery",
            ) { it > wakesBeforeCompletePing }
            assertFalse(circuit.isTimedOut)
            assertTrue(
                "Expected CompletePingCheck timeout recovery to wake maintenanceLoop",
                wakesAfterCompletePing > wakesBeforeCompletePing,
            )

            // Reach timeout a second time, then recover via a generic unreliable packet.
            fakeMono.set(36_000L)
            circuit.wakeMaintenance()
            val _ = receivePing()
            fakeMono.set(41_000L)
            circuit.wakeMaintenance()
            val _ = receivePing()
            fakeMono.set(46_000L)
            circuit.wakeMaintenance()
            val _ = receivePing()
            fakeMono.set(51_000L)
            circuit.wakeMaintenance()
            val _ = timeoutEvents.awaitState(what = "second timeout") { it.size == 2 }
            assertTrue(circuit.isTimedOut)

            val wakesBeforeGeneric = circuit.maintenanceWakeCount
            val genericUnreliable = PacketCodec.encode(2, 0, Msg.ChatFromSimulator, byteArrayOf(42))
            peer.send(DatagramPacket(genericUnreliable, genericUnreliable.size, dest, circuit.localPort))
            val wakesAfterGeneric = circuit.maintenanceWakeCountFlow.awaitState(
                timeoutMs = 1_000L,
                what = "maintenance wakeup after generic packet recovery",
            ) { it > wakesBeforeGeneric }
            assertFalse(circuit.isTimedOut)
            assertTrue(
                "Expected unreliable packet timeout recovery to wake maintenanceLoop",
                wakesAfterGeneric > wakesBeforeGeneric,
            )

            // Custom short pingSilenceMs (< pingTimeoutMs): clearing unansweredPings moves ping deadline earlier.
            val shortPeer = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
            val shortMono = AtomicLong(1_000L)
            val shortCircuit = Circuit(
                scope = sc,
                remote = InetSocketAddress("127.0.0.1", shortPeer.localPort),
                resendIntervalMs = 60_000L,
                ackIntervalMs = 200L,
                monotonicClock = shortMono::get,
                pingSilenceMs = 500L,
                pingIntervalMs = 5_000L,
                pingTimeoutMs = 5_000L,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                shortCircuit.start()
                shortMono.set(1_500L)
                shortCircuit.wakeMaintenance()
                val shortDeadline = System.currentTimeMillis() + 1_500L
                val shortBuf = ByteArray(2048)
                var gotPing = false
                while (!gotPing && System.currentTimeMillis() < shortDeadline) {
                    shortPeer.soTimeout = (shortDeadline - System.currentTimeMillis()).coerceIn(50L, 400L).toInt()
                    val dp = DatagramPacket(shortBuf, shortBuf.size)
                    val got = try {
                        shortPeer.receive(dp)
                        true
                    } catch (_: java.net.SocketTimeoutException) {
                        false
                    }
                    if (got && PacketCodec.decode(dp.data, dp.length).messageId == Msg.StartPingCheck) {
                        gotPing = true
                    }
                }
                assertTrue("Expected StartPingCheck after short pingSilenceMs", gotPing)
                assertEquals(1, shortCircuit.unansweredPingCount)

                val wakesBeforeShortReset = shortCircuit.maintenanceWakeCount
                val reply = PacketCodec.encode(1, 0, Msg.ChatFromSimulator, byteArrayOf(7))
                shortPeer.send(DatagramPacket(reply, reply.size, dest, shortCircuit.localPort))
                val wakesAfterShortReset = shortCircuit.maintenanceWakeCountFlow.awaitState(
                    timeoutMs = 1_000L,
                    what = "maintenance wakeup after short ping-silence reset",
                ) { it > wakesBeforeShortReset }
                assertEquals(0, shortCircuit.unansweredPingCount)
                assertTrue(
                    "Expected clearing unansweredPings with pingSilenceMs < pingTimeoutMs to wake maintenanceLoop",
                    wakesAfterShortReset > wakesBeforeShortReset,
                )
            } finally {
                shortCircuit.close()
                shortPeer.close()
            }
        } finally {
            circuit.close()
            peer.close()
            sc.cancel()
        }
    }

    @Test
    fun viewerSessionDisableSimulatorClosesAndRemovesNeighborCircuit(): Unit = runBlocking {
        val rootSim = FakeSim("RootSim")
        val neighborSim = FakeSim("NeighborSim")
        val sc = scope()
        val childCircuits = CopyOnWriteArrayList<Circuit>()
        val session = ViewerSession(
            http = noHttp,
            scope = sc,
            circuitFactory = { s, h, p ->
                Circuit(
                    scope = s,
                    remote = InetSocketAddress(InetAddress.getByName(h), p),
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                ).also { c ->
                    if (p == neighborSim.socket.localPort) {
                        childCircuits += c
                    }
                }
            },
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        try {
            session.connect(login(rootSim.socket.localPort, rootSim.agent))
            assertEquals(ConnectionState.CONNECTED, session.state.value)

            val neighborHandle = (256_256L shl 32) or 256_000L
            session.enableChild("127.0.0.1", neighborSim.socket.localPort, circuitCode = 99, handle = neighborHandle)
            assertTrue(session.hasChildCircuit("127.0.0.1", neighborSim.socket.localPort))
            assertEquals(1, session.childCircuitCount)
            val childCircuit = childCircuits.single()
            assertFalse(childCircuit.isClosed)

            // Deliver DisableSimulator via IP+Port: child circuit must close and be removed while root stays connected.
            session.onEvent(
                SimEvent(
                    message = "DisableSimulator",
                    body = mapOf(
                        "SimulatorInfo" to listOf(
                            mapOf(
                                "IP" to byteArrayOf(127, 0, 0, 1),
                                "Port" to neighborSim.socket.localPort,
                            ),
                        ),
                    ),
                ),
            )
            assertFalse(session.hasChildCircuit("127.0.0.1", neighborSim.socket.localPort))
            assertEquals(0, session.childCircuitCount)
            assertTrue(childCircuit.isClosed)
            assertTrue(childCircuit.isSocketClosed)
            assertEquals(ConnectionState.CONNECTED, session.state.value)

            // Also verify DisableSimulator by region Handle closes and removes the matching child circuit.
            session.enableChild("127.0.0.1", neighborSim.socket.localPort, circuitCode = 99, handle = neighborHandle)
            assertTrue(session.hasChildCircuit("127.0.0.1", neighborSim.socket.localPort))
            val secondChildCircuit = childCircuits.last()
            session.onEvent(
                SimEvent(
                    message = "DisableSimulator",
                    body = mapOf("Handle" to neighborHandle),
                ),
            )
            assertFalse(session.hasChildCircuit("127.0.0.1", neighborSim.socket.localPort))
            assertTrue(secondChildCircuit.isClosed)
            assertTrue(secondChildCircuit.isSocketClosed)
            assertEquals(ConnectionState.CONNECTED, session.state.value)
        } finally {
            rootSim.close()
            neighborSim.close()
            sc.cancel()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun voiceChannelSessionSuspendsSpatialLoopWhenUnchangedAndThrottlesTo500msWhenBackgroundPaused() = runTest {
        val powerProfile = MutableStateFlow(BackgroundPowerProfile.FOREGROUND)
        // The ticker already takes its dispatcher from parentScope and its clock from
        // monotonicClock, so virtual time drives both: no wall-clock sleep or elapsed assert.
        val sc = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val channel = FakeVoiceDataChannel()
        val engine = FakeVoiceEngine(channel)
        val http = FakeHttp { url, _ ->
            when (url) {
                "https://sim/provision" -> HttpResponse(
                    200,
                    """<llsd><map><key>viewer_session</key><string>sess-1</string><key>jsep</key><map><key>type</key><string>answer</string><key>sdp</key><string>v=0
s=test
</string></map></map></llsd>""".toByteArray(),
                )

                else -> HttpResponse(200, "<llsd><map/></llsd>".toByteArray())
            }
        }
        val session = VoiceChannelSession(
            signaling = VoiceSignaling(http),
            caps = { mapOf("ProvisionVoiceAccountRequest" to "https://sim/provision") },
            engine = engine,
            parentScope = sc,
            gridKey = { "agni" },
            spatialIntervalMs = 40L,
            powerProfile = powerProfile,
            monotonicClock = { testScheduler.currentTime },
        )
        try {
            session.join(VoiceChannelSpec.Local(), primary = true, availability = VoiceAvailability.WebRtc)
            channel.open()
            runCurrent()

            // No spatial updates offered: ticker suspends with zero wakeups.
            advanceTimeBy(200L)
            runCurrent()
            assertEquals(0L, session.spatialTickerWakeCount)

            val handle = (256_000L shl 32) or 256_000L
            val pos1 = SlData.GlobalPos.fromRegionHandle(handle, 128f, 128f, 25f)
            val heading = SlData.Heading(1, 0, 0, 0)
            session.updateSpatial(pos1, heading, pos1, heading)
            runCurrent()
            assertTrue("Expected first spatial frame to be sent", channel.firstSpatialSent.isCompleted)
            assertEquals(1L, session.spatialTickerWakeCount)

            // Leaving pendingSpatial unchanged must not wake the spatial loop.
            advanceTimeBy(200L)
            runCurrent()
            assertEquals(1L, session.spatialTickerWakeCount)
            assertFalse(channel.secondSpatialSent.isCompleted)

            // Switch to BACKGROUND_PAUSED (500ms interval) and offer a new position immediately after a fresh send.
            val pos2 = SlData.GlobalPos.fromRegionHandle(handle, 129f, 128f, 25f)
            session.updateSpatial(pos2, heading, pos2, heading)
            runCurrent()
            assertTrue("Expected second spatial frame to be sent", channel.secondSpatialSent.isCompleted)
            assertEquals(2L, session.spatialTickerWakeCount)

            powerProfile.value = BackgroundPowerProfile.BACKGROUND_PAUSED
            val pos3 = SlData.GlobalPos.fromRegionHandle(handle, 130f, 128f, 25f)
            session.updateSpatial(pos3, heading, pos3, heading)
            runCurrent()

            // Must still be throttled 1ms before BACKGROUND_VOICE_SPATIAL_TICK_MS (500ms)
            // after the previous send...
            advanceTimeBy(BackgroundPowerProfile.BACKGROUND_VOICE_SPATIAL_TICK_MS - 1L)
            runCurrent()
            assertFalse("Expected spatial frame to be throttled during background pause", channel.thirdSpatialSent.isCompleted)
            assertEquals(2L, session.spatialTickerWakeCount)

            // ...and must fire exactly when the 500ms background-paused interval elapses.
            advanceTimeBy(1L)
            runCurrent()
            assertTrue("Expected background-paused spatial update at exactly 500ms", channel.thirdSpatialSent.isCompleted)
            assertEquals(3L, session.spatialTickerWakeCount)
        } finally {
            session.leave()
            sc.cancel()
        }
    }

    @Test
    fun autoReconnectControllerWakesScheduledBackoffImmediatelyOnDozeExit(): Unit = runBlocking {
        val sc = scope()
        val monitor = BasicNetworkMonitor(initialOnline = true)
        val controller = AutoReconnectController(
            scope = sc,
            networkMonitor = monitor,
            maxAttempts = 3,
            baseDelayMs = 60_000L,
            maxDelayMs = 60_000L,
        )
        val attempted = CompletableDeferred<Int>()
        val attempts = AtomicInteger(0)
        try {
            assertTrue(
                controller.start(
                    shouldContinue = { true },
                    attemptReconnect = { attempt ->
                        attempts.incrementAndGet()
                        attempted.complete(attempt)
                        ReconnectAttemptResult.CONNECTED
                    },
                ),
            )
            val _ = controller.state.awaitState(what = "Scheduled state") { it is AutoReconnectState.Scheduled }
            assertEquals(0, attempts.get())

            // Simulating Doze exit must wake the 60s scheduled delay immediately.
            controller.wakeScheduledBackoff()
            val attemptNumber = withTimeout(1_000L) { attempted.await() }
            assertEquals(1, attemptNumber)
            val _ = controller.state.awaitState(what = "Idle after CONNECTED") { it == AutoReconnectState.Idle }
        } finally {
            controller.cancel()
            sc.cancel()
        }
    }

    private class FakeVoiceDataChannel : VoiceDataChannel {
        override var listener: VoiceDataChannelListener? = null
        override var isOpen: Boolean = false
        val sent = CopyOnWriteArrayList<String>()
        val firstSpatialSent = CompletableDeferred<Unit>()
        val secondSpatialSent = CompletableDeferred<Unit>()
        val thirdSpatialSent = CompletableDeferred<Unit>()

        fun open() {
            isOpen = true
            listener?.onOpen()
        }

        override fun send(text: String): Boolean {
            if (!isOpen) return false
            sent += text
            if (text.startsWith("{\"sp\":")) {
                when (sent.count { it.startsWith("{\"sp\":") }) {
                    1 -> firstSpatialSent.complete(Unit)
                    2 -> secondSpatialSent.complete(Unit)
                    3 -> thirdSpatialSent.complete(Unit)
                }
            }
            return true
        }

        override fun close() {
            isOpen = false
        }
    }

    private class FakeVoiceEngine(private val channel: FakeVoiceDataChannel) : VoiceEngine {
        override fun createPeerConnection(iceServers: List<IceServerConfig>): VoicePeerConnection = object : VoicePeerConnection {
            override var listener: VoicePeerListener? = null
            override fun createDataChannel(label: String): VoiceDataChannel = channel
            override fun addMicrophoneTrack(): Boolean = true
            override fun setMicrophoneEnabled(enabled: Boolean) = Unit
            override suspend fun createOffer(iceRestart: Boolean): String = "v=0\r\ns=offer\r\n"
            override suspend fun setLocalDescription(sdp: String) = Unit
            override suspend fun setRemoteDescription(sdp: String) = Unit
            override fun close() = Unit
        }
    }
}
