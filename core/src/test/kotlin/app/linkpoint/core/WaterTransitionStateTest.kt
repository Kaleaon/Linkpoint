package app.linkpoint.core

import app.linkpoint.core.env.WaterFog
import app.linkpoint.core.env.WaterTransitionEvaluator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WaterTransitionStateTest {

    @Test
    fun meniscusAndSubmersionTransitionSmoothlyAcrossWaterline() {
        val waterHeight = 20f
        val rawDensity = 16f
        val fogMod = 0.5

        val farAbove = WaterTransitionEvaluator.evaluate(22f, waterHeight, rawDensity, fogMod)
        assertFalse(farAbove.isUnderwater)
        assertEquals(0f, farAbove.submersionFactor, 1e-5f)
        assertEquals(0f, farAbove.meniscusIntensity, 1e-5f)
        assertEquals(rawDensity, farAbove.effectiveFogDensity, 1e-4f)

        val atSurface = WaterTransitionEvaluator.evaluate(20f, waterHeight, rawDensity, fogMod)
        assertFalse("exact waterline matches WaterFog.cameraUnderWater (<)", atSurface.isUnderwater)
        assertEquals(0.5f, atSurface.submersionFactor, 1e-4f)
        assertEquals(1.0f, atSurface.meniscusIntensity, 1e-4f)

        val expectedUnderwaterDensity = WaterFog.modifiedWaterFogDensity(rawDensity.toDouble(), fogMod, true).toFloat()
        val expectedMidDensity = (rawDensity + expectedUnderwaterDensity) * 0.5f
        assertEquals(expectedMidDensity, atSurface.effectiveFogDensity, 1e-3f)

        val slightlyBelow = WaterTransitionEvaluator.evaluate(19.95f, waterHeight, rawDensity, fogMod)
        assertTrue(slightlyBelow.isUnderwater)
        assertTrue("submersion strictly increases below waterline", slightlyBelow.submersionFactor > 0.5f)
        assertTrue("meniscus remains active inside band", slightlyBelow.meniscusIntensity > 0.5f)

        val farBelow = WaterTransitionEvaluator.evaluate(18f, waterHeight, rawDensity, fogMod)
        assertTrue(farBelow.isUnderwater)
        assertEquals(1f, farBelow.submersionFactor, 1e-5f)
        assertEquals(0f, farBelow.meniscusIntensity, 1e-5f)
        assertEquals(expectedUnderwaterDensity, farBelow.effectiveFogDensity, 1e-4f)
    }

    @Test
    fun zeroMeniscusBandFallsBackToExactStepTransition() {
        val above = WaterTransitionEvaluator.evaluate(20.01f, 20f, 16f, 0.5, meniscusHalfBandMeters = 0f)
        assertEquals(0f, above.submersionFactor, 1e-6f)
        assertEquals(0f, above.meniscusIntensity, 1e-6f)

        val below = WaterTransitionEvaluator.evaluate(19.99f, 20f, 16f, 0.5, meniscusHalfBandMeters = 0f)
        assertEquals(1f, below.submersionFactor, 1e-6f)
        assertEquals(0f, below.meniscusIntensity, 1e-6f)
    }

    @Test
    fun snellWindowTransmitsOverheadAndReflectsBeyondCriticalAngle() {
        // Looking straight up (zenith, cos = 1.0) -> full transmission.
        assertEquals(1f, WaterTransitionEvaluator.snellWindowTransmission(1.0f), 1e-5f)
        // Looking horizontally (cos = 0.0) -> total internal reflection (0 transmission).
        assertEquals(0f, WaterTransitionEvaluator.snellWindowTransmission(0.0f), 1e-5f)
        // At exact critical angle (~48.6 deg, cos ~= 0.661) -> midpoint ~0.5.
        val atCritical = WaterTransitionEvaluator.snellWindowTransmission(WaterTransitionEvaluator.SNELL_CRITICAL_COS)
        assertEquals(0.5f, atCritical, 1e-3f)
        // Monotonically increasing from grazing to zenith.
        val grazing = WaterTransitionEvaluator.snellWindowTransmission(0.45f)
        val steep = WaterTransitionEvaluator.snellWindowTransmission(0.85f)
        assertTrue("overhead ($steep) transmits more than grazing ($grazing)", steep > grazing)
    }

    @Test
    fun nonFiniteInputsAreHandledSafely() {
        val sample = WaterTransitionEvaluator.evaluate(Float.NaN, 20f, 16f, 0.5)
        assertFalse(sample.isUnderwater)
        assertEquals(0f, sample.meniscusIntensity, 1e-6f)
        assertEquals(0f, WaterTransitionEvaluator.snellWindowTransmission(Float.NaN), 1e-6f)
    }
}
