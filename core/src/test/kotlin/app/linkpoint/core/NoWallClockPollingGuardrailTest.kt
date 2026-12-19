package app.linkpoint.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Static guardrail preventing non-live `:core` tests from introducing new wall-clock polling loops,
 * local `eventually` / `waitUntil` / `waitFor` / `awaitUntil` polling helpers, or tight
 * `System.nanoTime()` microbenchmark assertions.
 *
 * Delegates scanning and downward-only ratchet verification to the shared [WallClockPollingScanner]
 * in `:core` `testFixtures`.
 */
class NoWallClockPollingGuardrailTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun noNonLiveCoreTestsContainWallClockPolling() {
        val testRoot = WallClockPollingScanner.resolveModuleTestRoot("core")
        val baselineFile = WallClockPollingScanner.resolveBaselineFile()
        val errors = WallClockPollingScanner.verifyModuleAgainstBaseline("core", testRoot, baselineFile)

        assertTrue(
            "Wall-clock polling / microbenchmark guardrail failed in :core tests:\n" +
                errors.joinToString("\n\n"),
            errors.isEmpty(),
        )
    }

    @Test
    fun rejectsLocalEventuallyAndWaitUntilHelpers() {
        val sample =
            """
            package app.linkpoint.core
            class SampleTest {
                private suspend fun <T> eventually(timeoutMs: Long = 5000, check: () -> T?): T {
                    TODO()
                }
                private suspend fun waitUntil(pred: () -> Boolean) {
                    TODO()
                }
                private fun waitFor(pred: () -> Boolean) {
                    TODO()
                }
                private suspend fun awaitUntil(pred: () -> Boolean) {
                    TODO()
                }
            }
            """.trimIndent()

        val violations = WallClockPollingScanner.scanSource("SampleTest.kt", sample)
        assertEquals(4, violations.size)
        assertTrue(violations.all { it.reason.contains("Local polling helper") })
    }

    @Test
    fun rejectsWallClockDelayAndSleepPollingLoops() {
        val sample =
            """
            package app.linkpoint.core
            class SampleLoopTest {
                suspend fun badDelayLoop() {
                    val end = System.currentTimeMillis() + 5_000
                    while (System.currentTimeMillis() < end) {
                        if (ready) break
                        delay(25)
                    }
                }
                fun badNanoSleepLoop() {
                    val deadline = System.nanoTime() + 1_000_000L
                    while (System.nanoTime() < deadline) {
                        Thread.sleep(10)
                    }
                }
            }
            """.trimIndent()

        val violations = WallClockPollingScanner.scanSource("SampleLoopTest.kt", sample)
        assertEquals(2, violations.size)
        assertTrue(violations.all { it.reason.contains("Wall-clock polling loop") })
    }

    @Test
    fun rejectsNestedParenAndMultilineWhilePollingLoops() {
        val sample =
            """
            package app.linkpoint.core
            class BalancedWhileTest {
                suspend fun nestedParenLoop() {
                    val deadline = System.currentTimeMillis() + 2_000L
                    while (textureRequests.get() < 1 && System.currentTimeMillis() < deadline) {
                        delay(15L)
                    }
                }
                suspend fun multilineWhileLoop() {
                    val deadline = System.currentTimeMillis() + 5_000L
                    while (
                        (progress.value.isCrawling || visited.size < 10) &&
                        System.currentTimeMillis() < deadline
                    ) {
                        delay(10)
                    }
                }
            }
            """.trimIndent()

        val violations = WallClockPollingScanner.scanSource("BalancedWhileTest.kt", sample)
        assertEquals(2, violations.size)
        assertTrue(violations.all { it.reason.contains("Wall-clock polling loop") })
    }

    @Test
    fun rejectsRepeatWithEarlyExitAndWithTimeoutWhileDelayLoops() {
        val sample =
            """
            package app.linkpoint.core
            class RepeatAndTimeoutTest {
                suspend fun repeatReturnPolling() {
                    repeat(100) {
                        if (fetcher.peek(id) != null) return@repeat
                        delay(10)
                    }
                }
                fun repeatBreakSleepPolling() {
                    repeat(50) {
                        if (ready) break
                        Thread.sleep(5)
                    }
                }
                suspend fun withTimeoutWhileDelay() {
                    withTimeout(5_000) {
                        while (count.get() < 3) delay(5)
                    }
                }
                suspend fun withTimeoutQualifiedDelay() {
                    withTimeoutOrNull(1_000L) {
                        while (busy) {
                            kotlinx.coroutines.delay(5L)
                        }
                    }
                }
            }
            """.trimIndent()

        val violations = WallClockPollingScanner.scanSource("RepeatAndTimeoutTest.kt", sample)
        assertEquals(4, violations.size)
        assertEquals(2, violations.count { it.reason.contains("repeat() polling loop") })
        assertEquals(2, violations.count { it.reason.contains("withTimeout() while-delay") })
    }

    @Test
    fun rejectsTightNanoTimeBenchmarkAssertions() {
        val sample =
            """
            package app.linkpoint.core
            class TightBenchTest {
                fun latencyBench() {
                    val startNs = System.nanoTime()
                    doWork()
                    val medianMs = (System.nanoTime() - startNs) / 1_000_000.0
                    assertTrue("too slow", medianMs < 0.5)
                }
                fun speedupBench() = runBlocking {
                    val t0 = System.nanoTime()
                    doOld()
                    val oldNs = System.nanoTime() - t0
                    val t1 = System.nanoTime()
                    doNew()
                    val newNs = System.nanoTime() - t1
                    val speedup = oldNs.toDouble() / newNs.toDouble()
                    assertTrue("expected speedup", speedup >= 4.0)
                    assertTrue("faster", newNs < oldNs)
                }
            }
            """.trimIndent()

        val violations = WallClockPollingScanner.scanSource("TightBenchTest.kt", sample)
        assertEquals(3, violations.size)
        assertTrue(violations.all { it.reason.contains("Tight System.nanoTime()") })
    }

    @Test
    fun rejectsTightKotlinTimingHelperBenchmarkAssertions() {
        val sample =
            """
            package app.linkpoint.core
            class TightKotlinTimingBenchTest {
                fun trailingLambdaMeasureNanoTime() {
                    val cachedCountNs = measureNanoTime {
                        doWork()
                    }
                    assertTrue("too slow", cachedCountNs < 50_000_000L)
                }
                fun parenthesizedMeasureTimeMillis() {
                    val elapsedMs = measureTimeMillis({ doWork() })
                    assertTrue(elapsedMs < 50L)
                }
                fun qualifiedMeasureNanoTime() {
                    val scanNs = kotlin.system.measureNanoTime {
                        doWork()
                    }
                    val scanMs = scanNs / 1_000_000.0
                    assertTrue("scan too slow", scanMs < 50.0)
                }
                fun qualifiedMeasureTimeWithWholeNanos() {
                    val elapsed = kotlin.time.measureTime {
                        doWork()
                    }
                    assertTrue(elapsed.inWholeNanoseconds < 50_000_000L)
                }
                fun measureTimeWithWholeMillisAndDurationLiterals() {
                    val elapsed = measureTime {
                        doWork()
                    }
                    assertTrue(elapsed.inWholeMilliseconds < 50L)
                    assertTrue(elapsed < 50.milliseconds)
                    assertTrue(elapsed < 50_000_000.nanoseconds)
                }
            }
            """.trimIndent()

        val violations = WallClockPollingScanner.scanSource("TightKotlinTimingBenchTest.kt", sample)
        assertEquals("Expected 7 tight Kotlin timing helper violations, got: $violations", 7, violations.size)
        assertTrue(
            violations.all {
                it.reason.contains("Tight System.nanoTime()") && it.reason.contains("Kotlin timing helper")
            },
        )
    }

    @Test
    fun acceptsLegitimateTimingAssertionsBlockingSocketsAndNonPollingRepeats() {
        val sample =
            """
            package app.linkpoint.core
            class LegitTest {
                fun timingAssertion() {
                    val start = System.currentTimeMillis()
                    doWork()
                    val elapsed = System.currentTimeMillis() - start
                    assertTrue(elapsed < 5_000L)
                }
                fun coarseNanoDeadlineAssertion() {
                    val startedAt = System.nanoTime()
                    doRequest()
                    val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L
                    assertTrue("must fail within 1s", elapsedMs < 1_000L)
                    assertTrue("expected emissions <= 4", emissions.get() <= 4)
                }
                fun coarseKotlinTimingHelperAssertions() {
                    val elapsedMs = measureTimeMillis { doRequest() }
                    assertTrue("must complete within 1s", elapsedMs < 1_000L)
                    assertTrue("non-timing count", emissions.get() <= 4)
                    val elapsedNs = measureNanoTime { doRequest() }
                    assertTrue("must complete within 1s", elapsedNs < 1_000_000_000L)
                    val elapsed = measureTime { doRequest() }
                    assertTrue(elapsed.inWholeMilliseconds < 1_000L)
                    assertTrue(elapsed.inWholeNanoseconds < 1_000_000_000L)
                    assertTrue(elapsed < 1_000.milliseconds)
                    assertTrue(elapsed < 1.seconds)
                }
                fun blockingSocketReceiveLoop() {
                    val deadline = System.currentTimeMillis() + 5_000L
                    while (System.currentTimeMillis() < deadline) {
                        socket.receive(packet)
                    }
                }
                fun resendUnackedForLoop() {
                    val now = System.currentTimeMillis()
                    for ((seq, entry) in unacked) {
                        if (now - entry.lastSentAt < 400) continue
                        socket.send(entry.packet)
                    }
                }
                suspend fun repeatLoadGeneratorWithoutEarlyExit() {
                    repeat(20) {
                        sendPacket()
                        delay(5)
                    }
                }
                fun commentsAndStringsIgnored() {
                    // while (System.currentTimeMillis() < end) { delay(10) }
                    /* withTimeout(5_000) { /* nested */ while (busy) delay(5) } */
                    val text = "while (System.currentTimeMillis() < end) { delay(10) }"
                    assertTrue(text.isNotEmpty())
                }
            }
            """.trimIndent()

        val violations = WallClockPollingScanner.scanSource("LegitTest.kt", sample)
        assertTrue("Legitimate timing/socket/load patterns must not be flagged: $violations", violations.isEmpty())
    }

    @Test
    fun ratchetBaselineFailsOnUnlistedIncreasedAndStaleEntries() {
        val testRoot = tempFolder.newFolder("core-src-test")
        val pkgDir = testRoot.resolve("app/linkpoint/core").apply { val _ = mkdirs() }
        val legacyFile = pkgDir.resolve("LegacyPollingTest.kt")
        legacyFile.writeText(
            """
            package app.linkpoint.core
            class LegacyPollingTest {
                suspend fun legacy() {
                    withTimeout(1_000) {
                        while (!ready) delay(10)
                    }
                }
            }
            """.trimIndent(),
        )

        val baseline = tempFolder.newFile("baseline.txt")
        baseline.writeText("core/src/test/kotlin/app/linkpoint/core/LegacyPollingTest.kt 1\n")
        assertTrue(
            "Exact baseline match must pass",
            WallClockPollingScanner.verifyModuleAgainstBaseline("core", testRoot, baseline).isEmpty(),
        )

        // Stale higher ceiling must fail
        baseline.writeText("core/src/test/kotlin/app/linkpoint/core/LegacyPollingTest.kt 2\n")
        val staleErrors = WallClockPollingScanner.verifyModuleAgainstBaseline("core", testRoot, baseline)
        assertEquals(1, staleErrors.size)
        assertTrue(staleErrors.single().contains("Stale baseline entry"))

        // Unlisted file must fail
        baseline.writeText("# empty\n")
        val unlistedErrors = WallClockPollingScanner.verifyModuleAgainstBaseline("core", testRoot, baseline)
        assertEquals(1, unlistedErrors.size)
        assertTrue(unlistedErrors.single().contains("Unlisted file"))
        assertTrue(unlistedErrors.single().contains("EventDrivenTestHarness"))

        // Increased count must fail
        legacyFile.writeText(
            """
            package app.linkpoint.core
            class LegacyPollingTest {
                suspend fun legacy() {
                    withTimeout(1_000) { while (!ready) delay(10) }
                    withTimeout(1_000) { while (!done) delay(10) }
                }
            }
            """.trimIndent(),
        )
        baseline.writeText("core/src/test/kotlin/app/linkpoint/core/LegacyPollingTest.kt 1\n")
        val increasedErrors = WallClockPollingScanner.verifyModuleAgainstBaseline("core", testRoot, baseline)
        assertEquals(1, increasedErrors.size)
        assertTrue(increasedErrors.single().contains("increased violations from ceiling 1 to 2"))
    }

    @Test
    fun rejectsStandaloneThreadSleepAndDeduplicatesFlaggedPollingLoops() {
        val sample =
            """
            package app.linkpoint.core
            class StandaloneSleepTest {
                fun standaloneSleeps() {
                    Thread.sleep(50L)
                    java.lang.Thread.sleep(25L)
                }
                fun flaggedLoopSleepNotDoubleCounted() {
                    val deadline = System.nanoTime() + 1_000_000L
                    while (System.nanoTime() < deadline) {
                        Thread.sleep(10)
                    }
                    repeat(50) {
                        if (ready) break
                        Thread.sleep(5)
                    }
                    withTimeout(1_000L) {
                        while (!done) {
                            Thread.sleep(5)
                        }
                    }
                }
                fun commentsAndStringsIgnored() {
                    // Thread.sleep(100)
                    /* Thread.sleep(200) */
                    val text = "Thread.sleep(300)"
                    assertTrue(text.isNotEmpty())
                }
            }
            """.trimIndent()

        val violations = WallClockPollingScanner.scanSource("StandaloneSleepTest.kt", sample)
        assertEquals("Expected 2 standalone sleeps + 3 polling loops without double-counting: $violations", 5, violations.size)
        assertEquals(2, violations.count { it.reason == "Standalone Thread.sleep() call" })
        assertEquals(1, violations.count { it.reason.contains("Wall-clock polling loop") })
        assertEquals(1, violations.count { it.reason.contains("repeat() polling loop") })
        assertEquals(1, violations.count { it.reason.contains("withTimeout() while-delay") })
    }

    @Test
    fun ratchetBaselineEnforcesStandaloneThreadSleepDownwardOnlyWithActionableGuidance() {
        val testRoot = tempFolder.newFolder("core-standalone-sleep-test")
        val pkgDir = testRoot.resolve("app/linkpoint/core").apply { val _ = mkdirs() }
        val sleepFile = pkgDir.resolve("LegacySleepTest.kt")
        sleepFile.writeText(
            """
            package app.linkpoint.core
            class LegacySleepTest {
                fun legacy() {
                    Thread.sleep(10L)
                }
            }
            """.trimIndent(),
        )

        val baseline = tempFolder.newFile("standalone-sleep-baseline.txt")
        baseline.writeText("# empty\n")
        val unlistedErrors = WallClockPollingScanner.verifyModuleAgainstBaseline("core", testRoot, baseline)
        assertEquals(1, unlistedErrors.size)
        assertTrue(unlistedErrors.single().contains("Unlisted file"))
        assertTrue(unlistedErrors.single().contains("EventDrivenTestHarness"))
        assertTrue(unlistedErrors.single().contains("CountDownLatch"))
        assertTrue(unlistedErrors.single().contains("runTest"))
        assertTrue(unlistedErrors.single().contains("Standalone Thread.sleep() call"))

        baseline.writeText("core/src/test/kotlin/app/linkpoint/core/LegacySleepTest.kt 1\n")
        assertTrue(
            "Exact standalone sleep baseline match must pass",
            WallClockPollingScanner.verifyModuleAgainstBaseline("core", testRoot, baseline).isEmpty(),
        )

        baseline.writeText("core/src/test/kotlin/app/linkpoint/core/LegacySleepTest.kt 2\n")
        val staleErrors = WallClockPollingScanner.verifyModuleAgainstBaseline("core", testRoot, baseline)
        assertEquals(1, staleErrors.size)
        assertTrue(staleErrors.single().contains("Stale baseline entry"))

        sleepFile.writeText(
            """
            package app.linkpoint.core
            class LegacySleepTest {
                fun legacy() {
                    Thread.sleep(10L)
                    Thread.sleep(20L)
                }
            }
            """.trimIndent(),
        )
        baseline.writeText("core/src/test/kotlin/app/linkpoint/core/LegacySleepTest.kt 1\n")
        val increasedErrors = WallClockPollingScanner.verifyModuleAgainstBaseline("core", testRoot, baseline)
        assertEquals(1, increasedErrors.size)
        assertTrue(increasedErrors.single().contains("increased violations from ceiling 1 to 2"))
        assertTrue(increasedErrors.single().contains("CountDownLatch"))
        assertTrue(increasedErrors.single().contains("runTest"))
    }
}
