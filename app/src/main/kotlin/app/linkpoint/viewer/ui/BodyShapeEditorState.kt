package app.linkpoint.viewer.ui

import app.linkpoint.core.model.AppearanceSyncState
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.scene.AvatarAppearanceState
import app.linkpoint.core.scene.LLWearable
import app.linkpoint.core.scene.ShapeSliderSpec
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.VisualParams
import app.linkpoint.core.scene.WearablePermissions
import app.linkpoint.viewer.ViewerHost
import java.util.UUID

/** Explicit loading lifecycle for a worn wearable fetched from the grid in the Appearance editor. */
internal sealed interface WearableLoadState {
    data object Loading : WearableLoadState
    data class Loaded(val wearable: LLWearable) : WearableLoadState
    data class LoadFailed(val reason: String? = null) : WearableLoadState
}

/**
 * Immutable history snapshot of editable [WearableType.SHAPE] state for step-level Undo/Redo.
 */
internal data class ShapeHistorySnapshot(
    val shapeParams: ByteArray,
    val shapeDraftKey: Pair<WearableType, UUID?>?,
    val shapeDraft: LLWearable?,
    val shapeDirtyKey: Pair<WearableType, UUID?>?,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ShapeHistorySnapshot) return false
        return shapeParams.contentEquals(other.shapeParams) &&
            shapeDraftKey == other.shapeDraftKey &&
            shapeDraft == other.shapeDraft &&
            shapeDirtyKey == other.shapeDirtyKey
    }

    override fun hashCode(): Int {
        var result = shapeParams.contentHashCode()
        result = 31 * result + (shapeDraftKey?.hashCode() ?: 0)
        result = 31 * result + (shapeDraft?.hashCode() ?: 0)
        result = 31 * result + (shapeDirtyKey?.hashCode() ?: 0)
        return result
    }
}

/**
 * Retains the parameters of an active or pre-persistence failed shape sync so Retry can replay
 * the exact save mode (`saveAsNew` and custom `newShapeName`) across both shape editors.
 */
internal data class ShapeSyncRetryRequest(
    val saveAsNew: Boolean = false,
    val newShapeName: String? = null,
)

/**
 * Shared pure state machine for all three shape/appearance editors
 * (`BodyShapeStudioContent`, `BodyShapeSlidersTab`, and `AppearanceEditorTab`).
 *
 * Prevents clobbering the resident's real shape when the editor opens before `AvatarAppearance`
 * arrives, preserves unsaved edits once the user drags a slider, retains a pre-edit baseline
 * snapshot so Revert restores the resident's actual shape rather than neutral defaults, and
 * tracks explicit wearable loading states per `(WearableType, UUID?)` layer so failed fetches
 * never fall back to `LLWearable.createDefault` and multi-layer drafts remain isolated.
 */
internal data class BodyShapeEditorState(
    val hydrated: Boolean = false,
    val dirty: Boolean = false,
    val baselineParams: ByteArray? = null,
    val params: ByteArray = VisualParams.defaultParams(),
    val lastAppearanceRevision: Long = -1L,
    val wearableLoadStates: Map<Pair<WearableType, UUID?>, WearableLoadState> = emptyMap(),
    val savedWearables: Map<Pair<WearableType, UUID?>, LLWearable> = emptyMap(),
    val draftWearables: Map<Pair<WearableType, UUID?>, LLWearable> = emptyMap(),
    val dirtySlots: Set<Pair<WearableType, UUID?>> = emptySet(),
    val syncPending: Boolean = false,
    val syncSaveAsNewPending: Boolean = false,
    val shapeSyncRetryRequest: ShapeSyncRetryRequest? = null,
    val undoStack: List<ShapeHistorySnapshot> = emptyList(),
    val redoStack: List<ShapeHistorySnapshot> = emptyList(),
    val dragStartSnapshot: ShapeHistorySnapshot? = null,
    val comparingBaseline: Boolean = false,
) {
    val canRevert: Boolean
        get() = hydrated &&
            baselineParams != null &&
            (!slotBytesEqual(params, baselineParams, WearableType.SHAPE) || hasDirtyLayerInSlot(WearableType.SHAPE))

    val canUndo: Boolean
        get() = hydrated && (undoStack.isNotEmpty() || dragStartSnapshot != null)

    val canRedo: Boolean
        get() = hydrated && redoStack.isNotEmpty()

    val canCompare: Boolean
        get() = hydrated && baselineParams != null && (comparingBaseline || !params.contentEquals(baselineParams))

    /** VisualParams to render in the live 3D scene (shows [baselineParams] while [comparingBaseline] is active). */
    val previewParams: ByteArray
        get() = if (comparingBaseline && baselineParams != null) baselineParams else params

    /** True when the current [params] represent a male avatar (`IDX_MALE`, id=80 >= 0.5). */
    val isMale: Boolean
        get() = VisualParams.isMaleAvatar(params)

    /** True when any wearable slot or shape slider has unsaved edits. */
    val hasAnyDirty: Boolean
        get() = dirty || dirtySlots.isNotEmpty()

    fun isSliderModifiedFromBaseline(spec: ShapeSliderSpec): Boolean {
        val base = baselineParams ?: return false
        if (!hydrated) return false
        val idx = spec.paramIndex
        if (idx !in params.indices || idx !in base.indices) return false
        return params[idx] != base[idx]
    }

    private fun currentHistorySnapshot(): ShapeHistorySnapshot {
        val shapeDraftEntry = draftWearables.entries.firstOrNull { it.key.first == WearableType.SHAPE }
        val shapeDirtyKey = dirtySlots.firstOrNull { it.first == WearableType.SHAPE }
        return ShapeHistorySnapshot(
            shapeParams = copySlotParamBytes(
                from = params,
                into = ByteArray(maxOf(params.size, VisualParams.STANDARD_PARAM_COUNT)),
                slot = WearableType.SHAPE,
            ),
            shapeDraftKey = shapeDraftEntry?.key,
            shapeDraft = shapeDraftEntry?.value,
            shapeDirtyKey = shapeDirtyKey,
        )
    }

    private fun applyHistorySnapshot(
        target: ShapeHistorySnapshot,
        nextUndoStack: List<ShapeHistorySnapshot>,
        nextRedoStack: List<ShapeHistorySnapshot>,
    ): BodyShapeEditorState {
        val nextParams = copySlotParamBytes(
            from = target.shapeParams,
            into = padVisualParams(params),
            slot = WearableType.SHAPE,
        )
        val nextDraftWearables = if (target.shapeDraft != null) {
            val shapeKey = target.shapeDraftKey?.takeIf { it.second != null } ?: activeKeyFor(WearableType.SHAPE)
            draftWearables.putCanonical(WearableType.SHAPE, shapeKey, target.shapeDraft)
        } else {
            val savedShapeEntry = savedWearables.entries.firstOrNull { it.key.first == WearableType.SHAPE }
            if (savedShapeEntry != null) {
                val rebuilt = savedShapeEntry.value.withVisualParams(nextParams, VisualParams.EDITABLE_SLIDERS)
                draftWearables.putCanonical(WearableType.SHAPE, savedShapeEntry.key, rebuilt)
            } else {
                draftWearables.filterKeys { it.first != WearableType.SHAPE }
            }
        }
        val nonShapeDirty = dirtySlots.filterNot { it.first == WearableType.SHAPE }.toSet()
        val nextDirtySlots = if (target.shapeDirtyKey != null) {
            val dirtyKey = target.shapeDirtyKey.takeIf { it.second != null } ?: activeKeyFor(WearableType.SHAPE)
            nonShapeDirty + dirtyKey
        } else {
            nonShapeDirty
        }
        return copy(
            params = nextParams,
            draftWearables = nextDraftWearables,
            dirtySlots = nextDirtySlots,
            dirty = nextDirtySlots.isNotEmpty(),
            undoStack = nextUndoStack,
            redoStack = nextRedoStack,
            dragStartSnapshot = null,
            comparingBaseline = false,
        )
    }

    private fun pushHistory(
        stack: List<ShapeHistorySnapshot>,
        snapshot: ShapeHistorySnapshot,
    ): List<ShapeHistorySnapshot> {
        val next = stack + snapshot
        return if (next.size > MAX_HISTORY_STEPS) next.takeLast(MAX_HISTORY_STEPS) else next
    }

    fun loadStateFor(slot: WearableType, itemId: UUID? = null): WearableLoadState? {
        wearableLoadStates[slot to itemId]?.let { return it }
        if (slot.allowsMultipleLayers) return null
        return if (itemId != null) {
            wearableLoadStates[slot to null]
        } else {
            wearableLoadStates.entries.firstOrNull { it.key.first == slot }?.value
        }
    }

    fun activeWearableFor(slot: WearableType, itemId: UUID? = null): LLWearable? {
        (draftWearables[slot to itemId] ?: savedWearables[slot to itemId])?.let { return it }
        if (slot.allowsMultipleLayers) return null
        return if (itemId != null) {
            draftWearables[slot to null] ?: savedWearables[slot to null]
        } else {
            draftWearables.entries.firstOrNull { it.key.first == slot }?.value
                ?: savedWearables.entries.firstOrNull { it.key.first == slot }?.value
        }
    }

    fun isSlotDirty(slot: WearableType, itemId: UUID? = null): Boolean {
        if ((slot to itemId) in dirtySlots) return true
        if (slot.allowsMultipleLayers) return false
        return if (itemId != null) {
            (slot to null) in dirtySlots
        } else {
            dirtySlots.any { it.first == slot }
        }
    }

    fun hasDirtyLayerInSlot(slot: WearableType): Boolean = dirtySlots.any { it.first == slot }

    fun onAppearanceUpdate(appearance: AvatarAppearanceState?): BodyShapeEditorState {
        if (appearance == null || appearance.visualParams.isEmpty()) {
            return this
        }
        if (!hydrated) {
            val incoming = padVisualParams(appearance.visualParams)
            return copy(
                hydrated = true,
                dirty = false,
                baselineParams = incoming,
                params = incoming.copyOf(),
                lastAppearanceRevision = appearance.revision,
                undoStack = emptyList(),
                redoStack = emptyList(),
                dragStartSnapshot = null,
                comparingBaseline = false,
            )
        }
        if (!hasAnyDirty && appearance.revision != lastAppearanceRevision) {
            val incoming = padVisualParams(appearance.visualParams)
            return copy(
                baselineParams = incoming,
                params = incoming.copyOf(),
                lastAppearanceRevision = appearance.revision,
                comparingBaseline = false,
            )
        }
        return this
    }

    private fun activeKeyFor(slot: WearableType, itemId: UUID? = null): Pair<WearableType, UUID?> {
        if (itemId != null) return slot to itemId
        if (slot.allowsMultipleLayers) return slot to null
        return draftWearables.keys.firstOrNull { it.first == slot && it.second != null }
            ?: savedWearables.keys.firstOrNull { it.first == slot && it.second != null }
            ?: wearableLoadStates.keys.firstOrNull { it.first == slot && it.second != null }
            ?: dirtySlots.firstOrNull { it.first == slot && it.second != null }
            ?: draftWearables.keys.firstOrNull { it.first == slot }
            ?: savedWearables.keys.firstOrNull { it.first == slot }
            ?: wearableLoadStates.keys.firstOrNull { it.first == slot }
            ?: dirtySlots.firstOrNull { it.first == slot }
            ?: (slot to null)
    }

    private fun <V> Map<Pair<WearableType, UUID?>, V>.putCanonical(
        slot: WearableType,
        key: Pair<WearableType, UUID?>,
        value: V,
    ): Map<Pair<WearableType, UUID?>, V> = if (!slot.allowsMultipleLayers) {
        filterKeys { it.first != slot } + (key to value)
    } else {
        this + (key to value)
    }

    private fun <V> Map<Pair<WearableType, UUID?>, V>.removeSlotKey(
        slot: WearableType,
        key: Pair<WearableType, UUID?>,
    ): Map<Pair<WearableType, UUID?>, V> = if (!slot.allowsMultipleLayers) {
        filterKeys { it.first != slot }
    } else {
        this - key
    }

    private fun Set<Pair<WearableType, UUID?>>.addCanonical(
        slot: WearableType,
        key: Pair<WearableType, UUID?>,
    ): Set<Pair<WearableType, UUID?>> = if (!slot.allowsMultipleLayers) {
        filterNot { it.first == slot }.toSet() + key
    } else {
        this + key
    }

    private fun Set<Pair<WearableType, UUID?>>.removeSlotKey(
        slot: WearableType,
        key: Pair<WearableType, UUID?>,
    ): Set<Pair<WearableType, UUID?>> = if (!slot.allowsMultipleLayers) {
        filterNot { it.first == slot }.toSet()
    } else {
        this - key
    }

    /**
     * Apply a continuous slider drag update. Captures [dragStartSnapshot] on the first drag tick
     * and clears [redoStack] / [comparingBaseline]; call [onSliderDragFinished] on pointer release
     * to coalesce the entire drag into a single undo step.
     */
    fun onSliderChanged(
        spec: ShapeSliderSpec,
        normalized: Float,
        itemId: UUID? = null,
    ): BodyShapeEditorState {
        val next = VisualParams.writeSlider(params, spec, normalized)
        val slot = spec.wearableType
        val key = activeKeyFor(slot, itemId)
        val existingWearable = activeWearableFor(slot, key.second)
        val nextDraftWearables = existingWearable?.let { wearable ->
            draftWearables.putCanonical(slot, key, wearable.withSliderNormalized(spec, normalized))
        } ?: draftWearables
        val migratedSaved = if (!slot.allowsMultipleLayers && key.second != null && key !in savedWearables) {
            savedWearables[slot to null]?.let { savedWearables.putCanonical(slot, key, it) } ?: savedWearables
        } else {
            savedWearables
        }
        val migratedLoadStates = if (!slot.allowsMultipleLayers && key.second != null && key !in wearableLoadStates) {
            wearableLoadStates[slot to null]?.let { wearableLoadStates.putCanonical(slot, key, it) } ?: wearableLoadStates
        } else {
            wearableLoadStates
        }
        val isShape = slot == WearableType.SHAPE
        val dragAnchor = if (isShape) dragStartSnapshot ?: currentHistorySnapshot() else dragStartSnapshot
        return copy(
            params = next,
            dirty = true,
            dirtySlots = dirtySlots.addCanonical(slot, key),
            wearableLoadStates = migratedLoadStates,
            savedWearables = migratedSaved,
            draftWearables = nextDraftWearables,
            redoStack = if (isShape) emptyList() else redoStack,
            dragStartSnapshot = dragAnchor,
            comparingBaseline = false,
        )
    }

    /**
     * Commit the in-progress drag captured by [onSliderChanged] as a single bounded undo step.
     */
    fun onSliderDragFinished(): BodyShapeEditorState {
        val anchor = dragStartSnapshot ?: return this
        val currentShapeDraft = draftWearables.entries.firstOrNull { it.key.first == WearableType.SHAPE }?.value
        val changed = !slotBytesEqual(anchor.shapeParams, params, WearableType.SHAPE) ||
            anchor.shapeDraft != currentShapeDraft
        return copy(
            undoStack = if (changed) pushHistory(undoStack, anchor) else undoStack,
            dragStartSnapshot = null,
        )
    }

    /**
     * Apply a discrete slider edit (such as inline numeric entry) and immediately record one
     * bounded undo step, clearing [redoStack] and exiting [comparingBaseline].
     */
    fun onSliderCommitted(
        spec: ShapeSliderSpec,
        normalized: Float,
        itemId: UUID? = null,
    ): BodyShapeEditorState {
        val isShape = spec.wearableType == WearableType.SHAPE
        val settled = if (isShape) onSliderDragFinished() else this
        val next = VisualParams.writeSlider(settled.params, spec, normalized)
        val slot = spec.wearableType
        val key = settled.activeKeyFor(slot, itemId)
        val nextDraftWearables = settled.activeWearableFor(slot, key.second)?.let { wearable ->
            settled.draftWearables.putCanonical(slot, key, wearable.withSliderNormalized(spec, normalized))
        } ?: settled.draftWearables
        if (next.contentEquals(settled.params) && nextDraftWearables == settled.draftWearables) {
            return settled.copy(comparingBaseline = false)
        }
        val migratedSaved = if (!slot.allowsMultipleLayers && key.second != null && key !in settled.savedWearables) {
            settled.savedWearables[slot to null]?.let { settled.savedWearables.putCanonical(slot, key, it) } ?: settled.savedWearables
        } else {
            settled.savedWearables
        }
        val migratedLoadStates = if (!slot.allowsMultipleLayers && key.second != null && key !in settled.wearableLoadStates) {
            settled.wearableLoadStates[slot to null]?.let { settled.wearableLoadStates.putCanonical(slot, key, it) } ?: settled.wearableLoadStates
        } else {
            settled.wearableLoadStates
        }
        val nextUndo = if (isShape) pushHistory(settled.undoStack, settled.currentHistorySnapshot()) else settled.undoStack
        return settled.copy(
            params = next,
            dirty = true,
            dirtySlots = settled.dirtySlots.addCanonical(slot, key),
            wearableLoadStates = migratedLoadStates,
            savedWearables = migratedSaved,
            draftWearables = nextDraftWearables,
            undoStack = nextUndo,
            redoStack = if (isShape) emptyList() else settled.redoStack,
            dragStartSnapshot = if (isShape) null else settled.dragStartSnapshot,
            comparingBaseline = false,
        )
    }

    /**
     * Restore a single slider parameter to its [baselineParams] value and record one undo step.
     */
    fun onResetSliderToBaseline(
        spec: ShapeSliderSpec,
        itemId: UUID? = null,
    ): BodyShapeEditorState {
        val isShape = spec.wearableType == WearableType.SHAPE
        val settled = if (isShape) onSliderDragFinished() else this
        val base = settled.baselineParams ?: return settled
        val idx = spec.paramIndex
        if (idx !in settled.params.indices || idx !in base.indices) return settled
        if (settled.params[idx] == base[idx]) return settled.copy(comparingBaseline = false)

        val nextUndo = if (isShape) pushHistory(settled.undoStack, settled.currentHistorySnapshot()) else settled.undoStack
        val nextParams = settled.params.copyOf().also { it[idx] = base[idx] }
        val baseNormalized = VisualParams.readSlider(base, spec)
        val slot = spec.wearableType
        val key = settled.activeKeyFor(slot, itemId)
        val nextDraftWearables = settled.activeWearableFor(slot, key.second)?.let { wearable ->
            settled.draftWearables.putCanonical(slot, key, wearable.withSliderNormalized(spec, baseNormalized))
        } ?: settled.draftWearables
        val slotStillDirty = !slotBytesEqual(nextParams, base, slot)
        val nextDirtySlots = if (slotStillDirty) {
            settled.dirtySlots.addCanonical(slot, key)
        } else {
            settled.dirtySlots.removeSlotKey(slot, key)
        }
        return settled.copy(
            params = nextParams,
            dirty = nextDirtySlots.isNotEmpty(),
            dirtySlots = nextDirtySlots,
            draftWearables = nextDraftWearables,
            undoStack = nextUndo,
            redoStack = if (isShape) emptyList() else settled.redoStack,
            dragStartSnapshot = if (isShape) null else settled.dragStartSnapshot,
            comparingBaseline = false,
        )
    }

    /** Revert the most recent history step and push the current state onto [redoStack]. */
    fun onUndo(): BodyShapeEditorState {
        if (!hydrated) return this
        val target: ShapeHistorySnapshot
        val nextUndo: List<ShapeHistorySnapshot>
        if (dragStartSnapshot != null) {
            target = dragStartSnapshot
            nextUndo = undoStack
        } else if (undoStack.isNotEmpty()) {
            target = undoStack.last()
            nextUndo = undoStack.dropLast(1)
        } else {
            return this
        }
        val current = currentHistorySnapshot()
        return applyHistorySnapshot(
            target = target,
            nextUndoStack = nextUndo,
            nextRedoStack = pushHistory(redoStack, current),
        )
    }

    /** Re-apply the most recently undone history step and push the current state onto [undoStack]. */
    fun onRedo(): BodyShapeEditorState {
        if (!hydrated || redoStack.isEmpty()) return this
        val target = redoStack.last()
        val current = currentHistorySnapshot()
        return applyHistorySnapshot(
            target = target,
            nextUndoStack = pushHistory(undoStack, current),
            nextRedoStack = redoStack.dropLast(1),
        )
    }

    /**
     * Toggle transient baseline comparison mode without modifying [params], [dirtySlots], or history.
     */
    fun onToggleCompareBaseline(): BodyShapeEditorState {
        if (!hydrated || baselineParams == null) return this
        val nextComparing = !comparingBaseline
        if (nextComparing && params.contentEquals(baselineParams)) return this
        return copy(comparingBaseline = nextComparing)
    }

    fun setComparingBaseline(comparing: Boolean): BodyShapeEditorState {
        if (!comparing) return copy(comparingBaseline = false)
        if (!hydrated || baselineParams == null || params.contentEquals(baselineParams)) return this
        return copy(comparingBaseline = true)
    }

    fun snapshot(): BodyShapeEditorState = copy(
        baselineParams = baselineParams?.copyOf(),
        params = params.copyOf(),
    )

    fun onRevert(): BodyShapeEditorState {
        val settled = onSliderDragFinished()
        val base = padVisualParams(settled.baselineParams ?: VisualParams.defaultParams())
        val remainingDirty = settled.dirtySlots.filterNot { it.first == WearableType.SHAPE }.toSet()
        val restored = if (remainingDirty.isEmpty()) {
            base
        } else {
            copySlotParamBytes(from = base, into = padVisualParams(settled.params), slot = WearableType.SHAPE)
        }
        val shapeKey = settled.activeKeyFor(WearableType.SHAPE)
        val savedShape = settled.savedWearables[shapeKey]
            ?: settled.savedWearables.entries.firstOrNull { it.key.first == WearableType.SHAPE }?.value
        val nextDraftWearables = if (savedShape != null) {
            settled.draftWearables.putCanonical(WearableType.SHAPE, shapeKey, savedShape)
        } else {
            settled.draftWearables.filterKeys { it.first != WearableType.SHAPE }
        }
        val changed = !restored.contentEquals(settled.params) || nextDraftWearables != settled.draftWearables
        val nextUndo = if (changed) pushHistory(settled.undoStack, settled.currentHistorySnapshot()) else settled.undoStack
        return settled.copy(
            params = restored,
            dirty = remainingDirty.isNotEmpty(),
            dirtySlots = remainingDirty,
            draftWearables = nextDraftWearables,
            syncPending = false,
            syncSaveAsNewPending = false,
            shapeSyncRetryRequest = null,
            undoStack = nextUndo,
            redoStack = if (changed) emptyList() else settled.redoStack,
            dragStartSnapshot = null,
            comparingBaseline = false,
        )
    }

    fun onDiscardAll(): BodyShapeEditorState {
        val restored = (baselineParams ?: VisualParams.defaultParams()).copyOf()
        return copy(
            params = restored,
            dirty = false,
            dirtySlots = emptySet(),
            draftWearables = savedWearables.toMap(),
            syncPending = false,
            syncSaveAsNewPending = false,
            shapeSyncRetryRequest = null,
            undoStack = emptyList(),
            redoStack = emptyList(),
            dragStartSnapshot = null,
            comparingBaseline = false,
        )
    }

    fun onResetNeutral(itemId: UUID? = null): BodyShapeEditorState {
        val settled = onSliderDragFinished()
        val neutralAll = VisualParams.defaultParams()
        val otherDirty = settled.dirtySlots.filterNot { it.first == WearableType.SHAPE }.toSet()
        val nextParams = copySlotParamBytes(
            from = neutralAll,
            into = padVisualParams(settled.params),
            slot = WearableType.SHAPE,
        )
        val shapeKey = settled.activeKeyFor(WearableType.SHAPE, itemId)
        val shapeDiffersFromBaseline = settled.baselineParams != null && !slotBytesEqual(nextParams, settled.baselineParams, WearableType.SHAPE)
        val nextDirtySlots = if (shapeDiffersFromBaseline) otherDirty + shapeKey else otherDirty
        val nextDraftWearables = settled.activeWearableFor(WearableType.SHAPE, shapeKey.second)?.let { baseWearable ->
            var updated = baseWearable
            for (spec in VisualParams.EDITABLE_SLIDERS) {
                updated = updated.withSliderNormalized(spec, spec.defaultNormalized)
            }
            settled.draftWearables.putCanonical(WearableType.SHAPE, shapeKey, updated)
        } ?: settled.draftWearables
        val changed = !nextParams.contentEquals(settled.params) || nextDraftWearables != settled.draftWearables
        val nextUndo = if (changed) pushHistory(settled.undoStack, settled.currentHistorySnapshot()) else settled.undoStack
        return settled.copy(
            params = nextParams,
            dirty = nextDirtySlots.isNotEmpty(),
            dirtySlots = nextDirtySlots,
            draftWearables = nextDraftWearables,
            undoStack = nextUndo,
            redoStack = if (changed) emptyList() else settled.redoStack,
            dragStartSnapshot = null,
            comparingBaseline = false,
        )
    }

    fun onSyncedToGrid(
        shapeItemId: UUID? = null,
        shapeName: String? = null,
        ownerId: UUID? = null,
        savedAsNew: Boolean = false,
    ): BodyShapeEditorState {
        val remainingDirty = dirtySlots.filterNot { it.first == WearableType.SHAPE }.toSet()
        val nextBaseline = if (remainingDirty.isEmpty()) {
            params.copyOf()
        } else {
            copySlotParamBytes(
                from = params,
                into = padVisualParams(baselineParams ?: VisualParams.defaultParams()),
                slot = WearableType.SHAPE,
            )
        }
        val previousShapeKey = activeKeyFor(WearableType.SHAPE)
        val targetShapeKey = if (shapeItemId != null) WearableType.SHAPE to shapeItemId else previousShapeKey
        val activeShape = activeWearableFor(WearableType.SHAPE, targetShapeKey.second)
            ?: activeWearableFor(WearableType.SHAPE, previousShapeKey.second)
        val promotedAsNewCopy = savedAsNew || syncSaveAsNewPending || (
            shapeItemId != null &&
                previousShapeKey.second != null &&
                shapeItemId != previousShapeKey.second
            )
        val syncedShape = activeShape?.let { shape ->
            if (promotedAsNewCopy) {
                shape.asOwnedEditableCopy(
                    newName = shapeName,
                    ownerId = ownerId ?: WearablePermissions.NULL_UUID,
                )
            } else {
                shape
            }
        }
        val nextLoadStates = if (syncedShape != null) {
            wearableLoadStates.putCanonical(WearableType.SHAPE, targetShapeKey, WearableLoadState.Loaded(syncedShape))
        } else {
            wearableLoadStates.filterKeys { it.first != WearableType.SHAPE || it == targetShapeKey }
        }
        val nextSaved = if (syncedShape != null) {
            savedWearables.putCanonical(WearableType.SHAPE, targetShapeKey, syncedShape)
        } else {
            savedWearables.filterKeys { it.first != WearableType.SHAPE || it == targetShapeKey }
        }
        val nextDrafts = if (syncedShape != null) {
            draftWearables.putCanonical(WearableType.SHAPE, targetShapeKey, syncedShape)
        } else {
            draftWearables.filterKeys { it.first != WearableType.SHAPE || it == targetShapeKey }
        }
        return copy(
            baselineParams = nextBaseline,
            dirty = remainingDirty.isNotEmpty(),
            dirtySlots = remainingDirty,
            syncPending = false,
            syncSaveAsNewPending = false,
            shapeSyncRetryRequest = null,
            undoStack = emptyList(),
            redoStack = emptyList(),
            dragStartSnapshot = null,
            comparingBaseline = false,
            wearableLoadStates = nextLoadStates,
            savedWearables = nextSaved,
            draftWearables = nextDrafts,
        )
    }

    fun onSyncStarted(
        saveAsNew: Boolean = false,
        newShapeName: String? = null,
    ): BodyShapeEditorState = copy(
        syncPending = true,
        syncSaveAsNewPending = saveAsNew,
        shapeSyncRetryRequest = ShapeSyncRetryRequest(
            saveAsNew = saveAsNew,
            newShapeName = if (saveAsNew) newShapeName else null,
        ),
    )

    fun onSyncFinishedWithError(): BodyShapeEditorState = copy(
        syncPending = false,
        syncSaveAsNewPending = false,
    )

    /**
     * Reconcile grid sync progress from [AppearanceSyncState].
     * Keeps [dirty] active on `Uploading`, `Baking`, or pre-upload `Failed`, and reconciles the
     * saved draft via [onSyncedToGrid] when [AppearanceSyncState.Succeeded] or a post-upload
     * rebake failure (`Failed(persisted = true)`) is observed for an in-flight sync.
     */
    fun onSyncStateChanged(
        syncState: AppearanceSyncState,
        shapeItemId: UUID? = null,
        shapeName: String? = null,
        ownerId: UUID? = null,
        savedAsNew: Boolean = false,
    ): BodyShapeEditorState = when (syncState) {
        is AppearanceSyncState.Succeeded -> if (syncPending) {
            onSyncedToGrid(
                shapeItemId = shapeItemId,
                shapeName = shapeName,
                ownerId = ownerId,
                savedAsNew = savedAsNew,
            )
        } else if (shapeSyncRetryRequest != null) {
            copy(shapeSyncRetryRequest = null)
        } else {
            this
        }

        is AppearanceSyncState.Failed -> if (syncPending) {
            if (syncState.persisted) {
                onSyncedToGrid(
                    shapeItemId = shapeItemId,
                    shapeName = shapeName,
                    ownerId = ownerId,
                    savedAsNew = savedAsNew,
                )
            } else {
                copy(syncPending = false, syncSaveAsNewPending = false)
            }
        } else if (syncState.persisted && shapeSyncRetryRequest != null) {
            copy(shapeSyncRetryRequest = null)
        } else {
            this
        }

        is AppearanceSyncState.Idle -> if (syncPending) {
            copy(
                syncPending = false,
                syncSaveAsNewPending = false,
                shapeSyncRetryRequest = null,
            )
        } else {
            this
        }

        is AppearanceSyncState.Uploading, is AppearanceSyncState.Baking -> this
    }

    fun onWearableLoading(slot: WearableType, itemId: UUID? = null): BodyShapeEditorState {
        val key = slot to itemId
        return copy(
            wearableLoadStates = wearableLoadStates.putCanonical(slot, key, WearableLoadState.Loading),
        )
    }

    fun onWearableLoaded(slot: WearableType, wearable: LLWearable, itemId: UUID? = null): BodyShapeEditorState {
        val key = slot to itemId
        val baseParams = baselineParams ?: params
        val synced = wearable.applyToVisualParams(baseParams)
        val hasMatchingDirtyDraft = if (!slot.allowsMultipleLayers) {
            dirtySlots.any { (dirtySlot, dirtyItemId) ->
                dirtySlot == slot && (itemId == null || dirtyItemId == null || dirtyItemId == itemId)
            }
        } else {
            key in dirtySlots
        }
        val replacedDifferentItem = !slot.allowsMultipleLayers &&
            itemId != null &&
            !hasMatchingDirtyDraft &&
            dirtySlots.any { (dirtySlot, dirtyItemId) ->
                dirtySlot == slot && dirtyItemId != null && dirtyItemId != itemId
            }
        val existingDraft = if (!slot.allowsMultipleLayers) {
            draftWearables[key]
                ?: draftWearables.entries.firstOrNull { (draftKey, _) ->
                    draftKey.first == slot && (itemId == null || draftKey.second == null || draftKey.second == itemId)
                }?.value
        } else {
            draftWearables[key]
        }
        val resolvedDraft = if (hasMatchingDirtyDraft) {
            existingDraft ?: wearable.withSlotVisualParams(params, slot)
        } else {
            wearable
        }
        val nextDirtySlots = when {
            hasMatchingDirtyDraft -> dirtySlots.addCanonical(slot, key)
            replacedDifferentItem -> dirtySlots.filterNot { it.first == slot }.toSet()
            else -> dirtySlots
        }
        val slotHasDirtyLayer = nextDirtySlots.any { it.first == slot }
        val nextParams = when {
            nextDirtySlots.isEmpty() -> synced.copyOf()
            !slotHasDirtyLayer -> wearable.applyToVisualParams(params)
            else -> params
        }
        return copy(
            hydrated = true,
            baselineParams = synced,
            params = nextParams,
            dirty = nextDirtySlots.isNotEmpty(),
            dirtySlots = nextDirtySlots,
            wearableLoadStates = wearableLoadStates.putCanonical(slot, key, WearableLoadState.Loaded(wearable)),
            savedWearables = savedWearables.putCanonical(slot, key, wearable),
            draftWearables = draftWearables.putCanonical(slot, key, resolvedDraft),
        )
    }

    fun onWearableLoadFailed(slot: WearableType, reason: String? = null, itemId: UUID? = null): BodyShapeEditorState {
        val key = slot to itemId
        val slotDirty = isSlotDirty(slot, itemId)
        return copy(
            wearableLoadStates = wearableLoadStates.putCanonical(slot, key, WearableLoadState.LoadFailed(reason)),
            savedWearables = savedWearables.removeSlotKey(slot, key),
            draftWearables = if (slotDirty) draftWearables else draftWearables.removeSlotKey(slot, key),
        )
    }

    fun onWearableEdited(
        slot: WearableType,
        nextWearable: LLWearable?,
        nextParams: ByteArray,
        itemId: UUID? = null,
    ): BodyShapeEditorState {
        val key = slot to itemId
        val loadState = loadStateFor(slot, itemId)
        if (nextWearable == null &&
            (
                loadState is WearableLoadState.Loading ||
                    loadState is WearableLoadState.LoadFailed
                )
        ) {
            return this
        }
        return copy(
            params = nextParams,
            dirty = true,
            dirtySlots = dirtySlots.addCanonical(slot, key),
            draftWearables = if (nextWearable != null) draftWearables.putCanonical(slot, key, nextWearable) else draftWearables,
            redoStack = if (slot == WearableType.SHAPE) emptyList() else redoStack,
            comparingBaseline = false,
        )
    }

    fun onWearableSaved(
        slot: WearableType,
        savedWearable: LLWearable?,
        itemId: UUID? = null,
        newItemId: UUID? = itemId,
    ): BodyShapeEditorState {
        val oldKey = slot to itemId
        val targetKey = slot to newItemId
        val remainingDirty = if (!slot.allowsMultipleLayers) {
            dirtySlots.filterNot { it.first == slot }.toSet()
        } else {
            dirtySlots - oldKey - targetKey
        }
        val currentBaseline = padVisualParams(baselineParams ?: VisualParams.defaultParams())
        val baseWithSaved = savedWearable?.applyToVisualParams(currentBaseline) ?: currentBaseline
        val hasDirtySibling = slot.allowsMultipleLayers && remainingDirty.any { it.first == slot }
        val nextBaseline = if (hasDirtySibling) {
            baseWithSaved
        } else {
            copySlotParamBytes(from = params, into = baseWithSaved, slot = slot)
        }
        val nextLoadStates = if (savedWearable != null) {
            if (!slot.allowsMultipleLayers) {
                wearableLoadStates.putCanonical(slot, targetKey, WearableLoadState.Loaded(savedWearable))
            } else {
                (if (oldKey != targetKey) wearableLoadStates - oldKey else wearableLoadStates) +
                    (targetKey to WearableLoadState.Loaded(savedWearable))
            }
        } else if (!slot.allowsMultipleLayers) {
            wearableLoadStates.filterKeys { it.first != slot || it == targetKey }
        } else if (oldKey != targetKey) {
            wearableLoadStates - oldKey
        } else {
            wearableLoadStates
        }
        val nextSaved = if (savedWearable != null) {
            if (!slot.allowsMultipleLayers) {
                savedWearables.putCanonical(slot, targetKey, savedWearable)
            } else {
                (if (oldKey != targetKey) savedWearables - oldKey else savedWearables) + (targetKey to savedWearable)
            }
        } else if (!slot.allowsMultipleLayers) {
            savedWearables.filterKeys { it.first != slot || it == targetKey }
        } else if (oldKey != targetKey) {
            savedWearables - oldKey
        } else {
            savedWearables
        }
        val nextDrafts = if (savedWearable != null) {
            if (!slot.allowsMultipleLayers) {
                draftWearables.putCanonical(slot, targetKey, savedWearable)
            } else {
                (if (oldKey != targetKey) draftWearables - oldKey else draftWearables) + (targetKey to savedWearable)
            }
        } else if (!slot.allowsMultipleLayers) {
            draftWearables.filterKeys { it.first != slot || it == targetKey }
        } else if (oldKey != targetKey) {
            draftWearables - oldKey
        } else {
            draftWearables
        }
        val clearHistory = slot == WearableType.SHAPE
        val clearCompare = clearHistory || remainingDirty.isEmpty()
        return copy(
            baselineParams = nextBaseline,
            dirty = remainingDirty.isNotEmpty(),
            dirtySlots = remainingDirty,
            syncPending = if (slot == WearableType.SHAPE) false else syncPending,
            syncSaveAsNewPending = if (slot == WearableType.SHAPE) false else syncSaveAsNewPending,
            shapeSyncRetryRequest = if (slot == WearableType.SHAPE) null else shapeSyncRetryRequest,
            undoStack = if (clearHistory) emptyList() else undoStack,
            redoStack = if (clearHistory) emptyList() else redoStack,
            dragStartSnapshot = if (clearHistory) null else dragStartSnapshot,
            comparingBaseline = if (clearCompare) false else comparingBaseline,
            wearableLoadStates = nextLoadStates,
            savedWearables = nextSaved,
            draftWearables = nextDrafts,
        )
    }

    fun onWearableDiscarded(slot: WearableType, itemId: UUID? = null): BodyShapeEditorState {
        val key = slot to itemId
        val saved = if (!slot.allowsMultipleLayers) {
            savedWearables[key] ?: savedWearables.entries.firstOrNull { it.key.first == slot }?.value
        } else {
            savedWearables[key]
        }
        val remainingDirty = dirtySlots.removeSlotKey(slot, key)
        val baseParams = padVisualParams(baselineParams ?: VisualParams.defaultParams())
        val restoredSlotParams = copySlotParamBytes(from = baseParams, into = padVisualParams(params), slot = slot)
        var restoredParams = saved?.applyToVisualParams(restoredSlotParams) ?: restoredSlotParams
        if (slot.allowsMultipleLayers) {
            for (dirtyKey in remainingDirty) {
                if (dirtyKey.first == slot) {
                    val siblingDraft = draftWearables[dirtyKey] ?: continue
                    restoredParams = siblingDraft.applyToVisualParams(restoredParams)
                }
            }
        }
        val clearHistory = slot == WearableType.SHAPE
        val clearCompare = clearHistory || remainingDirty.isEmpty()
        return copy(
            params = restoredParams,
            dirty = remainingDirty.isNotEmpty(),
            dirtySlots = remainingDirty,
            draftWearables = if (saved != null) {
                draftWearables.putCanonical(slot, key, saved)
            } else {
                draftWearables.removeSlotKey(slot, key)
            },
            shapeSyncRetryRequest = if (slot == WearableType.SHAPE) null else shapeSyncRetryRequest,
            undoStack = if (clearHistory) emptyList() else undoStack,
            redoStack = if (clearHistory) emptyList() else redoStack,
            dragStartSnapshot = if (clearHistory) null else dragStartSnapshot,
            comparingBaseline = if (clearCompare) false else comparingBaseline,
        )
    }

    fun restoreSlotSnapshot(
        slot: WearableType,
        previousWearable: LLWearable?,
        previousParams: ByteArray,
        wasSlotDirty: Boolean,
        itemId: UUID? = null,
    ): BodyShapeEditorState {
        val key = activeKeyFor(slot, itemId)
        val nextDirtySlots = if (wasSlotDirty) dirtySlots.addCanonical(slot, key) else dirtySlots.removeSlotKey(slot, key)
        val nextParams = copySlotParamBytes(
            from = padVisualParams(previousParams),
            into = padVisualParams(params),
            slot = slot,
        )
        return copy(
            params = nextParams,
            dirty = nextDirtySlots.isNotEmpty(),
            dirtySlots = nextDirtySlots,
            draftWearables = if (previousWearable != null) {
                draftWearables.putCanonical(slot, key, previousWearable)
            } else {
                draftWearables.removeSlotKey(slot, key)
            },
            comparingBaseline = false,
        )
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BodyShapeEditorState) return false
        return hydrated == other.hydrated &&
            dirty == other.dirty &&
            lastAppearanceRevision == other.lastAppearanceRevision &&
            baselineParams.contentEquals(other.baselineParams) &&
            params.contentEquals(other.params) &&
            wearableLoadStates == other.wearableLoadStates &&
            savedWearables == other.savedWearables &&
            draftWearables == other.draftWearables &&
            dirtySlots == other.dirtySlots &&
            syncPending == other.syncPending &&
            syncSaveAsNewPending == other.syncSaveAsNewPending &&
            shapeSyncRetryRequest == other.shapeSyncRetryRequest &&
            undoStack == other.undoStack &&
            redoStack == other.redoStack &&
            dragStartSnapshot == other.dragStartSnapshot &&
            comparingBaseline == other.comparingBaseline
    }

    override fun hashCode(): Int {
        var result = hydrated.hashCode()
        result = 31 * result + dirty.hashCode()
        result = 31 * result + (baselineParams?.contentHashCode() ?: 0)
        result = 31 * result + params.contentHashCode()
        result = 31 * result + lastAppearanceRevision.hashCode()
        result = 31 * result + wearableLoadStates.hashCode()
        result = 31 * result + savedWearables.hashCode()
        result = 31 * result + draftWearables.hashCode()
        result = 31 * result + dirtySlots.hashCode()
        result = 31 * result + syncPending.hashCode()
        result = 31 * result + syncSaveAsNewPending.hashCode()
        result = 31 * result + (shapeSyncRetryRequest?.hashCode() ?: 0)
        result = 31 * result + undoStack.hashCode()
        result = 31 * result + redoStack.hashCode()
        result = 31 * result + (dragStartSnapshot?.hashCode() ?: 0)
        result = 31 * result + comparingBaseline.hashCode()
        return result
    }

    companion object {
        const val MAX_HISTORY_STEPS: Int = 50

        fun initial(appearance: AvatarAppearanceState?): BodyShapeEditorState = BodyShapeEditorState().onAppearanceUpdate(appearance)

        internal fun paramIndicesFor(slot: WearableType): Set<Int> = VisualParams.wireIndicesFor(slot)

        private fun copySlotParamBytes(
            from: ByteArray,
            into: ByteArray,
            slot: WearableType,
        ): ByteArray {
            val out = into.copyOf()
            for (idx in paramIndicesFor(slot)) {
                if (idx in from.indices && idx in out.indices) {
                    out[idx] = from[idx]
                }
            }
            return out
        }

        private fun slotBytesEqual(
            a: ByteArray,
            b: ByteArray,
            slot: WearableType,
        ): Boolean {
            for (idx in paramIndicesFor(slot)) {
                val av = if (idx in a.indices) a[idx] else 0
                val bv = if (idx in b.indices) b[idx] else 0
                if (av != bv) return false
            }
            return true
        }
    }
}

/**
 * Push live shape slider preview params (including Hover `id=11001` via `visualParams[IDX_HOVER]`)
 * to [SceneStore] so all three shape editors update the live 3D avatar consistently while keeping
 * `SceneStore.hoverHeight` as pure Grid Hover Offset (`AgentPreferences`).
 */
internal fun applyShapePreviewToScene(
    host: ViewerHost,
    selfId: java.util.UUID?,
    nextParams: ByteArray,
    editedSpec: ShapeSliderSpec? = null,
    authoritative: Boolean = false,
) {
    applyShapePreviewToSceneStore(
        scene = host.session.scene,
        selfId = selfId,
        nextParams = nextParams,
        activeGridHoverZ = host.localHoverHeight.value,
        editedSpec = editedSpec,
        authoritative = authoritative,
    )
}

internal fun applyShapePreviewToSceneStore(
    scene: app.linkpoint.core.scene.SceneStore,
    selfId: java.util.UUID?,
    nextParams: ByteArray,
    activeGridHoverZ: Float = 0f,
    editedSpec: ShapeSliderSpec? = null,
    authoritative: Boolean = false,
) {
    if (selfId == null) return
    val prev = scene.avatarAppearance(selfId)
    val nextHover = VisualParams.resolvePreviewHoverHeight(
        editedSpec = editedSpec,
        visualParams = nextParams,
        previousHoverHeight = prev?.hoverHeight ?: Vec3.ZERO,
        activeGridHoverZ = activeGridHoverZ,
    )
    scene.applyAvatarAppearance(
        avatarId = selfId,
        textureEntryBytes = ByteArray(0),
        visualParams = nextParams,
        appearanceVersion = prev?.appearanceVersion ?: 0,
        cofVersion = prev?.cofVersion ?: 0,
        hoverHeight = nextHover,
        authoritative = authoritative,
    )
}

/** Pad [raw] VisualParams to [VisualParams.STANDARD_PARAM_COUNT] (249 bytes) with neutral defaults. */
internal fun padVisualParams(raw: ByteArray): ByteArray = if (raw.size >= VisualParams.STANDARD_PARAM_COUNT) {
    raw.copyOf()
} else {
    VisualParams.defaultParams().also { padded ->
        if (raw.isNotEmpty()) {
            raw.copyInto(padded, endIndex = minOf(raw.size, padded.size))
        }
    }
}

/** Filter [sliders] by [query] (matching label or category case-insensitively) and group by category. */
internal fun filterShapeSliders(
    sliders: List<ShapeSliderSpec>,
    query: String,
): Map<String, List<ShapeSliderSpec>> {
    val trimmed = query.trim()
    val matched = if (trimmed.isEmpty()) {
        sliders
    } else {
        sliders.filter { spec ->
            spec.label.contains(trimmed, ignoreCase = true) ||
                spec.category.contains(trimmed, ignoreCase = true)
        }
    }
    return matched.groupBy { it.category }
}
