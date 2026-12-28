package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.net.AutoReconnectController
import app.linkpoint.core.net.AutoReconnectState
import app.linkpoint.core.net.BasicNetworkMonitor
import app.linkpoint.core.net.Circuit
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.ErrorRecoveryManager
import app.linkpoint.core.net.EventQueue
import app.linkpoint.core.net.EventQueueExit
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.ReconnectAttemptResult
import app.linkpoint.core.net.SimEvent
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Unit tests for Lumiya-style persistent connection mechanics:
 * 1. UDP StartPingCheck / CompletePingCheck keepalive exchange & ping-timeout detection.
 * 2. Periodic AgentUpdate heartbeats (including while backgrounded/paused).
 * 3. Background bandwidth throttling (AgentPause 10s debounce + cancel + immediate AgentResume).
 * 4. Resilient HTTP EventQueueGet long-polling (SocketTimeoutException, offline recovery, handover ack preservation).
 * 5. AutoReconnectController bounded exponential backoff, offline wait, handover wakeups, and abort/cancel.
 */
class PersistentConnectionTest {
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

    // ---- 1. UDP Keepalives & Ping Timeout/Retry Handling ------------------------------------

    @Test
    fun circuitExchangesPeriodicStartPingCheckAndCompletePingCheckAndTracksRtt(): Unit = runBlocking {
        FakeSim("PingSim").use { sim ->
            val sc = scope()
            val s = ViewerSession(
                http = noHttp,
                scope = sc,
                pingIntervalMs = 120L,
                pingTimeoutMs = 150L,
                maxMissedPings = 3,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                s.connect(login(sim.socket.localPort, sim.agent))
                val c = s.currentCircuit!!
                sim.awaitCondition(what = "two ping checks") {
                    it.pingChecksSeen.size >= 2
                }
                val markerSeen = sc.async(start = CoroutineStart.UNDISPATCHED) {
                    c.messages.awaitEvent(what = "post-pong marker") { it.id == Msg.ChatFromSimulator }
                }
                sim.inject(Outgoing(Msg.ChatFromSimulator, ByteArray(0), false))
                val _ = markerSeen.await()
                assertTrue("Expected lastPongAt to be recorded after CompletePingCheck", c.lastPongAt > 0L)
                assertEquals(0, c.unansweredPings)
                assertTrue("Expected non-negative RTT after CompletePingCheck", c.lastPingRttMs >= 0L)
                assertEquals(ConnectionState.CONNECTED, s.state.value)
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun circuitEmitsPingTimeoutAndTriggersSessionRecoveryWhenPingsGoUnanswered(): Unit = runBlocking {
        FakeSim("SilentPingSim").use { sim ->
            val sc = scope()
            val monitor = BasicNetworkMonitor(initialOnline = true)
            val recovery = ErrorRecoveryManager(monitor, sc)
            val s = ViewerSession(
                http = noHttp,
                scope = sc,
                silenceTimeoutMs = 60_000L,
                watchdogIntervalMs = 60_000L,
                networkMonitor = monitor,
                errorRecoveryManager = recovery,
                reconnectProbeMs = 150L,
                pingIntervalMs = 80L,
                pingTimeoutMs = 80L,
                maxMissedPings = 3,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            val notices = s.notices.recordIn(sc)
            val sawReconnecting = AtomicInteger(0)
            val stateJob = sc.launch(start = CoroutineStart.UNDISPATCHED) {
                s.state.collect { if (it == ConnectionState.RECONNECTING) sawReconnecting.incrementAndGet() }
            }
            try {
                s.connect(login(sim.socket.localPort, sim.agent))
                assertEquals(ConnectionState.CONNECTED, s.state.value)

                // Simulator stops replying to StartPingCheck and goes silent.
                sim.suppressPingReply = true
                sim.close()

                val disconnected = notices.awaitStateValue(timeoutMs = 10_000L, what = "Disconnected notice") { list ->
                    list.filterIsInstance<ViewerNotice.Disconnected>().firstOrNull()
                }
                val _ = s.state.awaitState(timeoutMs = 5_000L, what = "DISCONNECTED state") {
                    it == ConnectionState.DISCONNECTED
                }
                assertTrue("Expected RECONNECTING before disconnect", sawReconnecting.get() >= 1)
                assertEquals(ConnectionState.DISCONNECTED, s.state.value)
                assertFalse("Ping timeout disconnect must not be flagged as KickUser", disconnected.kicked)
            } finally {
                stateJob.cancel()
                sc.cancel()
            }
        }
    }

    @Test
    fun circuitDirectPingTimeoutResetsWhenCompletePingCheckArrives(): Unit = runBlocking {
        DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { peer ->
            peer.soTimeout = 1_500
            val sc = scope()
            val circuit = Circuit(
                scope = sc,
                remote = InetSocketAddress("127.0.0.1", peer.localPort),
                ackIntervalMs = 40L,
                pingIntervalMs = 80L,
                pingTimeoutMs = 100L,
                maxMissedPings = 3,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            val timeouts = CopyOnWriteArrayList<Int>()
            val timeoutJob = sc.launch(start = CoroutineStart.UNDISPATCHED) {
                circuit.pingTimeout.collect { timeouts += it }
            }
            circuit.start()
            try {
                // Receive first StartPingCheck and intentionally ignore it (missed = 1).
                val dp1 = DatagramPacket(ByteArray(2048), 2048)
                peer.receive(dp1)
                val p1 = PacketCodec.decode(dp1.data, dp1.length)
                assertEquals(Msg.StartPingCheck, p1.messageId)

                // Receive retry StartPingCheck and answer it with CompletePingCheck.
                val dp2 = DatagramPacket(ByteArray(2048), 2048)
                peer.receive(dp2)
                val p2 = PacketCodec.decode(dp2.data, dp2.length)
                assertEquals(Msg.StartPingCheck, p2.messageId)
                val pingId = p2.body[0].toInt() and 0xFF
                val pong = PacketCodec.encode(1, 0, Msg.CompletePingCheck, WireWriter().u8(pingId).toByteArray())
                val marker = PacketCodec.encode(2, 0, Msg.ChatFromSimulator, ByteArray(0))
                val markerSeen = sc.async(start = CoroutineStart.UNDISPATCHED) {
                    circuit.messages.awaitEvent(what = "post-pong marker") { it.id == Msg.ChatFromSimulator }
                }
                peer.send(DatagramPacket(pong, pong.size, dp2.socketAddress))
                peer.send(DatagramPacket(marker, marker.size, dp2.socketAddress))
                val _ = markerSeen.await()
                assertTrue("Expected lastPongAt to be recorded after CompletePingCheck", circuit.lastPongAt > 0L)
                assertEquals(0, circuit.unansweredPings)
                assertTrue("Should not emit pingTimeout after valid CompletePingCheck", timeouts.isEmpty())
            } finally {
                timeoutJob.cancel()
                circuit.close()
                sc.cancel()
            }
        }
    }

    // ---- 2 & 3. Background AgentPause (10s debounce), AgentResume & Periodic AgentUpdate ----

    @Test
    fun agentPauseDebouncesCancelsOnQuickReturnAndResumesImmediatelyAfterPause(): Unit = runBlocking {
        FakeSim("PauseSim").use { sim ->
            val sc = scope()
            val s = ViewerSession(
                http = noHttp,
                scope = sc,
                backgroundPauseDelayMs = 200L,
                agentUpdateIdleIntervalMs = 80L,
                agentUpdatePausedIntervalMs = 120L,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                s.connect(login(sim.socket.localPort, sim.agent))
                assertFalse(s.isAgentPaused.value)

                // 1) Brief background (< debounce window) followed by foreground return cancels timer: no AgentPause.
                s.setAppForeground(false)
                delay(70L)
                s.setAppForeground(true)
                delay(220L)
                assertFalse("Quick foreground return must cancel pending AgentPause", s.isAgentPaused.value)
                assertTrue("No AgentPause packet should be sent when timer was cancelled", sim.agentPauses.isEmpty())

                // 2) Stay backgrounded past debounce window -> AgentPause is sent with serial 1.
                s.setAppForeground(false)
                val _ = sim.awaitState(what = "AgentPause") { it.agentPauses.firstOrNull() }
                assertTrue(s.isAgentPaused.value)
                assertEquals(listOf(1), sim.agentPauses.toList())

                // 3) While paused, periodic AgentUpdate heartbeats AND chat delivery stay alive.
                val updatesBefore = sim.agentUpdates.size
                sim.awaitCondition(what = "two paused AgentUpdates") { it.agentUpdates.size >= updatesBefore + 2 }
                sim.inject(
                    Outgoing(
                        Msg.ChatFromSimulator,
                        WireWriter().str1("Friend").uuid(UUID.randomUUID()).uuid(UUID.randomUUID())
                            .u8(1).u8(1).u8(1).vec3(0f, 0f, 0f).str2("hello while paused").toByteArray(),
                        true,
                    ),
                )
                val _ = s.chat.awaitStateValue(what = "chat while paused") { it.firstOrNull { line -> line.text == "hello while paused" } }

                // 4) Returning to foreground immediately sends AgentResume (serial 2) + AgentUpdate.
                val updatesBeforeResume = sim.agentUpdates.size
                s.setAppForeground(true)
                assertFalse(s.isAgentPaused.value)
                val _ = sim.awaitState(what = "AgentResume") { it.agentResumes.firstOrNull() }
                assertEquals(listOf(2), sim.agentResumes.toList())
                sim.awaitCondition(what = "post-resume AgentUpdate") { it.agentUpdates.size > updatesBeforeResume }
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun agentPauseWireFormatMatchesSecondLifeTemplate() {
        val agent = UUID.randomUUID()
        val session = UUID.randomUUID()
        val pause = Messages.agentPause(agent, session, 7)
        val resume = Messages.agentResume(agent, session, 8)

        assertEquals(Msg.AgentPause, pause.id)
        assertTrue(pause.reliable)
        val pr = WireReader(pause.body)
        assertEquals(agent, pr.uuid())
        assertEquals(session, pr.uuid())
        assertEquals(7L, pr.u32())

        assertEquals(Msg.AgentResume, resume.id)
        assertTrue(resume.reliable)
        val rr = WireReader(resume.body)
        assertEquals(agent, rr.uuid())
        assertEquals(session, rr.uuid())
        assertEquals(8L, rr.u32())
    }

    // ---- 4. Resilient EventQueueGet Long-Polling --------------------------------------------

    @Test
    fun eventQueueSurvivesSocketReadTimeoutsAndPreservesAckAcrossOfflineRecovery(): Unit = runBlocking {
        val online = MutableStateFlow(true)
        val calls = AtomicInteger(0)
        val callSignal = TestSignal()
        val seenAcks = CopyOnWriteArrayList<Any?>()
        val events = CopyOnWriteArrayList<SimEvent>()

        val http = FakeHttp { _, body ->
            val parsed = Llsd.parseXml(body) as? Map<*, *>
            seenAcks += parsed?.get("ack")
            val n = calls.incrementAndGet()
            callSignal.signal()
            when (n) {
                1 -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("id" to 10, "events" to listOf(mapOf("message" to "FirstEvent", "body" to emptyMap<String, Any?>())))).toByteArray(),
                )

                2, 3, 4 -> throw SocketTimeoutException("Read timed out")

                5 -> {
                    online.value = false
                    throw IOException("Network dropped")
                }

                6 -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("id" to 11, "events" to listOf(mapOf("message" to "AfterTimeoutAndOffline", "body" to emptyMap<String, Any?>())))).toByteArray(),
                )

                else -> HttpResponse(410, ByteArray(0))
            }
        }

        val ackHistory = CopyOnWriteArrayList<Int>()
        val queue = EventQueue(
            http = http,
            url = "http://caps.test/eq",
            isOnline = online,
            maxTransientFailures = 4,
            baseBackoffMs = 5L,
            onAckUpdated = { ackHistory += it },
        )
        val sc = scope()
        try {
            val exitDeferred = sc.async { queue.run(sc, onEvent = { events += it }) }
            val _ = callSignal.awaitValue(what = "5th EQ call") { calls.get().takeIf { it >= 5 } }
            val _ = online.awaitState(what = "offline status") { !it }
            delay(50L)
            online.value = true

            val exit = withTimeout(5_000L) { exitDeferred.await() }
            assertEquals(EventQueueExit.GONE_404, exit)
            assertEquals(listOf("FirstEvent", "AfterTimeoutAndOffline"), events.map { it.message })
            assertEquals(listOf(10, 11), ackHistory.toList())
            // Ack 10 must be preserved across all 3 SocketTimeoutExceptions and the offline drop.
            assertEquals(10, seenAcks[1])
            assertEquals(10, seenAcks[2])
            assertEquals(10, seenAcks[3])
            assertEquals(10, seenAcks[4])
            assertEquals(10, seenAcks[5])
        } finally {
            sc.cancel()
        }
    }

    @Test
    fun rebindActiveTransportRestartsEventQueuePreservingLastAckWithoutRePostingSeed(): Unit = runBlocking {
        FakeSim("EqHandoverSim").use { sim ->
            val sc = scope()
            val seedFetches = AtomicInteger(0)
            val eqCalls = AtomicInteger(0)
            val eqSignal = TestSignal()
            val seenAcks = CopyOnWriteArrayList<Any?>()

            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = when {
                    url.endsWith("/seed") -> {
                        if (seedFetches.incrementAndGet() == 1) {
                            HttpResponse(200, Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/eq")).toByteArray())
                        } else {
                            HttpResponse(404, ByteArray(0))
                        }
                    }

                    url.endsWith("/eq") -> {
                        val parsed = Llsd.parseXml(body) as? Map<*, *>
                        seenAcks += parsed?.get("ack")
                        val n = eqCalls.incrementAndGet()
                        eqSignal.signal()
                        if (n == 1) {
                            HttpResponse(200, Llsd.toXml(mapOf("id" to 77, "events" to emptyList<Any>())).toByteArray())
                        } else {
                            awaitCancellation()
                        }
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val monitor = BasicNetworkMonitor(initialOnline = true)
            val recovery = ErrorRecoveryManager(monitor, sc)
            val s = ViewerSession(
                http = http,
                scope = sc,
                networkMonitor = monitor,
                errorRecoveryManager = recovery,
                eventQueueBaseBackoffMs = 5L,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                s.connect(login(sim.socket.localPort, sim.agent, "http://caps.test/seed"))
                val _ = eqSignal.awaitValue(what = "second EQ poll") { eqCalls.get().takeIf { it >= 2 } }

                // Handover rebind should cancel the hung poll #2 and immediately start poll #3 with ack=77.
                val callsBeforeRebind = eqCalls.get()
                assertTrue(s.rebindActiveTransport())
                val _ = eqSignal.awaitValue(what = "rebound EQ poll") { eqCalls.get().takeIf { it > callsBeforeRebind } }
                assertEquals(1, seedFetches.get())
                assertEquals(77, seenAcks.last())
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }

    // ---- 5. AutoReconnectController Backoff, Offline Wait, Handover Wakeup & Cancel ----------

    @Test
    fun autoReconnectControllerAppliesBoundedExponentialBackoffAndSucceeds(): Unit = runBlocking {
        val sc = scope()
        val monitor = BasicNetworkMonitor(initialOnline = true)
        val controller = AutoReconnectController(
            scope = sc,
            networkMonitor = monitor,
            maxAttempts = 5,
            baseDelayMs = 20L,
            maxDelayMs = 60L,
        )
        assertEquals(20L, controller.computeBackoffMs(1))
        assertEquals(40L, controller.computeBackoffMs(2))
        assertEquals(60L, controller.computeBackoffMs(3))
        assertEquals(60L, controller.computeBackoffMs(4))

        val observedStates = CopyOnWriteArrayList<AutoReconnectState>()
        val startedAttempts = CopyOnWriteArrayList<Int>()
        val stateJob = sc.launch(start = CoroutineStart.UNDISPATCHED) {
            controller.state.collect { observedStates += it }
        }
        val attempts = AtomicInteger(0)
        val attemptSignal = TestSignal()
        try {
            assertTrue(
                controller.start(
                    shouldContinue = { true },
                    onAttemptStarting = { attempt, _ -> startedAttempts += attempt },
                    attemptReconnect = { attempt ->
                        attempts.set(attempt)
                        attemptSignal.signal()
                        delay(15L)
                        if (attempt < 3) ReconnectAttemptResult.RETRY else ReconnectAttemptResult.CONNECTED
                    },
                ),
            )
            val _ = attemptSignal.awaitValue(what = "3rd reconnect attempt") { attempts.get().takeIf { it == 3 } }
            val _ = controller.state.awaitState(what = "Idle after reconnect") { it == AutoReconnectState.Idle }
            assertEquals(listOf(1, 2, 3), startedAttempts.toList())
            assertTrue(observedStates.any { it is AutoReconnectState.Scheduled && it.attempt == 1 && it.delayMs == 20L })
            assertTrue(observedStates.any { it is AutoReconnectState.Scheduled && it.attempt == 2 && it.delayMs == 40L })
            assertTrue(observedStates.any { it is AutoReconnectState.Attempting && it.attempt == 3 })
        } finally {
            stateJob.cancel()
            controller.cancel()
            sc.cancel()
        }
    }

    @Test
    fun autoReconnectControllerWaitsOfflineAndWakesImmediatelyOnNetworkHandover(): Unit = runBlocking {
        val sc = scope()
        val monitor = BasicNetworkMonitor(initialOnline = false)
        val controller = AutoReconnectController(
            scope = sc,
            networkMonitor = monitor,
            maxAttempts = 3,
            baseDelayMs = 5_000L,
            maxDelayMs = 10_000L,
        )
        val attempts = AtomicInteger(0)
        val attemptSignal = TestSignal()
        try {
            controller.start(
                shouldContinue = { true },
                attemptReconnect = {
                    attempts.incrementAndGet()
                    attemptSignal.signal()
                    ReconnectAttemptResult.CONNECTED
                },
            )
            val _ = controller.state.awaitStateValue(what = "WaitingForNetwork") { it as? AutoReconnectState.WaitingForNetwork }
            assertEquals(0, attempts.get())

            // Bring network online -> enters Scheduled(5000ms), then handover wakes it immediately.
            monitor.setOnlineStatus(true)
            val _ = controller.state.awaitStateValue(what = "Scheduled") { it as? AutoReconnectState.Scheduled }
            val t0 = System.currentTimeMillis()
            monitor.notifyNetworkHandover()
            val _ = attemptSignal.awaitValue(timeoutMs = 2_000L, what = "handover wakeup attempt") { attempts.get().takeIf { it == 1 } }
            val elapsed = System.currentTimeMillis() - t0
            assertTrue("Network handover should wake backoff immediately, took ${elapsed}ms", elapsed < 1_500L)
            val _ = controller.state.awaitState(what = "Idle after handover") { it == AutoReconnectState.Idle }
        } finally {
            controller.cancel()
            sc.cancel()
        }
    }

    @Test
    fun autoReconnectControllerStopsOnAbortAndExhaustion(): Unit = runBlocking {
        val sc = scope()
        val monitor = BasicNetworkMonitor(initialOnline = true)
        val controller = AutoReconnectController(
            scope = sc,
            networkMonitor = monitor,
            maxAttempts = 3,
            baseDelayMs = 5L,
            maxDelayMs = 10L,
        )
        try {
            // 1) Exhaustion after 3 failed attempts.
            val exhaustedCount = CompletableDeferred<Int>()
            assertTrue(
                controller.start(
                    shouldContinue = { true },
                    attemptReconnect = { ReconnectAttemptResult.RETRY },
                    onExhausted = { exhaustedCount.complete(it) },
                ),
            )
            val _ = controller.state.awaitStateValue(what = "Exhausted") { it as? AutoReconnectState.Exhausted }
            assertEquals(3, withTimeout(5_000L) { exhaustedCount.await() })

            // 2) Immediate abort (e.g. MFA required or auth rejected) returns to Idle without retrying.
            val abortAttempts = AtomicInteger(0)
            val abortSignal = TestSignal()
            // Restarting immediately after Exhausted must be accepted, not
            // dropped because the exhausted job has not finished unwinding.
            assertTrue(
                controller.start(
                    shouldContinue = { true },
                    attemptReconnect = {
                        abortAttempts.incrementAndGet()
                        abortSignal.signal()
                        ReconnectAttemptResult.ABORT
                    },
                ),
            )
            val _ = abortSignal.awaitValue(what = "abort attempt") { abortAttempts.get().takeIf { it == 1 } }
            val _ = controller.state.awaitState(what = "Idle after abort") { it == AutoReconnectState.Idle }
            assertEquals(1, abortAttempts.get())
        } finally {
            controller.cancel()
            sc.cancel()
        }
    }
}
