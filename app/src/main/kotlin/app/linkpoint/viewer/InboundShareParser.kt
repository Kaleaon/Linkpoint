package app.linkpoint.viewer

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.IntentCompat
import app.linkpoint.core.tools.SlurlParser
import app.linkpoint.core.tools.ViewerUriAction
import java.io.File
import java.io.InputStream
import java.net.URI
import java.util.Locale
import java.util.UUID

/** Queued inbound share or upload shortcut waiting for `AssetUploadScreen` to consume. */
sealed class PendingInboundUpload {
    data class StagedImage(
        val filePath: String,
        val displayName: String,
        val sourceAppLabel: String? = null,
    ) : PendingInboundUpload()

    data object OpenTextureMode : PendingInboundUpload()

    data class SharedText(
        val text: String,
        val subject: String? = null,
    ) : PendingInboundUpload()
}

/** Queued launcher shortcut action deferred until the resident signs in. */
sealed class PendingShortcutAction {
    data object TeleportHome : PendingShortcutAction()

    data class TeleportLandmark(
        val assetId: UUID,
        val landmarkName: String,
    ) : PendingShortcutAction()
}

/** Parsed outcome of an inbound Android `ACTION_SEND` share intent. */
sealed class InboundShareResult {
    data class SharedImage(
        val uriString: String,
    ) : InboundShareResult()

    data class SharedSlurl(
        val slurl: String,
        val fullText: String,
    ) : InboundShareResult()

    data class SharedText(
        val text: String,
        val subject: String? = null,
    ) : InboundShareResult()

    data class InvalidUri(
        val rawUri: String?,
        val reason: String,
    ) : InboundShareResult()

    data object Unsupported : InboundShareResult()
}

/** Result of copying a shared `content://` image stream into internal cache before permission expiry. */
sealed class StagedShareImageResult {
    data class Ready(
        val file: File,
        val displayName: String,
        val byteSize: Long,
    ) : StagedShareImageResult()

    data class TooLarge(
        val maxBytes: Long,
    ) : StagedShareImageResult()

    data class Error(
        val message: String,
    ) : StagedShareImageResult()
}

/**
 * Pure JVM-testable parser for inbound Android `ACTION_SEND` intents (shared images and text/SLURLs).
 */
object InboundShareParser {
    const val MAX_SHARED_IMAGE_BYTES: Long = 20L * 1024L * 1024L
    const val MAX_SHARED_IMAGE_MB: Int = 20

    private val SUPPORTED_IMAGE_URI_SCHEMES = setOf("content", "file")
    private val BARE_MAPS_SLURL_REGEX =
        Regex("""(?i)(?:^|[\s(])((?:maps\.secondlife\.com|www\.slurl\.com|slurl\.com)/secondlife/[^\s<>"]+)""")

    /**
     * Parses raw `ACTION_SEND` fields without depending on Android framework types.
     */
    fun parseSend(
        mimeType: String?,
        streamUriString: String?,
        sharedText: String?,
        sharedSubject: String? = null,
    ): InboundShareResult {
        val normalizedMime = mimeType?.trim()?.lowercase(Locale.US).orEmpty()
        if (normalizedMime.startsWith("image/")) {
            val raw = streamUriString?.trim().orEmpty()
            if (raw.isEmpty()) {
                return InboundShareResult.InvalidUri(
                    rawUri = streamUriString,
                    reason = "Shared image intent is missing a stream URI.",
                )
            }
            val scheme = extractUriScheme(raw)
            if (!isSupportedImageUriScheme(scheme)) {
                return InboundShareResult.InvalidUri(
                    rawUri = raw,
                    reason = "Unsupported image URI scheme: ${scheme ?: "none"}.",
                )
            }
            return InboundShareResult.SharedImage(uriString = raw)
        }

        if (normalizedMime == "text/plain" || normalizedMime.startsWith("text/")) {
            val text = sharedText?.trim().orEmpty()
            if (text.isEmpty()) {
                return InboundShareResult.Unsupported
            }
            val extractedSlurl = extractFirstSlurl(text)
            if (extractedSlurl != null) {
                return InboundShareResult.SharedSlurl(
                    slurl = extractedSlurl,
                    fullText = text,
                )
            }
            return InboundShareResult.SharedText(
                text = text,
                subject = sharedSubject?.trim()?.takeIf { it.isNotEmpty() },
            )
        }

        return InboundShareResult.Unsupported
    }

    /**
     * Parses an Android [Intent] with `ACTION_SEND`, supporting `EXTRA_STREAM` (plus `clipData` fallback)
     * for images and `EXTRA_TEXT` for SLURLs / plain text.
     */
    fun parseIntent(intent: Intent?): InboundShareResult {
        if (intent == null || intent.action != Intent.ACTION_SEND) {
            return InboundShareResult.Unsupported
        }
        val streamUri: Uri? =
            IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
        val sharedText =
            intent.getStringExtra(Intent.EXTRA_TEXT)
                ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
        val sharedSubject = intent.getStringExtra(Intent.EXTRA_SUBJECT)
        return parseSend(
            mimeType = intent.type,
            streamUriString = streamUri?.toString(),
            sharedText = sharedText,
            sharedSubject = sharedSubject,
        )
    }

    /** Clears `ACTION_SEND` payload extras from [intent] after consumption so re-delivery won't replay it. */
    fun clearFromIntent(intent: Intent?) {
        if (intent == null || intent.action != Intent.ACTION_SEND) return
        intent.action = null
        intent.removeExtra(Intent.EXTRA_STREAM)
        intent.removeExtra(Intent.EXTRA_TEXT)
        intent.removeExtra(Intent.EXTRA_SUBJECT)
        intent.clipData = null
    }

    /**
     * Extracts the first supported Second Life / OpenSim SLURL (`secondlife://`, `sl://`, `hop://`,
     * or `maps.secondlife.com/secondlife/` / `slurl.com/secondlife/`) from freeform shared text.
     */
    fun extractFirstSlurl(text: String): String? {
        if (text.isBlank()) return null
        val inlineLinks = SlurlParser.extractInlineLinks(text)
        val firstSlurl = inlineLinks.firstOrNull { it.action !is ViewerUriAction.WebUrl }
        if (firstSlurl != null) {
            return firstSlurl.rawUri
        }
        for (match in BARE_MAPS_SLURL_REGEX.findAll(text)) {
            val rawBare = trimTrailingPunctuation(match.groupValues[1])
            if (rawBare.isEmpty()) continue
            val candidate = "https://$rawBare"
            val action = SlurlParser.parseAction(candidate)
            if (action != null && action !is ViewerUriAction.WebUrl) {
                return candidate
            }
        }
        return null
    }

    fun isSupportedImageUriScheme(scheme: String?): Boolean = scheme?.trim()?.lowercase(Locale.US) in SUPPORTED_IMAGE_URI_SCHEMES

    internal fun extractUriScheme(rawUri: String): String? {
        val trimmed = rawUri.trim()
        if (trimmed.isEmpty()) return null
        val parsed = runCatching { URI(trimmed).scheme }.getOrNull()
        if (!parsed.isNullOrBlank()) return parsed.lowercase(Locale.US)
        val colonIdx = trimmed.indexOf(':')
        if (colonIdx <= 0) return null
        val prefix = trimmed.substring(0, colonIdx)
        return if (prefix.all { it.isLetterOrDigit() || it == '+' || it == '-' || it == '.' }) {
            prefix.lowercase(Locale.US)
        } else {
            null
        }
    }

    private fun trimTrailingPunctuation(raw: String): String {
        var end = raw.length
        while (end > 0) {
            when (raw[end - 1]) {
                '.', ',', ';', ':', '!', '?', ']', '}', '>' -> end--

                ')' -> {
                    val slice = raw.substring(0, end)
                    val opens = slice.count { it == '(' }
                    val closes = slice.count { it == ')' }
                    if (closes > opens) end-- else break
                }

                else -> break
            }
        }
        return raw.substring(0, end)
    }
}

/**
 * Copies inbound shared `content://` image streams into internal app cache before temporary
 * activity URI permissions expire, enforcing [InboundShareParser.MAX_SHARED_IMAGE_BYTES].
 */
object InboundShareStager {
    private const val STAGING_DIR_NAME = "inbound_shares"
    private const val COPY_BUFFER_SIZE = 16 * 1024

    /** Pure JVM-testable streaming copy with strict byte-limit enforcement. */
    fun stageStream(
        input: InputStream,
        targetFile: File,
        displayName: String,
        maxBytes: Long = InboundShareParser.MAX_SHARED_IMAGE_BYTES,
    ): StagedShareImageResult {
        val parent = targetFile.parentFile
        if (parent != null && !parent.exists()) {
            val _ = parent.mkdirs()
        }
        var totalBytes = 0L
        val buffer = ByteArray(COPY_BUFFER_SIZE)
        val copyResult = runCatching {
            targetFile.outputStream().use { out ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    totalBytes += read
                    if (totalBytes > maxBytes) {
                        return@runCatching StagedShareImageResult.TooLarge(maxBytes = maxBytes)
                    }
                    out.write(buffer, 0, read)
                }
            }
            if (totalBytes <= 0L) {
                StagedShareImageResult.Error("Shared image is empty.")
            } else {
                StagedShareImageResult.Ready(
                    file = targetFile,
                    displayName = displayName,
                    byteSize = totalBytes,
                )
            }
        }
        val outcome = copyResult.getOrElse { err ->
            StagedShareImageResult.Error(err.message ?: "Could not read shared image.")
        }
        if (outcome !is StagedShareImageResult.Ready) {
            val _ = targetFile.delete()
        }
        return outcome
    }

    /** Copies [uri] via [Context.getContentResolver] into `cacheDir/inbound_shares/`. */
    fun stageSharedUri(
        context: Context,
        uri: Uri,
        maxBytes: Long = InboundShareParser.MAX_SHARED_IMAGE_BYTES,
    ): StagedShareImageResult {
        if (!InboundShareParser.isSupportedImageUriScheme(uri.scheme)) {
            return StagedShareImageResult.Error("Unsupported shared image URI.")
        }
        val displayName = resolveDisplayName(context, uri)
        val stagingDir = File(context.cacheDir, STAGING_DIR_NAME)
        if (!stagingDir.exists()) {
            val _ = stagingDir.mkdirs()
        } else {
            stagingDir.listFiles()?.forEach { old ->
                val _ = old.delete()
            }
        }
        val safeExtension = displayName.substringAfterLast('.', "").lowercase(Locale.US)
            .filter { it.isLetterOrDigit() }
            .take(8)
            .ifEmpty { "img" }
        val targetFile = File(stagingDir, "shared_${System.currentTimeMillis()}.$safeExtension")
        val inputStream = runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()
            ?: return StagedShareImageResult.Error("Could not open shared image stream.")
        return inputStream.use { stream ->
            stageStream(
                input = stream,
                targetFile = targetFile,
                displayName = displayName,
                maxBytes = maxBytes,
            )
        }
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String {
        var resolved = ""
        val _ = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        resolved = c.getString(idx).orEmpty().trim()
                    }
                }
            }
        }
        if (resolved.isNotBlank()) return resolved
        val segment = uri.lastPathSegment?.substringAfterLast('/')?.trim().orEmpty()
        return segment.ifBlank { "shared_image.jpg" }
    }
}
