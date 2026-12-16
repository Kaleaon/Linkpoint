package app.linkpoint.viewer

import app.linkpoint.core.scene.AvatarPoseState
import app.linkpoint.core.scene.AvatarPoser
import app.linkpoint.core.scene.BoneRotationDeg
import app.linkpoint.core.scene.PosePreset
import app.linkpoint.viewer.ui.components.EditHistoryStack
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

/**
 * Cohesive feature controller for the Black Dragon–inspired Avatar Poser Studio,
 * delegated from [ViewerHost].
 */
internal class ViewerHostAvatarPoserController(
    private val poseState: MutableStateFlow<AvatarPoseState>,
    private val customPosePresets: MutableStateFlow<List<PosePreset>>,
    private val saveCustomPresetsJson: (String) -> Unit,
) {
    constructor(host: ViewerHost) : this(
        poseState = host.avatarPoseState,
        customPosePresets = host.customPosePresets,
        saveCustomPresetsJson = { host.prefs.savedPosePresetsJson = it },
    )

    private val history = EditHistoryStack<AvatarPoseState>()
    private var pendingDragBaseline: AvatarPoseState? = null

    private val _canUndo = MutableStateFlow(false)
    val canUndo: StateFlow<Boolean> = _canUndo.asStateFlow()

    private val _canRedo = MutableStateFlow(false)
    val canRedo: StateFlow<Boolean> = _canRedo.asStateFlow()

    private fun syncHistoryFlags() {
        _canUndo.value = history.canUndo
        _canRedo.value = history.canRedo
    }

    fun setAvatarPoserEnabled(enabled: Boolean) {
        poseState.update { it.copy(enabled = enabled) }
    }

    fun setAvatarPoserMirror(mirror: Boolean) {
        poseState.update { it.copy(mirrorSymmetry = mirror) }
    }

    fun setAvatarPoseBone(boneName: String, rotation: BoneRotationDeg) {
        if (pendingDragBaseline == null) {
            pendingDragBaseline = poseState.value
        }
        poseState.update { AvatarPoser.withBoneRotation(it, boneName, rotation) }
    }

    /**
     * Records a single history entry for the completed bone slider gesture or stepper tap.
     * Intermediate drag frames from [setAvatarPoseBone] are coalesced into one undo step.
     */
    fun commitAvatarPoseEdit() {
        val baseline = pendingDragBaseline ?: return
        pendingDragBaseline = null
        val current = poseState.value
        if (current != baseline) {
            history.recordTransition(baseline, current)
            syncHistoryFlags()
        }
    }

    fun resetAvatarPoseBone(boneName: String) {
        val before = pendingDragBaseline ?: poseState.value
        pendingDragBaseline = null
        poseState.update { AvatarPoser.resetBone(it, boneName) }
        val after = poseState.value
        if (after != before) {
            history.recordTransition(before, after)
            syncHistoryFlags()
        }
    }

    fun applyPosePreset(preset: PosePreset) {
        val before = pendingDragBaseline ?: poseState.value
        pendingDragBaseline = null
        val after = AvatarPoser.applyPreset(
            preset,
            mirrorSymmetry = poseState.value.mirrorSymmetry,
        )
        poseState.value = after
        if (after != before) {
            history.recordTransition(before, after)
            syncHistoryFlags()
        }
    }

    fun resetAvatarPose() {
        val before = pendingDragBaseline ?: poseState.value
        pendingDragBaseline = null
        val after = AvatarPoseState.INACTIVE
        poseState.value = after
        if (after != before) {
            history.recordTransition(before, after)
            syncHistoryFlags()
        }
    }

    fun restoreAvatarPose(state: AvatarPoseState) {
        val before = pendingDragBaseline ?: poseState.value
        pendingDragBaseline = null
        poseState.value = state
        if (state != before) {
            history.recordTransition(before, state)
            syncHistoryFlags()
        }
    }

    fun undoAvatarPose(): Boolean {
        pendingDragBaseline = null
        val restored = history.undo() ?: return false
        poseState.value = restored
        syncHistoryFlags()
        return true
    }

    fun redoAvatarPose(): Boolean {
        pendingDragBaseline = null
        val restored = history.redo() ?: return false
        poseState.value = restored
        syncHistoryFlags()
        return true
    }

    fun clearAvatarPoseHistory() {
        pendingDragBaseline = null
        history.clear()
        syncHistoryFlags()
    }

    fun saveCurrentPosePreset(name: String) {
        val clean = name.trim().take(32)
        val current = poseState.value
        if (clean.isEmpty() || current.rotations.isEmpty()) return
        val newPreset = PosePreset(
            id = UUID.randomUUID().toString().take(8),
            name = clean,
            rotations = current.rotations,
            builtIn = false,
        )
        val updated = (
            customPosePresets.value.filterNot { it.name.equals(clean, ignoreCase = true) } + newPreset
            ).takeLast(16)
        customPosePresets.value = updated
        saveCustomPresetsJson(AvatarPoser.serializePresets(updated))
    }

    fun deleteCustomPosePreset(id: String) {
        val updated = customPosePresets.value.filterNot { it.id == id }
        customPosePresets.value = updated
        saveCustomPresetsJson(AvatarPoser.serializePresets(updated))
    }
}
