package app.linkpoint.viewer.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.AssetUploadQuote
import app.linkpoint.core.model.AssetUploadResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.scene.StudioBackdropMode
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.opaqueContainerColors
import app.linkpoint.viewer.ui.components.AccessibleModalOverlayHost
import app.linkpoint.viewer.ui.components.HapticEffect
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedLabeledSlider
import app.linkpoint.viewer.ui.components.ThemedSurface
import app.linkpoint.viewer.ui.components.ThemedSurfaceRole
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.accessibleOverlayPane
import app.linkpoint.viewer.ui.components.audioSelectable
import app.linkpoint.viewer.ui.components.linkpointFocusableHeader
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.rememberHapticPerformer
import app.linkpoint.viewer.ui.components.themedEnabledState
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import app.linkpoint.viewer.world.AnimatedWebpEncoder
import app.linkpoint.viewer.world.ChromaKeyConfig
import app.linkpoint.viewer.world.CustomSnapshotSize
import app.linkpoint.viewer.world.ReplayMicroVideoClip
import app.linkpoint.viewer.world.SnapshotCapture
import app.linkpoint.viewer.world.SnapshotFormat
import app.linkpoint.viewer.world.SnapshotFramingMode
import app.linkpoint.viewer.world.SnapshotJ2kPayload
import app.linkpoint.viewer.world.SnapshotMetadata
import app.linkpoint.viewer.world.SnapshotResolution
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import kotlin.math.roundToInt

internal const val SNAPSHOT_MAX_NAME_LENGTH = 63
internal const val SNAPSHOT_MAX_DESCRIPTION_LENGTH = 127
internal const val PHOTO_ALBUM_TYPE_DEFAULT = 15

/** Two-step upload state for [SnapshotPreviewSheet], ensuring zero L$ charges before confirmation. */
internal sealed class SnapshotUploadState {
    data object Idle : SnapshotUploadState()
    data object EncodingAndQuoting : SnapshotUploadState()
    data class Quoted(
        val quote: AssetUploadQuote,
        val payload: SnapshotJ2kPayload,
    ) : SnapshotUploadState()
    data object Uploading : SnapshotUploadState()
    data class Uploaded(val result: AssetUploadResult) : SnapshotUploadState()
    data class Failed(val message: String) : SnapshotUploadState()
}

internal fun sanitizeSnapshotName(raw: String): String = raw.take(SNAPSHOT_MAX_NAME_LENGTH)

internal fun sanitizeSnapshotDescription(raw: String): String = raw.take(SNAPSHOT_MAX_DESCRIPTION_LENGTH)

/** Optional test-only hook for counting top-level recompositions in Compose tests (null in production). */
internal val LocalRecompositionObserver = staticCompositionLocalOf<((String) -> Unit)?> { null }

/** Optional test-only hook for observing preview bitmap framing and postcard badge runs (null in production). */
internal interface SnapshotPreviewRenderObserver {
    fun onFrameBitmap() {}

    fun onApplyPostcardBadge(metadata: SnapshotMetadata) {}
}

internal val LocalSnapshotPreviewRenderObserver = staticCompositionLocalOf<SnapshotPreviewRenderObserver?> { null }

/** Optional test-only hook for deterministic upload fee quotes in Robolectric Compose tests (null in production). */
internal val LocalSnapshotUploadQuoteProvider =
    staticCompositionLocalOf<(suspend (name: String, description: String) -> AssetUploadQuote)?> { null }

/** Frozen capture-time location and timestamp anchor captured once per snapshot frame. */
internal data class SnapshotCaptureAnchor(
    val regionName: String?,
    val parcelName: String?,
    val x: Int?,
    val y: Int?,
    val z: Int?,
    val gridX: Int? = null,
    val gridY: Int? = null,
    val capturedAt: Instant,
)

internal fun captureSnapshotAnchor(
    session: ViewerSession,
    now: () -> Instant = Instant::now,
): SnapshotCaptureAnchor {
    val region = session.region.value
    val pos = session.agentPosition.value
    return SnapshotCaptureAnchor(
        regionName = region?.name,
        parcelName = session.parcel.value?.name,
        x = pos?.x?.roundToInt(),
        y = pos?.y?.roundToInt(),
        z = pos?.z?.roundToInt(),
        gridX = region?.gridX,
        gridY = region?.gridY,
        capturedAt = now(),
    )
}

/** Subset of [SnapshotMetadata] fields actually rendered by [SnapshotCapture.applyPostcardBadge]. */
internal data class SnapshotPreviewBadgeKey(
    val regionName: String?,
    val parcelName: String?,
    val slurl: String?,
    val photographerName: String?,
)

internal fun snapshotPreviewBadgeKey(
    showPostcardBadge: Boolean,
    is360Panorama: Boolean,
    metadata: SnapshotMetadata,
): SnapshotPreviewBadgeKey? = if (showPostcardBadge && !is360Panorama) {
    SnapshotPreviewBadgeKey(
        regionName = metadata.effectiveRegionName(),
        parcelName = metadata.effectiveParcelName(),
        slurl = metadata.effectiveSlurl(),
        photographerName = metadata.effectivePhotographerName(),
    )
} else {
    null
}

/**
 * Step 1 of interactive snapshot upload: encode the framed snapshot to `.j2c` and request a
 * server fee quote via `NewFileAgentInventory` (`inventory_type = "snapshot"`, Photo Album).
 * Never calls `confirmAssetUpload` and never deducts L$.
 */
internal suspend fun requestSnapshotQuoteAndEncode(
    name: String,
    description: String,
    encodeJ2k: suspend () -> SnapshotJ2kPayload,
    requestQuote: suspend (cleanName: String, cleanDescription: String) -> AssetUploadQuote,
    unknownError: String,
): SnapshotUploadState = try {
    val cleanName = sanitizeSnapshotName(name.trim()).ifBlank { SnapshotCapture.defaultSnapshotName() }
    val cleanDesc = sanitizeSnapshotDescription(description.trim())
    val payload = encodeJ2k()
    val quote = requestQuote(cleanName, cleanDesc)
    SnapshotUploadState.Quoted(quote = quote, payload = payload)
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    val reason = e.message?.takeIf { it.isNotBlank() } ?: unknownError
    SnapshotUploadState.Failed(reason)
}

/**
 * Step 2 of interactive snapshot upload: transmit the encoded `.j2c` codestream to the server's
 * one-time uploader URL after the resident explicitly taps Confirm Upload.
 */
internal suspend fun confirmSnapshotUpload(
    quoted: SnapshotUploadState.Quoted,
    confirmUpload: suspend (AssetUploadQuote, ByteArray) -> AssetUploadResult,
    unknownError: String,
): SnapshotUploadState = try {
    val result = confirmUpload(quoted.quote, quoted.payload.bytes)
    SnapshotUploadState.Uploaded(result)
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    val reason = e.message?.takeIf { it.isNotBlank() } ?: unknownError
    SnapshotUploadState.Failed(reason)
}

/**
 * Dark Material 3 bottom sheet over the 3D viewport showing a frozen snapshot capture with
 * aspect-safe `Crop`/`Fit` framing, resolution preset chips, editable name & description,
 * local `Save to Device`, and two-step JPEG2000 Photo Album upload with explicit L$ confirmation.
 */
@Composable
fun SnapshotPreviewSheet(
    host: ViewerHost,
    rawBitmap: Bitmap?,
    selectedFormat: SnapshotFormat,
    selectedResolution: SnapshotResolution,
    hideHudBeforeCapture: Boolean,
    retaking: Boolean,
    onSelectFormat: (SnapshotFormat) -> Unit,
    onSelectResolution: (SnapshotResolution) -> Unit,
    onHideHudBeforeCaptureChange: (Boolean) -> Unit,
    onRetake: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    customSnapshotSize: CustomSnapshotSize = CustomSnapshotSize(),
    onCustomSnapshotSizeChange: (CustomSnapshotSize) -> Unit = {},
    is360Panorama: Boolean = false,
    studioBackdropMode: StudioBackdropMode = StudioBackdropMode.WORLD,
    onStatusMessage: (String) -> Unit = {},
    freezeFrameEnabled: Boolean = false,
    onFreezeFrameEnabledChange: (Boolean) -> Unit = {},
    motionReplayClip: ReplayMicroVideoClip? = null,
    severeThermalActive: Boolean = false,
    animatedWebpExporter: (suspend (ReplayMicroVideoClip, Bitmap?) -> ByteArray?)? = null,
) {
    LocalRecompositionObserver.current?.invoke("SnapshotPreviewSheet")
    val previewRenderObserver = LocalSnapshotPreviewRenderObserver.current
    val quoteProviderOverride = LocalSnapshotUploadQuoteProvider.current
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val performHaptic = rememberHapticPerformer()

    val connState by host.session.state.collectAsState()
    val caps by host.session.capabilities.collectAsState()
    val inventory by host.session.inventory.collectAsState()
    val deviceTier by host.deviceTierState.collectAsState()
    val batterySaverEnabled by host.batterySaverEnabled.collectAsState()
    val powerTelemetry by host.displayPowerMonitor.telemetry.collectAsState()
    val isSevereThermal = severeThermalActive || powerTelemetry.powerState.isSevereThermal
    val motionExportAvailable = remember(
        motionReplayClip,
        is360Panorama,
        deviceTier,
        batterySaverEnabled,
        isSevereThermal,
    ) {
        motionReplayClip != null &&
            motionReplayClip.mp4Bytes.isNotEmpty() &&
            SnapshotCapture.isMotionExportSupported(
                is360Panorama = is360Panorama,
                deviceTier = deviceTier,
                batterySaverEnabled = batterySaverEnabled,
                severeThermalActive = isSevereThermal,
            )
    }
    val allowedFormats = remember(deviceTier, batterySaverEnabled) { SnapshotCapture.allowedFormats(deviceTier, batterySaverEnabled) }
    val effectiveFormat = remember(selectedFormat, deviceTier, batterySaverEnabled) {
        SnapshotCapture.clampFormatForDevice(selectedFormat, deviceTier, batterySaverEnabled)
    }
    val allowedResolutions = remember(deviceTier) {
        SnapshotCapture.allowedResolutions(deviceTier)
    }
    val effectiveResolution = remember(selectedResolution, deviceTier) {
        SnapshotCapture.clampResolutionForTier(selectedResolution, deviceTier)
    }

    val isConnected = connState == ConnectionState.CONNECTED
    val hasUploadCap = (isConnected && !caps["NewFileAgentInventory"].isNullOrBlank()) || quoteProviderOverride != null
    val defaultPhotoAlbumLabel = stringResource(R.string.snapshot_preview_default_folder)
    val photoAlbumName = remember(inventory, defaultPhotoAlbumLabel) {
        inventory.personalSystemFolder(PHOTO_ALBUM_TYPE_DEFAULT)?.name
            ?.takeIf { it.isNotBlank() }
            ?: defaultPhotoAlbumLabel
    }

    var framingMode by remember { mutableStateOf(SnapshotFramingMode.CROP) }
    var snapshotName by remember { mutableStateOf(SnapshotCapture.defaultSnapshotName()) }
    var snapshotDescription by remember { mutableStateOf("") }
    var showPostcardBadge by remember { mutableStateOf(false) }
    var includeLocationMetadata by remember { mutableStateOf(true) }
    var includePhotographerAttribution by remember { mutableStateOf(false) }
    var includeMotionPhoto by remember(rawBitmap, motionExportAvailable) { mutableStateOf(motionExportAvailable) }
    var exportAnimatedWebp by remember(rawBitmap, motionExportAvailable) { mutableStateOf(false) }
    val chromaKeyAvailable = studioBackdropMode == StudioBackdropMode.CHROMA_GREEN && !is360Panorama
    var transparentCutoutEnabled by remember(rawBitmap, chromaKeyAvailable) { mutableStateOf(chromaKeyAvailable) }
    var chromaKeyTolerance by remember(rawBitmap, chromaKeyAvailable) {
        mutableFloatStateOf(SnapshotCapture.DEFAULT_CHROMA_KEY_TOLERANCE)
    }
    var exportStickerWebp by remember(rawBitmap, chromaKeyAvailable) { mutableStateOf(false) }
    val activeTransparentCutout = chromaKeyAvailable && transparentCutoutEnabled
    val activeStickerWebp = activeTransparentCutout && exportStickerWebp
    val effectiveLocalFormat = if (activeTransparentCutout) SnapshotFormat.PNG else effectiveFormat
    val activeChromaKeyConfig = remember(activeTransparentCutout, chromaKeyTolerance) {
        if (activeTransparentCutout) ChromaKeyConfig(tolerance = chromaKeyTolerance) else null
    }
    val activeMotionPhoto = motionExportAvailable &&
        includeMotionPhoto &&
        !exportAnimatedWebp &&
        !activeTransparentCutout &&
        effectiveLocalFormat != SnapshotFormat.PNG
    val activeAnimatedWebp = motionExportAvailable && exportAnimatedWebp && !activeTransparentCutout
    var uploadState by remember { mutableStateOf<SnapshotUploadState>(SnapshotUploadState.Idle) }
    var savingToDevice by remember { mutableStateOf(false) }
    var sharingSnapshot by remember { mutableStateOf(false) }
    var inlineStatus by remember { mutableStateOf<String?>(null) }
    var inlineStatusIsError by remember { mutableStateOf(false) }
    var activeUploadJob by remember { mutableStateOf<Job?>(null) }

    val captureAnchor = remember(rawBitmap) {
        captureSnapshotAnchor(host.session)
    }
    val snapshotMetadata = remember(
        captureAnchor,
        host.session.selfName,
        snapshotDescription,
        includeLocationMetadata,
        includePhotographerAttribution,
    ) {
        SnapshotMetadata(
            regionName = captureAnchor.regionName,
            parcelName = captureAnchor.parcelName,
            x = captureAnchor.x,
            y = captureAnchor.y,
            z = captureAnchor.z,
            gridX = captureAnchor.gridX,
            gridY = captureAnchor.gridY,
            photographerName = host.session.selfName,
            description = snapshotDescription,
            includeLocation = includeLocationMetadata,
            includePhotographer = includePhotographerAttribution,
            capturedAt = captureAnchor.capturedAt,
        )
    }
    val previewBadgeKey = remember(showPostcardBadge, is360Panorama, snapshotMetadata) {
        snapshotPreviewBadgeKey(
            showPostcardBadge = showPostcardBadge,
            is360Panorama = is360Panorama,
            metadata = snapshotMetadata,
        )
    }

    val effectiveCustomSize = remember(customSnapshotSize, deviceTier) {
        SnapshotCapture.clampCustomSizeForTier(customSnapshotSize, deviceTier)
    }

    // Derived framed preview bitmap computed off the main thread whenever capture/framing/custom-size/cutout/badge inputs change.
    var framedPreviewBitmap by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(
        rawBitmap,
        effectiveResolution,
        effectiveCustomSize,
        framingMode,
        showPostcardBadge,
        previewBadgeKey,
        is360Panorama,
        deviceTier,
        activeChromaKeyConfig,
        activeStickerWebp,
    ) {
        framedPreviewBitmap = buildSnapshotPreviewBitmap(
            src = rawBitmap,
            effectiveResolution = effectiveResolution,
            effectiveCustomSize = effectiveCustomSize,
            framingMode = framingMode,
            showPostcardBadge = showPostcardBadge,
            snapshotMetadata = snapshotMetadata,
            is360Panorama = is360Panorama,
            deviceTier = deviceTier,
            chromaKeyConfig = activeChromaKeyConfig,
            stickerWebp = activeStickerWebp,
            previewRenderObserver = previewRenderObserver,
        )
    }
    DisposableEffect(framedPreviewBitmap, rawBitmap) {
        val current = framedPreviewBitmap
        onDispose {
            if (current != null && current !== rawBitmap && !current.isRecycled) {
                current.recycle()
            }
        }
    }

    // Cancel any in-flight quote/upload job when the sheet leaves composition.
    DisposableEffect(Unit) {
        onDispose {
            activeUploadJob?.cancel()
            activeUploadJob = null
        }
    }

    fun invalidateQuote() {
        if (uploadState is SnapshotUploadState.Quoted ||
            uploadState is SnapshotUploadState.EncodingAndQuoting ||
            uploadState is SnapshotUploadState.Failed
        ) {
            activeUploadJob?.cancel()
            activeUploadJob = null
            uploadState = SnapshotUploadState.Idle
        }
    }

    // Invalidate stale quotes whenever a new frame is captured via Retake.
    LaunchedEffect(rawBitmap) {
        invalidateQuote()
        if (rawBitmap != null) {
            snapshotName = SnapshotCapture.defaultSnapshotName()
        }
    }

    val srcW = rawBitmap?.takeUnless { it.isRecycled }?.width ?: 1920
    val srcH = rawBitmap?.takeUnless { it.isRecycled }?.height ?: 1080
    val displayResolution = if (is360Panorama) SnapshotResolution.NATIVE else effectiveResolution
    val (j2kW, j2kH) = remember(srcW, srcH, displayResolution, deviceTier, effectiveCustomSize) {
        SnapshotCapture.computeJ2kUploadDimensions(
            srcWidth = srcW,
            srcHeight = srcH,
            resolution = displayResolution,
            deviceTier = deviceTier,
            customSize = effectiveCustomSize,
        )
    }
    val (localW, localH) = remember(srcW, srcH, displayResolution, deviceTier, effectiveCustomSize) {
        SnapshotCapture.computeTargetDimensions(
            srcWidth = srcW,
            srcHeight = srcH,
            resolution = displayResolution,
            deviceTier = deviceTier,
            customSize = effectiveCustomSize,
        )
    }

    val hasValidBitmap = rawBitmap != null && !rawBitmap.isRecycled
    val isUploadingOrQuoting = uploadState is SnapshotUploadState.EncodingAndQuoting ||
        uploadState is SnapshotUploadState.Uploading
    val canDismiss = uploadState !is SnapshotUploadState.Uploading

    val sheetTitle = stringResource(R.string.snapshot_preview_title)
    val dismissSheet = {
        activeUploadJob?.cancel()
        activeUploadJob = null
        onDismiss()
    }

    AccessibleModalOverlayHost(
        paneTitle = sheetTitle,
        onDismiss = dismissSheet,
        modifier = modifier,
        canDismiss = canDismiss,
        scrimColor = LocalLinkpoint.current.overlayScrim.copy(alpha = 0.55f),
        contentAlignment = Alignment.BottomCenter,
        scrimTestTag = "snapshot_preview_backdrop",
    ) { headerFocusRequester, dismissOverlay ->
        ThemedSurface(
            role = ThemedSurfaceRole.PANEL,
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .safeAreaChromePadding()
                .accessibleOverlayPane(sheetTitle)
                .testTag("snapshot_preview_sheet"),
            shape = LocalLinkpointLayout.current.topSheetShape(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Drag handle
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = 32.dp, height = 4.dp)
                            .clip(LocalLinkpointLayout.current.dragHandleShape())
                            .background(cs.outlineVariant.copy(alpha = 0.8f)),
                    )
                }

                // Header: title + Retake + Close
                SnapshotPreviewHeader(
                    sheetTitle = sheetTitle,
                    headerFocusRequester = headerFocusRequester,
                    retakeEnabled = !retaking && !isUploadingOrQuoting && !savingToDevice,
                    canDismiss = canDismiss,
                    onRetake = {
                        invalidateQuote()
                        inlineStatus = null
                        inlineStatusIsError = false
                        onRetake()
                    },
                    onDismiss = dismissOverlay,
                )

                // 1. Framed Preview Image + Crop/Fit corner toggle + resolution caption
                val previewLocalW = if (activeStickerWebp) SnapshotCapture.STICKER_MAX_DIMENSION else localW
                val previewLocalH = if (activeStickerWebp) SnapshotCapture.STICKER_MAX_DIMENSION else localH
                val previewFormatLabel = if (activeStickerWebp) {
                    stringResource(R.string.snapshot_preview_sticker_webp_format)
                } else {
                    stringResource(effectiveLocalFormat.labelRes)
                }
                SnapshotPreviewImageCard(
                    displayBmp = framedPreviewBitmap ?: rawBitmap,
                    retaking = retaking,
                    framingMode = framingMode,
                    isUploadingOrQuoting = isUploadingOrQuoting,
                    showMotionBadge = activeMotionPhoto || activeAnimatedWebp,
                    isAnimatedLoop = activeAnimatedWebp,
                    showTransparencyCheckerboard = activeTransparentCutout,
                    j2kW = j2kW,
                    j2kH = j2kH,
                    localW = previewLocalW,
                    localH = previewLocalH,
                    formatLabel = previewFormatLabel,
                    onFramingModeChange = { mode ->
                        if (framingMode != mode) {
                            framingMode = mode
                            invalidateQuote()
                        }
                    },
                )

                // 2. Resolution Preset, Custom Dimensions & Local Format Chips
                SnapshotPreviewResolutionAndFormatSection(
                    host = host,
                    deviceTier = deviceTier,
                    allowedResolutions = allowedResolutions,
                    effectiveResolution = effectiveResolution,
                    effectiveCustomSize = effectiveCustomSize,
                    is360Panorama = is360Panorama,
                    isUploadingOrQuoting = isUploadingOrQuoting,
                    allowedFormats = allowedFormats,
                    effectiveFormat = effectiveLocalFormat,
                    savingToDevice = savingToDevice,
                    transparentCutoutActive = activeTransparentCutout,
                    stickerWebpActive = activeStickerWebp,
                    onSelectResolution = { res ->
                        onSelectResolution(res)
                        invalidateQuote()
                    },
                    onCustomSnapshotSizeChange = { updated ->
                        onCustomSnapshotSizeChange(updated)
                        invalidateQuote()
                    },
                    onSelectFormat = onSelectFormat,
                )

                if (chromaKeyAvailable) {
                    SnapshotPreviewCutoutSection(
                        transparentCutoutEnabled = transparentCutoutEnabled,
                        onTransparentCutoutEnabledChange = { enabled ->
                            transparentCutoutEnabled = enabled
                            if (enabled && selectedFormat != SnapshotFormat.PNG) {
                                onSelectFormat(SnapshotFormat.PNG)
                            }
                            if (!enabled) {
                                exportStickerWebp = false
                            }
                        },
                        exportStickerWebp = exportStickerWebp,
                        onExportStickerWebpChange = { exportStickerWebp = it },
                        tolerance = chromaKeyTolerance,
                        onToleranceChange = { chromaKeyTolerance = it },
                        enabled = !retaking && !savingToDevice && !sharingSnapshot,
                    )
                }

                // 3. Snapshot Name & Description Inputs
                SnapshotPreviewMetadataFieldsSection(
                    host = host,
                    snapshotName = snapshotName,
                    snapshotDescription = snapshotDescription,
                    enabled = !isUploadingOrQuoting,
                    onSnapshotNameChange = { updated ->
                        val sanitized = sanitizeSnapshotName(updated)
                        if (sanitized != snapshotName) {
                            snapshotName = sanitized
                            invalidateQuote()
                        }
                    },
                    onSnapshotDescriptionChange = { updated ->
                        val sanitized = sanitizeSnapshotDescription(updated)
                        if (sanitized != snapshotDescription) {
                            snapshotDescription = sanitized
                            invalidateQuote()
                        }
                    },
                )

                SnapshotPreviewOptionsSection(
                    hideHudBeforeCapture = hideHudBeforeCapture,
                    onHideHudBeforeCaptureChange = onHideHudBeforeCaptureChange,
                    freezeFrameEnabled = freezeFrameEnabled,
                    onFreezeFrameEnabledChange = onFreezeFrameEnabledChange,
                    is360Panorama = is360Panorama,
                    showPostcardBadge = showPostcardBadge,
                    onShowPostcardBadgeChange = { enabled ->
                        showPostcardBadge = enabled
                        invalidateQuote()
                    },
                    includeLocationMetadata = includeLocationMetadata,
                    onIncludeLocationMetadataChange = { includeLocationMetadata = it },
                    includePhotographerAttribution = includePhotographerAttribution,
                    onIncludePhotographerAttributionChange = { includePhotographerAttribution = it },
                    retaking = retaking,
                    isUploadingOrQuoting = isUploadingOrQuoting,
                    savingToDevice = savingToDevice,
                    sharingSnapshot = sharingSnapshot,
                )

                if (motionExportAvailable) {
                    SnapshotPreviewMotionSection(
                        includeMotionPhoto = includeMotionPhoto,
                        onIncludeMotionPhotoChange = { includeMotionPhoto = it },
                        exportAnimatedWebp = exportAnimatedWebp,
                        onExportAnimatedWebpChange = { exportAnimatedWebp = it },
                        effectiveFormat = effectiveLocalFormat,
                        enabled = !retaking && !savingToDevice && !sharingSnapshot && !activeTransparentCutout,
                    )
                }

                // 4. Destination & Fee Metadata Row + Inline Status
                SnapshotPreviewFeeAndStatusSection(
                    photoAlbumName = photoAlbumName,
                    uploadState = uploadState,
                    hasUploadCap = hasUploadCap,
                    isConnected = isConnected,
                    inlineStatus = inlineStatus,
                    inlineStatusIsError = inlineStatusIsError,
                )

                // 5. Action Bar: Save to Device + Share (free) & Upload to SL / Confirm Upload (L$10)
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        ThemedButton(
                            onClick = {
                                val bmp = rawBitmap
                                if (bmp == null || bmp.isRecycled || savingToDevice || sharingSnapshot) return@ThemedButton
                                savingToDevice = true
                                inlineStatus = null
                                inlineStatusIsError = false
                                scope.launch {
                                    try {
                                        val saved = saveSnapshotPreviewToDevice(
                                            context = ctx,
                                            bitmap = bmp,
                                            format = effectiveLocalFormat,
                                            resolution = effectiveResolution,
                                            customSize = effectiveCustomSize,
                                            framingMode = framingMode,
                                            fileNamePrefix = snapshotName,
                                            metadata = snapshotMetadata,
                                            includePostcardBadge = showPostcardBadge && !activeStickerWebp,
                                            is360Panorama = is360Panorama,
                                            deviceTier = deviceTier,
                                            batterySaverEnabled = batterySaverEnabled,
                                            severeThermalActive = isSevereThermal,
                                            motionReplayClip = if (activeMotionPhoto) motionReplayClip else null,
                                            exportAnimatedWebp = activeAnimatedWebp,
                                            animatedWebpClip = motionReplayClip,
                                            animatedWebpExporter = animatedWebpExporter,
                                            chromaKeyConfig = activeChromaKeyConfig,
                                            exportStickerWebp = activeStickerWebp,
                                            journalStore = host.snapshotJournalStore,
                                            accountScope = host.activeAccountKey(),
                                        )
                                        if (saved != null) {
                                            val msg = ctx.getString(R.string.phototools_status_saved_2d, saved)
                                            performHaptic(HapticEffect.CONFIRM)
                                            inlineStatus = msg
                                            inlineStatusIsError = false
                                            onStatusMessage(msg)
                                        } else {
                                            val msg = ctx.getString(
                                                when {
                                                    activeStickerWebp -> R.string.snapshot_preview_sticker_webp_failed
                                                    activeAnimatedWebp -> R.string.snapshot_preview_animated_webp_failed
                                                    else -> R.string.phototools_status_snapshot_failed
                                                },
                                            )
                                            performHaptic(HapticEffect.REJECT)
                                            inlineStatus = msg
                                            inlineStatusIsError = true
                                            onStatusMessage(msg)
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        val msg = e.message?.takeIf { it.isNotBlank() }
                                            ?: ctx.getString(R.string.phototools_status_snapshot_failed)
                                        performHaptic(HapticEffect.REJECT)
                                        inlineStatus = msg
                                        inlineStatusIsError = true
                                        onStatusMessage(msg)
                                    } finally {
                                        savingToDevice = false
                                    }
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("snapshot_preview_save_device"),
                            variant = ThemedButtonVariant.OUTLINED,
                            enabled = hasValidBitmap && !retaking && !savingToDevice && !sharingSnapshot && uploadState !is SnapshotUploadState.Uploading,
                        ) {
                            Text(
                                text = stringResource(
                                    if (savingToDevice) R.string.phototools_action_saving else R.string.snapshot_preview_save_device,
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        ThemedButton(
                            onClick = {
                                val bmp = rawBitmap
                                if (bmp == null || bmp.isRecycled || sharingSnapshot || savingToDevice) return@ThemedButton
                                sharingSnapshot = true
                                inlineStatus = null
                                inlineStatusIsError = false
                                val chooserTitle = ctx.getString(R.string.snapshot_preview_share_chooser_title)
                                scope.launch {
                                    try {
                                        val prepared = prepareSnapshotPreviewForShare(
                                            context = ctx,
                                            bitmap = bmp,
                                            format = effectiveLocalFormat,
                                            resolution = effectiveResolution,
                                            customSize = effectiveCustomSize,
                                            framingMode = framingMode,
                                            fileNamePrefix = snapshotName,
                                            metadata = snapshotMetadata,
                                            includePostcardBadge = showPostcardBadge && !activeStickerWebp,
                                            is360Panorama = is360Panorama,
                                            deviceTier = deviceTier,
                                            batterySaverEnabled = batterySaverEnabled,
                                            severeThermalActive = isSevereThermal,
                                            motionReplayClip = if (activeMotionPhoto) motionReplayClip else null,
                                            exportAnimatedWebp = activeAnimatedWebp,
                                            animatedWebpClip = motionReplayClip,
                                            animatedWebpExporter = animatedWebpExporter,
                                            chromaKeyConfig = activeChromaKeyConfig,
                                            exportStickerWebp = activeStickerWebp,
                                        )
                                        if (prepared != null) {
                                            performHaptic(HapticEffect.CONFIRM)
                                            SnapshotCapture.launchShareIntent(ctx, prepared, chooserTitle)
                                        } else {
                                            val msg = ctx.getString(
                                                when {
                                                    activeStickerWebp -> R.string.snapshot_preview_sticker_webp_failed
                                                    activeAnimatedWebp -> R.string.snapshot_preview_animated_webp_failed
                                                    else -> R.string.snapshot_preview_share_failed
                                                },
                                            )
                                            performHaptic(HapticEffect.REJECT)
                                            inlineStatus = msg
                                            inlineStatusIsError = true
                                            onStatusMessage(msg)
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        val msg = e.message?.takeIf { it.isNotBlank() }
                                            ?: ctx.getString(R.string.snapshot_preview_share_failed)
                                        performHaptic(HapticEffect.REJECT)
                                        inlineStatus = msg
                                        inlineStatusIsError = true
                                        onStatusMessage(msg)
                                    } finally {
                                        sharingSnapshot = false
                                    }
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("snapshot_preview_share"),
                            variant = ThemedButtonVariant.TONAL,
                            enabled = hasValidBitmap && !retaking && !sharingSnapshot && !savingToDevice && uploadState !is SnapshotUploadState.Uploading,
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Share,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = stringResource(
                                    if (sharingSnapshot) R.string.snapshot_preview_sharing else R.string.snapshot_preview_share,
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    val currentState = uploadState
                    val uploadButtonText = when (currentState) {
                        SnapshotUploadState.EncodingAndQuoting -> stringResource(R.string.snapshot_preview_quoting)

                        SnapshotUploadState.Uploading -> stringResource(R.string.phototools_action_uploading)

                        is SnapshotUploadState.Quoted -> if (currentState.quote.uploadPrice > 0) {
                            stringResource(R.string.snapshot_preview_confirm_upload_fee, currentState.quote.uploadPrice)
                        } else {
                            stringResource(R.string.snapshot_preview_confirm_upload_free)
                        }

                        else -> stringResource(R.string.snapshot_preview_upload_sl)
                    }
                    val uploadButtonEnabled = hasUploadCap &&
                        hasValidBitmap &&
                        !retaking &&
                        !isUploadingOrQuoting &&
                        !sharingSnapshot

                    ThemedButton(
                        onClick = {
                            val bmp = rawBitmap ?: return@ThemedButton
                            if (bmp.isRecycled || !hasUploadCap || isUploadingOrQuoting) return@ThemedButton
                            val unknownError = ctx.getString(R.string.phototools_error_unknown)
                            when (val st = uploadState) {
                                is SnapshotUploadState.Quoted -> {
                                    // Explicit second tap: confirm upload and charge quoted fee.
                                    uploadState = SnapshotUploadState.Uploading
                                    inlineStatus = null
                                    inlineStatusIsError = false
                                    activeUploadJob = scope.launch {
                                        val next = confirmSnapshotUpload(
                                            quoted = st,
                                            confirmUpload = { q, bytes -> host.session.confirmAssetUpload(q, bytes) },
                                            unknownError = unknownError,
                                        )
                                        uploadState = next
                                        when (next) {
                                            is SnapshotUploadState.Uploaded -> {
                                                val shortId = next.result.assetId.toString().take(8)
                                                val msg = ctx.getString(
                                                    R.string.snapshot_preview_uploaded_banner,
                                                    photoAlbumName,
                                                    shortId,
                                                )
                                                performHaptic(HapticEffect.CONFIRM)
                                                inlineStatus = msg
                                                inlineStatusIsError = false
                                                onStatusMessage(msg)
                                            }

                                            is SnapshotUploadState.Failed -> {
                                                val msg = ctx.getString(
                                                    R.string.phototools_status_upload_failed,
                                                    next.message,
                                                )
                                                performHaptic(HapticEffect.REJECT)
                                                inlineStatus = msg
                                                inlineStatusIsError = true
                                                onStatusMessage(msg)
                                            }

                                            else -> Unit
                                        }
                                    }
                                }

                                else -> {
                                    // Step 1: encode .j2c on Dispatchers.Default and request server quote (L$0 charged).
                                    uploadState = SnapshotUploadState.EncodingAndQuoting
                                    inlineStatus = null
                                    inlineStatusIsError = false
                                    activeUploadJob = scope.launch {
                                        val next = requestSnapshotQuoteAndEncode(
                                            name = snapshotName,
                                            description = snapshotDescription,
                                            encodeJ2k = {
                                                val uploadSource = if (showPostcardBadge && !is360Panorama) {
                                                    val framed = SnapshotCapture.frameBitmap(
                                                        source = bmp,
                                                        resolution = effectiveResolution,
                                                        framingMode = framingMode,
                                                        deviceTier = deviceTier,
                                                        customSize = effectiveCustomSize,
                                                    )
                                                    val badged = SnapshotCapture.applyPostcardBadge(framed, snapshotMetadata)
                                                    if (badged !== framed && framed !== bmp && !framed.isRecycled) {
                                                        framed.recycle()
                                                    }
                                                    badged
                                                } else {
                                                    bmp
                                                }
                                                try {
                                                    SnapshotCapture.encodeBitmapToJ2c(
                                                        bitmap = uploadSource,
                                                        resolution = if (uploadSource !== bmp) SnapshotResolution.NATIVE else effectiveResolution,
                                                        framingMode = framingMode,
                                                        deviceTier = deviceTier,
                                                        customSize = if (uploadSource !== bmp) null else effectiveCustomSize,
                                                    )
                                                } finally {
                                                    if (uploadSource !== bmp && !uploadSource.isRecycled) {
                                                        uploadSource.recycle()
                                                    }
                                                }
                                            },
                                            requestQuote = { cleanName, cleanDesc ->
                                                if (quoteProviderOverride != null) {
                                                    quoteProviderOverride(cleanName, cleanDesc)
                                                } else {
                                                    host.session.requestSnapshotUploadQuote(
                                                        name = cleanName,
                                                        description = cleanDesc,
                                                    )
                                                }
                                            },
                                            unknownError = unknownError,
                                        )
                                        uploadState = next
                                        if (next is SnapshotUploadState.Failed) {
                                            val msg = ctx.getString(
                                                R.string.phototools_status_upload_failed,
                                                next.message,
                                            )
                                            performHaptic(HapticEffect.REJECT)
                                            inlineStatus = msg
                                            inlineStatusIsError = true
                                            onStatusMessage(msg)
                                        }
                                    }
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("snapshot_preview_upload_action"),
                        variant = ThemedButtonVariant.PRIMARY,
                        enabled = uploadButtonEnabled,
                    ) {
                        Text(
                            text = uploadButtonText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SnapshotPreviewHeader(
    sheetTitle: String,
    headerFocusRequester: androidx.compose.ui.focus.FocusRequester,
    retakeEnabled: Boolean,
    canDismiss: Boolean,
    onRetake: () -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = sheetTitle,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
            color = cs.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .linkpointFocusableHeader(headerFocusRequester),
        )
        ThemedButton(
            onClick = onRetake,
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("snapshot_preview_retake"),
            variant = ThemedButtonVariant.TONAL,
            enabled = retakeEnabled,
            contentPadding = PaddingValues(
                horizontal = 14.dp,
                vertical = LocalLinkpointLook.current.densityTokens.controlVerticalPadding,
            ),
        ) {
            Icon(
                imageVector = Icons.Filled.Refresh,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = cs.primary,
            )
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.snapshot_preview_retake))
        }
        ThemedIconButton(
            onClick = onDismiss,
            enabled = canDismiss,
            modifier = Modifier
                .size(48.dp)
                .testTag("snapshot_preview_close"),
            playInteractionSound = false,
        ) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = stringResource(R.string.snapshot_preview_close_cd),
                tint = cs.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SnapshotPreviewOptionsSection(
    hideHudBeforeCapture: Boolean,
    onHideHudBeforeCaptureChange: (Boolean) -> Unit,
    freezeFrameEnabled: Boolean,
    onFreezeFrameEnabledChange: (Boolean) -> Unit,
    is360Panorama: Boolean,
    showPostcardBadge: Boolean,
    onShowPostcardBadgeChange: (Boolean) -> Unit,
    includeLocationMetadata: Boolean,
    onIncludeLocationMetadataChange: (Boolean) -> Unit,
    includePhotographerAttribution: Boolean,
    onIncludePhotographerAttributionChange: (Boolean) -> Unit,
    retaking: Boolean,
    isUploadingOrQuoting: Boolean,
    savingToDevice: Boolean,
    sharingSnapshot: Boolean,
) {
    // Hide HUD before capture toggle
    ThemedSwitchRow(
        title = stringResource(R.string.snapshot_preview_hide_hud_label),
        checked = hideHudBeforeCapture,
        onCheckedChange = onHideHudBeforeCaptureChange,
        modifier = Modifier.testTag("snapshot_preview_hide_hud_toggle"),
        summary = stringResource(R.string.snapshot_preview_hide_hud_summary),
        enabled = !retaking && !isUploadingOrQuoting,
    )

    // Freeze Frame toggle (Firestorm / SL Viewer Freeze Frame parity)
    ThemedSwitchRow(
        title = stringResource(R.string.snapshot_preview_freeze_frame_label),
        checked = freezeFrameEnabled,
        onCheckedChange = onFreezeFrameEnabledChange,
        modifier = Modifier.testTag("snapshot_preview_freeze_frame_toggle"),
        summary = stringResource(R.string.snapshot_preview_freeze_frame_summary),
        enabled = !retaking && !isUploadingOrQuoting,
    )

    // Postcard attribution footer toggle (2D snapshots)
    if (!is360Panorama) {
        ThemedSwitchRow(
            title = stringResource(R.string.snapshot_preview_postcard_label),
            checked = showPostcardBadge,
            onCheckedChange = onShowPostcardBadgeChange,
            modifier = Modifier.testTag("snapshot_preview_postcard_toggle"),
            summary = stringResource(R.string.snapshot_preview_postcard_summary),
            enabled = !retaking && !isUploadingOrQuoting && !savingToDevice && !sharingSnapshot,
        )
    }

    // Privacy toggle: include region, parcel, and SLURL in metadata & share caption
    ThemedSwitchRow(
        title = stringResource(R.string.snapshot_preview_include_location_label),
        checked = includeLocationMetadata,
        onCheckedChange = onIncludeLocationMetadataChange,
        modifier = Modifier.testTag("snapshot_preview_include_location_toggle"),
        summary = stringResource(R.string.snapshot_preview_include_location_summary),
        enabled = !retaking && !savingToDevice && !sharingSnapshot,
    )

    // Opt-in photographer name attribution
    ThemedSwitchRow(
        title = stringResource(R.string.snapshot_preview_include_photographer_label),
        checked = includePhotographerAttribution,
        onCheckedChange = onIncludePhotographerAttributionChange,
        modifier = Modifier.testTag("snapshot_preview_include_photographer_toggle"),
        summary = stringResource(R.string.snapshot_preview_include_photographer_summary),
        enabled = !retaking && !savingToDevice && !sharingSnapshot,
    )
}

@Composable
private fun SnapshotPreviewResolutionAndFormatSection(
    host: ViewerHost,
    deviceTier: app.linkpoint.core.DeviceTier,
    allowedResolutions: List<SnapshotResolution>,
    effectiveResolution: SnapshotResolution,
    effectiveCustomSize: CustomSnapshotSize,
    is360Panorama: Boolean,
    isUploadingOrQuoting: Boolean,
    allowedFormats: List<SnapshotFormat>,
    effectiveFormat: SnapshotFormat,
    savingToDevice: Boolean,
    transparentCutoutActive: Boolean,
    stickerWebpActive: Boolean,
    onSelectResolution: (SnapshotResolution) -> Unit,
    onCustomSnapshotSizeChange: (CustomSnapshotSize) -> Unit,
    onSelectFormat: (SnapshotFormat) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ThemedFlowActionRow(
            modifier = Modifier.selectableGroup(),
            horizontalSpacing = 6.dp,
        ) {
            allowedResolutions.forEach { res ->
                ThemedChip(
                    onClick = {
                        if (effectiveResolution != res) {
                            onSelectResolution(res)
                        }
                    },
                    label = { Text(stringResource(res.labelRes)) },
                    modifier = Modifier.testTag("snapshot_preview_res_${res.name.lowercase()}"),
                    selected = effectiveResolution == res,
                    enabled = !isUploadingOrQuoting && !stickerWebpActive,
                )
            }
        }
        if (effectiveResolution == SnapshotResolution.CUSTOM && !is360Panorama) {
            CustomSnapshotDimensionsRow(
                customSize = effectiveCustomSize,
                deviceTier = deviceTier,
                enabled = !isUploadingOrQuoting && !stickerWebpActive,
                onCustomSizeChange = onCustomSnapshotSizeChange,
                testTagPrefix = "snapshot_preview",
                host = host,
            )
        }
        SnapshotPreviewFormatChips(
            allowedFormats = allowedFormats,
            effectiveFormat = effectiveFormat,
            savingToDevice = savingToDevice,
            transparentCutoutActive = transparentCutoutActive,
            stickerWebpActive = stickerWebpActive,
            onSelectFormat = onSelectFormat,
        )
    }
}

@Composable
private fun SnapshotPreviewMetadataFieldsSection(
    host: ViewerHost,
    snapshotName: String,
    snapshotDescription: String,
    enabled: Boolean,
    onSnapshotNameChange: (String) -> Unit,
    onSnapshotDescriptionChange: (String) -> Unit,
) {
    ThemedTextField(
        value = snapshotName,
        onValueChange = onSnapshotNameChange,
        modifier = Modifier
            .fillMaxWidth()
            .worldTextInputFocus(host.worldInput)
            .testTag("snapshot_preview_name"),
        enabled = enabled,
        label = { Text(stringResource(R.string.snapshot_preview_name_label)) },
        supportingText = { Text("${snapshotName.length}/$SNAPSHOT_MAX_NAME_LENGTH") },
        singleLine = true,
    )

    ThemedTextField(
        value = snapshotDescription,
        onValueChange = onSnapshotDescriptionChange,
        modifier = Modifier
            .fillMaxWidth()
            .worldTextInputFocus(host.worldInput)
            .testTag("snapshot_preview_description"),
        enabled = enabled,
        label = { Text(stringResource(R.string.snapshot_preview_description_label)) },
        supportingText = { Text("${snapshotDescription.length}/$SNAPSHOT_MAX_DESCRIPTION_LENGTH") },
        singleLine = true,
    )
}

@Composable
private fun SnapshotPreviewFormatChips(
    allowedFormats: List<SnapshotFormat>,
    effectiveFormat: SnapshotFormat,
    savingToDevice: Boolean,
    transparentCutoutActive: Boolean = false,
    stickerWebpActive: Boolean = false,
    onSelectFormat: (SnapshotFormat) -> Unit,
) {
    ThemedFlowActionRow(
        modifier = Modifier.selectableGroup(),
        horizontalSpacing = 6.dp,
    ) {
        allowedFormats.forEach { fmt ->
            val compatibleWithCutout = !transparentCutoutActive || fmt == SnapshotFormat.PNG
            ThemedChip(
                onClick = { onSelectFormat(fmt) },
                label = { Text(stringResource(fmt.labelRes)) },
                modifier = Modifier.testTag("snapshot_preview_fmt_${fmt.name.lowercase()}"),
                selected = !stickerWebpActive && effectiveFormat == fmt,
                enabled = !savingToDevice && compatibleWithCutout && !stickerWebpActive,
            )
        }
    }
}

@Composable
private fun SnapshotPreviewCutoutSection(
    transparentCutoutEnabled: Boolean,
    onTransparentCutoutEnabledChange: (Boolean) -> Unit,
    exportStickerWebp: Boolean,
    onExportStickerWebpChange: (Boolean) -> Unit,
    tolerance: Float,
    onToleranceChange: (Float) -> Unit,
    enabled: Boolean,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("snapshot_preview_cutout_section"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ThemedSwitchRow(
            title = stringResource(R.string.snapshot_preview_cutout_label),
            checked = transparentCutoutEnabled,
            onCheckedChange = onTransparentCutoutEnabledChange,
            modifier = Modifier.testTag("snapshot_preview_cutout_toggle"),
            summary = stringResource(R.string.snapshot_preview_cutout_summary),
            enabled = enabled,
        )
        if (transparentCutoutEnabled) {
            ThemedSwitchRow(
                title = stringResource(R.string.snapshot_preview_sticker_webp_label),
                checked = exportStickerWebp,
                onCheckedChange = onExportStickerWebpChange,
                modifier = Modifier.testTag("snapshot_preview_sticker_webp_toggle"),
                summary = stringResource(R.string.snapshot_preview_sticker_webp_summary),
                enabled = enabled,
            )
            ThemedLabeledSlider(
                label = stringResource(R.string.snapshot_preview_cutout_tolerance_label),
                value = tolerance,
                onValueChange = onToleranceChange,
                valueRange = SnapshotCapture.MIN_CHROMA_KEY_TOLERANCE..SnapshotCapture.MAX_CHROMA_KEY_TOLERANCE,
                enabled = enabled,
                summary = stringResource(R.string.snapshot_preview_cutout_tolerance_summary),
                defaultValue = SnapshotCapture.DEFAULT_CHROMA_KEY_TOLERANCE,
                sliderModifier = Modifier.testTag("snapshot_preview_cutout_tolerance_slider"),
            )
        }
    }
}

@Composable
private fun SnapshotPreviewFeeAndStatusSection(
    photoAlbumName: String,
    uploadState: SnapshotUploadState,
    hasUploadCap: Boolean,
    isConnected: Boolean,
    inlineStatus: String?,
    inlineStatusIsError: Boolean,
) {
    val cs = MaterialTheme.colorScheme
    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.35f))
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.snapshot_preview_destination, photoAlbumName),
            style = MaterialTheme.typography.bodyMedium,
            color = cs.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        val feeText = when (uploadState) {
            is SnapshotUploadState.Quoted -> if (uploadState.quote.uploadPrice > 0) {
                stringResource(R.string.snapshot_preview_fee_quoted, uploadState.quote.uploadPrice)
            } else {
                stringResource(R.string.snapshot_preview_fee_free)
            }

            is SnapshotUploadState.Uploaded -> stringResource(
                R.string.snapshot_preview_fee_paid,
                uploadState.result.uploadPrice,
            )

            else -> stringResource(R.string.snapshot_preview_fee_pending)
        }
        Text(
            text = feeText,
            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
            color = cs.secondary,
            modifier = Modifier.testTag("snapshot_preview_fee"),
        )
    }

    if (!hasUploadCap) {
        Text(
            text = stringResource(
                if (!isConnected) {
                    R.string.snapshot_preview_unavailable_disconnected
                } else {
                    R.string.snapshot_preview_unavailable_region
                },
            ),
            style = MaterialTheme.typography.labelMedium,
            color = cs.error,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("snapshot_preview_upload_unavailable"),
        )
    }

    when (uploadState) {
        SnapshotUploadState.EncodingAndQuoting -> {
            LinkpointLoadingState(
                layout = LinkpointLoadingLayout.Inline,
                label = stringResource(R.string.snapshot_preview_encoding_quote),
                modifier = Modifier.testTag("snapshot_preview_loading"),
            )
        }

        SnapshotUploadState.Uploading -> {
            LinkpointLoadingState(
                layout = LinkpointLoadingLayout.Inline,
                label = stringResource(R.string.snapshot_preview_uploading),
                modifier = Modifier.testTag("snapshot_preview_loading"),
            )
        }

        else -> Unit
    }

    if (!inlineStatus.isNullOrBlank()) {
        val bannerColors = cs.opaqueContainerColors(
            if (inlineStatusIsError) ContainerTone.ERROR else ContainerTone.PRIMARY,
        )
        ThemedSurface(
            role = ThemedSurfaceRole.TILE,
            modifier = Modifier
                .fillMaxWidth()
                .linkpointPoliteStatus()
                .testTag("snapshot_preview_status"),
            containerColor = bannerColors.container,
            contentColor = bannerColors.content,
            useDefaultBorder = false,
        ) {
            Text(
                text = inlineStatus,
                style = MaterialTheme.typography.bodySmall,
                color = bannerColors.content,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun SnapshotPreviewImageCard(
    displayBmp: Bitmap?,
    retaking: Boolean,
    framingMode: SnapshotFramingMode,
    isUploadingOrQuoting: Boolean,
    showMotionBadge: Boolean,
    isAnimatedLoop: Boolean,
    showTransparencyCheckerboard: Boolean,
    j2kW: Int,
    j2kH: Int,
    localW: Int,
    localH: Int,
    formatLabel: String,
    onFramingModeChange: (SnapshotFramingMode) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(MaterialTheme.shapes.medium)
                .background(cs.surfaceContainerLowest)
                .border(1.dp, cs.outlineVariant.copy(alpha = 0.5f), MaterialTheme.shapes.medium),
            contentAlignment = Alignment.Center,
        ) {
            if (showTransparencyCheckerboard) {
                val tileLight = cs.surfaceContainerHighest
                val tileDark = cs.surfaceContainerLowest
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("snapshot_preview_checkerboard"),
                ) {
                    val tilePx = 10.dp.toPx().coerceAtLeast(8f)
                    var row = 0
                    var y = 0f
                    while (y < size.height) {
                        var col = 0
                        var x = 0f
                        while (x < size.width) {
                            drawRect(
                                color = if ((row + col) % 2 == 0) tileLight else tileDark,
                                topLeft = Offset(x, y),
                                size = Size(tilePx, tilePx),
                            )
                            x += tilePx
                            col++
                        }
                        y += tilePx
                        row++
                    }
                }
            }
            if (retaking || displayBmp == null || displayBmp.isRecycled) {
                LinkpointLoadingState(
                    layout = LinkpointLoadingLayout.Inline,
                    label = stringResource(R.string.snapshot_preview_capturing),
                )
            } else {
                Image(
                    bitmap = displayBmp.asImageBitmap(),
                    contentDescription = stringResource(R.string.snapshot_preview_image_cd),
                    contentScale = if (framingMode == SnapshotFramingMode.CROP) {
                        ContentScale.Crop
                    } else {
                        ContentScale.Fit
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("snapshot_preview_image"),
                )
            }

            if (showMotionBadge) {
                SnapshotPreviewMotionBadge(
                    isAnimatedLoop = isAnimatedLoop,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp),
                )
            }

            // Segmented Crop / Fit toggle in bottom-right corner
            val segShape = LocalLinkpointLook.current.segShape
            Row(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp)
                    .clip(segShape)
                    .background(cs.surfaceContainerLowest.copy(alpha = 0.88f))
                    .border(1.dp, cs.outlineVariant.copy(alpha = 0.5f), segShape)
                    .padding(2.dp)
                    .selectableGroup(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SnapshotFramingMode.entries.forEach { mode ->
                    val selected = framingMode == mode
                    Box(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .themedEnabledState(!isUploadingOrQuoting)
                            .clip(segShape)
                            .background(
                                if (selected) cs.primaryContainer else Color.Transparent,
                            )
                            .audioSelectable(
                                selected = selected,
                                enabled = !isUploadingOrQuoting,
                                role = Role.RadioButton,
                                onClick = { onFramingModeChange(mode) },
                            )
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                            .testTag("snapshot_preview_frame_${mode.name.lowercase()}"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(mode.labelRes),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (selected) cs.onPrimaryContainer else cs.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        Text(
            text = stringResource(
                R.string.snapshot_preview_dimensions_summary,
                j2kW,
                j2kH,
                localW,
                localH,
                formatLabel,
            ),
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            color = cs.onSurfaceVariant,
            modifier = Modifier
                .padding(horizontal = 2.dp)
                .testTag("snapshot_preview_resolution_caption"),
        )
    }
}

@Composable
private fun SnapshotPreviewMotionBadge(
    isAnimatedLoop: Boolean,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val shape = LocalLinkpointLook.current.segShape
    Box(
        modifier = modifier
            .clip(shape)
            .background(cs.opaqueContainerColors(ContainerTone.PRIMARY).container)
            .border(1.dp, cs.outlineVariant.copy(alpha = 0.5f), shape)
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .testTag("snapshot_preview_motion_badge"),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(
                if (isAnimatedLoop) {
                    R.string.snapshot_preview_loop_badge
                } else {
                    R.string.snapshot_preview_motion_badge
                },
            ),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = cs.onPrimaryContainer,
        )
    }
}

@Composable
private fun SnapshotPreviewMotionSection(
    includeMotionPhoto: Boolean,
    onIncludeMotionPhotoChange: (Boolean) -> Unit,
    exportAnimatedWebp: Boolean,
    onExportAnimatedWebpChange: (Boolean) -> Unit,
    effectiveFormat: SnapshotFormat,
    enabled: Boolean,
) {
    ThemedSwitchRow(
        title = stringResource(R.string.snapshot_preview_motion_photo_label),
        checked = includeMotionPhoto && !exportAnimatedWebp && effectiveFormat != SnapshotFormat.PNG,
        onCheckedChange = onIncludeMotionPhotoChange,
        modifier = Modifier.testTag("snapshot_preview_motion_photo_toggle"),
        summary = stringResource(R.string.snapshot_preview_motion_photo_summary),
        enabled = enabled && !exportAnimatedWebp && effectiveFormat != SnapshotFormat.PNG,
    )

    ThemedSwitchRow(
        title = stringResource(R.string.snapshot_preview_animated_webp_label),
        checked = exportAnimatedWebp,
        onCheckedChange = onExportAnimatedWebpChange,
        modifier = Modifier.testTag("snapshot_preview_animated_webp_toggle"),
        summary = stringResource(R.string.snapshot_preview_animated_webp_summary),
        enabled = enabled,
    )
}

private suspend fun buildSnapshotPreviewBitmap(
    src: Bitmap?,
    effectiveResolution: SnapshotResolution,
    effectiveCustomSize: CustomSnapshotSize,
    framingMode: SnapshotFramingMode,
    showPostcardBadge: Boolean,
    snapshotMetadata: SnapshotMetadata,
    is360Panorama: Boolean,
    deviceTier: app.linkpoint.core.DeviceTier,
    chromaKeyConfig: ChromaKeyConfig?,
    stickerWebp: Boolean,
    previewRenderObserver: SnapshotPreviewRenderObserver?,
): Bitmap? {
    if (src == null || src.isRecycled) return null
    return withContext(Dispatchers.Default) {
        if (src.isRecycled) {
            null
        } else {
            val transparent = chromaKeyConfig != null && !is360Panorama
            val framed = when {
                is360Panorama -> src

                stickerWebp -> {
                    previewRenderObserver?.onFrameBitmap()
                    SnapshotCapture.frameBitmapToDimensions(
                        source = src,
                        targetWidth = SnapshotCapture.STICKER_MAX_DIMENSION,
                        targetHeight = SnapshotCapture.STICKER_MAX_DIMENSION,
                        framingMode = framingMode,
                        transparentLetterbox = transparent,
                    )
                }

                else -> {
                    previewRenderObserver?.onFrameBitmap()
                    SnapshotCapture.frameBitmap(
                        source = src,
                        resolution = effectiveResolution,
                        framingMode = framingMode,
                        deviceTier = deviceTier,
                        customSize = effectiveCustomSize,
                        transparentLetterbox = transparent,
                    )
                }
            }
            val keyed = if (chromaKeyConfig != null && !is360Panorama) {
                val out = SnapshotCapture.applyChromaKeyCutout(framed, chromaKeyConfig)
                if (out !== framed && framed !== src && !framed.isRecycled) {
                    framed.recycle()
                }
                out
            } else {
                framed
            }
            if (showPostcardBadge && !is360Panorama && !stickerWebp) {
                previewRenderObserver?.onApplyPostcardBadge(snapshotMetadata)
                val badged = SnapshotCapture.applyPostcardBadge(keyed, snapshotMetadata)
                if (badged !== keyed && keyed !== src && !keyed.isRecycled) {
                    keyed.recycle()
                }
                badged
            } else {
                keyed
            }
        }
    }
}

private suspend fun saveSnapshotPreviewToDevice(
    context: android.content.Context,
    bitmap: Bitmap,
    format: SnapshotFormat,
    resolution: SnapshotResolution,
    customSize: CustomSnapshotSize,
    framingMode: SnapshotFramingMode,
    fileNamePrefix: String,
    metadata: SnapshotMetadata,
    includePostcardBadge: Boolean,
    is360Panorama: Boolean,
    deviceTier: app.linkpoint.core.DeviceTier,
    batterySaverEnabled: Boolean,
    severeThermalActive: Boolean,
    motionReplayClip: ReplayMicroVideoClip?,
    exportAnimatedWebp: Boolean,
    animatedWebpClip: ReplayMicroVideoClip?,
    animatedWebpExporter: (suspend (ReplayMicroVideoClip, Bitmap?) -> ByteArray?)?,
    chromaKeyConfig: ChromaKeyConfig? = null,
    exportStickerWebp: Boolean = false,
    journalStore: app.linkpoint.viewer.data.SnapshotJournalStore? = null,
    accountScope: String? = null,
): String? {
    if (exportStickerWebp) {
        return SnapshotCapture.saveStickerWebpToDevice(
            context = context,
            bitmap = bitmap,
            framingMode = framingMode,
            chromaKeyConfig = chromaKeyConfig,
            fileNamePrefix = fileNamePrefix,
        )
    }
    if (exportAnimatedWebp && animatedWebpClip != null) {
        val webpBytes = if (animatedWebpExporter != null) {
            animatedWebpExporter(animatedWebpClip, bitmap)
        } else {
            AnimatedWebpEncoder.exportFromReplayMp4(
                mp4Bytes = animatedWebpClip.mp4Bytes,
                cacheDir = context.cacheDir,
                fallbackBitmap = bitmap,
            )
        } ?: return null
        return SnapshotCapture.saveAnimatedWebpToDevice(
            context = context,
            webpBytes = webpBytes,
            fileNamePrefix = fileNamePrefix,
        )
    }
    return SnapshotCapture.saveBitmapToDevice(
        context = context,
        bitmap = bitmap,
        format = format,
        resolution = resolution,
        framingMode = framingMode,
        fileNamePrefix = fileNamePrefix,
        metadata = metadata,
        includePostcardBadge = includePostcardBadge,
        is360Panorama = is360Panorama,
        deviceTier = deviceTier,
        batterySaverEnabled = batterySaverEnabled,
        motionPhotoClip = motionReplayClip,
        severeThermalActive = severeThermalActive,
        customSize = customSize,
        chromaKeyConfig = chromaKeyConfig,
        journalStore = journalStore,
        accountScope = accountScope,
    )
}

private suspend fun prepareSnapshotPreviewForShare(
    context: android.content.Context,
    bitmap: Bitmap,
    format: SnapshotFormat,
    resolution: SnapshotResolution,
    customSize: CustomSnapshotSize,
    framingMode: SnapshotFramingMode,
    fileNamePrefix: String,
    metadata: SnapshotMetadata,
    includePostcardBadge: Boolean,
    is360Panorama: Boolean,
    deviceTier: app.linkpoint.core.DeviceTier,
    batterySaverEnabled: Boolean,
    severeThermalActive: Boolean,
    motionReplayClip: ReplayMicroVideoClip?,
    exportAnimatedWebp: Boolean,
    animatedWebpClip: ReplayMicroVideoClip?,
    animatedWebpExporter: (suspend (ReplayMicroVideoClip, Bitmap?) -> ByteArray?)?,
    chromaKeyConfig: ChromaKeyConfig? = null,
    exportStickerWebp: Boolean = false,
): app.linkpoint.viewer.world.PreparedShareSnapshot? {
    if (exportStickerWebp) {
        return SnapshotCapture.prepareShareStickerWebpFile(
            context = context,
            bitmap = bitmap,
            framingMode = framingMode,
            chromaKeyConfig = chromaKeyConfig,
            fileNamePrefix = fileNamePrefix,
            metadata = metadata,
        )
    }
    if (exportAnimatedWebp && animatedWebpClip != null) {
        val webpBytes = if (animatedWebpExporter != null) {
            animatedWebpExporter(animatedWebpClip, bitmap)
        } else {
            AnimatedWebpEncoder.exportFromReplayMp4(
                mp4Bytes = animatedWebpClip.mp4Bytes,
                cacheDir = context.cacheDir,
                fallbackBitmap = bitmap,
            )
        } ?: return null
        return SnapshotCapture.prepareShareAnimatedWebpFile(
            context = context,
            webpBytes = webpBytes,
            fileNamePrefix = fileNamePrefix,
            metadata = metadata,
        )
    }
    return SnapshotCapture.prepareShareSnapshotFile(
        context = context,
        bitmap = bitmap,
        format = format,
        resolution = resolution,
        framingMode = framingMode,
        fileNamePrefix = fileNamePrefix,
        metadata = metadata,
        includePostcardBadge = includePostcardBadge,
        is360Panorama = is360Panorama,
        deviceTier = deviceTier,
        batterySaverEnabled = batterySaverEnabled,
        motionPhotoClip = motionReplayClip,
        severeThermalActive = severeThermalActive,
        customSize = customSize,
        chromaKeyConfig = chromaKeyConfig,
    )
}
