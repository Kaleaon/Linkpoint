package app.linkpoint.viewer.ui

import app.linkpoint.core.DeviceTier
import app.linkpoint.viewer.world.AntiAliasingMode
import app.linkpoint.viewer.world.FilamentBackendApi
import app.linkpoint.viewer.world.FilamentGraphicsApi
import app.linkpoint.viewer.world.PlanetRenderSettings
import app.linkpoint.viewer.world.RenderBackendProbe
import app.linkpoint.viewer.world.RenderBackendStatus
import app.linkpoint.viewer.world.RenderEngineBackend
import app.linkpoint.viewer.world.SsaoQuality
import app.linkpoint.viewer.world.VulkanCapabilityInfo
import app.linkpoint.viewer.world.evaluatePlanetPreFlight
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RenderBackendCapabilitiesTest {

    private fun resolveAppSource(relativePath: String): String {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/$relativePath"),
            File("app/src/main/kotlin/app/linkpoint/viewer/$relativePath"),
        )
        return candidates.first { it.isFile }.readText()
    }

    @Test
    fun filamentEnablesAllCapabilitiesWithoutBadgesOrGlesNotice() {
        val cap = resolveRenderBackendCapabilities(
            RenderBackendStatus(
                requestedBackend = RenderEngineBackend.FILAMENT,
                activeBackend = RenderEngineBackend.FILAMENT,
                detectedGlesMajor = 3,
                detectedGlesMinor = 2,
            ),
        )

        assertFalse(cap.isGlesActive)
        assertFalse(cap.isGles2Only)
        assertTrue(cap.sunMoonEnabled)
        assertTrue(cap.projectorsEnabled)
        assertTrue(cap.dynamicResolutionEnabled)
        assertTrue(cap.dynamicSkyIblEnabled)
        assertTrue(cap.auroraWeatherEnabled)
        assertTrue(cap.cinematicLookEnabled)

        assertNull(cap.sunMoonBadge)
        assertNull(cap.projectorsBadge)
        assertNull(cap.dynamicResolutionBadge)
        assertNull(cap.dynamicResolutionUnsupportedSummary)
        assertNull(cap.dynamicSkyIblBadge)
        assertNull(cap.dynamicSkyIblUnsupportedSummary)
        assertNull(cap.auroraWeatherBadge)
        assertNull(cap.cinematicLookBadge)
        assertNull(cap.phototoolsGlesNotice)
        assertNull(cap.statusLine)
        assertEquals(2, cap.effectiveSelectedDetail(2))
    }

    @Test
    fun openGlEs3DisablesFilamentOnlyControlsWithBadgesAndNotice() {
        val cap = resolveRenderBackendCapabilities(
            RenderBackendStatus(
                requestedBackend = RenderEngineBackend.OPENGL_ES,
                activeBackend = RenderEngineBackend.OPENGL_ES,
                detectedGlesMajor = 3,
                detectedGlesMinor = 2,
            ),
        )

        assertTrue(cap.isGlesActive)
        assertFalse(cap.isGles2Only)
        assertTrue(cap.sunMoonEnabled)
        assertFalse(cap.projectorsEnabled)
        assertTrue(cap.dynamicResolutionEnabled)
        assertFalse(cap.dynamicSkyIblEnabled)
        assertTrue(cap.auroraWeatherEnabled)
        assertTrue(cap.cinematicLookEnabled)

        assertNull(cap.sunMoonBadge)
        assertEquals("Filament only", cap.projectorsBadge)
        assertNull(cap.dynamicResolutionBadge)
        assertEquals("Filament only", cap.dynamicSkyIblBadge)
        assertNull(cap.auroraWeatherBadge)
        assertNull(cap.cinematicLookBadge)
        assertNull(cap.dynamicResolutionUnsupportedSummary)
        assertNotNull(cap.dynamicSkyIblUnsupportedSummary)
        assertEquals(
            "OpenGL ES active · Sky IBL and spot projectors require Filament PBR",
            cap.phototoolsGlesNotice,
        )
        assertEquals(1, cap.effectiveSelectedDetail(2))
    }

    @Test
    fun openGlEs2AlsoDisablesSunMoonShadows() {
        val cap = resolveRenderBackendCapabilities(
            RenderBackendStatus(
                requestedBackend = RenderEngineBackend.OPENGL_ES,
                activeBackend = RenderEngineBackend.OPENGL_ES,
                detectedGlesMajor = 2,
                detectedGlesMinor = 0,
            ),
        )

        assertTrue(cap.isGlesActive)
        assertTrue(cap.isGles2Only)
        assertFalse(cap.sunMoonEnabled)
        assertFalse(cap.projectorsEnabled)
        assertFalse(cap.dynamicResolutionEnabled)
        assertFalse(cap.dynamicSkyIblEnabled)
        assertTrue(cap.auroraWeatherEnabled)
        assertFalse(cap.cinematicLookEnabled)
        assertEquals("ES 3.0+", cap.sunMoonBadge)
        assertEquals("ES 3.0+", cap.dynamicResolutionBadge)
        assertNotNull(cap.dynamicResolutionUnsupportedSummary)
        assertEquals("Filament only", cap.dynamicSkyIblBadge)
        assertNull(cap.auroraWeatherBadge)
        assertEquals("ES 3.0+", cap.cinematicLookBadge)
        assertEquals(
            "OpenGL ES 2.0 active · Dynamic resolution requires ES 3.0+; Sky IBL and spot projectors require Filament PBR",
            cap.phototoolsGlesNotice,
        )
        assertEquals(0, cap.effectiveSelectedDetail(2))
    }

    @Test
    fun glesControlsAndPhototoolsCallbacksStayWired() {
        val accessibleControls = resolveAppSource("ui/components/AccessibleControls.kt")
        assertTrue(
            "ThemedSwitchRow must accept titleAccessory slot",
            accessibleControls.contains("fun ThemedSwitchRow(") &&
                accessibleControls.contains("titleAccessory: (@Composable () -> Unit)? = null"),
        )

        val graphicsSettings = resolveAppSource("ui/GraphicsSettingsSection.kt")
        assertTrue(
            "GraphicsSettingsSection must gate dynamic resolution on backendCap.dynamicResolutionEnabled",
            graphicsSettings.contains("backendCap.dynamicResolutionEnabled") &&
                graphicsSettings.contains("backendCap.dynamicResolutionBadge"),
        )
        assertTrue(
            "GraphicsSettingsSection must gate dynamic sky IBL on backendCap.dynamicSkyIblEnabled",
            graphicsSettings.contains("backendCap.dynamicSkyIblEnabled") &&
                graphicsSettings.contains("backendCap.dynamicSkyIblBadge"),
        )

        val phototools = resolveAppSource("ui/PhototoolsDrawer.kt")
        assertTrue("PhototoolsDrawer must observe host.renderBackendStatus", phototools.contains("host.renderBackendStatus"))
        assertTrue("PhototoolsDrawer must render phototools_gles_notice", phototools.contains("phototools_gles_notice"))
        assertTrue("PhototoolsDrawer must render capability chip", phototools.contains("phototools_backend_capability_chip"))
        assertTrue("PhototoolsDrawer must gate offscreen grading/DoF on offscreenPostEnabled", phototools.contains("enabled = offscreenPostEnabled"))
        assertTrue("PhototoolsDrawer must share host.phototoolsSkyState", phototools.contains("host.phototoolsSkyState"))
        assertTrue("PhototoolsDrawer must write via host.setPhototoolsSkyPreset", phototools.contains("host.setPhototoolsSkyPreset("))

        val worldScreen = resolveAppSource("ui/WorldScreen.kt")
        assertTrue("WorldScreen must pass selectedFormat to PhototoolsDrawer", worldScreen.contains("selectedFormat = selectedSnapshotFormat"))
        assertTrue("WorldScreen must pass selectedResolution to PhototoolsDrawer", worldScreen.contains("selectedResolution = selectedSnapshotResolution"))
        assertTrue("WorldScreen must pass onSelectFormat to PhototoolsDrawer", worldScreen.contains("onSelectFormat = { selectedSnapshotFormat = it }"))
        assertTrue("WorldScreen must pass onSelectResolution to PhototoolsDrawer", worldScreen.contains("onSelectResolution = { selectedSnapshotResolution = it }"))
        assertTrue(
            "WorldScreen must pass onOpenEepEditor to PhototoolsDrawer",
            worldScreen.contains("onOpenEepEditor = {") && worldScreen.contains("activeTool = ActiveWorldTool.EEP_EDITOR"),
        )
        assertTrue(
            "WorldScreen must capture 2D snapshots with SnapshotCapture.save2dSnapshot and SnapshotCapture.captureSurfaceBitmap",
            worldScreen.contains("SnapshotCapture.save2dSnapshot(") &&
                worldScreen.contains("SnapshotCapture.captureSurfaceBitmap("),
        )
        assertTrue("WorldScreen must mount EepEditorDialog", worldScreen.contains("EepEditorDialog("))

        val quickPrefs = resolveAppSource("ui/QuickPrefsDrawer.kt")
        assertTrue("QuickPrefsDrawer must include Golden Hour preset for sky state sync", quickPrefs.contains("\"Golden Hour\""))
    }

    @Test
    fun graphicsControlCapabilitiesFilamentStandardEnablesAllControlsWithoutCapBadges() {
        val status = RenderBackendStatus(
            requestedBackend = RenderEngineBackend.FILAMENT,
            activeBackend = RenderEngineBackend.FILAMENT,
            detectedGlesMajor = 3,
            detectedGlesMinor = 2,
        )
        val cap = resolveGraphicsControlCapabilities(
            status = status,
            deviceTier = DeviceTier.STANDARD,
            batterySaverEnabled = false,
        )

        assertTrue(cap.dynamicResolutionEnabled)
        assertFalse(cap.dynamicResolutionLockedOn)
        assertNull(cap.dynamicResolutionBadgeKey)
        assertTrue(cap.effectiveDynamicResolutionChecked(true))
        assertFalse(cap.effectiveDynamicResolutionChecked(false))
        assertEquals(DynamicResolutionSummaryKey.ENABLED, cap.dynamicResolutionSummaryKey(true))
        assertEquals(DynamicResolutionSummaryKey.DISABLED, cap.dynamicResolutionSummaryKey(false))

        assertTrue(cap.optionalPostFxEnabled)
        assertNull(cap.optionalPostFxBadgeKey)
        assertTrue(cap.glowBloomEnabled)
        assertTrue(cap.effectiveGlowBloomChecked(true))
        assertFalse(cap.effectiveGlowBloomChecked(false))
        assertEquals(GlowBloomSummaryKey.ENABLED, cap.glowBloomSummaryKey(true))
        assertEquals(GlowBloomSummaryKey.DISABLED, cap.glowBloomSummaryKey(false))
        assertTrue(cap.isBloomStrengthEnabled(rawGlowOn = true))
        assertFalse(cap.isBloomStrengthEnabled(rawGlowOn = false))
        assertEquals(BloomStrengthSummaryKey.ENABLED, cap.bloomStrengthSummaryKey(true))
        assertEquals(BloomStrengthSummaryKey.NEEDS_GLOW, cap.bloomStrengthSummaryKey(false))

        assertTrue(cap.godRaysEnabled)
        assertTrue(cap.effectiveGodRaysChecked(true))
        assertEquals(OptionalPostFxSummaryKey.AVAILABLE, cap.godRaysSummaryKey)
        assertTrue(cap.skyAuroraEnabled)
        assertTrue(cap.effectiveSkyAuroraChecked(true))
        assertEquals(OptionalPostFxSummaryKey.AVAILABLE, cap.skyAuroraSummaryKey)
        assertNull(cap.phototoolsPostFxNoticeKey)

        assertTrue(cap.heavyPostAndAaEnabled)
        for (mode in AntiAliasingMode.entries) {
            assertTrue(cap.isAntiAliasingModeEnabled(mode))
            assertEquals(mode, cap.effectiveAntiAliasingMode(mode))
        }
        assertNull(cap.antiAliasingBadgeKey)
        assertEquals(AntiAliasingSummaryKey.AVAILABLE, cap.antiAliasingSummaryKey)

        assertTrue(cap.ssaoEnabled)
        assertNull(cap.ssaoBadgeKey)
        assertEquals(SsaoSummaryKey.AVAILABLE, cap.ssaoSummaryKey)
        assertEquals(SsaoQuality.HIGH, cap.effectiveSsaoQuality(SsaoQuality.HIGH))

        assertTrue(cap.isSsrEnabled(dynamicSkyIbl = true))
        assertFalse(cap.isSsrEnabled(dynamicSkyIbl = false))
        assertTrue(cap.effectiveSsrChecked(rawSsrEnabled = true, dynamicSkyIbl = true))
        assertFalse(cap.effectiveSsrChecked(rawSsrEnabled = true, dynamicSkyIbl = false))
        assertEquals(SsrSummaryKey.ENABLED, cap.ssrSummaryKey(rawSsrEnabled = true, dynamicSkyIbl = true))
        assertEquals(SsrSummaryKey.NEEDS_IBL, cap.ssrSummaryKey(rawSsrEnabled = true, dynamicSkyIbl = false))
        assertNull(cap.phototoolsQualityNoteKey)
    }

    @Test
    fun graphicsControlCapabilitiesFilamentConstrainedGatesTierCappedControlsAndKeepsNoneAndFxaa() {
        val status = RenderBackendStatus(
            requestedBackend = RenderEngineBackend.FILAMENT,
            activeBackend = RenderEngineBackend.FILAMENT,
            detectedGlesMajor = 3,
            detectedGlesMinor = 2,
        )
        val cap = resolveGraphicsControlCapabilities(
            status = status,
            deviceTier = DeviceTier.CONSTRAINED,
            batterySaverEnabled = false,
        )

        assertFalse(cap.dynamicResolutionEnabled)
        assertTrue(cap.dynamicResolutionLockedOn)
        assertEquals(GraphicsCapabilityBadgeKey.CONSTRAINED_TIER, cap.dynamicResolutionBadgeKey)
        assertEquals(55, cap.dynamicResolutionMinScalePercent)
        assertEquals(80, cap.dynamicResolutionMaxScalePercent)
        assertTrue(cap.effectiveDynamicResolutionChecked(false))
        assertEquals(DynamicResolutionSummaryKey.CONSTRAINED_TIER, cap.dynamicResolutionSummaryKey(false))

        assertFalse(cap.optionalPostFxEnabled)
        assertEquals(GraphicsCapabilityBadgeKey.CONSTRAINED_TIER, cap.optionalPostFxBadgeKey)
        assertFalse(cap.glowBloomEnabled)
        assertFalse(cap.effectiveGlowBloomChecked(true))
        assertEquals(GlowBloomSummaryKey.CONSTRAINED_TIER, cap.glowBloomSummaryKey(true))
        assertFalse(cap.isBloomStrengthEnabled(rawGlowOn = true))
        assertEquals(BloomStrengthSummaryKey.CONSTRAINED_TIER, cap.bloomStrengthSummaryKey(true))

        assertFalse(cap.godRaysEnabled)
        assertFalse(cap.effectiveGodRaysChecked(true))
        assertEquals(OptionalPostFxSummaryKey.CONSTRAINED_TIER, cap.godRaysSummaryKey)
        assertFalse(cap.skyAuroraEnabled)
        assertFalse(cap.effectiveSkyAuroraChecked(true))
        assertEquals(OptionalPostFxSummaryKey.CONSTRAINED_TIER, cap.skyAuroraSummaryKey)
        assertEquals(PhototoolsPostFxNoticeKey.CONSTRAINED_TIER, cap.phototoolsPostFxNoticeKey)

        assertFalse(cap.heavyPostAndAaEnabled)
        assertTrue(cap.isAntiAliasingModeEnabled(AntiAliasingMode.NONE))
        assertTrue(cap.isAntiAliasingModeEnabled(AntiAliasingMode.FXAA))
        assertFalse(cap.isAntiAliasingModeEnabled(AntiAliasingMode.TAA))
        assertFalse(cap.isAntiAliasingModeEnabled(AntiAliasingMode.MSAA_4X))
        assertEquals(AntiAliasingMode.NONE, cap.effectiveAntiAliasingMode(AntiAliasingMode.TAA))
        assertEquals(AntiAliasingMode.NONE, cap.effectiveAntiAliasingMode(AntiAliasingMode.MSAA_4X))
        assertEquals(AntiAliasingMode.FXAA, cap.effectiveAntiAliasingMode(AntiAliasingMode.FXAA))
        assertEquals(GraphicsCapabilityBadgeKey.CONSTRAINED_TIER, cap.antiAliasingBadgeKey)
        assertEquals(AntiAliasingSummaryKey.CONSTRAINED_TIER, cap.antiAliasingSummaryKey)

        assertFalse(cap.ssaoEnabled)
        assertEquals(SsaoQuality.OFF, cap.effectiveSsaoQuality(SsaoQuality.HIGH))
        assertEquals(GraphicsCapabilityBadgeKey.CONSTRAINED_TIER, cap.ssaoBadgeKey)
        assertEquals(SsaoSummaryKey.CONSTRAINED_TIER, cap.ssaoSummaryKey)

        assertFalse(cap.isSsrEnabled(dynamicSkyIbl = true))
        assertFalse(cap.effectiveSsrChecked(rawSsrEnabled = true, dynamicSkyIbl = true))
        assertEquals(GraphicsCapabilityBadgeKey.CONSTRAINED_TIER, cap.ssrBadgeKey)
        assertEquals(SsrSummaryKey.CONSTRAINED_TIER, cap.ssrSummaryKey(rawSsrEnabled = true, dynamicSkyIbl = true))
        assertEquals(PhototoolsQualityNoteKey.CONSTRAINED_TIER, cap.phototoolsQualityNoteKey)
    }

    @Test
    fun graphicsControlCapabilitiesPrecedenceRespectsEs2AndBatterySaverOverConstrainedTier() {
        val gles2Status = RenderBackendStatus(
            requestedBackend = RenderEngineBackend.OPENGL_ES,
            activeBackend = RenderEngineBackend.OPENGL_ES,
            detectedGlesMajor = 2,
            detectedGlesMinor = 0,
        )
        val gles2Cap = resolveGraphicsControlCapabilities(
            status = gles2Status,
            deviceTier = DeviceTier.CONSTRAINED,
            batterySaverEnabled = true,
        )
        assertFalse(gles2Cap.dynamicResolutionEnabled)
        assertFalse(gles2Cap.dynamicResolutionLockedOn)
        assertFalse(gles2Cap.effectiveDynamicResolutionChecked(true))
        assertEquals(GraphicsCapabilityBadgeKey.ES_3_0_PLUS, gles2Cap.dynamicResolutionBadgeKey)
        assertEquals(DynamicResolutionSummaryKey.UNSUPPORTED_ES2, gles2Cap.dynamicResolutionSummaryKey(true))
        assertEquals(GraphicsCapabilityBadgeKey.FILAMENT_ONLY, gles2Cap.antiAliasingBadgeKey)
        assertFalse(gles2Cap.isAntiAliasingModeEnabled(AntiAliasingMode.FXAA))
        assertEquals(GraphicsCapabilityBadgeKey.BATTERY_SAVER, gles2Cap.glowBloomBadgeKey)

        val filamentStatus = RenderBackendStatus(
            requestedBackend = RenderEngineBackend.FILAMENT,
            activeBackend = RenderEngineBackend.FILAMENT,
            detectedGlesMajor = 3,
            detectedGlesMinor = 2,
        )
        val batteryCap = resolveGraphicsControlCapabilities(
            status = filamentStatus,
            deviceTier = DeviceTier.CONSTRAINED,
            batterySaverEnabled = true,
        )
        assertFalse(batteryCap.dynamicResolutionEnabled)
        assertTrue(batteryCap.effectiveDynamicResolutionChecked(false))
        assertEquals(GraphicsCapabilityBadgeKey.BATTERY_SAVER, batteryCap.dynamicResolutionBadgeKey)
        assertEquals(DynamicResolutionSummaryKey.BATTERY_SAVER, batteryCap.dynamicResolutionSummaryKey(false))
        assertEquals(GraphicsCapabilityBadgeKey.BATTERY_SAVER, batteryCap.glowBloomBadgeKey)
        assertEquals(GlowBloomSummaryKey.BATTERY_SAVER, batteryCap.glowBloomSummaryKey(true))
        assertEquals(BloomStrengthSummaryKey.BATTERY_SAVER, batteryCap.bloomStrengthSummaryKey(true))
        assertEquals(OptionalPostFxSummaryKey.BATTERY_SAVER, batteryCap.godRaysSummaryKey)
        assertEquals(OptionalPostFxSummaryKey.BATTERY_SAVER, batteryCap.skyAuroraSummaryKey)
        assertEquals(PhototoolsPostFxNoticeKey.BATTERY_SAVER, batteryCap.phototoolsPostFxNoticeKey)
        assertEquals(GraphicsCapabilityBadgeKey.BATTERY_SAVER, batteryCap.antiAliasingBadgeKey)
        assertEquals(AntiAliasingSummaryKey.BATTERY_SAVER, batteryCap.antiAliasingSummaryKey)
        assertEquals(SsaoSummaryKey.BATTERY_SAVER, batteryCap.ssaoSummaryKey)
        assertEquals(SsrSummaryKey.BATTERY_SAVER, batteryCap.ssrSummaryKey(rawSsrEnabled = true, dynamicSkyIbl = true))
        assertEquals(PhototoolsQualityNoteKey.BATTERY_SAVER, batteryCap.phototoolsQualityNoteKey)
        assertTrue(batteryCap.isAntiAliasingModeEnabled(AntiAliasingMode.NONE))
        assertTrue(batteryCap.isAntiAliasingModeEnabled(AntiAliasingMode.FXAA))
        assertFalse(batteryCap.isAntiAliasingModeEnabled(AntiAliasingMode.TAA))
        assertFalse(batteryCap.isAntiAliasingModeEnabled(AntiAliasingMode.MSAA_4X))
    }

    @Test
    fun graphicsControlCapabilitiesAutoDisablesPbrOnVulkanBelow12AndAllowsToggleOnVulkan12Plus() {
        val vk112Status = RenderBackendStatus(
            requestedBackend = RenderEngineBackend.FILAMENT,
            activeBackend = RenderEngineBackend.FILAMENT,
            activeFilamentApi = FilamentBackendApi.VULKAN,
            detectedGlesMajor = 3,
            detectedGlesMinor = 2,
            vulkanCapability = VulkanCapabilityInfo(
                supported = true,
                major = 1,
                minor = 1,
                patch = 2,
                hardwareLevel = 1,
                sdkInt = 33,
            ),
        )
        val vk112Cap = resolveGraphicsControlCapabilities(status = vk112Status)
        assertTrue(vk112Cap.pbrAutoDisabledForVulkan)
        assertFalse(vk112Cap.pbrMaterialsControlEnabled)
        assertEquals(GraphicsCapabilityBadgeKey.VULKAN_BELOW_1_2, vk112Cap.pbrMaterialsBadgeKey)
        assertFalse(vk112Cap.effectivePbrMaterialsChecked(rawEnabled = true))
        assertEquals(PbrMaterialsSummaryKey.VULKAN_BELOW_1_2, vk112Cap.pbrMaterialsSummaryKey(rawEnabled = true))

        val vk112FilamentGlesCap = resolveGraphicsControlCapabilities(
            status = vk112Status.copy(activeFilamentApi = FilamentBackendApi.OPENGL_ES),
        )
        assertFalse(vk112FilamentGlesCap.pbrAutoDisabledForVulkan)
        assertTrue(vk112FilamentGlesCap.pbrMaterialsControlEnabled)
        assertNull(vk112FilamentGlesCap.pbrMaterialsBadgeKey)
        assertTrue(vk112FilamentGlesCap.effectivePbrMaterialsChecked(rawEnabled = true))

        val vk112StandaloneGlesCap = resolveGraphicsControlCapabilities(
            status = vk112Status.copy(
                activeBackend = RenderEngineBackend.OPENGL_ES,
                activeFilamentApi = FilamentBackendApi.OPENGL_ES,
            ),
        )
        assertFalse(vk112StandaloneGlesCap.pbrAutoDisabledForVulkan)
        assertTrue(vk112StandaloneGlesCap.pbrMaterialsControlEnabled)
        assertNull(vk112StandaloneGlesCap.pbrMaterialsBadgeKey)
        assertTrue(vk112StandaloneGlesCap.effectivePbrMaterialsChecked(rawEnabled = true))

        val vk12Status = vk112Status.copy(
            vulkanCapability = vk112Status.vulkanCapability.copy(major = 1, minor = 2, patch = 0),
        )
        val vk12Cap = resolveGraphicsControlCapabilities(status = vk12Status)
        assertFalse(vk12Cap.pbrAutoDisabledForVulkan)
        assertTrue(vk12Cap.pbrMaterialsControlEnabled)
        assertNull(vk12Cap.pbrMaterialsBadgeKey)
        assertTrue(vk12Cap.effectivePbrMaterialsChecked(rawEnabled = true))
        assertFalse(vk12Cap.effectivePbrMaterialsChecked(rawEnabled = false))
        assertEquals(PbrMaterialsSummaryKey.ENABLED, vk12Cap.pbrMaterialsSummaryKey(rawEnabled = true))
        assertEquals(PbrMaterialsSummaryKey.DISABLED, vk12Cap.pbrMaterialsSummaryKey(rawEnabled = false))
    }

    @Test
    fun graphicsControlCapabilitiesGatesPredictivePreloadAndShadowDetailAcrossBackendsAndTiers() {
        val filamentStatus = RenderBackendStatus(
            requestedBackend = RenderEngineBackend.FILAMENT,
            activeBackend = RenderEngineBackend.FILAMENT,
            detectedGlesMajor = 3,
            detectedGlesMinor = 2,
        )
        val gles3Status = RenderBackendStatus(
            requestedBackend = RenderEngineBackend.OPENGL_ES,
            activeBackend = RenderEngineBackend.OPENGL_ES,
            detectedGlesMajor = 3,
            detectedGlesMinor = 2,
        )
        val gles2Status = RenderBackendStatus(
            requestedBackend = RenderEngineBackend.OPENGL_ES,
            activeBackend = RenderEngineBackend.OPENGL_ES,
            detectedGlesMajor = 2,
            detectedGlesMinor = 0,
        )

        // Filament STANDARD and HIGH_END without Battery Saver: all preload and shadow controls enabled.
        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            val cap = resolveGraphicsControlCapabilities(
                status = filamentStatus,
                deviceTier = tier,
                batterySaverEnabled = false,
            )
            assertTrue(cap.predictivePreloadEnabled)
            assertNull(cap.predictivePreloadBadgeKey)
            assertTrue(cap.effectivePredictivePreloadChecked(true))
            assertFalse(cap.effectivePredictivePreloadChecked(false))
            assertEquals(PredictivePreloadSummaryKey.ENABLED, cap.predictivePreloadSummaryKey(true))
            assertEquals(PredictivePreloadSummaryKey.DISABLED, cap.predictivePreloadSummaryKey(false))

            assertTrue(cap.sunMoonShadowEnabled)
            assertNull(cap.sunMoonShadowBadgeKey)
            assertEquals(SunMoonShadowSummaryKey.AVAILABLE, cap.sunMoonShadowSummaryKey)
            assertTrue(cap.projectorsShadowEnabled)
            assertNull(cap.projectorsShadowBadgeKey)
            assertEquals(ProjectorsShadowSummaryKey.AVAILABLE, cap.projectorsShadowSummaryKey)
            assertEquals(2, cap.effectiveShadowDetail(2))
            assertEquals(1, cap.effectiveShadowDetail(1))
            assertEquals(0, cap.effectiveShadowDetail(0))
        }

        // Filament CONSTRAINED (no Battery Saver): preload and projectors gated; Sun / Moon stays enabled.
        val filamentConstrained = resolveGraphicsControlCapabilities(
            status = filamentStatus,
            deviceTier = DeviceTier.CONSTRAINED,
            batterySaverEnabled = false,
        )
        assertFalse(filamentConstrained.predictivePreloadEnabled)
        assertEquals(GraphicsCapabilityBadgeKey.CONSTRAINED_TIER, filamentConstrained.predictivePreloadBadgeKey)
        assertFalse(filamentConstrained.effectivePredictivePreloadChecked(true))
        assertEquals(PredictivePreloadSummaryKey.CONSTRAINED_TIER, filamentConstrained.predictivePreloadSummaryKey(true))
        assertTrue(filamentConstrained.sunMoonShadowEnabled)
        assertNull(filamentConstrained.sunMoonShadowBadgeKey)
        assertEquals(SunMoonShadowSummaryKey.AVAILABLE, filamentConstrained.sunMoonShadowSummaryKey)
        assertFalse(filamentConstrained.projectorsShadowEnabled)
        assertEquals(GraphicsCapabilityBadgeKey.CONSTRAINED_TIER, filamentConstrained.projectorsShadowBadgeKey)
        assertEquals(ProjectorsShadowSummaryKey.CONSTRAINED_TIER, filamentConstrained.projectorsShadowSummaryKey)
        assertEquals(1, filamentConstrained.effectiveShadowDetail(2))
        assertEquals(1, filamentConstrained.effectiveShadowDetail(1))
        assertEquals(0, filamentConstrained.effectiveShadowDetail(0))

        // Filament CONSTRAINED + Battery Saver: Battery Saver takes precedence over CONSTRAINED_TIER; Sun / Moon stays enabled.
        val filamentBatteryConstrained = resolveGraphicsControlCapabilities(
            status = filamentStatus,
            deviceTier = DeviceTier.CONSTRAINED,
            batterySaverEnabled = true,
        )
        assertFalse(filamentBatteryConstrained.predictivePreloadEnabled)
        assertEquals(GraphicsCapabilityBadgeKey.BATTERY_SAVER, filamentBatteryConstrained.predictivePreloadBadgeKey)
        assertFalse(filamentBatteryConstrained.effectivePredictivePreloadChecked(true))
        assertEquals(PredictivePreloadSummaryKey.BATTERY_SAVER, filamentBatteryConstrained.predictivePreloadSummaryKey(true))
        assertTrue(filamentBatteryConstrained.sunMoonShadowEnabled)
        assertNull(filamentBatteryConstrained.sunMoonShadowBadgeKey)
        assertEquals(SunMoonShadowSummaryKey.AVAILABLE, filamentBatteryConstrained.sunMoonShadowSummaryKey)
        assertFalse(filamentBatteryConstrained.projectorsShadowEnabled)
        assertEquals(GraphicsCapabilityBadgeKey.BATTERY_SAVER, filamentBatteryConstrained.projectorsShadowBadgeKey)
        assertEquals(ProjectorsShadowSummaryKey.BATTERY_SAVER, filamentBatteryConstrained.projectorsShadowSummaryKey)
        assertEquals(1, filamentBatteryConstrained.effectiveShadowDetail(2))

        // OpenGL ES 3.0 STANDARD without Battery Saver: preload and Sun / Moon enabled; Projectors Filament-only.
        val gles3Standard = resolveGraphicsControlCapabilities(
            status = gles3Status,
            deviceTier = DeviceTier.STANDARD,
            batterySaverEnabled = false,
        )
        assertTrue(gles3Standard.predictivePreloadEnabled)
        assertNull(gles3Standard.predictivePreloadBadgeKey)
        assertTrue(gles3Standard.sunMoonShadowEnabled)
        assertNull(gles3Standard.sunMoonShadowBadgeKey)
        assertEquals(SunMoonShadowSummaryKey.AVAILABLE, gles3Standard.sunMoonShadowSummaryKey)
        assertFalse(gles3Standard.projectorsShadowEnabled)
        assertEquals(GraphicsCapabilityBadgeKey.FILAMENT_ONLY, gles3Standard.projectorsShadowBadgeKey)
        assertEquals(ProjectorsShadowSummaryKey.GLES, gles3Standard.projectorsShadowSummaryKey)
        assertEquals(1, gles3Standard.effectiveShadowDetail(2))

        // OpenGL ES 3.0 CONSTRAINED without Battery Saver: Sun / Moon also disabled with CONSTRAINED_TIER; Projectors stays FILAMENT_ONLY.
        val gles3Constrained = resolveGraphicsControlCapabilities(
            status = gles3Status,
            deviceTier = DeviceTier.CONSTRAINED,
            batterySaverEnabled = false,
        )
        assertFalse(gles3Constrained.predictivePreloadEnabled)
        assertEquals(GraphicsCapabilityBadgeKey.CONSTRAINED_TIER, gles3Constrained.predictivePreloadBadgeKey)
        assertFalse(gles3Constrained.sunMoonShadowEnabled)
        assertEquals(GraphicsCapabilityBadgeKey.CONSTRAINED_TIER, gles3Constrained.sunMoonShadowBadgeKey)
        assertEquals(SunMoonShadowSummaryKey.CONSTRAINED_TIER, gles3Constrained.sunMoonShadowSummaryKey)
        assertFalse(gles3Constrained.projectorsShadowEnabled)
        assertEquals(GraphicsCapabilityBadgeKey.FILAMENT_ONLY, gles3Constrained.projectorsShadowBadgeKey)
        assertEquals(ProjectorsShadowSummaryKey.GLES, gles3Constrained.projectorsShadowSummaryKey)
        assertEquals(0, gles3Constrained.effectiveShadowDetail(2))
        assertEquals(0, gles3Constrained.effectiveShadowDetail(1))

        // OpenGL ES 3.0 CONSTRAINED + Battery Saver: BATTERY_SAVER > CONSTRAINED_TIER on Sun / Moon; FILAMENT_ONLY > BATTERY_SAVER on Projectors.
        val gles3BatteryConstrained = resolveGraphicsControlCapabilities(
            status = gles3Status,
            deviceTier = DeviceTier.CONSTRAINED,
            batterySaverEnabled = true,
        )
        assertFalse(gles3BatteryConstrained.predictivePreloadEnabled)
        assertEquals(GraphicsCapabilityBadgeKey.BATTERY_SAVER, gles3BatteryConstrained.predictivePreloadBadgeKey)
        assertFalse(gles3BatteryConstrained.sunMoonShadowEnabled)
        assertEquals(GraphicsCapabilityBadgeKey.BATTERY_SAVER, gles3BatteryConstrained.sunMoonShadowBadgeKey)
        assertEquals(SunMoonShadowSummaryKey.BATTERY_SAVER, gles3BatteryConstrained.sunMoonShadowSummaryKey)
        assertFalse(gles3BatteryConstrained.projectorsShadowEnabled)
        assertEquals(GraphicsCapabilityBadgeKey.FILAMENT_ONLY, gles3BatteryConstrained.projectorsShadowBadgeKey)
        assertEquals(ProjectorsShadowSummaryKey.GLES, gles3BatteryConstrained.projectorsShadowSummaryKey)
        assertEquals(0, gles3BatteryConstrained.effectiveShadowDetail(2))

        // OpenGL ES 2.0 CONSTRAINED + Battery Saver: ES_3_0_PLUS > BATTERY_SAVER on Sun / Moon; FILAMENT_ONLY > BATTERY_SAVER on Projectors.
        val gles2BatteryConstrained = resolveGraphicsControlCapabilities(
            status = gles2Status,
            deviceTier = DeviceTier.CONSTRAINED,
            batterySaverEnabled = true,
        )
        assertFalse(gles2BatteryConstrained.predictivePreloadEnabled)
        assertEquals(GraphicsCapabilityBadgeKey.BATTERY_SAVER, gles2BatteryConstrained.predictivePreloadBadgeKey)
        assertFalse(gles2BatteryConstrained.sunMoonShadowEnabled)
        assertEquals(GraphicsCapabilityBadgeKey.ES_3_0_PLUS, gles2BatteryConstrained.sunMoonShadowBadgeKey)
        assertEquals(SunMoonShadowSummaryKey.UNSUPPORTED_ES2, gles2BatteryConstrained.sunMoonShadowSummaryKey)
        assertFalse(gles2BatteryConstrained.projectorsShadowEnabled)
        assertEquals(GraphicsCapabilityBadgeKey.FILAMENT_ONLY, gles2BatteryConstrained.projectorsShadowBadgeKey)
        assertEquals(ProjectorsShadowSummaryKey.GLES, gles2BatteryConstrained.projectorsShadowSummaryKey)
        assertEquals(0, gles2BatteryConstrained.effectiveShadowDetail(2))
        assertEquals(0, gles2BatteryConstrained.effectiveShadowDetail(1))
    }

    @Test
    fun autoVulkanPreFlightFailsClosedWhenGpuRendererIsBlankOrWhitespace() {
        val baseCapability = VulkanCapabilityInfo(
            supported = true,
            versionRaw = RenderBackendProbe.VULKAN_1_1_VERSION,
            major = 1,
            minor = 1,
            patch = 0,
            hardwareLevel = 0,
            sdkInt = 30,
            gpuRenderer = "",
            deviceModel = "RMX2189",
            board = "mt6765",
        )

        for (blankRenderer in listOf("", "   ", "\t\n")) {
            val status = RenderBackendProbe.evaluatePreFlight(
                requested = RenderEngineBackend.FILAMENT,
                glesMajor = 3,
                glesMinor = 2,
                filamentApiPreference = FilamentGraphicsApi.AUTO,
                vulkanCapability = baseCapability.copy(gpuRenderer = blankRenderer),
                filamentInitError = null,
            )
            assertEquals(RenderEngineBackend.FILAMENT, status.activeBackend)
            assertEquals(FilamentBackendApi.OPENGL_ES, status.activeFilamentApi)
            assertFalse(status.fallbackOccurred)
            assertNull(status.fallbackReason)
            assertFalse(status.showFallbackBanner)
        }

        val verifiedStatus = RenderBackendProbe.evaluatePreFlight(
            requested = RenderEngineBackend.FILAMENT,
            glesMajor = 3,
            glesMinor = 2,
            filamentApiPreference = FilamentGraphicsApi.AUTO,
            vulkanCapability = baseCapability.copy(gpuRenderer = "Adreno (TM) 740"),
            filamentInitError = null,
        )
        assertEquals(RenderEngineBackend.FILAMENT, verifiedStatus.activeBackend)
        assertEquals(FilamentBackendApi.VULKAN, verifiedStatus.activeFilamentApi)
        assertFalse(verifiedStatus.fallbackOccurred)
        assertNull(verifiedStatus.fallbackReason)

        val explicitVulkanBlankStatus = RenderBackendProbe.evaluatePreFlight(
            requested = RenderEngineBackend.FILAMENT,
            glesMajor = 3,
            glesMinor = 2,
            filamentApiPreference = FilamentGraphicsApi.VULKAN,
            vulkanCapability = baseCapability.copy(gpuRenderer = ""),
            filamentInitError = null,
        )
        assertEquals(RenderEngineBackend.FILAMENT, explicitVulkanBlankStatus.activeBackend)
        assertEquals(FilamentBackendApi.VULKAN, explicitVulkanBlankStatus.activeFilamentApi)
        assertFalse(explicitVulkanBlankStatus.fallbackOccurred)
        assertNull(explicitVulkanBlankStatus.fallbackReason)
    }

    @Test
    fun planetPreFlightAndFactoryUseSharedCapabilityAndFailClosedOnBlankRenderer() = runBlocking {
        val coldStatus = RenderBackendStatus(
            requestedBackend = RenderEngineBackend.FILAMENT,
            activeBackend = RenderEngineBackend.FILAMENT,
            detectedGlesMajor = 3,
            detectedGlesMinor = 2,
            requestedFilamentApi = FilamentGraphicsApi.AUTO,
            activeFilamentApi = FilamentBackendApi.OPENGL_ES,
            vulkanCapability = VulkanCapabilityInfo(
                supported = true,
                versionRaw = RenderBackendProbe.VULKAN_1_1_VERSION,
                major = 1,
                minor = 1,
                patch = 0,
                hardwareLevel = 1,
                sdkInt = 30,
                gpuRenderer = "",
                deviceModel = "RMX2189",
                board = "mt6765",
            ),
        )

        // When the shared probe times out with a blank gpuRenderer, planet pre-flight and factory fail closed to OpenGL ES.
        val blocker = CompletableDeferred<Unit>()
        val slowProbeJob = launch(Dispatchers.Default) { blocker.await() }
        try {
            val (timeoutMajor, timeoutMinor, timeoutCap) = awaitSharedRenderBackendProbe(
                probeJob = slowProbeJob,
                statusProvider = { coldStatus },
                timeoutMs = 20L,
            )
            val coldDecision = evaluatePlanetPreFlight(
                vulkanCapability = timeoutCap,
                glesMajor = timeoutMajor,
                glesMinor = timeoutMinor,
                requestedBackend = RenderEngineBackend.FILAMENT,
                filamentApiPreference = FilamentGraphicsApi.AUTO,
                filamentInitError = null,
            )
            assertEquals(RenderEngineBackend.FILAMENT, coldDecision.activeBackend)
            assertEquals(FilamentBackendApi.OPENGL_ES, coldDecision.activeFilamentApi)
            assertTrue(coldDecision.isFilamentSupported)
            assertNull(coldDecision.fallbackReason)

            var factoryApi: FilamentBackendApi? = null
            val (_, factoryStatus) = RenderBackendProbe.createPlanetRendererWithFallbackInternal(
                settings = PlanetRenderSettings(
                    renderEngineBackend = RenderEngineBackend.FILAMENT,
                    filamentGraphicsApi = FilamentGraphicsApi.AUTO,
                ),
                glesMajor = timeoutMajor,
                glesMinor = timeoutMinor,
                vulkanCapability = timeoutCap,
                filamentInitError = null,
                createFilament = { api ->
                    factoryApi = api
                    Triple("filament-$api", api, null)
                },
                createGles = { "gles" },
            )
            assertEquals(FilamentBackendApi.OPENGL_ES, factoryApi)
            assertEquals(FilamentBackendApi.OPENGL_ES, factoryStatus.activeFilamentApi)
            assertFalse(factoryStatus.fallbackOccurred)
            assertNull(factoryStatus.fallbackReason)
        } finally {
            blocker.cancel()
            slowProbeJob.cancel()
        }

        // When the shared probe completes with a verified non-denylisted GPU, planet pre-flight selects Vulkan.
        var sharedStatus = coldStatus
        val completingProbeJob = launch(Dispatchers.Default) {
            sharedStatus = coldStatus.copy(
                vulkanCapability = coldStatus.vulkanCapability.copy(gpuRenderer = "Adreno (TM) 740"),
            )
        }
        val (readyMajor, readyMinor, readyCap) = awaitSharedRenderBackendProbe(
            probeJob = completingProbeJob,
            statusProvider = { sharedStatus },
            timeoutMs = SHARED_RENDER_PROBE_TIMEOUT_MS,
        )
        val readyDecision = evaluatePlanetPreFlight(
            vulkanCapability = readyCap,
            glesMajor = readyMajor,
            glesMinor = readyMinor,
            requestedBackend = RenderEngineBackend.FILAMENT,
            filamentApiPreference = FilamentGraphicsApi.AUTO,
            filamentInitError = null,
        )
        assertEquals(RenderEngineBackend.FILAMENT, readyDecision.activeBackend)
        assertEquals(FilamentBackendApi.VULKAN, readyDecision.activeFilamentApi)
        assertTrue(readyDecision.isFilamentSupported)
        assertNull(readyDecision.fallbackReason)
    }
}
