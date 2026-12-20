package app.linkpoint.core

import app.linkpoint.core.net.EventQueue
import app.linkpoint.core.net.EventQueueExit
import app.linkpoint.core.net.HttpResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * Issue #32 (Dec 20, 2026 recurrence): held HTTP 500s from the event queue could not
 * be told apart from a long-poll expiry because the response body was never read, and
 * watchdog telemetry hid the real failure/recovery counts. These socket-free tests pin
 * the sanitized body snippet, its presence in transient-failure messages, and the
 * consumed-seed watchdog budget (Joe's call: escalate to fresh-seed relogin after the
 * first failed restart; seed-not-consumed paths keep the second restart).
 */
class EventQueueErrorBodySnippetTest {
    @Test
    fun consumedSeedWithEventQueueCapGetsOneWatchdogRestart() {
        assertEquals(1, ViewerSession.effectiveEventQueueWatchdogRecoveries(2, seedConsumed = true, hasEventQueueCap = true))
        // A configured budget below 1 is never raised.
        assertEquals(0, ViewerSession.effectiveEventQueueWatchdogRecoveries(0, seedConsumed = true, hasEventQueueCap = true))
    }

    @Test
    fun seedNotConsumedKeepsFullWatchdogBudget() {
        assertEquals(2, ViewerSession.effectiveEventQueueWatchdogRecoveries(2, seedConsumed = false, hasEventQueueCap = true))
        assertEquals(2, ViewerSession.effectiveEventQueueWatchdogRecoveries(2, seedConsumed = false, hasEventQueueCap = false))
        // Consumed seed but no EventQueueGet cap: initial-seed path keeps the budget.
        assertEquals(2, ViewerSession.effectiveEventQueueWatchdogRecoveries(2, seedConsumed = true, hasEventQueueCap = false))
    }

    @Test
    fun snippetRedactsUrlsAndSecretsAndCapsLength() {
        val body = (
            "simulator error token=supersecretvalue seed https://sim.example:12043/cap/abc123def456 " +
                "x".repeat(400)
            ).toByteArray()
        val suffix = EventQueue.sanitizedErrorBodySuffix(body)
        assertTrue(suffix, suffix.startsWith(" body=\""))
        assertFalse(suffix, suffix.contains("supersecretvalue"))
        assertFalse(suffix, suffix.contains("sim.example"))
        assertFalse(suffix, suffix.contains("abc123def456"))
        val snippet = suffix.removePrefix(" body=\"").removeSuffix("\"")
        assertTrue("snippet capped at 200 chars, was ${snippet.length}", snippet.length <= 200)
    }

    @Test
    fun snippetEmptyForBlankBodyAndCollapsesWhitespace() {
        assertEquals("", EventQueue.sanitizedErrorBodySuffix(ByteArray(0)))
        assertEquals("", EventQueue.sanitizedErrorBodySuffix("  \n\t ".toByteArray()))
        assertEquals(
            " body=\"queue timeout no events\"",
            EventQueue.sanitizedErrorBodySuffix("queue\n  timeout\tno events".toByteArray()),
        )
    }

    @Test
    fun held500TransientFailureMessageCarriesSanitizedBody(): Unit = runBlocking {
        val nowMs = AtomicLong(1_000L)
        val messages = CopyOnWriteArrayList<String?>()
        val http = FakeHttp { _, _ ->
            // Held past minHeldPollMs like the Dec 20 recurrence (~30s), still a failure:
            // held-500-as-empty waits on seeing a real body first.
            nowMs.addAndGet(30_000L)
            HttpResponse(500, "event queue timeout token=do-not-log-me".toByteArray())
        }
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val exit = withTimeout(5_000L) {
                EventQueue(
                    http = http,
                    url = "http://caps.test/eq",
                    maxTransientFailures = 2,
                    baseBackoffMs = 5L,
                    clock = { nowMs.get() },
                    minHeldPollMs = 5_000L,
                ).run(
                    scope = sc,
                    onEvent = {},
                    onTransientFailure = { _, message -> messages += message },
                )
            }
            assertEquals(EventQueueExit.MAX_FAILURES, exit)
            assertEquals(2, messages.size)
            for (message in messages) {
                assertTrue(message, message!!.contains("HTTP 500"))
                assertTrue(message, message.contains("body=\"event queue timeout"))
                assertFalse(message, message.contains("do-not-log-me"))
            }
        } finally {
            sc.cancel()
        }
    }
}
