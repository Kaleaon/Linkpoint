package app.linkpoint.core.scene

import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlin.math.abs

/**
 * Thread-safe incremental region octree modeled on Lumiya's `SpatialTree` for $O(\log N + K)$
 * frustum and draw-distance pruning over thousands of world prims, sculpts, and meshes.
 *
 * Each entry lives in at most one node—the deepest octant that completely encloses its bounding
 * sphere—with an overflow bucket for extreme out-of-region coordinates (e.g. high skyboxes or
 * mega-prims). Updates and removals locate the owning node in $O(1)$ via [nodeById].
 */
class SpatialOctree(
    private val minCoord: Float = DEFAULT_MIN_COORD,
    private val maxCoord: Float = DEFAULT_MAX_COORD,
    private val minZ: Float = DEFAULT_MIN_Z,
    private val maxZ: Float = DEFAULT_MAX_Z,
) {
    private class Entry(
        val id: Long,
        var cx: Float,
        var cy: Float,
        var cz: Float,
        var radius: Float,
        var ownerNode: Node? = null,
    )

    private class Node(
        val minX: Float,
        val minY: Float,
        val minZ: Float,
        val maxX: Float,
        val maxY: Float,
        val maxZ: Float,
        val depth: Int,
        val parent: Node? = null,
    ) {
        val midX: Float = (minX + maxX) * 0.5f
        val midY: Float = (minY + maxY) * 0.5f
        val midZ: Float = (minZ + maxZ) * 0.5f
        val entries = ArrayList<Entry>(4)
        var children: Array<Node?>? = null
        var totalCount: Int = 0

        fun containsSphere(cx: Float, cy: Float, cz: Float, r: Float): Boolean = cx - r >= minX && cx + r <= maxX &&
            cy - r >= minY && cy + r <= maxY &&
            cz - r >= minZ && cz + r <= maxZ

        fun minDistSqToPoint(px: Float, py: Float, pz: Float): Float {
            val dx = when {
                px < minX -> minX - px
                px > maxX -> px - maxX
                else -> 0f
            }
            val dy = when {
                py < minY -> minY - py
                py > maxY -> py - maxY
                else -> 0f
            }
            val dz = when {
                pz < minZ -> minZ - pz
                pz > maxZ -> pz - maxZ
                else -> 0f
            }
            return dx * dx + dy * dy + dz * dz
        }

        fun childIndexFor(cx: Float, cy: Float, cz: Float, r: Float): Int {
            val left = cx + r <= midX
            val right = cx - r >= midX
            if (!left && !right) return -1
            val downY = cy + r <= midY
            val upY = cy - r >= midY
            if (!downY && !upY) return -1
            val downZ = cz + r <= midZ
            val upZ = cz - r >= midZ
            if (!downZ && !upZ) return -1
            val bx = if (right) 1 else 0
            val by = if (upY) 2 else 0
            val bz = if (upZ) 4 else 0
            return bx or by or bz
        }

        fun getOrCreateChild(idx: Int): Node {
            val arr = children ?: arrayOfNulls<Node>(8).also { children = it }
            arr[idx]?.let { return it }
            val cMinX = if ((idx and 1) != 0) midX else minX
            val cMaxX = if ((idx and 1) != 0) maxX else midX
            val cMinY = if ((idx and 2) != 0) midY else minY
            val cMaxY = if ((idx and 2) != 0) maxY else midY
            val cMinZ = if ((idx and 4) != 0) midZ else minZ
            val cMaxZ = if ((idx and 4) != 0) maxZ else midZ
            return Node(cMinX, cMinY, cMinZ, cMaxX, cMaxY, cMaxZ, depth + 1, this).also { arr[idx] = it }
        }
    }

    private val lock = ReentrantReadWriteLock()
    private val root = Node(minCoord, minCoord, minZ, maxCoord, maxCoord, maxZ, depth = 0)
    private val overflow = ArrayList<Entry>(16)
    private var overflowMinX = Float.POSITIVE_INFINITY
    private var overflowMinY = Float.POSITIVE_INFINITY
    private var overflowMinZ = Float.POSITIVE_INFINITY
    private var overflowMaxX = Float.NEGATIVE_INFINITY
    private var overflowMaxY = Float.NEGATIVE_INFINITY
    private var overflowMaxZ = Float.NEGATIVE_INFINITY

    @Volatile
    private var overflowBoundsDirty = false
    private val byId = HashMap<Long, Entry>(256)

    val size: Int
        get() = lock.read { byId.size }

    internal val overflowCount: Int
        get() = lock.read { overflow.size }

    fun upsert(id: Long, cx: Float, cy: Float, cz: Float, radius: Float) {
        if (!cx.isFinite() || !cy.isFinite() || !cz.isFinite()) return
        val safeRadius = abs(radius).coerceAtLeast(MIN_RADIUS)
        lock.write {
            val existing = byId[id]
            if (existing == null) {
                val entry = Entry(id, cx, cy, cz, safeRadius)
                byId[id] = entry
                insertLocked(entry)
                return
            }
            if (abs(existing.cx - cx) < EPSILON &&
                abs(existing.cy - cy) < EPSILON &&
                abs(existing.cz - cz) < EPSILON &&
                abs(existing.radius - safeRadius) < EPSILON
            ) {
                return
            }
            val owner = existing.ownerNode
            existing.cx = cx
            existing.cy = cy
            existing.cz = cz
            existing.radius = safeRadius
            // Fast path: entry still belongs to the same leaf/node and doesn't need relocation.
            if (owner != null && owner.containsSphere(cx, cy, cz, safeRadius)) {
                val deeperIdx = if (owner.depth < MAX_DEPTH && owner.children != null) {
                    owner.childIndexFor(cx, cy, cz, safeRadius)
                } else {
                    -1
                }
                if (deeperIdx < 0) return
            }
            detachLocked(existing)
            insertLocked(existing)
        }
    }

    fun remove(id: Long) {
        lock.write {
            val existing = byId.remove(id) ?: return
            detachLocked(existing)
        }
    }

    fun clear() {
        lock.write {
            byId.clear()
            overflow.clear()
            resetOverflowBoundsLocked()
            root.entries.clear()
            root.children = null
            root.totalCount = 0
        }
    }

    /**
     * Collect IDs of indexed objects whose bounding sphere lies within [maxDistanceMeters] of
     * `([camX], [camY], [camZ])` and intersects [culler] (except within [nearGuardDistSq]).
     */
    fun query(
        camX: Float,
        camY: Float,
        camZ: Float,
        maxDistanceMeters: Float,
        culler: FrustumCuller?,
        nearGuardDistSq: Float = DEFAULT_NEAR_GUARD_DIST_SQ,
        outIds: MutableList<Long>,
        excludeCuller: FrustumCuller? = null,
        onCulled: (Int) -> Unit = {},
    ) {
        val maxDistSq = maxDistanceMeters * maxDistanceMeters
        if (overflowBoundsDirty) {
            lock.write {
                if (overflowBoundsDirty) {
                    recomputeOverflowBoundsLocked()
                }
            }
        }
        lock.read {
            if (overflow.isNotEmpty()) {
                var scanOverflow = true
                if (!overflowBoundsDirty) {
                    val minDistSq = minDistSqToAabb(
                        camX, camY, camZ,
                        overflowMinX, overflowMinY, overflowMinZ,
                        overflowMaxX, overflowMaxY, overflowMaxZ,
                    )
                    if (minDistSq > maxDistSq) {
                        scanOverflow = false
                    } else if (culler != null && minDistSq > nearGuardDistSq &&
                        !culler.intersectsAabb(
                            overflowMinX,
                            overflowMinY,
                            overflowMinZ,
                            overflowMaxX,
                            overflowMaxY,
                            overflowMaxZ,
                        )
                    ) {
                        onCulled(overflow.size)
                        scanOverflow = false
                    }
                }
                if (scanOverflow) {
                    for (i in 0 until overflow.size) {
                        val e = overflow[i]
                        testAndEmit(e, camX, camY, camZ, maxDistanceMeters, maxDistSq, culler, nearGuardDistSq, outIds, onCulled, excludeCuller)
                    }
                }
            }
            if (root.totalCount > 0) {
                queryNodeLocked(root, camX, camY, camZ, maxDistanceMeters, maxDistSq, culler, nearGuardDistSq, outIds, onCulled, excludeCuller)
            }
        }
    }

    /**
     * Collect IDs of indexed objects whose bounding sphere intersects the ray segment
     * `origin + t * dir` for `t` overlapping `[minDist, maxDist]`.
     *
     * `[dirX]`, `[dirY]`, `[dirZ]` must form a unit-length direction vector.
     */
    fun queryRay(
        originX: Float,
        originY: Float,
        originZ: Float,
        dirX: Float,
        dirY: Float,
        dirZ: Float,
        minDist: Float,
        maxDist: Float,
        outIds: MutableList<Long>,
    ) {
        if (!originX.isFinite() || !originY.isFinite() || !originZ.isFinite() ||
            !dirX.isFinite() || !dirY.isFinite() || !dirZ.isFinite() ||
            !minDist.isFinite() || !maxDist.isFinite() || maxDist < minDist
        ) {
            return
        }
        val invDx = if (abs(dirX) < RAY_DIR_EPS) Float.NaN else 1f / dirX
        val invDy = if (abs(dirY) < RAY_DIR_EPS) Float.NaN else 1f / dirY
        val invDz = if (abs(dirZ) < RAY_DIR_EPS) Float.NaN else 1f / dirZ

        if (overflowBoundsDirty) {
            lock.write {
                if (overflowBoundsDirty) {
                    recomputeOverflowBoundsLocked()
                }
            }
        }
        lock.read {
            if (overflow.isNotEmpty()) {
                val scanOverflow = overflowBoundsDirty || rayIntersectsAabb(
                    originX, originY, originZ,
                    invDx, invDy, invDz,
                    minDist, maxDist,
                    overflowMinX, overflowMinY, overflowMinZ,
                    overflowMaxX, overflowMaxY, overflowMaxZ,
                )
                if (scanOverflow) {
                    for (i in 0 until overflow.size) {
                        testRayAndEmit(overflow[i], originX, originY, originZ, dirX, dirY, dirZ, minDist, maxDist, outIds)
                    }
                }
            }
            if (root.totalCount > 0) {
                queryRayNodeLocked(
                    root,
                    originX, originY, originZ,
                    dirX, dirY, dirZ,
                    invDx, invDy, invDz,
                    minDist, maxDist,
                    outIds,
                )
            }
        }
    }

    private fun queryRayNodeLocked(
        node: Node,
        ox: Float,
        oy: Float,
        oz: Float,
        dx: Float,
        dy: Float,
        dz: Float,
        invDx: Float,
        invDy: Float,
        invDz: Float,
        minDist: Float,
        maxDist: Float,
        outIds: MutableList<Long>,
    ) {
        if (node.totalCount <= 0) return
        if (!rayIntersectsAabb(
                ox, oy, oz,
                invDx, invDy, invDz,
                minDist, maxDist,
                node.minX, node.minY, node.minZ,
                node.maxX, node.maxY, node.maxZ,
            )
        ) {
            return
        }
        val list = node.entries
        for (i in 0 until list.size) {
            testRayAndEmit(list[i], ox, oy, oz, dx, dy, dz, minDist, maxDist, outIds)
        }
        val kids = node.children ?: return
        for (k in 0 until 8) {
            val child = kids[k] ?: continue
            if (child.totalCount > 0) {
                queryRayNodeLocked(child, ox, oy, oz, dx, dy, dz, invDx, invDy, invDz, minDist, maxDist, outIds)
            }
        }
    }

    private fun testRayAndEmit(
        e: Entry,
        ox: Float,
        oy: Float,
        oz: Float,
        dx: Float,
        dy: Float,
        dz: Float,
        minDist: Float,
        maxDist: Float,
        outIds: MutableList<Long>,
    ) {
        val toX = e.cx - ox
        val toY = e.cy - oy
        val toZ = e.cz - oz
        val proj = toX * dx + toY * dy + toZ * dz
        val r = e.radius
        if (proj + r < minDist || proj - r > maxDist) return
        val perpSq = (toX * toX + toY * toY + toZ * toZ) - proj * proj
        val rSq = r * r
        if (perpSq > rSq * 1.001f + 1e-5f) return
        outIds += e.id
    }

    private fun rayIntersectsAabb(
        ox: Float,
        oy: Float,
        oz: Float,
        invDx: Float,
        invDy: Float,
        invDz: Float,
        minDist: Float,
        maxDist: Float,
        minX: Float,
        minY: Float,
        minZ: Float,
        maxX: Float,
        maxY: Float,
        maxZ: Float,
    ): Boolean {
        var tMin = minDist
        var tMax = maxDist

        if (invDx.isNaN()) {
            if (ox < minX || ox > maxX) return false
        } else {
            var t1 = (minX - ox) * invDx
            var t2 = (maxX - ox) * invDx
            if (t1 > t2) {
                val tmp = t1
                t1 = t2
                t2 = tmp
            }
            if (t1 > tMin) tMin = t1
            if (t2 < tMax) tMax = t2
            if (tMin > tMax) return false
        }

        if (invDy.isNaN()) {
            if (oy < minY || oy > maxY) return false
        } else {
            var t1 = (minY - oy) * invDy
            var t2 = (maxY - oy) * invDy
            if (t1 > t2) {
                val tmp = t1
                t1 = t2
                t2 = tmp
            }
            if (t1 > tMin) tMin = t1
            if (t2 < tMax) tMax = t2
            if (tMin > tMax) return false
        }

        if (invDz.isNaN()) {
            if (oz < minZ || oz > maxZ) return false
        } else {
            var t1 = (minZ - oz) * invDz
            var t2 = (maxZ - oz) * invDz
            if (t1 > t2) {
                val tmp = t1
                t1 = t2
                t2 = tmp
            }
            if (t1 > tMin) tMin = t1
            if (t2 < tMax) tMax = t2
            if (tMin > tMax) return false
        }

        return true
    }

    private fun queryNodeLocked(
        node: Node,
        camX: Float,
        camY: Float,
        camZ: Float,
        maxDist: Float,
        maxDistSq: Float,
        culler: FrustumCuller?,
        nearGuardDistSq: Float,
        outIds: MutableList<Long>,
        onCulled: (Int) -> Unit,
        excludeCuller: FrustumCuller?,
    ) {
        if (node.totalCount <= 0) return
        if (node.minDistSqToPoint(camX, camY, camZ) > maxDistSq) return
        if (culler != null && !culler.intersectsAabb(node.minX, node.minY, node.minZ, node.maxX, node.maxY, node.maxZ)) {
            onCulled(node.totalCount)
            return
        }
        val list = node.entries
        for (i in 0 until list.size) {
            testAndEmit(list[i], camX, camY, camZ, maxDist, maxDistSq, culler, nearGuardDistSq, outIds, onCulled, excludeCuller)
        }
        val kids = node.children ?: return
        for (k in 0 until 8) {
            val child = kids[k] ?: continue
            if (child.totalCount > 0) {
                queryNodeLocked(child, camX, camY, camZ, maxDist, maxDistSq, culler, nearGuardDistSq, outIds, onCulled, excludeCuller)
            }
        }
    }

    private fun testAndEmit(
        e: Entry,
        camX: Float,
        camY: Float,
        camZ: Float,
        maxDist: Float,
        maxDistSq: Float,
        culler: FrustumCuller?,
        nearGuardDistSq: Float,
        outIds: MutableList<Long>,
        onCulled: (Int) -> Unit,
        excludeCuller: FrustumCuller?,
    ) {
        val dx = e.cx - camX
        val dy = e.cy - camY
        val dz = e.cz - camZ
        val d2 = dx * dx + dy * dy + dz * dz
        // Allow large meshes/prims whose center is slightly beyond draw distance if their radius reaches inside.
        if (d2 > maxDistSq) {
            val maxReach = maxDist + e.radius
            if (d2 > maxReach * maxReach) return
        }
        if (culler != null && d2 > nearGuardDistSq && !culler.intersectsSphere(e.cx, e.cy, e.cz, e.radius)) {
            onCulled(1)
            return
        }
        if (excludeCuller != null && excludeCuller.intersectsSphere(e.cx, e.cy, e.cz, e.radius)) {
            return
        }
        outIds += e.id
    }

    private fun insertLocked(entry: Entry) {
        if (!root.containsSphere(entry.cx, entry.cy, entry.cz, entry.radius)) {
            entry.ownerNode = null
            overflow += entry
            expandOverflowBoundsLocked(entry)
            return
        }
        var cur = root
        cur.totalCount++
        while (cur.depth < MAX_DEPTH) {
            val spanX = cur.maxX - cur.minX
            if (spanX * 0.5f < MIN_NODE_SPAN) break
            val idx = cur.childIndexFor(entry.cx, entry.cy, entry.cz, entry.radius)
            if (idx < 0) break
            val canDescend = cur.children != null || cur.entries.size >= MAX_NODE_ENTRIES
            if (!canDescend) break
            val child = cur.getOrCreateChild(idx)
            cur = child
            cur.totalCount++
        }
        cur.entries += entry
        entry.ownerNode = cur
        if (cur.depth < MAX_DEPTH && cur.entries.size > MAX_NODE_ENTRIES && (cur.maxX - cur.minX) * 0.5f >= MIN_NODE_SPAN) {
            splitLocked(cur)
        }
    }

    private fun splitLocked(node: Node) {
        var i = node.entries.size - 1
        while (i >= 0) {
            val e = node.entries[i]
            val idx = node.childIndexFor(e.cx, e.cy, e.cz, e.radius)
            if (idx >= 0) {
                swapRemove(node.entries, i)
                val child = node.getOrCreateChild(idx)
                child.totalCount++
                child.entries += e
                e.ownerNode = child
            }
            i--
        }
    }

    private fun detachLocked(entry: Entry) {
        val owner = entry.ownerNode
        if (owner == null) {
            val idx = overflow.indexOf(entry)
            if (idx >= 0) {
                swapRemove(overflow, idx)
                if (overflow.isEmpty()) {
                    resetOverflowBoundsLocked()
                } else {
                    overflowBoundsDirty = true
                }
            }
            return
        }
        val idx = owner.entries.indexOf(entry)
        if (idx >= 0) {
            swapRemove(owner.entries, idx)
            var p: Node? = owner
            while (p != null) {
                p.totalCount = (p.totalCount - 1).coerceAtLeast(0)
                p = p.parent
            }
        }
        entry.ownerNode = null
    }

    private fun <T> swapRemove(list: ArrayList<T>, index: Int) {
        val lastIdx = list.size - 1
        if (index != lastIdx) {
            list[index] = list[lastIdx]
        }
        list.removeAt(lastIdx)
    }

    private fun resetOverflowBoundsLocked() {
        overflowMinX = Float.POSITIVE_INFINITY
        overflowMinY = Float.POSITIVE_INFINITY
        overflowMinZ = Float.POSITIVE_INFINITY
        overflowMaxX = Float.NEGATIVE_INFINITY
        overflowMaxY = Float.NEGATIVE_INFINITY
        overflowMaxZ = Float.NEGATIVE_INFINITY
        overflowBoundsDirty = false
    }

    private fun expandOverflowBoundsLocked(entry: Entry) {
        if (overflowBoundsDirty) return
        overflowMinX = minOf(overflowMinX, entry.cx - entry.radius)
        overflowMinY = minOf(overflowMinY, entry.cy - entry.radius)
        overflowMinZ = minOf(overflowMinZ, entry.cz - entry.radius)
        overflowMaxX = maxOf(overflowMaxX, entry.cx + entry.radius)
        overflowMaxY = maxOf(overflowMaxY, entry.cy + entry.radius)
        overflowMaxZ = maxOf(overflowMaxZ, entry.cz + entry.radius)
    }

    private fun recomputeOverflowBoundsLocked() {
        if (overflow.isEmpty()) {
            resetOverflowBoundsLocked()
            return
        }
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var minZ = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        var maxZ = Float.NEGATIVE_INFINITY
        for (i in 0 until overflow.size) {
            val e = overflow[i]
            minX = minOf(minX, e.cx - e.radius)
            minY = minOf(minY, e.cy - e.radius)
            minZ = minOf(minZ, e.cz - e.radius)
            maxX = maxOf(maxX, e.cx + e.radius)
            maxY = maxOf(maxY, e.cy + e.radius)
            maxZ = maxOf(maxZ, e.cz + e.radius)
        }
        overflowMinX = minX
        overflowMinY = minY
        overflowMinZ = minZ
        overflowMaxX = maxX
        overflowMaxY = maxY
        overflowMaxZ = maxZ
        overflowBoundsDirty = false
    }

    private fun minDistSqToAabb(
        px: Float,
        py: Float,
        pz: Float,
        minX: Float,
        minY: Float,
        minZ: Float,
        maxX: Float,
        maxY: Float,
        maxZ: Float,
    ): Float {
        val dx = when {
            px < minX -> minX - px
            px > maxX -> px - maxX
            else -> 0f
        }
        val dy = when {
            py < minY -> minY - py
            py > maxY -> py - maxY
            else -> 0f
        }
        val dz = when {
            pz < minZ -> minZ - pz
            pz > maxZ -> pz - maxZ
            else -> 0f
        }
        return dx * dx + dy * dy + dz * dz
    }

    companion object {
        const val DEFAULT_MIN_COORD = -512f
        const val DEFAULT_MAX_COORD = 768f
        const val DEFAULT_MIN_Z = -512f
        const val DEFAULT_MAX_Z = 4608f
        const val MAX_DEPTH = 7
        const val MAX_NODE_ENTRIES = 16
        const val MIN_NODE_SPAN = 4f
        const val MIN_RADIUS = 0.25f
        const val EPSILON = 0.05f
        const val DEFAULT_NEAR_GUARD_DIST_SQ = 64f
        private const val RAY_DIR_EPS = 1e-7f
    }
}
