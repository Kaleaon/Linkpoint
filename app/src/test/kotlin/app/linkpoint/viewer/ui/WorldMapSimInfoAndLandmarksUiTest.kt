package app.linkpoint.viewer.ui

import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.RegionInfo
import app.linkpoint.core.net.MapBlockInfo
import app.linkpoint.core.net.MapItemInfo
import app.linkpoint.core.net.MapItemType
import app.linkpoint.core.net.Messages
import app.linkpoint.core.tools.MapTiles
import app.linkpoint.core.tools.ResolvedLandmark
import app.linkpoint.viewer.data.PrefValueType
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.data.PrefsKeyRegistry
import app.linkpoint.viewer.data.SettingsCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class WorldMapSimInfoAndLandmarksUiTest {

    @Test
    fun densityAwareMinimumTileSizeEnforcesAtLeast24DpAndFloorPx() {
        // Low/medium density never drops below MIN_TILE_SIZE_PX (48f)
        assertEquals(WorldMapViewport.MIN_TILE_SIZE_PX, WorldMapViewport.minTileSizePxForDensity(1f), 0.01f)
        assertEquals(WorldMapViewport.MIN_TILE_SIZE_PX, WorldMapViewport.minTileSizePxForDensity(1.5f), 0.01f)
        assertEquals(WorldMapViewport.MIN_TILE_SIZE_PX, WorldMapViewport.minTileSizePxForDensity(2f), 0.01f)

        // High density (3x / 4x) scales with 24.dp so tiles remain >= 24.dp
        assertEquals(72f, WorldMapViewport.minTileSizePxForDensity(3f), 0.01f)
        assertEquals(96f, WorldMapViewport.minTileSizePxForDensity(4f), 0.01f)

        val vp = WorldMapViewport(1000.5f, 1000.5f, tileSizePx = 112f)
        val zoomedOut = vp.zoomBy(0.1f, minTileSizePx = WorldMapViewport.minTileSizePxForDensity(3f))
        assertEquals(72f, zoomedOut.tileSizePx, 0.01f)
    }

    @Test
    fun simInfoFormatterAggregatesRegionMetadataFlagsAndMapItems() {
        val currentHandle = MapTiles.regionHandle(1000, 1000)
        val remoteHandle = MapTiles.regionHandle(1005, 1002)
        val currentRegion = RegionInfo(
            name = "Home Sim",
            access = 13,
            handle = currentHandle,
            waterHeight = 20f,
        )
        val remoteBlock = MapBlockInfo(
            x = 1005,
            y = 1002,
            name = "Caledon Oxbridge",
            access = 21,
            regionFlags = 0x00000002L or 0x00020000L or 0x02000000L, // Allow Landmark, Direct TP, Voice
            waterHeight = 22,
            agents = 7,
            mapImageId = Messages.NULL_UUID,
        )
        val selected = MapTapResult.OnlineRegion(
            gridX = 1005,
            gridY = 1002,
            localX = 64f,
            localY = 192f,
            regionName = "Caledon Oxbridge",
            access = 21,
            regionHandle = remoteHandle,
        )
        val mapItems = mapOf(
            remoteHandle to mapOf(
                MapItemType.AGENT_LOCATIONS to listOf(
                    MapItemInfo(MapItemType.AGENT_LOCATIONS, 1005L * 256L + 50L, 1002L * 256L + 50L, UUID.randomUUID(), 5, 0, ""),
                    MapItemInfo(MapItemType.AGENT_LOCATIONS, 1005L * 256L + 80L, 1002L * 256L + 90L, UUID.randomUUID(), 4, 0, ""),
                ),
                MapItemType.TELEHUB to listOf(
                    MapItemInfo(MapItemType.TELEHUB, 1005L * 256L + 128L, 1002L * 256L + 128L, UUID.randomUUID(), 0, 0, "Oxbridge Hub"),
                ),
                MapItemType.PG_EVENT to listOf(
                    MapItemInfo(MapItemType.PG_EVENT, 1005L * 256L + 200L, 1002L * 256L + 100L, UUID.randomUUID(), 1700000000, 0, "Orientation"),
                ),
            ),
        )

        val snapshot = WorldMapSimInfoFormatter.buildSnapshot(
            selectedTarget = selected,
            currentRegion = currentRegion,
            agentLocalX = 128f,
            agentLocalY = 128f,
            agentLocalZ = 30f,
            nearbyCount = 2,
            mapBlocks = mapOf((1005 to 1002) to remoteBlock),
            mapItemsByRegion = mapItems,
        )

        assertEquals("Caledon Oxbridge", snapshot.regionName)
        assertEquals(1005, snapshot.gridX)
        assertEquals(1002, snapshot.gridY)
        assertFalse(snapshot.isCurrentRegion)
        assertTrue(snapshot.isOnline)
        assertEquals("Moderate", snapshot.maturityLabel)
        // Agent dot count (5 + 4 = 9) > block.agents (7)
        assertEquals(9, snapshot.residentCount)
        assertEquals("22 m", snapshot.waterHeightLabel)
        assertTrue("Allow Landmark" in snapshot.regionFlags)
        assertTrue("Direct TP" in snapshot.regionFlags)
        assertTrue("Voice" in snapshot.regionFlags)
        assertEquals(2, snapshot.agentDots.size)
        assertEquals(2, snapshot.mapItems.size)
        assertEquals(
            "secondlife://Caledon%20Oxbridge/64/192/30",
            WorldMapSimInfoFormatter.formatSlurl(snapshot),
        )
    }

    @Test
    fun landmarksLogicSortsFavoritesFirstFiltersAndProjectsVisiblePins() {
        val folderId = UUID.randomUUID()
        val favId = UUID.randomUUID()
        val regularId = UUID.randomUUID()
        val offscreenId = UUID.randomUUID()

        val favItem = InventoryItem(
            id = favId,
            parentId = folderId,
            name = "Zeta Club",
            assetType = 3,
            invType = 3,
            description = "Favorite spot",
            assetId = UUID.randomUUID(),
        )
        val regularItem = InventoryItem(
            id = regularId,
            parentId = folderId,
            name = "Alpha Plaza",
            assetType = 3,
            invType = 3,
            description = "Main square",
            assetId = UUID.randomUUID(),
        )
        val offscreenItem = InventoryItem(
            id = offscreenId,
            parentId = folderId,
            name = "Far Island",
            assetType = 3,
            invType = 3,
            description = "",
            assetId = UUID.randomUUID(),
        )
        val resolvedMap = mapOf(
            favId to ResolvedLandmark(
                itemId = favId,
                assetId = favItem.assetId,
                name = favItem.name,
                description = favItem.description,
                isFavorite = true,
                regionHandle = MapTiles.regionHandle(1000, 1000),
                regionName = "Ahern",
                gridX = 1000,
                gridY = 1000,
                localX = 128f,
                localY = 128f,
                localZ = 25f,
                status = ResolvedLandmark.Status.RESOLVED,
            ),
            offscreenId to ResolvedLandmark(
                itemId = offscreenId,
                assetId = offscreenItem.assetId,
                name = offscreenItem.name,
                description = offscreenItem.description,
                isFavorite = false,
                regionHandle = MapTiles.regionHandle(5000, 5000),
                regionName = "Faraway",
                gridX = 5000,
                gridY = 5000,
                status = ResolvedLandmark.Status.RESOLVED,
            ),
        )

        val display = WorldMapLandmarksLogic.buildDisplayList(
            resolved = resolvedMap,
            favorites = listOf(favItem),
            allLandmarks = listOf(regularItem, favItem, offscreenItem),
            inv = InventoryState(),
        )
        assertEquals(3, display.size)
        // Favorite ("Zeta Club") sorts before non-favorite ("Alpha Plaza")
        assertEquals(favId, display[0].itemId)
        assertEquals(regularId, display[1].itemId)
        assertEquals(ResolvedLandmark.Status.PENDING, display[1].status)

        val favOnly = WorldMapLandmarksLogic.filterLandmarks(display, query = "", favoritesOnly = true)
        assertEquals(1, favOnly.size)
        assertEquals(favId, favOnly.first().itemId)

        val byRegion = WorldMapLandmarksLogic.filterLandmarks(display, query = "ahern", favoritesOnly = false)
        assertEquals(1, byRegion.size)
        assertEquals(favId, byRegion.first().itemId)

        val visiblePins = WorldMapLandmarksLogic.visibleLandmarkPins(
            landmarks = display,
            bounds = GridBounds(minX = 995, maxX = 1005, minY = 995, maxY = 1005),
        )
        assertEquals(1, visiblePins.size)
        assertEquals(favId, visiblePins.first().itemId)
    }

    @Test
    fun buildDisplayListReflectsLiveRenamesAndDropsTrashedEntriesImmediately() {
        val folderId = UUID.randomUUID()
        val keptId = UUID.randomUUID()
        val deletedId = UUID.randomUUID()
        val keptAsset = UUID.randomUUID()

        val staleResolved = mapOf(
            keptId to ResolvedLandmark(
                itemId = keptId,
                assetId = keptAsset,
                name = "Old Name",
                description = "Old Description",
                isFavorite = false,
                regionHandle = MapTiles.regionHandle(1000, 1002),
                regionName = "Ahern",
                gridX = 1000,
                gridY = 1002,
                localX = 64f,
                localY = 96f,
                localZ = 28f,
                status = ResolvedLandmark.Status.RESOLVED,
            ),
            deletedId to ResolvedLandmark(
                itemId = deletedId,
                assetId = UUID.randomUUID(),
                name = "Trashed Spot",
                description = "Should disappear",
                isFavorite = false,
                regionHandle = MapTiles.regionHandle(1001, 1001),
                regionName = "Morris",
                gridX = 1001,
                gridY = 1001,
                status = ResolvedLandmark.Status.RESOLVED,
            ),
        )

        val renamedItem = InventoryItem(
            id = keptId,
            parentId = folderId,
            name = "Renamed Plaza",
            assetType = 3,
            invType = 3,
            description = "Updated description",
            assetId = keptAsset,
        )

        val display = WorldMapLandmarksLogic.buildDisplayList(
            resolved = staleResolved,
            favorites = emptyList(),
            allLandmarks = listOf(renamedItem),
            inv = InventoryState(),
        )

        assertEquals(1, display.size)
        val entry = display.single()
        assertEquals(keptId, entry.itemId)
        assertEquals("Renamed Plaza", entry.name)
        assertEquals("Updated description", entry.description)
        assertEquals("Ahern", entry.regionName)
        assertEquals(1000, entry.gridX)
        assertEquals(1002, entry.gridY)
        assertEquals(ResolvedLandmark.Status.RESOLVED, entry.status)
    }

    @Test
    fun mapRefreshBlocksButtonEnforces48DpTouchTargetWithCompactIcon() {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/ui/MapScreen.kt"),
            File("app/src/main/kotlin/app/linkpoint/viewer/ui/MapScreen.kt"),
        )
        val mapScreenFile = candidates.first { it.exists() }
        val source = mapScreenFile.readText()
        val hudSection = source
            .substringAfter(""".testTag("map_grid_hud")""")
            .substringBefore(""".testTag("map_zoom_in")""")

        assertTrue(
            "map_refresh_blocks_button must enforce 48dp minWidth and minHeight",
            Regex(
                """\.defaultMinSize\(\s*minWidth\s*=\s*48\.dp,\s*minHeight\s*=\s*48\.dp,?\s*\)\s*\.testTag\("map_refresh_blocks_button"\)""",
            ).containsMatchIn(hudSection),
        )
        assertFalse(
            "map_refresh_blocks_button must not shrink IconButton touch target to 32.dp",
            Regex("""\.size\(32\.dp\)\s*\.testTag\("map_refresh_blocks_button"\)""").containsMatchIn(hudSection),
        )
        assertTrue(
            "map_refresh_blocks_button should keep its inner Refresh icon compact (16.dp)",
            hudSection.contains("Icons.Filled.Refresh") && hudSection.contains("Modifier.size(16.dp)"),
        )
    }

    @Test
    fun simInfoFormatterRespectsActiveOverlayLayersAndShowsLandForSale() {
        val handle = MapTiles.regionHandle(1005, 1002)
        val region = RegionInfo(name = "Caledon", access = 21, handle = handle, waterHeight = 20f)
        val mapItems = mapOf(
            handle to mapOf(
                MapItemType.INFOHUB to listOf(
                    MapItemInfo(MapItemType.INFOHUB, 1005L * 256L + 128L, 1002L * 256L + 128L, UUID.randomUUID(), 0, 0, "Caledon Hub"),
                ),
                MapItemType.LAND_FOR_SALE to listOf(
                    MapItemInfo(MapItemType.LAND_FOR_SALE, 1005L * 256L + 96L, 1002L * 256L + 160L, UUID.randomUUID(), 512, 1500, "Waterfront Parcel"),
                ),
                MapItemType.ADULT_LAND_FOR_SALE to listOf(
                    MapItemInfo(MapItemType.ADULT_LAND_FOR_SALE, 1005L * 256L + 64L, 1002L * 256L + 64L, UUID.randomUUID(), 1024, 3000, "Private Estate"),
                ),
                MapItemType.PG_EVENT to listOf(
                    MapItemInfo(MapItemType.PG_EVENT, 1005L * 256L + 200L, 1002L * 256L + 100L, UUID.randomUUID(), 1700000000, 0, "Tea Party"),
                ),
                MapItemType.MATURE_EVENT to listOf(
                    MapItemInfo(MapItemType.MATURE_EVENT, 1005L * 256L + 180L, 1002L * 256L + 120L, UUID.randomUUID(), 1700003600, 0, "Jazz Night"),
                ),
                MapItemType.ADULT_EVENT to listOf(
                    MapItemInfo(MapItemType.ADULT_EVENT, 1005L * 256L + 40L, 1002L * 256L + 40L, UUID.randomUUID(), 1700007200, 0, "Late Lounge"),
                ),
            ),
        )

        // Default layers: Infohub, Land for Sale, Adult Land for Sale, General Event, Moderate Event shown; Adult Event omitted
        val defaultSnapshot = WorldMapSimInfoFormatter.buildSnapshot(
            selectedTarget = null,
            currentRegion = region,
            agentLocalX = 128f,
            agentLocalY = 128f,
            agentLocalZ = 25f,
            nearbyCount = 0,
            mapBlocks = emptyMap(),
            mapItemsByRegion = mapItems,
            overlayLayers = WorldMapOverlayLayers.DEFAULT,
        )
        val defaultTypes = defaultSnapshot.mapItems.map { it.itemType }.toSet()
        assertTrue(MapItemType.INFOHUB in defaultTypes)
        assertTrue(MapItemType.LAND_FOR_SALE in defaultTypes)
        assertTrue(MapItemType.ADULT_LAND_FOR_SALE in defaultTypes)
        assertTrue(MapItemType.PG_EVENT in defaultTypes)
        assertTrue(MapItemType.MATURE_EVENT in defaultTypes)
        assertFalse("Adult events should be omitted by default", MapItemType.ADULT_EVENT in defaultTypes)

        // Land-for-sale only filter omits hubs and events while keeping land listings
        val landOnlyLayers = WorldMapOverlayLayers(
            showPeople = false,
            showInfohubs = false,
            showLandForSale = true,
            showGeneralEvents = false,
            showModerateEvents = false,
            showAdultEvents = false,
        )
        val landOnlySnapshot = WorldMapSimInfoFormatter.buildSnapshot(
            selectedTarget = null,
            currentRegion = region,
            agentLocalX = 128f,
            agentLocalY = 128f,
            agentLocalZ = 25f,
            nearbyCount = 0,
            mapBlocks = emptyMap(),
            mapItemsByRegion = mapItems,
            overlayLayers = landOnlyLayers,
        )
        assertEquals(
            setOf(MapItemType.LAND_FOR_SALE, MapItemType.ADULT_LAND_FOR_SALE),
            landOnlySnapshot.mapItems.map { it.itemType }.toSet(),
        )
    }

    @Test
    fun allSixWorldMapOverlayLayerKeysAreRegisteredUnderGridsNavigationInPrefsKeyRegistry() {
        val keys = listOf(
            Prefs.KEY_WORLD_MAP_SHOW_PEOPLE,
            Prefs.KEY_WORLD_MAP_SHOW_INFOHUBS,
            Prefs.KEY_WORLD_MAP_SHOW_LAND_FOR_SALE,
            Prefs.KEY_WORLD_MAP_SHOW_GENERAL_EVENTS,
            Prefs.KEY_WORLD_MAP_SHOW_MODERATE_EVENTS,
            Prefs.KEY_WORLD_MAP_SHOW_ADULT_EVENTS,
        )
        for (key in keys) {
            assertFalse("Key '$key' must not be excluded", PrefsKeyRegistry.isExcludedKey(key))
            val resolved = PrefsKeyRegistry.resolve(key)
            assertNotNull("Key '$key' must be registered in PrefsKeyRegistry", resolved)
            assertEquals(SettingsCategory.GRIDS_NAVIGATION, resolved!!.category)
            assertEquals(PrefValueType.BOOLEAN, resolved.valueType)
        }
    }
}
