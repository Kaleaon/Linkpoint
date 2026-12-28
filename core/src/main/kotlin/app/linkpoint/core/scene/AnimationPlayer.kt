package app.linkpoint.core.scene

import java.util.UUID
import kotlin.math.sqrt

/**
 * Blended per-joint local overrides produced by [AnimationPlayer] from all concurrently
 * playing `.anim` assets for one avatar or animesh object.
 */
data class BlendedPose(
    /** Per-joint local rotation overrides (combined by priority and ease weights). */
    val rotations: Map<String, Quat> = emptyMap(),
    /** Per-joint local position offset overrides in meters (avatar-root rest scale). */
    val positions: Map<String, Vec3> = emptyMap(),
    /** True when at least one real `.anim` track contributed to this pose. */
    val hasActiveKeyframeTracks: Boolean = false,
    /**
     * Live `.anim` joint constraints with the animation-sample time each
     * applies at, for [AnimConstraints] to solve after forward kinematics in
     * [AvatarRig.computePose]. Empty when no live animation carries one.
     */
    val constraints: List<AnimConstraints.ConstraintApplication> = emptyList(),
    /** Highest contributing `.anim` joint priority for each touched joint. */
    val jointPriorities: Map<String, Int> = emptyMap(),
    /** Total claimed weight at the highest contributing priority for each touched joint. */
    val jointWeights: Map<String, Float> = emptyMap(),
    /** Total accumulated position blend weight in `[0, 1]` for each joint in [positions]. */
    val positionWeights: Map<String, Float> = emptyMap(),
)

/**
 * Multi-track priority and ease-in / ease-out animation player for a single avatar or Animesh.
 *
 * Mirrors Second Life's `LLMotionController` blending rules:
 * - Newly activated animations ramp smoothly from weight 0 → 1 over `easeInDuration`.
 * - Stopped animations remain active while ramping 1 → 0 over `easeOutDuration`, then expire.
 * - For each joint, higher-priority tracks dominate; equal-priority tracks blend smoothly
 *   according to their ease weights, and partial ease (< 1) cross-fades onto lower-priority
 *   tracks or the underlying procedural locomotion pose.
 */
class AnimationPlayer {
    internal class ActiveTrack(
        val id: UUID,
        var sequenceId: Int,
        var startTimeSec: Float? = null,
        var assetResolved: Boolean = false,
        var stopTimeSec: Float? = null,
        var stopSampleTimeSec: Float? = null,
        var syncGeneration: Int = 0,
        var autoStopped: Boolean = false,
        var completed: Boolean = false,
        var removedFromSync: Boolean = false,
    )

    private val tracks = LinkedHashMap<UUID, ActiveTrack>()
    private val trackList = ArrayList<ActiveTrack>(INITIAL_TRACK_CAPACITY)
    private var nextSyntheticSeq = 0
    private var syncGeneration: Int = 0

    // Reusable flat scratch buffers for zero-allocation `evaluateInto`.
    private var liveAnims = arrayOfNulls<KeyframeAnim>(INITIAL_TRACK_CAPACITY)
    private var liveSequenceIds = IntArray(INITIAL_TRACK_CAPACITY)
    private var liveSampleTimes = FloatArray(INITIAL_TRACK_CAPACITY)
    private var liveWeights = FloatArray(INITIAL_TRACK_CAPACITY)

    private val jointCount = AvatarRig.JOINTS.size
    private val rotHead = IntArray(jointCount) { -1 }
    private val rotTouched = IntArray(jointCount)
    private val posHead = IntArray(jointCount) { -1 }
    private val posTouched = IntArray(jointCount)

    private var rotPri = IntArray(INITIAL_ROT_POOL_CAPACITY)
    private var rotSeq = IntArray(INITIAL_ROT_POOL_CAPACITY)
    private var rotWeight = FloatArray(INITIAL_ROT_POOL_CAPACITY)
    private var rotQuat = FloatArray(INITIAL_ROT_POOL_CAPACITY * 4)
    private var rotNext = IntArray(INITIAL_ROT_POOL_CAPACITY)

    private var posPri = IntArray(INITIAL_POS_POOL_CAPACITY)
    private var posSeq = IntArray(INITIAL_POS_POOL_CAPACITY)
    private var posWeight = FloatArray(INITIAL_POS_POOL_CAPACITY)
    private var posVec = FloatArray(INITIAL_POS_POOL_CAPACITY * 3)
    private var posNext = IntArray(INITIAL_POS_POOL_CAPACITY)

    private var rotPoolSize = 0
    private var rotTouchedCount = 0
    private var posPoolSize = 0
    private var posTouchedCount = 0

    private val quatScratch = FloatArray(4)

    /** True when at least one active or easing-out track is registered. */
    fun hasTracks(): Boolean {
        for (i in trackList.indices) {
            if (!trackList[i].completed) return true
        }
        return false
    }

    private fun nextSyncGeneration(): Int {
        var gen = ++syncGeneration
        if (gen == 0) {
            for (i in trackList.indices) {
                trackList[i].syncGeneration = 0
            }
            gen = 1
            syncGeneration = 1
        }
        return gen
    }

    private fun pruneMissingTracks(gen: Int, nowSec: Float) {
        var idx = 0
        while (idx < trackList.size) {
            val track = trackList[idx]
            if (track.syncGeneration != gen) {
                if (!track.assetResolved || track.completed) {
                    val _ = tracks.remove(track.id)
                    val _ = trackList.removeAt(idx)
                    continue
                } else {
                    track.removedFromSync = true
                    if (track.stopTimeSec == null) {
                        track.stopTimeSec = nowSec
                    }
                }
            }
            idx++
        }
    }

    /** Sync the player's track set against the simulator's currently active animation UUID list. */
    fun syncActive(activeIds: List<UUID>, nowSec: Float) {
        val gen = nextSyncGeneration()
        for (i in activeIds.indices) {
            val id = activeIds[i]
            val existing = tracks[id]
            if (existing == null) {
                val created = ActiveTrack(
                    id = id,
                    sequenceId = ++nextSyntheticSeq,
                    startTimeSec = nowSec,
                    syncGeneration = gen,
                )
                tracks[id] = created
                trackList.add(created)
            } else {
                existing.syncGeneration = gen
                existing.removedFromSync = false
                if (existing.stopTimeSec != null && !existing.completed && !existing.autoStopped) {
                    // Re-triggered before ease-out finished: resume cleanly.
                    existing.stopTimeSec = null
                    existing.stopSampleTimeSec = null
                }
            }
        }
        pruneMissingTracks(gen, nowSec)
    }

    /**
     * Sync the player's track set against `(UUID, AnimSequenceID)` pairs from `AvatarAnimation`.
     *
     * When an already-active UUID arrives with a strictly higher `sequenceId`, its playback timer
     * resets so the re-triggered animation plays from `t = 0`. Tracks removed before their `.anim`
     * asset ever resolves are pruned immediately instead of entering ease-out.
     */
    fun syncActiveSequenced(activeAnims: List<Pair<UUID, Int>>, nowSec: Float) {
        val gen = nextSyncGeneration()
        for (i in activeAnims.indices) {
            val pair = activeAnims[i]
            val id = pair.first
            val seqId = pair.second
            val existing = tracks[id]
            if (existing == null) {
                val created = ActiveTrack(
                    id = id,
                    sequenceId = seqId,
                    startTimeSec = nowSec,
                    syncGeneration = gen,
                )
                tracks[id] = created
                trackList.add(created)
            } else if (existing.syncGeneration != gen) {
                existing.syncGeneration = gen
                existing.removedFromSync = false
                if (seqId > existing.sequenceId) {
                    existing.sequenceId = seqId
                    existing.startTimeSec = nowSec
                    existing.assetResolved = false
                    existing.stopTimeSec = null
                    existing.stopSampleTimeSec = null
                    existing.autoStopped = false
                    existing.completed = false
                } else if (existing.stopTimeSec != null && !existing.completed && !existing.autoStopped) {
                    // Re-triggered before ease-out finished: resume cleanly.
                    existing.stopTimeSec = null
                    existing.stopSampleTimeSec = null
                }
            } else if (seqId > existing.sequenceId) {
                existing.sequenceId = seqId
                existing.startTimeSec = nowSec
                existing.assetResolved = false
                existing.stopTimeSec = null
                existing.stopSampleTimeSec = null
                existing.autoStopped = false
                existing.completed = false
                existing.removedFromSync = false
            }
        }
        pruneMissingTracks(gen, nowSec)
    }

    /** Currently active + easing-out animation UUIDs. */
    fun trackIds(): Set<UUID> {
        val result = LinkedHashSet<UUID>()
        for (i in trackList.indices) {
            val track = trackList[i]
            if (!track.completed) {
                val _ = result.add(track.id)
            }
        }
        return result
    }

    private inline fun forEachLiveTrack(
        nowSec: Float,
        resolve: (UUID) -> KeyframeAnim?,
        onLive: (anim: KeyframeAnim, sequenceId: Int, sampleTime: Float, weight: Float) -> Unit,
    ) {
        var idx = 0
        while (idx < trackList.size) {
            val track = trackList[idx]
            if (track.completed) {
                idx++
                continue
            }
            val anim = resolve(track.id)
            if (anim == null) {
                // Asset is still downloading/decoding: clear any tentative start timestamp so
                // playback starts from t = 0 on the first frame the decoded clip resolves.
                if (!track.assetResolved) {
                    track.startTimeSec = null
                }
                idx++
                continue
            }
            track.assetResolved = true
            val startAt = track.startTimeSec ?: nowSec.also { track.startTimeSec = it }
            val elapsed = (nowSec - startAt).coerceAtLeast(0f)

            // Non-looping animations auto-stop once they reach their end.
            val safeDur = anim.safeDuration()
            if (!anim.loop && safeDur > 0f && elapsed >= safeDur && track.stopTimeSec == null) {
                track.stopTimeSec = startAt + safeDur
                track.autoStopped = true
            }

            val easeInW = if (anim.easeInDuration.isFinite() && anim.easeInDuration > 1e-4f) {
                (elapsed / anim.easeInDuration).coerceIn(0f, 1f)
            } else {
                1f
            }

            val stopAt = track.stopTimeSec
            val easeOutW: Float
            val sampleTime: Float
            if (stopAt != null) {
                val sinceStop = (nowSec - stopAt).coerceAtLeast(0f)
                val stopSample = if (anim.hasLoopOutro()) {
                    track.stopSampleTimeSec ?: anim.sampleTime((stopAt - startAt).coerceAtLeast(0f))
                        .also { track.stopSampleTimeSec = it }
                } else {
                    null
                }
                val outroRemaining = if (stopSample != null) anim.loopOutroRemainingSec(stopSample) else 0f
                val easeOutElapsed = sinceStop - outroRemaining
                val safeEaseOut = if (anim.easeOutDuration.isFinite() && anim.easeOutDuration > 0f) {
                    anim.easeOutDuration.coerceAtMost(KeyframeAnim.MAX_SAFE_OUTRO_SEC)
                } else {
                    0f
                }
                if (easeOutElapsed >= 0f && (safeEaseOut <= 1e-4f || easeOutElapsed >= safeEaseOut)) {
                    if (track.removedFromSync || !track.autoStopped) {
                        val _ = tracks.remove(track.id)
                        val _ = trackList.removeAt(idx)
                    } else {
                        track.completed = true
                        idx++
                    }
                    continue
                }
                easeOutW = if (easeOutElapsed <= 0f || safeEaseOut <= 1e-4f) {
                    1f
                } else {
                    (1f - easeOutElapsed / safeEaseOut).coerceIn(0f, 1f)
                }
                sampleTime = if (stopSample != null) {
                    anim.sampleTime(elapsed, stopSampleTimeSec = stopSample, sinceStopSec = sinceStop)
                } else {
                    anim.sampleTime(elapsed)
                }
            } else {
                easeOutW = 1f
                sampleTime = anim.sampleTime(elapsed)
            }

            val weight = (easeInW * easeOutW).coerceIn(0f, 1f)
            if (weight <= 1e-4f) {
                idx++
                continue
            }

            onLive(anim, track.sequenceId, sampleTime, weight)
            idx++
        }
    }

    /**
     * Evaluate all loaded animations at [nowSec] directly into [workspace]'s flat primitive
     * buffers with zero per-tick heap allocations in steady state, pruning finished non-looping
     * and fully-eased-out tracks.
     *
     * Expects `workspace.localRot` to already contain the underlying procedural locomotion pose
     * (via [AvatarRig.writeProceduralLocalRotationsInto]). Partially-eased tracks cross-fade
     * directly against `workspace.localRot` and write normalized blended rotations back into
     * `workspace.localRot`. Blended position offsets and active constraints are written into
     * [workspace]'s flat animation buffers for [AvatarRig.computePoseInto] (`useWorkspaceAnim = true`).
     *
     * Returns `true` if at least one keyframe rotation or position contribution was applied.
     */
    fun evaluateInto(
        nowSec: Float,
        workspace: AvatarPoseWorkspace,
        resolve: (UUID) -> KeyframeAnim?,
    ): Boolean {
        workspace.clearAnimWorkspace()
        if (trackList.isEmpty()) return false

        var liveCount = 0
        forEachLiveTrack(nowSec, resolve) { anim, sequenceId, sampleTime, weight ->
            ensureLiveCapacity(liveCount + 1)
            liveAnims[liveCount] = anim
            liveSequenceIds[liveCount] = sequenceId
            liveSampleTimes[liveCount] = sampleTime
            liveWeights[liveCount] = weight
            liveCount++
        }

        if (liveCount == 0) return false

        rotPoolSize = 0
        rotTouchedCount = 0
        posPoolSize = 0
        posTouchedCount = 0

        for (s in 0 until liveCount) {
            val anim = liveAnims[s]!!
            val seqId = liveSequenceIds[s]
            val sampleTime = liveSampleTimes[s]
            val weight = liveWeights[s]
            val basePriority = anim.basePriority
            val joints = anim.joints
            for (ji in joints.indices) {
                val jt = joints[ji]
                val jIdx = jt.jointIndex
                if (jIdx < 0) continue
                val pri = if (jt.priority >= 0) jt.priority else basePriority

                if (jt.rotations.isNotEmpty()) {
                    ensureRotPoolCapacity(rotPoolSize + 1)
                    if (anim.sampleRotationInto(jt, sampleTime, rotQuat, rotPoolSize * 4)) {
                        linkRotPoolNode(jIdx, pri, seqId, weight)
                    }
                }

                if (jt.positions.isNotEmpty()) {
                    ensurePosPoolCapacity(posPoolSize + 1)
                    if (anim.samplePositionInto(jt, sampleTime, posVec, posPoolSize * 3)) {
                        linkPosPoolNode(jIdx, pri, seqId, weight)
                    }
                }
            }

            val synthPri = synthesizedPriority(basePriority)
            anim.resolvedHandPose?.let { addSynthesizedPoseIntoPools(it, synthPri, seqId, weight) }
            anim.resolvedEmotePose?.let { addSynthesizedPoseIntoPools(it, synthPri, seqId, weight) }
        }

        var anyApplied = false
        val localRot = workspace.localRot
        val scratch = quatScratch

        for (t in 0 until rotTouchedCount) {
            val jIdx = rotTouched[t]
            val j4 = jIdx * 4
            var accX = 0f
            var accY = 0f
            var accZ = 0f
            var accW = 1f
            var remaining = 1f
            var totalApplied = 0f
            var topPri = Int.MIN_VALUE
            var topWeight = 0f
            var cur = rotHead[jIdx]
            rotHead[jIdx] = -1
            while (cur != -1) {
                if (remaining <= 1e-4f) break
                val take = (rotWeight[cur] * remaining).coerceIn(0f, remaining)
                if (take > 1e-6f) {
                    val curPri = rotPri[cur]
                    if (topWeight <= 0f) {
                        topPri = curPri
                        topWeight = take
                    } else if (curPri == topPri) {
                        topWeight += take
                    }
                    val c4 = cur * 4
                    if (totalApplied <= 1e-4f) {
                        accX = rotQuat[c4]
                        accY = rotQuat[c4 + 1]
                        accZ = rotQuat[c4 + 2]
                        accW = rotQuat[c4 + 3]
                    } else {
                        val ratio = take / (totalApplied + take)
                        KeyframeAnim.slerpQuatInto(
                            accX,
                            accY,
                            accZ,
                            accW,
                            rotQuat[c4],
                            rotQuat[c4 + 1],
                            rotQuat[c4 + 2],
                            rotQuat[c4 + 3],
                            ratio,
                            scratch,
                            0,
                        )
                        accX = scratch[0]
                        accY = scratch[1]
                        accZ = scratch[2]
                        accW = scratch[3]
                    }
                    totalApplied += take
                    remaining -= take
                }
                cur = rotNext[cur]
            }
            if (totalApplied > 1e-4f) {
                if (remaining > 1e-4f) {
                    KeyframeAnim.slerpQuatInto(
                        localRot[j4],
                        localRot[j4 + 1],
                        localRot[j4 + 2],
                        localRot[j4 + 3],
                        accX,
                        accY,
                        accZ,
                        accW,
                        totalApplied.coerceIn(0f, 1f),
                        scratch,
                        0,
                    )
                    accX = scratch[0]
                    accY = scratch[1]
                    accZ = scratch[2]
                    accW = scratch[3]
                }
                val len = sqrt(accX * accX + accY * accY + accZ * accZ + accW * accW)
                if (len > 1e-6f) {
                    val inv = 1f / len
                    localRot[j4] = accX * inv
                    localRot[j4 + 1] = accY * inv
                    localRot[j4 + 2] = accZ * inv
                    localRot[j4 + 3] = accW * inv
                } else {
                    localRot[j4] = 0f
                    localRot[j4 + 1] = 0f
                    localRot[j4 + 2] = 0f
                    localRot[j4 + 3] = 1f
                }
                if (topWeight > 1e-4f) {
                    workspace.recordAnimJointOwnership(jIdx, topPri, topWeight)
                }
                anyApplied = true
            }
        }

        var animPosCount = 0
        val animPosJointIndices = workspace.animPosJointIndices
        val animPos = workspace.animPos
        val animPosWeights = workspace.animPosWeights
        for (t in 0 until posTouchedCount) {
            val jIdx = posTouched[t]
            var rx = 0f
            var ry = 0f
            var rz = 0f
            var remaining = 1f
            var totalApplied = 0f
            var topPri = Int.MIN_VALUE
            var topWeight = 0f
            var cur = posHead[jIdx]
            posHead[jIdx] = -1
            while (cur != -1) {
                if (remaining <= 1e-4f) break
                val take = (posWeight[cur] * remaining).coerceIn(0f, remaining)
                if (take > 1e-6f) {
                    val curPri = posPri[cur]
                    if (topWeight <= 0f) {
                        topPri = curPri
                        topWeight = take
                    } else if (curPri == topPri) {
                        topWeight += take
                    }
                    val c3 = cur * 3
                    rx += posVec[c3] * take
                    ry += posVec[c3 + 1] * take
                    rz += posVec[c3 + 2] * take
                    totalApplied += take
                    remaining -= take
                }
                cur = posNext[cur]
            }
            if (totalApplied > 1e-4f) {
                animPosJointIndices[animPosCount] = jIdx
                val k3 = animPosCount * 3
                animPos[k3] = rx
                animPos[k3 + 1] = ry
                animPos[k3 + 2] = rz
                animPosWeights[animPosCount] = totalApplied.coerceIn(0f, 1f)
                animPosCount++
                if (topWeight > 1e-4f) {
                    workspace.recordAnimJointOwnership(jIdx, topPri, topWeight)
                }
                anyApplied = true
            }
        }
        workspace.animPosCount = animPosCount

        for (s in 0 until liveCount) {
            val anim = liveAnims[s]!!
            val constraints = anim.constraints
            if (constraints.isNotEmpty()) {
                val sampleTime = liveSampleTimes[s]
                val priority = anim.basePriority
                val seqId = liveSequenceIds[s]
                val weight = liveWeights[s]
                for (ci in constraints.indices) {
                    workspace.appendAnimConstraint(constraints[ci], sampleTime, priority, seqId, weight)
                }
            }
            liveAnims[s] = null
        }
        workspace.sortAnimConstraints()

        return anyApplied
    }

    private fun linkRotPoolNode(jIdx: Int, pri: Int, seqId: Int, weight: Float) {
        val node = rotPoolSize++
        rotPri[node] = pri
        rotSeq[node] = seqId
        rotWeight[node] = weight
        val head = rotHead[jIdx]
        if (head == -1) {
            rotHead[jIdx] = node
            rotNext[node] = -1
            rotTouched[rotTouchedCount++] = jIdx
        } else {
            // Insert in stable descending `(priority, sequenceId)` order.
            var prev = -1
            var cur = head
            while (cur != -1 && (rotPri[cur] > pri || (rotPri[cur] == pri && rotSeq[cur] >= seqId))) {
                prev = cur
                cur = rotNext[cur]
            }
            rotNext[node] = cur
            if (prev == -1) {
                rotHead[jIdx] = node
            } else {
                rotNext[prev] = node
            }
        }
    }

    private fun linkPosPoolNode(jIdx: Int, pri: Int, seqId: Int, weight: Float) {
        val node = posPoolSize++
        posPri[node] = pri
        posSeq[node] = seqId
        posWeight[node] = weight
        val head = posHead[jIdx]
        if (head == -1) {
            posHead[jIdx] = node
            posNext[node] = -1
            posTouched[posTouchedCount++] = jIdx
        } else {
            // Insert in stable descending `(priority, sequenceId)` order.
            var prev = -1
            var cur = head
            while (cur != -1 && (posPri[cur] > pri || (posPri[cur] == pri && posSeq[cur] >= seqId))) {
                prev = cur
                cur = posNext[cur]
            }
            posNext[node] = cur
            if (prev == -1) {
                posHead[jIdx] = node
            } else {
                posNext[prev] = node
            }
        }
    }

    private fun addSynthesizedPoseIntoPools(
        pose: SynthesizedPose,
        pri: Int,
        seqId: Int,
        weight: Float,
    ) {
        val rotIndices = pose.rotJointIndices
        val rotQuats = pose.rotQuats
        for (i in rotIndices.indices) {
            val jIdx = rotIndices[i]
            ensureRotPoolCapacity(rotPoolSize + 1)
            val dst = rotPoolSize * 4
            val src = i * 4
            rotQuat[dst] = rotQuats[src]
            rotQuat[dst + 1] = rotQuats[src + 1]
            rotQuat[dst + 2] = rotQuats[src + 2]
            rotQuat[dst + 3] = rotQuats[src + 3]
            linkRotPoolNode(jIdx, pri, seqId, weight)
        }
        val posIndices = pose.posJointIndices
        val posVecs = pose.posVecs
        for (i in posIndices.indices) {
            val jIdx = posIndices[i]
            ensurePosPoolCapacity(posPoolSize + 1)
            val dst = posPoolSize * 3
            val src = i * 3
            posVec[dst] = posVecs[src]
            posVec[dst + 1] = posVecs[src + 1]
            posVec[dst + 2] = posVecs[src + 2]
            linkPosPoolNode(jIdx, pri, seqId, weight)
        }
    }

    private fun ensureLiveCapacity(needed: Int) {
        if (needed <= liveAnims.size) return
        val newCap = maxOf(liveAnims.size * 2, needed)
        liveAnims = liveAnims.copyOf(newCap)
        liveSequenceIds = liveSequenceIds.copyOf(newCap)
        liveSampleTimes = liveSampleTimes.copyOf(newCap)
        liveWeights = liveWeights.copyOf(newCap)
    }

    private fun ensureRotPoolCapacity(needed: Int) {
        if (needed <= rotPri.size) return
        val newCap = maxOf(rotPri.size * 2, needed)
        rotPri = rotPri.copyOf(newCap)
        rotSeq = rotSeq.copyOf(newCap)
        rotWeight = rotWeight.copyOf(newCap)
        rotQuat = rotQuat.copyOf(newCap * 4)
        rotNext = rotNext.copyOf(newCap)
    }

    private fun ensurePosPoolCapacity(needed: Int) {
        if (needed <= posPri.size) return
        val newCap = maxOf(posPri.size * 2, needed)
        posPri = posPri.copyOf(newCap)
        posSeq = posSeq.copyOf(newCap)
        posWeight = posWeight.copyOf(newCap)
        posVec = posVec.copyOf(newCap * 3)
        posNext = posNext.copyOf(newCap)
    }

    /**
     * Evaluate all loaded animations at [nowSec] using [resolve] to look up decoded [KeyframeAnim]s,
     * pruning finished non-looping / fully-eased-out tracks.
     *
     * [baseRotations] is the underlying procedural pose (see
     * [AvatarRig.proceduralLocalRotations]): animation tracks accumulate strictly in descending
     * `(jointPriority, sequenceId)` order, and only the leftover `remaining` weight after all
     * active tracks is blended from [baseRotations] (falling back to [Quat.IDENTITY]).
     */
    fun evaluate(
        nowSec: Float,
        baseRotations: Map<String, Quat> = emptyMap(),
        resolve: (UUID) -> KeyframeAnim?,
    ): BlendedPose {
        if (trackList.isEmpty()) return BlendedPose()

        data class Sample(
            val anim: KeyframeAnim,
            val sequenceId: Int,
            val sampleTime: Float,
            val weight: Float,
        )

        val live = ArrayList<Sample>(trackList.size)
        forEachLiveTrack(nowSec, resolve) { anim, sequenceId, sampleTime, weight ->
            live += Sample(anim, sequenceId, sampleTime, weight)
        }

        if (live.isEmpty()) return BlendedPose()

        // Sort highest joint priority first, then highest AnimSequenceID so newer overrides older.
        data class JointRotContrib(val priority: Int, val sequenceId: Int, val weight: Float, val rot: Quat)
        data class JointPosContrib(val priority: Int, val sequenceId: Int, val weight: Float, val pos: Vec3)

        val rotContribs = HashMap<String, ArrayList<JointRotContrib>>()
        val posContribs = HashMap<String, ArrayList<JointPosContrib>>()

        for (s in live) {
            for (jt in s.anim.joints) {
                val pri = if (jt.priority >= 0) jt.priority else s.anim.basePriority
                s.anim.sampleRotation(jt, s.sampleTime)?.let { q ->
                    rotContribs.getOrPut(jt.name) { ArrayList(2) }
                        .add(JointRotContrib(pri, s.sequenceId, s.weight, q))
                }
                s.anim.samplePosition(jt, s.sampleTime)?.let { p ->
                    posContribs.getOrPut(jt.name) { ArrayList(2) }
                        .add(JointPosContrib(pri, s.sequenceId, s.weight, p))
                }
            }
            val synthPri = synthesizedPriority(s.anim.basePriority)
            fun appendSynth(pose: SynthesizedPose) {
                val rotNames = pose.rotJointNames
                val rotQuats = pose.rotQuats
                for (i in rotNames.indices) {
                    val o = i * 4
                    rotContribs.getOrPut(rotNames[i]) { ArrayList(2) }
                        .add(JointRotContrib(synthPri, s.sequenceId, s.weight, Quat(rotQuats[o], rotQuats[o + 1], rotQuats[o + 2], rotQuats[o + 3])))
                }
                val posNames = pose.posJointNames
                val posVecs = pose.posVecs
                for (i in posNames.indices) {
                    val o = i * 3
                    posContribs.getOrPut(posNames[i]) { ArrayList(2) }
                        .add(JointPosContrib(synthPri, s.sequenceId, s.weight, Vec3(posVecs[o], posVecs[o + 1], posVecs[o + 2])))
                }
            }
            s.anim.resolvedHandPose?.let(::appendSynth)
            s.anim.resolvedEmotePose?.let(::appendSynth)
        }

        val finalRots = HashMap<String, Quat>(rotContribs.size)
        val jointPriorities = HashMap<String, Int>(rotContribs.size + posContribs.size)
        val jointWeights = HashMap<String, Float>(rotContribs.size + posContribs.size)

        fun recordOwnership(joint: String, priority: Int, weight: Float) {
            val clamped = weight.coerceIn(0f, 1f)
            if (clamped <= 1e-4f) return
            val curPri = jointPriorities[joint]
            val curW = jointWeights[joint] ?: 0f
            if (curPri == null || curW <= 0f || priority > curPri) {
                jointPriorities[joint] = priority
                jointWeights[joint] = clamped
            } else if (priority == curPri && clamped > curW) {
                jointWeights[joint] = clamped
            }
        }

        for ((joint, list) in rotContribs) {
            list.sortWith(compareByDescending<JointRotContrib> { it.priority }.thenByDescending { it.sequenceId })
            var acc = Quat.IDENTITY
            var remaining = 1f
            var totalApplied = 0f
            var topPri = Int.MIN_VALUE
            var topWeight = 0f
            for (c in list) {
                if (remaining <= 1e-4f) break
                val take = (c.weight * remaining).coerceIn(0f, remaining)
                if (take <= 1e-6f) continue
                if (topWeight <= 0f) {
                    topPri = c.priority
                    topWeight = take
                } else if (c.priority == topPri) {
                    topWeight += take
                }
                if (totalApplied <= 1e-4f) {
                    acc = c.rot
                } else {
                    val ratio = take / (totalApplied + take)
                    acc = KeyframeAnim.slerpQuat(acc, c.rot, ratio)
                }
                totalApplied += take
                remaining -= take
            }
            if (totalApplied > 1e-4f) {
                if (remaining > 1e-4f) {
                    val base = baseRotations[joint] ?: Quat.IDENTITY
                    acc = KeyframeAnim.slerpQuat(base, acc, totalApplied.coerceIn(0f, 1f))
                }
                finalRots[joint] = acc
                recordOwnership(joint, topPri, topWeight)
            }
        }

        val finalPos = HashMap<String, Vec3>(posContribs.size)
        val finalPosWeights = HashMap<String, Float>(posContribs.size)
        for ((joint, list) in posContribs) {
            list.sortWith(compareByDescending<JointPosContrib> { it.priority }.thenByDescending { it.sequenceId })
            var rx = 0f
            var ry = 0f
            var rz = 0f
            var remaining = 1f
            var totalApplied = 0f
            var topPri = Int.MIN_VALUE
            var topWeight = 0f
            for (c in list) {
                if (remaining <= 1e-4f) break
                val take = (c.weight * remaining).coerceIn(0f, remaining)
                if (take <= 1e-6f) continue
                if (topWeight <= 0f) {
                    topPri = c.priority
                    topWeight = take
                } else if (c.priority == topPri) {
                    topWeight += take
                }
                rx += c.pos.x * take
                ry += c.pos.y * take
                rz += c.pos.z * take
                totalApplied += take
                remaining -= take
            }
            if (totalApplied > 1e-4f) {
                finalPos[joint] = Vec3(rx, ry, rz)
                finalPosWeights[joint] = totalApplied.coerceIn(0f, 1f)
                recordOwnership(joint, topPri, topWeight)
            }
        }

        val sortedConstraints = live
            .flatMap { s ->
                s.anim.constraints.map {
                    AnimConstraints.ConstraintApplication(
                        constraint = it,
                        sampleTimeSec = s.sampleTime,
                        priority = s.anim.basePriority,
                        sequenceId = s.sequenceId,
                        trackWeight = s.weight,
                    )
                }
            }
            .sortedWith(
                compareByDescending<AnimConstraints.ConstraintApplication> { it.priority }
                    .thenByDescending { it.sequenceId },
            )

        return BlendedPose(
            rotations = finalRots,
            positions = finalPos,
            hasActiveKeyframeTracks = finalRots.isNotEmpty() || finalPos.isNotEmpty(),
            constraints = sortedConstraints,
            jointPriorities = jointPriorities,
            jointWeights = jointWeights,
            positionWeights = finalPosWeights,
        )
    }

    fun clear() {
        tracks.clear()
        trackList.clear()
        nextSyntheticSeq = 0
    }

    private companion object {
        private const val INITIAL_TRACK_CAPACITY = 8
        private const val INITIAL_ROT_POOL_CAPACITY = 128
        private const val INITIAL_POS_POOL_CAPACITY = 32
        private const val SYNTH_PRIORITY_OFFSET = 1024

        private fun synthesizedPriority(basePriority: Int): Int = if (basePriority > Int.MIN_VALUE + SYNTH_PRIORITY_OFFSET) {
            basePriority - SYNTH_PRIORITY_OFFSET
        } else {
            Int.MIN_VALUE + 1
        }
    }
}
