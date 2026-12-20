package app.linkpoint.viewer.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.image.LocalTextureEntry
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.EntityActionButtonStyle
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedEntityActionButton
import app.linkpoint.viewer.ui.components.ThemedEntityIconButton
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedSurface
import app.linkpoint.viewer.ui.components.UNDO_SNACKBAR_TIMEOUT_MS
import app.linkpoint.viewer.ui.components.linkpointAssertiveAlert
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.resolveUndoSnackbarTimeoutMs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/**
 * Session-scoped Local Texture picker sheet for Build Studio (Firestorm Local Texture parity).
 *
 * Allows creators to pick an image via zero-permission Photo Picker or capture a square texture
 * with CameraX (requesting `CAMERA` strictly on demand), apply it to the selected prim face at
 * L$0 cost, promote any entry to Upload Studio with one tap, or remove entries to free GPU memory.
 */
@Composable
internal fun LocalTexturePickerSheet(
    host: ViewerHost,
    onApplyLocalTexture: (LocalTextureEntry) -> Boolean,
    onPromoteToUpload: (UUID) -> Unit,
    onDismiss: () -> Unit,
    undoTimeoutMs: Long = UNDO_SNACKBAR_TIMEOUT_MS,
    initialImporting: Boolean = false,
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val accessibilityManager = LocalAccessibilityManager.current
    val entries by host.session.localTextures.activeEntries.collectAsState()

    val cameraCaptureFocusRequester = remember { FocusRequester() }
    var showCameraDialog by remember { mutableStateOf(false) }
    var isImporting by remember { mutableStateOf(initialImporting) }
    var statusError by remember { mutableStateOf<String?>(null) }
    var statusNotice by remember { mutableStateOf<String?>(null) }
    var pendingRemoval by remember { mutableStateOf<LocalTextureEntry?>(null) }
    val pendingRemovalIdRef = remember { AtomicReference<UUID?>(null) }
    var pendingRemovalJob by remember { mutableStateOf<Job?>(null) }

    fun flushPendingRemoval() {
        pendingRemovalJob?.cancel()
        pendingRemovalJob = null
        pendingRemoval = null
        pendingRemovalIdRef.getAndSet(null)?.let { id ->
            host.removeLocalTexture(id)
        }
    }

    fun undoPendingRemoval() {
        pendingRemovalJob?.cancel()
        pendingRemovalJob = null
        pendingRemovalIdRef.set(null)
        pendingRemoval = null
        statusNotice = null
    }

    fun scheduleRemoval(entry: LocalTextureEntry) {
        flushPendingRemoval()
        pendingRemoval = entry
        pendingRemovalIdRef.set(entry.id)
        val effectiveTimeoutMs = resolveUndoSnackbarTimeoutMs(
            baseTimeoutMs = undoTimeoutMs,
            composeAccessibilityManager = accessibilityManager,
        )
        pendingRemovalJob = scope.launch {
            delay(effectiveTimeoutMs)
            pendingRemovalIdRef.getAndSet(null)?.let { id ->
                host.removeLocalTexture(id)
            }
            pendingRemoval = null
            pendingRemovalJob = null
        }
    }

    fun applyAndMaybeDismiss(entry: LocalTextureEntry) {
        if (onApplyLocalTexture(entry)) {
            statusError = null
            flushPendingRemoval()
            onDismiss()
        } else {
            statusError = ctx.getString(R.string.world_build_studio_local_texture_apply_failed)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            pendingRemovalJob?.cancel()
            pendingRemovalIdRef.getAndSet(null)?.let { id ->
                host.removeLocalTexture(id)
            }
        }
    }

    val cameraPermissionRequester = rememberCameraPermissionRequester(
        host = host,
        reason = CameraPermissionReason.TEXTURE_CAPTURE,
    )

    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri == null || isImporting) return@rememberLauncherForActivityResult
        statusError = null
        statusNotice = null
        isImporting = true
        scope.launch {
            val registered = try {
                withContext(Dispatchers.IO) {
                    runCatching {
                        val label = "local_${System.currentTimeMillis() / 1000L}"
                        LocalTextureBitmapHelper.registerUri(
                            context = ctx,
                            registry = host.session.localTextures,
                            uri = uri,
                            displayName = label,
                        )
                    }.getOrNull()
                }
            } finally {
                isImporting = false
            }
            if (registered != null) {
                val (entry, evicted) = registered
                host.evictLocalTextureIds(evicted)
                applyAndMaybeDismiss(entry)
            } else {
                statusError = ctx.getString(R.string.world_build_studio_local_texture_load_failed)
            }
        }
    }

    val visibleEntries = remember(entries, pendingRemoval) {
        val hiddenId = pendingRemoval?.id
        if (hiddenId == null) entries else entries.filterNot { it.id == hiddenId }
    }

    ThemedDialog(
        title = stringResource(R.string.world_build_studio_local_texture_title),
        onDismissRequest = {
            if (!isImporting) {
                flushPendingRemoval()
                onDismiss()
            }
        },
        dismissButton = {
            ThemedButton(
                enabled = !isImporting,
                onClick = {
                    flushPendingRemoval()
                    onDismiss()
                },
                variant = ThemedButtonVariant.OUTLINED,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("local_texture_picker_close"),
            ) {
                Text(stringResource(R.string.world_build_studio_close))
            }
        },
        confirmButton = {},
    ) {
        val density = LocalLinkpointLook.current.densityTokens
        Column(
            modifier = Modifier.fillMaxWidth().testTag("local_texture_picker_sheet"),
            verticalArrangement = Arrangement.spacedBy(density.listSpacing),
        ) {
            Text(
                text = stringResource(R.string.world_build_studio_local_texture_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
            )

            ThemedFlowActionRow(
                horizontalSpacing = density.listSpacing,
                verticalSpacing = 6.dp,
            ) {
                ThemedButton(
                    enabled = !isImporting,
                    onClick = {
                        if (isImporting) return@ThemedButton
                        statusNotice = null
                        val _ = photoPicker.safeLaunch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                        ) {
                            statusError = ctx.getString(R.string.picker_photo_unavailable)
                        }
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("local_texture_pick_photo_btn"),
                ) {
                    Icon(Icons.Filled.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.world_build_studio_local_texture_pick_photo))
                }
                ThemedButton(
                    enabled = !isImporting,
                    onClick = {
                        if (isImporting) return@ThemedButton
                        statusError = null
                        statusNotice = null
                        if (!hasCameraHardware(ctx)) {
                            statusError = ctx.getString(R.string.upload_camera_unavailable)
                        } else {
                            cameraPermissionRequester.request(
                                onGranted = {
                                    statusNotice = null
                                    statusError = null
                                    showCameraDialog = true
                                },
                                onDenied = {
                                    statusNotice = null
                                    statusError = ctx.getString(R.string.upload_camera_permission_denied)
                                },
                            )
                        }
                    },
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .focusRequester(cameraCaptureFocusRequester)
                        .testTag("local_texture_capture_camera_btn"),
                ) {
                    Icon(Icons.Filled.CameraAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.world_build_studio_local_texture_capture_camera))
                }
            }

            if (isImporting) {
                LinkpointLoadingState(
                    layout = LinkpointLoadingLayout.Inline,
                    label = stringResource(R.string.world_build_studio_local_texture_importing),
                    modifier = Modifier.fillMaxWidth().testTag("local_texture_import_progress"),
                )
            }

            statusError?.let { err ->
                Text(
                    text = err,
                    color = cs.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .linkpointAssertiveAlert()
                        .testTag("local_texture_picker_error"),
                )
            }

            statusNotice?.let { notice ->
                Text(
                    text = notice,
                    color = cs.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .linkpointPoliteStatus()
                        .testTag("local_texture_picker_status"),
                )
            }

            pendingRemoval?.let { removedEntry ->
                val bannerContainer = cs.inverseSurface
                val bannerText = ColorContrast.ensureMinContrast(
                    cs.inverseOnSurface,
                    bannerContainer,
                    ColorContrast.WCAG_AA_TEXT,
                )
                val bannerAction = ColorContrast.ensureMinContrast(
                    cs.inversePrimary,
                    bannerContainer,
                    ColorContrast.WCAG_AA_TEXT,
                )
                ThemedSurface(
                    shape = MaterialTheme.shapes.small,
                    containerColor = bannerContainer,
                    contentColor = bannerText,
                    tonalElevation = 0.dp,
                    shadowElevation = 0.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("local_texture_undo_banner"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(
                                R.string.world_build_studio_local_texture_removed_pending,
                                removedEntry.displayName,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = bannerText,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        ThemedButton(
                            onClick = { undoPendingRemoval() },
                            variant = ThemedButtonVariant.TEXT,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("local_texture_undo_btn"),
                        ) {
                            Text(
                                text = stringResource(R.string.world_build_studio_local_texture_undo),
                                color = bannerAction,
                            )
                        }
                    }
                }
            }

            if (visibleEntries.isEmpty()) {
                Text(
                    text = stringResource(R.string.world_build_studio_local_texture_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier
                        .padding(vertical = 8.dp)
                        .linkpointPoliteStatus()
                        .testTag("local_texture_picker_empty"),
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().height(380.dp),
                    verticalArrangement = Arrangement.spacedBy(density.listSpacing),
                ) {
                    items(visibleEntries.reversed(), key = { it.id }) { entry ->
                        LocalTextureEntryRow(
                            entry = entry,
                            onApply = {
                                applyAndMaybeDismiss(entry)
                            },
                            onUpload = {
                                flushPendingRemoval()
                                onDismiss()
                                onPromoteToUpload(entry.id)
                            },
                            onRemove = {
                                scheduleRemoval(entry)
                                statusError = null
                                statusNotice = ctx.getString(
                                    R.string.world_build_studio_local_texture_removed_status,
                                    entry.displayName,
                                )
                            },
                        )
                    }
                }
            }
        }
    }

    if (showCameraDialog) {
        CameraTextureCaptureDialog(
            maxDimension = host.session.localTextures.maxDimension,
            onCaptured = { bitmap, suggestedName ->
                showCameraDialog = false
                if (isImporting) {
                    if (!bitmap.isRecycled) bitmap.recycle()
                    return@CameraTextureCaptureDialog
                }
                statusError = null
                statusNotice = null
                isImporting = true
                scope.launch {
                    val registered = try {
                        withContext(Dispatchers.Default) {
                            runCatching {
                                LocalTextureBitmapHelper.registerBitmap(
                                    registry = host.session.localTextures,
                                    bitmap = bitmap,
                                    displayName = suggestedName.substringBeforeLast('.'),
                                )
                            }.getOrNull()
                        }
                    } finally {
                        if (!bitmap.isRecycled) bitmap.recycle()
                        isImporting = false
                    }
                    if (registered != null) {
                        val (entry, evicted) = registered
                        host.evictLocalTextureIds(evicted)
                        applyAndMaybeDismiss(entry)
                    } else {
                        statusError = ctx.getString(R.string.world_build_studio_local_texture_load_failed)
                    }
                }
            },
            onDismiss = { showCameraDialog = false },
            restoreFocusRequester = cameraCaptureFocusRequester,
        )
    }
}

@Composable
private fun LocalTextureEntryRow(
    entry: LocalTextureEntry,
    onApply: () -> Unit,
    onUpload: () -> Unit,
    onRemove: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val density = LocalLinkpointLook.current.densityTokens
    val thumbSizePx = with(LocalDensity.current) { 44.dp.roundToPx().coerceAtLeast(1) }
    val thumb by produceState<ImageBitmap?>(initialValue = null, key1 = entry.id, key2 = thumbSizePx) {
        value = withContext(Dispatchers.Default) {
            runCatching {
                LocalTextureBitmapHelper.createThumbnailBitmap(entry, thumbSizePx)?.asImageBitmap()
            }.getOrNull()
        }
    }
    ThemedSurface(
        shape = MaterialTheme.shapes.small,
        containerColor = cs.surfaceContainerHigh,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.5f)),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        modifier = Modifier.fillMaxWidth().testTag("local_texture_entry_${entry.id}"),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(density.cardPadding),
            verticalArrangement = Arrangement.spacedBy(density.listSpacing),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(MaterialTheme.shapes.extraSmall)
                        .background(cs.surfaceContainerHighest)
                        .testTag("local_texture_thumb_${entry.id}"),
                    contentAlignment = Alignment.Center,
                ) {
                    val decodedThumb = thumb
                    if (decodedThumb != null) {
                        Image(
                            bitmap = decodedThumb,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = entry.displayName,
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = "${entry.width}×${entry.height} · ${stringResource(R.string.world_build_studio_local_texture_badge)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.primary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            ThemedFlowActionRow(
                horizontalSpacing = density.listSpacing,
                verticalSpacing = 6.dp,
            ) {
                ThemedEntityActionButton(
                    actionLabel = stringResource(R.string.world_build_studio_local_texture_apply),
                    entityName = entry.displayName,
                    onClick = onApply,
                    style = EntityActionButtonStyle.OUTLINED,
                    modifier = Modifier.testTag("local_texture_apply_btn"),
                )
                ThemedEntityIconButton(
                    icon = Icons.Filled.CloudUpload,
                    actionLabel = stringResource(R.string.world_build_studio_local_texture_upload),
                    entityName = entry.displayName,
                    onClick = onUpload,
                    tint = cs.primary,
                    modifier = Modifier.testTag("local_texture_upload_btn"),
                )
                ThemedEntityIconButton(
                    icon = Icons.Filled.DeleteOutline,
                    actionLabel = stringResource(R.string.world_build_studio_local_texture_remove),
                    entityName = entry.displayName,
                    onClick = onRemove,
                    tint = cs.error,
                    modifier = Modifier.testTag("local_texture_remove_btn"),
                )
            }
        }
    }
}
