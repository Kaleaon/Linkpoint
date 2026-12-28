package app.linkpoint.core

import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.AnimConstraints
import app.linkpoint.core.scene.AnimDecoder
import app.linkpoint.core.scene.AnimationPlayer
import app.linkpoint.core.scene.AvatarMotionPose
import app.linkpoint.core.scene.AvatarPoseWorkspace
import app.linkpoint.core.scene.AvatarRig
import app.linkpoint.core.scene.BlendedPose
import app.linkpoint.core.scene.KeyframeAnim
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.Vec4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import kotlin.math.abs

/**
 * Verifies the priority-bucketed animation player, `AnimSequenceID` wire-to-player pipeline,
 * deferred download start timers, smoothed IK reachability weights, and `GROUND_TARGET_VOLUME`
 * constraint resolution.
 */
class AnimationPriorityPipelineTest {

    private fun singleJointAnim(
        basePriority: Int,
        jointName: String = "mHead",
        jointPriority: Int = basePriority,
        rot: Quat,
        duration: Float = 1f,
        loop: Boolean = true,
        easeIn: Float = 0f,
        easeOut: Float = 0f,
    ): KeyframeAnim = KeyframeAnim(
        version = 1,
        subVersion = 0,
        basePriority = basePriority,
        duration = duration,
        emoteName = "",
        loopInPoint = 0f,
        loopOutPoint = duration,
        loop = loop,
        easeInDuration = easeIn,
        easeOutDuration = easeOut,
        handPose = 0,
        joints = listOf(
            KeyframeAnim.JointTrack(
                name = jointName,
                priority = jointPriority,
                rotations = listOf(KeyframeAnim.RotKey(0f, rot)),
                positions = emptyList(),
            ),
        ),
    )

    @Test
    fun easingHighPriorityTrackBlendsDirectlyWithLowerPriorityTrackWithZeroBaseBleed() {
        val pri4Id = UUID.randomUUID()
        val pri3Id = UUID.randomUUID()

        // Priority-4 targets +90 deg about Z; priority-3 targets -90 deg about Z.
        // A 50/50 blend between them is identity (0 deg), whereas baseRotations is 180 deg about X
        // so any bleed from baseRotations shows up immediately in the X component.
        val rotPos90Z = Quat.fromAxisAngle(Vec3(0f, 0f, 1f), (Math.PI / 2.0).toFloat())
        val rotNeg90Z = Quat.fromAxisAngle(Vec3(0f, 0f, 1f), (-Math.PI / 2.0).toFloat())
        val base180X = Quat.fromAxisAngle(Vec3(1f, 0f, 0f), Math.PI.toFloat())

        val pri4Anim = singleJointAnim(basePriority = 4, rot = rotPos90Z, easeIn = 1f)
        val pri3Anim = singleJointAnim(basePriority = 3, rot = rotNeg90Z, easeIn = 0f)

        val player = AnimationPlayer()
        player.syncActiveSequenced(listOf(pri4Id to 10, pri3Id to 5), nowSec = 0f)

        // At t = 0.5s: pri4 is at 50% ease-in, pri3 is at 100% weight.
        // Expected: 50% pri4 + 50% pri3 = Quat.IDENTITY, 0% baseRotations.
        val pose = player.evaluate(
            nowSec = 0.5f,
            baseRotations = mapOf("mHead" to base180X),
        ) { id ->
            when (id) {
                pri4Id -> pri4Anim
                pri3Id -> pri3Anim
                else -> null
            }
        }
        val headRot = pose.rotations["mHead"]
        assertNotNull(headRot)
        assertEquals("Base pose X component must not bleed when track weight sums to 1.0", 0f, abs(headRot!!.x), 1e-4f)
        assertEquals(0f, abs(headRot.y), 1e-4f)
        assertEquals("50% +90Z and 50% -90Z must cancel to 0Z", 0f, abs(headRot.z), 1e-4f)
        assertEquals(1f, abs(headRot.w), 1e-4f)
    }

    @Test
    fun equalPriorityTracksResolveInFavorOfHigherAnimSequenceId() {
        val olderId = UUID.randomUUID()
        val newerId = UUID.randomUUID()
        val olderRot = Quat.fromAxisAngle(Vec3(0f, 0f, 1f), (Math.PI / 2.0).toFloat())
        val newerRot = Quat.fromAxisAngle(Vec3(1f, 0f, 0f), (Math.PI / 2.0).toFloat())

        val olderAnim = singleJointAnim(basePriority = 4, rot = olderRot)
        val newerAnim = singleJointAnim(basePriority = 4, rot = newerRot)

        // Intentionally pass newerId first in the list to prove ordering uses sequenceId, not list order.
        val player = AnimationPlayer()
        player.syncActiveSequenced(listOf(newerId to 42, olderId to 7), nowSec = 0f)
        val pose = player.evaluate(nowSec = 0.25f) { id ->
            when (id) {
                olderId -> olderAnim
                newerId -> newerAnim
                else -> null
            }
        }
        val headRot = pose.rotations["mHead"]
        assertNotNull(headRot)
        assertEquals("Higher AnimSequenceID track must win on equal priority", newerRot.x, headRot!!.x, 1e-4f)
        assertEquals(newerRot.z, headRot.z, 1e-4f)
    }

    @Test
    fun wireDecoderAndSceneStorePreserveAnimSequenceIdsAndResetTimerOnAdvance() {
        val avatarId = UUID.randomUUID()
        val animA = UUID.randomUUID()
        val animB = UUID.randomUUID()

        val w = WireWriter()
            .uuid(avatarId)
            .u8(2)
            .uuid(animA).s32(11)
            .uuid(animB).s32(25)
            .u8(0)
            .u8(0)
        val parsed = Messages.parse(Msg.AvatarAnimation, w.toByteArray()) as Incoming.AvatarAnimation
        assertEquals(listOf(animA to 11, animB to 25), parsed.animationSequences)

        val store = SceneStore()
        store.applyAvatarAnimation(parsed.avatarId, parsed.animations, parsed.animationSources, parsed.animationSequences)
        val st1 = store.avatarAppearance(avatarId)!!
        assertEquals(listOf(animA, animB), st1.animations)
        assertEquals(listOf(animA to 11, animB to 25), st1.animationSequences)
        val rev1 = st1.revision

        // Re-triggering the same UUIDs with a higher sequenceId must update state and bump revision.
        store.applyAvatarAnimation(avatarId, listOf(animA, animB), emptyList(), listOf(animA to 30, animB to 25))
        val st2 = store.avatarAppearance(avatarId)!!
        assertEquals(listOf(animA to 30, animB to 25), st2.animationSequences)
        assertTrue("Advancing AnimSequenceID must bump appearance revision", st2.revision > rev1)

        // Advancing sequenceId for an active non-looping track resets its playback timer.
        val gesture = singleJointAnim(
            basePriority = 4,
            rot = Quat.fromAxisAngle(Vec3(0f, 0f, 1f), (Math.PI / 2.0).toFloat()),
            duration = 0.5f,
            loop = false,
            easeIn = 0f,
            easeOut = 0f,
        )
        val player = AnimationPlayer()
        player.syncActiveSequenced(listOf(animA to 1), nowSec = 0f)
        assertNotNull(player.evaluate(nowSec = 0.2f) { gesture }.rotations["mHead"])
        // Advance past duration -> expires.
        assertFalse(player.evaluate(nowSec = 0.6f) { gesture }.hasActiveKeyframeTracks)

        // Re-trigger with higher sequenceId at t = 1.0s -> plays again from t = 0.
        player.syncActiveSequenced(listOf(animA to 2), nowSec = 1.0f)
        val replayed = player.evaluate(nowSec = 1.25f) { gesture }
        assertTrue("Re-triggered track with higher sequenceId must play again", replayed.hasActiveKeyframeTracks)
    }

    @Test
    fun lowerPerJointPriorityYieldsToHigherPriorityLayerWhileNegativeFallsBackToBasePriority() {
        val standId = UUID.randomUUID()
        val bentoId = UUID.randomUUID()

        val standHeadRot = Quat.fromAxisAngle(Vec3(0f, 0f, 1f), (Math.PI / 2.0).toFloat())
        val standTorsoRot = Quat.fromAxisAngle(Vec3(0f, 1f, 0f), (Math.PI / 2.0).toFloat())
        val bentoHeadRot = Quat.fromAxisAngle(Vec3(1f, 0f, 0f), (Math.PI / 2.0).toFloat())
        val bentoTorsoRot = Quat.fromAxisAngle(Vec3(0f, 0f, 1f), (-Math.PI / 2.0).toFloat())

        // Priority-4 stand clip authors mHead at priority 2 (should yield to pri-3 Bento layer)
        // and mTorso at priority -1 (should fall back to basePriority 4 and beat pri-3 Bento layer).
        val standAnim = KeyframeAnim(
            version = 1,
            subVersion = 0,
            basePriority = 4,
            duration = 1f,
            emoteName = "",
            loopInPoint = 0f,
            loopOutPoint = 1f,
            loop = true,
            easeInDuration = 0f,
            easeOutDuration = 0f,
            handPose = 0,
            joints = listOf(
                KeyframeAnim.JointTrack(
                    name = "mHead",
                    priority = 2,
                    rotations = listOf(KeyframeAnim.RotKey(0f, standHeadRot)),
                    positions = emptyList(),
                ),
                KeyframeAnim.JointTrack(
                    name = "mTorso",
                    priority = -1,
                    rotations = listOf(KeyframeAnim.RotKey(0f, standTorsoRot)),
                    positions = emptyList(),
                ),
            ),
        )
        val bentoAnim = KeyframeAnim(
            version = 1,
            subVersion = 0,
            basePriority = 3,
            duration = 1f,
            emoteName = "",
            loopInPoint = 0f,
            loopOutPoint = 1f,
            loop = true,
            easeInDuration = 0f,
            easeOutDuration = 0f,
            handPose = 0,
            joints = listOf(
                KeyframeAnim.JointTrack(
                    name = "mHead",
                    priority = 3,
                    rotations = listOf(KeyframeAnim.RotKey(0f, bentoHeadRot)),
                    positions = emptyList(),
                ),
                KeyframeAnim.JointTrack(
                    name = "mTorso",
                    priority = 3,
                    rotations = listOf(KeyframeAnim.RotKey(0f, bentoTorsoRot)),
                    positions = emptyList(),
                ),
            ),
        )

        val player = AnimationPlayer()
        player.syncActiveSequenced(listOf(standId to 1, bentoId to 2), nowSec = 0f)
        val pose = player.evaluate(nowSec = 0.1f) { id ->
            when (id) {
                standId -> standAnim
                bentoId -> bentoAnim
                else -> null
            }
        }

        val headRot = pose.rotations["mHead"]!!
        assertEquals("Priority-2 joint in pri-4 clip must yield to pri-3 layer", bentoHeadRot.x, headRot.x, 1e-4f)
        assertEquals(bentoHeadRot.z, headRot.z, 1e-4f)

        val torsoRot = pose.rotations["mTorso"]!!
        assertEquals("Negative joint priority must fall back to basePriority 4", standTorsoRot.y, torsoRot.y, 1e-4f)
        assertEquals(standTorsoRot.z, torsoRot.z, 1e-4f)
    }

    @Test
    fun shortNonLoopingClipStartsTimerWhenAssetResolvesInsteadOfExpiringImmediately() {
        val gestureId = UUID.randomUUID()
        val rot0 = Quat.IDENTITY
        val rotEnd = Quat.fromAxisAngle(Vec3(0f, 0f, 1f), (Math.PI / 2.0).toFloat())
        val shortClip = KeyframeAnim(
            version = 1,
            subVersion = 0,
            basePriority = 4,
            duration = 0.5f,
            emoteName = "",
            loopInPoint = 0f,
            loopOutPoint = 0.5f,
            loop = false,
            easeInDuration = 0f,
            easeOutDuration = 0f,
            handPose = 0,
            joints = listOf(
                KeyframeAnim.JointTrack(
                    name = "mHead",
                    priority = 4,
                    rotations = listOf(
                        KeyframeAnim.RotKey(0f, rot0),
                        KeyframeAnim.RotKey(0.5f, rotEnd),
                    ),
                    positions = emptyList(),
                ),
            ),
        )

        val player = AnimationPlayer()
        player.syncActiveSequenced(listOf(gestureId to 1), nowSec = 0f)

        // Simulate 2.0 seconds of download delay while resolve() returns null.
        assertFalse(player.evaluate(nowSec = 0.5f) { null }.hasActiveKeyframeTracks)
        assertFalse(player.evaluate(nowSec = 1.5f) { null }.hasActiveKeyframeTracks)

        // Asset finishes decoding at t = 2.0s: plays from clip t = 0.0 to t = 0.5.
        val atStart = player.evaluate(nowSec = 2.0f) { shortClip }
        assertTrue("Clip must play at t = 2.0s (clip t = 0.0)", atStart.hasActiveKeyframeTracks)
        assertEquals(0f, atStart.rotations["mHead"]!!.z, 1e-4f)

        val atMid = player.evaluate(nowSec = 2.25f) { shortClip }
        assertTrue("Clip must be active at t = 2.25s (clip t = 0.25)", atMid.hasActiveKeyframeTracks)
        val expectedMidZ = Quat.fromAxisAngle(Vec3(0f, 0f, 1f), (Math.PI / 4.0).toFloat()).z
        assertEquals(expectedMidZ, atMid.rotations["mHead"]!!.z, 1e-3f)

        // At t = 2.55s (clip elapsed 0.55s >= 0.5s, easeOut = 0): clip finishes cleanly.
        val afterEnd = player.evaluate(nowSec = 2.55f) { shortClip }
        assertFalse("Clip must expire after playing its full 0.5s duration", afterEnd.hasActiveKeyframeTracks)
    }

    @Test
    fun applyInPlaceRampsReachabilityWeightSmoothlyAcrossFrames() {
        val ws = AvatarPoseWorkspace()
        val unconstrained = AvatarRig.computePose(
            avatarScaleZ = AvatarRig.REST_HEIGHT,
            motion = AvatarMotionPose.STAND,
        )
        val unconstrainedHand = unconstrained.jointPosition("L_HAND")

        val reachableConstraint = KeyframeAnim.AnimConstraint(
            chainLength = 2,
            constraintType = AnimConstraints.CONSTRAINT_TYPE_POINT,
            sourceVolume = "L_HAND",
            sourceOffset = Vec3.ZERO,
            targetVolume = "CHEST",
            targetOffset = Vec3.ZERO,
            targetDir = Vec3.ZERO,
            easeInStart = 0f,
            easeInStop = 0f,
            easeOutStart = 9f,
            easeOutStop = 10f,
        )
        val unreachableConstraint = reachableConstraint.copy(targetOffset = Vec3(0f, 8f, 0f))

        // Frame 1: reachable -> full reach weight (1.0), hand moves noticeably from unconstrained pose.
        val frame1Pose = AvatarRig.computePoseInto(
            workspace = ws,
            avatarScaleZ = AvatarRig.REST_HEIGHT,
            motion = AvatarMotionPose.STAND,
            blendedPose = BlendedPose(
                constraints = listOf(AnimConstraints.ConstraintApplication(reachableConstraint, 5f)),
            ),
        )
        val dist1 = (frame1Pose.jointPosition("L_HAND") - unconstrainedHand).length()
        assertTrue("Reachable frame 1 must displace L_HAND", dist1 > 0.05f)

        // Frame 2: target jumps outside reach -> smoothed reachability decays to 0.9 instead of snapping to 0.
        AvatarRig.computePoseInto(
            workspace = ws,
            avatarScaleZ = AvatarRig.REST_HEIGHT,
            motion = AvatarMotionPose.STAND,
            blendedPose = BlendedPose(
                constraints = listOf(AnimConstraints.ConstraintApplication(unreachableConstraint, 5f)),
            ),
        )
        assertEquals(1, ws.constraintStateCount)
        val wAfter1Unreachable = ws.constraintReachWeights[0]
        assertEquals(0.9f, wAfter1Unreachable, 1e-4f)

        // Frame 3: still unreachable -> decays smoothly to 0.81.
        AvatarRig.computePoseInto(
            workspace = ws,
            avatarScaleZ = AvatarRig.REST_HEIGHT,
            motion = AvatarMotionPose.STAND,
            blendedPose = BlendedPose(
                constraints = listOf(AnimConstraints.ConstraintApplication(unreachableConstraint, 5f)),
            ),
        )
        val wAfter2Unreachable = ws.constraintReachWeights[0]
        assertEquals(0.81f, wAfter2Unreachable, 1e-4f)
        assertTrue(wAfter2Unreachable < wAfter1Unreachable && wAfter2Unreachable > 0f)

        // Frame 4: returns inside reach -> ramps smoothly back toward 1.0 (0.81 + 0.3 * 0.19 = 0.867).
        AvatarRig.computePoseInto(
            workspace = ws,
            avatarScaleZ = AvatarRig.REST_HEIGHT,
            motion = AvatarMotionPose.STAND,
            blendedPose = BlendedPose(
                constraints = listOf(AnimConstraints.ConstraintApplication(reachableConstraint, 5f)),
            ),
        )
        val wBackInReach = ws.constraintReachWeights[0]
        assertEquals(0.867f, wBackInReach, 1e-3f)
        assertTrue(wBackInReach > wAfter2Unreachable && wBackInReach < 1f)
    }

    @Test
    fun applyInPlaceSolvesGroundTargetVolumeUsingCollisionPlane() {
        val avatarWorldPos = Vec3(128f, 128f, 25f)
        // Ground plane at world Z = 24.4m -> local Z = -0.6m (raised 0.3m above default -0.9m sole Z
        // so the standing foot must bend upward onto the ground plane).
        val collisionPlane = Vec4(0f, 0f, 1f, -24.4f)
        val groundConstraint = KeyframeAnim.AnimConstraint(
            chainLength = 2,
            constraintType = AnimConstraints.CONSTRAINT_TYPE_POINT,
            sourceVolume = "L_FOOT",
            sourceOffset = Vec3.ZERO,
            targetVolume = AnimConstraints.GROUND_TARGET_VOLUME,
            targetOffset = Vec3.ZERO,
            targetDir = Vec3.ZERO,
            easeInStart = 0f,
            easeInStop = 0f,
            easeOutStart = 9f,
            easeOutStop = 10f,
        )

        val withoutConstraint = AvatarRig.computePose(
            avatarScaleZ = AvatarRig.REST_HEIGHT,
            motion = AvatarMotionPose.STAND,
            collisionPlane = collisionPlane,
            avatarWorldPos = avatarWorldPos,
        )
        // With a ground plane at local Z = -0.6m, resolveGroundedSoleZ raises the whole rig so soles
        // are near -0.6m. Lift the left knee slightly via blendedPose so L_FOOT starts above the plane,
        // then verify GROUND_TARGET_VOLUME pulls L_FOOT back down closer to local Z = -0.6m.
        val raisedLegRot = mapOf(
            "mHipLeft" to Quat.fromAxisAngle(Vec3(0f, 1f, 0f), -0.6f),
            "mKneeLeft" to Quat.fromAxisAngle(Vec3(0f, 1f, 0f), 0.6f),
        )
        val raisedWithoutGround = AvatarRig.computePose(
            avatarScaleZ = AvatarRig.REST_HEIGHT,
            motion = AvatarMotionPose.STAND,
            blendedPose = BlendedPose(rotations = raisedLegRot),
            collisionPlane = collisionPlane,
            avatarWorldPos = avatarWorldPos,
        )
        val raisedWithGround = AvatarRig.computePose(
            avatarScaleZ = AvatarRig.REST_HEIGHT,
            motion = AvatarMotionPose.STAND,
            blendedPose = BlendedPose(
                rotations = raisedLegRot,
                constraints = listOf(AnimConstraints.ConstraintApplication(groundConstraint, 5f)),
            ),
            collisionPlane = collisionPlane,
            avatarWorldPos = avatarWorldPos,
        )
        val localGroundZ = -0.6f
        val distBefore = abs(raisedWithoutGround.jointPosition("L_FOOT").z - localGroundZ)
        val distAfter = abs(raisedWithGround.jointPosition("L_FOOT").z - localGroundZ)
        assertTrue(
            "GROUND_TARGET_VOLUME should move L_FOOT closer to ground plane z=$localGroundZ: before=$distBefore, after=$distAfter",
            distAfter < distBefore,
        )

        // Without collisionPlane, GROUND_TARGET_VOLUME is skipped and pose is unchanged.
        val noPlaneBaseline = AvatarRig.computePose(
            avatarScaleZ = AvatarRig.REST_HEIGHT,
            motion = AvatarMotionPose.STAND,
            blendedPose = BlendedPose(rotations = raisedLegRot),
        )
        val noPlaneWithGround = AvatarRig.computePose(
            avatarScaleZ = AvatarRig.REST_HEIGHT,
            motion = AvatarMotionPose.STAND,
            blendedPose = BlendedPose(
                rotations = raisedLegRot,
                constraints = listOf(AnimConstraints.ConstraintApplication(groundConstraint, 5f)),
            ),
        )
        assertEquals(noPlaneBaseline.jointPosition("L_FOOT"), noPlaneWithGround.jointPosition("L_FOOT"))
        assertNotNull(withoutConstraint.jointPosition("L_FOOT"))
    }

    @Test
    fun completedNonLoopingTrackDoesNotRestartOnRepeatedSyncActiveSequencedAndReplaysOnHigherSequenceId() {
        val gestureId = UUID.randomUUID()
        val rot = Quat.fromAxisAngle(Vec3(0f, 0f, 1f), (Math.PI / 2.0).toFloat())
        val gesture = singleJointAnim(
            basePriority = 4,
            rot = rot,
            duration = 0.5f,
            loop = false,
            easeIn = 0f,
            easeOut = 0.2f,
        )

        val player = AnimationPlayer()
        var resolveCalls = 0
        val resolve: (UUID) -> KeyframeAnim? = {
            resolveCalls++
            gesture
        }

        // Start playback at t = 0.0.
        player.syncActiveSequenced(listOf(gestureId to 1), nowSec = 0f)
        assertTrue(player.hasTracks())
        assertEquals(setOf(gestureId), player.trackIds())
        assertTrue(player.evaluate(nowSec = 0.25f, resolve = resolve).hasActiveKeyframeTracks)

        // Advance past duration + easeOut (0.5 + 0.2 = 0.7) -> completes cleanly.
        player.syncActiveSequenced(listOf(gestureId to 1), nowSec = 0.8f)
        val afterDone = player.evaluate(nowSec = 0.8f, resolve = resolve)
        assertFalse("Completed non-looping clip must not contribute after ease-out", afterDone.hasActiveKeyframeTracks)
        assertFalse("hasTracks must exclude completed tracks", player.hasTracks())
        assertTrue("trackIds must exclude completed tracks", player.trackIds().isEmpty())

        // Repeated per-frame sync with the same (UUID, sequenceId) must NOT restart the track
        // and must NOT even invoke resolve() for the completed track.
        val resolveBefore = resolveCalls
        player.syncActiveSequenced(listOf(gestureId to 1), nowSec = 1.0f)
        assertFalse(player.hasTracks())
        assertTrue(player.trackIds().isEmpty())
        assertFalse(player.evaluate(nowSec = 1.0f, resolve = resolve).hasActiveKeyframeTracks)
        player.syncActiveSequenced(listOf(gestureId to 1), nowSec = 1.2f)
        assertFalse(player.evaluate(nowSec = 1.2f, resolve = resolve).hasActiveKeyframeTracks)
        assertEquals("Completed tracks must be skipped before resolve()", resolveBefore, resolveCalls)

        // Advancing sequenceId (including via duplicate UUID in one sync call) replays from t = 0.
        player.syncActiveSequenced(listOf(gestureId to 1, gestureId to 2), nowSec = 2.0f)
        assertTrue(player.hasTracks())
        assertEquals(setOf(gestureId), player.trackIds())
        val replayed = player.evaluate(nowSec = 2.2f, resolve = resolve)
        assertTrue("Higher sequenceId must replay completed non-looping track", replayed.hasActiveKeyframeTracks)
    }

    @Test
    fun completedNonLoopingTrackDoesNotRestartOnRepeatedSyncActiveAndReplaysAfterRemovalAndReAdd() {
        val gestureId = UUID.randomUUID()
        val rot = Quat.fromAxisAngle(Vec3(0f, 0f, 1f), (Math.PI / 2.0).toFloat())
        val gesture = singleJointAnim(
            basePriority = 4,
            rot = rot,
            duration = 0.5f,
            loop = false,
            easeIn = 0f,
            easeOut = 0f,
        )

        // Zero-ease-out clip transitions to completed on the same frame autoStopped triggers.
        val player = AnimationPlayer()
        player.syncActive(listOf(gestureId), nowSec = 0f)
        assertTrue(player.evaluate(nowSec = 0.25f) { gesture }.hasActiveKeyframeTracks)

        player.syncActive(listOf(gestureId), nowSec = 0.55f)
        assertFalse(player.evaluate(nowSec = 0.55f) { gesture }.hasActiveKeyframeTracks)
        assertFalse(player.hasTracks())
        assertTrue(player.trackIds().isEmpty())

        // Repeated syncActive with the same UUID must keep it completed.
        player.syncActive(listOf(gestureId), nowSec = 0.8f)
        assertFalse(player.hasTracks())
        assertFalse(player.evaluate(nowSec = 0.8f) { gesture }.hasActiveKeyframeTracks)

        // Simulator removes the UUID -> completed track is pruned.
        player.syncActive(emptyList(), nowSec = 1.0f)
        assertFalse(player.hasTracks())

        // Simulator re-adds the UUID -> replays cleanly from t = 0.
        player.syncActive(listOf(gestureId), nowSec = 1.1f)
        assertTrue(player.hasTracks())
        assertEquals(setOf(gestureId), player.trackIds())
        assertTrue(player.evaluate(nowSec = 1.25f) { gesture }.hasActiveKeyframeTracks)
    }

    @Test
    fun completedNonLoopingTrackReplaysAfterRemovalAndReAddWithSameSequenceId() {
        val gestureId = UUID.randomUUID()
        val rot = Quat.fromAxisAngle(Vec3(0f, 0f, 1f), (Math.PI / 2.0).toFloat())
        val gesture = singleJointAnim(
            basePriority = 4,
            rot = rot,
            duration = 0.5f,
            loop = false,
            easeIn = 0f,
            easeOut = 0f,
        )

        val player = AnimationPlayer()
        player.syncActiveSequenced(listOf(gestureId to 7), nowSec = 0f)
        assertTrue(player.evaluate(nowSec = 0.2f) { gesture }.hasActiveKeyframeTracks)
        assertFalse(player.evaluate(nowSec = 0.6f) { gesture }.hasActiveKeyframeTracks)
        assertFalse(player.hasTracks())

        // Simulator drops UUID, then later re-adds it with the same sequenceId.
        player.syncActiveSequenced(emptyList(), nowSec = 0.7f)
        player.syncActiveSequenced(listOf(gestureId to 7), nowSec = 1.0f)
        assertTrue(player.hasTracks())
        assertTrue(player.evaluate(nowSec = 1.2f) { gesture }.hasActiveKeyframeTracks)
    }

    @Test
    fun midEaseOutNonLoopingSyncDoesNotResetStopTimeAndRemovalDuringAutoEaseOutDeletesOnFinish() {
        val gestureId = UUID.randomUUID()
        val rot90Z = Quat.fromAxisAngle(Vec3(0f, 0f, 1f), (Math.PI / 2.0).toFloat())
        val gesture = singleJointAnim(
            basePriority = 4,
            rot = rot90Z,
            duration = 0.5f,
            loop = false,
            easeIn = 0f,
            easeOut = 0.4f,
        )

        val player = AnimationPlayer()
        player.syncActiveSequenced(listOf(gestureId to 1), nowSec = 0f)
        assertTrue(player.evaluate(nowSec = 0.2f) { gesture }.hasActiveKeyframeTracks)

        // At t = 0.6s: elapsed = 0.6 >= 0.5 -> autoStopped = true, stopTimeSec = 0.5, sinceStop = 0.1,
        // easeOutW = 1 - 0.1 / 0.4 = 0.75.
        val poseAt06 = player.evaluate(nowSec = 0.6f) { gesture }
        assertTrue(poseAt06.hasActiveKeyframeTracks)
        val expected06 = KeyframeAnim.slerpQuat(Quat.IDENTITY, rot90Z, 0.75f)
        assertEquals(expected06.z, poseAt06.rotations["mHead"]!!.z, 1e-4f)

        // Resyncing the same (UUID, sequenceId) mid-ease-out must NOT clear stopTimeSec.
        player.syncActiveSequenced(listOf(gestureId to 1), nowSec = 0.7f)
        val poseAt07 = player.evaluate(nowSec = 0.7f) { gesture }
        assertTrue(poseAt07.hasActiveKeyframeTracks)
        // sinceStop = 0.2, easeOutW = 0.5.
        val expected07 = KeyframeAnim.slerpQuat(Quat.IDENTITY, rot90Z, 0.5f)
        assertEquals(
            "Mid-ease-out sync must preserve auto-stop ease-out weight",
            expected07.z,
            poseAt07.rotations["mHead"]!!.z,
            1e-4f,
        )

        // Simulator removes the track during auto-ease-out -> track finishes easing out then deletes.
        player.syncActiveSequenced(emptyList(), nowSec = 0.8f)
        val poseAt08 = player.evaluate(nowSec = 0.8f) { gesture }
        assertTrue(poseAt08.hasActiveKeyframeTracks)
        val expected08 = KeyframeAnim.slerpQuat(Quat.IDENTITY, rot90Z, 0.25f)
        assertEquals(expected08.z, poseAt08.rotations["mHead"]!!.z, 1e-4f)

        // Ease-out finishes at t = 0.95s -> track is deleted (not retained as completed).
        assertFalse(player.evaluate(nowSec = 0.95f) { gesture }.hasActiveKeyframeTracks)
        assertFalse(player.hasTracks())

        // Re-adding with the same sequenceId replays immediately because it was deleted on ease-out finish.
        player.syncActiveSequenced(listOf(gestureId to 1), nowSec = 1.0f)
        assertTrue(player.evaluate(nowSec = 1.2f) { gesture }.hasActiveKeyframeTracks)
    }

    @Test
    fun evaluateAndEvaluateIntoMaintainParityAcrossNonLoopingCompletionAndReplay() {
        val gestureId = UUID.randomUUID()
        val rot90Z = Quat.fromAxisAngle(Vec3(0f, 0f, 1f), (Math.PI / 2.0).toFloat())
        val gesture = singleJointAnim(
            basePriority = 4,
            rot = rot90Z,
            duration = 0.5f,
            loop = false,
            easeIn = 0.1f,
            easeOut = 0.2f,
        )
        val resolve: (UUID) -> KeyframeAnim? = { if (it == gestureId) gesture else null }

        val legacyPlayer = AnimationPlayer()
        val flatPlayer = AnimationPlayer()
        val workspace = AvatarPoseWorkspace()
        val headIdx = AvatarRig.JOINTS.indexOfFirst { it.name == "mHead" }

        fun stepAndVerify(label: String, anims: List<Pair<UUID, Int>>, nowSec: Float) {
            legacyPlayer.syncActiveSequenced(anims, nowSec)
            flatPlayer.syncActiveSequenced(anims, nowSec)
            assertEquals("$label: hasTracks", legacyPlayer.hasTracks(), flatPlayer.hasTracks())
            assertEquals("$label: trackIds", legacyPlayer.trackIds(), flatPlayer.trackIds())

            val procedural = AvatarRig.proceduralLocalRotations(AvatarMotionPose.STAND, nowSec)
            val blended = legacyPlayer.evaluate(nowSec, baseRotations = procedural, resolve = resolve)

            AvatarRig.writeProceduralLocalRotationsInto(workspace, AvatarMotionPose.STAND, nowSec)
            val applied = flatPlayer.evaluateInto(nowSec, workspace, resolve)

            assertEquals("$label: hasActiveKeyframeTracks", blended.hasActiveKeyframeTracks, applied)
            assertEquals("$label: post-eval hasTracks", legacyPlayer.hasTracks(), flatPlayer.hasTracks())
            assertEquals("$label: post-eval trackIds", legacyPlayer.trackIds(), flatPlayer.trackIds())

            val expectedHead = blended.rotations["mHead"] ?: procedural["mHead"] ?: Quat.IDENTITY
            val h4 = headIdx * 4
            val actualHead = Quat(
                workspace.localRot[h4],
                workspace.localRot[h4 + 1],
                workspace.localRot[h4 + 2],
                workspace.localRot[h4 + 3],
            )
            val dot = abs(
                expectedHead.x * actualHead.x +
                    expectedHead.y * actualHead.y +
                    expectedHead.z * actualHead.z +
                    expectedHead.w * actualHead.w,
            )
            assertEquals("$label: mHead quaternion parity", 1f, dot, 1e-4f)
        }

        val seq1 = listOf(gestureId to 1)
        val seq2 = listOf(gestureId to 2)
        stepAndVerify("active", seq1, 0.25f)
        stepAndVerify("auto-ease-out", seq1, 0.60f)
        stepAndVerify("completed-first-frame", seq1, 0.75f)
        stepAndVerify("completed-resync-same-seq", seq1, 1.00f)
        stepAndVerify("completed-resync-same-seq-2", seq1, 1.25f)
        stepAndVerify("replay-higher-seq", seq2, 1.50f)
        stepAndVerify("replay-active", seq2, 1.75f)
        stepAndVerify("replay-completed", seq2, 2.30f)
        stepAndVerify("removed-from-sync", emptyList(), 2.50f)
        stepAndVerify("readded-after-removal", seq2, 2.70f)
    }

    @Test
    fun synthesizedHandPoseAndEmoteNamePoseBentoJointsWithEvaluateAndEvaluateIntoParity() {
        val raw = KeyframeAnim(
            version = 1,
            subVersion = 0,
            basePriority = 4,
            duration = 2.0f,
            emoteName = "express_smile",
            loopInPoint = 0f,
            loopOutPoint = 2.0f,
            loop = true,
            easeInDuration = 0f,
            easeOutDuration = 0f,
            handPose = 3, // HAND_POSE_FIST
            joints = emptyList(),
        )
        val decoded = AnimDecoder.decode(AnimDecoder.encode(raw))
        assertEquals("express_smile", decoded.emoteName)
        assertEquals(3, decoded.handPose)

        val clipId = UUID.randomUUID()
        val legacyPlayer = AnimationPlayer()
        val flatPlayer = AnimationPlayer()
        legacyPlayer.syncActiveSequenced(listOf(clipId to 1), nowSec = 0f)
        flatPlayer.syncActiveSequenced(listOf(clipId to 1), nowSec = 0f)

        val blended = legacyPlayer.evaluate(nowSec = 0.5f) { if (it == clipId) decoded else null }
        assertTrue("Synthesized handPose/emoteName must activate pose", blended.hasActiveKeyframeTracks)

        val handRot = blended.rotations["mHandIndex1Left"]
        assertNotNull("Fist handPose must pose mHandIndex1Left", handRot)
        assertTrue("mHandIndex1Left rotation must be non-identity", abs(handRot!!.w) < 0.999f)

        val rightHandRot = blended.rotations["mHandIndex1Right"]
        assertNotNull("Fist handPose must pose mHandIndex1Right", rightHandRot)
        assertTrue("mHandIndex1Right rotation must be non-identity", abs(rightHandRot!!.w) < 0.999f)

        val faceRot = blended.rotations["mFaceLipCornerLeft"]
        assertNotNull("express_smile must rotate mFaceLipCornerLeft", faceRot)
        assertTrue("mFaceLipCornerLeft rotation must be non-identity", abs(faceRot!!.w) < 0.9999f)

        val facePos = blended.positions["mFaceCheekUpperLeft"]
        assertNotNull("express_smile must offset mFaceCheekUpperLeft", facePos)
        assertTrue("mFaceCheekUpperLeft offset must be non-zero", abs(facePos!!.z) > 1e-4f)

        val workspace = AvatarPoseWorkspace()
        AvatarRig.resetWorkspaceLocalRotationsToIdentity(workspace)
        val applied = flatPlayer.evaluateInto(0.5f, workspace) { if (it == clipId) decoded else null }
        assertTrue("evaluateInto must report applied=true for synthesized poses", applied)

        // Verify parity between evaluate and evaluateInto across all synthesized rotations and positions.
        for ((jointName, expectedQ) in blended.rotations) {
            val jIdx = AvatarRig.JOINT_INDEX.getValue(jointName)
            val j4 = jIdx * 4
            val dot = abs(
                expectedQ.x * workspace.localRot[j4] +
                    expectedQ.y * workspace.localRot[j4 + 1] +
                    expectedQ.z * workspace.localRot[j4 + 2] +
                    expectedQ.w * workspace.localRot[j4 + 3],
            )
            assertEquals("Rotation parity for $jointName", 1f, dot, 1e-4f)
        }
        assertEquals("Position override count parity", blended.positions.size, workspace.animPosCount)
        for (i in 0 until workspace.animPosCount) {
            val jIdx = workspace.animPosJointIndices[i]
            val name = AvatarRig.JOINTS[jIdx].name
            val expectedP = blended.positions[name]
            assertNotNull("Unexpected workspace pos joint $name", expectedP)
            val k3 = i * 3
            assertEquals(expectedP!!.x, workspace.animPos[k3], 1e-5f)
            assertEquals(expectedP.y, workspace.animPos[k3 + 1], 1e-5f)
            assertEquals(expectedP.z, workspace.animPos[k3 + 2], 1e-5f)
        }

        // Verify all standard emotes produce non-identity face overrides and unknown/neutral values are ignored.
        val standardEmotes = listOf(
            "express_smile",
            "express_frown",
            "express_laugh_short",
            "express_surprise_emote",
            "express_wink_emote",
            "express_sad_emote",
            "express_anger_emote",
            "express_afraid_emote",
        )
        for (emote in standardEmotes) {
            val emoteAnim = raw.copy(emoteName = emote, handPose = 0)
            val p = AnimationPlayer()
            p.syncActiveSequenced(listOf(clipId to 1), nowSec = 0f)
            val pose = p.evaluate(0.1f) { emoteAnim }
            assertTrue("$emote must produce active face overrides", pose.hasActiveKeyframeTracks)
            assertTrue("$emote must touch at least one mFace* joint", pose.rotations.keys.any { it.startsWith("mFace") })
        }

        // Neutral handPose (0), out-of-range handPose (-1, 99), and unknown emoteName must be safely ignored.
        for (badHand in listOf(0, -1, 99)) {
            val noopAnim = raw.copy(emoteName = "express_unknown_emote", handPose = badHand)
            val p = AnimationPlayer()
            p.syncActiveSequenced(listOf(clipId to 1), nowSec = 0f)
            val pose = p.evaluate(0.1f) { noopAnim }
            assertFalse("Unknown emote and handPose=$badHand must produce no overrides", pose.hasActiveKeyframeTracks)
            assertTrue(pose.rotations.isEmpty())
            assertTrue(pose.positions.isEmpty())
        }
    }

    @Test
    fun explicitBentoKeyframesOverrideSynthesizedHandPoseAndEmote() {
        val classicId = UUID.randomUUID()
        val bentoId = UUID.randomUUID()

        val explicitFingerRot = Quat.fromAxisAngle(Vec3(0f, 0f, 1f), (Math.PI / 3.0).toFloat())
        val explicitJawRot = Quat.fromAxisAngle(Vec3(0f, 1f, 0f), 0.35f)

        val classicAnim = KeyframeAnim(
            version = 1,
            subVersion = 0,
            basePriority = 4,
            duration = 1f,
            emoteName = "express_smile",
            loopInPoint = 0f,
            loopOutPoint = 1f,
            loop = true,
            easeInDuration = 0f,
            easeOutDuration = 0f,
            handPose = 3, // Fist
            joints = emptyList(),
        )
        // Explicit Bento track at equal priority (4) and lower sequenceId (1 < 10) must still win over synthesized metadata.
        val bentoAnim = KeyframeAnim(
            version = 1,
            subVersion = 0,
            basePriority = 4,
            duration = 1f,
            emoteName = "",
            loopInPoint = 0f,
            loopOutPoint = 1f,
            loop = true,
            easeInDuration = 0f,
            easeOutDuration = 0f,
            handPose = 0,
            joints = listOf(
                KeyframeAnim.JointTrack(
                    name = "mHandIndex1Left",
                    priority = 4,
                    rotations = listOf(KeyframeAnim.RotKey(0f, explicitFingerRot)),
                    positions = emptyList(),
                ),
                KeyframeAnim.JointTrack(
                    name = "mFaceJaw",
                    priority = 4,
                    rotations = listOf(KeyframeAnim.RotKey(0f, explicitJawRot)),
                    positions = emptyList(),
                ),
            ),
        )

        val resolve: (UUID) -> KeyframeAnim? = { id ->
            when (id) {
                classicId -> classicAnim
                bentoId -> bentoAnim
                else -> null
            }
        }

        val legacyPlayer = AnimationPlayer()
        val flatPlayer = AnimationPlayer()
        legacyPlayer.syncActiveSequenced(listOf(classicId to 10, bentoId to 1), nowSec = 0f)
        flatPlayer.syncActiveSequenced(listOf(classicId to 10, bentoId to 1), nowSec = 0f)

        val pose = legacyPlayer.evaluate(nowSec = 0.25f, resolve = resolve)
        val actualFinger = pose.rotations["mHandIndex1Left"]!!
        val actualJaw = pose.rotations["mFaceJaw"]!!
        val fingerDot = abs(
            actualFinger.x * explicitFingerRot.x +
                actualFinger.y * explicitFingerRot.y +
                actualFinger.z * explicitFingerRot.z +
                actualFinger.w * explicitFingerRot.w,
        )
        val jawDot = abs(
            actualJaw.x * explicitJawRot.x +
                actualJaw.y * explicitJawRot.y +
                actualJaw.z * explicitJawRot.z +
                actualJaw.w * explicitJawRot.w,
        )
        assertEquals("Explicit Bento finger keyframe must override synthesized handPose", 1f, fingerDot, 1e-4f)
        assertEquals("Explicit Bento face keyframe must override synthesized emoteName", 1f, jawDot, 1e-4f)
        // Untouched finger joint still gets the synthesized fist pose.
        assertNotNull(pose.rotations["mHandMiddle1Left"])

        val workspace = AvatarPoseWorkspace()
        AvatarRig.resetWorkspaceLocalRotationsToIdentity(workspace)
        assertTrue(flatPlayer.evaluateInto(0.25f, workspace, resolve))
        val f4 = AvatarRig.JOINT_INDEX.getValue("mHandIndex1Left") * 4
        val flatFingerDot = abs(
            workspace.localRot[f4] * explicitFingerRot.x +
                workspace.localRot[f4 + 1] * explicitFingerRot.y +
                workspace.localRot[f4 + 2] * explicitFingerRot.z +
                workspace.localRot[f4 + 3] * explicitFingerRot.w,
        )
        assertEquals("evaluateInto explicit Bento finger must override synthesized handPose", 1f, flatFingerDot, 1e-4f)
    }

    @Test
    fun stoppedLoopingClipPlaysOutroTailBeforeEaseOutAndClampsMalformedDurations() {
        val loopId = UUID.randomUUID()
        val rampKeys = listOf(
            KeyframeAnim.RotKey(0.0f, Quat.IDENTITY),
            KeyframeAnim.RotKey(4.0f, Quat.fromAxisAngle(Vec3(0f, 0f, 1f), (Math.PI / 2.0).toFloat())),
        )
        val loopWithOutro = KeyframeAnim(
            version = 1,
            subVersion = 0,
            basePriority = 4,
            duration = 4.0f,
            emoteName = "",
            loopInPoint = 1.0f,
            loopOutPoint = 3.0f,
            loop = true,
            easeInDuration = 0f,
            easeOutDuration = 0.5f,
            handPose = 0,
            joints = listOf(
                KeyframeAnim.JointTrack(
                    name = "mHead",
                    priority = 4,
                    rotations = rampKeys,
                    positions = emptyList(),
                ),
            ),
        )

        // Direct sampleTime check: stopping at sampleTime=1.5 advances monotonically through [3.0, 4.0].
        assertEquals(1.5f, loopWithOutro.sampleTime(5.5f), 1e-4f)
        assertEquals(3.0f, loopWithOutro.sampleTime(7.0f, stopSampleTimeSec = 1.5f, sinceStopSec = 1.5f), 1e-4f)
        assertEquals(3.5f, loopWithOutro.sampleTime(7.5f, stopSampleTimeSec = 1.5f, sinceStopSec = 2.0f), 1e-4f)
        assertEquals(4.0f, loopWithOutro.sampleTime(8.5f, stopSampleTimeSec = 1.5f, sinceStopSec = 3.0f), 1e-4f)

        val player = AnimationPlayer()
        player.syncActiveSequenced(listOf(loopId to 1), nowSec = 0f)
        // Evaluate while looping so assetResolved = true.
        val activeAtLoop = player.evaluate(nowSec = 5.5f) { loopWithOutro }
        assertTrue(activeAtLoop.hasActiveKeyframeTracks)

        // Stop at t = 5.5s (stopSampleTime = 1.5s; outro reaches duration = 4.0s at t = 8.0s; ease-out finishes at t = 8.5s).
        player.syncActiveSequenced(emptyList(), nowSec = 5.5f)
        val atLoopOut = player.evaluate(nowSec = 7.0f) { loopWithOutro }
        val atMidOutro = player.evaluate(nowSec = 7.5f) { loopWithOutro }
        val atEndOutro = player.evaluate(nowSec = 8.0f) { loopWithOutro }
        assertTrue(atLoopOut.hasActiveKeyframeTracks)
        assertTrue(atMidOutro.hasActiveKeyframeTracks)
        assertTrue(atEndOutro.hasActiveKeyframeTracks)
        // Rotation Z component increases monotonically from t=3.0 -> t=3.5 -> t=4.0 at full weight.
        assertTrue(atMidOutro.rotations["mHead"]!!.z > atLoopOut.rotations["mHead"]!!.z + 0.05f)
        assertTrue(atEndOutro.rotations["mHead"]!!.z > atMidOutro.rotations["mHead"]!!.z + 0.05f)
        assertEquals(1f, atEndOutro.jointWeights["mHead"] ?: 0f, 1e-4f)

        // Halfway through ease-out (t = 8.25s -> weight = 0.5).
        val midEaseOut = player.evaluate(nowSec = 8.25f) { loopWithOutro }
        assertEquals(0.5f, midEaseOut.jointWeights["mHead"] ?: 0f, 1e-3f)

        // Past ease-out (t = 8.55s -> expired and pruned).
        val finished = player.evaluate(nowSec = 8.55f) { loopWithOutro }
        assertFalse(finished.hasActiveKeyframeTracks)
        assertFalse(player.hasTracks())

        // Clip with loopOutPoint >= duration eases out immediately upon stop.
        val loopNoOutro = loopWithOutro.copy(loopOutPoint = 4.0f)
        val noOutroPlayer = AnimationPlayer()
        noOutroPlayer.syncActiveSequenced(listOf(loopId to 1), nowSec = 0f)
        assertTrue(noOutroPlayer.evaluate(nowSec = 2.0f) { loopNoOutro }.hasActiveKeyframeTracks)
        noOutroPlayer.syncActiveSequenced(emptyList(), nowSec = 2.0f)
        val immediateMidEase = noOutroPlayer.evaluate(nowSec = 2.25f) { loopNoOutro }
        assertEquals(0.5f, immediateMidEase.jointWeights["mHead"] ?: 0f, 1e-3f)
        assertFalse(noOutroPlayer.evaluate(nowSec = 2.55f) { loopNoOutro }.hasActiveKeyframeTracks)

        // Malformed asset with extreme duration and easeOutDuration is capped and expires cleanly.
        val malformed = loopWithOutro.copy(duration = 1_000_000f, loopOutPoint = 1.0f, easeOutDuration = 1_000_000f)
        val malformedPlayer = AnimationPlayer()
        malformedPlayer.syncActiveSequenced(listOf(loopId to 1), nowSec = 0f)
        assertTrue(malformedPlayer.evaluate(nowSec = 1.0f) { malformed }.hasActiveKeyframeTracks)
        malformedPlayer.syncActiveSequenced(emptyList(), nowSec = 1.0f)
        val cappedTotal = KeyframeAnim.MAX_SAFE_OUTRO_SEC * 2f + 1f
        assertFalse(
            "Malformed stopped looping clip must expire within capped outro+easeOut budget",
            malformedPlayer.evaluate(nowSec = 1.0f + cappedTotal) { malformed }.hasActiveKeyframeTracks,
        )
    }

    @Test
    fun localPreviewTrackDoesNotRestartOnUnrelatedServerUpdatesAndRestartsOnRetrigger() {
        val store = SceneStore()
        val avatarId = UUID.randomUUID()
        val standId = UUID.randomUUID()
        val blinkId = UUID.randomUUID()
        val previewId = UUID.randomUUID()

        val previewAnim = KeyframeAnim(
            version = 1,
            subVersion = 0,
            basePriority = 4,
            duration = 1.0f,
            emoteName = "",
            loopInPoint = 0f,
            loopOutPoint = 1.0f,
            loop = false,
            easeInDuration = 0f,
            easeOutDuration = 0f,
            handPose = 0,
            joints = listOf(
                KeyframeAnim.JointTrack(
                    name = "mHead",
                    priority = 4,
                    rotations = listOf(
                        KeyframeAnim.RotKey(0f, Quat.IDENTITY),
                        KeyframeAnim.RotKey(1.0f, Quat.fromAxisAngle(Vec3(0f, 0f, 1f), (Math.PI / 2.0).toFloat())),
                    ),
                    positions = emptyList(),
                ),
            ),
        )
        val resolve: (UUID) -> KeyframeAnim? = { if (it == previewId) previewAnim else null }

        store.applyAvatarAnimation(
            avatarId = avatarId,
            animations = listOf(standId),
            animationSequences = listOf(standId to 10),
        )
        store.setLocalPreviewAnimation(avatarId, previewId)

        val player = AnimationPlayer()
        player.syncActiveSequenced(store.avatarAppearance(avatarId)!!.animationSequences, nowSec = 0.0f)
        val at0 = player.evaluate(nowSec = 0.0f, resolve = resolve).rotations["mHead"]!!
        assertEquals(0f, at0.z, 1e-4f)

        // Unrelated server blink packet arrives at t = 0.5s with a higher server sequence ID (50).
        store.applyAvatarAnimation(
            avatarId = avatarId,
            animations = listOf(standId, blinkId),
            animationSequences = listOf(standId to 10, blinkId to 50),
        )
        player.syncActiveSequenced(store.avatarAppearance(avatarId)!!.animationSequences, nowSec = 0.5f)

        // At t = 0.6s, preview must be at elapsed = 0.6s (not restarted to 0.1s).
        val expectedAt06 = Quat.fromAxisAngle(Vec3(0f, 0f, 1f), (0.6 * Math.PI / 2.0).toFloat())
        val actualAt06 = player.evaluate(nowSec = 0.6f, resolve = resolve).rotations["mHead"]!!
        assertEquals("Preview must not reset on unrelated server packet", expectedAt06.z, actualAt06.z, 1e-3f)

        // Re-triggering preview explicitly at t = 0.7s must advance sequence ID and reset playback to t = 0.
        store.setLocalPreviewAnimation(avatarId, previewId)
        player.syncActiveSequenced(store.avatarAppearance(avatarId)!!.animationSequences, nowSec = 0.7f)
        val expectedAt01 = Quat.fromAxisAngle(Vec3(0f, 0f, 1f), (0.1 * Math.PI / 2.0).toFloat())
        val actualAfterRetrigger = player.evaluate(nowSec = 0.8f, resolve = resolve).rotations["mHead"]!!
        assertEquals("Explicit re-trigger must reset preview to t=0", expectedAt01.z, actualAfterRetrigger.z, 1e-3f)
    }
}
