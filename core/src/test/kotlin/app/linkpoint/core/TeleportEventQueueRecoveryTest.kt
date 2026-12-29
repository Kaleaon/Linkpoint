package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.TeleportPhase
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.net.BasicNetworkMonitor
import app.linkpoint.core.net.ErrorRecoveryManager
import app.linkpoint.core.net.EventQueue
import app.linkpoint.core.net.EventQueueExit
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.SimEvent
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Regression tests for Issue #89 (teleport timeout after TeleportProgress / EventQueue / reconnect).
 */
class TeleportEventQueueRecoveryTest {
    private val loopback = byteArrayOf(127, 0, 0, 1)

    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun login(sim: FakeSim, seed: String) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 12345,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = seed,
        firstName = "Test",
        lastName = "Resident",
        regionX = sim.gridX * 256,
        regionY = sim.gridY * 256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = null,
        mfaHash = null,
        raw = emptyMap(),
    )

    @Test
    fun eventQueueTeleportFailedFailsImmediatelyWithoutTimingOut(): Unit = runBlocking {
        FakeSim("Clove", 1000, 1001).use { clove ->
            val sc = scope()
            val eqEvents = ScriptedEventQueue()
            val http = FakeHttp { url, _ ->
                when {
                    url.endsWith("/seed") -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/clove/eq")).toByteArray(),
                    )

                    url.endsWith("/eq") -> eqEvents.pollResponse()

                    else -> HttpResponse(404, ByteArray(0))
                }
            }
            val s = ViewerSession(http = http, scope = sc, teleportTimeoutMs = 5_000L, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val notices = s.notices.recordIn(sc)
            try {
                s.connect(login(clove, "http://caps.test/clove/seed"))
                val _ = s.region.awaitStateValue(what = "Clove region") { it?.takeIf { r -> r.name == "Clove" } }
                val _ = s.capabilities.awaitStateValue(what = "EventQueueGet") { it["EventQueueGet"] }

                s.teleportHome()
                val _ = clove.awaitState(what = "landmark request") { it.landmarkRequests.firstOrNull() }
                clove.inject(Outgoing(Msg.TeleportStart, WireWriter().u32(0).toByteArray(), true))
                clove.inject(
                    Outgoing(
                        Msg.TeleportProgress,
                        WireWriter().uuid(clove.agent).u32(0).str1("Sending to destination.").toByteArray(),
                        true,
                    ),
                )
                val _ = notices.awaitStateValue(what = "TeleportProgress notice") { list ->
                    list.filterIsInstance<ViewerNotice.Teleport>()
                        .firstOrNull { it.text == "Sending to destination." }
                }

                // Second Life Agni can deliver TeleportFailed via EventQueueGet rather than UDP.
                eqEvents.add(
                    mapOf(
                        "message" to "TeleportFailed",
                        "body" to mapOf(
                            "Info" to listOf(
                                mapOf(
                                    "AgentID" to clove.agent,
                                    "Reason" to "Destination region is full",
                                ),
                            ),
                        ),
                    ),
                )

                val err = notices.awaitStateValue(timeoutMs = 3_000, what = "TeleportFailed error notice") { list ->
                    list.filterIsInstance<ViewerNotice.Error>().firstOrNull()
                }
                assertEquals("Teleport failed: Destination region is full", err.text)
                assertEquals(TeleportPhase.FAILED, s.teleportSession.value?.phase)
                assertEquals(ConnectionState.CONNECTED, s.state.value)
                assertEquals("Clove", s.region.value?.name)
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun rebindActiveTransportRestartsStalledEventQueueAndDeliversTeleportFinish(): Unit = runBlocking {
        FakeSim("Clove", 1000, 1001).use { origin ->
            FakeSim("Destination", 2000, 2001).use { target ->
                val sc = scope()
                val seedFetches = AtomicInteger(0)
                val originEqPolls = AtomicInteger(0)
                val stalledPollStarted = CompletableDeferred<Unit>()
                val stalledPollCancelled = AtomicBoolean(false)
                val seenAcksOnOrigin = CopyOnWriteArrayList<Any?>()
                val deliverFinishOnNextPoll = AtomicBoolean(false)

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
                        url.endsWith("/origin/seed") -> {
                            if (seedFetches.incrementAndGet() == 1) {
                                HttpResponse(
                                    200,
                                    Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/origin/eq")).toByteArray(),
                                )
                            } else {
                                HttpResponse(404, ByteArray(0))
                            }
                        }

                        url.endsWith("/target/seed") -> HttpResponse(
                            200,
                            Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/target/eq")).toByteArray(),
                        )

                        url.endsWith("/origin/eq") -> {
                            val parsed = Llsd.parseXml(body) as? Map<*, *>
                            seenAcksOnOrigin += parsed?.get("ack")
                            when (originEqPolls.incrementAndGet()) {
                                1 -> HttpResponse(
                                    200,
                                    Llsd.toXml(mapOf("id" to 7, "events" to emptyList<Any>())).toByteArray(),
                                )

                                2 -> {
                                    // Simulate a half-open TCP socket stuck waiting for the long-poll timeout.
                                    stalledPollStarted.complete(Unit)
                                    try {
                                        delay(60_000)
                                        HttpResponse(499, ByteArray(0))
                                    } finally {
                                        stalledPollCancelled.set(true)
                                    }
                                }

                                else -> {
                                    if (deliverFinishOnNextPoll.compareAndSet(true, false)) {
                                        HttpResponse(
                                            200,
                                            Llsd.toXml(
                                                mapOf(
                                                    "id" to 8,
                                                    "events" to listOf(
                                                        mapOf(
                                                            "message" to "TeleportFinish",
                                                            "body" to mapOf(
                                                                "Info" to listOf(
                                                                    mapOf(
                                                                        "SimIP" to loopback,
                                                                        "SimPort" to target.socket.localPort,
                                                                        "SeedCapability" to "http://caps.test/target/seed",
                                                                    ),
                                                                ),
                                                            ),
                                                        ),
                                                    ),
                                                ),
                                            ).toByteArray(),
                                        )
                                    } else {
                                        awaitCancellation()
                                    }
                                }
                            }
                        }

                        url.endsWith("/target/eq") -> awaitCancellation()

                        else -> HttpResponse(404, ByteArray(0))
                    }
                }

                val s = ViewerSession(http = http, scope = sc, teleportTimeoutMs = 5_000L, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                try {
                    s.connect(login(origin, "http://caps.test/origin/seed"))
                    val _ = s.region.awaitStateValue(what = "Clove region") { it?.takeIf { r -> r.name == "Clove" } }
                    withTimeout(3_000) { stalledPollStarted.await() }

                    // Handover rebind must cancel the stalled poll, preserve ack=7, never re-POST the consumed seed,
                    // and immediately allow TeleportFinish to arrive on the fresh poll.
                    deliverFinishOnNextPoll.set(true)
                    assertTrue(s.rebindActiveTransport())
                    val _ = s.region.awaitStateValue(what = "Destination region") { it?.takeIf { r -> r.name == "Destination" } }

                    assertTrue("Expected stalled EventQueue poll to be cancelled on handover", stalledPollCancelled.get())
                    assertEquals("Single-use seed must not be re-POSTed on handover", 1, seedFetches.get())
                    assertTrue("Expected restarted EventQueue poll to preserve ack=7: $seenAcksOnOrigin", seenAcksOnOrigin.drop(2).contains(7))
                    assertEquals(ConnectionState.CONNECTED, s.state.value)
                    val _ = s.capabilities.awaitStateValue(what = "target EventQueueGet") { it["EventQueueGet"]?.takeIf { eq -> eq == "http://caps.test/target/eq" } }
                } finally {
                    s.logout()
                    sc.cancel()
                }
            }
        }
    }

    @Test
    fun postAutoReconnectSessionResetsEventQueueAndCompletesTeleport(): Unit = runBlocking {
        FakeSim("Clove", 1000, 1001).use { clove ->
            FakeSim("Arrival", 2000, 2001).use { arrival ->
                val sc = scope()
                val session1SeedFetches = AtomicInteger(0)
                val session2EqEvents = ScriptedEventQueue()
                val http = FakeHttp { url, _ ->
                    when {
                        url.endsWith("/s1/seed") -> {
                            if (session1SeedFetches.incrementAndGet() == 1) {
                                HttpResponse(200, Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/s1/eq")).toByteArray())
                            } else {
                                // Session 1 capabilities expired (exact Issue #89 sequence).
                                HttpResponse(404, ByteArray(0))
                            }
                        }

                        url.endsWith("/s1/eq") -> HttpResponse(404, ByteArray(0))

                        url.endsWith("/s2/seed") -> HttpResponse(
                            200,
                            Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/s2/eq")).toByteArray(),
                        )

                        url.endsWith("/s2/eq") -> session2EqEvents.pollResponse()

                        url.endsWith("/arrival/seed") -> HttpResponse(
                            200,
                            Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/arrival/eq")).toByteArray(),
                        )

                        url.endsWith("/arrival/eq") -> awaitCancellation()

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
                    teleportTimeoutMs = 5_000L,
                    endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                )
                val notices = s.notices.recordIn(sc)
                try {
                    // 1) Initial session disconnects due to expired capabilities.
                    s.connect(login(clove, "http://caps.test/s1/seed"))
                    val _ = notices.awaitStateValue(timeoutMs = 5_000, what = "expired capability disconnect notice") { list ->
                        list.filterIsInstance<ViewerNotice.Disconnected>()
                            .firstOrNull { it.reason.contains("expired", ignoreCase = true) }
                    }
                    val _ = s.state.awaitState(timeoutMs = 5_000, what = "DISCONNECTED") {
                        it == ConnectionState.DISCONNECTED
                    }
                    val noticesCountBeforeReconnect = notices.value.size

                    // 2) Auto-reconnect into Clove with a fresh seed and complete a teleport.
                    s.connect(login(clove, "http://caps.test/s2/seed"))
                    val _ = s.region.awaitStateValue(what = "Clove region") { it?.takeIf { r -> r.name == "Clove" } }
                    val _ = s.capabilities.awaitStateValue(what = "s2 EventQueueGet") { it["EventQueueGet"]?.takeIf { eq -> eq == "http://caps.test/s2/eq" } }

                    s.teleportHome()
                    val _ = clove.awaitState(what = "landmark request") { it.landmarkRequests.firstOrNull() }
                    clove.inject(Outgoing(Msg.TeleportStart, WireWriter().u32(0).toByteArray(), true))
                    clove.inject(
                        Outgoing(
                            Msg.TeleportProgress,
                            WireWriter().uuid(clove.agent).u32(0).str1("Sending to destination.").toByteArray(),
                            true,
                        ),
                    )
                    session2EqEvents.add(
                        mapOf(
                            "message" to "TeleportFinish",
                            "body" to mapOf(
                                "Info" to listOf(
                                    mapOf(
                                        "SimIP" to loopback,
                                        "SimPort" to arrival.socket.localPort,
                                        "SeedCapability" to "http://caps.test/arrival/seed",
                                    ),
                                ),
                            ),
                        ),
                    )

                    val _ = s.region.awaitStateValue(what = "Arrival region") { it?.takeIf { r -> r.name == "Arrival" } }
                    assertEquals(ConnectionState.CONNECTED, s.state.value)
                    val _ = s.capabilities.awaitStateValue(what = "arrival EventQueueGet") { it["EventQueueGet"]?.takeIf { eq -> eq == "http://caps.test/arrival/eq" } }
                    val postReconnectNotices = notices.value.drop(noticesCountBeforeReconnect)
                    assertTrue("No error notices expected after clean post-reconnect teleport: $postReconnectNotices", postReconnectNotices.none { it is ViewerNotice.Error })
                } finally {
                    s.logout()
                    sc.cancel()
                }
            }
        }
    }

    @Test
    fun eventQueueIsolatesPerEventExceptionAndHandlesHttp410(): Unit = runBlocking {
        val calls = AtomicInteger(0)
        val delivered = CopyOnWriteArrayList<String>()
        val errors = CopyOnWriteArrayList<String>()
        val http = FakeHttp { _, _ ->
            when (calls.incrementAndGet()) {
                1 -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "id" to 10,
                            "events" to listOf(
                                mapOf("message" to "BrokenEvent", "body" to emptyMap<String, Any?>()),
                                mapOf("message" to "TeleportFinish", "body" to mapOf("ok" to true)),
                            ),
                        ),
                    ).toByteArray(),
                )

                else -> HttpResponse(410, ByteArray(0))
            }
        }
        val sc = scope()
        try {
            val exit = withTimeout(5_000) {
                EventQueue(http = http, url = "http://caps.test/eq", baseBackoffMs = 1L).run(
                    scope = sc,
                    onEvent = { ev: SimEvent ->
                        if (ev.message == "BrokenEvent") throw IllegalStateException("malformed payload")
                        delivered += ev.message
                    },
                    onEventError = { name, _ -> errors += name },
                )
            }
            assertEquals(EventQueueExit.GONE_404, exit)
            assertEquals(listOf("BrokenEvent"), errors.toList())
            assertEquals(listOf("TeleportFinish"), delivered.toList())
        } finally {
            sc.cancel()
        }
    }

    @Test
    fun teleportFinishSupportsEdgeCaseLlsdTypesAndUdpFallback(): Unit = runBlocking {
        FakeSim("Origin", 1000, 1001).use { origin ->
            FakeSim("LlsdDest", 2000, 2001).use { llsdDest ->
                FakeSim("UdpDest", 3000, 3001).use { udpDest ->
                    val sc = scope()
                    val originEvents = ScriptedEventQueue()
                    val http = FakeHttp { url, _ ->
                        when {
                            url.endsWith("/origin/seed") -> HttpResponse(
                                200,
                                Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/origin/eq")).toByteArray(),
                            )

                            url.endsWith("/origin/eq") -> originEvents.pollResponse()

                            url.endsWith("/seed") -> HttpResponse(
                                200,
                                Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/dest/eq")).toByteArray(),
                            )

                            url.endsWith("/dest/eq") -> awaitCancellation()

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
                        endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                    )
                    try {
                        s.connect(login(origin, "http://caps.test/origin/seed"))
                        val _ = s.region.awaitStateValue(what = "Origin region") { it?.takeIf { r -> r.name == "Origin" } }
                        val _ = s.capabilities.awaitStateValue(what = "EventQueueGet") { it["EventQueueGet"] }

                        // 1) Malformed TeleportFinish logs telemetry instead of failing silently.
                        originEvents.add(
                            mapOf(
                                "message" to "TeleportFinish",
                                "body" to mapOf("Info" to listOf(mapOf("SimIP" to byteArrayOf(127, 0)))),
                            ),
                        )
                        val _ = recovery.telemetryLogs.awaitStateValue(what = "TELEPORT_FINISH_INVALID telemetry") { logs ->
                            logs.firstOrNull { it.code == "TELEPORT_FINISH_INVALID" }
                        }

                        // 2) SimIP as 32-bit little-endian int (127.0.0.1 == 0x0100007F) and SimPort as string.
                        val loopbackIntLe = (127) or (0 shl 8) or (0 shl 16) or (1 shl 24)
                        originEvents.add(
                            mapOf(
                                "message" to "TeleportFinish",
                                "body" to mapOf(
                                    "Info" to listOf(
                                        mapOf(
                                            "SimIP" to loopbackIntLe,
                                            "SimPort" to llsdDest.socket.localPort.toString(),
                                            "SeedCapability" to "http://caps.test/llsd/seed",
                                        ),
                                    ),
                                ),
                            ),
                        )
                        val _ = s.region.awaitStateValue(what = "LlsdDest region") { it?.takeIf { r -> r.name == "LlsdDest" } }

                        // 3) UDP Msg.TeleportFinish fallback.
                        val udpBody = WireWriter()
                            .uuid(llsdDest.agent)
                            .u32(0)
                            .bytes(loopback)
                            .u8((udpDest.socket.localPort ushr 8) and 0xFF)
                            .u8(udpDest.socket.localPort and 0xFF)
                            .u64((3000L * 256 shl 32) or (3001L * 256))
                            .str2("http://caps.test/udp/seed")
                            .u8(13)
                            .u32(0)
                            .toByteArray()
                        llsdDest.inject(Outgoing(Msg.TeleportFinish, udpBody, true))
                        val _ = s.region.awaitStateValue(what = "UdpDest region") { it?.takeIf { r -> r.name == "UdpDest" } }
                        assertEquals(ConnectionState.CONNECTED, s.state.value)
                    } finally {
                        s.logout()
                        sc.cancel()
                    }
                }
            }
        }
    }

    @Test
    fun teleportTimeoutTelemetryReportsStallStageAndEventQueueHealth(): Unit = runBlocking {
        FakeSim("Clove", 1000, 1001).use { clove ->
            val sc = scope()
            val eqPollCount = AtomicInteger(0)
            val firstEq499Sent = CompletableDeferred<Unit>()
            val http = FakeHttp { url, _ ->
                when {
                    url.endsWith("/seed") -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/eq")).toByteArray(),
                    )

                    url.endsWith("/eq") -> {
                        if (eqPollCount.incrementAndGet() == 1) {
                            firstEq499Sent.complete(Unit)
                            HttpResponse(499, ByteArray(0))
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
                teleportTimeoutMs = 300L,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                s.connect(login(clove, "http://caps.test/seed"))
                val _ = s.region.awaitStateValue(what = "Clove region") { it?.takeIf { r -> r.name == "Clove" } }
                val _ = s.capabilities.awaitStateValue(what = "EventQueueGet") { it["EventQueueGet"] }
                withTimeout(5_000) { firstEq499Sent.await() }

                // Case 1: Timeout before TeleportStart arrives.
                s.teleportHome()
                val timeout1 = recovery.telemetryLogs.awaitStateValue(timeoutMs = 3_000, what = "AWAITING_TELEPORT_START timeout") { logs ->
                    logs.firstOrNull {
                        it.code == "TELEPORT_TIMEOUT" && it.message.contains("stage=AWAITING_TELEPORT_START")
                    }
                }
                assertNotNull(timeout1)
                assertTrue(timeout1.message, timeout1.message.contains("eqActive=true"))
                assertTrue(timeout1.message, timeout1.message.contains("eqCap=true"))
                assertTrue(timeout1.message, timeout1.message.contains("eqLastStatus=499"))

                // Case 2: Timeout after TeleportProgress("Sending to destination.") while awaiting TeleportFinish.
                s.teleportHome()
                clove.inject(Outgoing(Msg.TeleportStart, WireWriter().u32(0).toByteArray(), true))
                clove.inject(
                    Outgoing(
                        Msg.TeleportProgress,
                        WireWriter().uuid(clove.agent).u32(0).str1("Sending to destination.").toByteArray(),
                        true,
                    ),
                )
                val timeout2 = recovery.telemetryLogs.awaitStateValue(timeoutMs = 3_000, what = "AWAITING_TELEPORT_FINISH timeout") { logs ->
                    logs.firstOrNull {
                        it.code == "TELEPORT_TIMEOUT" && it.message.contains("stage=AWAITING_TELEPORT_FINISH")
                    }
                }
                assertNotNull(timeout2)
                assertTrue(timeout2.message, timeout2.message.contains("lastProgress=Sending to destination."))
                assertTrue(timeout2.message, timeout2.message.contains("eqActive=true"))
                assertTrue(timeout2.message, timeout2.message.contains("eqCap=true"))
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }
}
