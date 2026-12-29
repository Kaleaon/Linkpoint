package app.linkpoint.viewer.ui

import app.linkpoint.core.login.Grid
import app.linkpoint.core.model.ConnectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class InSessionDestinationsTest {

    private fun readRepoFile(relPath: String): String {
        val candidates = listOf(
            File(relPath),
            File("app", relPath),
            File("..", relPath),
        )
        return candidates.first { it.exists() }.readText()
    }

    private fun resolveResDir(): File {
        val candidates = listOf(
            File("src/main/res"),
            File("app/src/main/res"),
        )
        return candidates.first { it.isDirectory }
    }

    @Test
    fun destinationsUrlForGridAcceptsHttpsGridsAndRejectsBlankOrInsecureUrls() {
        assertEquals("https://secondlife.com/destinations", PlacesUiLogic.destinationsUrlForGrid(Grid.AGNI))
        assertEquals("https://secondlife.com/destinations", PlacesUiLogic.destinationsUrlForGrid(Grid.ADITI))
        assertEquals("https://www.osgrid.org/index.php/destinations", PlacesUiLogic.destinationsUrlForGrid(Grid.OSGRID))
        assertEquals("https://www.kitely.com/search", PlacesUiLogic.destinationsUrlForGrid(Grid.KITELY))

        val customHttps = Grid(
            key = "custom-opensim",
            label = "Custom OpenSim",
            loginUrl = "https://grid.example.org/",
            destinationsUrl = "https://grid.example.org/destinations",
        )
        assertEquals("https://grid.example.org/destinations", PlacesUiLogic.destinationsUrlForGrid(customHttps))

        val customInsecure = Grid(
            key = "insecure-opensim",
            label = "Insecure OpenSim",
            loginUrl = "https://grid.example.org/",
            destinationsUrl = "http://grid.example.org/destinations",
        )
        assertEquals("", PlacesUiLogic.destinationsUrlForGrid(customInsecure))
        assertEquals("", PlacesUiLogic.destinationsUrlForGrid(Grid.LOCAL))
        assertEquals("", PlacesUiLogic.destinationsUrlForGrid(Grid.MY_WORLD))
    }

    @Test
    fun availableTabsAlwaysIncludeDestinationsForInlineEmptyFallback() {
        val allFour = listOf(PlacesTab.FAVORITES, PlacesTab.LANDMARKS, PlacesTab.HISTORY, PlacesTab.DESTINATIONS)
        assertEquals(allFour, PlacesUiLogic.availableTabs("https://secondlife.com/destinations"))
        assertEquals(allFour, PlacesUiLogic.availableTabs(""))

        assertEquals(
            PlacesTab.DESTINATIONS,
            PlacesUiLogic.resolveSelectedTab(PlacesTab.DESTINATIONS, "https://secondlife.com/destinations"),
        )
        assertEquals(
            PlacesTab.DESTINATIONS,
            PlacesUiLogic.resolveSelectedTab(PlacesTab.DESTINATIONS, ""),
        )
        assertEquals(
            PlacesTab.HISTORY,
            PlacesUiLogic.resolveSelectedTab(PlacesTab.HISTORY, ""),
        )
    }

    @Test
    fun parseQuickTeleportInputHandlesSlurlsRegionCoordsAndBlankInput() {
        assertEquals(null, PlacesUiLogic.parseQuickTeleportInput("   "))
        assertEquals(null, PlacesUiLogic.parseQuickTeleportInput("///"))
        assertEquals(null, PlacesUiLogic.parseQuickTeleportInput("https://example.com"))
        assertEquals(null, PlacesUiLogic.parseQuickTeleportInput("https://example.com/some/path"))
        assertEquals(null, PlacesUiLogic.parseQuickTeleportInput("javascript:alert(1)"))
        assertEquals(null, PlacesUiLogic.parseQuickTeleportInput("Ahern/notanumber/128/25"))

        val fromSlurl = PlacesUiLogic.parseQuickTeleportInput("secondlife://Ahern/64/192/32")
        assertEquals(QuickTeleportTarget("Ahern", 64f, 192f, 32f), fromSlurl)

        val fromShortSlurl = PlacesUiLogic.parseQuickTeleportInput("sl://Ahern/64/192/32")
        assertEquals(QuickTeleportTarget("Ahern", 64f, 192f, 32f), fromShortSlurl)

        val fromHop = PlacesUiLogic.parseQuickTeleportInput("hop://osgrid.org:8002/Wright%20Plaza/128/128/25")
        assertEquals(QuickTeleportTarget("Wright Plaza", 128f, 128f, 25f), fromHop)

        val fromHttpsSlurl = PlacesUiLogic.parseQuickTeleportInput("https://maps.secondlife.com/secondlife/Sandbox%20Cordova/140/96/22")
        assertEquals(QuickTeleportTarget("Sandbox Cordova", 140f, 96f, 22f), fromHttpsSlurl)

        val fromSlashCoords = PlacesUiLogic.parseQuickTeleportInput("Caledon Oxbridge/64/180/30")
        assertEquals(QuickTeleportTarget("Caledon Oxbridge", 64f, 180f, 30f), fromSlashCoords)

        val fromRegionOnly = PlacesUiLogic.parseQuickTeleportInput("Ahern")
        assertEquals(QuickTeleportTarget("Ahern", 128f, 128f, 30f), fromRegionOnly)
    }

    @Test
    fun locationTeleportRequiresConnectedStateAndRlvaPermission() {
        assertTrue(
            PlacesUiLogic.canExecuteLocationTeleport(
                connectionState = ConnectionState.CONNECTED,
                rlvaEnabled = false,
                canTeleportLocation = false,
            ),
        )
        assertTrue(
            PlacesUiLogic.canExecuteLocationTeleport(
                connectionState = ConnectionState.CONNECTED,
                rlvaEnabled = true,
                canTeleportLocation = true,
            ),
        )
        assertFalse(
            PlacesUiLogic.canExecuteLocationTeleport(
                connectionState = ConnectionState.CONNECTED,
                rlvaEnabled = true,
                canTeleportLocation = false,
            ),
        )
        assertFalse(
            PlacesUiLogic.canExecuteLocationTeleport(
                connectionState = ConnectionState.RECONNECTING,
                rlvaEnabled = false,
                canTeleportLocation = true,
            ),
        )
        assertFalse(
            PlacesUiLogic.canExecuteLocationTeleport(
                connectionState = ConnectionState.DISCONNECTED,
                rlvaEnabled = false,
                canTeleportLocation = true,
            ),
        )
    }

    @Test
    fun slurlWebViewSecurityAndInSessionWiringGuardrailsHold() {
        val splashSrc = readRepoFile("app/src/main/kotlin/app/linkpoint/viewer/ui/GridSplashPanel.kt")
        val hostSrc = readRepoFile("app/src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt")
        val placesSrc = readRepoFile("app/src/main/kotlin/app/linkpoint/viewer/ui/PlacesDrawer.kt")
        val moreSrc = readRepoFile("app/src/main/kotlin/app/linkpoint/viewer/ui/MoreScreens.kt")
        val rootSrc = readRepoFile("app/src/main/kotlin/app/linkpoint/viewer/ui/Root.kt")

        assertTrue(splashSrc.contains("internal fun SlurlWebView("))
        assertTrue(splashSrc.contains("WebSettings.MIXED_CONTENT_NEVER_ALLOW"))
        assertTrue(splashSrc.contains("settings.allowFileAccess = false"))
        assertTrue(splashSrc.contains("settings.allowContentAccess = false"))
        assertTrue(splashSrc.contains("settings.setGeolocationEnabled(false)"))
        assertTrue(splashSrc.contains("shouldBlockSplashNavigation(target)"))
        assertTrue(splashSrc.contains("DisposableEffect(reloadKey, url, retryCount, gridCacheKey, appLanguageTag)"))

        assertTrue(hostSrc.contains("val activeGrid: StateFlow<Grid>"))
        val confirmFn = hostSrc.substringAfter("fun confirmPendingTeleport()").substringBefore("fun toggleMasterMute()")
        assertTrue(confirmFn.contains("ConnectionState.CONNECTED"))
        assertTrue(confirmFn.contains("session.rlva.canTeleportLocation()"))

        listOf(
            "places_tab_destinations",
            "places_destinations_pane",
            "places_destinations_empty_state",
            "places_destinations_webview",
            "places_destinations_open_fullscreen",
            "places_destinations_empty_open_search",
            "places_destinations_empty_focus_slurl",
            "host.pendingTeleportPrompt.value = dest",
        ).forEach { expected ->
            assertTrue("Missing $expected in PlacesDrawer.kt", placesSrc.contains(expected))
        }

        assertTrue(moreSrc.contains("DESTINATIONS("))
        assertTrue(moreSrc.contains("host.openPlacesDrawer(PlacesTab.DESTINATIONS)"))
        assertFalse(moreSrc.contains("DestinationsGuideScreen"))

        val dialogFn = rootSrc.substringAfter("private fun ExternalTeleportConfirmDialog(")
            .substringBefore("internal fun shouldCollapseHeaderActions(")
        assertTrue(dialogFn.contains("external_teleport_open_map"))
        assertTrue(dialogFn.contains("external_teleport_save_recent"))
        assertTrue(dialogFn.contains("external_teleport_blocked_reason"))
        assertTrue(dialogFn.contains("host.openLocationOnMap(dest)"))
        assertTrue(dialogFn.contains("host.saveLandmarkDestination(dest)"))
    }

    @Test
    fun allLocaleStringFilesContainNewDestinationsAndTeleportKeys() {
        val resDir = resolveResDir()
        val locales = listOf(
            "values",
            "values-ar",
            "values-de",
            "values-es",
            "values-fr",
            "values-it",
            "values-ja",
            "values-ko",
            "values-pt-rBR",
            "values-ru",
            "values-zh-rCN",
        )
        val worldKeys = listOf(
            "world_places_tab_destinations",
            "world_places_destinations_hint",
            "world_places_destinations_expand",
            "world_places_destinations_collapse",
            "world_places_destinations_reload",
            "world_places_destinations_reload_cd",
        )
        val shellKeys = listOf(
            "more_destinations_label",
            "more_destinations_subtitle",
            "dest_guide_empty_title",
            "dest_guide_empty_body",
            "dest_guide_open_grid_search",
            "dest_guide_open_teleport",
            "shell_root_teleport_open_map",
            "shell_root_teleport_save_recent",
            "shell_root_teleport_saved_recent",
            "shell_root_teleport_blocked_disconnected",
            "shell_root_teleport_blocked_rlva",
        )

        for (locale in locales) {
            val worldXml = File(resDir, "$locale/strings_world.xml").readText()
            for (key in worldKeys) {
                assertTrue("Missing $key in $locale/strings_world.xml", worldXml.contains("""name="$key""""))
            }
            val shellXml = File(resDir, "$locale/strings_shell.xml").readText()
            for (key in shellKeys) {
                assertTrue("Missing $key in $locale/strings_shell.xml", shellXml.contains("""name="$key""""))
            }
        }
    }
}
