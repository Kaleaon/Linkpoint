package app.linkpoint.viewer.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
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
import app.linkpoint.core.image.J2kEncodeOptions
import app.linkpoint.core.inventory.NotecardParser
import app.linkpoint.core.model.AssetUploadQuote
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.scene.BvhEncodeOptions
import app.linkpoint.core.scene.ColladaToGltfOptions
import app.linkpoint.core.scene.MeshUploadEncoder
import app.linkpoint.viewer.PendingInboundUpload
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.audio.AndroidVorbisAudioTranscoder
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.PredictiveBackSheetContainer
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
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
    val isRawJ2c = bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0x4F.toByte()
    if (isRawJ2c) {
        val decoded = runCatching { app.linkpoint.core.image.J2kDecoder.decode(bytes) }.getOrNull()
        val w = decoded?.width ?: 0
        val h = decoded?.height ?: 0
        val hasAlpha = (decoded?.components ?: 0) == 4
        return AssetUploadLogic.inspectImage(
            bytes = bytes,
            fileName = fileName,
            widthPx = w,
            heightPx = h,
            encodedJ2cBytes = bytes,
            encodedWidthPx = w,
            encodedHeightPx = h,
            hasAlpha = hasAlpha,
            wasResizedForPot = false,
        ) to null
    }

    val fullBitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        ?: throw IllegalArgumentException("Could not decode image file \"$fileName\".")
    val srcW = fullBitmap.width
    val srcH = fullBitmap.height
    val hasAlpha = fullBitmap.hasAlpha()
    val argb = IntArray(srcW * srcH)
    fullBitmap.getPixels(argb, 0, srcW, 0, 0, srcW, srcH)

    val components = if (hasAlpha) 4 else 3
    val interleaved = ByteArray(srcW * srcH * components)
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

    val inspection = AssetUploadLogic.encodeImagePixelsToJ2c(
        sourceBytes = bytes,
        fileName = fileName,
        widthPx = srcW,
        heightPx = srcH,
        components = components,
        pixels = interleaved,
        options = options,
    )

    val preview = if (srcW > 512 || srcH > 512) {
        val scale = minOf(512f / srcW, 512f / srcH)
        val pw = (srcW * scale).toInt().coerceAtLeast(1)
        val ph = (srcH * scale).toInt().coerceAtLeast(1)
        fullBitmap.scale(pw, ph).also {
            if (it !== fullBitmap) fullBitmap.recycle()
        }
    } else {
        fullBitmap
    }
    return inspection to preview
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
    ) {
        parseError = null
        uploadError = null
        statusNotice = null
        invalidateQuote()
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                var resolvedName = overrideDisplayName?.takeIf { it.isNotBlank() } ?: "asset"
                if (overrideDisplayName.isNullOrBlank()) {
                    ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) {
                            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (idx >= 0) resolvedName = c.getString(idx) ?: resolvedName
                        }
                    }
                }
                val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0)
                resolvedName to bytes
            }
            val (pickedName, bytes) = loaded
            if (bytes.isEmpty()) {
                parseError = "Selected file is empty or unreadable."
                rawBytes = null
                inspection = null
                imagePreviewBitmap = null
                meshStage = MeshConversionStage.NO_FILE
                return@launch
            }

            fileName = pickedName
            assetName = pickedName.substringBeforeLast('.').ifBlank { pickedName }.take(63)
            rawBytes = bytes
            imagePreviewBitmap = null

            val resolvedKind = if (preferredKind == UploadAssetKind.IMAGE) {
                UploadAssetKind.IMAGE
            } else {
                AssetUploadLogic.detectKind(pickedName, bytes, kind)
            }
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
                    meshStage = MeshConversionStage.NO_FILE
                    transcodingBusy = true
                    val encodedResult = withContext(Dispatchers.Default) {
                        runCatching { decodeAndEncodeImageForUpload(bytes, pickedName) }
                    }
                    transcodingBusy = false
                    encodedResult.onSuccess { (info, preview) ->
                        inspection = info
                        imagePreviewBitmap = preview
                        val j2cSize = info.encodedJ2cBytes?.size ?: 0
                        statusNotice = "Encoded to JPEG2000 .j2c (${info.encodedWidthPx}×${info.encodedHeightPx}, ${AssetUploadLogic.formatByteSize(j2cSize)})."
                    }.onFailure { err ->
                        inspection = null
                        parseError = err.message ?: "Failed to encode image to JPEG2000 (.j2c)."
                    }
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

    // Zero-permission Android Document Picker (SAF)
    val documentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            sharedBannerKind = null
            sharedSourceLabel = null
            ingestPickedUri(uri, preferredKind = null)
        }
    }

    // Zero-permission Android Photo Picker (strictly Google Play policy compliant for images)
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            sharedBannerKind = null
            sharedSourceLabel = null
            ingestPickedUri(uri, preferredKind = UploadAssetKind.IMAGE)
        }
    }

    LaunchedEffect(pendingInboundUpload) {
        if (pendingInboundUpload == null) return@LaunchedEffect
        val pending = host.consumePendingInboundUpload() ?: return@LaunchedEffect
        when (pending) {
            is PendingInboundUpload.StagedImage -> {
                sharedBannerKind = UploadAssetKind.IMAGE
                sharedSourceLabel = pending.sourceAppLabel
                ingestPickedUri(
                    uri = Uri.fromFile(java.io.File(pending.filePath)),
                    preferredKind = UploadAssetKind.IMAGE,
                    overrideDisplayName = pending.displayName,
                )
            }

            PendingInboundUpload.OpenTextureMode -> {
                kind = UploadAssetKind.IMAGE
                sharedBannerKind = null
                sharedSourceLabel = null
            }

            is PendingInboundUpload.SharedText -> {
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
                runCatching {
                    ctx.contentResolver.openOutputStream(uri)?.use { it.write(glb) }
                        ?: error("Could not open output stream")
                }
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
                Text(
                    text = err,
                    color = cs.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.linkpointPoliteStatus().testTag("upload_error_text"),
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
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = cs.surfaceContainerHighest.copy(alpha = 0.85f),
                        border = BorderStroke(1.dp, cs.outlineVariant),
                        modifier = Modifier
                            .clickable(
                                enabled = connState == ConnectionState.CONNECTED,
                                role = Role.Button,
                            ) {
                                host.session.refreshBalance()
                            }
                            .testTag("upload_header_balance_pill"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.AccountBalanceWallet,
                                contentDescription = "Refresh L$ balance",
                                tint = cs.primary,
                                modifier = Modifier.size(15.dp),
                            )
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
                        }
                    }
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
