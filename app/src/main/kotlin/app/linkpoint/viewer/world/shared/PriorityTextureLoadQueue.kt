package app.linkpoint.viewer.world.shared

import app.linkpoint.core.scene.PredictiveTextureUsageHint
import java.util.PriorityQueue
import java.util.UUID

/**
 * Lumiya `GLLoadQueue`-inspired deduplicated priority queue for texture uploads and upgrades.
 *
 * Keeps GPU uploads deterministic and stutter-free on dense regions by always draining the
 * closest, highest-tier textures first (self avatar -> nearby avatars/HUDs -> near prims ->
 * distant world -> predictive preview mips) within the frame's time and byte budget.
 */
class PriorityTextureLoadQueue {
    data class Request(
        val id: UUID,
        val priorityTier: Int,
        val distanceSq: Float,
        val targetMaxDimension: Int,
        val highPriority: Boolean,
        val generation: Long,
        val usageHint: PredictiveTextureUsageHint? = null,
    ) : Comparable<Request> {
        override fun compareTo(other: Request): Int {
            val tierCmp = priorityTier.compareTo(other.priorityTier)
            if (tierCmp != 0) return tierCmp
            val distCmp = distanceSq.compareTo(other.distanceSq)
            if (distCmp != 0) return distCmp
            return generation.compareTo(other.generation)
        }
    }

    private val lock = Any()
    private val heap = PriorityQueue<Request>()
    private val latestById = HashMap<UUID, Request>()
    private var nextGeneration = 1L

    val pendingCount: Int
        get() = synchronized(lock) { latestById.size }

    fun enqueue(
        id: UUID,
        priorityTier: Int,
        distanceSq: Float,
        targetMaxDimension: Int,
        highPriority: Boolean = priorityTier <= TIER_OTHER_AVATAR_OR_HUD,
        usageHint: PredictiveTextureUsageHint? = null,
    ) {
        val safeDistSq = if (distanceSq.isFinite() && distanceSq >= 0f) distanceSq else 0f
        synchronized(lock) {
            val existing = latestById[id]
            val mergedHint = when {
                existing?.usageHint != null && usageHint != null -> existing.usageHint.merge(usageHint)
                usageHint != null -> usageHint
                else -> existing?.usageHint
            }
            if (existing != null &&
                existing.priorityTier <= priorityTier &&
                existing.distanceSq <= safeDistSq * 1.15f &&
                existing.targetMaxDimension >= targetMaxDimension &&
                existing.usageHint == mergedHint
            ) {
                return
            }
            val gen = nextGeneration++
            val mergedTier = if (existing != null) minOf(existing.priorityTier, priorityTier) else priorityTier
            val mergedTarget = if (existing != null) maxOf(existing.targetMaxDimension, targetMaxDimension) else targetMaxDimension
            val mergedHigh = highPriority || (existing?.highPriority == true)
            val req = Request(id, mergedTier, safeDistSq, mergedTarget, mergedHigh, gen, mergedHint)
            latestById[id] = req
            val _ = heap.add(req)
        }
    }

    fun clear() {
        synchronized(lock) {
            heap.clear()
            latestById.clear()
        }
    }

    /** Remove any queued entry for [id]; returns true if an active entry was removed. */
    fun remove(id: UUID): Boolean = synchronized(lock) {
        latestById.remove(id) != null
    }

    /**
     * Remove and return the lowest-priority queued request (highest `priorityTier`, farthest
     * `distanceSq`, oldest `generation`), skipping [excludeId] if specified.
     */
    fun pollLowestPriority(excludeId: UUID? = null): Request? = synchronized(lock) {
        var victim: Request? = null
        for (req in latestById.values) {
            if (req.id == excludeId) continue
            if (victim == null || req > victim) {
                victim = req
            }
        }
        if (victim != null) {
            latestById.remove(victim.id)
        }
        victim
    }

    /**
     * Pop highest-priority requests up to [maxItems] while [shouldContinue] returns `true`.
     * Note: [consumer] executes outside the queue lock so it can safely trigger GPU uploads.
     * Returning `false` from [consumer] stops draining (e.g., if an upload hit the byte cap).
     */
    inline fun drainBudgeted(
        maxItems: Int,
        maxPriorityTier: Int = Int.MAX_VALUE,
        shouldContinue: () -> Boolean,
        consumer: (Request) -> Boolean,
    ): Int {
        if (maxItems <= 0) return 0
        var processed = 0
        while (processed < maxItems && shouldContinue()) {
            val next = pollNext(maxPriorityTier) ?: break
            processed++
            if (!consumer(next)) break
        }
        return processed
    }

    fun pollNext(maxPriorityTier: Int = Int.MAX_VALUE): Request? = synchronized(lock) {
        while (heap.isNotEmpty()) {
            val head = heap.peek() ?: return null
            val current = latestById[head.id]
            if (current == null || current.generation != head.generation) {
                heap.poll()
                continue
            }
            if (head.priorityTier > maxPriorityTier) return null
            heap.poll()
            latestById.remove(head.id)
            return head
        }
        return null
    }

    companion object {
        const val TIER_SELF_AVATAR = 0
        const val TIER_OTHER_AVATAR_OR_HUD = 1
        const val TIER_WORLD_NEAR = 2
        const val TIER_WORLD_DISTANT = 3
        const val TIER_PREVIEW_MIP = 4
    }
}
