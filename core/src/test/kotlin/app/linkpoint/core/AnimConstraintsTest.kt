package app.linkpoint.core

import app.linkpoint.core.scene.AnimConstraints
import app.linkpoint.core.scene.AnimDecoder
import app.linkpoint.core.scene.AnimationPlayer
import app.linkpoint.core.scene.AvatarMotionPose
import app.linkpoint.core.scene.AvatarRig
import app.linkpoint.core.scene.BlendedPose
import app.linkpoint.core.scene.KeyframeAnim
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Vec3
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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
        buf.putFloat(0.01f); buf.putFloat(0.05f); buf.putFloat(0f) // source offset
        val tgtVol = ByteArray(16)
        "R_HAND".toByteArray(Charsets.UTF_8).copyInto(tgtVol)
        buf.put(tgtVol)
        buf.putFloat(0.01f); buf.putFloat(-0.05f); buf.putFloat(0f) // target offset
        buf.putFloat(0f); buf.putFloat(0f); buf.putFloat(1f) // target dir
        buf.putFloat(0f); buf.putFloat(1f); buf.putFloat(9f); buf.putFloat(10f) // ease windows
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
}
