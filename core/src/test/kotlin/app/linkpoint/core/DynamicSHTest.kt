package app.linkpoint.core

import app.linkpoint.core.env.DynamicSH
import app.linkpoint.core.env.Env
import app.linkpoint.core.env.EnvSample
import app.linkpoint.core.env.Sky
import app.linkpoint.core.scene.BOUNCE_LIGHT_OFF
import app.linkpoint.core.scene.BOUNCE_LIGHT_STRONG
import app.linkpoint.core.scene.BOUNCE_LIGHT_TINT
import app.linkpoint.core.scene.BounceLight
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * Dynamic sky IBL (Lumiya P3 session-31 splice): analytic SH from the resolved sky.
 *
 * Pins are grounded in the session-31 validation: the cmgen noon reference
 * (hidden_files/session-45-p3s24/refs/sh_default.txt, reproduced below), the prototype's
 * checks (proto_dynamic_sh.py), and the measured legacy-fallback value (sh[0] ~ 0.65).
 */
class DynamicSHTest {
    // cmgen noon-sky SH, pre-scaled per Filament IndirectLight.h, order
    // L00 L1-1 L10 L11 L2-2 L2-1 L20 L21 L22, 3 channels each.
    private val noonRef = floatArrayOf(
        0.081416f, 0.125511f, 0.291477f,
        0.000001f, 0.000005f, 0.000022f,
        0.020987f, 0.071308f, 0.213472f,
        0.000011f, 0.000007f, -0.000000f,
        0.000000f, 0.000000f, 0.000000f,
        -0.000014f, -0.000009f, 0.000001f,
        -0.008578f, -0.005394f, -0.003199f,
        -0.000000f, -0.000005f, -0.000024f,
        -0.000000f, 0.000000f, 0.000001f,
    )

    private fun skyWith(
        ambient: DoubleArray? = null,
        blueHorizon: DoubleArray? = null,
        blueDensity: DoubleArray? = null,
        sunRotation: DoubleArray? = null,
        moonRotation: DoubleArray? = null,
    ): Sky {
        val d = Env.DEFAULT_SKY
        return Sky(
            d.sunlightColor, ambient ?: d.ambient, blueHorizon ?: d.blueHorizon, blueDensity ?: d.blueDensity,
            d.hazeHorizon, d.hazeDensity, d.densityMultiplier, d.distanceMultiplier, d.maxY,
            d.glow, d.cloudShadow, d.gamma,
            sunRotation ?: d.sunRotation, moonRotation ?: d.moonRotation,
            d.moonBrightness, d.starBrightness, d.sunScale, d.moonScale, d.cloudColor,
            d.cloudPosDensity1, d.cloudPosDensity2, d.cloudScale, d.cloudScrollRate, d.cloudVariance, d.cloudId, d.bloomId,
            d.sunId, d.moonId,
            d.moistureLevel, d.dropletRadius, d.iceLevel, d.rainbowId, d.haloId,
        )
    }

    @Test fun basisPins() {
        val out = DoubleArray(9)
        DynamicSH.basis(0.0, 0.0, 1.0, out)
        assertEquals(0.282095, out[0], 1e-9)
        assertEquals(0.0, out[1], 1e-9)
        assertEquals(0.488603, out[2], 1e-9)
        assertEquals(0.0, out[3], 1e-9)
        assertEquals(0.630784, out[6], 1e-9)
        DynamicSH.basis(1.0, 0.0, 0.0, out)
        assertEquals(-0.488603, out[3], 1e-9)
        assertEquals(0.546274, out[8], 1e-9)
        assertEquals(-0.315392, out[6], 1e-9)
        DynamicSH.basis(0.0, 1.0, 0.0, out)
        assertEquals(-0.488603, out[1], 1e-9)
        assertEquals(-0.546274, out[8], 1e-9)
        val diag = Math.sqrt(0.5)
        DynamicSH.basis(diag, 0.0, diag, out)
        assertEquals(-1.092548 * 0.5, out[7], 1e-9)
        DynamicSH.basis(0.0, diag, diag, out)
        assertEquals(-1.092548 * 0.5, out[5], 1e-9)
    }

    @Test fun srgbPins() {
        assertEquals(0.0, DynamicSH.srgbToLinear(0.0), 1e-12)
        assertEquals(1.0, DynamicSH.srgbToLinear(1.0), 1e-12)
        assertEquals(0.04045 / 12.92, DynamicSH.srgbToLinear(0.04045), 1e-9)
        assertEquals(0.2140, DynamicSH.srgbToLinear(0.5), 0.001)

        assertEquals(0.0, DynamicSH.linearToSrgb(0.0), 1e-12)
        assertEquals(0.0, DynamicSH.linearToSrgb(-0.25), 1e-12)
        assertEquals(0.0, DynamicSH.linearToSrgb(Double.NaN), 1e-12)
        assertEquals(1.0, DynamicSH.linearToSrgb(1.0), 1e-12)
        assertEquals(12.92 * 0.0031308, DynamicSH.linearToSrgb(0.0031308), 1e-9)
        assertEquals(0.735356983, DynamicSH.linearToSrgb(0.5), 1e-6)
        assertEquals(0.484529204, DynamicSH.linearToSrgb(0.2), 1e-6)
        for (srgb in doubleArrayOf(0.0, 0.02, 0.04045, 0.1, 0.25, 0.5, 0.75, 1.0)) {
            assertEquals(srgb, DynamicSH.linearToSrgb(DynamicSH.srgbToLinear(srgb)), 1e-6)
        }
    }

    @Test fun uniformProjection() {
        val ones = DoubleArray(DynamicSH.SAMPLE_COUNT) { 1.0 }
        val sh = DynamicSH.projectRadiance(ones, ones, ones)
        assertEquals(1.0, sh[0].toDouble(), 0.005)
        assertEquals(1.0, sh[1].toDouble(), 0.005)
        assertEquals(1.0, sh[2].toDouble(), 0.005)
        for (i in 3 until DynamicSH.SH_COEFFS) assertTrue("sh[$i]=${sh[i]}", abs(sh[i]) < 0.005)
        // Uniform 0.5 scales L00 linearly.
        val half = DoubleArray(DynamicSH.SAMPLE_COUNT) { 0.5 }
        val shHalf = DynamicSH.projectRadiance(half, half, half)
        assertEquals(0.5, shHalf[0].toDouble(), 0.005)
    }

    @Test fun uniformIrradianceIsPi() {
        val ones = DoubleArray(DynamicSH.SAMPLE_COUNT) { 1.0 }
        val sh = DynamicSH.projectRadiance(ones, ones, ones)
        val e = DynamicSH.irradianceAt(sh, doubleArrayOf(0.0, 0.0, 1.0))
        assertEquals(Math.PI, e[0], 0.01)
        assertEquals(Math.PI, e[1], 0.01)
        assertEquals(Math.PI, e[2], 0.01)
    }

    @Test fun noonCalibrationMatchesCmgen() {
        val sky = Env.DEFAULT_SKY
        val state = Env.skyState(sky)
        // The default sun sits 10° off the zenith toward +X (defaults(0), W-6) — and
        // the moon is up too, 22.5° from the sun on its own track — so neither body
        // is straight up/down the way the pre-W-6 90° rotations had it.
        assertEquals(Math.sin(Math.toRadians(80.0)), state.sunDirection[2], 1e-9)
        assertTrue(state.sunUp)
        assertTrue(state.moonUp)
        val sh = DynamicSH.computeSH(sky, state)
        assertEquals(DynamicSH.SH_COEFFS, sh.size)
        var maxDiff = 0.0
        for (i in sh.indices) maxDiff = maxOf(maxDiff, abs(sh[i] - noonRef[i]).toDouble())
        assertTrue("max coefficient diff $maxDiff", maxDiff <= 0.012)
        for (c in 0 until 3) {
            val rel = abs(sh[c] - noonRef[c]) / noonRef[c]
            assertTrue("L00 channel $c relative diff $rel", rel <= 0.02)
        }
        // Irradiance pins from the prototype (cmgen: +Z = 1.566, -Z = 0.225, B channel).
        val up = DynamicSH.irradianceAt(sh, doubleArrayOf(0.0, 0.0, 1.0))
        val down = DynamicSH.irradianceAt(sh, doubleArrayOf(0.0, 0.0, -1.0))
        assertEquals(1.566, up[2], 0.1)
        assertEquals(0.225, down[2], 0.06)
        assertTrue("sky brighter above than below", up[2] > down[2] * 3)
    }

    @Test fun horizonSunMovesLobe() {
        val sky = Env.DEFAULT_SKY
        val noon = DynamicSH.computeSH(sky, Env.skyState(sky))
        // Sun due east (+X): the lobe must move from +Z (L10) to +X (L11). Both basis[3]
        // and PRE_SCALE_A[3] carry the Condon-Shortley minus sign, so a +X lobe is a
        // POSITIVE pre-scaled L11 matching Filament's positive-sign shader evaluation.
        val eastSky = skyWith(sunRotation = doubleArrayOf(0.0, 0.0, 0.0, 1.0))
        val east = DynamicSH.computeSH(eastSky, Env.skyState(eastSky))
        val dL10 = east[2 * 3 + 2] - noon[2 * 3 + 2]
        val dL11 = east[3 * 3 + 2] - noon[3 * 3 + 2]
        assertTrue("dL10 $dL10", dL10 < 0)
        assertTrue("dL11 $dL11", dL11 > 0)
    }

    /**
     * Exact Filament `Irradiance_SphericalHarmonics(vec3 n)` formula from `prim_lit.filamat`:
     * all nine pre-scaled `iblSH` terms evaluated with positive signs, clamped at 0.
     */
    private fun filamentIrradianceSh(sh: FloatArray, n: DoubleArray): DoubleArray {
        val x = n[0]
        val y = n[1]
        val z = n[2]
        return DoubleArray(3) { c ->
            val v = sh[0 * 3 + c] +
                sh[1 * 3 + c] * y +
                sh[2 * 3 + c] * z +
                sh[3 * 3 + c] * x +
                sh[4 * 3 + c] * (x * y) +
                sh[5 * 3 + c] * (y * z) +
                sh[6 * 3 + c] * (3.0 * z * z - 1.0) +
                sh[7 * 3 + c] * (x * z) +
                sh[8 * 3 + c] * (x * x - y * y)
            maxOf(0.0, v)
        }
    }

    @Test fun directionalSunIrradianceMatchesFilamentShader() {
        val sky = Env.DEFAULT_SKY
        val moonDown = doubleArrayOf(0.0, 0.0, -1.0)
        val diag = Math.sqrt(0.5)

        data class SunCase(
            val label: String,
            val sunDir: DoubleArray,
            val mirroredDir: DoubleArray,
            val positiveCoeffIndex: Int,
        )

        val cases = listOf(
            SunCase("+X", doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(-1.0, 0.0, 0.0), 3),
            SunCase("+Y", doubleArrayOf(0.0, 1.0, 0.0), doubleArrayOf(0.0, -1.0, 0.0), 1),
            SunCase("XZ", doubleArrayOf(diag, 0.0, diag), doubleArrayOf(-diag, 0.0, diag), 7),
            SunCase("YZ", doubleArrayOf(0.0, diag, diag), doubleArrayOf(0.0, -diag, diag), 5),
        )

        for (tc in cases) {
            val state = Env.skyState(sky, sun = tc.sunDir, moon = moonDown)
            val sh = DynamicSH.computeSH(sky, state)

            // The Condon-Shortley term aligned with the sun direction must be positive.
            for (c in 0 until 3) {
                assertTrue(
                    "${tc.label} sh[${tc.positiveCoeffIndex}][$c] = ${sh[tc.positiveCoeffIndex * 3 + c]} should be > 0",
                    sh[tc.positiveCoeffIndex * 3 + c] > 0f,
                )
            }

            // Filament's positive-sign shader must produce brighter diffuse IBL on the
            // sun-facing normal than on the horizontally mirrored normal (same elevation z).
            val facing = filamentIrradianceSh(sh, tc.sunDir)
            val away = filamentIrradianceSh(sh, tc.mirroredDir)
            val facingViaApi = DynamicSH.irradianceAt(sh, tc.sunDir)
            val awayViaApi = DynamicSH.irradianceAt(sh, tc.mirroredDir)
            for (c in 0 until 3) {
                assertTrue(
                    "${tc.label} channel $c facing ${facing[c]} should exceed away ${away[c]}",
                    facing[c] > away[c],
                )
                assertEquals(facing[c] * Math.PI, facingViaApi[c], 1e-6)
                assertEquals(away[c] * Math.PI, awayViaApi[c], 1e-6)
            }
        }
    }

    @Test fun nightShape() {
        // Dark sky, sun down, moon overhead (proto check 4).
        val night = skyWith(
            blueDensity = doubleArrayOf(0.02, 0.03, 0.08),
            blueHorizon = doubleArrayOf(0.05, 0.06, 0.12),
            sunRotation = doubleArrayOf(0.0, 0.7071, 0.0, 0.7071),
            moonRotation = doubleArrayOf(0.0, -0.7071, 0.0, 0.7071),
        )
        val state = Env.skyState(night)
        assertTrue(!state.sunUp)
        assertTrue(state.moonUp)
        val sh = DynamicSH.computeSH(night, state)
        for (c in 0 until 3) {
            assertTrue("night sh[0] channel $c = ${sh[c]}", sh[c] < 0.03)
            assertTrue("night L10 channel $c = ${sh[2 * 3 + c]}", sh[2 * 3 + c] > -0.001)
        }
    }

    @Test fun legacyFallback() {
        // No blue gradient: the ambient is both zenith and horizon, ground darkened below
        // the horizon; session 31 measured sh[0] ~ 0.65 for ambient (1, 1, 1).
        val one = doubleArrayOf(1.0, 1.0, 1.0)
        val legacy = skyWith(
            ambient = one,
            blueDensity = one,
            blueHorizon = one,
            sunRotation = doubleArrayOf(0.0, 0.7071, 0.0, 0.7071),
            moonRotation = doubleArrayOf(0.0, 0.7071, 0.0, 0.7071),
        )
        val state = Env.skyState(legacy)
        assertTrue(!state.sunUp)
        assertTrue(!state.moonUp)
        val sh = DynamicSH.computeSH(legacy, state)
        for (c in 0 until 3) assertTrue("legacy sh[0] channel $c = ${sh[c]}", sh[c] in 0.60..0.70)
    }

    @Test fun skyRadiancePins() {
        val sky = Env.DEFAULT_SKY
        val state = Env.skyState(sky)
        val out = DoubleArray(3)
        // Overhead: the sun sits 10° off the zenith (defaults(0), W-6), outside the
        // 8° glow disc, so there is no sun glow here — just the zenith colour.
        DynamicSH.skyRadiance(sky, state, 0.0, 0.0, 1.0, out)
        assertEquals(0.2447, out[0], 0.001)
        assertEquals(0.4487, out[1], 0.001)
        assertEquals(0.7599, out[2], 0.001)
        // Toward the sun: full glow (sunlight * 0.6 over the near-zenith base, B clipped to 1).
        val sun = state.sunDirection
        DynamicSH.skyRadiance(sky, state, sun[0], sun[1], sun[2], out)
        assertEquals(0.68751, out[0], 0.001)
        assertEquals(0.91803, out[1], 0.001)
        assertEquals(1.0, out[2], 0.001)
        // Nadir: ground = horizon * 0.16.
        DynamicSH.skyRadiance(sky, state, 0.0, 0.0, -1.0, out)
        assertEquals(0.4954 * 0.16, out[0], 0.001)
        assertEquals(0.4954 * 0.16, out[1], 0.001)
        assertEquals(0.6399 * 0.16, out[2], 0.001)
    }

    @Test fun iblIntensityPins() {
        // Lumiya rule: clamp(luminance(ambient) * 4, 0.05, 4.0), Rec.709 luminance.
        // Lighting's default ambient (0.35, 0.38, 0.45): lum 0.378676 -> 1.514704.
        assertEquals(1.5147, DynamicSH.iblIntensity(floatArrayOf(0.35f, 0.38f, 0.45f)).toDouble(), 0.001)
        assertEquals(0.05, DynamicSH.iblIntensity(floatArrayOf(0f, 0f, 0f)).toDouble(), 1e-9)
        assertEquals(0.05, DynamicSH.iblIntensity(floatArrayOf(0.01f, 0.01f, 0.01f)).toDouble(), 1e-9)
        assertEquals(4.0, DynamicSH.iblIntensity(floatArrayOf(1f, 1f, 1f)).toDouble(), 1e-9)
        // Night ambient is dim: (0.02, 0.02, 0.05) -> lum 0.0222 -> 0.0887, above the floor.
        assertEquals(0.0887, DynamicSH.iblIntensity(floatArrayOf(0.02f, 0.02f, 0.05f)).toDouble(), 0.001)
    }

    @Test fun iblIntensityCarriesTheProbeWeight() {
        // E-6 remainder (session 262): the intensity is the Lumiya base times the
        // viewer's probe weight (probeMixWeights — s^2 in [0, 1], the raw scale
        // above 1, 0 below 0), so the IndirectLight and the amblit additive share
        // one mix. The default probe scale (1.0) reproduces the old pins exactly.
        val ambient = floatArrayOf(0.35f, 0.38f, 0.45f)
        assertEquals(1.5147, DynamicSH.iblIntensity(ambient, 1.0).toDouble(), 0.001)
        // Half scale: a quarter of the base (0.25 * 1.514704).
        assertEquals(0.3787, DynamicSH.iblIntensity(ambient, 0.5).toDouble(), 0.001)
        // Zero scale: the IndirectLight contributes nothing — the diffuse is pure
        // amblit. The old 0.05 floor is gone: it would leak probe light at s = 0.
        assertEquals(0.0, DynamicSH.iblIntensity(ambient, 0.0).toDouble(), 1e-9)
        assertEquals(0.0, DynamicSH.iblIntensity(floatArrayOf(0f, 0f, 0f), 0.0).toDouble(), 1e-9)
        // Above 1 the probe keeps its raw scale (2 * 1.514704), still capped at 4.0.
        assertEquals(3.0294, DynamicSH.iblIntensity(ambient, 2.0).toDouble(), 0.001)
        assertEquals(4.0, DynamicSH.iblIntensity(ambient, 3.0).toDouble(), 1e-9)
        // Below 0 clamps to pure amblit, like the mix itself.
        assertEquals(0.0, DynamicSH.iblIntensity(ambient, -0.5).toDouble(), 1e-9)
        // Night ambient at half scale: a quarter of the 0.0887 base.
        assertEquals(0.0222, DynamicSH.iblIntensity(floatArrayOf(0.02f, 0.02f, 0.05f), 0.5).toDouble(), 0.001)
    }

    @Test fun fingerprintStableAndSensitive() {
        val sky = Env.DEFAULT_SKY
        val sh = DynamicSH.computeSH(sky, Env.skyState(sky))
        val intensity = DynamicSH.iblIntensity(floatArrayOf(0.35f, 0.38f, 0.45f))
        val fp = DynamicSH.fingerprint(sh, intensity)
        assertEquals(fp, DynamicSH.fingerprint(sh, intensity))
        // A sub-quantum SH change (0.0005 on L00-R, quantum 0.002) does not move it.
        val nudged = sh.copyOf().also { it[0] = it[0] + 0.0005f }
        assertEquals(fp, DynamicSH.fingerprint(nudged, intensity))
        // A visible SH change (0.01) does.
        val moved = sh.copyOf().also { it[0] = it[0] + 0.01f }
        assertNotEquals(fp, DynamicSH.fingerprint(moved, intensity))
        // Intensity is in the fingerprint (absolute 0.01 step): +0.002 does not move it,
        // +0.05 does. (Lumiya's relative step collapsed to a constant 100 — see DynamicSH.)
        // Pinned at intensity 1.0, mid-bucket (1.0/0.01 = 100), so the +0.002 delta stays
        // in-bucket; the computed noon intensity 1.5147 sits 0.0003 below the 1.515 bucket
        // edge, so it cannot carry this assertion.
        val fpOne = DynamicSH.fingerprint(sh, 1.0f)
        assertEquals(fpOne, DynamicSH.fingerprint(sh, 1.002f))
        assertNotEquals(fpOne, DynamicSH.fingerprint(sh, 1.05f))
    }

    @Test fun fingerprintFollowsDayCycle() {
        // Midnight vs midday on a real day cycle must rebuild: the sun is down at one
        // and up at the other, so the SH — and therefore the fingerprint — differs.
        // (The pre-W-6 version used FALLBACK.sample; the fallback is now the static
        // built-in default, so a real cycle is the day/night source here.)
        val cycle = mapOf<String, Any?>(
            "tracks" to listOf(
                emptyList<Any?>(),
                listOf(
                    mapOf("keyKeyframe" to 0.0, "keyName" to "night"),
                    mapOf("keyKeyframe" to 0.5, "keyName" to "day"),
                ),
            ),
            "frames" to mapOf(
                "night" to mapOf(
                    "type" to "sky",
                    "sunlight_color" to listOf(0.1, 0.1, 0.15),
                    "sun_rotation" to listOf(0.0, 0.7071, 0.0, 0.7071),
                    "moon_rotation" to listOf(0.0, -0.7071, 0.0, 0.7071),
                    "ambient" to listOf(0.02, 0.02, 0.05),
                ),
                "day" to mapOf(
                    "type" to "sky",
                    "sunlight_color" to listOf(0.7342, 0.7815, 0.8999),
                    "sun_rotation" to listOf(0.0, -0.7071, 0.0, 0.7071),
                    "moon_rotation" to listOf(0.0, 0.7071, 0.0, 0.7071),
                    "ambient" to listOf(0.25, 0.25, 0.25),
                ),
            ),
        )
        val env = app.linkpoint.core.env.RegionEnvironment(cycle, 14400.0, 0.0)
        val midnight = env.sample(0.0)
        val midday = env.sample(7200.0)
        val fpNight = DynamicSH.fingerprint(
            midnight.shIrradiance,
            DynamicSH.iblIntensity(midnight.ambientColor.map { it.toFloat() }.toFloatArray()),
        )
        val fpDay = DynamicSH.fingerprint(
            midday.shIrradiance,
            DynamicSH.iblIntensity(midday.ambientColor.map { it.toFloat() }.toFloatArray()),
        )
        assertNotEquals(fpNight, fpDay)
        // And the same instant twice is stable.
        val again = env.sample(7200.0)
        assertEquals(
            fpDay,
            DynamicSH.fingerprint(
                again.shIrradiance,
                DynamicSH.iblIntensity(again.ambientColor.map { it.toFloat() }.toFloatArray()),
            ),
        )
    }

    @Test fun deterministic() {
        val sky = Env.DEFAULT_SKY
        val state = Env.skyState(sky)
        val a = DynamicSH.computeSH(sky, state)
        val b = DynamicSH.computeSH(sky, state)
        assertTrue(a.contentEquals(b))
    }

    @Test fun sampleCarriesSh() {
        // The built-in default sample (W-6): bright, sun up, finite SH.
        val sample = app.linkpoint.core.env.RegionEnvironment.FALLBACK.sample(7200.0)
        assertEquals(DynamicSH.SH_COEFFS, sample.shIrradiance.size)
        assertTrue(sample.shIrradiance.all { it.isFinite() })
        assertTrue("daylight sample should be bright overhead", sample.shIrradiance[0] > 0.02)
    }

    @Test fun fallbackSampleReturnsCachedInstanceAndShArray() {
        val env = app.linkpoint.core.env.RegionEnvironment.FALLBACK
        assertTrue("FALLBACK must remain estimated", env.estimated)
        assertFalse("FALLBACK must not be marked fixed", env.isFixed)
        val s1 = env.sample(0.0)
        val s2 = env.sample(7200.0)
        val s3 = env.sample(14399.5)
        assertSame("FALLBACK.sample must return the same cached EnvSample instance", s1, s2)
        assertSame("FALLBACK.sample must return the same cached EnvSample instance", s1, s3)
        assertSame("FALLBACK.sample must reuse the same shIrradiance array", s1.shIrradiance, s2.shIrradiance)
    }

    @Test fun injectBounceTintL0OnlyAndLinearized() {
        val sky = Env.DEFAULT_SKY
        val base = DynamicSH.computeSH(sky, Env.skyState(sky))
        val baseCopy = base.copyOf()
        val tint = floatArrayOf(0.08f, 0.12f, 0.20f)
        val adjusted = DynamicSH.injectBounceTint(base, tint)

        // Input array is never mutated.
        assertTrue(base.contentEquals(baseCopy))
        // L0 band (sh[0..2]) receives exact sRGB-to-linear delta.
        for (c in 0..2) {
            val expectedDelta = DynamicSH.srgbToLinear(tint[c].toDouble()).toFloat()
            assertEquals(base[c] + expectedDelta, adjusted[c], 1e-6f)
        }
        // Higher-order directional bands (L1, L2) are bit-identical.
        for (i in 3 until DynamicSH.SH_COEFFS) {
            assertEquals(base[i].toBits(), adjusted[i].toBits())
        }
    }

    @Test fun injectBounceTintOffIsBitIdentical() {
        val sky = Env.DEFAULT_SKY
        val base = DynamicSH.computeSH(sky, Env.skyState(sky))
        val bounce = BounceLight()
        val _ = bounce.update(
            BOUNCE_LIGHT_OFF,
            floatArrayOf(0.05f, 0.05f, 0.06f),
            floatArrayOf(0.9f, 0.85f, 0.75f),
            floatArrayOf(0.36f, 0.56f, 0.86f),
            1f,
        )
        val adjusted = DynamicSH.injectBounceTint(base, bounce.currentTint())
        assertEquals(base.size, adjusted.size)
        for (i in base.indices) {
            assertEquals(base[i].toBits(), adjusted[i].toBits())
        }
    }

    @Test fun injectBounceTintScalesWithBounceLightLevelAndResets() {
        val sky = Env.DEFAULT_SKY
        val base = DynamicSH.computeSH(sky, Env.skyState(sky))
        val darkAmbient = floatArrayOf(0.05f, 0.05f, 0.06f)
        val sun = floatArrayOf(0.9f, 0.85f, 0.75f)
        val blueSky = floatArrayOf(0.36f, 0.56f, 0.86f)
        val intensity = DynamicSH.iblIntensity(darkAmbient)
        val baseFp = DynamicSH.fingerprint(base, intensity)

        val mildBounce = BounceLight()
        val _ = mildBounce.update(BOUNCE_LIGHT_TINT, darkAmbient, sun, blueSky, 1f)
        val mildSh = DynamicSH.injectBounceTint(base, mildBounce.currentTint())

        val strongBounce = BounceLight()
        val _ = strongBounce.update(BOUNCE_LIGHT_STRONG, darkAmbient, sun, blueSky, 1f)
        val strongSh = DynamicSH.injectBounceTint(base, strongBounce.currentTint())

        for (c in 0..2) {
            assertTrue("mild L0[$c] > base", mildSh[c] > base[c])
            assertTrue("strong L0[$c] > mild", strongSh[c] > mildSh[c])
        }
        // Sky-dominant tint lifts blue L0 more than red L0.
        assertTrue((strongSh[2] - base[2]) > (strongSh[0] - base[0]))

        // Active interior bounce tint moves fingerprint beyond SH_FINGERPRINT_QUANTUM.
        assertNotEquals(baseFp, DynamicSH.fingerprint(mildSh, intensity))
        assertNotEquals(baseFp, DynamicSH.fingerprint(strongSh, intensity))

        // Turning bounce light off restores raw SH and exact raw fingerprint.
        val _ = strongBounce.update(BOUNCE_LIGHT_OFF, darkAmbient, sun, blueSky, 1f)
        val resetSh = DynamicSH.injectBounceTint(base, strongBounce.currentTint())
        assertEquals(baseFp, DynamicSH.fingerprint(resetSh, intensity))
        for (i in base.indices) {
            assertEquals(base[i].toBits(), resetSh[i].toBits())
        }
    }

    @Test fun injectBounceTintEnergyBoundsAndFingerprintThreshold() {
        val base = FloatArray(DynamicSH.SH_COEFFS) { if (it < 3) 0.1f else 0.02f }
        val intensity = 1.0f
        val baseFp = DynamicSH.fingerprint(base, intensity)

        // Non-finite and negative channels contribute 0; channels > 1 clamp to 1.0 linear delta.
        val malformed = floatArrayOf(Float.NaN, -0.5f, 5.0f)
        val bounded = DynamicSH.injectBounceTint(base, malformed)
        assertEquals(base[0], bounded[0], 1e-6f)
        assertEquals(base[1], bounded[1], 1e-6f)
        assertEquals(base[2] + 1.0f, bounded[2], 1e-6f)
        assertTrue(bounded.all { it.isFinite() })

        // Tiny display tint whose linearized delta (~0.00038) is well below SH_FINGERPRINT_QUANTUM (0.002)
        // does not move DynamicSH.fingerprint (base[0..2] = 0.100 is mid-bucket at 0.002 step).
        val subQuantumSh = DynamicSH.injectBounceTint(base, floatArrayOf(0.005f, 0.005f, 0.005f))
        assertEquals(baseFp, DynamicSH.fingerprint(subQuantumSh, intensity))

        // A tint whose linearized delta (~0.010) exceeds SH_FINGERPRINT_QUANTUM moves the fingerprint.
        val aboveQuantumSh = DynamicSH.injectBounceTint(base, floatArrayOf(0.10f, 0.10f, 0.10f))
        assertNotEquals(baseFp, DynamicSH.fingerprint(aboveQuantumSh, intensity))
    }

    @Test fun projectCubemapMipUniformFieldProducesUnitL0AndPiIrradiance() {
        for (size in intArrayOf(1, 2, 4)) {
            val faces = Array(6) { FloatArray(size * size * 4) { 1f } }
            val sh = DynamicSH.projectCubemapMip(faceSize = size, facesLinear = faces, stride = 4)
            assertNotNull("Expected valid SH for size=$size", sh)
            val coeffs = sh!!
            assertEquals(DynamicSH.SH_COEFFS, coeffs.size)
            assertEquals(1.0f, coeffs[0], 1e-4f)
            assertEquals(1.0f, coeffs[1], 1e-4f)
            assertEquals(1.0f, coeffs[2], 1e-4f)
            for (i in 3 until DynamicSH.SH_COEFFS) {
                assertTrue("Expected ~0 higher-band coeff[$i]=${coeffs[i]} for uniform size=$size", abs(coeffs[i]) < 1e-4f)
            }
            val irradiance = DynamicSH.irradianceAt(coeffs, doubleArrayOf(0.0, 0.0, 1.0))
            assertEquals(Math.PI, irradiance[0], 1e-3)
            assertEquals(Math.PI, irradiance[1], 1e-3)
            assertEquals(Math.PI, irradiance[2], 1e-3)
        }
    }

    @Test fun projectCubemapMipCapturesWarmIndoorCeilingAndDirectionalLobes() {
        // Warm indoor ceiling (+Z face = face 4) vs dark floor (-Z face = face 5) and dim warm walls.
        val size = 2
        val faces = Array(6) { face ->
            val rgb = when (face) {
                4 -> floatArrayOf(1.2f, 0.8f, 0.3f)

                // +Z warm ceiling lamp
                5 -> floatArrayOf(0.05f, 0.04f, 0.03f)

                // -Z dark floor
                else -> floatArrayOf(0.25f, 0.18f, 0.10f) // warm walls
            }
            FloatArray(size * size * 4) { idx ->
                when (idx % 4) {
                    0 -> rgb[0]
                    1 -> rgb[1]
                    2 -> rgb[2]
                    else -> 1f
                }
            }
        }
        val sh = DynamicSH.projectCubemapMip(faceSize = size, facesLinear = faces, stride = 4)!!
        assertTrue(sh.all { it.isFinite() })
        // Warm room has red > green > blue in L0.
        assertTrue("Expected warm L0 R > G > B: (${sh[0]}, ${sh[1]}, ${sh[2]})", sh[0] > sh[1] && sh[1] > sh[2])
        // +Z normal receives much more irradiance than -Z normal.
        val upIrr = DynamicSH.irradianceAt(sh, doubleArrayOf(0.0, 0.0, 1.0))
        val downIrr = DynamicSH.irradianceAt(sh, doubleArrayOf(0.0, 0.0, -1.0))
        assertTrue("Expected +Z irradiance (${upIrr[0]}) > -Z irradiance (${downIrr[0]})", upIrr[0] > downIrr[0] * 2.0)

        // RGBA8 helper produces matching finite 27-float SH for uniform 50% gray.
        val rgba8Faces = Array(6) { ByteArray(2 * 2 * 4) { 128.toByte() } }
        val sh8 = DynamicSH.projectCubemapMipRgba8(faceSize = 2, facesRgbaBytes = rgba8Faces)!!
        assertEquals(128f / 255f, sh8[0], 1e-3f)
        assertEquals(128f / 255f, sh8[1], 1e-3f)
        assertEquals(128f / 255f, sh8[2], 1e-3f)
    }

    @Test fun projectCubemapMipSanitizesNonFiniteAndInvalidInputs() {
        assertNull(DynamicSH.projectCubemapMip(faceSize = 0, facesLinear = Array(6) { FloatArray(4) }))
        assertNull(DynamicSH.projectCubemapMip(faceSize = 2, facesLinear = Array(5) { FloatArray(16) }))
        assertNull(DynamicSH.projectCubemapMip(faceSize = 2, facesLinear = Array(6) { FloatArray(4) }))

        val malformed = Array(6) {
            floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, -5f, 1f)
        }
        val sh = DynamicSH.projectCubemapMip(faceSize = 1, facesLinear = malformed, stride = 4)!!
        assertTrue(sh.all { it.isFinite() })
        assertEquals(0f, sh[0], 1e-6f)
        assertEquals(0f, sh[1], 1e-6f)
        assertEquals(0f, sh[2], 1e-6f)
    }

    @Test fun envSampleShIrradianceIsLazyAndCached() {
        val sky = Env.DEFAULT_SKY
        val state = Env.skyState(sky)
        val expected = DynamicSH.computeSH(sky, state)
        val computeCalls = AtomicInteger(0)

        val sample = EnvSample(
            sky = sky,
            water = Env.DEFAULT_WATER,
            state = state,
            estimated = false,
            computeSh = { s, st ->
                computeCalls.incrementAndGet()
                DynamicSH.computeSH(s, st)
            },
        )

        // Constructing EnvSample and reading non-SH properties must not compute SH.
        assertNotNull(sample.lightDirection)
        assertNotNull(sample.lightColor)
        assertNotNull(sample.ambientColor)
        assertEquals("SH must not be computed before first shIrradiance read", 0, computeCalls.get())

        // First read computes SH once and matches DynamicSH.computeSH(sky, state) identically.
        val first = sample.shIrradiance
        assertEquals("SH must be computed exactly once on first read", 1, computeCalls.get())
        assertTrue("Lazy SH values must match DynamicSH.computeSH", expected.contentEquals(first))

        // Subsequent reads reuse the exact same array reference without recomputing.
        val second = sample.shIrradiance
        val third = sample.shIrradiance
        assertEquals("SH must not be recomputed on repeated reads", 1, computeCalls.get())
        assertSame("Repeated reads must return the same FloatArray instance", first, second)
        assertSame("Repeated reads must return the same FloatArray instance", first, third)
    }

    @Test fun envSampleShIrradianceDefaultMatchesDirectComputeSh() {
        val sky = Env.DEFAULT_SKY
        val state = Env.skyState(sky)
        val expected = DynamicSH.computeSH(sky, state)
        val sample = EnvSample(sky, Env.DEFAULT_WATER, state, estimated = false)

        val actual = sample.shIrradiance
        assertEquals(expected.size, actual.size)
        for (i in expected.indices) {
            assertEquals("Coefficient $i must be bit-identical", expected[i].toBits(), actual[i].toBits())
        }
        assertSame(actual, sample.shIrradiance)
    }

    @Test fun envSampleShIrradianceIsThreadSafe() {
        val sky = Env.DEFAULT_SKY
        val state = Env.skyState(sky)
        val computeCalls = AtomicInteger(0)
        val sample = EnvSample(
            sky = sky,
            water = Env.DEFAULT_WATER,
            state = state,
            estimated = false,
            computeSh = { s, st ->
                computeCalls.incrementAndGet()
                DynamicSH.computeSH(s, st)
            },
        )

        val threadCount = 8
        val startLatch = CountDownLatch(1)
        val results = arrayOfNulls<FloatArray>(threadCount)
        val workers = List(threadCount) { idx ->
            thread(start = true) {
                startLatch.await()
                results[idx] = sample.shIrradiance
            }
        }
        startLatch.countDown()
        workers.forEach { it.join() }

        assertEquals("Concurrent reads must compute SH exactly once", 1, computeCalls.get())
        val first = results[0]!!
        for (idx in 1 until threadCount) {
            assertSame("All threads must observe the same FloatArray reference", first, results[idx])
        }
    }

    @Test fun fingerprintHandlesNaNLikeMathRound() {
        val zeroSh = FloatArray(DynamicSH.SH_COEFFS) { 0f }
        val nanSh = FloatArray(DynamicSH.SH_COEFFS) { if (it % 3 == 0) Float.NaN else 0f }
        val expected = DynamicSH.fingerprint(zeroSh, 0f)
        assertEquals(expected, DynamicSH.fingerprint(nanSh, Float.NaN))
    }
}
