package app.linkpoint.viewer.ui

import app.linkpoint.core.model.AppearanceSyncState
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.scene.AvatarAppearanceState
import app.linkpoint.core.scene.LLWearable
import app.linkpoint.core.scene.ShapeSliderSpec
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.VisualParams
import app.linkpoint.viewer.ViewerHost
import java.util.UUID

/** Explicit loading lifecycle for a worn wearable fetched from the grid in the Appearance editor. */
internal sealed interface WearableLoadState {
    data object Loading : WearableLoadState
    data class Loaded(val wearable: LLWearable) : WearableLoadState
    data class LoadFailed(val reason: String? = null) : WearableLoadState
}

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
) {
    val canRevert: Boolean
        get() = hydrated && baselineParams != null && !params.contentEquals(baselineParams)

    /** True when the current [params] represent a male avatar (`IDX_MALE`, id=80 >= 0.5). */
    val isMale: Boolean
        get() = VisualParams.isMaleAvatar(params)

    /** True when any wearable slot or shape slider has unsaved edits. */
    val hasAnyDirty: Boolean
        get() = dirty || dirtySlots.isNotEmpty()

    fun loadStateFor(slot: WearableType, itemId: UUID? = null): WearableLoadState? = wearableLoadStates[slot to itemId]

    fun activeWearableFor(slot: WearableType, itemId: UUID? = null): LLWearable? = draftWearables[slot to itemId] ?: savedWearables[slot to itemId]

    fun isSlotDirty(slot: WearableType, itemId: UUID? = null): Boolean = (slot to itemId) in dirtySlots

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
            )
        }
        if (!hasAnyDirty && appearance.revision != lastAppearanceRevision) {
            val incoming = padVisualParams(appearance.visualParams)
            return copy(
                baselineParams = incoming,
                params = incoming.copyOf(),
                lastAppearanceRevision = appearance.revision,
            )
        }
        return this
    }

    private fun activeKeyFor(slot: WearableType, itemId: UUID? = null): Pair<WearableType, UUID?> {
        if (itemId != null) return slot to itemId
        return draftWearables.keys.firstOrNull { it.first == slot }
            ?: savedWearables.keys.firstOrNull { it.first == slot }
            ?: wearableLoadStates.keys.firstOrNull { it.first == slot }
            ?: dirtySlots.firstOrNull { it.first == slot }
            ?: (slot to null)
    }

    fun onSliderChanged(spec: ShapeSliderSpec, normalized: Float): BodyShapeEditorState {
        val next = VisualParams.writeSlider(params, spec, normalized)
        val slot = spec.wearableType
        val key = activeKeyFor(slot)
        val nextDraftWearables = activeWearableFor(slot, key.second)?.let { wearable ->
            draftWearables + (key to wearable.withSliderNormalized(spec, normalized))
        } ?: draftWearables
        return copy(
            params = next,
            dirty = true,
            dirtySlots = dirtySlots + key,
            draftWearables = nextDraftWearables,
        )
    }

    fun snapshot(): BodyShapeEditorState = copy(
        baselineParams = baselineParams?.copyOf(),
        params = params.copyOf(),
    )

    fun onRevert(): BodyShapeEditorState {
        val base = padVisualParams(baselineParams ?: VisualParams.defaultParams())
        val remainingDirty = dirtySlots.filterNot { it.first == WearableType.SHAPE }.toSet()
        val restored = if (remainingDirty.isEmpty()) {
            base
        } else {
            copySlotParamBytes(from = base, into = padVisualParams(params), slot = WearableType.SHAPE)
        }
        val shapeKey = activeKeyFor(WearableType.SHAPE)
        val savedShape = savedWearables[shapeKey]
        val nextDraftWearables = if (savedShape != null) {
            draftWearables + (shapeKey to savedShape)
        } else {
            draftWearables.filterKeys { it.first != WearableType.SHAPE }
        }
        return copy(
            params = restored,
            dirty = remainingDirty.isNotEmpty(),
            dirtySlots = remainingDirty,
            draftWearables = nextDraftWearables,
            syncPending = false,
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
        )
    }

    fun onResetNeutral(): BodyShapeEditorState {
        val neutralAll = VisualParams.defaultParams()
        val otherDirty = dirtySlots.filterNot { it.first == WearableType.SHAPE }.toSet()
        val nextParams = if (otherDirty.isEmpty()) {
            neutralAll
        } else {
            copySlotParamBytes(from = neutralAll, into = padVisualParams(params), slot = WearableType.SHAPE)
        }
        val shapeKey = activeKeyFor(WearableType.SHAPE)
        val shapeDiffersFromBaseline = baselineParams != null && !slotBytesEqual(nextParams, baselineParams, WearableType.SHAPE)
        val nextDirtySlots = if (shapeDiffersFromBaseline) otherDirty + shapeKey else otherDirty
        val nextDraftWearables = activeWearableFor(WearableType.SHAPE, shapeKey.second)?.let { baseWearable ->
            var updated = baseWearable
            for (spec in VisualParams.EDITABLE_SLIDERS) {
                updated = updated.withSliderNormalized(spec, spec.defaultNormalized)
            }
            draftWearables + (shapeKey to updated)
        } ?: draftWearables
        return copy(
            params = nextParams,
            dirty = nextDirtySlots.isNotEmpty(),
            dirtySlots = nextDirtySlots,
            draftWearables = nextDraftWearables,
        )
    }

    fun onSyncedToGrid(): BodyShapeEditorState {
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
        val shapeKey = activeKeyFor(WearableType.SHAPE)
        val activeShape = activeWearableFor(WearableType.SHAPE, shapeKey.second)
        return copy(
            baselineParams = nextBaseline,
            dirty = remainingDirty.isNotEmpty(),
            dirtySlots = remainingDirty,
            syncPending = false,
            wearableLoadStates = if (activeShape != null) {
                wearableLoadStates + (shapeKey to WearableLoadState.Loaded(activeShape))
            } else {
                wearableLoadStates
            },
            savedWearables = if (activeShape != null) {
                savedWearables + (shapeKey to activeShape)
            } else {
                savedWearables
            },
            draftWearables = if (activeShape != null) {
                draftWearables + (shapeKey to activeShape)
            } else {
                draftWearables
            },
        )
    }

    fun onSyncStarted(): BodyShapeEditorState = copy(syncPending = true)

    /**
     * Reconcile grid sync progress from [AppearanceSyncState].
     * Keeps [dirty] active on `Uploading`, `Baking`, or `Failed`, and clears [dirty] only when
     * [AppearanceSyncState.Succeeded] is observed for an in-flight sync.
     */
    fun onSyncStateChanged(syncState: AppearanceSyncState): BodyShapeEditorState = when (syncState) {
        is AppearanceSyncState.Succeeded -> if (syncPending) onSyncedToGrid() else this
        is AppearanceSyncState.Failed -> if (syncPending) copy(syncPending = false) else this
        is AppearanceSyncState.Uploading, is AppearanceSyncState.Baking, is AppearanceSyncState.Idle -> this
    }

    fun onWearableLoading(slot: WearableType, itemId: UUID? = null): BodyShapeEditorState = copy(
        wearableLoadStates = wearableLoadStates + ((slot to itemId) to WearableLoadState.Loading),
    )

    fun onWearableLoaded(slot: WearableType, wearable: LLWearable, itemId: UUID? = null): BodyShapeEditorState {
        val key = slot to itemId
        val baseParams = baselineParams ?: params
        val synced = wearable.applyToVisualParams(baseParams)
        val nextParams = if (!hasAnyDirty) synced.copyOf() else params
        return copy(
            hydrated = true,
            baselineParams = synced,
            params = nextParams,
            wearableLoadStates = wearableLoadStates + (key to WearableLoadState.Loaded(wearable)),
            savedWearables = savedWearables + (key to wearable),
            draftWearables = if (key in dirtySlots) draftWearables else draftWearables + (key to wearable),
        )
    }

    fun onWearableLoadFailed(slot: WearableType, reason: String? = null, itemId: UUID? = null): BodyShapeEditorState {
        val key = slot to itemId
        return copy(
            wearableLoadStates = wearableLoadStates + (key to WearableLoadState.LoadFailed(reason)),
            savedWearables = savedWearables - key,
            draftWearables = if (key in dirtySlots) draftWearables else draftWearables - key,
        )
    }

    fun onWearableEdited(
        slot: WearableType,
        nextWearable: LLWearable?,
        nextParams: ByteArray,
        itemId: UUID? = null,
    ): BodyShapeEditorState {
        val key = slot to itemId
        return copy(
            params = nextParams,
            dirty = true,
            dirtySlots = dirtySlots + key,
            draftWearables = if (nextWearable != null) draftWearables + (key to nextWearable) else draftWearables,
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
        val remainingDirty = dirtySlots - oldKey - targetKey
        val currentBaseline = padVisualParams(baselineParams ?: VisualParams.defaultParams())
        val baseWithSaved = savedWearable?.applyToVisualParams(currentBaseline) ?: currentBaseline
        val nextBaseline = copySlotParamBytes(from = params, into = baseWithSaved, slot = slot)
        val nextLoadStates = if (savedWearable != null) {
            (if (oldKey != targetKey) wearableLoadStates - oldKey else wearableLoadStates) +
                (targetKey to WearableLoadState.Loaded(savedWearable))
        } else {
            wearableLoadStates
        }
        val nextSaved = if (savedWearable != null) {
            (if (oldKey != targetKey) savedWearables - oldKey else savedWearables) + (targetKey to savedWearable)
        } else {
            savedWearables
        }
        val nextDrafts = if (savedWearable != null) {
            (if (oldKey != targetKey) draftWearables - oldKey else draftWearables) + (targetKey to savedWearable)
        } else {
            draftWearables
        }
        return copy(
            baselineParams = nextBaseline,
            dirty = remainingDirty.isNotEmpty(),
            dirtySlots = remainingDirty,
            syncPending = if (slot == WearableType.SHAPE) false else syncPending,
            wearableLoadStates = nextLoadStates,
            savedWearables = nextSaved,
            draftWearables = nextDrafts,
        )
    }

    fun onWearableDiscarded(slot: WearableType, itemId: UUID? = null): BodyShapeEditorState {
        val key = slot to itemId
        val saved = savedWearables[key]
        val baseParams = padVisualParams(baselineParams ?: VisualParams.defaultParams())
        val restoredSlotParams = copySlotParamBytes(from = baseParams, into = padVisualParams(params), slot = slot)
        val restoredParams = saved?.applyToVisualParams(restoredSlotParams) ?: restoredSlotParams
        val remainingDirty = dirtySlots - key
        return copy(
            params = restoredParams,
            dirty = remainingDirty.isNotEmpty(),
            dirtySlots = remainingDirty,
            draftWearables = if (saved != null) draftWearables + (key to saved) else draftWearables - key,
        )
    }

    fun restoreSlotSnapshot(
        slot: WearableType,
        previousWearable: LLWearable?,
        previousParams: ByteArray,
        wasSlotDirty: Boolean,
        itemId: UUID? = null,
    ): BodyShapeEditorState {
        val key = slot to itemId
        val nextDirtySlots = if (wasSlotDirty) dirtySlots + key else dirtySlots - key
        return copy(
            params = previousParams.copyOf(),
            dirty = nextDirtySlots.isNotEmpty(),
            dirtySlots = nextDirtySlots,
            draftWearables = if (previousWearable != null) {
                draftWearables + (key to previousWearable)
            } else {
                draftWearables - key
            },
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
            syncPending == other.syncPending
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
        return result
    }

    companion object {
        fun initial(appearance: AvatarAppearanceState?): BodyShapeEditorState = BodyShapeEditorState().onAppearanceUpdate(appearance)

        internal fun paramIndicesFor(slot: WearableType): Set<Int> = VisualParams.slidersFor(slot)
            .mapNotNull { spec -> spec.paramIndex.takeIf { it >= 0 } }
            .toSet()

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
 * Push live shape slider preview params (and Hover `id=11001` preview `hoverHeight`) to [SceneStore]
 * so all three shape editors update the live 3D avatar consistently while preserving any active
 * non-zero Grid Hover Offset (`AgentPreferences`) during Discard, Reset Neutral, and Undo.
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
        appearanceVersion = prev?.appearanceVersion ?: 1,
        cofVersion = prev?.cofVersion ?: 1,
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
