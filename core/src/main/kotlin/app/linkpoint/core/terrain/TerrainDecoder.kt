package app.linkpoint.core.terrain

import app.linkpoint.core.scene.Ray3
import app.linkpoint.core.scene.Vec3
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor

/** Result of intersecting a world-space [Ray3] against a region [Heightmap]. */
data class TerrainRayHit(
    val distance: Float,
    val worldPoint: Vec3,
)

/** One decoded 16x16 patch of heights, in metres. [x] and [y] index the 16x16 grid of patches in the region. */
class TerrainPatch(val x: Int, val y: Int, val heights: FloatArray)

/**
 * Decodes the simulator's LayerData terrain compression: a per-patch header, a run-length coded
 * block of quantised DCT coefficients in zig-zag order, dequantisation and a 16x16 inverse DCT.
 * Ported from the layout used by the open-source libopenmetaverse decoder.
 */
object TerrainDecoder {
    const val LAYER_LAND = 0x4C
    const val PATCH_SIZE = 16
    const val PATCHES_PER_EDGE = 16
    private const val END_OF_PATCHES = 97
    private const val OO_SQRT2 = 0.7071067811865475f

    private val dequantize = FloatArray(256) { 1f + 2f * ((it % 16) + (it / 16)) }
    private val cosines = FloatArray(256).also { t ->
        val h = (PI.toFloat() * 0.5f / 16f)
        for (u in 0 until 16) for (n in 0 until 16) t[u * 16 + n] = cos((2f * n + 1f) * u * h)
    }

    /** Zig-zag order: copyMatrix[row * 16 + col] is the index in the coded stream. */
    val copyMatrix = IntArray(256).also { m ->
        var diag = false
        var right = true
        var i = 0
        var j = 0
        var count = 0
        while (i < 16 && j < 16) {
            m[j * 16 + i] = count++
            if (!diag) {
                if (right) {
                    if (i < 15) i++ else j++
                    right = false
                    diag = true
                } else {
                    if (j < 15) j++ else i++
                    right = true
                    diag = true
                }
            } else {
                if (right) {
                    i++
                    j--
                    if (i == 15 || j == 0) diag = false
                } else {
                    i--
                    j++
                    if (j == 15 || i == 0) diag = false
                }
            }
        }
    }

    class Group(val type: Int, val patchSize: Int, val patches: List<TerrainPatch>)

    /** Decode a LayerData payload. Returns patches decoded before any damage; malformed data throws IllegalArgumentException. */
    fun decode(data: ByteArray): Group {
        val r = BitReader(data)
        r.int(16) // stride
        val patchSize = r.int(8)
        val type = r.int(8)
        require(patchSize == PATCH_SIZE) { "Unsupported terrain patch size $patchSize" }
        val patches = ArrayList<TerrainPatch>()
        if (type != LAYER_LAND) return Group(type, patchSize, patches)
        val coeffs = IntArray(256)
        while (true) {
            val quantWBits = r.int(8)
            if (quantWBits == END_OF_PATCHES) break
            val dcOffset = r.float()
            val range = r.int(16)
            val patchIds = r.int(10)
            val wordBits = (quantWBits and 0x0F) + 2
            val px = patchIds shr 5
            val py = patchIds and 0x1F
            require(px < PATCHES_PER_EDGE && py < PATCHES_PER_EDGE) { "Terrain patch $px,$py is outside the region" }
            decodeCoefficients(r, coeffs, wordBits)
            patches += TerrainPatch(px, py, reconstruct(coeffs, quantWBits, range, dcOffset))
        }
        return Group(type, patchSize, patches)
    }

    private fun decodeCoefficients(r: BitReader, out: IntArray, wordBits: Int) {
        var n = 0
        while (n < 256) {
            if (r.int(1) == 0) {
                out[n++] = 0
                continue
            } // 0: a zero
            if (r.int(1) == 0) {
                while (n < 256) out[n++] = 0
                return
            } // 10: end of block
            val negative = r.int(1) != 0 // 11x: a value
            val v = r.int(wordBits)
            out[n++] = if (negative) -v else v
        }
    }

    private fun reconstruct(coeffs: IntArray, quantWBits: Int, range: Int, dcOffset: Float): FloatArray {
        val prequant = (quantWBits shr 4) + 2
        val quantize = 1 shl prequant
        val mult = (1f / quantize) * range
        val addval = mult * (1 shl (prequant - 1)) + dcOffset

        val block = FloatArray(256) { coeffs[copyMatrix[it]] * dequantize[it] }
        val tmp = FloatArray(256)
        for (c in 0 until 16) {
            for (n in 0 until 16) {
                var total = OO_SQRT2 * block[c]
                for (u in 1 until 16) total += block[u * 16 + c] * cosines[u * 16 + n]
                tmp[16 * n + c] = total
            }
        }
        val oosob = 2f / 16f
        for (line in 0 until 16) {
            val ls = line * 16
            for (n in 0 until 16) {
                var total = OO_SQRT2 * tmp[ls]
                for (u in 1 until 16) total += tmp[ls + u] * cosines[u * 16 + n]
                block[ls + n] = total * oosob
            }
        }
        return FloatArray(256) { block[it] * mult + addval }
    }
}

/** The 256 x 256 height samples of a region, filled in patch by patch as LayerData arrives. */
class Heightmap {
    val heights = FloatArray(SIZE * SIZE)
    private val have = BooleanArray(PATCHES_PER_EDGE * PATCHES_PER_EDGE)
    private val dirtyPatches = BooleanArray(PATCHES_PER_EDGE * PATCHES_PER_EDGE)

    @Volatile var version = 0
        private set
    val patchCount: Int get() = have.count { it }
    val isComplete: Boolean get() = have.all { it }

    @Synchronized fun put(p: TerrainPatch) {
        for (j in 0 until 16) for (i in 0 until 16) heights[(p.y * 16 + j) * SIZE + (p.x * 16 + i)] = p.heights[j * 16 + i]
        val patchIndex = p.y * PATCHES_PER_EDGE + p.x
        have[patchIndex] = true
        dirtyPatches[patchIndex] = true
        version++
    }

    @Synchronized fun clear() {
        heights.fill(0f)
        have.fill(false)
        dirtyPatches.fill(true)
        version++
    }

    fun has(px: Int, py: Int) = have[py * PATCHES_PER_EDGE + px]

    @Synchronized fun isPatchDirty(px: Int, py: Int): Boolean = dirtyPatches[py * PATCHES_PER_EDGE + px]

    @Synchronized fun consumeDirtyPatches(): BooleanArray {
        val snapshot = dirtyPatches.copyOf()
        dirtyPatches.fill(false)
        return snapshot
    }

    @Synchronized fun snapshotHeights(): FloatArray = heights.copyOf()

    @Synchronized fun snapshotHeightsAndConsumeDirty(): Pair<FloatArray, BooleanArray> {
        val heightsCopy = heights.copyOf()
        val dirtyCopy = dirtyPatches.copyOf()
        dirtyPatches.fill(false)
        return heightsCopy to dirtyCopy
    }

    @Synchronized fun snapshotHeightsAndHave(): Pair<FloatArray, BooleanArray>? {
        if (have.none { it }) return null
        return heights.copyOf() to have.copyOf()
    }

    /** Take a thread-safe immutable snapshot of loaded heights and patch flags for background workers. */
    @Synchronized fun snapshotImmutable(): HeightmapSnapshot? {
        if (have.none { it }) return null
        return HeightmapSnapshot(
            version = version,
            heights = heights.copyOf(),
            have = have.copyOf(),
        )
    }

    /**
     * Thread-safe pure-Kotlin 2D DDA grid traversal ray-terrain intersection.
     *
     * Takes a synchronized snapshot of the 256x256 height grid and loaded patch flags, traverses
     * only cells whose 4 corner samples reside in loaded patches, and intersects each candidate
     * cell's two triangles via Möller–Trumbore to return the closest hit in
     * `[minDistance, maxDistance]`.
     */
    fun raycast(
        ray: Ray3,
        minDistance: Float = DEFAULT_MIN_RAY_DIST,
        maxDistance: Float = DEFAULT_MAX_RAY_DIST,
    ): TerrainRayHit? {
        if (maxDistance <= minDistance) return null
        val snapshot = snapshotHeightsAndHave() ?: return null
        val h = snapshot.first
        val loaded = snapshot.second

        val maxCoord = (SIZE - 1).toFloat()
        var tMin = minDistance
        var tMax = maxDistance

        // Clip ray against 2D region XY bounds [0, 255] x [0, 255].
        if (abs(ray.dir.x) < RAY_AXIS_EPS) {
            if (ray.origin.x < 0f || ray.origin.x > maxCoord) return null
        } else {
            val invDx = 1f / ray.dir.x
            var tx1 = (0f - ray.origin.x) * invDx
            var tx2 = (maxCoord - ray.origin.x) * invDx
            if (tx1 > tx2) {
                val tmp = tx1
                tx1 = tx2
                tx2 = tmp
            }
            if (tx1 > tMin) tMin = tx1
            if (tx2 < tMax) tMax = tx2
            if (tMin > tMax) return null
        }

        if (abs(ray.dir.y) < RAY_AXIS_EPS) {
            if (ray.origin.y < 0f || ray.origin.y > maxCoord) return null
        } else {
            val invDy = 1f / ray.dir.y
            var ty1 = (0f - ray.origin.y) * invDy
            var ty2 = (maxCoord - ray.origin.y) * invDy
            if (ty1 > ty2) {
                val tmp = ty1
                ty1 = ty2
                ty2 = tmp
            }
            if (ty1 > tMin) tMin = ty1
            if (ty2 < tMax) tMax = ty2
            if (tMin > tMax) return null
        }

        val maxCell = SIZE - 2
        val startX = ray.origin.x + ray.dir.x * tMin
        val startY = ray.origin.y + ray.dir.y * tMin
        var cx = floor(startX).toInt().coerceIn(0, maxCell)
        var cy = floor(startY).toInt().coerceIn(0, maxCell)

        val stepX = when {
            ray.dir.x > RAY_AXIS_EPS -> 1
            ray.dir.x < -RAY_AXIS_EPS -> -1
            else -> 0
        }
        val stepY = when {
            ray.dir.y > RAY_AXIS_EPS -> 1
            ray.dir.y < -RAY_AXIS_EPS -> -1
            else -> 0
        }

        val tDeltaX = if (stepX != 0) abs(1f / ray.dir.x) else Float.POSITIVE_INFINITY
        val tDeltaY = if (stepY != 0) abs(1f / ray.dir.y) else Float.POSITIVE_INFINITY

        val nextBoundaryX = if (stepX > 0) (cx + 1).toFloat() else cx.toFloat()
        val nextBoundaryY = if (stepY > 0) (cy + 1).toFloat() else cy.toFloat()
        var tMaxX = if (stepX != 0) ((nextBoundaryX - ray.origin.x) / ray.dir.x).coerceAtLeast(tMin) else Float.POSITIVE_INFINITY
        var tMaxY = if (stepY != 0) ((nextBoundaryY - ray.origin.y) / ray.dir.y).coerceAtLeast(tMin) else Float.POSITIVE_INFINITY

        var tCurrent = tMin
        val maxSteps = SIZE * 3
        var steps = 0

        while (cx in 0..maxCell && cy in 0..maxCell && tCurrent <= tMax && steps < maxSteps) {
            steps++
            val tNext = minOf(tMaxX, tMaxY, tMax)

            if (isCellLoaded(loaded, cx, cy)) {
                val row0 = cy * SIZE
                val row1 = (cy + 1) * SIZE
                val h00 = h[row0 + cx]
                val h10 = h[row0 + cx + 1]
                val h01 = h[row1 + cx]
                val h11 = h[row1 + cx + 1]

                val cellMinZ = minOf(minOf(h00, h10), minOf(h01, h11))
                val cellMaxZ = maxOf(maxOf(h00, h10), maxOf(h01, h11))
                val z0 = ray.origin.z + ray.dir.z * tCurrent
                val z1 = ray.origin.z + ray.dir.z * tNext
                val rayMinZ = minOf(z0, z1)
                val rayMaxZ = maxOf(z0, z1)

                if (rayMaxZ >= cellMinZ - CELL_Z_EPS && rayMinZ <= cellMaxZ + CELL_Z_EPS) {
                    val fx0 = cx.toFloat()
                    val fx1 = (cx + 1).toFloat()
                    val fy0 = cy.toFloat()
                    val fy1 = (cy + 1).toFloat()
                    val v00 = Vec3(fx0, fy0, h00)
                    val v10 = Vec3(fx1, fy0, h10)
                    val v01 = Vec3(fx0, fy1, h01)
                    val v11 = Vec3(fx1, fy1, h11)

                    val t1 = intersectTriangle(ray, v00, v10, v11, minDistance, maxDistance)
                    val t2 = intersectTriangle(ray, v00, v11, v01, minDistance, maxDistance)
                    val bestT = when {
                        t1 != null && t2 != null -> minOf(t1, t2)
                        t1 != null -> t1
                        else -> t2
                    }
                    if (bestT != null) {
                        return TerrainRayHit(distance = bestT, worldPoint = ray.pointAt(bestT))
                    }
                }
            }

            if (stepX == 0 && stepY == 0) break
            if (tMaxX < tMaxY) {
                tCurrent = tMaxX
                tMaxX += tDeltaX
                cx += stepX
            } else if (tMaxY < tMaxX) {
                tCurrent = tMaxY
                tMaxY += tDeltaY
                cy += stepY
            } else {
                tCurrent = tMaxX
                tMaxX += tDeltaX
                tMaxY += tDeltaY
                cx += stepX
                cy += stepY
            }
        }
        return null
    }

    /** Height at a region position, or null if that patch has not arrived. */
    fun at(x: Float, y: Float): Float? {
        val ix = x.toInt().coerceIn(0, SIZE - 1)
        val iy = y.toInt().coerceIn(0, SIZE - 1)
        return if (have[(iy / 16) * PATCHES_PER_EDGE + ix / 16]) heights[iy * SIZE + ix] else null
    }

    private fun isCellLoaded(loaded: BooleanArray, cx: Int, cy: Int): Boolean {
        val px0 = cx shr 4
        val py0 = cy shr 4
        if (!loaded[py0 * PATCHES_PER_EDGE + px0]) return false
        val px1 = (cx + 1) shr 4
        val py1 = (cy + 1) shr 4
        if (px1 != px0 && !loaded[py0 * PATCHES_PER_EDGE + px1]) return false
        if (py1 != py0 && !loaded[py1 * PATCHES_PER_EDGE + px0]) return false
        if (px1 != px0 && py1 != py0 && !loaded[py1 * PATCHES_PER_EDGE + px1]) return false
        return true
    }

    private fun intersectTriangle(
        ray: Ray3,
        v0: Vec3,
        v1: Vec3,
        v2: Vec3,
        minDistance: Float,
        maxDistance: Float,
    ): Float? {
        val e1 = v1 - v0
        val e2 = v2 - v0
        val pvec = ray.dir.cross(e2)
        val det = e1.dot(pvec)
        if (abs(det) < TRI_DET_EPS) return null
        val invDet = 1f / det
        val tvec = ray.origin - v0
        val u = tvec.dot(pvec) * invDet
        if (u < -TRI_BARY_EPS || u > 1f + TRI_BARY_EPS) return null
        val qvec = tvec.cross(e1)
        val v = ray.dir.dot(qvec) * invDet
        if (v < -TRI_BARY_EPS || u + v > 1f + TRI_BARY_EPS) return null
        val t = e2.dot(qvec) * invDet
        return if (t in minDistance..maxDistance) t else null
    }

    companion object {
        const val SIZE = 256
        const val PATCHES_PER_EDGE = TerrainDecoder.PATCHES_PER_EDGE
        const val DEFAULT_MIN_RAY_DIST = 0.05f
        const val DEFAULT_MAX_RAY_DIST = 256f
        private const val RAY_AXIS_EPS = 1e-7f
        private const val CELL_Z_EPS = 1e-3f
        private const val TRI_DET_EPS = 1e-7f
        private const val TRI_BARY_EPS = 1e-5f
    }
}

/**
 * Immutable snapshot of region terrain heights and loaded patch flags for off-thread consumers
 * (e.g., background grass foliage tessellation).
 */
class HeightmapSnapshot(
    val version: Int,
    private val heights: FloatArray,
    private val have: BooleanArray,
) {
    /** Height at a region position, or null if that patch was not loaded when snapshotted. */
    fun at(x: Float, y: Float): Float? {
        val ix = x.toInt().coerceIn(0, Heightmap.SIZE - 1)
        val iy = y.toInt().coerceIn(0, Heightmap.SIZE - 1)
        return if (have[(iy / 16) * Heightmap.PATCHES_PER_EDGE + ix / 16]) {
            heights[iy * Heightmap.SIZE + ix]
        } else {
            null
        }
    }
}
