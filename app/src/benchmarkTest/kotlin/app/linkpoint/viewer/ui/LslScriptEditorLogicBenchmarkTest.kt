package app.linkpoint.viewer.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import app.linkpoint.core.benchmark.BenchmarkReporter
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Opt-in wall-clock microbenchmark for single-pass 64 KiB LSL syntax highlighting.
 * Run explicitly via `./gradlew :app:benchmarkTest`.
 */
class LslScriptEditorLogicBenchmarkTest {

    @Test
    fun syntaxTransformationScans64KiBScriptFasterThanRegexBaseline() {
        val block = """
            // LSL benchmark block with comments, strings, keywords, events, and builtins
            /* block comment with default state_entry llSay inside */
            integer gCount = 0;
            string gLabel = "escaped \"text\" and \\ path";
            default {
                state_entry() {
                    if (gCount < 100 && TRUE) {
                        llSay(0, gLabel);
                        osGetGridName();
                    }
                }
                touch_start(integer total_number) {
                    gCount = gCount + total_number;
                }
            }
        """.trimIndent() + "\n"
        val script = buildString(66_000) {
            while (length < 65_536) {
                append(block)
            }
        }
        assertTrue(script.length >= 65_536)
        val annotated = AnnotatedString(script)

        fun createFreshTransformation(): LslSyntaxTransformation = LslSyntaxTransformation(
            keywordColor = Color.Blue,
            eventColor = Color.Cyan,
            builtinColor = Color.Magenta,
            stringColor = Color.Green,
            commentColor = Color.Gray,
        )

        // Warm up JIT
        repeat(15) {
            val _ = createFreshTransformation().filter(annotated)
        }

        val samplesNanos = LongArray(25)
        var lastSpanCount = 0
        for (i in samplesNanos.indices) {
            val transformation = createFreshTransformation()
            val start = System.nanoTime()
            val transformed = transformation.filter(annotated)
            samplesNanos[i] = System.nanoTime() - start
            lastSpanCount = transformed.text.spanStyles.size
        }
        samplesNanos.sort()
        val medianMs = samplesNanos[samplesNanos.size / 2] / 1_000_000.0
        BenchmarkReporter.recordNanos(
            suite = "LslScriptEditorLogicBenchmarkTest",
            metric = "syntax_highlight_64kib",
            samplesNanos = samplesNanos,
            unit = "ms",
        )

        assertTrue("Expected highlighted tokens in 64 KiB script", lastSpanCount > 1000)
        assertTrue(
            "Expected 64 KiB single-pass lexer median (${"%.3f".format(medianMs)} ms) to be well below the 10.044 ms regex baseline",
            medianMs < 10.044,
        )
    }
}
