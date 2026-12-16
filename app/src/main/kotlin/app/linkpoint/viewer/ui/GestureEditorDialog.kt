package app.linkpoint.viewer.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Animation
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.HourglassBottom
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryItemPropertiesUpdate
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.net.Messages
import app.linkpoint.core.tools.ActiveGesture
import app.linkpoint.core.tools.GestureAsset
import app.linkpoint.core.tools.GestureEngine
import app.linkpoint.core.tools.GestureStep
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

/** Mode for [GestureEditorDialog]: creating a new gesture or editing/inspecting an existing one. */
sealed interface GestureEditMode {
    data class Create(val folderId: UUID) : GestureEditMode

    data class Edit(
        val item: InventoryItem,
        val initialAsset: GestureAsset,
        val initiallyActive: Boolean,
        val readOnly: Boolean = false,
        val readOnlyReason: String? = null,
    ) : GestureEditMode
}

internal enum class GestureEditorDismissAction {
    BLOCK,
    CONFIRM_DISCARD,
    DISMISS,
}

internal enum class GestureStepKind {
    ANIMATION,
    SOUND,
    CHAT,
    WAIT,
}

internal data class GestureStepEditorRequest(
    val kind: GestureStepKind,
    val editIndex: Int? = null,
    val initialStep: GestureStep? = null,
)

/**
 * Pure, testable state and validation rules for [GestureEditorDialog].
 */
internal object GestureEditorLogic {
    const val DEFAULT_NEW_GESTURE_NAME = "New Gesture"
    const val MAX_STEPS = GestureEngine.MAX_STEPS
    const val MAX_WAIT_SECONDS = GestureEngine.MAX_WAIT_SECONDS

    /**
     * Returns a user-facing read-only explanation when [item] cannot be saved (Library or no-modify),
     * or `null` when the resident can edit and upload it.
     */
    fun resolveReadOnlyReason(item: InventoryItem, isLibraryItem: Boolean): String? = when {
        isLibraryItem -> "Library gestures are read-only. Copy this gesture to your inventory to edit it."
        !item.canModify -> "This gesture does not have Modify permission and cannot be edited."
        else -> null
    }

    /**
     * Resolve the target inventory folder for newly created gestures: prefers the non-Library
     * Gestures system folder (`typeDefault == 21`), falling back to [InventoryState.rootFolderId].
     */
    fun resolveTargetGestureFolderId(inv: InventoryState): UUID? {
        val systemFolder = inv.folders.values.firstOrNull { folder ->
            folder.typeDefault == InventoryActionLogic.ASSET_GESTURE && !inv.isLibraryFolder(folder.id)
        }
        return systemFolder?.id ?: inv.rootId
    }

    fun hasUnsavedEdits(
        mode: GestureEditMode,
        name: String,
        description: String,
        trigger: String,
        replaceWith: String,
        steps: List<GestureStep>,
        active: Boolean,
    ): Boolean = when (mode) {
        is GestureEditMode.Edit -> {
            if (mode.readOnly) {
                false
            } else {
                description != mode.item.description ||
                    trigger != mode.initialAsset.trigger ||
                    replaceWith != mode.initialAsset.replaceWith ||
                    steps != mode.initialAsset.steps ||
                    active != mode.initiallyActive
            }
        }

        is GestureEditMode.Create -> {
            name.trim() != DEFAULT_NEW_GESTURE_NAME ||
                description.isNotBlank() ||
                trigger.isNotBlank() ||
                replaceWith.isNotBlank() ||
                steps.isNotEmpty() ||
                active
        }
    }

    fun canSave(
        mode: GestureEditMode,
        name: String,
        hasUnsavedEdits: Boolean,
        saving: Boolean,
        steps: List<GestureStep>,
    ): Boolean {
        if (saving) return false
        if (steps.size > MAX_STEPS) return false
        return when (mode) {
            is GestureEditMode.Create -> name.trim().isNotEmpty()
            is GestureEditMode.Edit -> !mode.readOnly && hasUnsavedEdits
        }
    }

    fun dismissAction(
        saving: Boolean,
        hasUnsavedEdits: Boolean,
    ): GestureEditorDismissAction = when {
        saving -> GestureEditorDismissAction.BLOCK
        hasUnsavedEdits -> GestureEditorDismissAction.CONFIRM_DISCARD
        else -> GestureEditorDismissAction.DISMISS
    }

    fun addStep(steps: List<GestureStep>, step: GestureStep): List<GestureStep> {
        if (steps.size >= MAX_STEPS) return steps
        return steps + sanitizeStep(step)
    }

    fun updateStep(steps: List<GestureStep>, index: Int, step: GestureStep): List<GestureStep> {
        if (index !in steps.indices) return steps
        return steps.toMutableList().apply { set(index, sanitizeStep(step)) }
    }

    fun removeStep(steps: List<GestureStep>, index: Int): List<GestureStep> {
        if (index !in steps.indices) return steps
        return steps.toMutableList().apply { val _ = removeAt(index) }
    }

    fun moveStep(steps: List<GestureStep>, fromIndex: Int, toIndex: Int): List<GestureStep> {
        if (fromIndex !in steps.indices || toIndex !in steps.indices || fromIndex == toIndex) return steps
        return steps.toMutableList().apply {
            val moved = removeAt(fromIndex)
            add(toIndex, moved)
        }
    }

    fun sanitizeStep(step: GestureStep): GestureStep = when (step) {
        is GestureStep.Animation -> step.copy(name = GestureEngine.sanitizeSingleLine(step.name))

        is GestureStep.Sound -> step.copy(name = GestureEngine.sanitizeSingleLine(step.name))

        is GestureStep.Chat -> step.copy(text = GestureEngine.sanitizeSingleLine(step.text))

        is GestureStep.Wait -> {
            val safeSeconds = if (step.waitSeconds.isFinite()) step.waitSeconds.coerceIn(0f, MAX_WAIT_SECONDS) else 0f
            step.copy(waitSeconds = safeSeconds)
        }
    }

    /**
     * Build the uploadable [GestureAsset] from editor fields, preserving existing `key` and `mask`
     * shortcut header values in [GestureEditMode.Edit], sanitizing single-line text, clamping waits,
     * and capping steps at [MAX_STEPS].
     */
    fun buildAsset(
        mode: GestureEditMode,
        trigger: String,
        replaceWith: String,
        steps: List<GestureStep>,
    ): GestureAsset {
        val baseKey = (mode as? GestureEditMode.Edit)?.initialAsset?.key ?: 0
        val baseMask = (mode as? GestureEditMode.Edit)?.initialAsset?.mask ?: 0
        return GestureAsset(
            version = GestureEngine.VERSION,
            key = baseKey,
            mask = baseMask,
            trigger = GestureEngine.sanitizeSingleLine(trigger),
            replaceWith = GestureEngine.sanitizeSingleLine(replaceWith),
            steps = steps.map(::sanitizeStep).take(MAX_STEPS),
        )
    }

    /**
     * Filter inventory items to [assetType] (`ASSET_ANIMATION` or `ASSET_SOUND`) with a non-null
     * asset UUID and optional case-insensitive substring [query] on name or description.
     */
    fun filterPickerItems(
        items: Collection<InventoryItem>,
        assetType: Int,
        query: String,
    ): List<InventoryItem> {
        val q = query.trim()
        return items.asSequence()
            .filter { it.assetType == assetType && it.assetId != null && it.assetId != Messages.NULL_UUID }
            .filter { item ->
                q.isEmpty() ||
                    item.name.contains(q, ignoreCase = true) ||
                    item.description.contains(q, ignoreCase = true)
            }
            .sortedBy { it.name.lowercase(Locale.ROOT) }
            .toList()
    }

    fun stepTypeLabel(step: GestureStep): String = when (step) {
        is GestureStep.Animation -> if (step.stop) "Stop Animation" else "Start Animation"
        is GestureStep.Sound -> "Sound"
        is GestureStep.Chat -> "Chat"
        is GestureStep.Wait -> "Wait"
    }

    fun stepSummary(step: GestureStep): String = when (step) {
        is GestureStep.Animation -> step.name.ifBlank { step.assetId.toString().take(8) }

        is GestureStep.Sound -> step.name.ifBlank { step.assetId.toString().take(8) }

        is GestureStep.Chat -> step.text.ifBlank { "—" }

        is GestureStep.Wait -> buildString {
            if (step.waitForTime) {
                val formatted = String.format(Locale.US, "%.1f", step.waitSeconds.coerceIn(0f, MAX_WAIT_SECONDS))
                    .trimEnd('0')
                    .trimEnd('.')
                append("${formatted}s")
            }
            if (step.waitForAnimations) {
                if (isNotEmpty()) append(" + ")
                append("Until animations finish")
            }
            if (isEmpty()) append("0s")
        }
    }
}

/**
 * Loads an existing inventory gesture asset (with loading & retry UI) before presenting
 * [GestureEditorDialog] in edit or read-only mode.
 */
@Composable
fun GestureEditorLoaderDialog(
    host: ViewerHost,
    item: InventoryItem,
    onDismiss: () -> Unit,
) {
    val inv by host.session.inventory.collectAsState()
    val activeGestures by host.session.activeGestures.collectAsState()
    val resolved = remember(inv, item) { inv.resolveItem(item) }
    val isLibrary = remember(inv, resolved) { inv.isLibraryItem(resolved) }
    val readOnlyReason = remember(resolved, isLibrary) {
        GestureEditorLogic.resolveReadOnlyReason(resolved, isLibrary)
    }
    val initiallyActive = remember(activeGestures, resolved.id) {
        activeGestures.any { it.itemId == resolved.id }
    }

    var loading by remember(resolved.id) { mutableStateOf(true) }
    var loadError by remember(resolved.id) { mutableStateOf<String?>(null) }
    var loadedAsset by remember(resolved.id) { mutableStateOf<GestureAsset?>(null) }
    var reloadNonce by remember(resolved.id) { mutableIntStateOf(0) }

    LaunchedEffect(resolved.id, resolved.assetId, reloadNonce) {
        loading = true
        loadError = null
        val assetId = resolved.assetId
        if (assetId == null || assetId == Messages.NULL_UUID) {
            loadedAsset = GestureAsset()
            loading = false
            return@LaunchedEffect
        }
        val fetched = host.session.fetchGestureAsset(assetId)
        if (fetched != null) {
            loadedAsset = fetched
        } else {
            val activeFallback = activeGestures.firstOrNull { it.itemId == resolved.id && it.loaded }
            if (activeFallback != null) {
                loadedAsset = GestureAsset(
                    version = GestureEngine.VERSION,
                    trigger = activeFallback.trigger,
                    replaceWith = activeFallback.replaceWith,
                    steps = activeFallback.steps,
                )
            } else {
                loadError = "Could not load gesture asset for \"${resolved.name}\"."
            }
        }
        loading = false
    }

    val asset = loadedAsset
    if (asset != null) {
        GestureEditorDialog(
            host = host,
            mode = GestureEditMode.Edit(
                item = resolved,
                initialAsset = asset,
                initiallyActive = initiallyActive,
                readOnly = readOnlyReason != null,
                readOnlyReason = readOnlyReason,
            ),
            onSaved = { onDismiss() },
            onDismiss = onDismiss,
        )
    } else {
        ThemedDialog(
            title = resolved.name.ifBlank { "Gesture" },
            onDismissRequest = onDismiss,
            modifier = Modifier.testTag("gesture_editor_load_dialog"),
            confirmButton = {
                if (loadError != null && !loading) {
                    ThemedButton(
                        onClick = { reloadNonce++ },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("gesture_editor_load_retry"),
                    ) {
                        Text(stringResource(R.string.action_retry))
                    }
                }
            },
            dismissButton = {
                ThemedButton(
                    onClick = onDismiss,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    variant = ThemedButtonVariant.TEXT,
                ) {
                    Text(stringResource(R.string.social_info_close))
                }
            },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 96.dp, max = 220.dp),
            ) {
                when {
                    loading -> {
                        LinkpointLoadingState(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 24.dp),
                            layout = LinkpointLoadingLayout.Block,
                            label = "Loading gesture…",
                        )
                    }

                    loadError != null -> {
                        Text(
                            text = loadError!!,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { liveRegion = LiveRegionMode.Polite }
                                .testTag("gesture_editor_load_error"),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Create or Edit an Inventory Gesture (`AssetType = 21`) with structured Animation, Sound, Chat,
 * and Wait steps, inventory asset pickers, local draft preview, and `UpdateGestureAgentInventory`
 * capability upload.
 */
@Composable
fun GestureEditorDialog(
    host: ViewerHost,
    mode: GestureEditMode,
    onSaved: () -> Unit,
    onDismiss: () -> Unit,
) {
    val inv by host.session.inventory.collectAsState()
    val allItems = remember(inv.items) { inv.items.values.flatten() }

    // Best-effort preload of Animations (typeDefault == 20) and Sounds (typeDefault == 1) folders for step pickers.
    LaunchedEffect(inv.folders.size) {
        val foldersToLoad = inv.folders.values
            .filter { (it.typeDefault == InventoryActionLogic.ASSET_ANIMATION || it.typeDefault == InventoryActionLogic.ASSET_SOUND) && it.id !in inv.loaded }
            .map { it.id }
        for (folderId in foldersToLoad) {
            try {
                host.session.fetchInventoryFolder(folderId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort preload; already-indexed inventory items remain pickable.
            }
        }
    }

    DisposableEffect(host.worldInput) {
        onDispose { host.worldInput.textInputFocused = false }
    }

    GestureEditorDialogContent(
        mode = mode,
        inventoryItems = allItems,
        textFieldModifier = { Modifier.worldTextInputFocus(host.worldInput) },
        onPreview = { draftAsset, displayName ->
            host.session.executeGestureSteps(
                ActiveGesture(
                    itemId = Messages.NULL_UUID,
                    assetId = Messages.NULL_UUID,
                    name = displayName,
                    trigger = draftAsset.trigger,
                    replaceWith = draftAsset.replaceWith,
                    steps = draftAsset.steps,
                    loaded = true,
                ),
            )
        },
        onSave = { name, description, asset, active ->
            when (mode) {
                is GestureEditMode.Create -> {
                    val _ = host.session.createGestureAsync(
                        folderId = mode.folderId,
                        name = name.trim(),
                        asset = asset,
                        description = description.trim(),
                        activate = active,
                    )
                }

                is GestureEditMode.Edit -> {
                    val assetChanged = asset.trigger != mode.initialAsset.trigger ||
                        asset.replaceWith != mode.initialAsset.replaceWith ||
                        asset.steps != mode.initialAsset.steps
                    var latestItem = mode.item
                    if (assetChanged) {
                        val newAssetId = host.session.saveGestureAsset(mode.item, asset)
                        if (newAssetId != null) {
                            latestItem = latestItem.copy(assetId = newAssetId)
                        }
                    }
                    if (description != mode.item.description) {
                        latestItem = host.session.updateInventoryItemPropertiesAsync(
                            itemId = mode.item.id,
                            update = InventoryItemPropertiesUpdate(description = description.trim().take(127)),
                        )
                    }
                    if (active != mode.initiallyActive) {
                        if (active) {
                            host.session.activateGesture(latestItem)
                        } else {
                            host.session.deactivateGesture(latestItem.id)
                        }
                    }
                }
            }
            onSaved()
        },
        onDismiss = onDismiss,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GestureEditorDialogContent(
    mode: GestureEditMode,
    inventoryItems: List<InventoryItem>,
    onPreview: suspend (GestureAsset, String) -> Unit,
    onSave: suspend (name: String, description: String, asset: GestureAsset, active: Boolean) -> Unit,
    onDismiss: () -> Unit,
    textFieldModifier: () -> Modifier = { Modifier },
) {
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme
    val isCreate = mode is GestureEditMode.Create
    val isReadOnly = mode is GestureEditMode.Edit && mode.readOnly
    val readOnlyReason = (mode as? GestureEditMode.Edit)?.readOnlyReason

    var name by remember(mode) {
        mutableStateOf(
            when (mode) {
                is GestureEditMode.Create -> GestureEditorLogic.DEFAULT_NEW_GESTURE_NAME
                is GestureEditMode.Edit -> mode.item.name
            },
        )
    }
    var description by remember(mode) {
        mutableStateOf(
            when (mode) {
                is GestureEditMode.Create -> ""
                is GestureEditMode.Edit -> mode.item.description
            },
        )
    }
    var trigger by remember(mode) {
        mutableStateOf(
            when (mode) {
                is GestureEditMode.Create -> ""
                is GestureEditMode.Edit -> mode.initialAsset.trigger
            },
        )
    }
    var replaceWith by remember(mode) {
        mutableStateOf(
            when (mode) {
                is GestureEditMode.Create -> ""
                is GestureEditMode.Edit -> mode.initialAsset.replaceWith
            },
        )
    }
    var steps by remember(mode) {
        mutableStateOf(
            when (mode) {
                is GestureEditMode.Create -> emptyList()
                is GestureEditMode.Edit -> mode.initialAsset.steps
            },
        )
    }
    var active by remember(mode) {
        mutableStateOf(
            when (mode) {
                is GestureEditMode.Create -> false
                is GestureEditMode.Edit -> mode.initiallyActive
            },
        )
    }

    var saving by remember { mutableStateOf(false) }
    var previewing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var showDiscardConfirm by remember(mode) { mutableStateOf(false) }
    var stepEditorRequest by remember { mutableStateOf<GestureStepEditorRequest?>(null) }

    val hasUnsavedEdits = GestureEditorLogic.hasUnsavedEdits(
        mode = mode,
        name = name,
        description = description,
        trigger = trigger,
        replaceWith = replaceWith,
        steps = steps,
        active = active,
    )
    val canSave = GestureEditorLogic.canSave(
        mode = mode,
        name = name,
        hasUnsavedEdits = hasUnsavedEdits,
        saving = saving,
        steps = steps,
    )
    val fieldsEnabled = !isReadOnly && !saving

    val requestDismiss = {
        when (GestureEditorLogic.dismissAction(saving = saving, hasUnsavedEdits = hasUnsavedEdits)) {
            GestureEditorDismissAction.BLOCK -> Unit
            GestureEditorDismissAction.CONFIRM_DISCARD -> showDiscardConfirm = true
            GestureEditorDismissAction.DISMISS -> onDismiss()
        }
    }

    val dialogTitle = when (mode) {
        is GestureEditMode.Create -> "New Gesture"
        is GestureEditMode.Edit -> if (isReadOnly) "Inspect: ${mode.item.name}" else "Edit: ${mode.item.name}"
    }

    ThemedDialog(
        title = dialogTitle,
        onDismissRequest = requestDismiss,
        modifier = Modifier.testTag("gesture_editor_dialog"),
        confirmButton = {
            ThemedButton(
                enabled = canSave,
                onClick = {
                    scope.launch {
                        saving = true
                        error = null
                        try {
                            val built = GestureEditorLogic.buildAsset(
                                mode = mode,
                                trigger = trigger,
                                replaceWith = replaceWith,
                                steps = steps,
                            )
                            onSave(name, description, built, active)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = e.message ?: "Failed to save gesture."
                        } finally {
                            saving = false
                        }
                    }
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("gesture_editor_save_button"),
            ) {
                if (saving) {
                    LinkpointLoadingState(
                        layout = LinkpointLoadingLayout.Inline,
                        size = 16.dp,
                        label = "Saving gesture…",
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
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ThemedButton(
                    enabled = !saving && !previewing && steps.isNotEmpty(),
                    onClick = {
                        scope.launch {
                            previewing = true
                            error = null
                            try {
                                val draft = GestureEditorLogic.buildAsset(
                                    mode = mode,
                                    trigger = trigger,
                                    replaceWith = replaceWith,
                                    steps = steps,
                                )
                                onPreview(draft, name.ifBlank { "Preview" })
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                error = e.message ?: "Could not preview gesture."
                            } finally {
                                previewing = false
                            }
                        }
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("gesture_editor_preview_button"),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (previewing) "Playing…" else "Preview")
                }
                ThemedButton(
                    enabled = !saving,
                    onClick = requestDismiss,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("gesture_editor_cancel_button"),
                    variant = ThemedButtonVariant.TEXT,
                ) {
                    Text(if (isReadOnly) stringResource(R.string.social_info_close) else stringResource(R.string.commerce_grid_search_cancel))
                }
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 460.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (isReadOnly) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = cs.secondaryContainer.copy(alpha = 0.7f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics(mergeDescendants = true) {}
                        .testTag("gesture_editor_readonly_notice"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Lock,
                            contentDescription = null,
                            tint = cs.onSecondaryContainer,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = readOnlyReason ?: "Read-only gesture.",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSecondaryContainer,
                        )
                    }
                }
            }

            if (isCreate) {
                ThemedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Gesture name") },
                    singleLine = true,
                    enabled = fieldsEnabled,
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(textFieldModifier())
                        .testTag("gesture_editor_name_input"),
                )
            }

            ThemedTextField(
                value = description,
                onValueChange = { description = it },
                label = { Text("Description") },
                singleLine = true,
                enabled = fieldsEnabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .then(textFieldModifier())
                    .testTag("gesture_editor_description_input"),
            )

            ThemedTextField(
                value = trigger,
                onValueChange = { trigger = it },
                label = { Text("Chat trigger (e.g. /wave)") },
                singleLine = true,
                enabled = fieldsEnabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .then(textFieldModifier())
                    .testTag("gesture_editor_trigger_input"),
            )

            ThemedTextField(
                value = replaceWith,
                onValueChange = { replaceWith = it },
                label = { Text("Replace trigger with (optional)") },
                singleLine = true,
                enabled = fieldsEnabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .then(textFieldModifier())
                    .testTag("gesture_editor_replace_input"),
            )

            ThemedSwitchRow(
                title = "Active gesture",
                summary = "Fire automatically when trigger is typed in local chat",
                checked = active,
                onCheckedChange = { active = it },
                enabled = fieldsEnabled,
                modifier = Modifier.testTag("gesture_editor_active_switch"),
            )

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Steps (${steps.size}/${GestureEditorLogic.MAX_STEPS})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag("gesture_editor_steps_header"),
                )
                if (hasUnsavedEdits && !isReadOnly) {
                    Text(
                        text = if (isCreate) "Draft" else "Unsaved changes",
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.primary,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            if (!isReadOnly) {
                val canAddStep = fieldsEnabled && steps.size < GestureEditorLogic.MAX_STEPS
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ThemedButton(
                        enabled = canAddStep,
                        onClick = { stepEditorRequest = GestureStepEditorRequest(GestureStepKind.ANIMATION) },
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("gesture_editor_add_animation"),
                    ) {
                        Icon(Icons.Filled.Animation, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Animation")
                    }
                    ThemedButton(
                        enabled = canAddStep,
                        onClick = { stepEditorRequest = GestureStepEditorRequest(GestureStepKind.SOUND) },
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("gesture_editor_add_sound"),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Sound")
                    }
                    ThemedButton(
                        enabled = canAddStep,
                        onClick = { stepEditorRequest = GestureStepEditorRequest(GestureStepKind.CHAT) },
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("gesture_editor_add_chat"),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Chat")
                    }
                    ThemedButton(
                        enabled = canAddStep,
                        onClick = { stepEditorRequest = GestureStepEditorRequest(GestureStepKind.WAIT) },
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("gesture_editor_add_wait"),
                    ) {
                        Icon(Icons.Filled.HourglassBottom, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Wait")
                    }
                }
            }

            if (steps.isEmpty()) {
                Text(
                    text = "No steps yet. Add Animation, Sound, Chat, or Wait steps above.",
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.testTag("gesture_editor_empty_steps"),
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    steps.forEachIndexed { index, step ->
                        GestureStepRow(
                            index = index,
                            totalCount = steps.size,
                            step = step,
                            enabled = fieldsEnabled,
                            readOnly = isReadOnly,
                            onEdit = {
                                val kind = when (step) {
                                    is GestureStep.Animation -> GestureStepKind.ANIMATION
                                    is GestureStep.Sound -> GestureStepKind.SOUND
                                    is GestureStep.Chat -> GestureStepKind.CHAT
                                    is GestureStep.Wait -> GestureStepKind.WAIT
                                }
                                stepEditorRequest = GestureStepEditorRequest(
                                    kind = kind,
                                    editIndex = index,
                                    initialStep = step,
                                )
                            },
                            onMoveUp = { steps = GestureEditorLogic.moveStep(steps, index, index - 1) },
                            onMoveDown = { steps = GestureEditorLogic.moveStep(steps, index, index + 1) },
                            onDelete = { steps = GestureEditorLogic.removeStep(steps, index) },
                        )
                    }
                }
            }

            error?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.error,
                    modifier = Modifier
                        .linkpointPoliteStatus()
                        .testTag("gesture_editor_error"),
                )
            }
        }
    }

    stepEditorRequest?.let { req ->
        GestureStepEditorDialog(
            request = req,
            inventoryItems = inventoryItems,
            textFieldModifier = textFieldModifier,
            onConfirm = { newStep ->
                steps = if (req.editIndex != null) {
                    GestureEditorLogic.updateStep(steps, req.editIndex, newStep)
                } else {
                    GestureEditorLogic.addStep(steps, newStep)
                }
                stepEditorRequest = null
            },
            onDismiss = { stepEditorRequest = null },
        )
    }

    if (showDiscardConfirm) {
        val displayName = when (mode) {
            is GestureEditMode.Edit -> mode.item.name
            is GestureEditMode.Create -> name.trim().ifBlank { GestureEditorLogic.DEFAULT_NEW_GESTURE_NAME }
        }
        ConfirmDestructiveDialog(
            title = "Discard gesture edits?",
            message = "Unsaved changes to \"$displayName\" will be lost.",
            confirmLabel = stringResource(R.string.world_lsl_script_editor_discard_confirm),
            dismissLabel = stringResource(R.string.world_lsl_script_editor_discard_keep),
            onConfirm = {
                showDiscardConfirm = false
                onDismiss()
            },
            onDismiss = { showDiscardConfirm = false },
            confirmTestTag = "gesture_discard_confirm",
            dismissTestTag = "gesture_discard_cancel",
        )
    }
}

@Composable
private fun GestureStepRow(
    index: Int,
    totalCount: Int,
    step: GestureStep,
    enabled: Boolean,
    readOnly: Boolean,
    onEdit: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDelete: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val icon = when (step) {
        is GestureStep.Animation -> Icons.Filled.Animation
        is GestureStep.Sound -> Icons.AutoMirrored.Filled.VolumeUp
        is GestureStep.Chat -> Icons.AutoMirrored.Filled.Chat
        is GestureStep.Wait -> Icons.Filled.HourglassBottom
    }
    Surface(
        shape = MaterialTheme.shapes.small,
        color = cs.surfaceContainerHigh.copy(alpha = 0.6f),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("gesture_editor_step_$index"),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = cs.primary,
                    modifier = Modifier.size(18.dp),
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "${index + 1}. ${GestureEditorLogic.stepTypeLabel(step)}",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = GestureEditorLogic.stepSummary(step),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (!readOnly) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ThemedIconButton(
                        onClick = onMoveUp,
                        enabled = enabled && index > 0,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("gesture_editor_step_up_$index"),
                    ) {
                        Icon(Icons.Filled.ArrowUpward, contentDescription = "Move step ${index + 1} up")
                    }
                    ThemedIconButton(
                        onClick = onMoveDown,
                        enabled = enabled && index < totalCount - 1,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("gesture_editor_step_down_$index"),
                    ) {
                        Icon(Icons.Filled.ArrowDownward, contentDescription = "Move step ${index + 1} down")
                    }
                    ThemedIconButton(
                        onClick = onEdit,
                        enabled = enabled,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("gesture_editor_step_edit_$index"),
                    ) {
                        Icon(Icons.Filled.Edit, contentDescription = "Edit step ${index + 1}")
                    }
                    ThemedIconButton(
                        onClick = onDelete,
                        enabled = enabled,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("gesture_editor_step_delete_$index"),
                    ) {
                        Icon(
                            Icons.Filled.Delete,
                            contentDescription = "Delete step ${index + 1}",
                            tint = cs.error,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GestureStepEditorDialog(
    request: GestureStepEditorRequest,
    inventoryItems: List<InventoryItem>,
    textFieldModifier: () -> Modifier,
    onConfirm: (GestureStep) -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val isEditing = request.editIndex != null

    when (request.kind) {
        GestureStepKind.ANIMATION -> {
            val existing = request.initialStep as? GestureStep.Animation
            var selectedName by remember(request) { mutableStateOf(existing?.name.orEmpty()) }
            var selectedAssetId by remember(request) { mutableStateOf(existing?.assetId) }
            var stopAnim by remember(request) { mutableStateOf(existing?.stop ?: false) }
            var searchQuery by remember(request) { mutableStateOf("") }
            val candidates = remember(inventoryItems, searchQuery) {
                GestureEditorLogic.filterPickerItems(
                    items = inventoryItems,
                    assetType = InventoryActionLogic.ASSET_ANIMATION,
                    query = searchQuery,
                )
            }
            ThemedDialog(
                title = if (isEditing) "Edit Animation Step" else "Add Animation Step",
                onDismissRequest = onDismiss,
                modifier = Modifier.testTag("gesture_step_animation_dialog"),
                confirmButton = {
                    ThemedButton(
                        enabled = selectedAssetId != null && selectedAssetId != Messages.NULL_UUID,
                        onClick = {
                            val assetId = selectedAssetId ?: return@ThemedButton
                            onConfirm(
                                GestureStep.Animation(
                                    name = selectedName.ifBlank { assetId.toString().take(8) },
                                    assetId = assetId,
                                    stop = stopAnim,
                                ),
                            )
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("gesture_step_confirm_button"),
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (isEditing) "Update" else "Add")
                    }
                },
                dismissButton = {
                    ThemedButton(
                        onClick = onDismiss,
                        variant = ThemedButtonVariant.TEXT,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text(stringResource(R.string.commerce_grid_search_cancel))
                    }
                },
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ThemedSwitchRow(
                        title = "Stop animation",
                        summary = "Off starts the animation; On stops it",
                        checked = stopAnim,
                        onCheckedChange = { stopAnim = it },
                        modifier = Modifier.testTag("gesture_step_anim_stop_switch"),
                    )
                    if (selectedAssetId != null) {
                        Text(
                            text = "Selected: ${selectedName.ifBlank { selectedAssetId.toString() }}",
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("gesture_step_selected_asset"),
                        )
                    }
                    ThemedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        label = { Text("Search inventory animations") },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(textFieldModifier())
                            .testTag("gesture_step_picker_search"),
                    )
                    InventoryAssetPickerList(
                        items = candidates,
                        selectedAssetId = selectedAssetId,
                        emptyMessage = "No animations found in loaded inventory. Open your Animations folder in Inventory to index them.",
                        onSelect = { item ->
                            selectedName = item.name
                            selectedAssetId = item.assetId
                        },
                    )
                }
            }
        }

        GestureStepKind.SOUND -> {
            val existing = request.initialStep as? GestureStep.Sound
            var selectedName by remember(request) { mutableStateOf(existing?.name.orEmpty()) }
            var selectedAssetId by remember(request) { mutableStateOf(existing?.assetId) }
            var searchQuery by remember(request) { mutableStateOf("") }
            val candidates = remember(inventoryItems, searchQuery) {
                GestureEditorLogic.filterPickerItems(
                    items = inventoryItems,
                    assetType = InventoryActionLogic.ASSET_SOUND,
                    query = searchQuery,
                )
            }
            ThemedDialog(
                title = if (isEditing) "Edit Sound Step" else "Add Sound Step",
                onDismissRequest = onDismiss,
                modifier = Modifier.testTag("gesture_step_sound_dialog"),
                confirmButton = {
                    ThemedButton(
                        enabled = selectedAssetId != null && selectedAssetId != Messages.NULL_UUID,
                        onClick = {
                            val assetId = selectedAssetId ?: return@ThemedButton
                            onConfirm(
                                GestureStep.Sound(
                                    name = selectedName.ifBlank { assetId.toString().take(8) },
                                    assetId = assetId,
                                ),
                            )
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("gesture_step_confirm_button"),
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (isEditing) "Update" else "Add")
                    }
                },
                dismissButton = {
                    ThemedButton(
                        onClick = onDismiss,
                        variant = ThemedButtonVariant.TEXT,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text(stringResource(R.string.commerce_grid_search_cancel))
                    }
                },
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (selectedAssetId != null) {
                        Text(
                            text = "Selected: ${selectedName.ifBlank { selectedAssetId.toString() }}",
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("gesture_step_selected_asset"),
                        )
                    }
                    ThemedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        label = { Text("Search inventory sounds") },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(textFieldModifier())
                            .testTag("gesture_step_picker_search"),
                    )
                    InventoryAssetPickerList(
                        items = candidates,
                        selectedAssetId = selectedAssetId,
                        emptyMessage = "No sounds found in loaded inventory. Open your Sounds folder in Inventory to index them.",
                        onSelect = { item ->
                            selectedName = item.name
                            selectedAssetId = item.assetId
                        },
                    )
                }
            }
        }

        GestureStepKind.CHAT -> {
            val existing = request.initialStep as? GestureStep.Chat
            var chatText by remember(request) { mutableStateOf(existing?.text.orEmpty()) }
            val sanitized = GestureEngine.sanitizeSingleLine(chatText)
            ThemedDialog(
                title = if (isEditing) "Edit Chat Step" else "Add Chat Step",
                onDismissRequest = onDismiss,
                modifier = Modifier.testTag("gesture_step_chat_dialog"),
                confirmButton = {
                    ThemedButton(
                        enabled = sanitized.isNotEmpty(),
                        onClick = { onConfirm(GestureStep.Chat(sanitized)) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("gesture_step_confirm_button"),
                    ) {
                        Text(if (isEditing) "Update" else "Add")
                    }
                },
                dismissButton = {
                    ThemedButton(
                        onClick = onDismiss,
                        variant = ThemedButtonVariant.TEXT,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text(stringResource(R.string.commerce_grid_search_cancel))
                    }
                },
            ) {
                ThemedTextField(
                    value = chatText,
                    onValueChange = { chatText = it },
                    label = { Text("Local chat message") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(textFieldModifier())
                        .testTag("gesture_step_chat_input"),
                )
            }
        }

        GestureStepKind.WAIT -> {
            val existing = request.initialStep as? GestureStep.Wait
            var waitForTime by remember(request) { mutableStateOf(existing?.waitForTime ?: true) }
            var waitForAnimations by remember(request) { mutableStateOf(existing?.waitForAnimations ?: false) }
            var secondsText by remember(request) {
                mutableStateOf(
                    if (existing != null) {
                        String.format(Locale.US, "%.1f", existing.waitSeconds.coerceIn(0f, GestureEditorLogic.MAX_WAIT_SECONDS))
                            .trimEnd('0')
                            .trimEnd('.')
                            .ifEmpty { "0" }
                    } else {
                        "1.0"
                    },
                )
            }
            val parsedSeconds = secondsText.trim().toFloatOrNull()?.coerceIn(0f, GestureEditorLogic.MAX_WAIT_SECONDS)
            val canConfirm = (waitForTime && parsedSeconds != null) || waitForAnimations
            ThemedDialog(
                title = if (isEditing) "Edit Wait Step" else "Add Wait Step",
                onDismissRequest = onDismiss,
                modifier = Modifier.testTag("gesture_step_wait_dialog"),
                confirmButton = {
                    ThemedButton(
                        enabled = canConfirm,
                        onClick = {
                            val secs = if (waitForTime) (parsedSeconds ?: 0f) else 0f
                            onConfirm(
                                GestureStep.Wait(
                                    waitSeconds = secs,
                                    waitForAnimations = waitForAnimations,
                                    waitForTime = waitForTime,
                                ),
                            )
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("gesture_step_confirm_button"),
                    ) {
                        Text(if (isEditing) "Update" else "Add")
                    }
                },
                dismissButton = {
                    ThemedButton(
                        onClick = onDismiss,
                        variant = ThemedButtonVariant.TEXT,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text(stringResource(R.string.commerce_grid_search_cancel))
                    }
                },
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ThemedSwitchRow(
                        title = "Wait for time",
                        summary = "Pause between 0 and 30 seconds",
                        checked = waitForTime,
                        onCheckedChange = { waitForTime = it },
                        modifier = Modifier.testTag("gesture_step_wait_time_switch"),
                    )
                    if (waitForTime) {
                        ThemedTextField(
                            value = secondsText,
                            onValueChange = { secondsText = it },
                            label = { Text("Seconds (0 - 30)") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(textFieldModifier())
                                .testTag("gesture_step_wait_seconds_input"),
                        )
                    }
                    ThemedSwitchRow(
                        title = "Wait until animations finish",
                        summary = "Pause until started animations complete",
                        checked = waitForAnimations,
                        onCheckedChange = { waitForAnimations = it },
                        modifier = Modifier.testTag("gesture_step_wait_anim_switch"),
                    )
                }
            }
        }
    }
}

@Composable
private fun InventoryAssetPickerList(
    items: List<InventoryItem>,
    selectedAssetId: UUID?,
    emptyMessage: String,
    onSelect: (InventoryItem) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    if (items.isEmpty()) {
        Text(
            text = emptyMessage,
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
            modifier = Modifier
                .padding(vertical = 8.dp)
                .testTag("gesture_step_picker_empty"),
        )
    } else {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 220.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            items.forEach { item ->
                val selected = item.assetId == selectedAssetId
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = if (selected) cs.primaryContainer else cs.surfaceContainerHigh.copy(alpha = 0.5f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .clickable(role = Role.Button) { onSelect(item) }
                        .testTag("gesture_step_picker_item_${item.id}"),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = item.name.ifBlank { "Unnamed asset" },
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (selected) cs.onPrimaryContainer else cs.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (item.description.isNotBlank()) {
                            Text(
                                text = item.description,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (selected) cs.onPrimaryContainer.copy(alpha = 0.8f) else cs.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}
