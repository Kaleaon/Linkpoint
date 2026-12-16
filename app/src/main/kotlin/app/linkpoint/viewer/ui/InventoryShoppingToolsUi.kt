package app.linkpoint.viewer.ui

import android.content.ClipData
import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.inventory.NotecardEmbeddedItem
import app.linkpoint.core.inventory.NotecardParser
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.viewer.R
import app.linkpoint.viewer.UnpackProgressState
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.linkpointFocusable
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/** Mode for [NotecardEditorDialog]: creating a brand-new notecard or editing an existing one. */
sealed interface NotecardEditMode {
    data class Create(val folderId: UUID) : NotecardEditMode
    data class Edit(
        val item: InventoryItem,
        val initialText: String,
        val embeddedItemsBlock: ByteArray? = null,
        val embeddedItemCount: Int = 0,
        val embeddedItems: List<NotecardEmbeddedItem> = emptyList(),
    ) : NotecardEditMode {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Edit) return false
            if (item != other.item) return false
            if (initialText != other.initialText) return false
            if (embeddedItemCount != other.embeddedItemCount) return false
            if (embeddedItems != other.embeddedItems) return false
            if (embeddedItemsBlock != null) {
                if (other.embeddedItemsBlock == null) return false
                if (!embeddedItemsBlock.contentEquals(other.embeddedItemsBlock)) return false
            } else if (other.embeddedItemsBlock != null) {
                return false
            }
            return true
        }

        override fun hashCode(): Int {
            var result = item.hashCode()
            result = 31 * result + initialText.hashCode()
            result = 31 * result + (embeddedItemsBlock?.contentHashCode() ?: 0)
            result = 31 * result + embeddedItemCount
            result = 31 * result + embeddedItems.hashCode()
            return result
        }
    }
}

internal enum class NotecardEditorDismissAction {
    BLOCK,
    CONFIRM_DISCARD,
    DISMISS,
}

internal object NotecardEditorLogic {
    const val DEFAULT_NEW_NOTECARD_TITLE = "New Notecard"

    fun hasUnsavedEdits(
        mode: NotecardEditMode,
        title: String,
        body: String,
    ): Boolean = when (mode) {
        is NotecardEditMode.Edit -> body != NotecardParser.encodeBodyForEditing(
            bodyText = mode.initialText,
            embeddedItems = mode.embeddedItems,
        )

        is NotecardEditMode.Create -> body.isNotEmpty() || title.trim() != DEFAULT_NEW_NOTECARD_TITLE
    }

    fun dismissAction(
        saving: Boolean,
        hasUnsavedEdits: Boolean,
    ): NotecardEditorDismissAction = when {
        saving -> NotecardEditorDismissAction.BLOCK
        hasUnsavedEdits -> NotecardEditorDismissAction.CONFIRM_DISCARD
        else -> NotecardEditorDismissAction.DISMISS
    }
}

internal object TexturePreviewAccessibility {
    const val MIN_ZOOM = 1f
    const val MAX_ZOOM = 4f
    const val PAN_LIMIT = 360f
    const val PAN_STEP = 48f
    const val ZOOM_STEP = 0.5f

    fun clampZoom(zoom: Float): Float = zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)

    fun clampPan(pan: Offset, zoom: Float): Offset = if (zoom <= 1.01f) {
        Offset.Zero
    } else {
        Offset(
            x = pan.x.coerceIn(-PAN_LIMIT, PAN_LIMIT),
            y = pan.y.coerceIn(-PAN_LIMIT, PAN_LIMIT),
        )
    }

    fun stepZoom(currentZoom: Float, delta: Float): Float = clampZoom(currentZoom + delta)

    fun stepPan(currentPan: Offset, dx: Float, dy: Float, zoom: Float): Offset = clampPan(Offset(currentPan.x + dx, currentPan.y + dy), zoom)

    fun formatZoomState(zoom: Float, pan: Offset): String {
        val zoomText = "Zoom ${AccessibleControlsDefaults.formatMultiplier(clampZoom(zoom))}"
        return if (zoom > 1.01f && (pan.x != 0f || pan.y != 0f)) {
            "$zoomText, panned"
        } else {
            zoomText
        }
    }

    fun buildPreviewSemantics(
        itemName: String,
        zoom: Float,
        pan: Offset,
        onZoomIn: () -> Unit,
        onZoomOut: () -> Unit,
        onPan: (dx: Float, dy: Float) -> Unit,
        onReset: () -> Unit,
    ): SemanticsPropertyReceiver.() -> Unit = {
        contentDescription = "Texture preview of $itemName"
        stateDescription = formatZoomState(zoom, pan)
        customActions = buildList {
            if (zoom < MAX_ZOOM - 0.01f) {
                add(
                    CustomAccessibilityAction("Zoom in") {
                        onZoomIn()
                        true
                    },
                )
            }
            if (zoom > MIN_ZOOM + 0.01f) {
                add(
                    CustomAccessibilityAction("Zoom out") {
                        onZoomOut()
                        true
                    },
                )
            }
            if (zoom > 1.01f) {
                add(
                    CustomAccessibilityAction("Pan left") {
                        onPan(PAN_STEP, 0f)
                        true
                    },
                )
                add(
                    CustomAccessibilityAction("Pan right") {
                        onPan(-PAN_STEP, 0f)
                        true
                    },
                )
                add(
                    CustomAccessibilityAction("Pan up") {
                        onPan(0f, PAN_STEP)
                        true
                    },
                )
                add(
                    CustomAccessibilityAction("Pan down") {
                        onPan(0f, -PAN_STEP)
                        true
                    },
                )
                add(
                    CustomAccessibilityAction("Reset view") {
                        onReset()
                        true
                    },
                )
            }
        }
    }

    fun handlePreviewKeyEvent(
        key: Key,
        type: KeyEventType,
        zoom: Float,
        onZoomIn: () -> Unit,
        onZoomOut: () -> Unit,
        onPan: (dx: Float, dy: Float) -> Unit,
        onReset: () -> Unit,
    ): Boolean {
        if (type != KeyEventType.KeyDown) return false
        return when (key) {
            Key.Equals, Key.Plus, Key.NumPadAdd -> {
                onZoomIn()
                true
            }

            Key.Minus, Key.NumPadSubtract -> {
                onZoomOut()
                true
            }

            Key.Zero, Key.R -> {
                onReset()
                true
            }

            Key.DirectionLeft -> if (zoom > 1.01f) {
                onPan(PAN_STEP, 0f)
                true
            } else {
                false
            }

            Key.DirectionRight -> if (zoom > 1.01f) {
                onPan(-PAN_STEP, 0f)
                true
            } else {
                false
            }

            Key.DirectionUp -> if (zoom > 1.01f) {
                onPan(0f, PAN_STEP)
                true
            } else {
                false
            }

            Key.DirectionDown -> if (zoom > 1.01f) {
                onPan(0f, -PAN_STEP)
                true
            } else {
                false
            }

            else -> false
        }
    }
}

/**
 * Converts a bottom-up RGBA8 [TextureData] mip level 0 into an upright Android [ImageBitmap].
 */
private fun textureDataToImageBitmap(data: TextureData): ImageBitmap? {
    val w = data.width
    val h = data.height
    val rgba = data.levels.firstOrNull() ?: return null
    if (w <= 0 || h <= 0 || rgba.size < w * h * 4) return null
    val pixels = IntArray(w * h)
    for (y in 0 until h) {
        // TextureData stores row 0 at the bottom (SL v = 0); flip vertically for Android Bitmap.
        val srcRow = h - 1 - y
        val srcBase = srcRow * w * 4
        val dstBase = y * w
        for (x in 0 until w) {
            val s = srcBase + x * 4
            val r = rgba[s].toInt() and 0xFF
            val g = rgba[s + 1].toInt() and 0xFF
            val b = rgba[s + 2].toInt() and 0xFF
            val a = rgba[s + 3].toInt() and 0xFF
            pixels[dstBase + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
    }
    return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888).asImageBitmap()
}

/**
 * Inline zoomable J2K Texture Preview modal for Inventory texture items (`assetType == 0`).
 * Strictly uses `MaterialTheme.colorScheme` (including the alpha checkerboard) and supports
 * 1x / 2x / 4x presets, pinch/pan zoom, transparency toggle, and UUID copy.
 */
@Composable
fun InventoryTexturePreviewDialog(
    host: ViewerHost,
    item: InventoryItem,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val layout = LocalLinkpointLayout.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()

    var reloadNonce by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var previewBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    var texWidth by remember { mutableIntStateOf(0) }
    var texHeight by remember { mutableIntStateOf(0) }
    var hasAlpha by remember { mutableStateOf(false) }
    var showCheckerboard by remember { mutableStateOf(true) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var copiedNotice by remember { mutableStateOf(false) }

    val inv by host.session.inventory.collectAsState()
    val resolved = inv.resolveItem(item)
    val assetId = resolved.assetId.takeUnless { resolved.assetType == InventoryActionLogic.ASSET_LINK }
    LaunchedEffect(assetId, reloadNonce) {
        if (assetId == null) {
            loading = false
            error = "This texture item has no asset UUID."
            previewBitmap = null
            return@LaunchedEffect
        }
        loading = true
        error = null
        previewBitmap = null
        zoom = 1f
        pan = Offset.Zero
        try {
            val decoded = host.textures.awaitTexture(assetId)
            if (decoded == null) {
                error = "Could not download or decode texture from region."
            } else {
                val bmp = withContext(Dispatchers.Default) { textureDataToImageBitmap(decoded) }
                if (bmp == null) {
                    error = "Texture image buffer was empty."
                } else {
                    texWidth = decoded.width
                    texHeight = decoded.height
                    hasAlpha = decoded.hasAlpha
                    previewBitmap = bmp
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "Failed to load texture preview."
        } finally {
            loading = false
        }
    }

    ThemedDialog(
        title = item.name,
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("inventory_texture_preview_dialog"),
        confirmButton = {
            if (error != null && !loading && assetId != null) {
                ThemedButton(
                    onClick = { reloadNonce++ },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("texture_preview_retry"),
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.commerce_inventory_shopping_too_retry))
                }
            }
        },
        dismissButton = {
            ThemedButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                variant = ThemedButtonVariant.TEXT,
            ) {
                Text(stringResource(R.string.commerce_inventory_shopping_too_close))
            }
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val applyZoom: (Float) -> Unit = { next ->
                val clamped = TexturePreviewAccessibility.clampZoom(next)
                zoom = clamped
                pan = TexturePreviewAccessibility.clampPan(pan, clamped)
            }
            val applyPan: (Float, Float) -> Unit = { dx, dy ->
                pan = TexturePreviewAccessibility.stepPan(pan, dx, dy, zoom)
            }
            val resetView: () -> Unit = {
                zoom = TexturePreviewAccessibility.MIN_ZOOM
                pan = Offset.Zero
            }

            Surface(
                shape = MaterialTheme.shapes.medium,
                color = cs.surfaceContainerHigh,
                border = BorderStroke(layout.borderWidth, cs.outlineVariant.copy(alpha = 0.65f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(260.dp)
                    .linkpointFocusable(shape = MaterialTheme.shapes.medium)
                    .clip(MaterialTheme.shapes.medium)
                    .testTag("texture_preview_surface")
                    .onKeyEvent { event ->
                        TexturePreviewAccessibility.handlePreviewKeyEvent(
                            key = event.key,
                            type = event.type,
                            zoom = zoom,
                            onZoomIn = { applyZoom(TexturePreviewAccessibility.stepZoom(zoom, TexturePreviewAccessibility.ZOOM_STEP)) },
                            onZoomOut = { applyZoom(TexturePreviewAccessibility.stepZoom(zoom, -TexturePreviewAccessibility.ZOOM_STEP)) },
                            onPan = applyPan,
                            onReset = resetView,
                        )
                    }
                    .semantics(
                        properties = TexturePreviewAccessibility.buildPreviewSemantics(
                            itemName = item.name,
                            zoom = zoom,
                            pan = pan,
                            onZoomIn = { applyZoom(TexturePreviewAccessibility.stepZoom(zoom, TexturePreviewAccessibility.ZOOM_STEP)) },
                            onZoomOut = { applyZoom(TexturePreviewAccessibility.stepZoom(zoom, -TexturePreviewAccessibility.ZOOM_STEP)) },
                            onPan = applyPan,
                            onReset = resetView,
                        ),
                    )
                    .pointerInput(previewBitmap) {
                        detectTransformGestures { _, panChange, zoomChange, _ ->
                            val nextZoom = TexturePreviewAccessibility.clampZoom(zoom * zoomChange)
                            zoom = nextZoom
                            pan = TexturePreviewAccessibility.stepPan(pan, panChange.x, panChange.y, nextZoom)
                        }
                    },
            ) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    if (showCheckerboard && previewBitmap != null) {
                        val tileA = cs.surfaceContainerLowest
                        val tileB = cs.surfaceContainerHighest
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val cell = 14.dp.toPx()
                            val cols = (size.width / cell).toInt() + 1
                            val rows = (size.height / cell).toInt() + 1
                            for (r in 0 until rows) {
                                for (c in 0 until cols) {
                                    drawRect(
                                        color = if ((r + c) % 2 == 0) tileA else tileB,
                                        topLeft = Offset(c * cell, r * cell),
                                        size = Size(cell, cell),
                                    )
                                }
                            }
                        }
                    }

                    when {
                        loading -> {
                            LinkpointLoadingState(
                                layout = LinkpointLoadingLayout.Block,
                                label = "Decoding J2K texture…",
                            )
                        }

                        error != null -> {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.ErrorOutline,
                                    contentDescription = null,
                                    tint = cs.error,
                                )
                                Text(
                                    text = error!!,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.error,
                                )
                            }
                        }

                        previewBitmap != null -> {
                            Image(
                                bitmap = previewBitmap!!,
                                contentDescription = "Preview of ${item.name}",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer {
                                        scaleX = zoom
                                        scaleY = zoom
                                        translationX = pan.x
                                        translationY = pan.y
                                    },
                            )
                        }
                    }
                }
            }

            if (previewBitmap != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        for (preset in listOf(1f, 2f, 4f)) {
                            ThemedHudChip(
                                label = "${preset.toInt()}x",
                                selected = kotlin.math.abs(zoom - preset) < 0.25f,
                                role = Role.RadioButton,
                                onClick = {
                                    zoom = preset
                                    if (preset == 1f) pan = Offset.Zero
                                },
                                modifier = Modifier.testTag("texture_preview_zoom_${preset.toInt()}x"),
                            )
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    ThemedHudChip(
                        label = "Alpha",
                        icon = Icons.Filled.GridOn,
                        checked = showCheckerboard,
                        onClick = { showCheckerboard = !showCheckerboard },
                        modifier = Modifier.testTag("texture_preview_checkerboard_toggle"),
                    )
                }
                if (zoom > 1.01f) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ThemedIconButton(
                            onClick = { applyPan(TexturePreviewAccessibility.PAN_STEP, 0f) },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("texture_preview_pan_left"),
                        ) {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Pan left")
                        }
                        ThemedIconButton(
                            onClick = { applyPan(0f, TexturePreviewAccessibility.PAN_STEP) },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("texture_preview_pan_up"),
                        ) {
                            Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "Pan up")
                        }
                        ThemedIconButton(
                            onClick = { applyPan(0f, -TexturePreviewAccessibility.PAN_STEP) },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("texture_preview_pan_down"),
                        ) {
                            Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Pan down")
                        }
                        ThemedIconButton(
                            onClick = { applyPan(-TexturePreviewAccessibility.PAN_STEP, 0f) },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("texture_preview_pan_right"),
                        ) {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Pan right")
                        }
                        ThemedIconButton(
                            onClick = resetView,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("texture_preview_pan_reset"),
                        ) {
                            Icon(Icons.Filled.Refresh, contentDescription = "Reset zoom and pan")
                        }
                    }
                }
                Text(
                    text = "$texWidth × ${texHeight}px · ${if (hasAlpha) "RGBA (alpha)" else "RGB opaque"}",
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.onSurfaceVariant,
                )
            }

            if (assetId != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = assetId.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    ThemedButton(
                        onClick = {
                            scope.launch {
                                clipboard.setClipEntry(
                                    ClipData.newPlainText("Texture UUID", assetId.toString()).toClipEntry(),
                                )
                                copiedNotice = true
                            }
                        },
                        modifier = Modifier.testTag("texture_preview_copy_uuid"),
                        variant = ThemedButtonVariant.TEXT,
                    ) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (copiedNotice) "Copied" else "Copy UUID")
                    }
                }
            }
        }
    }
}

/**
 * Create or Edit an Inventory Notecard using `CreateInventoryItem` + two-step
 * `UpdateNotecardAgentInventory` capability upload.
 */
@Composable
fun NotecardEditorDialog(
    host: ViewerHost,
    mode: NotecardEditMode,
    onSaved: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme
    val isCreate = mode is NotecardEditMode.Create
    val initialBody = remember(mode) {
        when (mode) {
            is NotecardEditMode.Create -> ""

            is NotecardEditMode.Edit -> NotecardParser.encodeBodyForEditing(
                bodyText = mode.initialText,
                embeddedItems = mode.embeddedItems,
            )
        }
    }
    var title by remember(mode) {
        mutableStateOf(
            when (mode) {
                is NotecardEditMode.Create -> "New Notecard"
                is NotecardEditMode.Edit -> mode.item.name
            },
        )
    }
    var body by remember(mode) { mutableStateOf(initialBody) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var showDiscardConfirm by remember(mode) { mutableStateOf(false) }

    val byteCount = remember(mode, body) {
        val payloadText = when (mode) {
            is NotecardEditMode.Create -> body

            is NotecardEditMode.Edit -> NotecardParser.restoreEmbeddedMarkers(
                editedText = body,
                originalBodyText = mode.initialText,
                embeddedItems = mode.embeddedItems,
            )
        }
        payloadText.toByteArray(Charsets.UTF_8).size
    }
    val isDirty = isCreate || body != initialBody
    val hasUnsavedEdits = NotecardEditorLogic.hasUnsavedEdits(
        mode = mode,
        title = title,
        body = body,
    )
    val canSave = InventoryActionLogic.canSaveNotecard(
        isCreate = isCreate,
        title = title,
        body = body,
        initialBody = initialBody,
        saving = saving,
    )
    val requestDismiss = {
        when (NotecardEditorLogic.dismissAction(saving = saving, hasUnsavedEdits = hasUnsavedEdits)) {
            NotecardEditorDismissAction.BLOCK -> Unit
            NotecardEditorDismissAction.CONFIRM_DISCARD -> showDiscardConfirm = true
            NotecardEditorDismissAction.DISMISS -> onDismiss()
        }
    }

    DisposableEffect(host.worldInput) {
        onDispose { host.worldInput.textInputFocused = false }
    }

    ThemedDialog(
        title = if (isCreate) "New Notecard" else "Edit: ${(mode as NotecardEditMode.Edit).item.name}",
        onDismissRequest = requestDismiss,
        modifier = Modifier.testTag("notecard_editor_dialog"),
        confirmButton = {
            ThemedButton(
                enabled = canSave,
                onClick = {
                    scope.launch {
                        saving = true
                        error = null
                        try {
                            when (mode) {
                                is NotecardEditMode.Create -> {
                                    host.session.createNotecardAsync(
                                        folderId = mode.folderId,
                                        name = title.trim(),
                                        bodyText = body,
                                    )
                                    onSaved(body)
                                }

                                is NotecardEditMode.Edit -> {
                                    val restoredBody = NotecardParser.restoreEmbeddedMarkers(
                                        editedText = body,
                                        originalBodyText = mode.initialText,
                                        embeddedItems = mode.embeddedItems,
                                    )
                                    host.session.saveNotecardText(
                                        item = mode.item,
                                        plainText = restoredBody,
                                        embeddedItemsBlock = mode.embeddedItemsBlock,
                                    )
                                    onSaved(restoredBody)
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = e.message ?: "Failed to save notecard."
                        } finally {
                            saving = false
                        }
                    }
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("notecard_editor_save_button"),
            ) {
                if (saving) {
                    LinkpointLoadingState(
                        layout = LinkpointLoadingLayout.Inline,
                        size = 16.dp,
                        label = "Saving notecard…",
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.commerce_inventory_shopping_too_saving))
                } else {
                    Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (isCreate) "Create" else "Save")
                }
            }
        },
        dismissButton = {
            ThemedButton(
                enabled = !saving,
                onClick = requestDismiss,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                variant = ThemedButtonVariant.TEXT,
            ) {
                Text(stringResource(R.string.commerce_grid_search_cancel))
            }
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (isCreate) {
                ThemedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(R.string.commerce_inventory_shopping_too_notecard_title)) },
                    singleLine = true,
                    enabled = !saving,
                    modifier = Modifier
                        .fillMaxWidth()
                        .worldTextInputFocus(host.worldInput)
                        .testTag("notecard_editor_title_input"),
                )
            }
            if (mode is NotecardEditMode.Edit && (mode.embeddedItemCount > 0 || mode.embeddedItems.isNotEmpty())) {
                val preservedCount = maxOf(mode.embeddedItemCount, mode.embeddedItems.size)
                val preservedNames = mode.embeddedItems
                    .map { it.name.trim() }
                    .filter { it.isNotEmpty() }
                val noticeText = if (preservedNames.isNotEmpty()) {
                    pluralStringResource(
                        R.plurals.notecard_editor_preserved_items_named,
                        preservedCount,
                        preservedCount,
                        preservedNames.joinToString(", "),
                    )
                } else {
                    pluralStringResource(
                        R.plurals.notecard_editor_preserved_items_count,
                        preservedCount,
                        preservedCount,
                    )
                }
                Text(
                    text = noticeText,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.testTag("notecard_editor_embedded_items_notice"),
                )
            }
            ThemedTextField(
                value = body,
                onValueChange = { body = it },
                label = { Text(stringResource(R.string.commerce_inventory_shopping_too_notecard_body_utf_8)) },
                minLines = 7,
                maxLines = 14,
                enabled = !saving,
                modifier = Modifier
                    .fillMaxWidth()
                    .worldTextInputFocus(host.worldInput)
                    .testTag("notecard_editor_body_input"),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.commerce_inventory_shopping_too_bytes_utf_8, byteCount),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                )
                if (isDirty) {
                    Text(
                        text = if (isCreate) "Ready to create" else "Unsaved changes",
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.primary,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
            error?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.error,
                    modifier = Modifier.linkpointPoliteStatus(),
                )
            }
        }
    }

    if (showDiscardConfirm) {
        val displayName = when (mode) {
            is NotecardEditMode.Edit -> mode.item.name
            is NotecardEditMode.Create -> title.trim().ifBlank { NotecardEditorLogic.DEFAULT_NEW_NOTECARD_TITLE }
        }
        ConfirmDestructiveDialog(
            title = stringResource(R.string.commerce_notecard_discard_title),
            message = stringResource(R.string.commerce_notecard_discard_body, displayName),
            confirmLabel = stringResource(R.string.world_lsl_script_editor_discard_confirm),
            dismissLabel = stringResource(R.string.world_lsl_script_editor_discard_keep),
            onConfirm = {
                showDiscardConfirm = false
                onDismiss()
            },
            onDismiss = { showDiscardConfirm = false },
            confirmTestTag = "notecard_discard_confirm",
            dismissTestTag = "notecard_discard_cancel",
        )
    }
}

/**
 * Compact themed progress/status banner shown at the top of the Inventory tab while
 * unpacking a boxed object (`Unpack Box`).
 */
@Composable
fun InventoryUnpackStatusBanner(
    host: ViewerHost,
    modifier: Modifier = Modifier,
) {
    val state by host.unpackProgress.collectAsState()
    if (state is UnpackProgressState.Idle) return
    val cs = MaterialTheme.colorScheme
    val layout = LocalLinkpointLayout.current

    val (container, content, border) = when (state) {
        is UnpackProgressState.Working -> Triple(cs.secondaryContainer, cs.onSecondaryContainer, cs.secondary)
        is UnpackProgressState.Done -> Triple(cs.primaryContainer, cs.onPrimaryContainer, cs.primary)
        is UnpackProgressState.Unconfirmed -> Triple(cs.tertiaryContainer, cs.onTertiaryContainer, cs.tertiary)
        is UnpackProgressState.Error -> Triple(cs.errorContainer, cs.onErrorContainer, cs.error)
        UnpackProgressState.Idle -> return
    }

    val unconfirmedState = state as? UnpackProgressState.Unconfirmed
    var confirmDeleteUnpackedBox by remember(unconfirmedState?.boxLocalId) { mutableStateOf(false) }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = container,
        border = BorderStroke(layout.borderWidth, border.copy(alpha = 0.65f)),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .linkpointPoliteStatus()
            .testTag("inventory_unpack_banner"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when (state) {
                is UnpackProgressState.Working -> LinkpointLoadingState(
                    layout = LinkpointLoadingLayout.Inline,
                    size = 20.dp,
                    label = "Unpacking box…",
                )

                is UnpackProgressState.Done -> Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = null,
                    tint = content,
                )

                is UnpackProgressState.Unconfirmed -> Icon(
                    imageVector = Icons.Filled.ErrorOutline,
                    contentDescription = null,
                    tint = content,
                )

                is UnpackProgressState.Error -> Icon(
                    imageVector = Icons.Filled.Inventory2,
                    contentDescription = null,
                    tint = content,
                )

                UnpackProgressState.Idle -> Unit
            }
            Column(modifier = Modifier.weight(1f)) {
                val title = when (val s = state) {
                    is UnpackProgressState.Working -> "Unpacking ${s.itemName}"
                    is UnpackProgressState.Done -> "Unpacked ${s.itemName}"
                    is UnpackProgressState.Unconfirmed -> "Copy unconfirmed — box kept in-world"
                    is UnpackProgressState.Error -> "Could not unpack ${s.itemName}"
                    UnpackProgressState.Idle -> ""
                }
                val detail = when (val s = state) {
                    is UnpackProgressState.Working -> s.stepLabel
                    is UnpackProgressState.Done -> s.summary
                    is UnpackProgressState.Unconfirmed -> s.reason
                    is UnpackProgressState.Error -> s.reason
                    UnpackProgressState.Idle -> ""
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = content,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = content,
                )
                val unconfirmed = state as? UnpackProgressState.Unconfirmed
                if (unconfirmed != null) {
                    FlowRow(
                        modifier = Modifier.padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ThemedButton(
                            onClick = { host.takeUnpackedBox(unconfirmed.boxLocalId) },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("inventory_unpack_banner_take_box"),
                            variant = ThemedButtonVariant.PRIMARY,
                        ) {
                            Text(stringResource(R.string.social_info_take_box))
                        }
                        ThemedButton(
                            onClick = { confirmDeleteUnpackedBox = true },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("inventory_unpack_banner_delete_box"),
                            variant = ThemedButtonVariant.OUTLINED,
                        ) {
                            Text(stringResource(R.string.social_info_delete_box), color = content)
                        }
                    }
                }
            }
            if (state !is UnpackProgressState.Working) {
                ThemedIconButton(
                    onClick = host::dismissUnpackProgress,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("inventory_unpack_banner_dismiss"),
                ) {
                    Icon(Icons.Filled.Close, contentDescription = "Dismiss unpack status", tint = content)
                }
            }
        }
    }

    if (confirmDeleteUnpackedBox && unconfirmedState != null) {
        ConfirmDestructiveDialog(
            title = stringResource(R.string.social_info_delete_box_confirm_title),
            message = if (unconfirmedState.hasNoCopyContents) {
                stringResource(R.string.social_info_delete_box_confirm_no_copy_message, unconfirmedState.itemName)
            } else {
                stringResource(R.string.social_info_delete_box_confirm_message, unconfirmedState.itemName)
            },
            confirmLabel = stringResource(R.string.social_info_delete_box),
            onConfirm = {
                confirmDeleteUnpackedBox = false
                host.deleteUnpackedBox(unconfirmedState.boxLocalId)
            },
            onDismiss = { confirmDeleteUnpackedBox = false },
            confirmTestTag = "inventory_unpack_delete_box_confirm",
            dismissTestTag = "inventory_unpack_delete_box_dismiss",
        )
    }
}
