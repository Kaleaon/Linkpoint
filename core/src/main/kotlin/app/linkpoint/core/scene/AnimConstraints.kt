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

    private const val JOINT_LENGTH_K = 0.7f
    private const val MAX_ITERATIONS = 20
    private const val MIN_ITERATION_COUNT = 1
    private const val MIN_ACCELERATION_SQUARED = 0.0005f * 0.0005f
    private const val UNREACHABLE_SLOP = 0.95f

    /** One live constraint with the animation-sample time it applies at. */
    data class ConstraintApplication(
        val constraint: KeyframeAnim.AnimConstraint,
        val sampleTimeSec: Float,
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

    /** World position of a volume: its joint's world position plus [offset] rotated by the joint's world rotation. */
    private fun volumePos(jointIdx: Int, worldPositions: Array<Vec3>, worldRotations: Array<Quat>, offset: Vec3): Vec3 =
        worldPositions[jointIdx] + worldRotations[jointIdx].rotate(offset)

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
     * Constraints are applied in list order; unknown volumes, unknown types,
     * GROUND targets, out-of-range chain lengths, and zero-weight constraints
     * are skipped without touching the pose.
     */
    fun apply(
        joints: List<AvatarRig.JointDef>,
        localOffsets: Array<Vec3>,
        localRotations: Map<String, Quat>,
        worldPositions: Array<Vec3>,
        worldRotations: Array<Quat>,
        applications: List<ConstraintApplication>,
        forwardKinematics: (rotations: Map<String, Quat>, extraPositions: Map<String, Vec3>) -> Pair<Array<Vec3>, Array<Quat>>,
    ): SolvedConstraints {
        val jointIndex = joints.withIndex().associate { (i, j) -> j.name to i }
        val rotations = localRotations.toMutableMap()
        val extraPositions = HashMap<String, Vec3>()
        var worldPos = worldPositions
        var worldRot = worldRotations

        for (app in applications) {
            val c = app.constraint
            val easeWeight = constraintWeight(c, app.sampleTimeSec)
            if (easeWeight <= 1e-4f) continue
            if (c.constraintType != CONSTRAINT_TYPE_POINT && c.constraintType != CONSTRAINT_TYPE_PLANE) continue
            if (c.targetVolume == GROUND_TARGET_VOLUME) continue // No ground in avatar-root space.
            val srcIdx = jointIndex[c.sourceVolume] ?: continue
            val tgtIdx = jointIndex[c.targetVolume] ?: continue
            val chainLength = c.chainLength
            if (chainLength < 0 || chainLength > MAX_APPLIED_CHAIN_LENGTH) continue

            // Keyframed source point and target point (both in avatar-root space).
            val keyframeSourcePos = volumePos(srcIdx, worldPos, worldRot, c.sourceOffset)
            var targetPos = volumePos(tgtIdx, worldPos, worldRot, c.targetOffset)
            if (c.constraintType == CONSTRAINT_TYPE_PLANE) {
                var norm = targetPos - worldPos[tgtIdx]
                if (norm.length() < 1e-9f) {
                    norm = worldRot[srcIdx].rotate(c.sourceOffset * -1f)
                }
                norm = norm.normalized()
                targetPos = keyframeSourcePos + norm * ((targetPos - keyframeSourcePos).dot(norm))
            }
            val sourceToTarget = targetPos - keyframeSourcePos

            if (chainLength == 0) {
                // Simple positional constraint: move the source joint's local
                // position offset by source_to_target * weight, expressed in
                // the source joint's parent space.
                val parentIdx = joints[srcIdx].parent?.let { jointIndex[it] }
                val parentRot = parentIdx?.let { worldRot[it] } ?: Quat.IDENTITY
                val delta = parentRot.inverse().rotate(sourceToTarget * easeWeight)
                val name = joints[srcIdx].name
                extraPositions[name] = (extraPositions[name] ?: Vec3.ZERO) + delta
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
            val weight = if (reachable) easeWeight else 0f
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
                val targetWorldRot = curRot * fixup
                val parentIdx = joints[curIdx].parent?.let { jointIndex[it] }
                val parentRot = parentIdx?.let { worldRot[it] } ?: Quat.IDENTITY
                var targetLocal = targetWorldRot * parentRot.inverse()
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
            val endLocal = endWorldRotBefore * endParentRot.inverse()
            rotations[joints[endIdx].name] = if (weight < 1f - 1e-6f) {
                val curLocal = rotations[joints[endIdx].name] ?: Quat.IDENTITY
                KeyframeAnim.nlerpQuat(curLocal, endLocal.normalized(), weight)
            } else {
                endLocal.normalized()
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

        for (appIdx in applications.indices) {
            val app = applications[appIdx]
            val c = app.constraint
            val easeWeight = constraintWeight(c, app.sampleTimeSec)
            if (easeWeight <= 1e-4f) continue
            if (c.constraintType != CONSTRAINT_TYPE_POINT && c.constraintType != CONSTRAINT_TYPE_PLANE) continue
            if (c.targetVolume == GROUND_TARGET_VOLUME) continue
            val srcIdx = jointIndex[c.sourceVolume] ?: continue
            val tgtIdx = jointIndex[c.targetVolume] ?: continue
            val chainLength = c.chainLength
            if (chainLength < 0 || chainLength > MAX_APPLIED_CHAIN_LENGTH) continue

            // Keyframed source point: worldPos[srcIdx] + worldRot[srcIdx].rotate(sourceOffset)
            val s3 = srcIdx * 3
            val s4 = srcIdx * 4
            val sqx = worldRot[s4]; val sqy = worldRot[s4 + 1]; val sqz = worldRot[s4 + 2]; val sqw = worldRot[s4 + 3]
            val sox = c.sourceOffset.x; val soy = c.sourceOffset.y; val soz = c.sourceOffset.z
            val stx0 = 2f * (sqy * soz - sqz * soy)
            val sty0 = 2f * (sqz * sox - sqx * soz)
            val stz0 = 2f * (sqx * soy - sqy * sox)
            val ksx = worldPos[s3] + sox + sqw * stx0 + (sqy * stz0 - sqz * sty0)
            val ksy = worldPos[s3 + 1] + soy + sqw * sty0 + (sqz * stx0 - sqx * stz0)
            val ksz = worldPos[s3 + 2] + soz + sqw * stz0 + (sqx * sty0 - sqy * stx0)

            // Target point: worldPos[tgtIdx] + worldRot[tgtIdx].rotate(targetOffset)
            val t3 = tgtIdx * 3
            val t4 = tgtIdx * 4
            val tqx = worldRot[t4]; val tqy = worldRot[t4 + 1]; val tqz = worldRot[t4 + 2]; val tqw = worldRot[t4 + 3]
            val tox = c.targetOffset.x; val toy = c.targetOffset.y; val toz = c.targetOffset.z
            val ttx0 = 2f * (tqy * toz - tqz * toy)
            val tty0 = 2f * (tqz * tox - tqx * toz)
            val ttz0 = 2f * (tqx * toy - tqy * tox)
            var tx = worldPos[t3] + tox + tqw * ttx0 + (tqy * ttz0 - tqz * tty0)
            var ty = worldPos[t3 + 1] + toy + tqw * tty0 + (tqz * ttx0 - tqx * ttz0)
            var tz = worldPos[t3 + 2] + toz + tqw * ttz0 + (tqx * tty0 - tqy * ttx0)

            if (c.constraintType == CONSTRAINT_TYPE_PLANE) {
                var nx = tx - worldPos[t3]
                var ny = ty - worldPos[t3 + 1]
                var nz = tz - worldPos[t3 + 2]
                var nLen = kotlin.math.sqrt(nx * nx + ny * ny + nz * nz)
                if (nLen < 1e-9f) {
                    val nsx = -sox; val nsy = -soy; val nsz = -soz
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
                    nx *= inv; ny *= inv; nz *= inv
                } else {
                    nx = 0f; ny = 0f; nz = 1f
                }
                val proj = (tx - ksx) * nx + (ty - ksy) * ny + (tz - ksz) * nz
                tx = ksx + nx * proj
                ty = ksy + ny * proj
                tz = ksz + nz * proj
            }

            val stx = tx - ksx
            val sty = ty - ksy
            val stz = tz - ksz

            if (chainLength == 0) {
                val parentIdx = parentIndex[srcIdx]
                val wx = stx * easeWeight
                val wy = sty * easeWeight
                val wz = stz * easeWeight
                val dx: Float
                val dy: Float
                val dz: Float
                if (parentIdx < 0) {
                    dx = wx; dy = wy; dz = wz
                } else {
                    val p4 = parentIdx * 4
                    // Rotate by parentRot.inverse() = (-pqx, -pqy, -pqz, pqw)
                    val iqX = -worldRot[p4]; val iqY = -worldRot[p4 + 1]; val iqZ = -worldRot[p4 + 2]; val iqW = worldRot[p4 + 3]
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
                AvatarRig.runTransformFk(workspace, pelvisZ, startIdx = srcIdx)
                continue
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
            if (!chainOk) continue
            val rootIdx = chain[chainLength]
            val root3 = rootIdx * 3
            val rootX = worldPos[root3]; val rootY = worldPos[root3 + 1]; val rootZ = worldPos[root3 + 2]

            // Segment lengths from current (keyframed) world positions.
            val c1 = chain[1] * 3
            val l0x = worldPos[c1] - ksx; val l0y = worldPos[c1 + 1] - ksy; val l0z = worldPos[c1 + 2] - ksz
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
            val s0x = ksx - worldPos[c0]; val s0y = ksy - worldPos[c0 + 1]; val s0z = ksz - worldPos[c0 + 2]
            val totalLength = sumLengths + kotlin.math.sqrt(s0x * s0x + s0y * s0y + s0z * s0z)
            if (totalLength <= 1e-9f) continue
            for (j in 1 until chainLength) {
                fractions[j] = jointLengths[j] / totalLength
            }

            // Reachability check.
            val rdx = rootX - tx; val rdy = rootY - ty; val rdz = rootZ - tz
            val toTargetSq = rdx * rdx + rdy * rdy + rdz * rdz
            val reachable = toTargetSq * UNREACHABLE_SLOP <= totalLength * totalLength
            val weight = if (reachable) easeWeight else 0f
            if (weight <= 1e-4f) continue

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
                    val px = solvePos[j3]; val py = solvePos[j3 + 1]; val pz = solvePos[j3 + 2]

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
                val cqx = worldRot[cur4]; val cqy = worldRot[cur4 + 1]; val cqz = worldRot[cur4 + 2]; val cqw = worldRot[cur4 + 3]

                val prev3 = (j - 1) * 3
                val j3 = j * 3
                val tax = solvePos[prev3] - solvePos[j3]
                val tay = solvePos[prev3 + 1] - solvePos[j3 + 1]
                val taz = solvePos[prev3 + 2] - solvePos[j3 + 2]

                val cax: Float
                val cay: Float
                val caz: Float
                if (j == 1) {
                    val liveSqx = worldRot[s4]; val liveSqy = worldRot[s4 + 1]; val liveSqz = worldRot[s4 + 2]; val liveSqw = worldRot[s4 + 3]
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
                var fx = 0f; var fy = 0f; var fz = 0f; var fw = 1f
                val caLen = kotlin.math.sqrt(cax * cax + cay * cay + caz * caz)
                val taLen = kotlin.math.sqrt(tax * tax + tay * tay + taz * taz)
                if (caLen >= 1e-9f && taLen >= 1e-9f) {
                    val fnx = cax / caLen; val fny = cay / caLen; val fnz = caz / caLen
                    val tnx = tax / taLen; val tny = tay / taLen; val tnz = taz / taLen
                    val dot = (fnx * tnx + fny * tny + fnz * tnz).coerceIn(-1f, 1f)
                    if (dot <= 1f - 1e-6f) {
                        if (dot < -1f + 1e-6f) {
                            val ax: Float; val ay: Float; val az: Float
                            if (kotlin.math.abs(fnx) < 0.9f) {
                                // (1, 0, 0) x f = (0, -fnz, fny)
                                ax = 0f; ay = -fnz; az = fny
                            } else {
                                // (0, 1, 0) x f = (fnz, 0, -fnx)
                                ax = fnz; ay = 0f; az = -fnx
                            }
                            val aLen = kotlin.math.sqrt(ax * ax + ay * ay + az * az)
                            if (aLen > 1e-12f) {
                                val inv = 1f / aLen
                                fx = ax * inv; fy = ay * inv; fz = az * inv; fw = 0f
                            } else {
                                fx = 0f; fy = 0f; fz = 1f; fw = 0f
                            }
                        } else {
                            val cx = fny * tnz - fnz * tny
                            val cy = fnz * tnx - fnx * tnz
                            val cz = fnx * tny - fny * tnx
                            val cw = 1f + dot
                            val qLen = kotlin.math.sqrt(cx * cx + cy * cy + cz * cz + cw * cw)
                            if (qLen > 1e-6f) {
                                val inv = 1f / qLen
                                fx = cx * inv; fy = cy * inv; fz = cz * inv; fw = cw * inv
                            }
                        }
                    }
                }

                // targetWorldRot = curRot * fixup
                val twx = cqw * fx + cqx * fw + cqy * fz - cqz * fy
                val twy = cqw * fy - cqx * fz + cqy * fw + cqz * fx
                val twz = cqw * fz + cqx * fy - cqy * fx + cqz * fw
                val tww = cqw * fw - cqx * fx - cqy * fy - cqz * fz

                // targetLocal = targetWorldRot * parentRot.inverse()
                val parentIdx = parentIndex[curIdx]
                var tlx: Float; var tly: Float; var tlz: Float; var tlw: Float
                if (parentIdx < 0) {
                    tlx = twx; tly = twy; tlz = twz; tlw = tww
                } else {
                    val p4 = parentIdx * 4
                    val ipx = -worldRot[p4]; val ipy = -worldRot[p4 + 1]; val ipz = -worldRot[p4 + 2]; val ipw = worldRot[p4 + 3]
                    tlx = tww * ipx + twx * ipw + twy * ipz - twz * ipy
                    tly = tww * ipy - twx * ipz + twy * ipw + twz * ipx
                    tlz = tww * ipz + twx * ipy - twy * ipx + twz * ipw
                    tlw = tww * ipw - twx * ipx - twy * ipy - twz * ipz
                }

                if (weight < 1f - 1e-6f) {
                    val ax = localRot[cur4]; val ay = localRot[cur4 + 1]; val az = localRot[cur4 + 2]; val aw = localRot[cur4 + 3]
                    var bx = tlx; var by = tly; var bz = tlz; var bw = tlw
                    if (ax * bx + ay * by + az * bz + aw * bw < 0f) {
                        bx = -bx; by = -by; bz = -bz; bw = -bw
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
            var elx: Float; var ely: Float; var elz: Float; var elw: Float
            if (endParentIdx < 0) {
                elx = endBeforeX; ely = endBeforeY; elz = endBeforeZ; elw = endBeforeW
            } else {
                val ep4 = endParentIdx * 4
                val ipx = -worldRot[ep4]; val ipy = -worldRot[ep4 + 1]; val ipz = -worldRot[ep4 + 2]; val ipw = worldRot[ep4 + 3]
                elx = endBeforeW * ipx + endBeforeX * ipw + endBeforeY * ipz - endBeforeZ * ipy
                ely = endBeforeW * ipy - endBeforeX * ipz + endBeforeY * ipw + endBeforeZ * ipx
                elz = endBeforeW * ipz + endBeforeX * ipy - endBeforeY * ipx + endBeforeZ * ipw
                elw = endBeforeW * ipw - endBeforeX * ipx - endBeforeY * ipy - endBeforeZ * ipz
            }
            val elLen = kotlin.math.sqrt(elx * elx + ely * ely + elz * elz + elw * elw)
            if (elLen > 1e-6f) {
                val inv = 1f / elLen
                elx *= inv; ely *= inv; elz *= inv; elw *= inv
            } else {
                elx = 0f; ely = 0f; elz = 0f; elw = 1f
            }
            if (weight < 1f - 1e-6f) {
                val ax = localRot[e4]; val ay = localRot[e4 + 1]; val az = localRot[e4 + 2]; val aw = localRot[e4 + 3]
                if (ax * elx + ay * ely + az * elz + aw * elw < 0f) {
                    elx = -elx; ely = -ely; elz = -elz; elw = -elw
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
            AvatarRig.runTransformFk(workspace, pelvisZ, startIdx = endIdx)
        }
    }
}
