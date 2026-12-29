package app.linkpoint.viewer.world

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.scene.FilamentRenderPolicy
import app.linkpoint.core.scene.FilamentTaaBoxType
import app.linkpoint.core.scene.FilamentTaaQualityPlan
import app.linkpoint.core.scene.RenderTierPolicy
import app.linkpoint.core.worlds.LocalWorldSession
import app.linkpoint.core.worlds.PlanetMesh
import app.linkpoint.core.worlds.PlanetParams
import app.linkpoint.core.worlds.Quatd
import app.linkpoint.core.worlds.Vec3d
import app.linkpoint.viewer.world.gles.GlesSurfaceScaleAction
import app.linkpoint.viewer.world.gles.GlesSurfaceScaleState
import app.linkpoint.viewer.world.gles.resolveGlesSurfaceScale
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Unit tests for [PlanetRenderer]'s backend selection, View quality defaults,
 * lighting configuration, and cubesphere backface-culling winding invariants.
 */
class PlanetRendererTest {

    private fun vkVersion(major: Int, minor: Int, patch: Int = 0): Int = (major shl 22) or (minor shl 12) or patch

    private fun vulkanCapability(
        major: Int,
        minor: Int,
        patch: Int = 0,
        hardwareLevel: Int = 1,
        sdkInt: Int = 33,
        gpuRenderer: String = "Adreno (TM) 740",
        deviceModel: String = "Pixel 8",
        board: String = "shiba",
    ): VulkanCapabilityInfo = VulkanCapabilityInfo(
        supported = major > 0,
        versionRaw = if (major > 0) vkVersion(major, minor, patch) else 0,
        major = major,
        minor = minor,
        patch = patch,
        hardwareLevel = hardwareLevel,
        sdkInt = sdkInt,
        gpuRenderer = gpuRenderer,
        deviceModel = deviceModel,
        board = board,
    )

    @Test
    fun `evaluatePlanetPreFlight selects Vulkan on eligible devices, GLES Filament otherwise, and flags GLES 2 as unsupported`() {
        val eligible = vulkanCapability(major = 1, minor = 3, hardwareLevel = 1, sdkInt = 34)
        val eligibleDecision = evaluatePlanetPreFlight(eligible, glesMajor = 3, glesMinor = 2, filamentInitError = null)
        assertEquals(RenderEngineBackend.FILAMENT, eligibleDecision.activeBackend)
        assertEquals(FilamentBackendApi.VULKAN, eligibleDecision.activeFilamentApi)
        assertTrue(eligibleDecision.isFilamentSupported)
        assertNull(eligibleDecision.fallbackReason)

        val vk10 = vulkanCapability(major = 1, minor = 0, hardwareLevel = 1, sdkInt = 34)
        val vk10Decision = evaluatePlanetPreFlight(vk10, glesMajor = 3, glesMinor = 0, filamentInitError = null)
        assertEquals(RenderEngineBackend.FILAMENT, vk10Decision.activeBackend)
        assertEquals(FilamentBackendApi.OPENGL_ES, vk10Decision.activeFilamentApi)
        assertTrue(vk10Decision.isFilamentSupported)

        val denylisted = vulkanCapability(major = 1, minor = 3, gpuRenderer = "SwiftShader Device (Subzero)")
        val denylistedDecision = evaluatePlanetPreFlight(denylisted, glesMajor = 3, glesMinor = 0, filamentInitError = null)
        assertEquals(RenderEngineBackend.FILAMENT, denylistedDecision.activeBackend)
        assertEquals(FilamentBackendApi.OPENGL_ES, denylistedDecision.activeFilamentApi)
        assertTrue(denylistedDecision.isFilamentSupported)

        val gles2Decision = evaluatePlanetPreFlight(vk10, glesMajor = 2, glesMinor = 0, filamentInitError = null)
        assertEquals(RenderEngineBackend.OPENGL_ES, gles2Decision.activeBackend)
        assertFalse(gles2Decision.isFilamentSupported)
        assertEquals(RenderFallbackReason.GlesVersionTooLow(2, 0), gles2Decision.fallbackReason)

        val initErrDecision = evaluatePlanetPreFlight(
            eligible,
            glesMajor = 3,
            glesMinor = 2,
            filamentInitError = UnsatisfiedLinkError("libfilament-jni.so missing"),
        )
        assertEquals(RenderEngineBackend.OPENGL_ES, initErrDecision.activeBackend)
        assertFalse(initErrDecision.isFilamentSupported)
        assertTrue(initErrDecision.fallbackReason is RenderFallbackReason.FilamentInitFailed)
    }

    @Test
    fun `resolveRenderProfile applies device-tier, thermal, and battery-saver budgets`() {
        val constrainedNormal = PlanetRendererConfig.resolveRenderProfile(
            deviceTier = DeviceTier.CONSTRAINED,
            batterySaverEnabled = false,
            thermalTier = ThermalHeadroomTier.NORMAL,
        )
        assertEquals(PlanetMeshLoader.CONSTRAINED_TERRAIN_RESOLUTION, constrainedNormal.terrainResolution)
        assertEquals(PlanetMeshLoader.CONSTRAINED_SEA_RESOLUTION, constrainedNormal.seaResolution)
        assertTrue(constrainedNormal.postProcessingEnabled)
        assertFalse("CONSTRAINED disables FXAA", constrainedNormal.antiAliasingEnabled)
        assertFalse("CONSTRAINED disables temporal dithering", constrainedNormal.temporalDitheringEnabled)
        assertTrue("CONSTRAINED caps to 30 FPS", constrainedNormal.capTo30Fps)
        assertEquals(RenderTierPolicy.CONSTRAINED_DYNAMIC_RES_MIN_SCALE, constrainedNormal.resolutionProfile.minScale, 1e-4f)
        assertEquals(RenderTierPolicy.CONSTRAINED_DYNAMIC_RES_MAX_SCALE, constrainedNormal.resolutionProfile.maxScale, 1e-4f)

        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            val normal = PlanetRendererConfig.resolveRenderProfile(
                deviceTier = tier,
                batterySaverEnabled = false,
                thermalTier = ThermalHeadroomTier.NORMAL,
            )
            assertEquals(PlanetMeshLoader.TERRAIN_RESOLUTION, normal.terrainResolution)
            assertEquals(PlanetMeshLoader.SEA_RESOLUTION, normal.seaResolution)
            assertTrue(normal.antiAliasingEnabled)
            assertTrue(normal.temporalDitheringEnabled)
            assertFalse(normal.capTo30Fps)
            assertEquals(WorldRenderOptimization.DEFAULT_DYNAMIC_RES_MIN_SCALE, normal.resolutionProfile.minScale, 1e-4f)
            assertEquals(1.0f, normal.resolutionProfile.maxScale, 1e-4f)

            val preThrottle = PlanetRendererConfig.resolveRenderProfile(
                deviceTier = tier,
                batterySaverEnabled = false,
                thermalTier = ThermalHeadroomTier.PRE_THROTTLE,
            )
            assertTrue(preThrottle.antiAliasingEnabled)
            assertTrue(preThrottle.temporalDitheringEnabled)
            assertFalse(preThrottle.capTo30Fps)
            assertEquals(
                WorldRenderOptimization.THERMAL_PRE_THROTTLE_MAX_RES_SCALE,
                preThrottle.resolutionProfile.maxScale,
                1e-4f,
            )

            val throttled = PlanetRendererConfig.resolveRenderProfile(
                deviceTier = tier,
                batterySaverEnabled = false,
                thermalTier = ThermalHeadroomTier.THROTTLED,
            )
            assertFalse("THROTTLED disables FXAA", throttled.antiAliasingEnabled)
            assertFalse("THROTTLED disables temporal dithering", throttled.temporalDitheringEnabled)
            assertTrue("THROTTLED caps to 30 FPS", throttled.capTo30Fps)
            assertEquals(
                WorldRenderOptimization.THERMAL_PROTECT_MIN_RES_SCALE,
                throttled.resolutionProfile.minScale,
                1e-4f,
            )
            assertEquals(
                WorldRenderOptimization.THERMAL_PROTECT_MAX_RES_SCALE,
                throttled.resolutionProfile.maxScale,
                1e-4f,
            )

            val batterySaver = PlanetRendererConfig.resolveRenderProfile(
                deviceTier = tier,
                batterySaverEnabled = true,
                thermalTier = ThermalHeadroomTier.NORMAL,
            )
            assertTrue("Battery Saver caps to 30 FPS", batterySaver.capTo30Fps)
            assertEquals(
                WorldRenderOptimization.THERMAL_PROTECT_MIN_RES_SCALE,
                batterySaver.resolutionProfile.minScale,
                1e-4f,
            )
            assertEquals(
                WorldRenderOptimization.THERMAL_PROTECT_MAX_RES_SCALE,
                batterySaver.resolutionProfile.maxScale,
                1e-4f,
            )
        }
    }

    @Test
    fun `PlanetMeshLoader scales cubesphere resolution by DeviceTier without changing heightAt collision math`() = runBlocking {
        val session = LocalWorldSession(
            params = PlanetParams(name = "Budget Planet", seed = 1337L, radius = 120.0),
            displayName = "Explorer",
        )
        val sampleDirections = listOf(
            Vec3d(1.0, 0.0, 0.0),
            Vec3d(0.0, 1.0, 0.0),
            Vec3d(0.0, 0.0, -1.0),
            Vec3d(0.577350269, 0.577350269, 0.577350269),
        )
        val baselineHeights = sampleDirections.map { session.heightAt(it) }

        val constrained = PlanetMeshLoader.generateMeshes(session, deviceTier = DeviceTier.CONSTRAINED)
        val standard = PlanetMeshLoader.generateMeshes(session, deviceTier = DeviceTier.STANDARD)
        val highEnd = PlanetMeshLoader.generateMeshes(session, deviceTier = DeviceTier.HIGH_END)

        // CONSTRAINED: 24/16 => 6*25*25 + 6*17*17 = 3,750 + 1,734 = 5,484 vertices
        assertEquals(6 * 25 * 25, constrained.terrain.vertexCount)
        assertEquals(6 * 17 * 17, constrained.sea.vertexCount)
        val constrainedTotalVerts = constrained.terrain.vertexCount + constrained.sea.vertexCount
        assertEquals(5_484, constrainedTotalVerts)

        // STANDARD & HIGH_END: 48/32 => 6*49*49 + 6*33*33 = 14,406 + 6,534 = 20,940 vertices
        assertEquals(6 * 49 * 49, standard.terrain.vertexCount)
        assertEquals(6 * 33 * 33, standard.sea.vertexCount)
        assertEquals(standard.terrain.vertexCount, highEnd.terrain.vertexCount)
        assertEquals(standard.sea.vertexCount, highEnd.sea.vertexCount)

        val baselineTotalVerts = standard.terrain.vertexCount + standard.sea.vertexCount
        assertEquals(20_940, baselineTotalVerts)

        val constrainedBufferBytes = constrainedTotalVerts * Geometry.STRIDE +
            (constrained.terrain.indices.size + constrained.sea.indices.size) * 4
        val baselineBufferBytes = baselineTotalVerts * Geometry.STRIDE +
            (standard.terrain.indices.size + standard.sea.indices.size) * 4
        val reductionRatio = 1.0 - (constrainedBufferBytes.toDouble() / baselineBufferBytes.toDouble())
        assertTrue(
            "Expected >= 70% upload buffer reduction on CONSTRAINED, got ${reductionRatio * 100.0}%",
            reductionRatio >= 0.70,
        )

        // Collision heightAt values remain bit-for-bit identical across mesh resolutions.
        assertEquals(baselineHeights, sampleDirections.map { session.heightAt(it) })
    }

    @Test
    fun `PlanetRendererConfig aligns DynamicResolution and sun lighting with WorldRenderer`() {
        val resProfile = PlanetRendererConfig.resolveDynamicResolutionProfile()
        assertTrue(resProfile.enabled)
        assertTrue(resProfile.minScale in 0.5f..resProfile.maxScale)
        assertTrue(resProfile.maxScale <= 1.0f)

        val sunDir = PlanetRendererConfig.SUN_DIRECTION
        val sunLen = sqrt(sunDir[0] * sunDir[0] + sunDir[1] * sunDir[1] + sunDir[2] * sunDir[2])
        assertEquals(1.0f, sunLen, 1e-4f)
        assertEquals(3.0f, PlanetRendererConfig.SUN_INTENSITY, 0f)
        assertEquals(3, PlanetRendererConfig.AMBIENT_SH.size)
    }

    @Test
    fun `PlanetMesh triangles are outward-wound CCW for backface culling`() {
        val session = LocalWorldSession(
            params = PlanetParams(name = "Test", seed = 42L, radius = 100.0),
            displayName = "Tester",
        )
        val mesh = PlanetMesh.generate(session, resolution = 8)
        assertTrue(mesh.indices.isNotEmpty())
        assertEquals(0, mesh.indices.size % 3)

        var i = 0
        while (i < mesh.indices.size) {
            val i0 = mesh.indices[i] * 3
            val i1 = mesh.indices[i + 1] * 3
            val i2 = mesh.indices[i + 2] * 3

            val ax = mesh.positions[i0].toDouble()
            val ay = mesh.positions[i0 + 1].toDouble()
            val az = mesh.positions[i0 + 2].toDouble()
            val e1x = mesh.positions[i1] - ax
            val e1y = mesh.positions[i1 + 1] - ay
            val e1z = mesh.positions[i1 + 2] - az
            val e2x = mesh.positions[i2] - ax
            val e2y = mesh.positions[i2 + 1] - ay
            val e2z = mesh.positions[i2 + 2] - az

            val cx = e1y * e2z - e1z * e2y
            val cy = e1z * e2x - e1x * e2z
            val cz = e1x * e2y - e1y * e2x

            val centroidX = (ax + mesh.positions[i1] + mesh.positions[i2]) / 3.0
            val centroidY = (ay + mesh.positions[i1 + 1] + mesh.positions[i2 + 1]) / 3.0
            val centroidZ = (az + mesh.positions[i1 + 2] + mesh.positions[i2 + 2]) / 3.0
            val outwardDot = cx * centroidX + cy * centroidY + cz * centroidZ
            assertTrue("Triangle at index $i must wind outward CCW (dot=$outwardDot)", outwardDot > 0.0)
            i += 3
        }
    }

    @Test
    fun `resolvePlanetFilamentApi honors user backend and Filament API preferences`() {
        val eligible = vulkanCapability(major = 1, minor = 3, hardwareLevel = 1, sdkInt = 34)

        assertEquals(
            FilamentBackendApi.OPENGL_ES,
            resolvePlanetFilamentApi(
                vulkanCapability = eligible,
                requestedBackend = RenderEngineBackend.FILAMENT,
                filamentApiPreference = FilamentGraphicsApi.OPENGL_ES,
            ),
        )
        assertEquals(
            FilamentBackendApi.VULKAN,
            resolvePlanetFilamentApi(
                vulkanCapability = eligible,
                requestedBackend = RenderEngineBackend.FILAMENT,
                filamentApiPreference = FilamentGraphicsApi.VULKAN,
            ),
        )
        val glesStatus = resolvePlanetBackendStatus(
            vulkanCapability = eligible,
            requestedBackend = RenderEngineBackend.OPENGL_ES,
            filamentApiPreference = FilamentGraphicsApi.VULKAN,
        )
        assertEquals(RenderEngineBackend.OPENGL_ES, glesStatus.activeBackend)
        assertEquals(FilamentBackendApi.OPENGL_ES, glesStatus.activeFilamentApi)
        assertFalse(glesStatus.fallbackOccurred)
    }

    @Test
    fun `PlanetRendererConfig scales mesh density and View quality for Low, Low-Mid, Mid-Ultra, and Battery Saver`() {
        val low = PlanetRenderSettings.fromPreset(GraphicsPreset.LOW)
        val lowMid = PlanetRenderSettings.fromPreset(GraphicsPreset.LOW_MID)
        val mid = PlanetRenderSettings.fromPreset(GraphicsPreset.MID)
        val high = PlanetRenderSettings.fromPreset(GraphicsPreset.HIGH)
        val ultra = PlanetRenderSettings.fromPreset(GraphicsPreset.ULTRA)
        val batterySaverUltra = PlanetRenderSettings.fromPreset(GraphicsPreset.ULTRA, batterySaverEnabled = true)

        assertEquals(PlanetMeshResolution(terrain = 24, sea = 16), PlanetRendererConfig.resolveMeshResolution(low))
        assertEquals(PlanetMeshResolution(terrain = 36, sea = 24), PlanetRendererConfig.resolveMeshResolution(lowMid))
        assertEquals(PlanetMeshResolution(terrain = 48, sea = 32), PlanetRendererConfig.resolveMeshResolution(mid))
        assertEquals(PlanetMeshResolution(terrain = 48, sea = 32), PlanetRendererConfig.resolveMeshResolution(high))
        assertEquals(PlanetMeshResolution(terrain = 48, sea = 32), PlanetRendererConfig.resolveMeshResolution(ultra))
        assertEquals(
            PlanetMeshResolution(terrain = 24, sea = 16),
            PlanetRendererConfig.resolveMeshResolution(batterySaverUltra),
        )

        // Battery Saver caps dynamic resolution to 50%..72%, lightweight upscaling, and disables temporal dithering & TAA.
        val saverRes = PlanetRendererConfig.resolveDynamicResolutionProfile(batterySaverUltra)
        assertTrue(saverRes.enabled)
        assertEquals(0.50f, saverRes.minScale, 1e-4f)
        assertEquals(0.72f, saverRes.maxScale, 1e-4f)
        assertFalse(saverRes.highQualityUpscaling)

        val saverColor = PlanetRendererConfig.resolveColorGradingOutputProfile(batterySaverUltra)
        assertFalse(saverColor.temporalDitheringEnabled)

        val saverPost = PlanetRendererConfig.resolveQualityPostOptions(batterySaverUltra)
        assertFalse(saverPost.taaEnabled)
        assertEquals(1, saverPost.msaaSampleCount)

        // Thermal throttling also engages 50%..72% resolution cap and disables temporal dithering.
        val thermalRes = PlanetRendererConfig.resolveDynamicResolutionProfile(
            settings = high,
            thermalTier = ThermalHeadroomTier.THROTTLED,
        )
        assertTrue(thermalRes.enabled)
        assertEquals(0.50f, thermalRes.minScale, 1e-4f)
        assertEquals(0.72f, thermalRes.maxScale, 1e-4f)
        assertFalse(thermalRes.highQualityUpscaling)
        assertFalse(
            PlanetRendererConfig.resolveColorGradingOutputProfile(
                settings = high,
                thermalThrottling = true,
                thermalTier = ThermalHeadroomTier.THROTTLED,
            ).temporalDitheringEnabled,
        )

        // Mid and Ultra without Battery Saver / thermal pressure preserve full quality & configured AA.
        val midRes = PlanetRendererConfig.resolveDynamicResolutionProfile(mid)
        assertTrue(midRes.enabled)
        assertEquals(0.70f, midRes.minScale, 1e-4f)
        assertEquals(1.0f, midRes.maxScale, 1e-4f)
        assertTrue(midRes.highQualityUpscaling)
        assertTrue(PlanetRendererConfig.resolveColorGradingOutputProfile(mid).temporalDitheringEnabled)
        assertTrue(PlanetRendererConfig.resolveQualityPostOptions(mid).fxaaEnabled)

        val ultraRes = PlanetRendererConfig.resolveDynamicResolutionProfile(ultra)
        assertFalse(ultraRes.enabled)
        assertTrue(PlanetRendererConfig.resolveQualityPostOptions(ultra).taaEnabled)
        assertTrue(PlanetRendererConfig.resolveColorGradingOutputProfile(ultra).temporalDitheringEnabled)
    }

    @Test
    fun `PlanetMeshLoader honors scaled terrain and sea resolutions`() = runBlocking {
        val session = LocalWorldSession(PlanetParams(seed = 19L), "Tester")
        val lowRes = PlanetRendererConfig.resolveMeshResolution(PlanetRenderSettings.fromPreset(GraphicsPreset.LOW))
        val meshes = PlanetMeshLoader.generateMeshes(
            session = session,
            terrainResolution = lowRes.terrain,
            seaResolution = lowRes.sea,
        )
        assertEquals(6 * (24 + 1) * (24 + 1), meshes.terrain.vertexCount)
        assertEquals(6 * (16 + 1) * (16 + 1), meshes.sea.vertexCount)
    }

    @Test
    fun `AdaptiveVSyncController caps PlanetRenderer to 30 FPS under Battery Saver and honors VSyncMode across 60, 90, and 120 Hz`() {
        val controller = AdaptiveVSyncController()
        val saverPower = DevicePowerState(isCharging = false, batteryPercent = 80, appBatterySaver = true)
        val pluggedNormal = DevicePowerState(isCharging = true, batteryPercent = 100, appBatterySaver = false)

        for (refreshHz in listOf(60f, 90f, 120f)) {
            val stepNs = (1_000_000_000.0 / refreshHz).toLong()
            val saverDecision = controller.resolve(VSyncMode.LOW_LATENCY, refreshHz, saverPower)
            assertTrue("Battery Saver targetFps <= 30 on ${refreshHz}Hz", saverDecision.targetFps <= 30.01f)
            assertTrue("Battery Saver vsyncInterval >= 2 on ${refreshHz}Hz", saverDecision.vsyncInterval >= 2)

            var rendered = 0
            var lastRenderedNs = 0L
            val totalFrames = refreshHz.toInt()
            for (f in 0 until totalFrames) {
                val ts = (f + 1L) * stepNs
                if (AdaptiveVSyncController.shouldRenderFrame(ts, lastRenderedNs, saverDecision)) {
                    rendered++
                    lastRenderedNs = ts
                }
            }
            assertTrue(
                "Battery Saver on ${refreshHz}Hz should cap rendered frames to ~30 FPS (got $rendered)",
                rendered in 28..31,
            )

            // Strict and Low Latency on plugged-in normal power render every display refresh.
            for (mode in listOf(VSyncMode.STRICT, VSyncMode.LOW_LATENCY)) {
                val decision = controller.resolve(mode, refreshHz, pluggedNormal)
                assertEquals(1, decision.vsyncInterval)
                assertEquals(refreshHz, decision.targetFps, 0.01f)
                assertTrue(AdaptiveVSyncController.shouldRenderFrame(stepNs * 2, stepNs, decision))
            }

            // Adaptive on unplugged 120 Hz halves refresh rate to 60 FPS.
            if (refreshHz >= 110f) {
                val unplugged = DevicePowerState(isCharging = false, batteryPercent = 85, appBatterySaver = false)
                val adapt120 = controller.resolve(VSyncMode.ADAPTIVE, refreshHz, unplugged)
                assertEquals(2, adapt120.vsyncInterval)
                assertEquals(60f, adapt120.targetFps, 0.01f)
                assertFalse(AdaptiveVSyncController.shouldRenderFrame(stepNs * 2, stepNs, adapt120))
                assertTrue(AdaptiveVSyncController.shouldRenderFrame(stepNs * 3, stepNs, adapt120))
            }
        }
    }

    @Test
    fun `createPlanetRendererWithFallback falls back to GLES on OpenGL ES preference, GLES under 3_0, pre-flight error, and runtime init failure`() {
        val eligibleVulkan = vulkanCapability(major = 1, minor = 3, hardwareLevel = 1, sdkInt = 34)

        // 1. User selected OpenGL ES -> GLES without touching Filament.
        var filamentCalled = false
        val (glesSelected, glesSelectedStatus) = RenderBackendProbe.createPlanetRendererWithFallbackInternal(
            settings = PlanetRenderSettings(renderEngineBackend = RenderEngineBackend.OPENGL_ES),
            glesMajor = 3,
            glesMinor = 2,
            vulkanCapability = eligibleVulkan,
            filamentInitError = null,
            createFilament = {
                filamentCalled = true
                Triple("filament", it, null)
            },
            createGles = { "gles" },
        )
        assertEquals("gles", glesSelected)
        assertFalse(filamentCalled)
        assertEquals(RenderEngineBackend.OPENGL_ES, glesSelectedStatus.activeBackend)
        assertFalse(glesSelectedStatus.fallbackOccurred)

        // 2. Device reports GLES 2.0 (< 3.0) -> pre-flight fallback to GLES.
        filamentCalled = false
        val (gles2, gles2Status) = RenderBackendProbe.createPlanetRendererWithFallbackInternal(
            settings = PlanetRenderSettings(renderEngineBackend = RenderEngineBackend.FILAMENT),
            glesMajor = 2,
            glesMinor = 0,
            vulkanCapability = eligibleVulkan,
            filamentInitError = null,
            createFilament = {
                filamentCalled = true
                Triple("filament", it, null)
            },
            createGles = { "gles" },
        )
        assertEquals("gles", gles2)
        assertFalse(filamentCalled)
        assertEquals(RenderEngineBackend.OPENGL_ES, gles2Status.activeBackend)
        assertTrue(gles2Status.fallbackOccurred)
        assertTrue(gles2Status.fallbackReason is RenderFallbackReason.GlesVersionTooLow)

        // 3. Pre-flight FilamentRuntimeState.initError -> fallback to GLES.
        filamentCalled = false
        val (preFlightErr, preFlightErrStatus) = RenderBackendProbe.createPlanetRendererWithFallbackInternal(
            settings = PlanetRenderSettings(renderEngineBackend = RenderEngineBackend.FILAMENT),
            glesMajor = 3,
            glesMinor = 0,
            vulkanCapability = eligibleVulkan,
            filamentInitError = UnsatisfiedLinkError("libfilament-jni.so missing"),
            createFilament = {
                filamentCalled = true
                Triple("filament", it, null)
            },
            createGles = { "gles" },
        )
        assertEquals("gles", preFlightErr)
        assertFalse(filamentCalled)
        assertEquals(RenderEngineBackend.OPENGL_ES, preFlightErrStatus.activeBackend)
        assertTrue(preFlightErrStatus.fallbackOccurred)
        assertTrue(preFlightErrStatus.fallbackReason is RenderFallbackReason.FilamentInitFailed)

        // 4. Runtime Filament initialization failure -> fallback to GLES.
        val (runtimeFallback, runtimeFallbackStatus) = RenderBackendProbe.createPlanetRendererWithFallbackInternal(
            settings = PlanetRenderSettings(renderEngineBackend = RenderEngineBackend.FILAMENT),
            glesMajor = 3,
            glesMinor = 1,
            vulkanCapability = eligibleVulkan,
            filamentInitError = null,
            createFilament = { throw IllegalStateException("Driver rejected EGL context") },
            createGles = { "gles" },
        )
        assertEquals("gles", runtimeFallback)
        assertEquals(RenderEngineBackend.OPENGL_ES, runtimeFallbackStatus.activeBackend)
        assertTrue(runtimeFallbackStatus.fallbackOccurred)
        assertTrue(runtimeFallbackStatus.fallbackReason is RenderFallbackReason.FilamentInitFailed)

        // 5. Healthy device on Filament AUTO -> uses Filament Vulkan.
        val (healthy, healthyStatus) = RenderBackendProbe.createPlanetRendererWithFallbackInternal(
            settings = PlanetRenderSettings(
                renderEngineBackend = RenderEngineBackend.FILAMENT,
                filamentGraphicsApi = FilamentGraphicsApi.AUTO,
            ),
            glesMajor = 3,
            glesMinor = 2,
            vulkanCapability = eligibleVulkan,
            filamentInitError = null,
            createFilament = { api -> Triple("filament:$api", api, null) },
            createGles = { "gles" },
        )
        assertEquals("filament:VULKAN", healthy)
        assertEquals(RenderEngineBackend.FILAMENT, healthyStatus.activeBackend)
        assertEquals(FilamentBackendApi.VULKAN, healthyStatus.activeFilamentApi)
        assertFalse(healthyStatus.fallbackOccurred)
    }

    @Test
    fun `writeAvatarTransform writes column-major T times R and safely reuses buffer across frames`() {
        val buf = FloatArray(16) { 99f }

        // Frame 1: identity orientation with translation
        writeAvatarTransform(
            position = Vec3d(10.0, 20.0, -5.5),
            orientation = Quatd(0.0, 0.0, 0.0, 1.0),
            out = buf,
        )
        assertArrayEquals(
            floatArrayOf(
                1f, 0f, 0f, 0f,
                0f, 1f, 0f, 0f,
                0f, 0f, 1f, 0f,
                10f, 20f, -5.5f, 1f,
            ),
            buf,
            1e-6f,
        )

        // Frame 2: 90-degree rotation around Y axis reusing the same buffer
        val halfAngle = PI / 4.0
        writeAvatarTransform(
            position = Vec3d(-3.25, 1.5, 42.0),
            orientation = Quatd(0.0, sin(halfAngle), 0.0, cos(halfAngle)),
            out = buf,
        )
        assertArrayEquals(
            floatArrayOf(
                0f, 0f, -1f, 0f,
                0f, 1f, 0f, 0f,
                1f, 0f, 0f, 0f,
                -3.25f, 1.5f, 42f, 1f,
            ),
            buf,
            1e-6f,
        )
    }

    @Test
    fun `PlanetRenderSettings carries frameRateCap default and propagates through fromPreset`() {
        assertEquals(FrameRateCap.DEFAULT, PlanetRenderSettings.DEFAULT.frameRateCap)
        assertEquals(FrameRateCap.AUTO, PlanetRenderSettings.fromPreset(GraphicsPreset.HIGH).frameRateCap)

        for (cap in FrameRateCap.entries) {
            val fromCtor = PlanetRenderSettings(frameRateCap = cap)
            val fromPreset = PlanetRenderSettings.fromPreset(
                preset = GraphicsPreset.ULTRA,
                frameRateCap = cap,
            )
            assertEquals(cap, fromCtor.frameRateCap)
            assertEquals(cap, fromPreset.frameRateCap)
        }
    }

    @Test
    fun `PlanetRendererConfig resolveRenderProfile applies RenderTierPolicy CONSTRAINED bounds and preserves STANDARD and HIGH_END`() {
        val constrained = PlanetRendererConfig.resolveRenderProfile(DeviceTier.CONSTRAINED)
        assertTrue(constrained.resolutionProfile.enabled)
        assertTrue(
            "Expected CONSTRAINED maxScale <= ${RenderTierPolicy.CONSTRAINED_DYNAMIC_RES_MAX_SCALE}, got ${constrained.resolutionProfile.maxScale}",
            constrained.resolutionProfile.maxScale <= RenderTierPolicy.CONSTRAINED_DYNAMIC_RES_MAX_SCALE + 1e-4f,
        )
        assertTrue(
            "Expected CONSTRAINED minScale <= ${RenderTierPolicy.CONSTRAINED_DYNAMIC_RES_MIN_SCALE}, got ${constrained.resolutionProfile.minScale}",
            constrained.resolutionProfile.minScale <= RenderTierPolicy.CONSTRAINED_DYNAMIC_RES_MIN_SCALE + 1e-4f,
        )
        assertEquals(RenderTierPolicy.CONSTRAINED_DYNAMIC_RES_MAX_SCALE, constrained.resolutionProfile.maxScale, 1e-4f)
        assertEquals(RenderTierPolicy.CONSTRAINED_DYNAMIC_RES_MIN_SCALE, constrained.resolutionProfile.minScale, 1e-4f)
        assertFalse(constrained.resolutionProfile.highQualityUpscaling)
        assertTrue(constrained.capTo30Fps)
        assertEquals(PlanetRendererConfig.LOW_TERRAIN_RESOLUTION, constrained.terrainResolution)
        assertEquals(PlanetRendererConfig.LOW_SEA_RESOLUTION, constrained.seaResolution)

        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            val profile = PlanetRendererConfig.resolveRenderProfile(tier)
            assertEquals(1.0f, profile.resolutionProfile.maxScale, 1e-4f)
            assertFalse(profile.capTo30Fps)
            assertEquals(PlanetRendererConfig.FULL_TERRAIN_RESOLUTION, profile.terrainResolution)
            assertEquals(PlanetRendererConfig.FULL_SEA_RESOLUTION, profile.seaResolution)
        }
    }

    @Test
    fun `PlanetRendererConfig resolveEffectiveFrameRateCap clamps to 30 FPS when capped and drives AdaptiveVSyncController`() {
        // Uncapped: preserves every user cap verbatim.
        for (cap in FrameRateCap.entries) {
            assertEquals(
                cap,
                PlanetRendererConfig.resolveEffectiveFrameRateCap(userFrameRateCap = cap, capTo30Fps = false),
            )
        }

        // Capped to 30 FPS: preserves 24 FPS, clamps AUTO/30/45/60 to FPS_30.
        assertEquals(
            FrameRateCap.FPS_24,
            PlanetRendererConfig.resolveEffectiveFrameRateCap(FrameRateCap.FPS_24, capTo30Fps = true),
        )
        assertEquals(
            FrameRateCap.FPS_30,
            PlanetRendererConfig.resolveEffectiveFrameRateCap(FrameRateCap.AUTO, capTo30Fps = true),
        )
        assertEquals(
            FrameRateCap.FPS_30,
            PlanetRendererConfig.resolveEffectiveFrameRateCap(FrameRateCap.FPS_30, capTo30Fps = true),
        )
        assertEquals(
            FrameRateCap.FPS_30,
            PlanetRendererConfig.resolveEffectiveFrameRateCap(FrameRateCap.FPS_45, capTo30Fps = true),
        )
        assertEquals(
            FrameRateCap.FPS_30,
            PlanetRendererConfig.resolveEffectiveFrameRateCap(FrameRateCap.FPS_60, capTo30Fps = true),
        )

        // Integration with AdaptiveVSyncController on 60 Hz and 120 Hz plugged-in displays.
        val controller = AdaptiveVSyncController()
        val normalPower = DevicePowerState(isCharging = true, batteryPercent = 100)
        val constrainedProfile = PlanetRendererConfig.resolveRenderProfile(DeviceTier.CONSTRAINED)

        val constrainedCap60 = PlanetRendererConfig.resolveEffectiveFrameRateCap(
            userFrameRateCap = FrameRateCap.AUTO,
            capTo30Fps = constrainedProfile.capTo30Fps,
        )
        val decision60 = controller.resolve(VSyncMode.ADAPTIVE, 60f, normalPower, constrainedCap60)
        assertEquals(30f, decision60.targetFps, 0.01f)
        assertEquals(30f, decision60.surfaceFrameRateHint, 0.01f)
        assertEquals(2, decision60.vsyncInterval)

        val decision120 = controller.resolve(VSyncMode.STRICT, 120f, normalPower, constrainedCap60)
        assertEquals(30f, decision120.targetFps, 0.01f)
        assertEquals(30f, decision120.surfaceFrameRateHint, 0.01f)
        assertEquals(4, decision120.vsyncInterval)

        val user24Decision = controller.resolve(
            mode = VSyncMode.ADAPTIVE,
            displayRefreshHz = 60f,
            power = normalPower,
            userFrameRateCap = PlanetRendererConfig.resolveEffectiveFrameRateCap(
                userFrameRateCap = FrameRateCap.FPS_24,
                capTo30Fps = constrainedProfile.capTo30Fps,
            ),
        )
        assertEquals(24f, user24Decision.targetFps, 0.01f)
        assertEquals(24f, user24Decision.surfaceFrameRateHint, 0.01f)
        assertTrue(user24Decision.vsyncInterval >= 2)
    }

    @Test
    fun `PlanetRendererConfig resolveMeshResolution uses 24 and 16 on CONSTRAINED even with ULTRA preset`() {
        val ultra = PlanetRenderSettings.fromPreset(GraphicsPreset.ULTRA)
        assertEquals(
            PlanetMeshResolution(terrain = 24, sea = 16),
            PlanetRendererConfig.resolveMeshResolution(settings = ultra, deviceTier = DeviceTier.CONSTRAINED),
        )
        assertEquals(
            PlanetMeshResolution(terrain = 48, sea = 32),
            PlanetRendererConfig.resolveMeshResolution(settings = ultra, deviceTier = DeviceTier.STANDARD),
        )
        assertEquals(
            PlanetMeshResolution(terrain = 48, sea = 32),
            PlanetRendererConfig.resolveMeshResolution(settings = ultra, deviceTier = DeviceTier.HIGH_END),
        )
    }

    @Test
    fun `GlesSurfaceScaleState scales on CONSTRAINED, Battery Saver, THROTTLED, and PiP and restores native size`() {
        // STANDARD & HIGH_END under normal conditions remain at native 1.0f with NO_OP.
        val standardState = GlesSurfaceScaleState()
        standardState.onSurfaceChanged(1080, 2400)
        assertEquals(
            GlesSurfaceScaleAction.NO_OP,
            standardState.resolveAction(
                deviceTier = DeviceTier.STANDARD,
                batterySaverEnabled = false,
                pictureInPictureMode = false,
                thermalTier = ThermalHeadroomTier.NORMAL,
            ),
        )
        assertFalse(standardState.fixedSizeApplied)

        // Enabling Battery Saver on STANDARD scales down to 0.72f.
        assertEquals(
            GlesSurfaceScaleAction.SET_FIXED_SIZE,
            standardState.resolveAction(
                deviceTier = DeviceTier.STANDARD,
                batterySaverEnabled = true,
                pictureInPictureMode = false,
                thermalTier = ThermalHeadroomTier.NORMAL,
            ),
        )
        assertEquals(778, standardState.appliedFixedWidth)
        assertEquals(1728, standardState.appliedFixedHeight)

        // Echoed surfaceChanged at the scaled dimensions must preserve native 1080x2400.
        standardState.onSurfaceChanged(778, 1728)
        assertEquals(1080, standardState.nativeWidth)
        assertEquals(2400, standardState.nativeHeight)
        assertEquals(
            GlesSurfaceScaleAction.NO_OP,
            standardState.resolveAction(
                deviceTier = DeviceTier.STANDARD,
                batterySaverEnabled = true,
                pictureInPictureMode = false,
                thermalTier = ThermalHeadroomTier.NORMAL,
            ),
        )

        // Entering PiP tightens scale further to 0.65f.
        assertEquals(
            GlesSurfaceScaleAction.SET_FIXED_SIZE,
            standardState.resolveAction(
                deviceTier = DeviceTier.STANDARD,
                batterySaverEnabled = false,
                pictureInPictureMode = true,
                thermalTier = ThermalHeadroomTier.NORMAL,
            ),
        )
        assertEquals(702, standardState.appliedFixedWidth)
        assertEquals(1560, standardState.appliedFixedHeight)

        // Thermal throttling scales to 0.72f even when PiP and Battery Saver are off.
        assertEquals(
            WorldRenderOptimization.THERMAL_PROTECT_MAX_RES_SCALE,
            resolveGlesSurfaceScale(
                deviceTier = DeviceTier.HIGH_END,
                thermalTier = ThermalHeadroomTier.THROTTLED,
            ),
            1e-4f,
        )
        assertEquals(
            GlesSurfaceScaleAction.SET_FIXED_SIZE,
            standardState.resolveAction(
                deviceTier = DeviceTier.STANDARD,
                batterySaverEnabled = false,
                pictureInPictureMode = false,
                thermalTier = ThermalHeadroomTier.THROTTLED,
            ),
        )
        assertEquals(778, standardState.appliedFixedWidth)
        assertEquals(1728, standardState.appliedFixedHeight)

        // Clearing all scaling conditions restores native dimensions once, then stays NO_OP.
        assertEquals(
            GlesSurfaceScaleAction.RESTORE_NATIVE,
            standardState.resolveAction(
                deviceTier = DeviceTier.STANDARD,
                batterySaverEnabled = false,
                pictureInPictureMode = false,
                thermalTier = ThermalHeadroomTier.NORMAL,
            ),
        )
        assertFalse(standardState.fixedSizeApplied)
        assertEquals(
            GlesSurfaceScaleAction.NO_OP,
            standardState.resolveAction(
                deviceTier = DeviceTier.STANDARD,
                batterySaverEnabled = false,
                pictureInPictureMode = false,
                thermalTier = ThermalHeadroomTier.NORMAL,
            ),
        )

        // CONSTRAINED scales to 0.80f immediately and reset() clears dimensions on surfaceDestroyed.
        val constrainedState = GlesSurfaceScaleState()
        constrainedState.onSurfaceChanged(1080, 2400)
        assertEquals(
            GlesSurfaceScaleAction.SET_FIXED_SIZE,
            constrainedState.resolveAction(
                deviceTier = DeviceTier.CONSTRAINED,
                batterySaverEnabled = false,
                pictureInPictureMode = false,
                thermalTier = ThermalHeadroomTier.NORMAL,
            ),
        )
        assertEquals(864, constrainedState.appliedFixedWidth)
        assertEquals(1920, constrainedState.appliedFixedHeight)
        constrainedState.reset()
        assertFalse(constrainedState.fixedSizeApplied)
        assertEquals(0, constrainedState.nativeWidth)
        assertEquals(0, constrainedState.nativeHeight)
    }

    @Test
    fun `resolveQualityPostOptions enables TAA motion vectors with 0_08f feedback and falls back to 0_12f when unsupported or throttled`() {
        val taaSettings = PlanetRenderSettings.DEFAULT.copy(antiAliasingMode = AntiAliasingMode.TAA)

        val supported = PlanetRendererConfig.resolveQualityPostOptions(
            settings = taaSettings,
            postProcessingActive = true,
            motionVectorsSupported = true,
        )
        assertTrue(supported.taaEnabled)
        assertTrue(supported.taaMotionVectorsEnabled)
        assertEquals(
            WorldRenderOptimization.DEFAULT_TAA_FEEDBACK_WITH_MOTION_VECTORS,
            supported.taaFeedback,
            1e-4f,
        )

        val unsupportedFeatureLevel = PlanetRendererConfig.resolveQualityPostOptions(
            settings = taaSettings,
            postProcessingActive = true,
            motionVectorsSupported = false,
        )
        assertTrue(unsupportedFeatureLevel.taaEnabled)
        assertFalse(unsupportedFeatureLevel.taaMotionVectorsEnabled)
        assertEquals(
            WorldRenderOptimization.DEFAULT_TAA_FEEDBACK_WITHOUT_MOTION_VECTORS,
            unsupportedFeatureLevel.taaFeedback,
            1e-4f,
        )

        val noPost = PlanetRendererConfig.resolveQualityPostOptions(
            settings = taaSettings,
            postProcessingActive = false,
            motionVectorsSupported = true,
        )
        assertFalse(noPost.taaEnabled)
        assertFalse(noPost.taaMotionVectorsEnabled)
        assertEquals(
            WorldRenderOptimization.DEFAULT_TAA_FEEDBACK_WITHOUT_MOTION_VECTORS,
            noPost.taaFeedback,
            1e-4f,
        )

        for (mode in listOf(AntiAliasingMode.NONE, AntiAliasingMode.FXAA, AntiAliasingMode.MSAA_4X)) {
            val nonTaa = PlanetRendererConfig.resolveQualityPostOptions(
                settings = PlanetRenderSettings.DEFAULT.copy(antiAliasingMode = mode),
                postProcessingActive = true,
                motionVectorsSupported = true,
            )
            assertFalse("$mode must disable motion vectors", nonTaa.taaMotionVectorsEnabled)
            assertEquals(
                WorldRenderOptimization.DEFAULT_TAA_FEEDBACK_WITHOUT_MOTION_VECTORS,
                nonTaa.taaFeedback,
                1e-4f,
            )
        }

        val batterySaver = PlanetRendererConfig.resolveQualityPostOptions(
            settings = taaSettings.copy(batterySaverEnabled = true),
            motionVectorsSupported = true,
        )
        assertFalse(batterySaver.taaEnabled)
        assertFalse(batterySaver.taaMotionVectorsEnabled)
        assertEquals(
            WorldRenderOptimization.DEFAULT_TAA_FEEDBACK_WITHOUT_MOTION_VECTORS,
            batterySaver.taaFeedback,
            1e-4f,
        )

        val thermal = PlanetRendererConfig.resolveQualityPostOptions(
            settings = taaSettings,
            thermalThrottling = true,
            motionVectorsSupported = true,
        )
        assertFalse(thermal.taaEnabled)
        assertFalse(thermal.taaMotionVectorsEnabled)
        assertEquals(
            WorldRenderOptimization.DEFAULT_TAA_FEEDBACK_WITHOUT_MOTION_VECTORS,
            thermal.taaFeedback,
            1e-4f,
        )
    }

    @Test
    fun `PlanetRendererConfig resolves shared preset-tiered TAA quality plan and skips unchanged updates`() {
        val highSettings = PlanetRenderSettings.DEFAULT.copy(
            drawDistanceMeters = GraphicsPreset.HIGH.drawDistanceMeters,
            maxDrawnObjects = GraphicsPreset.HIGH.maxDrawnObjects,
            lodFactor = GraphicsPreset.HIGH.lodFactor,
            antiAliasingMode = AntiAliasingMode.TAA,
        )
        val highPost = PlanetRendererConfig.resolveQualityPostOptions(
            settings = highSettings,
            deviceTier = DeviceTier.STANDARD,
        )
        val highTaa = PlanetRendererConfig.resolveViewTaaPlan(highPost, antiAliasingEnabled = true)
        assertTrue(highTaa.enabled)
        assertTrue(highTaa.preventFlickering)
        assertEquals(FilamentTaaBoxType.AABB_VARIANCE, highTaa.boxType)
        assertEquals(FilamentRenderPolicy.HIGH_TAA_VARIANCE_GAMMA, highTaa.varianceGamma, 1e-4f)
        assertFalse(highTaa.depthDisocclusion)
        assertEquals(FilamentRenderPolicy.TAA_NATIVE_SHARPNESS, highTaa.sharpness, 1e-4f)

        val ultraSettings = PlanetRenderSettings.DEFAULT.copy(
            drawDistanceMeters = GraphicsPreset.ULTRA.drawDistanceMeters,
            maxDrawnObjects = GraphicsPreset.ULTRA.maxDrawnObjects,
            lodFactor = GraphicsPreset.ULTRA.lodFactor,
            antiAliasingMode = AntiAliasingMode.TAA,
        )
        val ultraDynResPost = PlanetRendererConfig.resolveQualityPostOptions(
            settings = ultraSettings,
            dynamicResolutionActive = true,
            fsrUpscalingActive = false,
            deviceTier = DeviceTier.HIGH_END,
        )
        val ultraTaa = PlanetRendererConfig.resolveViewTaaPlan(ultraDynResPost, antiAliasingEnabled = true)
        assertTrue(ultraTaa.enabled)
        assertTrue(ultraTaa.preventFlickering)
        assertEquals(FilamentTaaBoxType.AABB_VARIANCE, ultraTaa.boxType)
        assertEquals(FilamentRenderPolicy.ULTRA_TAA_VARIANCE_GAMMA, ultraTaa.varianceGamma, 1e-4f)
        assertTrue(ultraTaa.depthDisocclusion)
        assertEquals(FilamentRenderPolicy.DEFAULT_TAA_UPSCALING_FACTOR, ultraTaa.upscaling, 1e-4f)
        assertEquals(FilamentRenderPolicy.TAA_UPSCALING_SHARPNESS, ultraTaa.sharpness, 1e-4f)

        // Unchanged TAA plan does not re-apply view.temporalAntiAliasingOptions.
        assertFalse(FilamentRenderPolicy.shouldUpdateTaaOptions(ultraTaa, ultraTaa.copy()))

        // FSR active suppresses TAA sharpness to 0.0f.
        val ultraFsrPost = PlanetRendererConfig.resolveQualityPostOptions(
            settings = ultraSettings,
            dynamicResolutionActive = true,
            fsrUpscalingActive = true,
            deviceTier = DeviceTier.HIGH_END,
        )
        val ultraFsrTaa = PlanetRendererConfig.resolveViewTaaPlan(ultraFsrPost, antiAliasingEnabled = true)
        assertEquals(0.0f, ultraFsrTaa.sharpness, 1e-4f)
        assertEquals(FilamentRenderPolicy.DISABLED_TAA_UPSCALING_FACTOR, ultraFsrTaa.upscaling, 1e-4f)

        // Profile AA disabled or CONSTRAINED tier disables TAA cleanly.
        assertEquals(
            FilamentTaaQualityPlan.DISABLED,
            PlanetRendererConfig.resolveViewTaaPlan(ultraDynResPost, antiAliasingEnabled = false),
        )
        val constrainedPost = PlanetRendererConfig.resolveQualityPostOptions(
            settings = ultraSettings,
            dynamicResolutionActive = true,
            deviceTier = DeviceTier.CONSTRAINED,
        )
        assertEquals(
            FilamentTaaQualityPlan.DISABLED,
            PlanetRendererConfig.resolveViewTaaPlan(constrainedPost, antiAliasingEnabled = true),
        )
    }
}
