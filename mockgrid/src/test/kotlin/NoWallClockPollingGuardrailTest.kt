import app.linkpoint.core.WallClockPollingScanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Static guardrail preventing `:mockgrid` unit tests from introducing wall-clock polling loops,
 * local `eventually` / `waitUntil` / `waitFor` / `awaitUntil` polling helpers, or tight
 * `System.nanoTime()` microbenchmark assertions.
 */
class NoWallClockPollingGuardrailTest {

    @Test
    fun noMockGridUnitTestsContainWallClockPolling() {
        val testRoot = WallClockPollingScanner.resolveModuleTestRoot("mockgrid")
        val baselineFile = WallClockPollingScanner.resolveBaselineFile()
        val errors = WallClockPollingScanner.verifyModuleAgainstBaseline("mockgrid", testRoot, baselineFile)

        assertTrue(
            "Wall-clock polling / microbenchmark guardrail failed in :mockgrid unit tests:\n" +
                errors.joinToString("\n\n"),
            errors.isEmpty(),
        )
    }

    @Test
    fun scannerRejectsAllPollingFormsAndTightNanoTimeBenchmarksInMockGridModule() {
        val sample =
            """
            class BadMockGridTest {
                private suspend fun waitUntil(pred: () -> Boolean) {
                    val end = System.currentTimeMillis() + 2_000L
                    while (System.currentTimeMillis() < end) {
                        if (pred()) return
                        delay(10)
                    }
                }
                fun badNestedAndMultilineSleep() {
                    val deadline = System.nanoTime() + 1_000_000L
                    while (
                        (pending.get() > 0) &&
                        System.nanoTime() < deadline
                    ) {
                        Thread.sleep(5)
                    }
                }
                suspend fun badRepeatAndWithTimeout() {
                    repeat(25) {
                        if (done) break
                        delay(10)
                    }
                    withTimeout(2_000L) {
                        while (!connected) delay(10)
                    }
                }
                fun badSpeedupBenchmark() {
                    val t0 = System.nanoTime()
                    runSlow()
                    val slowNs = System.nanoTime() - t0
                    val t1 = System.nanoTime()
                    runFast()
                    val fastNs = System.nanoTime() - t1
                    val speedup = slowNs.toDouble() / fastNs.toDouble()
                    assertTrue("expected speedup", speedup >= 5.0)
                }
            }
            """.trimIndent()

        val violations = WallClockPollingScanner.scanSource("BadMockGridTest.kt", sample)
        assertEquals(6, violations.size)
        assertEquals(1, violations.count { it.reason.contains("Local polling helper") })
        assertEquals(2, violations.count { it.reason.contains("Wall-clock polling loop") })
        assertEquals(1, violations.count { it.reason.contains("repeat() polling loop") })
        assertEquals(1, violations.count { it.reason.contains("withTimeout() while-delay") })
        assertEquals(1, violations.count { it.reason.contains("Tight System.nanoTime()") })
    }

    @Test
    fun scannerAllowsBlockingSocketsCoarseElapsedChecksAndNonPollingRepeatsInMockGridModule() {
        val sample =
            """
            class GoodMockGridTest {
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
                        sendTick()
                        delay(5)
                    }
                }
            }
            """.trimIndent()

        val violations = WallClockPollingScanner.scanSource("GoodMockGridTest.kt", sample)
        assertTrue("Expected zero false positives: $violations", violations.isEmpty())
    }
}
