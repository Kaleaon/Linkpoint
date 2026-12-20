package app.linkpoint.core.terrain

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Terrain texturing the way the official viewer does it (LLVLComposition::generateHeights): each
 * texel gets a composition value 0..3 from its height plus Perlin noise, measured against start
 * heights and ranges interpolated between the region's four corners. The value blends the four
 * detail textures (0 = lowest, usually dirt, 3 = highest, usually rock). Port of terrain.ts.
 */
object TerrainComposition {
    private val BASE = intArrayOf(
        151, 160, 137, 91, 90, 15, 131, 13, 201, 95, 96, 53, 194, 233, 7, 225, 140, 36, 103, 30, 69, 142, 8, 99, 37, 240, 21, 10, 23,
        190, 6, 148, 247, 120, 234, 75, 0, 26, 197, 62, 94, 252, 219, 203, 117, 35, 11, 32, 57, 177, 33, 88, 237, 149, 56, 87, 174, 20,
        125, 136, 171, 168, 68, 175, 74, 165, 71, 134, 139, 48, 27, 166, 77, 146, 158, 231, 83, 111, 229, 122, 60, 211, 133, 230, 220,
        105, 92, 41, 55, 46, 245, 40, 244, 102, 143, 54, 65, 25, 63, 161, 1, 216, 80, 73, 209, 76, 132, 187, 208, 89, 18, 169, 200, 196,
        135, 130, 116, 188, 159, 86, 164, 100, 109, 198, 173, 186, 3, 64, 52, 217, 226, 250, 124, 123, 5, 202, 38, 147, 118, 126, 255,
        82, 85, 212, 207, 206, 59, 227, 47, 16, 58, 17, 182, 189, 28, 42, 223, 183, 170, 213, 119, 248, 152, 2, 44, 154, 163, 70, 221,
        153, 101, 155, 167, 43, 172, 9, 129, 22, 39, 253, 19, 98, 108, 110, 79, 113, 224, 232, 178, 185, 112, 104, 218, 246, 97, 228,
        251, 34, 242, 193, 238, 210, 144, 12, 191, 179, 162, 241, 81, 51, 145, 235, 249, 14, 239, 107, 49, 192, 214, 31, 181, 199, 106,
        157, 184, 84, 204, 176, 115, 121, 50, 45, 127, 4, 150, 254, 138, 236, 205, 93, 222, 114, 67, 29, 24, 72, 243, 141, 128, 195, 78,
        66, 215, 61, 156, 180,
    )
    private val PERM = BASE + BASE

    private fun fade(t: Double) = t * t * t * (t * (t * 6 - 15) + 10)
    private fun lerp(t: Double, a: Double, b: Double) = a + t * (b - a)
    private fun grad(hash: Int, x: Double, y: Double): Double {
        val h = hash and 7
        val u = if (h < 4) x else y
        val v = if (h < 4) y else x
        return (if (h and 1 == 0) u else -u) + (if (h and 2 == 0) v else -v)
    }

    /** 2D Perlin noise, deterministic, roughly in -1..1. */
    fun noise2(xIn: Double, yIn: Double): Double {
        val xi = floor(xIn).toInt() and 255
        val yi = floor(yIn).toInt() and 255
        val x = xIn - floor(xIn)
        val y = yIn - floor(yIn)
        val u = fade(x)
        val v = fade(y)
        val a = PERM[xi] + yi
        val b = PERM[xi + 1] + yi
        return lerp(
            v,
            lerp(u, grad(PERM[a], x, y), grad(PERM[b], x - 1, y)),
            lerp(u, grad(PERM[a + 1], x, y - 1), grad(PERM[b + 1], x - 1, y - 1)),
        )
    }

    fun turbulence2(x: Double, y: Double, octaves: Int): Double {
        var t = 0.0
        var f = 1.0
        repeat(octaves) {
            t += abs(noise2(x * f, y * f)) / f
            f *= 2
        }
        return t
    }

    /** Start heights and height ranges at the corners in RegionHandshake order 00, 01, 10, 11 (SW, SE, NW, NE). */
    class Params(val startHeights: FloatArray, val heightRanges: FloatArray, val originX: Double = 0.0, val originY: Double = 0.0)

    private class NoiseCacheEntry(
        val size: Int,
        val originX: Double,
        val originY: Double,
        val twiddle: DoubleArray,
    )

    @Volatile
    private var noiseCache: NoiseCacheEntry? = null

    private fun bilinear(sw: Double, se: Double, nw: Double, ne: Double, fx: Double, fy: Double) = lerp(fy, lerp(fx, sw, se), lerp(fx, nw, ne))

    /**
     * Returns the height-independent Perlin/turbulence noise offset array (`twiddle`) for the
     * given grid [size] and region origin ([originX], [originY]), reusing the cached table when
     * the key matches.
     */
    internal fun noiseOffsetsFor(size: Int, originX: Double, originY: Double): DoubleArray {
        val cached = noiseCache
        if (cached != null && cached.size == size && cached.originX == originX && cached.originY == originY) {
            return cached.twiddle
        }
        val twiddle = computeNoiseOffsets(size, originX, originY)
        noiseCache = NoiseCacheEntry(size, originX, originY, twiddle)
        return twiddle
    }

    internal fun computeNoiseOffsets(size: Int, originX: Double, originY: Double): DoubleArray {
        val twiddle = DoubleArray(size * size)
        val slopeSq = 1.5 * 1.5
        val xyScaleInv = 1.0 / 4.9215
        val magnitude = 2.0
        val scale = 256.0 / size
        for (j in 0 until size) {
            val y = (originY + j * scale) * xyScaleInv
            val rowOffset = j * size
            for (i in 0 until size) {
                val x = (originX + i * scale) * xyScaleInv
                var t = noise2(x * 0.2222222222, y * 0.2222222222) * 6.5
                t += turbulence2(x, y, 2) * slopeSq
                twiddle[rowOffset + i] = t * magnitude
            }
        }
        return twiddle
    }

    internal fun clearNoiseCache() {
        noiseCache = null
    }

    /** Sample-space sub-rectangle within a square composition grid (`0 <= x, y` and `x + width <= size`). */
    data class DirtyRect(
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int,
    ) {
        val sampleCount: Int get() = width * height
    }

    /**
     * Compute the tight sample-space bounding rectangle covering all dirty patches in [dirtyPatches],
     * or `null` when no patch is marked dirty.
     */
    fun dirtyRectForPatches(
        dirtyPatches: BooleanArray,
        patchSize: Int = TerrainDecoder.PATCH_SIZE,
        patchesPerEdge: Int = TerrainDecoder.PATCHES_PER_EDGE,
    ): DirtyRect? {
        require(patchSize > 0) { "patchSize must be positive: $patchSize" }
        require(patchesPerEdge > 0) { "patchesPerEdge must be positive: $patchesPerEdge" }
        require(dirtyPatches.size >= patchesPerEdge * patchesPerEdge) {
            "dirtyPatches size ${dirtyPatches.size} < ${patchesPerEdge * patchesPerEdge}"
        }
        var minPx = patchesPerEdge
        var maxPx = -1
        var minPy = patchesPerEdge
        var maxPy = -1
        for (py in 0 until patchesPerEdge) {
            val row = py * patchesPerEdge
            for (px in 0 until patchesPerEdge) {
                if (!dirtyPatches[row + px]) continue
                if (px < minPx) minPx = px
                if (px > maxPx) maxPx = px
                if (py < minPy) minPy = py
                if (py > maxPy) maxPy = py
            }
        }
        if (maxPx < minPx || maxPy < minPy) return null
        return DirtyRect(
            x = minPx * patchSize,
            y = minPy * patchSize,
            width = (maxPx - minPx + 1) * patchSize,
            height = (maxPy - minPy + 1) * patchSize,
        )
    }

    /** Composition value 0..3 for each height sample; row = y (south to north). */
    fun compose(heights: FloatArray, size: Int, p: Params): FloatArray = compose(heights, size, p, FloatArray(size * size))

    /**
     * Allocation-free overload writing composition values 0..3 into [out] and returning [out].
     * Reuses the cached region-invariant noise table for `(size, p.originX, p.originY)`.
     */
    fun compose(heights: FloatArray, size: Int, p: Params, out: FloatArray): FloatArray = composeSubRect(heights, size, p, DirtyRect(0, 0, size, size), out)

    /**
     * Compute composition values 0..3 only for samples inside [rect], writing them to their
     * corresponding `(j * size + i)` indices in [out] and returning [out].
     * Reuses the cached region-invariant noise table for `(size, p.originX, p.originY)`.
     */
    fun composeSubRect(
        heights: FloatArray,
        size: Int,
        p: Params,
        rect: DirtyRect,
        out: FloatArray,
    ): FloatArray {
        val count = size * size
        require(heights.size >= count) { "heights size ${heights.size} < $count" }
        require(out.size >= count) { "out size ${out.size} < $count" }
        require(
            rect.x >= 0 &&
                rect.y >= 0 &&
                rect.width > 0 &&
                rect.height > 0 &&
                rect.x + rect.width <= size &&
                rect.y + rect.height <= size,
        ) {
            "DirtyRect $rect out of bounds for size $size"
        }
        val twiddle = noiseOffsetsFor(size, p.originX, p.originY)
        val s0 = p.startHeights[0].toDouble()
        val s1 = p.startHeights[1].toDouble()
        val s2 = p.startHeights[2].toDouble()
        val s3 = p.startHeights[3].toDouble()
        val r0 = p.heightRanges[0].toDouble()
        val r1 = p.heightRanges[1].toDouble()
        val r2 = p.heightRanges[2].toDouble()
        val r3 = p.heightRanges[3].toDouble()
        val yEnd = rect.y + rect.height
        val xEnd = rect.x + rect.width
        for (j in rect.y until yEnd) {
            val fy = j.toDouble() / size
            val rowOffset = j * size
            for (i in rect.x until xEnd) {
                val fx = i.toDouble() / size
                val start = bilinear(s0, s1, s2, s3, fx, fy)
                val range = max(bilinear(r0, r1, r2, r3, fx, fy), 0.001)
                val idx = rowOffset + i
                val value = ((heights[idx] + twiddle[idx] - start) * 4.0) / range
                out[idx] = min(3.0, max(0.0, value)).toFloat()
            }
        }
        return out
    }

    /** One byte per sample, R = value / 3, ready to upload as an 8-bit texture. */
    fun toBytes(values: FloatArray): ByteArray = toBytes(values, ByteArray(values.size))

    /** Allocation-free overload writing one byte per sample (`R = value / 3`) into [out] and returning [out]. */
    fun toBytes(values: FloatArray, out: ByteArray): ByteArray {
        require(out.size >= values.size) { "out size ${out.size} < ${values.size}" }
        for (i in values.indices) {
            val scaled = values[i] / 3f * 255f
            out[i] = (if (scaled.isNaN()) 0 else scaled.roundToInt()).toByte()
        }
        return out
    }

    /**
     * Pack composition samples inside [rect] from row-major [values] (`size * size`) tightly into
     * `out[0 until rect.sampleCount]` for direct `glTexSubImage2D` upload.
     */
    fun toSubRectBytes(
        values: FloatArray,
        size: Int,
        rect: DirtyRect,
        out: ByteArray,
    ): ByteArray {
        val count = size * size
        require(values.size >= count) { "values size ${values.size} < $count" }
        require(
            rect.x >= 0 &&
                rect.y >= 0 &&
                rect.width > 0 &&
                rect.height > 0 &&
                rect.x + rect.width <= size &&
                rect.y + rect.height <= size,
        ) {
            "DirtyRect $rect out of bounds for size $size"
        }
        require(out.size >= rect.sampleCount) { "out size ${out.size} < ${rect.sampleCount}" }
        var dst = 0
        val yEnd = rect.y + rect.height
        val xEnd = rect.x + rect.width
        for (j in rect.y until yEnd) {
            val rowOffset = j * size
            for (i in rect.x until xEnd) {
                out[dst++] = Math.round(values[rowOffset + i] / 3f * 255f).toByte()
            }
        }
        return out
    }

    /** Colours shown for a layer until its detail texture arrives (dirt, grass, mountain, rock). */
    val FALLBACK_COLORS = arrayOf(
        floatArrayOf(0.45f, 0.36f, 0.26f),
        floatArrayOf(0.33f, 0.45f, 0.22f),
        floatArrayOf(0.5f, 0.45f, 0.4f),
        floatArrayOf(0.58f, 0.56f, 0.54f),
    )

    const val DETAIL_TILE_METRES = 16f
}
