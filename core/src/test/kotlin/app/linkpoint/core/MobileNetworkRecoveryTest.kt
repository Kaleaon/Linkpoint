package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.TeleportPhase
import app.linkpoint.core.model.ViewerNotice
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
import app.linkpoint.core.net.NetworkMonitor
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.SimEvent
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.voice.IceServerConfig
import app.linkpoint.core.voice.VoiceAvailability
import app.linkpoint.core.voice.VoiceDataChannel
import app.linkpoint.core.voice.VoiceDataChannelListener
import app.linkpoint.core.voice.VoiceEngine
import app.linkpoint.core.voice.VoicePeerConnection
import app.linkpoint.core.voice.VoicePeerListener
import app.linkpoint.core.voice.VoiceSessionState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Unit tests for mobile network handover, in-place UDP socket rebinding, supervised EventQueue
 * recovery, bounded watchdog reconnection, coroutine-cancellable HTTP, and teleport deadline/epoch guards.
 */
class MobileNetworkRecoveryTest {
    private val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }

    private fun login(
        port: Int,
        agent: UUID,
        seed: String = "",
    ) = LoginResult(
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

    // ---- NetworkMonitor handover counter -----------------------------------------------------

    @Test
    fun networkMonitorIncrementsGenerationOnRestoreAndSeamlessHandover() {
        val monitor = BasicNetworkMonitor(initialOnline = true)
        assertEquals(0L, monitor.networkGeneration.value)

        // Seamless Wi-Fi -> Cellular handover while remaining online.
        monitor.notifyNetworkHandover()
        assertEquals(1L, monitor.networkGeneration.value)

        // Going offline does not increment generation; coming back online does.
        monitor.setOnlineStatus(false)
        assertFalse(monitor.isOnline.value)
        assertEquals(1L, monitor.networkGeneration.value)

        monitor.setOnlineStatus(true)
        assertTrue(monitor.isOnline.value)
        assertEquals(2L, monitor.networkGeneration.value)
    }

    // ---- Circuit in-place UDP socket rebinding ----------------------------------------------

    @Test
    fun circuitRebindReplacesSocketInPlacePreservesSequenceAndRetransmitsUnackedPackets(): Unit = runBlocking {
        val peer = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        peer.soTimeout = 3_000
        val sc = scope()
        val circuit =
            Circuit(
                sc,
                InetSocketAddress("127.0.0.1", peer.localPort),
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
        circuit.start()
        try {
            val portBefore = circuit.localPort
            assertTrue("Expected bound port before rebind", portBefore > 0)

            // Send a reliable packet so it sits in pending (peer has not ACKed it yet).
            val reliablePayload =
                Outgoing(
                    Msg.CompleteAgentMovement,
                    WireWriter()
                        .uuid(UUID.randomUUID())
                        .uuid(UUID.randomUUID())
                        .u32(99)
                        .toByteArray(),
                    reliable = true,
                )
            circuit.send(reliablePayload)

            val firstDatagram = DatagramPacket(ByteArray(2048), 2048)
            peer.receive(firstDatagram)
            val firstDecoded = PacketCodec.decode(firstDatagram.data, firstDatagram.length)
            assertEquals(Msg.CompleteAgentMovement, firstDecoded.messageId)
            val seqBefore = firstDecoded.sequence

            // Rebind UDP socket in-place.
            assertTrue("rebind() should succeed", circuit.rebind())
            val portAfter = circuit.localPort
            assertTrue("Expected bound port after rebind", portAfter > 0)
            assertNotEquals("Rebind must allocate a fresh local UDP socket", portBefore, portAfter)

            // Pending reliable packet must be retransmitted immediately from the new socket port,
            // keeping the exact same sequence number.
            val secondDatagram = DatagramPacket(ByteArray(2048), 2048)
            peer.receive(secondDatagram)
            assertEquals("Retransmit should originate from the rebound socket port", portAfter, secondDatagram.port)
            val secondDecoded = PacketCodec.decode(secondDatagram.data, secondDatagram.length)
            assertEquals(seqBefore, secondDecoded.sequence)
            assertEquals(Msg.CompleteAgentMovement, secondDecoded.messageId)

            // Next packet continues monotonic sequence numbering without reset.
            circuit.send(Messages.startPingCheck(pingId = 8, oldestUnacked = 0))
            val thirdDatagram = DatagramPacket(ByteArray(2048), 2048)
            peer.receive(thirdDatagram)
            val thirdDecoded = PacketCodec.decode(thirdDatagram.data, thirdDatagram.length)
            assertEquals(seqBefore + 1, thirdDecoded.sequence)
        } finally {
            circuit.close()
            peer.close()
            sc.cancel()
        }
    }

    // ---- EventQueue supervision: offline pause, held-poll resilience, 15 retries, 404 exit ---

    @Test
    fun eventQueuePausesOfflineHandlesHeldPoll502AndExitsCleanlyOn404(): Unit = runBlocking {
        val online = MutableStateFlow(false)
        val calls = AtomicInteger(0)
        val seenAcks = CopyOnWriteArrayList<Any?>()
        val events = CopyOnWriteArrayList<SimEvent>()

        val http =
            FakeHttp { _, body ->
                val parsed = Llsd.parseXml(body) as? Map<*, *>
                seenAcks += parsed?.get("ack")
                when (calls.incrementAndGet()) {
                    1 -> {
                        HttpResponse(
                            200,
                            Llsd
                                .toXml(
                                    mapOf(
                                        "id" to 42,
                                        "events" to
                                            listOf(mapOf("message" to "PingEvent", "body" to mapOf("v" to 1))),
                                    ),
                                ).toByteArray(),
                        )
                    }

                    2 -> {
                        HttpResponse(502, ByteArray(0))
                    }

                    // held poll timeout/gateway reset
                    3 -> {
                        HttpResponse(504, ByteArray(0))
                    }

                    // gateway timeout
                    4 -> {
                        HttpResponse(
                            200,
                            Llsd
                                .toXml(
                                    mapOf(
                                        "id" to 43,
                                        "events" to
                                            listOf(mapOf("message" to "After502", "body" to mapOf("v" to 2))),
                                    ),
                                ).toByteArray(),
                        )
                    }

                    else -> {
                        HttpResponse(404, ByteArray(0))
                    } // stale capability
                }
            }

        val queue =
            EventQueue(
                http = http,
                url = "http://caps.test/eq",
                isOnline = online,
                maxTransientFailures = 15,
                baseBackoffMs = 5L,
            )

        val sc = scope()
        try {
            val exitDeferred =
                sc.async {
                    queue.run(sc, onEvent = { events += it })
                }

            // While offline, no poll should fire.
            delay(120)
            assertEquals(0, calls.get())

            // Restore connectivity -> queue runs through 200 -> 502 -> 504 -> 200 -> 404.
            online.value = true
            val exit = withTimeout(5_000) { exitDeferred.await() }
            assertEquals(EventQueueExit.GONE_404, exit)
            assertEquals(listOf("PingEvent", "After502"), events.map { it.message })
            // Ack 42 must be preserved across 502/504 held-poll retries.
            assertEquals(42, seenAcks[1])
            assertEquals(42, seenAcks[2])
            assertEquals(42, seenAcks[3])
        } finally {
            sc.cancel()
        }
    }

    @Test
    fun eventQueueToleratesUpTo15TransientFailuresBeforeExiting(): Unit = runBlocking {
        val calls = AtomicInteger(0)
        val http =
            FakeHttp { _, _ ->
                calls.incrementAndGet()
                throw IOException("network unreachable")
            }
        val queue =
            EventQueue(
                http = http,
                url = "http://caps.test/eq",
                maxTransientFailures = 15,
                baseBackoffMs = 1L,
            )
        val sc = scope()
        try {
            val exit = withTimeout(5_000) { queue.run(sc, onEvent = {}) }
            assertEquals(EventQueueExit.MAX_FAILURES, exit)
            assertEquals(15, calls.get())
        } finally {
            sc.cancel()
        }
    }

    @Test
    fun eventQueueReportsPollSuccessAndTransientFailures(): Unit = runBlocking {
        val calls = AtomicInteger(0)
        val successes = AtomicInteger(0)
        val failureCounts = CopyOnWriteArrayList<Int>()
        val http =
            FakeHttp { _, _ ->
                when (calls.incrementAndGet()) {
                    1 -> HttpResponse(500, ByteArray(0))
                    2 -> HttpResponse(200, Llsd.toXml(mapOf("id" to 1, "events" to emptyList<Any>())).toByteArray())
                    else -> HttpResponse(404, ByteArray(0))
                }
            }
        val queue = EventQueue(http = http, url = "http://caps.test/eq", baseBackoffMs = 1L)
        val sc = scope()
        try {
            val exit =
                withTimeout(5_000) {
                    queue.run(
                        sc,
                        onEvent = {},
                        onPollSuccess = { successes.incrementAndGet() },
                        onTransientFailure = { failures, _ -> failureCounts += failures },
                    )
                }
            assertEquals(EventQueueExit.GONE_404, exit)
            assertEquals(1, successes.get())
            assertEquals(listOf(1), failureCounts.toList())
        } finally {
            sc.cancel()
        }
    }

    // ---- ViewerSession EventQueue 404 seed refresh & handover rebind -------------------------

    @Test
    fun viewerSessionRefreshesSeedCapabilityAfterEventQueue404(): Unit = runBlocking {
        FakeSim("RefreshSim").use { sim ->
            val sc = scope()
            val seedFetches = AtomicInteger(0)
            val eqCalls = AtomicInteger(0)
            val delivered = CompletableDeferred<String>()

            val http =
                FakeHttp { url, _ ->
                    when {
                        url.endsWith("/seed") -> {
                            val n = seedFetches.incrementAndGet()
                            HttpResponse(
                                200,
                                Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/eq/$n")).toByteArray(),
                            )
                        }

                        url.endsWith("/eq/1") -> {
                            eqCalls.incrementAndGet()
                            HttpResponse(404, ByteArray(0)) // stale EQ forces seed refresh
                        }

                        url.contains("/eq/") -> {
                            val n = eqCalls.incrementAndGet()
                            if (delivered.complete("SeedRefreshed")) {
                                HttpResponse(
                                    200,
                                    Llsd
                                        .toXml(
                                            mapOf(
                                                "id" to 1,
                                                "events" to
                                                    listOf(
                                                        mapOf(
                                                            "message" to "AgentGroupDataUpdate",
                                                            "body" to mapOf("GroupData" to emptyList<Any>()),
                                                        ),
                                                    ),
                                            ),
                                        ).toByteArray(),
                                )
                            } else {
                                awaitCancellation()
                            }
                        }

                        else -> {
                            HttpResponse(404, ByteArray(0))
                        }
                    }
                }

            val monitor = BasicNetworkMonitor(initialOnline = true)
            val recovery = ErrorRecoveryManager(monitor, sc)
            val s =
                ViewerSession(
                    http = http,
                    scope = sc,
                    networkMonitor = monitor,
                    errorRecoveryManager = recovery,
                    eventQueueBaseBackoffMs = 5L,
                    endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                )
            try {
                s.connect(login(sim.socket.localPort, sim.agent, "http://caps.test/seed"))
                val _ = withTimeout(8_000) { delivered.await() }
                assertTrue("Expected seed capability to be refreshed after 404", seedFetches.get() >= 2)
                assertEquals(ConnectionState.CONNECTED, s.state.value)
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun rebindActiveTransportPreservesSceneAndChatWhileResumingUdpFlow(): Unit = runBlocking {
        FakeSim("HandoverSim").use { sim ->
            val sc = scope()
            val monitor = BasicNetworkMonitor(initialOnline = true)
            val recovery = ErrorRecoveryManager(monitor, sc)
            val s =
                ViewerSession(
                    http = noHttp,
                    scope = sc,
                    networkMonitor = monitor,
                    errorRecoveryManager = recovery,
                    reconnectProbeMs = 300L,
                    endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                )
            try {
                s.connect(login(sim.socket.localPort, sim.agent))
                val _ = s.region.awaitState(timeoutMs = 8_000) { it?.name == "HandoverSim" }

                // Seed chat history before handover.
                s.sendChat("before handover")
                val _ = sim.awaitChat(timeoutMs = 8_000) { it == "before handover" }
                val chatCountBefore = s.chat.value.size
                val portBefore = s.currentCircuit!!.localPort

                // Perform transport rebind (simulating Wi-Fi -> Cellular switch).
                val rebound = s.rebindActiveTransport()
                assertTrue("Expected rebindActiveTransport() to succeed against FakeSim", rebound)
                assertEquals(ConnectionState.CONNECTED, s.state.value)
                assertNotEquals(portBefore, s.currentCircuit!!.localPort)
                assertTrue("Chat history must be preserved across handover", s.chat.value.size >= chatCountBefore)

                // Verify new packets still reach the simulator after rebind.
                s.sendChat("after handover")
                val _ = sim.awaitChat(timeoutMs = 8_000) { it == "after handover" }
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }

    // ---- Watchdog bounded RECONNECTING recovery ----------------------------------------------

    @Test
    fun watchdogHoldsReconnectingAndDisconnectsCleanlyWhenRetriesExhaust(): Unit = runBlocking {
        val sim = FakeSim("SilentSim")
        val sc = scope()
        val monitor = BasicNetworkMonitor(initialOnline = true)
        val recovery = ErrorRecoveryManager(monitor, sc)
        val s =
            ViewerSession(
                http = noHttp,
                scope = sc,
                silenceTimeoutMs = 350L,
                watchdogIntervalMs = 80L,
                networkMonitor = monitor,
                errorRecoveryManager = recovery,
                reconnectProbeMs = 150L,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
        val notices = s.notices.recordIn(sc)
        val sawReconnecting = AtomicInteger(0)
        val stateCollector =
            sc.launch(start = CoroutineStart.UNDISPATCHED) {
                s.state.collect { if (it == ConnectionState.RECONNECTING) sawReconnecting.incrementAndGet() }
            }
        try {
            s.connect(login(sim.socket.localPort, sim.agent))
            sim.close() // simulator disappears permanently

            // Must enter RECONNECTING first, then cleanly disconnect after bounded retries exhaust.
            val disconnected =
                notices.awaitStateValue(timeoutMs = 15_000) {
                    it.filterIsInstance<ViewerNotice.Disconnected>().firstOrNull()
                }
            assertTrue("Expected RECONNECTING state before teardown", sawReconnecting.get() >= 1)
            // The notice is emitted before teardown flips the state, so its delivery does
            // not imply DISCONNECTED is visible yet; await the terminal state.
            val _ = s.state.awaitState(timeoutMs = 5_000) { it == ConnectionState.DISCONNECTED }
            assertEquals(ConnectionState.DISCONNECTED, s.state.value)
            assertTrue(disconnected.reason, disconnected.reason.contains("stopped responding"))
        } finally {
            stateCollector.cancel()
            sc.cancel()
        }
    }

    // ---- ErrorRecoveryManager redaction ------------------------------------------------------

    @Test
    fun errorRecoveryManagerRedactsCapabilityUrlsAndSessionIds() {
        val sanitized =
            ErrorRecoveryManager.sanitizeMap(
                mapOf(
                    "seed_capability" to "https://sim.example.com/cap/secret-uuid-1234",
                    "session_id" to "11111111-2222-3333-4444-555555555555",
                    "circuit_code" to "987654",
                    "region" to "Sandcastle",
                ),
            )
        assertEquals("[REDACTED]", sanitized["seed_capability"])
        assertEquals("[REDACTED]", sanitized["session_id"])
        assertEquals("[REDACTED]", sanitized["circuit_code"])
        assertEquals("Sandcastle", sanitized["region"])
    }

    // ---- Teleport deadline & late-packet epoch guard -----------------------------------------

    @Test
    fun teleportDeadlineFailsUnansweredTeleportAndLatePacketsDoNotReopenCancelledSheet(): Unit = runBlocking {
        FakeSim("OriginSim").use { sim ->
            val sc = scope()
            val s =
                ViewerSession(
                    http = noHttp,
                    scope = sc,
                    teleportTimeoutMs = 300L,
                    endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                )
            try {
                s.connect(login(sim.socket.localPort, sim.agent))
                val _ = s.region.awaitState(timeoutMs = 8_000) { it?.name == "OriginSim" }

                // 1) Unanswered teleport must fail automatically when teleportTimeoutMs expires.
                s.teleportHome()
                assertNotNull(s.teleportSession.value)
                val _ = s.teleportSession.awaitState(timeoutMs = 3_000) { it?.phase == TeleportPhase.FAILED }
                assertTrue(
                    s.teleportSession.value!!
                        .error
                        .orEmpty()
                        .contains("timed out", ignoreCase = true),
                )

                // 2) Cancel a teleport and ensure late simulator packets cannot reopen the modal.
                s.teleportHome()
                assertNotNull(s.teleportSession.value)
                s.cancelTeleportSession()
                assertNull(s.teleportSession.value)

                // Inject late TeleportStart, TeleportProgress, and TeleportFailed packets from the simulator.
                sim.inject(Outgoing(Msg.TeleportStart, WireWriter().u32(0).toByteArray(), true))
                sim.inject(
                    Outgoing(
                        Msg.TeleportProgress,
                        WireWriter()
                            .uuid(sim.agent)
                            .u32(0)
                            .str1("Contacting region")
                            .toByteArray(),
                        true,
                    ),
                )
                sim.inject(
                    Outgoing(
                        Msg.TeleportFailed,
                        WireWriter()
                            .uuid(sim.agent)
                            .str1("Late failure")
                            .u8(0)
                            .toByteArray(),
                        true,
                    ),
                )
                delay(250)
                assertNull(
                    "Late teleport packets must not reopen a cancelled TeleportSession",
                    s.teleportSession.value,
                )
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }

    // ---- UrlConnectionHttp coroutine cancellation --------------------------------------------

    @Test
    fun urlConnectionHttpAbortsSlowRequestImmediatelyOnCoroutineCancellation(): Unit = runBlocking {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val accepted = CompletableDeferred<Unit>()
            val releaseServer = CompletableDeferred<Unit>()
            val serverJob =
                launch(Dispatchers.IO) {
                    try {
                        server.accept().use { sock ->
                            accepted.complete(Unit)
                            sock.getInputStream().read(ByteArray(1024))
                            releaseServer.await()
                        }
                    } catch (_: Throwable) {
                    }
                }

            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val reqJob =
                launch(Dispatchers.IO) {
                    http.get("http://127.0.0.1:${server.localPort}/hang", timeoutMs = 15_000)
                }

            withTimeout(3_000) { accepted.await() }
            withTimeout(3_000) { reqJob.cancelAndJoin() }
            assertTrue("Expected cancelled UrlConnectionHttp job to be cancelled", reqJob.isCancelled)
            assertFalse(
                "Expected cancellation to finish while server still holds socket open",
                releaseServer.isCompleted,
            )
            releaseServer.complete(Unit)
            serverJob.cancel()
        }
    }

    // ---- LoginClient overall timeout wraps TimeoutCancellationException as IOException -------

    @Test
    fun loginClientTimeoutThrowsIoExceptionInsteadOfCancellationException(): Unit = runBlocking {
        val hangingHttp =
            object : Http {
                override suspend fun get(
                    url: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse {
                    delay(10_000)
                    return HttpResponse(200, ByteArray(0))
                }

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse {
                    delay(10_000)
                    return HttpResponse(200, ByteArray(0))
                }
            }
        val req =
            LoginRequest(
                grid = Grid.LOCAL,
                username = "Test Resident",
                password = "secret",
                deviceId = "test-device",
                tosAccepted = true,
            )
        try {
            LoginClient.login(hangingHttp, req, stepTimeoutMs = 5_000, overallTimeoutMs = 150L)
            fail("Expected IOException on login timeout")
        } catch (e: IOException) {
            assertTrue(
                "Expected timeout message, got: ${e.message}",
                e.message.orEmpty().contains("timed out", ignoreCase = true),
            )
        }
    }

    // ---- cancelConnection during logout must not tear down a subsequent session --------------

    @Test
    fun cancelConnectionAbortsPendingLogoutWithoutTearingDownNextSession(): Unit = runBlocking {
        FakeSim("SessionOne").use { sim1 ->
            FakeSim("SessionTwo").use { sim2 ->
                val sc = scope()
                val s =
                    ViewerSession(
                        http = noHttp,
                        scope = sc,
                        endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                    )
                try {
                    s.connect(login(sim1.socket.localPort, sim1.agent))
                    assertEquals(ConnectionState.CONNECTED, s.state.value)

                    // Start logout in background, then immediately cancel it before LogoutReply arrives.
                    sim1.suppressLogoutReply = true
                    val logoutJob = sc.launch { s.logout() }
                    val _ = s.state.awaitState(timeoutMs = 2_000) { it == ConnectionState.LOGGING_OUT }
                    s.cancelConnection()
                    assertEquals(ConnectionState.DISCONNECTED, s.state.value)

                    // Reconnect to a new session immediately and verify the cancelled logout does not tear it down.
                    s.connect(login(sim2.socket.localPort, sim2.agent))
                    assertEquals(ConnectionState.CONNECTED, s.state.value)
                    logoutJob.join()
                    assertEquals(ConnectionState.CONNECTED, s.state.value)
                } finally {
                    s.cancelConnection()
                    sc.cancel()
                }
            }
        }
    }

    // ---- Single-use seed capability, permanent 4xx fast-fail, and rebind escalation ----------

    @Test
    fun rebindActiveTransportDoesNotRePostConsumedSeedCapability(): Unit = runBlocking {
        FakeSim("AgniHandoverSim").use { sim ->
            val sc = scope()
            val seedFetches = AtomicInteger(0)
            val http =
                FakeHttp { url, _ ->
                    when {
                        url.endsWith("/seed") -> {
                            if (seedFetches.incrementAndGet() == 1) {
                                HttpResponse(
                                    200,
                                    Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/eq")).toByteArray(),
                                )
                            } else {
                                // Second Life Agni: single-use seed returns HTTP 404 on any second POST.
                                HttpResponse(404, ByteArray(0))
                            }
                        }

                        url.endsWith("/eq") -> {
                            awaitCancellation()
                        }

                        else -> {
                            HttpResponse(404, ByteArray(0))
                        }
                    }
                }
            val monitor = BasicNetworkMonitor(initialOnline = true)
            val recovery = ErrorRecoveryManager(monitor, sc)
            val s =
                ViewerSession(
                    http = http,
                    scope = sc,
                    networkMonitor = monitor,
                    errorRecoveryManager = recovery,
                    reconnectProbeMs = 200L,
                    endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                )
            try {
                s.connect(login(sim.socket.localPort, sim.agent, "http://caps.test/seed"))
                val _ = s.capabilities.awaitStateValue(timeoutMs = 8_000) { it["EventQueueGet"] }
                assertEquals(1, seedFetches.get())

                // Simulate multiple network handovers / rebinds.
                assertTrue(s.rebindActiveTransport())
                assertTrue(s.rebindActiveTransport())
                delay(150)

                assertEquals("Consumed seed_capability must not be re-POSTed on rebind", 1, seedFetches.get())
                assertNull("Expected no activeError on handover rebind", recovery.activeError.value)
                assertTrue(
                    "Expected no CAPS_FETCH tasks queued during rebind",
                    recovery.telemetryLogs.value.none { it.code.startsWith("CAPS_FETCH") },
                )
                assertEquals(ConnectionState.CONNECTED, s.state.value)
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun extEnvironmentHttp404FailsFastWithoutRetriesOrActiveError(): Unit = runBlocking {
        FakeSim("Env404Sim").use { sim ->
            val sc = scope()
            val envFetches = AtomicInteger(0)
            val http =
                FakeHttp { url, _ ->
                    when {
                        url.endsWith("/seed") -> {
                            HttpResponse(
                                200,
                                Llsd
                                    .toXml(
                                        mapOf(
                                            "EventQueueGet" to "http://caps.test/eq",
                                            "ExtEnvironment" to "http://caps.test/env",
                                        ),
                                    ).toByteArray(),
                            )
                        }

                        url.startsWith("http://caps.test/env") -> {
                            envFetches.incrementAndGet()
                            HttpResponse(404, ByteArray(0))
                        }

                        url.endsWith("/eq") -> {
                            awaitCancellation()
                        }

                        else -> {
                            HttpResponse(404, ByteArray(0))
                        }
                    }
                }
            val monitor = BasicNetworkMonitor(initialOnline = true)
            val recovery = ErrorRecoveryManager(monitor, sc)
            val s =
                ViewerSession(
                    http = http,
                    scope = sc,
                    networkMonitor = monitor,
                    errorRecoveryManager = recovery,
                    endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                )
            try {
                s.connect(login(sim.socket.localPort, sim.agent, "http://caps.test/seed"))
                val _ =
                    recovery.telemetryLogs.awaitStateValue(timeoutMs = 8_000) {
                        it.firstOrNull { entry -> entry.code == "ENV_FETCH_GONE" }
                    }
                delay(200)
                assertEquals("ExtEnvironment HTTP 404 must not be retried", 1, envFetches.get())
                assertNull("ExtEnvironment HTTP 404 must not set activeError", recovery.activeError.value)
                assertTrue(
                    "Expected no ENV_FETCH_EXHAUSTED telemetry",
                    recovery.telemetryLogs.value.none { it.code == "ENV_FETCH_EXHAUSTED" },
                )
                assertEquals(ConnectionState.CONNECTED, s.state.value)
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun eventQueue404WithConsumedSeed404EscalatesCleanlyToDisconnectWithoutCapsRetryStorm(): Unit = runBlocking {
        FakeSim("ExpiredCapsSim").use { sim ->
            val sc = scope()
            val seedFetches = AtomicInteger(0)
            val http =
                FakeHttp { url, _ ->
                    when {
                        url.endsWith("/seed") -> {
                            if (seedFetches.incrementAndGet() == 1) {
                                HttpResponse(
                                    200,
                                    Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/eq")).toByteArray(),
                                )
                            } else {
                                HttpResponse(404, ByteArray(0))
                            }
                        }

                        url.endsWith("/eq") -> {
                            HttpResponse(404, ByteArray(0))
                        }

                        else -> {
                            HttpResponse(404, ByteArray(0))
                        }
                    }
                }
            val monitor = BasicNetworkMonitor(initialOnline = true)
            val recovery = ErrorRecoveryManager(monitor, sc)
            val s =
                ViewerSession(
                    http = http,
                    scope = sc,
                    networkMonitor = monitor,
                    errorRecoveryManager = recovery,
                    eventQueueBaseBackoffMs = 5L,
                    endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                )
            val notices = s.notices.recordIn(sc)
            try {
                s.connect(login(sim.socket.localPort, sim.agent, "http://caps.test/seed"))
                val disconnected =
                    notices.awaitStateValue(timeoutMs = 5_000) {
                        it.filterIsInstance<ViewerNotice.Disconnected>().firstOrNull()
                    }
                val _ = s.state.awaitState(timeoutMs = 5_000) { it == ConnectionState.DISCONNECTED }
                assertTrue(disconnected.reason, disconnected.reason.contains("expired", ignoreCase = true))
                assertEquals(
                    "Seed should only be fetched initially and probed once after EQ 404",
                    2,
                    seedFetches.get(),
                )
                assertNull("Expired session escalation must not set activeError", recovery.activeError.value)
                assertTrue(
                    "Must not spam CAPS_FETCH_EXHAUSTED on HTTP 404",
                    recovery.telemetryLogs.value.none { it.code == "CAPS_FETCH_EXHAUSTED" },
                )
            } finally {
                s.cancelConnection()
                sc.cancel()
            }
        }
    }

    @Test
    fun watchdogRebindFailureAgainstSilentSimDoesNotRepostSeedOrEmitCircuitRequestError(): Unit = runBlocking {
        val sim = FakeSim("SilentAgniSim")
        val sc = scope()
        val seedFetches = AtomicInteger(0)
        val http =
            FakeHttp { url, _ ->
                when {
                    url.endsWith("/seed") -> {
                        if (seedFetches.incrementAndGet() == 1) {
                            HttpResponse(
                                200,
                                Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/eq")).toByteArray(),
                            )
                        } else {
                            HttpResponse(404, ByteArray(0))
                        }
                    }

                    url.endsWith("/eq") -> {
                        awaitCancellation()
                    }

                    else -> {
                        HttpResponse(404, ByteArray(0))
                    }
                }
            }
        val monitor = BasicNetworkMonitor(initialOnline = true)
        val recovery = ErrorRecoveryManager(monitor, sc)
        val s =
            ViewerSession(
                http = http,
                scope = sc,
                silenceTimeoutMs = 300L,
                watchdogIntervalMs = 80L,
                networkMonitor = monitor,
                errorRecoveryManager = recovery,
                reconnectProbeMs = 120L,
                circuitFactory = { scope, host, port ->
                    Circuit(
                        scope,
                        InetSocketAddress(InetAddress.getByName(host), port),
                        resendIntervalMs = 40L,
                        maxResends = 2,
                        ackIntervalMs = 20L,
                        endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                    )
                },
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
        val notices = s.notices.recordIn(sc)
        try {
            s.connect(login(sim.socket.localPort, sim.agent, "http://caps.test/seed"))
            val _ = s.capabilities.awaitStateValue(timeoutMs = 8_000) { it["EventQueueGet"] }
            sim.close()

            val _ =
                notices.awaitStateValue(timeoutMs = 12_000) {
                    it.filterIsInstance<ViewerNotice.Disconnected>().firstOrNull()
                }
            val _ = s.state.awaitState(timeoutMs = 5_000) { it == ConnectionState.DISCONNECTED }
            assertEquals("Watchdog rebind must never re-POST consumed seed_capability", 1, seedFetches.get())
            assertNull("Watchdog escalation to full reconnect must not set activeError", recovery.activeError.value)
            assertTrue(
                "Must not emit spurious circuit-request errors during rebind: ${notices.value}",
                notices.value.filterIsInstance<ViewerNotice.Error>().none { it.text.contains("circuit request") },
            )
            assertTrue(
                "Must not trigger CAPS_FETCH_EXHAUSTED during rebind",
                recovery.telemetryLogs.value.none { it.code == "CAPS_FETCH_EXHAUSTED" },
            )
        } finally {
            s.cancelConnection()
            sc.cancel()
        }
    }

    @Test
    fun probeOrReconnectAfterHandoverEscalatesCleanlyWhenSimulatorDropsCircuit(): Unit = runBlocking {
        val sim = FakeSim("HandoverDropSim")
        val sc = scope()
        val seedFetches = AtomicInteger(0)
        val http =
            FakeHttp { url, _ ->
                when {
                    url.endsWith("/seed") -> {
                        if (seedFetches.incrementAndGet() == 1) {
                            HttpResponse(
                                200,
                                Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/eq")).toByteArray(),
                            )
                        } else {
                            HttpResponse(404, ByteArray(0))
                        }
                    }

                    url.endsWith("/eq") -> {
                        awaitCancellation()
                    }

                    else -> {
                        HttpResponse(404, ByteArray(0))
                    }
                }
            }
        val monitor = BasicNetworkMonitor(initialOnline = true)
        val recovery = ErrorRecoveryManager(monitor, sc)
        val s =
            ViewerSession(
                http = http,
                scope = sc,
                networkMonitor = monitor,
                errorRecoveryManager = recovery,
                reconnectProbeMs = 120L,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
        val notices = s.notices.recordIn(sc)
        try {
            s.connect(login(sim.socket.localPort, sim.agent, "http://caps.test/seed"))
            val _ = s.capabilities.awaitStateValue(timeoutMs = 8_000) { it["EventQueueGet"] }
            sim.close()

            s.probeOrReconnectAfterHandover()

            // The Disconnected notice is collected on Dispatchers.Default, so await its
            // delivery (and the terminal state) with a generous deadline instead of
            // asserting in the same instant the probe returns — under a loaded CI runner
            // the collector can lag the escalation it is reporting.
            val _ =
                notices.awaitStateValue(timeoutMs = 5_000) {
                    it.filterIsInstance<ViewerNotice.Disconnected>().firstOrNull()
                }
            val _ = s.state.awaitState(timeoutMs = 5_000) { it == ConnectionState.DISCONNECTED }
            assertEquals(ConnectionState.DISCONNECTED, s.state.value)
            assertEquals("Handover probe must not re-POST consumed seed_capability", 1, seedFetches.get())
            assertNull("Handover escalation must not set activeError", recovery.activeError.value)
            assertTrue(
                "Must not emit circuit-request error during handover probe",
                notices.value.filterIsInstance<ViewerNotice.Error>().none { it.text.contains("circuit request") },
            )
        } finally {
            s.cancelConnection()
            sc.cancel()
        }
    }

    @Test
    fun overlappingHandoverDuringActiveProbeTriggersImmediateFollowUpRebind(): Unit = runBlocking {
        FakeSim("FlapHandoverSim").use { sim ->
            val sc = scope()
            val monitor = BasicNetworkMonitor(initialOnline = true)
            val recovery = ErrorRecoveryManager(monitor, sc)
            val s =
                ViewerSession(
                    http = noHttp,
                    scope = sc,
                    networkMonitor = monitor,
                    errorRecoveryManager = recovery,
                    reconnectProbeMs = 3_000L,
                    endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                )
            try {
                s.connect(login(sim.socket.localPort, sim.agent))
                assertEquals(ConnectionState.CONNECTED, s.state.value)
                assertEquals(1, sim.distinctClients)

                // Drop packets from the first rebound socket (simulating a stale interface during rapid Wi-Fi/cell flap),
                // while allowing the subsequent rebound socket to communicate normally.
                sim.ignoreFirstClients = 1

                val startedAt = System.nanoTime()
                val firstHandover = sc.launch { s.probeOrReconnectAfterHandover() }

                // Wait until the first handover has rebound to the dead interface and entered its 3-second probe loop.
                val _ = sim.awaitState(timeoutMs = 2_000) { sim.distinctClients.takeIf { it >= 2 } }
                val stalePort = s.currentCircuit!!.localPort

                // Trigger a second overlapping handover while the first 3-second probe is still active.
                s.probeOrReconnectAfterHandover()
                withTimeout(2_000) { firstHandover.join() }
                val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L

                assertEquals(ConnectionState.CONNECTED, s.state.value)
                assertTrue("Expected coalesced follow-up rebind to allocate a new socket", sim.distinctClients >= 3)
                assertNotEquals("Expected active socket to move off the stale interface port", stalePort, s.currentCircuit!!.localPort)
                assertTrue(
                    "Expected coalesced handover to break the 3s probe early (elapsed=${elapsedMs}ms)",
                    elapsedMs < 2_500L,
                )
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun concurrentHandoverAndWatchdogSerializeWithoutResettingActiveProbeOrDisconnecting(): Unit = runBlocking {
        FakeSim("CoordinatedRecoverySim").use { sim ->
            val sc = scope()
            val fakeMono = java.util.concurrent.atomic.AtomicLong(10_000L)
            val monitor = BasicNetworkMonitor(initialOnline = true)
            val recovery = ErrorRecoveryManager(monitor, sc)
            val s =
                ViewerSession(
                    http = noHttp,
                    scope = sc,
                    monotonicClock = fakeMono::get,
                    silenceTimeoutMs = 400L,
                    watchdogIntervalMs = 40L,
                    networkMonitor = monitor,
                    errorRecoveryManager = recovery,
                    reconnectProbeMs = 1_500L,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
            val notices = s.notices.recordIn(sc)
            try {
                s.connect(login(sim.socket.localPort, sim.agent))
                assertEquals(ConnectionState.CONNECTED, s.state.value)
                assertEquals(1, sim.distinctClients)

                // Advance clock past silenceTimeoutMs so watchdog triggers concurrently with handover.
                fakeMono.addAndGet(600L)
                val handoverJob = sc.launch { s.probeOrReconnectAfterHandover() }
                val manualJob = sc.launch { s.requestTransportRecovery(TransportRecoveryTrigger.MANUAL) }

                withTimeout(5_000) {
                    handoverJob.join()
                    manualJob.join()
                }
                delay(150)

                assertEquals(ConnectionState.CONNECTED, s.state.value)
                assertTrue(
                    "Expected no spurious Disconnected notice during serialized recovery: ${notices.value}",
                    notices.value.filterIsInstance<ViewerNotice.Disconnected>().isEmpty(),
                )
                assertTrue(
                    "Expected simulator reply stamped on current socket",
                    s.currentCircuit!!.lastReceivedOnCurrentSocketAt != 0L,
                )
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun transportRecoveryCoordinatorSerializesWatchdogWithoutResettingActiveHandoverProbe(): Unit = runBlocking {
        val coordinator = TransportRecoveryCoordinator()
        val sc = scope()
        val activeCycles = AtomicInteger(0)
        val maxConcurrentCycles = AtomicInteger(0)
        val startedTriggers = CopyOnWriteArrayList<TransportRecoveryTrigger>()
        val probeEntered = CompletableDeferred<Unit>()
        val allowProbeComplete = CompletableDeferred<Unit>()

        try {
            val handoverJob =
                sc.launch {
                    coordinator.requestRecovery(TransportRecoveryTrigger.HANDOVER) { trigger, _ ->
                        val concurrent = activeCycles.incrementAndGet()
                        maxConcurrentCycles.updateAndGet { maxOf(it, concurrent) }
                        startedTriggers += trigger
                        try {
                            probeEntered.complete(Unit)
                            allowProbeComplete.await()
                            assertFalse(
                                "Watchdog trigger must not interrupt an active handover probe",
                                coordinator.shouldInterruptActiveProbe(),
                            )
                            TransportRecoveryCycleResult.RECOVERED
                        } finally {
                            activeCycles.decrementAndGet()
                        }
                    }
                }

            withTimeout(2_000) { probeEntered.await() }

            // Overlapping watchdog trigger during active handover probe must coalesce without
            // running concurrently or interrupting the active probe.
            coordinator.requestRecovery(TransportRecoveryTrigger.WATCHDOG) { trigger, _ ->
                startedTriggers += trigger
                TransportRecoveryCycleResult.RECOVERED
            }
            assertFalse(coordinator.shouldInterruptActiveProbe())

            allowProbeComplete.complete(Unit)
            withTimeout(2_000) { handoverJob.join() }

            assertEquals("Only one recovery cycle may run at a time", 1, maxConcurrentCycles.get())
            assertEquals(
                "Stale watchdog trigger coalesced during a succeeding handover must not trigger a redundant rebind",
                listOf(TransportRecoveryTrigger.HANDOVER),
                startedTriggers.toList(),
            )
        } finally {
            sc.cancel()
        }
    }

    @Test
    fun rebindActiveTransportCancelsAndRestartsInFlightInitialSeedFetch(): Unit = runBlocking {
        FakeSim("InitialSeedRebindSim").use { sim ->
            val sc = scope()
            val seedFetches = AtomicInteger(0)
            val firstSeedStarted = CompletableDeferred<Unit>()
            val firstSeedCancelled = CompletableDeferred<Unit>()
            val http =
                FakeHttp { url, _ ->
                    when {
                        url.endsWith("/seed") -> {
                            if (seedFetches.incrementAndGet() == 1) {
                                firstSeedStarted.complete(Unit)
                                try {
                                    CompletableDeferred<Unit>().await()
                                } catch (ce: kotlinx.coroutines.CancellationException) {
                                    firstSeedCancelled.complete(Unit)
                                    throw ce
                                }
                                HttpResponse(500, ByteArray(0))
                            } else {
                                HttpResponse(
                                    200,
                                    Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/eq")).toByteArray(),
                                )
                            }
                        }

                        url.endsWith("/eq") -> {
                            delay(40)
                            HttpResponse(499, ByteArray(0))
                        }

                        else -> {
                            HttpResponse(404, ByteArray(0))
                        }
                    }
                }
            val monitor = BasicNetworkMonitor(initialOnline = true)
            val recovery = ErrorRecoveryManager(monitor, sc)
            val s =
                ViewerSession(
                    http = http,
                    scope = sc,
                    networkMonitor = monitor,
                    errorRecoveryManager = recovery,
                    reconnectProbeMs = 200L,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
            try {
                s.connect(login(sim.socket.localPort, sim.agent, "http://caps.test/seed"))
                withTimeout(3_000) { firstSeedStarted.await() }
                assertTrue("Initial capabilities must still be empty while seed fetch hangs", s.capabilities.value.isEmpty())

                // Rebind while initial seed fetch is hung and unconsumed -> must cancel and restart capsJob.
                assertTrue(s.rebindActiveTransport())
                withTimeout(3_000) { firstSeedCancelled.await() }
                val _ = s.capabilities.awaitStateValue(timeoutMs = 5_000, what = "EventQueueGet cap") { it["EventQueueGet"] }
                assertEquals(2, seedFetches.get())

                // Subsequent rebind after seed is consumed must NOT re-POST the single-use seed URL.
                assertTrue(s.rebindActiveTransport())
                delay(120)
                assertEquals("Consumed seed must not be re-POSTed after initial recovery", 2, seedFetches.get())
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun cancellingCapsJobDuringCrossedRegionDoesNotAbortCrossingHandoff(): Unit = runBlocking {
        FakeSim("OriginCrossSim", 1000, 1000).use { origin ->
            FakeSim("NeighborCrossSim", 1001, 1000).use { neighbor ->
                val sc = scope()
                val crossingDelivered = CompletableDeferred<Unit>()
                val sentCrossing = java.util.concurrent.atomic.AtomicBoolean(false)
                val http =
                    FakeHttp { url, _ ->
                        when {
                            url.endsWith("/origin/seed") -> {
                                HttpResponse(
                                    200,
                                    Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/origin/eq")).toByteArray(),
                                )
                            }

                            url.endsWith("/origin/eq") -> {
                                if (sentCrossing.compareAndSet(false, true)) {
                                    crossingDelivered.complete(Unit)
                                    HttpResponse(
                                        200,
                                        Llsd
                                            .toXml(
                                                mapOf(
                                                    "id" to 1,
                                                    "events" to
                                                        listOf(
                                                            mapOf(
                                                                "message" to "CrossedRegion",
                                                                "body" to
                                                                    mapOf(
                                                                        "RegionData" to
                                                                            listOf(
                                                                                mapOf(
                                                                                    "SimIP" to byteArrayOf(127, 0, 0, 1),
                                                                                    "SimPort" to neighbor.socket.localPort,
                                                                                    "SeedCapability" to "",
                                                                                ),
                                                                            ),
                                                                        "Info" to
                                                                            listOf(
                                                                                mapOf(
                                                                                    "Position" to listOf(10.0, 20.0, 30.0),
                                                                                    "LookAt" to listOf(1.0, 0.0, 0.0),
                                                                                ),
                                                                            ),
                                                                    ),
                                                            ),
                                                        ),
                                                ),
                                            ).toByteArray(),
                                    )
                                } else {
                                    delay(40)
                                    HttpResponse(499, ByteArray(0))
                                }
                            }

                            else -> {
                                HttpResponse(404, ByteArray(0))
                            }
                        }
                    }
                val s =
                    ViewerSession(
                        http = http,
                        scope = sc,
                        endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                    )
                try {
                    s.connect(login(origin.socket.localPort, origin.agent, "http://caps.test/origin/seed"))
                    withTimeout(8_000) { crossingDelivered.await() }

                    // Cancel capsJob immediately as the CrossedRegion event is processed.
                    s.cancelCapsJobForTesting()

                    val _ = s.region.awaitState(timeoutMs = 5_000, what = "NeighborCrossSim region") {
                        it?.name == "NeighborCrossSim"
                    }
                    assertEquals(ConnectionState.CONNECTED, s.state.value)
                    assertEquals(neighbor.socket.localPort, s.currentCircuit?.remote?.port)
                } finally {
                    s.logout()
                    sc.cancel()
                }
            }
        }
    }

    @Test
    fun cancellingEnterSimulatorClosesFreshSocketAndRestoresPreviousCircuit(): Unit = runBlocking {
        FakeSim("OriginRollbackSim", 1000, 1000).use { origin ->
            FakeSim("HungNeighborSim", 1001, 1000).use { hungNeighbor ->
                // Ignore all packets so enterSimulator() suspends awaiting handshake completion.
                hungNeighbor.ignoreFirstClients = 10
                val sc = scope()
                val s =
                    ViewerSession(
                        http = noHttp,
                        scope = sc,
                        handshakeTimeoutMs = 10_000L,
                        endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                    )
                try {
                    s.connect(login(origin.socket.localPort, origin.agent))
                    val _ = s.region.awaitState(what = "OriginRollbackSim region") { it?.name == "OriginRollbackSim" }
                    val previousCircuit = s.currentCircuit!!

                    // Start a region crossing to the unresponsive neighbor simulator.
                    s.onEvent(
                        SimEvent(
                            message = "CrossedRegion",
                            body =
                            mapOf(
                                "RegionData" to
                                    listOf(
                                        mapOf(
                                            "SimIP" to byteArrayOf(127, 0, 0, 1),
                                            "SimPort" to hungNeighbor.socket.localPort,
                                            "SeedCapability" to "",
                                        ),
                                    ),
                            ),
                        ),
                    )

                    // Wait until enterSimulator() has created the fresh circuit and sent packets to hungNeighbor.
                    hungNeighbor.awaitCondition(timeoutMs = 3_000, what = "hungNeighbor client") {
                        it.distinctClients >= 1
                    }
                    val freshCircuit = s.currentCircuit!!
                    assertNotEquals("Expected enterSimulator to create a fresh circuit", previousCircuit, freshCircuit)

                    // Cancel the in-flight crossing handoff and await rollback completion.
                    withTimeout(3_000) { s.cancelRegionCrossingForTesting() }

                    assertEquals(previousCircuit, s.currentCircuit)
                    assertFalse("Fresh circuit must be closed on cancellation", freshCircuit.rebind())
                    assertEquals(ConnectionState.CONNECTED, s.state.value)

                    // Verify previous circuit and its message collectors remain functional.
                    s.sendChat("rolled back cleanly")
                    val _ = origin.awaitChat(timeoutMs = 3_000) { it == "rolled back cleanly" }
                } finally {
                    s.logout()
                    sc.cancel()
                }
            }
        }
    }

    @Test
    fun handoverRecoveryOverlappingEnterSimulatorKeepsNewRegionConnected(): Unit = runBlocking {
        FakeSim("OriginHandoverSim", 1000, 1000).use { origin ->
            FakeSim("DestHandoverSim", 1001, 1000).use { destination ->
                val sc = scope()
                val monitor = BasicNetworkMonitor(initialOnline = true)
                val recovery = ErrorRecoveryManager(monitor, sc)
                val s =
                    ViewerSession(
                        http = noHttp,
                        scope = sc,
                        networkMonitor = monitor,
                        errorRecoveryManager = recovery,
                        reconnectProbeMs = 350L,
                        handshakeTimeoutMs = 5_000L,
                        endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                    )
                val notices = s.notices.recordIn(sc)
                try {
                    s.connect(login(origin.socket.localPort, origin.agent))
                    val _ = s.region.awaitState(timeoutMs = 5_000) { it?.name == "OriginHandoverSim" }
                    val originCircuit = s.currentCircuit!!

                    // Silence origin so handover recovery enters its probe/RECONNECTING wait window.
                    origin.silent = true
                    val handoverJob = sc.launch { s.probeOrReconnectAfterHandover() }
                    val _ = s.state.awaitState(timeoutMs = 5_000, what = "RECONNECTING state") {
                        it == ConnectionState.RECONNECTING
                    }

                    // Overlap a region crossing to a live destination while handover is probing origin.
                    s.onEvent(
                        SimEvent(
                            message = "CrossedRegion",
                            body =
                            mapOf(
                                "RegionData" to
                                    listOf(
                                        mapOf(
                                            "SimIP" to byteArrayOf(127, 0, 0, 1),
                                            "SimPort" to destination.socket.localPort,
                                            "SeedCapability" to "",
                                        ),
                                    ),
                            ),
                        ),
                    )

                    val _ = s.region.awaitState(timeoutMs = 5_000, what = "DestHandoverSim region") {
                        it?.name == "DestHandoverSim"
                    }
                    withTimeout(5_000) { handoverJob.join() }

                    assertEquals(ConnectionState.CONNECTED, s.state.value)
                    assertNotEquals("Expected active circuit to swap to destination", originCircuit, s.currentCircuit)
                    assertEquals(destination.socket.localPort, s.currentCircuit?.remote?.port)
                    assertTrue(
                        "Handover overlapping enterSimulator must not emit Disconnected",
                        notices.value.none { it is ViewerNotice.Disconnected },
                    )

                    s.sendChat("connected after overlap")
                    val _ = destination.awaitChat(timeoutMs = 5_000) { it == "connected after overlap" }
                } finally {
                    s.logout()
                    sc.cancel()
                }
            }
        }
    }

    @Test
    fun watchdogRecoverySucceedsOnPingAndAckOnlyRepliesWithoutApplicationMessages(): Unit = runBlocking {
        FakeSim("PingAckOnlySim").use { sim ->
            val sc = scope()
            val monitor = BasicNetworkMonitor(initialOnline = true)
            val recovery = ErrorRecoveryManager(monitor, sc)
            val s =
                ViewerSession(
                    http = noHttp,
                    scope = sc,
                    silenceTimeoutMs = 350L,
                    watchdogIntervalMs = 60L,
                    pingIntervalMs = 80L,
                    pingTimeoutMs = 80L,
                    maxMissedPings = 2,
                    reconnectProbeMs = 400L,
                    networkMonitor = monitor,
                    errorRecoveryManager = recovery,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
            val notices = s.notices.recordIn(sc)
            try {
                s.connect(login(sim.socket.localPort, sim.agent))
                val _ = s.region.awaitState(timeoutMs = 5_000) { it?.name == "PingAckOnlySim" }
                val activeCircuit = s.currentCircuit!!

                // Trigger watchdog recovery by silencing the simulator until RECONNECTING starts.
                sim.silent = true
                val _ = s.state.awaitState(timeoutMs = 5_000, what = "watchdog RECONNECTING") {
                    it == ConnectionState.RECONNECTING
                }

                // Count any application-level messages emitted during recovery; FakeSim only replies
                // with PacketAck and CompletePingCheck to rebind probes (never emitting to messages).
                val appMessagesDuringRecovery = AtomicInteger(0)
                val msgJob =
                    sc.launch(start = CoroutineStart.UNDISPATCHED) {
                        activeCircuit.messages.collect { appMessagesDuringRecovery.incrementAndGet() }
                    }
                try {
                    sim.silent = false
                    val _ = s.state.awaitState(timeoutMs = 5_000, what = "restored CONNECTED") {
                        it == ConnectionState.CONNECTED
                    }
                    assertTrue(
                        "Expected rebound socket to receive ping/ack replies",
                        activeCircuit.lastReceivedOnCurrentSocketAt != 0L,
                    )
                    assertEquals(
                        "Recovery must succeed without requiring application messages on Circuit.messages",
                        0,
                        appMessagesDuringRecovery.get(),
                    )
                    assertTrue(
                        "Expected no Disconnected notice when ping/ack replies restore the circuit",
                        notices.value.none { it is ViewerNotice.Disconnected },
                    )
                } finally {
                    msgJob.cancel()
                }
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun cancellingManualRecoveryCallerDuringReconnectingProbeStillCompletesAndDisconnects(): Unit = runBlocking {
        val sim = FakeSim("CancelledManualCallerSim")
        val sc = scope()
        val callerScope = scope()
        val monitor = BasicNetworkMonitor(initialOnline = true)
        val recovery = ErrorRecoveryManager(monitor, sc)
        val s =
            ViewerSession(
                http = noHttp,
                scope = sc,
                networkMonitor = monitor,
                errorRecoveryManager = recovery,
                reconnectProbeMs = 300L,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
        val notices = s.notices.recordIn(sc)
        try {
            s.connect(login(sim.socket.localPort, sim.agent))
            assertEquals(ConnectionState.CONNECTED, s.state.value)
            sim.close()

            val manualCaller =
                callerScope.launch {
                    s.requestTransportRecovery(TransportRecoveryTrigger.MANUAL)
                }
            val _ =
                s.state.awaitState(timeoutMs = 5_000, what = "RECONNECTING during second probe") {
                    it == ConnectionState.RECONNECTING
                }

            // Cancel the external caller while the second probe is active; the session-owned worker
            // must finish its bounded cycle and transition cleanly to DISCONNECTED.
            manualCaller.cancelAndJoin()

            val _ =
                s.state.awaitState(timeoutMs = 5_000, what = "DISCONNECTED after cancelled caller") {
                    it == ConnectionState.DISCONNECTED
                }
            val _ =
                notices.awaitStateValue(timeoutMs = 5_000, what = "Disconnected notice") {
                    it.filterIsInstance<ViewerNotice.Disconnected>().firstOrNull()
                }
            assertEquals(ConnectionState.DISCONNECTED, s.state.value)
        } finally {
            s.cancelConnection()
            callerScope.cancel()
            sc.cancel()
        }
    }

    @Test
    fun explicitLogoutDuringActiveHandoverProbeCancelsRecoveryWorkerAndDisconnects(): Unit = runBlocking {
        FakeSim("LogoutDuringHandoverSim").use { sim ->
            val sc = scope()
            val monitor = BasicNetworkMonitor(initialOnline = true)
            val recovery = ErrorRecoveryManager(monitor, sc)
            val s =
                ViewerSession(
                    http = noHttp,
                    scope = sc,
                    networkMonitor = monitor,
                    errorRecoveryManager = recovery,
                    reconnectProbeMs = 3_000L,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
            try {
                s.connect(login(sim.socket.localPort, sim.agent))
                assertEquals(ConnectionState.CONNECTED, s.state.value)
                sim.silent = true

                val handoverCaller = sc.launch { s.probeOrReconnectAfterHandover() }
                val _ =
                    s.state.awaitState(timeoutMs = 5_000, what = "RECONNECTING during handover probe") {
                        it == ConnectionState.RECONNECTING
                    }

                // Explicit logout while the session-owned worker is probing must cancel the worker
                // via teardown and transition cleanly to DISCONNECTED.
                val logoutJob = sc.launch { s.logout() }
                val _ =
                    s.state.awaitState(timeoutMs = 3_000, what = "LOGGING_OUT state") {
                        it == ConnectionState.LOGGING_OUT || it == ConnectionState.DISCONNECTED
                    }
                sim.silent = false
                withTimeout(5_000) { logoutJob.join() }
                withTimeout(5_000) { handoverCaller.join() }
                assertEquals(ConnectionState.DISCONNECTED, s.state.value)
            } finally {
                s.cancelConnection()
                sc.cancel()
            }
        }
    }

    @Test
    fun watchdogEscalatesOrphanedReconnectingStateWhenNoRecoveryWorkerIsActive(): Unit = runBlocking {
        FakeSim("OrphanedReconnectingSim").use { sim ->
            val sc = scope()
            val monitor = BasicNetworkMonitor(initialOnline = true)
            val recovery = ErrorRecoveryManager(monitor, sc)
            val s =
                ViewerSession(
                    http = noHttp,
                    scope = sc,
                    watchdogIntervalMs = 60L,
                    networkMonitor = monitor,
                    errorRecoveryManager = recovery,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
            val notices = s.notices.recordIn(sc)
            try {
                // Prevent FakeSim from replying to any follow-up UUIDNameRequest triggered by
                // the welcome burst, drain the full welcome burst, and close FakeSim before
                // forcing RECONNECTING so no trailing inbound UDP packet can flip the session
                // back to CONNECTED before the watchdog safety net ticks.
                sim.suppressUuidNameReply = true
                s.connect(login(sim.socket.localPort, sim.agent))
                assertEquals(ConnectionState.CONNECTED, s.state.value)
                val _ =
                    s.region.awaitState(timeoutMs = 5_000, what = "OrphanedReconnectingSim handshake") {
                        it?.name == "OrphanedReconnectingSim"
                    }
                val _ =
                    s.chat.awaitState(timeoutMs = 5_000, what = "FakeSim welcome chat") {
                        it.any { line -> line.text == "welcome" }
                    }
                sim.close()

                s.forceOrphanedReconnectingForTesting()
                assertEquals(ConnectionState.RECONNECTING, s.state.value)

                val _ =
                    s.state.awaitState(timeoutMs = 5_000, what = "DISCONNECTED via watchdog safety net") {
                        it == ConnectionState.DISCONNECTED
                    }
                val _ =
                    notices.awaitStateValue(timeoutMs = 5_000, what = "Disconnected notice") {
                        it.filterIsInstance<ViewerNotice.Disconnected>().firstOrNull()
                    }
                assertTrue(
                    "Expected ORPHANED_RECONNECTING_ESCALATED telemetry",
                    recovery.telemetryLogs.value.any { it.code == "ORPHANED_RECONNECTING_ESCALATED" },
                )
            } finally {
                s.cancelConnection()
                sc.cancel()
            }
        }
    }

    private fun testVoiceEngine(): VoiceEngine = object : VoiceEngine {
        override fun createPeerConnection(iceServers: List<IceServerConfig>): VoicePeerConnection = object : VoicePeerConnection {
            override var listener: VoicePeerListener? = null
            override fun createDataChannel(label: String): VoiceDataChannel = object : VoiceDataChannel {
                override var listener: VoiceDataChannelListener? = null
                override val isOpen: Boolean = true
                override fun send(text: String): Boolean = true
                override fun close() = Unit
            }
            override fun addMicrophoneTrack(): Boolean = true
            override suspend fun createOffer(iceRestart: Boolean): String = "v=0\r\no=- 1 1 IN IP4 127.0.0.1\r\ns=-\r\nt=0 0\r\n" +
                "m=audio 9 UDP/TLS/RTP/SAVPF 111\r\na=rtpmap:111 opus/48000/1\r\n" +
                "m=application 9 DTLS/SCTP 5000\r\na=sctp-port:5000\r\n"
            override suspend fun setLocalDescription(sdp: String) = Unit
            override fun updateIceServers(iceServers: List<IceServerConfig>) = Unit
            override suspend fun setRemoteDescription(sdp: String) = Unit
            override fun setMicrophoneEnabled(enabled: Boolean) = Unit
            override fun restartIce() = Unit
            override fun close() = Unit
        }
    }

    @Test
    fun handoverRebindOverlappingVoiceRegionEntryPreservesMultiagentRejoinAndContinuity(): Unit = runBlocking {
        FakeSim("VoiceHandoverSim").use { sim ->
            val sc = scope()
            val monitor = BasicNetworkMonitor(initialOnline = true)
            val recovery = ErrorRecoveryManager(monitor, sc)
            val seed2Posts = AtomicInteger(0)
            val eqPollCount = AtomicInteger(0)
            val failEqWith404 = java.util.concurrent.atomic.AtomicBoolean(false)
            val features2Started = CompletableDeferred<Unit>()
            val allowFeatures2 = CompletableDeferred<Unit>()
            val features2Cancelled = CompletableDeferred<Boolean>()
            val provisionBodies = CopyOnWriteArrayList<Map<String, Any?>>()

            val answerReply = mapOf(
                "viewer_session" to "vs-handover",
                "jsep" to mapOf(
                    "type" to "answer",
                    "sdp" to "v=0\r\no=- 2 2 IN IP4 127.0.0.1\r\ns=-\r\nt=0 0\r\n" +
                        "m=audio 9 UDP/TLS/RTP/SAVPF 111\r\na=rtpmap:111 opus/48000/2\r\n",
                ),
            )
            val okXml: (Map<String, Any?>) -> HttpResponse = { map ->
                HttpResponse(200, Llsd.toXml(map).toByteArray())
            }
            val http = FakeHttp { url, body ->
                when (url) {
                    "https://sim/seed1" -> okXml(
                        mapOf(
                            "EventQueueGet" to "https://sim/eq1",
                            "SimulatorFeatures" to "https://sim/features1",
                            "ProvisionVoiceAccountRequest" to "https://sim/provision",
                            "VoiceSignalingRequest" to "https://sim/signaling",
                        ),
                    )

                    "https://sim/seed2" -> {
                        val _ = seed2Posts.incrementAndGet()
                        okXml(
                            mapOf(
                                "EventQueueGet" to "https://sim/eq2",
                                "SimulatorFeatures" to "https://sim/features2",
                                "ProvisionVoiceAccountRequest" to "https://sim/provision",
                                "VoiceSignalingRequest" to "https://sim/signaling",
                            ),
                        )
                    }

                    "https://sim/features1" -> okXml(mapOf("VoiceServerType" to "webrtc"))

                    "https://sim/features2" -> {
                        val _ = features2Started.complete(Unit)
                        try {
                            allowFeatures2.await()
                            okXml(mapOf("VoiceServerType" to "webrtc"))
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            val _ = features2Cancelled.complete(true)
                            throw e
                        }
                    }

                    "https://sim/eq1" -> {
                        if (failEqWith404.get()) {
                            HttpResponse(404, ByteArray(0))
                        } else {
                            delay(5_000)
                            okXml(mapOf("id" to 1, "events" to emptyList<Any>()))
                        }
                    }

                    "https://sim/eq2" -> {
                        val _ = eqPollCount.incrementAndGet()
                        delay(5_000)
                        okXml(mapOf("id" to 1, "events" to emptyList<Any>()))
                    }

                    "https://sim/provision" -> {
                        val parsed = Llsd.parseXml(body) as? Map<*, *>
                        @Suppress("UNCHECKED_CAST")
                        if (parsed != null) provisionBodies += (parsed as Map<String, Any?>)
                        if (body.contains("logout")) okXml(emptyMap()) else okXml(answerReply)
                    }

                    "https://sim/signaling" -> okXml(emptyMap())

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val s = ViewerSession(
                http = http,
                scope = sc,
                networkMonitor = monitor,
                errorRecoveryManager = recovery,
                eventQueueBaseBackoffMs = 10L,
                reconnectProbeMs = 300L,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            s.voice.engine = testVoiceEngine()
            s.voice.gridKey = "agni"
            try {
                // 1. Connect to region 1 and join a multiagent voice call.
                s.connect(login(sim.socket.localPort, sim.agent, seed = "https://sim/seed1"))
                val _ = s.region.awaitState(timeoutMs = 5_000) { it?.name == "VoiceHandoverSim" }
                val _ = s.voice.availability.awaitState(timeoutMs = 5_000) { it == VoiceAvailability.WebRtc }
                s.voice.joinMultiagent("group-chan-handover", "group-cred-handover", callLabel = "Handover Call")
                assertEquals(VoiceSessionState.CONNECTED, s.voice.state.value)
                assertTrue(s.voice.voiceContinuityActive.value)

                // 2. Simulate involuntary disconnect (EQ 404 exhaustion -> teardown(preserveVoiceIntent = true)).
                failEqWith404.set(true)
                s.cancelCapsJobForTesting()
                s.probeOrReconnectAfterHandover()
                val _ = s.state.awaitState(timeoutMs = 5_000, what = "DISCONNECTED after EQ 404") {
                    it == ConnectionState.DISCONNECTED
                }
                assertTrue("Voice continuity must survive involuntary disconnect", s.voice.voiceContinuityActive.value)

                // 3. Reconnect with seed2; wait until voice.onRegionEntered is suspended inside SimulatorFeatures.
                s.connect(login(sim.socket.localPort, sim.agent, seed = "https://sim/seed2"))
                val _ = s.region.awaitState(timeoutMs = 5_000) { it?.name == "VoiceHandoverSim" }
                withTimeout(5_000) { features2Started.await() }

                // 4. Trigger mobile network handover while voice.onRegionEntered is in flight.
                //    This restarts capsJob with reuseExistingCaps = true via rebindActiveTransportCircuit.
                s.probeOrReconnectAfterHandover()
                delay(50)
                assertFalse("Handover reuseExistingCaps=true must not cancel voiceRegionEntryJob", features2Cancelled.isCompleted)
                assertEquals("Single-use seed2 must not be re-POSTed on handover", 1, seed2Posts.get())

                // 5. Complete SimulatorFeatures fetch and verify multiagent voice rejoined with continuity active.
                val _ = allowFeatures2.complete(Unit)
                val _ = s.voice.availability.awaitState(timeoutMs = 5_000, what = "WebRtc availability") {
                    it == VoiceAvailability.WebRtc
                }
                val _ = s.voice.state.awaitState(timeoutMs = 5_000, what = "rejoined multiagent voice") {
                    it == VoiceSessionState.CONNECTED
                }
                assertTrue(s.voice.voiceContinuityActive.value)
                val lastProvision = provisionBodies.last { it["logout"] != true }
                assertEquals("multiagent", lastProvision["channel_type"])
                assertEquals("group-chan-handover", lastProvision["channel"])
                assertEquals("group-cred-handover", lastProvision["credentials"])
            } finally {
                val _ = allowFeatures2.complete(Unit)
                s.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun newRegionEntryAndTeardownCancelStaleVoiceRegionEntryJob(): Unit = runBlocking {
        FakeSim("VoiceOriginSim", 1000, 1000).use { origin ->
            FakeSim("VoiceDestSim", 1001, 1000).use { destination ->
                val sc = scope()
                val monitor = BasicNetworkMonitor(initialOnline = true)
                val recovery = ErrorRecoveryManager(monitor, sc)
                val features1Calls = AtomicInteger(0)
                val features1Started = CompletableDeferred<Unit>()
                val features1Cancelled = CompletableDeferred<Unit>()
                val features2Calls = AtomicInteger(0)
                val features2Started = CompletableDeferred<Unit>()
                val features2Cancelled = CompletableDeferred<Unit>()

                val okXml: (Map<String, Any?>) -> HttpResponse = { map ->
                    HttpResponse(200, Llsd.toXml(map).toByteArray())
                }
                val http = FakeHttp { url, _ ->
                    when (url) {
                        "https://sim/seed1" -> okXml(
                            mapOf(
                                "EventQueueGet" to "https://sim/eq1",
                                "SimulatorFeatures" to "https://sim/features1",
                            ),
                        )

                        "https://sim/seed2" -> okXml(
                            mapOf(
                                "EventQueueGet" to "https://sim/eq2",
                                "SimulatorFeatures" to "https://sim/features2",
                            ),
                        )

                        "https://sim/features1" -> {
                            // Both appearanceBakeCoordinator and voiceRegionEntryJob fetch SimulatorFeatures;
                            // wait for both to enter before proceeding so voiceRegionEntryJob is in flight.
                            if (features1Calls.incrementAndGet() >= 2) {
                                val _ = features1Started.complete(Unit)
                            }
                            try {
                                awaitCancellation()
                            } finally {
                                val _ = features1Cancelled.complete(Unit)
                            }
                        }

                        "https://sim/features2" -> {
                            if (features2Calls.incrementAndGet() >= 2) {
                                val _ = features2Started.complete(Unit)
                            }
                            try {
                                awaitCancellation()
                            } finally {
                                val _ = features2Cancelled.complete(Unit)
                            }
                        }

                        "https://sim/eq1", "https://sim/eq2" -> {
                            delay(5_000)
                            okXml(mapOf("id" to 1, "events" to emptyList<Any>()))
                        }

                        else -> HttpResponse(404, ByteArray(0))
                    }
                }

                val s = ViewerSession(
                    http = http,
                    scope = sc,
                    networkMonitor = monitor,
                    errorRecoveryManager = recovery,
                    reconnectProbeMs = 300L,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
                try {
                    s.connect(login(origin.socket.localPort, origin.agent, seed = "https://sim/seed1"))
                    val _ = s.region.awaitState(timeoutMs = 5_000) { it?.name == "VoiceOriginSim" }
                    withTimeout(5_000) { features1Started.await() }

                    // Handover rebind (reuseExistingCaps = true) must NOT cancel features1.
                    s.probeOrReconnectAfterHandover()
                    delay(50)
                    assertFalse("reuseExistingCaps=true must keep voiceRegionEntryJob alive", features1Cancelled.isCompleted)

                    // Crossing into a new region (reuseExistingCaps = false) MUST cancel stale region 1 job.
                    s.onEvent(
                        SimEvent(
                            message = "CrossedRegion",
                            body = mapOf(
                                "RegionData" to listOf(
                                    mapOf(
                                        "SimIP" to byteArrayOf(127, 0, 0, 1),
                                        "SimPort" to destination.socket.localPort,
                                        "SeedCapability" to "https://sim/seed2",
                                    ),
                                ),
                            ),
                        ),
                    )
                    withTimeout(5_000) { features1Cancelled.await() }
                    val _ = s.region.awaitState(timeoutMs = 5_000) { it?.name == "VoiceDestSim" }
                    withTimeout(5_000) { features2Started.await() }

                    // Teardown (logout) MUST cancel the in-flight region 2 job.
                    s.logout()
                    withTimeout(5_000) { features2Cancelled.await() }
                } finally {
                    s.logout()
                    sc.cancel()
                }
            }
        }
    }

    @Test
    fun watchdogOfflineWaitSuspendsPassivelyAndWakesImmediatelyOnConnectivityRestore(): Unit = runBlocking {
        FakeSim("OfflineWatchdogRestoreSim").use { sim ->
            val sc = scope()
            val monitor = BasicNetworkMonitor(initialOnline = true)
            val recovery = ErrorRecoveryManager(monitor, sc)
            val s =
                ViewerSession(
                    http = noHttp,
                    scope = sc,
                    silenceTimeoutMs = 30_000L,
                    watchdogIntervalMs = 60L,
                    pingIntervalMs = 80L,
                    pingTimeoutMs = 80L,
                    maxMissedPings = 2,
                    reconnectProbeMs = 400L,
                    networkMonitor = monitor,
                    errorRecoveryManager = recovery,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
            val notices = s.notices.recordIn(sc)
            try {
                s.connect(login(sim.socket.localPort, sim.agent))
                val _ = s.region.awaitState(timeoutMs = 5_000) { it?.name == "OfflineWatchdogRestoreSim" }
                val activeCircuit = s.currentCircuit!!

                // Drop connectivity and silence simulator so watchdog enters RECONNECTING while offline.
                monitor.setOnlineStatus(false)
                val _ = recovery.isOnline.awaitState(timeoutMs = 2_000, what = "recovery offline") { !it }
                sim.silent = true

                val _ = s.state.awaitState(timeoutMs = 5_000, what = "watchdog offline RECONNECTING") {
                    it == ConnectionState.RECONNECTING
                }

                // No UDP rebind probe should run while offline.
                assertTrue(
                    "Watchdog must not launch UDP rebind probes while offline",
                    recovery.telemetryLogs.value.none { it.code == "CIRCUIT_TIMEOUT_ATTEMPT" },
                )

                // Restoring connectivity must wake the 30s passive wait immediately and launch UDP rebind probes.
                monitor.setOnlineStatus(true)
                val _ = recovery.telemetryLogs.awaitState(timeoutMs = 5_000, what = "CIRCUIT_TIMEOUT_ATTEMPT after passive wake") { logs ->
                    logs.any { it.code == "CIRCUIT_TIMEOUT_ATTEMPT" }
                }
                sim.silent = false
                val _ = s.state.awaitState(timeoutMs = 5_000, what = "restored CONNECTED after offline wake") {
                    it == ConnectionState.CONNECTED
                }
                val _ = recovery.telemetryLogs.awaitState(timeoutMs = 5_000, what = "CIRCUIT_TIMEOUT_SUCCESS telemetry") { logs ->
                    logs.any { it.code == "CIRCUIT_TIMEOUT_SUCCESS" }
                }
                assertTrue(
                    "Expected rebound socket to receive simulator traffic after connectivity restore",
                    activeCircuit.lastReceivedOnCurrentSocketAt != 0L,
                )
                assertTrue(
                    "Expected no Disconnected notice during brief offline recovery",
                    notices.value.none { it is ViewerNotice.Disconnected },
                )
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun watchdogOfflineWaitExpiresCleanlyWithoutOfflineProbesWhenConnectivityStaysDown(): Unit = runBlocking {
        FakeSim("OfflineWatchdogTimeoutSim").use { sim ->
            val sc = scope()
            val monitor = BasicNetworkMonitor(initialOnline = true)
            val recovery = ErrorRecoveryManager(monitor, sc)
            val s =
                ViewerSession(
                    http = noHttp,
                    scope = sc,
                    silenceTimeoutMs = 250L,
                    watchdogIntervalMs = 50L,
                    pingIntervalMs = 60L,
                    pingTimeoutMs = 60L,
                    maxMissedPings = 2,
                    reconnectProbeMs = 200L,
                    networkMonitor = monitor,
                    errorRecoveryManager = recovery,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
            try {
                s.connect(login(sim.socket.localPort, sim.agent))
                val _ = s.region.awaitState(timeoutMs = 5_000) { it?.name == "OfflineWatchdogTimeoutSim" }

                monitor.setOnlineStatus(false)
                val _ = recovery.isOnline.awaitState(timeoutMs = 2_000, what = "recovery offline") { !it }
                sim.silent = true

                val _ = s.state.awaitState(timeoutMs = 5_000, what = "watchdog offline RECONNECTING") {
                    it == ConnectionState.RECONNECTING
                }
                val _ = s.state.awaitState(timeoutMs = 5_000, what = "DISCONNECTED after offline timeout") {
                    it == ConnectionState.DISCONNECTED
                }
                assertTrue(
                    "Watchdog must not attempt UDP rebind probes while continuously offline",
                    recovery.telemetryLogs.value.none { it.code == "CIRCUIT_TIMEOUT_ATTEMPT" },
                )
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun transportRecoveryCoordinatorInterruptActiveProbeFlowWakesPassiveWait(): Unit = runBlocking {
        val coordinator = TransportRecoveryCoordinator()
        val sc = scope()
        val watchdogStarted = CompletableDeferred<Unit>()
        val handoverStarted = CompletableDeferred<Unit>()
        val startedTriggers = CopyOnWriteArrayList<TransportRecoveryTrigger>()
        assertFalse(coordinator.interruptActiveProbeFlow.value)

        try {
            val job =
                sc.launch {
                    coordinator.requestRecovery(TransportRecoveryTrigger.WATCHDOG) { trigger, _ ->
                        startedTriggers += trigger
                        when (trigger) {
                            TransportRecoveryTrigger.WATCHDOG -> {
                                val _ = watchdogStarted.complete(Unit)
                                val _ = withTimeout(5_000) {
                                    coordinator.interruptActiveProbeFlow.first { it }
                                }
                                assertTrue(coordinator.shouldInterruptActiveProbe())
                                TransportRecoveryCycleResult.INTERRUPTED
                            }

                            TransportRecoveryTrigger.HANDOVER -> {
                                assertFalse(
                                    "interruptActiveProbeFlow must reset before starting coalesced handover cycle",
                                    coordinator.interruptActiveProbeFlow.value,
                                )
                                val _ = handoverStarted.complete(Unit)
                                TransportRecoveryCycleResult.RECOVERED
                            }

                            TransportRecoveryTrigger.MANUAL -> TransportRecoveryCycleResult.RECOVERED
                        }
                    }
                }

            withTimeout(2_000) { watchdogStarted.await() }
            coordinator.enqueue(TransportRecoveryTrigger.HANDOVER)
            withTimeout(2_000) { handoverStarted.await() }
            withTimeout(2_000) { job.join() }

            assertFalse(coordinator.interruptActiveProbeFlow.value)
            assertEquals(
                listOf(TransportRecoveryTrigger.WATCHDOG, TransportRecoveryTrigger.HANDOVER),
                startedTriggers.toList(),
            )
        } finally {
            sc.cancel()
        }
    }
}
