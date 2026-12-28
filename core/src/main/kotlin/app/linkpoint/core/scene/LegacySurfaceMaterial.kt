package app.linkpoint.core.scene

import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.image.TextureUsage
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Shared legacy Second Life `FaceAppearance` surface finish fallback:
 * - Maps legacy `shininess` levels (`NONE`, `LOW`, `MEDIUM`, `HIGH`) into bounded dielectric
 *   roughness values (`metallic = 0.0f`).
 * - Generates small, seamlessly tileable procedural tangent-space normal maps for all 15
 *   procedural bumpiness presets (`3..17`: Woodgrain through Weave).
 * - Derives tangent-space normal relief from diffuse luminance for `BRIGHTNESS` (`1`) and
 *   `DARKNESS` (`2`).
 *
 * Used strictly as a fallback when neither an explicit glTF 2.0 PBR material nor a legacy
 * `RenderMaterials` asset is bound to the face.
 */
object LegacySurfaceMaterial {
    // Official Second Life lltextureentry.h shininess levels (TEM_SHINY_MASK = 0x03).
    const val SHININESS_NONE: Int = 0
    const val SHININESS_LOW: Int = 1
    const val SHININESS_MEDIUM: Int = 2
    const val SHININESS_HIGH: Int = 3

    // Bounded dielectric roughness values matching LitMaterial.LEGACY_PRIM_PBR (0.85f) at NONE.
    const val ROUGHNESS_NONE: Float = 0.85f
    const val ROUGHNESS_LOW: Float = 0.55f
    const val ROUGHNESS_MEDIUM: Float = 0.32f
    const val ROUGHNESS_HIGH: Float = 0.15f

    // Official Second Life lltextureentry.h bumpiness presets (TEM_BUMP_MASK = 0x1F).
    const val BUMP_NONE: Int = 0
    const val BUMP_BRIGHTNESS: Int = 1
    const val BUMP_DARKNESS: Int = 2
    const val BUMP_WOODGRAIN: Int = 3
    const val BUMP_BARK: Int = 4
    const val BUMP_BRICKS: Int = 5
    const val BUMP_CHECKER: Int = 6
    const val BUMP_CONCRETE: Int = 7
    const val BUMP_CRUSTYTILE: Int = 8
    const val BUMP_CUTSTONE: Int = 9
    const val BUMP_DISKS: Int = 10
    const val BUMP_GRAVEL: Int = 11
    const val BUMP_PETRIDISH: Int = 12
    const val BUMP_SIDING: Int = 13
    const val BUMP_STONETILE: Int = 14
    const val BUMP_STUCCO: Int = 15
    const val BUMP_SUCTION: Int = 16
    const val BUMP_WEAVE: Int = 17

    /** Default resolution for shared procedural bump normal maps (64x64 RGBA8 = 16 KB each). */
    const val DEFAULT_PROCEDURAL_SIZE: Int = 64

    /** Default max dimension for diffuse-luminance derived normal maps (128x128 RGBA8 <= 64 KB). */
    const val DEFAULT_LUMINANCE_MAX_DIM: Int = 128

    private val SHININESS_PBR: Array<ResolvedPbr> = arrayOf(
        dielectricPbr(ROUGHNESS_NONE),
        dielectricPbr(ROUGHNESS_LOW),
        dielectricPbr(ROUGHNESS_MEDIUM),
        dielectricPbr(ROUGHNESS_HIGH),
    )

    private fun dielectricPbr(roughness: Float): ResolvedPbr = ResolvedPbr(
        baseColor = floatArrayOf(1f, 1f, 1f, 1f),
        metallic = 0.0f,
        roughness = roughness,
        emissive = floatArrayOf(0f, 0f, 0f),
        alphaMode = AlphaMode.OPAQUE,
        alphaCutoff = 0.5f,
        doubleSided = false,
        textures = emptyMap(),
        transforms = emptyMap(),
    )

    /** Masks [shininess] to the 2-bit Second Life wire range (`0..3`). */
    fun normalizedShininess(shininess: Int): Int = shininess and FaceAppearance.TEM_SHINY_MASK

    /** Masks [bumpiness] to the 5-bit Second Life wire range (`0..31`). */
    fun normalizedBumpiness(bumpiness: Int): Int = bumpiness and FaceAppearance.TEM_BUMP_MASK

    /** True when [bumpiness] is one of the 15 procedural presets (`3..17`). */
    fun isProceduralBump(bumpiness: Int): Boolean {
        val masked = normalizedBumpiness(bumpiness)
        return masked in BUMP_WOODGRAIN..BUMP_WEAVE
    }

    /** True when [bumpiness] derives normal relief from diffuse luminance (`1` or `2`). */
    fun isLuminanceBump(bumpiness: Int): Boolean {
        val masked = normalizedBumpiness(bumpiness)
        return masked == BUMP_BRIGHTNESS || masked == BUMP_DARKNESS
    }

    /** Maps luminance bump presets (`1` or `2`) to their dedicated [TextureUsage] role, or `null` otherwise. */
    fun luminanceBumpUsage(bumpiness: Int): TextureUsage? = when (normalizedBumpiness(bumpiness)) {
        BUMP_BRIGHTNESS -> TextureUsage.LUMINANCE_BUMP_BRIGHTNESS
        BUMP_DARKNESS -> TextureUsage.LUMINANCE_BUMP_DARKNESS
        else -> null
    }

    /** True when [bumpiness] maps to any supported non-zero preset (`1..17`). */
    fun isSupportedBump(bumpiness: Int): Boolean {
        val masked = normalizedBumpiness(bumpiness)
        return masked in BUMP_BRIGHTNESS..BUMP_WEAVE
    }

    /**
     * Maps legacy `FaceAppearance.shininess` (`0..3`) to a bounded dielectric roughness in
     * `[0.15f, 0.85f]`.
     */
    fun roughnessForShininess(shininess: Int): Float = when (normalizedShininess(shininess)) {
        SHININESS_LOW -> ROUGHNESS_LOW
        SHININESS_MEDIUM -> ROUGHNESS_MEDIUM
        SHININESS_HIGH -> ROUGHNESS_HIGH
        else -> ROUGHNESS_NONE
    }

    /**
     * Returns a reusable dielectric [ResolvedPbr] (`metallic = 0.0f`) for [shininess], or
     * `null` when [shininess] is [SHININESS_NONE] and [includeNone] is `false`.
     */
    fun toDielectricPbr(shininess: Int, includeNone: Boolean = false): ResolvedPbr? {
        val masked = normalizedShininess(shininess)
        if (masked == SHININESS_NONE && !includeNone) return null
        return SHININESS_PBR[masked]
    }

    /**
     * Generates a seamlessly tileable RGBA8 tangent-space normal map for procedural bumpiness
     * preset [preset] (`3..17`). Returns `null` if [preset] is not a procedural preset.
     */
    fun generateProceduralBumpNormalMap(
        preset: Int,
        size: Int = DEFAULT_PROCEDURAL_SIZE,
    ): TextureData? {
        val masked = normalizedBumpiness(preset)
        if (masked !in BUMP_WOODGRAIN..BUMP_WEAVE) return null
        val dim = size.coerceIn(16, 256)
        val height = FloatArray(dim * dim)
        val strength = when (masked) {
            BUMP_WOODGRAIN -> 2.2f
            BUMP_BARK -> 3.0f
            BUMP_BRICKS -> 3.4f
            BUMP_CHECKER -> 2.8f
            BUMP_CONCRETE -> 2.0f
            BUMP_CRUSTYTILE -> 2.8f
            BUMP_CUTSTONE -> 3.2f
            BUMP_DISKS -> 3.0f
            BUMP_GRAVEL -> 3.2f
            BUMP_PETRIDISH -> 2.8f
            BUMP_SIDING -> 3.0f
            BUMP_STONETILE -> 2.8f
            BUMP_STUCCO -> 2.4f
            BUMP_SUCTION -> 3.0f
            BUMP_WEAVE -> 2.8f
            else -> 2.5f
        }
        val invDim = 1f / dim.toFloat()
        for (y in 0 until dim) {
            val v = y * invDim
            for (x in 0 until dim) {
                val u = x * invDim
                height[y * dim + x] = sampleProceduralHeight(masked, u, v)
            }
        }
        return heightfieldToNormalTexture(
            height = height,
            width = dim,
            heightPx = dim,
            strength = strength,
            isTopDown = false,
        )
    }

    /**
     * Derives a tileable RGBA8 tangent-space normal map from the luminance of an uncompressed
     * RGBA8 [diffuse] texture for [BUMP_BRIGHTNESS] (`invert = false`) or [BUMP_DARKNESS]
     * (`invert = true`). Returns `null` when [diffuse] has no usable RGBA8 pixel data.
     */
    fun generateLuminanceBumpNormalMap(
        diffuse: TextureData,
        invert: Boolean,
        maxDim: Int = DEFAULT_LUMINANCE_MAX_DIM,
    ): TextureData? {
        if (diffuse.pixelFormat != TexturePixelFormat.RGBA8) return null
        if (diffuse.levels.isEmpty() || diffuse.width <= 0 || diffuse.height <= 0) return null
        val cap = maxDim.coerceIn(16, 512)

        // Pick the highest-resolution mip level within cap (or fall back to level 0 and box-downsample).
        var chosenLevel = -1
        for (lvl in diffuse.levels.indices) {
            val raw = diffuse.levels[lvl]
            val lw = diffuse.levelWidth(lvl)
            val lh = diffuse.levelHeight(lvl)
            if (lw <= 0 || lh <= 0 || raw.size < lw * lh * 4) continue
            if (chosenLevel < 0) chosenLevel = lvl
            if (max(lw, lh) <= cap) {
                chosenLevel = lvl
                break
            }
        }
        if (chosenLevel < 0) return null

        val srcBytes = diffuse.levels[chosenLevel]
        val srcW = diffuse.levelWidth(chosenLevel)
        val srcH = diffuse.levelHeight(chosenLevel)

        val scale = if (max(srcW, srcH) > cap) cap.toFloat() / max(srcW, srcH).toFloat() else 1f
        val dstW = max(1, (srcW * scale).roundToInt()).coerceAtMost(cap)
        val dstH = max(1, (srcH * scale).roundToInt()).coerceAtMost(cap)
        val height = FloatArray(dstW * dstH)

        for (y in 0 until dstH) {
            val sy = min(srcH - 1, (y * srcH) / dstH)
            for (x in 0 until dstW) {
                val sx = min(srcW - 1, (x * srcW) / dstW)
                val off = (sy * srcW + sx) * 4
                val r = (srcBytes[off].toInt() and 0xFF) / 255f
                val g = (srcBytes[off + 1].toInt() and 0xFF) / 255f
                val b = (srcBytes[off + 2].toInt() and 0xFF) / 255f
                val lum = 0.299f * r + 0.587f * g + 0.114f * b
                height[y * dstW + x] = if (invert) 1f - lum else lum
            }
        }

        return heightfieldToNormalTexture(
            height = height,
            width = dstW,
            heightPx = dstH,
            strength = 2.6f,
            isTopDown = diffuse.isTopDown,
        )
    }

    internal fun heightfieldToNormalTexture(
        height: FloatArray,
        width: Int,
        heightPx: Int,
        strength: Float,
        isTopDown: Boolean,
    ): TextureData {
        val rgba = ByteArray(width * heightPx * 4)
        for (y in 0 until heightPx) {
            val ym = (y - 1 + heightPx) % heightPx
            val yp = (y + 1) % heightPx
            val rowM = ym * width
            val row0 = y * width
            val rowP = yp * width
            for (x in 0 until width) {
                val xm = (x - 1 + width) % width
                val xp = (x + 1) % width
                // Tileable 3x3 Sobel gradient for smooth anti-aliased tangent normals.
                val tl = height[rowM + xm]
                val tc = height[rowM + x]
                val tr = height[rowM + xp]
                val ml = height[row0 + xm]
                val mr = height[row0 + xp]
                val bl = height[rowP + xm]
                val bc = height[rowP + x]
                val br = height[rowP + xp]

                val dx = ((tr + 2f * mr + br) - (tl + 2f * ml + bl)) * 0.25f * strength
                val dy = ((bl + 2f * bc + br) - (tl + 2f * tc + tr)) * 0.25f * strength
                val nx = -dx
                val ny = if (isTopDown) dy else -dy
                val nz = 1f
                val invLen = 1f / sqrt(nx * nx + ny * ny + nz * nz)
                val off = (row0 + x) * 4
                rgba[off] = ((nx * invLen * 0.5f + 0.5f) * 255f).roundToInt().coerceIn(0, 255).toByte()
                rgba[off + 1] = ((ny * invLen * 0.5f + 0.5f) * 255f).roundToInt().coerceIn(0, 255).toByte()
                rgba[off + 2] = ((nz * invLen * 0.5f + 0.5f) * 255f).roundToInt().coerceIn(0, 255).toByte()
                rgba[off + 3] = 0xFF.toByte()
            }
        }
        return TextureData(
            width = width,
            height = heightPx,
            levels = listOf(rgba),
            hasAlpha = false,
            isFullyTransparent = false,
            pixelFormat = TexturePixelFormat.RGBA8,
            isTopDown = isTopDown,
        )
    }

    private fun sampleProceduralHeight(preset: Int, u: Float, v: Float): Float = when (preset) {
        BUMP_WOODGRAIN -> {
            val warp = tileableValueNoise(u, v, 4, 4, 11) * 0.18f
            val rings = sin((v * 10f + warp * 6f) * 2.0 * PI).toFloat() * 0.5f + 0.5f
            val grain = tileableValueNoise(u, v, 16, 4, 23) * 0.25f
            (rings * 0.75f + grain).coerceIn(0f, 1f)
        }

        BUMP_BARK -> {
            val ridge = tileableValueNoise(u, v, 16, 4, 31)
            val detail = tileableValueNoise(u, v, 32, 8, 47)
            val furrow = abs(sin((u * 8f + ridge * 1.4f) * 2.0 * PI).toFloat())
            (furrow * 0.55f + ridge * 0.30f + detail * 0.15f).coerceIn(0f, 1f)
        }

        BUMP_BRICKS -> {
            val rows = 4f
            val cols = 2f
            val row = floor(v * rows).toInt()
            val rowF = (v * rows) - row
            val uShift = (u * cols + if ((row and 1) == 1) 0.5f else 0f)
            val colF = uShift - floor(uShift)
            val mortarV = smoothBevel(rowF, 0.08f)
            val mortarU = smoothBevel(colF, 0.05f)
            val surface = tileableValueNoise(u, v, 16, 16, 59) * 0.12f
            (min(mortarU, mortarV) * 0.88f + surface).coerceIn(0f, 1f)
        }

        BUMP_CHECKER -> {
            val cells = 4f
            val cx = floor(u * cells).toInt()
            val cy = floor(v * cells).toInt()
            val fx = u * cells - cx
            val fy = v * cells - cy
            val bevel = min(smoothBevel(fx, 0.08f), smoothBevel(fy, 0.08f))
            val raised = if (((cx + cy) and 1) == 0) 1f else 0.15f
            (raised * bevel).coerceIn(0f, 1f)
        }

        BUMP_CONCRETE -> {
            val n1 = tileableValueNoise(u, v, 8, 8, 71)
            val n2 = tileableValueNoise(u, v, 16, 16, 83)
            val n3 = tileableValueNoise(u, v, 32, 32, 97)
            (n1 * 0.50f + n2 * 0.30f + n3 * 0.20f).coerceIn(0f, 1f)
        }

        BUMP_CRUSTYTILE -> {
            val tiles = 4f
            val fx = (u * tiles) - floor(u * tiles)
            val fy = (v * tiles) - floor(v * tiles)
            val grout = min(smoothBevel(fx, 0.07f), smoothBevel(fy, 0.07f))
            val crust = tileableValueNoise(u, v, 24, 24, 107) * 0.45f +
                tileableValueNoise(u, v, 12, 12, 113) * 0.25f
            (grout * (0.45f + crust)).coerceIn(0f, 1f)
        }

        BUMP_CUTSTONE -> {
            val rows = 3f
            val row = floor(v * rows).toInt()
            val rowF = v * rows - row
            val cols = if ((row and 1) == 0) 2f else 3f
            val uShift = u * cols + row * 0.33f
            val colF = uShift - floor(uShift)
            val seam = min(smoothBevel(colF, 0.07f), smoothBevel(rowF, 0.08f))
            val chisel = tileableValueNoise(u, v, 16, 16, 127) * 0.22f
            (seam * 0.78f + chisel).coerceIn(0f, 1f)
        }

        BUMP_DISKS -> {
            val grid = 4f
            val fx = (u * grid) - floor(u * grid) - 0.5f
            val fy = (v * grid) - floor(v * grid) - 0.5f
            val dist = sqrt(fx * fx + fy * fy)
            smoothStep(0.38f, 0.28f, dist)
        }

        BUMP_GRAVEL -> {
            val cell = tileableVoronoi(u, v, 6, 139)
            val fine = tileableValueNoise(u, v, 24, 24, 149) * 0.15f
            ((1f - cell) * 0.85f + fine).coerceIn(0f, 1f)
        }

        BUMP_PETRIDISH -> {
            val grid = 3f
            val fx = (u * grid) - floor(u * grid) - 0.5f
            val fy = (v * grid) - floor(v * grid) - 0.5f
            val dist = sqrt(fx * fx + fy * fy)
            val rim = 1f - smoothStep(0.06f, 0.12f, abs(dist - 0.34f))
            val center = smoothStep(0.24f, 0.05f, dist) * 0.35f
            (rim * 0.85f + center).coerceIn(0f, 1f)
        }

        BUMP_SIDING -> {
            val planks = 6f
            val pv = (v * planks) - floor(v * planks)
            val lip = smoothStep(0.0f, 0.08f, pv)
            val slope = 1f - pv * 0.75f
            val grain = tileableValueNoise(u, v, 16, 8, 163) * 0.08f
            (lip * slope + grain).coerceIn(0f, 1f)
        }

        BUMP_STONETILE -> {
            val tiles = 4f
            val fx = (u * tiles) - floor(u * tiles)
            val fy = (v * tiles) - floor(v * tiles)
            val bevel = min(smoothBevel(fx, 0.10f), smoothBevel(fy, 0.10f))
            val stone = tileableValueNoise(u, v, 16, 16, 173) * 0.18f
            (bevel * 0.82f + stone).coerceIn(0f, 1f)
        }

        BUMP_STUCCO -> {
            val n1 = tileableValueNoise(u, v, 12, 12, 181)
            val n2 = tileableValueNoise(u, v, 24, 24, 191)
            val dapple = abs(n1 - 0.5f) * 2f
            (0.35f + dapple * 0.40f + n2 * 0.25f).coerceIn(0f, 1f)
        }

        BUMP_SUCTION -> {
            val grid = 4f
            val fx = (u * grid) - floor(u * grid) - 0.5f
            val fy = (v * grid) - floor(v * grid) - 0.5f
            val dist = sqrt(fx * fx + fy * fy)
            val outer = smoothStep(0.42f, 0.30f, dist)
            val cup = smoothStep(0.26f, 0.08f, dist)
            (outer - cup * 0.65f).coerceIn(0f, 1f)
        }

        BUMP_WEAVE -> {
            val freq = 4f
            val su = u * freq
            val sv = v * freq
            val ix = floor(su).toInt()
            val iy = floor(sv).toInt()
            val fx = su - ix
            val fy = sv - iy
            val over = ((ix + iy) and 1) == 0
            val strandH = sin(fx * PI).toFloat().coerceAtLeast(0f) * smoothBevel(fy, 0.16f)
            val strandV = sin(fy * PI).toFloat().coerceAtLeast(0f) * smoothBevel(fx, 0.16f)
            if (over) max(strandH, strandV * 0.45f) else max(strandV, strandH * 0.45f)
        }

        else -> 0.5f
    }

    private fun smoothBevel(t: Float, edge: Float): Float {
        val d = min(t, 1f - t)
        return smoothStep(0f, edge, d)
    }

    private fun smoothStep(edge0: Float, edge1: Float, x: Float): Float {
        if (edge0 == edge1) return if (x < edge0) 0f else 1f
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun tileableValueNoise(u: Float, v: Float, periodX: Int, periodY: Int, seed: Int): Float {
        val fx = u * periodX
        val fy = v * periodY
        val x0 = floor(fx).toInt()
        val y0 = floor(fy).toInt()
        val tx = fx - x0
        val ty = fy - y0
        val sx = tx * tx * (3f - 2f * tx)
        val sy = ty * ty * (3f - 2f * ty)
        val ix0 = ((x0 % periodX) + periodX) % periodX
        val iy0 = ((y0 % periodY) + periodY) % periodY
        val ix1 = (ix0 + 1) % periodX
        val iy1 = (iy0 + 1) % periodY

        val n00 = hash01(ix0, iy0, seed)
        val n10 = hash01(ix1, iy0, seed)
        val n01 = hash01(ix0, iy1, seed)
        val n11 = hash01(ix1, iy1, seed)
        val nx0 = n00 + (n10 - n00) * sx
        val nx1 = n01 + (n11 - n01) * sx
        return nx0 + (nx1 - nx0) * sy
    }

    private fun tileableVoronoi(u: Float, v: Float, period: Int, seed: Int): Float {
        val fx = u * period
        val fy = v * period
        val cx = floor(fx).toInt()
        val cy = floor(fy).toInt()
        var minDistSq = Float.MAX_VALUE
        for (dy in -1..1) {
            for (dx in -1..1) {
                val gx = ((cx + dx) % period + period) % period
                val gy = ((cy + dy) % period + period) % period
                val px = cx + dx + 0.15f + 0.70f * hash01(gx, gy, seed)
                val py = cy + dy + 0.15f + 0.70f * hash01(gx, gy, seed + 17)
                val ddx = fx - px
                val ddy = fy - py
                val d2 = ddx * ddx + ddy * ddy
                if (d2 < minDistSq) minDistSq = d2
            }
        }
        return sqrt(minDistSq).coerceIn(0f, 1f)
    }

    private fun hash01(x: Int, y: Int, seed: Int): Float {
        var h = x * 374761393 + y * 668265263 + seed * 1442695041
        h = (h xor (h ushr 13)) * 1274126177
        h = h xor (h ushr 16)
        return (h and 0x7FFFFFFF).toFloat() / 0x7FFFFFFF.toFloat()
    }
}
