package app.linkpoint.viewer.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Animation
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.graphics.scale
import app.linkpoint.core.audio.AudioUploadTranscoder
import app.linkpoint.core.image.J2kDecoder
import app.linkpoint.core.image.J2kEncodeOptions
import app.linkpoint.core.image.J2kEncoder
import app.linkpoint.core.inventory.NotecardParser
import app.linkpoint.core.model.AssetUploadQuote
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.scene.BvhEncodeOptions
import app.linkpoint.core.scene.ColladaToGltfOptions
import app.linkpoint.core.scene.MeshUploadEncoder
import app.linkpoint.viewer.InboundShareStager
import app.linkpoint.viewer.PendingInboundUpload
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.audio.AndroidVorbisAudioTranscoder
import app.linkpoint.viewer.data.SafDocumentWriter
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.subtleContainerTint
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.PredictiveBackSheetContainer
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSurface
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.effectiveResponsiveMaxWidth
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.themedEnabledState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

private const val IMAGE_PREVIEW_MAX_DIM_PX = 512

internal data class PickedUriMetadata(
    val displayName: String,
    val reportedSizeBytes: Long?,
)

private sealed class PickedUriIngestion {
    data class ImageReady(
        val fileName: String,
        val inspection: AssetInspection.Image,
        val previewBitmap: Bitmap?,
    ) : PickedUriIngestion()

    data class RawAssetReady(
        val fileName: String,
        val kind: UploadAssetKind,
        val bytes: ByteArray,
    ) : PickedUriIngestion()

    data class Failure(
        val message: String,
    ) : PickedUriIngestion()
}

/**
 * Query both [OpenableColumns.DISPLAY_NAME] and [OpenableColumns.SIZE] for a picked URI.
 * Providers that return `null` or `-1` for `SIZE` yield `reportedSizeBytes = null` so callers
 * fall back to the streaming byte cap during read.
 */
internal fun queryPickedUriMetadata(
    contentResolver: ContentResolver,
    uri: Uri,
    overrideDisplayName: String? = null,
): PickedUriMetadata {
    var resolvedName = overrideDisplayName?.takeIf { it.isNotBlank() } ?: "asset"
    var reportedSize: Long? = null
    try {
        contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                if (overrideDisplayName.isNullOrBlank()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                        resolvedName = cursor.getString(nameIdx)?.takeIf { it.isNotBlank() } ?: resolvedName
                    }
                }
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                    val size = cursor.getLong(sizeIdx)
                    if (size >= 0L) {
                        reportedSize = size
                    }
                }
            }
        }
    } catch (_: Exception) {
        // Provider may not support OpenableColumns; rely on fallback display name and streaming cap.
    }
    if (reportedSize == null && uri.scheme == "file") {
        val fileLen = uri.path?.let { java.io.File(it).takeIf { f -> f.isFile }?.length() }
        if (fileLen != null && fileLen >= 0L) {
            reportedSize = fileLen
        }
    }
    return PickedUriMetadata(
        displayName = resolvedName,
        reportedSizeBytes = reportedSize,
    )
}

private fun extractInterleavedPixels(bitmap: Bitmap): Pair<Int, ByteArray> {
    val w = bitmap.width
    val h = bitmap.height
    val hasAlpha = bitmap.hasAlpha()
    val components = if (hasAlpha) 4 else 3
    val argb = IntArray(w * h)
    bitmap.getPixels(argb, 0, w, 0, 0, w, h)
    val interleaved = ByteArray(w * h * components)
    if (hasAlpha) {
        for (i in argb.indices) {
            val px = argb[i]
            val o = i * 4
            interleaved[o] = ((px ushr 16) and 0xFF).toByte()
            interleaved[o + 1] = ((px ushr 8) and 0xFF).toByte()
            interleaved[o + 2] = (px and 0xFF).toByte()
            interleaved[o + 3] = ((px ushr 24) and 0xFF).toByte()
        }
    } else {
        for (i in argb.indices) {
            val px = argb[i]
            val o = i * 3
            interleaved[o] = ((px ushr 16) and 0xFF).toByte()
            interleaved[o + 1] = ((px ushr 8) and 0xFF).toByte()
            interleaved[o + 2] = (px and 0xFF).toByte()
        }
    }
    return components to interleaved
}

/**
 * Generates a `<= 512 px` preview thumbnail, scales [decodedBitmap] to [targetWidth]×[targetHeight],
 * extracts interleaved RGB/RGBA bytes in an isolated scope so the temporary `IntArray` is immediately
 * GC-eligible, and recycles all working bitmaps before returning.
 */
private fun buildPreviewAndExtractPixels(
    decodedBitmap: Bitmap,
    targetWidth: Int,
    targetHeight: Int,
): Triple<Bitmap, Int, ByteArray> {
    var previewBitmap: Bitmap? = null
    var workingBitmap: Bitmap? = null
    try {
        val dw = decodedBitmap.width
        val dh = decodedBitmap.height
        previewBitmap = if (dw > IMAGE_PREVIEW_MAX_DIM_PX || dh > IMAGE_PREVIEW_MAX_DIM_PX) {
            val scale = minOf(
                IMAGE_PREVIEW_MAX_DIM_PX.toFloat() / dw,
                IMAGE_PREVIEW_MAX_DIM_PX.toFloat() / dh,
            )
            val pw = (dw * scale).toInt().coerceAtLeast(1)
            val ph = (dh * scale).toInt().coerceAtLeast(1)
            decodedBitmap.scale(pw, ph)
        } else {
            decodedBitmap.copy(decodedBitmap.config ?: Bitmap.Config.ARGB_8888, false)
                ?: decodedBitmap.scale(dw, dh)
        }

        workingBitmap = if (dw != targetWidth || dh != targetHeight) {
            decodedBitmap.scale(targetWidth, targetHeight).also { scaled ->
                if (scaled !== decodedBitmap && !decodedBitmap.isRecycled) {
                    decodedBitmap.recycle()
                }
            }
        } else {
            decodedBitmap
        }

        val (components, interleaved) = extractInterleavedPixels(workingBitmap)
        return Triple(previewBitmap, components, interleaved)
    } catch (t: Throwable) {
        if (previewBitmap != null && previewBitmap !== decodedBitmap && !previewBitmap.isRecycled) {
            previewBitmap.recycle()
        }
        throw t
    } finally {
        if (workingBitmap != null && workingBitmap !== previewBitmap && !workingBitmap.isRecycled) {
            workingBitmap.recycle()
        }
        if (decodedBitmap !== previewBitmap && !decodedBitmap.isRecycled) {
            decodedBitmap.recycle()
        }
    }
}

private fun inspectRawJ2cForUpload(
    j2cBytes: ByteArray,
    fileName: String,
): Pair<AssetInspection.Image, Bitmap?> {
    val decoded = runCatching { J2kDecoder.decode(j2cBytes) }.getOrNull()
    val w = decoded?.width ?: 0
    val h = decoded?.height ?: 0
    val hasAlpha = (decoded?.components ?: 0) == 4
    return AssetUploadLogic.inspectImage(
        bytes = j2cBytes,
        fileName = fileName,
        widthPx = w,
        heightPx = h,
        encodedJ2cBytes = j2cBytes,
        encodedWidthPx = w,
        encodedHeightPx = h,
        hasAlpha = hasAlpha,
        wasResizedForPot = false,
    ) to null
}

/**
 * Stream-decode an image directly from [uri] via [contentResolver] in two passes
 * (`inJustDecodeBounds = true` followed by power-of-two `inSampleSize` targeting
 * [J2kEncoder.SL_MAX_TEXTURE_DIMENSION]), or pass through raw `.j2c` codestreams using the
 * bounded stream reader. Enforces [maxBytes] even when `OpenableColumns.SIZE` is unavailable.
 */
internal fun decodeAndEncodeImageFromUri(
    contentResolver: ContentResolver,
    uri: Uri,
    fileName: String,
    headerBytes: ByteArray,
    reportedByteSize: Long?,
    maxBytes: Long = AssetUploadLogic.MAX_IMAGE_INGESTION_BYTES,
    options: J2kEncodeOptions = J2kEncodeOptions(),
    emptyFileError: String = "Selected file is empty or unreadable.",
    openImageError: (String) -> String = { "Could not open image file \"$it\"." },
    decodeImageError: (String) -> String = { "Could not decode image file \"$it\"." },
): Pair<AssetInspection.Image, Bitmap?> {
    if (reportedByteSize != null && reportedByteSize > maxBytes) {
        throw AssetTooLargeStreamException(maxBytes)
    }

    if (AssetUploadLogic.isRawJ2cHeader(headerBytes)) {
        val readResult = contentResolver.openInputStream(uri)?.use { stream ->
            AssetUploadLogic.readStreamBounded(stream, maxBytes = maxBytes)
        } ?: BoundedReadResult.Empty
        return when (readResult) {
            BoundedReadResult.Empty -> throw IllegalArgumentException(emptyFileError)
            is BoundedReadResult.TooLarge -> throw AssetTooLargeStreamException(readResult.maxBytes)
            is BoundedReadResult.Success -> inspectRawJ2cForUpload(readResult.bytes, fileName)
        }
    }

    // Pass 1: Read original image bounds without allocating pixel memory.
    val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    contentResolver.openInputStream(uri)?.use { rawStream ->
        val bounded = BoundedInputStream(rawStream, maxBytes)
        try {
            val _ = BitmapFactory.decodeStream(bounded, null, boundsOpts)
        } catch (tooLarge: AssetTooLargeStreamException) {
            throw tooLarge
        } catch (err: Exception) {
            if (bounded.exceeded) throw AssetTooLargeStreamException(maxBytes)
            throw err
        }
        if (bounded.exceeded) throw AssetTooLargeStreamException(maxBytes)
    } ?: throw IllegalArgumentException(openImageError(fileName))

    val origW = boundsOpts.outWidth
    val origH = boundsOpts.outHeight
    if (origW <= 0 || origH <= 0) {
        throw IllegalArgumentException(decodeImageError(fileName))
    }

    val sampleSize = AssetUploadLogic.computeDecodeSampleSize(origW, origH, options.maxDimension)
    val (targetW, targetH) = J2kEncoder.computeTargetDimensions(
        width = origW,
        height = origH,
        maxDimension = options.maxDimension,
        resizeToPowerOfTwo = options.resizeToPowerOfTwo,
    )

    // Pass 2: Decode subsampled bitmap directly from ContentResolver with streaming byte cap.
    val decodeOpts = BitmapFactory.Options().apply {
        inSampleSize = sampleSize
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    var streamedBytes = 0L
    val decodedBitmap = contentResolver.openInputStream(uri)?.use { rawStream ->
        val bounded = BoundedInputStream(rawStream, maxBytes)
        val bmp = try {
            BitmapFactory.decodeStream(bounded, null, decodeOpts)
        } catch (tooLarge: AssetTooLargeStreamException) {
            throw tooLarge
        } catch (err: Exception) {
            if (bounded.exceeded) throw AssetTooLargeStreamException(maxBytes)
            throw err
        }
        if (bounded.exceeded) {
            if (bmp != null && !bmp.isRecycled) bmp.recycle()
            throw AssetTooLargeStreamException(maxBytes)
        }
        streamedBytes = bounded.bytesRead
        bmp
    } ?: throw IllegalArgumentException(decodeImageError(fileName))

    val sourceByteSize = (reportedByteSize ?: streamedBytes)
        .coerceIn(0L, Int.MAX_VALUE.toLong())
        .toInt()
    val (previewBitmap, components, interleaved) = buildPreviewAndExtractPixels(
        decodedBitmap = decodedBitmap,
        targetWidth = targetW,
        targetHeight = targetH,
    )
    return try {
        val inspection = AssetUploadLogic.encodeImagePixelsToJ2c(
            headerBytes = headerBytes,
            sourceByteSize = sourceByteSize,
            fileName = fileName,
            widthPx = targetW,
            heightPx = targetH,
            components = components,
            pixels = interleaved,
            options = options,
            sourceWidthPx = origW,
            sourceHeightPx = origH,
        )
        inspection to previewBitmap
    } catch (t: Throwable) {
        if (!previewBitmap.isRecycled) previewBitmap.recycle()
        throw t
    }
}

/**
 * Decode an Android image file (PNG/JPEG/WebP/BMP) or pass through an existing `.j2c` codestream,
 * producing an [AssetInspection.Image] populated with a Second Life JPEG2000 `.j2c` payload
 * (`<= 1024 px` power-of-two, lossless alpha) and an optional preview thumbnail.
 */
internal fun decodeAndEncodeImageForUpload(
    bytes: ByteArray,
    fileName: String,
    options: J2kEncodeOptions = J2kEncodeOptions(),
    decodeImageError: (String) -> String = { "Could not decode image file \"$it\"." },
): Pair<AssetInspection.Image, Bitmap?> {
    if (AssetUploadLogic.isRawJ2cHeader(bytes)) {
        return inspectRawJ2cForUpload(bytes, fileName)
    }

    val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    val _ = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
    val origW = boundsOpts.outWidth
    val origH = boundsOpts.outHeight
    if (origW <= 0 || origH <= 0) {
        throw IllegalArgumentException(decodeImageError(fileName))
    }

    val sampleSize = AssetUploadLogic.computeDecodeSampleSize(origW, origH, options.maxDimension)
    val (targetW, targetH) = J2kEncoder.computeTargetDimensions(
        width = origW,
        height = origH,
        maxDimension = options.maxDimension,
        resizeToPowerOfTwo = options.resizeToPowerOfTwo,
    )
    val decodeOpts = BitmapFactory.Options().apply {
        inSampleSize = sampleSize
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    val decodedBitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
        ?: throw IllegalArgumentException(decodeImageError(fileName))

    val (previewBitmap, components, interleaved) = buildPreviewAndExtractPixels(
        decodedBitmap = decodedBitmap,
        targetWidth = targetW,
        targetHeight = targetH,
    )
    return try {
        val inspection = AssetUploadLogic.encodeImagePixelsToJ2c(
            headerBytes = bytes,
            sourceByteSize = bytes.size,
            fileName = fileName,
            widthPx = targetW,
            heightPx = targetH,
            components = components,
            pixels = interleaved,
            options = options,
            sourceWidthPx = origW,
            sourceHeightPx = origH,
        )
        inspection to previewBitmap
    } catch (t: Throwable) {
        if (!previewBitmap.isRecycled) previewBitmap.recycle()
        throw t
    }
}

/**
 * Decodes a picked image for upload with localized failure messages, keeping the
 * [AssetUploadScreen] composable inside its line-count ratchet ceiling.
 */
private fun decodePickedImage(
    ctx: Context,
    uri: Uri,
    fileName: String,
    headerBytes: ByteArray,
    reportedSize: Long?,
    maxBytes: Long,
): Pair<AssetInspection.Image, Bitmap?> = decodeAndEncodeImageFromUri(
    contentResolver = ctx.contentResolver,
    uri = uri,
    fileName = fileName,
    headerBytes = headerBytes,
    reportedByteSize = reportedSize,
    maxBytes = maxBytes,
    emptyFileError = ctx.getString(R.string.commerce_upload_error_selected_file_empty),
    openImageError = { name ->
        ctx.getString(R.string.commerce_upload_error_open_image_file, name)
    },
    decodeImageError = { name ->
        ctx.getString(R.string.commerce_upload_error_decode_image_file, name)
    },
)

/**
 * Full Local Asset Upload Studio supporting on-device encoding and two-step server fee quotes:
 * - **3D Meshes**: Collada (`.dae`) → glTF 2.0 (`.glb`) → Multi-LOD `LLMesh` (`high`, `medium`,
 *   `low`, `lowest`, `physics_convex`) + `asset_resources`.
 * - **Images / Textures**: Photo Picker / Document Picker → pure-Kotlin JPEG2000 `.j2c` (`<= 1024 px`
 *   power-of-two, lossless alpha).
 * - **Animations**: `.bvh` → SL binary `.anim` v1.0 with priority and loop settings (60s max).
 * - **Sounds**: `.wav` → 44.1 kHz mono Ogg Vorbis via bundled native `libvorbisenc` (30s max).
 * - **PBR Materials**: glTF 2.0 PBR material JSON (`AT_MATERIAL = 57`).
 * - **Notecards & LSL Scripts**: `.txt` and `.lsl` UTF-8 assets.
 */
@Composable
fun AssetUploadScreen(
    host: ViewerHost,
    initialFolderId: UUID? = null,
    onClose: (() -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val audioTranscoder: AudioUploadTranscoder = remember { AndroidVorbisAudioTranscoder() }

    val connState by host.session.state.collectAsState()
    val caps by host.session.capabilities.collectAsState()
    val inventory by host.session.inventory.collectAsState()
    val balanceLinden by host.session.balance.collectAsState()
    val pendingInboundUpload by host.pendingInboundUpload.collectAsState()

    val hasUploadCap = connState == ConnectionState.CONNECTED && !caps["NewFileAgentInventory"].isNullOrBlank()

    // Auto-refresh live L$ balance when opening the upload studio if unknown (matching LindenPaymentModal).
    LaunchedEffect(connState, balanceLinden) {
        if (connState == ConnectionState.CONNECTED && balanceLinden == null) {
            host.session.refreshBalance()
        }
    }

    var kind by remember { mutableStateOf(UploadAssetKind.MESH) }
    var fileName by remember { mutableStateOf("") }
    var assetName by remember { mutableStateOf("") }
    var assetDesc by remember {
        mutableStateOf(ctx.getString(R.string.commerce_upload_default_asset_description))
    }
    var rawBytes by remember { mutableStateOf<ByteArray?>(null) }

    // Collada (.dae) -> glTF 2.0 conversion options & stage
    var colladaOptions by remember { mutableStateOf(ColladaToGltfOptions()) }
    var meshStage by remember { mutableStateOf(MeshConversionStage.NO_FILE) }

    // BVH -> .anim v1.0 encoding options
    var bvhOptions by remember { mutableStateOf(BvhEncodeOptions()) }

    // Format-specific inspection & bitmap thumbnail (for images)
    var inspection by remember { mutableStateOf<AssetInspection?>(null) }
    var imagePreviewBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var transcodingBusy by remember { mutableStateOf(false) }
    var parseError by remember { mutableStateOf<String?>(null) }
    var statusNotice by remember { mutableStateOf<String?>(null) }
    var sharedBannerKind by remember { mutableStateOf<UploadAssetKind?>(null) }
    var sharedSourceLabel by remember { mutableStateOf<String?>(null) }

    // Multi-image inbound batch queue state
    var batchDirPath by remember { mutableStateOf<String?>(null) }
    var imageQueue by remember { mutableStateOf<List<QueuedUploadImage>>(emptyList()) }
    var activeQueueIndex by remember { mutableIntStateOf(0) }
    var queueThumbnails by remember { mutableStateOf<Map<Int, Bitmap>>(emptyMap()) }

    // Next-owner permission toggles & target folder option
    var permModify by remember { mutableStateOf(true) }
    var permCopy by remember { mutableStateOf(true) }
    var permTransfer by remember { mutableStateOf(true) }
    var useCurrentFolder by remember(initialFolderId) { mutableStateOf(initialFolderId != null) }

    // Two-step server fee quote & upload confirmation state
    var quoteState by remember { mutableStateOf<UploadQuoteState>(UploadQuoteState.Idle) }
    var uploading by remember { mutableStateOf(false) }
    var uploadError by remember { mutableStateOf<String?>(null) }
    var receipts by remember { mutableStateOf<List<UploadedAssetReceipt>>(emptyList()) }

    // On-demand capture dialogs & Local Texture promotion state
    var showCameraCaptureDialog by remember { mutableStateOf(false) }
    var showMicRecordDialog by remember { mutableStateOf(false) }
    var promotingLocalTextureId by remember { mutableStateOf<UUID?>(null) }
    var promotingLocalTextureName by remember { mutableStateOf<String?>(null) }

    fun clearImageQueue() {
        val dirToClean = batchDirPath
        batchDirPath = null
        imageQueue = emptyList()
        activeQueueIndex = 0
        queueThumbnails = emptyMap()
        if (!dirToClean.isNullOrBlank()) {
            val _ = InboundShareStager.deleteBatchDirectory(dirToClean)
        }
    }

    DisposableEffect(batchDirPath) {
        val currentBatchDir = batchDirPath
        onDispose {
            if (!currentBatchDir.isNullOrBlank()) {
                val _ = InboundShareStager.deleteBatchDirectory(currentBatchDir)
            }
        }
    }

    DisposableEffect(imagePreviewBitmap) {
        val currentPreview = imagePreviewBitmap
        onDispose {
            if (currentPreview != null && !currentPreview.isRecycled) {
                currentPreview.recycle()
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose { host.worldInput.textInputFocused = false }
    }

    fun invalidateQuote() {
        if (quoteState !is UploadQuoteState.Idle) {
            quoteState = UploadQuoteState.Idle
        }
    }

    fun runColladaConversion(bytes: ByteArray, pickedName: String, options: ColladaToGltfOptions) {
        meshStage = MeshConversionStage.CONVERTING_COLLADA_TO_GLTF
        parseError = null
        statusNotice = null
        invalidateQuote()
        scope.launch {
            val result = withContext(Dispatchers.Default) {
                runCatching {
                    AssetUploadLogic.convertColladaToGltfAndPrepareMesh(
                        daeBytes = bytes,
                        fileName = pickedName,
                        options = options,
                        gltfCache = host.caches.gltfAssets,
                    )
                }
            }
            result.onSuccess { mesh ->
                inspection = mesh
                meshStage = MeshConversionStage.GLTF_READY
                val conv = mesh.conversionResult
                statusNotice = if (conv != null) {
                    ctx.getString(
                        R.string.commerce_upload_notice_collada_converted,
                        LocaleFormatters.directionalArrow(),
                        AssetUploadLogic.formatByteSize(mesh.llMeshBytes.size),
                        conv.conversionMs,
                    )
                } else {
                    ctx.getString(R.string.commerce_upload_notice_collada_converted_simple)
                }
            }.onFailure { err ->
                inspection = null
                meshStage = MeshConversionStage.CONVERSION_FAILED
                parseError = err.message ?: ctx.getString(
                    R.string.commerce_upload_error_collada_conversion_failed,
                    LocaleFormatters.directionalArrow(),
                )
            }
        }
    }

    fun runBvhEncode(bytes: ByteArray, pickedName: String, options: BvhEncodeOptions) {
        transcodingBusy = true
        parseError = null
        invalidateQuote()
        scope.launch {
            val info = withContext(Dispatchers.Default) {
                AssetUploadLogic.inspectAnimation(bytes, pickedName, options)
            }
            inspection = info
            transcodingBusy = false
            if (info.encodedAnimBytes != null && info.isBvhSource) {
                statusNotice = ctx.getString(R.string.commerce_upload_notice_encoded_bvh, AssetUploadLogic.formatByteSize(info.encodedAnimBytes.size), info.priority)
            }
        }
    }

    fun ingestPickedUri(
        uri: Uri,
        preferredKind: UploadAssetKind?,
        overrideDisplayName: String? = null,
        deleteFileAfterRead: java.io.File? = null,
    ) {
        parseError = null
        uploadError = null
        statusNotice = null
        invalidateQuote()
        val fallbackKind = kind
        scope.launch {
            transcodingBusy = true
            val ingestionResult = withContext(Dispatchers.IO) {
                var resolvedKindForError = preferredKind
                try {
                    val metadata = queryPickedUriMetadata(
                        contentResolver = ctx.contentResolver,
                        uri = uri,
                        overrideDisplayName = overrideDisplayName,
                    )
                    val resolvedName = metadata.displayName
                    val reportedSize = metadata.reportedSizeBytes

                    val preReadLimit = if (preferredKind != null) {
                        AssetUploadLogic.maxIngestionBytes(preferredKind)
                    } else {
                        AssetUploadLogic.MAX_ANY_INGESTION_BYTES
                    }
                    if (reportedSize != null && reportedSize > preReadLimit) {
                        val errKind = preferredKind ?: UploadAssetKind.MESH
                        return@withContext PickedUriIngestion.Failure(
                            AssetUploadLogic.formatTooLargeError(errKind, preReadLimit),
                        )
                    }

                    val headerMaxBytes = if (preferredKind == UploadAssetKind.IMAGE) {
                        16
                    } else {
                        AssetUploadLogic.HEADER_SNIFF_MAX_BYTES
                    }
                    val headerBytes = ctx.contentResolver.openInputStream(uri)?.use { stream ->
                        AssetUploadLogic.readHeaderBytes(stream, maxHeaderBytes = headerMaxBytes)
                    } ?: ByteArray(0)
                    if (headerBytes.isEmpty()) {
                        return@withContext PickedUriIngestion.Failure(ctx.getString(R.string.commerce_upload_error_selected_file_empty))
                    }

                    val resolvedKind = if (preferredKind == UploadAssetKind.IMAGE) {
                        UploadAssetKind.IMAGE
                    } else {
                        AssetUploadLogic.detectKind(resolvedName, headerBytes, fallbackKind)
                    }
                    resolvedKindForError = resolvedKind

                    val maxBytes = AssetUploadLogic.maxIngestionBytes(resolvedKind)
                    if (reportedSize != null && reportedSize > maxBytes) {
                        return@withContext PickedUriIngestion.Failure(
                            AssetUploadLogic.formatTooLargeError(resolvedKind, maxBytes),
                        )
                    }

                    if (resolvedKind == UploadAssetKind.IMAGE) {
                        val (info, preview) = decodePickedImage(ctx, uri, resolvedName, headerBytes, reportedSize, maxBytes)
                        PickedUriIngestion.ImageReady(
                            fileName = resolvedName,
                            inspection = info,
                            previewBitmap = preview,
                        )
                    } else {
                        val readResult = ctx.contentResolver.openInputStream(uri)?.use { stream ->
                            AssetUploadLogic.readStreamBounded(stream, maxBytes = maxBytes)
                        } ?: BoundedReadResult.Empty
                        when (readResult) {
                            BoundedReadResult.Empty ->
                                PickedUriIngestion.Failure(ctx.getString(R.string.commerce_upload_error_selected_file_empty))

                            is BoundedReadResult.TooLarge ->
                                PickedUriIngestion.Failure(
                                    AssetUploadLogic.formatTooLargeError(resolvedKind, readResult.maxBytes),
                                )

                            is BoundedReadResult.Success ->
                                PickedUriIngestion.RawAssetReady(
                                    fileName = resolvedName,
                                    kind = resolvedKind,
                                    bytes = readResult.bytes,
                                )
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (tooLarge: AssetTooLargeStreamException) {
                    val errKind = resolvedKindForError ?: UploadAssetKind.IMAGE
                    PickedUriIngestion.Failure(
                        AssetUploadLogic.formatTooLargeError(errKind, tooLarge.maxBytes),
                    )
                } catch (err: Exception) {
                    PickedUriIngestion.Failure(
                        err.message ?: ctx.getString(R.string.commerce_upload_error_load_selected_asset),
                    )
                } finally {
                    deleteFileAfterRead?.let { staged ->
                        val _ = runCatching { staged.delete() }
                    }
                }
            }

            when (ingestionResult) {
                is PickedUriIngestion.Failure -> {
                    transcodingBusy = false
                    parseError = ingestionResult.message
                    rawBytes = null
                    inspection = null
                    imagePreviewBitmap = null
                    meshStage = MeshConversionStage.NO_FILE
                }

                is PickedUriIngestion.ImageReady -> {
                    transcodingBusy = false
                    fileName = ingestionResult.fileName
                    assetName = ingestionResult.fileName.substringBeforeLast('.')
                        .ifBlank { ingestionResult.fileName }
                        .take(63)
                    kind = UploadAssetKind.IMAGE
                    rawBytes = null
                    meshStage = MeshConversionStage.NO_FILE
                    inspection = ingestionResult.inspection
                    imagePreviewBitmap = ingestionResult.previewBitmap
                    val j2cSize = ingestionResult.inspection.encodedJ2cBytes?.size ?: 0
                    statusNotice = ctx.getString(R.string.commerce_upload_notice_encoded_j2c, ingestionResult.inspection.encodedWidthPx, ingestionResult.inspection.encodedHeightPx, AssetUploadLogic.formatByteSize(j2cSize))
                }

                is PickedUriIngestion.RawAssetReady -> {
                    transcodingBusy = false
                    val pickedName = ingestionResult.fileName
                    val bytes = ingestionResult.bytes
                    val resolvedKind = ingestionResult.kind

                    fileName = pickedName
                    assetName = pickedName.substringBeforeLast('.').ifBlank { pickedName }.take(63)
                    rawBytes = bytes
                    imagePreviewBitmap = null
                    kind = resolvedKind

                    when (resolvedKind) {
                        UploadAssetKind.MESH -> {
                            if (AssetUploadLogic.isColladaSource(pickedName, bytes)) {
                                runColladaConversion(bytes, pickedName, colladaOptions)
                            } else {
                                meshStage = MeshConversionStage.CONVERTING_COLLADA_TO_GLTF
                                val result = withContext(Dispatchers.Default) {
                                    runCatching { AssetUploadLogic.prepareDirectGltfMesh(bytes, pickedName) }
                                }
                                result.onSuccess { mesh ->
                                    inspection = mesh
                                    meshStage = MeshConversionStage.DIRECT_GLTF_READY
                                    statusNotice = ctx.resources.getQuantityString(
                                        R.plurals.commerce_upload_notice_packaged_mesh,
                                        mesh.lodPackage.highTriangles,
                                        mesh.lodPackage.highTriangles,
                                        mesh.lodPackage.physicsHullVertices,
                                    )
                                }.onFailure { err ->
                                    inspection = null
                                    meshStage = MeshConversionStage.CONVERSION_FAILED
                                    parseError = err.message ?: ctx.getString(R.string.commerce_upload_error_parse_gltf)
                                }
                            }
                        }

                        UploadAssetKind.IMAGE -> {
                            // Handled above via PickedUriIngestion.ImageReady without retaining rawBytes.
                        }

                        UploadAssetKind.ANIMATION -> {
                            meshStage = MeshConversionStage.NO_FILE
                            runBvhEncode(bytes, pickedName, bvhOptions)
                        }

                        UploadAssetKind.SOUND -> {
                            meshStage = MeshConversionStage.NO_FILE
                            transcodingBusy = true
                            val outcome = transcodeAndInspectSound(ctx, audioTranscoder, bytes, pickedName)
                            transcodingBusy = false
                            inspection = outcome.inspection
                            statusNotice = outcome.statusNotice
                            parseError = outcome.parseError
                        }

                        UploadAssetKind.MATERIAL -> {
                            meshStage = MeshConversionStage.NO_FILE
                            val res = withContext(Dispatchers.Default) {
                                runCatching { AssetUploadLogic.inspectMaterial(bytes) }
                            }
                            res.onSuccess { inspection = it }
                                .onFailure { err ->
                                    inspection = null
                                    parseError = err.message ?: ctx.getString(R.string.commerce_upload_error_invalid_material_json)
                                }
                        }

                        UploadAssetKind.TEXT -> {
                            meshStage = MeshConversionStage.NO_FILE
                            inspection = withContext(Dispatchers.Default) {
                                AssetUploadLogic.inspectText(bytes, pickedName)
                            }
                        }
                    }
                }
            }
        }
    }

    // Zero-permission Android Document Picker (SAF)
    val documentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            clearImageQueue()
            sharedBannerKind = null
            sharedSourceLabel = null
            promotingLocalTextureId = null
            promotingLocalTextureName = null
            ingestPickedUri(uri, preferredKind = null)
        }
    }

    // Zero-permission Android Photo Picker (strictly Google Play policy compliant for images)
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            clearImageQueue()
            sharedBannerKind = null
            sharedSourceLabel = null
            promotingLocalTextureId = null
            promotingLocalTextureName = null
            ingestPickedUri(uri, preferredKind = UploadAssetKind.IMAGE)
        }
    }

    // On-demand CAMERA permission (never requested unless the user taps Capture Camera)
    val cameraPermissionRequester = rememberCameraPermissionRequester(
        host = host,
        reason = CameraPermissionReason.TEXTURE_CAPTURE,
    )

    // On-demand RECORD_AUDIO permission (never requested unless the user taps Record Mic)
    val micPermissionRequester = rememberMicrophonePermissionRequester(
        host = host,
        reason = MicrophonePermissionReason.SOUND_UPLOAD,
    )

    fun requestCameraCapture() {
        parseError = null
        if (!hasCameraHardware(ctx)) {
            parseError = ctx.getString(R.string.upload_camera_unavailable)
            return
        }
        cameraPermissionRequester.request(
            onGranted = { showCameraCaptureDialog = true },
            onDenied = { parseError = ctx.getString(R.string.upload_camera_permission_denied) },
        )
    }

    fun requestMicRecord() {
        parseError = null
        micPermissionRequester.request(
            onGranted = { showMicRecordDialog = true },
            onDenied = { parseError = ctx.getString(R.string.upload_mic_permission_denied) },
        )
    }

    fun ingestCapturedImageBytes(
        pngBytes: ByteArray,
        displayName: String,
        localTextureId: UUID? = null,
        localTextureDisplayName: String? = null,
    ) {
        clearImageQueue()
        parseError = null
        uploadError = null
        statusNotice = null
        sharedBannerKind = null
        sharedSourceLabel = null
        promotingLocalTextureId = localTextureId
        promotingLocalTextureName = localTextureDisplayName
        invalidateQuote()
        scope.launch {
            transcodingBusy = true
            val encodedResult = withContext(Dispatchers.Default) {
                runCatching {
                    decodeAndEncodeImageForUpload(
                        pngBytes,
                        displayName,
                        decodeImageError = { name ->
                            ctx.getString(R.string.commerce_upload_error_decode_image_file, name)
                        },
                    )
                }
            }
            transcodingBusy = false
            encodedResult.onSuccess { (info, preview) ->
                kind = UploadAssetKind.IMAGE
                fileName = displayName
                assetName = (localTextureDisplayName ?: displayName.substringBeforeLast('.'))
                    .ifBlank { displayName }
                    .take(63)
                rawBytes = null
                meshStage = MeshConversionStage.NO_FILE
                inspection = info
                imagePreviewBitmap = preview
                val j2cSize = info.encodedJ2cBytes?.size ?: 0
                statusNotice = ctx.getString(
                    R.string.commerce_upload_notice_encoded_j2c,
                    info.encodedWidthPx,
                    info.encodedHeightPx,
                    AssetUploadLogic.formatByteSize(j2cSize),
                )
            }.onFailure { err ->
                parseError = err.message ?: ctx.getString(R.string.world_build_studio_local_texture_load_failed)
                rawBytes = null
                inspection = null
                imagePreviewBitmap = null
            }
        }
    }

    fun ingestRecordedSoundWav(
        wavBytes: ByteArray,
        displayName: String,
    ) {
        clearImageQueue()
        parseError = null
        uploadError = null
        statusNotice = null
        sharedBannerKind = null
        sharedSourceLabel = null
        promotingLocalTextureId = null
        promotingLocalTextureName = null
        invalidateQuote()
        kind = UploadAssetKind.SOUND
        fileName = displayName
        assetName = displayName.substringBeforeLast('.').ifBlank { displayName }.take(63)
        rawBytes = wavBytes
        imagePreviewBitmap = null
        meshStage = MeshConversionStage.NO_FILE
        scope.launch {
            transcodingBusy = true
            val outcome = transcodeAndInspectSound(ctx, audioTranscoder, wavBytes, displayName)
            transcodingBusy = false
            inspection = outcome.inspection
            statusNotice = outcome.statusNotice
            parseError = outcome.parseError
        }
    }

    fun selectQueuedImage(
        index: Int,
        queue: List<QueuedUploadImage> = imageQueue,
    ) {
        val item = queue.getOrNull(index) ?: return
        activeQueueIndex = index
        val stagedFile = java.io.File(item.filePath)
        if (!stagedFile.exists()) {
            parseError = ctx.getString(R.string.inbound_share_error_unreadable)
            rawBytes = null
            inspection = null
            imagePreviewBitmap = null
            invalidateQuote()
            return
        }
        ingestPickedUri(
            uri = Uri.fromFile(stagedFile),
            preferredKind = UploadAssetKind.IMAGE,
            overrideDisplayName = item.displayName,
            deleteFileAfterRead = null,
        )
    }

    fun advanceQueueAfterItemHandled(
        handledIndex: Int,
        newStatus: QueuedUploadStatus,
    ) {
        val currentQueue = imageQueue
        val handledItem = currentQueue.getOrNull(handledIndex) ?: return
        val _ = runCatching { java.io.File(handledItem.filePath).delete() }
        val updatedQueue = currentQueue.mapIndexed { idx, entry ->
            if (idx == handledIndex) entry.copy(status = newStatus) else entry
        }
        imageQueue = updatedQueue
        val nextPendingIndex =
            ((handledIndex + 1) until updatedQueue.size).firstOrNull { updatedQueue[it].status == QueuedUploadStatus.PENDING }
                ?: (0 until handledIndex).firstOrNull { updatedQueue[it].status == QueuedUploadStatus.PENDING }
        if (nextPendingIndex != null) {
            selectQueuedImage(nextPendingIndex, updatedQueue)
        } else {
            val dirToClean = batchDirPath
            batchDirPath = null
            if (!dirToClean.isNullOrBlank()) {
                val _ = InboundShareStager.deleteBatchDirectory(dirToClean)
            }
            rawBytes = null
            inspection = null
            imagePreviewBitmap = null
            invalidateQuote()
            statusNotice = ctx.getString(
                R.string.inbound_share_queue_complete,
                updatedQueue.count { it.status == QueuedUploadStatus.UPLOADED },
                updatedQueue.size,
            )
        }
    }

    LaunchedEffect(batchDirPath) {
        val currentQueue = imageQueue
        if (batchDirPath == null || currentQueue.isEmpty()) {
            queueThumbnails = emptyMap()
            return@LaunchedEffect
        }
        val decoded = withContext(Dispatchers.IO) {
            val thumbs = LinkedHashMap<Int, Bitmap>(currentQueue.size)
            for (item in currentQueue) {
                val thumb = decodeSmallThumbnail(item.filePath, maxDimPx = 96)
                if (thumb != null) {
                    thumbs[item.id] = thumb
                }
            }
            thumbs
        }
        queueThumbnails = decoded
    }

    LaunchedEffect(pendingInboundUpload) {
        if (pendingInboundUpload == null) return@LaunchedEffect
        val pending = host.consumePendingInboundUpload() ?: return@LaunchedEffect
        when (pending) {
            is PendingInboundUpload.StagedImage -> {
                clearImageQueue()
                sharedBannerKind = UploadAssetKind.IMAGE
                sharedSourceLabel = pending.sourceAppLabel
                val stagedFile = java.io.File(pending.filePath)
                ingestPickedUri(
                    uri = Uri.fromFile(stagedFile),
                    preferredKind = UploadAssetKind.IMAGE,
                    overrideDisplayName = pending.displayName,
                    deleteFileAfterRead = stagedFile,
                )
            }

            is PendingInboundUpload.StagedImageBatch -> {
                clearImageQueue()
                val queuedItems = pending.items.mapIndexed { idx, item ->
                    QueuedUploadImage(
                        id = idx,
                        filePath = item.filePath,
                        displayName = item.displayName,
                        status = QueuedUploadStatus.PENDING,
                    )
                }
                batchDirPath = pending.batchDirPath
                imageQueue = queuedItems
                activeQueueIndex = 0
                sharedBannerKind = UploadAssetKind.IMAGE
                sharedSourceLabel = pending.sourceAppLabel
                if (queuedItems.isNotEmpty()) {
                    selectQueuedImage(0, queuedItems)
                }
            }

            PendingInboundUpload.OpenTextureMode -> {
                clearImageQueue()
                kind = UploadAssetKind.IMAGE
                sharedBannerKind = null
                sharedSourceLabel = null
                promotingLocalTextureId = null
                promotingLocalTextureName = null
            }

            is PendingInboundUpload.LocalTexturePromotion -> {
                val entry = host.session.localTextures.get(pending.localTextureId)
                if (entry != null) {
                    val pngBytes = if (entry.pngBytes.isNotEmpty()) {
                        entry.pngBytes
                    } else {
                        withContext(Dispatchers.Default) {
                            LocalTextureBitmapHelper.encodeTextureDataToPngBytes(entry.textureData)
                        }
                    }
                    if (pngBytes.isNotEmpty()) {
                        ingestCapturedImageBytes(
                            pngBytes = pngBytes,
                            displayName = "${entry.displayName}.png",
                            localTextureId = entry.id,
                            localTextureDisplayName = entry.displayName,
                        )
                    } else {
                        clearImageQueue()
                        kind = UploadAssetKind.IMAGE
                        promotingLocalTextureId = null
                        promotingLocalTextureName = null
                        parseError = ctx.getString(R.string.world_build_studio_local_texture_load_failed)
                    }
                } else {
                    clearImageQueue()
                    kind = UploadAssetKind.IMAGE
                    promotingLocalTextureId = null
                    promotingLocalTextureName = null
                    parseError = ctx.getString(R.string.world_build_studio_local_texture_load_failed)
                }
            }

            is PendingInboundUpload.SharedText -> {
                clearImageQueue()
                kind = UploadAssetKind.TEXT
                sharedBannerKind = UploadAssetKind.TEXT
                sharedSourceLabel = null
                val bytes = pending.text.toByteArray(Charsets.UTF_8)
                val cleanTitle = (pending.subject ?: ctx.getString(R.string.commerce_upload_default_shared_note)).take(63)
                fileName = "$cleanTitle.txt"
                assetName = cleanTitle
                rawBytes = bytes
                imagePreviewBitmap = null
                parseError = null
                uploadError = null
                statusNotice = null
                meshStage = MeshConversionStage.NO_FILE
                invalidateQuote()
                inspection = withContext(Dispatchers.Default) {
                    AssetUploadLogic.inspectText(bytes, "$cleanTitle.txt")
                }
            }
        }
    }

    // Zero-permission SAF export for saving converted glTF 2.0 (.glb) locally
    val glbSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("model/gltf-binary")) { uri ->
        val glb = (inspection as? AssetInspection.Mesh)?.glbBytes
        if (uri == null || glb == null) return@rememberLauncherForActivityResult
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                SafDocumentWriter.writeBytes(
                    context = ctx,
                    uri = uri,
                    bytes = glb,
                    openErrorMessage = ctx.getString(R.string.commerce_upload_error_open_output_stream),
                )
            }
            saved.onSuccess {
                statusNotice = ctx.getString(R.string.commerce_upload_notice_saved_glb, AssetUploadLogic.formatByteSize(glb.size))
            }.onFailure { err ->
                uploadError = ctx.getString(R.string.commerce_upload_error_save_glb, err.message?.takeIf { it.isNotBlank() } ?: ctx.getString(R.string.commerce_upload_error_write_failed))
            }
        }
    }

    val targetFolderId: UUID? = if (useCurrentFolder) initialFolderId else null
    val isDetectedScript = (inspection as? AssetInspection.Text)?.isScript == true
    val targetFolderName = remember(targetFolderId, inventory, kind, isDetectedScript, ctx) {
        if (targetFolderId != null) {
            inventory.folders[targetFolderId]?.name ?: ctx.getString(R.string.upload_folder_current)
        } else if (kind == UploadAssetKind.TEXT && isDetectedScript) {
            inventory.personalSystemFolder(10)?.name ?: ctx.getString(R.string.commerce_upload_folder_scripts)
        } else {
            inventory.personalSystemFolder(kind.defaultFolderType)?.name
                ?: kind.defaultFolderLabelLocalized(ctx)
        }
    }

    val payloadReadyForQuote = !transcodingBusy && AssetUploadLogic.isPayloadReadyForQuote(
        kind = kind,
        meshStage = meshStage,
        inspection = inspection,
        rawBytes = rawBytes,
        parseError = parseError,
    )

    val canConfirmUpload = !transcodingBusy && AssetUploadLogic.isReadyForGridUpload(
        kind = kind,
        meshStage = meshStage,
        inspection = inspection,
        rawBytes = rawBytes,
        parseError = parseError,
        quoteState = quoteState,
        balanceLinden = balanceLinden,
    )

    val requestFeeQuote: () -> Unit = {
        val currentInspection = inspection
        if (payloadReadyForQuote && hasUploadCap && !uploading && quoteState !is UploadQuoteState.Quoting) {
            uploadError = null
            quoteState = UploadQuoteState.Quoting
            scope.launch {
                if (balanceLinden == null) {
                    host.session.refreshBalance()
                }
                val cleanName = assetName
                    .ifBlank { ctx.getString(R.string.commerce_upload_default_asset_name) }
                    .take(63)
                val cleanDesc = assetDesc.take(127)
                val permMask = AssetUploadLogic.nextOwnerPermissionsMask(permModify, permCopy, permTransfer)
                try {
                    val quote = when (kind) {
                        UploadAssetKind.MESH -> {
                            val mesh = currentInspection as? AssetInspection.Mesh
                                ?: error("Mesh packaging incomplete")
                            val resources = MeshUploadEncoder.buildAssetResources(
                                model = mesh.parsedModel,
                                llMeshBytes = mesh.llMeshBytes,
                                boundsSize = mesh.lodPackage.boundsSize,
                            )
                            host.session.requestMeshUploadQuote(
                                name = cleanName,
                                assetResources = resources,
                                description = cleanDesc,
                                targetFolderId = targetFolderId,
                                nextOwnerMask = permMask,
                            )
                        }

                        UploadAssetKind.IMAGE -> host.session.requestTextureUploadQuote(
                            name = cleanName,
                            description = cleanDesc,
                            targetFolderId = targetFolderId,
                            nextOwnerMask = permMask,
                        )

                        UploadAssetKind.ANIMATION -> host.session.requestAnimationUploadQuote(
                            name = cleanName,
                            description = cleanDesc,
                            targetFolderId = targetFolderId,
                            nextOwnerMask = permMask,
                        )

                        UploadAssetKind.SOUND -> host.session.requestSoundUploadQuote(
                            name = cleanName,
                            description = cleanDesc,
                            targetFolderId = targetFolderId,
                            nextOwnerMask = permMask,
                        )

                        UploadAssetKind.MATERIAL -> host.session.requestMaterialUploadQuote(
                            name = cleanName,
                            description = cleanDesc,
                            targetFolderId = targetFolderId,
                            nextOwnerMask = permMask,
                        )

                        UploadAssetKind.TEXT -> {
                            val textInfo = currentInspection as? AssetInspection.Text
                            if (textInfo?.isScript == true) {
                                host.session.requestScriptUploadQuote(
                                    name = cleanName,
                                    description = cleanDesc,
                                    targetFolderId = targetFolderId,
                                    nextOwnerMask = permMask,
                                )
                            } else {
                                host.session.requestNotecardUploadQuote(
                                    name = cleanName,
                                    description = cleanDesc,
                                    targetFolderId = targetFolderId,
                                    nextOwnerMask = permMask,
                                )
                            }
                        }
                    }
                    quoteState = UploadQuoteState.Quoted(quote)
                    statusNotice = ctx.getString(R.string.commerce_upload_notice_quoted, AssetUploadLogic.formatLindenOrPlaceholder(quote.uploadPrice), cleanName)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (err: Exception) {
                    quoteState = UploadQuoteState.Failed(
                        message = err.message ?: ctx.getString(R.string.commerce_upload_error_quote_failed),
                        reason = UploadQuoteFailureReason.QuoteFetchFailed(err.message),
                    )
                }
            }
        }
    }

    fun executeConfirmedUpload(
        quote: AssetUploadQuote,
        payloadBytes: ByteArray,
        currentInspection: AssetInspection?,
    ) {
        if (uploading) return
        uploadError = null
        uploading = true
        quoteState = UploadQuoteState.Uploading(quote)
        host.reportAssetUploadQuoteState(UploadQuoteState.Uploading(quote))
        scope.launch {
            try {
                val result = host.session.confirmAssetUpload(quote = quote, payload = payloadBytes)
                val wasCollada = (currentInspection as? AssetInspection.Mesh)?.isColladaSource == true
                receipts = listOf(
                    UploadedAssetReceipt(
                        kind = kind,
                        name = quote.name,
                        assetId = result.assetId,
                        convertedFromCollada = wasCollada,
                    ),
                ) + receipts.take(9)
                quoteState = UploadQuoteState.Idle
                val resolvedFolderLabel = inventory.folders[result.folderId]?.name ?: targetFolderName
                val activeLocalId = promotingLocalTextureId
                if (activeLocalId != null) {
                    val updatedPrims = host.completeLocalTexturePromotion(activeLocalId, result.assetId)
                    promotingLocalTextureId = null
                    promotingLocalTextureName = null
                    statusNotice = ctx.resources.getQuantityString(
                        R.plurals.upload_local_texture_promoted_status,
                        updatedPrims,
                        quote.name,
                        updatedPrims,
                    )
                } else {
                    statusNotice = ctx.getString(R.string.commerce_upload_notice_uploaded, quote.name, resolvedFolderLabel)
                }
                if (imageQueue.isNotEmpty() && activeQueueIndex in imageQueue.indices &&
                    imageQueue[activeQueueIndex].status == QueuedUploadStatus.PENDING
                ) {
                    advanceQueueAfterItemHandled(
                        handledIndex = activeQueueIndex,
                        newStatus = QueuedUploadStatus.UPLOADED,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val nextState = AssetUploadLogic.transitionAfterUploadFailure(e)
                quoteState = nextState
                uploadError = when (nextState) {
                    is UploadQuoteState.Expired -> nextState.reason.formatLocalized(ctx)
                    is UploadQuoteState.Failed -> nextState.reason.formatLocalized(ctx)
                    else -> UploadQuoteFailureReason.UploadFailed(e.message).formatLocalized(ctx)
                }
            } finally {
                uploading = false
                host.reportAssetUploadQuoteState(UploadQuoteState.Idle)
            }
        }
    }

    val confirmAndUpload: () -> Unit = {
        val currentQuote = (quoteState as? UploadQuoteState.Quoted)?.quote
        val currentInspection = inspection
        val bytes = rawBytes
        if (canConfirmUpload && currentQuote != null && !uploading) {
            val payloadBytes: ByteArray? = when (kind) {
                UploadAssetKind.MESH -> (currentInspection as? AssetInspection.Mesh)?.llMeshBytes

                UploadAssetKind.IMAGE -> (currentInspection as? AssetInspection.Image)?.encodedJ2cBytes

                UploadAssetKind.ANIMATION -> (currentInspection as? AssetInspection.Animation)?.encodedAnimBytes

                UploadAssetKind.SOUND -> (currentInspection as? AssetInspection.Sound)?.encodedVorbisBytes

                UploadAssetKind.MATERIAL -> bytes

                UploadAssetKind.TEXT -> {
                    val textInfo = currentInspection as? AssetInspection.Text
                    if (bytes == null) {
                        null
                    } else if (textInfo?.isScript == true) {
                        bytes
                    } else {
                        NotecardParser.ensureLindenNotecard(bytes)
                    }
                }
            }
            if (payloadBytes == null || payloadBytes.isEmpty()) {
                uploadError = ctx.getString(R.string.commerce_upload_error_empty_payload)
            } else {
                quoteState = UploadQuoteState.Confirming(currentQuote)
                host.openPaymentModal(
                    PaymentTarget.AssetUploadFee(
                        assetName = currentQuote.name,
                        assetTypeLabel = kind.shortLabelLocalized(ctx),
                        quotedFeeLinden = currentQuote.uploadPrice,
                        targetFolderName = targetFolderName,
                        onConfirmUpload = {
                            executeConfirmedUpload(
                                quote = currentQuote,
                                payloadBytes = payloadBytes,
                                currentInspection = currentInspection,
                            )
                        },
                        onCancelUpload = {
                            quoteState = AssetUploadLogic.transitionAfterCancel(quoteState)
                            statusNotice = ctx.getString(R.string.commerce_upload_notice_cancelled)
                        },
                    ),
                )
            }
        }
    }

    val sourceAndConversionPane: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ThemedSectionTitle(stringResource(R.string.world_upload_step_select_category))
            ThemedFlowActionRow(
                modifier = Modifier.selectableGroup(),
                horizontalSpacing = 6.dp,
            ) {
                for (assetKind in UploadAssetKind.entries) {
                    ThemedHudChip(
                        label = assetKind.shortLabelLocalized(),
                        icon = iconForKind(assetKind),
                        selected = kind == assetKind,
                        role = Role.Tab,
                        onClick = {
                            if (kind != assetKind) {
                                clearImageQueue()
                                kind = assetKind
                                fileName = ""
                                rawBytes = null
                                inspection = null
                                imagePreviewBitmap = null
                                parseError = null
                                uploadError = null
                                statusNotice = null
                                sharedBannerKind = null
                                sharedSourceLabel = null
                                promotingLocalTextureId = null
                                promotingLocalTextureName = null
                                meshStage = MeshConversionStage.NO_FILE
                                invalidateQuote()
                            }
                        },
                        modifier = Modifier.testTag("upload_kind_${assetKind.name.lowercase()}"),
                    )
                }
            }

            Text(
                text = "${kind.titleLocalized()} · ${kind.extensionsLabel}",
                style = MaterialTheme.typography.labelMedium,
                color = cs.primary,
            )
            Text(
                text = kind.hintLocalized(),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
            )

            ThemedSectionTitle(stringResource(R.string.world_upload_step_choose_file))
            AssetUploadFilePickerControls(
                kind = kind,
                fileName = fileName,
                onPickPhoto = {
                    val _ = photoPicker.safeLaunch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) {
                        parseError = ctx.getString(R.string.picker_photo_unavailable)
                    }
                },
                onCaptureCamera = { requestCameraCapture() },
                onRecordMic = { requestMicRecord() },
                onPickDocument = {
                    val filter = if (kind == UploadAssetKind.IMAGE) arrayOf("image/*", "*/*") else mimeFilterForKind(kind)
                    val _ = documentPicker.safeLaunch(filter) {
                        parseError = ctx.getString(R.string.picker_file_unavailable)
                    }
                },
            )

            if (transcodingBusy) {
                LinkpointLoadingState(
                    modifier = Modifier.fillMaxWidth(),
                    layout = LinkpointLoadingLayout.Block,
                    label = stringResource(R.string.upload_encoding_on_device, kind.shortLabelLocalized()),
                )
            }

            parseError?.let { err ->
                Text(
                    text = err,
                    color = cs.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.linkpointPoliteStatus().testTag("upload_parse_error"),
                )
            }

            if (kind == UploadAssetKind.MESH) {
                ColladaToGltfPipelineCard(
                    fileName = fileName,
                    rawByteSize = rawBytes?.size ?: 0,
                    stage = meshStage,
                    options = colladaOptions,
                    meshInspection = inspection as? AssetInspection.Mesh,
                    onOptionsChanged = { nextOpts ->
                        colladaOptions = nextOpts
                        invalidateQuote()
                        if (rawBytes != null && AssetUploadLogic.isColladaSource(fileName, rawBytes!!)) {
                            meshStage = MeshConversionStage.COLLADA_LOADED_PENDING_CONVERSION
                            statusNotice = ctx.getString(R.string.commerce_upload_notice_conversion_options_updated)
                        }
                    },
                    onRunConversion = {
                        val bytes = rawBytes
                        if (bytes != null) {
                            runColladaConversion(bytes, fileName.ifBlank { "mesh.dae" }, colladaOptions)
                        }
                    },
                    onExportGlb = {
                        val suggested = (assetName.ifBlank { "converted_mesh" }) + ".glb"
                        val _ = glbSaver.safeLaunch(suggested) { uploadError = ctx.getString(R.string.picker_file_unavailable) }
                    },
                )
            } else {
                inspection?.let { info ->
                    NonMeshAssetInspectionCard(
                        inspection = info,
                        imagePreviewBitmap = imagePreviewBitmap,
                        bvhOptions = bvhOptions,
                        onBvhOptionsChanged = { nextOpts ->
                            bvhOptions = nextOpts
                            val bytes = rawBytes
                            if (bytes != null && kind == UploadAssetKind.ANIMATION) {
                                runBvhEncode(bytes, fileName.ifBlank { "animation.bvh" }, nextOpts)
                            }
                        },
                    )
                }
            }
        }
    }

    val metadataAndUploadPane: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ThemedSectionTitle(stringResource(R.string.upload_section_details))

            UploadGridCapabilityPill(
                hasUploadCap = hasUploadCap,
                connected = connState == ConnectionState.CONNECTED,
                targetFolderName = targetFolderName,
            )

            UploadStudioFolderAndMetadataFields(
                host = host,
                initialFolderId = initialFolderId,
                useCurrentFolder = useCurrentFolder,
                onUseCurrentFolderChange = { useCurrentFolder = it },
                kind = kind,
                assetName = assetName,
                onAssetNameChange = { assetName = it },
                assetDesc = assetDesc,
                onAssetDescChange = { assetDesc = it },
                invalidateQuote = { invalidateQuote() },
            )

            UploadStudioNextOwnerPermissionsRow(
                permModify = permModify,
                permCopy = permCopy,
                permTransfer = permTransfer,
                onToggleModify = {
                    permModify = !permModify
                    invalidateQuote()
                },
                onToggleCopy = {
                    permCopy = !permCopy
                    if (!permCopy && !permTransfer) permTransfer = true
                    invalidateQuote()
                },
                onToggleTransfer = {
                    permTransfer = !permTransfer
                    if (!permCopy && !permTransfer) permCopy = true
                    invalidateQuote()
                },
            )

            UploadStudioStatusAndReceiptsSection(
                kind = kind,
                quoteState = quoteState,
                uploading = uploading,
                statusNotice = statusNotice,
                uploadError = uploadError,
                receipts = receipts,
                onCopyUuid = { uuid ->
                    val cm = ctx.getSystemService(ClipboardManager::class.java)
                    cm?.setPrimaryClip(ClipData.newPlainText("Asset UUID", uuid.toString()))
                    statusNotice = ctx.getString(R.string.commerce_upload_notice_copied_uuid, uuid.toString())
                },
            )
        }
    }

    PredictiveBackSheetContainer(
        enabled = onClose != null,
        onDismiss = { onClose?.invoke() },
        modifier = Modifier.fillMaxSize(),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(12.dp),
            contentAlignment = Alignment.TopCenter,
        ) {
            val isWide = maxWidth >= 820.dp
            ThemedToolPanel(
                title = stringResource(R.string.upload_panel_title),
                subtitle = stringResource(R.string.upload_panel_subtitle),
                onClose = onClose,
                headerActions = {
                    UploadStudioHeaderBalancePill(
                        connected = connState == ConnectionState.CONNECTED,
                        balanceLinden = balanceLinden,
                        onRefresh = { host.session.refreshBalance() },
                    )
                },
                modifier = Modifier
                    .widthIn(max = effectiveResponsiveMaxWidth(if (isWide) 1160.dp else 720.dp, LocalLinkpointLook.current.measure))
                    .fillMaxSize()
                    .testTag("asset_upload_screen"),
            ) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    promotingLocalTextureName?.let { localName ->
                        LocalTexturePromotionBanner(localName = localName)
                    }
                    sharedBannerKind?.let { bannerKind ->
                        UploadStudioSharedSourceBanner(
                            bannerKind = bannerKind,
                            sharedSourceLabel = sharedSourceLabel,
                        )
                    }
                    if (imageQueue.isNotEmpty()) {
                        SharedImageBatchQueueStrip(
                            queue = imageQueue,
                            activeIndex = activeQueueIndex,
                            thumbnails = queueThumbnails,
                            busy = uploading || transcodingBusy,
                            onSelectIndex = { idx ->
                                if (imageQueue.getOrNull(idx)?.status == QueuedUploadStatus.PENDING) {
                                    selectQueuedImage(idx)
                                }
                            },
                            onSkipCurrent = {
                                if (activeQueueIndex in imageQueue.indices &&
                                    imageQueue[activeQueueIndex].status == QueuedUploadStatus.PENDING
                                ) {
                                    advanceQueueAfterItemHandled(
                                        handledIndex = activeQueueIndex,
                                        newStatus = QueuedUploadStatus.SKIPPED,
                                    )
                                }
                            },
                        )
                    }
                    UploadStudioResponsivePanes(
                        isWide = isWide,
                        sourcePane = sourceAndConversionPane,
                        metadataPane = metadataAndUploadPane,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )

                    // Pinned sticky bottom Server Fee Quote tray
                    ServerFeeQuoteTray(
                        quoteState = quoteState,
                        balanceLinden = balanceLinden,
                        payloadReadyForQuote = payloadReadyForQuote,
                        canConfirmUpload = canConfirmUpload,
                        hasUploadCap = hasUploadCap,
                        uploading = uploading,
                        onRequestQuote = requestFeeQuote,
                        onConfirmUpload = confirmAndUpload,
                        onRefreshBalance = { host.session.refreshBalance() },
                    )
                }
            }
        }
    }

    AssetUploadCaptureDialogs(
        host = host,
        showCameraCaptureDialog = showCameraCaptureDialog,
        showMicRecordDialog = showMicRecordDialog,
        audioFocusCoordinator = host.audioFocusCoordinator,
        onCameraCaptured = { pngBytes, capturedName ->
            showCameraCaptureDialog = false
            ingestCapturedImageBytes(pngBytes = pngBytes, displayName = capturedName)
        },
        onDismissCamera = { showCameraCaptureDialog = false },
        onMicRecorded = { wavBytes, recordedName ->
            showMicRecordDialog = false
            ingestRecordedSoundWav(wavBytes = wavBytes, displayName = recordedName)
        },
        onDismissMic = { showMicRecordDialog = false },
    )
}

@Composable
private fun UploadStudioFolderAndMetadataFields(
    host: ViewerHost,
    initialFolderId: UUID?,
    useCurrentFolder: Boolean,
    onUseCurrentFolderChange: (Boolean) -> Unit,
    kind: UploadAssetKind,
    assetName: String,
    onAssetNameChange: (String) -> Unit,
    assetDesc: String,
    onAssetDescChange: (String) -> Unit,
    invalidateQuote: () -> Unit,
) {
    if (initialFolderId != null) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ThemedHudChip(
                label = stringResource(R.string.upload_folder_current),
                selected = useCurrentFolder,
                role = Role.RadioButton,
                onClick = {
                    onUseCurrentFolderChange(true)
                    invalidateQuote()
                },
                modifier = Modifier.testTag("upload_folder_current"),
            )
            ThemedHudChip(
                label = stringResource(R.string.upload_folder_default, kind.defaultFolderLabelLocalized()),
                selected = !useCurrentFolder,
                role = Role.RadioButton,
                onClick = {
                    onUseCurrentFolderChange(false)
                    invalidateQuote()
                },
                modifier = Modifier.testTag("upload_folder_default"),
            )
        }
    }

    ThemedTextField(
        value = assetName,
        onValueChange = {
            onAssetNameChange(it.take(63))
            invalidateQuote()
        },
        label = { Text(stringResource(R.string.commerce_mesh_upload_inventory_item_name)) },
        singleLine = true,
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { host.worldInput.textInputFocused = it.isFocused }
            .testTag("upload_name_input"),
    )
    ThemedTextField(
        value = assetDesc,
        onValueChange = {
            onAssetDescChange(it.take(127))
            invalidateQuote()
        },
        label = { Text(stringResource(R.string.commerce_mesh_upload_description)) },
        singleLine = true,
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { host.worldInput.textInputFocused = it.isFocused }
            .testTag("upload_desc_input"),
    )
}

@Composable
private fun UploadGridCapabilityPill(
    hasUploadCap: Boolean,
    connected: Boolean,
    targetFolderName: String,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    Surface(
        shape = MaterialTheme.shapes.small,
        color = if (hasUploadCap) lp.ok.copy(alpha = 0.14f) else cs.surfaceContainerHighest,
        border = BorderStroke(1.dp, if (hasUploadCap) lp.ok.copy(alpha = 0.5f) else cs.outlineVariant),
        modifier = Modifier.fillMaxWidth().testTag("upload_grid_capability_pill"),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = if (hasUploadCap) Icons.Filled.CheckCircle else Icons.Filled.CloudOff,
                contentDescription = null,
                tint = if (hasUploadCap) lp.ok else cs.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = if (hasUploadCap) {
                    stringResource(R.string.upload_grid_ready, targetFolderName)
                } else if (connected) {
                    stringResource(R.string.upload_grid_no_cap)
                } else {
                    stringResource(R.string.upload_grid_offline)
                },
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurface,
            )
        }
    }
}

@Composable
private fun AssetUploadFilePickerControls(
    kind: UploadAssetKind,
    fileName: String,
    onPickPhoto: () -> Unit,
    onCaptureCamera: () -> Unit,
    onRecordMic: () -> Unit,
    onPickDocument: () -> Unit,
) {
    when (kind) {
        UploadAssetKind.IMAGE -> {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ThemedButton(
                        onClick = onPickPhoto,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("upload_pick_photo_btn"),
                    ) {
                        Icon(Icons.Filled.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.commerce_mesh_upload_photo_picker))
                    }
                    ThemedButton(
                        onClick = onCaptureCamera,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("upload_capture_camera_btn"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Icon(Icons.Filled.CameraAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.upload_capture_camera))
                    }
                }
                ThemedButton(
                    onClick = onPickDocument,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("upload_pick_file_btn"),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.commerce_mesh_upload_files_tga_j2k))
                }
            }
        }

        UploadAssetKind.SOUND -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedButton(
                    onClick = onRecordMic,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("upload_record_mic_btn"),
                ) {
                    Icon(Icons.Filled.Mic, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.upload_record_mic))
                }
                ThemedButton(
                    onClick = onPickDocument,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("upload_pick_file_btn"),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (fileName.isBlank()) {
                            stringResource(R.string.upload_choose_file, kind.shortLabelLocalized())
                        } else {
                            stringResource(R.string.upload_selected_file, fileName)
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        else -> {
            ThemedButton(
                onClick = onPickDocument,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("upload_pick_file_btn"),
                variant = ThemedButtonVariant.OUTLINED,
            ) {
                Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (fileName.isBlank()) {
                        stringResource(R.string.upload_choose_file, kind.shortLabelLocalized())
                    } else {
                        stringResource(R.string.upload_selected_file, fileName)
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun UploadStudioNextOwnerPermissionsRow(
    permModify: Boolean,
    permCopy: Boolean,
    permTransfer: Boolean,
    onToggleModify: () -> Unit,
    onToggleCopy: () -> Unit,
    onToggleTransfer: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Text(
        text = stringResource(R.string.commerce_mesh_upload_next_owner_permissions),
        style = MaterialTheme.typography.labelMedium,
        color = cs.onSurfaceVariant,
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ThemedHudChip(
            label = stringResource(R.string.upload_perm_modify),
            checked = permModify,
            onClick = onToggleModify,
            modifier = Modifier.testTag("upload_perm_modify"),
        )
        ThemedHudChip(
            label = stringResource(R.string.upload_perm_copy),
            checked = permCopy,
            onClick = onToggleCopy,
            modifier = Modifier.testTag("upload_perm_copy"),
        )
        ThemedHudChip(
            label = stringResource(R.string.upload_perm_transfer),
            checked = permTransfer,
            onClick = onToggleTransfer,
            modifier = Modifier.testTag("upload_perm_transfer"),
        )
    }
}

@Composable
private fun UploadStudioHeaderBalancePill(
    connected: Boolean,
    balanceLinden: Int?,
    onRefresh: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    ThemedChip(
        onClick = onRefresh,
        enabled = connected,
        shape = MaterialTheme.shapes.small,
        leadingIcon = {
            Icon(
                imageVector = Icons.Filled.AccountBalanceWallet,
                contentDescription = stringResource(R.string.commerce_refresh_linden_balance_cd),
                tint = cs.primary,
                modifier = Modifier.size(15.dp),
            )
        },
        label = {
            Text(
                text = stringResource(
                    R.string.commerce_upload_balance_pill,
                    AssetUploadLogic.formatLindenOrPlaceholder(balanceLinden),
                ),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontFeatureSettings = "tnum",
                    fontWeight = FontWeight.SemiBold,
                ),
                color = cs.onSurface,
            )
        },
        modifier = Modifier.testTag("upload_header_balance_pill"),
    )
}

@Composable
private fun LocalTexturePromotionBanner(localName: String) {
    val cs = MaterialTheme.colorScheme
    ThemedSurface(
        shape = MaterialTheme.shapes.small,
        containerColor = cs.subtleContainerTint(ContainerTone.TERTIARY),
        border = BorderStroke(1.dp, cs.tertiary.copy(alpha = 0.4f)),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("upload_local_texture_promoted_banner"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Image,
                contentDescription = null,
                tint = cs.tertiary,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = stringResource(R.string.upload_local_texture_promoted_banner, localName),
                style = MaterialTheme.typography.labelMedium,
                color = cs.onSurface,
            )
        }
    }
}

@Composable
private fun UploadStudioSharedSourceBanner(
    bannerKind: UploadAssetKind,
    sharedSourceLabel: String?,
) {
    val cs = MaterialTheme.colorScheme
    val bannerLabel = when (bannerKind) {
        UploadAssetKind.TEXT -> stringResource(R.string.inbound_share_text_banner)

        else -> sharedSourceLabel?.takeIf { it.isNotBlank() }?.let { appLabel ->
            stringResource(R.string.inbound_share_banner_from_app, appLabel)
        } ?: stringResource(R.string.inbound_share_banner_generic)
    }
    Surface(
        shape = MaterialTheme.shapes.small,
        color = cs.primaryContainer.copy(alpha = 0.18f),
        border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.3f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("upload_shared_source_banner"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = if (bannerKind == UploadAssetKind.TEXT) {
                    Icons.Filled.Description
                } else {
                    Icons.Filled.Image
                },
                contentDescription = null,
                tint = cs.primary,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = bannerLabel,
                style = MaterialTheme.typography.labelMedium,
                color = cs.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun AssetUploadCaptureDialogs(
    showCameraCaptureDialog: Boolean,
    showMicRecordDialog: Boolean,
    host: ViewerHost? = null,
    audioFocusCoordinator: app.linkpoint.viewer.audio.AppAudioFocusCoordinator? = host?.audioFocusCoordinator,
    onCameraCaptured: (ByteArray, String) -> Unit,
    onDismissCamera: () -> Unit,
    onMicRecorded: (ByteArray, String) -> Unit,
    onDismissMic: () -> Unit,
    initialCameraBitmap: Bitmap? = null,
    pngEncoder: (Bitmap) -> ByteArray = LocalTextureBitmapHelper::encodeBitmapToPngBytes,
) {
    val scope = rememberCoroutineScope()
    var isEncodingCameraPng by remember { mutableStateOf(false) }

    if (showCameraCaptureDialog) {
        CameraTextureCaptureDialog(
            isConfirmBusy = isEncodingCameraPng,
            initialCapturedBitmap = initialCameraBitmap,
            onCaptured = { capturedBitmap, capturedName ->
                if (isEncodingCameraPng) return@CameraTextureCaptureDialog
                isEncodingCameraPng = true
                scope.launch {
                    val pngResult = withContext(Dispatchers.Default) {
                        try {
                            Result.success(pngEncoder(capturedBitmap))
                        } catch (ce: kotlinx.coroutines.CancellationException) {
                            throw ce
                        } catch (err: Exception) {
                            Result.failure(err)
                        } finally {
                            if (!capturedBitmap.isRecycled) {
                                capturedBitmap.recycle()
                            }
                        }
                    }
                    isEncodingCameraPng = false
                    pngResult.onSuccess { pngBytes ->
                        onCameraCaptured(pngBytes, capturedName)
                    }.onFailure {
                        onDismissCamera()
                    }
                }
            },
            onDismiss = {
                if (!isEncodingCameraPng) {
                    onDismissCamera()
                }
            },
        )
    }
    if (showMicRecordDialog) {
        MicSoundRecorderDialog(
            host = host,
            onRecorded = onMicRecorded,
            onDismiss = onDismissMic,
            audioFocusCoordinator = audioFocusCoordinator ?: host?.audioFocusCoordinator,
        )
    }
}

private data class SoundTranscodeOutcome(
    val inspection: AssetInspection.Sound,
    val statusNotice: String?,
    val parseError: String?,
)

private suspend fun transcodeAndInspectSound(
    ctx: Context,
    audioTranscoder: AudioUploadTranscoder,
    bytes: ByteArray,
    fileName: String,
): SoundTranscodeOutcome {
    val transcodedRes = runCatching { audioTranscoder.transcodeToVorbis(bytes, fileName) }
    return transcodedRes.fold(
        onSuccess = { tr ->
            val info = withContext(Dispatchers.Default) {
                AssetUploadLogic.inspectSound(bytes, fileName, transcoded = tr)
            }
            val notice = if (tr.wasAlreadyOgg) {
                ctx.getString(
                    R.string.commerce_upload_notice_ogg_ready,
                    AssetUploadLogic.formatByteSize(tr.oggVorbisBytes.size),
                )
            } else {
                ctx.getString(
                    R.string.commerce_upload_notice_wav_transcoded,
                    LocaleFormatters.directionalArrow(),
                    AssetUploadLogic.formatByteSize(tr.oggVorbisBytes.size),
                )
            }
            SoundTranscodeOutcome(inspection = info, statusNotice = notice, parseError = null)
        },
        onFailure = { err ->
            val fallbackInfo = withContext(Dispatchers.Default) {
                AssetUploadLogic.inspectSound(bytes, fileName, transcoded = null)
            }
            SoundTranscodeOutcome(
                inspection = fallbackInfo.copy(
                    warning = err.message ?: fallbackInfo.warning,
                    warningIssue = err.message?.takeIf { it.isNotBlank() }?.let { UploadValidationIssue.Custom(it) }
                        ?: fallbackInfo.warningIssue,
                ),
                statusNotice = null,
                parseError = err.message ?: ctx.getString(R.string.commerce_upload_error_audio_transcode_failed),
            )
        },
    )
}

@Composable
private fun UploadStudioStatusAndReceiptsSection(
    kind: UploadAssetKind,
    quoteState: UploadQuoteState,
    uploading: Boolean,
    statusNotice: String?,
    uploadError: String?,
    receipts: List<UploadedAssetReceipt>,
    onCopyUuid: (UUID) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    statusNotice?.let { notice ->
        Text(
            text = notice,
            style = MaterialTheme.typography.bodySmall,
            color = cs.primary,
            modifier = Modifier.linkpointPoliteStatus().testTag("upload_status_notice"),
        )
    }

    if (quoteState is UploadQuoteState.Quoting) {
        LinkpointLoadingState(
            modifier = Modifier.fillMaxWidth().testTag("upload_quoting_state"),
            layout = LinkpointLoadingLayout.Block,
            label = stringResource(R.string.upload_quoting_label, kind.shortLabelLocalized()),
        )
    }

    if (uploading) {
        LinkpointLoadingState(
            modifier = Modifier.fillMaxWidth(),
            layout = LinkpointLoadingLayout.Block,
            label = stringResource(R.string.upload_progress_label, kind.shortLabelLocalized()),
        )
    }

    uploadError?.let { err ->
        val announceUploadError = AssetUploadLogic.shouldAnnounceUploadErrorLiveRegion(
            uploadError = err,
            quoteState = quoteState,
        )
        Text(
            text = err,
            color = cs.error,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier
                .then(if (announceUploadError) Modifier.linkpointPoliteStatus() else Modifier)
                .testTag("upload_error_text"),
        )
    }

    UploadReceiptsCard(
        receipts = receipts,
        onCopyUuid = onCopyUuid,
    )
}

@Composable
private fun UploadStudioResponsivePanes(
    isWide: Boolean,
    sourcePane: @Composable () -> Unit,
    metadataPane: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Box(modifier = modifier) {
        if (isWide) {
            Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1.15f)
                        .verticalScroll(rememberScrollState()),
                ) {
                    sourcePane()
                }
                Box(
                    modifier = Modifier
                        .weight(0.85f)
                        .verticalScroll(rememberScrollState()),
                ) {
                    metadataPane()
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                sourcePane()
                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.6f))
                metadataPane()
            }
        }
    }
}

private fun iconForKind(kind: UploadAssetKind): ImageVector = when (kind) {
    UploadAssetKind.MESH -> Icons.Filled.ViewInAr
    UploadAssetKind.IMAGE -> Icons.Filled.Image
    UploadAssetKind.ANIMATION -> Icons.Filled.Animation
    UploadAssetKind.SOUND -> Icons.Filled.AudioFile
    UploadAssetKind.MATERIAL -> Icons.Filled.AutoAwesome
    UploadAssetKind.TEXT -> Icons.Filled.Description
}

private fun mimeFilterForKind(kind: UploadAssetKind): Array<String> = when (kind) {
    UploadAssetKind.MESH -> arrayOf("model/*", "application/xml", "text/xml", "application/octet-stream", "*/*")
    UploadAssetKind.IMAGE -> arrayOf("image/*", "*/*")
    UploadAssetKind.ANIMATION -> arrayOf("application/octet-stream", "text/plain", "*/*")
    UploadAssetKind.SOUND -> arrayOf("audio/*", "*/*")
    UploadAssetKind.MATERIAL -> arrayOf("model/gltf+json", "application/json", "*/*")
    UploadAssetKind.TEXT -> arrayOf("text/plain", "text/*", "*/*")
}

internal enum class QueuedUploadStatus {
    PENDING,
    UPLOADED,
    SKIPPED,
}

internal data class QueuedUploadImage(
    val id: Int,
    val filePath: String,
    val displayName: String,
    val status: QueuedUploadStatus = QueuedUploadStatus.PENDING,
)

private fun decodeSmallThumbnail(filePath: String, maxDimPx: Int): Bitmap? = app.linkpoint.viewer.BoundedBitmapDecoder.decodeFile(
    file = java.io.File(filePath),
    maxEdgePx = maxDimPx,
    preserveMinimumResolution = true,
)

@Composable
internal fun SharedImageBatchQueueStrip(
    queue: List<QueuedUploadImage>,
    activeIndex: Int,
    thumbnails: Map<Int, Bitmap>,
    busy: Boolean,
    onSelectIndex: (Int) -> Unit,
    onSkipCurrent: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val processedCount = queue.count { it.status != QueuedUploadStatus.PENDING }
    val currentPending = queue.getOrNull(activeIndex)?.status == QueuedUploadStatus.PENDING

    Surface(
        shape = MaterialTheme.shapes.small,
        color = cs.surfaceContainerLow,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.65f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("upload_batch_queue_strip"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(
                        R.string.inbound_share_queue_progress,
                        (activeIndex + 1).coerceAtMost(queue.size),
                        queue.size,
                        processedCount,
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurface,
                    modifier = Modifier.weight(1f).testTag("upload_queue_progress_label"),
                )
                if (currentPending) {
                    ThemedButton(
                        onClick = onSkipCurrent,
                        enabled = !busy,
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("upload_queue_skip_btn"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.SkipNext,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.inbound_share_queue_skip))
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                queue.forEachIndexed { idx, item ->
                    val isSelected = idx == activeIndex && item.status == QueuedUploadStatus.PENDING
                    val borderColor = when {
                        isSelected -> cs.primary
                        item.status == QueuedUploadStatus.UPLOADED -> lp.ok
                        else -> cs.outlineVariant
                    }
                    val bgColor = when {
                        isSelected -> cs.primaryContainer.copy(alpha = 0.22f)
                        item.status == QueuedUploadStatus.SKIPPED -> cs.surfaceContainerHighest.copy(alpha = 0.5f)
                        else -> cs.surfaceContainer
                    }
                    val canSelectItem = !busy && item.status == QueuedUploadStatus.PENDING
                    Row(
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .themedEnabledState(canSelectItem)
                            .clip(MaterialTheme.shapes.small)
                            .background(bgColor)
                            .border(if (isSelected) 2.dp else 1.dp, borderColor, MaterialTheme.shapes.small)
                            .audioClickable(
                                enabled = canSelectItem,
                                role = Role.Button,
                            ) { onSelectIndex(idx) }
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                            .testTag("upload_queue_item_$idx"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val thumb = thumbnails[item.id]
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(MaterialTheme.shapes.extraSmall)
                                .background(cs.surfaceContainerHighest),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (thumb != null) {
                                Image(
                                    bitmap = thumb.asImageBitmap(),
                                    contentDescription = item.displayName,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Filled.Image,
                                    contentDescription = null,
                                    tint = cs.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            if (item.status == QueuedUploadStatus.UPLOADED) {
                                Icon(
                                    imageVector = Icons.Filled.CheckCircle,
                                    contentDescription = stringResource(R.string.inbound_share_queue_uploaded_cd),
                                    tint = lp.ok,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                        Text(
                            text = item.displayName,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (item.status == QueuedUploadStatus.SKIPPED) cs.onSurfaceVariant else cs.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 96.dp),
                        )
                    }
                }
            }
        }
    }
}
