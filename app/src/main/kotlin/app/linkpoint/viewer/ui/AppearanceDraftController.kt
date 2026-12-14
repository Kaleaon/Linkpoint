package app.linkpoint.viewer.ui

import app.linkpoint.core.model.AppearanceSyncState
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.scene.AvatarAppearanceState
import app.linkpoint.core.scene.LLWearable
import app.linkpoint.core.scene.ShapeSliderSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/**
 * Shared appearance draft controller owned by [app.linkpoint.viewer.ViewerHost] and keyed by
 * `selfId`.
 *
 * Preserves unsaved edits and pre-edit baselines across navigation between `AppearanceEditorTab`,
 * `OutfitsAndWornTab`, and Live 3D Preview (`BodyShapeStudioSheet`), and synchronizes
 * [app.linkpoint.core.ViewerSession.setAppearanceEditingDirty] exclusively whenever
 * [BodyShapeEditorState.hasAnyDirty] transitions between `true` and `false`.
 */
internal class AppearanceDraftController(
    private val setSessionEditingDirty: (Boolean) -> Unit,
    private val avatarAppearanceProvider: (UUID?) -> AvatarAppearanceState? = { null },
) {
    private val lock = Any()
    private var activeSelfId: UUID? = null
    private var lastReportedDirty: Boolean = false

    private val _state = MutableStateFlow(BodyShapeEditorState())
    val state: StateFlow<BodyShapeEditorState> = _state.asStateFlow()

    /**
     * Bind the controller to [selfId]. If [selfId] differs from the previously active avatar ID,
     * resets the draft state, re-hydrates from [appearance], and clears the session dirty flag
     * if it was previously active.
     */
    fun bindSelfId(
        selfId: UUID?,
        appearance: AvatarAppearanceState? = avatarAppearanceProvider(selfId),
    ) {
        synchronized(lock) {
            if (selfId != activeSelfId) {
                activeSelfId = selfId
                val _ = commitLocked(BodyShapeEditorState.initial(appearance))
                return
            }
            val current = _state.value
            if (!current.hydrated && appearance != null) {
                val _ = commitLocked(current.onAppearanceUpdate(appearance))
            }
        }
    }

    /**
     * Reset all draft edits and cached wearable load states (on disconnect, new session, outfit
     * switch, or equipping a wearable), optionally re-hydrating from [appearance].
     */
    fun reset(
        selfId: UUID? = activeSelfId,
        appearance: AvatarAppearanceState? = avatarAppearanceProvider(selfId),
    ) {
        synchronized(lock) {
            activeSelfId = selfId
            val _ = commitLocked(BodyShapeEditorState.initial(appearance))
        }
    }

    fun onAppearanceUpdate(
        selfId: UUID?,
        appearance: AvatarAppearanceState?,
    ) {
        synchronized(lock) {
            if (selfId != activeSelfId) {
                activeSelfId = selfId
                val _ = commitLocked(BodyShapeEditorState.initial(appearance))
                return
            }
            val _ = commitLocked(_state.value.onAppearanceUpdate(appearance))
        }
    }

    fun onSliderChanged(spec: ShapeSliderSpec, normalized: Float): BodyShapeEditorState = updateAndReturnLocked { it.onSliderChanged(spec, normalized) }

    fun onRevert(): BodyShapeEditorState = updateAndReturnLocked { it.onRevert() }

    fun onDiscardAll(): BodyShapeEditorState = updateAndReturnLocked { it.onDiscardAll() }

    fun onResetNeutral(): BodyShapeEditorState = updateAndReturnLocked { it.onResetNeutral() }

    fun onSyncStarted() {
        updateLocked { it.onSyncStarted() }
    }

    fun onSyncFinishedWithError() {
        updateLocked { it.copy(syncPending = false) }
    }

    fun onSyncStateChanged(syncState: AppearanceSyncState) {
        updateLocked { it.onSyncStateChanged(syncState) }
    }

    fun onWearableLoading(slot: WearableType, itemId: UUID? = null) {
        updateLocked { it.onWearableLoading(slot, itemId) }
    }

    fun onWearableLoaded(slot: WearableType, wearable: LLWearable, itemId: UUID? = null) {
        updateLocked { it.onWearableLoaded(slot, wearable, itemId) }
    }

    fun onWearableLoadFailed(slot: WearableType, reason: String? = null, itemId: UUID? = null) {
        updateLocked { it.onWearableLoadFailed(slot, reason, itemId) }
    }

    fun onWearableEdited(
        slot: WearableType,
        nextWearable: LLWearable?,
        nextParams: ByteArray,
        itemId: UUID? = null,
    ) {
        updateLocked { it.onWearableEdited(slot, nextWearable, nextParams, itemId) }
    }

    fun onWearableSaved(
        slot: WearableType,
        savedWearable: LLWearable?,
        itemId: UUID? = null,
        newItemId: UUID? = itemId,
    ) {
        updateLocked { it.onWearableSaved(slot, savedWearable, itemId, newItemId) }
    }

    fun onWearableDiscarded(slot: WearableType, itemId: UUID? = null): BodyShapeEditorState = updateAndReturnLocked { it.onWearableDiscarded(slot, itemId) }

    fun restoreSlotSnapshot(
        slot: WearableType,
        previousWearable: LLWearable?,
        previousParams: ByteArray,
        wasSlotDirty: Boolean,
        itemId: UUID? = null,
    ): BodyShapeEditorState = updateAndReturnLocked {
        it.restoreSlotSnapshot(slot, previousWearable, previousParams, wasSlotDirty, itemId)
    }

    fun restoreStateSnapshot(snapshot: BodyShapeEditorState) {
        updateLocked {
            snapshot.copy(
                baselineParams = snapshot.baselineParams?.copyOf(),
                params = snapshot.params.copyOf(),
            )
        }
    }

    private inline fun updateLocked(transform: (BodyShapeEditorState) -> BodyShapeEditorState) {
        synchronized(lock) {
            val _ = commitLocked(transform(_state.value))
        }
    }

    private inline fun updateAndReturnLocked(
        transform: (BodyShapeEditorState) -> BodyShapeEditorState,
    ): BodyShapeEditorState = synchronized(lock) {
        commitLocked(transform(_state.value))
    }

    private fun commitLocked(next: BodyShapeEditorState): BodyShapeEditorState {
        _state.value = next
        val nextDirty = next.hasAnyDirty
        if (nextDirty != lastReportedDirty) {
            lastReportedDirty = nextDirty
            setSessionEditingDirty(nextDirty)
        }
        return next
    }
}
