package app.linkpoint.viewer.ui

import app.linkpoint.viewer.world.RenderBackendStatus
import app.linkpoint.viewer.world.RenderEngineBackend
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
        assertFalse(cap.dynamicResolutionEnabled)
        assertFalse(cap.dynamicSkyIblEnabled)
        assertTrue(cap.auroraWeatherEnabled)
        assertTrue(cap.cinematicLookEnabled)

        assertNull(cap.sunMoonBadge)
        assertEquals("Filament only", cap.projectorsBadge)
        assertEquals("Filament only", cap.dynamicResolutionBadge)
        assertEquals("Filament only", cap.dynamicSkyIblBadge)
        assertNull(cap.auroraWeatherBadge)
        assertNull(cap.cinematicLookBadge)
        assertNotNull(cap.dynamicResolutionUnsupportedSummary)
        assertNotNull(cap.dynamicSkyIblUnsupportedSummary)
        assertEquals(
            "OpenGL ES active · Dynamic resolution, Sky IBL, and spot projectors require Filament PBR",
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
        assertEquals("Filament only", cap.dynamicResolutionBadge)
        assertEquals("Filament only", cap.dynamicSkyIblBadge)
        assertNull(cap.auroraWeatherBadge)
        assertEquals("ES 3.0+", cap.cinematicLookBadge)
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
}
