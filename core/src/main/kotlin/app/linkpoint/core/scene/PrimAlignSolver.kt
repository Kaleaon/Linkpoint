package app.linkpoint.core.scene

import kotlin.math.abs

/** World coordinate axis for multi-object prim alignment. */
enum class AlignAxis {
    X,
    Y,
    Z,
}

/** Multi-object alignment mode matching Firestorm `QToolAlign` plus even distribution. */
enum class AlignMode {
    /** Snap every movable linkset's chosen bounding edge flush to the target bound or anchor. */
    FLUSH,

    /** Sort linksets along the axis and pack overlapping footprints edge-to-edge without overlap. */
    STACK,

    /** Space three or more movable linksets with equal gaps between outer bounds. */
    DISTRIBUTE,
}

/** Target boundary edge along the selected [AlignAxis]. */
enum class AlignEdge {
    MIN,
    CENTER,
    MAX,
}

/** World-space axis-aligned bounding box. */
data class WorldAabb(
    val min: Vec3,
    val max: Vec3,
) {
    fun minOn(axis: AlignAxis): Float = when (axis) {
        AlignAxis.X -> min.x
        AlignAxis.Y -> min.y
        AlignAxis.Z -> min.z
    }

    fun maxOn(axis: AlignAxis): Float = when (axis) {
        AlignAxis.X -> max.x
        AlignAxis.Y -> max.y
        AlignAxis.Z -> max.z
    }

    fun centerOn(axis: AlignAxis): Float = (minOn(axis) + maxOn(axis)) * 0.5f

    fun sizeOn(axis: AlignAxis): Float = (maxOn(axis) - minOn(axis)).coerceAtLeast(0f)

    fun translated(delta: Vec3): WorldAabb = WorldAabb(
        min = min + delta,
        max = max + delta,
    )

    /**
     * True when this bounding box overlaps [other] on the two axes perpendicular to [axis],
     * matching Firestorm `qtoolalign.cpp`'s `bbox_overlap` check. Touching edges within [epsilon]
     * are not considered overlapping.
     */
    fun overlapsPerpendicular(other: WorldAabb, axis: AlignAxis, epsilon: Float = 1e-4f): Boolean = when (axis) {
        AlignAxis.X -> rangesOverlap(min.y, max.y, other.min.y, other.max.y, epsilon) &&
            rangesOverlap(min.z, max.z, other.min.z, other.max.z, epsilon)

        AlignAxis.Y -> rangesOverlap(min.x, max.x, other.min.x, other.max.x, epsilon) &&
            rangesOverlap(min.z, max.z, other.min.z, other.max.z, epsilon)

        AlignAxis.Z -> rangesOverlap(min.x, max.x, other.min.x, other.max.x, epsilon) &&
            rangesOverlap(min.y, max.y, other.min.y, other.max.y, epsilon)
    }

    companion object {
        private fun rangesOverlap(aMin: Float, aMax: Float, bMin: Float, bMax: Float, epsilon: Float): Boolean = aMax > bMin + epsilon && bMax > aMin + epsilon
    }
}

/** Computed world-space position move for a single linkset root. */
data class AlignMove(
    val localId: Long,
    val previousPosition: Vec3,
    val targetPosition: Vec3,
)

/** Outcome of a [PrimAlignSolver.solve] calculation. */
data class AlignResult(
    val moves: List<AlignMove>,
    val eligibleLinksetCount: Int,
    val skippedLockedCount: Int,
    val totalLinksetCount: Int,
)

/**
 * Pure-Kotlin multi-object prim alignment, stacking, and distribution solver modeled on
 * Firestorm's `QToolAlign` (`qtoolalign.cpp`).
 *
 * Promotes selected object IDs to unique non-avatar linkset roots via [SceneStore.linksetRoot],
 * computes rotated world-space AABBs across every root and child returned by
 * [SceneStore.linksetMembers] + [SceneStore.worldTransform], skips locked or non-modifiable
 * linksets, and clamps all computed target positions to valid Second Life region coordinates.
 */
object PrimAlignSolver {

    const val DEFAULT_REGION_SIZE_X = 256f
    const val DEFAULT_REGION_SIZE_Y = 256f
    const val DEFAULT_MAX_REGION_Z = 4096f
    private const val MOVE_EPSILON = 1e-4f

    /**
     * Computes the world-space AABB of a single prim by transforming all 8 local unit-box corners
     * (`±0.5 * scale`) by [rotation] and [position], generalizing [WaterPrimRender.worldBounds].
     */
    fun computePrimWorldAabb(
        position: Vec3,
        rotation: Quat,
        scale: Vec3,
    ): WorldAabb {
        val hx = abs(scale.x) * 0.5f
        val hy = abs(scale.y) * 0.5f
        val hz = abs(scale.z) * 0.5f
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var maxZ = -Float.MAX_VALUE
        for (cx in 0..1) {
            val lx = if (cx == 0) -hx else hx
            for (cy in 0..1) {
                val ly = if (cy == 0) -hy else hy
                for (cz in 0..1) {
                    val lz = if (cz == 0) -hz else hz
                    val w = position + rotation.rotate(Vec3(lx, ly, lz))
                    if (w.x < minX) minX = w.x
                    if (w.y < minY) minY = w.y
                    if (w.z < minZ) minZ = w.z
                    if (w.x > maxX) maxX = w.x
                    if (w.y > maxY) maxY = w.y
                    if (w.z > maxZ) maxZ = w.z
                }
            }
        }
        return WorldAabb(
            min = Vec3(minX, minY, minZ),
            max = Vec3(maxX, maxY, maxZ),
        )
    }

    /**
     * Computes the union world-space AABB across [root] and all non-avatar children returned by
     * [SceneStore.linksetMembers], transforming each member via [SceneStore.worldTransform].
     */
    fun computeLinksetWorldAabb(scene: SceneStore, root: SimObject): WorldAabb? {
        val members = scene.linksetMembers(root)
        if (members.isEmpty()) return null
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var maxZ = -Float.MAX_VALUE
        var anyResolved = false
        for (member in members) {
            val transform = scene.worldTransform(member) ?: continue
            val aabb = computePrimWorldAabb(transform.first, transform.second, member.scale)
            if (aabb.min.x < minX) minX = aabb.min.x
            if (aabb.min.y < minY) minY = aabb.min.y
            if (aabb.min.z < minZ) minZ = aabb.min.z
            if (aabb.max.x > maxX) maxX = aabb.max.x
            if (aabb.max.y > maxY) maxY = aabb.max.y
            if (aabb.max.z > maxZ) maxZ = aabb.max.z
            anyResolved = true
        }
        if (!anyResolved) return null
        return WorldAabb(
            min = Vec3(minX, minY, minZ),
            max = Vec3(maxX, maxY, maxZ),
        )
    }

    /**
     * Promotes [selectedLocalIds] to unique non-avatar linkset roots via [SceneStore.linksetRoot],
     * preserving selection order (so the last selected root stays last for anchoring).
     */
    fun promoteLinksetRoots(
        scene: SceneStore,
        selectedLocalIds: List<Long>,
    ): List<SimObject> {
        val uniqueRoots = LinkedHashMap<Long, SimObject>()
        for (localId in selectedLocalIds) {
            val obj = scene.get(localId) ?: continue
            val root = scene.linksetRoot(obj) ?: continue
            uniqueRoots[root.localId] = root
        }
        return uniqueRoots.values.toList()
    }

    /**
     * Computes world-space root position updates for the selected objects.
     *
     * @param scene Live scene store containing objects and linkset hierarchy.
     * @param selectedLocalIds Selected local IDs (root or child prims; promoted to unique roots).
     * @param mode Alignment mode ([AlignMode.FLUSH], [AlignMode.STACK], or [AlignMode.DISTRIBUTE]).
     * @param axis World axis ([AlignAxis.X], [AlignAxis.Y], or [AlignAxis.Z]).
     * @param edge Target boundary edge ([AlignEdge.MIN], [AlignEdge.CENTER], or [AlignEdge.MAX]).
     * @param anchorToLastRoot When true in [AlignMode.FLUSH] or [AlignMode.STACK], aligns relative
     *   to the last selected linkset root's bounding box instead of the combined selection bounds.
     * @param isMovable Predicate returning false for locked or non-modifiable linkset roots.
     * @param regionSizeX Maximum valid X coordinate (default 256m).
     * @param regionSizeY Maximum valid Y coordinate (default 256m).
     * @param maxRegionZ Maximum valid Z coordinate (default 4096m).
     */
    fun solve(
        scene: SceneStore,
        selectedLocalIds: List<Long>,
        mode: AlignMode,
        axis: AlignAxis,
        edge: AlignEdge,
        anchorToLastRoot: Boolean = false,
        isMovable: (SimObject) -> Boolean = { true },
        regionSizeX: Float = DEFAULT_REGION_SIZE_X,
        regionSizeY: Float = DEFAULT_REGION_SIZE_Y,
        maxRegionZ: Float = DEFAULT_MAX_REGION_Z,
    ): AlignResult {
        val roots = promoteLinksetRoots(scene, selectedLocalIds)
        val entries = roots.mapNotNull { root ->
            val aabb = computeLinksetWorldAabb(scene, root) ?: return@mapNotNull null
            LinksetEntry(root = root, bounds = aabb, isMovable = isMovable(root))
        }
        val totalCount = entries.size
        val skippedLocked = entries.count { !it.isMovable }
        val eligibleCount = totalCount - skippedLocked

        val minRequired = if (mode == AlignMode.DISTRIBUTE) 3 else 2
        if (totalCount < minRequired || eligibleCount == 0) {
            return AlignResult(
                moves = emptyList(),
                eligibleLinksetCount = eligibleCount,
                skippedLockedCount = skippedLocked,
                totalLinksetCount = totalCount,
            )
        }

        val anchorEntry = if (anchorToLastRoot) entries.last() else null
        val deltasById: Map<Long, Float> = when (mode) {
            AlignMode.FLUSH -> solveFlush(entries, axis, edge, anchorEntry)
            AlignMode.STACK -> solveStack(entries, axis, edge, anchorEntry)
            AlignMode.DISTRIBUTE -> solveDistribute(entries, axis)
        }

        val moves = ArrayList<AlignMove>(deltasById.size)
        for (entry in entries) {
            if (!entry.isMovable) continue
            val delta = deltasById[entry.root.localId] ?: continue
            val rawTarget = offsetOnAxis(entry.root.position, axis, delta)
            val clampedTarget = clampRegionPosition(rawTarget, regionSizeX, regionSizeY, maxRegionZ)
            if (distanceSq(entry.root.position, clampedTarget) > MOVE_EPSILON * MOVE_EPSILON) {
                moves += AlignMove(
                    localId = entry.root.localId,
                    previousPosition = entry.root.position,
                    targetPosition = clampedTarget,
                )
            }
        }

        return AlignResult(
            moves = moves,
            eligibleLinksetCount = eligibleCount,
            skippedLockedCount = skippedLocked,
            totalLinksetCount = totalCount,
        )
    }

    private data class LinksetEntry(
        val root: SimObject,
        val bounds: WorldAabb,
        val isMovable: Boolean,
    )

    private fun solveFlush(
        entries: List<LinksetEntry>,
        axis: AlignAxis,
        edge: AlignEdge,
        anchor: LinksetEntry?,
    ): Map<Long, Float> {
        val targetCoord = if (anchor != null) {
            edgeCoord(anchor.bounds, axis, edge)
        } else {
            val selMin = entries.minOf { it.bounds.minOn(axis) }
            val selMax = entries.maxOf { it.bounds.maxOn(axis) }
            when (edge) {
                AlignEdge.MIN -> selMin
                AlignEdge.CENTER -> (selMin + selMax) * 0.5f
                AlignEdge.MAX -> selMax
            }
        }

        val deltas = LinkedHashMap<Long, Float>()
        for (entry in entries) {
            if (!entry.isMovable) continue
            if (anchor != null && entry.root.localId == anchor.root.localId) continue
            val currentCoord = edgeCoord(entry.bounds, axis, edge)
            deltas[entry.root.localId] = targetCoord - currentCoord
        }
        return deltas
    }

    private fun solveStack(
        entries: List<LinksetEntry>,
        axis: AlignAxis,
        edge: AlignEdge,
        anchor: LinksetEntry?,
    ): Map<Long, Float> {
        val selMin = entries.minOf { it.bounds.minOn(axis) }
        val selMax = entries.maxOf { it.bounds.maxOn(axis) }
        val deltas = LinkedHashMap<Long, Float>()

        when (edge) {
            AlignEdge.MIN -> {
                val baseMin = anchor?.bounds?.minOn(axis) ?: selMin
                val sorted = entries.sortedWith(
                    compareBy<LinksetEntry> { it.bounds.minOn(axis) }.thenBy { it.root.localId },
                )
                val placed = ArrayList<WorldAabb>(sorted.size)
                for (entry in sorted) {
                    if (!entry.isMovable || (anchor != null && entry.root.localId == anchor.root.localId)) {
                        placed += entry.bounds
                        continue
                    }
                    var targetMin = baseMin
                    for (other in placed) {
                        if (entry.bounds.overlapsPerpendicular(other, axis)) {
                            val afterOther = other.maxOn(axis)
                            if (afterOther > targetMin) {
                                targetMin = afterOther
                            }
                        }
                    }
                    val delta = targetMin - entry.bounds.minOn(axis)
                    deltas[entry.root.localId] = delta
                    placed += entry.bounds.translated(axisVector(axis, delta))
                }
            }

            AlignEdge.MAX -> {
                val baseMax = anchor?.bounds?.maxOn(axis) ?: selMax
                val sorted = entries.sortedWith(
                    compareByDescending<LinksetEntry> { it.bounds.maxOn(axis) }.thenBy { it.root.localId },
                )
                val placed = ArrayList<WorldAabb>(sorted.size)
                for (entry in sorted) {
                    if (!entry.isMovable || (anchor != null && entry.root.localId == anchor.root.localId)) {
                        placed += entry.bounds
                        continue
                    }
                    var targetMax = baseMax
                    for (other in placed) {
                        if (entry.bounds.overlapsPerpendicular(other, axis)) {
                            val beforeOther = other.minOn(axis)
                            if (beforeOther < targetMax) {
                                targetMax = beforeOther
                            }
                        }
                    }
                    val delta = targetMax - entry.bounds.maxOn(axis)
                    deltas[entry.root.localId] = delta
                    placed += entry.bounds.translated(axisVector(axis, delta))
                }
            }

            AlignEdge.CENTER -> {
                // Pack tightly from MIN first, then shift the packed movable group so its combined
                // center matches the selection (or anchor) center.
                val targetCenter = anchor?.bounds?.centerOn(axis) ?: ((selMin + selMax) * 0.5f)
                val packedDeltas = solveStack(entries, axis, AlignEdge.MIN, anchor = null)
                var packedMin = Float.MAX_VALUE
                var packedMax = -Float.MAX_VALUE
                for (entry in entries) {
                    if (!entry.isMovable) continue
                    val d = packedDeltas[entry.root.localId] ?: 0f
                    val movedMin = entry.bounds.minOn(axis) + d
                    val movedMax = entry.bounds.maxOn(axis) + d
                    if (movedMin < packedMin) packedMin = movedMin
                    if (movedMax > packedMax) packedMax = movedMax
                }
                if (packedMin <= packedMax) {
                    val shift = targetCenter - (packedMin + packedMax) * 0.5f
                    for (entry in entries) {
                        if (!entry.isMovable) continue
                        if (anchor != null && entry.root.localId == anchor.root.localId) continue
                        deltas[entry.root.localId] = (packedDeltas[entry.root.localId] ?: 0f) + shift
                    }
                }
            }
        }
        return deltas
    }

    private fun solveDistribute(
        entries: List<LinksetEntry>,
        axis: AlignAxis,
    ): Map<Long, Float> {
        val movable = entries.filter { it.isMovable }
        if (movable.size < 3) return emptyMap()
        val sorted = movable.sortedWith(
            compareBy<LinksetEntry> { it.bounds.centerOn(axis) }.thenBy { it.root.localId },
        )
        val first = sorted.first()
        val last = sorted.last()
        val outerMin = first.bounds.minOn(axis)
        val outerMax = last.bounds.maxOn(axis)
        val totalSpan = outerMax - outerMin
        var sumSizes = 0f
        for (entry in sorted) {
            sumSizes += entry.bounds.sizeOn(axis)
        }
        val gap = (totalSpan - sumSizes) / (sorted.size - 1)
        val deltas = LinkedHashMap<Long, Float>()
        var cursor = outerMin + first.bounds.sizeOn(axis) + gap
        for (i in 1 until sorted.size - 1) {
            val entry = sorted[i]
            deltas[entry.root.localId] = cursor - entry.bounds.minOn(axis)
            cursor += entry.bounds.sizeOn(axis) + gap
        }
        return deltas
    }

    private fun edgeCoord(bounds: WorldAabb, axis: AlignAxis, edge: AlignEdge): Float = when (edge) {
        AlignEdge.MIN -> bounds.minOn(axis)
        AlignEdge.CENTER -> bounds.centerOn(axis)
        AlignEdge.MAX -> bounds.maxOn(axis)
    }

    private fun axisVector(axis: AlignAxis, amount: Float): Vec3 = when (axis) {
        AlignAxis.X -> Vec3(amount, 0f, 0f)
        AlignAxis.Y -> Vec3(0f, amount, 0f)
        AlignAxis.Z -> Vec3(0f, 0f, amount)
    }

    private fun offsetOnAxis(pos: Vec3, axis: AlignAxis, delta: Float): Vec3 = when (axis) {
        AlignAxis.X -> Vec3(pos.x + delta, pos.y, pos.z)
        AlignAxis.Y -> Vec3(pos.x, pos.y + delta, pos.z)
        AlignAxis.Z -> Vec3(pos.x, pos.y, pos.z + delta)
    }

    private fun clampRegionPosition(
        pos: Vec3,
        regionSizeX: Float,
        regionSizeY: Float,
        maxRegionZ: Float,
    ): Vec3 = Vec3(
        x = pos.x.coerceIn(0f, regionSizeX),
        y = pos.y.coerceIn(0f, regionSizeY),
        z = pos.z.coerceIn(0f, maxRegionZ),
    )

    private fun distanceSq(a: Vec3, b: Vec3): Float {
        val dx = a.x - b.x
        val dy = a.y - b.y
        val dz = a.z - b.z
        return dx * dx + dy * dy + dz * dz
    }
}
