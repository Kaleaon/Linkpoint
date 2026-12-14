package app.linkpoint.viewer.world

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveVSyncControllerTest {

    @Test
    fun `VSyncMode resolves keys and falls back to ADAPTIVE`() {
        assertEquals(VSyncMode.ADAPTIVE, VSyncMode.byKey("adaptive"))
        assertEquals(VSyncMode.STRICT, VSyncMode.byKey("STRICT"))
        assertEquals(VSyncMode.LOW_LATENCY, VSyncMode.byKey("low_latency"))
        assertEquals(VSyncMode.ADAPTIVE, VSyncMode.byKey("unknown"))
        assertEquals(VSyncMode.ADAPTIVE, VSyncMode.byKey(null))
    }

    @Test
    fun `adaptive mode balances refresh rate and power state across 60Hz 90Hz and 120Hz displays`() {
        val controller = AdaptiveVSyncController()

        // Charging & cool on 120 Hz -> full native 120 Hz low latency
        val charging120 = controller.resolve(
            mode = VSyncMode.ADAPTIVE,
            displayRefreshHz = 120f,
            power = DevicePowerState(isCharging = true, batteryPercent = 85),
        )
        assertEquals(1, charging120.vsyncInterval)
        assertEquals(120f, charging120.targetFps, 0.1f)
        assertEquals(0.06f, charging120.headRoomRatio, 0.001f)
        assertFalse(charging120.fixedSourceCompatibility)

        // Unplugged healthy battery on 120 Hz -> clean 60 FPS integer divisor (interval = 2)
        val battery120 = controller.resolve(
            mode = VSyncMode.ADAPTIVE,
            displayRefreshHz = 120f,
            power = DevicePowerState(isCharging = false, batteryPercent = 75),
        )
        assertEquals(2, battery120.vsyncInterval)
        assertEquals(60f, battery120.targetFps, 0.1f)
        assertTrue(battery120.fixedSourceCompatibility)

        // Unplugged healthy battery on 90 Hz -> hints 60 Hz VRR while avoiding 3:2 pulldown judder
        val battery90Healthy = controller.resolve(
            mode = VSyncMode.ADAPTIVE,
            displayRefreshHz = 90f,
            power = DevicePowerState(isCharging = false, batteryPercent = 70),
        )
        assertEquals(1, battery90Healthy.vsyncInterval)
        assertEquals(60f, battery90Healthy.surfaceFrameRateHint, 0.1f)

        // Unplugged moderate battery (<= 40%) on 90 Hz -> clean 45 FPS half-divisor
        val battery90Moderate = controller.resolve(
            mode = VSyncMode.ADAPTIVE,
            displayRefreshHz = 90f,
            power = DevicePowerState(isCharging = false, batteryPercent = 35),
        )
        assertEquals(2, battery90Moderate.vsyncInterval)
        assertEquals(45f, battery90Moderate.targetFps, 0.1f)

        // Unplugged low battery (<= 20%) / OS Power Saver / thermal limit -> clean 30 FPS divisor
        for (constrained in listOf(
            DevicePowerState(isCharging = false, batteryPercent = 15),
            DevicePowerState(isCharging = true, batteryPercent = 80, osPowerSaveMode = true),
            DevicePowerState(isCharging = true, batteryPercent = 90, thermalThrottling = true),
        )) {
            val eco120 = controller.resolve(VSyncMode.ADAPTIVE, 120f, constrained)
            assertEquals(4, eco120.vsyncInterval)
            assertEquals(30f, eco120.targetFps, 0.1f)
            assertTrue(eco120.fixedSourceCompatibility)
        }
    }

    @Test
    fun `in-app Battery Saver caps all V-Sync modes cleanly to 30 FPS`() {
        val controller = AdaptiveVSyncController()
        val power = DevicePowerState(isCharging = true, batteryPercent = 100, appBatterySaver = true)

        for (mode in VSyncMode.entries) {
            val d60 = controller.resolve(mode, 60f, power)
            assertEquals(2, d60.vsyncInterval)
            assertEquals(30f, d60.targetFps, 0.1f)

            val d120 = controller.resolve(mode, 120f, power)
            assertEquals(4, d120.vsyncInterval)
            assertEquals(30f, d120.targetFps, 0.1f)
        }
    }

    @Test
    fun `strict and low latency modes configure distinct headroom and surface compatibility`() {
        val controller = AdaptiveVSyncController()
        val power = DevicePowerState(isCharging = false, batteryPercent = 80)

        val strict = controller.resolve(VSyncMode.STRICT, 60f, power)
        assertEquals(1, strict.vsyncInterval)
        assertEquals(0.15f, strict.headRoomRatio, 0.001f)
        assertEquals(15, strict.historySize)
        assertTrue(strict.fixedSourceCompatibility)

        val lowLat = controller.resolve(VSyncMode.LOW_LATENCY, 120f, power)
        assertEquals(1, lowLat.vsyncInterval)
        assertEquals(0.0f, lowLat.headRoomRatio, 0.001f)
        assertEquals(5, lowLat.historySize)
        assertEquals(0f, lowLat.surfaceFrameRateHint, 0.001f)
        assertFalse(lowLat.fixedSourceCompatibility)
    }

    @Test
    fun `gpu backpressure hysteresis steps down cleanly and recovers after sustained healthy frames`() {
        val controller = AdaptiveVSyncController(stepDownBehindFrames = 4, stepUpHealthyFrames = 6)
        val charging60 = DevicePowerState(isCharging = true, batteryPercent = 90)

        // Single-frame glitch must not flip state.
        assertFalse(controller.recordFrameHealth(gpuFallenBehind = true))
        assertFalse(controller.recordFrameHealth(gpuFallenBehind = false))
        assertFalse(controller.isSteppedDownForLoad)

        // 4 consecutive behind frames trigger tear-free half-vsync step-down (60 -> 30 FPS).
        repeat(3) { assertFalse(controller.recordFrameHealth(gpuFallenBehind = true)) }
        assertTrue(controller.recordFrameHealth(gpuFallenBehind = true))
        assertTrue(controller.isSteppedDownForLoad)

        val stepped = controller.resolve(VSyncMode.ADAPTIVE, 60f, charging60)
        assertEquals(2, stepped.vsyncInterval)
        assertEquals(30f, stepped.targetFps, 0.1f)
        assertTrue(stepped.steppedDownForLoad)
        assertTrue(stepped.fixedSourceCompatibility)

        // 6 consecutive healthy frames restore full 60 FPS low latency.
        repeat(5) { assertFalse(controller.recordFrameHealth(gpuFallenBehind = false)) }
        assertTrue(controller.recordFrameHealth(gpuFallenBehind = false))
        assertFalse(controller.isSteppedDownForLoad)

        val recovered = controller.resolve(VSyncMode.ADAPTIVE, 60f, charging60)
        assertEquals(1, recovered.vsyncInterval)
        assertEquals(60f, recovered.targetFps, 0.1f)
        assertFalse(recovered.steppedDownForLoad)
    }

    @Test
    fun `shouldRenderFrame paces 120Hz adaptive battery to exact 60 FPS and constrained to 30 FPS`() {
        val controller = AdaptiveVSyncController()

        // 120 Hz unplugged battery -> exactly 60 rendered frames per second
        val adaptive60 = controller.resolve(
            VSyncMode.ADAPTIVE,
            120f,
            DevicePowerState(isCharging = false, batteryPercent = 70),
        )
        val vsync120Ns = 1_000_000_000L / 120L
        var last = 0L
        var count60 = 0
        for (tick in 1..120) {
            val t = tick * vsync120Ns
            if (AdaptiveVSyncController.shouldRenderFrame(t, last, adaptive60)) {
                count60++
                last = t
            }
        }
        assertEquals(60, count60)

        // 90 Hz thermal constrained -> exactly 30 rendered frames per second
        val thermal30 = controller.resolve(
            VSyncMode.ADAPTIVE,
            90f,
            DevicePowerState(isCharging = true, thermalThrottling = true),
        )
        val vsync90Ns = 1_000_000_000L / 90L
        last = 0L
        var count30 = 0
        for (tick in 1..90) {
            val t = tick * vsync90Ns
            if (AdaptiveVSyncController.shouldRenderFrame(t, last, thermal30)) {
                count30++
                last = t
            }
        }
        assertEquals(30, count30)

        // Cubemap capture always bypasses frame throttling
        assertTrue(
            AdaptiveVSyncController.shouldRenderFrame(
                frameTimeNanos = 10_000_000L,
                lastRenderedFrameNanos = 1_000_000L,
                decision = thermal30,
                capturingCubemap = true,
            ),
        )
    }

    @Test
    fun `continuous thermal headroom tiers map 0_5f, 0_8f, 0_95f, and NaN accurately`() {
        val controller = AdaptiveVSyncController()

        // < 0.75f (e.g. 0.5f): NORMAL tier, full quality and target refresh rate.
        val cool = DevicePowerState(isCharging = true, batteryPercent = 90, thermalHeadroom = 0.5f)
        assertEquals(ThermalHeadroomTier.NORMAL, cool.thermalTier)
        assertFalse(cool.isThermalPreThrottle)
        assertFalse(cool.isThermalProtectionActive)
        assertFalse(cool.isPowerConstrained)
        val cool120 = controller.resolve(VSyncMode.ADAPTIVE, 120f, cool)
        assertEquals(1, cool120.vsyncInterval)
        assertEquals(120f, cool120.targetFps, 0.1f)

        // 0.75f..<0.90f (e.g. 0.75f, 0.8f): PRE_THROTTLE tier keeps target refresh rate (resolution/post-FX stepped down).
        for (warmValue in listOf(0.75f, 0.8f, 0.89f)) {
            val warm = DevicePowerState(isCharging = true, batteryPercent = 90, thermalHeadroom = warmValue)
            assertEquals("Expected PRE_THROTTLE for headroom=$warmValue", ThermalHeadroomTier.PRE_THROTTLE, warm.thermalTier)
            assertTrue(warm.isThermalPreThrottle)
            assertFalse(warm.isThermalProtectionActive)
            assertFalse(warm.isPowerConstrained)
            val warm120 = controller.resolve(VSyncMode.ADAPTIVE, 120f, warm)
            assertEquals(1, warm120.vsyncInterval)
            assertEquals(120f, warm120.targetFps, 0.1f)
        }

        // >= 0.90f (e.g. 0.90f, 0.95f): THROTTLED tier engages full thermal protection (30 FPS step-down).
        for (hotValue in listOf(0.90f, 0.95f, 1.15f)) {
            val hot = DevicePowerState(isCharging = true, batteryPercent = 90, thermalHeadroom = hotValue)
            assertEquals("Expected THROTTLED for headroom=$hotValue", ThermalHeadroomTier.THROTTLED, hot.thermalTier)
            assertTrue(hot.isThermalProtectionActive)
            assertTrue(hot.isPowerConstrained)
            val hot120 = controller.resolve(VSyncMode.ADAPTIVE, 120f, hot)
            assertEquals(4, hot120.vsyncInterval)
            assertEquals(30f, hot120.targetFps, 0.1f)
            assertTrue(hot120.statusBadge.contains("thermal"))

            val hot60 = controller.resolve(VSyncMode.ADAPTIVE, 60f, hot)
            assertEquals(2, hot60.vsyncInterval)
            assertEquals(30f, hot60.targetFps, 0.1f)
        }

        // NaN, negative, infinite, and null headroom are ignored -> NORMAL tier (unless thermalThrottling is set).
        for (invalid in listOf(Float.NaN, -0.5f, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, null)) {
            val state = DevicePowerState(isCharging = true, batteryPercent = 90, thermalHeadroom = invalid)
            assertEquals("Expected NORMAL for headroom=$invalid", ThermalHeadroomTier.NORMAL, state.thermalTier)
            assertFalse(state.isPowerConstrained)
            val decision = controller.resolve(VSyncMode.ADAPTIVE, 120f, state)
            assertEquals(120f, decision.targetFps, 0.1f)
        }

        // THERMAL_STATUS_MODERATE (thermalThrottling=true) still engages THROTTLED even if headroom is < 0.75f or NaN.
        val moderateWithCoolHeadroom = DevicePowerState(
            isCharging = true,
            batteryPercent = 90,
            thermalThrottling = true,
            thermalHeadroom = 0.5f,
        )
        assertEquals(ThermalHeadroomTier.THROTTLED, moderateWithCoolHeadroom.thermalTier)
        assertEquals(ThermalPressure.THROTTLING, moderateWithCoolHeadroom.thermalPressure)
        assertTrue(moderateWithCoolHeadroom.isThermalProtectionActive)
        assertEquals(30f, controller.resolve(VSyncMode.ADAPTIVE, 60f, moderateWithCoolHeadroom).targetFps, 0.1f)
    }

    @Test
    fun `ThermalPressure maps headroom and status while Strict and Low-Latency keep vsyncInterval 1 under load`() {
        val controller = AdaptiveVSyncController(stepDownBehindFrames = 3, stepUpHealthyFrames = 4)

        assertEquals(ThermalPressure.NONE, DevicePowerState(thermalHeadroom = 0.50f).thermalPressure)
        assertEquals(ThermalPressure.NONE, DevicePowerState(thermalHeadroom = Float.NaN).thermalPressure)
        assertEquals(ThermalPressure.ELEVATED, DevicePowerState(thermalHeadroom = 0.75f).thermalPressure)
        assertEquals(ThermalPressure.ELEVATED, DevicePowerState(thermalHeadroom = 0.85f).thermalPressure)
        assertEquals(ThermalPressure.THROTTLING, DevicePowerState(thermalHeadroom = 0.95f).thermalPressure)
        assertEquals(ThermalPressure.THROTTLING, DevicePowerState(thermalThrottling = true).thermalPressure)

        // Drive GPU overload hysteresis active (as WorldRenderer does across all VSync modes).
        repeat(2) { assertFalse(controller.recordFrameHealth(gpuFallenBehind = true)) }
        assertTrue(controller.recordFrameHealth(gpuFallenBehind = true))
        assertTrue(controller.isSteppedDownForLoad)

        // STRICT and LOW_LATENCY must keep vsyncInterval == 1 even under GPU overload or thermal pressure.
        for (power in listOf(
            DevicePowerState(isCharging = true, batteryPercent = 90, thermalHeadroom = 0.50f),
            DevicePowerState(isCharging = true, batteryPercent = 90, thermalHeadroom = 0.82f),
            DevicePowerState(isCharging = true, batteryPercent = 90, thermalHeadroom = 0.95f),
            DevicePowerState(isCharging = true, batteryPercent = 90, thermalThrottling = true),
        )) {
            val strict = controller.resolve(VSyncMode.STRICT, 120f, power)
            assertEquals(1, strict.vsyncInterval)
            assertEquals(120f, strict.targetFps, 0.1f)
            assertFalse(strict.steppedDownForLoad)

            val lowLat = controller.resolve(VSyncMode.LOW_LATENCY, 120f, power)
            assertEquals(1, lowLat.vsyncInterval)
            assertEquals(120f, lowLat.targetFps, 0.1f)
            assertFalse(lowLat.steppedDownForLoad)
        }

        // ADAPTIVE stays off 30 FPS eco during ELEVATED (stepping only for load) and enters 30 FPS eco on THROTTLING.
        val elevatedPower = DevicePowerState(isCharging = true, batteryPercent = 90, thermalHeadroom = 0.82f)
        val adaptiveElevated = controller.resolve(VSyncMode.ADAPTIVE, 120f, elevatedPower)
        assertEquals(2, adaptiveElevated.vsyncInterval)
        assertEquals(60f, adaptiveElevated.targetFps, 0.1f)

        val throttlingPower = DevicePowerState(isCharging = true, batteryPercent = 90, thermalHeadroom = 0.95f)
        val adaptiveThrottling = controller.resolve(VSyncMode.ADAPTIVE, 120f, throttlingPower)
        assertEquals(4, adaptiveThrottling.vsyncInterval)
        assertEquals(30f, adaptiveThrottling.targetFps, 0.1f)
    }

    @Test
    fun `FrameRateCap resolves keys and falls back to AUTO`() {
        assertEquals(FrameRateCap.AUTO, FrameRateCap.DEFAULT)
        assertEquals(FrameRateCap.AUTO, FrameRateCap.byKey("auto"))
        assertEquals(FrameRateCap.AUTO, FrameRateCap.byKey("AUTO"))
        assertEquals(FrameRateCap.FPS_24, FrameRateCap.byKey("24"))
        assertEquals(FrameRateCap.FPS_30, FrameRateCap.byKey("30"))
        assertEquals(FrameRateCap.FPS_45, FrameRateCap.byKey("45"))
        assertEquals(FrameRateCap.FPS_60, FrameRateCap.byKey("60"))
        assertEquals(FrameRateCap.AUTO, FrameRateCap.byKey("unknown"))
        assertEquals(FrameRateCap.AUTO, FrameRateCap.byKey(null))
    }

    @Test
    fun `FrameRateCap AUTO passes through unchanged across modes and refresh rates`() {
        val controller = AdaptiveVSyncController()
        val power = DevicePowerState(isCharging = true, batteryPercent = 90)
        for (mode in VSyncMode.entries) {
            for (hz in listOf(60f, 90f, 120f)) {
                assertEquals(
                    controller.resolve(mode, hz, power),
                    controller.resolve(mode, hz, power, userFrameRateCap = FrameRateCap.AUTO),
                )
            }
        }
    }

    @Test
    fun `userFrameRateCap clamps targetFps, vsyncInterval, surfaceFrameRateHint, and statusBadge across 60 90 and 120Hz`() {
        val controller = AdaptiveVSyncController()
        val charging = DevicePowerState(isCharging = true, batteryPercent = 90)

        // 120 Hz + 60 FPS cap -> divisor 2, 60 FPS, hint 60f
        val cap60On120 = controller.resolve(VSyncMode.ADAPTIVE, 120f, charging, userFrameRateCap = FrameRateCap.FPS_60)
        assertEquals(2, cap60On120.vsyncInterval)
        assertEquals(60f, cap60On120.targetFps, 0.1f)
        assertEquals(60f, cap60On120.surfaceFrameRateHint, 0.1f)
        assertTrue(cap60On120.fixedSourceCompatibility)
        assertEquals("Adapt 60Hz (cap)", cap60On120.statusBadge)

        // 60 Hz + 30 FPS cap in LOW_LATENCY -> divisor 2, 30 FPS, hint 30f (overrides 0f hint)
        val cap30On60LowLat = controller.resolve(VSyncMode.LOW_LATENCY, 60f, charging, userFrameRateCap = FrameRateCap.FPS_30)
        assertEquals(2, cap30On60LowLat.vsyncInterval)
        assertEquals(30f, cap30On60LowLat.targetFps, 0.1f)
        assertEquals(30f, cap30On60LowLat.surfaceFrameRateHint, 0.1f)
        assertTrue(cap30On60LowLat.fixedSourceCompatibility)
        assertEquals("Low-Lat 30Hz (cap)", cap30On60LowLat.statusBadge)

        // 90 Hz + 45 FPS cap in STRICT -> divisor 2, 45 FPS, hint 45f
        val cap45On90Strict = controller.resolve(VSyncMode.STRICT, 90f, charging, userFrameRateCap = FrameRateCap.FPS_45)
        assertEquals(2, cap45On90Strict.vsyncInterval)
        assertEquals(45f, cap45On90Strict.targetFps, 0.1f)
        assertEquals(45f, cap45On90Strict.surfaceFrameRateHint, 0.1f)
        assertEquals("Strict 45Hz (cap)", cap45On90Strict.statusBadge)

        // 60 Hz + 45 FPS non-divisor cap -> divisor 1, targetFps 45f, hint 45f
        val cap45On60 = controller.resolve(VSyncMode.ADAPTIVE, 60f, charging, userFrameRateCap = FrameRateCap.FPS_45)
        assertEquals(1, cap45On60.vsyncInterval)
        assertEquals(45f, cap45On60.targetFps, 0.1f)
        assertEquals(45f, cap45On60.surfaceFrameRateHint, 0.1f)
        assertEquals("Adapt 45Hz (cap)", cap45On60.statusBadge)

        // 120 Hz + 24 FPS cap -> exact divisor 5, 24 FPS, hint 24f
        val cap24On120 = controller.resolve(VSyncMode.ADAPTIVE, 120f, charging, userFrameRateCap = FrameRateCap.FPS_24)
        assertEquals(5, cap24On120.vsyncInterval)
        assertEquals(24f, cap24On120.targetFps, 0.1f)
        assertEquals(24f, cap24On120.surfaceFrameRateHint, 0.1f)
        assertEquals("Adapt 24Hz (cap)", cap24On120.statusBadge)

        // 60 Hz + 60 FPS cap -> already at 60 FPS, returns base decision unchanged
        val cap60On60 = controller.resolve(VSyncMode.ADAPTIVE, 60f, charging, userFrameRateCap = FrameRateCap.FPS_60)
        assertEquals(1, cap60On60.vsyncInterval)
        assertEquals(60f, cap60On60.targetFps, 0.1f)
        assertEquals("Adapt 60Hz", cap60On60.statusBadge)
    }

    @Test
    fun `power constraints remain authoritative over higher userFrameRateCap while lower cap still clamps`() {
        val controller = AdaptiveVSyncController()
        val constrainedStates = listOf(
            DevicePowerState(isCharging = true, batteryPercent = 100, inPictureInPicture = true),
            DevicePowerState(isCharging = true, batteryPercent = 100, appBatterySaver = true),
            DevicePowerState(isCharging = true, batteryPercent = 80, osPowerSaveMode = true),
            DevicePowerState(isCharging = true, batteryPercent = 90, thermalThrottling = true),
            DevicePowerState(isCharging = false, batteryPercent = 15),
        )

        for (state in constrainedStates) {
            // Higher user cap (60 FPS) must NOT override 30 FPS power-constrained limit.
            val with60Cap = controller.resolve(VSyncMode.ADAPTIVE, 120f, state, userFrameRateCap = FrameRateCap.FPS_60)
            assertEquals(30f, with60Cap.targetFps, 0.1f)
            assertEquals(4, with60Cap.vsyncInterval)
            assertFalse(with60Cap.statusBadge.contains("(cap)"))

            // Lower user cap (24 FPS) clamps cleanly below 30 FPS eco limit.
            val with24Cap = controller.resolve(VSyncMode.ADAPTIVE, 120f, state, userFrameRateCap = FrameRateCap.FPS_24)
            assertEquals(24f, with24Cap.targetFps, 0.1f)
            assertEquals(5, with24Cap.vsyncInterval)
            assertTrue(with24Cap.statusBadge.contains("(cap)"))
        }
    }

    @Test
    fun `shouldRenderFrame enforces interval gating for non-divisor caps even when vsyncInterval is 1`() {
        val controller = AdaptiveVSyncController()
        val charging = DevicePowerState(isCharging = true, batteryPercent = 90)

        // 45 FPS cap on 60 Hz has vsyncInterval == 1 but targetFps (45) < displayRefreshHz (60).
        val cap45On60 = controller.resolve(VSyncMode.ADAPTIVE, 60f, charging, userFrameRateCap = FrameRateCap.FPS_45)
        assertEquals(1, cap45On60.vsyncInterval)
        assertEquals(45f, cap45On60.targetFps, 0.1f)

        val vsync60Ns = 1_000_000_000L / 60L
        // First tick renders; next tick (16.67ms later < ~20.22ms threshold) must be skipped.
        assertTrue(AdaptiveVSyncController.shouldRenderFrame(vsync60Ns, 0L, cap45On60))
        assertFalse(AdaptiveVSyncController.shouldRenderFrame(2 * vsync60Ns, vsync60Ns, cap45On60))
        assertTrue(AdaptiveVSyncController.shouldRenderFrame(3 * vsync60Ns, vsync60Ns, cap45On60))

        var last = 0L
        var rendered60Hz = 0
        for (tick in 1..60) {
            val t = tick * vsync60Ns
            if (AdaptiveVSyncController.shouldRenderFrame(t, last, cap45On60)) {
                rendered60Hz++
                last = t
            }
        }
        assertTrue("Expected <= 45 FPS on 60 Hz (got $rendered60Hz)", rendered60Hz in 25..45)

        // 60 FPS cap on 90 Hz also has vsyncInterval == 1 and gates frames to <= 60 FPS.
        val cap60On90 = controller.resolve(VSyncMode.ADAPTIVE, 90f, charging, userFrameRateCap = FrameRateCap.FPS_60)
        assertEquals(1, cap60On90.vsyncInterval)
        assertEquals(60f, cap60On90.targetFps, 0.1f)
        val vsync90Ns = 1_000_000_000L / 90L
        last = 0L
        var rendered90Hz = 0
        for (tick in 1..90) {
            val t = tick * vsync90Ns
            if (AdaptiveVSyncController.shouldRenderFrame(t, last, cap60On90)) {
                rendered90Hz++
                last = t
            }
        }
        assertTrue("Expected <= 60 FPS on 90 Hz (got $rendered90Hz)", rendered90Hz in 40..60)
    }
}
