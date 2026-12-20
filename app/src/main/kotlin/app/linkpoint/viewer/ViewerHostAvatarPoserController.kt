package app.linkpoint.viewer

import app.linkpoint.core.scene.AvatarPoseAnimCompiler
import app.linkpoint.core.scene.AvatarPoseState
import app.linkpoint.core.scene.AvatarPoser
import app.linkpoint.core.scene.BodyLandmark3D
import app.linkpoint.core.scene.BodyLandmarkType
import app.linkpoint.core.scene.BonePositionOffset
import app.linkpoint.core.scene.BoneRotationDeg
import app.linkpoint.core.scene.CompiledPoseAnim
import app.linkpoint.core.scene.FaceBlendshapeRetargeter
import app.linkpoint.core.scene.FaceCaptureFrame
import app.linkpoint.core.scene.FaceRetargetOptions
import app.linkpoint.core.scene.FaceRetargetResult
import app.linkpoint.core.scene.PoseAnimExportOptions
import app.linkpoint.core.scene.PoseLandmarkRetargeter
import app.linkpoint.core.scene.PosePreset
import app.linkpoint.core.scene.PoseRetargetOptions
import app.linkpoint.core.scene.PoseRetargetResult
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

    fun setAvatarPoseBonePosition(boneName: String, offset: BonePositionOffset) {
        if (pendingDragBaseline == null) {
            pendingDragBaseline = poseState.value
        }
        poseState.update { AvatarPoser.withBonePosition(it, boneName, offset) }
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
        if (clean.isEmpty() || current.activeBoneCount == 0) return
        val newPreset = PosePreset(
            id = UUID.randomUUID().toString().take(8),
            name = clean,
            rotations = current.rotations,
            positions = current.positions,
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

    /**
     * Compile the current [AvatarPoseState] into a validated Second Life binary `.anim` v1.0
     * payload ready for grid upload or local SAF export.
     */
    fun compileCurrentPoseAnim(
        options: PoseAnimExportOptions = PoseAnimExportOptions(),
    ): CompiledPoseAnim = AvatarPoseAnimCompiler.compile(poseState.value, options)

    /**
     * Retarget on-device 3D body landmarks onto [AvatarPoseState] while keeping existing rotations
     * for low-confidence/occluded joints, recording the entire capture as a single undoable step.
     */
    fun applyCapturedPoseLandmarks(
        landmarks: Map<BodyLandmarkType, BodyLandmark3D>,
        options: PoseRetargetOptions = PoseRetargetOptions(),
    ): PoseRetargetResult {
        val before = pendingDragBaseline ?: poseState.value
        pendingDragBaseline = null
        val result = PoseLandmarkRetargeter.retarget(
            landmarks = landmarks,
            currentRotations = before.rotations,
            options = options,
        )
        if (result.updatedBones.isNotEmpty()) {
            val after = before.copy(
                enabled = true,
                rotations = result.rotations,
                activePresetName = null,
            )
            poseState.value = after
            if (after != before) {
                history.recordTransition(before, after)
                syncHistoryFlags()
            }
        }
        return result
    }

    /**
     * Retarget on-device MediaPipe 52-blendshape facial capture onto `mHead` and Bento `mFace*`
     * joints while preserving existing non-facial body joints, recording the capture as a single
     * undoable/redoable history entry.
     */
    fun applyCapturedFaceFrame(
        frame: FaceCaptureFrame,
        options: FaceRetargetOptions = FaceRetargetOptions(),
    ): FaceRetargetResult {
        val before = pendingDragBaseline ?: poseState.value
        pendingDragBaseline = null
        val result = FaceBlendshapeRetargeter.retarget(
            frame = frame,
            currentRotations = before.rotations,
            currentPositions = before.positions,
            options = options,
        )
        if (result.updatedBones.isNotEmpty()) {
            val after = before.copy(
                enabled = true,
                rotations = result.rotations,
                positions = result.positions,
                activePresetName = null,
            )
            poseState.value = after
            if (after != before) {
                history.recordTransition(before, after)
                syncHistoryFlags()
            }
        }
        return result
    }

    /**
     * Complete post-upload playback of a published pose animation. When [playInWorld] is true,
     * disables local `selfPoserOverrides` first to prevent double-applied joint rotations, then
     * invokes [onPlayAnimation] with the uploaded [assetId].
     */
    fun completePublishedPoseUpload(
        assetId: UUID,
        playInWorld: Boolean,
        onPlayAnimation: (UUID) -> Unit,
    ) {
        if (!playInWorld) return
        setAvatarPoserEnabled(false)
        onPlayAnimation(assetId)
    }
}
