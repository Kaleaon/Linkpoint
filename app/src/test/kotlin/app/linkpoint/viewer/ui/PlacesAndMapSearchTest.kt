package app.linkpoint.viewer.ui

import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.net.MapBlockInfo
import app.linkpoint.core.net.Messages
import app.linkpoint.core.tools.MapTiles
import java.io.File
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlacesAndMapSearchTest {

    private fun readRepoFile(relPath: String): String {
        val candidates = listOf(
            File(relPath),
            File("app", relPath),
            File("..", relPath),
        )
        return candidates.first { it.exists() }.readText()
    }

    @Test
    fun favoritesBarVisibilityRespectsZenModePreferenceAndRlvaRestrictions() {
        // Normal connected state with preference enabled -> shown
        assertTrue(
            PlacesUiLogic.shouldShowFavoritesBar(
                isZen = false,
                showFavoritesBarPref = true,
                rlvaEnabled = false,
                canTeleportLandmark = true,
            ),
        )
        // Zen mode always hides Favorites bar
        assertFalse(
            PlacesUiLogic.shouldShowFavoritesBar(
                isZen = true,
                showFavoritesBarPref = true,
                rlvaEnabled = false,
                canTeleportLandmark = true,
            ),
        )
        // User collapsed/disabled Favorites bar -> hidden
        assertFalse(
            PlacesUiLogic.shouldShowFavoritesBar(
                isZen = false,
                showFavoritesBarPref = false,
                rlvaEnabled = false,
                canTeleportLandmark = true,
            ),
        )
        // RLVa active and restricts landmark teleports -> hidden
        assertFalse(
            PlacesUiLogic.shouldShowFavoritesBar(
                isZen = false,
                showFavoritesBarPref = true,
                rlvaEnabled = true,
                canTeleportLandmark = false,
            ),
        )
        // RLVa active but landmark teleports allowed -> shown
        assertTrue(
            PlacesUiLogic.shouldShowFavoritesBar(
                isZen = false,
                showFavoritesBarPref = true,
                rlvaEnabled = true,
                canTeleportLandmark = true,
            ),
        )
        // RLVa disabled ignores restriction flag -> shown
        assertTrue(
            PlacesUiLogic.shouldShowFavoritesBar(
                isZen = false,
                showFavoritesBarPref = true,
                rlvaEnabled = false,
                canTeleportLandmark = false,
            ),
        )
    }

    @Test
    fun landmarkPinnedDetectionAndFilteringWorkAcrossLinksAndCopies() {
        val rootId = UUID.randomUUID()
        val favId = UUID.randomUUID()
        val lmId = UUID.randomUUID()
        val assetA = UUID.randomUUID()
        val assetB = UUID.randomUUID()

        val lmA = InventoryItem(UUID.randomUUID(), lmId, "Ahern Hub", 3, 3, "Ahern (128, 128, 30)", assetA)
        val lmB = InventoryItem(UUID.randomUUID(), lmId, "Caledon", 3, 3, "Caledon Oxbridge (64, 64, 25)", assetB)
        val favLinkA = InventoryItem(UUID.randomUUID(), favId, "Ahern Hub", ViewerSession.AT_LINK, 3, "", lmA.id)

        val inv = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                favId to InventoryFolder(favId, rootId, "Favorites", ViewerSession.FT_FAVORITES, 1),
                lmId to InventoryFolder(lmId, rootId, "Landmarks", ViewerSession.FT_LANDMARK, 1),
            ),
            items = mapOf(
                favId to listOf(favLinkA),
                lmId to listOf(lmA, lmB),
            ),
            loaded = setOf(rootId, favId, lmId),
        )

        val favorites = ViewerSession.extractFavoriteLandmarks(inv)
        assertTrue(PlacesUiLogic.isLandmarkPinned(lmA, favorites, inv))
        assertFalse(PlacesUiLogic.isLandmarkPinned(lmB, favorites, inv))

        val all = listOf(lmA, lmB)
        assertEquals(all, PlacesUiLogic.filterLandmarks(all, "   "))
        assertEquals(listOf(lmA), PlacesUiLogic.filterLandmarks(all, "aher"))
        assertEquals(listOf(lmB), PlacesUiLogic.filterLandmarks(all, "oxbridge"))
    }

    @Test
    fun selectingMapSearchResultCentersViewportAndBuildsOnlineTarget() {
        val start = WorldMapViewport(centerGridX = 995.5f, centerGridY = 990.5f, tileSizePx = 112f)
        val block = MapBlockInfo(
            x = 1000,
            y = 1001,
            name = "Ahern North",
            access = 21,
            regionFlags = 0L,
            waterHeight = 20,
            agents = 4,
            mapImageId = Messages.NULL_UUID,
        )

        val centered = MapScreenAccessibility.centerViewportOnBlock(start, block)
        assertEquals(1000.5f, centered.centerGridX, 0.001f)
        assertEquals(1001.5f, centered.centerGridY, 0.001f)
        assertEquals(112f, centered.tileSizePx, 0.001f)

        val target = MapScreenAccessibility.searchResultToTarget(block)
        assertEquals(1000, target.gridX)
        assertEquals(1001, target.gridY)
        assertEquals("Ahern North", target.regionName)
        assertEquals(21, target.access)
        assertEquals(MapTiles.regionHandle(1000, 1001), target.regionHandle)

        assertEquals("0 residents", MapScreenAccessibility.formatResidentCount(0))
        assertEquals("1 resident", MapScreenAccessibility.formatResidentCount(1))
        assertEquals("18 residents", MapScreenAccessibility.formatResidentCount(18))
    }

    @Test
    fun uiGuardrailsAndLifecycleResetsAreEnforced() {
        val mapSrc = readRepoFile("app/src/main/kotlin/app/linkpoint/viewer/ui/MapScreen.kt")
        val placesSrc = readRepoFile("app/src/main/kotlin/app/linkpoint/viewer/ui/PlacesDrawer.kt")
        val rootSrc = readRepoFile("app/src/main/kotlin/app/linkpoint/viewer/ui/Root.kt")
        val hostSrc = readRepoFile("app/src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt")

        assertTrue(mapSrc.contains("searchRegionsByName("))
        assertTrue(mapSrc.contains("map_find_button"))
        assertTrue(mapSrc.contains("map_bookmark_dialog"))
        assertTrue(mapSrc.contains("catch (e: CancellationException)"))
        assertFalse(mapSrc.contains("CircularProgressIndicator"))

        assertTrue(placesSrc.contains(".worldTextInputFocus(host.worldInput)"))
        assertTrue(placesSrc.contains("role = Role.Switch"))
        assertTrue(placesSrc.contains("onCheckedChange = null"))
        assertFalse(placesSrc.contains("CircularProgressIndicator"))

        assertTrue(rootSrc.contains("FavoritesBar(host = host)"))
        assertTrue(rootSrc.contains("PlacesDrawer("))

        // placesDrawerOpen must be reset on disconnect, logout, and account switch (>= 3 resets)
        val resetMatches = Regex("""placesDrawerOpen\.value\s*=\s*false""").findAll(hostSrc).count()
        assertTrue("Expected placesDrawerOpen reset in close/disconnect/logout/accountSwitch, found $resetMatches", resetMatches >= 4)
    }
}
