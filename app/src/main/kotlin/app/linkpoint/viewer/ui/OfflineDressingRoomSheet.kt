package app.linkpoint.viewer.ui

import android.graphics.Bitmap
import android.view.SurfaceView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Checkroom
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.DialogProperties
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.OfflineOutfitEntry
import app.linkpoint.viewer.data.OutfitAppearanceSnapshot
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.StatusBadgeTone
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedInlineStatusBanner
import app.linkpoint.viewer.ui.components.ThemedModalDialog
import app.linkpoint.viewer.ui.components.linkpointHeading
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.world.DressingRoomAssetAudit
import app.linkpoint.viewer.world.DressingRoomCameraState
import app.linkpoint.viewer.world.DressingRoomLightingPreset
import app.linkpoint.viewer.world.DressingRoomPosePreset
import app.linkpoint.viewer.world.OfflineDressingRoomAssetLoader
import app.linkpoint.viewer.world.OfflineDressingRoomRenderer
import app.linkpoint.viewer.world.evaluateDressingRoomPreFlight
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class DressingRoomLoadState(
    val loaded: Boolean = false,
    val snapshot: OutfitAppearanceSnapshot? = null,
    val initialAudit: DressingRoomAssetAudit? = null,
    val thumbnail: Bitmap? = null,
)

private data class DressingRoomStatusNotice(
    val message: String,
    val isError: Boolean,
)

/**
 * Strictly offline modal 3D dressing room launched from `OfflineOutfitsTab`.
 *
 * Reads only local [ViewerHost.outfitLookbookStore] snapshots/thumbnails and [ViewerHost.caches]
 * disk buckets, never touches `host.session` or network sockets, and releases its embedded
 * [OfflineDressingRoomRenderer] deterministically when dismissed.
 */
@Composable
internal fun OfflineDressingRoomSheet(
    host: ViewerHost,
    account: OfflineHubAccountOption,
    entry: OfflineOutfitEntry,
    fallbackTitle: String,
    isQueuedForNextLogin: Boolean,
    onQueueForNextLogin: () -> Unit,
    onThumbnailSaved: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val densityTokens = LocalLinkpointLook.current.densityTokens
    val displayTitle = entry.name?.takeIf { it.isNotBlank() } ?: fallbackTitle

    var thumbnailRefreshTick by remember(account.canonicalScope, entry.folderId) { mutableIntStateOf(0) }
    var force2DFallback by remember(account.canonicalScope, entry.folderId) { mutableStateOf(false) }
    var cameraState by remember(account.canonicalScope, entry.folderId) { mutableStateOf(DressingRoomCameraState.reset()) }
    var posePreset by remember(account.canonicalScope, entry.folderId) { mutableStateOf(DressingRoomPosePreset.NEUTRAL) }
    var lightingPreset by remember(account.canonicalScope, entry.folderId) { mutableStateOf(DressingRoomLightingPreset.SOFT_STUDIO) }
    var liveAudit by remember(account.canonicalScope, entry.folderId) { mutableStateOf<DressingRoomAssetAudit?>(null) }
    var statusNotice by remember(account.canonicalScope, entry.folderId) { mutableStateOf<DressingRoomStatusNotice?>(null) }
    var capturingThumbnail by remember(account.canonicalScope, entry.folderId) { mutableStateOf(false) }

    val loadState by produceState(
        initialValue = DressingRoomLoadState(),
        key1 = account.canonicalScope,
        key2 = entry.folderId,
        key3 = thumbnailRefreshTick,
    ) {
        value = withContext(Dispatchers.IO) {
            val snapshot = host.outfitLookbookStore.loadAppearanceSnapshot(account.canonicalScope, entry.folderId)
            val audit = snapshot?.let {
                OfflineDressingRoomAssetLoader.auditSnapshot(
                    snapshot = it,
                    gridKey = account.gridKey,
                    assetCacheManager = host.caches,
                )
            }
            val thumb = host.outfitLookbookStore.loadThumbnailBitmap(account.canonicalScope, entry.folderId)
            DressingRoomLoadState(
                loaded = true,
                snapshot = snapshot,
                initialAudit = audit,
                thumbnail = thumb,
            )
        }
    }

    val preFlight = remember(context) { evaluateDressingRoomPreFlight(context) }
    val activeSnapshot = loadState.snapshot
    val rendererHolder = remember(activeSnapshot, preFlight.isFilamentSupported, force2DFallback) {
        if (activeSnapshot == null || !preFlight.isFilamentSupported || force2DFallback) {
            null to false
        } else {
            try {
                val created = OfflineDressingRoomRenderer(
                    context = context,
                    snapshot = activeSnapshot,
                    gridKey = account.gridKey,
                    assetCacheManager = host.caches,
                    deviceTier = host.deviceTier,
                    memoryBudgetProfile = host.memoryBudgetProfile,
                    requestedFilamentApi = preFlight.activeFilamentApi,
                    onAssetsLoaded = { audit -> liveAudit = audit },
                )
                created to false
            } catch (_: Throwable) {
                null to true
            }
        }
    }
    val activeRenderer = rendererHolder.first
    val rendererInitFailed = rendererHolder.second

    DisposableEffect(activeRenderer) {
        onDispose {
            activeRenderer?.destroy()
        }
    }

    val effectiveAudit = liveAudit ?: loadState.initialAudit

    ThemedModalDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) { dismiss ->
        ThemedCard(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 16.dp)
                .heightIn(max = 760.dp)
                .testTag("offline_dressing_room_sheet"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(densityTokens.listSpacing),
            ) {
                DressingRoomHeader(
                    title = displayTitle,
                    subtitle = account.displayLabel,
                    onClose = dismiss,
                )

                DressingRoomStatusBanners(
                    loadState = loadState,
                    isFilamentSupported = preFlight.isFilamentSupported,
                    rendererInitFailed = rendererInitFailed,
                    audit = effectiveAudit,
                )

                DressingRoomViewport(
                    loadState = loadState,
                    displayTitle = displayTitle,
                    renderer = activeRenderer,
                    cameraState = cameraState,
                    onCameraChange = { next ->
                        cameraState = next
                        activeRenderer?.updateCamera(next)
                    },
                    onResetCamera = {
                        val reset = DressingRoomCameraState.reset()
                        cameraState = reset
                        activeRenderer?.updateCamera(reset)
                    },
                    canToggle3d = activeSnapshot != null && preFlight.isFilamentSupported && !rendererInitFailed,
                    showing2DFallback = activeRenderer == null,
                    onToggle2DFallback = { force2DFallback = !force2DFallback },
                )

                if (activeSnapshot != null) {
                    DressingRoomPoseSelector(
                        selected = posePreset,
                        onSelect = { next ->
                            posePreset = next
                            activeRenderer?.setPosePreset(next)
                        },
                    )

                    DressingRoomLightingSelector(
                        selected = lightingPreset,
                        onSelect = { next ->
                            lightingPreset = next
                            activeRenderer?.setLightingPreset(next)
                        },
                    )
                }

                statusNotice?.let { notice ->
                    if (notice.isError) {
                        ThemedInlineStatusBanner(
                            message = notice.message,
                            tone = StatusBadgeTone.ERROR,
                            icon = Icons.Filled.Warning,
                            liveRegionMode = LiveRegionMode.Assertive,
                            modifier = Modifier.testTag("offline_dressing_room_notice"),
                        )
                    } else {
                        Text(
                            text = notice.message,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .linkpointPoliteStatus(notice.message)
                                .testTag("offline_dressing_room_notice"),
                        )
                    }
                }

                DressingRoomActionBar(
                    isQueuedForNextLogin = isQueuedForNextLogin,
                    canSavePortrait = activeRenderer != null && !capturingThumbnail,
                    onSavePortrait = {
                        val r = activeRenderer ?: return@DressingRoomActionBar
                        capturingThumbnail = true
                        r.capturePortraitBitmap { captured ->
                            if (captured == null) {
                                capturingThumbnail = false
                                statusNotice = DressingRoomStatusNotice(
                                    message = context.getString(R.string.offline_dressing_room_portrait_failed),
                                    isError = true,
                                )
                                return@capturePortraitBitmap
                            }
                            scope.launch {
                                val saved = try {
                                    withContext(Dispatchers.IO) {
                                        try {
                                            host.outfitLookbookStore.saveThumbnail(
                                                accountScope = account.canonicalScope,
                                                folderId = entry.folderId,
                                                source = captured,
                                            )
                                        } finally {
                                            if (!captured.isRecycled) {
                                                captured.recycle()
                                            }
                                        }
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    false
                                }
                                capturingThumbnail = false
                                if (saved) {
                                    thumbnailRefreshTick += 1
                                    onThumbnailSaved()
                                    statusNotice = DressingRoomStatusNotice(
                                        message = context.getString(R.string.offline_dressing_room_portrait_saved),
                                        isError = false,
                                    )
                                } else {
                                    statusNotice = DressingRoomStatusNotice(
                                        message = context.getString(R.string.offline_dressing_room_portrait_failed),
                                        isError = true,
                                    )
                                }
                            }
                        }
                    },
                    onQueueForNextLogin = onQueueForNextLogin,
                )
            }
        }
    }
}

@Composable
private fun DressingRoomHeader(
    title: String,
    subtitle: String,
    onClose: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .linkpointHeading()
                    .testTag("offline_dressing_room_title"),
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        ThemedIconButton(
            onClick = onClose,
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .testTag("offline_dressing_room_close"),
        ) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = stringResource(R.string.offline_dressing_room_close_cd),
            )
        }
    }
}

@Composable
private fun DressingRoomStatusBanners(
    loadState: DressingRoomLoadState,
    isFilamentSupported: Boolean,
    rendererInitFailed: Boolean,
    audit: DressingRoomAssetAudit?,
) {
    if (!loadState.loaded) return
    when {
        loadState.snapshot == null -> {
            ThemedInlineStatusBanner(
                message = stringResource(R.string.offline_dressing_room_no_snapshot_banner),
                tone = StatusBadgeTone.PRIMARY,
                icon = Icons.Filled.Info,
                liveRegionMode = LiveRegionMode.Polite,
                modifier = Modifier.testTag("offline_dressing_room_asset_banner"),
            )
        }

        !isFilamentSupported || rendererInitFailed -> {
            ThemedInlineStatusBanner(
                message = stringResource(R.string.offline_dressing_room_backend_fallback_banner),
                tone = StatusBadgeTone.WARNING,
                icon = Icons.Filled.Warning,
                liveRegionMode = LiveRegionMode.Polite,
                modifier = Modifier.testTag("offline_dressing_room_asset_banner"),
            )
        }

        audit != null && audit.hasMissingAssets -> {
            ThemedInlineStatusBanner(
                message = stringResource(
                    R.string.offline_dressing_room_partial_assets_banner,
                    audit.missingMeshes,
                    audit.missingTextures + audit.missingMaterials,
                ),
                tone = StatusBadgeTone.WARNING,
                icon = Icons.Filled.Warning,
                liveRegionMode = LiveRegionMode.Polite,
                modifier = Modifier.testTag("offline_dressing_room_asset_banner"),
            )
        }
    }
}

@Composable
private fun DressingRoomViewport(
    loadState: DressingRoomLoadState,
    displayTitle: String,
    renderer: OfflineDressingRoomRenderer?,
    cameraState: DressingRoomCameraState,
    onCameraChange: (DressingRoomCameraState) -> Unit,
    onResetCamera: () -> Unit,
    canToggle3d: Boolean,
    showing2DFallback: Boolean,
    onToggle2DFallback: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val densityTokens = LocalLinkpointLook.current.densityTokens
    val imageBitmap = remember(loadState.thumbnail) {
        loadState.thumbnail?.takeIf { !it.isRecycled }?.asImageBitmap()
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(4f / 5f)
            .clip(MaterialTheme.shapes.medium)
            .background(cs.surfaceContainerHigh)
            .testTag("offline_dressing_room_viewport"),
        contentAlignment = Alignment.Center,
    ) {
        when {
            !loadState.loaded -> {
                LinkpointLoadingState(layout = LinkpointLoadingLayout.Inline)
            }

            renderer != null -> {
                val viewportCd = stringResource(R.string.offline_dressing_room_open_preview_cd, displayTitle)
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .semantics { contentDescription = viewportCd }
                        .pointerInput(renderer, cameraState) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                val next = cameraState
                                    .orbit(pan.x, pan.y)
                                    .zoom(zoom)
                                onCameraChange(next)
                            }
                        }
                        .testTag("offline_dressing_room_3d_surface"),
                ) {
                    AndroidView(
                        factory = { ctx -> SurfaceView(ctx) },
                        update = { view -> renderer.attach(view) },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            imageBitmap != null -> {
                Image(
                    bitmap = imageBitmap,
                    contentDescription = displayTitle,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("offline_dressing_room_2d_fallback"),
                )
            }

            else -> {
                Icon(
                    imageVector = Icons.Filled.Checkroom,
                    contentDescription = null,
                    tint = cs.onSurfaceVariant,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("offline_dressing_room_2d_fallback"),
                )
            }
        }

        if (canToggle3d || renderer != null) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(densityTokens.listSpacing),
            ) {
                if (renderer != null) {
                    ThemedIconButton(
                        onClick = onResetCamera,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("offline_dressing_room_reset_camera"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = stringResource(R.string.offline_dressing_room_reset_camera_cd),
                        )
                    }
                }
                if (canToggle3d) {
                    val toggleLabel = stringResource(
                        if (showing2DFallback) {
                            R.string.offline_dressing_room_show_3d
                        } else {
                            R.string.offline_dressing_room_show_2d
                        },
                    )
                    ThemedHudChip(
                        label = toggleLabel,
                        selected = !showing2DFallback,
                        role = Role.Switch,
                        onClick = onToggle2DFallback,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .semantics { stateDescription = toggleLabel }
                            .testTag("offline_dressing_room_toggle_mode"),
                    )
                }
            }
        }
    }
}

@Composable
private fun DressingRoomPoseSelector(
    selected: DressingRoomPosePreset,
    onSelect: (DressingRoomPosePreset) -> Unit,
) {
    val densityTokens = LocalLinkpointLook.current.densityTokens
    Column(verticalArrangement = Arrangement.spacedBy(densityTokens.listSpacing)) {
        Text(
            text = stringResource(R.string.offline_dressing_room_pose_label),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Medium,
        )
        ThemedFlowActionRow(
            modifier = Modifier
                .selectableGroup()
                .testTag("offline_dressing_room_pose_presets"),
            horizontalSpacing = densityTokens.listSpacing,
        ) {
            for (preset in DressingRoomPosePreset.entries) {
                val label = stringResource(posePresetLabelRes(preset))
                ThemedHudChip(
                    label = label,
                    selected = selected == preset,
                    role = Role.RadioButton,
                    onClick = { onSelect(preset) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("offline_dressing_room_pose_${preset.name.lowercase()}"),
                )
            }
        }
    }
}

@Composable
private fun DressingRoomLightingSelector(
    selected: DressingRoomLightingPreset,
    onSelect: (DressingRoomLightingPreset) -> Unit,
) {
    val densityTokens = LocalLinkpointLook.current.densityTokens
    Column(verticalArrangement = Arrangement.spacedBy(densityTokens.listSpacing)) {
        Text(
            text = stringResource(R.string.offline_dressing_room_lighting_label),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Medium,
        )
        ThemedFlowActionRow(
            modifier = Modifier
                .selectableGroup()
                .testTag("offline_dressing_room_lighting_presets"),
            horizontalSpacing = densityTokens.listSpacing,
        ) {
            for (preset in DressingRoomLightingPreset.entries) {
                val label = stringResource(lightingPresetLabelRes(preset))
                ThemedHudChip(
                    label = label,
                    selected = selected == preset,
                    role = Role.RadioButton,
                    onClick = { onSelect(preset) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("offline_dressing_room_light_${preset.name.lowercase()}"),
                )
            }
        }
    }
}

@Composable
private fun DressingRoomActionBar(
    isQueuedForNextLogin: Boolean,
    canSavePortrait: Boolean,
    onSavePortrait: () -> Unit,
    onQueueForNextLogin: () -> Unit,
) {
    val densityTokens = LocalLinkpointLook.current.densityTokens
    val queueLabel = stringResource(
        if (isQueuedForNextLogin) {
            R.string.offline_hub_outfits_queued_next_login
        } else {
            R.string.offline_dressing_room_queue_next_login
        },
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(densityTokens.listSpacing),
    ) {
        ThemedButton(
            onClick = onSavePortrait,
            enabled = canSavePortrait,
            variant = ThemedButtonVariant.OUTLINED,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .testTag("offline_dressing_room_save_portrait"),
        ) {
            Icon(
                imageVector = Icons.Filled.CameraAlt,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = stringResource(R.string.offline_dressing_room_save_portrait),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        ThemedButton(
            onClick = onQueueForNextLogin,
            variant = if (isQueuedForNextLogin) ThemedButtonVariant.TONAL else ThemedButtonVariant.PRIMARY,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .semantics { stateDescription = queueLabel }
                .testTag("offline_dressing_room_queue_action"),
        ) {
            Icon(
                imageVector = if (isQueuedForNextLogin) Icons.Filled.Check else Icons.Filled.ViewInAr,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = queueLabel,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun posePresetLabelRes(preset: DressingRoomPosePreset): Int = when (preset) {
    DressingRoomPosePreset.NEUTRAL -> R.string.offline_dressing_room_pose_neutral
    DressingRoomPosePreset.RELAXED -> R.string.offline_dressing_room_pose_relaxed
    DressingRoomPosePreset.WAVE -> R.string.offline_dressing_room_pose_wave
    DressingRoomPosePreset.HEROIC -> R.string.offline_dressing_room_pose_heroic
    DressingRoomPosePreset.EDITORIAL -> R.string.offline_dressing_room_pose_editorial
}

private fun lightingPresetLabelRes(preset: DressingRoomLightingPreset): Int = when (preset) {
    DressingRoomLightingPreset.SOFT_STUDIO -> R.string.offline_dressing_room_light_soft_studio
    DressingRoomLightingPreset.WARM_PORTRAIT -> R.string.offline_dressing_room_light_warm_portrait
    DressingRoomLightingPreset.RIM_DRAMA -> R.string.offline_dressing_room_light_rim_drama
    DressingRoomLightingPreset.NEUTRAL_DAYLIGHT -> R.string.offline_dressing_room_light_neutral_daylight
}
