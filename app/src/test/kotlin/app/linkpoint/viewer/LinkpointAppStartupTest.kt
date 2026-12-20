package app.linkpoint.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Contract test for early startup hardening in [LinkpointApp.onCreate] (Refs #577):
 * - Gating `flushPendingReportsBlocking()` on the pre-UI crash marker before heavy initialization
 * - Registering lazy native Filament initialization via `NativeGraphicsLoader`
 * - Guarding `ViewerHost` creation and Coil image loader installation with crash reporting
 */
class LinkpointAppStartupTest {

    @Test
    fun `LinkpointApp onCreate guards Filament init and Coil installation`() {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/LinkpointApp.kt"),
            File("app/src/main/kotlin/app/linkpoint/viewer/LinkpointApp.kt"),
        )
        val source = candidates.first { it.isFile }.readText()
        assertTrue("LinkpointApp must expose isFilamentInitialized", source.contains("var isFilamentInitialized: Boolean"))
        assertTrue("LinkpointApp must expose filamentInitError", source.contains("var filamentInitError: Throwable?"))
        assertTrue(
            "LinkpointApp must register lazy native graphics init via NativeGraphicsLoader",
            source.contains("NativeGraphicsLoader.registerAppInitializer { initNativeGraphics() }"),
        )
        assertTrue(
            "LinkpointApp.initNativeGraphics must route Filament.init() through NativeGraphicsLoader.initializeFilament",
            source.contains("NativeGraphicsLoader.initializeFilament("),
        )
        assertTrue("LinkpointApp must guard installCoilImageLoader()", source.contains("Coil image loader init failed"))
        val markerGateIndex = source.indexOf("PRE_UI_CRASH_MARKER_NAME")
        val flushIndex = source.indexOf("flushPendingReportsBlocking()")
        val registerGraphicsIndex = source.indexOf("NativeGraphicsLoader.registerAppInitializer { initNativeGraphics() }")
        val viewerHostIndex = source.indexOf("ViewerHost(this, prefs, bugReporter)")
        assertTrue(
            "LinkpointApp must gate flushPendingReportsBlocking() on the pre-UI crash marker before heavy init (issue #577)",
            markerGateIndex in 0 until flushIndex &&
                flushIndex in 0 until registerGraphicsIndex &&
                registerGraphicsIndex in 0 until viewerHostIndex,
        )
        assertTrue("LinkpointApp must sync-persist ViewerHost init failure", source.contains("ViewerHost init failed"))
        assertEquals(
            "LinkpointApp must write the pre-UI crash marker in both syncToDisk startup catch blocks",
            2,
            Regex("""bugReporter\.markPreUiCrash\(\)""").findAll(source).count(),
        )
    }
}
