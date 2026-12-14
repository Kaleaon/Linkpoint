package app.linkpoint.viewer.world

import app.linkpoint.core.scene.AvatarMotionPose
import app.linkpoint.core.scene.AvatarPoseWorkspace
import app.linkpoint.core.scene.AvatarRig
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.shared.SharedAvatarPoseCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * Verifies backend-agnostic skeleton reset & undeform in [SharedAvatarPoseCoordinator]
 * shared identically by Filament (`AvatarRenderer`) and OpenGL ES (`GlesWorldRenderer`).
 */
class AvatarHealthSkeletonResetTest {

    @Test
    fun resetSkeletonAndUndeformClearsPoserJointOverridesAndAnimTracks() {
        val coordinator = SharedAvatarPoseCoordinator()
        val scene = SceneStore()
        val selfId = UUID.randomUUID()
        val selfAvatar = SimObject(
            localId = 42L,
            fullId = selfId,
            parentId = 0L,
            pcode = PCode.AVATAR,
            position = Vec3(128f, 128f, 25f),
            rotation = Quat.IDENTITY,
            scale = Vec3(0.45f, 0.6f, 1.8f),
        )
        scene.putForTest(selfAvatar)

        // Apply poser overrides and seed initial pose
        coordinator.selfPoserOverrides = mapOf("mHead" to Quat.fromAxisAngle(Vec3(0f, 0f, 1f), 0.8f))
        coordinator.updatePoses(
            all = listOf(selfAvatar),
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_000_000_000L,
            ownAvatarId = selfId,
        )

        val st = coordinator.stateFor(42L)
        assertNotNull(st)
        st!!.animPlayer.syncActive(listOf(UUID.randomUUID()), nowSec = 1f)
        st.jointPosOverrides = mapOf("mHead" to Vec3(0f, 0f, 0.75f))
        st.motion = AvatarMotionPose.SIT
        val revBefore = st.poseRevision

        // Synchronous reset clears all overrides and restores rest bind pose
        coordinator.resetSkeletonAndUndeform(selfId)

        assertTrue(coordinator.selfPoserOverrides.isEmpty())
        assertTrue(st.animPlayer.trackIds().isEmpty())
        assertTrue(st.jointPosOverrides.isEmpty())
        assertEquals(AvatarMotionPose.STAND, st.motion)
        assertTrue(st.poseRevision > revBefore)

        val expected = AvatarRig.computePoseInto(AvatarPoseWorkspace(), avatarScaleZ = 1.8f)
        val expectedHead = expected.jointPosition("mHead")
        val actualHead = st.pose.jointPosition("mHead")
        assertEquals(expectedHead.x, actualHead.x, 1e-4f)
        assertEquals(expectedHead.y, actualHead.y, 1e-4f)
        assertEquals(expectedHead.z, actualHead.z, 1e-4f)
    }

    @Test
    fun requestSelfSkeletonResetExecutesOnNextUpdatePosesPass() {
        val coordinator = SharedAvatarPoseCoordinator()
        val scene = SceneStore()
        val selfId = UUID.randomUUID()
        val selfAvatar = SimObject(
            localId = 77L,
            fullId = selfId,
            parentId = 0L,
            pcode = PCode.AVATAR,
            position = Vec3(64f, 64f, 22f),
            rotation = Quat.IDENTITY,
            scale = Vec3(0.45f, 0.6f, 1.75f),
        )
        scene.putForTest(selfAvatar)

        coordinator.selfPoserOverrides = mapOf("mChest" to Quat.fromAxisAngle(Vec3(1f, 0f, 0f), 0.6f))
        coordinator.updatePoses(
            all = listOf(selfAvatar),
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_000_000_000L,
            ownAvatarId = selfId,
        )
        val st = coordinator.stateFor(77L)!!
        st.animPlayer.syncActive(listOf(UUID.randomUUID()), nowSec = 1f)

        coordinator.requestSelfSkeletonReset(selfId)
        assertTrue("selfPoserOverrides cleared immediately", coordinator.selfPoserOverrides.isEmpty())

        coordinator.updatePoses(
            all = listOf(selfAvatar),
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_016_000_000L,
            ownAvatarId = selfId,
        )
        assertTrue("animPlayer tracks cleared on render-thread pass", st.animPlayer.trackIds().isEmpty())
        assertTrue("jointPosOverrides cleared on render-thread pass", st.jointPosOverrides.isEmpty())
    }

    @Test
    fun requestSelfSkeletonResetExecutesOnSceneStoreUpdatePosesPass() {
        val coordinator = SharedAvatarPoseCoordinator()
        val scene = SceneStore()
        val selfId = UUID.randomUUID()
        val selfAvatar = SimObject(
            localId = 88L,
            fullId = selfId,
            parentId = 0L,
            pcode = PCode.AVATAR,
            position = Vec3(100f, 100f, 24f),
            rotation = Quat.IDENTITY,
            scale = Vec3(0.45f, 0.6f, 1.8f),
        )
        scene.putForTest(selfAvatar)

        coordinator.selfPoserOverrides = mapOf("mChest" to Quat.fromAxisAngle(Vec3(1f, 0f, 0f), 0.6f))
        coordinator.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_000_000_000L,
            ownAvatarId = selfId,
        )
        val st = coordinator.stateFor(88L)!!
        st.animPlayer.syncActive(listOf(UUID.randomUUID()), nowSec = 1f)
        st.jointPosOverrides = mapOf("mHead" to Vec3(0f, 0f, 0.75f))
        st.motion = AvatarMotionPose.SIT
        val revBefore = st.poseRevision

        coordinator.requestSelfSkeletonReset(selfId)
        assertTrue("selfPoserOverrides cleared immediately", coordinator.selfPoserOverrides.isEmpty())

        coordinator.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_016_000_000L,
            ownAvatarId = selfId,
        )
        assertTrue("animPlayer tracks cleared on SceneStore pass", st.animPlayer.trackIds().isEmpty())
        assertTrue("jointPosOverrides cleared on SceneStore pass", st.jointPosOverrides.isEmpty())
        assertEquals(AvatarMotionPose.STAND, st.motion)
        assertTrue("poseRevision incremented on SceneStore reset", st.poseRevision > revBefore)
    }

    @Test
    fun requestSelfSkeletonResetNullAvatarIdFallsBackToOwnAvatarIdWithoutAffectingOtherAvatars() {
        val coordinator = SharedAvatarPoseCoordinator()
        val scene = SceneStore()
        val selfId = UUID.randomUUID()
        val otherId = UUID.randomUUID()
        val selfAvatar = SimObject(
            localId = 91L,
            fullId = selfId,
            parentId = 0L,
            pcode = PCode.AVATAR,
            position = Vec3(128f, 128f, 25f),
            rotation = Quat.IDENTITY,
            scale = Vec3(0.45f, 0.6f, 1.8f),
        )
        val otherAvatar = SimObject(
            localId = 92L,
            fullId = otherId,
            parentId = 0L,
            pcode = PCode.AVATAR,
            position = Vec3(132f, 128f, 25f),
            rotation = Quat.IDENTITY,
            scale = Vec3(0.45f, 0.6f, 1.7f),
        )
        scene.putForTest(selfAvatar)
        scene.putForTest(otherAvatar)

        coordinator.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_000_000_000L,
            ownAvatarId = selfId,
        )
        val selfState = coordinator.stateFor(91L)!!
        val otherState = coordinator.stateFor(92L)!!

        val selfTrack = UUID.randomUUID()
        val otherTrack = UUID.randomUUID()
        val otherOverride = mapOf("mHead" to Vec3(0f, 0f, 0.5f))
        selfState.animPlayer.syncActive(listOf(selfTrack), nowSec = 1f)
        selfState.jointPosOverrides = mapOf("mHead" to Vec3(0f, 0f, 0.75f))
        otherState.animPlayer.syncActive(listOf(otherTrack), nowSec = 1f)
        otherState.jointPosOverrides = otherOverride
        val selfRevBefore = selfState.poseRevision

        coordinator.requestSelfSkeletonReset(null)
        coordinator.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_016_000_000L,
            ownAvatarId = selfId,
        )

        assertTrue("self animPlayer tracks cleared", selfState.animPlayer.trackIds().isEmpty())
        assertTrue("self jointPosOverrides cleared", selfState.jointPosOverrides.isEmpty())
        assertTrue("self poseRevision incremented", selfState.poseRevision > selfRevBefore)

        assertEquals("other avatar animPlayer tracks preserved", setOf(otherTrack), otherState.animPlayer.trackIds())
        assertEquals("other avatar jointPosOverrides preserved", otherOverride, otherState.jointPosOverrides)
    }

    @Test
    fun requestSelfSkeletonResetBeforeAvatarExistsCompletesSafely() {
        val coordinator = SharedAvatarPoseCoordinator()
        val scene = SceneStore()
        val selfId = UUID.randomUUID()

        coordinator.selfPoserOverrides = mapOf("mHead" to Quat.fromAxisAngle(Vec3(0f, 0f, 1f), 0.5f))
        coordinator.requestSelfSkeletonReset(selfId)
        assertTrue("selfPoserOverrides cleared immediately", coordinator.selfPoserOverrides.isEmpty())

        coordinator.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_000_000_000L,
            ownAvatarId = selfId,
        )
        assertTrue("selfPoserOverrides remains empty after SceneStore pass", coordinator.selfPoserOverrides.isEmpty())
    }
}
