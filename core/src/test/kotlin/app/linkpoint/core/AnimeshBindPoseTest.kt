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

    private fun handConstraint(
        targetVolume: String = "CHEST",
        targetOffset: Vec3 = Vec3(0.02f, 0f, 0.04f),
    ): KeyframeAnim.AnimConstraint = KeyframeAnim.AnimConstraint(
        chainLength = 2,
        constraintType = AnimConstraints.CONSTRAINT_TYPE_POINT,
        sourceVolume = "L_HAND",
        sourceOffset = Vec3(0.01f, 0.05f, 0f),
        targetVolume = targetVolume,
        targetOffset = targetOffset,
        targetDir = Vec3.ZERO,
        easeInStart = 0f,
        easeInStop = 0f,
        easeOutStart = 9f,
        easeOutStop = 10f,
    )

    private fun assertVec3Equals(expected: Vec3, actual: Vec3, label: String, eps: Float = 1e-4f) {
        assertEquals("$label.x", expected.x, actual.x, eps)
        assertEquals("$label.y", expected.y, actual.y, eps)
        assertEquals("$label.z", expected.z, actual.z, eps)
    }

    private fun dist(a: Vec3, b: Vec3): Float = (a - b).length()

    @Test
    fun workspaceAnimPriorityThreeConstraintAppliesOverSamePriorityKeyframes() {
        val joints = listOf(
            KeyframeAnim.JointTrack(
                name = "mShoulderLeft",
                priority = 3,
                rotations = listOf(KeyframeAnim.RotKey(0f, Quat.IDENTITY)),
                positions = emptyList(),
            ),
            KeyframeAnim.JointTrack(
                name = "mElbowLeft",
                priority = 3,
                rotations = listOf(KeyframeAnim.RotKey(0f, Quat.IDENTITY)),
                positions = emptyList(),
            ),
            KeyframeAnim.JointTrack(
                name = "mWristLeft",
                priority = 3,
                rotations = listOf(KeyframeAnim.RotKey(0f, Quat.IDENTITY)),
                positions = emptyList(),
            ),
        )
        val constraint = handConstraint()
        val constrainedClip = testAnim(
            basePriority = 3,
            duration = 10f,
            joints = joints,
            constraints = listOf(constraint),
        )
        val unconstrainedClip = testAnim(
            basePriority = 3,
            duration = 10f,
            joints = joints,
            constraints = emptyList(),
        )

        val constrainedId = UUID.randomUUID()
        val unconstrainedId = UUID.randomUUID()

        val unconstrainedPlayer = AnimationPlayer()
        val unconstrainedWs = AvatarPoseWorkspace()
        unconstrainedPlayer.syncActive(listOf(unconstrainedId), nowSec = 0f)
        AvatarRig.resetWorkspaceLocalRotationsToIdentity(unconstrainedWs)
        assertTrue(unconstrainedPlayer.evaluateInto(1f, unconstrainedWs) { if (it == unconstrainedId) unconstrainedClip else null })
        val unconstrainedPose = AvatarRig.computeAnimeshPoseInto(
            workspace = unconstrainedWs,
            useWorkspaceAnim = true,
        )

        val constrainedPlayer = AnimationPlayer()
        val constrainedWs = AvatarPoseWorkspace()
        constrainedPlayer.syncActive(listOf(constrainedId), nowSec = 0f)
        AvatarRig.resetWorkspaceLocalRotationsToIdentity(constrainedWs)
        assertTrue(constrainedPlayer.evaluateInto(1f, constrainedWs) { if (it == constrainedId) constrainedClip else null })
        val constrainedPose = AvatarRig.computeAnimeshPoseInto(
            workspace = constrainedWs,
            useWorkspaceAnim = true,
        )

        val chest = unconstrainedPose.jointPosition("CHEST")
        val beforeDist = dist(unconstrainedPose.jointPosition("L_HAND"), chest)
        val afterDist = dist(constrainedPose.jointPosition("L_HAND"), chest)
        assertTrue(
            "Priority-3 Animesh constraint must move L_HAND closer to CHEST: $beforeDist -> $afterDist",
            afterDist < beforeDist - 0.05f,
        )
        assertNotEquals(
            "Priority-3 Animesh constraint must move mWristLeft",
            unconstrainedPose.jointPosition("mWristLeft"),
            constrainedPose.jointPosition("mWristLeft"),
        )
    }

    @Test
    fun workspaceAnimConstraintsRespectPriorityAndSequenceIdTieBreaking() {
        val idChest = UUID.randomUUID()
        val idPelvis = UUID.randomUUID()

        val chestConstraint = handConstraint(
            targetVolume = "CHEST",
            targetOffset = Vec3(0.05f, 0.05f, 0.10f),
        )
        val pelvisConstraint = handConstraint(
            targetVolume = "PELVIS",
            targetOffset = Vec3(0.05f, 0.15f, -0.05f),
        )

        val diffPriorityAnims = mapOf(
            idChest to testAnim(basePriority = 4, duration = 10f, joints = emptyList(), constraints = listOf(chestConstraint)),
            idPelvis to testAnim(basePriority = 2, duration = 10f, joints = emptyList(), constraints = listOf(pelvisConstraint)),
        )
        fun evalDiffPriority(order: List<UUID>): Vec3 {
            val player = AnimationPlayer()
            val ws = AvatarPoseWorkspace()
            player.syncActive(order, nowSec = 0f)
            AvatarRig.resetWorkspaceLocalRotationsToIdentity(ws)
            val _ = player.evaluateInto(1f, ws) { diffPriorityAnims[it] }
            assertTrue("Expected workspace constraints to be populated", ws.animConstraints.isNotEmpty())
            return AvatarRig.computeAnimeshPoseInto(workspace = ws, useWorkspaceAnim = true).jointPosition("L_HAND")
        }

        val priOrderAB = evalDiffPriority(listOf(idChest, idPelvis))
        val priOrderBA = evalDiffPriority(listOf(idPelvis, idChest))
        val priWinnerOnly = evalDiffPriority(listOf(idChest))
        assertVec3Equals(priOrderAB, priOrderBA, "Animesh priority order invariance")
        assertVec3Equals(priWinnerOnly, priOrderAB, "Animesh higher-priority constraint wins")

        val equalPriorityAnims = mapOf(
            idChest to testAnim(basePriority = 3, duration = 10f, joints = emptyList(), constraints = listOf(chestConstraint)),
            idPelvis to testAnim(basePriority = 3, duration = 10f, joints = emptyList(), constraints = listOf(pelvisConstraint)),
        )
        fun evalSequenced(order: List<Pair<UUID, Int>>): Vec3 {
            val player = AnimationPlayer()
            val ws = AvatarPoseWorkspace()
            player.syncActiveSequenced(order, nowSec = 0f)
            AvatarRig.resetWorkspaceLocalRotationsToIdentity(ws)
            val _ = player.evaluateInto(1f, ws) { equalPriorityAnims[it] }
            assertTrue("Expected workspace constraints to be populated", ws.animConstraints.isNotEmpty())
            return AvatarRig.computeAnimeshPoseInto(workspace = ws, useWorkspaceAnim = true).jointPosition("L_HAND")
        }

        val seqOrderAB = evalSequenced(listOf(idChest to 20, idPelvis to 10))
        val seqOrderBA = evalSequenced(listOf(idPelvis to 10, idChest to 20))
        val seqWinnerOnly = evalSequenced(listOf(idChest to 20))
        assertVec3Equals(seqOrderAB, seqOrderBA, "Animesh sequenceId order invariance")
        assertVec3Equals(seqWinnerOnly, seqOrderAB, "Animesh newer sequenceId constraint wins")
    }

    @Test
    fun workspaceAnimConstraintScalesWithTrackEaseInWeight() {
        val animId = UUID.randomUUID()
        val constraint = handConstraint()
        val easedClip = testAnim(
            basePriority = 3,
            duration = 10f,
            easeIn = 1.0f,
            joints = emptyList(),
            constraints = listOf(constraint),
        )
        val restPose = AvatarRig.computeAnimeshPose()
        val restHand = restPose.jointPosition("L_HAND")
        val targetPos = restPose.jointPosition("CHEST") + constraint.targetOffset
        val restDistToTarget = dist(restHand, targetPos)

        val player = AnimationPlayer()
        val ws = AvatarPoseWorkspace()
        player.syncActive(listOf(animId), nowSec = 0f)

        val sampleTimes = listOf(0.0f, 0.25f, 0.5f, 0.75f, 1.0f)
        val distsToTarget = sampleTimes.map { t ->
            AvatarRig.resetWorkspaceLocalRotationsToIdentity(ws)
            val _ = player.evaluateInto(t, ws) { if (it == animId) easedClip else null }
            val pose = AvatarRig.computeAnimeshPoseInto(workspace = ws, useWorkspaceAnim = true)
            dist(pose.jointPosition("L_HAND"), targetPos)
        }

        assertEquals("At ease-in start (t=0, trackWeight=0), L_HAND stays at bind pose", restDistToTarget, distsToTarget.first(), 1e-4f)
        for (i in 1 until distsToTarget.size) {
            assertTrue(
                "Expected monotonic decrease in distance to target at step $i: ${distsToTarget[i - 1]} -> ${distsToTarget[i]} (all=$distsToTarget)",
                distsToTarget[i] < distsToTarget[i - 1],
            )
        }
        assertTrue(
            "At full ease-in (t=1), constraint must pull L_HAND noticeably closer to target: $restDistToTarget -> ${distsToTarget.last()}",
            distsToTarget.last() < restDistToTarget - 0.1f,
        )
    }

    @Test
    fun blendedPoseFallbackResetsStaleWorkspacePrioritiesAndClampsNonFiniteWeights() {
        val constraint = handConstraint()
        val restHand = AvatarRig.computeAnimeshPose().jointPosition("L_HAND")
        val chest = AvatarRig.computeAnimeshPose().jointPosition("CHEST")
        val restDist = dist(restHand, chest)

        val workspace = AvatarPoseWorkspace()
        // Dirty workspace with a priority-5 animation on the left arm chain.
        val highAnimId = UUID.randomUUID()
        val highAnim = testAnim(
            basePriority = 5,
            duration = 10f,
            joints = listOf(
                KeyframeAnim.JointTrack("mShoulderLeft", 5, listOf(KeyframeAnim.RotKey(0f, Quat.IDENTITY)), emptyList()),
                KeyframeAnim.JointTrack("mElbowLeft", 5, listOf(KeyframeAnim.RotKey(0f, Quat.IDENTITY)), emptyList()),
                KeyframeAnim.JointTrack("mWristLeft", 5, listOf(KeyframeAnim.RotKey(0f, Quat.IDENTITY)), emptyList()),
            ),
        )
        val player = AnimationPlayer()
        player.syncActive(listOf(highAnimId), nowSec = 0f)
        AvatarRig.resetWorkspaceLocalRotationsToIdentity(workspace)
        assertTrue(player.evaluateInto(1f, workspace) { if (it == highAnimId) highAnim else null })
        val _ = AvatarRig.computeAnimeshPoseInto(workspace = workspace, useWorkspaceAnim = true)

        // Reuse the same workspace on the BlendedPose fallback path with a priority-2 constraint and no jointPriorities.
        val fallbackConstrained = AvatarRig.computeAnimeshPoseInto(
            workspace = workspace,
            blendedPose = BlendedPose(
                constraints = listOf(
                    AnimConstraints.ConstraintApplication(constraint, sampleTimeSec = 1f, priority = 2),
                ),
            ),
            useWorkspaceAnim = false,
        )
        val fallbackDist = dist(fallbackConstrained.jointPosition("L_HAND"), chest)
        assertTrue(
            "Reused workspace must clear stale priority-5 joint ownership before BlendedPose constraints: $restDist -> $fallbackDist",
            fallbackDist < restDist - 0.05f,
        )

        // BlendedPose with explicit higher-priority full-weight joints must suppress the priority-2 constraint.
        val suppressed = AvatarRig.computeAnimeshPoseInto(
            workspace = workspace,
            blendedPose = BlendedPose(
                jointPriorities = mapOf(
                    "mShoulderLeft" to 4,
                    "mElbowLeft" to 4,
                    "mWristLeft" to 4,
                ),
                jointWeights = mapOf(
                    "mShoulderLeft" to 1f,
                    "mElbowLeft" to 1f,
                    "mWristLeft" to 1f,
                ),
                constraints = listOf(
                    AnimConstraints.ConstraintApplication(constraint, sampleTimeSec = 1f, priority = 2),
                ),
            ),
            useWorkspaceAnim = false,
        )
        assertVec3Equals(restHand, suppressed.jointPosition("L_HAND"), "higher-priority BlendedPose suppresses lower-priority constraint")

        // Non-finite joint weights in BlendedPose must clamp to 0f instead of corrupting or blocking the constraint.
        val nonFiniteWeights = AvatarRig.computeAnimeshPoseInto(
            workspace = workspace,
            blendedPose = BlendedPose(
                jointPriorities = mapOf(
                    "mShoulderLeft" to 4,
                    "mElbowLeft" to 4,
                    "mWristLeft" to 4,
                ),
                jointWeights = mapOf(
                    "mShoulderLeft" to Float.NaN,
                    "mElbowLeft" to Float.POSITIVE_INFINITY,
                    "mWristLeft" to Float.NEGATIVE_INFINITY,
                ),
                constraints = listOf(
                    AnimConstraints.ConstraintApplication(constraint, sampleTimeSec = 1f, priority = 2),
                ),
            ),
            useWorkspaceAnim = false,
        )
        val nonFiniteHand = nonFiniteWeights.jointPosition("L_HAND")
        assertTrue("Non-finite joint weights must produce finite hand coordinates", nonFiniteHand.x.isFinite() && nonFiniteHand.y.isFinite() && nonFiniteHand.z.isFinite())
        assertTrue(
            "Clamped non-finite weights (0f) must allow the priority-2 constraint to apply",
            dist(nonFiniteHand, chest) < restDist - 0.05f,
        )

        // Subsequent call with no constraints must reset constraintStateCount to 0.
        val _ = AvatarRig.computeAnimeshPoseInto(workspace = workspace)
        assertEquals(0, workspace.constraintStateCount)
    }
}
