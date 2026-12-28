package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.net.BasicNetworkMonitor
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.ErrorRecoveryManager
import app.linkpoint.core.net.EventQueue
import app.linkpoint.core.net.EventQueueExit
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Tests for duration-gated EventQueue HTTP error backoff, in-loop seed capability
 * recovery, permanent 4xx seed escalation, and watchdog EventQueue liveness supervision.
 */
class EventQueueBackoffAndWatchdogTest {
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

    // ---- AC 1: Immediate 499/502 and all 503/504 apply backoff and exit MAX_FAILURES --------

    @Test
    fun immediate502And503And504ApplyBackoffWithoutPollSuccessAndExitMaxFailures(): Unit = runBlocking {
        for (status in listOf(499, 502, 503, 504)) {
            val nowMs = AtomicLong(10_000L)
            val pollWallTimes = CopyOnWriteArrayList<Long>()
            val pollSuccesses = AtomicInteger(0)
            val transientFailures = CopyOnWriteArrayList<Int>()
            val http = FakeHttp { _, _ ->
                pollWallTimes += System.nanoTime() / 1_000_000L
                // Simulate an immediate error response (10ms < 5_000ms threshold).
                nowMs.addAndGet(10L)
                HttpResponse(status, ByteArray(0))
            }
            val sc = scope()
            try {
                val exit = withTimeout(5_000L) {
                    EventQueue(
                        http = http,
                        url = "http://caps.test/eq",
                        maxTransientFailures = 4,
                        baseBackoffMs = 30L,
                        clock = { nowMs.get() },
                        minHeldPollMs = 5_000L,
                    ).run(
                        scope = sc,
                        onEvent = {},
                        onPollSuccess = { pollSuccesses.incrementAndGet() },
                        onTransientFailure = { count, _ -> transientFailures += count },
                    )
                }
                assertEquals("HTTP $status must exit MAX_FAILURES", EventQueueExit.MAX_FAILURES, exit)
                assertEquals("HTTP $status must not invoke onPollSuccess", 0, pollSuccesses.get())
                assertEquals("HTTP $status must record consecutive failures", listOf(1, 2, 3, 4), transientFailures.toList())
                assertEquals(4, pollWallTimes.size)
                // Bounded exponential backoff: 30ms + 60ms + 120ms = 210ms total between poll 1 and poll 4.
                val totalWallElapsed = pollWallTimes.last() - pollWallTimes.first()
                assertTrue(
                    "HTTP $status must back off between retries (expected >= 150ms, was ${totalWallElapsed}ms)",
                    totalWallElapsed >= 150L,
                )
            } finally {
                sc.cancel()
            }
        }
    }

    @Test
    fun held503And504AreStillTreatedAsTransientFailures(): Unit = runBlocking {
        for (status in listOf(503, 504)) {
            val nowMs = AtomicLong(1_000L)
            val pollSuccesses = AtomicInteger(0)
            val transientFailures = CopyOnWriteArrayList<Int>()
            val http = FakeHttp { _, _ ->
                // Even when held past minHeldPollMs, 503/504 are always transient failures.
                nowMs.addAndGet(10_000L)
                HttpResponse(status, ByteArray(0))
            }
            val sc = scope()
            try {
                val exit = withTimeout(5_000L) {
                    EventQueue(
                        http = http,
                        url = "http://caps.test/eq",
                        maxTransientFailures = 3,
                        baseBackoffMs = 5L,
                        clock = { nowMs.get() },
                        minHeldPollMs = 5_000L,
                    ).run(
                        scope = sc,
                        onEvent = {},
                        onPollSuccess = { pollSuccesses.incrementAndGet() },
                        onTransientFailure = { count, _ -> transientFailures += count },
                    )
                }
                assertEquals(EventQueueExit.MAX_FAILURES, exit)
                assertEquals(0, pollSuccesses.get())
                assertEquals(listOf(1, 2, 3), transientFailures.toList())
            } finally {
                sc.cancel()
            }
        }
    }

    // ---- AC 2: Held 499/502 >= minHeldPollMs reset failures and invoke onPollSuccess --------

    @Test
    fun held499And502ResetFailuresAndInvokeOnPollSuccess(): Unit = runBlocking {
        for (heldStatus in listOf(499, 502)) {
            val nowMs = AtomicLong(1_000L)
            val calls = AtomicInteger(0)
            val pollSuccesses = AtomicInteger(0)
            val failureCounts = CopyOnWriteArrayList<Int>()
            val http = FakeHttp { _, _ ->
                when (calls.incrementAndGet()) {
                    1 -> {
                        // Immediate 502 failure -> failures = 1
                        nowMs.addAndGet(5L)
                        HttpResponse(502, ByteArray(0))
                    }

                    2 -> {
                        // Held poll lasting exactly minHeldPollMs -> resets failures to 0, invokes onPollSuccess
                        nowMs.addAndGet(5_000L)
                        HttpResponse(heldStatus, ByteArray(0))
                    }

                    3 -> {
                        // Another immediate failure -> failures must be 1 again (proving reset)
                        nowMs.addAndGet(5L)
                        HttpResponse(503, ByteArray(0))
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }
            val sc = scope()
            try {
                val exit = withTimeout(5_000L) {
                    EventQueue(
                        http = http,
                        url = "http://caps.test/eq",
                        maxTransientFailures = 5,
                        baseBackoffMs = 5L,
                        clock = { nowMs.get() },
                        minHeldPollMs = 5_000L,
                    ).run(
                        scope = sc,
                        onEvent = {},
                        onPollSuccess = { pollSuccesses.incrementAndGet() },
                        onTransientFailure = { count, _ -> failureCounts += count },
                    )
                }
                assertEquals(EventQueueExit.GONE_404, exit)
                assertEquals("Held HTTP $heldStatus must invoke onPollSuccess once", 1, pollSuccesses.get())
                assertEquals(
                    "Held HTTP $heldStatus must reset failure counter back to 0",
                    listOf(1, 1),
                    failureCounts.toList(),
                )
            } finally {
                sc.cancel()
            }
        }
    }

    // ---- AC 3: Transient seed-fetch failures >7s recover inside capsJob ---------------------

    @Test
    fun transientSeedFetchFailuresExceedingSevenSecondsRecoverInsideCapsJob(): Unit = runBlocking {
        FakeSim("SeedRetrySim", 1000, 1001).use { sim ->
            val sc = scope()
            val seedAttempts = AtomicInteger(0)
            val firstSeedAttemptAt = AtomicLong(0L)
            val eqPolls = AtomicInteger(0)
            val httpSignal = TestSignal()
            val http = FakeHttp { url, _ ->
                when {
                    url.endsWith("/seed") -> {
                        val attempt = seedAttempts.incrementAndGet()
                        httpSignal.signal()
                        val now = System.nanoTime() / 1_000_000L
                        firstSeedAttemptAt.compareAndSet(0L, now)
                        // Fail for more than 7 seconds (and more than the old 3-attempt ErrorRecoveryManager cap).
                        if (now - firstSeedAttemptAt.get() < 7_200L || attempt <= 4) {
                            HttpResponse(503, ByteArray(0))
                        } else {
                            HttpResponse(
                                200,
                                Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/eq")).toByteArray(),
                            )
                        }
                    }

                    url.endsWith("/eq") -> {
                        val poll = eqPolls.incrementAndGet()
                        httpSignal.signal()
                        if (poll == 1) {
                            HttpResponse(
                                200,
                                Llsd.toXml(
                                    mapOf(
                                        "id" to 1,
                                        "events" to listOf(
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
                // 500ms base -> 0.5 + 1 + 2 + 4 = 7.5s across 4 failed attempts, completing on attempt 5.
                eventQueueBaseBackoffMs = 500L,
                eventQueueMinHeldPollMs = 30L,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                s.connect(login(sim, "http://caps.test/seed"))
                val _ = s.capabilities.awaitStateValue(timeoutMs = 15_000L, what = "EventQueueGet capability") {
                    it["EventQueueGet"]?.takeIf { eq -> eq == "http://caps.test/eq" }
                }
                val _ = httpSignal.awaitValue(timeoutMs = 5_000L, what = "first EQ poll") { eqPolls.get().takeIf { it >= 1 } }
                val elapsed = System.nanoTime() / 1_000_000L - firstSeedAttemptAt.get()
                assertTrue("Expected recovery after >7s of transient seed failures (elapsed=${elapsed}ms)", elapsed >= 7_000L)
                assertTrue("Expected >4 seed attempts before recovery, got ${seedAttempts.get()}", seedAttempts.get() >= 5)
                assertEquals(ConnectionState.CONNECTED, s.state.value)
                assertTrue(
                    "Transient seed retries must stay in capsJob instead of exhausting ErrorRecoveryManager",
                    recovery.telemetryLogs.value.none { it.code == "CAPS_FETCH_EXHAUSTED" },
                )
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun seedFetchPausesWhileOfflineWithoutExhaustingRetryBudget(): Unit = runBlocking {
        FakeSim("SeedOfflineSim", 1000, 1001).use { sim ->
            val sc = scope()
            val monitor = BasicNetworkMonitor(initialOnline = true)
            val recovery = ErrorRecoveryManager(monitor, sc)
            val seedAttempts = AtomicInteger(0)
            val allowSeedSuccess = AtomicBoolean(false)
            val eqPolls = AtomicInteger(0)
            val httpSignal = TestSignal()
            val http = FakeHttp { url, _ ->
                when {
                    url.endsWith("/seed") -> {
                        val n = seedAttempts.incrementAndGet()
                        httpSignal.signal()
                        if (n == 1) {
                            monitor.setOnlineStatus(false)
                            HttpResponse(503, ByteArray(0))
                        } else if (allowSeedSuccess.get()) {
                            HttpResponse(
                                200,
                                Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/eq")).toByteArray(),
                            )
                        } else {
                            HttpResponse(503, ByteArray(0))
                        }
                    }

                    url.endsWith("/eq") -> {
                        eqPolls.incrementAndGet()
                        httpSignal.signal()
                        awaitCancellation()
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }
            val s = ViewerSession(
                http = http,
                scope = sc,
                networkMonitor = monitor,
                errorRecoveryManager = recovery,
                eventQueueBaseBackoffMs = 10L,
                eventQueueMinHeldPollMs = 30L,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                s.connect(login(sim, "http://caps.test/seed"))
                val _ = httpSignal.awaitValue(what = "first seed attempt") { seedAttempts.get().takeIf { it == 1 } }
                // Stay offline for 200ms; no additional retries should fire while offline.
                delay(200)
                assertEquals("Must not retry seed capability while offline", 1, seedAttempts.get())

                allowSeedSuccess.set(true)
                monitor.setOnlineStatus(true)
                val _ = s.capabilities.awaitStateValue(what = "EventQueueGet capability") { it["EventQueueGet"] }
                val _ = httpSignal.awaitValue(what = "first EQ poll") { eqPolls.get().takeIf { it >= 1 } }
                assertEquals(ConnectionState.CONNECTED, s.state.value)
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun permanentNon404SeedErrorRecordsTelemetryAndDisconnectsCleanly(): Unit = runBlocking {
        FakeSim("Seed403Sim", 1000, 1001).use { sim ->
            val sc = scope()
            val seedAttempts = AtomicInteger(0)
            val http = FakeHttp { url, _ ->
                if (url.endsWith("/seed")) {
                    seedAttempts.incrementAndGet()
                    HttpResponse(403, ByteArray(0))
                } else {
                    HttpResponse(404, ByteArray(0))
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
            val notices = s.notices.recordIn(sc)
            try {
                s.connect(login(sim, "http://caps.test/seed"))
                val disconnected = notices.awaitStateValue(timeoutMs = 5_000L, what = "Disconnected notice") { list ->
                    list.filterIsInstance<ViewerNotice.Disconnected>().firstOrNull()
                }
                val _ = s.state.awaitState(timeoutMs = 5_000L, what = "DISCONNECTED state") {
                    it == ConnectionState.DISCONNECTED
                }
                assertTrue(disconnected.reason, disconnected.reason.contains("403"))
                assertEquals("Permanent 403 seed error must not be retried", 1, seedAttempts.get())
                assertTrue(
                    "Permanent 403 seed error must log CAPS_FETCH_GONE telemetry",
                    recovery.telemetryLogs.value.any { it.code == "CAPS_FETCH_GONE" },
                )
            } finally {
                s.cancelConnection()
                sc.cancel()
            }
        }
    }

    // ---- AC 4: Watchdog detects inactive or stalled capsJob and delivers next EQ message ----

    @Test
    fun watchdogRestartsInactiveCapsJobPreservingAckAndDeliversSubsequentEvent(): Unit = runBlocking {
        FakeSim("WatchdogInactiveSim", 1000, 1001).use { sim ->
            val sc = scope()
            val seedFetches = AtomicInteger(0)
            val eqPolls = AtomicInteger(0)
            val seenAcks = CopyOnWriteArrayList<Any?>()
            val firstPollComplete = CompletableDeferred<Unit>()
            val deliverAfterRestart = AtomicBoolean(false)
            val eqSignal = TestSignal()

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
                        val n = eqPolls.incrementAndGet()
                        eqSignal.signal()
                        if (n == 1) {
                            firstPollComplete.complete(Unit)
                            HttpResponse(200, Llsd.toXml(mapOf("id" to 55, "events" to emptyList<Any>())).toByteArray())
                        } else if (deliverAfterRestart.compareAndSet(true, false)) {
                            HttpResponse(
                                200,
                                Llsd.toXml(
                                    mapOf(
                                        "id" to 56,
                                        "events" to listOf(
                                            mapOf(
                                                "message" to "TeleportFailed",
                                                "body" to mapOf(
                                                    "Info" to listOf(
                                                        mapOf(
                                                            "AgentID" to sim.agent,
                                                            "Reason" to "Recovered via watchdog",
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

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val monitor = BasicNetworkMonitor(initialOnline = true)
            val recovery = ErrorRecoveryManager(monitor, sc)
            val s = ViewerSession(
                http = http,
                scope = sc,
                watchdogIntervalMs = 80L,
                networkMonitor = monitor,
                errorRecoveryManager = recovery,
                eventQueueBaseBackoffMs = 5L,
                eventQueueMinHeldPollMs = 30L,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            val notices = s.notices.recordIn(sc)
            try {
                s.connect(login(sim, "http://caps.test/seed"))
                withTimeout(5_000L) { firstPollComplete.await() }
                val _ = eqSignal.awaitValue(what = "second EQ poll") { eqPolls.get().takeIf { it >= 2 } }

                // Simulate capsJob dying unexpectedly while UDP stays CONNECTED.
                deliverAfterRestart.set(true)
                s.cancelCapsJobForTesting()

                val notice = notices.awaitStateValue(timeoutMs = 5_000L, what = "watchdog recovery notice") { list ->
                    list.filterIsInstance<ViewerNotice.Error>()
                        .firstOrNull { it.text.contains("Recovered via watchdog") }
                }
                assertTrue(notice.text.contains("Recovered via watchdog"))
                assertEquals(ConnectionState.CONNECTED, s.state.value)
                assertEquals("Single-use seed must not be re-POSTed by watchdog", 1, seedFetches.get())
                assertTrue("Watchdog restart must preserve ack=55: $seenAcks", seenAcks.last() == 55 || seenAcks.contains(55))
                val _ = recovery.telemetryLogs.awaitState(
                    timeoutMs = 5_000L,
                    what = "EVENT_QUEUE_WATCHDOG_RECOVERY telemetry",
                ) { logs -> logs.any { it.code == "EVENT_QUEUE_WATCHDOG_RECOVERY" } }
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun watchdogRestartsStalledCapsJobPreservingAckAndDeliversSubsequentEvent(): Unit = runBlocking {
        FakeSim("WatchdogStalledSim", 1000, 1001).use { sim ->
            val sc = scope()
            val seedFetches = AtomicInteger(0)
            val eqPolls = AtomicInteger(0)
            val seenAcks = CopyOnWriteArrayList<Any?>()
            val stalledPollStarted = CompletableDeferred<Unit>()
            val stalledPollCancelled = CompletableDeferred<Unit>()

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
                        when (eqPolls.incrementAndGet()) {
                            1 -> HttpResponse(200, Llsd.toXml(mapOf("id" to 88, "events" to emptyList<Any>())).toByteArray())

                            2 -> {
                                stalledPollStarted.complete(Unit)
                                try {
                                    delay(60_000L)
                                    HttpResponse(499, ByteArray(0))
                                } finally {
                                    val _ = stalledPollCancelled.complete(Unit)
                                }
                            }

                            3 -> HttpResponse(
                                200,
                                Llsd.toXml(
                                    mapOf(
                                        "id" to 89,
                                        "events" to listOf(
                                            mapOf(
                                                "message" to "TeleportFailed",
                                                "body" to mapOf(
                                                    "Info" to listOf(
                                                        mapOf(
                                                            "AgentID" to sim.agent,
                                                            "Reason" to "Recovered after stall",
                                                        ),
                                                    ),
                                                ),
                                            ),
                                        ),
                                    ),
                                ).toByteArray(),
                            )

                            else -> awaitCancellation()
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
                watchdogIntervalMs = 60L,
                networkMonitor = monitor,
                errorRecoveryManager = recovery,
                eventQueueBaseBackoffMs = 5L,
                eventQueueMinHeldPollMs = 30L,
                eventQueueStaleTimeoutMs = 250L,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            val notices = s.notices.recordIn(sc)
            try {
                s.connect(login(sim, "http://caps.test/seed"))
                withTimeout(5_000L) { stalledPollStarted.await() }

                val notice = notices.awaitStateValue(timeoutMs = 5_000L, what = "stall recovery notice") { list ->
                    list.filterIsInstance<ViewerNotice.Error>()
                        .firstOrNull { it.text.contains("Recovered after stall") }
                }
                assertTrue(notice.text.contains("Recovered after stall"))
                withTimeout(5_000L) { stalledPollCancelled.await() }
                assertEquals("Single-use seed must not be re-POSTed by watchdog", 1, seedFetches.get())
                assertEquals("Restarted poll #3 must preserve ack=88", 88, seenAcks[2])
                assertEquals(ConnectionState.CONNECTED, s.state.value)
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }

    // ---- AC 5: Repeated watchdog recovery failures disconnect cleanly -----------------------

    @Test
    fun repeatedWatchdogEventQueueRecoveryFailuresDisconnectCleanly(): Unit = runBlocking {
        FakeSim("WatchdogEscalateSim", 1000, 1001).use { sim ->
            val sc = scope()
            val seedFetches = AtomicInteger(0)
            val eqPolls = AtomicInteger(0)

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
                        eqPolls.incrementAndGet()
                        // Every EventQueue poll stalls indefinitely without ever succeeding.
                        delay(60_000L)
                        HttpResponse(499, ByteArray(0))
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val monitor = BasicNetworkMonitor(initialOnline = true)
            val recovery = ErrorRecoveryManager(monitor, sc)
            val s = ViewerSession(
                http = http,
                scope = sc,
                watchdogIntervalMs = 50L,
                networkMonitor = monitor,
                errorRecoveryManager = recovery,
                eventQueueBaseBackoffMs = 5L,
                eventQueueStaleTimeoutMs = 180L,
                maxEventQueueWatchdogRecoveries = 2,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            val notices = s.notices.recordIn(sc)
            try {
                s.connect(login(sim, "http://caps.test/seed"))
                val disconnected = notices.awaitStateValue(timeoutMs = 5_000L, what = "Disconnected notice") { list ->
                    list.filterIsInstance<ViewerNotice.Disconnected>().firstOrNull()
                }
                val _ = s.state.awaitState(timeoutMs = 5_000L, what = "DISCONNECTED state") {
                    it == ConnectionState.DISCONNECTED
                }
                assertTrue(disconnected.reason, disconnected.reason.contains("event queue", ignoreCase = true))
                assertEquals("Consumed seed must never be re-POSTed on watchdog escalation", 1, seedFetches.get())
                // Seed consumed + EventQueueGet cap present: Joe's #32 call escalates after
                // the first failed restart. Initial poll + 1 watchdog restart = 2 polls
                // before disconnecting on the 2nd stall for fresh-seed auto-relogin.
                assertEquals(2, eqPolls.get())
                val watchdogLogs = recovery.telemetryLogs.value
                    .filter { it.code == "EVENT_QUEUE_WATCHDOG_RECOVERY" }
                    .reversed()
                assertEquals(
                    "Expected one restart followed by one give-up: ${watchdogLogs.map { it.message }}",
                    2,
                    watchdogLogs.size,
                )
                assertTrue(
                    "First watchdog log must label action=restart: ${watchdogLogs[0].message}",
                    watchdogLogs[0].message.contains("action=restart"),
                )
                assertTrue(
                    "Second watchdog log must label action=give-up: ${watchdogLogs[1].message}",
                    watchdogLogs[1].message.contains("action=give-up"),
                )
                assertTrue(
                    "Telemetry must never print misleading 3/2 ratio: ${watchdogLogs.map { it.message }}",
                    watchdogLogs.none { it.message.contains("3/2") },
                )
                assertFalse("Capabilities must be cleared on disconnect", s.capabilities.value.isNotEmpty())
            } finally {
                s.cancelConnection()
                sc.cancel()
            }
        }
    }

    // ---- AC 6: Non-connect SocketTimeoutException escalates to MAX_FAILURES -----------------

    @Test
    fun nonConnectSocketTimeoutIncrementsFailuresSkipsPollSuccessAppliesBackoffAndExitsMaxFailures(): Unit = runBlocking {
        val pollWallTimes = CopyOnWriteArrayList<Long>()
        val pollSuccesses = AtomicInteger(0)
        val transientFailures = CopyOnWriteArrayList<Int>()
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
            ): HttpResponse {
                val parsed = Llsd.parseXml(body) as? Map<*, *>
                seenAcks += parsed?.get("ack")
                pollWallTimes += System.nanoTime() / 1_000_000L
                throw SocketTimeoutException("Read timed out")
            }
        }
        val sc = scope()
        try {
            val exit = withTimeout(5_000L) {
                EventQueue(
                    http = http,
                    url = "http://caps.test/eq",
                    maxTransientFailures = 4,
                    baseBackoffMs = 30L,
                    initialAck = 42,
                ).run(
                    scope = sc,
                    onEvent = {},
                    onPollSuccess = { pollSuccesses.incrementAndGet() },
                    onTransientFailure = { count, _ -> transientFailures += count },
                )
            }
            assertEquals(EventQueueExit.MAX_FAILURES, exit)
            assertEquals("Read timeout must never invoke onPollSuccess", 0, pollSuccesses.get())
            assertEquals(listOf(1, 2, 3, 4), transientFailures.toList())
            assertEquals(listOf(42, 42, 42, 42), seenAcks.toList())
            // Bounded exponential backoff: 30ms + 60ms + 120ms = 210ms total between poll 1 and poll 4.
            val totalWallElapsed = pollWallTimes.last() - pollWallTimes.first()
            assertTrue(
                "Read timeout must back off exponentially (expected >= 150ms, was ${totalWallElapsed}ms)",
                totalWallElapsed >= 150L,
            )
        } finally {
            sc.cancel()
        }
    }

    @Test
    fun socketTimeoutWhileOfflinePausesWithoutConsumingTransientFailureBudget(): Unit = runBlocking {
        val online = MutableStateFlow(true)
        val calls = AtomicInteger(0)
        val callSignal = TestSignal()
        val transientFailures = CopyOnWriteArrayList<Int>()
        val http = FakeHttp { _, _ ->
            when (calls.incrementAndGet().also { callSignal.signal() }) {
                1 -> {
                    online.value = false
                    throw SocketTimeoutException("Read timed out")
                }

                2 -> HttpResponse(200, Llsd.toXml(mapOf("id" to 1, "events" to emptyList<Any>())).toByteArray())

                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val sc = scope()
        try {
            val exitJob = CompletableDeferred<EventQueueExit>()
            sc.launch {
                val exit = EventQueue(
                    http = http,
                    url = "http://caps.test/eq",
                    isOnline = online,
                    maxTransientFailures = 1,
                    baseBackoffMs = 5L,
                ).run(
                    scope = sc,
                    onEvent = {},
                    onTransientFailure = { count, _ -> transientFailures += count },
                )
                exitJob.complete(exit)
            }
            val _ = callSignal.awaitValue(what = "first offline EQ poll") { calls.get().takeIf { it == 1 } }
            delay(100L)
            assertEquals("Must remain paused while offline", 1, calls.get())
            assertTrue("Offline timeout must not burn transient failure budget", transientFailures.isEmpty())

            online.value = true
            val exit = withTimeout(5_000L) { exitJob.await() }
            assertEquals(EventQueueExit.GONE_404, exit)
        } finally {
            sc.cancel()
        }
    }

    // ---- AC 7: Repeated read timeouts in ViewerSession trigger watchdog recovery & disconnect

    @Test
    fun repeatedReadTimeoutsAllowWatchdogRestartPreservingAckWithoutRePostingSeed(): Unit = runBlocking {
        FakeSim("ReadTimeoutRecoverSim", 1000, 1001).use { sim ->
            val sc = scope()
            val seedFetches = AtomicInteger(0)
            val eqPolls = AtomicInteger(0)
            val seenAcks = CopyOnWriteArrayList<Any?>()
            val watchdogTriggered = AtomicBoolean(false)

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
                        val n = eqPolls.incrementAndGet()
                        when {
                            n == 1 -> HttpResponse(200, Llsd.toXml(mapOf("id" to 77, "events" to emptyList<Any>())).toByteArray())

                            !watchdogTriggered.get() -> {
                                delay(40L)
                                throw SocketTimeoutException("Read timed out")
                            }

                            else -> {
                                // After watchdog restarts capsJob, deliver an event proving recovery.
                                if (watchdogTriggered.compareAndSet(true, false)) {
                                    HttpResponse(
                                        200,
                                        Llsd.toXml(
                                            mapOf(
                                                "id" to 78,
                                                "events" to listOf(
                                                    mapOf(
                                                        "message" to "TeleportFailed",
                                                        "body" to mapOf(
                                                            "Info" to listOf(
                                                                mapOf(
                                                                    "AgentID" to sim.agent,
                                                                    "Reason" to "Recovered after read timeouts",
                                                                ),
                                                            ),
                                                        ),
                                                    ),
                                                ),
                                            ),
                                        ).toByteArray(),
                                    )
                                } else {
                                    delay(50L)
                                    HttpResponse(499, ByteArray(0))
                                }
                            }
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
                watchdogIntervalMs = 50L,
                networkMonitor = monitor,
                errorRecoveryManager = recovery,
                eventQueueBaseBackoffMs = 20L,
                eventQueueMinHeldPollMs = 30L,
                eventQueueStaleTimeoutMs = 220L,
                maxEventQueueWatchdogRecoveries = 2,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            val notices = s.notices.recordIn(sc)
            try {
                s.connect(login(sim, "http://caps.test/seed"))
                // Wait until the watchdog fires at least one recovery after repeated read timeouts.
                val _ = recovery.telemetryLogs.awaitStateValue(timeoutMs = 5_000L, what = "EVENT_QUEUE_WATCHDOG_RECOVERY") { logs ->
                    logs.firstOrNull { it.code == "EVENT_QUEUE_WATCHDOG_RECOVERY" }
                }
                watchdogTriggered.set(true)

                val notice = notices.awaitStateValue(timeoutMs = 5_000L, what = "Recovered after read timeouts notice") { list ->
                    list.filterIsInstance<ViewerNotice.Error>()
                        .firstOrNull { it.text.contains("Recovered after read timeouts") }
                }
                assertTrue(notice.text.contains("Recovered after read timeouts"))
                assertEquals(ConnectionState.CONNECTED, s.state.value)
                assertEquals("Consumed seed must not be re-POSTed on read-timeout watchdog restart", 1, seedFetches.get())
                assertTrue("Watchdog restart must preserve ack=77: $seenAcks", seenAcks.drop(1).all { it == 77 || it == 78 })
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun repeatedReadTimeoutsDisconnectCleanlyAfterMaxWatchdogRecoveries(): Unit = runBlocking {
        FakeSim("ReadTimeoutDisconnectSim", 1000, 1001).use { sim ->
            val sc = scope()
            val seedFetches = AtomicInteger(0)
            val eqPolls = AtomicInteger(0)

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
                        eqPolls.incrementAndGet()
                        delay(40L)
                        throw SocketTimeoutException("Read timed out")
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val monitor = BasicNetworkMonitor(initialOnline = true)
            val recovery = ErrorRecoveryManager(monitor, sc)
            val s = ViewerSession(
                http = http,
                scope = sc,
                watchdogIntervalMs = 50L,
                networkMonitor = monitor,
                errorRecoveryManager = recovery,
                eventQueueBaseBackoffMs = 30L,
                eventQueueStaleTimeoutMs = 180L,
                maxEventQueueWatchdogRecoveries = ViewerSession.DEFAULT_MAX_EVENT_QUEUE_WATCHDOG_RECOVERIES,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            val notices = s.notices.recordIn(sc)
            try {
                s.connect(login(sim, "http://caps.test/seed"))
                val disconnected = notices.awaitStateValue(timeoutMs = 5_000L, what = "Disconnected notice") { list ->
                    list.filterIsInstance<ViewerNotice.Disconnected>().firstOrNull()
                }
                val _ = s.state.awaitState(timeoutMs = 5_000L, what = "DISCONNECTED state") {
                    it == ConnectionState.DISCONNECTED
                }
                assertTrue(disconnected.reason, disconnected.reason.contains("event queue", ignoreCase = true))
                assertEquals("Consumed seed must never be re-POSTed on read-timeout escalation", 1, seedFetches.get())
                assertTrue("Expected multiple read-timeout polls before disconnect", eqPolls.get() >= 2)
                val watchdogLogs = recovery.telemetryLogs.value
                    .filter { it.code == "EVENT_QUEUE_WATCHDOG_RECOVERY" }
                    .reversed()
                assertEquals(
                    "Consumed-seed read timeouts must disconnect after first failed restart: ${watchdogLogs.map { it.message }}",
                    2,
                    watchdogLogs.size,
                )
                assertTrue(
                    "First watchdog log must label action=restart: ${watchdogLogs[0].message}",
                    watchdogLogs[0].message.contains("action=restart"),
                )
                assertTrue(
                    "Second watchdog log must label action=give-up: ${watchdogLogs[1].message}",
                    watchdogLogs[1].message.contains("action=give-up"),
                )
                assertTrue(
                    "Telemetry must never contain misleading 3/2: ${watchdogLogs.map { it.message }}",
                    recovery.telemetryLogs.value.none { it.message.contains("3/2") },
                )
                val failureLogs = recovery.telemetryLogs.value.filter { it.code == "EVENT_QUEUE_FAILURE" }
                assertTrue(
                    "Expected every transient failure logged (including failures > 1): ${failureLogs.map { it.message }}",
                    failureLogs.any { it.message.contains("failures=2") },
                )
                assertTrue(
                    "Every transient failure log must include recoveries: ${failureLogs.map { it.message }}",
                    failureLogs.all { it.message.contains("recoveries=") },
                )
                assertFalse("Capabilities must be cleared on disconnect", s.capabilities.value.isNotEmpty())
            } finally {
                s.cancelConnection()
                sc.cancel()
            }
        }
    }

    @Test
    fun stackOverflowErrorInEventQueueUsesTransientFailureBackoffPath(): Unit = runBlocking {
        val transientFailures = CopyOnWriteArrayList<Pair<Int, String?>>()
        var errorMsg: String? = null
        val http = FakeHttp { _, _ ->
            throw StackOverflowError("deep xml")
        }
        val sc = scope()
        try {
            val exit = withTimeout(5_000L) {
                EventQueue(
                    http = http,
                    url = "http://caps.test/eq",
                    maxTransientFailures = 3,
                    baseBackoffMs = 10L,
                ).run(
                    scope = sc,
                    onEvent = {},
                    onError = { errorMsg = it },
                    onTransientFailure = { count, reason -> transientFailures += (count to reason) },
                )
            }
            assertEquals(EventQueueExit.MAX_FAILURES, exit)
            assertEquals(listOf(1, 2, 3), transientFailures.map { it.first })
            assertTrue(transientFailures.all { it.second?.contains("deep xml") == true })
            assertTrue(errorMsg?.contains("deep xml") == true)
        } finally {
            sc.cancel()
        }
    }

    @Test
    fun rebindActiveTransportEvictsIdleHttpConnectionsBeforeRestartingEventQueue(): Unit = runBlocking {
        FakeSim("RebindEvictSim", 1000, 1001).use { sim ->
            val sc = scope()
            val seedFetches = AtomicInteger(0)
            val eqPolls = AtomicInteger(0)
            val events = CopyOnWriteArrayList<String>()
            val firstPollStarted = CompletableDeferred<Unit>()
            val secondPollStarted = CompletableDeferred<Unit>()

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
                        val n = eqPolls.incrementAndGet()
                        val _ = events.add("eq_poll_$n")
                        if (n == 1) {
                            val _ = firstPollStarted.complete(Unit)
                        } else if (n == 2) {
                            val _ = secondPollStarted.complete(Unit)
                        }
                        awaitCancellation()
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }

                override fun evictIdleConnections() {
                    val _ = events.add("evict")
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
                s.connect(login(sim, "http://caps.test/seed"))
                withTimeout(5_000L) { firstPollStarted.await() }

                assertTrue("rebindActiveTransport must succeed", s.rebindActiveTransport())
                withTimeout(5_000L) { secondPollStarted.await() }

                val evictIndex = events.indexOf("evict")
                val secondPollIndex = events.indexOf("eq_poll_2")
                assertTrue("Expected evictIdleConnections() to be called on rebind: $events", evictIndex >= 0)
                assertTrue(
                    "evictIdleConnections() must run before restarted EventQueueGet poll: $events",
                    evictIndex < secondPollIndex,
                )
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun watchdogEvictsIdleHttpConnectionsBeforeRestartingStalledEventQueue(): Unit = runBlocking {
        FakeSim("WatchdogEvictSim", 1000, 1001).use { sim ->
            val sc = scope()
            val seedFetches = AtomicInteger(0)
            val eqPolls = AtomicInteger(0)
            val events = CopyOnWriteArrayList<String>()
            val firstPollStarted = CompletableDeferred<Unit>()
            val restartedPollStarted = CompletableDeferred<Unit>()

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
                        val n = eqPolls.incrementAndGet()
                        val _ = events.add("eq_poll_$n")
                        when (n) {
                            1 -> {
                                val _ = firstPollStarted.complete(Unit)
                                delay(60_000L)
                                HttpResponse(499, ByteArray(0))
                            }

                            2 -> {
                                val _ = restartedPollStarted.complete(Unit)
                                HttpResponse(200, Llsd.toXml(mapOf("id" to 1, "events" to emptyList<Any>())).toByteArray())
                            }

                            else -> awaitCancellation()
                        }
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }

                override fun evictIdleConnections() {
                    val _ = events.add("evict")
                }
            }

            val monitor = BasicNetworkMonitor(initialOnline = true)
            val recovery = ErrorRecoveryManager(monitor, sc)
            val s = ViewerSession(
                http = http,
                scope = sc,
                watchdogIntervalMs = 50L,
                networkMonitor = monitor,
                errorRecoveryManager = recovery,
                eventQueueBaseBackoffMs = 5L,
                eventQueueStaleTimeoutMs = 180L,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                s.connect(login(sim, "http://caps.test/seed"))
                withTimeout(5_000L) { firstPollStarted.await() }
                withTimeout(5_000L) { restartedPollStarted.await() }

                val firstPollIndex = events.indexOf("eq_poll_1")
                val evictIndex = events.indexOf("evict")
                val restartedPollIndex = events.indexOf("eq_poll_2")
                assertTrue("Expected evictIdleConnections() on watchdog restart: $events", evictIndex > firstPollIndex)
                assertTrue(
                    "evictIdleConnections() must run before watchdog restarts EventQueueGet: $events",
                    evictIndex < restartedPollIndex,
                )
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun unconsumedSeedPathKeepsSecondWatchdogRestartBeforeDisconnect(): Unit = runBlocking {
        FakeSim("UnconsumedSeedWatchdogSim", 1000, 1001).use { sim ->
            val sc = scope()
            val seedAttempts = AtomicInteger(0)
            val seedSignal = TestSignal()

            val http = FakeHttp { url, _ ->
                if (url.endsWith("/seed")) {
                    val attempt = seedAttempts.incrementAndGet()
                    seedSignal.signal()
                    if (attempt <= 3) {
                        // Hang until capsJob is cancelled so seedCapabilityConsumed stays false.
                        awaitCancellation()
                    } else {
                        HttpResponse(404, ByteArray(0))
                    }
                } else {
                    HttpResponse(404, ByteArray(0))
                }
            }

            val monitor = BasicNetworkMonitor(initialOnline = true)
            val recovery = ErrorRecoveryManager(monitor, sc)
            val s = ViewerSession(
                http = http,
                scope = sc,
                watchdogIntervalMs = 50L,
                networkMonitor = monitor,
                errorRecoveryManager = recovery,
                eventQueueBaseBackoffMs = 5L,
                maxEventQueueWatchdogRecoveries = 2,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            val notices = s.notices.recordIn(sc)
            try {
                s.connect(login(sim, "http://caps.test/seed"))
                val _ = seedSignal.awaitValue(timeoutMs = 5_000L, what = "seed attempt 1") {
                    seedAttempts.get().takeIf { it >= 1 }
                }

                // Stall 1: watchdog must restart (1/2).
                s.cancelCapsJobForTesting()
                val _ = seedSignal.awaitValue(timeoutMs = 5_000L, what = "seed attempt 2 after 1st restart") {
                    seedAttempts.get().takeIf { it >= 2 }
                }
                assertEquals(ConnectionState.CONNECTED, s.state.value)

                // Stall 2: seed is not consumed yet, so watchdog must still allow the 2nd restart (2/2).
                s.cancelCapsJobForTesting()
                val _ = seedSignal.awaitValue(timeoutMs = 5_000L, what = "seed attempt 3 after 2nd restart") {
                    seedAttempts.get().takeIf { it >= 3 }
                }
                assertEquals(ConnectionState.CONNECTED, s.state.value)

                // Stall 3: now exceeds maxEventQueueWatchdogRecoveries (2), so watchdog gives up and disconnects.
                s.cancelCapsJobForTesting()
                val disconnected = notices.awaitStateValue(timeoutMs = 5_000L, what = "Disconnected notice") { list ->
                    list.filterIsInstance<ViewerNotice.Disconnected>().firstOrNull()
                }
                val _ = s.state.awaitState(timeoutMs = 5_000L, what = "DISCONNECTED state") {
                    it == ConnectionState.DISCONNECTED
                }
                assertTrue(disconnected.reason, disconnected.reason.contains("event queue", ignoreCase = true))
                val watchdogLogs = recovery.telemetryLogs.value
                    .filter { it.code == "EVENT_QUEUE_WATCHDOG_RECOVERY" }
                    .reversed()
                assertEquals(3, watchdogLogs.size)
                assertTrue(watchdogLogs[0].message.contains("action=restart"))
                assertTrue(watchdogLogs[0].message.contains("limit=2"))
                assertTrue(watchdogLogs[1].message.contains("action=restart"))
                assertTrue(watchdogLogs[1].message.contains("limit=2"))
                assertTrue(watchdogLogs[2].message.contains("action=give-up"))
                assertTrue(watchdogLogs.none { it.message.contains("3/2") })
            } finally {
                s.cancelConnection()
                sc.cancel()
            }
        }
    }

    @Test
    fun eventQueuePollLatencySnapshotTracksCountLastAvgAndMax(): Unit = runBlocking {
        val nowMs = AtomicLong(1_000L)
        val calls = AtomicInteger(0)
        val elapsedByCall = longArrayOf(120L, 300L, 180L)
        val http = FakeHttp { _, _ ->
            val index = calls.getAndIncrement()
            if (index < elapsedByCall.size) {
                nowMs.addAndGet(elapsedByCall[index])
                HttpResponse(
                    200,
                    Llsd.toXml(mapOf("id" to (index + 1), "events" to emptyList<Any>())).toByteArray(),
                )
            } else {
                HttpResponse(404, ByteArray(0))
            }
        }
        val sc = scope()
        val reportedElapsed = CopyOnWriteArrayList<Long>()
        try {
            val eq = EventQueue(
                http = http,
                url = "http://caps.test/eq",
                baseBackoffMs = 5L,
                clock = { nowMs.get() },
            )
            val exit = withTimeout(5_000L) {
                eq.run(
                    scope = sc,
                    onEvent = {},
                    onPollElapsed = { elapsed, _ ->
                        val _ = reportedElapsed.add(elapsed)
                    },
                )
            }
            assertEquals(EventQueueExit.GONE_404, exit)
            assertEquals(listOf(120L, 300L, 180L), reportedElapsed.toList())
            val snap = eq.pollLatencySnapshot()
            assertEquals(3L, snap.pollCount)
            assertEquals(180L, snap.lastPollMs)
            assertEquals(300L, snap.maxPollMs)
            assertEquals(200f, snap.avgPollMs ?: -1f, 0.01f)
        } finally {
            sc.cancel()
        }
    }
}
