package app.linkpoint.viewer.diagnostics

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import app.linkpoint.core.diagnostics.BugReport
import app.linkpoint.core.diagnostics.BugReportFormatter
import app.linkpoint.core.diagnostics.BugReportSanitizer
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** Result of saving a sanitized bug report (or bundle) to the device Downloads folder. */
sealed class BugReportSaveResult {
    data class Saved(
        val fileName: String,
        val locationLabel: String,
    ) : BugReportSaveResult()

    /**
     * Returned on Android 8–9 (API 26–28) where scoped [MediaStore.Downloads] is unavailable so
     * the UI can launch the zero-permission system document picker (`CreateDocument`).
     */
    data class NeedsDocumentPicker(
        val suggestedFileName: String,
        val content: String,
    ) : BugReportSaveResult()

    data class Failed(
        val reason: String,
    ) : BugReportSaveResult()
}

/**
 * Zero-permission exporter that saves sanitized Markdown bug reports to the device's public
 * `Downloads/Linkpoint` directory via [MediaStore.Downloads] on Android 10+ (API 29+) and
 * falls back to Storage Access Framework (`CreateDocument`) on Android 8–9 (API 26–28).
 */
object BugReportExporter {
    private val fileTimestampFmt: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC)

    const val DOWNLOADS_SUBFOLDER = "Linkpoint"
    const val MARKDOWN_MIME_TYPE = "text/markdown"

    fun sanitizeFileName(raw: String, fallbackExt: String = "md"): String {
        val cleanExt = fallbackExt.filter { it.isLetterOrDigit() }.lowercase().ifBlank { "md" }
        val base = raw
            .replace('\\', '_')
            .replace('/', '_')
            .replace("..", "_")
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .trim('.', '_', '-')
            .take(80)
        if (base.isBlank()) return "linkpoint-bug-report.$cleanExt"
        return if (base.contains('.')) base else "$base.$cleanExt"
    }

    fun buildReportFileName(report: BugReport, extension: String = "md"): String {
        val safeFingerprint = report.fingerprint
            .replace(Regex("[^a-zA-Z0-9_-]"), "")
            .ifBlank { "report" }
            .take(24)
        val ts = runCatching { fileTimestampFmt.format(Instant.ofEpochMilli(report.timestampMs)) }
            .getOrDefault("unknown")
        val cleanExt = extension.filter { it.isLetterOrDigit() }.lowercase().ifBlank { "md" }
        return sanitizeFileName("linkpoint-bug-$safeFingerprint-$ts.$cleanExt", cleanExt)
    }

    fun buildBundleFileName(timestampMs: Long = System.currentTimeMillis(), extension: String = "md"): String {
        val ts = runCatching { fileTimestampFmt.format(Instant.ofEpochMilli(timestampMs)) }
            .getOrDefault("unknown")
        val cleanExt = extension.filter { it.isLetterOrDigit() }.lowercase().ifBlank { "md" }
        return sanitizeFileName("linkpoint-bug-reports-$ts.$cleanExt", cleanExt)
    }

    fun formatBundleMarkdown(reports: List<BugReport>): String = buildString {
        appendLine("# Linkpoint Bug Reports Export")
        appendLine()
        appendLine("- **Exported Reports:** ${reports.size}")
        appendLine("- **Exported At (UTC):** ${Instant.now()}")
        appendLine("- **Privacy:** Passwords, tokens, session IDs, capability URLs, and public IPs are redacted.")
        appendLine()
        for ((index, report) in reports.withIndex()) {
            val clean = BugReportSanitizer.sanitizeReport(report)
            appendLine("---")
            appendLine()
            appendLine("<!-- Report ${index + 1} of ${reports.size} -->")
            appendLine()
            append(BugReportFormatter.toMarkdown(clean))
            appendLine()
        }
    }

    /**
     * Writes sanitized [markdown] to `Downloads/Linkpoint/<fileName>` on Android 10+ (API 29+)
     * with zero runtime storage permissions. On API 26–28, returns [BugReportSaveResult.NeedsDocumentPicker]
     * so the caller can invoke the zero-permission system document creation picker.
     */
    fun saveMarkdownToDownloads(
        ctx: Context,
        fileName: String,
        markdown: String,
    ): BugReportSaveResult {
        val safeName = sanitizeFileName(fileName, "md")
        val cleanContent = BugReportSanitizer.sanitize(markdown)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return BugReportSaveResult.NeedsDocumentPicker(
                suggestedFileName = safeName,
                content = cleanContent,
            )
        }

        val resolver = ctx.contentResolver
        val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/$DOWNLOADS_SUBFOLDER"
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, safeName)
            put(MediaStore.Downloads.MIME_TYPE, MARKDOWN_MIME_TYPE)
            put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }

        var insertedUri: Uri? = null
        return try {
            insertedUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: return BugReportSaveResult.Failed("MediaStore declined creating $safeName in Downloads.")
            resolver.openOutputStream(insertedUri)?.use { out ->
                out.write(cleanContent.toByteArray(Charsets.UTF_8))
                out.flush()
            } ?: run {
                resolver.delete(insertedUri, null, null)
                return BugReportSaveResult.Failed("Could not open Downloads output stream for $safeName.")
            }
            val publishValues = ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }
            resolver.update(insertedUri, publishValues, null, null)
            BugReportSaveResult.Saved(
                fileName = safeName,
                locationLabel = "$relativePath/$safeName",
            )
        } catch (t: Throwable) {
            insertedUri?.let { uri -> val _ = runCatching { resolver.delete(uri, null, null) } }
            BugReportSaveResult.Failed(t.message ?: t::class.simpleName ?: "Unknown error saving to Downloads")
        }
    }

    fun buildSnapshotFileName(report: BugReport, extension: String = "jpg"): String {
        val safeFingerprint = report.fingerprint
            .replace(Regex("[^a-zA-Z0-9_-]"), "")
            .ifBlank { "report" }
            .take(24)
        val ts = runCatching { fileTimestampFmt.format(Instant.ofEpochMilli(report.timestampMs)) }
            .getOrDefault("unknown")
        val cleanExt = extension.filter { it.isLetterOrDigit() }.lowercase().ifBlank { "jpg" }
        return sanitizeFileName("linkpoint-bug-$safeFingerprint-$ts-snapshot.$cleanExt", cleanExt)
    }

    /**
     * Writes binary attachment bytes (such as a JPEG viewport snapshot) to
     * `Downloads/Linkpoint/<fileName>` on Android 10+ (API 29+) without storage permissions.
     */
    fun saveBytesToDownloads(
        ctx: Context,
        fileName: String,
        bytes: ByteArray,
        mimeType: String = "image/jpeg",
    ): BugReportSaveResult {
        val safeName = sanitizeFileName(fileName, "jpg")
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return BugReportSaveResult.Failed("Binary Downloads export requires Android 10+; use Share to export image.")
        }
        val resolver = ctx.contentResolver
        val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/$DOWNLOADS_SUBFOLDER"
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, safeName)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        var insertedUri: Uri? = null
        return try {
            insertedUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: return BugReportSaveResult.Failed("MediaStore declined creating $safeName in Downloads.")
            resolver.openOutputStream(insertedUri)?.use { out ->
                out.write(bytes)
                out.flush()
            } ?: run {
                resolver.delete(insertedUri, null, null)
                return BugReportSaveResult.Failed("Could not open Downloads output stream for $safeName.")
            }
            val publishValues = ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }
            resolver.update(insertedUri, publishValues, null, null)
            BugReportSaveResult.Saved(
                fileName = safeName,
                locationLabel = "$relativePath/$safeName",
            )
        } catch (t: Throwable) {
            insertedUri?.let { uri -> val _ = runCatching { resolver.delete(uri, null, null) } }
            BugReportSaveResult.Failed(t.message ?: t::class.simpleName ?: "Unknown error saving snapshot to Downloads")
        }
    }

    /** Writes sanitized [content] to a user-selected Storage Access Framework document [uri]. */
    fun writeToDocumentUri(
        ctx: Context,
        uri: Uri,
        content: String,
        suggestedName: String = "linkpoint-bug-report.md",
    ): BugReportSaveResult {
        val safeName = sanitizeFileName(suggestedName, "md")
        val cleanContent = BugReportSanitizer.sanitize(content)
        return try {
            ctx.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(cleanContent.toByteArray(Charsets.UTF_8))
                out.flush()
            } ?: return BugReportSaveResult.Failed("Could not open selected file for writing.")
            BugReportSaveResult.Saved(
                fileName = safeName,
                locationLabel = "Selected folder ($safeName)",
            )
        } catch (t: Throwable) {
            BugReportSaveResult.Failed(t.message ?: t::class.simpleName ?: "Failed writing bug report")
        }
    }
}
