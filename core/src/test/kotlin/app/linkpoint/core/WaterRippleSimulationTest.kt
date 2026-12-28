package app.linkpoint.core

import app.linkpoint.core.env.AvatarWaterInteractionTracker
import app.linkpoint.core.env.WaterRipplePolicy
import app.linkpoint.core.env.WaterRippleSimulation
import app.linkpoint.core.env.WaterRippleTierConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class WaterRippleSimulationTest {

    @Test
    fun tierPolicyDisablesOnConstrainedLowBatteryThermalAndConserve() {
        assertEquals(WaterRippleTierConfig.DISABLED, WaterRipplePolicy.resolve(DeviceTier.CONSTRAINED, presetLevel = 6))
        assertEquals(WaterRippleTierConfig.DISABLED, WaterRipplePolicy.resolve(DeviceTier.HIGH_END, presetLevel = -1))
        assertEquals(WaterRippleTierConfig.DISABLED, WaterRipplePolicy.resolve(DeviceTier.HIGH_END, presetLevel = 0))
        assertEquals(WaterRippleTierConfig.DISABLED, WaterRipplePolicy.resolve(DeviceTier.HIGH_END, presetLevel = 1))
        assertEquals(WaterRippleTierConfig.DISABLED, WaterRipplePolicy.resolve(DeviceTier.STANDARD, presetLevel = 1))
        assertEquals(
            WaterRippleTierConfig.DISABLED,
            WaterRipplePolicy.resolve(DeviceTier.HIGH_END, presetLevel = 6, batterySaverEnabled = true),
        )
        assertEquals(
            WaterRippleTierConfig.DISABLED,
            WaterRipplePolicy.resolve(DeviceTier.HIGH_END, presetLevel = 6, thermalThrottling = true),
        )
        assertEquals(
            WaterRippleTierConfig.DISABLED,
            WaterRipplePolicy.resolve(DeviceTier.HIGH_END, presetLevel = 6, conserveMode = true),
        )
    }

    @Test
    fun tierPolicyScalesResolutionAndStepRateByHardwareAndPreset() {
        val standardMid = WaterRipplePolicy.resolve(DeviceTier.STANDARD, presetLevel = 2)
        assertTrue(standardMid.enabled)
        assertEquals(32, standardMid.gridSize)
        assertEquals(20f, standardMid.stepHz, 1e-4f)

        assertEquals(WaterRippleTierConfig.STANDARD, WaterRipplePolicy.resolve(DeviceTier.STANDARD, presetLevel = 3))
        assertEquals(WaterRippleTierConfig.STANDARD, WaterRipplePolicy.resolve(DeviceTier.STANDARD, presetLevel = 4))
        assertEquals(WaterRippleTierConfig.STANDARD, WaterRipplePolicy.resolve(DeviceTier.STANDARD, presetLevel = 6))
        assertEquals(WaterRippleTierConfig.STANDARD, WaterRipplePolicy.resolve(DeviceTier.STANDARD, presetLevel = 7))

        assertEquals(WaterRippleTierConfig.STANDARD, WaterRipplePolicy.resolve(DeviceTier.HIGH_END, presetLevel = 2))
        assertEquals(WaterRippleTierConfig.STANDARD, WaterRipplePolicy.resolve(DeviceTier.HIGH_END, presetLevel = 3))

        val highEndHigh = WaterRipplePolicy.resolve(DeviceTier.HIGH_END, presetLevel = 4)
        assertTrue(highEndHigh.enabled)
        assertEquals(64, highEndHigh.gridSize)
        assertEquals(30f, highEndHigh.stepHz, 1e-4f)
        assertEquals(WaterRippleTierConfig.HIGH, WaterRipplePolicy.resolve(DeviceTier.HIGH_END, presetLevel = 6))
        assertEquals(WaterRippleTierConfig.HIGH, WaterRipplePolicy.resolve(DeviceTier.HIGH_END, presetLevel = 7))
    }

    @Test
    fun impulsePropagatesOutwardRemainsStableAndAutoSleeps() {
        val sim = WaterRippleSimulation(gridSize = 32, worldSizeMeters = 24f)
        sim.updateAnchor(100f, 100f)
        assertFalse("newly initialized field should be asleep", sim.isActive)

        sim.injectImpulse(worldX = 100f, worldY = 100f, radiusMeters = 1.5f, strength = -0.8f)
        assertTrue("field activates after impulse", sim.isActive)

        val center = sim.gridSize / 2
        val initialCenter = sim.heightAt(center, center)
        assertTrue("center displaced downward", initialCenter < -0.2f)

        // Step with large dt to verify CFL stability clamp prevents blow-up.
        repeat(10) {
            sim.stepOnce(dtSeconds = 0.05f)
            assertTrue("amplitude stays finite and bounded", sim.peakAmplitude.isFinite() && sim.peakAmplitude <= 1.0f)
        }

        // Wavefront should have propagated outward from center.
        var ringEnergy = 0f
        for (offset in 2..6) {
            ringEnergy += abs(sim.heightAt(center + offset, center))
            ringEnergy += abs(sim.heightAt(center - offset, center))
        }
        assertTrue("wavefront propagates outward", ringEnergy > 0.01f)

        // After sufficient damped steps without new impulses, simulation auto-sleeps.
        repeat(400) {
            sim.stepOnce(dtSeconds = 1f / 30f)
        }
        assertFalse("simulation auto-sleeps after damping", sim.isActive)
        assertEquals(0f, sim.peakAmplitude, 1e-6f)
    }

    @Test
    fun slidingWindowShiftPreservesWorldAnchoredRipplesWithoutWrapAround() {
        val sim = WaterRippleSimulation(gridSize = 32, worldSizeMeters = 32f)
        // cellSize = 1.0m
        sim.updateAnchor(50f, 50f)
        sim.injectImpulse(worldX = 50.5f, worldY = 50.5f, radiusMeters = 1.2f, strength = -0.9f)
        val center = sim.gridSize / 2
        val beforePeak = sim.heightAt(center, center)
        assertTrue(beforePeak < -0.2f)

        // Shift anchor +3 cells in X; ripple should shift -3 cells in local grid coordinates.
        sim.updateAnchor(53f, 50f)
        assertEquals(beforePeak, sim.heightAt(center - 3, center), 1e-5f)
        // Newly exposed right border cells must be zeroed (no wrap-around ghosts).
        for (x in (sim.gridSize - 3) until sim.gridSize) {
            assertEquals(0f, sim.heightAt(x, center), 1e-6f)
        }
    }

    @Test
    fun packSlopeRgba8EncodesNeutralAndTiltedSlopes() {
        val sim = WaterRippleSimulation(gridSize = 16, worldSizeMeters = 16f)
        val bytes = ByteArray(16 * 16 * 4)
        sim.packSlopeRgba8(bytes)
        val centerBase = (8 * 16 + 8) * 4
        // Neutral slope 0.0 -> 0.5 * 255 = 127
        assertEquals(127, bytes[centerBase].toInt() and 0xFF)
        assertEquals(127, bytes[centerBase + 1].toInt() and 0xFF)
        assertEquals(255, bytes[centerBase + 3].toInt() and 0xFF)

        sim.updateAnchor(0f, 0f)
        sim.injectImpulse(worldX = 0.5f, worldY = 0.5f, radiusMeters = 2.0f, strength = -0.9f)
        sim.packSlopeRgba8(bytes)
        // Left of pit has downward slope (dh/dx < 0 -> R < 127); right of pit has upward slope (R > 127).
        val leftR = bytes[(8 * 16 + 7) * 4].toInt() and 0xFF
        val rightR = bytes[(8 * 16 + 9) * 4].toInt() and 0xFF
        assertTrue("left side of depression slopes negative ($leftR)", leftR < 127)
        assertTrue("right side of depression slopes positive ($rightR)", rightR > 127)
    }

    @Test
    fun avatarWaterTrackerEmitsThrottledEntrySplashAndWadingWake() {
        val sim = WaterRippleSimulation(gridSize = 32, worldSizeMeters = 24f)
        val tracker = AvatarWaterInteractionTracker(splashCooldownSeconds = 0.5f, wakeIntervalSeconds = 0.1f)
        val waterHeight = 20f

        // Start above water
        assertNull(tracker.update(10f, 10f, 22.5f, waterHeight, 0.016f, sim))
        assertFalse(sim.isActive)

        // Plunge into water -> splash event + ripple impulse
        val splash = tracker.update(10f, 10f, 19.8f, waterHeight, 0.05f, sim)
        assertNotNull("entry into water triggers splash event", splash)
        assertTrue("splash activates ripple field", sim.isActive)

        // Immediate second plunge within cooldown must be throttled
        val throttled = tracker.update(10f, 10f, 19.3f, waterHeight, 0.05f, sim)
        assertNull("second splash within cooldown is throttled", throttled)

        // Reset sim and wade horizontally after wake interval -> activates wake without splash
        sim.reset()
        val wakeSplash = tracker.update(10.8f, 10f, 19.5f, waterHeight, 0.15f, sim)
        assertNull("horizontal wading does not emit entry splash", wakeSplash)
        assertTrue("horizontal wading injects wake impulse", sim.isActive)
    }
}
