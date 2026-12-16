package app.linkpoint.viewer

import app.linkpoint.core.WallClockPollingScanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Static guardrail preventing `:app` JVM unit tests from introducing new wall-clock polling loops,
 * local `eventually` / `waitUntil` / `waitFor` / `awaitUntil` polling helpers, or tight
 * `System.nanoTime()` microbenchmark assertions.
 */
class NoWallClockPollingGuardrailTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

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

    @Test
    fun scannerRejectsStandaloneThreadSleepAndDeduplicatesPollingLoopsInAppModule() {
        val sample =
            """
            package app.linkpoint.viewer
            class AppSleepTest {
                fun standalone() {
                    Thread.sleep(10L)
                }
                fun loopSleepNotDoubleCounted() {
                    val end = System.currentTimeMillis() + 1_000L
                    while (System.currentTimeMillis() < end) {
                        Thread.sleep(10L)
                    }
                }
            }
            """.trimIndent()

        val violations = WallClockPollingScanner.scanSource("AppSleepTest.kt", sample)
        assertEquals("Expected 1 standalone sleep + 1 polling loop: $violations", 2, violations.size)
        assertEquals(1, violations.count { it.reason == "Standalone Thread.sleep() call" })
        assertEquals(1, violations.count { it.reason.contains("Wall-clock polling loop") })
    }

    @Test
    fun ratchetBaselineEnforcesStandaloneThreadSleepDownwardOnlyInAppModule() {
        val testRoot = tempFolder.newFolder("app-standalone-sleep-test")
        val pkgDir = testRoot.resolve("app/linkpoint/viewer").apply { val _ = mkdirs() }
        val sleepFile = pkgDir.resolve("LegacyAppSleepTest.kt")
        sleepFile.writeText(
            """
            package app.linkpoint.viewer
            class LegacyAppSleepTest {
                fun legacy() {
                    Thread.sleep(10L)
                }
            }
            """.trimIndent(),
        )

        val baseline = tempFolder.newFile("app-baseline.txt")
        baseline.writeText("# empty\n")
        val unlistedErrors = WallClockPollingScanner.verifyModuleAgainstBaseline("app", testRoot, baseline)
        assertEquals(1, unlistedErrors.size)
        assertTrue(unlistedErrors.single().contains("Unlisted file"))
        assertTrue(unlistedErrors.single().contains("CountDownLatch"))
        assertTrue(unlistedErrors.single().contains("runTest"))

        baseline.writeText("app/src/test/kotlin/app/linkpoint/viewer/LegacyAppSleepTest.kt 1\n")
        assertTrue(
            "Exact baseline match must pass",
            WallClockPollingScanner.verifyModuleAgainstBaseline("app", testRoot, baseline).isEmpty(),
        )

        baseline.writeText("app/src/test/kotlin/app/linkpoint/viewer/LegacyAppSleepTest.kt 2\n")
        val staleErrors = WallClockPollingScanner.verifyModuleAgainstBaseline("app", testRoot, baseline)
        assertEquals(1, staleErrors.size)
        assertTrue(staleErrors.single().contains("Stale baseline entry"))
    }
}
