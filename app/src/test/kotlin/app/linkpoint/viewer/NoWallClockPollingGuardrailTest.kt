package app.linkpoint.viewer

import app.linkpoint.core.WallClockPollingScanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Static guardrail preventing `:app` JVM unit tests from introducing new wall-clock polling loops,
 * local `eventually` / `waitUntil` / `waitFor` / `awaitUntil` polling helpers, or tight
 * `System.nanoTime()` microbenchmark assertions.
 */
class NoWallClockPollingGuardrailTest {

    @Test
    fun noAppUnitTestsContainWallClockPolling() {
        val testRoot = WallClockPollingScanner.resolveModuleTestRoot("app")
        val baselineFile = WallClockPollingScanner.resolveBaselineFile()
        val errors = WallClockPollingScanner.verifyModuleAgainstBaseline("app", testRoot, baselineFile)

        assertTrue(
            "Wall-clock polling / microbenchmark guardrail failed in :app unit tests:\n" +
                errors.joinToString("\n\n"),
            errors.isEmpty(),
        )
    }

    @Test
    fun scannerRejectsAllPollingFormsAndTightNanoTimeBenchmarksInAppModule() {
        val sample =
            """
            package app.linkpoint.viewer
            class BadAppTest {
                private fun waitUntil(pred: () -> Boolean) {
                    val end = System.currentTimeMillis() + 2_000L
                    while (System.currentTimeMillis() < end) {
                        if (pred()) return
                        Thread.sleep(10)
                    }
                }
                suspend fun badBalancedAndMultilineWhile() {
                    val deadline = System.nanoTime() + 1_000_000L
                    while (
                        (counter.get() < 3) &&
                        System.nanoTime() < deadline
                    ) {
                        delay(5)
                    }
                }
                suspend fun badRepeatAndWithTimeout() {
                    repeat(50) {
                        if (ready) return@repeat
                        delay(10)
                    }
                    withTimeout(1_000L) {
                        while (busy) kotlinx.coroutines.delay(5L)
                    }
                }
                fun badMicrobenchmark() {
                    val startNs = System.nanoTime()
                    renderFrame()
                    val medianMs = (System.nanoTime() - startNs) / 1_000_000.0
                    assertTrue("frame too slow", medianMs < 0.5)
                }
            }
            """.trimIndent()

        val violations = WallClockPollingScanner.scanSource("BadAppTest.kt", sample)
        assertEquals(6, violations.size)
        assertEquals(1, violations.count { it.reason.contains("Local polling helper") })
        assertEquals(2, violations.count { it.reason.contains("Wall-clock polling loop") })
        assertEquals(1, violations.count { it.reason.contains("repeat() polling loop") })
        assertEquals(1, violations.count { it.reason.contains("withTimeout() while-delay") })
        assertEquals(1, violations.count { it.reason.contains("Tight System.nanoTime()") })
    }

    @Test
    fun scannerAllowsBlockingSocketsCoarseElapsedChecksAndNonPollingRepeatsInAppModule() {
        val sample =
            """
            package app.linkpoint.viewer
            class GoodAppTest {
                fun coarseElapsedCheck() {
                    val start = System.currentTimeMillis()
                    doWork()
                    val elapsed = System.currentTimeMillis() - start
                    assertTrue(elapsed < 5_000L)
                }
                fun blockingSocketLoop() {
                    val end = System.currentTimeMillis() + 2_000L
                    while (System.currentTimeMillis() < end) {
                        socket.receive(packet)
                    }
                }
                suspend fun nonPollingRepeat() {
                    repeat(10) {
                        emitEvent()
                        delay(5)
                    }
                }
            }
            """.trimIndent()

        val violations = WallClockPollingScanner.scanSource("GoodAppTest.kt", sample)
        assertTrue("Expected zero false positives: $violations", violations.isEmpty())
    }
}
