package app.linkpoint.viewer.ui

import android.content.Context
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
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
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.HourglassBottom
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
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
import app.linkpoint.core.tools.GestureAuthoringError
import app.linkpoint.core.tools.GestureAuthoringFailure
import app.linkpoint.core.tools.GestureEngine
import app.linkpoint.core.tools.GestureStep
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.input.KeyChord
import app.linkpoint.viewer.input.WorldAction
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.opaqueContainerColors
import app.linkpoint.viewer.ui.components.AsyncActionFeedback
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import app.linkpoint.viewer.ui.components.LinkpointInlineStatusBanner
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedDropdownMenu
import app.linkpoint.viewer.ui.components.ThemedDropdownMenuItem
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedSurface
import app.linkpoint.viewer.ui.components.ThemedSurfaceRole
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.Collator
import java.util.Locale
import java.util.UUID

/** Typed reason a gesture cannot be edited, mapping directly to a localized string resource. */
enum class GestureReadOnlyReason(
    @param:StringRes val messageRes: Int,
) {
    LIBRARY_ITEM(R.string.world_gesture_editor_readonly_library),
    NO_MODIFY_PERMISSION(R.string.world_gesture_editor_readonly_no_modify),
}

/** Target for [GestureEditorLoaderDialog]: a loaded inventory item or an active gesture by ID. */
sealed interface GestureEditorTarget {
    val itemId: UUID
    val displayName: String

    data class Item(val item: InventoryItem) : GestureEditorTarget {
        override val itemId: UUID get() = item.id
        override val displayName: String get() = item.name
    }

    data class ActiveItem(
        override val itemId: UUID,
        override val displayName: String,
        val assetId: UUID? = null,
    ) : GestureEditorTarget
}

/** Mode for [GestureEditorDialog]: creating a new gesture or editing/inspecting an existing one. */
sealed interface GestureEditMode {
    data class Create(val folderId: UUID) : GestureEditMode

    data class Edit(
        val item: InventoryItem,
        val initialAsset: GestureAsset,
        val initiallyActive: Boolean,
        val readOnly: Boolean = false,
        val readOnlyReason: GestureReadOnlyReason? = null,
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

internal enum class WaitSecondsValidationError(
    @param:PluralsRes val messageRes: Int,
) {
    EMPTY(R.plurals.world_gesture_editor_wait_error_empty),
    INVALID_NUMBER(R.plurals.world_gesture_editor_wait_error_invalid),
    OUT_OF_RANGE(R.plurals.world_gesture_editor_wait_error_range),
}

internal data class WaitSecondsValidation(
    val seconds: Float?,
    val error: WaitSecondsValidationError? = null,
) {
    val isValid: Boolean get() = seconds != null && error == null
}

internal data class DeletedGestureStep(
    val step: GestureStep,
    val index: Int,
)

internal data class AssetPickerLoadState(
    val loading: Boolean = false,
    val error: String? = null,
)

internal sealed interface GestureHotkeyConflict {
    data class ActiveGestureConflict(val gesture: ActiveGesture) : GestureHotkeyConflict

    data class WorldActionConflict(val action: WorldAction) : GestureHotkeyConflict
}

/**
 * Pure, testable state and validation rules for [GestureEditorDialog].
 */
internal object GestureEditorLogic {
    const val DEFAULT_NEW_GESTURE_NAME = "New Gesture"
    const val MAX_STEPS = GestureEngine.MAX_STEPS
    const val MAX_WAIT_SECONDS = GestureEngine.MAX_WAIT_SECONDS

    /**
     * Returns a typed read-only reason when [item] cannot be saved (Library or no-modify),
     * or `null` when the resident can edit and upload it.
     */
    fun resolveReadOnlyReason(item: InventoryItem, isLibraryItem: Boolean): GestureReadOnlyReason? = when {
        isLibraryItem -> GestureReadOnlyReason.LIBRARY_ITEM
        !item.canModify -> GestureReadOnlyReason.NO_MODIFY_PERMISSION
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
        defaultNewGestureName: String = DEFAULT_NEW_GESTURE_NAME,
        key: Int = (mode as? GestureEditMode.Edit)?.initialAsset?.key ?: GestureEngine.KEY_NONE,
        mask: Int = (mode as? GestureEditMode.Edit)?.initialAsset?.mask ?: GestureEngine.MASK_NONE,
    ): Boolean = when (mode) {
        is GestureEditMode.Edit -> {
            if (mode.readOnly) {
                false
            } else {
                description != mode.item.description ||
                    trigger != mode.initialAsset.trigger ||
                    replaceWith != mode.initialAsset.replaceWith ||
                    steps != mode.initialAsset.steps ||
                    active != mode.initiallyActive ||
                    key != mode.initialAsset.key ||
                    mask != mode.initialAsset.mask
            }
        }

        is GestureEditMode.Create -> {
            name.trim() != defaultNewGestureName.trim() ||
                description.isNotBlank() ||
                trigger.isNotBlank() ||
                replaceWith.isNotBlank() ||
                steps.isNotEmpty() ||
                active ||
                key != GestureEngine.KEY_NONE ||
                mask != GestureEngine.MASK_NONE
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

    fun restoreStep(steps: List<GestureStep>, deleted: DeletedGestureStep): List<GestureStep> {
        if (steps.size >= MAX_STEPS) return steps
        val targetIndex = deleted.index.coerceIn(0, steps.size)
        return steps.toMutableList().apply { add(targetIndex, sanitizeStep(deleted.step)) }
    }

    /**
     * Validate user-entered Wait step seconds against `[0, MAX_WAIT_SECONDS]` without silent clamping.
     */
    fun validateWaitSeconds(
        input: String,
        locale: Locale = Locale.getDefault(),
    ): WaitSecondsValidation {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) {
            return WaitSecondsValidation(
                seconds = null,
                error = WaitSecondsValidationError.EMPTY,
            )
        }
        val parsed = LocaleFormatters.parseDecimalFloat(trimmed, locale = locale)
        if (parsed == null || !parsed.isFinite()) {
            return WaitSecondsValidation(
                seconds = null,
                error = WaitSecondsValidationError.INVALID_NUMBER,
            )
        }
        if (parsed < 0f || parsed > MAX_WAIT_SECONDS) {
            return WaitSecondsValidation(
                seconds = null,
                error = WaitSecondsValidationError.OUT_OF_RANGE,
            )
        }
        return WaitSecondsValidation(seconds = parsed, error = null)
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
     * shortcut header values in [GestureEditMode.Edit] when unchanged, sanitizing single-line text,
     * clamping waits, and capping steps at [MAX_STEPS].
     */
    fun buildAsset(
        mode: GestureEditMode,
        trigger: String,
        replaceWith: String,
        steps: List<GestureStep>,
        key: Int = (mode as? GestureEditMode.Edit)?.initialAsset?.key ?: GestureEngine.KEY_NONE,
        mask: Int = (mode as? GestureEditMode.Edit)?.initialAsset?.mask ?: GestureEngine.MASK_NONE,
    ): GestureAsset {
        val effectiveMask = if (key == GestureEngine.KEY_NONE) GestureEngine.MASK_NONE else mask
        return GestureAsset(
            version = GestureEngine.VERSION,
            key = key,
            mask = effectiveMask,
            trigger = GestureEngine.sanitizeSingleLine(trigger),
            replaceWith = GestureEngine.sanitizeSingleLine(replaceWith),
            steps = steps.map(::sanitizeStep).take(MAX_STEPS),
        )
    }

    /**
     * Detect non-blocking hotkey conflicts against other [activeGestures] (excluding [editingItemId])
     * and configured [WorldAction] keyboard bindings in [keyBindings].
     */
    fun findHotkeyConflicts(
        key: Int,
        mask: Int,
        editingItemId: UUID?,
        activeGestures: List<ActiveGesture>,
        keyBindings: Map<WorldAction, List<KeyChord>>,
    ): List<GestureHotkeyConflict> {
        val androidKeyCode = GestureEngine.slKeyToAndroidKeyCode(key) ?: return emptyList()
        val normalizedMask = GestureEngine.normalizeSlMask(mask)
        val ctrl = (normalizedMask and GestureEngine.MASK_CONTROL) != 0
        val alt = (normalizedMask and GestureEngine.MASK_ALT) != 0
        val shift = (normalizedMask and GestureEngine.MASK_SHIFT) != 0

        val conflicts = ArrayList<GestureHotkeyConflict>()
        for (gesture in activeGestures) {
            if (editingItemId != null && gesture.itemId == editingItemId) continue
            if (gesture.key == key && GestureEngine.normalizeSlMask(gesture.mask) == normalizedMask) {
                val _ = conflicts.add(GestureHotkeyConflict.ActiveGestureConflict(gesture))
            }
        }
        for ((action, chords) in keyBindings) {
            if (chords.any { it.matches(androidKeyCode, isShift = shift, isCtrl = ctrl, isAlt = alt) }) {
                val _ = conflicts.add(GestureHotkeyConflict.WorldActionConflict(action))
            }
        }
        return conflicts
    }

    /** Format a modifier mask for the editor modifier selector (`Ctrl`, `Alt`, `Shift`, or `null` when none). */
    fun formatModifierLabel(slMask: Int): String? {
        val normalized = GestureEngine.normalizeSlMask(slMask)
        if (normalized == GestureEngine.MASK_NONE) return null
        val parts = ArrayList<String>(3)
        if ((normalized and GestureEngine.MASK_CONTROL) != 0) {
            val _ = parts.add("Ctrl")
        }
        if ((normalized and GestureEngine.MASK_ALT) != 0) {
            val _ = parts.add("Alt")
        }
        if ((normalized and GestureEngine.MASK_SHIFT) != 0) {
            val _ = parts.add("Shift")
        }
        return parts.joinToString("+")
    }

    /**
     * Filter inventory items to [assetType] (`ASSET_ANIMATION` or `ASSET_SOUND`) with a non-null
     * asset UUID and optional case-insensitive substring [query] on name or description, sorted
     * using locale collation order.
     */
    fun filterPickerItems(
        items: Collection<InventoryItem>,
        assetType: Int,
        query: String,
        locale: Locale = Locale.getDefault(),
    ): List<InventoryItem> {
        val q = query.trim()
        val collator = Collator.getInstance(locale)
        return items.asSequence()
            .filter { it.assetType == assetType && it.assetId != null && it.assetId != Messages.NULL_UUID }
            .filter { item ->
                q.isEmpty() ||
                    item.name.contains(q, ignoreCase = true) ||
                    item.description.contains(q, ignoreCase = true)
            }
            .sortedWith { a, b -> collator.compare(a.name, b.name) }
            .toList()
    }

    /** Runs [filterPickerItems] off the main thread on [dispatcher] (defaults to [Dispatchers.Default]). */
    suspend fun filterPickerItemsOffMainThread(
        items: Collection<InventoryItem>,
        assetType: Int,
        query: String,
        dispatcher: CoroutineDispatcher = Dispatchers.Default,
        locale: Locale = Locale.getDefault(),
    ): List<InventoryItem> = withContext(dispatcher) {
        filterPickerItems(
            items = items,
            assetType = assetType,
            query = query,
            locale = locale,
        )
    }

    @StringRes
    fun stepTypeLabelRes(step: GestureStep): Int = when (step) {
        is GestureStep.Animation -> if (step.stop) {
            R.string.world_gesture_editor_step_stop_animation
        } else {
            R.string.world_gesture_editor_step_start_animation
        }

        is GestureStep.Sound -> R.string.world_gesture_editor_step_sound

        is GestureStep.Chat -> R.string.world_gesture_editor_step_chat

        is GestureStep.Wait -> R.string.world_gesture_editor_step_wait
    }

    fun stepSummary(
        step: GestureStep,
        secondsTemplate: String = "%1\$ss",
        untilAnimationsLabel: String = "Until animations finish",
        waitCombinerTemplate: String = "%1\$s + %2\$s",
        locale: Locale = Locale.getDefault(),
    ): String = when (step) {
        is GestureStep.Animation -> step.name.ifBlank { step.assetId.toString().take(8) }

        is GestureStep.Sound -> step.name.ifBlank { step.assetId.toString().take(8) }

        is GestureStep.Chat -> step.text.ifBlank { "—" }

        is GestureStep.Wait -> {
            val timePart = if (step.waitForTime) {
                val formatted = LocaleFormatters.formatTrimmedDecimal(
                    value = step.waitSeconds.coerceIn(0f, MAX_WAIT_SECONDS).toDouble(),
                    maxDecimals = 1,
                    locale = locale,
                )
                String.format(locale, secondsTemplate, formatted)
            } else {
                null
            }
            val animPart = if (step.waitForAnimations) untilAnimationsLabel else null
            when {
                timePart != null && animPart != null -> String.format(locale, waitCombinerTemplate, timePart, animPart)

                timePart != null -> timePart

                animPart != null -> animPart

                else -> String.format(
                    locale,
                    secondsTemplate,
                    LocaleFormatters.formatTrimmedDecimal(0.0, maxDecimals = 1, locale = locale),
                )
            }
        }
    }
}

internal fun GestureAuthoringFailure.formatLocalized(context: Context): String = when (error) {
    GestureAuthoringError.LIBRARY_GESTURE_READ_ONLY -> context.getString(R.string.world_gesture_editor_error_library_readonly)

    GestureAuthoringError.NO_MODIFY_PERMISSION -> context.getString(
        R.string.world_gesture_editor_error_no_modify,
        itemName.orEmpty(),
    )

    GestureAuthoringError.LIBRARY_FOLDER_READ_ONLY -> context.getString(R.string.world_gesture_editor_error_library_folder)

    GestureAuthoringError.CAPABILITY_UNAVAILABLE -> context.getString(R.string.world_gesture_editor_error_capability_unavailable)

    GestureAuthoringError.UPDATE_REQUEST_HTTP_ERROR -> context.getString(
        R.string.world_gesture_editor_error_update_request_http,
        httpStatus ?: 0,
    )

    GestureAuthoringError.MALFORMED_UPDATE_RESPONSE -> context.getString(R.string.world_gesture_editor_error_malformed_response)

    GestureAuthoringError.UPLOAD_DENIED_BY_REGION -> {
        val reason = detail?.takeIf { it.isNotBlank() }
        if (reason != null) {
            context.getString(R.string.world_gesture_editor_error_upload_denied_detail, reason)
        } else {
            context.getString(R.string.world_gesture_editor_error_upload_denied)
        }
    }

    GestureAuthoringError.UPLOAD_HTTP_ERROR -> context.getString(
        R.string.world_gesture_editor_error_upload_http,
        httpStatus ?: 0,
    )

    GestureAuthoringError.SAVE_FAILED_STATE -> context.getString(
        R.string.world_gesture_editor_error_save_state,
        detail.orEmpty(),
    )

    GestureAuthoringError.CREATE_TIMEOUT -> context.getString(
        R.string.world_gesture_editor_error_create_timeout,
        itemName.orEmpty(),
    )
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
    GestureEditorLoaderDialog(
        host = host,
        target = GestureEditorTarget.Item(item),
        onDismiss = onDismiss,
    )
}

/**
 * Resolves an inventory or active gesture [target] (fetching real item metadata when uncached)
 * and loads its gesture asset before presenting [GestureEditorDialog].
 */
@Composable
fun GestureEditorLoaderDialog(
    host: ViewerHost,
    target: GestureEditorTarget,
    onDismiss: () -> Unit,
) {
    val inv by host.session.inventory.collectAsState()
    val activeGestures by host.session.activeGestures.collectAsState()

    GestureEditorLoaderDialogContent(
        target = target,
        inventory = inv,
        activeGestures = activeGestures,
        onFetchInventoryItem = { itemId ->
            val fetched = host.session.fetchInventoryItems(listOf(itemId))
            val latestInv = host.session.inventory.value
            val raw = fetched.firstOrNull { it.id == itemId } ?: latestInv.findItem(itemId)
            raw?.let { latestInv.resolveItem(it) }
        },
        onFetchGestureAsset = { assetId ->
            host.session.fetchGestureAsset(assetId)
        },
        onDismiss = onDismiss,
        editorContent = { mode ->
            GestureEditorDialog(
                host = host,
                mode = mode,
                onSaved = { onDismiss() },
                onDismiss = onDismiss,
            )
        },
    )
}

@Composable
internal fun GestureEditorLoaderDialogContent(
    target: GestureEditorTarget,
    inventory: InventoryState,
    activeGestures: List<ActiveGesture>,
    onFetchInventoryItem: suspend (UUID) -> InventoryItem?,
    onFetchGestureAsset: suspend (UUID) -> GestureAsset?,
    onDismiss: () -> Unit,
    editorContent: @Composable (GestureEditMode.Edit) -> Unit,
) {
    val ctx = LocalContext.current
    var loading by remember(target.itemId) { mutableStateOf(true) }
    var loadError by remember(target.itemId) { mutableStateOf<String?>(null) }
    var resolvedItemState by remember(target.itemId) { mutableStateOf<InventoryItem?>(null) }
    var loadedAsset by remember(target.itemId) { mutableStateOf<GestureAsset?>(null) }
    var reloadNonce by remember(target.itemId) { mutableIntStateOf(0) }

    LaunchedEffect(target.itemId, reloadNonce) {
        loading = true
        loadError = null
        loadedAsset = null

        val resolvedItem = when (target) {
            is GestureEditorTarget.Item -> inventory.resolveItem(target.item)

            is GestureEditorTarget.ActiveItem -> {
                val cached = inventory.findItem(target.itemId)
                if (cached != null) {
                    inventory.resolveItem(cached)
                } else {
                    val targetLabel = target.displayName.ifBlank {
                        ctx.getString(R.string.world_gesture_editor_gesture_fallback_title)
                    }
                    try {
                        val fetched = onFetchInventoryItem(target.itemId)
                        if (fetched == null) {
                            loadError = ctx.getString(R.string.world_gesture_editor_error_load_metadata, targetLabel)
                            loading = false
                            return@LaunchedEffect
                        }
                        inventory.resolveItem(fetched)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        loadError = e.message?.takeIf { it.isNotBlank() }
                            ?: ctx.getString(R.string.world_gesture_editor_error_load_metadata, targetLabel)
                        loading = false
                        return@LaunchedEffect
                    }
                }
            }
        }

        resolvedItemState = resolvedItem
        val assetId = resolvedItem.assetId
        if (assetId == null || assetId == Messages.NULL_UUID) {
            loadedAsset = GestureAsset()
            loading = false
            return@LaunchedEffect
        }
        val fetchedAsset = try {
            onFetchGestureAsset(assetId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (fetchedAsset != null) {
            loadedAsset = fetchedAsset
        } else {
            val activeFallback = activeGestures.firstOrNull { it.itemId == resolvedItem.id && it.loaded }
            if (activeFallback != null) {
                loadedAsset = GestureAsset(
                    version = GestureEngine.VERSION,
                    key = activeFallback.key,
                    mask = activeFallback.mask,
                    trigger = activeFallback.trigger,
                    replaceWith = activeFallback.replaceWith,
                    steps = activeFallback.steps,
                )
            } else {
                val gestureLabel = resolvedItem.name
                    .ifBlank { target.displayName }
                    .ifBlank { ctx.getString(R.string.world_gesture_editor_gesture_fallback_title) }
                loadError = ctx.getString(R.string.world_gesture_editor_load_error, gestureLabel)
            }
        }
        loading = false
    }

    val resolved = resolvedItemState?.let { inventory.resolveItem(it) }
    val asset = loadedAsset
    if (resolved != null && asset != null) {
        val isLibrary = remember(inventory, resolved) { inventory.isLibraryItem(resolved) }
        val readOnlyReason = remember(resolved, isLibrary) {
            GestureEditorLogic.resolveReadOnlyReason(resolved, isLibrary)
        }
        val initiallyActive = remember(activeGestures, resolved.id) {
            activeGestures.any { it.itemId == resolved.id }
        }
        editorContent(
            GestureEditMode.Edit(
                item = resolved,
                initialAsset = asset,
                initiallyActive = initiallyActive,
                readOnly = readOnlyReason != null,
                readOnlyReason = readOnlyReason,
            ),
        )
    } else {
        ThemedDialog(
            title = (resolved?.name ?: target.displayName).ifBlank {
                stringResource(R.string.world_gesture_editor_gesture_fallback_title)
            },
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
                            label = stringResource(R.string.world_gesture_editor_loading),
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
    filterDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    val ctx = LocalContext.current
    val inv by host.session.inventory.collectAsState()
    val activeGestures by host.session.activeGestures.collectAsState()
    val inputConfig by host.worldInput.config.collectAsState()
    val crawlProgress by host.session.inventoryCrawlProgress.collectAsState()
    val activeLocaleTags = LocalConfiguration.current.locales.toLanguageTags()
    val defaultLocale = Locale.getDefault()

    var projectedAnimations by remember { mutableStateOf<List<InventoryItem>>(emptyList()) }
    var hasLoadedAnimations by remember { mutableStateOf(false) }
    LaunchedEffect(inv.items, activeLocaleTags, defaultLocale) {
        val debounceMs = InventoryActionLogic.queryCoalescingDelayMs(
            queryChanged = false,
            isCrawling = crawlProgress.isCrawling,
            hasPreviousResult = hasLoadedAnimations,
        )
        if (debounceMs > 0L) {
            delay(debounceMs)
        }
        val projected = InventoryActionLogic.projectItemsByAssetTypeOffMainThread(
            items = inv.items,
            assetType = InventoryActionLogic.ASSET_ANIMATION,
            dispatcher = filterDispatcher,
            locale = defaultLocale,
        )
        withContext(Dispatchers.Main.immediate) {
            projectedAnimations = projected
            hasLoadedAnimations = true
        }
    }

    var projectedSounds by remember { mutableStateOf<List<InventoryItem>>(emptyList()) }
    var hasLoadedSounds by remember { mutableStateOf(false) }
    LaunchedEffect(inv.items, activeLocaleTags, defaultLocale) {
        val debounceMs = InventoryActionLogic.queryCoalescingDelayMs(
            queryChanged = false,
            isCrawling = crawlProgress.isCrawling,
            hasPreviousResult = hasLoadedSounds,
        )
        if (debounceMs > 0L) {
            delay(debounceMs)
        }
        val projected = InventoryActionLogic.projectItemsByAssetTypeOffMainThread(
            items = inv.items,
            assetType = InventoryActionLogic.ASSET_SOUND,
            dispatcher = filterDispatcher,
            locale = defaultLocale,
        )
        withContext(Dispatchers.Main.immediate) {
            projectedSounds = projected
            hasLoadedSounds = true
        }
    }

    var animationPickerLoadState by remember { mutableStateOf(AssetPickerLoadState()) }
    var soundPickerLoadState by remember { mutableStateOf(AssetPickerLoadState()) }
    var animationReloadNonce by remember { mutableIntStateOf(0) }
    var soundReloadNonce by remember { mutableIntStateOf(0) }

    // Preload Animations (typeDefault == 20) folder and expose inline reload/error state for pickers.
    LaunchedEffect(inv.folders.size, animationReloadNonce) {
        val force = animationReloadNonce > 0
        val foldersToLoad = inv.folders.values
            .filter { it.typeDefault == InventoryActionLogic.ASSET_ANIMATION && (force || it.id !in inv.loaded) }
            .map { it.id }
        if (foldersToLoad.isEmpty()) {
            animationPickerLoadState = AssetPickerLoadState()
            return@LaunchedEffect
        }
        animationPickerLoadState = AssetPickerLoadState(loading = true, error = null)
        var firstError: String? = null
        for (folderId in foldersToLoad) {
            try {
                host.session.fetchInventoryFolder(folderId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (firstError == null) {
                    firstError = e.message?.takeIf { it.isNotBlank() }
                        ?: ctx.getString(R.string.world_gesture_editor_error_load_animations)
                }
            }
        }
        animationPickerLoadState = AssetPickerLoadState(loading = false, error = firstError)
    }

    // Preload Sounds (typeDefault == 1) folder and expose inline reload/error state for pickers.
    LaunchedEffect(inv.folders.size, soundReloadNonce) {
        val force = soundReloadNonce > 0
        val foldersToLoad = inv.folders.values
            .filter { it.typeDefault == InventoryActionLogic.ASSET_SOUND && (force || it.id !in inv.loaded) }
            .map { it.id }
        if (foldersToLoad.isEmpty()) {
            soundPickerLoadState = AssetPickerLoadState()
            return@LaunchedEffect
        }
        soundPickerLoadState = AssetPickerLoadState(loading = true, error = null)
        var firstError: String? = null
        for (folderId in foldersToLoad) {
            try {
                host.session.fetchInventoryFolder(folderId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (firstError == null) {
                    firstError = e.message?.takeIf { it.isNotBlank() }
                        ?: ctx.getString(R.string.world_gesture_editor_error_load_sounds)
                }
            }
        }
        soundPickerLoadState = AssetPickerLoadState(loading = false, error = firstError)
    }

    DisposableEffect(host.worldInput) {
        onDispose { host.worldInput.textInputFocused = false }
    }

    GestureEditorDialogContent(
        mode = mode,
        inventoryItems = emptyList(),
        animationItems = projectedAnimations,
        soundItems = projectedSounds,
        activeGestures = activeGestures,
        keyBindings = inputConfig.keyBindings,
        isCrawling = crawlProgress.isCrawling,
        animationPickerLoadState = animationPickerLoadState,
        soundPickerLoadState = soundPickerLoadState,
        onReloadAnimations = { animationReloadNonce++ },
        onReloadSounds = { soundReloadNonce++ },
        textFieldModifier = { Modifier.worldTextInputFocus(host.worldInput) },
        filterDispatcher = filterDispatcher,
        onPreview = { draftAsset, displayName ->
            host.session.executeGestureSteps(
                gesture = ActiveGesture(
                    itemId = Messages.NULL_UUID,
                    assetId = Messages.NULL_UUID,
                    name = displayName,
                    trigger = draftAsset.trigger,
                    replaceWith = draftAsset.replaceWith,
                    steps = draftAsset.steps,
                    loaded = true,
                ),
                localOnly = true,
                onLocalSound = { soundId -> val _ = host.inventorySoundPreview.play(soundId) },
                onStopLocalPreview = { host.inventorySoundPreview.stop() },
            )
        },
        onPreviewGesture = { draftAsset, displayName, localOnly, onLocalChat ->
            if (!localOnly && !host.gesturesEnabled.value) {
                throw IllegalStateException(ctx.getString(R.string.world_gesture_editor_error_gestures_disabled))
            }
            host.session.executeGestureSteps(
                gesture = ActiveGesture(
                    itemId = Messages.NULL_UUID,
                    assetId = Messages.NULL_UUID,
                    name = displayName,
                    trigger = draftAsset.trigger,
                    replaceWith = draftAsset.replaceWith,
                    steps = draftAsset.steps,
                    loaded = true,
                ),
                localOnly = localOnly,
                onLocalChat = onLocalChat,
                onLocalSound = { soundId -> val _ = host.inventorySoundPreview.play(soundId) },
                onStopLocalPreview = { host.inventorySoundPreview.stop() },
            )
        },
        onStopPreview = { host.inventorySoundPreview.stop() },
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
                    val assetChanged = asset.key != mode.initialAsset.key ||
                        asset.mask != mode.initialAsset.mask ||
                        asset.trigger != mode.initialAsset.trigger ||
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
    onPreviewGesture: (suspend (asset: GestureAsset, displayName: String, localOnly: Boolean, onLocalChat: (String) -> Unit) -> Unit)? = null,
    onStopPreview: () -> Unit = {},
    animationItems: List<InventoryItem>? = null,
    soundItems: List<InventoryItem>? = null,
    activeGestures: List<ActiveGesture> = emptyList(),
    keyBindings: Map<WorldAction, List<KeyChord>> = emptyMap(),
    isCrawling: Boolean = false,
    animationPickerLoadState: AssetPickerLoadState = AssetPickerLoadState(),
    soundPickerLoadState: AssetPickerLoadState = AssetPickerLoadState(),
    onReloadAnimations: (() -> Unit)? = null,
    onReloadSounds: (() -> Unit)? = null,
    textFieldModifier: () -> Modifier = { Modifier },
    // Seam for tests: off-main-thread projection and step-picker filtering run on this
    // dispatcher. Production keeps the Dispatchers.Default default; tests can inject a
    // dedicated dispatcher so filtering does not starve on the shared pool under CI load.
    filterDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme
    val isCreate = mode is GestureEditMode.Create
    val isReadOnly = mode is GestureEditMode.Edit && mode.readOnly
    val readOnlyReason = (mode as? GestureEditMode.Edit)?.readOnlyReason
    val defaultNewGestureName = stringResource(R.string.world_gesture_editor_new_gesture)

    var name by remember(mode, defaultNewGestureName) {
        mutableStateOf(
            when (mode) {
                is GestureEditMode.Create -> defaultNewGestureName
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
    var shortcutKey by remember(mode) {
        mutableIntStateOf(
            when (mode) {
                is GestureEditMode.Create -> GestureEngine.KEY_NONE
                is GestureEditMode.Edit -> mode.initialAsset.key
            },
        )
    }
    var shortcutMask by remember(mode) {
        mutableIntStateOf(
            when (mode) {
                is GestureEditMode.Create -> GestureEngine.MASK_NONE
                is GestureEditMode.Edit -> mode.initialAsset.mask
            },
        )
    }

    var saving by remember { mutableStateOf(false) }
    var previewing by remember { mutableStateOf(false) }
    var previewJob by remember { mutableStateOf<Job?>(null) }
    var broadcastLivePreview by remember(mode) { mutableStateOf(false) }
    var localPreviewLines by remember(mode) { mutableStateOf<List<String>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            previewJob?.cancel()
            previewJob = null
            onStopPreview()
        }
    }
    var deletedStepUndo by remember(mode) { mutableStateOf<DeletedGestureStep?>(null) }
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
        defaultNewGestureName = defaultNewGestureName,
        key = shortcutKey,
        mask = shortcutMask,
    )
    val editingItemId = (mode as? GestureEditMode.Edit)?.item?.id
    val hotkeyConflicts = remember(shortcutKey, shortcutMask, editingItemId, activeGestures, keyBindings) {
        GestureEditorLogic.findHotkeyConflicts(
            key = shortcutKey,
            mask = shortcutMask,
            editingItemId = editingItemId,
            activeGestures = activeGestures,
            keyBindings = keyBindings,
        )
    }
    val canSave = GestureEditorLogic.canSave(
        mode = mode,
        name = name,
        hasUnsavedEdits = hasUnsavedEdits,
        saving = saving,
        steps = steps,
    )
    val fieldsEnabled = !isReadOnly && !saving

    val dismissAction = GestureEditorLogic.dismissAction(saving = saving, hasUnsavedEdits = hasUnsavedEdits)
    val requestDismiss = {
        when (dismissAction) {
            GestureEditorDismissAction.BLOCK -> Unit

            GestureEditorDismissAction.CONFIRM_DISCARD -> showDiscardConfirm = true

            GestureEditorDismissAction.DISMISS -> {
                deletedStepUndo = null
                onDismiss()
            }
        }
    }

    val dialogTitle = when (mode) {
        is GestureEditMode.Create -> defaultNewGestureName

        is GestureEditMode.Edit -> if (isReadOnly) {
            stringResource(R.string.world_gesture_editor_title_inspect, mode.item.name)
        } else {
            stringResource(R.string.world_gesture_editor_title_edit, mode.item.name)
        }
    }

    ThemedDialog(
        title = dialogTitle,
        onDismissRequest = requestDismiss,
        canDismiss = dismissAction == GestureEditorDismissAction.DISMISS,
        onDismissBlocked = {
            if (dismissAction == GestureEditorDismissAction.CONFIRM_DISCARD) {
                showDiscardConfirm = true
            }
        },
        modifier = Modifier.testTag("gesture_editor_dialog"),
        confirmButton = {
            ThemedButton(
                enabled = canSave,
                onClick = {
                    scope.launch {
                        saving = true
                        error = null
                        deletedStepUndo = null
                        try {
                            val built = GestureEditorLogic.buildAsset(
                                mode = mode,
                                trigger = trigger,
                                replaceWith = replaceWith,
                                steps = steps,
                                key = shortcutKey,
                                mask = shortcutMask,
                            )
                            onSave(name, description, built, active)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = if (e is GestureAuthoringFailure) {
                                e.formatLocalized(ctx)
                            } else {
                                e.message?.takeIf { it.isNotBlank() }
                                    ?: ctx.getString(R.string.world_gesture_editor_error_save_failed)
                            }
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
                        label = stringResource(R.string.world_gesture_editor_saving),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.commerce_inventory_shopping_too_saving))
                } else {
                    Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        if (isCreate) {
                            stringResource(R.string.world_gesture_editor_action_create)
                        } else {
                            stringResource(R.string.world_gesture_editor_action_save)
                        },
                    )
                }
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ThemedButton(
                    enabled = !saving && (previewing || steps.isNotEmpty()),
                    onClick = {
                        if (previewing) {
                            previewJob?.cancel()
                            previewJob = null
                            onStopPreview()
                            previewing = false
                        } else {
                            localPreviewLines = emptyList()
                            previewJob = scope.launch {
                                previewing = true
                                error = null
                                try {
                                    val draft = GestureEditorLogic.buildAsset(
                                        mode = mode,
                                        trigger = trigger,
                                        replaceWith = replaceWith,
                                        steps = steps,
                                        key = shortcutKey,
                                        mask = shortcutMask,
                                    )
                                    val displayName = name.ifBlank {
                                        ctx.getString(R.string.world_gesture_editor_preview_fallback_name)
                                    }
                                    if (onPreviewGesture != null) {
                                        onPreviewGesture(
                                            draft,
                                            displayName,
                                            !broadcastLivePreview,
                                        ) { line ->
                                            localPreviewLines = localPreviewLines + line
                                        }
                                    } else {
                                        onPreview(draft, displayName)
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    error = e.message?.takeIf { it.isNotBlank() }
                                        ?: ctx.getString(R.string.world_gesture_editor_error_preview_failed)
                                } finally {
                                    previewing = false
                                    previewJob = null
                                }
                            }
                        }
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("gesture_editor_preview_button"),
                    variant = if (previewing) ThemedButtonVariant.TONAL else ThemedButtonVariant.OUTLINED,
                    selected = previewing,
                ) {
                    Icon(
                        imageVector = if (previewing) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        if (previewing) {
                            stringResource(R.string.world_gesture_editor_action_stop)
                        } else {
                            stringResource(R.string.world_gesture_editor_action_preview)
                        },
                    )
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
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            error?.let { err ->
                LinkpointInlineStatusBanner(
                    feedback = AsyncActionFeedback.Error(err),
                    onDismiss = { error = null },
                    testTag = "gesture_editor_error",
                )
            }
            deletedStepUndo?.let { deleted ->
                val stepLabel = stringResource(GestureEditorLogic.stepTypeLabelRes(deleted.step))
                LinkpointInlineStatusBanner(
                    feedback = AsyncActionFeedback.Success(
                        stringResource(
                            R.string.world_gesture_editor_step_removed_banner,
                            deleted.index + 1,
                            stepLabel,
                        ),
                    ),
                    onDismiss = {
                        steps = GestureEditorLogic.restoreStep(steps, deleted)
                        deletedStepUndo = null
                    },
                    dismissLabel = stringResource(R.string.world_gesture_editor_action_undo),
                    testTag = "gesture_editor_undo_banner",
                )
            }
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
                        color = cs.opaqueContainerColors(ContainerTone.SECONDARY).container,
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
                                text = readOnlyReason?.let { stringResource(it.messageRes) }
                                    ?: stringResource(R.string.world_gesture_editor_readonly_generic),
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSecondaryContainer,
                            )
                        }
                    }
                }

                GestureEditorMetadataFields(
                    isCreate = isCreate,
                    name = name,
                    onNameChange = { name = it },
                    description = description,
                    onDescriptionChange = { description = it },
                    trigger = trigger,
                    onTriggerChange = { trigger = it },
                    replaceWith = replaceWith,
                    onReplaceWithChange = { replaceWith = it },
                    shortcutKey = shortcutKey,
                    shortcutMask = shortcutMask,
                    hotkeyConflicts = hotkeyConflicts,
                    onSelectKey = { nextKey ->
                        shortcutKey = nextKey
                        if (nextKey == GestureEngine.KEY_NONE) {
                            shortcutMask = GestureEngine.MASK_NONE
                        }
                    },
                    onSelectMask = { nextMask -> shortcutMask = nextMask },
                    onClearShortcut = {
                        shortcutKey = GestureEngine.KEY_NONE
                        shortcutMask = GestureEngine.MASK_NONE
                    },
                    active = active,
                    onActiveChange = { active = it },
                    enabled = fieldsEnabled,
                    textFieldModifier = textFieldModifier,
                )

                GestureEditorPreviewControls(
                    broadcastLivePreview = broadcastLivePreview,
                    onBroadcastLivePreviewChange = { broadcastLivePreview = it },
                    enabled = !saving && !previewing,
                    localPreviewLines = localPreviewLines,
                )

                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(
                            R.string.world_gesture_editor_steps_header,
                            steps.size,
                            GestureEditorLogic.MAX_STEPS,
                        ),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.testTag("gesture_editor_steps_header"),
                    )
                    if (hasUnsavedEdits && !isReadOnly) {
                        Text(
                            text = if (isCreate) {
                                stringResource(R.string.world_gesture_editor_status_draft)
                            } else {
                                stringResource(R.string.world_gesture_editor_status_unsaved)
                            },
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
                            Text(stringResource(R.string.world_gesture_editor_add_animation))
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
                            Text(stringResource(R.string.world_gesture_editor_step_sound))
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
                            Text(stringResource(R.string.world_gesture_editor_step_chat))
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
                            Text(stringResource(R.string.world_gesture_editor_step_wait))
                        }
                    }
                }

                if (steps.isEmpty()) {
                    Text(
                        text = stringResource(R.string.world_gesture_editor_empty_steps),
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
                                onDelete = {
                                    deletedStepUndo = DeletedGestureStep(step = step, index = index)
                                    steps = GestureEditorLogic.removeStep(steps, index)
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    stepEditorRequest?.let { req ->
        GestureStepEditorDialog(
            request = req,
            inventoryItems = inventoryItems,
            animationItems = animationItems,
            soundItems = soundItems,
            isCrawling = isCrawling,
            animationPickerLoadState = animationPickerLoadState,
            soundPickerLoadState = soundPickerLoadState,
            onReloadAnimations = onReloadAnimations,
            onReloadSounds = onReloadSounds,
            textFieldModifier = textFieldModifier,
            filterDispatcher = filterDispatcher,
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
            is GestureEditMode.Create -> name.trim().ifBlank { defaultNewGestureName }
        }
        ConfirmDestructiveDialog(
            title = stringResource(R.string.world_gesture_editor_discard_title),
            message = stringResource(R.string.world_gesture_editor_discard_message, displayName),
            confirmLabel = stringResource(R.string.world_lsl_script_editor_discard_confirm),
            dismissLabel = stringResource(R.string.world_lsl_script_editor_discard_keep),
            onConfirm = {
                showDiscardConfirm = false
                deletedStepUndo = null
                onDismiss()
            },
            onDismiss = { showDiscardConfirm = false },
            confirmTestTag = "gesture_discard_confirm",
            dismissTestTag = "gesture_discard_cancel",
        )
    }
}

@Composable
private fun GestureEditorPreviewControls(
    broadcastLivePreview: Boolean,
    onBroadcastLivePreviewChange: (Boolean) -> Unit,
    enabled: Boolean,
    localPreviewLines: List<String>,
) {
    val cs = MaterialTheme.colorScheme
    ThemedSwitchRow(
        title = stringResource(R.string.world_gesture_editor_live_preview_title),
        summary = if (broadcastLivePreview) {
            stringResource(R.string.world_gesture_editor_live_preview_summary_live)
        } else {
            stringResource(R.string.world_gesture_editor_live_preview_summary_local)
        },
        checked = broadcastLivePreview,
        onCheckedChange = onBroadcastLivePreviewChange,
        enabled = enabled,
        modifier = Modifier.testTag("gesture_editor_live_preview_switch"),
    )

    if (localPreviewLines.isNotEmpty()) {
        ThemedSurface(
            role = ThemedSurfaceRole.CARD,
            shape = MaterialTheme.shapes.small,
            containerColor = cs.surfaceContainerHigh,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("gesture_editor_local_preview_output"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(R.string.world_gesture_editor_local_preview_header),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.primary,
                    fontWeight = FontWeight.SemiBold,
                )
                localPreviewLines.forEach { line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurface,
                    )
                }
            }
        }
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
    val stepTypeLabel = stringResource(GestureEditorLogic.stepTypeLabelRes(step))
    val stepSummaryText = GestureEditorLogic.stepSummary(
        step = step,
        secondsTemplate = stringResource(R.string.world_gesture_editor_wait_seconds_template),
        untilAnimationsLabel = stringResource(R.string.world_gesture_editor_wait_until_animations),
        waitCombinerTemplate = stringResource(R.string.world_gesture_editor_wait_combined_template),
    )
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
                        text = stringResource(R.string.world_gesture_editor_step_numbered_label, index + 1, stepTypeLabel),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stepSummaryText,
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
                        Icon(
                            Icons.Filled.ArrowUpward,
                            contentDescription = stringResource(R.string.world_gesture_editor_step_move_up_cd, index + 1),
                        )
                    }
                    ThemedIconButton(
                        onClick = onMoveDown,
                        enabled = enabled && index < totalCount - 1,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("gesture_editor_step_down_$index"),
                    ) {
                        Icon(
                            Icons.Filled.ArrowDownward,
                            contentDescription = pluralStringResource(R.plurals.world_gesture_editor_step_move_down_cd, index + 1, index + 1),
                        )
                    }
                    ThemedIconButton(
                        onClick = onEdit,
                        enabled = enabled,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("gesture_editor_step_edit_$index"),
                    ) {
                        Icon(
                            Icons.Filled.Edit,
                            contentDescription = stringResource(R.string.world_gesture_editor_step_edit_cd, index + 1),
                        )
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
                            contentDescription = stringResource(R.string.world_gesture_editor_step_delete_cd, index + 1),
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
    animationItems: List<InventoryItem>?,
    soundItems: List<InventoryItem>?,
    isCrawling: Boolean,
    animationPickerLoadState: AssetPickerLoadState,
    soundPickerLoadState: AssetPickerLoadState,
    onReloadAnimations: (() -> Unit)?,
    onReloadSounds: (() -> Unit)?,
    textFieldModifier: () -> Modifier,
    onConfirm: (GestureStep) -> Unit,
    onDismiss: () -> Unit,
    filterDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    val cs = MaterialTheme.colorScheme
    val activeLocaleTags = LocalConfiguration.current.locales.toLanguageTags()
    val defaultLocale = Locale.getDefault()
    val isEditing = request.editIndex != null
    val confirmStepLabel = if (isEditing) {
        stringResource(R.string.world_gesture_editor_step_action_update)
    } else {
        stringResource(R.string.world_gesture_editor_step_action_add)
    }

    when (request.kind) {
        GestureStepKind.ANIMATION -> {
            val existing = request.initialStep as? GestureStep.Animation
            var selectedName by remember(request) { mutableStateOf(existing?.name.orEmpty()) }
            var selectedAssetId by remember(request) { mutableStateOf(existing?.assetId) }
            var stopAnim by remember(request) { mutableStateOf(existing?.stop ?: false) }
            var searchQuery by remember(request) { mutableStateOf("") }
            val sourceItems = animationItems ?: inventoryItems
            var candidates by remember(request) { mutableStateOf<List<InventoryItem>>(emptyList()) }
            var hasFilteredCandidates by remember(request) { mutableStateOf(false) }
            var lastAsyncQuery by remember(request) { mutableStateOf(searchQuery) }
            LaunchedEffect(request, sourceItems, searchQuery, isCrawling, activeLocaleTags, defaultLocale) {
                val queryChanged = searchQuery != lastAsyncQuery
                lastAsyncQuery = searchQuery
                val debounceMs = InventoryActionLogic.queryCoalescingDelayMs(
                    queryChanged = queryChanged,
                    isCrawling = isCrawling,
                    hasPreviousResult = hasFilteredCandidates,
                )
                if (debounceMs > 0L) {
                    delay(debounceMs)
                }
                val filtered = GestureEditorLogic.filterPickerItemsOffMainThread(
                    items = sourceItems,
                    assetType = InventoryActionLogic.ASSET_ANIMATION,
                    query = searchQuery,
                    dispatcher = filterDispatcher,
                    locale = defaultLocale,
                )
                withContext(Dispatchers.Main.immediate) {
                    candidates = filtered
                    hasFilteredCandidates = true
                }
            }
            ThemedDialog(
                title = if (isEditing) {
                    stringResource(R.string.world_gesture_editor_anim_dialog_edit)
                } else {
                    stringResource(R.string.world_gesture_editor_anim_dialog_add)
                },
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
                        Text(confirmStepLabel)
                    }
                },
                dismissButton = {
                    ThemedButton(
                        onClick = onDismiss,
                        variant = ThemedButtonVariant.TEXT,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("gesture_step_cancel_button"),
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
                        title = stringResource(R.string.world_gesture_editor_anim_stop_title),
                        summary = stringResource(R.string.world_gesture_editor_anim_stop_summary),
                        checked = stopAnim,
                        onCheckedChange = { stopAnim = it },
                        modifier = Modifier.testTag("gesture_step_anim_stop_switch"),
                    )
                    if (selectedAssetId != null) {
                        Text(
                            text = stringResource(
                                R.string.world_gesture_editor_step_selected,
                                selectedName.ifBlank { selectedAssetId.toString() },
                            ),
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
                        label = { Text(stringResource(R.string.world_gesture_editor_anim_search_label)) },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        trailingIcon = if (searchQuery.isNotEmpty()) {
                            {
                                ThemedIconButton(
                                    onClick = { searchQuery = "" },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("gesture_step_picker_search_clear"),
                                ) {
                                    Icon(
                                        Icons.Filled.Close,
                                        contentDescription = stringResource(R.string.world_gesture_editor_picker_clear_search_cd),
                                    )
                                }
                            }
                        } else {
                            null
                        },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(textFieldModifier())
                            .testTag("gesture_step_picker_search"),
                    )
                    InventoryAssetPickerList(
                        items = candidates,
                        selectedAssetId = selectedAssetId,
                        emptyMessage = stringResource(R.string.world_gesture_editor_anim_empty),
                        // Candidates start empty and only fill when the first off-main-thread
                        // filter lands; until then this is loading, not an empty inventory.
                        // Showing the empty state (with Reload) here misleads residents who
                        // open the picker before inventory projection/filtering completes.
                        loadState = animationPickerLoadState.copy(
                            loading = animationPickerLoadState.loading || !hasFilteredCandidates,
                        ),
                        hasSearchQuery = searchQuery.isNotBlank(),
                        onReload = onReloadAnimations,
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
            val sourceItems = soundItems ?: inventoryItems
            var candidates by remember(request) { mutableStateOf<List<InventoryItem>>(emptyList()) }
            var hasFilteredCandidates by remember(request) { mutableStateOf(false) }
            var lastAsyncQuery by remember(request) { mutableStateOf(searchQuery) }
            LaunchedEffect(request, sourceItems, searchQuery, isCrawling, activeLocaleTags, defaultLocale) {
                val queryChanged = searchQuery != lastAsyncQuery
                lastAsyncQuery = searchQuery
                val debounceMs = InventoryActionLogic.queryCoalescingDelayMs(
                    queryChanged = queryChanged,
                    isCrawling = isCrawling,
                    hasPreviousResult = hasFilteredCandidates,
                )
                if (debounceMs > 0L) {
                    delay(debounceMs)
                }
                val filtered = GestureEditorLogic.filterPickerItemsOffMainThread(
                    items = sourceItems,
                    assetType = InventoryActionLogic.ASSET_SOUND,
                    query = searchQuery,
                    dispatcher = filterDispatcher,
                    locale = defaultLocale,
                )
                withContext(Dispatchers.Main.immediate) {
                    candidates = filtered
                    hasFilteredCandidates = true
                }
            }
            ThemedDialog(
                title = if (isEditing) {
                    stringResource(R.string.world_gesture_editor_sound_dialog_edit)
                } else {
                    stringResource(R.string.world_gesture_editor_sound_dialog_add)
                },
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
                        Text(confirmStepLabel)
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
                            text = stringResource(
                                R.string.world_gesture_editor_step_selected,
                                selectedName.ifBlank { selectedAssetId.toString() },
                            ),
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
                        label = { Text(stringResource(R.string.world_gesture_editor_sound_search_label)) },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        trailingIcon = if (searchQuery.isNotEmpty()) {
                            {
                                ThemedIconButton(
                                    onClick = { searchQuery = "" },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("gesture_step_picker_search_clear"),
                                ) {
                                    Icon(
                                        Icons.Filled.Close,
                                        contentDescription = stringResource(R.string.world_gesture_editor_picker_clear_search_cd),
                                    )
                                }
                            }
                        } else {
                            null
                        },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(textFieldModifier())
                            .testTag("gesture_step_picker_search"),
                    )
                    InventoryAssetPickerList(
                        items = candidates,
                        selectedAssetId = selectedAssetId,
                        emptyMessage = stringResource(R.string.world_gesture_editor_sound_empty),
                        // See the animation picker: empty candidates before the first
                        // filter lands mean loading, not an empty inventory.
                        loadState = soundPickerLoadState.copy(
                            loading = soundPickerLoadState.loading || !hasFilteredCandidates,
                        ),
                        hasSearchQuery = searchQuery.isNotBlank(),
                        onReload = onReloadSounds,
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
                title = if (isEditing) {
                    stringResource(R.string.world_gesture_editor_chat_dialog_edit)
                } else {
                    stringResource(R.string.world_gesture_editor_chat_dialog_add)
                },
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
                        Text(confirmStepLabel)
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
                    label = { Text(stringResource(R.string.world_gesture_editor_chat_message_label)) },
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
                        LocaleFormatters.formatTrimmedDecimal(
                            value = existing.waitSeconds.coerceIn(0f, GestureEditorLogic.MAX_WAIT_SECONDS).toDouble(),
                            maxDecimals = 1,
                        )
                    } else {
                        LocaleFormatters.formatDecimal(1f, decimals = 1)
                    },
                )
            }
            val waitValidation = GestureEditorLogic.validateWaitSeconds(secondsText)
            val canConfirm = (waitForTime || waitForAnimations) && (!waitForTime || waitValidation.isValid)
            ThemedDialog(
                title = if (isEditing) {
                    stringResource(R.string.world_gesture_editor_wait_dialog_edit)
                } else {
                    stringResource(R.string.world_gesture_editor_wait_dialog_add)
                },
                onDismissRequest = onDismiss,
                modifier = Modifier.testTag("gesture_step_wait_dialog"),
                confirmButton = {
                    ThemedButton(
                        enabled = canConfirm,
                        onClick = {
                            val secs = if (waitForTime) {
                                waitValidation.seconds ?: return@ThemedButton
                            } else {
                                0f
                            }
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
                        Text(confirmStepLabel)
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
                        title = stringResource(R.string.world_gesture_editor_wait_time_title),
                        summary = stringResource(R.string.world_gesture_editor_wait_time_summary),
                        checked = waitForTime,
                        onCheckedChange = { waitForTime = it },
                        modifier = Modifier.testTag("gesture_step_wait_time_switch"),
                    )
                    if (waitForTime) {
                        ThemedTextField(
                            value = secondsText,
                            onValueChange = { secondsText = it },
                            label = { Text(stringResource(R.string.world_gesture_editor_wait_seconds_label)) },
                            errorMessage = waitValidation.error?.let {
                                pluralStringResource(
                                    it.messageRes,
                                    GestureEditorLogic.MAX_WAIT_SECONDS.toInt(),
                                    GestureEditorLogic.MAX_WAIT_SECONDS.toInt(),
                                )
                            },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(textFieldModifier())
                                .testTag("gesture_step_wait_seconds_input"),
                        )
                    }
                    ThemedSwitchRow(
                        title = stringResource(R.string.world_gesture_editor_wait_anim_title),
                        summary = stringResource(R.string.world_gesture_editor_wait_anim_summary),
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
    loadState: AssetPickerLoadState = AssetPickerLoadState(),
    hasSearchQuery: Boolean = false,
    onReload: (() -> Unit)? = null,
    onSelect: (InventoryItem) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        loadState.error?.let { err ->
            LinkpointInlineStatusBanner(
                feedback = AsyncActionFeedback.Error(err),
                onRetry = onReload,
                retryLabel = stringResource(R.string.world_gesture_editor_action_reload),
                testTag = "gesture_step_picker_error",
            )
        }
        when {
            loadState.loading && items.isEmpty() -> {
                LinkpointLoadingState(
                    layout = LinkpointLoadingLayout.Inline,
                    label = stringResource(R.string.world_gesture_editor_picker_loading),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp)
                        .testTag("gesture_step_picker_loading"),
                )
            }

            items.isEmpty() -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = if (hasSearchQuery) {
                            stringResource(R.string.world_gesture_editor_picker_no_matches)
                        } else {
                            emptyMessage
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.testTag("gesture_step_picker_empty"),
                    )
                    if (onReload != null && loadState.error == null) {
                        ThemedButton(
                            onClick = onReload,
                            variant = ThemedButtonVariant.OUTLINED,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("gesture_step_picker_reload"),
                        ) {
                            Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.world_gesture_editor_action_reload))
                        }
                    }
                }
            }

            else -> {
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
                                .audioClickable(role = Role.Button) { onSelect(item) }
                                .testTag("gesture_step_picker_item_${item.id}"),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                Text(
                                    text = item.name.ifBlank { stringResource(R.string.world_gesture_editor_step_unnamed_asset) },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (selected) cs.onPrimaryContainer else cs.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (item.description.isNotBlank()) {
                                    Text(
                                        text = item.description,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (selected) cs.onPrimaryContainer else cs.onSurfaceVariant,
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
    }
}

@Composable
private fun GestureEditorMetadataFields(
    isCreate: Boolean,
    name: String,
    onNameChange: (String) -> Unit,
    description: String,
    onDescriptionChange: (String) -> Unit,
    trigger: String,
    onTriggerChange: (String) -> Unit,
    replaceWith: String,
    onReplaceWithChange: (String) -> Unit,
    shortcutKey: Int,
    shortcutMask: Int,
    hotkeyConflicts: List<GestureHotkeyConflict>,
    onSelectKey: (Int) -> Unit,
    onSelectMask: (Int) -> Unit,
    onClearShortcut: () -> Unit,
    active: Boolean,
    onActiveChange: (Boolean) -> Unit,
    enabled: Boolean,
    textFieldModifier: () -> Modifier,
) {
    if (isCreate) {
        ThemedTextField(
            value = name,
            onValueChange = onNameChange,
            label = { Text(stringResource(R.string.world_gesture_editor_field_name)) },
            singleLine = true,
            enabled = enabled,
            modifier = Modifier
                .fillMaxWidth()
                .then(textFieldModifier())
                .testTag("gesture_editor_name_input"),
        )
    }

    ThemedTextField(
        value = description,
        onValueChange = onDescriptionChange,
        label = { Text(stringResource(R.string.world_gesture_editor_field_description)) },
        singleLine = true,
        enabled = enabled,
        modifier = Modifier
            .fillMaxWidth()
            .then(textFieldModifier())
            .testTag("gesture_editor_description_input"),
    )

    ThemedTextField(
        value = trigger,
        onValueChange = onTriggerChange,
        label = { Text(stringResource(R.string.world_gesture_editor_field_trigger)) },
        singleLine = true,
        enabled = enabled,
        modifier = Modifier
            .fillMaxWidth()
            .then(textFieldModifier())
            .testTag("gesture_editor_trigger_input"),
    )

    ThemedTextField(
        value = replaceWith,
        onValueChange = onReplaceWithChange,
        label = { Text(stringResource(R.string.world_gesture_editor_field_replace_with)) },
        singleLine = true,
        enabled = enabled,
        modifier = Modifier
            .fillMaxWidth()
            .then(textFieldModifier())
            .testTag("gesture_editor_replace_input"),
    )

    GestureShortcutControls(
        shortcutKey = shortcutKey,
        shortcutMask = shortcutMask,
        enabled = enabled,
        conflicts = hotkeyConflicts,
        onSelectKey = onSelectKey,
        onSelectMask = onSelectMask,
        onClear = onClearShortcut,
    )

    ThemedSwitchRow(
        title = stringResource(R.string.world_gesture_editor_active_title),
        summary = stringResource(R.string.world_gesture_editor_active_summary),
        checked = active,
        onCheckedChange = onActiveChange,
        enabled = enabled,
        modifier = Modifier.testTag("gesture_editor_active_switch"),
    )
}

@Composable
private fun GestureShortcutControls(
    shortcutKey: Int,
    shortcutMask: Int,
    enabled: Boolean,
    conflicts: List<GestureHotkeyConflict>,
    onSelectKey: (Int) -> Unit,
    onSelectMask: (Int) -> Unit,
    onClear: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val noneLabel = stringResource(R.string.world_gesture_editor_shortcut_none)
    var keyMenuExpanded by remember { mutableStateOf(false) }
    var modMenuExpanded by remember { mutableStateOf(false) }

    val keyDisplayValue = when {
        shortcutKey == GestureEngine.KEY_NONE -> noneLabel

        else -> GestureEngine.slKeyLabel(shortcutKey)
            ?: stringResource(R.string.world_gesture_editor_shortcut_legacy_key, shortcutKey)
    }
    val modDisplayValue = GestureEditorLogic.formatModifierLabel(shortcutMask) ?: noneLabel
    val modifierEnabled = enabled && GestureEngine.isSupportedHotkeyKey(shortcutKey)
    val hotkeyLabel = GestureEngine.formatHotkeyLabel(shortcutKey, shortcutMask)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(R.string.world_gesture_editor_field_shortcut),
            style = MaterialTheme.typography.labelMedium,
            color = cs.onSurfaceVariant,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(modifier = Modifier.weight(1f)) {
                ThemedButton(
                    enabled = enabled,
                    onClick = { keyMenuExpanded = true },
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("gesture_editor_hotkey_key"),
                ) {
                    Text(
                        text = stringResource(R.string.world_gesture_editor_shortcut_key_label, keyDisplayValue),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.width(2.dp))
                    Icon(
                        imageVector = Icons.Filled.ArrowDropDown,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                }
                ThemedDropdownMenu(
                    expanded = keyMenuExpanded,
                    onDismissRequest = { keyMenuExpanded = false },
                ) {
                    ThemedDropdownMenuItem(
                        text = { Text(noneLabel) },
                        selected = shortcutKey == GestureEngine.KEY_NONE,
                        onClick = {
                            onSelectKey(GestureEngine.KEY_NONE)
                            keyMenuExpanded = false
                        },
                        modifier = Modifier.testTag("gesture_editor_hotkey_key_none"),
                    )
                    for (slKey in GestureEngine.SUPPORTED_HOTKEY_KEYS) {
                        val label = GestureEngine.slKeyLabel(slKey) ?: continue
                        ThemedDropdownMenuItem(
                            text = { Text(label) },
                            selected = shortcutKey == slKey,
                            onClick = {
                                onSelectKey(slKey)
                                keyMenuExpanded = false
                            },
                            modifier = Modifier.testTag("gesture_editor_hotkey_key_f${slKey - GestureEngine.KEY_F2 + 2}"),
                        )
                    }
                }
            }

            Box(modifier = Modifier.weight(1f)) {
                ThemedButton(
                    enabled = modifierEnabled,
                    onClick = { modMenuExpanded = true },
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("gesture_editor_hotkey_modifier"),
                ) {
                    Text(
                        text = stringResource(R.string.world_gesture_editor_shortcut_modifier_label, modDisplayValue),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.width(2.dp))
                    Icon(
                        imageVector = Icons.Filled.ArrowDropDown,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                }
                ThemedDropdownMenu(
                    expanded = modMenuExpanded,
                    onDismissRequest = { modMenuExpanded = false },
                ) {
                    val normalizedMask = GestureEngine.normalizeSlMask(shortcutMask)
                    val modifierOptions = listOf(
                        Triple(GestureEngine.MASK_NONE, noneLabel, "none"),
                        Triple(GestureEngine.MASK_CONTROL, "Ctrl", "ctrl"),
                        Triple(GestureEngine.MASK_SHIFT, "Shift", "shift"),
                        Triple(GestureEngine.MASK_ALT, "Alt", "alt"),
                    )
                    for ((maskValue, label, tagSuffix) in modifierOptions) {
                        ThemedDropdownMenuItem(
                            text = { Text(label) },
                            selected = normalizedMask == maskValue,
                            onClick = {
                                onSelectMask(maskValue)
                                modMenuExpanded = false
                            },
                            modifier = Modifier.testTag("gesture_editor_hotkey_mod_$tagSuffix"),
                        )
                    }
                }
            }

            if (shortcutKey != GestureEngine.KEY_NONE) {
                ThemedIconButton(
                    enabled = enabled,
                    onClick = onClear,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("gesture_editor_hotkey_clear"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.world_gesture_editor_shortcut_clear_cd),
                    )
                }
            }
        }

        if (conflicts.isNotEmpty() && hotkeyLabel != null) {
            val warningColors = cs.opaqueContainerColors(ContainerTone.SECONDARY)
            ThemedSurface(
                role = ThemedSurfaceRole.CARD,
                shape = MaterialTheme.shapes.small,
                containerColor = warningColors.container,
                contentColor = warningColors.content,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
                    .testTag("gesture_editor_hotkey_conflict"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Warning,
                        contentDescription = null,
                        tint = warningColors.content,
                        modifier = Modifier.size(18.dp),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        for (conflict in conflicts) {
                            val message = when (conflict) {
                                is GestureHotkeyConflict.ActiveGestureConflict -> {
                                    val otherName = conflict.gesture.name
                                        .ifBlank { conflict.gesture.trigger }
                                        .ifBlank { stringResource(R.string.world_gesture_editor_gesture_fallback_title) }
                                    stringResource(
                                        R.string.world_gesture_editor_shortcut_conflict_gesture,
                                        hotkeyLabel,
                                        otherName,
                                    )
                                }

                                is GestureHotkeyConflict.WorldActionConflict -> {
                                    stringResource(
                                        R.string.world_gesture_editor_shortcut_conflict_world_action,
                                        hotkeyLabel,
                                        stringResource(conflict.action.labelRes),
                                    )
                                }
                            }
                            Text(
                                text = message,
                                style = MaterialTheme.typography.bodySmall,
                                color = warningColors.content,
                            )
                        }
                    }
                }
            }
        }
    }
}
