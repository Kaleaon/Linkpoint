package app.linkpoint.core.scene

import java.util.UUID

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
        val startTimeSec: Float,
        var stopTimeSec: Float? = null,
    )

    private val tracks = LinkedHashMap<UUID, ActiveTrack>()

    /** Sync the player's track set against the simulator's currently active animation UUID list. */
    fun syncActive(activeIds: List<UUID>, nowSec: Float) {
        val incoming = activeIds.toSet()
        for (id in activeIds) {
            val existing = tracks[id]
            if (existing == null) {
                tracks[id] = ActiveTrack(id, startTimeSec = nowSec)
            } else if (existing.stopTimeSec != null) {
                // Re-triggered before ease-out finished: resume cleanly.
                existing.stopTimeSec = null
            }
        }
        for ((id, track) in tracks) {
            if (id !in incoming && track.stopTimeSec == null) {
                track.stopTimeSec = nowSec
            }
        }
    }

    /** Currently active + easing-out animation UUIDs. */
    fun trackIds(): Set<UUID> = tracks.keys.toSet()

    /**
     * Evaluate all loaded animations at [nowSec] using [resolve] to look up decoded [KeyframeAnim]s,
     * pruning finished non-looping / fully-eased-out tracks.
     *
     * [baseRotations] is the underlying procedural pose (see
     * [AvatarRig.proceduralLocalRotations]): a partially-eased track cross-fades
     * from the procedural rotation for each joint, not from bind pose — so a
     * joint mid-ease-in sits between locomotion and the clip, and at full ease
     * the clip wins exactly. Joints absent from [baseRotations] fall back to
     * bind pose ([Quat.IDENTITY]); callers that pass no base keep the old
     * bind-pose cross-fade.
     */
    fun evaluate(
        nowSec: Float,
        baseRotations: Map<String, Quat> = emptyMap(),
        resolve: (UUID) -> KeyframeAnim?,
    ): BlendedPose {
        if (tracks.isEmpty()) return BlendedPose()

        data class Sample(
            val anim: KeyframeAnim,
            val sampleTime: Float,
            val weight: Float,
        )

        val live = ArrayList<Sample>(tracks.size)
        val it = tracks.entries.iterator()
        while (it.hasNext()) {
            val (_, track) = it.next()
            val anim = resolve(track.id) ?: continue
            val elapsed = (nowSec - track.startTimeSec).coerceAtLeast(0f)

            // Non-looping animations auto-stop once they reach their end.
            if (!anim.loop && anim.duration > 0f && elapsed >= anim.duration && track.stopTimeSec == null) {
                track.stopTimeSec = track.startTimeSec + anim.duration
            }

            val easeInW = if (anim.easeInDuration > 1e-4f) {
                (elapsed / anim.easeInDuration).coerceIn(0f, 1f)
            } else {
                1f
            }

            val stopAt = track.stopTimeSec
            val easeOutW = if (stopAt != null) {
                val sinceStop = (nowSec - stopAt).coerceAtLeast(0f)
                if (anim.easeOutDuration <= 1e-4f || sinceStop >= anim.easeOutDuration) {
                    it.remove()
                    continue
                }
                (1f - sinceStop / anim.easeOutDuration).coerceIn(0f, 1f)
            } else {
                1f
            }

            val weight = (easeInW * easeOutW).coerceIn(0f, 1f)
            if (weight <= 1e-4f) continue
            live += Sample(anim, anim.sampleTime(elapsed), weight)
        }

        if (live.isEmpty()) return BlendedPose()

        // Sort highest priority first (tie-break by later track so newer overrides older).
        data class JointRotContrib(val priority: Int, val weight: Float, val rot: Quat)
        data class JointPosContrib(val priority: Int, val weight: Float, val pos: Vec3)

        val rotContribs = HashMap<String, ArrayList<JointRotContrib>>()
        val posContribs = HashMap<String, ArrayList<JointPosContrib>>()

        for (s in live) {
            for (jt in s.anim.joints) {
                val pri = maxOf(jt.priority, s.anim.basePriority)
                s.anim.sampleRotation(jt, s.sampleTime)?.let { q ->
                    rotContribs.getOrPut(jt.name) { ArrayList(2) }
                        .add(JointRotContrib(pri, s.weight, q))
                }
                s.anim.samplePosition(jt, s.sampleTime)?.let { p ->
                    posContribs.getOrPut(jt.name) { ArrayList(2) }
                        .add(JointPosContrib(pri, s.weight, p))
                }
            }
        }

        val finalRots = HashMap<String, Quat>(rotContribs.size)
        for ((joint, list) in rotContribs) {
            list.sortByDescending { it.priority }
            var acc = Quat.IDENTITY
            var remaining = 1f
            var totalApplied = 0f
            for (c in list) {
                if (remaining <= 1e-4f) break
                val take = (c.weight * remaining).coerceIn(0f, remaining)
                if (totalApplied <= 1e-4f) {
                    // First (highest-priority) contribution: cross-fade from the
                    // underlying procedural pose, not from bind pose — a joint
                    // mid-ease-in holds between locomotion and the clip.
                    val base = baseRotations[joint] ?: Quat.IDENTITY
                    acc = KeyframeAnim.slerpQuat(base, c.rot, take)
                } else {
                    val ratio = take / (totalApplied + take)
                    acc = KeyframeAnim.slerpQuat(acc, c.rot, ratio)
                }
                totalApplied += take
                remaining -= take
            }
            if (totalApplied > 1e-4f) {
                finalRots[joint] = acc
            }
        }

        val finalPos = HashMap<String, Vec3>(posContribs.size)
        for ((joint, list) in posContribs) {
            list.sortByDescending { it.priority }
            var rx = 0f; var ry = 0f; var rz = 0f
            var remaining = 1f
            var totalApplied = 0f
            for (c in list) {
                if (remaining <= 1e-4f) break
                val take = (c.weight * remaining).coerceIn(0f, remaining)
                rx += c.pos.x * take
                ry += c.pos.y * take
                rz += c.pos.z * take
                totalApplied += take
                remaining -= take
            }
            if (totalApplied > 1e-4f) {
                finalPos[joint] = Vec3(rx, ry, rz)
            }
        }

        return BlendedPose(
            rotations = finalRots,
            positions = finalPos,
            hasActiveKeyframeTracks = finalRots.isNotEmpty() || finalPos.isNotEmpty(),
            constraints = live.flatMap { s ->
                s.anim.constraints.map { AnimConstraints.ConstraintApplication(it, s.sampleTime) }
            },
        )
    }

    fun clear() {
        tracks.clear()
    }
}
