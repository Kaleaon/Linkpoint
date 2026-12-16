package app.linkpoint.viewer.ui

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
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
import androidx.compose.ui.draw.clip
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
import app.linkpoint.core.model.AssetUploadQuote
import app.linkpoint.core.model.AssetUploadResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.ui.components.AccessibleModalOverlayHost
import app.linkpoint.viewer.ui.components.HapticEffect
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.accessibleOverlayPane
import app.linkpoint.viewer.ui.components.linkpointFocusableHeader
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.rememberHapticPerformer
import app.linkpoint.viewer.ui.components.worldTextInputFocus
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
    is360Panorama: Boolean = false,
    onStatusMessage: (String) -> Unit = {},
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val performHaptic = rememberHapticPerformer()

    val connState by host.session.state.collectAsState()
    val caps by host.session.capabilities.collectAsState()
    val inventory by host.session.inventory.collectAsState()
    val currentRegion by host.session.region.collectAsState()
    val currentParcel by host.session.parcel.collectAsState()
    val agentPos by host.session.agentPosition.collectAsState()
    val deviceTier by host.deviceTierState.collectAsState()
    val allowedResolutions = remember(deviceTier) {
        SnapshotCapture.allowedResolutions(deviceTier)
    }
    val effectiveResolution = remember(selectedResolution, deviceTier) {
        SnapshotCapture.clampResolutionForTier(selectedResolution, deviceTier)
    }

    val isConnected = connState == ConnectionState.CONNECTED
    val hasUploadCap = isConnected && !caps["NewFileAgentInventory"].isNullOrBlank()
    val defaultPhotoAlbumLabel = stringResource(R.string.snapshot_preview_default_folder)
    val photoAlbumName = remember(inventory.folders, defaultPhotoAlbumLabel) {
        inventory.folders.values.firstOrNull { it.typeDefault == PHOTO_ALBUM_TYPE_DEFAULT }?.name
            ?.takeIf { it.isNotBlank() }
            ?: defaultPhotoAlbumLabel
    }

    var framingMode by remember { mutableStateOf(SnapshotFramingMode.CROP) }
    var snapshotName by remember { mutableStateOf(SnapshotCapture.defaultSnapshotName()) }
    var snapshotDescription by remember { mutableStateOf("") }
    var showPostcardBadge by remember { mutableStateOf(false) }
    var includeLocationMetadata by remember { mutableStateOf(true) }
    var includePhotographerAttribution by remember { mutableStateOf(false) }
    var uploadState by remember { mutableStateOf<SnapshotUploadState>(SnapshotUploadState.Idle) }
    var savingToDevice by remember { mutableStateOf(false) }
    var sharingSnapshot by remember { mutableStateOf(false) }
    var inlineStatus by remember { mutableStateOf<String?>(null) }
    var inlineStatusIsError by remember { mutableStateOf(false) }
    var activeUploadJob by remember { mutableStateOf<Job?>(null) }

    val snapshotMetadata = remember(
        currentRegion?.name,
        currentParcel?.name,
        agentPos,
        host.session.selfName,
        snapshotDescription,
        includeLocationMetadata,
        includePhotographerAttribution,
    ) {
        SnapshotMetadata(
            regionName = currentRegion?.name,
            parcelName = currentParcel?.name,
            x = agentPos?.x?.roundToInt(),
            y = agentPos?.y?.roundToInt(),
            z = agentPos?.z?.roundToInt(),
            photographerName = host.session.selfName,
            description = snapshotDescription,
            includeLocation = includeLocationMetadata,
            includePhotographer = includePhotographerAttribution,
        )
    }

    // Derived framed preview bitmap computed off the main thread whenever rawBitmap, preset, framing, or postcard changes.
    var framedPreviewBitmap by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(rawBitmap, effectiveResolution, framingMode, showPostcardBadge, snapshotMetadata, is360Panorama, deviceTier) {
        val src = rawBitmap
        if (src == null || src.isRecycled) {
            framedPreviewBitmap = null
            return@LaunchedEffect
        }
        val next = withContext(Dispatchers.Default) {
            if (src.isRecycled) {
                null
            } else {
                val framed = if (is360Panorama) {
                    src
                } else {
                    SnapshotCapture.frameBitmap(src, effectiveResolution, framingMode, deviceTier)
                }
                if (showPostcardBadge && !is360Panorama) {
                    val badged = SnapshotCapture.applyPostcardBadge(framed, snapshotMetadata)
                    if (badged !== framed && framed !== src && !framed.isRecycled) {
                        framed.recycle()
                    }
                    badged
                } else {
                    framed
                }
            }
        }
        framedPreviewBitmap = next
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
    val (j2kW, j2kH) = remember(srcW, srcH, effectiveResolution, deviceTier) {
        SnapshotCapture.computeJ2kUploadDimensions(srcW, srcH, effectiveResolution, deviceTier = deviceTier)
    }
    val (localW, localH) = remember(srcW, srcH, effectiveResolution, deviceTier) {
        SnapshotCapture.computeTargetDimensions(srcW, srcH, effectiveResolution, deviceTier = deviceTier)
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
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .accessibleOverlayPane(sheetTitle)
                .testTag("snapshot_preview_sheet"),
            shape = LocalLinkpointLayout.current.topSheetShape(),
            color = cs.surfaceContainer.copy(alpha = 0.96f),
            border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
            shadowElevation = 16.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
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
                            .clip(CircleShape)
                            .background(cs.outlineVariant.copy(alpha = 0.8f)),
                    )
                }

                // Header: title + Retake + Close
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
                        onClick = {
                            invalidateQuote()
                            inlineStatus = null
                            inlineStatusIsError = false
                            onRetake()
                        },
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("snapshot_preview_retake"),
                        variant = ThemedButtonVariant.TONAL,
                        enabled = !retaking && !isUploadingOrQuoting && !savingToDevice,
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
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
                        onClick = dismissOverlay,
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

                // 1. Framed Preview Image + Crop/Fit corner toggle + resolution caption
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
                        val displayBmp = framedPreviewBitmap ?: rawBitmap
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

                        // Segmented Crop / Fit toggle in bottom-right corner
                        Row(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(8.dp)
                                .clip(CircleShape)
                                .background(cs.surfaceContainerLowest.copy(alpha = 0.88f))
                                .border(1.dp, cs.outlineVariant.copy(alpha = 0.5f), CircleShape)
                                .padding(2.dp)
                                .selectableGroup(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SnapshotFramingMode.entries.forEach { mode ->
                                val selected = framingMode == mode
                                Box(
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .clip(CircleShape)
                                        .background(
                                            if (selected) cs.primaryContainer else Color.Transparent,
                                        )
                                        .selectable(
                                            selected = selected,
                                            enabled = !isUploadingOrQuoting,
                                            role = Role.RadioButton,
                                            onClick = {
                                                if (framingMode != mode) {
                                                    framingMode = mode
                                                    invalidateQuote()
                                                }
                                            },
                                        )
                                        .padding(horizontal = 12.dp, vertical = 6.dp)
                                        .testTag("snapshot_preview_frame_${mode.name.lowercase()}"),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = mode.label,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (selected) cs.onPrimaryContainer else cs.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }

                    Text(
                        text = "$j2kW × $j2kH · JPEG2000 (SL)  ·  $localW × $localH · ${selectedFormat.label}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = cs.onSurfaceVariant,
                        modifier = Modifier
                            .padding(horizontal = 2.dp)
                            .testTag("snapshot_preview_resolution_caption"),
                    )
                }

                // 2. Resolution Preset & Local Format Chips
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        allowedResolutions.forEach { res ->
                            ThemedChip(
                                onClick = {
                                    if (effectiveResolution != res) {
                                        onSelectResolution(res)
                                        invalidateQuote()
                                    }
                                },
                                label = { Text(res.label) },
                                modifier = Modifier.testTag("snapshot_preview_res_${res.name.lowercase()}"),
                                selected = effectiveResolution == res,
                                enabled = !isUploadingOrQuoting,
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        SnapshotFormat.entries.forEach { fmt ->
                            ThemedChip(
                                onClick = { onSelectFormat(fmt) },
                                label = { Text(fmt.label) },
                                modifier = Modifier.testTag("snapshot_preview_fmt_${fmt.name.lowercase()}"),
                                selected = selectedFormat == fmt,
                                enabled = !savingToDevice,
                            )
                        }
                    }
                }

                // 3. Snapshot Name & Description Inputs
                ThemedTextField(
                    value = snapshotName,
                    onValueChange = { updated ->
                        val sanitized = sanitizeSnapshotName(updated)
                        if (sanitized != snapshotName) {
                            snapshotName = sanitized
                            invalidateQuote()
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .worldTextInputFocus(host.worldInput)
                        .testTag("snapshot_preview_name"),
                    enabled = !isUploadingOrQuoting,
                    label = { Text(stringResource(R.string.snapshot_preview_name_label)) },
                    supportingText = { Text("${snapshotName.length}/$SNAPSHOT_MAX_NAME_LENGTH") },
                    singleLine = true,
                )

                ThemedTextField(
                    value = snapshotDescription,
                    onValueChange = { updated ->
                        val sanitized = sanitizeSnapshotDescription(updated)
                        if (sanitized != snapshotDescription) {
                            snapshotDescription = sanitized
                            invalidateQuote()
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .worldTextInputFocus(host.worldInput)
                        .testTag("snapshot_preview_description"),
                    enabled = !isUploadingOrQuoting,
                    label = { Text(stringResource(R.string.snapshot_preview_description_label)) },
                    supportingText = { Text("${snapshotDescription.length}/$SNAPSHOT_MAX_DESCRIPTION_LENGTH") },
                    singleLine = true,
                )

                // Hide HUD before capture toggle (Firestorm Freeze Frame parity)
                ThemedSwitchRow(
                    title = stringResource(R.string.snapshot_preview_hide_hud_label),
                    checked = hideHudBeforeCapture,
                    onCheckedChange = onHideHudBeforeCaptureChange,
                    modifier = Modifier.testTag("snapshot_preview_hide_hud_toggle"),
                    summary = stringResource(R.string.snapshot_preview_hide_hud_summary),
                    enabled = !retaking && !isUploadingOrQuoting,
                )

                // Postcard attribution footer toggle (2D snapshots)
                if (!is360Panorama) {
                    ThemedSwitchRow(
                        title = stringResource(R.string.snapshot_preview_postcard_label),
                        checked = showPostcardBadge,
                        onCheckedChange = { enabled ->
                            showPostcardBadge = enabled
                            invalidateQuote()
                        },
                        modifier = Modifier.testTag("snapshot_preview_postcard_toggle"),
                        summary = stringResource(R.string.snapshot_preview_postcard_summary),
                        enabled = !retaking && !isUploadingOrQuoting && !savingToDevice && !sharingSnapshot,
                    )
                }

                // Privacy toggle: include region, parcel, and SLURL in metadata & share caption
                ThemedSwitchRow(
                    title = stringResource(R.string.snapshot_preview_include_location_label),
                    checked = includeLocationMetadata,
                    onCheckedChange = { includeLocationMetadata = it },
                    modifier = Modifier.testTag("snapshot_preview_include_location_toggle"),
                    summary = stringResource(R.string.snapshot_preview_include_location_summary),
                    enabled = !retaking && !savingToDevice && !sharingSnapshot,
                )

                // Opt-in photographer name attribution
                ThemedSwitchRow(
                    title = stringResource(R.string.snapshot_preview_include_photographer_label),
                    checked = includePhotographerAttribution,
                    onCheckedChange = { includePhotographerAttribution = it },
                    modifier = Modifier.testTag("snapshot_preview_include_photographer_toggle"),
                    summary = stringResource(R.string.snapshot_preview_include_photographer_summary),
                    enabled = !retaking && !savingToDevice && !sharingSnapshot,
                )

                // 4. Destination & Fee Metadata Row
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
                    val feeText = when (val st = uploadState) {
                        is SnapshotUploadState.Quoted -> if (st.quote.uploadPrice > 0) {
                            stringResource(R.string.snapshot_preview_fee_quoted, st.quote.uploadPrice)
                        } else {
                            stringResource(R.string.snapshot_preview_fee_free)
                        }

                        is SnapshotUploadState.Uploaded -> stringResource(
                            R.string.snapshot_preview_fee_paid,
                            st.result.uploadPrice,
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

                // Inline progress or status banner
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

                val bannerText = inlineStatus
                if (!bannerText.isNullOrBlank()) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .linkpointPoliteStatus()
                            .testTag("snapshot_preview_status"),
                        shape = MaterialTheme.shapes.small,
                        color = if (inlineStatusIsError) {
                            cs.errorContainer.copy(alpha = 0.7f)
                        } else {
                            cs.primaryContainer.copy(alpha = 0.25f)
                        },
                    ) {
                        Text(
                            text = bannerText,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (inlineStatusIsError) cs.onErrorContainer else cs.onSurface,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }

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
                                        val saved = SnapshotCapture.saveBitmapToDevice(
                                            context = ctx,
                                            bitmap = bmp,
                                            format = selectedFormat,
                                            resolution = effectiveResolution,
                                            framingMode = framingMode,
                                            fileNamePrefix = snapshotName,
                                            metadata = snapshotMetadata,
                                            includePostcardBadge = showPostcardBadge,
                                            is360Panorama = is360Panorama,
                                            deviceTier = deviceTier,
                                        )
                                        if (saved != null) {
                                            val msg = ctx.getString(R.string.phototools_status_saved_2d, saved)
                                            performHaptic(HapticEffect.CONFIRM)
                                            inlineStatus = msg
                                            inlineStatusIsError = false
                                            onStatusMessage(msg)
                                        } else {
                                            val msg = ctx.getString(R.string.phototools_status_snapshot_failed)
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
                            shape = CircleShape,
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
                                        val prepared = SnapshotCapture.prepareShareSnapshotFile(
                                            context = ctx,
                                            bitmap = bmp,
                                            format = selectedFormat,
                                            resolution = effectiveResolution,
                                            framingMode = framingMode,
                                            fileNamePrefix = snapshotName,
                                            metadata = snapshotMetadata,
                                            includePostcardBadge = showPostcardBadge,
                                            is360Panorama = is360Panorama,
                                            deviceTier = deviceTier,
                                        )
                                        if (prepared != null) {
                                            performHaptic(HapticEffect.CONFIRM)
                                            SnapshotCapture.launchShareIntent(ctx, prepared, chooserTitle)
                                        } else {
                                            val msg = ctx.getString(R.string.snapshot_preview_share_failed)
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
                            shape = CircleShape,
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
                                                    val framed = SnapshotCapture.frameBitmap(bmp, effectiveResolution, framingMode, deviceTier)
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
                                                    )
                                                } finally {
                                                    if (uploadSource !== bmp && !uploadSource.isRecycled) {
                                                        uploadSource.recycle()
                                                    }
                                                }
                                            },
                                            requestQuote = { cleanName, cleanDesc ->
                                                host.session.requestSnapshotUploadQuote(
                                                    name = cleanName,
                                                    description = cleanDesc,
                                                )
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
                        shape = CircleShape,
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
