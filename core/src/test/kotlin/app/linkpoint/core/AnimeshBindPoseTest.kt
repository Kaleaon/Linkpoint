package app.linkpoint.core

import app.linkpoint.core.scene.AnimConstraints
import app.linkpoint.core.scene.AnimationPlayer
import app.linkpoint.core.scene.AvatarMotionPose
import app.linkpoint.core.scene.AvatarPoseWorkspace
import app.linkpoint.core.scene.AvatarRig
import app.linkpoint.core.scene.BlendedPose
import app.linkpoint.core.scene.IndexedJointPosOverrides
import app.linkpoint.core.scene.KeyframeAnim
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.VisualParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import kotlin.math.abs

class AnimeshBindPoseTest {

    private fun assertQuatIdentity(q: Quat, label: String, eps: Float = 1e-5f) {
        val sign = if (q.w < 0f) -1f else 1f
        assertEquals("$label.x", 0f, q.x * sign, eps)
        assertEquals("$label.y", 0f, q.y * sign, eps)
        assertEquals("$label.z", 0f, q.z * sign, eps)
        assertEquals("$label.w", 1f, q.w * sign, eps)
    }

    private fun assertQuatEquals(expected: Quat, actual: Quat, label: String, eps: Float = 1e-5f) {
        val sign = if (expected.x * actual.x + expected.y * actual.y + expected.z * actual.z + expected.w * actual.w < 0f) -1f else 1f
        assertEquals("$label.x", expected.x, actual.x * sign, eps)
        assertEquals("$label.y", expected.y, actual.y * sign, eps)
        assertEquals("$label.z", expected.z, actual.z * sign, eps)
        assertEquals("$label.w", expected.w, actual.w * sign, eps)
    }

    private fun testAnim(
        basePriority: Int = 3,
        duration: Float = 2f,
        loop: Boolean = true,
        easeIn: Float = 0f,
        easeOut: Float = 0f,
        joints: List<KeyframeAnim.JointTrack>,
        constraints: List<KeyframeAnim.AnimConstraint> = emptyList(),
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
        joints = joints,
        constraints = constraints,
    )

    @Test
    fun computeAnimeshPoseIntoWithNoAnimationsProducesIdentityBindPose() {
        val workspace = AvatarPoseWorkspace()
        // Dirty workspace with a humanoid pose first to ensure computeAnimeshPoseInto clears all humanoid state.
        val morph = VisualParams.decode(VisualParams.defaultParams())
        val _ = AvatarRig.computePoseInto(
            workspace = workspace,
            avatarScaleZ = 2.4f,
            motion = AvatarMotionPose.STAND,
            phaseSeconds = 1.25f,
            shapeMorph = morph,
        )

        val pose = AvatarRig.computeAnimeshPoseInto(workspace)
        assertSame(workspace.pose, pose)
        assertEquals("Animesh heightScale must be 1f", 1f, pose.heightScale, 1e-6f)
        assertEquals("Animesh pelvisZ must be 0f", 0f, pose.pelvisZ, 1e-6f)
        assertTrue("Expected full skeleton joint list (>= 157)", AvatarRig.JOINTS.size >= 157)

        // Verify every joint has identity local rotation, identity world rotation, and unit world scale.
        for (i in AvatarRig.JOINTS.indices) {
            val joint = AvatarRig.JOINTS[i]
            val i4 = i * 4
            val localRot = Quat(
                workspace.localRot[i4],
                workspace.localRot[i4 + 1],
                workspace.localRot[i4 + 2],
                workspace.localRot[i4 + 3],
            )
            assertQuatIdentity(localRot, "localRot[${joint.name}]")
            assertQuatIdentity(pose.jointRotation(joint.name), "worldRot[${joint.name}]")

            val scale = pose.jointScale(joint.name)
            assertEquals("${joint.name}.scale.x", 1f, scale.x, 1e-6f)
            assertEquals("${joint.name}.scale.y", 1f, scale.y, 1e-6f)
            assertEquals("${joint.name}.scale.z", 1f, scale.z, 1e-6f)
        }

        // Pelvis stays at object-space origin (0, 0, 0) with no leg grounding shift.
        val pelvis = pose.jointPosition("mPelvis")
        assertEquals(0f, pelvis.x, 1e-6f)
        assertEquals(0f, pelvis.y, 1e-6f)
        assertEquals(0f, pelvis.z, 1e-6f)

        // Convenience wrapper matches computeAnimeshPoseInto.
        val convenience = AvatarRig.computeAnimeshPose()
        assertEquals(1f, convenience.heightScale, 1e-6f)
        assertEquals(0f, convenience.pelvisZ, 1e-6f)
        assertQuatIdentity(convenience.jointRotation("mShoulderLeft"), "convenience.mShoulderLeft")
        assertQuatIdentity(convenience.jointRotation("mTorso"), "convenience.mTorso")
    }

    @Test
    fun partialAnimTrackRotatesOnlyTargetedJointsAndKeepsUntargetedHumanoidJointsAtIdentity() {
        val targetRot = Quat.fromAxisAngle(Vec3(0f, 0f, 1f), 0.7f)
        val animId = UUID.randomUUID()
        val tailAnim = testAnim(
            easeIn = 0.5f,
            joints = listOf(
                KeyframeAnim.JointTrack(
                    name = "mTail1",
                    priority = 4,
                    rotations = listOf(
                        KeyframeAnim.RotKey(0f, targetRot),
                        KeyframeAnim.RotKey(2f, targetRot),
                    ),
                    positions = emptyList(),
                ),
            ),
        )
        val player = AnimationPlayer()
        val workspace = AvatarPoseWorkspace()
        player.syncActive(listOf(animId), nowSec = 0f)

        // Evaluate halfway through easeIn (t = 0.25s, weight = 0.5) so AnimationPlayer blends against workspace.localRot.
        AvatarRig.resetWorkspaceLocalRotationsToIdentity(workspace)
        val applied = player.evaluateInto(0.25f, workspace) { if (it == animId) tailAnim else null }
        assertTrue("Partial tail animation must apply to workspace", applied)

        val pose = AvatarRig.computeAnimeshPoseInto(
            workspace = workspace,
            useWorkspaceAnim = true,
        )

        // Targeted joint mTail1 must be rotated halfway between identity and targetRot (not identity).
        val expectedHalfRot = Quat.slerp(Quat.IDENTITY, targetRot, 0.5f)
        assertQuatEquals(expectedHalfRot, pose.jointRotation("mTail1"), "mTail1 half-eased rotation", eps = 1e-4f)
        assertTrue("mTail1 must rotate away from identity", abs(pose.jointRotation("mTail1").z) > 0.1f)

        // Untargeted upper-body joints must stay strictly at identity (no STAND breathing or arm drops).
        val untargeted = listOf("mShoulderLeft", "mShoulderRight", "mTorso", "mChest", "mHead")
        for (name in untargeted) {
            val idx = AvatarRig.JOINT_INDEX.getValue(name)
            val i4 = idx * 4
            val localRot = Quat(
                workspace.localRot[i4],
                workspace.localRot[i4 + 1],
                workspace.localRot[i4 + 2],
                workspace.localRot[i4 + 3],
            )
            assertQuatIdentity(localRot, "localRot[$name]")
            assertQuatIdentity(pose.jointRotation(name), "worldRot[$name]")
        }

        // Also verify blendedPose path when useWorkspaceAnim = false.
        val blendedOnly = AvatarRig.computeAnimeshPoseInto(
            workspace = AvatarPoseWorkspace(),
            blendedPose = BlendedPose(rotations = mapOf("mTail1" to targetRot)),
            useWorkspaceAnim = false,
        )
        assertQuatEquals(targetRot, blendedOnly.jointRotation("mTail1"), "blendedPose.mTail1")
        for (name in untargeted) {
            assertQuatIdentity(blendedOnly.jointRotation(name), "blendedPose.$name")
        }
    }

    @Test
    fun honorsIndexedJointPosOverridesAndAnimPelvisPositionWithoutGroundingOrScaleZ() {
        val customPelvisOverride = Vec3(0.05f, -0.02f, 0.15f)
        val customHeadOverride = Vec3(0.10f, 0.04f, 0.35f)
        val indexedOverrides = IndexedJointPosOverrides.fromMap(
            mapOf(
                "mPelvis" to customPelvisOverride,
                "mHead" to customHeadOverride,
            ),
        )
        val animPelvisDelta = Vec3(0.20f, 0.30f, 0.40f)
        val animId = UUID.randomUUID()
        val pelvisPosAnim = testAnim(
            joints = listOf(
                KeyframeAnim.JointTrack(
                    name = "mPelvis",
                    priority = 4,
                    rotations = emptyList(),
                    positions = listOf(
                        KeyframeAnim.PosKey(0f, animPelvisDelta),
                        KeyframeAnim.PosKey(2f, animPelvisDelta),
                    ),
                ),
            ),
        )

        val player = AnimationPlayer()
        val workspace = AvatarPoseWorkspace()
        player.syncActive(listOf(animId), nowSec = 0f)
        AvatarRig.resetWorkspaceLocalRotationsToIdentity(workspace)
        val applied = player.evaluateInto(0.5f, workspace) { if (it == animId) pelvisPosAnim else null }
        assertTrue(applied)

        val pose = AvatarRig.computeAnimeshPoseInto(
            workspace = workspace,
            indexedJointPosOverrides = indexedOverrides,
            useWorkspaceAnim = true,
        )

        assertEquals(0f, pose.pelvisZ, 1e-6f)
        assertEquals(1f, pose.heightScale, 1e-6f)

        // Pelvis position = customPelvisOverride + animPelvisDelta (pelvisZ is 0f, no leg grounding).
        val pelvisPos = pose.jointPosition("mPelvis")
        assertEquals(customPelvisOverride.x + animPelvisDelta.x, pelvisPos.x, 1e-5f)
        assertEquals(customPelvisOverride.y + animPelvisDelta.y, pelvisPos.y, 1e-5f)
        assertEquals(customPelvisOverride.z + animPelvisDelta.z, pelvisPos.z, 1e-5f)

        // Head position = mNeck world pos + customHeadOverride (all intermediate rest offsets unscaled at 1f).
        val neckPos = pose.jointPosition("mNeck")
        val headPos = pose.jointPosition("mHead")
        assertEquals(neckPos.x + customHeadOverride.x, headPos.x, 1e-5f)
        assertEquals(neckPos.y + customHeadOverride.y, headPos.y, 1e-5f)
        assertEquals(neckPos.z + customHeadOverride.z, headPos.z, 1e-5f)

        // Unoverridden torso offset matches exact unscaled REST_POS_FLAT relative to pelvis.
        val torsoRest = AvatarRig.JOINTS[AvatarRig.JOINT_INDEX.getValue("mTorso")].pos
        val torsoPos = pose.jointPosition("mTorso")
        assertEquals(pelvisPos.x + torsoRest.x, torsoPos.x, 1e-5f)
        assertEquals(pelvisPos.y + torsoRest.y, torsoPos.y, 1e-5f)
        assertEquals(pelvisPos.z + torsoRest.z, torsoPos.z, 1e-5f)
    }

    @Test
    fun computeAnimeshPoseIntoAppliesAnimConstraints() {
        val constraint = KeyframeAnim.AnimConstraint(
            chainLength = 2,
            constraintType = AnimConstraints.CONSTRAINT_TYPE_POINT,
            sourceVolume = "L_HAND",
            sourceOffset = Vec3(0.01f, 0.05f, 0f),
            targetVolume = "CHEST",
            targetOffset = Vec3(0.02f, 0f, 0.04f),
            targetDir = Vec3.ZERO,
            easeInStart = 0f,
            easeInStop = 0.5f,
            easeOutStart = 9f,
            easeOutStop = 10f,
        )
        val unconstrained = AvatarRig.computeAnimeshPose()
        val constrained = AvatarRig.computeAnimeshPose(
            blendedPose = BlendedPose(
                constraints = listOf(AnimConstraints.ConstraintApplication(constraint, sampleTimeSec = 1f)),
            ),
        )
        assertNotEquals(
            "Animesh .anim constraint must move the constrained wrist joint",
            unconstrained.jointPosition("mWristLeft"),
            constrained.jointPosition("mWristLeft"),
        )
    }
}
