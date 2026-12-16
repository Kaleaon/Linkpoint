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
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Image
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
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.PredictiveBackSheetContainer
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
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
): Pair<AssetInspection.Image, Bitmap?> {
    if (reportedByteSize != null && reportedByteSize > maxBytes) {
        throw AssetTooLargeStreamException(maxBytes)
    }

    if (AssetUploadLogic.isRawJ2cHeader(headerBytes)) {
        val readResult = contentResolver.openInputStream(uri)?.use { stream ->
            AssetUploadLogic.readStreamBounded(stream, maxBytes = maxBytes)
        } ?: BoundedReadResult.Empty
        return when (readResult) {
            BoundedReadResult.Empty -> throw IllegalArgumentException("Selected file is empty or unreadable.")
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
    } ?: throw IllegalArgumentException("Could not open image file \"$fileName\".")

    val origW = boundsOpts.outWidth
    val origH = boundsOpts.outHeight
    if (origW <= 0 || origH <= 0) {
        throw IllegalArgumentException("Could not decode image file \"$fileName\".")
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
    } ?: throw IllegalArgumentException("Could not decode image file \"$fileName\".")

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
): Pair<AssetInspection.Image, Bitmap?> {
    if (AssetUploadLogic.isRawJ2cHeader(bytes)) {
        return inspectRawJ2cForUpload(bytes, fileName)
    }

    val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    val _ = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
    val origW = boundsOpts.outWidth
    val origH = boundsOpts.outHeight
    if (origW <= 0 || origH <= 0) {
        throw IllegalArgumentException("Could not decode image file \"$fileName\".")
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
        ?: throw IllegalArgumentException("Could not decode image file \"$fileName\".")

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
 * Full Local Asset Upload Studio supporting on-device encoding and two-step server fee quotes:
 * - **3D Meshes**: Collada (`.dae`) → glTF 2.0 (`.glb`) → Multi-LOD `LLMesh` (`high`, `medium`,
 *   `low`, `lowest`, `physics_convex`) + `asset_resources`.
 * - **Images / Textures**: Photo Picker / Document Picker → pure-Kotlin JPEG2000 `.j2c` (`<= 1024 px`
 *   power-of-two, lossless alpha).
 * - **Animations**: `.bvh` → SL binary `.anim` v1.0 with priority and loop settings (60s max).
 * - **Sounds**: `.wav` → 44.1 kHz mono Ogg Vorbis via `MediaCodec` (30s max).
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
    var assetDesc by remember { mutableStateOf("Uploaded from Linkpoint") }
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
                    "Converted Collada (.dae) → glTF 2.0 + Multi-LOD LLMesh (${AssetUploadLogic.formatByteSize(mesh.llMeshBytes.size)}) in ${conv.conversionMs} ms."
                } else {
                    "Converted Collada (.dae) to Multi-LOD LLMesh."
                }
            }.onFailure { err ->
                inspection = null
                meshStage = MeshConversionStage.CONVERSION_FAILED
                parseError = err.message ?: "Collada (.dae) → glTF 2.0 conversion failed."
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
                statusNotice = "Encoded BVH → SL .anim v1.0 (${AssetUploadLogic.formatByteSize(info.encodedAnimBytes.size)}, priority ${info.priority})."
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
                        return@withContext PickedUriIngestion.Failure("Selected file is empty or unreadable.")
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
                        val (info, preview) = decodeAndEncodeImageFromUri(
                            contentResolver = ctx.contentResolver,
                            uri = uri,
                            fileName = resolvedName,
                            headerBytes = headerBytes,
                            reportedByteSize = reportedSize,
                            maxBytes = maxBytes,
                        )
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
                                PickedUriIngestion.Failure("Selected file is empty or unreadable.")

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
                        err.message ?: "Failed to load selected asset.",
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
                    statusNotice = "Encoded to JPEG2000 .j2c (${ingestionResult.inspection.encodedWidthPx}×${ingestionResult.inspection.encodedHeightPx}, ${AssetUploadLogic.formatByteSize(j2cSize)})."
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
                                    statusNotice = "Packaged Multi-LOD LLMesh (${mesh.lodPackage.highTriangles} high tris, ${mesh.lodPackage.physicsHullVertices} hull verts)."
                                }.onFailure { err ->
                                    inspection = null
                                    meshStage = MeshConversionStage.CONVERSION_FAILED
                                    parseError = err.message ?: "Failed to parse glTF 3D model."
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
                            val transcodedRes = runCatching {
                                audioTranscoder.transcodeToVorbis(bytes, pickedName)
                            }
                            transcodingBusy = false
                            transcodedRes.onSuccess { tr ->
                                val info = withContext(Dispatchers.Default) {
                                    AssetUploadLogic.inspectSound(bytes, pickedName, transcoded = tr)
                                }
                                inspection = info
                                statusNotice = if (tr.wasAlreadyOgg) {
                                    "Ogg Vorbis audio ready (${AssetUploadLogic.formatByteSize(tr.oggVorbisBytes.size)})."
                                } else {
                                    "Transcoded WAV → 44.1 kHz Mono Ogg Vorbis (${AssetUploadLogic.formatByteSize(tr.oggVorbisBytes.size)})."
                                }
                            }.onFailure { err ->
                                val fallbackInfo = withContext(Dispatchers.Default) {
                                    AssetUploadLogic.inspectSound(bytes, pickedName, transcoded = null)
                                }
                                inspection = fallbackInfo.copy(warning = err.message ?: fallbackInfo.warning)
                                parseError = err.message ?: "Audio transcoding to Ogg Vorbis failed."
                            }
                        }

                        UploadAssetKind.MATERIAL -> {
                            meshStage = MeshConversionStage.NO_FILE
                            val res = withContext(Dispatchers.Default) {
                                runCatching { AssetUploadLogic.inspectMaterial(bytes) }
                            }
                            res.onSuccess { inspection = it }
                                .onFailure { err ->
                                    inspection = null
                                    parseError = err.message ?: "Invalid glTF PBR material JSON."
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
            ingestPickedUri(uri, preferredKind = null)
        }
    }

    // Zero-permission Android Photo Picker (strictly Google Play policy compliant for images)
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            clearImageQueue()
            sharedBannerKind = null
            sharedSourceLabel = null
            ingestPickedUri(uri, preferredKind = UploadAssetKind.IMAGE)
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
            }

            is PendingInboundUpload.SharedText -> {
                clearImageQueue()
                kind = UploadAssetKind.TEXT
                sharedBannerKind = UploadAssetKind.TEXT
                sharedSourceLabel = null
                val bytes = pending.text.toByteArray(Charsets.UTF_8)
                val cleanTitle = (pending.subject ?: "Shared Note").take(63)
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
                    openErrorMessage = "Could not open output stream",
                )
            }
            saved.onSuccess {
                statusNotice = "Saved converted glTF 2.0 binary (${AssetUploadLogic.formatByteSize(glb.size)})."
            }.onFailure { err ->
                uploadError = "Could not save .glb: ${err.message ?: "write failed"}"
            }
        }
    }

    val targetFolderId: UUID? = if (useCurrentFolder) initialFolderId else null
    val targetFolderName = remember(targetFolderId, inventory, kind) {
        if (targetFolderId != null) {
            inventory.folders[targetFolderId]?.name ?: "Current Folder"
        } else {
            inventory.folders.values.firstOrNull { it.typeDefault == kind.defaultFolderType }?.name
                ?: kind.defaultFolderLabel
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
                val cleanName = assetName.ifBlank { "Uploaded Asset" }.take(63)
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
                            if (textInfo?.isLslScript == true) {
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
                    statusNotice = "Server quoted ${AssetUploadLogic.formatLindenOrPlaceholder(quote.uploadPrice)} for \"$cleanName\"."
                } catch (ce: CancellationException) {
                    throw ce
                } catch (err: Exception) {
                    quoteState = UploadQuoteState.Failed(err.message ?: "Could not obtain upload fee quote from grid.")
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
                statusNotice = "Uploaded \"${quote.name}\" to $resolvedFolderLabel (inventory & L$ balance refreshed)."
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
                    is UploadQuoteState.Expired -> nextState.message
                    is UploadQuoteState.Failed -> nextState.message
                    else -> e.message ?: "Asset upload failed"
                }
            } finally {
                uploading = false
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
                    } else if (textInfo?.isLslScript == true) {
                        bytes
                    } else {
                        NotecardParser.ensureLindenNotecard(bytes)
                    }
                }
            }
            if (payloadBytes == null || payloadBytes.isEmpty()) {
                uploadError = "Encoded payload is empty; re-select the asset file."
            } else {
                quoteState = UploadQuoteState.Confirming(currentQuote)
                host.openPaymentModal(
                    PaymentTarget.AssetUploadFee(
                        assetName = currentQuote.name,
                        assetTypeLabel = kind.shortLabel,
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
                            statusNotice = "Upload cancelled — no L$ was charged."
                        },
                    ),
                )
            }
        }
    }

    val sourceAndConversionPane: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ThemedSectionTitle("1. Select Asset Category")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (assetKind in UploadAssetKind.entries) {
                    ThemedHudChip(
                        label = assetKind.shortLabel,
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
                                meshStage = MeshConversionStage.NO_FILE
                                invalidateQuote()
                            }
                        },
                        modifier = Modifier.testTag("upload_kind_${assetKind.name.lowercase()}"),
                    )
                }
            }

            Text(
                text = "${kind.title} · ${kind.extensionsLabel}",
                style = MaterialTheme.typography.labelMedium,
                color = cs.primary,
            )
            Text(
                text = kind.hint,
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
            )

            ThemedSectionTitle("2. Choose Local File")
            if (kind == UploadAssetKind.IMAGE) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ThemedButton(
                        onClick = {
                            photoPicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                            )
                        },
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
                        onClick = { documentPicker.launch(arrayOf("image/*", "*/*")) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("upload_pick_file_btn"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.commerce_mesh_upload_files_tga_j2k))
                    }
                }
            } else {
                ThemedButton(
                    onClick = { documentPicker.launch(mimeFilterForKind(kind)) },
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
                            stringResource(R.string.upload_choose_file, kind.shortLabel)
                        } else {
                            stringResource(R.string.upload_selected_file, fileName)
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (transcodingBusy) {
                LinkpointLoadingState(
                    modifier = Modifier.fillMaxWidth(),
                    layout = LinkpointLoadingLayout.Block,
                    label = "Encoding ${kind.shortLabel} on-device…",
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
                            statusNotice = "Conversion options updated — tap Convert .dae → glTF 2.0 before requesting a quote."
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
                        glbSaver.launch(suggested)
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

            // Grid upload capability status pill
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
                        } else if (connState == ConnectionState.CONNECTED) {
                            stringResource(R.string.upload_grid_no_cap).ifBlank {
                                "Grid asset upload unavailable in this region"
                            }
                        } else {
                            stringResource(R.string.upload_grid_offline)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurface,
                    )
                }
            }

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
                            useCurrentFolder = true
                            invalidateQuote()
                        },
                        modifier = Modifier.testTag("upload_folder_current"),
                    )
                    ThemedHudChip(
                        label = stringResource(R.string.upload_folder_default, kind.defaultFolderLabel),
                        selected = !useCurrentFolder,
                        role = Role.RadioButton,
                        onClick = {
                            useCurrentFolder = false
                            invalidateQuote()
                        },
                        modifier = Modifier.testTag("upload_folder_default"),
                    )
                }
            }

            ThemedTextField(
                value = assetName,
                onValueChange = {
                    assetName = it.take(63)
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
                    assetDesc = it.take(127)
                    invalidateQuote()
                },
                label = { Text(stringResource(R.string.commerce_mesh_upload_description)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { host.worldInput.textInputFocused = it.isFocused }
                    .testTag("upload_desc_input"),
            )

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
                    onClick = {
                        permModify = !permModify
                        invalidateQuote()
                    },
                    modifier = Modifier.testTag("upload_perm_modify"),
                )
                ThemedHudChip(
                    label = stringResource(R.string.upload_perm_copy),
                    checked = permCopy,
                    onClick = {
                        permCopy = !permCopy
                        if (!permCopy && !permTransfer) permTransfer = true
                        invalidateQuote()
                    },
                    modifier = Modifier.testTag("upload_perm_copy"),
                )
                ThemedHudChip(
                    label = stringResource(R.string.upload_perm_transfer),
                    checked = permTransfer,
                    onClick = {
                        permTransfer = !permTransfer
                        if (!permCopy && !permTransfer) permCopy = true
                        invalidateQuote()
                    },
                    modifier = Modifier.testTag("upload_perm_transfer"),
                )
            }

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
                    label = stringResource(R.string.upload_quoting_label, kind.shortLabel),
                )
            }

            if (uploading) {
                LinkpointLoadingState(
                    modifier = Modifier.fillMaxWidth(),
                    layout = LinkpointLoadingLayout.Block,
                    label = stringResource(R.string.upload_progress_label, kind.shortLabel),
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
                onCopyUuid = { uuid ->
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("Asset UUID", uuid.toString()))
                    statusNotice = "Copied UUID $uuid to clipboard."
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
                    ThemedChip(
                        onClick = { host.session.refreshBalance() },
                        enabled = connState == ConnectionState.CONNECTED,
                        shape = MaterialTheme.shapes.small,
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Filled.AccountBalanceWallet,
                                contentDescription = "Refresh L$ balance",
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
                },
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = if (isWide) 1160.dp else 720.dp)
                    .testTag("asset_upload_screen"),
            ) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    sharedBannerKind?.let { bannerKind ->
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
                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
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
                                    sourceAndConversionPane()
                                }
                                Box(
                                    modifier = Modifier
                                        .weight(0.85f)
                                        .verticalScroll(rememberScrollState()),
                                ) {
                                    metadataAndUploadPane()
                                }
                            }
                        } else {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                sourceAndConversionPane()
                                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.6f))
                                metadataAndUploadPane()
                            }
                        }
                    }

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

private fun decodeSmallThumbnail(filePath: String, maxDimPx: Int): Bitmap? = runCatching {
    val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(filePath, boundsOpts)
    val srcW = boundsOpts.outWidth
    val srcH = boundsOpts.outHeight
    if (srcW <= 0 || srcH <= 0) return@runCatching null
    var sampleSize = 1
    while (srcW / (sampleSize * 2) >= maxDimPx && srcH / (sampleSize * 2) >= maxDimPx) {
        sampleSize *= 2
    }
    val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
    BitmapFactory.decodeFile(filePath, decodeOpts)
}.getOrNull()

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
                    Row(
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(MaterialTheme.shapes.small)
                            .background(bgColor)
                            .border(if (isSelected) 2.dp else 1.dp, borderColor, MaterialTheme.shapes.small)
                            .clickable(
                                enabled = !busy && item.status == QueuedUploadStatus.PENDING,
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
