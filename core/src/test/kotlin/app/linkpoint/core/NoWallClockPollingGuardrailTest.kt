package app.linkpoint.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Static guardrail preventing non-live `:core` tests from reintroducing wall-clock polling loops
 * or local `eventually` / `waitUntil` / `waitFor` / `awaitUntil` polling helpers.
 *
 * Non-live tests must use the shared event-driven harness in [EventDrivenTestHarness.kt]
 * (`awaitState`, `awaitStateValue`, `awaitEvent`, `recordIn`, `TestSignal`, `ScriptedEventQueue`,
 * `FakeSim.awaitPacket`, `FakeSim.awaitState`, `MockGrid.awaitState`, etc.).
 */
class NoWallClockPollingGuardrailTest {

    data class Violation(
        val filePath: String,
        val lineNumber: Int,
        val reason: String,
        val line: String,
    ) {
        override fun toString(): String = "$filePath:$lineNumber: $reason -> ${line.trim()}"
    }

    @Test
    fun noNonLiveCoreTestsContainWallClockPolling() {
        val testRoot = resolveCoreTestRoot()
        val violations = mutableListOf<Violation>()

        testRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filterNot { it.name in EXEMPT_FILES }
            .sortedBy { it.path }
            .forEach { file ->
                val relativePath = file.relativeTo(testRoot).path
                violations += scanSource(relativePath, file.readText())
            }

        assertTrue(
            "Wall-clock polling patterns found in non-live :core tests. " +
                "Use EventDrivenTestHarness helpers instead:\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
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

        val violations = scanSource("SampleTest.kt", sample)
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

        val violations = scanSource("SampleLoopTest.kt", sample)
        assertEquals(2, violations.size)
        assertTrue(violations.all { it.reason.contains("Wall-clock polling loop") })
    }

    @Test
    fun acceptsLegitimateTimingAssertionsAndBlockingSocketLoops() {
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
            }
            """.trimIndent()

        val violations = scanSource("LegitTest.kt", sample)
        assertTrue("Legitimate timing/socket patterns must not be flagged: $violations", violations.isEmpty())
    }

    companion object {
        private val EXEMPT_FILES =
            setOf(
                // Live-grid integration tests against real OpenSim / Second Life servers
                "OpenSimLiveTest.kt",
                "OpenSimLiveSessionTest.kt",
                "OpenSimLiveSocialTest.kt",
                "SecondLifeLiveTest.kt",
                "MaterialIdsOpenSimLiveTest.kt",
                // Harness & guardrail itself
                "EventDrivenTestHarness.kt",
                "NoWallClockPollingGuardrailTest.kt",
            )

        private val LOCAL_HELPER_REGEX =
            Regex(
                """^\s*(?:private\s+|internal\s+|protected\s+)?(?:suspend\s+)?fun\s+(?:<[^>]+>\s+)?(eventually|eventuallySuspend|waitUntil|waitFor|awaitUntil)\s*\(""",
            )

        private val WHILE_WALL_CLOCK_REGEX =
            Regex(
                """\bwhile\s*\([^)]*(?:System\.currentTimeMillis\s*\(\)|System\.nanoTime\s*\(\))""",
            )

        private val SLEEP_OR_DELAY_REGEX =
            Regex("""\b(?:delay|Thread\.sleep)\s*\(""")

        private fun resolveCoreTestRoot(): File {
            val candidates =
                listOf(
                    File("src/test/kotlin"),
                    File("core/src/test/kotlin"),
                )
            return candidates.firstOrNull { it.isDirectory }
                ?: error("Could not locate core/src/test/kotlin from ${File(".").absolutePath}")
        }

        fun scanSource(
            filePath: String,
            source: String,
        ): List<Violation> {
            val violations = mutableListOf<Violation>()
            val lines = source.lines()

            var inBlockComment = false
            for (index in lines.indices) {
                val raw = lines[index]
                val stripped = stripComments(raw, inBlockComment)
                inBlockComment = stripped.second
                val code = stripped.first

                if (LOCAL_HELPER_REGEX.containsMatchIn(code)) {
                    violations +=
                        Violation(
                            filePath = filePath,
                            lineNumber = index + 1,
                            reason = "Local polling helper definition",
                            line = raw,
                        )
                }

                if (WHILE_WALL_CLOCK_REGEX.containsMatchIn(code)) {
                    val loopBlock = extractLoopBody(lines, index)
                    if (SLEEP_OR_DELAY_REGEX.containsMatchIn(loopBlock)) {
                        violations +=
                            Violation(
                                filePath = filePath,
                                lineNumber = index + 1,
                                reason = "Wall-clock polling loop with delay()/Thread.sleep()",
                                line = raw,
                            )
                    }
                }
            }
            return violations
        }

        private fun stripComments(
            line: String,
            initiallyInBlockComment: Boolean,
        ): Pair<String, Boolean> {
            val out = StringBuilder(line.length)
            var inBlock = initiallyInBlockComment
            var i = 0
            while (i < line.length) {
                if (inBlock) {
                    if (i + 1 < line.length && line[i] == '*' && line[i + 1] == '/') {
                        inBlock = false
                        i += 2
                    } else {
                        i++
                    }
                } else {
                    if (i + 1 < line.length && line[i] == '/' && line[i + 1] == '/') {
                        break
                    } else if (i + 1 < line.length && line[i] == '/' && line[i + 1] == '*') {
                        inBlock = true
                        i += 2
                    } else {
                        out.append(line[i])
                        i++
                    }
                }
            }
            return out.toString() to inBlock
        }

        private fun extractLoopBody(
            lines: List<String>,
            startIndex: Int,
        ): String {
            val sb = StringBuilder()
            var depth = 0
            var sawOpenBrace = false
            for (i in startIndex until minOf(lines.size, startIndex + 40)) {
                val line = lines[i]
                sb.append(line).append('\n')
                for (ch in line) {
                    if (ch == '{') {
                        depth++
                        sawOpenBrace = true
                    } else if (ch == '}') {
                        depth--
                    }
                }
                if (sawOpenBrace && depth <= 0) break
            }
            return sb.toString()
        }
    }
}
