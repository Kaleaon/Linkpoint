package app.linkpoint.core

import app.linkpoint.core.env.UnderwaterCaustics
import app.linkpoint.core.env.UnderwaterCausticsConfig
import app.linkpoint.core.env.UnderwaterCausticsPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnderwaterCausticsTest {

    @Test
    fun policyDisablesOnConstrainedLowBatteryThermalAndConserve() {
        assertEquals(UnderwaterCausticsConfig.DISABLED, UnderwaterCausticsPolicy.resolve(DeviceTier.CONSTRAINED, presetLevel = 6))
        assertEquals(UnderwaterCausticsConfig.DISABLED, UnderwaterCausticsPolicy.resolve(DeviceTier.HIGH_END, presetLevel = -1))
        assertEquals(UnderwaterCausticsConfig.DISABLED, UnderwaterCausticsPolicy.resolve(DeviceTier.HIGH_END, presetLevel = 0))
        assertEquals(UnderwaterCausticsConfig.DISABLED, UnderwaterCausticsPolicy.resolve(DeviceTier.HIGH_END, presetLevel = 1))
        assertEquals(UnderwaterCausticsConfig.DISABLED, UnderwaterCausticsPolicy.resolve(DeviceTier.STANDARD, presetLevel = 1))
        assertEquals(
            UnderwaterCausticsConfig.DISABLED,
            UnderwaterCausticsPolicy.resolve(DeviceTier.HIGH_END, presetLevel = 6, batterySaverEnabled = true),
        )
        assertEquals(
            UnderwaterCausticsConfig.DISABLED,
            UnderwaterCausticsPolicy.resolve(DeviceTier.HIGH_END, presetLevel = 6, thermalThrottling = true),
        )
        assertEquals(
            UnderwaterCausticsConfig.DISABLED,
            UnderwaterCausticsPolicy.resolve(DeviceTier.HIGH_END, presetLevel = 6, conserveMode = true),
        )
    }

    @Test
    fun policyEnablesScaledStrengthOnStandardAndHighEnd() {
        val std = UnderwaterCausticsPolicy.resolve(DeviceTier.STANDARD, presetLevel = 2)
        assertTrue(std.enabled)
        assertTrue(std.strength > 0f)
        assertEquals(UnderwaterCausticsConfig.STANDARD, UnderwaterCausticsPolicy.resolve(DeviceTier.STANDARD, presetLevel = 3))
        assertEquals(UnderwaterCausticsConfig.STANDARD, UnderwaterCausticsPolicy.resolve(DeviceTier.STANDARD, presetLevel = 4))
        assertEquals(UnderwaterCausticsConfig.STANDARD, UnderwaterCausticsPolicy.resolve(DeviceTier.STANDARD, presetLevel = 7))

        assertEquals(UnderwaterCausticsConfig.STANDARD, UnderwaterCausticsPolicy.resolve(DeviceTier.HIGH_END, presetLevel = 2))
        assertEquals(UnderwaterCausticsConfig.STANDARD, UnderwaterCausticsPolicy.resolve(DeviceTier.HIGH_END, presetLevel = 3))

        val high = UnderwaterCausticsPolicy.resolve(DeviceTier.HIGH_END, presetLevel = 4)
        assertTrue(high.enabled)
        assertTrue(high.strength > std.strength)
        assertEquals(UnderwaterCausticsConfig.HIGH, UnderwaterCausticsPolicy.resolve(DeviceTier.HIGH_END, presetLevel = 6))
        assertEquals(UnderwaterCausticsConfig.HIGH, UnderwaterCausticsPolicy.resolve(DeviceTier.HIGH_END, presetLevel = 7))
    }

    @Test
    fun causticsZeroAboveWaterAndWhenDisabledAndAttenuatesWithDepth() {
        val cfg = UnderwaterCausticsConfig.HIGH
        assertEquals(
            0f,
            UnderwaterCaustics.evaluateIntensity(10f, 10f, 20.5f, 20f, 1.5f, 0.2f, 0.1f, 0.8f, 1f, 2f, cfg),
            1e-6f,
        )
        assertEquals(
            0f,
            UnderwaterCaustics.evaluateIntensity(10f, 10f, 18f, 20f, 1.5f, 0.2f, 0.1f, 0.8f, 1f, 2f, UnderwaterCausticsConfig.DISABLED),
            1e-6f,
        )

        // Compare peak intensity over a small patch at shallow (1.5m) vs deep (12m) depth.
        var shallowPeak = 0f
        var deepPeak = 0f
        for (ix in 0..8) {
            for (iy in 0..8) {
                val x = ix * 0.7f
                val y = iy * 0.7f
                shallowPeak = maxOf(
                    shallowPeak,
                    UnderwaterCaustics.evaluateIntensity(x, y, 18.5f, 20f, 2.0f, 0f, 0f, 0.9f, 1f, 1.5f, cfg),
                )
                deepPeak = maxOf(
                    deepPeak,
                    UnderwaterCaustics.evaluateIntensity(x, y, 8.0f, 20f, 2.0f, 0f, 0f, 0.9f, 1f, 1.5f, cfg),
                )
            }
        }
        assertTrue("shallow submerged terrain receives visible caustics ($shallowPeak)", shallowPeak > 0.05f)
        assertTrue("deep terrain attenuates strongly ($deepPeak < $shallowPeak)", deepPeak < shallowPeak * 0.25f)
    }

    @Test
    fun tintColorScalesWithEepLightAndFadesAtNight() {
        val out = FloatArray(3)
        UnderwaterCaustics.resolveTintColor(1.0f, 0.9f, 0.75f, lightDirZ = 0.8f, outRgb = out)
        assertEquals(1.0f, out[0], 1e-4f)
        assertEquals(0.9f, out[1], 1e-4f)
        assertEquals(0.75f, out[2], 1e-4f)

        UnderwaterCaustics.resolveTintColor(1.0f, 0.9f, 0.75f, lightDirZ = 0.02f, outRgb = out)
        assertEquals(0f, out[0], 1e-6f)
        assertEquals(0f, out[1], 1e-6f)
        assertEquals(0f, out[2], 1e-6f)
    }

    @Test
    fun disabledConfigHasZeroStrength() {
        assertFalse(UnderwaterCausticsConfig.DISABLED.enabled)
        assertEquals(0f, UnderwaterCausticsConfig.DISABLED.strength, 1e-6f)
    }
}
