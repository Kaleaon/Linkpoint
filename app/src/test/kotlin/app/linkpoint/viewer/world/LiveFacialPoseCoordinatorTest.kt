package app.linkpoint.viewer.world

import app.linkpoint.core.scene.AvatarPoseState
import app.linkpoint.core.scene.AvatarPoser
import app.linkpoint.core.scene.AvatarRig
import app.linkpoint.core.scene.BoneRotationDeg
import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.FaceBlendshapeRetargeter
import app.linkpoint.core.scene.FaceCaptureFrame
import app.linkpoint.core.scene.FaceRetargetOptions
import app.linkpoint.core.scene.FrustumCuller
import app.linkpoint.core.scene.LiveFacialOverride
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.VoiceLipSyncMapper
import app.linkpoint.core.voice.VoiceParticipant
import app.linkpoint.viewer.ViewerHostAvatarPoserController
import app.linkpoint.viewer.world.shared.SharedAvatarPoseCoordinator
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class LiveFacialPoseCoordinatorTest {

    private fun lookingNorthCuller(eye: Vec3 = Vec3(128f, 128f, 25f)): FrustumCuller = FrustumCuller.fromCamera(
        pose = CameraPose(
            eye = eye,
            center = Vec3(eye.x, eye.y + 10f, eye.z),
            up = Vec3(0f, 0f, 1f),
            fovYDegrees = 60f,
        ),
        aspect = 16f / 9f,
        near = 0.25f,
        far = 128f,
    )

    private fun jawMatrixDiffers(a: FloatArray, b: FloatArray): Boolean {
        for (i in 0 until 16) {
            if (kotlin.math.abs(a[i] - b[i]) > 1e-4f) return true
        }
        return false
    }

    @Test
    fun multipleSpeakingParticipantsUpdateVisibleInRangeAvatarsWithoutMutatingPoserStateOrHistory() {
        val scene = SceneStore()
        val selfId = UUID.randomUUID()
        val speakerA = UUID.randomUUID()
        val speakerB = UUID.randomUUID()
        val silentId = UUID.randomUUID()

        scene.putForTest(SimObject(localId = 10L, fullId = selfId, pcode = PCode.AVATAR, position = Vec3(128f, 132f, 25f)))
        scene.putForTest(SimObject(localId = 20L, fullId = speakerA, pcode = PCode.AVATAR, position = Vec3(128f, 136f, 25f)))
        scene.putForTest(SimObject(localId = 30L, fullId = speakerB, pcode = PCode.AVATAR, position = Vec3(129f, 138f, 25f)))
        scene.putForTest(SimObject(localId = 40L, fullId = silentId, pcode = PCode.AVATAR, position = Vec3(127f, 136f, 25f)))

        val poseStateFlow = MutableStateFlow(AvatarPoseState.INACTIVE)
        val poserController = ViewerHostAvatarPoserController(
            poseState = poseStateFlow,
            customPosePresets = MutableStateFlow(emptyList()),
            saveCustomPresetsJson = {},
        )

        val coordinator = SharedAvatarPoseCoordinator()
        val culler = lookingNorthCuller()
        val eye = Vec3(128f, 128f, 25f)

        // Baseline neutral frame
        coordinator.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_000_000_000L,
            ownAvatarId = selfId,
            cameraPos = eye,
            frustumCuller = culler,
        )
        val baselineSelfMat = coordinator.poseFor(10L)!!.jointMatrix("mFaceJaw")!!
        val baselineSpeakerAMat = coordinator.poseFor(20L)!!.jointMatrix("mFaceJaw")!!
        val baselineSpeakerBMat = coordinator.poseFor(30L)!!.jointMatrix("mFaceJaw")!!
        val baselineSilentRev = coordinator.stateFor(40L)!!.poseRevision

        // Two nearby speakers + self start speaking
        val voiceOverrides = VoiceLipSyncMapper.mapParticipants(
            mapOf(
                selfId to VoiceParticipant(agentId = selfId, level = 0.7f, speaking = true, muted = false),
                speakerA to VoiceParticipant(agentId = speakerA, level = 0.8f, speaking = true, muted = false),
                speakerB to VoiceParticipant(agentId = speakerB, level = 0.5f, speaking = true, muted = false),
                silentId to VoiceParticipant(agentId = silentId, level = 0f, speaking = false, muted = false),
            ),
        )
        coordinator.voiceLipSyncOverrides = voiceOverrides

        // Step only 8ms later (well below idle cadence) so recompute must come from voiceLipSyncDirty
        coordinator.updatePoses(
            scene = scene,
            dt = 0.008f,
            nowNanos = 1_008_000_000L,
            ownAvatarId = selfId,
            cameraPos = eye,
            frustumCuller = culler,
        )

        assertTrue("Self jaw should animate from voice lip-sync", jawMatrixDiffers(baselineSelfMat, coordinator.poseFor(10L)!!.jointMatrix("mFaceJaw")!!))
        assertTrue("Speaker A jaw should animate from voice lip-sync", jawMatrixDiffers(baselineSpeakerAMat, coordinator.poseFor(20L)!!.jointMatrix("mFaceJaw")!!))
        assertTrue("Speaker B jaw should animate from voice lip-sync", jawMatrixDiffers(baselineSpeakerBMat, coordinator.poseFor(30L)!!.jointMatrix("mFaceJaw")!!))
        assertEquals("Silent nearby avatar must not force extra skinning", baselineSilentRev, coordinator.stateFor(40L)!!.poseRevision)

        // Poser Studio state and undo history remain completely untouched
        assertEquals(AvatarPoseState.INACTIVE, poseStateFlow.value)
        assertFalse(poserController.canUndo.value)
        assertFalse(poserController.canRedo.value)
    }

    @Test
    fun precedenceEnforcesPoserOverLiveCameraOverVoiceAndResumesVoiceWhenCameraStops() {
        val scene = SceneStore()
        val selfId = UUID.randomUUID()
        scene.putForTest(SimObject(localId = 10L, fullId = selfId, pcode = PCode.AVATAR, position = Vec3(128f, 132f, 25f)))

        val coordinator = SharedAvatarPoseCoordinator()

        // 1. Voice lip-sync alone on self
        val voiceMap = VoiceLipSyncMapper.mapParticipants(
            mapOf(selfId to VoiceParticipant(agentId = selfId, level = 0.5f, speaking = true, muted = false)),
        )
        coordinator.voiceLipSyncOverrides = voiceMap
        coordinator.updatePoses(scene = scene, dt = 0f, nowNanos = 1_000_000_000L, ownAvatarId = selfId)
        val voiceOnlyMat = coordinator.poseFor(10L)!!.jointMatrix("mFaceJaw")!!

        // 2. Live camera mouth tracking overrides voice lip-sync on self
        val cameraRetarget = FaceBlendshapeRetargeter.retarget(
            frame = FaceCaptureFrame(blendshapes = mapOf("jawOpen" to 1.0f)),
            options = FaceRetargetOptions(mirrorCamera = false, smoothingAlpha = 1f),
        )
        coordinator.selfLiveFaceOverrides = LiveFacialOverride.fromEulerAndOffsets(
            rotations = cameraRetarget.rotations,
            positions = cameraRetarget.positions,
        )
        coordinator.updatePoses(scene = scene, dt = 0f, nowNanos = 1_008_000_000L, ownAvatarId = selfId)
        val cameraMat = coordinator.poseFor(10L)!!.jointMatrix("mFaceJaw")!!
        assertTrue("Live camera must take priority over voice lip-sync", jawMatrixDiffers(voiceOnlyMat, cameraMat))

        // 3. Active Poser Studio facial edit overrides live camera on mFaceJaw
        val poserState = AvatarPoseState(
            enabled = true,
            rotations = mapOf("mFaceJaw" to BoneRotationDeg(pitchDeg = -5f)),
        )
        coordinator.selfPoserOverrides = AvatarPoser.toQuaternionMap(poserState)
        coordinator.selfPoserPositionOverrides = AvatarPoser.toPositionOffsetMap(poserState)
        coordinator.updatePoses(scene = scene, dt = 0f, nowNanos = 1_016_000_000L, ownAvatarId = selfId)
        val poserMat = coordinator.poseFor(10L)!!.jointMatrix("mFaceJaw")!!
        assertTrue("Poser Studio facial edit must override live camera", jawMatrixDiffers(cameraMat, poserMat))

        // 4. Clear Poser Studio & pause live camera -> voice lip-sync resumes automatically
        coordinator.selfPoserOverrides = emptyMap()
        coordinator.selfPoserPositionOverrides = emptyMap()
        coordinator.selfLiveFaceOverrides = LiveFacialOverride.EMPTY
        coordinator.updatePoses(scene = scene, dt = 0f, nowNanos = 1_024_000_000L, ownAvatarId = selfId)
        val resumedVoiceMat = coordinator.poseFor(10L)!!.jointMatrix("mFaceJaw")!!
        assertFalse("Voice lip-sync must resume cleanly once camera pauses", jawMatrixDiffers(voiceOnlyMat, resumedVoiceMat))
    }

    @Test
    fun offscreenAndOutOfRangeSpeakersDoNotForceExtraSkeletonSkinning() {
        val scene = SceneStore()
        val selfId = UUID.randomUUID()
        val offscreenSpeaker = UUID.randomUUID()
        val distantSpeaker = UUID.randomUUID()

        scene.putForTest(SimObject(localId = 10L, fullId = selfId, pcode = PCode.AVATAR, position = Vec3(128f, 132f, 25f)))
        // Behind camera (-Y)
        scene.putForTest(SimObject(localId = 20L, fullId = offscreenSpeaker, pcode = PCode.AVATAR, position = Vec3(128f, 100f, 25f)))
        // In front of camera (+Y) but beyond maxSkinDistanceMeters (40m)
        scene.putForTest(SimObject(localId = 30L, fullId = distantSpeaker, pcode = PCode.AVATAR, position = Vec3(128f, 190f, 25f)))

        val coordinator = SharedAvatarPoseCoordinator()
        val eye = Vec3(128f, 128f, 25f)
        val culler = lookingNorthCuller(eye)

        coordinator.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_000_000_000L,
            ownAvatarId = selfId,
            cameraPos = eye,
            frustumCuller = culler,
            maxSkinDistanceMeters = 40f,
        )
        val offscreenRevBefore = coordinator.stateFor(20L)!!.poseRevision
        val distantRevBefore = coordinator.stateFor(30L)!!.poseRevision

        coordinator.voiceLipSyncOverrides = VoiceLipSyncMapper.mapParticipants(
            mapOf(
                offscreenSpeaker to VoiceParticipant(agentId = offscreenSpeaker, level = 0.9f, speaking = true),
                distantSpeaker to VoiceParticipant(agentId = distantSpeaker, level = 0.9f, speaking = true),
            ),
        )
        coordinator.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_016_000_000L,
            ownAvatarId = selfId,
            cameraPos = eye,
            frustumCuller = culler,
            maxSkinDistanceMeters = 40f,
        )

        assertEquals("Offscreen speaker must stay culled", offscreenRevBefore, coordinator.stateFor(20L)!!.poseRevision)
        assertEquals("Distant speaker beyond maxSkinDistanceMeters must not re-skin", distantRevBefore, coordinator.stateFor(30L)!!.poseRevision)

        // Move distant speaker into range: pose immediately updates with lip-sync
        scene.putForTest(SimObject(localId = 30L, fullId = distantSpeaker, pcode = PCode.AVATAR, position = Vec3(128f, 138f, 25f)))
        coordinator.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_032_000_000L,
            ownAvatarId = selfId,
            cameraPos = eye,
            frustumCuller = culler,
            maxSkinDistanceMeters = 40f,
        )
        assertNotEquals("Speaker re-entering range must update pose", distantRevBefore, coordinator.stateFor(30L)!!.poseRevision)
    }
}
