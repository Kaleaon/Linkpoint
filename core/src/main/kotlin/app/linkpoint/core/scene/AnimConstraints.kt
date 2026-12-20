package app.linkpoint.core.scene

/**
 * `.anim` joint-constraint application — the consumer `AnimConstraint` (parsed by
 * [AnimDecoder], carried on [KeyframeAnim]) never had: the Phase 1 depth re-audit
 * (run 24) recorded it as parsed-but-unconsumed, and a full-tree grep confirmed
 * zero references outside `AnimDecoder.kt`.
 *
 * Semantics follow Second Life's `LLKeyframeMotion::applyConstraint` /
 * `applyConstraints` (`indra/llcharacter/llkeyframemotion.cpp`, local copy in
 * `~/workspace/linkpoint-u31/llkeyframemotion.cpp`; constraint-type values and
 * the chain-length notes from the SL Wiki "Internal Animation Format"):
 *
 * - Constraint types: 0 = POINT (source volume is pulled straight at the target
 *   point), 1 = PLANE (the target is projected onto the plane through the
 *   keyframed source position whose normal points from the target joint to the
 *   target point). Unknown types are skipped.
 * - `targetVolume == "GROUND"` constrains to the ground; there is no ground in
 *   avatar-root space, so GROUND constraints are skipped (recorded, not faked).
 * - `chainLength` is NOT inclusive of the source bone itself: for source
 *   `R_HAND` with chain length 2 the chain joints are `R_LOWER_ARM` (elbow)
 *   and `R_UPPER_ARM` (shoulder). The chain is the source joint's ancestors:
 *   index 0 is the source joint's parent, index `chainLength` is the root.
 *   Per the wiki, chain length 4 crashes the viewer and > 4 prevents the
 *   animation from playing, so only 0..3 are applied here.
 * - Weight is the constraint's own ease-window factor:
 *   `min(clampRescale(time, easeInStart, easeInStop, 0, 1),
 *   clampRescale(time, easeOutStart, easeOutStop, 1, 0))`, 0 before
 *   `easeInStart`, 0 after `easeOutStop` — including the viewer's quirk that
 *   `easeOutStop == 0` deactivates the constraint for any `time > 0` while the
 *   weight formula itself treats 0 as "no ease-out". Mirrored exactly.
 * - A chain constraint shears the chain toward the goal (each intermediate
 *   joint moves toward its keyframed position plus its fraction of the
 *   source-to-target vector), relaxes the segment lengths with the viewer's
 *   verlet step (`JOINT_LENGTH_K = 0.7`, 20 iterations max, early exit when
 *   every acceleration is below `0.0005^2`), then rotates each chain joint
 *   root-down with a shortest-arc fixup so its child points at the relaxed
 *   position. The end joint keeps its pre-solve world orientation.
 * - A `chainLength == 0` constraint is positional only: the source joint's
 *   local position offset moves by `source_to_target * weight` (in the
 *   source joint's parent space).
 *
 * Known deviations from the viewer (stateless first cut — the solver is a pure
 * function of one frame, with no per-constraint state carried between frames):
 * - The viewer smooths the reachability weight over frames (`mWeight` lerps
 *   0.3/frame toward 1 when the target is reachable, 0.1/frame toward 0 when
 *   it is not) and keeps the previous frame's intermediate positions in
 *   pelvis space (`mPositions`, `mFixupDistanceRMS`) to smooth the shear.
 *   Here the reachability weight is applied immediately (1 / 0) and each
 *   frame's intermediate positions start from the keyframed pose. Constraints
 *   are therefore slightly stiffer frame-to-frame than the viewer's.
 * - The viewer scales the relaxation iteration count by the character's pixel
 *   area (1..20); here it is always at most 20 with the same early exit.
 * - The viewer's `velocities` array is uninitialised stack memory on the
 *   first frame; here it starts at zero (the sane value).
 * - The viewer requires every chain joint to have a joint-motion track in the
 *   animation (deserialize fails otherwise). Here any rig joint may be a chain
 *   joint: the procedural locomotion pose supplies rotations the animation
 *   does not track, and the blended pose is what the constraint operates on.
 * - A `chainLength == 0` constraint moves the source joint itself here. The
 *   viewer moves the END joint (`mJointStateIndices[0]`, the source joint's
 *   parent) and only when its joint state has POS usage (pelvis only in
 *   practice). The two agree on the source point's world delta; this rig has
 *   no parent above `mPelvis` (it is the root) and no POS-usage flags, so
 *   moving the source joint is the adaptation that preserves the delta. The
 *   chainLength-0 tests pin it.
 * - `targetDir` / `mUseTargetOffset` are parsed but unused by the viewer's
 *   `applyConstraint` in this source version, so they are unused here too.
 */
object AnimConstraints {

    /** Constraint type 0: pull the source volume straight at the target point. */
    const val CONSTRAINT_TYPE_POINT = 0

    /** Constraint type 1: pull the source volume at the target point projected onto a plane. */
    const val CONSTRAINT_TYPE_PLANE = 1

    /** Target volume name the viewer reserves for a ground constraint. */
    const val GROUND_TARGET_VOLUME = "GROUND"

    /** Chain lengths above this are not applied (wiki: 4 crashes the viewer, > 4 will not play). */
    const val MAX_APPLIED_CHAIN_LENGTH = 3

    /** Maximum number of concurrently tracked constraints per [AvatarPoseWorkspace]. */
    internal const val MAX_TRACKED_CONSTRAINTS = 32

    private const val JOINT_LENGTH_K = 0.7f
    private const val MAX_ITERATIONS = 20
    private const val MIN_ITERATION_COUNT = 1
    private const val MIN_ACCELERATION_SQUARED = 0.0005f * 0.0005f
    private const val UNREACHABLE_SLOP = 0.95f
    private const val REACH_IN_LERP = 0.3f
    private const val REACH_OUT_LERP = 0.1f
    private const val MAX_GROUND_PLANE_DISTANCE = 3.0f

    /** One live constraint with its animation-sample time, owning priority, sequence ID, and track ease weight. */
    data class ConstraintApplication(
        val constraint: KeyframeAnim.AnimConstraint,
        val sampleTimeSec: Float,
        val priority: Int = 0,
        val sequenceId: Int = 0,
        val trackWeight: Float = 1f,
    )

    /**
     * Adjusted local rotations (full map: every input entry, chain joints
     * replaced) plus extra local position offsets (only joints a
     * `chainLength == 0` positional constraint moved).
     */
    data class SolvedConstraints(
        val rotations: Map<String, Quat>,
        val positions: Map<String, Vec3>,
    )

    /**
     * The constraint's own ease-window weight at [timeSec], mirroring the
     * viewer's early returns and weight formula exactly (see the file KDoc).
     */
    fun constraintWeight(c: KeyframeAnim.AnimConstraint, timeSec: Float): Float {
        if (timeSec < c.easeInStart) return 0f
        if (timeSec > c.easeOutStop) return 0f
        if (c.easeOutStop == 0f) return 1f
        val easeIn = clampRescale(timeSec, c.easeInStart, c.easeInStop, 0f, 1f)
        val easeOut = clampRescale(timeSec, c.easeOutStart, c.easeOutStop, 1f, 0f)
        return minOf(easeIn, easeOut).coerceIn(0f, 1f)
    }

    /** `clamp_rescale` with a guard for degenerate (zero-span) windows. */
    internal fun clampRescale(value: Float, inMin: Float, inMax: Float, outMin: Float, outMax: Float): Float {
        if (inMax - inMin <= 1e-9f) return if (value >= inMin) outMax else outMin
        val t = ((value - inMin) / (inMax - inMin)).coerceIn(0f, 1f)
        return outMin + t * (outMax - outMin)
    }

    /** Shortest-arc rotation taking [from] onto [to] (both need not be unit). */
    internal fun shortestArc(from: Vec3, to: Vec3): Quat {
        if (from.length() < 1e-9f || to.length() < 1e-9f) return Quat.IDENTITY
        val f = from.normalized()
        val t = to.normalized()
        val dot = f.dot(t).coerceIn(-1f, 1f)
        if (dot > 1f - 1e-6f) return Quat.IDENTITY
        if (dot < -1f + 1e-6f) {
            // 180 degrees: any axis perpendicular to `from` will do.
            val axis = if (kotlin.math.abs(f.x) < 0.9f) Vec3(1f, 0f, 0f).cross(f) else Vec3(0f, 1f, 0f).cross(f)
            val a = axis.normalized()
            return Quat(a.x, a.y, a.z, 0f)
        }
        val cross = f.cross(t)
        val q = Quat(cross.x, cross.y, cross.z, 1f + dot)
        return q.normalized()
    }

    /** Allocation-free fingerprint for tracking one constraint across frames in [AvatarPoseWorkspace]. */
    private fun constraintKey(c: KeyframeAnim.AnimConstraint): Long {
        var h1 = c.chainLength
        h1 = 31 * h1 + c.constraintType
        h1 = 31 * h1 + c.sourceVolume.hashCode()
        var h2 = c.targetVolume.hashCode()
        h2 = 31 * h2 + c.easeInStart.toBits()
        h2 = 31 * h2 + c.easeOutStop.toBits()
        return (h1.toLong() shl 32) or (h2.toLong() and 0xFFFF_FFFFL)
    }

    /**
     * Smooth reachability weight across frames in [workspace] without allocating.
     *
     * On the first frame a constraint is seen in [workspace], initializes to `1f` when reachable
     * or `0f` when unreachable so single-frame solves match stateless [apply]. On subsequent frames,
     * ramps by [REACH_IN_LERP] toward `1f` when reachable and [REACH_OUT_LERP] toward `0f` when
     * unreachable (matching `LLKeyframeMotion`).
     */
    private fun smoothReachabilityWeight(
        workspace: AvatarPoseWorkspace,
        key: Long,
        frameStamp: Int,
        reachable: Boolean,
    ): Float {
        val keys = workspace.constraintKeys
        val weights = workspace.constraintReachWeights
        val lastFrame = workspace.constraintLastFrame
        val count = workspace.constraintStateCount

        for (i in 0 until count) {
            if (keys[i] == key && lastFrame[i] != frameStamp) {
                lastFrame[i] = frameStamp
                val prev = weights[i]
                val next = if (reachable) {
                    val v = prev + (1f - prev) * REACH_IN_LERP
                    if (v > 1f - 1e-4f) 1f else v
                } else {
                    val v = prev * (1f - REACH_OUT_LERP)
                    if (v < 1e-4f) 0f else v
                }
                weights[i] = next
                return next
            }
        }

        val initial = if (reachable) 1f else 0f
        if (count < MAX_TRACKED_CONSTRAINTS) {
            keys[count] = key
            weights[count] = initial
            lastFrame[count] = frameStamp
            workspace.constraintStateCount = count + 1
        } else {
            for (i in 0 until count) {
                if (lastFrame[i] != frameStamp) {
                    keys[i] = key
                    weights[i] = initial
                    lastFrame[i] = frameStamp
                    break
                }
            }
        }
        return initial
    }

    /** Remove constraint reachability entries not touched during [frameStamp]. */
    private fun pruneStaleConstraintState(workspace: AvatarPoseWorkspace, frameStamp: Int) {
        val keys = workspace.constraintKeys
        val weights = workspace.constraintReachWeights
        val lastFrame = workspace.constraintLastFrame
        var i = 0
        var count = workspace.constraintStateCount
        while (i < count) {
            if (lastFrame[i] != frameStamp) {
                val last = count - 1
                keys[i] = keys[last]
                weights[i] = weights[last]
                lastFrame[i] = lastFrame[last]
                count = last
            } else {
                i++
            }
        }
        workspace.constraintStateCount = count
    }

    /**
     * Leftover blend weight in `0..1` available on [jointIdx] for a constraint at `(priority, sequenceId)`,
     * after subtracting claims from strictly higher-priority keyframes or strictly higher `(priority, sequenceId)`
     * constraints that have already applied on this frame.
     */
    private fun availableJointWeight(
        jointIdx: Int,
        priority: Int,
        sequenceId: Int,
        kfPriorities: IntArray,
        kfWeights: FloatArray,
        cPriorities: IntArray,
        cSequenceIds: IntArray,
        cWeights: FloatArray,
    ): Float {
        val kfW = kfWeights[jointIdx]
        val kfPri = kfPriorities[jointIdx]
        val kfClaimed = if (kfW > 0f && kfPri > priority) kfW else 0f

        val cW = cWeights[jointIdx]
        val cPri = cPriorities[jointIdx]
        val cSeq = cSequenceIds[jointIdx]
        val cClaimed = if (cW > 0f && (cPri > priority || (cPri == priority && cSeq > sequenceId))) cW else 0f

        val claimed = if (kfClaimed > 0f && cClaimed > 0f && kfPri == cPri) {
            maxOf(kfClaimed, cClaimed)
        } else {
            (kfClaimed + cClaimed).coerceIn(0f, 1f)
        }
        return (1f - claimed).coerceIn(0f, 1f)
    }

    /** Record that a constraint at `(priority, sequenceId)` applied with [weight] on [jointIdx]. */
    private fun recordConstraintClaim(
        jointIdx: Int,
        priority: Int,
        sequenceId: Int,
        weight: Float,
        cPriorities: IntArray,
        cSequenceIds: IntArray,
        cWeights: FloatArray,
    ) {
        val clamped = weight.coerceIn(0f, 1f)
        if (clamped <= 0f) return
        val curW = cWeights[jointIdx]
        val curPri = cPriorities[jointIdx]
        val curSeq = cSequenceIds[jointIdx]
        if (curW <= 0f || priority > curPri) {
            cPriorities[jointIdx] = priority
            cSequenceIds[jointIdx] = sequenceId
            cWeights[jointIdx] = clamped
        } else if (priority == curPri && sequenceId == curSeq) {
            if (clamped > curW) {
                cWeights[jointIdx] = clamped
            }
        } else {
            cWeights[jointIdx] = (curW + clamped).coerceIn(0f, 1f)
        }
    }

    /** World position of a volume: its joint's world position plus [offset] rotated by the joint's world rotation. */
    private fun volumePos(jointIdx: Int, worldPositions: Array<Vec3>, worldRotations: Array<Quat>, offset: Vec3): Vec3 = worldPositions[jointIdx] + worldRotations[jointIdx].rotate(offset)

    /**
     * Apply [applications] to the posed skeleton.
     *
     * [joints] is the rig (parent-before-child order); [localOffsets] the
     * per-joint local offsets in parent space (rest + shape morph + `.anim`
     * position tracks, scaled — the same values the FK pass used);
     * [localRotations] the local rotations the FK pass used;
     * [worldPositions]/[worldRotations] the FK result for those inputs.
     * [forwardKinematics] re-runs the FK for new rotations / extra position
     * offsets and returns the new world positions and rotations; it is called
     * after each joint fixup so the next fixup sees live values, exactly as
     * the viewer's live joints do.
     *
     * Constraints are sorted stably in descending `(priority, sequenceId)` order
     * before solving and arbitrated against [jointPriorities]/[jointWeights] and
     * previously applied higher-priority constraints. Unknown volumes, unknown
     * types, GROUND targets (without a valid collision plane), out-of-range chain
     * lengths, and zero-weight or suppressed constraints are skipped without
     * touching the pose.
     */
    fun apply(
        joints: List<AvatarRig.JointDef>,
        localOffsets: Array<Vec3>,
        localRotations: Map<String, Quat>,
        worldPositions: Array<Vec3>,
        worldRotations: Array<Quat>,
        applications: List<ConstraintApplication>,
        collisionPlane: Vec4? = null,
        avatarWorldPos: Vec3? = null,
        jointPriorities: Map<String, Int> = emptyMap(),
        jointWeights: Map<String, Float> = emptyMap(),
        forwardKinematics: (rotations: Map<String, Quat>, extraPositions: Map<String, Vec3>) -> Pair<Array<Vec3>, Array<Quat>>,
    ): SolvedConstraints {
        val jointIndex = joints.withIndex().associate { (i, j) -> j.name to i }
        val rotations = localRotations.toMutableMap()
        val extraPositions = HashMap<String, Vec3>()
        var worldPos = worldPositions
        var worldRot = worldRotations

        val jointCount = joints.size
        val kfPriorities = IntArray(jointCount) { Int.MIN_VALUE }
        val kfWeights = FloatArray(jointCount)
        if (jointPriorities.isNotEmpty()) {
            for ((name, pri) in jointPriorities) {
                val idx = jointIndex[name] ?: continue
                val w = jointWeights[name] ?: 0f
                kfPriorities[idx] = pri
                kfWeights[idx] = if (w.isFinite()) w.coerceIn(0f, 1f) else 0f
            }
        }
        val cPriorities = IntArray(jointCount) { Int.MIN_VALUE }
        val cSequenceIds = IntArray(jointCount) { Int.MIN_VALUE }
        val cWeights = FloatArray(jointCount)

        val orderedApps = if (applications.size <= 1) {
            applications
        } else {
            applications.sortedWith(
                compareByDescending<ConstraintApplication> { it.priority }
                    .thenByDescending { it.sequenceId },
            )
        }

        for (app in orderedApps) {
            val c = app.constraint
            val trackWeight = if (app.trackWeight.isFinite()) app.trackWeight.coerceIn(0f, 1f) else 0f
            val easeWeight = constraintWeight(c, app.sampleTimeSec) * trackWeight
            if (easeWeight <= 1e-4f) continue
            if (c.constraintType != CONSTRAINT_TYPE_POINT && c.constraintType != CONSTRAINT_TYPE_PLANE) continue
            val isGround = c.targetVolume == GROUND_TARGET_VOLUME
            val srcIdx = jointIndex[c.sourceVolume] ?: continue
            val tgtIdx = if (isGround) -1 else (jointIndex[c.targetVolume] ?: continue)
            val chainLength = c.chainLength
            if (chainLength < 0 || chainLength > MAX_APPLIED_CHAIN_LENGTH) continue

            // Keyframed source point and target point (both in avatar-root space).
            val keyframeSourcePos = volumePos(srcIdx, worldPos, worldRot, c.sourceOffset)
            var targetPos: Vec3
            if (isGround) {
                val plane = collisionPlane ?: continue
                val avPos = avatarWorldPos ?: continue
                if (!plane.x.isFinite() || !plane.y.isFinite() || !plane.z.isFinite() || !plane.w.isFinite()) continue
                if (!avPos.x.isFinite() || !avPos.y.isFinite() || !avPos.z.isFinite()) continue
                val nLen = plane.normalLength()
                if (!nLen.isFinite() || nLen < 1e-4f || plane.z / nLen < 0.2f) continue
                val dLocal = plane.x * avPos.x + plane.y * avPos.y + plane.z * avPos.z + plane.w
                val groundLocalZ = -dLocal / plane.z
                if (!groundLocalZ.isFinite() || kotlin.math.abs(groundLocalZ) > MAX_GROUND_PLANE_DISTANCE) continue
                val unx = plane.x / nLen
                val uny = plane.y / nLen
                val unz = plane.z / nLen
                val uDLocal = dLocal / nLen
                val distToPlane = unx * keyframeSourcePos.x + uny * keyframeSourcePos.y + unz * keyframeSourcePos.z + uDLocal
                targetPos = Vec3(
                    keyframeSourcePos.x - unx * distToPlane + c.targetOffset.x,
                    keyframeSourcePos.y - uny * distToPlane + c.targetOffset.y,
                    keyframeSourcePos.z - unz * distToPlane + c.targetOffset.z,
                )
                if (c.constraintType == CONSTRAINT_TYPE_PLANE) {
                    val norm = Vec3(unx, uny, unz)
                    targetPos = keyframeSourcePos + norm * ((targetPos - keyframeSourcePos).dot(norm))
                }
            } else {
                targetPos = volumePos(tgtIdx, worldPos, worldRot, c.targetOffset)
                if (c.constraintType == CONSTRAINT_TYPE_PLANE) {
                    var norm = targetPos - worldPos[tgtIdx]
                    if (norm.length() < 1e-9f) {
                        norm = worldRot[srcIdx].rotate(c.sourceOffset * -1f)
                    }
                    norm = norm.normalized()
                    targetPos = keyframeSourcePos + norm * ((targetPos - keyframeSourcePos).dot(norm))
                }
            }
            val sourceToTarget = targetPos - keyframeSourcePos

            if (chainLength == 0) {
                val availableWeight = availableJointWeight(
                    jointIdx = srcIdx,
                    priority = app.priority,
                    sequenceId = app.sequenceId,
                    kfPriorities = kfPriorities,
                    kfWeights = kfWeights,
                    cPriorities = cPriorities,
                    cSequenceIds = cSequenceIds,
                    cWeights = cWeights,
                )
                val weight = minOf(easeWeight, availableWeight)
                if (weight <= 1e-4f) continue
                // Simple positional constraint: move the source joint's local
                // position offset by source_to_target * weight, expressed in
                // the source joint's parent space.
                val parentIdx = joints[srcIdx].parent?.let { jointIndex[it] }
                val parentRot = parentIdx?.let { worldRot[it] } ?: Quat.IDENTITY
                val delta = parentRot.inverse().rotate(sourceToTarget * weight)
                val name = joints[srcIdx].name
                extraPositions[name] = (extraPositions[name] ?: Vec3.ZERO) + delta
                recordConstraintClaim(srcIdx, app.priority, app.sequenceId, weight, cPriorities, cSequenceIds, cWeights)
                val (np, nr) = forwardKinematics(rotations, extraPositions)
                worldPos = np
                worldRot = nr
                continue
            }

            // Chain indices: index 0 is the source joint's parent, index
            // `chainLength` is the root (chainLength-th ancestor).
            val chain = ArrayList<Int>(chainLength + 1)
            var cur = srcIdx
            var chainOk = true
            for (i in 0..chainLength) {
                val parent = joints[cur].parent?.let { jointIndex[it] }
                if (parent == null) {
                    chainOk = false
                    break
                }
                chain += parent
                cur = parent
            }
            if (!chainOk) continue

            // Compute minimum available leftover weight across all joints in the chain.
            var minAvailableWeight = 1f
            for (i in 0..chainLength) {
                val avail = availableJointWeight(
                    jointIdx = chain[i],
                    priority = app.priority,
                    sequenceId = app.sequenceId,
                    kfPriorities = kfPriorities,
                    kfWeights = kfWeights,
                    cPriorities = cPriorities,
                    cSequenceIds = cSequenceIds,
                    cWeights = cWeights,
                )
                if (avail < minAvailableWeight) minAvailableWeight = avail
            }
            if (minAvailableWeight <= 1e-4f) continue

            val rootIdx = chain[chainLength]
            val rootPos = worldPos[rootIdx]

            // Segment lengths from the current (keyframed) world positions.
            val jointLengths = FloatArray(chainLength)
            jointLengths[0] = (worldPos[chain[1]] - keyframeSourcePos).length()
            for (j in 1 until chainLength) {
                jointLengths[j] = (worldPos[chain[j]] - worldPos[chain[j + 1]]).length()
            }
            var totalLength = jointLengths.sum() + (keyframeSourcePos - worldPos[chain[0]]).length()
            if (totalLength <= 1e-9f) continue
            val fractions = FloatArray(chainLength)
            for (j in 1 until chainLength) {
                fractions[j] = jointLengths[j] / totalLength
            }

            // Reachability: the viewer smooths this over frames (mWeight);
            // the stateless cut applies it immediately.
            val toTargetSq = (rootPos - targetPos).let { it.dot(it) }
            val reachable = toTargetSq * UNREACHABLE_SLOP <= totalLength * totalLength
            val baseWeight = if (reachable) easeWeight else 0f
            val weight = minOf(baseWeight, minAvailableWeight)
            if (weight <= 1e-4f) continue

            // Shear the chain toward the goal, then relax segment lengths.
            val positions = Array(chainLength + 1) { Vec3.ZERO }
            positions[0] = keyframeSourcePos + sourceToTarget * weight
            positions[chainLength] = rootPos
            for (j in 1 until chainLength) {
                positions[j] = worldPos[chain[j]] + sourceToTarget * fractions[j]
            }
            val velocities = Array(maxOf(0, chainLength - 1)) { Vec3.ZERO }
            for (iteration in 0 until MAX_ITERATIONS) {
                var finished = 0
                for (j in 1 until chainLength) {
                    val toChild = positions[j - 1] - positions[j]
                    val toParent = positions[j + 1] - positions[j]
                    val accel = toChild * ((toChild.length() - jointLengths[j - 1]) * JOINT_LENGTH_K) +
                        toParent * ((toParent.length() - jointLengths[j]) * JOINT_LENGTH_K)
                    if (accel.dot(accel) < MIN_ACCELERATION_SQUARED) finished++
                    velocities[j - 1] = velocities[j - 1] * 0.7f
                    positions[j] = positions[j] + velocities[j - 1] + accel * 0.5f
                    velocities[j - 1] = velocities[j - 1] + accel
                }
                if (iteration >= MIN_ITERATION_COUNT && finished == chainLength - 1) break
            }

            // Shortest-arc fixups, root down. The end joint keeps its
            // pre-solve world orientation.
            val endIdx = chain[0]
            val endWorldRotBefore = worldRot[endIdx]
            for (j in chainLength downTo 1) {
                val curIdx = chain[j]
                val childIdx = chain[j - 1]
                val curRot = worldRot[curIdx]
                val targetAt = positions[j - 1] - positions[j]
                val currentAt = if (j == 1) {
                    volumePos(srcIdx, worldPos, worldRot, c.sourceOffset) - worldPos[curIdx]
                } else {
                    val childOff = localOffsets[childIdx] + (extraPositions[joints[childIdx].name] ?: Vec3.ZERO)
                    curRot.rotate(childOff)
                }
                val fixup = shortestArc(currentAt, targetAt)
                val targetWorldRot = fixup * curRot
                val parentIdx = joints[curIdx].parent?.let { jointIndex[it] }
                val parentRot = parentIdx?.let { worldRot[it] } ?: Quat.IDENTITY
                var targetLocal = parentRot.inverse() * targetWorldRot
                if (weight < 1f - 1e-6f) {
                    val curLocal = rotations[joints[curIdx].name] ?: Quat.IDENTITY
                    targetLocal = KeyframeAnim.nlerpQuat(curLocal, targetLocal, weight)
                }
                rotations[joints[curIdx].name] = targetLocal.normalized()
                val (np, nr) = forwardKinematics(rotations, extraPositions)
                worldPos = np
                worldRot = nr
            }
            val endParentIdx = joints[endIdx].parent?.let { jointIndex[it] }
            val endParentRot = endParentIdx?.let { worldRot[it] } ?: Quat.IDENTITY
            val endLocal = endParentRot.inverse() * endWorldRotBefore
            rotations[joints[endIdx].name] = if (weight < 1f - 1e-6f) {
                val curLocal = rotations[joints[endIdx].name] ?: Quat.IDENTITY
                KeyframeAnim.nlerpQuat(curLocal, endLocal.normalized(), weight)
            } else {
                endLocal.normalized()
            }
            for (i in 0..chainLength) {
                recordConstraintClaim(chain[i], app.priority, app.sequenceId, weight, cPriorities, cSequenceIds, cWeights)
            }
            val (np, nr) = forwardKinematics(rotations, extraPositions)
            worldPos = np
            worldRot = nr
        }

        return SolvedConstraints(rotations = rotations, positions = extraPositions)
    }

    /**
     * Index-based in-place constraint solver used by [AvatarRig.computePoseInto].
     *
     * Reuses [AvatarRig.JOINT_INDEX], [AvatarRig.PARENT_INDEX], and [workspace]'s flat primitive
     * arrays to solve constraints without rebuilding the joint index map, allocating per-call
     * arrays/maps, or composing intermediate TRS matrices. Calls [AvatarRig.runTransformFk]
     * after each joint fixup so subsequent fixups observe live world transforms.
     */
    internal fun applyInPlace(
        workspace: AvatarPoseWorkspace,
        pelvisZ: Float,
        applications: List<ConstraintApplication>,
        collisionPlane: Vec4? = null,
        avatarWorldPos: Vec3? = null,
    ) {
        applyInPlaceInternal(
            workspace = workspace,
            pelvisZ = pelvisZ,
            applications = applications,
            constraints = null,
            sampleTimesSec = null,
            priorities = null,
            sequenceIds = null,
            trackWeights = null,
            collisionPlane = collisionPlane,
            avatarWorldPos = avatarWorldPos,
        )
    }

    /**
     * Parallel-buffer overload of [applyInPlace] reading constraints and metadata directly
     * from [workspace]'s flat animation buffers without [ConstraintApplication] allocations.
     */
    internal fun applyInPlace(
        workspace: AvatarPoseWorkspace,
        pelvisZ: Float,
        constraints: List<KeyframeAnim.AnimConstraint>,
        sampleTimesSec: FloatArray,
        priorities: IntArray? = null,
        sequenceIds: IntArray? = null,
        trackWeights: FloatArray? = null,
        collisionPlane: Vec4? = null,
        avatarWorldPos: Vec3? = null,
    ) {
        applyInPlaceInternal(
            workspace = workspace,
            pelvisZ = pelvisZ,
            applications = null,
            constraints = constraints,
            sampleTimesSec = sampleTimesSec,
            priorities = priorities,
            sequenceIds = sequenceIds,
            trackWeights = trackWeights,
            collisionPlane = collisionPlane,
            avatarWorldPos = avatarWorldPos,
        )
    }

    private fun applyInPlaceInternal(
        workspace: AvatarPoseWorkspace,
        pelvisZ: Float,
        applications: List<ConstraintApplication>?,
        constraints: List<KeyframeAnim.AnimConstraint>?,
        sampleTimesSec: FloatArray?,
        priorities: IntArray?,
        sequenceIds: IntArray?,
        trackWeights: FloatArray?,
        collisionPlane: Vec4?,
        avatarWorldPos: Vec3?,
    ) {
        val frameStamp = ++workspace.constraintFrameStamp
        workspace.constraintJointPriority.fill(Int.MIN_VALUE)
        workspace.constraintJointSeq.fill(Int.MIN_VALUE)
        workspace.constraintJointWeight.fill(0f)

        // Pre-validate ground plane once per frame (zero allocations).
        var groundValid = false
        var gUnx = 0f
        var gUny = 0f
        var gUnz = 1f
        var gUDLocal = 0f
        if (collisionPlane != null && avatarWorldPos != null) {
            val pnx = collisionPlane.x
            val pny = collisionPlane.y
            val pnz = collisionPlane.z
            val pd = collisionPlane.w
            if (pnx.isFinite() && pny.isFinite() && pnz.isFinite() && pd.isFinite() &&
                avatarWorldPos.x.isFinite() && avatarWorldPos.y.isFinite() && avatarWorldPos.z.isFinite()
            ) {
                val nLen = collisionPlane.normalLength()
                if (nLen.isFinite() && nLen >= 1e-4f && pnz / nLen >= 0.2f) {
                    val dLocal = pnx * avatarWorldPos.x + pny * avatarWorldPos.y + pnz * avatarWorldPos.z + pd
                    val groundLocalZ = -dLocal / pnz
                    if (groundLocalZ.isFinite() && kotlin.math.abs(groundLocalZ) <= MAX_GROUND_PLANE_DISTANCE) {
                        val invN = 1f / nLen
                        gUnx = pnx * invN
                        gUny = pny * invN
                        gUnz = pnz * invN
                        gUDLocal = dLocal * invN
                        groundValid = true
                    }
                }
            }
        }

        if (applications != null) {
            val count = applications.size
            workspace.ensureConstraintOrderCapacity(count)
            val order = workspace.constraintOrder
            for (i in 0 until count) {
                order[i] = i
            }
            for (i in 1 until count) {
                val keyIdx = order[i]
                val keyApp = applications[keyIdx]
                val p = keyApp.priority
                val s = keyApp.sequenceId
                var j = i - 1
                while (j >= 0) {
                    val prevApp = applications[order[j]]
                    if (prevApp.priority < p || (prevApp.priority == p && prevApp.sequenceId < s)) {
                        order[j + 1] = order[j]
                        j--
                    } else {
                        break
                    }
                }
                order[j + 1] = keyIdx
            }
            for (k in 0 until count) {
                val app = applications[order[k]]
                applySingleConstraintInPlace(
                    workspace = workspace,
                    pelvisZ = pelvisZ,
                    c = app.constraint,
                    sampleTimeSec = app.sampleTimeSec,
                    priority = app.priority,
                    sequenceId = app.sequenceId,
                    trackWeight = app.trackWeight,
                    frameStamp = frameStamp,
                    groundValid = groundValid,
                    gUnx = gUnx,
                    gUny = gUny,
                    gUnz = gUnz,
                    gUDLocal = gUDLocal,
                )
            }
        } else if (constraints != null && sampleTimesSec != null) {
            val count = constraints.size
            workspace.ensureConstraintOrderCapacity(count)
            val order = workspace.constraintOrder
            for (i in 0 until count) {
                order[i] = i
            }
            if (priorities != null && sequenceIds != null && count > 1) {
                for (i in 1 until count) {
                    val keyIdx = order[i]
                    val p = priorities[keyIdx]
                    val s = sequenceIds[keyIdx]
                    var j = i - 1
                    while (j >= 0) {
                        val prevIdx = order[j]
                        val pp = priorities[prevIdx]
                        if (pp < p || (pp == p && sequenceIds[prevIdx] < s)) {
                            order[j + 1] = prevIdx
                            j--
                        } else {
                            break
                        }
                    }
                    order[j + 1] = keyIdx
                }
            }
            for (k in 0 until count) {
                val idx = order[k]
                applySingleConstraintInPlace(
                    workspace = workspace,
                    pelvisZ = pelvisZ,
                    c = constraints[idx],
                    sampleTimeSec = sampleTimesSec[idx],
                    priority = priorities?.get(idx) ?: 0,
                    sequenceId = sequenceIds?.get(idx) ?: 0,
                    trackWeight = trackWeights?.get(idx) ?: 1f,
                    frameStamp = frameStamp,
                    groundValid = groundValid,
                    gUnx = gUnx,
                    gUny = gUny,
                    gUnz = gUnz,
                    gUDLocal = gUDLocal,
                )
            }
        }
        pruneStaleConstraintState(workspace, frameStamp)
    }

    private fun applySingleConstraintInPlace(
        workspace: AvatarPoseWorkspace,
        pelvisZ: Float,
        c: KeyframeAnim.AnimConstraint,
        sampleTimeSec: Float,
        priority: Int,
        sequenceId: Int,
        trackWeight: Float,
        frameStamp: Int,
        groundValid: Boolean,
        gUnx: Float,
        gUny: Float,
        gUnz: Float,
        gUDLocal: Float,
    ) {
        val jointIndex = AvatarRig.JOINT_INDEX
        val parentIndex = AvatarRig.PARENT_INDEX
        val worldPos = workspace.worldPos
        val worldRot = workspace.worldRot
        val localOffsets = workspace.localOffsets
        val localRot = workspace.localRot
        val extraPos = workspace.extraPos
        val chain = workspace.chainIndices
        val jointLengths = workspace.jointLengths
        val fractions = workspace.fractions
        val solvePos = workspace.solvePos
        val solveVel = workspace.solveVel
        val kfPriorities = workspace.animJointPriority
        val kfWeights = workspace.animJointWeight
        val cPriorities = workspace.constraintJointPriority
        val cSequenceIds = workspace.constraintJointSeq
        val cWeights = workspace.constraintJointWeight

        val clampedTrackWeight = if (trackWeight.isFinite()) trackWeight.coerceIn(0f, 1f) else 0f
        val easeWeight = constraintWeight(c, sampleTimeSec) * clampedTrackWeight
        if (easeWeight <= 1e-4f) return
        if (c.constraintType != CONSTRAINT_TYPE_POINT && c.constraintType != CONSTRAINT_TYPE_PLANE) return
        val isGround = c.targetVolume == GROUND_TARGET_VOLUME
        if (isGround && !groundValid) return
        val srcIdx = jointIndex[c.sourceVolume] ?: return
        val tgtIdx = if (isGround) -1 else (jointIndex[c.targetVolume] ?: return)
        val chainLength = c.chainLength
        if (chainLength < 0 || chainLength > MAX_APPLIED_CHAIN_LENGTH) return

        // Keyframed source point: worldPos[srcIdx] + worldRot[srcIdx].rotate(sourceOffset)
        val s3 = srcIdx * 3
        val s4 = srcIdx * 4
        val sqx = worldRot[s4]
        val sqy = worldRot[s4 + 1]
        val sqz = worldRot[s4 + 2]
        val sqw = worldRot[s4 + 3]
        val sox = c.sourceOffset.x
        val soy = c.sourceOffset.y
        val soz = c.sourceOffset.z
        val stx0 = 2f * (sqy * soz - sqz * soy)
        val sty0 = 2f * (sqz * sox - sqx * soz)
        val stz0 = 2f * (sqx * soy - sqy * sox)
        val ksx = worldPos[s3] + sox + sqw * stx0 + (sqy * stz0 - sqz * sty0)
        val ksy = worldPos[s3 + 1] + soy + sqw * sty0 + (sqz * stx0 - sqx * stz0)
        val ksz = worldPos[s3 + 2] + soz + sqw * stz0 + (sqx * sty0 - sqy * stx0)

        var tx: Float
        var ty: Float
        var tz: Float
        if (isGround) {
            val distToPlane = gUnx * ksx + gUny * ksy + gUnz * ksz + gUDLocal
            tx = ksx - gUnx * distToPlane + c.targetOffset.x
            ty = ksy - gUny * distToPlane + c.targetOffset.y
            tz = ksz - gUnz * distToPlane + c.targetOffset.z
            if (c.constraintType == CONSTRAINT_TYPE_PLANE) {
                val proj = (tx - ksx) * gUnx + (ty - ksy) * gUny + (tz - ksz) * gUnz
                tx = ksx + gUnx * proj
                ty = ksy + gUny * proj
                tz = ksz + gUnz * proj
            }
        } else {
            // Target point: worldPos[tgtIdx] + worldRot[tgtIdx].rotate(targetOffset)
            val t3 = tgtIdx * 3
            val t4 = tgtIdx * 4
            val tqx = worldRot[t4]
            val tqy = worldRot[t4 + 1]
            val tqz = worldRot[t4 + 2]
            val tqw = worldRot[t4 + 3]
            val tox = c.targetOffset.x
            val toy = c.targetOffset.y
            val toz = c.targetOffset.z
            val ttx0 = 2f * (tqy * toz - tqz * toy)
            val tty0 = 2f * (tqz * tox - tqx * toz)
            val ttz0 = 2f * (tqx * toy - tqy * tox)
            tx = worldPos[t3] + tox + tqw * ttx0 + (tqy * ttz0 - tqz * tty0)
            ty = worldPos[t3 + 1] + toy + tqw * tty0 + (tqz * ttx0 - tqx * ttz0)
            tz = worldPos[t3 + 2] + toz + tqw * ttz0 + (tqx * tty0 - tqy * ttx0)

            if (c.constraintType == CONSTRAINT_TYPE_PLANE) {
                var nx = tx - worldPos[t3]
                var ny = ty - worldPos[t3 + 1]
                var nz = tz - worldPos[t3 + 2]
                var nLen = kotlin.math.sqrt(nx * nx + ny * ny + nz * nz)
                if (nLen < 1e-9f) {
                    val nsx = -sox
                    val nsy = -soy
                    val nsz = -soz
                    val ntx = 2f * (sqy * nsz - sqz * nsy)
                    val nty = 2f * (sqz * nsx - sqx * nsz)
                    val ntz = 2f * (sqx * nsy - sqy * nsx)
                    nx = nsx + sqw * ntx + (sqy * ntz - sqz * nty)
                    ny = nsy + sqw * nty + (sqz * ntx - sqx * ntz)
                    nz = nsz + sqw * ntz + (sqx * nty - sqy * ntx)
                    nLen = kotlin.math.sqrt(nx * nx + ny * ny + nz * nz)
                }
                if (nLen > 1e-12f) {
                    val inv = 1f / nLen
                    nx *= inv
                    ny *= inv
                    nz *= inv
                } else {
                    nx = 0f
                    ny = 0f
                    nz = 1f
                }
                val proj = (tx - ksx) * nx + (ty - ksy) * ny + (tz - ksz) * nz
                tx = ksx + nx * proj
                ty = ksy + ny * proj
                tz = ksz + nz * proj
            }
        }

        val stx = tx - ksx
        val sty = ty - ksy
        val stz = tz - ksz

        if (chainLength == 0) {
            val availableWeight = availableJointWeight(
                jointIdx = srcIdx,
                priority = priority,
                sequenceId = sequenceId,
                kfPriorities = kfPriorities,
                kfWeights = kfWeights,
                cPriorities = cPriorities,
                cSequenceIds = cSequenceIds,
                cWeights = cWeights,
            )
            val weight = minOf(easeWeight, availableWeight)
            if (weight <= 1e-4f) return
            val parentIdx = parentIndex[srcIdx]
            val wx = stx * weight
            val wy = sty * weight
            val wz = stz * weight
            val dx: Float
            val dy: Float
            val dz: Float
            if (parentIdx < 0) {
                dx = wx
                dy = wy
                dz = wz
            } else {
                val p4 = parentIdx * 4
                // Rotate by parentRot.inverse() = (-pqx, -pqy, -pqz, pqw)
                val iqX = -worldRot[p4]
                val iqY = -worldRot[p4 + 1]
                val iqZ = -worldRot[p4 + 2]
                val iqW = worldRot[p4 + 3]
                val rtx = 2f * (iqY * wz - iqZ * wy)
                val rty = 2f * (iqZ * wx - iqX * wz)
                val rtz = 2f * (iqX * wy - iqY * wx)
                dx = wx + iqW * rtx + (iqY * rtz - iqZ * rty)
                dy = wy + iqW * rty + (iqZ * rtx - iqX * rtz)
                dz = wz + iqW * rtz + (iqX * rty - iqY * rtx)
            }
            if (!workspace.hasExtraPos) {
                extraPos.fill(0f)
                workspace.hasExtraPos = true
            }
            extraPos[s3] += dx
            extraPos[s3 + 1] += dy
            extraPos[s3 + 2] += dz
            recordConstraintClaim(srcIdx, priority, sequenceId, weight, cPriorities, cSequenceIds, cWeights)
            AvatarRig.runTransformFk(workspace, pelvisZ, startIdx = srcIdx)
            return
        }

        // Chain indices: index 0 is the source joint's parent, index `chainLength` is the root.
        var cur = srcIdx
        var chainOk = true
        for (i in 0..chainLength) {
            val parent = parentIndex[cur]
            if (parent < 0) {
                chainOk = false
                break
            }
            chain[i] = parent
            cur = parent
        }
        if (!chainOk) return

        // Compute minimum available leftover weight across all joints in the chain.
        var minAvailableWeight = 1f
        for (i in 0..chainLength) {
            val avail = availableJointWeight(
                jointIdx = chain[i],
                priority = priority,
                sequenceId = sequenceId,
                kfPriorities = kfPriorities,
                kfWeights = kfWeights,
                cPriorities = cPriorities,
                cSequenceIds = cSequenceIds,
                cWeights = cWeights,
            )
            if (avail < minAvailableWeight) minAvailableWeight = avail
        }
        if (minAvailableWeight <= 1e-4f) return

        val rootIdx = chain[chainLength]
        val root3 = rootIdx * 3
        val rootX = worldPos[root3]
        val rootY = worldPos[root3 + 1]
        val rootZ = worldPos[root3 + 2]

        // Segment lengths from current (keyframed) world positions.
        val c1 = chain[1] * 3
        val l0x = worldPos[c1] - ksx
        val l0y = worldPos[c1 + 1] - ksy
        val l0z = worldPos[c1 + 2] - ksz
        val len0 = kotlin.math.sqrt(l0x * l0x + l0y * l0y + l0z * l0z)
        jointLengths[0] = len0
        var sumLengths = len0
        for (j in 1 until chainLength) {
            val cj = chain[j] * 3
            val cjn = chain[j + 1] * 3
            val dx = worldPos[cj] - worldPos[cjn]
            val dy = worldPos[cj + 1] - worldPos[cjn + 1]
            val dz = worldPos[cj + 2] - worldPos[cjn + 2]
            val len = kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
            jointLengths[j] = len
            sumLengths += len
        }
        val c0 = chain[0] * 3
        val s0x = ksx - worldPos[c0]
        val s0y = ksy - worldPos[c0 + 1]
        val s0z = ksz - worldPos[c0 + 2]
        val totalLength = sumLengths + kotlin.math.sqrt(s0x * s0x + s0y * s0y + s0z * s0z)
        if (totalLength <= 1e-9f) return
        for (j in 1 until chainLength) {
            fractions[j] = jointLengths[j] / totalLength
        }

        // Reachability check with per-constraint frame-to-frame smoothing in workspace.
        val rdx = rootX - tx
        val rdy = rootY - ty
        val rdz = rootZ - tz
        val toTargetSq = rdx * rdx + rdy * rdy + rdz * rdz
        val reachable = toTargetSq * UNREACHABLE_SLOP <= totalLength * totalLength
        val reachWeight = smoothReachabilityWeight(workspace, constraintKey(c), frameStamp, reachable)
        val weight = minOf(easeWeight * reachWeight, minAvailableWeight)
        if (weight <= 1e-4f) return

        // Shear chain toward goal, then relax segment lengths via Verlet step.
        solvePos[0] = ksx + stx * weight
        solvePos[1] = ksy + sty * weight
        solvePos[2] = ksz + stz * weight
        val cl3 = chainLength * 3
        solvePos[cl3] = rootX
        solvePos[cl3 + 1] = rootY
        solvePos[cl3 + 2] = rootZ
        for (j in 1 until chainLength) {
            val cj = chain[j] * 3
            val j3 = j * 3
            val f = fractions[j]
            solvePos[j3] = worldPos[cj] + stx * f
            solvePos[j3 + 1] = worldPos[cj + 1] + sty * f
            solvePos[j3 + 2] = worldPos[cj + 2] + stz * f
            val v3 = (j - 1) * 3
            solveVel[v3] = 0f
            solveVel[v3 + 1] = 0f
            solveVel[v3 + 2] = 0f
        }
        for (iteration in 0 until MAX_ITERATIONS) {
            var finished = 0
            for (j in 1 until chainLength) {
                val j3 = j * 3
                val prev3 = (j - 1) * 3
                val next3 = (j + 1) * 3
                val px = solvePos[j3]
                val py = solvePos[j3 + 1]
                val pz = solvePos[j3 + 2]

                val tcx = solvePos[prev3] - px
                val tcy = solvePos[prev3 + 1] - py
                val tcz = solvePos[prev3 + 2] - pz
                val tcLen = kotlin.math.sqrt(tcx * tcx + tcy * tcy + tcz * tcz)
                val tcScale = (tcLen - jointLengths[j - 1]) * JOINT_LENGTH_K

                val tpx = solvePos[next3] - px
                val tpy = solvePos[next3 + 1] - py
                val tpz = solvePos[next3 + 2] - pz
                val tpLen = kotlin.math.sqrt(tpx * tpx + tpy * tpy + tpz * tpz)
                val tpScale = (tpLen - jointLengths[j]) * JOINT_LENGTH_K

                val ax = tcx * tcScale + tpx * tpScale
                val ay = tcy * tcScale + tpy * tpScale
                val az = tcz * tcScale + tpz * tpScale
                if (ax * ax + ay * ay + az * az < MIN_ACCELERATION_SQUARED) finished++

                val vx = solveVel[prev3] * 0.7f
                val vy = solveVel[prev3 + 1] * 0.7f
                val vz = solveVel[prev3 + 2] * 0.7f
                solvePos[j3] = px + vx + ax * 0.5f
                solvePos[j3 + 1] = py + vy + ay * 0.5f
                solvePos[j3 + 2] = pz + vz + az * 0.5f
                solveVel[prev3] = vx + ax
                solveVel[prev3 + 1] = vy + ay
                solveVel[prev3 + 2] = vz + az
            }
            if (iteration >= MIN_ITERATION_COUNT && finished == chainLength - 1) break
        }

        // Shortest-arc fixups, root down. End joint keeps its pre-solve world orientation.
        val endIdx = chain[0]
        val e4 = endIdx * 4
        val endBeforeX = worldRot[e4]
        val endBeforeY = worldRot[e4 + 1]
        val endBeforeZ = worldRot[e4 + 2]
        val endBeforeW = worldRot[e4 + 3]

        val hasExtra = workspace.hasExtraPos
        for (j in chainLength downTo 1) {
            val curIdx = chain[j]
            val childIdx = chain[j - 1]
            val cur3 = curIdx * 3
            val cur4 = curIdx * 4
            val cqx = worldRot[cur4]
            val cqy = worldRot[cur4 + 1]
            val cqz = worldRot[cur4 + 2]
            val cqw = worldRot[cur4 + 3]

            val prev3 = (j - 1) * 3
            val j3 = j * 3
            val tax = solvePos[prev3] - solvePos[j3]
            val tay = solvePos[prev3 + 1] - solvePos[j3 + 1]
            val taz = solvePos[prev3 + 2] - solvePos[j3 + 2]

            val cax: Float
            val cay: Float
            val caz: Float
            if (j == 1) {
                val liveSqx = worldRot[s4]
                val liveSqy = worldRot[s4 + 1]
                val liveSqz = worldRot[s4 + 2]
                val liveSqw = worldRot[s4 + 3]
                val ltx = 2f * (liveSqy * soz - liveSqz * soy)
                val lty = 2f * (liveSqz * sox - liveSqx * soz)
                val ltz = 2f * (liveSqx * soy - liveSqy * sox)
                val liveSrcX = worldPos[s3] + sox + liveSqw * ltx + (liveSqy * ltz - liveSqz * lty)
                val liveSrcY = worldPos[s3 + 1] + soy + liveSqw * lty + (liveSqz * ltx - liveSqx * ltz)
                val liveSrcZ = worldPos[s3 + 2] + soz + liveSqw * ltz + (liveSqx * lty - liveSqy * ltx)
                cax = liveSrcX - worldPos[cur3]
                cay = liveSrcY - worldPos[cur3 + 1]
                caz = liveSrcZ - worldPos[cur3 + 2]
            } else {
                val ch3 = childIdx * 3
                val cox = if (hasExtra) localOffsets[ch3] + extraPos[ch3] else localOffsets[ch3]
                val coy = if (hasExtra) localOffsets[ch3 + 1] + extraPos[ch3 + 1] else localOffsets[ch3 + 1]
                val coz = if (hasExtra) localOffsets[ch3 + 2] + extraPos[ch3 + 2] else localOffsets[ch3 + 2]
                val rtx = 2f * (cqy * coz - cqz * coy)
                val rty = 2f * (cqz * cox - cqx * coz)
                val rtz = 2f * (cqx * coy - cqy * cox)
                cax = cox + cqw * rtx + (cqy * rtz - cqz * rty)
                cay = coy + cqw * rty + (cqz * rtx - cqx * rtz)
                caz = coz + cqw * rtz + (cqx * rty - cqy * rtx)
            }

            // shortestArc(currentAt, targetAt) -> (fx, fy, fz, fw)
            var fx = 0f
            var fy = 0f
            var fz = 0f
            var fw = 1f
            val caLen = kotlin.math.sqrt(cax * cax + cay * cay + caz * caz)
            val taLen = kotlin.math.sqrt(tax * tax + tay * tay + taz * taz)
            if (caLen >= 1e-9f && taLen >= 1e-9f) {
                val fnx = cax / caLen
                val fny = cay / caLen
                val fnz = caz / caLen
                val tnx = tax / taLen
                val tny = tay / taLen
                val tnz = taz / taLen
                val dot = (fnx * tnx + fny * tny + fnz * tnz).coerceIn(-1f, 1f)
                if (dot <= 1f - 1e-6f) {
                    if (dot < -1f + 1e-6f) {
                        val ax: Float
                        val ay: Float
                        val az: Float
                        if (kotlin.math.abs(fnx) < 0.9f) {
                            // (1, 0, 0) x f = (0, -fnz, fny)
                            ax = 0f
                            ay = -fnz
                            az = fny
                        } else {
                            // (0, 1, 0) x f = (fnz, 0, -fnx)
                            ax = fnz
                            ay = 0f
                            az = -fnx
                        }
                        val aLen = kotlin.math.sqrt(ax * ax + ay * ay + az * az)
                        if (aLen > 1e-12f) {
                            val inv = 1f / aLen
                            fx = ax * inv
                            fy = ay * inv
                            fz = az * inv
                            fw = 0f
                        } else {
                            fx = 0f
                            fy = 0f
                            fz = 1f
                            fw = 0f
                        }
                    } else {
                        val cx = fny * tnz - fnz * tny
                        val cy = fnz * tnx - fnx * tnz
                        val cz = fnx * tny - fny * tnx
                        val cw = 1f + dot
                        val qLen = kotlin.math.sqrt(cx * cx + cy * cy + cz * cz + cw * cw)
                        if (qLen > 1e-6f) {
                            val inv = 1f / qLen
                            fx = cx * inv
                            fy = cy * inv
                            fz = cz * inv
                            fw = cw * inv
                        }
                    }
                }
            }

            // targetWorldRot = fixup * curRot
            val twx = fw * cqx + fx * cqw + fy * cqz - fz * cqy
            val twy = fw * cqy - fx * cqz + fy * cqw + fz * cqx
            val twz = fw * cqz + fx * cqy - fy * cqx + fz * cqw
            val tww = fw * cqw - fx * cqx - fy * cqy - fz * cqz

            // targetLocal = parentRot.inverse() * targetWorldRot
            val parentIdx = parentIndex[curIdx]
            var tlx: Float
            var tly: Float
            var tlz: Float
            var tlw: Float
            if (parentIdx < 0) {
                tlx = twx
                tly = twy
                tlz = twz
                tlw = tww
            } else {
                val p4 = parentIdx * 4
                val ipx = -worldRot[p4]
                val ipy = -worldRot[p4 + 1]
                val ipz = -worldRot[p4 + 2]
                val ipw = worldRot[p4 + 3]
                tlx = ipw * twx + ipx * tww + ipy * twz - ipz * twy
                tly = ipw * twy - ipx * twz + ipy * tww + ipz * twx
                tlz = ipw * twz + ipx * twy - ipy * twx + ipz * tww
                tlw = ipw * tww - ipx * twx - ipy * twy - ipz * twz
            }

            if (weight < 1f - 1e-6f) {
                val ax = localRot[cur4]
                val ay = localRot[cur4 + 1]
                val az = localRot[cur4 + 2]
                val aw = localRot[cur4 + 3]
                var bx = tlx
                var by = tly
                var bz = tlz
                var bw = tlw
                if (ax * bx + ay * by + az * bz + aw * bw < 0f) {
                    bx = -bx
                    by = -by
                    bz = -bz
                    bw = -bw
                }
                val omt = 1f - weight
                tlx = ax * omt + bx * weight
                tly = ay * omt + by * weight
                tlz = az * omt + bz * weight
                tlw = aw * omt + bw * weight
            }

            val tlLen = kotlin.math.sqrt(tlx * tlx + tly * tly + tlz * tlz + tlw * tlw)
            if (tlLen > 1e-6f) {
                val inv = 1f / tlLen
                localRot[cur4] = tlx * inv
                localRot[cur4 + 1] = tly * inv
                localRot[cur4 + 2] = tlz * inv
                localRot[cur4 + 3] = tlw * inv
            } else {
                localRot[cur4] = 0f
                localRot[cur4 + 1] = 0f
                localRot[cur4 + 2] = 0f
                localRot[cur4 + 3] = 1f
            }
            AvatarRig.runTransformFk(workspace, pelvisZ, startIdx = curIdx)
        }
        // End joint keeps its pre-solve world orientation.
        val endParentIdx = parentIndex[endIdx]
        var elx: Float
        var ely: Float
        var elz: Float
        var elw: Float
        if (endParentIdx < 0) {
            elx = endBeforeX
            ely = endBeforeY
            elz = endBeforeZ
            elw = endBeforeW
        } else {
            val ep4 = endParentIdx * 4
            val ipx = -worldRot[ep4]
            val ipy = -worldRot[ep4 + 1]
            val ipz = -worldRot[ep4 + 2]
            val ipw = worldRot[ep4 + 3]
            elx = ipw * endBeforeX + ipx * endBeforeW + ipy * endBeforeZ - ipz * endBeforeY
            ely = ipw * endBeforeY - ipx * endBeforeZ + ipy * endBeforeW + ipz * endBeforeX
            elz = ipw * endBeforeZ + ipx * endBeforeY - ipy * endBeforeX + ipz * endBeforeW
            elw = ipw * endBeforeW - ipx * endBeforeX - ipy * endBeforeY - ipz * endBeforeZ
        }
        val elLen = kotlin.math.sqrt(elx * elx + ely * ely + elz * elz + elw * elw)
        if (elLen > 1e-6f) {
            val inv = 1f / elLen
            elx *= inv
            ely *= inv
            elz *= inv
            elw *= inv
        } else {
            elx = 0f
            ely = 0f
            elz = 0f
            elw = 1f
        }
        if (weight < 1f - 1e-6f) {
            val ax = localRot[e4]
            val ay = localRot[e4 + 1]
            val az = localRot[e4 + 2]
            val aw = localRot[e4 + 3]
            if (ax * elx + ay * ely + az * elz + aw * elw < 0f) {
                elx = -elx
                ely = -ely
                elz = -elz
                elw = -elw
            }
            val omt = 1f - weight
            val nx = ax * omt + elx * weight
            val ny = ay * omt + ely * weight
            val nz = az * omt + elz * weight
            val nw = aw * omt + elw * weight
            val nLen = kotlin.math.sqrt(nx * nx + ny * ny + nz * nz + nw * nw)
            if (nLen > 1e-6f) {
                val inv = 1f / nLen
                localRot[e4] = nx * inv
                localRot[e4 + 1] = ny * inv
                localRot[e4 + 2] = nz * inv
                localRot[e4 + 3] = nw * inv
            } else {
                localRot[e4] = 0f
                localRot[e4 + 1] = 0f
                localRot[e4 + 2] = 0f
                localRot[e4 + 3] = 1f
            }
        } else {
            localRot[e4] = elx
            localRot[e4 + 1] = ely
            localRot[e4 + 2] = elz
            localRot[e4 + 3] = elw
        }
        for (i in 0..chainLength) {
            recordConstraintClaim(chain[i], priority, sequenceId, weight, cPriorities, cSequenceIds, cWeights)
        }
        AvatarRig.runTransformFk(workspace, pelvisZ, startIdx = endIdx)
    }
}
