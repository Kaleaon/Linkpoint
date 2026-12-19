package app.linkpoint.core

import app.linkpoint.core.diagnostics.RenderDebugFilter
import app.linkpoint.core.diagnostics.RenderPipelineTelemetry
import app.linkpoint.core.diagnostics.SceneDiagnosticsFormatter
import app.linkpoint.core.diagnostics.SceneDiagnosticsSnapshot
import app.linkpoint.core.env.AuroraAtmosphereFrame
import app.linkpoint.core.env.AuroraRenderSettings
import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.CinematicLook
import app.linkpoint.core.scene.CinematicLookSettings
import app.linkpoint.core.scene.FilamentAntiAliasing
import app.linkpoint.core.scene.FilamentDithering
import app.linkpoint.core.scene.FilamentPowerLoadPolicy
import app.linkpoint.core.scene.FilamentQualityLevel
import app.linkpoint.core.scene.FilamentRenderPolicy
import app.linkpoint.core.scene.FilamentShadowType
import app.linkpoint.core.scene.RenderTierPolicy
import app.linkpoint.core.scene.SpotProjector
import app.linkpoint.core.scene.ToneMapperCurve
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WaterAabb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import kotlin.math.log2

class FilamentRenderPolicyTest {

    private fun sampleAuroraFrame(
        fogDensity: Float = 0.025f,
        underwater: Boolean = false,
        bloomStrength: Float = 0.9f,
        godRaysStrength: Float = 0.85f,
        auroraStrength: Float = 0.7f,
    ): AuroraAtmosphereFrame = AuroraAtmosphereFrame(
        godRaysStrength = godRaysStrength,
        sunScreenU = 0.5f,
        sunScreenV = 0.5f,
        godRaysColor = floatArrayOf(1f, 0.95f, 0.85f),
        lightIsSun = true,
        sunAlignment = 0.9f,
        auroraStrength = auroraStrength,
        auroraPhase = 0.25f,
        auroraPrimaryColor = floatArrayOf(0.14f, 0.92f, 0.60f),
        auroraSecondaryColor = floatArrayOf(0.56f, 0.24f, 0.90f),
        fogDensity = fogDensity,
        fogHeightFalloff = 0.03f,
        fogHorizonColor = floatArrayOf(0.75f, 0.82f, 0.95f),
        fogInscatterColor = floatArrayOf(1f, 0.95f, 0.9f),
        fogInscatterPower = 24f,
        underwater = underwater,
        bloomEnabled = bloomStrength > 0.01f,
        bloomStrength = bloomStrength,
        bloomThreshold = 0.85f,
        exposure = 1.0f,
    )

    @Test
    fun `view fog is disabled by default for Z-up worlds and always disabled underwater`() {
        val frame = sampleAuroraFrame(fogDensity = 0.04f, underwater = false)
        val defaultPlan = FilamentRenderPolicy.resolveViewFog(
            auroraFrame = frame,
            drawDistanceMeters = 128f,
            cameraFar = 1100f,
            filter = RenderDebugFilter(),
        )
        assertFalse("Y-up Filament View.FogOptions must be disabled by default", defaultPlan.enabled)
        assertEquals(0f, defaultPlan.heightFalloff, 0.0001f)
        assertFalse("IBL fog color injection must be off", defaultPlan.fogColorFromIbl)
        assertTrue("Radial in-scattering must be disabled", defaultPlan.inScatteringSize < 0f)

        val underwaterOptIn = FilamentRenderPolicy.resolveViewFog(
            auroraFrame = sampleAuroraFrame(fogDensity = 0.08f, underwater = true),
            drawDistanceMeters = 128f,
            cameraFar = 1100f,
            filter = RenderDebugFilter(showFilamentViewFog = true),
        )
        assertFalse("Filament View.FogOptions must stay disabled underwater", underwaterOptIn.enabled)
    }

    @Test
    fun `diagnostic view fog opt-in enforces Z-up-safe flat distance fog without IBL or in-scattering`() {
        val plan = FilamentRenderPolicy.resolveViewFog(
            auroraFrame = sampleAuroraFrame(fogDensity = 0.5f, underwater = false),
            drawDistanceMeters = 128f,
            cameraFar = 1100f,
            filter = RenderDebugFilter(showFilamentViewFog = true),
        )
        assertTrue(plan.enabled)
        assertEquals("heightFalloff must stay 0 in Z-up world space", 0f, plan.heightFalloff, 0.0001f)
        assertEquals("height must stay 0 in Z-up world space", 0f, plan.height, 0.0001f)
        assertFalse("fogColorFromIbl must stay false", plan.fogColorFromIbl)
        assertTrue("inScatteringSize must stay negative", plan.inScatteringSize < 0f)
        assertTrue("maximumOpacity must stay bounded <= 0.45", plan.maximumOpacity in 0.04f..0.45f)
        assertTrue("density must stay bounded <= 0.012", plan.density in 0.0005f..0.012f)
    }

    @Test
    fun `post process bounds bloom strength, highlight clamp, levels, and cleanly disables when toggled off`() {
        val extremeSettings = AuroraRenderSettings(bloomStrength = 1.5f)
        val extremeFrame = sampleAuroraFrame(bloomStrength = 1.5f)

        val active = FilamentRenderPolicy.resolvePostProcess(
            glowOn = true,
            auroraSettings = extremeSettings,
            auroraFrame = extremeFrame,
            filter = RenderDebugFilter(),
        )
        assertTrue(active.postProcessingEnabled)
        assertTrue(active.bloomEnabled)
        assertTrue(
            "Bloom strength must be capped at ${FilamentRenderPolicy.MAX_FILAMENT_BLOOM_STRENGTH}",
            active.bloomStrength <= FilamentRenderPolicy.MAX_FILAMENT_BLOOM_STRENGTH + 1e-5f,
        )
        assertEquals(FilamentRenderPolicy.MAX_BLOOM_HIGHLIGHT_CLAMP, active.bloomHighlightClamp, 0.001f)
        assertEquals(FilamentRenderPolicy.SAFE_FILAMENT_BLOOM_LEVELS, active.bloomLevels)
        assertEquals(1.0f, active.bloomAnamorphism, 0.001f)
        assertFalse("Lens flare must stay disabled", active.bloomLensFlare)
        assertTrue("Bloom resolution must stay bounded <= 384", active.bloomResolution <= 384)

        val disabledByFilter = FilamentRenderPolicy.resolvePostProcess(
            glowOn = true,
            auroraSettings = extremeSettings,
            auroraFrame = extremeFrame,
            filter = RenderDebugFilter(showFilamentBloom = false),
        )
        assertTrue("Post-processing must stay enabled when bloom is disabled by debug filter", disabledByFilter.postProcessingEnabled)
        assertFalse(disabledByFilter.bloomEnabled)
        assertEquals(0f, disabledByFilter.bloomStrength, 0.0001f)
        assertEquals("GENERIC", disabledByFilter.toneMappingLabel)

        val disabledByUser = FilamentRenderPolicy.resolvePostProcess(
            glowOn = false,
            auroraSettings = extremeSettings,
            auroraFrame = extremeFrame,
            filter = RenderDebugFilter(),
        )
        assertTrue("Post-processing must stay enabled when glow is toggled off", disabledByUser.postProcessingEnabled)
        assertFalse(disabledByUser.bloomEnabled)
        assertEquals(0f, disabledByUser.bloomStrength, 0.0001f)
        assertEquals("GENERIC", disabledByUser.toneMappingLabel)
    }

    @Test
    fun `post process reports active tone mapper curve and adaptive exposure only adjusts EV offset`() {
        val settings = AuroraRenderSettings(bloomStrength = 0.6f)
        val frame = sampleAuroraFrame(bloomStrength = 0.6f)

        val expectedLabels = mapOf(
            ToneMapperCurve.NEUTRAL to "GENERIC",
            ToneMapperCurve.ACES to "ACES",
            ToneMapperCurve.FILMIC to "FILMIC",
            ToneMapperCurve.LINEAR to "LINEAR",
        )
        for ((curve, expected) in expectedLabels) {
            assertEquals(expected, FilamentRenderPolicy.toneMappingLabel(curve))
            val withBloom = FilamentRenderPolicy.resolvePostProcess(
                glowOn = true,
                auroraSettings = settings,
                auroraFrame = frame,
                toneMapper = curve,
            )
            val withoutBloom = FilamentRenderPolicy.resolvePostProcess(
                glowOn = false,
                auroraSettings = settings,
                auroraFrame = frame,
                toneMapper = curve,
            )
            assertEquals(expected, withBloom.toneMappingLabel)
            assertEquals(expected, withoutBloom.toneMappingLabel)
        }

        val neutralBase = CinematicLook.resolve(CinematicLookSettings.DEFAULT)
        assertFalse("Neutral default look must stay active = false for HIGH LUT", neutralBase.active)
        assertEquals(ToneMapperCurve.NEUTRAL, neutralBase.toneMapper)

        val adaptiveOff = FilamentRenderPolicy.applyAdaptiveExposure(
            baseGrade = neutralBase,
            adaptiveExposureEnabled = false,
            adaptiveExposureEv = -0.75f,
        )
        assertEquals(neutralBase, adaptiveOff)

        val adaptiveOn = FilamentRenderPolicy.applyAdaptiveExposure(
            baseGrade = neutralBase,
            adaptiveExposureEnabled = true,
            adaptiveExposureEv = -0.75f,
        )
        assertEquals(
            "Changing adaptiveExposureEv must not mutate ResolvedCinematicGrade",
            neutralBase,
            adaptiveOn,
        )
        assertFalse("Adaptive exposure must not mark neutral look as Phototools active", adaptiveOn.active)
        assertEquals("Adaptive exposure must not switch ToneMapperCurve", ToneMapperCurve.NEUTRAL, adaptiveOn.toneMapper)
        assertEquals(0f, adaptiveOn.exposureEv, 0.0001f)

        val phototoolsLinear = CinematicLook.resolve(
            CinematicLookSettings(toneMapper = ToneMapperCurve.LINEAR, exposureEv = 0.5f),
        )
        assertTrue(phototoolsLinear.active)
        val phototoolsWithAdaptive = FilamentRenderPolicy.applyAdaptiveExposure(
            baseGrade = phototoolsLinear,
            adaptiveExposureEnabled = true,
            adaptiveExposureEv = 0.4f,
        )
        assertEquals(
            "Phototools static ResolvedCinematicGrade must remain unchanged when adaptiveExposureEv changes",
            phototoolsLinear,
            phototoolsWithAdaptive,
        )
        assertTrue(phototoolsWithAdaptive.active)
        assertEquals(ToneMapperCurve.LINEAR, phototoolsWithAdaptive.toneMapper)
        assertEquals(0.5f, phototoolsWithAdaptive.exposureEv, 0.0001f)
    }

    @Test
    fun `resolveCameraExposure maps EV 0 to 1_0 baseline, clamps EV, preserves DoF aperture, and gates redundant updates`() {
        fun photometricExposure(aperture: Float, shutterSpeed: Float, sensitivity: Float): Float = (shutterSpeed * sensitivity) / (120.0f * aperture * aperture)

        // Baseline: EV = 0 with DoF off matches Filament Camera.setExposure(1.0f) -> (1.0f, 1.2f, 100.0f).
        val baseline = FilamentRenderPolicy.resolveCameraExposure(
            adaptiveExposureEnabled = true,
            adaptiveExposureEv = 0f,
        )
        assertEquals(FilamentRenderPolicy.DEFAULT_CAMERA_APERTURE_FSTOP, baseline.aperture, 0.0001f)
        assertEquals(FilamentRenderPolicy.BASELINE_CAMERA_SHUTTER_SPEED_SECONDS, baseline.shutterSpeed, 0.0001f)
        assertEquals(FilamentRenderPolicy.BASELINE_CAMERA_SENSITIVITY_ISO, baseline.sensitivity, 0.0001f)
        assertEquals(1.0f, baseline.exposureMultiplier, 0.0001f)
        assertEquals(0f, baseline.adaptiveExposureEv, 0.0001f)
        assertEquals(1.0f, photometricExposure(baseline.aperture, baseline.shutterSpeed, baseline.sensitivity), 0.0001f)

        // Disabled adaptive exposure ignores EV offset and holds 1.0 baseline.
        val disabled = FilamentRenderPolicy.resolveCameraExposure(
            adaptiveExposureEnabled = false,
            adaptiveExposureEv = -1.0f,
        )
        assertEquals(baseline, disabled)

        // Non-finite EV falls back to 1.0 baseline.
        val nonFinite = FilamentRenderPolicy.resolveCameraExposure(
            adaptiveExposureEnabled = true,
            adaptiveExposureEv = Float.NaN,
        )
        assertEquals(baseline, nonFinite)

        // Clamping to [AdaptiveExposure.MIN_EV, AdaptiveExposure.MAX_EV] = [-1.2, 1.0].
        val brightClamped = FilamentRenderPolicy.resolveCameraExposure(
            adaptiveExposureEnabled = true,
            adaptiveExposureEv = -5.0f,
        )
        assertEquals(-1.2f, brightClamped.adaptiveExposureEv, 0.0001f)
        assertEquals(
            Math.pow(2.0, -1.2).toFloat(),
            brightClamped.exposureMultiplier,
            0.0001f,
        )
        assertEquals(
            brightClamped.exposureMultiplier,
            photometricExposure(brightClamped.aperture, brightClamped.shutterSpeed, brightClamped.sensitivity),
            0.0001f,
        )

        val darkClamped = FilamentRenderPolicy.resolveCameraExposure(
            adaptiveExposureEnabled = true,
            adaptiveExposureEv = 4.0f,
        )
        assertEquals(1.0f, darkClamped.adaptiveExposureEv, 0.0001f)
        assertEquals(2.0f, darkClamped.exposureMultiplier, 0.0001f)
        assertEquals(200.0f, darkClamped.sensitivity, 0.0001f)
        assertEquals(
            2.0f,
            photometricExposure(darkClamped.aperture, darkClamped.shutterSpeed, darkClamped.sensitivity),
            0.0001f,
        )

        // DoF active: aperture stays fixed to dofApertureFStop across adaptive exposure ramps,
        // while sensitivity compensates aperture^2 so photometric exposure still equals 2^EV.
        val dofBaseline = FilamentRenderPolicy.resolveCameraExposure(
            adaptiveExposureEnabled = true,
            adaptiveExposureEv = 0f,
            dofEnabled = true,
            dofApertureFStop = 2.8f,
        )
        val dofDark = FilamentRenderPolicy.resolveCameraExposure(
            adaptiveExposureEnabled = true,
            adaptiveExposureEv = 1.0f,
            dofEnabled = true,
            dofApertureFStop = 2.8f,
        )
        val dofBright = FilamentRenderPolicy.resolveCameraExposure(
            adaptiveExposureEnabled = true,
            adaptiveExposureEv = -1.0f,
            dofEnabled = true,
            dofApertureFStop = 2.8f,
        )
        assertEquals(2.8f, dofBaseline.aperture, 0.0001f)
        assertEquals(2.8f, dofDark.aperture, 0.0001f)
        assertEquals(2.8f, dofBright.aperture, 0.0001f)
        assertEquals(1.0f, photometricExposure(dofBaseline.aperture, dofBaseline.shutterSpeed, dofBaseline.sensitivity), 0.0005f)
        assertEquals(2.0f, photometricExposure(dofDark.aperture, dofDark.shutterSpeed, dofDark.sensitivity), 0.0005f)
        assertEquals(0.5f, photometricExposure(dofBright.aperture, dofBright.shutterSpeed, dofBright.sensitivity), 0.0005f)

        // Update epsilon skips redundant JNI calls when steady and triggers on meaningful deltas.
        assertTrue(FilamentRenderPolicy.shouldUpdateCameraExposure(null, baseline))
        assertFalse(FilamentRenderPolicy.shouldUpdateCameraExposure(baseline, baseline))
        assertFalse(
            FilamentRenderPolicy.shouldUpdateCameraExposure(
                baseline,
                baseline.copy(sensitivity = baseline.sensitivity + 0.01f),
            ),
        )
        assertTrue(FilamentRenderPolicy.shouldUpdateCameraExposure(baseline, darkClamped))
        assertTrue(FilamentRenderPolicy.shouldUpdateCameraExposure(baseline, dofBaseline))
    }

    @Test
    fun `resolveViewQuality scales across LOW through ULTRA presets and steps down under battery or GPU load`() {
        val low = FilamentRenderPolicy.resolveViewQuality(presetLevel = 0, dynamicSkyIbl = false)
        assertEquals(FilamentAntiAliasing.FXAA, low.antiAliasing)
        assertEquals(FilamentDithering.TEMPORAL, low.dithering)
        assertFalse(low.msaaEnabled)
        assertEquals(1, low.msaaSampleCount)
        assertFalse(low.ssaoEnabled)
        assertFalse(low.ssrEnabled)
        assertEquals(FilamentShadowType.PCF, low.shadowType)

        val lowMid = FilamentRenderPolicy.resolveViewQuality(presetLevel = 1, dynamicSkyIbl = true)
        assertEquals(FilamentAntiAliasing.FXAA, lowMid.antiAliasing)
        assertEquals(FilamentDithering.TEMPORAL, lowMid.dithering)
        assertFalse(lowMid.msaaEnabled)
        assertTrue(lowMid.ssaoEnabled)
        assertEquals(FilamentQualityLevel.LOW, lowMid.ssaoQuality)
        assertEquals(0.5f, lowMid.ssaoResolution, 0.001f)
        assertFalse(lowMid.ssrEnabled)
        assertEquals(FilamentShadowType.PCF, lowMid.shadowType)

        val mid = FilamentRenderPolicy.resolveViewQuality(presetLevel = 2, dynamicSkyIbl = true)
        assertFalse(mid.msaaEnabled)
        assertTrue(mid.ssaoEnabled)
        assertEquals(FilamentQualityLevel.MEDIUM, mid.ssaoQuality)
        assertFalse(mid.ssrEnabled)
        assertEquals(FilamentShadowType.PCF, mid.shadowType)

        val midHigh = FilamentRenderPolicy.resolveViewQuality(presetLevel = 3, dynamicSkyIbl = true)
        assertTrue(midHigh.msaaEnabled)
        assertEquals(2, midHigh.msaaSampleCount)
        assertTrue(midHigh.ssaoEnabled)
        assertEquals(FilamentQualityLevel.MEDIUM, midHigh.ssaoQuality)
        assertFalse(midHigh.ssrEnabled)
        assertEquals(FilamentShadowType.DPCF, midHigh.shadowType)

        val high = FilamentRenderPolicy.resolveViewQuality(presetLevel = 4, dynamicSkyIbl = true)
        assertTrue(high.msaaEnabled)
        assertEquals(2, high.msaaSampleCount)
        assertTrue(high.ssaoEnabled)
        assertEquals(FilamentQualityLevel.HIGH, high.ssaoQuality)
        assertEquals(1.0f, high.ssaoResolution, 0.001f)
        assertTrue(high.ssrEnabled)
        assertEquals(FilamentShadowType.DPCF, high.shadowType)

        val highUltra = FilamentRenderPolicy.resolveViewQuality(presetLevel = 5, dynamicSkyIbl = true)
        assertTrue(highUltra.msaaEnabled)
        assertEquals(4, highUltra.msaaSampleCount)
        assertTrue(highUltra.ssaoEnabled)
        assertEquals(FilamentQualityLevel.HIGH, highUltra.ssaoQuality)
        assertTrue(highUltra.ssrEnabled)
        assertEquals(FilamentShadowType.DPCF, highUltra.shadowType)

        val ultra = FilamentRenderPolicy.resolveViewQuality(presetLevel = 6, dynamicSkyIbl = true)
        assertTrue(ultra.msaaEnabled)
        assertEquals(4, ultra.msaaSampleCount)
        assertTrue(ultra.ssaoEnabled)
        assertEquals(FilamentQualityLevel.ULTRA, ultra.ssaoQuality)
        assertEquals(1.0f, ultra.ssaoResolution, 0.001f)
        assertTrue(ultra.ssrEnabled)
        assertEquals(FilamentShadowType.PCSS, ultra.shadowType)

        // SSR stays off when Dynamic Sky IBL is disabled.
        val ultraNoIbl = FilamentRenderPolicy.resolveViewQuality(presetLevel = 6, dynamicSkyIbl = false)
        assertFalse(ultraNoIbl.ssrEnabled)

        // Battery saver, GPU overload, and thermal throttling all disable MSAA/SSAO/SSR and step PCSS down to PCF.
        val throttledCases = listOf(
            FilamentRenderPolicy.resolveViewQuality(presetLevel = 6, dynamicSkyIbl = true, batterySaver = true),
            FilamentRenderPolicy.resolveViewQuality(presetLevel = 6, dynamicSkyIbl = true, gpuOverloaded = true),
            FilamentRenderPolicy.resolveViewQuality(presetLevel = 6, dynamicSkyIbl = true, thermalThrottling = true),
        )
        for (plan in throttledCases) {
            assertEquals(FilamentAntiAliasing.FXAA, plan.antiAliasing)
            assertEquals(FilamentDithering.TEMPORAL, plan.dithering)
            assertFalse(plan.msaaEnabled)
            assertEquals(1, plan.msaaSampleCount)
            assertFalse(plan.ssaoEnabled)
            assertFalse(plan.ssrEnabled)
            assertEquals(FilamentShadowType.PCF, plan.shadowType)
        }
    }

    @Test
    fun `god rays, sky aurora, and dynamic resolution respect bounds and diagnostic filter overrides`() {
        val cappedRays = FilamentRenderPolicy.resolveGodRaysStrength(
            rawStrength = 1.0f,
            showSky = true,
            filter = RenderDebugFilter(),
        )
        assertTrue(cappedRays > 0f)
        assertTrue(cappedRays <= FilamentRenderPolicy.MAX_FILAMENT_GOD_RAYS_STRENGTH + 1e-5f)

        assertEquals(
            0f,
            FilamentRenderPolicy.resolveGodRaysStrength(
                rawStrength = 0.8f,
                showSky = true,
                filter = RenderDebugFilter(showGodRays = false),
            ),
            0.0001f,
        )
        assertEquals(
            0f,
            FilamentRenderPolicy.resolveGodRaysStrength(
                rawStrength = Float.NaN,
                showSky = true,
                filter = RenderDebugFilter(),
            ),
            0.0001f,
        )
        assertEquals(
            0f,
            FilamentRenderPolicy.resolveSkyAuroraStrength(
                rawStrength = 0.75f,
                showSky = true,
                filter = RenderDebugFilter(showSkyAurora = false),
            ),
            0.0001f,
        )
        assertEquals(
            0f,
            FilamentRenderPolicy.resolveSkyAuroraStrength(
                rawStrength = 0.75f,
                showSky = true,
                filter = RenderDebugFilter(isolatedLocalId = 42L),
            ),
            0.0001f,
        )
        assertEquals(
            0f,
            FilamentRenderPolicy.resolveGodRaysStrength(
                rawStrength = 1.0f,
                showSky = true,
                filter = RenderDebugFilter(),
                capOptionalPostFx = true,
            ),
            0.0001f,
        )
        assertEquals(
            0f,
            FilamentRenderPolicy.resolveSkyAuroraStrength(
                rawStrength = 0.75f,
                showSky = true,
                filter = RenderDebugFilter(),
                capOptionalPostFx = true,
            ),
            0.0001f,
        )
        assertEquals(
            0.75f,
            FilamentRenderPolicy.resolveSkyAuroraStrength(
                rawStrength = 0.75f,
                showSky = true,
                filter = RenderDebugFilter(),
                capOptionalPostFx = false,
            ),
            0.0001f,
        )

        assertTrue(FilamentRenderPolicy.resolveDynamicResolutionEnabled(userEnabled = true, filter = RenderDebugFilter()))
        assertFalse(
            FilamentRenderPolicy.resolveDynamicResolutionEnabled(
                userEnabled = true,
                filter = RenderDebugFilter(enableDynamicResolution = false),
            ),
        )
    }

    @Test
    fun `render debug filter reports active overrides for every Filament pass toggle`() {
        assertFalse(RenderDebugFilter().hasActiveOverrides)
        assertTrue(RenderDebugFilter(showCloudsAndStars = false).hasActiveOverrides)
        assertTrue(RenderDebugFilter(showSkyAurora = false).hasActiveOverrides)
        assertTrue(RenderDebugFilter(showGodRays = false).hasActiveOverrides)
        assertTrue(RenderDebugFilter(showFilamentBloom = false).hasActiveOverrides)
        assertTrue(RenderDebugFilter(showFilamentViewFog = true).hasActiveOverrides)
        assertTrue(RenderDebugFilter(enableDynamicResolution = false).hasActiveOverrides)
    }

    @Test
    fun `diagnostics markdown includes render pipeline telemetry section`() {
        val snap = SceneDiagnosticsSnapshot(
            timestampMs = 1_700_000_000_000L,
            regionName = "Filament Test",
            cameraEye = Vec3(128f, 128f, 25f),
            cameraLookAt = Vec3(128f, 132f, 25f),
            cameraMode = "Orbit",
            fovDegrees = 60f,
            drawDistanceMeters = 128f,
            waterHeight = 20f,
            filter = RenderDebugFilter(),
            drawnCount = 12,
            inSightTotalCount = 12,
            regionObjectCount = 12,
            avatarsCount = 1,
            attachmentsCount = 0,
            particlesCount = 0,
            lightsCount = 1,
            skyEnabled = true,
            cloudsActive = true,
            starsActive = false,
            terrainActive = true,
            waterActive = true,
            materialStatuses = emptyList(),
            objects = emptyList(),
            pipelineTelemetry = RenderPipelineTelemetry(
                backendLabel = "Filament (OpenGL ES)",
                postProcessingEnabled = true,
                toneMapping = "LINEAR",
                bloomEnabled = true,
                bloomStrength = 0.19f,
                bloomLevels = 3,
                bloomHighlightClamp = 4.0f,
                viewFogEnabled = false,
                viewFogIblColor = false,
                dynamicResolutionEnabled = true,
                maxRenderScalePercent = 100,
                auroraSkyActive = false,
                godRaysActive = true,
                godRaysStrength = 0.15f,
                refractionPassActive = false,
                shaderVariantsWarmed = 5,
                shaderVariantsScheduled = 8,
            ),
        )
        val md = SceneDiagnosticsFormatter.toMarkdown(snap)
        assertTrue(md.contains("## Render Pipeline & Post-Processing Telemetry"))
        assertTrue(md.contains("Filament (OpenGL ES)"))
        assertTrue(md.contains("highlightClamp=`4.00`"))
        assertTrue(md.contains("**Filament View Fog:** enabled=`false`, iblColor=`false`"))
        assertTrue(md.contains("**Shader Variant Warmup:** warmed=`5/8`"))
    }

    @Test
    fun `render priorities and dome radii follow strict back-to-front depth order`() {
        assertTrue(FilamentRenderPolicy.PRIORITY_SKY < FilamentRenderPolicy.PRIORITY_STARS_AND_AURORA)
        assertTrue(FilamentRenderPolicy.PRIORITY_STARS_AND_AURORA < FilamentRenderPolicy.PRIORITY_CLOUDS)
        assertTrue(FilamentRenderPolicy.PRIORITY_CLOUDS < FilamentRenderPolicy.PRIORITY_OPAQUE_WORLD)
        assertTrue(FilamentRenderPolicy.PRIORITY_OPAQUE_WORLD < FilamentRenderPolicy.PRIORITY_WATER)
        assertTrue(FilamentRenderPolicy.PRIORITY_WATER < FilamentRenderPolicy.PRIORITY_TRANSPARENT_AND_PARTICLES)
        assertTrue(FilamentRenderPolicy.PRIORITY_TRANSPARENT_AND_PARTICLES < FilamentRenderPolicy.PRIORITY_GOD_RAYS)
        assertTrue(FilamentRenderPolicy.PRIORITY_GOD_RAYS <= 7)

        assertTrue(FilamentRenderPolicy.GOD_RAYS_DOME_RADIUS_METERS < FilamentRenderPolicy.CLOUDS_DOME_RADIUS_METERS)
        assertTrue(FilamentRenderPolicy.CLOUDS_DOME_RADIUS_METERS < FilamentRenderPolicy.STARS_AURORA_DOME_RADIUS_METERS)
        assertTrue(FilamentRenderPolicy.STARS_AURORA_DOME_RADIUS_METERS < FilamentRenderPolicy.SKY_DOME_RADIUS_METERS)
        assertTrue(FilamentRenderPolicy.SKY_DOME_RADIUS_METERS < 1100f)
    }

    @Test
    fun `refraction pass gating skips off-screen, low-preset, underwater, battery-saver, and overloaded frames`() {
        // Normal waterfront view on Mid preset -> run refraction.
        assertTrue(
            FilamentRenderPolicy.shouldRunRefractionPass(
                showWater = true,
                isolatedObject = false,
                isUnderwater = false,
                hasWaterPrims = false,
                cameraZ = 25f,
                regionWaterHeight = 20f,
                cameraForwardZ = -0.1f,
                shadowDetail = 1,
                batterySaver = false,
                gpuOverloaded = false,
            ),
        )
        // GPU overloaded -> skip refraction pass to recover FPS.
        assertFalse(
            FilamentRenderPolicy.shouldRunRefractionPass(
                showWater = true,
                isolatedObject = false,
                isUnderwater = false,
                hasWaterPrims = true,
                cameraZ = 25f,
                regionWaterHeight = 20f,
                cameraForwardZ = -0.2f,
                shadowDetail = 2,
                batterySaver = false,
                gpuOverloaded = true,
            ),
        )
        // Battery saver -> skip refraction pass.
        assertFalse(
            FilamentRenderPolicy.shouldRunRefractionPass(
                showWater = true,
                isolatedObject = false,
                isUnderwater = false,
                hasWaterPrims = false,
                cameraZ = 25f,
                regionWaterHeight = 20f,
                cameraForwardZ = -0.2f,
                shadowDetail = 2,
                batterySaver = true,
                gpuOverloaded = false,
            ),
        )
        // Underwater -> underwater.mat does not sample uRefractionMap.
        assertFalse(
            FilamentRenderPolicy.shouldRunRefractionPass(
                showWater = true,
                isolatedObject = false,
                isUnderwater = true,
                hasWaterPrims = false,
                cameraZ = 15f,
                regionWaterHeight = 20f,
                cameraForwardZ = 0f,
                shadowDetail = 2,
                batterySaver = false,
                gpuOverloaded = false,
            ),
        )
        // Low preset (shadowDetail == 0) always uses analytic water, even with custom water prims.
        assertFalse(
            FilamentRenderPolicy.shouldRunRefractionPass(
                showWater = true,
                isolatedObject = false,
                isUnderwater = false,
                hasWaterPrims = false,
                cameraZ = 25f,
                regionWaterHeight = 20f,
                cameraForwardZ = -0.2f,
                shadowDetail = 0,
                batterySaver = false,
                gpuOverloaded = false,
            ),
        )
        assertFalse(
            FilamentRenderPolicy.shouldRunRefractionPass(
                showWater = true,
                isolatedObject = false,
                isUnderwater = false,
                hasWaterPrims = true,
                cameraZ = 500f,
                regionWaterHeight = 20f,
                cameraForwardZ = -0.2f,
                shadowDetail = 0,
                batterySaver = false,
                gpuOverloaded = false,
            ),
        )
        // Mid+ preset (shadowDetail >= 1) with water prims still permits refraction at altitude.
        assertTrue(
            FilamentRenderPolicy.shouldRunRefractionPass(
                showWater = true,
                isolatedObject = false,
                isUnderwater = false,
                hasWaterPrims = true,
                cameraZ = 500f,
                regionWaterHeight = 20f,
                cameraForwardZ = -0.2f,
                shadowDetail = 1,
                batterySaver = false,
                gpuOverloaded = false,
            ),
        )
        // High skybox (> 180m above water) with no water prims -> skip refraction pass.
        assertFalse(
            FilamentRenderPolicy.shouldRunRefractionPass(
                showWater = true,
                isolatedObject = false,
                isUnderwater = false,
                hasWaterPrims = false,
                cameraZ = 300f,
                regionWaterHeight = 20f,
                cameraForwardZ = -0.5f,
                shadowDetail = 3,
                batterySaver = false,
                gpuOverloaded = false,
            ),
        )
        // 80m above water looking upward -> skip; looking down -> keep.
        assertFalse(
            FilamentRenderPolicy.shouldRunRefractionPass(
                showWater = true,
                isolatedObject = false,
                isUnderwater = false,
                hasWaterPrims = false,
                cameraZ = 100f,
                regionWaterHeight = 20f,
                cameraForwardZ = 0.3f,
                shadowDetail = 2,
                batterySaver = false,
                gpuOverloaded = false,
            ),
        )
        assertTrue(
            FilamentRenderPolicy.shouldRunRefractionPass(
                showWater = true,
                isolatedObject = false,
                isUnderwater = false,
                hasWaterPrims = false,
                cameraZ = 100f,
                regionWaterHeight = 20f,
                cameraForwardZ = -0.3f,
                shadowDetail = 2,
                batterySaver = false,
                gpuOverloaded = false,
            ),
        )
    }

    @Test
    fun `shared power-and-load policy disables optional post-FX, refraction, view upgrades, and IBL rebuilds under any guard`() {
        val normal: FilamentPowerLoadPolicy = FilamentRenderPolicy.resolvePowerLoadPolicy()
        assertFalse(normal.isConstrained)
        assertTrue(normal.allowOptionalPostFx)
        assertTrue(normal.allowWaterRefraction)
        assertTrue(normal.allowDynamicIblRebuilds)
        assertTrue(normal.allowHighViewQuality)

        val settings = AuroraRenderSettings(bloomStrength = 0.8f)
        val frame = sampleAuroraFrame(bloomStrength = 0.8f)

        val normalPost = FilamentRenderPolicy.resolvePostProcess(
            glowOn = true,
            auroraSettings = settings,
            auroraFrame = frame,
            powerPolicy = normal,
        )
        assertTrue(normalPost.bloomEnabled)
        assertTrue(
            FilamentRenderPolicy.resolveViewQuality(
                presetLevel = 6,
                dynamicSkyIbl = true,
                powerPolicy = normal,
            ).ssaoEnabled,
        )
        assertTrue(
            FilamentRenderPolicy.shouldRunRefractionPass(
                showWater = true,
                isolatedObject = false,
                isUnderwater = false,
                hasWaterPrims = true,
                cameraZ = 25f,
                regionWaterHeight = 20f,
                cameraForwardZ = -0.2f,
                shadowDetail = 2,
                batterySaver = false,
                gpuOverloaded = false,
                powerPolicy = normal,
            ),
        )
        assertFalse(FilamentRenderPolicy.shouldReleaseRefractionTarget(shadowDetail = 2, powerPolicy = normal))
        assertTrue(FilamentRenderPolicy.shouldReleaseRefractionTarget(shadowDetail = 0, powerPolicy = normal))

        val constrainedPolicies = listOf(
            FilamentRenderPolicy.resolvePowerLoadPolicy(batterySaverEnabled = true),
            FilamentRenderPolicy.resolvePowerLoadPolicy(gpuOverloaded = true),
            FilamentRenderPolicy.resolvePowerLoadPolicy(thermalThrottling = true),
            FilamentRenderPolicy.resolvePowerLoadPolicy(conserveMode = true),
        )
        for (policy in constrainedPolicies) {
            assertTrue(policy.isConstrained)
            assertFalse(policy.allowOptionalPostFx)
            assertFalse(policy.allowWaterRefraction)
            assertFalse(policy.allowDynamicIblRebuilds)
            assertFalse(policy.allowHighViewQuality)

            val post = FilamentRenderPolicy.resolvePostProcess(
                glowOn = true,
                auroraSettings = settings,
                auroraFrame = frame,
                powerPolicy = policy,
            )
            assertFalse("Bloom must disable under $policy", post.bloomEnabled)
            assertEquals(0f, post.bloomStrength, 1e-5f)

            val viewQuality = FilamentRenderPolicy.resolveViewQuality(
                presetLevel = 6,
                dynamicSkyIbl = true,
                powerPolicy = policy,
            )
            assertFalse("MSAA must disable under $policy", viewQuality.msaaEnabled)
            assertFalse("SSAO must disable under $policy", viewQuality.ssaoEnabled)
            assertFalse("SSR must disable under $policy", viewQuality.ssrEnabled)
            assertEquals(FilamentShadowType.PCF, viewQuality.shadowType)

            assertFalse(
                "Refraction pass must disable under $policy",
                FilamentRenderPolicy.shouldRunRefractionPass(
                    showWater = true,
                    isolatedObject = false,
                    isUnderwater = false,
                    hasWaterPrims = true,
                    cameraZ = 25f,
                    regionWaterHeight = 20f,
                    cameraForwardZ = -0.2f,
                    shadowDetail = 3,
                    batterySaver = false,
                    gpuOverloaded = false,
                    powerPolicy = policy,
                ),
            )
            assertTrue(
                "Inactive refraction target should release under $policy",
                FilamentRenderPolicy.shouldReleaseRefractionTarget(shadowDetail = 3, powerPolicy = policy),
            )
        }
    }

    @Test
    fun `isWaterVisibleInFrustum culls skybox, elevated club, and upward pitch poses`() {
        val aspect = 16f / 9f
        val fov = 60f
        val waterHeight = 20f

        // Skybox at z = 1000 m looking horizontally (and even straight down) with drawDistance = 128 m.
        val skyboxHorizontal = CameraPose(
            eye = Vec3(128f, 128f, 1000f),
            center = Vec3(138f, 128f, 1000f),
            fovYDegrees = fov,
        )
        assertFalse(
            "Skybox horizontal view at z=1000m must cull z=20m region water",
            FilamentRenderPolicy.isWaterVisibleInFrustum(
                pose = skyboxHorizontal,
                aspect = aspect,
                fovDegrees = fov,
                drawDistanceMeters = 128f,
                waterHeight = waterHeight,
            ),
        )
        val skyboxDownward = CameraPose(
            eye = Vec3(128f, 128f, 1000f),
            center = Vec3(128f, 129f, 990f),
            fovYDegrees = fov,
        )
        assertFalse(
            "Skybox downward view at z=1000m with drawDistance=128m must cull z=20m region water",
            FilamentRenderPolicy.isWaterVisibleInFrustum(
                pose = skyboxDownward,
                aspect = aspect,
                fovDegrees = fov,
                drawDistanceMeters = 128f,
                waterHeight = waterHeight,
            ),
        )

        // Elevated club at z = 80 m, horizontal view, drawDistance = 64 m (bottom frustum edge reaches z ~= 43 m > 20 m).
        val elevatedClub = CameraPose(
            eye = Vec3(128f, 128f, 80f),
            center = Vec3(138f, 128f, 80f),
            fovYDegrees = fov,
        )
        assertFalse(
            "Elevated club horizontal view at z=80m with drawDistance=64m must cull z=20m water",
            FilamentRenderPolicy.isWaterVisibleInFrustum(
                pose = elevatedClub,
                aspect = aspect,
                fovDegrees = fov,
                drawDistanceMeters = 64f,
                waterHeight = waterHeight,
            ),
        )

        // Upward pitch pose above water (z = 30 m pitched +45° up, bottom frustum ray is +15° above horizontal).
        val upwardPitch = CameraPose(
            eye = Vec3(128f, 128f, 30f),
            center = Vec3(138f, 128f, 40f),
            fovYDegrees = fov,
        )
        assertFalse(
            "Upward pitch pose above water must cull region water below frustum",
            FilamentRenderPolicy.isWaterVisibleInFrustum(
                pose = upwardPitch,
                aspect = aspect,
                fovDegrees = fov,
                drawDistanceMeters = 128f,
                waterHeight = waterHeight,
            ),
        )
    }

    @Test
    fun `isWaterVisibleInFrustum keeps shoreline downward, underwater, and visible elevated water prim views`() {
        val aspect = 16f / 9f
        val fov = 60f
        val waterHeight = 20f

        // Shoreline downward view looking toward region water.
        val shorelineDown = CameraPose(
            eye = Vec3(128f, 128f, 28f),
            center = Vec3(144f, 128f, 20f),
            fovYDegrees = fov,
        )
        assertTrue(
            "Shoreline downward view must keep water visible",
            FilamentRenderPolicy.isWaterVisibleInFrustum(
                pose = shorelineDown,
                aspect = aspect,
                fovDegrees = fov,
                drawDistanceMeters = 128f,
                waterHeight = waterHeight,
            ),
        )

        // Underwater and surface-skimming views (eye.z <= waterHeight + 1.0f) always stay visible even looking up.
        val underwaterUp = CameraPose(
            eye = Vec3(128f, 128f, 17f),
            center = Vec3(128f, 129f, 27f),
            fovYDegrees = fov,
        )
        assertTrue(
            "Underwater upward view must always treat water as visible",
            FilamentRenderPolicy.isWaterVisibleInFrustum(
                pose = underwaterUp,
                aspect = aspect,
                fovDegrees = fov,
                drawDistanceMeters = 128f,
                waterHeight = waterHeight,
            ),
        )
        val surfaceGuardUp = CameraPose(
            eye = Vec3(128f, 128f, 20.8f),
            center = Vec3(128f, 129f, 30.8f),
            fovYDegrees = fov,
        )
        assertTrue(
            "Eye within 1.0m above water surface must treat water as visible",
            FilamentRenderPolicy.isWaterVisibleInFrustum(
                pose = surfaceGuardUp,
                aspect = aspect,
                fovDegrees = fov,
                drawDistanceMeters = 128f,
                waterHeight = waterHeight,
            ),
        )

        // Skybox at z = 1000 m with an elevated water prim pool directly ahead vs behind.
        val skyboxPose = CameraPose(
            eye = Vec3(100f, 128f, 1000f),
            center = Vec3(120f, 128f, 1000f),
            fovYDegrees = fov,
        )
        val visiblePool = listOf(
            WaterAabb(minX = 115f, minY = 122f, minZ = 998f, maxX = 135f, maxY = 134f, maxZ = 1000.5f),
        )
        assertTrue(
            "Elevated water prim inside frustum must keep water visible in skybox",
            FilamentRenderPolicy.isWaterVisibleInFrustum(
                pose = skyboxPose,
                aspect = aspect,
                fovDegrees = fov,
                drawDistanceMeters = 128f,
                waterHeight = waterHeight,
                waterPrimBounds = visiblePool,
            ),
        )
        val behindPool = listOf(
            WaterAabb(minX = 40f, minY = 122f, minZ = 998f, maxX = 60f, maxY = 134f, maxZ = 1000.5f),
        )
        assertFalse(
            "Elevated water prim behind camera must be culled in skybox",
            FilamentRenderPolicy.isWaterVisibleInFrustum(
                pose = skyboxPose,
                aspect = aspect,
                fovDegrees = fov,
                drawDistanceMeters = 128f,
                waterHeight = waterHeight,
                waterPrimBounds = behindPool,
            ),
        )

        // Eye inside a water prim volume at skybox altitude always stays visible even looking straight up.
        val skyboxStraightUp = CameraPose(
            eye = Vec3(100f, 128f, 1000f),
            center = Vec3(100f, 129f, 1020f),
            fovYDegrees = fov,
        )
        assertTrue(
            "Eye inside any water prim volume must always treat water as visible",
            FilamentRenderPolicy.isWaterVisibleInFrustum(
                pose = skyboxStraightUp,
                aspect = aspect,
                fovDegrees = fov,
                drawDistanceMeters = 128f,
                waterHeight = waterHeight,
                waterPrimBounds = behindPool,
                eyeInsideWaterPrim = true,
            ),
        )
    }

    @Test
    fun `tiered CSM cascades and split selection scale with preset and shed load under GPU pressure`() {
        assertEquals(0, FilamentRenderPolicy.resolveSunCascadeCount(shadowDetail = 0))
        assertEquals(2, FilamentRenderPolicy.resolveSunCascadeCount(shadowDetail = 1))
        assertEquals(3, FilamentRenderPolicy.resolveSunCascadeCount(shadowDetail = 2))
        assertEquals(4, FilamentRenderPolicy.resolveSunCascadeCount(shadowDetail = 3))

        assertEquals(1, FilamentRenderPolicy.resolveSunCascadeCount(shadowDetail = 1, gpuOverloaded = true))
        assertEquals(2, FilamentRenderPolicy.resolveSunCascadeCount(shadowDetail = 2, gpuOverloaded = true))
        assertEquals(2, FilamentRenderPolicy.resolveSunCascadeCount(shadowDetail = 3, batterySaver = true))
        assertEquals(3, FilamentRenderPolicy.resolveSunCascadeCount(shadowDetail = 3, cascadeReduction = 1))
        assertEquals(2, FilamentRenderPolicy.resolveSunCascadeCount(shadowDetail = 3, cascadeReduction = 2))
        assertEquals(1, FilamentRenderPolicy.resolveSunCascadeCount(shadowDetail = 2, cascadeReduction = 2))
        assertEquals(1, FilamentRenderPolicy.resolveSunCascadeCount(shadowDetail = 1, cascadeReduction = 2))
        assertEquals(0, FilamentRenderPolicy.resolveSunCascadeCount(shadowDetail = 0, cascadeReduction = 2))

        assertEquals(1024, FilamentRenderPolicy.resolveShadowMapMaxSize(shadowDetail = 1))
        assertEquals(1536, FilamentRenderPolicy.resolveShadowMapMaxSize(shadowDetail = 2))
        assertEquals(2048, FilamentRenderPolicy.resolveShadowMapMaxSize(shadowDetail = 3))
        assertEquals(1024, FilamentRenderPolicy.resolveShadowMapMaxSize(shadowDetail = 3, gpuOverloaded = true))

        val fullSplits = floatArrayOf(0.06f, 0.22f, 0.54f)
        for (c in 1..4) {
            val splits = FilamentRenderPolicy.selectCascadeSplitPositions(fullSplits, c)
            assertEquals(
                "Filament ShadowOptions.setCascadeSplitPositions requires length 3 for cascades=$c",
                FilamentRenderPolicy.FILAMENT_CASCADE_SPLIT_ARRAY_LENGTH,
                splits.size,
            )
            assertTrue("Splits must be strictly increasing in (0, 1) for cascades=$c", splits[0] in 0.01f..0.98f && splits[0] < splits[1] && splits[1] < splits[2] && splits[2] < 1f)
        }
        val two = FilamentRenderPolicy.selectCascadeSplitPositions(fullSplits, 2)
        assertEquals(0.22f, two[0], 0.0001f)
        val three = FilamentRenderPolicy.selectCascadeSplitPositions(fullSplits, 3)
        assertEquals(0.06f, three[0], 0.0001f)
        assertEquals(0.54f, three[1], 0.0001f)
        val four = FilamentRenderPolicy.selectCascadeSplitPositions(fullSplits, 4)
        assertEquals(0.06f, four[0], 0.0001f)
        assertEquals(0.22f, four[1], 0.0001f)
        assertEquals(0.54f, four[2], 0.0001f)

        val degenerate = FilamentRenderPolicy.selectCascadeSplitPositions(floatArrayOf(Float.NaN, 5f, -1f), 3)
        assertEquals(3, degenerate.size)
        assertTrue(degenerate[0] < degenerate[1] && degenerate[1] < degenerate[2] && degenerate[2] < 1f)
    }

    @Test
    fun `scene sync throttles dense version churn while honoring forceSync and load backoff`() {
        assertTrue(
            FilamentRenderPolicy.shouldRunSceneSync(
                nowMs = 100L,
                lastSyncMs = 95L,
                sceneVersionChanged = false,
                forceSync = true,
                gpuOverloaded = true,
                batterySaver = true,
            ),
        )
        assertFalse(
            FilamentRenderPolicy.shouldRunSceneSync(
                nowMs = 1_040L,
                lastSyncMs = 1_000L,
                sceneVersionChanged = true,
                forceSync = false,
                gpuOverloaded = false,
                batterySaver = false,
            ),
        )
        assertTrue(
            FilamentRenderPolicy.shouldRunSceneSync(
                nowMs = 1_090L,
                lastSyncMs = 1_000L,
                sceneVersionChanged = true,
                forceSync = false,
                gpuOverloaded = false,
                batterySaver = false,
            ),
        )
        assertFalse(
            FilamentRenderPolicy.shouldRunSceneSync(
                nowMs = 1_120L,
                lastSyncMs = 1_000L,
                sceneVersionChanged = true,
                forceSync = false,
                gpuOverloaded = true,
                batterySaver = false,
            ),
        )
        assertTrue(
            FilamentRenderPolicy.shouldRunSceneSync(
                nowMs = 1_200L,
                lastSyncMs = 1_000L,
                sceneVersionChanged = true,
                forceSync = false,
                gpuOverloaded = true,
                batterySaver = false,
            ),
        )
    }

    @Test
    fun `particle policies suppress downloading placeholder squares, clamp scale, and softly fade near camera`() {
        assertFalse(
            "Downloading particle texture must not draw solid white squares",
            FilamentRenderPolicy.shouldRenderParticleBatch(hasRequestedTexture = true, textureResident = false),
        )
        assertTrue(
            FilamentRenderPolicy.shouldRenderParticleBatch(hasRequestedTexture = true, textureResident = true),
        )
        assertTrue(
            "Intentionally untextured particle emitter may draw",
            FilamentRenderPolicy.shouldRenderParticleBatch(hasRequestedTexture = false, textureResident = false),
        )

        assertEquals(FilamentRenderPolicy.MIN_PARTICLE_SIZE_METERS, FilamentRenderPolicy.sanitizeParticleScale(-5f), 1e-5f)
        assertEquals(FilamentRenderPolicy.MIN_PARTICLE_SIZE_METERS, FilamentRenderPolicy.sanitizeParticleScale(Float.NaN), 1e-5f)
        assertEquals(FilamentRenderPolicy.MAX_PARTICLE_SIZE_METERS, FilamentRenderPolicy.sanitizeParticleScale(25f), 1e-5f)
        assertEquals(1.25f, FilamentRenderPolicy.sanitizeParticleScale(1.25f), 1e-5f)

        assertEquals(0f, FilamentRenderPolicy.particleNearCameraAlphaFactor(0.1f), 1e-5f)
        assertEquals(0f, FilamentRenderPolicy.particleNearCameraAlphaFactor(0.35f), 1e-5f)
        val mid = FilamentRenderPolicy.particleNearCameraAlphaFactor(0.75f)
        assertTrue("Mid near-camera fade should be strictly between 0 and 1, got $mid", mid in 0.2f..0.8f)
        assertEquals(1f, FilamentRenderPolicy.particleNearCameraAlphaFactor(1.15f), 1e-5f)
        assertEquals(1f, FilamentRenderPolicy.particleNearCameraAlphaFactor(10f), 1e-5f)
    }

    @Test
    fun `refraction pass throttling skips redundant stationary draws and cuts steady-motion draws by at least half`() {
        val basePose = CameraPose(
            eye = Vec3(128f, 128f, 25f),
            center = Vec3(138f, 128f, 23f),
            fovYDegrees = 60f,
        )

        // Initial invalid target or inactive previous frame must redraw immediately.
        assertTrue(
            FilamentRenderPolicy.shouldRedrawRefractionPass(
                hasValidTarget = false,
                wasActivePreviousFrame = true,
                framesSinceLastRedraw = 0,
                previousPose = basePose,
                currentPose = basePose,
                moderateLoad = false,
            ),
        )
        assertTrue(
            FilamentRenderPolicy.shouldRedrawRefractionPass(
                hasValidTarget = true,
                wasActivePreviousFrame = false,
                framesSinceLastRedraw = 0,
                previousPose = basePose,
                currentPose = basePose,
                moderateLoad = false,
            ),
        )

        // Stationary camera skips redundant offscreen redraws until periodic stale refresh.
        var stationaryRedraws = 0
        var sinceRedraw = 0
        for (frame in 0 until 24) {
            val redraw = FilamentRenderPolicy.shouldRedrawRefractionPass(
                hasValidTarget = true,
                wasActivePreviousFrame = true,
                framesSinceLastRedraw = sinceRedraw,
                previousPose = basePose,
                currentPose = basePose,
                moderateLoad = false,
            )
            if (redraw) {
                stationaryRedraws++
                sinceRedraw = 0
            } else {
                sinceRedraw++
            }
        }
        assertTrue(
            "Stationary camera should redraw at most twice in 24 frames, got $stationaryRedraws",
            stationaryRedraws <= 2,
        )

        // Steady camera motion (0.25m/frame) cuts offscreen draw frequency by at least half.
        var steadyNormalRedraws = 0
        var lastPose = basePose
        sinceRedraw = 0
        for (frame in 1..20) {
            val pose = CameraPose(
                eye = Vec3(128f + frame * 0.25f, 128f, 25f),
                center = Vec3(138f + frame * 0.25f, 128f, 23f),
                fovYDegrees = 60f,
            )
            val redraw = FilamentRenderPolicy.shouldRedrawRefractionPass(
                hasValidTarget = true,
                wasActivePreviousFrame = true,
                framesSinceLastRedraw = sinceRedraw,
                previousPose = lastPose,
                currentPose = pose,
                moderateLoad = false,
            )
            if (redraw) {
                steadyNormalRedraws++
                lastPose = pose
                sinceRedraw = 0
            } else {
                sinceRedraw++
            }
        }
        assertTrue(
            "Steady camera motion must cut refraction redraws by at least half (<= 10/20), got $steadyNormalRedraws",
            steadyNormalRedraws in 1..10,
        )

        // Moderate load throttles even further (cadence 3 -> <= 7/20).
        var steadyModerateRedraws = 0
        lastPose = basePose
        sinceRedraw = 0
        for (frame in 1..20) {
            val pose = CameraPose(
                eye = Vec3(128f + frame * 0.25f, 128f, 25f),
                center = Vec3(138f + frame * 0.25f, 128f, 23f),
                fovYDegrees = 60f,
            )
            val redraw = FilamentRenderPolicy.shouldRedrawRefractionPass(
                hasValidTarget = true,
                wasActivePreviousFrame = true,
                framesSinceLastRedraw = sinceRedraw,
                previousPose = lastPose,
                currentPose = pose,
                moderateLoad = true,
            )
            if (redraw) {
                steadyModerateRedraws++
                lastPose = pose
                sinceRedraw = 0
            } else {
                sinceRedraw++
            }
        }
        assertTrue(
            "Moderate load must further reduce refraction redraws (<= 7/20), got $steadyModerateRedraws",
            steadyModerateRedraws in 1..7,
        )

        // Large camera snap or water visibility change bypasses cadence throttling.
        val snappedPose = CameraPose(
            eye = Vec3(135f, 128f, 25f),
            center = Vec3(145f, 128f, 23f),
            fovYDegrees = 60f,
        )
        assertTrue(
            FilamentRenderPolicy.shouldRedrawRefractionPass(
                hasValidTarget = true,
                wasActivePreviousFrame = true,
                framesSinceLastRedraw = 0,
                previousPose = basePose,
                currentPose = snappedPose,
                moderateLoad = true,
            ),
        )
        assertTrue(
            FilamentRenderPolicy.shouldRedrawRefractionPass(
                hasValidTarget = true,
                wasActivePreviousFrame = true,
                framesSinceLastRedraw = 0,
                previousPose = basePose,
                currentPose = basePose,
                moderateLoad = true,
                waterVisibilityChanged = true,
            ),
        )
    }

    private fun sampleProjector(
        localId: Long = 100L,
        origin: Vec3 = Vec3(10f, 20f, 5f),
        axis: Vec3 = Vec3(0f, 1f, 0f),
        up: Vec3 = Vec3(0f, 0f, 1f),
        tanHalfFov: Float = 0.57735f,
        aspect: Float = 1f,
        near: Float = 0.5f,
        far: Float = 20f,
    ): SpotProjector = SpotProjector(
        localId = localId,
        texture = UUID(1L, 2L),
        origin = origin,
        axis = axis,
        right = Vec3(1f, 0f, 0f),
        up = up,
        tanHalfFov = tanHalfFov,
        aspect = aspect,
        near = near,
        far = far,
        range = far - near,
        focus = 0f,
        ambiance = 0f,
        projLod = 8f,
        colorR = 1f,
        colorG = 1f,
        colorB = 1f,
        falloff = 0.5f,
        size = 20f,
        center = origin + axis * near,
    )

    @Test
    fun `shouldRedrawProjectorShadowPass skips stationary frames and redraws on pose, scene, motion, avatar, or stale cap`() {
        val base = sampleProjector()

        // Invalid target, inactive previous frame, or null previous projector must redraw immediately.
        assertTrue(
            FilamentRenderPolicy.shouldRedrawProjectorShadowPass(
                hasValidTarget = false,
                wasActivePreviousFrame = true,
                framesSinceLastRedraw = 0,
                previousProjector = base,
                currentProjector = base,
                structuralVersionChanged = false,
                hasSceneMotion = false,
                avatarMoved = false,
            ),
        )
        assertTrue(
            FilamentRenderPolicy.shouldRedrawProjectorShadowPass(
                hasValidTarget = true,
                wasActivePreviousFrame = false,
                framesSinceLastRedraw = 0,
                previousProjector = base,
                currentProjector = base,
                structuralVersionChanged = false,
                hasSceneMotion = false,
                avatarMoved = false,
            ),
        )
        assertTrue(
            FilamentRenderPolicy.shouldRedrawProjectorShadowPass(
                hasValidTarget = true,
                wasActivePreviousFrame = true,
                framesSinceLastRedraw = 0,
                previousProjector = null,
                currentProjector = base,
                structuralVersionChanged = false,
                hasSceneMotion = false,
                avatarMoved = false,
            ),
        )

        // Stationary frames skip redraws until framesSinceLastRedraw reaches PROJECTOR_SHADOW_MAX_STALE_FRAMES.
        val staleCap = FilamentRenderPolicy.PROJECTOR_SHADOW_MAX_STALE_FRAMES
        for (frame in 0 until staleCap) {
            assertFalse(
                "Stationary frame $frame (below stale cap $staleCap) must skip redraw",
                FilamentRenderPolicy.shouldRedrawProjectorShadowPass(
                    hasValidTarget = true,
                    wasActivePreviousFrame = true,
                    framesSinceLastRedraw = frame,
                    previousProjector = base,
                    currentProjector = base,
                    structuralVersionChanged = false,
                    hasSceneMotion = false,
                    avatarMoved = false,
                ),
            )
        }
        assertTrue(
            "Reaching stale-frame cap ($staleCap) must trigger a refresh redraw",
            FilamentRenderPolicy.shouldRedrawProjectorShadowPass(
                hasValidTarget = true,
                wasActivePreviousFrame = true,
                framesSinceLastRedraw = staleCap,
                previousProjector = base,
                currentProjector = base,
                structuralVersionChanged = false,
                hasSceneMotion = false,
                avatarMoved = false,
            ),
        )

        // Pure photometric changes (color, focus, ambiance) do not alter depth and do not force a redraw.
        assertFalse(
            FilamentRenderPolicy.shouldRedrawProjectorShadowPass(
                hasValidTarget = true,
                wasActivePreviousFrame = true,
                framesSinceLastRedraw = 0,
                previousProjector = base,
                currentProjector = base.copy(colorR = 0.2f, focus = 0.8f, ambiance = 0.4f),
                structuralVersionChanged = false,
                hasSceneMotion = false,
                avatarMoved = false,
            ),
        )

        // Projector origin, axis, up, frustum, or localId changes must trigger a redraw immediately.
        val poseVariants = listOf(
            "different localId" to base.copy(localId = 101L),
            "moved origin" to base.copy(origin = Vec3(10.05f, 20f, 5f)),
            "rotated axis" to base.copy(axis = Vec3(0.05f, 1f, 0f).normalized()),
            "rolled up" to base.copy(up = Vec3(0.05f, 0f, 1f).normalized()),
            "changed tanHalfFov" to base.copy(tanHalfFov = base.tanHalfFov + 0.01f),
            "changed aspect" to base.copy(aspect = 1.25f),
            "changed near" to base.copy(near = 0.6f),
            "changed far" to base.copy(far = 25f),
        )
        for ((label, changed) in poseVariants) {
            assertTrue(
                "Projector change ($label) must trigger shadow redraw",
                FilamentRenderPolicy.shouldRedrawProjectorShadowPass(
                    hasValidTarget = true,
                    wasActivePreviousFrame = true,
                    framesSinceLastRedraw = 0,
                    previousProjector = base,
                    currentProjector = changed,
                    structuralVersionChanged = false,
                    hasSceneMotion = false,
                    avatarMoved = false,
                ),
            )
        }

        // Structural version advance must trigger a redraw immediately even at framesSinceLastRedraw = 0 and moderateLoad = true.
        assertTrue(
            "Structural version change must trigger shadow redraw immediately",
            FilamentRenderPolicy.shouldRedrawProjectorShadowPass(
                hasValidTarget = true,
                wasActivePreviousFrame = true,
                framesSinceLastRedraw = 0,
                previousProjector = base,
                currentProjector = base,
                structuralVersionChanged = true,
                hasSceneMotion = false,
                avatarMoved = false,
                moderateLoad = true,
            ),
        )

        // Motion and avatar dirty flags obey normal (3-frame) and moderate-load (6-frame) cadences.
        val normalCadence = FilamentRenderPolicy.PROJECTOR_SHADOW_MOTION_CADENCE_FRAMES
        val moderateCadence = FilamentRenderPolicy.PROJECTOR_SHADOW_MODERATE_LOAD_CADENCE_FRAMES
        for (frame in 0 until normalCadence) {
            assertFalse(
                "hasSceneMotion at frame $frame (< $normalCadence) must throttle",
                FilamentRenderPolicy.shouldRedrawProjectorShadowPass(
                    hasValidTarget = true,
                    wasActivePreviousFrame = true,
                    framesSinceLastRedraw = frame,
                    previousProjector = base,
                    currentProjector = base,
                    structuralVersionChanged = false,
                    hasSceneMotion = true,
                    avatarMoved = false,
                    moderateLoad = false,
                ),
            )
            assertFalse(
                "avatarMoved at frame $frame (< $normalCadence) must throttle",
                FilamentRenderPolicy.shouldRedrawProjectorShadowPass(
                    hasValidTarget = true,
                    wasActivePreviousFrame = true,
                    framesSinceLastRedraw = frame,
                    previousProjector = base,
                    currentProjector = base,
                    structuralVersionChanged = false,
                    hasSceneMotion = false,
                    avatarMoved = true,
                    moderateLoad = false,
                ),
            )
        }
        assertTrue(
            "hasSceneMotion must trigger shadow redraw at normal cadence ($normalCadence)",
            FilamentRenderPolicy.shouldRedrawProjectorShadowPass(
                hasValidTarget = true,
                wasActivePreviousFrame = true,
                framesSinceLastRedraw = normalCadence,
                previousProjector = base,
                currentProjector = base,
                structuralVersionChanged = false,
                hasSceneMotion = true,
                avatarMoved = false,
                moderateLoad = false,
            ),
        )
        assertTrue(
            "avatarMoved must trigger shadow redraw at normal cadence ($normalCadence)",
            FilamentRenderPolicy.shouldRedrawProjectorShadowPass(
                hasValidTarget = true,
                wasActivePreviousFrame = true,
                framesSinceLastRedraw = normalCadence,
                previousProjector = base,
                currentProjector = base,
                structuralVersionChanged = false,
                hasSceneMotion = false,
                avatarMoved = true,
                moderateLoad = false,
            ),
        )

        for (frame in 0 until moderateCadence) {
            assertFalse(
                "Moderate load must throttle in-cone motion at frame $frame (< $moderateCadence)",
                FilamentRenderPolicy.shouldRedrawProjectorShadowPass(
                    hasValidTarget = true,
                    wasActivePreviousFrame = true,
                    framesSinceLastRedraw = frame,
                    previousProjector = base,
                    currentProjector = base,
                    structuralVersionChanged = false,
                    hasSceneMotion = true,
                    avatarMoved = true,
                    moderateLoad = true,
                ),
            )
        }
        assertTrue(
            "Moderate load must trigger shadow redraw at moderate cadence ($moderateCadence)",
            FilamentRenderPolicy.shouldRedrawProjectorShadowPass(
                hasValidTarget = true,
                wasActivePreviousFrame = true,
                framesSinceLastRedraw = moderateCadence,
                previousProjector = base,
                currentProjector = base,
                structuralVersionChanged = false,
                hasSceneMotion = true,
                avatarMoved = true,
                moderateLoad = true,
            ),
        )
    }

    @Test
    fun `shouldRedrawProjectorShadowPass regression prevents per-frame redraws on continuous motion`() {
        val base = sampleProjector()

        fun simulateRedraws(frames: Int, hasSceneMotion: Boolean, avatarMoved: Boolean, moderateLoad: Boolean): Int {
            var redraws = 0
            var sinceRedraw = 0
            repeat(frames) {
                val redraw = FilamentRenderPolicy.shouldRedrawProjectorShadowPass(
                    hasValidTarget = true,
                    wasActivePreviousFrame = true,
                    framesSinceLastRedraw = sinceRedraw,
                    previousProjector = base,
                    currentProjector = base,
                    structuralVersionChanged = false,
                    hasSceneMotion = hasSceneMotion,
                    avatarMoved = avatarMoved,
                    moderateLoad = moderateLoad,
                )
                if (redraw) {
                    redraws++
                    sinceRedraw = 0
                } else {
                    sinceRedraw++
                }
            }
            return redraws
        }

        val stationary = simulateRedraws(600, hasSceneMotion = false, avatarMoved = false, moderateLoad = false)
        val normalMotion = simulateRedraws(600, hasSceneMotion = true, avatarMoved = false, moderateLoad = false)
        val normalAvatar = simulateRedraws(600, hasSceneMotion = false, avatarMoved = true, moderateLoad = false)
        val moderateMotion = simulateRedraws(600, hasSceneMotion = true, avatarMoved = true, moderateLoad = true)

        assertTrue("Stationary 600-frame redraws must be <= 20, got $stationary", stationary in 1..20)
        assertTrue("Normal-load scene motion must not redraw every frame (<= 200/600), got $normalMotion", normalMotion in 1..200)
        assertTrue("Normal-load avatar motion must not redraw every frame (<= 200/600), got $normalAvatar", normalAvatar in 1..200)
        assertTrue("Moderate-load motion must throttle further (<= 100/600), got $moderateMotion", moderateMotion in 1..100)
        assertTrue("Moderate load ($moderateMotion) must draw strictly less than normal load ($normalMotion)", moderateMotion < normalMotion)
    }

    @Test
    fun `RenderTierPolicy and FilamentRenderPolicy enforce CONSTRAINED caps while preserving STANDARD and HIGH_END`() {
        val constrainedPolicy = RenderTierPolicy.forTier(DeviceTier.CONSTRAINED)
        assertEquals(DeviceTier.CONSTRAINED, constrainedPolicy.tier)
        assertEquals(RenderTierPolicy.CONSTRAINED_DYNAMIC_RES_MAX_SCALE, constrainedPolicy.dynamicResMaxScale, 0.001f)
        assertEquals(RenderTierPolicy.CONSTRAINED_DYNAMIC_RES_MIN_SCALE, constrainedPolicy.dynamicResMinScale, 0.001f)
        assertFalse(constrainedPolicy.allowHighQualityUpscaling)
        assertTrue(constrainedPolicy.forceDynamicResolution)
        assertEquals(FilamentDithering.NONE, constrainedPolicy.dithering)
        assertEquals(1, constrainedPolicy.maxSunShadowCascades)
        assertEquals(1024, constrainedPolicy.maxShadowMapSize)
        assertEquals(FilamentShadowType.PCF, constrainedPolicy.maxShadowType)
        assertFalse(constrainedPolicy.allowWaterRefraction)
        assertFalse(constrainedPolicy.allowHeavyPostAndAa)
        assertTrue(constrainedPolicy.capOptionalPostFx)
        assertEquals(256, constrainedPolicy.maxUnlitMaterialInstances)
        assertEquals(256, constrainedPolicy.maxLitMaterialInstances)
        assertEquals(128, constrainedPolicy.maxLitMaskedMaterialInstances)
        assertEquals(128, constrainedPolicy.maxLitBlendMaterialInstances)
        assertEquals(768, constrainedPolicy.totalMaterialCacheSlots)

        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            val policy = RenderTierPolicy.forTier(tier)
            assertEquals(tier, policy.tier)
            assertEquals(1.0f, policy.dynamicResMaxScale, 0.001f)
            assertTrue(policy.allowHighQualityUpscaling)
            assertFalse(policy.forceDynamicResolution)
            assertEquals(FilamentDithering.TEMPORAL, policy.dithering)
            assertEquals(4, policy.maxSunShadowCascades)
            assertEquals(2048, policy.maxShadowMapSize)
            assertEquals(FilamentShadowType.PCSS, policy.maxShadowType)
            assertTrue(policy.allowWaterRefraction)
            assertTrue(policy.allowHeavyPostAndAa)
            assertFalse(policy.capOptionalPostFx)
            assertEquals(1536, policy.totalMaterialCacheSlots)
        }

        // resolveViewQuality on CONSTRAINED disables MSAA/SSAO/SSR, uses PCF, and sets dithering NONE.
        val constrainedView = FilamentRenderPolicy.resolveViewQuality(
            presetLevel = 6,
            dynamicSkyIbl = true,
            batterySaver = false,
            gpuOverloaded = false,
            thermalThrottling = false,
            deviceTier = DeviceTier.CONSTRAINED,
        )
        assertEquals(FilamentDithering.NONE, constrainedView.dithering)
        assertFalse(constrainedView.msaaEnabled)
        assertEquals(1, constrainedView.msaaSampleCount)
        assertFalse(constrainedView.ssaoEnabled)
        assertFalse(constrainedView.ssrEnabled)
        assertEquals(FilamentShadowType.PCF, constrainedView.shadowType)

        // shouldRunRefractionPass returns false on CONSTRAINED even with high shadow detail and water prims.
        assertFalse(
            FilamentRenderPolicy.shouldRunRefractionPass(
                showWater = true,
                isolatedObject = false,
                isUnderwater = false,
                hasWaterPrims = true,
                cameraZ = 24f,
                regionWaterHeight = 20f,
                cameraForwardZ = -0.2f,
                shadowDetail = 3,
                batterySaver = false,
                gpuOverloaded = false,
                deviceTier = DeviceTier.CONSTRAINED,
            ),
        )
        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            assertTrue(
                FilamentRenderPolicy.shouldRunRefractionPass(
                    showWater = true,
                    isolatedObject = false,
                    isUnderwater = false,
                    hasWaterPrims = true,
                    cameraZ = 24f,
                    regionWaterHeight = 20f,
                    cameraForwardZ = -0.2f,
                    shadowDetail = 3,
                    batterySaver = false,
                    gpuOverloaded = false,
                    deviceTier = tier,
                ),
            )
        }

        // Sun cascades capped to <= 1 (and 0 when shadowDetail == 0) and shadow map size <= 1024 on CONSTRAINED.
        assertEquals(0, FilamentRenderPolicy.resolveSunCascadeCount(shadowDetail = 0, deviceTier = DeviceTier.CONSTRAINED))
        assertEquals(1, FilamentRenderPolicy.resolveSunCascadeCount(shadowDetail = 3, deviceTier = DeviceTier.CONSTRAINED))
        assertEquals(1024, FilamentRenderPolicy.resolveShadowMapMaxSize(shadowDetail = 3, deviceTier = DeviceTier.CONSTRAINED))

        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            assertEquals(4, FilamentRenderPolicy.resolveSunCascadeCount(shadowDetail = 3, deviceTier = tier))
            assertEquals(2048, FilamentRenderPolicy.resolveShadowMapMaxSize(shadowDetail = 3, deviceTier = tier))
            val ultra = FilamentRenderPolicy.resolveViewQuality(presetLevel = 6, dynamicSkyIbl = true, deviceTier = tier)
            assertEquals(FilamentDithering.TEMPORAL, ultra.dithering)
            assertTrue(ultra.msaaEnabled)
            assertTrue(ultra.ssaoEnabled)
            assertTrue(ultra.ssrEnabled)
            assertEquals(FilamentShadowType.PCSS, ultra.shadowType)
        }
    }

    @Test
    fun `resolveDofCameraExposure preserves default EV100 across f-stop range and clamps edge cases`() {
        val defaultExposure = FilamentRenderPolicy.DEFAULT_CAMERA_EXPOSURE
        assertEquals(16f, defaultExposure.aperture, 1e-6f)
        assertEquals(1f / 125f, defaultExposure.shutterSpeed, 1e-7f)
        assertEquals(100f, defaultExposure.sensitivity, 1e-6f)

        fun ev100(aperture: Float, shutterSpeed: Float, sensitivity: Float): Double = log2(((aperture.toDouble() * aperture.toDouble()) / shutterSpeed.toDouble()) * (100.0 / sensitivity.toDouble()))

        val defaultEv100 = ev100(
            defaultExposure.aperture,
            defaultExposure.shutterSpeed,
            defaultExposure.sensitivity,
        )

        val fStops = listOf(1.4f, 1.8f, 2.0f, 2.8f, 4.0f, 5.6f, 8.0f, 11.0f, 16.0f)
        var prevShutter = 0f
        for (fStop in fStops) {
            val exposure = FilamentRenderPolicy.resolveDofCameraExposure(fStop)
            assertEquals(fStop, exposure.aperture, 1e-6f)
            assertEquals(100f, exposure.sensitivity, 1e-6f)
            assertTrue("Shutter speed must be finite for f/$fStop", exposure.shutterSpeed.isFinite())
            assertTrue("Shutter speed must be positive for f/$fStop", exposure.shutterSpeed > 0f)
            assertTrue(
                "Shutter speed must stay >= 1/16327s for f/$fStop",
                exposure.shutterSpeed >= 1f / 16327f,
            )
            assertTrue(
                "Shutter speed must increase monotonically with f-stop",
                exposure.shutterSpeed > prevShutter,
            )
            prevShutter = exposure.shutterSpeed
            val actualEv100 = ev100(exposure.aperture, exposure.shutterSpeed, exposure.sensitivity)
            assertEquals(
                "EV100 must remain constant at f/$fStop",
                defaultEv100,
                actualEv100,
                1e-4,
            )
        }

        // At f/16, helper matches Filament's default camera exposure exactly.
        assertEquals(defaultExposure, FilamentRenderPolicy.resolveDofCameraExposure(16f))

        // Out-of-range and non-finite f-stops clamp cleanly to 1.4..16 with constant EV100.
        val minClamped = FilamentRenderPolicy.resolveDofCameraExposure(0.5f)
        assertEquals(1.4f, minClamped.aperture, 1e-6f)
        assertEquals(defaultEv100, ev100(minClamped.aperture, minClamped.shutterSpeed, minClamped.sensitivity), 1e-4)

        val negativeClamped = FilamentRenderPolicy.resolveDofCameraExposure(-4f)
        assertEquals(1.4f, negativeClamped.aperture, 1e-6f)

        val maxClamped = FilamentRenderPolicy.resolveDofCameraExposure(32f)
        assertEquals(defaultExposure, maxClamped)

        for (nonFinite in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            val fallback = FilamentRenderPolicy.resolveDofCameraExposure(nonFinite)
            assertEquals(defaultExposure, fallback)
            assertTrue(fallback.shutterSpeed.isFinite() && fallback.shutterSpeed > 0f)
        }
    }

    @Test
    fun `resolveViewQuality enforces tier-aware HDR precision and full SSAO options across presets and throttles`() {
        assertEquals(FilamentQualityLevel.MEDIUM, RenderTierPolicy.forTier(DeviceTier.CONSTRAINED).hdrColorBufferQuality)
        assertEquals(FilamentQualityLevel.HIGH, RenderTierPolicy.forTier(DeviceTier.STANDARD).hdrColorBufferQuality)
        assertEquals(FilamentQualityLevel.HIGH, RenderTierPolicy.forTier(DeviceTier.HIGH_END).hdrColorBufferQuality)

        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            // Preset 0 (Low): SSAO disabled -> MEDIUM HDR, LOW upsampling, no bent normals/SSCT.
            val low = FilamentRenderPolicy.resolveViewQuality(presetLevel = 0, deviceTier = tier)
            assertEquals(FilamentQualityLevel.MEDIUM, low.hdrColorBufferQuality)
            assertFalse(low.ssaoEnabled)
            assertEquals(FilamentQualityLevel.LOW, low.ssaoUpsampling)
            assertFalse(low.ssaoBentNormals)
            assertFalse(low.ssaoSsctEnabled)

            // Presets 1..3 (Low-Mid, Mid, Mid-High): half-res SSAO -> MEDIUM HDR, HIGH bilateral upsampling, no bent normals/SSCT.
            for (preset in 1..3) {
                val plan = FilamentRenderPolicy.resolveViewQuality(presetLevel = preset, deviceTier = tier)
                assertEquals("Preset $preset on $tier must use MEDIUM HDR", FilamentQualityLevel.MEDIUM, plan.hdrColorBufferQuality)
                assertTrue("Preset $preset on $tier must enable SSAO", plan.ssaoEnabled)
                assertEquals("Preset $preset on $tier must use 0.5f SSAO", 0.5f, plan.ssaoResolution, 0.001f)
                assertEquals("Preset $preset on $tier must enable bilateral upsampling", FilamentQualityLevel.HIGH, plan.ssaoUpsampling)
                assertFalse("Preset $preset on $tier must disable bent normals", plan.ssaoBentNormals)
                assertFalse("Preset $preset on $tier must disable SSCT", plan.ssaoSsctEnabled)
            }

            // Preset 4 (High): full-res SSAO -> HIGH HDR, LOW upsampling, bent normals on, SSCT off.
            val high = FilamentRenderPolicy.resolveViewQuality(presetLevel = 4, deviceTier = tier)
            assertEquals(FilamentQualityLevel.HIGH, high.hdrColorBufferQuality)
            assertTrue(high.ssaoEnabled)
            assertEquals(1.0f, high.ssaoResolution, 0.001f)
            assertEquals(FilamentQualityLevel.LOW, high.ssaoUpsampling)
            assertTrue(high.ssaoBentNormals)
            assertFalse(high.ssaoSsctEnabled)

            // Presets 5..6 (High-Ultra, Ultra): full-res SSAO -> HIGH HDR, LOW upsampling, bent normals on, SSCT on.
            for (preset in 5..6) {
                val plan = FilamentRenderPolicy.resolveViewQuality(presetLevel = preset, deviceTier = tier)
                assertEquals("Preset $preset on $tier must use HIGH HDR", FilamentQualityLevel.HIGH, plan.hdrColorBufferQuality)
                assertTrue("Preset $preset on $tier must enable SSAO", plan.ssaoEnabled)
                assertEquals("Preset $preset on $tier must use 1.0f SSAO", 1.0f, plan.ssaoResolution, 0.001f)
                assertEquals("Preset $preset on $tier must disable bilateral upsampling at full-res", FilamentQualityLevel.LOW, plan.ssaoUpsampling)
                assertTrue("Preset $preset on $tier must enable bent normals", plan.ssaoBentNormals)
                assertTrue("Preset $preset on $tier must enable SSCT", plan.ssaoSsctEnabled)
            }
        }

        // DeviceTier.CONSTRAINED forces MEDIUM HDR and disables all advanced SSAO even on Ultra.
        for (preset in 0..6) {
            val constrained = FilamentRenderPolicy.resolveViewQuality(
                presetLevel = preset,
                deviceTier = DeviceTier.CONSTRAINED,
            )
            assertEquals(FilamentQualityLevel.MEDIUM, constrained.hdrColorBufferQuality)
            assertFalse(constrained.ssaoEnabled)
            assertEquals(FilamentQualityLevel.LOW, constrained.ssaoUpsampling)
            assertFalse(constrained.ssaoBentNormals)
            assertFalse(constrained.ssaoSsctEnabled)
        }

        // All throttle guards immediately step HDR down to MEDIUM and disable upsampling, bent normals, and SSCT.
        val throttledPlans = listOf(
            FilamentRenderPolicy.resolveViewQuality(presetLevel = 6, deviceTier = DeviceTier.HIGH_END, batterySaver = true),
            FilamentRenderPolicy.resolveViewQuality(presetLevel = 6, deviceTier = DeviceTier.HIGH_END, gpuOverloaded = true),
            FilamentRenderPolicy.resolveViewQuality(presetLevel = 6, deviceTier = DeviceTier.HIGH_END, thermalThrottling = true),
            FilamentRenderPolicy.resolveViewQuality(
                presetLevel = 6,
                deviceTier = DeviceTier.HIGH_END,
                powerPolicy = FilamentPowerLoadPolicy(conserveMode = true),
            ),
        )
        for (plan in throttledPlans) {
            assertEquals(FilamentQualityLevel.MEDIUM, plan.hdrColorBufferQuality)
            assertFalse(plan.ssaoEnabled)
            assertEquals(FilamentQualityLevel.LOW, plan.ssaoUpsampling)
            assertFalse(plan.ssaoBentNormals)
            assertFalse(plan.ssaoSsctEnabled)
        }
    }
}
