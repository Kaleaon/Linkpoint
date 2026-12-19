package app.linkpoint.viewer.ui

import app.linkpoint.core.DeviceTier
import app.linkpoint.viewer.world.AntiAliasingMode
import app.linkpoint.viewer.world.RenderBackendStatus
import app.linkpoint.viewer.world.RenderEngineBackend
import app.linkpoint.viewer.world.SsaoQuality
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
}
