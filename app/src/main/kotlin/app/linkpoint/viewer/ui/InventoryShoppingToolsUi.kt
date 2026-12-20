package app.linkpoint.viewer.ui

import android.content.ClipData
import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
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
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.toClipEntry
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
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.viewer.R
import app.linkpoint.viewer.UnpackProgressState
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.NotecardDraft
import app.linkpoint.viewer.data.NotecardDraftKey
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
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
import kotlinx.coroutines.delay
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

private const val MAX_SAVEABLE_NOTECARD_TEXT_CHARS = 131_072
private const val NOTECARD_DRAFT_SAVE_DEBOUNCE_MS = 400L
private const val MAX_SAVEABLE_RAW_ITEM_BLOCK_CHARS = 4_096
private const val EMBEDDED_ITEM_SAVER_STRIDE = 8

private fun encodeEmbeddedItemsForBundle(items: List<NotecardEmbeddedItem>): List<Any?> {
    if (items.isEmpty()) return emptyList()
    val flat = ArrayList<Any?>(items.size * EMBEDDED_ITEM_SAVER_STRIDE)
    for (item in items) {
        flat.add(item.extCharIndex)
        flat.add(item.itemId.toString())
        flat.add(item.name)
        flat.add(item.description)
        flat.add(item.assetType)
        flat.add(item.invType)
        flat.add(item.assetId?.toString())
        flat.add(item.rawInvItemBlock?.takeIf { it.length <= MAX_SAVEABLE_RAW_ITEM_BLOCK_CHARS })
    }
    return flat
}

private fun decodeEmbeddedItemsFromBundle(raw: List<Any?>): List<NotecardEmbeddedItem> {
    if (raw.size < EMBEDDED_ITEM_SAVER_STRIDE || raw.size % EMBEDDED_ITEM_SAVER_STRIDE != 0) {
        return emptyList()
    }
    val out = ArrayList<NotecardEmbeddedItem>(raw.size / EMBEDDED_ITEM_SAVER_STRIDE)
    var i = 0
    while (i + EMBEDDED_ITEM_SAVER_STRIDE <= raw.size) {
        val extCharIndex = (raw[i] as? Number)?.toInt() ?: return emptyList()
        val itemIdStr = raw[i + 1] as? String ?: return emptyList()
        val itemId = runCatching { UUID.fromString(itemIdStr) }.getOrNull() ?: return emptyList()
        val name = raw[i + 2] as? String ?: return emptyList()
        val description = raw[i + 3] as? String ?: ""
        val assetType = (raw[i + 4] as? Number)?.toInt() ?: -1
        val invType = (raw[i + 5] as? Number)?.toInt() ?: -1
        val assetId = (raw[i + 6] as? String)?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        val rawInvItemBlock = raw[i + 7] as? String
        out.add(
            NotecardEmbeddedItem(
                extCharIndex = extCharIndex,
                itemId = itemId,
                name = name,
                description = description,
                assetType = assetType,
                invType = invType,
                assetId = assetId,
                rawInvItemBlock = rawInvItemBlock,
            ),
        )
        i += EMBEDDED_ITEM_SAVER_STRIDE
    }
    return out
}

internal val NotecardEmbeddedItemListSaver: Saver<List<NotecardEmbeddedItem>, Any> = listSaver(
    save = { items -> encodeEmbeddedItemsForBundle(items) },
    restore = { saved -> decodeEmbeddedItemsFromBundle(saved) },
)

/**
 * [Saver] for [NotecardEditMode] that persists only compact Bundle-safe identifiers and text
 * (omitting raw `embeddedItemsBlock` bytes to prevent `TransactionTooLargeException`) and resolves
 * the [InventoryItem] via [findItem] on restore, returning `null` cleanly if the item was deleted.
 */
internal fun notecardEditModeSaver(
    findItem: (UUID) -> InventoryItem?,
): Saver<NotecardEditMode?, Any> = Saver(
    save = { mode ->
        when (mode) {
            null -> emptyList<Any?>()

            is NotecardEditMode.Create -> listOf("create", mode.folderId.toString())

            is NotecardEditMode.Edit -> {
                val safeInitialText = mode.initialText.take(MAX_SAVEABLE_NOTECARD_TEXT_CHARS)
                val encodedItems = encodeEmbeddedItemsForBundle(mode.embeddedItems)
                val payload = ArrayList<Any?>(4 + encodedItems.size)
                payload.add("edit")
                payload.add(mode.item.id.toString())
                payload.add(safeInitialText)
                payload.add(mode.embeddedItemCount)
                payload.addAll(encodedItems)
                payload
            }
        }
    },
    restore = { saved ->
        val list = saved as? List<*> ?: return@Saver null
        val kind = list.firstOrNull() as? String ?: return@Saver null
        when (kind) {
            "create" -> {
                val folderIdStr = list.getOrNull(1) as? String ?: return@Saver null
                val folderId = runCatching { UUID.fromString(folderIdStr) }.getOrNull() ?: return@Saver null
                NotecardEditMode.Create(folderId)
            }

            "edit" -> {
                val itemIdStr = list.getOrNull(1) as? String ?: return@Saver null
                val itemId = runCatching { UUID.fromString(itemIdStr) }.getOrNull() ?: return@Saver null
                val item = findItem(itemId) ?: return@Saver null
                val initialText = list.getOrNull(2) as? String ?: ""
                val embeddedItemCount = (list.getOrNull(3) as? Number)?.toInt() ?: 0
                val embeddedItems = if (list.size > 4) {
                    decodeEmbeddedItemsFromBundle(list.subList(4, list.size))
                } else {
                    emptyList()
                }
                NotecardEditMode.Edit(
                    item = item,
                    initialText = initialText,
                    embeddedItemsBlock = null,
                    embeddedItemCount = maxOf(embeddedItemCount, embeddedItems.size),
                    embeddedItems = embeddedItems,
                )
            }

            else -> null
        }
    },
)

internal object NotecardEditorLogic {
    const val DEFAULT_NEW_NOTECARD_TITLE = "New Notecard"

    fun hasUnsavedEdits(
        mode: NotecardEditMode,
        title: String,
        body: String,
        attachmentsChanged: Boolean = false,
        defaultTitle: String = DEFAULT_NEW_NOTECARD_TITLE,
    ): Boolean = when (mode) {
        is NotecardEditMode.Edit -> body != NotecardParser.encodeBodyForEditing(
            bodyText = mode.initialText,
            embeddedItems = mode.embeddedItems,
        ) || attachmentsChanged

        is NotecardEditMode.Create -> body.isNotEmpty() || title.trim() != defaultTitle || attachmentsChanged
    }

    fun resolveWireBody(
        mode: NotecardEditMode,
        editedBody: String,
        attachments: List<NotecardEmbeddedItem>,
        attachmentsChanged: Boolean,
    ): String {
        val markerSource = when {
            mode is NotecardEditMode.Edit && !attachmentsChanged -> mode.initialText
            attachments.isEmpty() -> ""
            else -> attachments.joinToString(separator = "") { NotecardParser.markerForIndex(it.extCharIndex) }
        }
        return NotecardParser.restoreEmbeddedMarkers(
            editedText = editedBody,
            originalBodyText = markerSource,
            embeddedItems = attachments,
        )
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

    fun formatZoomState(zoom: Float, pan: Offset): UiText {
        val zoomMult = AccessibleControlsDefaults.formatMultiplier(clampZoom(zoom))
        return if (zoom > 1.01f && (pan.x != 0f || pan.y != 0f)) {
            UiText.StringResource(R.string.commerce_inv_texture_zoom_panned_state, zoomMult)
        } else {
            UiText.StringResource(R.string.commerce_inv_texture_zoom_state, zoomMult)
        }
    }

    data class PreviewSemanticsLabels(
        val zoomIn: String,
        val zoomOut: String,
        val panLeft: String,
        val panRight: String,
        val panUp: String,
        val panDown: String,
        val resetView: String,
    )

    fun buildPreviewSemantics(
        itemName: String,
        zoom: Float,
        pan: Offset,
        onZoomIn: () -> Unit,
        onZoomOut: () -> Unit,
        onPan: (dx: Float, dy: Float) -> Unit,
        onReset: () -> Unit,
        previewDescription: String,
        zoomStateDescription: String,
        labels: PreviewSemanticsLabels,
    ): SemanticsPropertyReceiver.() -> Unit = {
        contentDescription = previewDescription
        stateDescription = zoomStateDescription
        customActions = buildList {
            if (zoom < MAX_ZOOM - 0.01f) {
                add(
                    CustomAccessibilityAction(labels.zoomIn) {
                        onZoomIn()
                        true
                    },
                )
            }
            if (zoom > MIN_ZOOM + 0.01f) {
                add(
                    CustomAccessibilityAction(labels.zoomOut) {
                        onZoomOut()
                        true
                    },
                )
            }
            if (zoom > 1.01f) {
                add(
                    CustomAccessibilityAction(labels.panLeft) {
                        onPan(PAN_STEP, 0f)
                        true
                    },
                )
                add(
                    CustomAccessibilityAction(labels.panRight) {
                        onPan(-PAN_STEP, 0f)
                        true
                    },
                )
                add(
                    CustomAccessibilityAction(labels.panUp) {
                        onPan(0f, PAN_STEP)
                        true
                    },
                )
                add(
                    CustomAccessibilityAction(labels.panDown) {
                        onPan(0f, -PAN_STEP)
                        true
                    },
                )
                add(
                    CustomAccessibilityAction(labels.resetView) {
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
    val context = LocalContext.current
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

    val noAssetUuidError = stringResource(R.string.commerce_inv_texture_no_asset_uuid)
    val downloadFailedError = stringResource(R.string.commerce_inv_texture_download_failed)
    val bufferEmptyError = stringResource(R.string.commerce_inv_texture_buffer_empty)
    val loadFailedError = stringResource(R.string.commerce_inv_texture_load_failed)
    val inv by host.session.inventory.collectAsState()
    val resolved = inv.resolveItem(item)
    val assetId = resolved.assetId.takeUnless { resolved.assetType == InventoryActionLogic.ASSET_LINK }
    LaunchedEffect(assetId, reloadNonce) {
        if (assetId == null) {
            loading = false
            error = noAssetUuidError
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
                error = downloadFailedError
            } else {
                val bmp = withContext(Dispatchers.Default) { textureDataToImageBitmap(decoded) }
                if (bmp == null) {
                    error = bufferEmptyError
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
            error = e.message ?: loadFailedError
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
                            previewDescription = stringResource(R.string.commerce_inv_texture_preview_cd, item.name),
                            zoomStateDescription = TexturePreviewAccessibility.formatZoomState(zoom, pan).asString(),
                            labels = TexturePreviewAccessibility.PreviewSemanticsLabels(
                                zoomIn = stringResource(R.string.world_map_action_zoom_in),
                                zoomOut = stringResource(R.string.world_map_action_zoom_out),
                                panLeft = stringResource(R.string.commerce_inv_pan_left_cd),
                                panRight = stringResource(R.string.commerce_inv_pan_right_cd),
                                panUp = stringResource(R.string.commerce_inv_pan_up_cd),
                                panDown = stringResource(R.string.commerce_inv_pan_down_cd),
                                resetView = stringResource(R.string.commerce_inv_reset_view_cd),
                            ),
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
                                label = stringResource(R.string.commerce_inv_decoding_j2k_texture),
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
                                contentDescription = stringResource(R.string.shell_bug_report_preview_of_cd, item.name),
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
                        label = stringResource(R.string.commerce_inv_alpha_chip),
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
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = stringResource(R.string.commerce_inv_pan_left_cd))
                        }
                        ThemedIconButton(
                            onClick = { applyPan(0f, TexturePreviewAccessibility.PAN_STEP) },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("texture_preview_pan_up"),
                        ) {
                            Icon(Icons.Filled.KeyboardArrowUp, contentDescription = stringResource(R.string.commerce_inv_pan_up_cd))
                        }
                        ThemedIconButton(
                            onClick = { applyPan(0f, -TexturePreviewAccessibility.PAN_STEP) },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("texture_preview_pan_down"),
                        ) {
                            Icon(Icons.Filled.KeyboardArrowDown, contentDescription = stringResource(R.string.commerce_inv_pan_down_cd))
                        }
                        ThemedIconButton(
                            onClick = { applyPan(-TexturePreviewAccessibility.PAN_STEP, 0f) },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("texture_preview_pan_right"),
                        ) {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = stringResource(R.string.commerce_inv_pan_right_cd))
                        }
                        ThemedIconButton(
                            onClick = resetView,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("texture_preview_pan_reset"),
                        ) {
                            Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.commerce_inv_reset_zoom_pan_cd))
                        }
                    }
                }
                Text(
                    text = stringResource(
                        R.string.commerce_texture_dimensions_format,
                        texWidth,
                        texHeight,
                        if (hasAlpha) {
                            stringResource(R.string.commerce_texture_rgba_alpha)
                        } else {
                            stringResource(R.string.commerce_texture_rgb_opaque)
                        },
                    ),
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
                    val textureUuidClipLabel =
                        stringResource(R.string.commerce_texture_uuid_clip_label)
                    ThemedButton(
                        onClick = {
                            scope.launch {
                                clipboard.setClipEntry(
                                    ClipData.newPlainText(textureUuidClipLabel, assetId.toString())
                                        .toClipEntry(),
                                )
                                copiedNotice = true
                            }
                        },
                        modifier = Modifier.testTag("texture_preview_copy_uuid"),
                        variant = ThemedButtonVariant.TEXT,
                    ) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            if (copiedNotice) {
                                stringResource(R.string.commerce_upload_copied)
                            } else {
                                stringResource(R.string.commerce_upload_copy_uuid)
                            },
                        )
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
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme
    val isCreate = mode is NotecardEditMode.Create
    val sessionState by host.session.state.collectAsState()
    val isConnected = sessionState == ConnectionState.CONNECTED
    val defaultNewTitle = stringResource(R.string.commerce_notecard_new_title)
    val saveFailedFallback = stringResource(R.string.commerce_notecard_save_failed)
    val disconnectedNotice = stringResource(R.string.shell_reconnecting_simulator_notice)
    val editorKey = remember(mode) {
        when (mode) {
            is NotecardEditMode.Create -> "create:${mode.folderId}"
            is NotecardEditMode.Edit -> "edit:${mode.item.id}"
        }
    }
    val initialBody = remember(mode) {
        when (mode) {
            is NotecardEditMode.Create -> ""

            is NotecardEditMode.Edit -> NotecardParser.encodeBodyForEditing(
                bodyText = mode.initialText,
                embeddedItems = mode.embeddedItems,
            )
        }
    }
    val look = LocalLinkpointLook.current
    val initialAttachments = remember(mode) {
        when (mode) {
            is NotecardEditMode.Create -> emptyList()
            is NotecardEditMode.Edit -> mode.embeddedItems
        }
    }
    var title by rememberSaveable(editorKey) {
        mutableStateOf(
            when (mode) {
                is NotecardEditMode.Create -> defaultNewTitle
                is NotecardEditMode.Edit -> mode.item.name
            },
        )
    }
    var body by rememberSaveable(editorKey) { mutableStateOf(initialBody) }
    var attachments by rememberSaveable(editorKey, stateSaver = NotecardEmbeddedItemListSaver) {
        mutableStateOf(initialAttachments)
    }
    var attachmentsModified by rememberSaveable(editorKey) { mutableStateOf(false) }
    var showAttachPicker by rememberSaveable(editorKey) { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var showDiscardConfirm by rememberSaveable(editorKey) { mutableStateOf(false) }

    // Persistent draft (account-scoped store; title/body only, embedded-item
    // blocks are never persisted): restore once on open, debounce-save
    // meaningful edits, flush on dispose, clear on save/discard below.
    val draftKey = remember(mode) {
        when (mode) {
            is NotecardEditMode.Create -> NotecardDraftKey.Create(mode.folderId)
            is NotecardEditMode.Edit -> NotecardDraftKey.Edit(mode.item.id)
        }
    }
    val draftAccountKey = remember(editorKey) { host.activeAccountKey() }
    val initialTitle = remember(editorKey) {
        when (mode) {
            is NotecardEditMode.Create -> defaultNewTitle
            is NotecardEditMode.Edit -> mode.item.name
        }
    }
    var draftRestored by remember(editorKey) { mutableStateOf(false) }
    var draftCleared by remember(editorKey) { mutableStateOf(false) }
    fun persistDraft(draftTitle: String, draftBody: String) {
        val draft = NotecardDraft(draftKey, draftTitle, draftBody, System.currentTimeMillis())
        if (draft.hasMeaningfulChanges(isCreate, defaultNewTitle, initialBody)) {
            host.notecardDraftStore.save(draftAccountKey, draftKey, draft)
        } else {
            host.notecardDraftStore.clear(draftAccountKey, draftKey)
        }
    }
    val latestTitle by rememberUpdatedState(title)
    val latestBody by rememberUpdatedState(body)
    val latestDraftRestored by rememberUpdatedState(draftRestored)
    val latestDraftCleared by rememberUpdatedState(draftCleared)
    LaunchedEffect(editorKey) {
        val draft = withContext(Dispatchers.IO) {
            host.notecardDraftStore.load(draftAccountKey, draftKey)
        }
        if (draft != null &&
            draft.hasMeaningfulChanges(isCreate, defaultNewTitle, initialBody) &&
            latestTitle == initialTitle && latestBody == initialBody
        ) {
            if (isCreate) title = draft.title
            body = draft.bodyText
        }
        draftRestored = true
    }
    LaunchedEffect(editorKey, title, body, draftRestored, draftCleared) {
        if (!draftRestored || draftCleared) return@LaunchedEffect
        delay(NOTECARD_DRAFT_SAVE_DEBOUNCE_MS)
        withContext(Dispatchers.IO) { persistDraft(title, body) }
    }
    DisposableEffect(editorKey) {
        onDispose {
            if (latestDraftRestored && !latestDraftCleared) {
                persistDraft(latestTitle, latestBody)
            }
        }
    }

    val attachmentsChanged = remember(attachments, initialAttachments, attachmentsModified) {
        attachmentsModified || attachments != initialAttachments
    }
    val byteCount = remember(mode, body, attachments, attachmentsChanged) {
        val payloadText = NotecardEditorLogic.resolveWireBody(
            mode = mode,
            editedBody = body,
            attachments = attachments,
            attachmentsChanged = attachmentsChanged,
        )
        NotecardParser.utf8ByteCount(payloadText)
    }
    val isOverLimit = byteCount > NotecardParser.MAX_NOTECARD_BODY_BYTES
    val isDirty = isCreate || body != initialBody || attachmentsChanged
    val hasUnsavedEdits = NotecardEditorLogic.hasUnsavedEdits(
        mode = mode,
        title = title,
        body = body,
        attachmentsChanged = attachmentsChanged,
        defaultTitle = defaultNewTitle,
    )
    val canSave = InventoryActionLogic.canSaveNotecard(
        isCreate = isCreate,
        title = title,
        body = body,
        initialBody = initialBody,
        saving = saving,
        attachmentsChanged = attachmentsChanged,
        byteCount = byteCount,
        maxBytes = NotecardParser.MAX_NOTECARD_BODY_BYTES,
        isConnected = isConnected,
    )
    val dismissAction = NotecardEditorLogic.dismissAction(saving = saving, hasUnsavedEdits = hasUnsavedEdits)
    val requestDismiss = {
        when (dismissAction) {
            NotecardEditorDismissAction.BLOCK -> Unit
            NotecardEditorDismissAction.CONFIRM_DISCARD -> showDiscardConfirm = true
            NotecardEditorDismissAction.DISMISS -> onDismiss()
        }
    }

    DisposableEffect(host.worldInput) {
        onDispose { host.worldInput.textInputFocused = false }
    }

    ThemedDialog(
        title = if (isCreate) {
            defaultNewTitle
        } else {
            stringResource(R.string.commerce_notecard_edit_title, (mode as NotecardEditMode.Edit).item.name)
        },
        onDismissRequest = requestDismiss,
        canDismiss = dismissAction == NotecardEditorDismissAction.DISMISS,
        onDismissBlocked = {
            if (dismissAction == NotecardEditorDismissAction.CONFIRM_DISCARD) {
                showDiscardConfirm = true
            }
        },
        modifier = Modifier.testTag("notecard_editor_dialog"),
        confirmButton = {
            ThemedButton(
                enabled = canSave,
                onClick = {
                    if (!host.session.isConnected()) {
                        error = disconnectedNotice
                        return@ThemedButton
                    }
                    if (byteCount > NotecardParser.MAX_NOTECARD_BODY_BYTES) {
                        error = context.getString(
                            R.string.commerce_notecard_body_too_large,
                            NotecardParser.MAX_NOTECARD_BODY_BYTES,
                            byteCount - NotecardParser.MAX_NOTECARD_BODY_BYTES,
                        )
                        return@ThemedButton
                    }
                    scope.launch {
                        saving = true
                        error = null
                        try {
                            when (mode) {
                                is NotecardEditMode.Create -> {
                                    val wireBody = NotecardEditorLogic.resolveWireBody(
                                        mode = mode,
                                        editedBody = body,
                                        attachments = attachments,
                                        attachmentsChanged = attachmentsChanged,
                                    )
                                    val serializedBlock = if (attachments.isNotEmpty()) {
                                        NotecardParser.serializeEmbeddedItems(attachments)
                                    } else {
                                        null
                                    }
                                    val _ = host.session.createNotecardAsync(
                                        folderId = mode.folderId,
                                        name = title.trim(),
                                        bodyText = wireBody,
                                        embeddedItemsBlock = serializedBlock,
                                    )
                                    draftCleared = true
                                    withContext(Dispatchers.IO) {
                                        host.notecardDraftStore.clear(draftAccountKey, draftKey)
                                    }
                                    onSaved(wireBody)
                                }

                                is NotecardEditMode.Edit -> {
                                    val restoredBody = NotecardEditorLogic.resolveWireBody(
                                        mode = mode,
                                        editedBody = body,
                                        attachments = attachments,
                                        attachmentsChanged = attachmentsChanged,
                                    )
                                    val blockToSave = if (!attachmentsChanged && mode.embeddedItemsBlock != null) {
                                        mode.embeddedItemsBlock
                                    } else {
                                        NotecardParser.serializeEmbeddedItems(attachments)
                                    }
                                    val _ = host.session.saveNotecardText(
                                        item = mode.item,
                                        plainText = restoredBody,
                                        embeddedItemsBlock = blockToSave,
                                        preserveExistingEmbeddedItems = false,
                                    )
                                    draftCleared = true
                                    withContext(Dispatchers.IO) {
                                        host.notecardDraftStore.clear(draftAccountKey, draftKey)
                                    }
                                    onSaved(restoredBody)
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = e.message ?: saveFailedFallback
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
                        label = stringResource(R.string.commerce_notecard_saving_label),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.commerce_inventory_shopping_too_saving))
                } else {
                    Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        stringResource(
                            if (isCreate) R.string.commerce_notecard_create_action else R.string.commerce_notecard_save_action,
                        ),
                    )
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
            if (!isConnected) {
                SimulatorReconnectingBanner(
                    testTag = "notecard_editor_reconnecting_banner",
                )
            }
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
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("notecard_editor_attachments_section"),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.notecard_embedded_items_header, attachments.size),
                        style = MaterialTheme.typography.titleSmall,
                        color = cs.onSurface,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("notecard_editor_attachments_header"),
                    )
                    ThemedButton(
                        onClick = { showAttachPicker = true },
                        enabled = !saving,
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("notecard_editor_attach_button"),
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.notecard_editor_attach_item))
                    }
                }
                if (attachments.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 160.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        attachments.forEachIndexed { index, embedded ->
                            Surface(
                                shape = look.cardShape,
                                color = cs.surfaceContainerLow,
                                border = BorderStroke(1.dp, cs.outlineVariant),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("notecard_editor_attachment_row_$index"),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = NotecardReaderLogic.iconForAssetType(embedded.assetType),
                                        contentDescription = null,
                                        tint = cs.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Text(
                                            text = embedded.name,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = cs.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = stringResource(NotecardReaderLogic.typeLabelResForAssetType(embedded.assetType)),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = cs.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    ThemedButton(
                                        onClick = {
                                            val wireBody = NotecardEditorLogic.resolveWireBody(
                                                mode = mode,
                                                editedBody = body,
                                                attachments = attachments,
                                                attachmentsChanged = attachmentsChanged,
                                            )
                                            val (updatedWireBody, updatedItems) = NotecardParser.removeEmbeddedItem(
                                                bodyText = wireBody,
                                                embeddedItems = attachments,
                                                removeIndex = index,
                                            )
                                            body = NotecardParser.encodeBodyForEditing(updatedWireBody, updatedItems)
                                            attachments = updatedItems
                                            attachmentsModified = true
                                        },
                                        enabled = !saving,
                                        variant = ThemedButtonVariant.TEXT,
                                        modifier = Modifier
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                            .testTag("notecard_editor_remove_attachment_$index"),
                                    ) {
                                        Text(stringResource(R.string.notecard_editor_remove_item))
                                    }
                                }
                            }
                        }
                    }
                }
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
                    text = stringResource(
                        R.string.commerce_inventory_shopping_too_bytes_utf_8,
                        byteCount,
                        NotecardParser.MAX_NOTECARD_BODY_BYTES,
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isOverLimit) cs.error else cs.onSurfaceVariant,
                    modifier = Modifier.testTag("notecard_editor_size_counter"),
                )
                if (isDirty) {
                    Text(
                        text = stringResource(
                            if (isCreate) {
                                R.string.commerce_notecard_ready_to_create
                            } else {
                                R.string.commerce_notecard_unsaved_changes
                            },
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.primary,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
            if (isOverLimit) {
                Text(
                    text = stringResource(
                        R.string.commerce_notecard_body_too_large,
                        NotecardParser.MAX_NOTECARD_BODY_BYTES,
                        byteCount - NotecardParser.MAX_NOTECARD_BODY_BYTES,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.error,
                    modifier = Modifier
                        .linkpointPoliteStatus()
                        .testTag("notecard_editor_size_error"),
                )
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

    if (showAttachPicker) {
        NotecardAttachmentPickerSheet(
            host = host,
            onSelectItem = { picked ->
                val wireBody = NotecardEditorLogic.resolveWireBody(
                    mode = mode,
                    editedBody = body,
                    attachments = attachments,
                    attachmentsChanged = attachmentsChanged,
                )
                val (updatedWireBody, updatedItems) = NotecardParser.appendEmbeddedItem(
                    bodyText = wireBody,
                    embeddedItems = attachments,
                    item = picked,
                )
                body = NotecardParser.encodeBodyForEditing(updatedWireBody, updatedItems)
                attachments = updatedItems
                attachmentsModified = true
            },
            onDismiss = { showAttachPicker = false },
        )
    }

    if (showDiscardConfirm) {
        val displayName = when (mode) {
            is NotecardEditMode.Edit -> mode.item.name
            is NotecardEditMode.Create -> title.trim().ifBlank { defaultNewTitle }
        }
        ConfirmDestructiveDialog(
            title = stringResource(R.string.commerce_notecard_discard_title),
            message = stringResource(R.string.commerce_notecard_discard_body, displayName),
            confirmLabel = stringResource(R.string.world_lsl_script_editor_discard_confirm),
            dismissLabel = stringResource(R.string.world_lsl_script_editor_discard_keep),
            onConfirm = {
                showDiscardConfirm = false
                draftCleared = true
                host.notecardDraftStore.clear(draftAccountKey, draftKey)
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
                    label = stringResource(R.string.unpack_banner_working_label),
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
                    is UnpackProgressState.Working -> stringResource(R.string.unpack_banner_working_title, s.itemName)
                    is UnpackProgressState.Done -> stringResource(R.string.unpack_banner_done_title, s.itemName)
                    is UnpackProgressState.Unconfirmed -> stringResource(R.string.unpack_banner_unconfirmed_title)
                    is UnpackProgressState.Error -> stringResource(R.string.unpack_banner_error_title, s.itemName)
                    UnpackProgressState.Idle -> ""
                }
                val detail = when (val s = state) {
                    is UnpackProgressState.Working -> s.stepLabel.asString()
                    is UnpackProgressState.Done -> s.summary.asString()
                    is UnpackProgressState.Unconfirmed -> s.reason.asString()
                    is UnpackProgressState.Error -> s.reason.asString()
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
                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.commerce_inv_dismiss_unpack_cd), tint = content)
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
