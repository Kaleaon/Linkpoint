package app.linkpoint.core

import app.linkpoint.core.env.WaterFog
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Water fog — underwater detection + the water-fog pass on objects (design
 * §6, underwater bullet; session 247, all-effects audit E-4). Pinned
 * official viewer cf58687: `waterFogF.glsl` (144 lines),
 * `getModifiedWaterFogDensity` (`llsettingswater.cpp:378-401`),
 * `cameraUnderWater` (`llviewercamera.cpp:700-721`),
 * `DEFAULT_WATER_HEIGHT` (`indra_constants.h:158`).
 *
 * The vectors below are hand-computed from the viewer formula
 * (`getWaterFogViewNoClip`: F = 0.98, t1 = -kd·F^(ks·e0),
 * t2 = kd + ks·es, t3 = F^(t2·l) − 1, L = min(t1/t2·t3, 1)^(1/1.7),
 * D = 0.98^(l·kd); fog rgb = srgbToLinear(fogColour)·L), with the default
 * water fog colour (0.0156, 0.149, 0.2509) → linear
 * (0.001207, 0.019419, 0.051265) — so a wrong constant or a swapped
 * branch moves a pinned value, not just a property.
 */
class WaterFogTest {
    private val fogColor = doubleArrayOf(0.0156, 0.149, 0.2509)
    private val h = 20.0
    private val delta = 0.002

    @Test fun cameraUnderWaterIsStrictlyBelow() {
        assertTrue(WaterFog.cameraUnderWater(19.9, h))
        assertFalse(WaterFog.cameraUnderWater(20.0, h))
        assertFalse(WaterFog.cameraUnderWater(20.1, h))
        assertEquals(20.0, WaterFog.DEFAULT_WATER_HEIGHT, 0.0)
    }

    @Test fun modifiedDensityUnchangedAboveWater() {
        assertEquals(2.0, WaterFog.modifiedWaterFogDensity(2.0, 0.25, false), 0.0)
        assertEquals(2.0, WaterFog.modifiedWaterFogDensity(2.0, 0.0, true), 0.0)
        assertEquals(2.0, WaterFog.modifiedWaterFogDensity(2.0, -1.0, true), 0.0)
    }

    @Test fun modifiedDensityIsPowUnderwater() {
        // The default fogMod is 0.25: 2.0^0.25.
        assertEquals(2.0.pow(0.25), WaterFog.modifiedWaterFogDensity(2.0, 0.25, true), 1e-9)
    }

    @Test fun modifiedDensityClampsModifierToTen() {
        assertEquals(2.0.pow(10.0), WaterFog.modifiedWaterFogDensity(2.0, 25.0, true), 1e-9)
    }

    @Test fun modifiedDensityNegativeDensityNonIntegerModBecomesOne() {
        // llsettingswater.cpp:394 (BUG-233797/233798): negative density with a
        // non-integer modifier is set to 1.0 before the pow.
        assertEquals(1.0, WaterFog.modifiedWaterFogDensity(-1.0, 0.5, true), 0.0)
    }

    @Test fun modifiedDensityNegativeDensityIntegerModPows() {
        assertEquals(4.0, WaterFog.modifiedWaterFogDensity(-2.0, 2.0, true), 1e-9)
    }

    @Test fun waterFogKsClampsLightDirZ() {
        assertEquals(1.0 / 0.85, WaterFog.waterFogKS(0.85), 1e-9)
        assertEquals(1.0 / 0.3, WaterFog.waterFogKS(0.1), 1e-9)
        assertEquals(1.0 / 0.3, WaterFog.waterFogKS(-0.5), 1e-9)
        assertEquals(WaterFog.WATER_FOG_LIGHT_CLAMP, 0.3, 0.0)
    }

    @Test fun eyeAboveFragmentBelowTenMetres() {
        // Eye (0,0,30), fragment (0,0,10): view (0,0,-1), es 1, e0 0,
        // entry (0,0,20), depth 10, l 10; kd 2, ks 1.
        // t1 -2, t2 3, t3 0.98^30-1 ≈ -0.454516, L ≈ 0.495478, D = 0.98^20 ≈ 0.667608.
        val fog = WaterFog.waterFogViewNoClip(
            doubleArrayOf(0.0, 0.0, 10.0),
            doubleArrayOf(0.0, 0.0, 30.0),
            h,
            2.0,
            1.0,
            fogColor,
        )
        assertEquals(0.667608, fog.alpha, delta)
        assertEquals(0.000598, fog.rgb[0], delta)
        assertEquals(0.009622, fog.rgb[1], delta)
        assertEquals(0.025401, fog.rgb[2], delta)
    }

    @Test fun eyeBelowFragmentBelowFiveMetres() {
        // Eye (0,0,15), fragment (0,0,10): e0 5, the ray starts at the eye,
        // depth 5, l 5; kd 2, ks 1. t1 ≈ -1.807842, t3 ≈ -0.261431,
        // L ≈ 0.337306, D = 0.98^10 ≈ 0.817073.
        val fog = WaterFog.waterFogViewNoClip(
            doubleArrayOf(0.0, 0.0, 10.0),
            doubleArrayOf(0.0, 0.0, 15.0),
            h,
            2.0,
            1.0,
            fogColor,
        )
        assertEquals(0.817073, fog.alpha, delta)
        assertEquals(0.000407, fog.rgb[0], delta)
        assertEquals(0.006550, fog.rgb[1], delta)
        assertEquals(0.017292, fog.rgb[2], delta)
    }

    @Test fun pathLengthClampsAtPointOne() {
        // Eye (0,0,30), fragment (0,0,19.95): depth 0.05 → l 0.1; D ≈ 0.995967, L ≈ 0.038985.
        val fog = WaterFog.waterFogViewNoClip(
            doubleArrayOf(0.0, 0.0, 19.95),
            doubleArrayOf(0.0, 0.0, 30.0),
            h,
            2.0,
            1.0,
            fogColor,
        )
        assertEquals(0.995967, fog.alpha, delta)
        assertEquals(0.001999, fog.rgb[2], delta)
    }

    @Test fun denserFogAttenuatesMore() {
        val thin = WaterFog.waterFogViewNoClip(
            doubleArrayOf(0.0, 0.0, 10.0),
            doubleArrayOf(0.0, 0.0, 30.0),
            h,
            2.0,
            1.0,
            fogColor,
        )
        val thick = WaterFog.waterFogViewNoClip(
            doubleArrayOf(0.0, 0.0, 10.0),
            doubleArrayOf(0.0, 0.0, 30.0),
            h,
            4.0,
            1.0,
            fogColor,
        )
        assertTrue(thick.alpha < thin.alpha)
        assertEquals(0.98.pow(40.0), thick.alpha, 1e-9)
    }

    @Test fun applyWaterFogLeavesAboveWaterFragmentsAlone() {
        val color = doubleArrayOf(0.5, 0.25, 0.75)
        val out = WaterFog.applyWaterFog(
            color,
            doubleArrayOf(0.0, 0.0, 25.0),
            doubleArrayOf(0.0, 0.0, 30.0),
            h,
            2.0,
            1.0,
            fogColor,
        )
        assertArrayEquals(color, out, 0.0)
    }

    @Test fun applyWaterFogMultipliesAndAddsBelowWater() {
        // White fragment, case eyeAboveFragmentBelowTenMetres: D ≈ 0.667608
        // plus the linear fog rgb — (0.668206, 0.677230, 0.693009).
        val out = WaterFog.applyWaterFog(
            doubleArrayOf(1.0, 1.0, 1.0),
            doubleArrayOf(0.0, 0.0, 10.0),
            doubleArrayOf(0.0, 0.0, 30.0),
            h,
            2.0,
            1.0,
            fogColor,
        )
        assertEquals(0.668206, out[0], delta)
        assertEquals(0.677230, out[1], delta)
        assertEquals(0.693009, out[2], delta)
    }

    @Test fun applyWaterFogAppliesExactlyAtThePlane() {
        // Fragment at z == waterHeight is NOT above the plane, so the fog
        // applies (depth 0 → l 0.1, D ≈ 0.995967, fog rgb[0] ≈ 0.000047).
        val out = WaterFog.applyWaterFog(
            doubleArrayOf(1.0, 1.0, 1.0),
            doubleArrayOf(0.0, 0.0, 20.0),
            doubleArrayOf(0.0, 0.0, 30.0),
            h,
            2.0,
            1.0,
            fogColor,
        )
        assertEquals(0.996014, out[0], delta)
    }

    @Test fun upwardUnderwaterRayPreservesNegativeExtinctionTerm() {
        // Eye (0,0,5), fragment (0,0,19): view (0,0,+1), es = -1, e0 = 15, l = 14,
        // kd = 1.0, ks = 2.0 -> t2 = 1.0 - 2.0 = -1.0 < 0.
        // t1 = -0.98^30 ≈ -0.545484, t3 = 0.98^(-14) - 1 ≈ +0.326825,
        // inscatter = t1 / t2 * t3 ≈ 0.178278, L = inscatter^(1/1.7) ≈ 0.362709,
        // D = 0.98^14 ≈ 0.753642.
        val fog = WaterFog.waterFogViewNoClip(
            doubleArrayOf(0.0, 0.0, 19.0),
            doubleArrayOf(0.0, 0.0, 5.0),
            h,
            1.0,
            2.0,
            fogColor,
        )
        val t1 = -1.0 * 0.98.pow(30.0)
        val expectedL = (t1 / -1.0 * (0.98.pow(-14.0) - 1.0)).pow(1.0 / 1.7)
        assertEquals(0.98.pow(14.0), fog.alpha, 1e-9)
        assertTrue("Upward ray fog RGB must be finite and positive", fog.rgb.all { it.isFinite() && it > 0.0 })
        assertEquals(0.051265 * expectedL, fog.rgb[2], delta)
    }

    @Test fun nearZeroExtinctionUsesContinuousAnalyticalLimit() {
        // Eye (0,0,5), kd = 1.0, ks = 2.0, l = 10.0.
        // At view.z = +0.5 -> es = -0.5 -> t2 = 1.0 + 2.0 * (-0.5) = 0.0 exactly.
        val l = 10.0
        val eye = doubleArrayOf(0.0, 0.0, 5.0)
        val zeroFrag = doubleArrayOf(l * sqrt(3.0) / 2.0, 0.0, 5.0 + l * 0.5)
        val zeroFog = WaterFog.waterFogViewNoClip(zeroFrag, eye, h, 1.0, 2.0, fogColor)
        val t1 = -1.0 * 0.98.pow(30.0)
        val expectedLimitL = (t1 * l * ln(0.98)).pow(1.0 / 1.7)
        assertTrue("Exact t2 == 0 must stay finite", zeroFog.rgb.all { it.isFinite() && it > 0.0 })
        assertEquals(0.98.pow(10.0), zeroFog.alpha, 1e-9)
        assertEquals(0.051265 * expectedLimitL, zeroFog.rgb[2], delta)

        // Just outside the ±1e-4 guard, values must closely match the analytical limit.
        val posViewZ = (1.0 - 2e-4) / 2.0
        val negViewZ = (1.0 + 2e-4) / 2.0
        val posFrag = doubleArrayOf(l * sqrt(1.0 - posViewZ * posViewZ), 0.0, 5.0 + l * posViewZ)
        val negFrag = doubleArrayOf(l * sqrt(1.0 - negViewZ * negViewZ), 0.0, 5.0 + l * negViewZ)
        val posFog = WaterFog.waterFogViewNoClip(posFrag, eye, h, 1.0, 2.0, fogColor)
        val negFog = WaterFog.waterFogViewNoClip(negFrag, eye, h, 1.0, 2.0, fogColor)
        assertEquals(zeroFog.rgb[2], posFog.rgb[2], 1e-4)
        assertEquals(zeroFog.rgb[2], negFog.rgb[2], 1e-4)
        assertTrue("Inscatter increases monotonically as t2 crosses 0 downward", posFog.rgb[2] <= zeroFog.rgb[2] && zeroFog.rgb[2] <= negFog.rgb[2])
    }
}
