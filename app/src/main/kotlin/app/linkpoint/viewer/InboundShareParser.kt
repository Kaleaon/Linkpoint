package app.linkpoint.viewer

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.storage.StorageManager
import android.provider.OpenableColumns
import androidx.core.content.IntentCompat
import androidx.core.content.pm.ShortcutManagerCompat
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.tools.SlurlParser
import app.linkpoint.core.tools.ViewerUriAction
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.InputStream
import java.net.URI
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Resolved Direct Share conversation target from Android's `EXTRA_SHORTCUT_ID`. */
sealed class DirectShareTarget {
    data class PrivateIm(
        val peerId: UUID,
    ) : DirectShareTarget()

    data class GroupChat(
        val groupId: UUID,
    ) : DirectShareTarget()
}

/** Queued inbound plain-text share awaiting destination selection or Direct Share routing. */
data class PendingInboundTextShare(
    val text: String,
    val subject: String? = null,
    val sourceAppLabel: String? = null,
    val directShareTarget: DirectShareTarget? = null,
)

/** Queued inbound share or upload shortcut waiting for `AssetUploadScreen` to consume. */
sealed class PendingInboundUpload {
    data class StagedImage(
        val filePath: String,
        val displayName: String,
        val sourceAppLabel: String? = null,
    ) : PendingInboundUpload()

    data class StagedImageItem(
        val filePath: String,
        val displayName: String,
    )

    data class StagedImageBatch(
        val batchDirPath: String,
        val items: List<StagedImageItem>,
        val sourceAppLabel: String? = null,
    ) : PendingInboundUpload()

    data object OpenTextureMode : PendingInboundUpload()

    data class SharedText(
        val text: String,
        val subject: String? = null,
    ) : PendingInboundUpload()

    /** One-tap promotion of a session-scoped Local Texture into Upload Studio's two-step quote flow. */
    data class LocalTexturePromotion(
        val localTextureId: UUID,
        val displayName: String,
    ) : PendingInboundUpload()
}

/** Queued launcher shortcut or AppSearch deep-link action deferred until the resident signs in. */
sealed class PendingShortcutAction {
    data object TeleportHome : PendingShortcutAction()

    data class TeleportLandmark(
        val assetId: UUID,
        val landmarkName: String,
    ) : PendingShortcutAction()

    data class TeleportLocation(
        val regionName: String,
        val x: Int,
        val y: Int,
        val z: Int,
        val landmarkName: String,
    ) : PendingShortcutAction()

    data class EquipOutfit(
        val folderId: UUID,
        val outfitName: String,
    ) : PendingShortcutAction()

    data class OpenFriendIm(
        val agentId: UUID,
        val friendName: String,
    ) : PendingShortcutAction()

    data class OpenFriendProfile(
        val agentId: UUID,
        val friendName: String,
    ) : PendingShortcutAction()
}

/** Parsed outcome of an inbound Android `ACTION_SEND` or `ACTION_SEND_MULTIPLE` share intent. */
sealed class InboundShareResult {
    data class SharedImage(
        val uriString: String,
    ) : InboundShareResult()

    data class SharedImageBatch(
        val uriStrings: List<String>,
        val skippedInvalidCount: Int = 0,
        val truncatedCount: Int = 0,
    ) : InboundShareResult()

    data class SharedSlurl(
        val slurl: String,
        val fullText: String,
    ) : InboundShareResult()

    data class SharedText(
        val text: String,
        val subject: String? = null,
        val directShareTarget: DirectShareTarget? = null,
        val shortcutId: String? = null,
    ) : InboundShareResult()

    data class InvalidUri(
        val rawUri: String?,
        val reason: String,
    ) : InboundShareResult()

    data object Unsupported : InboundShareResult()
}

/** Outcome of staging a batch of shared image URIs into a dedicated internal cache directory. */
data class StagedShareImageBatchResult(
    val batchDir: File,
    val readyItems: List<StagedShareImageResult.Ready>,
    val oversizedCount: Int = 0,
    val errorCount: Int = 0,
    val totalStagedBytes: Long = readyItems.sumOf { it.byteSize },
    val skippedDueToLowSpaceCount: Int = 0,
)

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
    const val MAX_SHARED_IMAGE_BATCH_COUNT: Int = 10

    private const val DIRECT_SHARE_IM_PREFIX = "conv_im_"
    private const val DIRECT_SHARE_GROUP_PREFIX = "conv_group_"

    private val SUPPORTED_IMAGE_URI_SCHEMES = setOf("content")
    private val BARE_MAPS_SLURL_REGEX =
        Regex("""(?i)(?:^|[\s(])((?:maps\.secondlife\.com|www\.slurl\.com|slurl\.com)/secondlife/[^\s<>"]+)""")

    /** Maps a Direct Share shortcut ID (`conv_im_<uuid>` or `conv_group_<uuid>`) to a chat target. */
    fun parseDirectShareShortcutId(shortcutId: String?): DirectShareTarget? {
        val clean = shortcutId?.trim().orEmpty()
        if (clean.isEmpty()) return null
        return when {
            clean.startsWith(DIRECT_SHARE_IM_PREFIX) -> {
                val rawUuid = clean.removePrefix(DIRECT_SHARE_IM_PREFIX)
                runCatching { UUID.fromString(rawUuid) }.getOrNull()?.let { DirectShareTarget.PrivateIm(it) }
            }

            clean.startsWith(DIRECT_SHARE_GROUP_PREFIX) -> {
                val rawUuid = clean.removePrefix(DIRECT_SHARE_GROUP_PREFIX)
                runCatching { UUID.fromString(rawUuid) }.getOrNull()?.let { DirectShareTarget.GroupChat(it) }
            }

            else -> null
        }
    }

    /**
     * Parses raw `ACTION_SEND` fields without depending on Android framework types.
     */
    fun parseSend(
        mimeType: String?,
        streamUriString: String?,
        sharedText: String?,
        sharedSubject: String? = null,
        shortcutId: String? = null,
        ownPackageName: String? = null,
    ): InboundShareResult {
        val normalizedMime = mimeType?.trim()?.lowercase(Locale.US).orEmpty()
        if (normalizedMime.startsWith("image/")) {
            val raw = streamUriString?.trim().orEmpty()
            val invalidReason = validateImageUri(streamUriString, ownPackageName)
            if (invalidReason != null) {
                return InboundShareResult.InvalidUri(
                    rawUri = raw.ifEmpty { streamUriString },
                    reason = invalidReason,
                )
            }
            return InboundShareResult.SharedImage(uriString = raw)
        }

        if (normalizedMime == "text/plain" || normalizedMime.startsWith("text/")) {
            val text = sharedText?.trim().orEmpty()
            if (text.isEmpty()) {
                return InboundShareResult.Unsupported
            }
            val cleanShortcutId = shortcutId?.trim()?.takeIf { it.isNotEmpty() }
            val directTarget = parseDirectShareShortcutId(cleanShortcutId)
            if (directTarget != null) {
                return InboundShareResult.SharedText(
                    text = text,
                    subject = sharedSubject?.trim()?.takeIf { it.isNotEmpty() },
                    directShareTarget = directTarget,
                    shortcutId = cleanShortcutId,
                )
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
     * Parses raw `ACTION_SEND_MULTIPLE` image URI lists without depending on Android framework types.
     * Validates external `content://` URIs, caps batches at [MAX_SHARED_IMAGE_BATCH_COUNT],
     * and reports skipped invalid or truncated counts.
     */
    fun parseSendMultiple(
        mimeType: String?,
        streamUriStrings: List<String?>,
        maxBatchCount: Int = MAX_SHARED_IMAGE_BATCH_COUNT,
        ownPackageName: String? = null,
    ): InboundShareResult {
        val normalizedMime = mimeType?.trim()?.lowercase(Locale.US).orEmpty()
        if (!normalizedMime.startsWith("image/")) {
            return InboundShareResult.Unsupported
        }
        if (streamUriStrings.isEmpty()) {
            return InboundShareResult.InvalidUri(
                rawUri = null,
                reason = "Shared image batch intent is missing stream URIs.",
            )
        }
        val validUris = ArrayList<String>(streamUriStrings.size.coerceAtMost(maxBatchCount))
        var skippedInvalid = 0
        var truncated = 0
        var firstInvalid: String? = null
        for (rawCandidate in streamUriStrings) {
            val raw = rawCandidate?.trim().orEmpty()
            if (validateImageUri(rawCandidate, ownPackageName) != null) {
                skippedInvalid++
                if (firstInvalid == null) firstInvalid = rawCandidate
                continue
            }
            if (validUris.size < maxBatchCount) {
                validUris += raw
            } else {
                truncated++
            }
        }
        if (validUris.isEmpty()) {
            return InboundShareResult.InvalidUri(
                rawUri = firstInvalid,
                reason = "No supported image URIs found in shared batch.",
            )
        }
        return InboundShareResult.SharedImageBatch(
            uriStrings = validUris,
            skippedInvalidCount = skippedInvalid,
            truncatedCount = truncated,
        )
    }

    /**
     * Parses an Android [Intent] with `ACTION_SEND` or `ACTION_SEND_MULTIPLE`, supporting
     * `EXTRA_STREAM` (plus `clipData` fallback) for images and `EXTRA_TEXT` + `EXTRA_SHORTCUT_ID`
     * for Direct Share, SLURLs, and plain text.
     */
    fun parseIntent(
        intent: Intent?,
        ownPackageName: String? = null,
    ): InboundShareResult {
        if (intent == null) return InboundShareResult.Unsupported
        return when (intent.action) {
            Intent.ACTION_SEND -> {
                val streamUri: Uri? =
                    IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                        ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
                val sharedText =
                    intent.getStringExtra(Intent.EXTRA_TEXT)
                        ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                val sharedSubject = intent.getStringExtra(Intent.EXTRA_SUBJECT)
                val shortcutId = intent.getStringExtra(ShortcutManagerCompat.EXTRA_SHORTCUT_ID)
                parseSend(
                    mimeType = intent.type,
                    streamUriString = streamUri?.toString(),
                    sharedText = sharedText,
                    sharedSubject = sharedSubject,
                    shortcutId = shortcutId,
                    ownPackageName = ownPackageName,
                )
            }

            Intent.ACTION_SEND_MULTIPLE -> {
                val extraUris = IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                    ?.map { it.toString() }
                    .orEmpty()
                val uriStrings = if (extraUris.isNotEmpty()) {
                    extraUris
                } else {
                    val clip = intent.clipData
                    if (clip != null && clip.itemCount > 0) {
                        (0 until clip.itemCount).mapNotNull { idx -> clip.getItemAt(idx)?.uri?.toString() }
                    } else {
                        emptyList()
                    }
                }
                parseSendMultiple(
                    mimeType = intent.type,
                    streamUriStrings = uriStrings,
                    ownPackageName = ownPackageName,
                )
            }

            else -> InboundShareResult.Unsupported
        }
    }

    /** Clears `ACTION_SEND` / `ACTION_SEND_MULTIPLE` payload extras from [intent] after consumption. */
    fun clearFromIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_SEND_MULTIPLE) return
        intent.action = null
        intent.removeExtra(Intent.EXTRA_STREAM)
        intent.removeExtra(Intent.EXTRA_TEXT)
        intent.removeExtra(Intent.EXTRA_SUBJECT)
        intent.removeExtra(ShortcutManagerCompat.EXTRA_SHORTCUT_ID)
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

    fun isOwnPackageAuthority(
        authority: String?,
        ownPackageName: String?,
    ): Boolean {
        val normalizedPkg = ownPackageName?.trim()?.lowercase(Locale.US).orEmpty()
        if (normalizedPkg.isEmpty()) return false
        val rawAuthority = authority?.trim().orEmpty()
        if (rawAuthority.isEmpty()) return false
        val normalizedAuthority = rawAuthority.substringAfterLast('@').trim().lowercase(Locale.US)
        if (normalizedAuthority.isEmpty()) return false
        return normalizedAuthority == normalizedPkg || normalizedAuthority.startsWith("$normalizedPkg.")
    }

    internal fun extractUriAuthority(rawUri: String): String? {
        val trimmed = rawUri.trim()
        if (trimmed.isEmpty()) return null
        val schemeEnd = trimmed.indexOf("://")
        if (schemeEnd <= 0) return null
        val afterScheme = trimmed.substring(schemeEnd + 3)
        val endIdx = afterScheme.indexOfFirst { it == '/' || it == '?' || it == '#' }
        val rawAuthority = (if (endIdx >= 0) afterScheme.substring(0, endIdx) else afterScheme).trim()
        if (rawAuthority.isEmpty()) return null
        val withoutUserInfo = rawAuthority.substringAfterLast('@').trim()
        return withoutUserInfo.takeIf { it.isNotEmpty() }?.lowercase(Locale.US)
    }

    private fun validateImageUri(
        rawUri: String?,
        ownPackageName: String?,
    ): String? {
        val raw = rawUri?.trim().orEmpty()
        if (raw.isEmpty()) {
            return "Shared image intent is missing a stream URI."
        }
        val scheme = extractUriScheme(raw)
        if (!isSupportedImageUriScheme(scheme)) {
            return "Unsupported image URI scheme: ${scheme ?: "none"}."
        }
        val authority = extractUriAuthority(raw)
            ?: return "Shared image URI is missing a content authority."
        if (isOwnPackageAuthority(authority, ownPackageName)) {
            return "Shared image URI authority belongs to this application."
        }
        return null
    }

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
    const val DEFAULT_MIN_FREE_SPACE_BYTES: Long = 64L * 1024L * 1024L

    private val activeStagingDirPaths: MutableSet<String> = ConcurrentHashMap.newKeySet()

    internal class BatchStageSource(
        val resolveDisplayName: () -> String,
        val openStream: () -> InputStream?,
    )

    /** Pure JVM-testable streaming copy with strict byte-limit enforcement. */
    fun stageStream(
        input: InputStream,
        targetFile: File,
        displayName: String,
        maxBytes: Long = InboundShareParser.MAX_SHARED_IMAGE_BYTES,
        checkCancelled: () -> Unit = {},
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
                    checkCancelled()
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
        val failure = copyResult.exceptionOrNull()
        if (failure is CancellationException) {
            val _ = targetFile.delete()
            throw failure
        }
        val outcome = copyResult.getOrElse { err ->
            StagedShareImageResult.Error(err.message ?: "Could not read shared image.")
        }
        if (outcome !is StagedShareImageResult.Ready) {
            val _ = targetFile.delete()
        }
        return outcome
    }

    /**
     * Deletes stale files and batch directories in `cacheDir/inbound_shares/`, preserving
     * [keepFilePath] and [keepDirPath] if an active pending inbound upload still references them.
     */
    fun cleanupStaleFiles(
        cacheDir: File,
        keepFilePath: String? = null,
        keepDirPath: String? = null,
    ): Int {
        val stagingDir = File(cacheDir, STAGING_DIR_NAME)
        if (!stagingDir.isDirectory) return 0
        val keepCanonical = keepFilePath
            ?.takeIf { it.isNotBlank() }
            ?.let { path -> runCatching { File(path).canonicalPath }.getOrElse { File(path).absolutePath } }
        val keepDirCanonical = keepDirPath
            ?.takeIf { it.isNotBlank() }
            ?.let { path -> runCatching { File(path).canonicalPath }.getOrElse { File(path).absolutePath } }
        var deleted = 0
        for (entry in stagingDir.listFiles().orEmpty()) {
            val candidatePath = runCatching { entry.canonicalPath }.getOrElse { entry.absolutePath }
            if (entry.isDirectory) {
                if ((keepDirCanonical != null && candidatePath == keepDirCanonical) || candidatePath in activeStagingDirPaths) {
                    continue
                }
                for (child in entry.listFiles().orEmpty()) {
                    if (runCatching { child.delete() }.getOrDefault(false)) {
                        deleted++
                    }
                }
                val _ = runCatching { entry.delete() }
            } else if (entry.isFile) {
                if (keepCanonical != null && candidatePath == keepCanonical) continue
                if (runCatching { entry.delete() }.getOrDefault(false)) {
                    deleted++
                }
            }
        }
        return deleted
    }

    /** Convenience overload for [Context]-based startup cleanup. */
    fun cleanupStaleFiles(
        context: Context,
        keepFilePath: String? = null,
        keepDirPath: String? = null,
    ): Int = cleanupStaleFiles(context.cacheDir, keepFilePath, keepDirPath)

    /** Deletes a staged batch directory and all files inside it. */
    fun deleteBatchDirectory(batchDirPath: String): Boolean {
        val dir = File(batchDirPath)
        if (!dir.exists()) return false
        return runCatching { dir.deleteRecursively() }.getOrDefault(false)
    }

    /**
     * Reads [stagedFile] bytes into memory and immediately deletes the staged file so consumed
     * inbound shares do not linger in `cacheDir/inbound_shares/`.
     */
    fun readAndDeleteStagedFile(stagedFile: File): ByteArray = try {
        runCatching { stagedFile.readBytes() }.getOrDefault(ByteArray(0))
    } finally {
        val _ = runCatching { stagedFile.delete() }
    }

    /** Copies [uri] via [Context.getContentResolver] into `cacheDir/inbound_shares/`. */
    fun stageSharedUri(
        context: Context,
        uri: Uri,
        maxBytes: Long = InboundShareParser.MAX_SHARED_IMAGE_BYTES,
    ): StagedShareImageResult {
        if (!isAllowedExternalContentUri(context, uri)) {
            return StagedShareImageResult.Error("Unsupported shared image URI.")
        }
        val displayName = resolveDisplayName(context, uri)
        val stagingDir = File(context.cacheDir, STAGING_DIR_NAME)
        if (!stagingDir.exists()) {
            val _ = stagingDir.mkdirs()
        } else {
            stagingDir.listFiles()?.forEach { old ->
                val _ = runCatching { old.deleteRecursively() }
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

    /**
     * Pure JVM-testable batch staging helper that sweeps stale unreferenced files before creating
     * a new `batch_*` directory, enforces per-item and cumulative batch byte budgets plus a
     * minimum free-space reserve, and deletes the partial `batchDir` on cancellation or failure.
     */
    internal fun stageBatchStreams(
        cacheDir: File,
        sources: List<BatchStageSource>,
        maxBytes: Long = InboundShareParser.MAX_SHARED_IMAGE_BYTES,
        maxTotalBatchBytes: Long = DeviceTierDefaults.DEFAULT_INBOUND_SHARE_BATCH_MAX_BYTES,
        minFreeSpaceBytes: Long = DEFAULT_MIN_FREE_SPACE_BYTES,
        keepFilePath: String? = null,
        keepDirPath: String? = null,
        usableSpaceProvider: () -> Long = { cacheDir.usableSpace },
        checkCancelled: () -> Unit = {},
    ): StagedShareImageBatchResult {
        checkCancelled()
        val _ = cleanupStaleFiles(
            cacheDir = cacheDir,
            keepFilePath = keepFilePath,
            keepDirPath = keepDirPath,
        )
        val stagingRoot = File(cacheDir, STAGING_DIR_NAME)
        if (!stagingRoot.exists()) {
            val _ = stagingRoot.mkdirs()
        }
        val batchDir = File(stagingRoot, "batch_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}")
        val batchDirCanonical = runCatching { batchDir.canonicalPath }.getOrElse { batchDir.absolutePath }
        val _ = activeStagingDirPaths.add(batchDirCanonical)
        val _ = batchDir.mkdirs()
        val ready = ArrayList<StagedShareImageResult.Ready>(sources.size)
        var stagedBytes = 0L
        var oversized = 0
        var errors = 0
        var skippedLowSpace = 0

        try {
            for ((index, source) in sources.withIndex()) {
                checkCancelled()
                if (minFreeSpaceBytes > 0L && usableSpaceProvider() < minFreeSpaceBytes) {
                    errors++
                    skippedLowSpace++
                    continue
                }
                val remainingBatchBytes = maxTotalBatchBytes - stagedBytes
                val perItemMaxBytes = minOf(maxBytes, remainingBatchBytes)
                if (perItemMaxBytes <= 0L) {
                    oversized++
                    continue
                }
                val inputStream = try {
                    source.openStream()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
                if (inputStream == null) {
                    errors++
                    continue
                }
                val result = inputStream.use { stream ->
                    val displayName = source.resolveDisplayName()
                    val safeExtension = displayName.substringAfterLast('.', "").lowercase(Locale.US)
                        .filter { it.isLetterOrDigit() }
                        .take(8)
                        .ifEmpty { "img" }
                    val targetFile = File(batchDir, "item_${index}_$safeExtension.$safeExtension")
                    stageStream(
                        input = stream,
                        targetFile = targetFile,
                        displayName = displayName,
                        maxBytes = perItemMaxBytes,
                        checkCancelled = checkCancelled,
                    )
                }
                when (result) {
                    is StagedShareImageResult.Ready -> {
                        ready += result
                        stagedBytes += result.byteSize
                    }

                    is StagedShareImageResult.TooLarge -> oversized++

                    is StagedShareImageResult.Error -> errors++
                }
            }
            checkCancelled()
        } catch (t: Throwable) {
            val _ = runCatching { batchDir.deleteRecursively() }
            throw t
        } finally {
            val _ = activeStagingDirPaths.remove(batchDirCanonical)
        }
        if (ready.isEmpty()) {
            val _ = runCatching { batchDir.deleteRecursively() }
        }
        return StagedShareImageBatchResult(
            batchDir = batchDir,
            readyItems = ready,
            oversizedCount = oversized,
            errorCount = errors,
            totalStagedBytes = stagedBytes,
            skippedDueToLowSpaceCount = skippedLowSpace,
        )
    }

    /**
     * Bytes allocatable in [dir]'s volume, counting clearable cached data from other
     * apps (`StorageManager.getAllocatableBytes`, API 26+; minSdk is 29). Falls back
     * to [File.getUsableSpace] if the volume lookup fails.
     */
    internal fun allocatableSpaceBytes(context: Context, dir: File): Long {
        val storageManager = context.getSystemService(StorageManager::class.java)
        if (storageManager != null) {
            val allocatable = runCatching {
                storageManager.getAllocatableBytes(storageManager.getUuidForPath(dir))
            }.getOrNull()
            if (allocatable != null) return allocatable
        }
        return dir.usableSpace
    }

    /**
     * Copies multiple shared image [uris] into a dedicated batch subdirectory under
     * `cacheDir/inbound_shares/batch_<timestamp>_<uuid>/`, cleaning stale unreferenced caches
     * first and enforcing [maxBytes] per image, [maxTotalBatchBytes] across the batch, and
     * [minFreeSpaceBytes] usable disk headroom.
     */
    fun stageSharedUris(
        context: Context,
        uris: List<Uri>,
        maxBytes: Long = InboundShareParser.MAX_SHARED_IMAGE_BYTES,
        maxTotalBatchBytes: Long = DeviceTierDefaults.DEFAULT_INBOUND_SHARE_BATCH_MAX_BYTES,
        minFreeSpaceBytes: Long = DEFAULT_MIN_FREE_SPACE_BYTES,
        keepFilePath: String? = null,
        keepDirPath: String? = null,
        checkCancelled: () -> Unit = {},
    ): StagedShareImageBatchResult {
        val sources = uris.map { uri ->
            BatchStageSource(
                resolveDisplayName = { resolveDisplayName(context, uri) },
                openStream = {
                    if (!isAllowedExternalContentUri(context, uri)) {
                        null
                    } else {
                        runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()
                    }
                },
            )
        }
        return stageBatchStreams(
            cacheDir = context.cacheDir,
            usableSpaceProvider = { allocatableSpaceBytes(context, context.cacheDir) },
            sources = sources,
            maxBytes = maxBytes,
            maxTotalBatchBytes = maxTotalBatchBytes,
            minFreeSpaceBytes = minFreeSpaceBytes,
            keepFilePath = keepFilePath,
            keepDirPath = keepDirPath,
            checkCancelled = checkCancelled,
        )
    }

    internal fun isAllowedExternalContentUri(
        context: Context,
        uri: Uri,
    ): Boolean {
        if (!InboundShareParser.isSupportedImageUriScheme(uri.scheme)) return false
        val rawAuthority = uri.authority?.trim().orEmpty()
        if (rawAuthority.isEmpty()) return false
        val authority = rawAuthority.substringAfterLast('@').trim()
        if (authority.isEmpty()) return false
        val ownPackage = context.packageName
        if (InboundShareParser.isOwnPackageAuthority(authority, ownPackage)) return false
        val providerInfo = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.resolveContentProvider(authority, PackageManager.ComponentInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.resolveContentProvider(authority, 0)
            }
        }.getOrNull()
        if (providerInfo != null && providerInfo.packageName.equals(ownPackage, ignoreCase = true)) {
            return false
        }
        return true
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
