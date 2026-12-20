package app.linkpoint.core

import app.linkpoint.core.scene.AnimConstraints
import app.linkpoint.core.scene.AnimDecoder
import app.linkpoint.core.scene.AnimationPlayer
import app.linkpoint.core.scene.AvatarMotionPose
import app.linkpoint.core.scene.AvatarPoseWorkspace
import app.linkpoint.core.scene.AvatarRig
import app.linkpoint.core.scene.BlendedPose
import app.linkpoint.core.scene.KeyframeAnim
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Pins `.anim` joint-constraint application — the Phase 1 open item (run 24):
 * `AnimConstraint` was parsed and carried on `KeyframeAnim` but had no
 * consumer. Semantics are Second Life's `LLKeyframeMotion::applyConstraint`
 * (`~/workspace/linkpoint-u31/llkeyframemotion.cpp`); the exact values below
 * are hand-computed from that source, not from the implementation.
 */
class AnimConstraintsTest {

    private fun constraint(
        chainLength: Int = 1,
        type: Int = AnimConstraints.CONSTRAINT_TYPE_POINT,
        sourceVolume: String = "B",
        sourceOffset: Vec3 = Vec3.ZERO,
        targetVolume: String = "R",
        targetOffset: Vec3 = Vec3.ZERO,
        easeInStart: Float = 0f,
        easeInStop: Float = 1f,
        easeOutStart: Float = 9f,
        easeOutStop: Float = 10f,
    ) = KeyframeAnim.AnimConstraint(
        chainLength = chainLength,
        constraintType = type,
        sourceVolume = sourceVolume,
        sourceOffset = sourceOffset,
        targetVolume = targetVolume,
        targetOffset = targetOffset,
        targetDir = Vec3.ZERO,
        easeInStart = easeInStart,
        easeInStop = easeInStop,
        easeOutStart = easeOutStart,
        easeOutStop = easeOutStop,
    )

    // A straight 3-joint chain on the X axis: R at the origin, A at x=1, B at x=2.
    private val chainJoints = listOf(
        AvatarRig.JointDef("R", null, Vec3.ZERO),
        AvatarRig.JointDef("A", "R", Vec3(1f, 0f, 0f)),
        AvatarRig.JointDef("B", "A", Vec3(1f, 0f, 0f)),
    )
    private val chainOffsets = Array(chainJoints.size) { chainJoints[it].pos }

    /** Minimal FK for the synthetic chain (no normalisation — the solver normalises its outputs). */
    private fun fk(
        joints: List<AvatarRig.JointDef>,
        offsets: Array<Vec3>,
        rotations: Map<String, Quat>,
        extraPositions: Map<String, Vec3> = emptyMap(),
    ): Pair<Array<Vec3>, Array<Quat>> {
        val idx = joints.withIndex().associate { it.value.name to it.index }
        val pos = Array(joints.size) { Vec3.ZERO }
        val rot = Array(joints.size) { Quat.IDENTITY }
        for ((i, j) in joints.withIndex()) {
            val lr = rotations[j.name] ?: Quat.IDENTITY
            val off = offsets[i] + (extraPositions[j.name] ?: Vec3.ZERO)
            val p = j.parent?.let { idx[it] }
            if (p == null) {
                pos[i] = off
                rot[i] = lr
            } else {
                pos[i] = pos[p] + rot[p].rotate(off)
                rot[i] = rot[p] * lr
            }
        }
        return pos to rot
    }

    private fun solve(
        joints: List<AvatarRig.JointDef>,
        offsets: Array<Vec3>,
        rotations: Map<String, Quat>,
        applications: List<AnimConstraints.ConstraintApplication>,
    ): AnimConstraints.SolvedConstraints {
        val (worldPos, worldRot) = fk(joints, offsets, rotations)
        return AnimConstraints.apply(joints, offsets, rotations, worldPos, worldRot, applications) { rots, extras ->
            fk(joints, offsets, rots, extras)
        }
    }

    private fun dist(a: Vec3, b: Vec3): Float = (a - b).length()

    @Test
    fun constraintWeightFollowsEaseWindows() {
        val c = constraint(easeInStart = 1f, easeInStop = 2f, easeOutStart = 8f, easeOutStop = 9f)
        assertEquals(0f, AnimConstraints.constraintWeight(c, 0.5f), 1e-6f)
        assertEquals(0.5f, AnimConstraints.constraintWeight(c, 1.5f), 1e-6f)
        assertEquals(1f, AnimConstraints.constraintWeight(c, 5f), 1e-6f)
        assertEquals(0.5f, AnimConstraints.constraintWeight(c, 8.5f), 1e-6f)
        assertEquals(0f, AnimConstraints.constraintWeight(c, 9.5f), 1e-6f)
    }

    @Test
    fun constraintWeightEaseOutStopZeroMatchesViewerQuirk() {
        // llkeyframemotion.cpp: `if (time > mEaseOutStopTime) return;` runs
        // before the weight formula's `easeOutStop == 0 ? 1 : ...` branch, so
        // a constraint with easeOutStop == 0 never applies for time > 0.
        val c = constraint(easeInStart = 0f, easeInStop = 0f, easeOutStart = 0f, easeOutStop = 0f)
        assertEquals(0f, AnimConstraints.constraintWeight(c, 0.5f), 1e-6f)
        assertEquals(1f, AnimConstraints.constraintWeight(c, 0f), 1e-6f)
    }

    @Test
    fun shortestArcQuarterTurnAboutZ() {
        val q = AnimConstraints.shortestArc(Vec3(1f, 0f, 0f), Vec3(0f, 1f, 0f))
        assertEquals(0.70710677f, q.z, 1e-5f)
        assertEquals(0.70710677f, q.w, 1e-5f)
        val mapped = q.rotate(Vec3(1f, 0f, 0f))
        assertEquals(0f, mapped.x, 1e-5f)
        assertEquals(1f, mapped.y, 1e-5f)
    }

    @Test
    fun shortestArcParallelAndOpposite() {
        assertEquals(Quat.IDENTITY, AnimConstraints.shortestArc(Vec3(1f, 0f, 0f), Vec3(2f, 0f, 0f)))
        val q = AnimConstraints.shortestArc(Vec3(1f, 0f, 0f), Vec3(-1f, 0f, 0f))
        val mapped = q.rotate(Vec3(1f, 0f, 0f))
        assertEquals(-1f, mapped.x, 1e-5f)
        assertEquals(0f, mapped.y, 1e-5f)
        assertEquals(0f, mapped.z, 1e-5f)
    }

    @Test
    fun chainConstraintRotatesRootAndPreservesEndOrientation() {
        // Source B at (2,0,0), target R + (0,2,0) = (0,2,0), chain length 1:
        // the chain is R (root) <- A (end joint, keeps world orientation).
        // The viewer's fixup rotates R by +90 deg about Z so A points at the
        // target; A then counter-rotates by -90 deg so its world orientation
        // is unchanged; B lands at (1,1,0), sqrt(2) from the target.
        val app = AnimConstraints.ConstraintApplication(
            constraint(easeInStart = 0f, easeInStop = 1f, easeOutStart = 9f, easeOutStop = 10f).copy(
                sourceVolume = "B",
                targetVolume = "R",
                targetOffset = Vec3(0f, 2f, 0f),
            ),
            sampleTimeSec = 5f,
        )
        val solved = solve(chainJoints, chainOffsets, emptyMap(), listOf(app))
        val rootRot = solved.rotations.getValue("R")
        assertEquals(0.70710677f, rootRot.z, 1e-4f)
        assertEquals(0.70710677f, rootRot.w, 1e-4f)
        val endRot = solved.rotations.getValue("A")
        assertEquals(-0.70710677f, endRot.z, 1e-4f)
        assertEquals(0.70710677f, endRot.w, 1e-4f)
        val (finalPos, finalRot) = fk(chainJoints, chainOffsets, solved.rotations, solved.positions)
        // A kept its world orientation (identity) despite the root turning.
        assertEquals(0f, finalRot[1].x, 1e-4f)
        assertEquals(0f, finalRot[1].y, 1e-4f)
        assertEquals(0f, finalRot[1].z, 1e-4f)
        assertEquals(1f, finalRot[1].w, 1e-4f)
        assertEquals(sqrt(2f), dist(finalPos[2], Vec3(0f, 2f, 0f)), 1e-3f)
        assertTrue(dist(finalPos[2], Vec3(0f, 2f, 0f)) < 2f)
    }

    @Test
    fun chainLengthZeroMovesSourceJointByExactDelta() {
        // Source A at (1,0,0), target B at (2,0,0): the positional delta is
        // (1,0,0) in A's parent (R) space, applied exactly at weight 1.
        val app = AnimConstraints.ConstraintApplication(
            constraint(chainLength = 0, sourceVolume = "A", targetVolume = "B"),
            sampleTimeSec = 5f,
        )
        val solved = solve(chainJoints, chainOffsets, emptyMap(), listOf(app))
        assertEquals(Vec3(1f, 0f, 0f), solved.positions.getValue("A"))
        assertTrue(solved.rotations.isEmpty())
    }

    @Test
    fun chainLengthZeroDeltaIsConvertedToParentSpace() {
        // R rotated +90 deg about Z: A sits at (0,1,0), B at (0,2,0), so the
        // world delta is (0,1,0) — in R's space that is (1,0,0).
        val rots = mapOf("R" to Quat(0f, 0f, 0.70710677f, 0.70710677f))
        val app = AnimConstraints.ConstraintApplication(
            constraint(chainLength = 0, sourceVolume = "A", targetVolume = "B"),
            sampleTimeSec = 5f,
        )
        val solved = solve(chainJoints, chainOffsets, rots, listOf(app))
        assertEquals(1f, solved.positions.getValue("A").x, 1e-4f)
        assertEquals(0f, solved.positions.getValue("A").y, 1e-4f)
        val (finalPos, _) = fk(chainJoints, chainOffsets, solved.rotations, solved.positions)
        assertEquals(0f, finalPos[1].x, 1e-4f)
        assertEquals(2f, finalPos[1].y, 1e-4f)
    }

    @Test
    fun unreachableTargetAppliesNothing() {
        // Target (0,10,0) is 10 m from the root; the chain is 3 m long, so
        // the viewer's reachability term kills the constraint.
        val app = AnimConstraints.ConstraintApplication(
            constraint(sourceVolume = "B", targetVolume = "R", targetOffset = Vec3(0f, 10f, 0f)),
            sampleTimeSec = 5f,
        )
        val solved = solve(chainJoints, chainOffsets, emptyMap(), listOf(app))
        assertTrue(solved.rotations.isEmpty())
        assertTrue(solved.positions.isEmpty())
    }

    @Test
    fun invalidConstraintsAreSkipped() {
        val apps = listOf(
            AnimConstraints.ConstraintApplication(constraint(sourceVolume = "NOPE"), 5f),
            AnimConstraints.ConstraintApplication(constraint(targetVolume = "NOPE"), 5f),
            AnimConstraints.ConstraintApplication(constraint(type = 2), 5f),
            AnimConstraints.ConstraintApplication(constraint(chainLength = 4), 5f),
            AnimConstraints.ConstraintApplication(constraint(targetVolume = "GROUND"), 5f),
            AnimConstraints.ConstraintApplication(constraint(easeInStart = 6f), 5f), // weight 0 at t=5
        )
        val solved = solve(chainJoints, chainOffsets, emptyMap(), apps)
        assertTrue(solved.rotations.isEmpty())
        assertTrue(solved.positions.isEmpty())
    }

    @Test
    fun decoderReadsOneConstraintRecord() {
        // Hand-build the constraint block the decoder expects after the joint
        // list: count (s32) + one 86-byte record, appended to an encoded anim.
        val base = KeyframeAnim(
            version = 1, subVersion = 0, basePriority = 4, duration = 10f,
            emoteName = "", loopInPoint = 0f, loopOutPoint = 10f, loop = false,
            easeInDuration = 0f, easeOutDuration = 0f, handPose = 0, joints = emptyList(),
        )
        val encoded = AnimDecoder.encode(base)
        val buf = ByteBuffer.allocate(encoded.size + 86).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(encoded, 0, encoded.size - 4) // everything except the trailing count
        buf.putInt(1)
        buf.put(2) // chain length
        buf.put(1) // PLANE
        val srcVol = ByteArray(16)
        "L_HAND".toByteArray(Charsets.UTF_8).copyInto(srcVol)
        buf.put(srcVol)
        buf.putFloat(0.01f)
        buf.putFloat(0.05f)
        buf.putFloat(0f) // source offset
        val tgtVol = ByteArray(16)
        "R_HAND".toByteArray(Charsets.UTF_8).copyInto(tgtVol)
        buf.put(tgtVol)
        buf.putFloat(0.01f)
        buf.putFloat(-0.05f)
        buf.putFloat(0f) // target offset
        buf.putFloat(0f)
        buf.putFloat(0f)
        buf.putFloat(1f) // target dir
        buf.putFloat(0f)
        buf.putFloat(1f)
        buf.putFloat(9f)
        buf.putFloat(10f) // ease windows
        val decoded = AnimDecoder.decode(buf.array())
        assertEquals(1, decoded.constraints.size)
        val c = decoded.constraints[0]
        assertEquals(2, c.chainLength)
        assertEquals(AnimConstraints.CONSTRAINT_TYPE_PLANE, c.constraintType)
        assertEquals("L_HAND", c.sourceVolume)
        assertEquals("R_HAND", c.targetVolume)
        assertEquals(0.01f, c.sourceOffset.x, 1e-6f)
        assertEquals(0.05f, c.sourceOffset.y, 1e-6f)
        assertEquals(-0.05f, c.targetOffset.y, 1e-6f)
        assertEquals(1f, c.easeInStop, 1e-6f)
        assertEquals(10f, c.easeOutStop, 1e-6f)
    }

    @Test
    fun playerCollectsLiveConstraintsWithSampleTime() {
        val anim = KeyframeAnim(
            version = 1, subVersion = 0, basePriority = 4, duration = 10f,
            emoteName = "", loopInPoint = 0f, loopOutPoint = 10f, loop = false,
            easeInDuration = 0f, easeOutDuration = 0f, handPose = 0,
            joints = emptyList(),
            constraints = listOf(constraint(sourceVolume = "L_HAND", targetVolume = "CHEST")),
        )
        val id = UUID.randomUUID()
        val player = AnimationPlayer()
        player.syncActive(listOf(id), 0f)
        val pose = player.evaluate(5f) { if (it == id) anim else null }
        assertEquals(1, pose.constraints.size)
        assertEquals(5f, pose.constraints[0].sampleTimeSec, 1e-6f)
        assertEquals("L_HAND", pose.constraints[0].constraint.sourceVolume)
    }

    @Test
    fun computePoseMovesConstrainedHandTowardTarget() {
        // End-to-end through the real rig: left hand constrained at the chest
        // (reachable: shoulder-to-chest ~0.18 m, chain ~0.55 m). The hand must
        // end closer to the chest than the unconstrained pose, deterministically.
        val c = constraint(
            chainLength = 2,
            sourceVolume = "L_HAND",
            targetVolume = "CHEST",
        )
        val withConstraint = AvatarRig.computePose(
            avatarScaleZ = AvatarRig.REST_HEIGHT,
            motion = AvatarMotionPose.STAND,
            blendedPose = BlendedPose(
                constraints = listOf(AnimConstraints.ConstraintApplication(c, 5f)),
            ),
        )
        val without = AvatarRig.computePose(
            avatarScaleZ = AvatarRig.REST_HEIGHT,
            motion = AvatarMotionPose.STAND,
        )
        val chest = without.jointPosition("CHEST")
        val before = dist(without.jointPosition("L_HAND"), chest)
        val after = dist(withConstraint.jointPosition("L_HAND"), chest)
        assertTrue("hand did not move toward chest: $before -> $after", after < before)
        val again = AvatarRig.computePose(
            avatarScaleZ = AvatarRig.REST_HEIGHT,
            motion = AvatarMotionPose.STAND,
            blendedPose = BlendedPose(
                constraints = listOf(AnimConstraints.ConstraintApplication(c, 5f)),
            ),
        )
        assertEquals(withConstraint.jointPosition("L_HAND"), again.jointPosition("L_HAND"))
        assertNotEquals(before, after, 0f)
    }

    private fun testClip(
        basePriority: Int,
        duration: Float = 10f,
        loop: Boolean = true,
        easeIn: Float = 0f,
        easeOut: Float = 0f,
        joints: List<KeyframeAnim.JointTrack> = emptyList(),
        constraints: List<KeyframeAnim.AnimConstraint> = emptyList(),
    ) = KeyframeAnim(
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

    private fun assertVec3Equals(expected: Vec3, actual: Vec3, label: String, eps: Float = 1e-4f) {
        assertEquals("$label.x", expected.x, actual.x, eps)
        assertEquals("$label.y", expected.y, actual.y, eps)
        assertEquals("$label.z", expected.z, actual.z, eps)
    }

    private fun assertQuatEquals(expected: Quat, actual: Quat, label: String, eps: Float = 1e-4f) {
        val dot = abs(
            expected.x * actual.x +
                expected.y * actual.y +
                expected.z * actual.z +
                expected.w * actual.w,
        )
        assertEquals("$label quaternion dot", 1f, dot, eps)
    }

    @Test
    fun priorityTwoConstraintIsSuppressedByPriorityFourKeyframeAnimation() {
        val lowId = UUID.randomUUID()
        val highId = UUID.randomUUID()

        val highShoulderRot = Quat.fromAxisAngle(Vec3(0f, 0f, 1f), 0.55f)
        val highElbowRot = Quat.fromAxisAngle(Vec3(0f, 1f, 0f), -0.45f)
        val highHipRot = Quat.fromAxisAngle(Vec3(0f, 1f, 0f), -1.2f)
        val highKneeRot = Quat.fromAxisAngle(Vec3(0f, 1f, 0f), 1.3f)

        val highKeyframeOnly = testClip(
            basePriority = 4,
            joints = listOf(
                KeyframeAnim.JointTrack("mShoulderLeft", 4, listOf(KeyframeAnim.RotKey(0f, highShoulderRot)), emptyList()),
                KeyframeAnim.JointTrack("mElbowLeft", 4, listOf(KeyframeAnim.RotKey(0f, highElbowRot)), emptyList()),
                KeyframeAnim.JointTrack("mWristLeft", 4, listOf(KeyframeAnim.RotKey(0f, Quat.IDENTITY)), emptyList()),
                KeyframeAnim.JointTrack("mHipLeft", 4, listOf(KeyframeAnim.RotKey(0f, highHipRot)), emptyList()),
                KeyframeAnim.JointTrack("mKneeLeft", 4, listOf(KeyframeAnim.RotKey(0f, highKneeRot)), emptyList()),
                KeyframeAnim.JointTrack("mAnkleLeft", 4, listOf(KeyframeAnim.RotKey(0f, Quat.IDENTITY)), emptyList()),
            ),
        )
        val lowConstrained = testClip(
            basePriority = 2,
            constraints = listOf(
                constraint(
                    chainLength = 2,
                    sourceVolume = "L_HAND",
                    targetVolume = "CHEST",
                    easeInStart = 0f,
                    easeInStop = 0f,
                    easeOutStart = 9f,
                    easeOutStop = 10f,
                ),
                constraint(
                    chainLength = 2,
                    sourceVolume = "L_FOOT",
                    targetVolume = "PELVIS",
                    easeInStart = 0f,
                    easeInStop = 0f,
                    easeOutStart = 9f,
                    easeOutStop = 10f,
                ),
            ),
        )
        val anims = mapOf(lowId to lowConstrained, highId to highKeyframeOnly)

        // Baseline: priority-4 keyframe-only animation alone.
        val baselinePlayer = AnimationPlayer()
        baselinePlayer.syncActive(listOf(highId), 0f)
        val baselineWs = AvatarPoseWorkspace()
        AvatarRig.writeProceduralLocalRotationsInto(baselineWs, AvatarMotionPose.STAND, 2f)
        val _ = baselinePlayer.evaluateInto(2f, baselineWs) { anims[it] }
        val baselinePose = AvatarRig.computePoseInto(
            workspace = baselineWs,
            avatarScaleZ = AvatarRig.REST_HEIGHT,
            motion = AvatarMotionPose.STAND,
            phaseSeconds = 2f,
            useWorkspaceAnim = true,
        )

        // Concurrent: priority-2 constrained + priority-4 keyframe-only (workspace path).
        val flatPlayer = AnimationPlayer()
        flatPlayer.syncActive(listOf(lowId, highId), 0f)
        val flatWs = AvatarPoseWorkspace()
        AvatarRig.writeProceduralLocalRotationsInto(flatWs, AvatarMotionPose.STAND, 2f)
        val _ = flatPlayer.evaluateInto(2f, flatWs) { anims[it] }
        val flatPose = AvatarRig.computePoseInto(
            workspace = flatWs,
            avatarScaleZ = AvatarRig.REST_HEIGHT,
            motion = AvatarMotionPose.STAND,
            phaseSeconds = 2f,
            useWorkspaceAnim = true,
        )

        // Concurrent: legacy evaluate + computePose path.
        val legacyPlayer = AnimationPlayer()
        legacyPlayer.syncActive(listOf(lowId, highId), 0f)
        val procedural = AvatarRig.proceduralLocalRotations(AvatarMotionPose.STAND, 2f)
        val blended = legacyPlayer.evaluate(2f, baseRotations = procedural) { anims[it] }
        val legacyPose = AvatarRig.computePose(
            avatarScaleZ = AvatarRig.REST_HEIGHT,
            motion = AvatarMotionPose.STAND,
            phaseSeconds = 2f,
            blendedPose = blended,
        )

        for (joint in listOf("mShoulderLeft", "mElbowLeft", "mWristLeft", "L_HAND", "mHipLeft", "mKneeLeft", "mAnkleLeft", "L_FOOT")) {
            assertVec3Equals(baselinePose.jointPosition(joint), flatPose.jointPosition(joint), "flat $joint pos")
            assertQuatEquals(baselinePose.jointRotation(joint), flatPose.jointRotation(joint), "flat $joint rot")
            assertVec3Equals(baselinePose.jointPosition(joint), legacyPose.jointPosition(joint), "legacy $joint pos")
            assertQuatEquals(baselinePose.jointRotation(joint), legacyPose.jointRotation(joint), "legacy $joint rot")
        }
    }

    @Test
    fun lowerPriorityConstraintScalesSmoothlyAsHigherPriorityKeyframeEasesIn() {
        val lowId = UUID.randomUUID()
        val highId = UUID.randomUUID()

        val lowConstrained = testClip(
            basePriority = 2,
            joints = listOf(
                KeyframeAnim.JointTrack("mShoulderLeft", 2, listOf(KeyframeAnim.RotKey(0f, Quat.IDENTITY)), emptyList()),
                KeyframeAnim.JointTrack("mElbowLeft", 2, listOf(KeyframeAnim.RotKey(0f, Quat.IDENTITY)), emptyList()),
                KeyframeAnim.JointTrack("mWristLeft", 2, listOf(KeyframeAnim.RotKey(0f, Quat.IDENTITY)), emptyList()),
            ),
            constraints = listOf(
                constraint(
                    chainLength = 2,
                    sourceVolume = "L_HAND",
                    targetVolume = "CHEST",
                    easeInStart = 0f,
                    easeInStop = 0f,
                    easeOutStart = 9f,
                    easeOutStop = 10f,
                ),
            ),
        )
        // High-priority animation holds the same keyframe pose as lowConstrained, so any difference
        // in L_HAND position during ease-in comes purely from scaling the priority-2 IK constraint.
        val highKeyframe = testClip(
            basePriority = 4,
            easeIn = 1.0f,
            easeOut = 1.0f,
            joints = listOf(
                KeyframeAnim.JointTrack("mShoulderLeft", 4, listOf(KeyframeAnim.RotKey(0f, Quat.IDENTITY)), emptyList()),
                KeyframeAnim.JointTrack("mElbowLeft", 4, listOf(KeyframeAnim.RotKey(0f, Quat.IDENTITY)), emptyList()),
                KeyframeAnim.JointTrack("mWristLeft", 4, listOf(KeyframeAnim.RotKey(0f, Quat.IDENTITY)), emptyList()),
            ),
        )
        val anims = mapOf(lowId to lowConstrained, highId to highKeyframe)

        val unconstrainedPose = AvatarRig.computePose(
            avatarScaleZ = AvatarRig.REST_HEIGHT,
            motion = AvatarMotionPose.STAND,
            blendedPose = BlendedPose(
                rotations = mapOf(
                    "mShoulderLeft" to Quat.IDENTITY,
                    "mElbowLeft" to Quat.IDENTITY,
                    "mWristLeft" to Quat.IDENTITY,
                ),
            ),
        )
        val restHand = unconstrainedPose.jointPosition("L_HAND")

        val player = AnimationPlayer()
        val ws = AvatarPoseWorkspace()
        // Low-priority constrained animation starts at t = 0.
        player.syncActive(listOf(lowId), 0f)
        AvatarRig.writeProceduralLocalRotationsInto(ws, AvatarMotionPose.STAND, 0f)
        val _ = player.evaluateInto(0f, ws) { anims[it] }
        val fullConstraintHand = AvatarRig.computePoseInto(
            workspace = ws,
            avatarScaleZ = AvatarRig.REST_HEIGHT,
            motion = AvatarMotionPose.STAND,
            phaseSeconds = 0f,
            useWorkspaceAnim = true,
        ).jointPosition("L_HAND")
        val fullDisp = dist(fullConstraintHand, restHand)
        assertTrue("Full constraint must displace L_HAND noticeably: $fullDisp", fullDisp > 0.05f)

        // Start priority-4 keyframe animation at t = 1.0 with easeIn = 1.0s.
        player.syncActive(listOf(lowId, highId), 1.0f)
        val sampleTimes = listOf(1.0f, 1.25f, 1.5f, 1.75f, 2.0f)
        val displacements = sampleTimes.map { t ->
            AvatarRig.writeProceduralLocalRotationsInto(ws, AvatarMotionPose.STAND, 0f)
            val _ = player.evaluateInto(t, ws) { anims[it] }
            val pose = AvatarRig.computePoseInto(
                workspace = ws,
                avatarScaleZ = AvatarRig.REST_HEIGHT,
                motion = AvatarMotionPose.STAND,
                phaseSeconds = 0f,
                useWorkspaceAnim = true,
            )
            dist(pose.jointPosition("L_HAND"), restHand)
        }

        // Displacement must decrease monotonically from full influence to zero without popping.
        assertEquals("At ease-in start (w=0), constraint stays at full influence", fullDisp, displacements.first(), 1e-4f)
        for (i in 1 until displacements.size) {
            assertTrue(
                "Expected monotonic decrease at step $i: ${displacements[i - 1]} -> ${displacements[i]} (all=$displacements)",
                displacements[i] < displacements[i - 1],
            )
        }
        assertEquals("At full ease-in (w=1), priority-2 constraint is suppressed", 0f, displacements.last(), 1e-4f)
    }

    @Test
    fun stoppingConstrainedAnimationDecreasesIkInfluenceMonotonicallyOverEaseOut() {
        val id = UUID.randomUUID()
        val constrained = testClip(
            basePriority = 3,
            easeIn = 0f,
            easeOut = 1.0f,
            constraints = listOf(
                constraint(
                    chainLength = 2,
                    sourceVolume = "L_HAND",
                    targetVolume = "CHEST",
                    easeInStart = 0f,
                    easeInStop = 0f,
                    easeOutStart = 9f,
                    easeOutStop = 10f,
                ),
            ),
        )
        val restHand = AvatarRig.computePose(
            avatarScaleZ = AvatarRig.REST_HEIGHT,
            motion = AvatarMotionPose.STAND,
            phaseSeconds = 0f,
        ).jointPosition("L_HAND")

        val player = AnimationPlayer()
        val ws = AvatarPoseWorkspace()
        player.syncActive(listOf(id), 0f)

        // Resolve clip while active at t = 1.0.
        AvatarRig.writeProceduralLocalRotationsInto(ws, AvatarMotionPose.STAND, 0f)
        val _ = player.evaluateInto(1.0f, ws) { if (it == id) constrained else null }
        val activeDisp = dist(
            AvatarRig.computePoseInto(
                workspace = ws,
                avatarScaleZ = AvatarRig.REST_HEIGHT,
                motion = AvatarMotionPose.STAND,
                phaseSeconds = 0f,
                useWorkspaceAnim = true,
            ).jointPosition("L_HAND"),
            restHand,
        )
        assertTrue("Active constraint must displace L_HAND: $activeDisp", activeDisp > 0.05f)

        // Stop the track at t = 2.0 (easeOutDuration = 1.0 -> prunes at t = 3.0).
        player.syncActive(emptyList(), 2.0f)
        val sampleTimes = listOf(2.0f, 2.25f, 2.5f, 2.75f, 2.95f, 3.05f)
        val displacements = sampleTimes.map { t ->
            AvatarRig.writeProceduralLocalRotationsInto(ws, AvatarMotionPose.STAND, 0f)
            val _ = player.evaluateInto(t, ws) { if (it == id) constrained else null }
            dist(
                AvatarRig.computePoseInto(
                    workspace = ws,
                    avatarScaleZ = AvatarRig.REST_HEIGHT,
                    motion = AvatarMotionPose.STAND,
                    phaseSeconds = 0f,
                    useWorkspaceAnim = true,
                ).jointPosition("L_HAND"),
                restHand,
            )
        }

        for (i in 1 until displacements.size) {
            assertTrue(
                "Expected monotonic ease-out decrease at step $i: ${displacements[i - 1]} -> ${displacements[i]} (all=$displacements)",
                displacements[i] < displacements[i - 1],
            )
        }
        assertTrue("Near end of ease-out, displacement should be tiny: ${displacements[4]}", displacements[4] < activeDisp * 0.2f)
        assertEquals("After ease-out completes, track is pruned and hand returns to rest", 0f, displacements.last(), 1e-4f)
    }

    @Test
    fun competingConstraintsProduceIdenticalPosesRegardlessOfInsertionOrder() {
        val idChest = UUID.randomUUID()
        val idPelvis = UUID.randomUUID()

        val chestConstraint = constraint(
            chainLength = 2,
            sourceVolume = "L_HAND",
            targetVolume = "CHEST",
            targetOffset = Vec3(0.05f, 0.05f, 0.10f),
            easeInStart = 0f,
            easeInStop = 0f,
            easeOutStart = 9f,
            easeOutStop = 10f,
        )
        val pelvisConstraint = constraint(
            chainLength = 2,
            sourceVolume = "L_HAND",
            targetVolume = "PELVIS",
            targetOffset = Vec3(0.05f, 0.15f, -0.05f),
            easeInStart = 0f,
            easeInStop = 0f,
            easeOutStart = 9f,
            easeOutStop = 10f,
        )

        // 1. Different priorities via syncActive: priority 4 must win over priority 2 in both orders.
        val diffAnims = mapOf(
            idChest to testClip(basePriority = 4, constraints = listOf(chestConstraint)),
            idPelvis to testClip(basePriority = 2, constraints = listOf(pelvisConstraint)),
        )
        fun evalSyncActive(order: List<UUID>): Vec3 {
            val player = AnimationPlayer()
            val ws = AvatarPoseWorkspace()
            player.syncActive(order, 0f)
            AvatarRig.writeProceduralLocalRotationsInto(ws, AvatarMotionPose.STAND, 1f)
            val _ = player.evaluateInto(1f, ws) { diffAnims[it] }
            return AvatarRig.computePoseInto(
                workspace = ws,
                avatarScaleZ = AvatarRig.REST_HEIGHT,
                motion = AvatarMotionPose.STAND,
                phaseSeconds = 1f,
                useWorkspaceAnim = true,
            ).jointPosition("L_HAND")
        }
        val orderAB = evalSyncActive(listOf(idChest, idPelvis))
        val orderBA = evalSyncActive(listOf(idPelvis, idChest))
        val winnerOnly = evalSyncActive(listOf(idChest))
        assertVec3Equals(orderAB, orderBA, "syncActive order invariance")
        assertVec3Equals(winnerOnly, orderAB, "priority-4 constraint controls chain")

        // 2. Equal priority with different sequenceIds via syncActiveSequenced: newer sequenceId wins.
        val equalAnims = mapOf(
            idChest to testClip(basePriority = 3, constraints = listOf(chestConstraint)),
            idPelvis to testClip(basePriority = 3, constraints = listOf(pelvisConstraint)),
        )
        fun evalSequenced(order: List<Pair<UUID, Int>>): Vec3 {
            val player = AnimationPlayer()
            val ws = AvatarPoseWorkspace()
            player.syncActiveSequenced(order, 0f)
            AvatarRig.writeProceduralLocalRotationsInto(ws, AvatarMotionPose.STAND, 1f)
            val _ = player.evaluateInto(1f, ws) { equalAnims[it] }
            return AvatarRig.computePoseInto(
                workspace = ws,
                avatarScaleZ = AvatarRig.REST_HEIGHT,
                motion = AvatarMotionPose.STAND,
                phaseSeconds = 1f,
                useWorkspaceAnim = true,
            ).jointPosition("L_HAND")
        }
        val seqOrderAB = evalSequenced(listOf(idChest to 20, idPelvis to 10))
        val seqOrderBA = evalSequenced(listOf(idPelvis to 10, idChest to 20))
        val seqWinnerOnly = evalSequenced(listOf(idChest to 20))
        assertVec3Equals(seqOrderAB, seqOrderBA, "syncActiveSequenced order invariance")
        assertVec3Equals(seqWinnerOnly, seqOrderAB, "newer sequenceId constraint controls chain")
    }

    @Test
    fun applyAndApplyInPlaceMatchForPrioritizedAndWeightedConstraints() {
        val idHigh = UUID.randomUUID()
        val idLow = UUID.randomUUID()

        val highAnim = testClip(
            basePriority = 4,
            easeIn = 1.0f,
            joints = listOf(
                KeyframeAnim.JointTrack(
                    name = "mElbowLeft",
                    priority = 4,
                    rotations = listOf(KeyframeAnim.RotKey(0f, Quat.fromAxisAngle(Vec3(0f, 1f, 0f), -0.35f))),
                    positions = emptyList(),
                ),
            ),
            constraints = listOf(
                constraint(
                    chainLength = 2,
                    sourceVolume = "R_HAND",
                    targetVolume = "CHEST",
                    targetOffset = Vec3(0.02f, -0.02f, 0.04f),
                    easeInStart = 0f,
                    easeInStop = 0f,
                    easeOutStart = 9f,
                    easeOutStop = 10f,
                ),
            ),
        )
        val lowAnim = testClip(
            basePriority = 2,
            easeIn = 0.5f,
            constraints = listOf(
                constraint(
                    chainLength = 2,
                    sourceVolume = "L_HAND",
                    targetVolume = "CHEST",
                    targetOffset = Vec3(0.02f, 0.02f, 0.04f),
                    easeInStart = 0f,
                    easeInStop = 0f,
                    easeOutStart = 9f,
                    easeOutStop = 10f,
                ),
                constraint(
                    chainLength = 2,
                    sourceVolume = "R_HAND",
                    targetVolume = "PELVIS",
                    easeInStart = 0f,
                    easeInStop = 0f,
                    easeOutStart = 9f,
                    easeOutStop = 10f,
                ),
                constraint(
                    chainLength = 0,
                    sourceVolume = "mPelvis",
                    targetVolume = "CHEST",
                    easeInStart = 0f,
                    easeInStop = 0f,
                    easeOutStart = 9f,
                    easeOutStop = 10f,
                ),
            ),
        )
        val anims = mapOf(idHigh to highAnim, idLow to lowAnim)
        val resolve: (UUID) -> KeyframeAnim? = { anims[it] }

        // Evaluate at t = 0.4s: idHigh is at weight 0.4 (partial claim), idLow is at weight 0.8.
        val nowSec = 0.4f
        val legacyPlayer = AnimationPlayer()
        val flatPlayer = AnimationPlayer()
        legacyPlayer.syncActiveSequenced(listOf(idLow to 1, idHigh to 2), 0f)
        flatPlayer.syncActiveSequenced(listOf(idLow to 1, idHigh to 2), 0f)

        val procedural = AvatarRig.proceduralLocalRotations(AvatarMotionPose.STAND, nowSec)
        val blended = legacyPlayer.evaluate(nowSec, baseRotations = procedural, resolve = resolve)

        // Reference path: evaluate + AnimConstraints.apply directly.
        val baseWs = AvatarPoseWorkspace()
        val _ = AvatarRig.computePoseInto(
            workspace = baseWs,
            avatarScaleZ = AvatarRig.REST_HEIGHT,
            motion = AvatarMotionPose.STAND,
            phaseSeconds = nowSec,
            blendedPose = blended.copy(constraints = emptyList()),
        )
        val localOffsets = Array(AvatarRig.JOINTS.size) { i ->
            Vec3(baseWs.localOffsets[i * 3], baseWs.localOffsets[i * 3 + 1], baseWs.localOffsets[i * 3 + 2])
        }
        val baseLocalRots = HashMap<String, Quat>(AvatarRig.JOINTS.size)
        val worldPos = Array(AvatarRig.JOINTS.size) { i ->
            Vec3(baseWs.worldPos[i * 3], baseWs.worldPos[i * 3 + 1], baseWs.worldPos[i * 3 + 2])
        }
        val worldRot = Array(AvatarRig.JOINTS.size) { i ->
            val q = Quat(baseWs.localRot[i * 4], baseWs.localRot[i * 4 + 1], baseWs.localRot[i * 4 + 2], baseWs.localRot[i * 4 + 3])
            baseLocalRots[AvatarRig.JOINTS[i].name] = q
            Quat(baseWs.worldRot[i * 4], baseWs.worldRot[i * 4 + 1], baseWs.worldRot[i * 4 + 2], baseWs.worldRot[i * 4 + 3])
        }
        val pelvisZ = baseWs.pose.pelvisZ
        fun rigFk(rots: Map<String, Quat>, extras: Map<String, Vec3>): Pair<Array<Vec3>, Array<Quat>> {
            val pos = Array(AvatarRig.JOINTS.size) { Vec3.ZERO }
            val rot = Array(AvatarRig.JOINTS.size) { Quat.IDENTITY }
            for ((i, j) in AvatarRig.JOINTS.withIndex()) {
                val lr = rots[j.name] ?: Quat.IDENTITY
                val extra = extras[j.name] ?: Vec3.ZERO
                val off = localOffsets[i] + extra
                val p = AvatarRig.PARENT_INDEX[i]
                if (p < 0) {
                    pos[i] = Vec3(off.x, off.y, pelvisZ + off.z)
                    rot[i] = lr
                } else {
                    pos[i] = pos[p] + rot[p].rotate(off)
                    rot[i] = rot[p] * lr
                }
            }
            return pos to rot
        }
        val solved = AnimConstraints.apply(
            joints = AvatarRig.JOINTS,
            localOffsets = localOffsets,
            localRotations = baseLocalRots,
            worldPositions = worldPos,
            worldRotations = worldRot,
            applications = blended.constraints,
            jointPriorities = blended.jointPriorities,
            jointWeights = blended.jointWeights,
            forwardKinematics = ::rigFk,
        )
        val (refWorldPos, refWorldRot) = rigFk(solved.rotations, solved.positions)

        // Zero-allocation hot path: evaluateInto + computePoseInto(useWorkspaceAnim = true).
        val hotWs = AvatarPoseWorkspace()
        AvatarRig.writeProceduralLocalRotationsInto(hotWs, AvatarMotionPose.STAND, nowSec)
        val _ = flatPlayer.evaluateInto(nowSec, hotWs, resolve)
        val hotPose = AvatarRig.computePoseInto(
            workspace = hotWs,
            avatarScaleZ = AvatarRig.REST_HEIGHT,
            motion = AvatarMotionPose.STAND,
            phaseSeconds = nowSec,
            useWorkspaceAnim = true,
        )

        for ((i, j) in AvatarRig.JOINTS.withIndex()) {
            assertVec3Equals(refWorldPos[i], hotPose.jointPosition(j.name), "parity pos ${j.name}", eps = 1e-4f)
            assertQuatEquals(refWorldRot[i], hotPose.jointRotation(j.name), "parity rot ${j.name}", eps = 1e-4f)
        }
    }

    @Test
    fun chainLengthZeroConstraintRespectsHigherPriorityOwnershipAndTrackWeight() {
        val app = AnimConstraints.ConstraintApplication(
            constraint = constraint(chainLength = 0, sourceVolume = "A", targetVolume = "B"),
            sampleTimeSec = 5f,
            priority = 2,
            sequenceId = 1,
            trackWeight = 0.8f,
        )
        val (worldPos, worldRot) = fk(chainJoints, chainOffsets, emptyMap())

        // No higher-priority claim: scales by trackWeight (0.8).
        val unclamped = AnimConstraints.apply(
            joints = chainJoints,
            localOffsets = chainOffsets,
            localRotations = emptyMap(),
            worldPositions = worldPos,
            worldRotations = worldRot,
            applications = listOf(app),
        ) { rots, extras -> fk(chainJoints, chainOffsets, rots, extras) }
        assertEquals(0.8f, unclamped.positions.getValue("A").x, 1e-5f)

        // Partial higher-priority claim (0.6 -> leftover 0.4): capped at 0.4.
        val partial = AnimConstraints.apply(
            joints = chainJoints,
            localOffsets = chainOffsets,
            localRotations = emptyMap(),
            worldPositions = worldPos,
            worldRotations = worldRot,
            applications = listOf(app),
            jointPriorities = mapOf("A" to 4),
            jointWeights = mapOf("A" to 0.6f),
        ) { rots, extras -> fk(chainJoints, chainOffsets, rots, extras) }
        assertEquals(0.4f, partial.positions.getValue("A").x, 1e-5f)

        // Full higher-priority claim (1.0): suppressed completely.
        val suppressed = AnimConstraints.apply(
            joints = chainJoints,
            localOffsets = chainOffsets,
            localRotations = emptyMap(),
            worldPositions = worldPos,
            worldRotations = worldRot,
            applications = listOf(app),
            jointPriorities = mapOf("A" to 4),
            jointWeights = mapOf("A" to 1.0f),
        ) { rots, extras -> fk(chainJoints, chainOffsets, rots, extras) }
        assertTrue("Suppressed chainLength=0 constraint must not move joint A", suppressed.positions.isEmpty())
    }

    @Test
    fun nonCommuting3dChainAlignsLimbAndPreservesEndOrientation() {
        // 4-joint chain G -> P -> A -> B where B is co-located with A (volume on end joint A).
        // Non-commuting 3D rotations on G, P, and A ensure parentRot, curRot, and fixup do not commute.
        val joints = listOf(
            AvatarRig.JointDef("G", null, Vec3.ZERO),
            AvatarRig.JointDef("P", "G", Vec3(0.5f, 0f, 0f)),
            AvatarRig.JointDef("A", "P", Vec3(1f, 0f, 0f)),
            AvatarRig.JointDef("B", "A", Vec3.ZERO),
        )
        val offsets = Array(joints.size) { joints[it].pos }
        val initialRots = mapOf(
            "G" to Quat.fromAxisAngle(Vec3(1f, 0f, 0f), 0.7f),
            "P" to Quat.fromAxisAngle(Vec3(0f, 1f, 0f), 0.9f),
            "A" to Quat.fromAxisAngle(Vec3(0f, 0f, 1f), -0.6f),
        )
        val (beforePos, beforeRot) = fk(joints, offsets, initialRots)
        val endWorldRotBefore = beforeRot[2] // A

        val targetOffset = Vec3(0.2f, 0.7f, 0.6f)
        val app = AnimConstraints.ConstraintApplication(
            constraint(
                chainLength = 1,
                sourceVolume = "B",
                targetVolume = "P",
                targetOffset = targetOffset,
            ),
            sampleTimeSec = 5f,
        )
        val solved = solve(joints, offsets, initialRots, listOf(app))
        val (finalPos, finalRot) = fk(joints, offsets, solved.rotations, solved.positions)

        // End joint A must preserve its pre-solve world orientation despite P rotating in 3D.
        assertQuatEquals(endWorldRotBefore, finalRot[2], "end joint A world orientation")

        // Limb P -> B must align with the target direction from P to targetPos.
        val targetPos = beforePos[1] + beforeRot[1].rotate(targetOffset)
        val expectedDir = (targetPos - finalPos[1]).normalized()
        val actualDir = (finalPos[3] - finalPos[1]).normalized()
        assertEquals("limb alignment dot", 1f, expectedDir.dot(actualDir), 1e-4f)
    }

    @Test
    fun nonCommuting3dRigConstraintPreservesEndOrientationAndMatchesInPlaceSolver() {
        val id = UUID.randomUUID()
        val anim = testClip(
            basePriority = 4,
            joints = listOf(
                KeyframeAnim.JointTrack(
                    name = "mPelvis",
                    priority = 4,
                    rotations = listOf(KeyframeAnim.RotKey(0f, Quat.fromAxisAngle(Vec3(0f, 0f, 1f), 0.65f))),
                    positions = emptyList(),
                ),
                KeyframeAnim.JointTrack(
                    name = "mTorso",
                    priority = 4,
                    rotations = listOf(KeyframeAnim.RotKey(0f, Quat.fromAxisAngle(Vec3(1f, 0f, 0f), 0.4f))),
                    positions = emptyList(),
                ),
                KeyframeAnim.JointTrack(
                    name = "mChest",
                    priority = 4,
                    rotations = listOf(KeyframeAnim.RotKey(0f, Quat.fromAxisAngle(Vec3(0f, 1f, 0f), -0.35f))),
                    positions = emptyList(),
                ),
                KeyframeAnim.JointTrack(
                    name = "mCollarLeft",
                    priority = 4,
                    rotations = listOf(KeyframeAnim.RotKey(0f, Quat.fromAxisAngle(Vec3(1f, 0f, 1f).normalized(), 0.3f))),
                    positions = emptyList(),
                ),
                KeyframeAnim.JointTrack(
                    name = "mShoulderLeft",
                    priority = 4,
                    rotations = listOf(KeyframeAnim.RotKey(0f, Quat.fromAxisAngle(Vec3(0f, 1f, 1f).normalized(), 0.55f))),
                    positions = emptyList(),
                ),
                KeyframeAnim.JointTrack(
                    name = "mElbowLeft",
                    priority = 4,
                    rotations = listOf(KeyframeAnim.RotKey(0f, Quat.fromAxisAngle(Vec3(1f, 1f, 0f).normalized(), -0.5f))),
                    positions = emptyList(),
                ),
                KeyframeAnim.JointTrack(
                    name = "mWristLeft",
                    priority = 4,
                    rotations = listOf(KeyframeAnim.RotKey(0f, Quat.fromAxisAngle(Vec3(1f, -0.5f, 0.5f).normalized(), 0.45f))),
                    positions = emptyList(),
                ),
            ),
            constraints = listOf(
                constraint(
                    chainLength = 2,
                    sourceVolume = "L_HAND",
                    targetVolume = "CHEST",
                    targetOffset = Vec3(0.08f, 0.12f, -0.06f),
                    easeInStart = 0f,
                    easeInStop = 1f,
                    easeOutStart = 9f,
                    easeOutStop = 10f,
                ),
            ),
        )
        val resolve: (UUID) -> KeyframeAnim? = { if (it == id) anim else null }

        // Test both partial weight (t = 0.5s, weight = 0.5) and full weight (t = 5.0s, weight = 1.0).
        for (nowSec in listOf(0.5f, 5.0f)) {
            val legacyPlayer = AnimationPlayer()
            val flatPlayer = AnimationPlayer()
            legacyPlayer.syncActive(listOf(id), 0f)
            flatPlayer.syncActive(listOf(id), 0f)

            val procedural = AvatarRig.proceduralLocalRotations(AvatarMotionPose.STAND, nowSec)
            val blended = legacyPlayer.evaluate(nowSec, baseRotations = procedural, resolve = resolve)

            // Unconstrained baseline pose to inspect pre-solve world orientation and distance to target.
            val baseWs = AvatarPoseWorkspace()
            val basePose = AvatarRig.computePoseInto(
                workspace = baseWs,
                avatarScaleZ = AvatarRig.REST_HEIGHT,
                motion = AvatarMotionPose.STAND,
                phaseSeconds = nowSec,
                blendedPose = blended.copy(constraints = emptyList()),
            )
            val wristWorldRotBefore = basePose.jointRotation("mWristLeft")
            val chestIdx = AvatarRig.JOINT_INDEX.getValue("CHEST")
            val targetPos = Vec3(
                baseWs.worldPos[chestIdx * 3],
                baseWs.worldPos[chestIdx * 3 + 1],
                baseWs.worldPos[chestIdx * 3 + 2],
            ) + basePose.jointRotation("CHEST").rotate(Vec3(0.08f, 0.12f, -0.06f))
            val beforeDist = dist(basePose.jointPosition("L_HAND"), targetPos)

            // Reference path: AnimConstraints.apply directly.
            val localOffsets = Array(AvatarRig.JOINTS.size) { i ->
                Vec3(baseWs.localOffsets[i * 3], baseWs.localOffsets[i * 3 + 1], baseWs.localOffsets[i * 3 + 2])
            }
            val baseLocalRots = HashMap<String, Quat>(AvatarRig.JOINTS.size)
            val worldPos = Array(AvatarRig.JOINTS.size) { i ->
                Vec3(baseWs.worldPos[i * 3], baseWs.worldPos[i * 3 + 1], baseWs.worldPos[i * 3 + 2])
            }
            val worldRot = Array(AvatarRig.JOINTS.size) { i ->
                baseLocalRots[AvatarRig.JOINTS[i].name] = Quat(
                    baseWs.localRot[i * 4],
                    baseWs.localRot[i * 4 + 1],
                    baseWs.localRot[i * 4 + 2],
                    baseWs.localRot[i * 4 + 3],
                )
                Quat(
                    baseWs.worldRot[i * 4],
                    baseWs.worldRot[i * 4 + 1],
                    baseWs.worldRot[i * 4 + 2],
                    baseWs.worldRot[i * 4 + 3],
                )
            }
            val pelvisZ = baseWs.pose.pelvisZ
            fun rigFk(rots: Map<String, Quat>, extras: Map<String, Vec3>): Pair<Array<Vec3>, Array<Quat>> {
                val pos = Array(AvatarRig.JOINTS.size) { Vec3.ZERO }
                val rot = Array(AvatarRig.JOINTS.size) { Quat.IDENTITY }
                for ((i, j) in AvatarRig.JOINTS.withIndex()) {
                    val lr = rots[j.name] ?: Quat.IDENTITY
                    val extra = extras[j.name] ?: Vec3.ZERO
                    val off = localOffsets[i] + extra
                    val p = AvatarRig.PARENT_INDEX[i]
                    if (p < 0) {
                        pos[i] = Vec3(off.x, off.y, pelvisZ + off.z)
                        rot[i] = lr
                    } else {
                        pos[i] = pos[p] + rot[p].rotate(off)
                        rot[i] = (rot[p] * lr).normalized()
                    }
                }
                return pos to rot
            }
            val solved = AnimConstraints.apply(
                joints = AvatarRig.JOINTS,
                localOffsets = localOffsets,
                localRotations = baseLocalRots,
                worldPositions = worldPos,
                worldRotations = worldRot,
                applications = blended.constraints,
                jointPriorities = blended.jointPriorities,
                jointWeights = blended.jointWeights,
                forwardKinematics = ::rigFk,
            )
            val (refWorldPos, refWorldRot) = rigFk(solved.rotations, solved.positions)

            // In-place path: evaluateInto + computePoseInto(useWorkspaceAnim = true).
            val hotWs = AvatarPoseWorkspace()
            AvatarRig.writeProceduralLocalRotationsInto(hotWs, AvatarMotionPose.STAND, nowSec)
            val _ = flatPlayer.evaluateInto(nowSec, hotWs, resolve)
            val hotPose = AvatarRig.computePoseInto(
                workspace = hotWs,
                avatarScaleZ = AvatarRig.REST_HEIGHT,
                motion = AvatarMotionPose.STAND,
                phaseSeconds = nowSec,
                useWorkspaceAnim = true,
            )

            // Both solvers must agree on every joint position and orientation.
            for ((i, j) in AvatarRig.JOINTS.withIndex()) {
                assertVec3Equals(refWorldPos[i], hotPose.jointPosition(j.name), "t=$nowSec parity pos ${j.name}", eps = 1e-4f)
                assertQuatEquals(refWorldRot[i], hotPose.jointRotation(j.name), "t=$nowSec parity rot ${j.name}", eps = 1e-4f)
            }

            // Constrained hand must move closer to the 3D target.
            val afterDist = dist(hotPose.jointPosition("L_HAND"), targetPos)
            assertTrue("t=$nowSec L_HAND did not move closer to 3D target: $beforeDist -> $afterDist", afterDist < beforeDist)

            // At full weight, end joint (mWristLeft) must preserve its pre-solve world orientation.
            if (nowSec >= 1f) {
                assertQuatEquals(wristWorldRotBefore, hotPose.jointRotation("mWristLeft"), "t=$nowSec mWristLeft world rot")
            }
        }
    }
}
