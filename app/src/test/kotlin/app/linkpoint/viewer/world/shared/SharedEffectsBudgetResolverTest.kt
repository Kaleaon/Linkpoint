package app.linkpoint.viewer.world.shared

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.viewer.world.GraphicsPreset
import app.linkpoint.viewer.world.SavedGraphicsPresetCodec
import app.linkpoint.viewer.world.ThermalPressure
import app.linkpoint.viewer.world.WeatherRenderer
import app.linkpoint.viewer.world.WorldRenderOptimization
import app.linkpoint.viewer.world.gles.resolveActiveWeatherDropCount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SharedEffectsBudgetResolverTest {

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    private fun governorSnapshotFor(tier: AdaptiveFrameGovernor.BudgetTier): AdaptiveFrameGovernor.BudgetSnapshot {
        val gov = AdaptiveFrameGovernor(stepDownThresholdFrames = 2, stepUpThresholdFrames = 4)
        return when (tier) {
            AdaptiveFrameGovernor.BudgetTier.FULL -> gov.currentSnapshot

            AdaptiveFrameGovernor.BudgetTier.BALANCED -> gov.recordFrameTimeNanos(
                frameDurationNanos = 8_000_000L,
                targetFps = 60f,
                batterySaverEnabled = false,
                thermalPressure = ThermalPressure.ELEVATED,
            )

            AdaptiveFrameGovernor.BudgetTier.CONSERVE -> gov.recordFrameTimeNanos(
                frameDurationNanos = 8_000_000L,
                targetFps = 60f,
                batterySaverEnabled = true,
            )
        }
    }

    @Test
    fun `resolver maps every GraphicsPreset DeviceTier and BudgetTier combination deterministically`() {
        for (preset in GraphicsPreset.entries) {
            for (deviceTier in DeviceTier.entries) {
                val fullBudget = SharedEffectsBudgetResolver.resolve(
                    preset = preset,
                    deviceTier = deviceTier,
                    drawDistanceMeters = preset.drawDistanceMeters,
                    governorBudget = governorSnapshotFor(AdaptiveFrameGovernor.BudgetTier.FULL),
                )
                val balancedBudget = SharedEffectsBudgetResolver.resolve(
                    preset = preset,
                    deviceTier = deviceTier,
                    drawDistanceMeters = preset.drawDistanceMeters,
                    governorBudget = governorSnapshotFor(AdaptiveFrameGovernor.BudgetTier.BALANCED),
                )
                val conserveBudget = SharedEffectsBudgetResolver.resolve(
                    preset = preset,
                    deviceTier = deviceTier,
                    drawDistanceMeters = preset.drawDistanceMeters,
                    governorBudget = governorSnapshotFor(AdaptiveFrameGovernor.BudgetTier.CONSERVE),
                )

                // Determinism: identical inputs produce identical budgets.
                assertEquals(
                    fullBudget,
                    SharedEffectsBudgetResolver.resolve(
                        preset = preset,
                        deviceTier = deviceTier,
                        drawDistanceMeters = preset.drawDistanceMeters,
                        governorBudget = governorSnapshotFor(AdaptiveFrameGovernor.BudgetTier.FULL),
                    ),
                )

                // Monotonic step-down across governor tiers FULL >= BALANCED >= CONSERVE.
                assertTrue(fullBudget.maxFilamentLocalLights >= balancedBudget.maxFilamentLocalLights)
                assertTrue(balancedBudget.maxFilamentLocalLights >= conserveBudget.maxFilamentLocalLights)
                assertTrue(fullBudget.maxGlesLocalLights >= balancedBudget.maxGlesLocalLights)
                assertTrue(balancedBudget.maxGlesLocalLights >= conserveBudget.maxGlesLocalLights)
                assertTrue(fullBudget.maxParticles >= balancedBudget.maxParticles)
                assertTrue(balancedBudget.maxParticles >= conserveBudget.maxParticles)
                assertTrue(fullBudget.maxWeatherDrops >= balancedBudget.maxWeatherDrops)
                assertTrue(balancedBudget.maxWeatherDrops >= conserveBudget.maxWeatherDrops)
                assertTrue(fullBudget.weatherShelterCheckIntervalNs <= balancedBudget.weatherShelterCheckIntervalNs)
                assertTrue(balancedBudget.weatherShelterCheckIntervalNs <= conserveBudget.weatherShelterCheckIntervalNs)

                // Light range is always clamped to drawDistanceMeters and LIGHT_FAR_CLIP (256m).
                assertTrue(fullBudget.maxLightRangeMeters <= preset.drawDistanceMeters)
                assertTrue(fullBudget.maxLightRangeMeters <= SharedEffectsBudgetResolver.DEFAULT_LIGHT_FAR_CLIP_METERS)
                assertTrue(conserveBudget.maxLightRangeMeters <= fullBudget.maxLightRangeMeters)

                // CONSERVE always disables projector prefetching, weather draws, and shelter queries.
                assertFalse(conserveBudget.allowProjectorPrefetch)
                assertFalse(conserveBudget.allowWeather)
                assertFalse(conserveBudget.allowWeatherShelterQuery)
                assertEquals(0, conserveBudget.maxWeatherDrops)
            }
        }
    }

    @Test
    fun `LOW preset and CONSTRAINED tier cap lights particles and weather from frame one`() {
        val fullGov = governorSnapshotFor(AdaptiveFrameGovernor.BudgetTier.FULL)

        val lowOnStandard = SharedEffectsBudgetResolver.resolve(
            preset = GraphicsPreset.LOW,
            deviceTier = DeviceTier.STANDARD,
            drawDistanceMeters = GraphicsPreset.LOW.drawDistanceMeters,
            governorBudget = fullGov,
        )
        assertEquals(6, lowOnStandard.maxFilamentLocalLights)
        assertEquals(2, lowOnStandard.maxGlesLocalLights)
        assertEquals(64f, lowOnStandard.maxLightRangeMeters, 0.001f)
        assertEquals(256, lowOnStandard.maxParticles)
        assertEquals(256, lowOnStandard.maxWeatherDrops)
        assertTrue(lowOnStandard.allowWeather)

        // Even if preset is ULTRA, DeviceTier.CONSTRAINED enforces constrained hardware ceilings on frame one.
        val ultraOnConstrained = SharedEffectsBudgetResolver.resolve(
            preset = GraphicsPreset.ULTRA,
            deviceTier = DeviceTier.CONSTRAINED,
            drawDistanceMeters = GraphicsPreset.ULTRA.drawDistanceMeters,
            governorBudget = fullGov,
        )
        assertEquals(DeviceTierDefaults.CONSTRAINED.maxFilamentLocalLights, ultraOnConstrained.maxFilamentLocalLights)
        assertEquals(DeviceTierDefaults.CONSTRAINED.maxGlesLocalLights, ultraOnConstrained.maxGlesLocalLights)
        assertEquals(DeviceTierDefaults.CONSTRAINED.maxParticles, ultraOnConstrained.maxParticles)
        assertEquals(DeviceTierDefaults.CONSTRAINED.maxWeatherDrops, ultraOnConstrained.maxWeatherDrops)
    }

    @Test
    fun `HIGH HIGH_ULTRA and ULTRA preserve full visual fidelity without throttling`() {
        val fullGov = governorSnapshotFor(AdaptiveFrameGovernor.BudgetTier.FULL)
        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            for (preset in listOf(GraphicsPreset.HIGH, GraphicsPreset.HIGH_ULTRA, GraphicsPreset.ULTRA)) {
                val resolved = SharedEffectsBudgetResolver.resolve(
                    preset = preset,
                    deviceTier = tier,
                    drawDistanceMeters = preset.drawDistanceMeters,
                    governorBudget = fullGov,
                    batterySaverEnabled = false,
                    thermalPressure = ThermalPressure.NONE,
                )
                assertEquals(24, resolved.maxFilamentLocalLights)
                assertEquals(8, resolved.maxGlesLocalLights)
                assertEquals(1536, resolved.maxParticles)
                assertEquals(1024, resolved.maxWeatherDrops)
                assertTrue(resolved.allowProjectorPrefetch)
                assertTrue(resolved.allowWeather)
                assertTrue(resolved.allowWeatherShelterQuery)
                assertEquals(
                    SharedEffectsBudgetResolver.DEFAULT_WEATHER_SHELTER_CHECK_INTERVAL_NS,
                    resolved.weatherShelterCheckIntervalNs,
                )
            }
        }
    }

    @Test
    fun `battery saver and thermal throttling immediately disable projector prefetch weather and shelter queries`() {
        // Even if governor is still at FULL on frame 1, immediate batterySaverEnabled or THROTTLING takes effect.
        val fullGov = governorSnapshotFor(AdaptiveFrameGovernor.BudgetTier.FULL)

        val batterySaver = SharedEffectsBudgetResolver.resolve(
            preset = GraphicsPreset.ULTRA,
            deviceTier = DeviceTier.HIGH_END,
            drawDistanceMeters = GraphicsPreset.ULTRA.drawDistanceMeters,
            governorBudget = fullGov,
            batterySaverEnabled = true,
            thermalPressure = ThermalPressure.NONE,
        )
        assertFalse(batterySaver.allowProjectorPrefetch)
        assertFalse(batterySaver.allowWeather)
        assertFalse(batterySaver.allowWeatherShelterQuery)
        assertEquals(0, batterySaver.maxWeatherDrops)
        assertEquals(6, batterySaver.maxFilamentLocalLights)
        assertEquals(2, batterySaver.maxGlesLocalLights)
        assertEquals(384, batterySaver.maxParticles)
        assertEquals(3, batterySaver.particleStepDivisor)

        val throttling = SharedEffectsBudgetResolver.resolve(
            preset = GraphicsPreset.HIGH,
            deviceTier = DeviceTier.HIGH_END,
            drawDistanceMeters = GraphicsPreset.HIGH.drawDistanceMeters,
            governorBudget = fullGov,
            batterySaverEnabled = false,
            thermalPressure = ThermalPressure.THROTTLING,
        )
        assertFalse(throttling.allowProjectorPrefetch)
        assertFalse(throttling.allowWeather)
        assertFalse(throttling.allowWeatherShelterQuery)
        assertEquals(0, throttling.maxWeatherDrops)
        assertEquals(6, throttling.maxFilamentLocalLights)
        assertEquals(2, throttling.maxGlesLocalLights)
        assertEquals(384, throttling.maxParticles)
        assertEquals(3, throttling.particleStepDivisor)
    }

    @Test
    fun `weather drop clamping and zero-reallocation renderer contracts hold`() {
        assertEquals(0, WeatherRenderer.resolveActiveDropCount(-10))
        assertEquals(0, WeatherRenderer.resolveActiveDropCount(0))
        assertEquals(256, WeatherRenderer.resolveActiveDropCount(256))
        assertEquals(1024, WeatherRenderer.resolveActiveDropCount(1024))
        assertEquals(1024, WeatherRenderer.resolveActiveDropCount(4096))

        assertEquals(0, resolveActiveWeatherDropCount(-5, 1024))
        assertEquals(512, resolveActiveWeatherDropCount(512, 1024))
        assertEquals(1024, resolveActiveWeatherDropCount(2048, 1024))

        // Verify WeatherRenderer adjusts geometry index count via setGeometryAt without reallocating buffers.
        val weatherRendererSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WeatherRenderer.kt")
        assertTrue(weatherRendererSrc.contains("rm.setGeometryAt("))
        assertTrue(weatherRendererSrc.contains("effectiveDropCount * 6"))
        assertEquals(1, Regex("""VertexBuffer\.Builder\(""").findAll(weatherRendererSrc).count())
        assertEquals(1, Regex("""IndexBuffer\.Builder\(""").findAll(weatherRendererSrc).count())

        // Verify GlesEnvironmentPasses scales glDrawElements index count without reallocating buffers.
        val glesEnvSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesEnvironmentPasses.kt")
        assertTrue(glesEnvSrc.contains("GLES20.glDrawElements(GLES20.GL_TRIANGLES, activeDropCount * 6"))

        // Verify both renderers wire SharedEffectsBudgetResolver for lights, particles, projector prefetch, and weather.
        val filamentSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt")
        assertTrue(filamentSrc.contains("SharedEffectsBudgetResolver.resolve("))
        assertTrue(filamentSrc.contains("effectsBudget.maxFilamentLocalLights"))
        assertTrue(filamentSrc.contains("effectsBudget.allowProjectorPrefetch"))
        assertTrue(filamentSrc.contains("effectsBudget.allowWeatherShelterQuery"))
        assertTrue(filamentSrc.contains("effectsBudget.weatherShelterCheckIntervalNs"))
        assertTrue(filamentSrc.contains("maxDropCount = effectsBudget.maxWeatherDrops"))

        val glesSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesWorldRenderer.kt")
        assertTrue(glesSrc.contains("SharedEffectsBudgetResolver.resolve("))
        assertTrue(glesSrc.contains("effectsBudget.maxGlesLocalLights"))
        assertTrue(glesSrc.contains("effectsBudget.allowWeatherShelterQuery"))
        assertTrue(glesSrc.contains("effectsBudget.weatherShelterCheckIntervalNs"))
        assertTrue(glesSrc.contains("maxDropCount = effectsBudget.maxWeatherDrops"))
    }

    @Test
    fun `SavedGraphicsPresetCodec remains backward-compatible with legacy JSON omitting budget fields`() {
        val legacyJson = """
            [
              {
                "name": "Legacy Low",
                "draw": 64.0,
                "objs": 350,
                "lod": 0.75,
                "dynRes": true,
                "shadows": 0,
                "shadowScale": 0.5,
                "glow": false,
                "bounce": 0,
                "adaptExp": false,
                "skyIbl": false,
                "gpuSkin": true,
                "vram": 64,
                "arc": 35000,
                "aa": "none",
                "ssao": "off",
                "ssr": false,
                "maxTexDim": 256,
                "bgScene": false,
                "preloadTex": false,
                "auroraGodRays": false,
                "auroraSky": false
              }
            ]
        """.trimIndent()
        val decoded = SavedGraphicsPresetCodec.decode(legacyJson)
        assertEquals(1, decoded.size)
        assertEquals("Legacy Low", decoded[0].name)
        assertEquals(GraphicsPreset.LOW, WorldRenderOptimization.matchingPreset(decoded[0].snapshot))
    }
}
