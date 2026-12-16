package app.linkpoint.viewer

import app.linkpoint.core.SafOutputStreamScanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * CI static guardrail preventing `:app` production code from introducing unguarded single-argument
 * `ContentResolver.openOutputStream(uri)` calls.
 *
 * On Android 10+ (API 29+, `:app`'s `minSdk`), single-argument `openOutputStream(uri)` defaults to
 * mode `"w"`, which does not truncate existing SAF files and corrupts shorter overwrites.
 */
class SafTruncatingExportGuardrailTest {

    @Test
    fun noUnguardedSingleArgumentOpenOutputStreamCallsInAppMain() {
        val appMainRoot = SafOutputStreamScanner.resolveAppMainRoot()
        val violations = SafOutputStreamScanner.scanDirectory(appMainRoot)

        assertTrue(
            "Unguarded single-argument openOutputStream(uri) calls found in app/src/main/kotlin/. " +
                "Route SAF exports through SafDocumentWriter (which uses \"wt\" truncation mode):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun scannerRejectsSingleArgOpenOutputStreamAndAcceptsExplicitTruncatingMode() {
        val sample =
            """
            package app.linkpoint.viewer.ui
            class SampleExporter {
                fun badSingleLine(ctx: Context, uri: Uri) {
                    ctx.contentResolver.openOutputStream(uri)?.use { it.write(byteArrayOf(1)) }
                }
                fun badMultiLineWithTrailingComma(ctx: Context, uri: Uri) {
                    ctx.contentResolver.openOutputStream(
                        requireNotNull(uri),
                    )?.use { it.write(byteArrayOf(2)) }
                }
                fun goodWithMode(ctx: Context, uri: Uri) {
                    ctx.contentResolver.openOutputStream(uri, "wt")?.use { it.write(byteArrayOf(3)) }
                }
                fun goodCommentAndString() {
                    // ctx.contentResolver.openOutputStream(uri)
                    val msg = "openOutputStream(uri)"
                }
            }
            """.trimIndent()

        val violations = SafOutputStreamScanner.scanSource("SampleExporter.kt", sample)
        assertEquals(2, violations.size)
        assertEquals(4, violations[0].lineNumber)
        assertEquals(7, violations[1].lineNumber)
    }

    @Test
    fun scannerRejectsNewSingleArgCallAddedToMediaStoreAllowlistedFile() {
        val tempRoot = File.createTempFile("saf_scanner_allowlist_", "")
        assertTrue(tempRoot.delete())
        assertTrue(tempRoot.mkdirs())
        try {
            val target = File(tempRoot, "app/linkpoint/viewer/world/SnapshotCapture.kt")
            assertTrue(requireNotNull(target.parentFile).mkdirs())
            target.writeText(
                """
                package app.linkpoint.viewer.world
                class SnapshotCapture {
                    fun freshInsert(resolver: ContentResolver, uri: Uri) {
                        resolver.openOutputStream(uri)?.use { }
                    }
                    fun unexpectedSecondCall(resolver: ContentResolver, uri: Uri) {
                        resolver.openOutputStream(uri)?.use { }
                    }
                }
                """.trimIndent(),
            )

            val violations = SafOutputStreamScanner.scanDirectory(tempRoot)
            assertEquals(2, violations.size)
        } finally {
            val _ = tempRoot.deleteRecursively()
        }
    }
}
