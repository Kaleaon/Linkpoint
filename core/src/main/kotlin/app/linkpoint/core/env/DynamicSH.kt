package app.linkpoint.core.env

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Dynamic sky IBL, step 1 — analytic spherical-harmonic irradiance from the resolved sky.
 *
 * Splice of the Lumiya P3 session-31 work (FilamentDynamicSH) into Linkpoint-Android's own
 * environment model: the IndirectLight irradiance SH is derived from the resolved sky at
 * runtime (gradient + sun/moon glows) instead of staying a fixed noon constant, so the IBL
 * follows the day cycle. Pure Kotlin, no Filament/Android imports — the core stays pure JVM;
 * the app side ([IndirectLightManager], app/.../world) rebuilds its IndirectLight from
 * [EnvSample.shIrradiance] when [fingerprint] moves, with the intensity from [iblIntensity].
 *
 * SKY MODEL — the session-24 cmgen sky, evaluated analytically:
 * zenith ([Sky.blueDensity]) / horizon ([Sky.blueHorizon]) / ground, with the same t^0.6
 * (sky) / t^0.7 (ground) elevation shaping, t = |z|; ground = horizon * 0.16 — session 24's
 * constant (0.08, 0.08, 0.10) IS the noon horizon (0.4955, 0.4955, 0.64) * 0.16 to within
 * 0.002 per channel, so the fraction reproduces the noon calibration while staying dark for
 * night skies. Sun glow: sunlight * 0.6, disc core 2deg fading to 0 at 8deg, gated on the sun
 * being up; moon glow: the same shape, sunlight * 0.6 * moonBrightness, gated on the moon
 * being up (Lumiya's moon colour IS the sunlight colour, and moonIntensity/SUN_LUX IS the
 * moon brightness). Colours are the preset's display-space values, clipped to [0, 1] and
 * linearised (sRGB EOTF) exactly as cmgen linearised the PNG on input.
 *
 * PROJECTION — Fibonacci-sphere quadrature (1024 samples, weight 4*pi/N), real SH basis
 * (Filament/cmgen convention), per-band convolution with the clamped-cosine kernel
 * (pi, 2*pi/3, pi/4 for l = 0, 1, 2), pre-scaled by A_l^m / pi (Filament IndirectLight.h).
 * Sample directions, basis values and elevation shapings are precomputed once (static tables);
 * per call the only work is the radiance evaluation + accumulation (~40k flops, no trig/pow in
 * the loop — the sRGB linearise goes through a 256-entry LUT, the same 8-bit quantization
 * cmgen's PNG imposed).
 *
 * OUTPUT — FloatArray(27), 9 coefficients x 3 channels (RGB), order L00 L1-1 L10 L11 L2-2
 * L2-1 L20 L21 L22, the layout IndirectLight.Builder.irradiance(3, sh) expects. Step 3
 * of the splice regenerates the reflections cubemap and the skybox from the same sky
 * function ([DynamicCubemap] + ReflectionsManager), so the SH and the cubemap describe
 * one sky.
 *
 * Cross-checks (Lumiya session 31, measured against cmgen): uniform field -> sh[0] = 1.0;
 * noon analytic vs cmgen max coefficient diff 0.009, L00 within 0.5%, +Z irradiance 1.589 vs
 * cmgen 1.566, -Z 0.192 vs 0.225; legacy fallback (ambient as both zenith and horizon, no
 * glows) sh[0] ~ 0.65. The tests in DynamicSHTest pin these shapes on this implementation.
 */
object DynamicSH {
    /** Coefficients: 9 basis functions x 3 channels. */
    const val SH_COEFFS = 27

    /** Quadrature samples (Fibonacci sphere). */
    const val SAMPLE_COUNT = 1024

    /** Sun-glow scale (session-24 cmgen calibration). */
    const val SUN_GLOW_SCALE = 0.6

    /** Ground colour = horizon * this (see class header). */
    const val GROUND_FRACTION = 0.16

    private val COS_2_DEG = cos(Math.toRadians(2.0))
    private val COS_8_DEG = cos(Math.toRadians(8.0))

    // Pre-scale factors A_l^m / pi are applied per coefficient; both [basis] and this A table
    // (Filament IndirectLight.h, same as gen_noon_sky.py) share the Condon-Shortley sign
    // convention (negative on Y1-1, Y11, Y2-1, Y21). The matching signs cancel during
    // projection so a +X lobe produces a POSITIVE pre-scaled L11 for Filament's positive-sign
    // shader evaluation.
    private val PRE_SCALE_A = doubleArrayOf(
        0.282095, -0.488602, 0.488602, -0.488602,
        1.092548, -1.092548, 0.315392, -1.092548, 0.546274,
    )

    // Clamped-cosine convolution factors per band l = 0, 1, 2 (Ramamoorthi: pi, 2*pi/3, pi/4).
    private val BAND_FACTOR = doubleArrayOf(PI, 2.0 * PI / 3.0, PI / 4.0)
    private val BAND_OF = intArrayOf(0, 1, 1, 1, 2, 2, 2, 2, 2)

    // Static sample tables (directions, basis, elevation shapings).
    private val sampleDirs = Array(SAMPLE_COUNT) { DoubleArray(3) }
    private val sampleBasis = Array(SAMPLE_COUNT) { DoubleArray(9) }
    private val sampleTSky = DoubleArray(SAMPLE_COUNT)
    private val sampleTGround = DoubleArray(SAMPLE_COUNT)
    private val sampleUp = BooleanArray(SAMPLE_COUNT)

    // sRGB -> linear LUT (256 entries, exact sRGB EOTF).
    private val srgbLut = DoubleArray(256)

    init {
        val goldenAngle = PI * (3.0 - sqrt(5.0))
        for (i in 0 until SAMPLE_COUNT) {
            val z = 1.0 - (2.0 * i + 1.0) / SAMPLE_COUNT
            val r = sqrt(maxOf(0.0, 1.0 - z * z))
            val theta = goldenAngle * i
            val x = r * cos(theta)
            val y = r * sin(theta)
            sampleDirs[i][0] = x
            sampleDirs[i][1] = y
            sampleDirs[i][2] = z
            basis(x, y, z, sampleBasis[i])
            val t = kotlin.math.abs(z)
            sampleTSky[i] = t.pow(0.6)
            sampleTGround[i] = t.pow(0.7)
            sampleUp[i] = z >= 0.0
        }
        for (i in 0 until 256) srgbLut[i] = srgbToLinear(i / 255.0)
    }

    /** sRGB EOTF (display -> linear), the formula cmgen applies to the PNG on input. */
    fun srgbToLinear(c: Double): Double = if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)

    /** IEC 61966-2-1 sRGB OETF (linear -> display). */
    fun linearToSrgb(c: Double): Double {
        if (!(c > 0.0)) return 0.0
        return if (c <= 0.0031308) 12.92 * c else 1.055 * c.pow(1.0 / 2.4) - 0.055
    }

    /** Real SH basis with Condon-Shortley signs (Filament/cmgen convention), order Y00 Y1-1 Y10 Y11 Y2-2 Y2-1 Y20 Y21 Y22. */
    fun basis(x: Double, y: Double, z: Double, out: DoubleArray) {
        out[0] = 0.282095
        out[1] = -0.488603 * y
        out[2] = 0.488603 * z
        out[3] = -0.488603 * x
        out[4] = 1.092548 * x * y
        out[5] = -1.092548 * y * z
        out[6] = 0.315392 * (3.0 * z * z - 1.0)
        out[7] = -1.092548 * x * z
        out[8] = 0.546274 * (x * x - y * y)
    }

    // One sample's display-space sky radiance (clipped to [0, 1]) using precomputed elevation
    // weights and pre-normalized sun/moon glow directions. The single implementation of the sky
    // function shared by [skyRadiance], [computeSH], and [DynamicCubemap].
    internal fun evalSkyRadiancePrecomputed(
        zenith: DoubleArray,
        horizon: DoubleArray,
        sunlightColor: DoubleArray,
        moonBrightness: Double,
        x: Double,
        y: Double,
        z: Double,
        tSky: Double,
        tGround: Double,
        up: Boolean,
        sunActive: Boolean,
        sunDx: Double,
        sunDy: Double,
        sunDz: Double,
        moonActive: Boolean,
        moonDx: Double,
        moonDy: Double,
        moonDz: Double,
        outRgb: DoubleArray,
    ) {
        var r: Double
        var g: Double
        var b: Double
        if (up) {
            r = horizon[0] + (zenith[0] - horizon[0]) * tSky
            g = horizon[1] + (zenith[1] - horizon[1]) * tSky
            b = horizon[2] + (zenith[2] - horizon[2]) * tSky
        } else {
            val g0 = horizon[0] * GROUND_FRACTION
            val g1 = horizon[1] * GROUND_FRACTION
            val g2 = horizon[2] * GROUND_FRACTION
            r = horizon[0] + (g0 - horizon[0]) * tGround
            g = horizon[1] + (g1 - horizon[1]) * tGround
            b = horizon[2] + (g2 - horizon[2]) * tGround
        }
        if (sunActive) {
            val glow = glowFactorNormalized(x, y, z, sunDx, sunDy, sunDz)
            if (glow > 0.0) {
                val s = SUN_GLOW_SCALE * glow
                r += sunlightColor[0] * s
                g += sunlightColor[1] * s
                b += sunlightColor[2] * s
            }
        }
        if (moonActive) {
            val glow = glowFactorNormalized(x, y, z, moonDx, moonDy, moonDz)
            if (glow > 0.0) {
                val s = SUN_GLOW_SCALE * moonBrightness * glow
                r += sunlightColor[0] * s
                g += sunlightColor[1] * s
                b += sunlightColor[2] * s
            }
        }
        outRgb[0] = r.coerceIn(0.0, 1.0)
        outRgb[1] = g.coerceIn(0.0, 1.0)
        outRgb[2] = b.coerceIn(0.0, 1.0)
    }

    /**
     * Normalizes [dir] into [out] if [enabled] and its squared length is at least `1e-12`,
     * returning true when the normalized direction is active for glow evaluation.
     */
    internal fun normalizeGlowDirection(enabled: Boolean, dir: DoubleArray, out: DoubleArray): Boolean {
        if (!enabled) return false
        val lenSq = dir[0] * dir[0] + dir[1] * dir[1] + dir[2] * dir[2]
        if (lenSq < 1e-12) return false
        val invLen = 1.0 / sqrt(lenSq)
        out[0] = dir[0] * invLen
        out[1] = dir[1] * invLen
        out[2] = dir[2] * invLen
        return true
    }

    /** Display-space sky radiance at one direction (clipped to [0, 1]). Never throws. */
    fun skyRadiance(sky: Sky, state: SkyState, x: Double, y: Double, z: Double, outRgb: DoubleArray) {
        val t = kotlin.math.abs(z)
        var sunActive = false
        var sunDx = 0.0
        var sunDy = 0.0
        var sunDz = 0.0
        if (state.sunUp) {
            val d = state.sunDirection
            val lenSq = d[0] * d[0] + d[1] * d[1] + d[2] * d[2]
            if (lenSq >= 1e-12) {
                val invLen = 1.0 / sqrt(lenSq)
                sunDx = d[0] * invLen
                sunDy = d[1] * invLen
                sunDz = d[2] * invLen
                sunActive = true
            }
        }
        var moonActive = false
        var moonDx = 0.0
        var moonDy = 0.0
        var moonDz = 0.0
        if (state.moonUp) {
            val d = state.moonDirection
            val lenSq = d[0] * d[0] + d[1] * d[1] + d[2] * d[2]
            if (lenSq >= 1e-12) {
                val invLen = 1.0 / sqrt(lenSq)
                moonDx = d[0] * invLen
                moonDy = d[1] * invLen
                moonDz = d[2] * invLen
                moonActive = true
            }
        }
        evalSkyRadiancePrecomputed(
            zenith = sky.blueDensity,
            horizon = sky.blueHorizon,
            sunlightColor = sky.sunlightColor,
            moonBrightness = sky.moonBrightness,
            x = x,
            y = y,
            z = z,
            tSky = t.pow(0.6),
            tGround = t.pow(0.7),
            up = z >= 0.0,
            sunActive = sunActive,
            sunDx = sunDx,
            sunDy = sunDy,
            sunDz = sunDz,
            moonActive = moonActive,
            moonDx = moonDx,
            moonDy = moonDy,
            moonDz = moonDz,
            outRgb = outRgb,
        )
    }

    // Glow falloff for one disc using a pre-normalized direction: 1 inside 2deg, 0 outside 8deg,
    // linear between.
    private fun glowFactorNormalized(
        x: Double,
        y: Double,
        z: Double,
        dx: Double,
        dy: Double,
        dz: Double,
    ): Double {
        val cosang = x * dx + y * dy + z * dz
        if (cosang <= COS_8_DEG) return 0.0
        val glow = (cosang - COS_8_DEG) / (COS_2_DEG - COS_8_DEG)
        return if (glow > 1.0) 1.0 else glow
    }

    /**
     * Projects per-sample linear radiance (three arrays of [SAMPLE_COUNT]) to the pre-scaled
     * irradiance SH: quadrature + clamped-cosine convolution + A_l^m / pi pre-scale.
     * Accumulation is in double.
     */
    fun projectRadiance(linR: DoubleArray, linG: DoubleArray, linB: DoubleArray): FloatArray {
        val acc = Array(9) { DoubleArray(3) }
        val weight = 4.0 * PI / SAMPLE_COUNT
        for (i in 0 until SAMPLE_COUNT) {
            val y = sampleBasis[i]
            val lr = linR[i]
            val lg = linG[i]
            val lb = linB[i]
            for (lm in 0 until 9) {
                val w = weight * y[lm]
                acc[lm][0] += w * lr
                acc[lm][1] += w * lg
                acc[lm][2] += w * lb
            }
        }
        val sh = FloatArray(SH_COEFFS)
        for (lm in 0 until 9) {
            val conv = BAND_FACTOR[BAND_OF[lm]]
            val pre = PRE_SCALE_A[lm] / PI
            sh[lm * 3] = (acc[lm][0] * conv * pre).toFloat()
            sh[lm * 3 + 1] = (acc[lm][1] * conv * pre).toFloat()
            sh[lm * 3 + 2] = (acc[lm][2] * conv * pre).toFloat()
        }
        return sh
    }

    /** Upper radiance clamp when projecting captured HDR local probe texels into 3-band SH. */
    const val MAX_LOCAL_PROBE_RADIANCE = 64.0

    /**
     * Projects 6 cubemap faces (`+X, -X, +Y, -Y, +Z, -Z`) of size [faceSize] x [faceSize]
     * containing linear RGB or RGBA texels ([stride] = 4 for RGBA, 3 for RGB) into Filament's
     * pre-scaled 3-band diffuse irradiance SH (`FloatArray(27)`).
     *
     * Uses exact per-texel differential solid-angle weighting normalized to `4 * PI`, the same
     * OpenGL/Filament face direction mapping as [DynamicCubemap.faceDirectionInto], clamped-cosine
     * band convolution (`pi, 2*pi/3, pi/4`), and `PRE_SCALE_A / pi` pre-scaling. Non-finite or
     * negative radiance channels are clamped to `0.0`, and extreme HDR spikes are clamped to
     * [MAX_LOCAL_PROBE_RADIANCE] for numerical stability.
     *
     * Returns `null` if [faceSize] <= 0, [stride] < 3, or [facesLinear] does not supply 6 faces
     * with at least `faceSize * faceSize * stride` floats each.
     */
    fun projectCubemapMip(
        faceSize: Int,
        facesLinear: Array<FloatArray>,
        stride: Int = 4,
    ): FloatArray? {
        if (faceSize <= 0 || stride < 3 || facesLinear.size < DynamicCubemap.FACE_COUNT) return null
        val requiredLength = faceSize * faceSize * stride
        for (face in 0 until DynamicCubemap.FACE_COUNT) {
            if (facesLinear[face].size < requiredLength) return null
        }

        val acc = Array(9) { DoubleArray(3) }
        val dir = DoubleArray(3)
        val yBasis = DoubleArray(9)
        val invSize = 1.0 / faceSize
        val texelArea = 4.0 * invSize * invSize
        var totalSolidAngle = 0.0

        for (face in 0 until DynamicCubemap.FACE_COUNT) {
            val pixels = facesLinear[face]
            for (y in 0 until faceSize) {
                val v = (y + 0.5) * invSize
                val tc = 2.0 * v - 1.0
                for (x in 0 until faceSize) {
                    val u = (x + 0.5) * invSize
                    val sc = 2.0 * u - 1.0
                    val distSq = 1.0 + sc * sc + tc * tc
                    val dOmega = texelArea / (distSq * sqrt(distSq))
                    totalSolidAngle += dOmega

                    DynamicCubemap.faceDirectionInto(face, u, v, dir)
                    basis(dir[0], dir[1], dir[2], yBasis)

                    val base = (y * faceSize + x) * stride
                    val r = sanitizeLocalProbeChannel(pixels[base])
                    val g = sanitizeLocalProbeChannel(pixels[base + 1])
                    val b = sanitizeLocalProbeChannel(pixels[base + 2])
                    for (lm in 0 until 9) {
                        val w = dOmega * yBasis[lm]
                        acc[lm][0] += w * r
                        acc[lm][1] += w * g
                        acc[lm][2] += w * b
                    }
                }
            }
        }

        if (totalSolidAngle <= 0.0) return null
        val norm = (4.0 * PI) / totalSolidAngle
        val sh = FloatArray(SH_COEFFS)
        for (lm in 0 until 9) {
            val scale = norm * BAND_FACTOR[BAND_OF[lm]] * (PRE_SCALE_A[lm] / PI)
            sh[lm * 3] = (acc[lm][0] * scale).toFloat()
            sh[lm * 3 + 1] = (acc[lm][1] * scale).toFloat()
            sh[lm * 3 + 2] = (acc[lm][2] * scale).toFloat()
        }
        return sh
    }

    /**
     * Convenience overload of [projectCubemapMip] for linear `RGBA8` (`UBYTE`) cubemap mip
     * readbacks (used when `LocalProbeCapturePass` falls back to `RGBA8` offscreen targets with
     * post-processing disabled).
     */
    fun projectCubemapMipRgba8(
        faceSize: Int,
        facesRgbaBytes: Array<ByteArray>,
    ): FloatArray? {
        if (faceSize <= 0 || facesRgbaBytes.size < DynamicCubemap.FACE_COUNT) return null
        val requiredBytes = faceSize * faceSize * 4
        for (face in 0 until DynamicCubemap.FACE_COUNT) {
            if (facesRgbaBytes[face].size < requiredBytes) return null
        }
        val floatFaces = Array(DynamicCubemap.FACE_COUNT) { face ->
            val src = facesRgbaBytes[face]
            FloatArray(requiredBytes) { idx ->
                (src[idx].toInt() and 0xFF) * (1f / 255f)
            }
        }
        return projectCubemapMip(faceSize = faceSize, facesLinear = floatFaces, stride = 4)
    }

    private fun sanitizeLocalProbeChannel(value: Float): Double {
        if (!value.isFinite() || value <= 0f) return 0.0
        val d = value.toDouble()
        return if (d > MAX_LOCAL_PROBE_RADIANCE) MAX_LOCAL_PROBE_RADIANCE else d
    }

    /**
     * Derives the pre-scaled irradiance SH for one resolved frame: the sky's gradient +
     * sun/moon glows, projected, convolved and pre-scaled. Directions come from [state];
     * colours from [sky]. Never throws. Accumulation is in double; the output is
     * FloatArray(27) in IndirectLight.Builder.irradiance(3, sh) order.
     */
    fun computeSH(sky: Sky, state: SkyState): FloatArray {
        val linR = DoubleArray(SAMPLE_COUNT)
        val linG = DoubleArray(SAMPLE_COUNT)
        val linB = DoubleArray(SAMPLE_COUNT)
        val disp = DoubleArray(3)
        val sunDir = DoubleArray(3)
        val moonDir = DoubleArray(3)
        val sunActive = normalizeGlowDirection(state.sunUp, state.sunDirection, sunDir)
        val sunDx = sunDir[0]
        val sunDy = sunDir[1]
        val sunDz = sunDir[2]
        val moonActive = normalizeGlowDirection(state.moonUp, state.moonDirection, moonDir)
        val moonDx = moonDir[0]
        val moonDy = moonDir[1]
        val moonDz = moonDir[2]
        val zenith = sky.blueDensity
        val horizon = sky.blueHorizon
        val sunlightColor = sky.sunlightColor
        val moonBrightness = sky.moonBrightness
        for (i in 0 until SAMPLE_COUNT) {
            val d = sampleDirs[i]
            evalSkyRadiancePrecomputed(
                zenith = zenith,
                horizon = horizon,
                sunlightColor = sunlightColor,
                moonBrightness = moonBrightness,
                x = d[0],
                y = d[1],
                z = d[2],
                tSky = sampleTSky[i],
                tGround = sampleTGround[i],
                up = sampleUp[i],
                sunActive = sunActive,
                sunDx = sunDx,
                sunDy = sunDy,
                sunDz = sunDz,
                moonActive = moonActive,
                moonDx = moonDx,
                moonDy = moonDy,
                moonDz = moonDz,
                outRgb = disp,
            )
            // Linearise through the LUT (the 8-bit quantization cmgen's PNG imposed); the LUT
            // index is the rounded 0..255 level.
            linR[i] = srgbLut[((disp[0] * 255.0 + 0.5).toInt()).coerceIn(0, 255)]
            linG[i] = srgbLut[((disp[1] * 255.0 + 0.5).toInt()).coerceIn(0, 255)]
            linB[i] = srgbLut[((disp[2] * 255.0 + 0.5).toInt()).coerceIn(0, 255)]
        }
        return projectRadiance(linR, linG, linB)
    }

    /**
     * Injects a display-space RGB interior bounce tint delta (e.g. from `BounceLight.currentTint`)
     * into the L0 irradiance band (`sh[0..2]`) of a pre-scaled SH array.
     *
     * Because a uniform linear radiance `L` projects to pre-scaled `sh[0..2] = L` with all
     * higher-order bands zero (see [projectRadiance]), linearising the display-space bounce
     * delta via [srgbToLinear] and adding it to `sh[0..2]` lifts isotropic diffuse IBL across
     * all lit PBR surfaces without altering directional sky/sun lobes (`sh[3..26]`).
     *
     * Non-finite or non-positive channels contribute 0; channels above 1.0 are clamped to 1.0
     * for energy safety. When all three channels contribute 0 (e.g. `BOUNCE_LIGHT_OFF`), [sh]
     * is returned unchanged (bit-identical, zero allocation).
     */
    fun injectBounceTint(sh: FloatArray, bounceTint: FloatArray): FloatArray {
        if (sh.size < 3 || bounceTint.size < 3) return sh
        val dr = linearBounceChannel(bounceTint[0])
        val dg = linearBounceChannel(bounceTint[1])
        val db = linearBounceChannel(bounceTint[2])
        if (dr == 0f && dg == 0f && db == 0f) return sh
        val out = sh.copyOf()
        out[0] = out[0] + dr
        out[1] = out[1] + dg
        out[2] = out[2] + db
        return out
    }

    private fun linearBounceChannel(displayValue: Float): Float {
        if (!displayValue.isFinite() || displayValue <= 0f) return 0f
        return srgbToLinear(displayValue.coerceAtMost(1f).toDouble()).toFloat()
    }

    /**
     * IBL intensity from the ambient and the probe scale — the Lumiya rule
     * (FilamentEnvironment) as the BASE, with the session-260 probe-scale
     * rule on top (design §6, E-6 remainder): the default noon SH (cmgen) has
     * mean linear luminance ~0.13 while the legacy ambient (linearised) is
     * ~1.1, so x4 puts the noon IBL within ~2x of the legacy ambient's
     * brightness. First-order calibration, tune on device; the structure —
     * ambient-driven, so night gets a dim IBL — is the load-bearing part.
     * [ambient] is the preset's display-space RGB (the same values
     * EnvironmentRenderer puts into Lighting.ambient). [probeScale] is the
     * sky's resolved `reflectionProbeAmbiance` (1.0 by default): the
     * intensity carries the viewer's probe weight
     * ([Amblit.probeMixWeights], `s²` in the normal [0, 1] range, the raw
     * scale above 1, 0 below 0) — so at s = 1 this is exactly the old
     * Lumiya rule, at s = 0 the IndirectLight contributes nothing and the
     * diffuse is pure amblit (the `uAmblitWeight` additive in the lit
     * materials), and the two can never disagree about the mix. The clamp
     * is [0, 4.0]: the old 0.05 floor is gone, because a 0.05 floor would
     * leak probe light at s = 0.
     */
    const val IBL_INTENSITY_FACTOR = 4.0f
    const val IBL_INTENSITY_MIN = 0.05f
    const val IBL_INTENSITY_MAX = 4.0f

    fun iblIntensity(ambient: FloatArray, probeScale: Double = Amblit.PROBE_AMBIANCE_AUTO_ADJUST): Float {
        val lum = 0.2126f * ambient[0] + 0.7152f * ambient[1] + 0.0722f * ambient[2]
        val base = (lum * IBL_INTENSITY_FACTOR).coerceIn(IBL_INTENSITY_MIN, IBL_INTENSITY_MAX)
        return (base * Amblit.probeMixWeights(probeScale).probeWeight.toFloat()).coerceIn(0.0f, IBL_INTENSITY_MAX)
    }

    /**
     * Change detection for the app-side IndirectLight rebuild (Lumiya's rebuild-on-apply,
     * FilamentEnvironment.fingerprint): quantized so a rebuild happens only when something
     * visible moved — SH coefficients at 0.002, intensity at 0.01. One deliberate deviation
     * from the heritage code: Lumiya quantizes the intensity with a *relative* step
     * (intensity * 1%), which collapses to round(100) = 100 for every positive intensity —
     * the intensity term could never move the fingerprint, so an ambient-only change went
     * stale. The absolute 0.01 step here keeps the intensity in the change detection.
     */
    const val SH_FINGERPRINT_QUANTUM = 0.002f
    const val INTENSITY_FINGERPRINT_QUANTUM = 0.01f

    fun fingerprint(sh: FloatArray, intensity: Float): Long {
        var fp = 17L
        for (v in sh) fp = fp * 31 + quantize(v, SH_FINGERPRINT_QUANTUM)
        fp = fp * 31 + quantize(intensity, INTENSITY_FINGERPRINT_QUANTUM)
        return fp
    }

    private fun quantize(value: Float, step: Float): Long {
        if (step <= 0f) return 0L
        val scaled = value / step
        return if (scaled.isNaN()) 0L else scaled.roundToInt().toLong()
    }

    /**
     * Irradiance in one direction from pre-scaled SH coefficients, evaluated directly with
     * Filament's positive-sign `Irradiance_SphericalHarmonics` polynomial scaled by `PI`:
     * E(n) = pi * (sh[0] + sh[1]*y + sh[2]*z + sh[3]*x + sh[4]*x*y + sh[5]*y*z
     *   + sh[6]*(3*z^2 - 1) + sh[7]*x*z + sh[8]*(x^2 - y^2)).
     * For a uniform radiance-1 field this returns pi, as the irradiance integral must.
     * Used by the tests to pin the noon calibration (+Z / -Z) and directional sun lobes.
     */
    fun irradianceAt(sh: FloatArray, dir: DoubleArray): DoubleArray {
        val x = dir[0]
        val y = dir[1]
        val z = dir[2]
        val p0 = 1.0
        val p1 = y
        val p2 = z
        val p3 = x
        val p4 = x * y
        val p5 = y * z
        val p6 = 3.0 * z * z - 1.0
        val p7 = x * z
        val p8 = x * x - y * y
        return DoubleArray(3) { c ->
            (
                sh[0 * 3 + c] * p0 +
                    sh[1 * 3 + c] * p1 +
                    sh[2 * 3 + c] * p2 +
                    sh[3 * 3 + c] * p3 +
                    sh[4 * 3 + c] * p4 +
                    sh[5 * 3 + c] * p5 +
                    sh[6 * 3 + c] * p6 +
                    sh[7 * 3 + c] * p7 +
                    sh[8 * 3 + c] * p8
                ) * PI
        }
    }
}
