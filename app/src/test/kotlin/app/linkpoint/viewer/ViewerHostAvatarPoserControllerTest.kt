package app.linkpoint.viewer

import app.linkpoint.core.scene.AnimDecoder
import app.linkpoint.core.scene.AvatarPoseState
import app.linkpoint.core.scene.AvatarPoser
import app.linkpoint.core.scene.BodyLandmark3D
import app.linkpoint.core.scene.BodyLandmarkType
import app.linkpoint.core.scene.BoneRotationDeg
import app.linkpoint.core.scene.FaceCaptureFrame
import app.linkpoint.core.scene.FaceHeadEulerDeg
import app.linkpoint.core.scene.FaceRetargetOptions
import app.linkpoint.core.scene.PoseAnimExportOptions
import app.linkpoint.core.scene.PosePreset
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class ViewerHostAvatarPoserControllerTest {

    private fun newController(): Pair<ViewerHostAvatarPoserController, MutableStateFlow<AvatarPoseState>> {
        val state = MutableStateFlow(AvatarPoseState.INACTIVE)
        val presets = MutableStateFlow<List<PosePreset>>(emptyList())
        val controller = ViewerHostAvatarPoserController(
            poseState = state,
            customPosePresets = presets,
            saveCustomPresetsJson = {},
        )
        return controller to state
    }

    @Test
    fun capturedPoseLandmarksRecordSingleUndoableTransition() {
        val (controller, state) = newController()
        controller.setAvatarPoseBone("mHead", BoneRotationDeg(pitchDeg = -10f, yawDeg = 12f, rollDeg = 0f))
        controller.commitAvatarPoseEdit()
        val beforeCapture = state.value

        val raisedArmLandmarks = mapOf(
            BodyLandmarkType.LEFT_HIP to BodyLandmark3D(0.12f, 0.0f, 0.0f, 0.95f),
            BodyLandmarkType.RIGHT_HIP to BodyLandmark3D(-0.12f, 0.0f, 0.0f, 0.95f),
            BodyLandmarkType.LEFT_SHOULDER to BodyLandmark3D(0.18f, -0.50f, 0.0f, 0.95f),
            BodyLandmarkType.RIGHT_SHOULDER to BodyLandmark3D(-0.18f, -0.50f, 0.0f, 0.95f),
            BodyLandmarkType.LEFT_ELBOW to BodyLandmark3D(0.18f, -0.78f, 0.0f, 0.95f),
            BodyLandmarkType.LEFT_WRIST to BodyLandmark3D(0.18f, -1.03f, 0.0f, 0.95f),
        )

        val result = controller.applyCapturedPoseLandmarks(raisedArmLandmarks)
        assertTrue(result.updatedBones.isNotEmpty())
        assertTrue(state.value.enabled)
        assertTrue(controller.canUndo.value)
        assertTrue(
            "Expected mShoulderLeft roll to reflect raised arm",
            (state.value.rotations["mShoulderLeft"]?.rollDeg ?: 0f) > 60f,
        )

        // Single undo reverts the entire multi-joint capture in one tap
        assertTrue(controller.undoAvatarPose())
        assertEquals(beforeCapture, state.value)
        assertTrue(controller.canRedo.value)

        // Redo restores the captured pose
        assertTrue(controller.redoAvatarPose())
        assertTrue((state.value.rotations["mShoulderLeft"]?.rollDeg ?: 0f) > 60f)
    }

    @Test
    fun compileCurrentPoseAnimProducesValidDecodableAnimV1() {
        val (controller, _) = newController()
        controller.applyPosePreset(AvatarPoser.BUILT_IN_PRESETS.first())

        val compiled = controller.compileCurrentPoseAnim(
            PoseAnimExportOptions(priority = 5, loop = true, easeInSec = 0.25f, easeOutSec = 0.25f),
        )
        assertTrue(compiled.animBytes.isNotEmpty())
        val decoded = AnimDecoder.decode(compiled.animBytes)
        assertEquals(5, decoded.basePriority)
        assertTrue(decoded.loop)
        assertEquals(compiled.jointCount, decoded.joints.size)
    }

    @Test
    fun completePublishedPoseUploadDisablesLocalPreviewAndPlaysInWorld() {
        val (controller, state) = newController()
        controller.applyPosePreset(AvatarPoser.BUILT_IN_PRESETS.first())
        assertTrue(state.value.enabled)

        val uploadedId = UUID.randomUUID()
        val playedIds = ArrayList<UUID>()

        controller.completePublishedPoseUpload(
            assetId = uploadedId,
            playInWorld = true,
            onPlayAnimation = { playedIds += it },
        )

        assertFalse("Local selfPoserOverrides must be disabled when playing uploaded animation", state.value.enabled)
        assertEquals(listOf(uploadedId), playedIds)
    }

    @Test
    fun localJsonPresetsRemainBackwardCompatible() {
        val state = MutableStateFlow(AvatarPoseState.INACTIVE)
        val presets = MutableStateFlow<List<PosePreset>>(emptyList())
        var savedJson = ""
        val controller = ViewerHostAvatarPoserController(
            poseState = state,
            customPosePresets = presets,
            saveCustomPresetsJson = { savedJson = it },
        )

        controller.applyPosePreset(AvatarPoser.BUILT_IN_PRESETS.first())
        controller.saveCurrentPosePreset("Studio Portrait")
        assertEquals(1, presets.value.size)
        val parsed = AvatarPoser.parsePresets(savedJson)
        assertEquals(1, parsed.size)
        assertEquals("Studio Portrait", parsed.first().name)
    }

    @Test
    fun capturedFaceFrameMergesOntoBodyPoseAndSupportsUndoRedo() {
        val (controller, state) = newController()
        controller.applyPosePreset(AvatarPoser.BUILT_IN_PRESETS.first())
        val beforeFace = state.value
        val existingShoulder = beforeFace.rotations["mShoulderRight"]

        val faceFrame = FaceCaptureFrame(
            blendshapes = mapOf(
                "mouthSmileLeft" to 0.9f,
                "mouthSmileRight" to 0.9f,
                "jawOpen" to 0.5f,
                "eyeBlinkLeft" to 0.95f,
            ),
            headEulerDeg = FaceHeadEulerDeg(pitchDeg = -6f, yawDeg = 10f, rollDeg = 4f),
        )
        val result = controller.applyCapturedFaceFrame(
            frame = faceFrame,
            options = FaceRetargetOptions(mirrorCamera = true),
        )

        assertTrue(result.updatedBones.isNotEmpty())
        assertTrue(state.value.enabled)
        assertEquals("Body limb rotation must be preserved", existingShoulder, state.value.rotations["mShoulderRight"])
        assertTrue("Mirrored left blink should close right eyelid", (state.value.rotations["mFaceEyeLidUpperRight"]?.pitchDeg ?: 0f) > 15f)
        assertTrue("Smile should populate Bento lip corner position offset", (state.value.positions["mFaceLipCornerLeft"]?.z ?: 0f) > 0.004f)
        assertTrue(controller.canUndo.value)

        // Single undo reverts face capture back to body preset
        assertTrue(controller.undoAvatarPose())
        assertEquals(beforeFace, state.value)
        assertTrue(state.value.positions.isEmpty())
        assertTrue(controller.canRedo.value)

        // Redo restores both facial rotations and position offsets
        assertTrue(controller.redoAvatarPose())
        assertTrue((state.value.positions["mFaceLipCornerLeft"]?.z ?: 0f) > 0.004f)
        assertEquals(existingShoulder, state.value.rotations["mShoulderRight"])
    }

    @Test
    fun undoBoneEditPreservesMirrorSymmetryToggledBetweenEdits() {
        val (controller, state) = newController()
        val firstRot = BoneRotationDeg(pitchDeg = 10f, yawDeg = 0f, rollDeg = 0f)
        val secondRot = BoneRotationDeg(pitchDeg = 5f, yawDeg = 15f, rollDeg = 25f)

        controller.setAvatarPoseBone("mHead", firstRot)
        controller.commitAvatarPoseEdit()
        assertFalse(state.value.mirrorSymmetry)
        assertEquals(firstRot, state.value.rotations["mHead"])

        // Toggle mirror symmetry outside history, then edit a mirrored bone.
        controller.setAvatarPoserMirror(true)
        assertTrue(state.value.mirrorSymmetry)

        controller.setAvatarPoseBone("mShoulderLeft", secondRot)
        controller.commitAvatarPoseEdit()
        assertEquals(secondRot, state.value.rotations["mShoulderLeft"])
        assertEquals(
            BoneRotationDeg(pitchDeg = 5f, yawDeg = -15f, rollDeg = -25f),
            state.value.rotations["mShoulderRight"],
        )

        // Undo reverts only the second bone edit and keeps mirrorSymmetry enabled.
        assertTrue(controller.undoAvatarPose())
        assertTrue("Undo must preserve mirrorSymmetry toggled before the second edit", state.value.mirrorSymmetry)
        assertEquals(firstRot, state.value.rotations["mHead"])
        assertFalse("Second bone edit should be reverted", "mShoulderLeft" in state.value.rotations)
        assertFalse("Mirrored twin bone edit should be reverted", "mShoulderRight" in state.value.rotations)

        // Second undo restores the snapshot prior to toggling mirrorSymmetry.
        assertTrue(controller.undoAvatarPose())
        assertFalse(state.value.mirrorSymmetry)
        assertEquals(firstRot, state.value.rotations["mHead"])

        // Redo walks forward through both states.
        assertTrue(controller.redoAvatarPose())
        assertTrue(state.value.mirrorSymmetry)
        assertFalse("mShoulderLeft" in state.value.rotations)
        assertTrue(controller.redoAvatarPose())
        assertTrue(state.value.mirrorSymmetry)
        assertEquals(secondRot, state.value.rotations["mShoulderLeft"])
    }

    @Test
    fun undoBoneEditPreservesPoserEnabledToggledBetweenEdits() {
        val (controller, state) = newController()
        val firstRot = BoneRotationDeg(pitchDeg = 12f, yawDeg = 0f, rollDeg = 0f)
        val secondRot = BoneRotationDeg(pitchDeg = 0f, yawDeg = 18f, rollDeg = 0f)

        controller.setAvatarPoseBone("mHead", firstRot)
        controller.commitAvatarPoseEdit()
        assertTrue(state.value.enabled)

        // Disable poser outside history, then perform a second bone edit (which re-enables poser).
        controller.setAvatarPoserEnabled(false)
        assertFalse(state.value.enabled)

        controller.setAvatarPoseBone("mNeck", secondRot)
        controller.commitAvatarPoseEdit()
        assertTrue(state.value.enabled)
        assertEquals(secondRot, state.value.rotations["mNeck"])

        // Undo reverts only the second bone edit and restores the disabled state from before it.
        assertTrue(controller.undoAvatarPose())
        assertFalse("Undo must restore enabled=false state from before the second edit", state.value.enabled)
        assertEquals(firstRot, state.value.rotations["mHead"])
        assertFalse("Second bone edit should be reverted", "mNeck" in state.value.rotations)

        // Second undo restores the prior snapshot where enabled was true.
        assertTrue(controller.undoAvatarPose())
        assertTrue(state.value.enabled)
        assertEquals(firstRot, state.value.rotations["mHead"])
    }
}
