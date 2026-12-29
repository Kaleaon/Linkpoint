package app.linkpoint.viewer.world

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.scene.FilamentDithering
import app.linkpoint.core.scene.FilamentEngineArenaBudget
import app.linkpoint.core.scene.FilamentEngineWorkload
import app.linkpoint.core.scene.FilamentPowerLoadPolicy
import app.linkpoint.core.scene.FilamentRenderPolicy
import app.linkpoint.core.scene.RenderTierPolicy
import app.linkpoint.viewer.MemoryBudgetProfile
import app.linkpoint.viewer.world.gles.GlesSurfaceScaleAction
import app.linkpoint.viewer.world.gles.GlesSurfaceScaleState
import app.linkpoint.viewer.world.gles.isGlesOptionalPostAllowed
import app.linkpoint.viewer.world.gles.resolveGlesScaledSurfaceSize
import app.linkpoint.viewer.world.gles.resolveGlesSurfaceScale
import app.linkpoint.viewer.world.gles.resolveGlesWorldSurfaceScaleAction
import app.linkpoint.viewer.world.gles.shouldUseGlesOffscreenScaledScene
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor.BudgetTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DeviceTierRenderCapsTest {
    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun `AdaptiveFrameGovernor initializes and resets to BALANCED on CONSTRAINED and never promotes to FULL`() {
        val gov = AdaptiveFrameGovernor(
            stepDownThresholdFrames = 3,
            stepUpThresholdFrames = 4,
            deviceTier = DeviceTier.CONSTRAINED,
        )
        assertEquals(BudgetTier.BALANCED, gov.currentSnapshot.tier)
        assertTrue(
            "CONSTRAINED must enable RGB565 compaction from frame zero in BALANCED",
            gov.currentSnapshot.preferCompactOpaqueRgb565,
        )
        assertFalse(
            "CONSTRAINED must disable predictive preloads from frame zero in BALANCED",
            gov.currentSnapshot.predictivePreloadsAllowed,
        )
        assertEquals(0, gov.currentSnapshot.maxPreloadUploadsPerFrame)

        // Sustained healthy frames never promote CONSTRAINED to FULL.
        repeat(30) {
            val snap = gov.recordFrameTimeNanos(
                frameDurationNanos = 6_000_000L,
                targetFps = 60f,
                batterySaverEnabled = false,
                thermalPressure = ThermalPressure.NONE,
                gpuOverloaded = false,
            )
            assertEquals(BudgetTier.BALANCED, snap.tier)
            assertTrue(snap.preferCompactOpaqueRgb565)
            assertFalse(snap.predictivePreloadsAllowed)
            assertEquals(0, snap.maxPreloadUploadsPerFrame)
        }

        // Frame-time overload steps BALANCED -> CONSERVE.
        repeat(15) {
            val _ = gov.recordFrameTimeNanos(
                frameDurationNanos = 30_000_000L,
                targetFps = 60f,
                batterySaverEnabled = false,
            )
        }
        assertEquals(BudgetTier.CONSERVE, gov.currentSnapshot.tier)
        assertTrue(gov.currentSnapshot.preferCompactOpaqueRgb565)

        // Healthy frames recover CONSERVE -> BALANCED and stop at BALANCED.
        repeat(30) {
            val _ = gov.recordFrameTimeNanos(
                frameDurationNanos = 6_000_000L,
                targetFps = 60f,
                batterySaverEnabled = false,
            )
        }
        assertEquals(BudgetTier.BALANCED, gov.currentSnapshot.tier)
        assertTrue(gov.currentSnapshot.preferCompactOpaqueRgb565)
        assertFalse(gov.currentSnapshot.predictivePreloadsAllowed)
        assertEquals(0, gov.currentSnapshot.maxPreloadUploadsPerFrame)

        // Battery Saver and ThermalPressure.THROTTLING force immediate CONSERVE.
        val saverSnap = gov.recordFrameTimeNanos(
            frameDurationNanos = 6_000_000L,
            targetFps = 30f,
            batterySaverEnabled = true,
        )
        assertEquals(BudgetTier.CONSERVE, saverSnap.tier)

        gov.reset()
        assertEquals(BudgetTier.BALANCED, gov.currentSnapshot.tier)
        assertFalse(gov.currentSnapshot.predictivePreloadsAllowed)
        assertEquals(0, gov.currentSnapshot.maxPreloadUploadsPerFrame)

        val thermalSnap = gov.recordFrameTimeNanos(
            frameDurationNanos = 6_000_000L,
            targetFps = 60f,
            batterySaverEnabled = false,
            thermalPressure = ThermalPressure.THROTTLING,
        )
        assertEquals(BudgetTier.CONSERVE, thermalSnap.tier)

        // GPU overload also steps BALANCED -> CONSERVE after reset.
        gov.reset()
        assertEquals(BudgetTier.BALANCED, gov.currentSnapshot.tier)
        repeat(3) {
            val _ = gov.recordFrameTimeNanos(
                frameDurationNanos = 6_000_000L,
                targetFps = 60f,
                batterySaverEnabled = false,
                gpuOverloaded = true,
            )
        }
        assertEquals(BudgetTier.CONSERVE, gov.currentSnapshot.tier)
    }

    @Test
    fun `AdaptiveFrameGovernor preserves FULL startup and recovery on STANDARD and HIGH_END`() {
        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            val gov = AdaptiveFrameGovernor(
                stepDownThresholdFrames = 2,
                stepUpThresholdFrames = 3,
                deviceTier = tier,
            )
            assertEquals(BudgetTier.FULL, gov.currentSnapshot.tier)
            assertFalse(gov.currentSnapshot.preferCompactOpaqueRgb565)
            assertTrue(gov.currentSnapshot.predictivePreloadsAllowed)
            assertEquals(4, gov.currentSnapshot.maxPreloadUploadsPerFrame)

            repeat(3) {
                val _ = gov.recordFrameTimeNanos(
                    frameDurationNanos = 6_000_000L,
                    targetFps = 60f,
                    batterySaverEnabled = false,
                    gpuOverloaded = true,
                )
            }
            assertEquals(BudgetTier.BALANCED, gov.currentSnapshot.tier)
            assertFalse(
                "$tier must keep preferCompactOpaqueRgb565 disabled in BALANCED",
                gov.currentSnapshot.preferCompactOpaqueRgb565,
            )
            assertTrue(
                "$tier must keep predictivePreloadsAllowed enabled in thermally healthy BALANCED",
                gov.currentSnapshot.predictivePreloadsAllowed,
            )
            assertEquals(2, gov.currentSnapshot.maxPreloadUploadsPerFrame)

            repeat(10) {
                val _ = gov.recordFrameTimeNanos(
                    frameDurationNanos = 6_000_000L,
                    targetFps = 60f,
                    batterySaverEnabled = false,
                    gpuOverloaded = false,
                )
            }
            assertEquals(BudgetTier.FULL, gov.currentSnapshot.tier)
            assertFalse(gov.currentSnapshot.preferCompactOpaqueRgb565)
            assertTrue(gov.currentSnapshot.predictivePreloadsAllowed)
            assertEquals(4, gov.currentSnapshot.maxPreloadUploadsPerFrame)

            gov.reset()
            assertEquals(BudgetTier.FULL, gov.currentSnapshot.tier)
            assertFalse(gov.currentSnapshot.preferCompactOpaqueRgb565)
            assertTrue(gov.currentSnapshot.predictivePreloadsAllowed)
            assertEquals(4, gov.currentSnapshot.maxPreloadUploadsPerFrame)
        }
    }

    @Test
    fun `AdaptiveFrameGovernor gates predictive preloads on ELEVATED thermal pressure and runtime CONSTRAINED reclassification`() {
        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            val gov = AdaptiveFrameGovernor(
                stepDownThresholdFrames = 2,
                stepUpThresholdFrames = 5,
                deviceTier = tier,
            )
            assertEquals(BudgetTier.FULL, gov.currentSnapshot.tier)
            assertTrue(gov.currentSnapshot.predictivePreloadsAllowed)
            assertEquals(4, gov.currentSnapshot.maxPreloadUploadsPerFrame)

            // ThermalPressure.ELEVATED clamps to BALANCED and disables predictive preloads immediately.
            val elevated = gov.recordFrameTimeNanos(
                frameDurationNanos = 8_000_000L,
                targetFps = 60f,
                batterySaverEnabled = false,
                thermalPressure = ThermalPressure.ELEVATED,
            )
            assertEquals(BudgetTier.BALANCED, elevated.tier)
            assertFalse(
                "$tier must disable predictivePreloadsAllowed under ThermalPressure.ELEVATED",
                elevated.predictivePreloadsAllowed,
            )
            assertEquals(0, elevated.maxPreloadUploadsPerFrame)

            // Returning to ThermalPressure.NONE re-enables BALANCED preloads on the next frame.
            val cooled = gov.recordFrameTimeNanos(
                frameDurationNanos = 8_000_000L,
                targetFps = 60f,
                batterySaverEnabled = false,
                thermalPressure = ThermalPressure.NONE,
            )
            assertEquals(BudgetTier.BALANCED, cooled.tier)
            assertTrue(
                "$tier must re-enable predictivePreloadsAllowed once thermal pressure returns to NONE",
                cooled.predictivePreloadsAllowed,
            )
            assertEquals(2, cooled.maxPreloadUploadsPerFrame)

            // reset() clears tracked thermal pressure even when called while ELEVATED.
            val _ = gov.recordFrameTimeNanos(
                frameDurationNanos = 8_000_000L,
                targetFps = 60f,
                batterySaverEnabled = false,
                thermalPressure = ThermalPressure.ELEVATED,
            )
            assertFalse(gov.currentSnapshot.predictivePreloadsAllowed)
            gov.reset()
            assertEquals(BudgetTier.FULL, gov.currentSnapshot.tier)
            assertTrue(gov.currentSnapshot.predictivePreloadsAllowed)
            assertEquals(4, gov.currentSnapshot.maxPreloadUploadsPerFrame)

            // Runtime reclassification to CONSTRAINED clamps to BALANCED and disables predictive preloads.
            val reclassified = gov.updateDeviceTier(DeviceTier.CONSTRAINED)
            assertEquals(BudgetTier.BALANCED, reclassified.tier)
            assertFalse(reclassified.predictivePreloadsAllowed)
            assertEquals(0, reclassified.maxPreloadUploadsPerFrame)

            // Thermally healthy frames after reclassification keep predictive preloads disabled.
            val afterReclassify = gov.recordFrameTimeNanos(
                frameDurationNanos = 6_000_000L,
                targetFps = 60f,
                batterySaverEnabled = false,
                thermalPressure = ThermalPressure.NONE,
            )
            assertEquals(BudgetTier.BALANCED, afterReclassify.tier)
            assertFalse(afterReclassify.predictivePreloadsAllowed)
            assertEquals(0, afterReclassify.maxPreloadUploadsPerFrame)
        }
    }

    @Test
    fun `WorldRenderOptimization enforces CONSTRAINED caps for post options and resolution while preserving STANDARD and HIGH_END`() {
        val constrainedPost = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.TAA,
            ssaoQuality = SsaoQuality.HIGH,
            ssrEnabled = true,
            dynamicSkyIbl = true,
            postProcessingActive = true,
            batterySaverEnabled = false,
            thermalThrottling = false,
            deviceTier = DeviceTier.CONSTRAINED,
        )
        assertFalse(constrainedPost.taaEnabled)
        assertEquals(1, constrainedPost.msaaSampleCount)
        assertFalse(constrainedPost.ssaoEnabled)
        assertEquals(SsaoQuality.OFF, constrainedPost.ssaoQuality)
        assertFalse(constrainedPost.ssrEnabled)
        assertFalse(constrainedPost.requiresPostProcessing)

        val constrainedMsaa = WorldRenderOptimization.resolveQualityPostOptions(
            antiAliasingMode = AntiAliasingMode.MSAA_4X,
            ssaoQuality = SsaoQuality.MEDIUM,
            ssrEnabled = true,
            dynamicSkyIbl = true,
            deviceTier = DeviceTier.CONSTRAINED,
        )
        assertEquals(1, constrainedMsaa.msaaSampleCount)
        assertFalse(constrainedMsaa.ssaoEnabled)
        assertFalse(constrainedMsaa.ssrEnabled)

        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            val unthrottledPost = WorldRenderOptimization.resolveQualityPostOptions(
                antiAliasingMode = AntiAliasingMode.TAA,
                ssaoQuality = SsaoQuality.HIGH,
                ssrEnabled = true,
                dynamicSkyIbl = true,
                deviceTier = tier,
            )
            assertTrue(unthrottledPost.taaEnabled)
            assertTrue(unthrottledPost.ssaoEnabled)
            assertTrue(unthrottledPost.ssrEnabled)
            assertTrue(unthrottledPost.requiresPostProcessing)
        }

        val constrainedRes = WorldRenderOptimization.resolveRenderResolutionProfile(
            dynamicResolutionEnabled = false,
            drawDistanceMeters = 320f,
            maxDrawnObjects = 2000,
            batterySaverEnabled = false,
            deviceTier = DeviceTier.CONSTRAINED,
        )
        assertTrue(constrainedRes.enabled)
        assertEquals(RenderTierPolicy.CONSTRAINED_DYNAMIC_RES_MAX_SCALE, constrainedRes.maxScale, 0.001f)
        assertEquals(RenderTierPolicy.CONSTRAINED_DYNAMIC_RES_MIN_SCALE, constrainedRes.minScale, 0.001f)
        assertFalse(constrainedRes.highQualityUpscaling)
        assertTrue(constrainedRes.capOptionalPostFx)

        // Pre-throttle on CONSTRAINED still honors CONSTRAINED maxScale and lightweight upscaling.
        val constrainedPreThrottle = WorldRenderOptimization.resolveRenderResolutionProfile(
            dynamicResolutionEnabled = false,
            drawDistanceMeters = 320f,
            maxDrawnObjects = 2000,
            batterySaverEnabled = false,
            thermalTier = ThermalHeadroomTier.PRE_THROTTLE,
            deviceTier = DeviceTier.CONSTRAINED,
        )
        assertTrue(constrainedPreThrottle.enabled)
        assertEquals(RenderTierPolicy.CONSTRAINED_DYNAMIC_RES_MAX_SCALE, constrainedPreThrottle.maxScale, 0.001f)
        assertFalse(constrainedPreThrottle.highQualityUpscaling)

        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            val normalRes = WorldRenderOptimization.resolveRenderResolutionProfile(
                dynamicResolutionEnabled = false,
                drawDistanceMeters = 320f,
                maxDrawnObjects = 2000,
                batterySaverEnabled = false,
                deviceTier = tier,
            )
            assertFalse(normalRes.enabled)
            assertEquals(1.0f, normalRes.maxScale, 0.001f)
            assertEquals(0.80f, normalRes.minScale, 0.001f)
            assertTrue(normalRes.highQualityUpscaling)
            assertFalse(normalRes.capOptionalPostFx)
        }
    }

    @Test
    fun `resolveViewDithering and resolveMainViewPostProcessingEnabled keep CONSTRAINED dithering NONE without overwrite`() {
        assertEquals(
            FilamentDithering.NONE,
            WorldRenderOptimization.resolveViewDithering(
                viewQualityDithering = FilamentDithering.NONE,
                colorGradingTemporalDitheringEnabled = false,
            ),
        )
        assertEquals(
            FilamentDithering.NONE,
            WorldRenderOptimization.resolveViewDithering(
                viewQualityDithering = FilamentDithering.TEMPORAL,
                colorGradingTemporalDitheringEnabled = false,
            ),
        )
        assertEquals(
            FilamentDithering.NONE,
            WorldRenderOptimization.resolveViewDithering(
                viewQualityDithering = FilamentDithering.NONE,
                colorGradingTemporalDitheringEnabled = true,
            ),
        )
        assertEquals(
            FilamentDithering.TEMPORAL,
            WorldRenderOptimization.resolveViewDithering(
                viewQualityDithering = FilamentDithering.TEMPORAL,
                colorGradingTemporalDitheringEnabled = true,
            ),
        )

        assertTrue(
            WorldRenderOptimization.resolveMainViewPostProcessingEnabled(
                bloomEnabled = false,
                colorGradingActive = false,
                dofEnabled = false,
                taaOrSsrRequired = false,
                filamentViewRequiresPostProcessing = false,
            ),
        )
        assertFalse(
            WorldRenderOptimization.resolveMainViewPostProcessingEnabled(
                bloomEnabled = false,
                colorGradingActive = false,
                dofEnabled = false,
                taaOrSsrRequired = false,
                filamentViewRequiresPostProcessing = false,
                linearOutputRequiresSrgbEncode = false,
            ),
        )
        assertTrue(
            WorldRenderOptimization.resolveMainViewPostProcessingEnabled(
                bloomEnabled = true,
                colorGradingActive = false,
                dofEnabled = false,
                taaOrSsrRequired = false,
                filamentViewRequiresPostProcessing = false,
                linearOutputRequiresSrgbEncode = false,
            ),
        )
        assertTrue(
            WorldRenderOptimization.resolveMainViewPostProcessingEnabled(
                bloomEnabled = false,
                colorGradingActive = false,
                dofEnabled = false,
                taaOrSsrRequired = true,
                filamentViewRequiresPostProcessing = false,
                linearOutputRequiresSrgbEncode = false,
            ),
        )
        assertTrue(
            WorldRenderOptimization.resolveMainViewPostProcessingEnabled(
                bloomEnabled = false,
                colorGradingActive = false,
                dofEnabled = false,
                taaOrSsrRequired = false,
                filamentViewRequiresPostProcessing = true,
                linearOutputRequiresSrgbEncode = false,
            ),
        )
    }

    @Test
    fun `Materials cacheCapsFor scales caches to 640 slots with lit-blend disabled on CONSTRAINED and preserves 1536 on STANDARD and HIGH_END`() {
        val constrained = Materials.cacheCapsFor(DeviceTier.CONSTRAINED)
        assertEquals(256, constrained.maxUnlit)
        assertEquals(256, constrained.maxLit)
        assertEquals(128, constrained.maxLitMasked)
        // CONSTRAINED disables lit translucent blending
        // (RenderTierPolicy.allowLitBlend = false), so its cache cap is 0.
        assertEquals(0, constrained.maxLitBlend)
        assertEquals(640, constrained.total)

        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            val caps = Materials.cacheCapsFor(tier)
            assertEquals(512, caps.maxUnlit)
            assertEquals(512, caps.maxLit)
            assertEquals(256, caps.maxLitMasked)
            assertEquals(256, caps.maxLitBlend)
            assertEquals(1536, caps.total)
        }
    }

    @Test
    fun `GlesWorldRenderer helpers gate optional passes and scale surface resolution on CONSTRAINED`() {
        assertFalse(isGlesOptionalPostAllowed(batterySaverEnabled = false, deviceTier = DeviceTier.CONSTRAINED))
        assertFalse(isGlesOptionalPostAllowed(batterySaverEnabled = true, deviceTier = DeviceTier.STANDARD))
        assertFalse(
            isGlesOptionalPostAllowed(
                batterySaverEnabled = false,
                deviceTier = DeviceTier.STANDARD,
                allowOptionalPostFx = false,
            ),
        )
        assertFalse(
            isGlesOptionalPostAllowed(
                batterySaverEnabled = false,
                deviceTier = DeviceTier.STANDARD,
                gpuOverloaded = true,
            ),
        )
        assertTrue(isGlesOptionalPostAllowed(batterySaverEnabled = false, deviceTier = DeviceTier.STANDARD))
        assertTrue(isGlesOptionalPostAllowed(batterySaverEnabled = false, deviceTier = DeviceTier.HIGH_END))

        assertEquals(
            RenderTierPolicy.CONSTRAINED_DYNAMIC_RES_MAX_SCALE,
            resolveGlesSurfaceScale(DeviceTier.CONSTRAINED),
            0.001f,
        )
        assertEquals(
            WorldRenderOptimization.BATTERY_SAVER_MAX_RES_SCALE,
            resolveGlesSurfaceScale(DeviceTier.CONSTRAINED, batterySaverEnabled = true),
            0.001f,
        )
        assertEquals(
            WorldRenderOptimization.PIP_MAX_RES_SCALE,
            resolveGlesSurfaceScale(DeviceTier.CONSTRAINED, pictureInPictureMode = true),
            0.001f,
        )
        assertEquals(1.0f, resolveGlesSurfaceScale(DeviceTier.STANDARD), 0.001f)
        assertEquals(1.0f, resolveGlesSurfaceScale(DeviceTier.HIGH_END), 0.001f)

        val (scaledW, scaledH) = resolveGlesScaledSurfaceSize(1080, 2400, RenderTierPolicy.CONSTRAINED_DYNAMIC_RES_MAX_SCALE)
        assertEquals(864, scaledW)
        assertEquals(1920, scaledH)
    }

    @Test
    fun `GlesWorldRenderer surface scale state scales STANDARD and HIGH_END on Battery Saver, THROTTLED, and PiP and restores native size`() {
        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            val state = GlesSurfaceScaleState()
            state.onSurfaceChanged(1080, 2400)

            // Normal conditions remain at native 1.0f with NO_OP.
            assertEquals(
                GlesSurfaceScaleAction.NO_OP,
                resolveGlesWorldSurfaceScaleAction(
                    surfaceScaleState = state,
                    isHealthyEs3Fbo = false,
                    deviceTier = tier,
                ),
            )
            assertFalse(state.fixedSizeApplied)

            // Battery Saver scales down to 0.72f on fallback ES2 / broken-FBO devices.
            assertEquals(
                GlesSurfaceScaleAction.SET_FIXED_SIZE,
                resolveGlesWorldSurfaceScaleAction(
                    surfaceScaleState = state,
                    isHealthyEs3Fbo = false,
                    deviceTier = tier,
                    batterySaverEnabled = true,
                ),
            )
            assertTrue(state.fixedSizeApplied)
            assertEquals(778, state.appliedFixedWidth)
            assertEquals(1728, state.appliedFixedHeight)

            // Echoed surfaceChanged from setFixedSize preserves native dimensions.
            state.onSurfaceChanged(778, 1728)
            assertEquals(1080, state.nativeWidth)
            assertEquals(2400, state.nativeHeight)
            assertEquals(
                GlesSurfaceScaleAction.NO_OP,
                resolveGlesWorldSurfaceScaleAction(
                    surfaceScaleState = state,
                    isHealthyEs3Fbo = false,
                    deviceTier = tier,
                    batterySaverEnabled = true,
                ),
            )

            // Picture-in-Picture tightens scale further to 0.65f.
            assertEquals(
                GlesSurfaceScaleAction.SET_FIXED_SIZE,
                resolveGlesWorldSurfaceScaleAction(
                    surfaceScaleState = state,
                    isHealthyEs3Fbo = false,
                    deviceTier = tier,
                    pictureInPictureMode = true,
                ),
            )
            assertTrue(state.fixedSizeApplied)
            assertEquals(702, state.appliedFixedWidth)
            assertEquals(1560, state.appliedFixedHeight)

            // ThermalHeadroomTier.THROTTLED scales to 0.72f even without Battery Saver or PiP.
            assertEquals(
                GlesSurfaceScaleAction.SET_FIXED_SIZE,
                resolveGlesWorldSurfaceScaleAction(
                    surfaceScaleState = state,
                    isHealthyEs3Fbo = false,
                    deviceTier = tier,
                    thermalTier = ThermalHeadroomTier.THROTTLED,
                ),
            )
            assertTrue(state.fixedSizeApplied)
            assertEquals(778, state.appliedFixedWidth)
            assertEquals(1728, state.appliedFixedHeight)

            // Returning to normal conditions restores native layout size once, then stays NO_OP.
            assertEquals(
                GlesSurfaceScaleAction.RESTORE_NATIVE,
                resolveGlesWorldSurfaceScaleAction(
                    surfaceScaleState = state,
                    isHealthyEs3Fbo = false,
                    deviceTier = tier,
                ),
            )
            assertFalse(state.fixedSizeApplied)
            assertEquals(
                GlesSurfaceScaleAction.NO_OP,
                resolveGlesWorldSurfaceScaleAction(
                    surfaceScaleState = state,
                    isHealthyEs3Fbo = false,
                    deviceTier = tier,
                ),
            )
        }
    }

    @Test
    fun `GlesWorldRenderer surface scale state restores native size on tier upgrade from CONSTRAINED and when entering healthy ES3 FBO mode`() {
        for (upgradedTier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            val state = GlesSurfaceScaleState()
            state.onSurfaceChanged(1080, 2400)

            // CONSTRAINED scales down to 0.80f immediately.
            assertEquals(
                GlesSurfaceScaleAction.SET_FIXED_SIZE,
                resolveGlesWorldSurfaceScaleAction(
                    surfaceScaleState = state,
                    isHealthyEs3Fbo = false,
                    deviceTier = DeviceTier.CONSTRAINED,
                ),
            )
            assertTrue(state.fixedSizeApplied)
            assertEquals(864, state.appliedFixedWidth)
            assertEquals(1920, state.appliedFixedHeight)

            // Upgrading from CONSTRAINED under normal conditions emits RESTORE_NATIVE once.
            assertEquals(
                GlesSurfaceScaleAction.RESTORE_NATIVE,
                resolveGlesWorldSurfaceScaleAction(
                    surfaceScaleState = state,
                    isHealthyEs3Fbo = false,
                    deviceTier = upgradedTier,
                ),
            )
            assertFalse(state.fixedSizeApplied)
            assertEquals(
                GlesSurfaceScaleAction.NO_OP,
                resolveGlesWorldSurfaceScaleAction(
                    surfaceScaleState = state,
                    isHealthyEs3Fbo = false,
                    deviceTier = upgradedTier,
                ),
            )
        }

        // Healthy ES3 FBO STANDARD/HIGH_END devices stay NO_OP without mutating SurfaceHolder, and
        // restore native once if fallback fixed-size scaling had been active prior to entering
        // healthy ES3 FBO mode.
        val es3State = GlesSurfaceScaleState()
        es3State.onSurfaceChanged(1080, 2400)
        assertEquals(
            GlesSurfaceScaleAction.NO_OP,
            resolveGlesWorldSurfaceScaleAction(
                surfaceScaleState = es3State,
                isHealthyEs3Fbo = true,
                deviceTier = DeviceTier.STANDARD,
                batterySaverEnabled = true,
            ),
        )
        assertFalse(es3State.fixedSizeApplied)

        assertEquals(
            GlesSurfaceScaleAction.SET_FIXED_SIZE,
            resolveGlesWorldSurfaceScaleAction(
                surfaceScaleState = es3State,
                isHealthyEs3Fbo = false,
                deviceTier = DeviceTier.STANDARD,
                batterySaverEnabled = true,
            ),
        )
        assertTrue(es3State.fixedSizeApplied)

        assertEquals(
            GlesSurfaceScaleAction.RESTORE_NATIVE,
            resolveGlesWorldSurfaceScaleAction(
                surfaceScaleState = es3State,
                isHealthyEs3Fbo = true,
                deviceTier = DeviceTier.STANDARD,
                batterySaverEnabled = true,
            ),
        )
        assertFalse(es3State.fixedSizeApplied)
        assertEquals(
            GlesSurfaceScaleAction.NO_OP,
            resolveGlesWorldSurfaceScaleAction(
                surfaceScaleState = es3State,
                isHealthyEs3Fbo = true,
                deviceTier = DeviceTier.STANDARD,
                batterySaverEnabled = true,
            ),
        )
    }

    @Test
    fun `GlesWorldRenderer routes CONSTRAINED healthy ES3 to fixed-size surface scaling and restores native on tier upgrade`() {
        for (upgradedTier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            val state = GlesSurfaceScaleState()
            state.onSurfaceChanged(1080, 2400)

            // Normal CONSTRAINED on healthy ES3 scales surface directly to 0.80x (864x1920).
            assertEquals(
                GlesSurfaceScaleAction.SET_FIXED_SIZE,
                resolveGlesWorldSurfaceScaleAction(
                    surfaceScaleState = state,
                    isHealthyEs3Fbo = true,
                    deviceTier = DeviceTier.CONSTRAINED,
                ),
            )
            assertTrue(state.fixedSizeApplied)
            assertEquals(864, state.appliedFixedWidth)
            assertEquals(1920, state.appliedFixedHeight)

            // Echoed surfaceChanged preserves native dimensions and stays NO_OP.
            state.onSurfaceChanged(864, 1920)
            assertEquals(1080, state.nativeWidth)
            assertEquals(2400, state.nativeHeight)
            assertEquals(
                GlesSurfaceScaleAction.NO_OP,
                resolveGlesWorldSurfaceScaleAction(
                    surfaceScaleState = state,
                    isHealthyEs3Fbo = true,
                    deviceTier = DeviceTier.CONSTRAINED,
                ),
            )

            // Battery Saver or thermal throttle tightens CONSTRAINED ES3 surface to 0.72x (778x1728).
            assertEquals(
                GlesSurfaceScaleAction.SET_FIXED_SIZE,
                resolveGlesWorldSurfaceScaleAction(
                    surfaceScaleState = state,
                    isHealthyEs3Fbo = true,
                    deviceTier = DeviceTier.CONSTRAINED,
                    batterySaverEnabled = true,
                ),
            )
            assertEquals(778, state.appliedFixedWidth)
            assertEquals(1728, state.appliedFixedHeight)
            assertEquals(
                GlesSurfaceScaleAction.NO_OP,
                resolveGlesWorldSurfaceScaleAction(
                    surfaceScaleState = state,
                    isHealthyEs3Fbo = true,
                    deviceTier = DeviceTier.CONSTRAINED,
                    thermalTier = ThermalHeadroomTier.THROTTLED,
                ),
            )

            // Picture-in-Picture tightens CONSTRAINED ES3 surface to 0.65x (702x1560).
            assertEquals(
                GlesSurfaceScaleAction.SET_FIXED_SIZE,
                resolveGlesWorldSurfaceScaleAction(
                    surfaceScaleState = state,
                    isHealthyEs3Fbo = true,
                    deviceTier = DeviceTier.CONSTRAINED,
                    pictureInPictureMode = true,
                ),
            )
            assertEquals(702, state.appliedFixedWidth)
            assertEquals(1560, state.appliedFixedHeight)

            // Upgrading to STANDARD or HIGH_END on healthy ES3 restores native once and resets state.
            assertEquals(
                GlesSurfaceScaleAction.RESTORE_NATIVE,
                resolveGlesWorldSurfaceScaleAction(
                    surfaceScaleState = state,
                    isHealthyEs3Fbo = true,
                    deviceTier = upgradedTier,
                ),
            )
            assertFalse(state.fixedSizeApplied)
            assertEquals(0, state.nativeWidth)
            assertEquals(0, state.nativeHeight)
            assertEquals(
                GlesSurfaceScaleAction.NO_OP,
                resolveGlesWorldSurfaceScaleAction(
                    surfaceScaleState = state,
                    isHealthyEs3Fbo = true,
                    deviceTier = upgradedTier,
                ),
            )
        }
    }

    @Test
    fun `GlesWorldRenderer bypasses offscreen scaled sceneFbo on CONSTRAINED ES3 when fixed-size surface scaling is active`() {
        // CONSTRAINED ES3 with fixed-size surface scaling active and optional post disallowed skips sceneFbo.
        assertFalse(
            shouldUseGlesOffscreenScaledScene(
                isEs3 = true,
                fboBroken = false,
                targetScale = RenderTierPolicy.CONSTRAINED_DYNAMIC_RES_MAX_SCALE,
                deviceTier = DeviceTier.CONSTRAINED,
                fixedSurfaceScaled = true,
                allowOptionalPost = false,
            ),
        )

        // STANDARD and HIGH_END ES3 continue to use offscreen scaled sceneFbo when targetScale < 1.0f.
        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            assertTrue(
                shouldUseGlesOffscreenScaledScene(
                    isEs3 = true,
                    fboBroken = false,
                    targetScale = 0.80f,
                    deviceTier = tier,
                    fixedSurfaceScaled = false,
                    allowOptionalPost = false,
                ),
            )
            assertFalse(
                shouldUseGlesOffscreenScaledScene(
                    isEs3 = true,
                    fboBroken = false,
                    targetScale = 1.0f,
                    deviceTier = tier,
                    fixedSurfaceScaled = false,
                    allowOptionalPost = true,
                ),
            )
        }

        // ES 2.0 and broken FBO contexts never use offscreen scaled sceneFbo.
        assertFalse(
            shouldUseGlesOffscreenScaledScene(
                isEs3 = false,
                fboBroken = false,
                targetScale = 0.80f,
                deviceTier = DeviceTier.STANDARD,
                fixedSurfaceScaled = false,
                allowOptionalPost = false,
            ),
        )
        assertFalse(
            shouldUseGlesOffscreenScaledScene(
                isEs3 = true,
                fboBroken = true,
                targetScale = 0.80f,
                deviceTier = DeviceTier.STANDARD,
                fixedSurfaceScaled = false,
                allowOptionalPost = false,
            ),
        )
    }

    @Test
    fun `CONSTRAINED and Battery Saver zero out Filament and GLES god rays and sky aurora`() {
        val normalPower = FilamentPowerLoadPolicy(batterySaverEnabled = false)
        val batterySaverPower = FilamentPowerLoadPolicy(batterySaverEnabled = true)

        // CONSTRAINED caps optional post FX even without Battery Saver.
        val constrainedCap = !normalPower.allowOptionalPostFx || RenderTierPolicy.forTier(DeviceTier.CONSTRAINED).capOptionalPostFx
        assertTrue(constrainedCap)
        assertEquals(
            0f,
            FilamentRenderPolicy.resolveGodRaysStrength(
                rawStrength = 0.9f,
                showSky = true,
                capOptionalPostFx = constrainedCap,
            ),
            0.0001f,
        )
        assertEquals(
            0f,
            FilamentRenderPolicy.resolveSkyAuroraStrength(
                rawStrength = 0.8f,
                showSky = true,
                capOptionalPostFx = constrainedCap,
            ),
            0.0001f,
        )
        assertFalse(isGlesOptionalPostAllowed(batterySaverEnabled = false, deviceTier = DeviceTier.CONSTRAINED))

        // STANDARD and HIGH_END keep god rays and sky aurora when Battery Saver is off,
        // and disable both when Battery Saver is on.
        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            val tierPolicy = RenderTierPolicy.forTier(tier)
            val normalCap = !normalPower.allowOptionalPostFx || tierPolicy.capOptionalPostFx
            assertFalse(normalCap)
            assertTrue(
                FilamentRenderPolicy.resolveGodRaysStrength(
                    rawStrength = 0.9f,
                    showSky = true,
                    capOptionalPostFx = normalCap,
                ) > 0f,
            )
            assertTrue(
                FilamentRenderPolicy.resolveSkyAuroraStrength(
                    rawStrength = 0.8f,
                    showSky = true,
                    capOptionalPostFx = normalCap,
                ) > 0f,
            )
            assertTrue(isGlesOptionalPostAllowed(batterySaverEnabled = false, deviceTier = tier))

            val saverCap = !batterySaverPower.allowOptionalPostFx || tierPolicy.capOptionalPostFx
            assertTrue(saverCap)
            assertEquals(
                0f,
                FilamentRenderPolicy.resolveGodRaysStrength(
                    rawStrength = 0.9f,
                    showSky = true,
                    capOptionalPostFx = saverCap,
                ),
                0.0001f,
            )
            assertEquals(
                0f,
                FilamentRenderPolicy.resolveSkyAuroraStrength(
                    rawStrength = 0.8f,
                    showSky = true,
                    capOptionalPostFx = saverCap,
                ),
                0.0001f,
            )
            assertFalse(isGlesOptionalPostAllowed(batterySaverEnabled = true, deviceTier = tier))
        }
    }

    @Test
    fun `RenderBackendProbe, WorldRenderer, GlesWorldRenderer, and Materials wire deviceTier consistently`() {
        val probeSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/RenderBackendProbe.kt")
        val glesCtorMatches = Regex("GlesWorldRenderer\\([\\s\\S]*?deviceTier = deviceTier").findAll(probeSrc).count()
        assertEquals("Both GlesWorldRenderer fallback paths must forward deviceTier", 2, glesCtorMatches)

        val worldSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt")
        assertTrue(worldSrc.contains("SharedFramePacingCoordinator(deviceTier = deviceTier)"))
        assertTrue(worldSrc.contains("WorldRenderOptimization.resolveViewDithering("))
        assertTrue(worldSrc.contains("WorldRenderOptimization.resolveMainViewPostProcessingEnabled("))

        val glesSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesWorldRenderer.kt")
        assertTrue(glesSrc.contains("deviceTier: DeviceTier = DeviceTier.STANDARD"))
        assertTrue(glesSrc.contains("SharedFramePacingCoordinator(deviceTier = deviceTier)"))
        assertTrue(glesSrc.contains("thermalPressure = displayPowerMonitor.telemetry.value.powerState.thermalPressure"))
        assertTrue(glesSrc.contains("gpuOverloaded = framePacing.isGpuOverloaded"))
        assertTrue(glesSrc.contains("holder.setFixedSize(targetW, targetH)"))
        assertTrue(glesSrc.contains("allowOptionalPostFx = currentBudget.allowOptionalPostFx"))

        val materialsSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/Materials.kt")
        assertTrue(materialsSrc.contains("deviceTier: DeviceTier = DeviceTier.STANDARD"))
        assertTrue(materialsSrc.contains("cacheCapsFor(activeDeviceTier)"))
    }

    @Test
    fun `FilamentEngineConfigFactory scales WorldRenderer and PlanetRenderer arenas for CONSTRAINED and low-RAM profiles while preserving STANDARD and HIGH_END`() {
        val highEndMemory = MemoryBudgetProfile.forDevice(
            maxHeapBytes = 512L * 1024L * 1024L,
            totalDeviceRamBytes = 8L * 1024L * 1024L * 1024L,
            isLowRamDevice = false,
        )
        val lowRamMemory = MemoryBudgetProfile.forDevice(
            maxHeapBytes = 512L * 1024L * 1024L,
            totalDeviceRamBytes = 2L * 1024L * 1024L * 1024L,
            isLowRamDevice = true,
        )

        val constrainedWorld = FilamentEngineConfigFactory.resolveArenaBudget(
            deviceTier = DeviceTier.CONSTRAINED,
            memoryBudgetProfile = highEndMemory,
            workload = FilamentEngineWorkload.WORLD,
        )
        val constrainedPlanet = FilamentEngineConfigFactory.resolveArenaBudget(
            deviceTier = DeviceTier.CONSTRAINED,
            memoryBudgetProfile = highEndMemory,
            workload = FilamentEngineWorkload.PLANET,
        )
        assertEquals(FilamentEngineArenaBudget.CONSTRAINED_WORLD, constrainedWorld)
        assertEquals(FilamentEngineArenaBudget.CONSTRAINED_PLANET, constrainedPlanet)
        assertTrue(constrainedWorld.estimatedTotalArenaMB * 2L <= FilamentEngineArenaBudget.DEFAULT.estimatedTotalArenaMB)
        assertTrue(constrainedPlanet.estimatedTotalArenaMB * 4L <= FilamentEngineArenaBudget.DEFAULT.estimatedTotalArenaMB)

        val lowRamStandardWorld = FilamentEngineConfigFactory.resolveArenaBudget(
            deviceTier = DeviceTier.STANDARD,
            memoryBudgetProfile = lowRamMemory,
            workload = FilamentEngineWorkload.WORLD,
        )
        val lowRamStandardPlanet = FilamentEngineConfigFactory.resolveArenaBudget(
            deviceTier = DeviceTier.STANDARD,
            memoryBudgetProfile = lowRamMemory,
            workload = FilamentEngineWorkload.PLANET,
        )
        assertEquals(FilamentEngineArenaBudget.CONSTRAINED_WORLD, lowRamStandardWorld)
        assertEquals(FilamentEngineArenaBudget.CONSTRAINED_PLANET, lowRamStandardPlanet)

        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            for (workload in FilamentEngineWorkload.entries) {
                val budget = FilamentEngineConfigFactory.resolveArenaBudget(
                    deviceTier = tier,
                    memoryBudgetProfile = highEndMemory,
                    workload = workload,
                )
                assertEquals(FilamentEngineArenaBudget.DEFAULT, budget)
            }
        }
    }
}
