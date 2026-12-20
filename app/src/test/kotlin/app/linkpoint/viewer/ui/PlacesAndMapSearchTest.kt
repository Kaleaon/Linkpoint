package app.linkpoint.viewer.ui

import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.RegionInfo
import app.linkpoint.core.net.MapBlockInfo
import app.linkpoint.core.net.Messages
import app.linkpoint.core.tools.LandmarkAssetData
import app.linkpoint.core.tools.MapTiles
import app.linkpoint.core.tools.ResolvedLandmark
import app.linkpoint.core.tools.SlurlDestination
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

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

        assertEquals(
            UiText.PluralResource(app.linkpoint.viewer.R.plurals.world_map_resident_count, 0, 0),
            MapScreenAccessibility.formatResidentCount(0),
        )
        assertEquals(
            UiText.PluralResource(app.linkpoint.viewer.R.plurals.world_map_resident_count, 1, 1),
            MapScreenAccessibility.formatResidentCount(1),
        )
        assertEquals(
            UiText.PluralResource(app.linkpoint.viewer.R.plurals.world_map_resident_count, 18, 18),
            MapScreenAccessibility.formatResidentCount(18),
        )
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
        assertTrue(placesSrc.contains("ThemedSwitchRow("))
        assertFalse(placesSrc.contains("CircularProgressIndicator"))

        assertTrue(rootSrc.contains("FavoritesBar(host = host)"))
        assertTrue(rootSrc.contains("PlacesDrawer("))

        // placesDrawerOpen must be reset on disconnect, logout, and account switch (>= 3 resets)
        val resetMatches = Regex("""placesDrawerOpen\.value\s*=\s*false""").findAll(hostSrc).count()
        assertTrue("Expected placesDrawerOpen reset in close/disconnect/logout/accountSwitch, found $resetMatches", resetMatches >= 4)
    }

    @Test
    fun landmarkSlurlFormattingHandlesResolvedHintsAndUnresolvedEntries() {
        val resolved = ResolvedLandmark(
            itemId = UUID.randomUUID(),
            assetId = UUID.randomUUID(),
            name = "Oxbridge",
            description = "",
            isFavorite = true,
            regionHandle = MapTiles.regionHandle(1000, 1001),
            regionName = "Caledon Oxbridge",
            gridX = 1000,
            gridY = 1001,
            localX = 64.8f,
            localY = 192.4f,
            localZ = 25.9f,
            status = ResolvedLandmark.Status.RESOLVED,
        )
        val formatted = PlacesUiLogic.formatLandmarkSlurl(resolved)
        assertEquals(
            "Caledon Oxbridge (64, 192, 25)" to "secondlife://Caledon%20Oxbridge/64/192/25",
            formatted,
        )

        val hintItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = UUID.randomUUID(),
            name = "Ahern Hub",
            assetType = 3,
            invType = 3,
            description = "Ahern (128, 128, 30)",
            assetId = UUID.randomUUID(),
        )
        assertEquals(
            "Ahern (128, 128, 30)" to "secondlife://Ahern/128/128/30",
            PlacesUiLogic.formatLandmarkSlurl(resolved = null, fallbackItem = hintItem),
        )

        val unresolvedItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = UUID.randomUUID(),
            name = "Mystery Spot",
            assetType = 3,
            invType = 3,
            description = "No coordinates here",
            assetId = UUID.randomUUID(),
        )
        assertNull(PlacesUiLogic.formatLandmarkSlurl(resolved = null, fallbackItem = unresolvedItem))
    }

    @Test
    fun landmarkNameAndDescriptionSanitizationEnforcesProtocolLengthLimits() {
        val longName = "  " + "A".repeat(80) + "  "
        val longDesc = "  " + "B".repeat(160) + "  "

        val cleanName = PlacesUiLogic.sanitizeLandmarkName(longName)
        val cleanDesc = PlacesUiLogic.sanitizeLandmarkDescription(longDesc)

        assertEquals(63, cleanName.length)
        assertEquals("A".repeat(63), cleanName)
        assertEquals(127, cleanDesc.length)
        assertEquals("B".repeat(127), cleanDesc)
        assertEquals("", PlacesUiLogic.sanitizeLandmarkName("   "))
    }

    @Test
    fun landmarkMutationGuardsBlockLibraryItemsAndResolveFavoriteLinks() {
        val rootId = UUID.randomUUID()
        val favId = UUID.randomUUID()
        val lmId = UUID.randomUUID()
        val libRootId = UUID.randomUUID()
        val libLmId = UUID.randomUUID()

        val personalLm = InventoryItem(UUID.randomUUID(), lmId, "My Spot", 3, 3, "Personal", UUID.randomUUID())
        val favLinkToPersonal = InventoryItem(UUID.randomUUID(), favId, "My Spot", ViewerSession.AT_LINK, 3, "", personalLm.id)
        val libraryLm = InventoryItem(UUID.randomUUID(), libLmId, "Library Spot", 3, 3, "Read-only", UUID.randomUUID())
        val favLinkToLibrary = InventoryItem(UUID.randomUUID(), favId, "Library Spot", ViewerSession.AT_LINK, 3, "", libraryLm.id)

        val inv = InventoryState(
            rootId = rootId,
            libraryRootId = libRootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                favId to InventoryFolder(favId, rootId, "Favorites", ViewerSession.FT_FAVORITES, 1),
                lmId to InventoryFolder(lmId, rootId, "Landmarks", ViewerSession.FT_LANDMARK, 1),
                libRootId to InventoryFolder(libRootId, null, "Library", 8, 1),
                libLmId to InventoryFolder(libLmId, libRootId, "Landmarks", ViewerSession.FT_LANDMARK, 1),
            ),
            items = mapOf(
                favId to listOf(favLinkToPersonal, favLinkToLibrary),
                lmId to listOf(personalLm),
                libLmId to listOf(libraryLm),
            ),
            loaded = setOf(rootId, favId, lmId, libRootId, libLmId),
        )

        assertTrue(PlacesUiLogic.canMutateLandmark(personalLm, inv))
        assertTrue(PlacesUiLogic.canMutateLandmark(favLinkToPersonal, inv))
        assertEquals(personalLm, PlacesUiLogic.resolveEditableLandmarkTarget(favLinkToPersonal, inv))

        assertFalse(PlacesUiLogic.canMutateLandmark(libraryLm, inv))
        assertFalse(PlacesUiLogic.canMutateLandmark(favLinkToLibrary, inv))
    }

    @Test
    fun defaultLandmarkNameSaveGuardsTrashDetectionAndPendingResolutionWork() {
        assertEquals(
            "Welcome Plaza, Ahern (128, 64, 25)",
            PlacesUiLogic.defaultLandmarkName("Ahern", "Welcome Plaza", 128, 64, 25),
        )
        assertEquals(
            "Ahern (128, 64, 25)",
            PlacesUiLogic.defaultLandmarkName("Ahern", "   ", 128, 64, 25),
        )
        val longParcel = "P".repeat(70)
        assertEquals(
            63,
            PlacesUiLogic.defaultLandmarkName("Ahern", longParcel, 128, 64, 25).length,
        )

        assertTrue(PlacesUiLogic.canSaveLandmarkHere(isConnected = true, regionName = "Ahern"))
        assertFalse(PlacesUiLogic.canSaveLandmarkHere(isConnected = false, regionName = "Ahern"))
        assertFalse(PlacesUiLogic.canSaveLandmarkHere(isConnected = true, regionName = null))
        assertFalse(PlacesUiLogic.canSaveLandmarkHere(isConnected = true, regionName = "   "))

        val rootId = UUID.randomUUID()
        val trashId = UUID.randomUUID()
        val invWithTrash = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                trashId to InventoryFolder(trashId, rootId, "Trash", 14, 1),
            ),
        )
        val invWithoutTrash = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
            ),
        )
        assertTrue(PlacesUiLogic.hasTrashFolder(invWithTrash))
        assertFalse(PlacesUiLogic.hasTrashFolder(invWithoutTrash))

        val pending = ResolvedLandmark(
            itemId = UUID.randomUUID(),
            assetId = UUID.randomUUID(),
            name = "Pending Spot",
            description = "",
            isFavorite = false,
            status = ResolvedLandmark.Status.PENDING,
        )
        val unresolved = pending.copy(status = ResolvedLandmark.Status.UNRESOLVED)
        assertTrue(PlacesUiLogic.isPendingResolution(pending))
        assertFalse(PlacesUiLogic.isPendingResolution(unresolved))
        assertFalse(PlacesUiLogic.isPendingResolution(null))
    }

    @Test
    fun resolveLandmarkDestinationFollowsCachedAssetMapBlockRegionAndHintFallbackOrder() = runBlocking {
        val rootId = UUID.randomUUID()
        val landmarksFolderId = UUID.randomUUID()
        val assetId = UUID.randomUUID()
        val itemId = UUID.randomUUID()
        val item = InventoryItem(
            id = itemId,
            parentId = landmarksFolderId,
            name = "Oxbridge Hub",
            assetType = 3,
            invType = 3,
            description = "HintRegion (10, 20, 30)",
            assetId = assetId,
        )
        val inv = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                landmarksFolderId to InventoryFolder(landmarksFolderId, rootId, "Landmarks", 3, 1),
            ),
            items = mapOf(landmarksFolderId to listOf(item)),
        )

        // 1. Cached resolvedLandmarks takes precedence and avoids asset fetch.
        var fetchCalls = 0
        val cached = ResolvedLandmark(
            itemId = itemId,
            assetId = assetId,
            name = item.name,
            description = item.description,
            isFavorite = false,
            regionHandle = MapTiles.regionHandle(1000, 1001),
            regionName = "Caledon Oxbridge",
            gridX = 1000,
            gridY = 1001,
            localX = 128.4f,
            localY = 64.9f,
            localZ = 26.2f,
            status = ResolvedLandmark.Status.RESOLVED,
        )
        val fromCache = PlacesUiLogic.resolveLandmarkDestination(
            item = item,
            inv = inv,
            resolvedLandmarks = mapOf(itemId to cached),
            mapBlocks = emptyMap(),
            currentRegion = null,
            fetchLandmarkAsset = {
                fetchCalls++
                null
            },
        )
        assertEquals(0, fetchCalls)
        assertEquals(
            ResolvedLandmarkDestination(
                destination = SlurlDestination(region = "Caledon Oxbridge", x = 128, y = 64, z = 26),
                slurl = "secondlife://Caledon%20Oxbridge/128/64/26",
            ),
            fromCache,
        )

        // 2. Live fetchLandmarkAsset matched against mapBlocks.
        val handle = MapTiles.regionHandle(997, 1002)
        val assetData = LandmarkAssetData(
            version = 2,
            regionId = UUID.randomUUID(),
            regionHandle = handle,
            gridX = 997,
            gridY = 1002,
            localX = 144.6f,
            localY = 92.2f,
            localZ = 24.8f,
        )
        val block = MapBlockInfo(997, 1002, "London City", 13, 0L, 20, 5, Messages.NULL_UUID)
        val fromMapBlock = PlacesUiLogic.resolveLandmarkDestination(
            item = item,
            inv = inv,
            resolvedLandmarks = emptyMap(),
            mapBlocks = mapOf((997 to 1002) to block),
            currentRegion = null,
            fetchLandmarkAsset = { assetData },
        )
        assertEquals(
            ResolvedLandmarkDestination(
                destination = SlurlDestination(region = "London City", x = 144, y = 92, z = 24),
                slurl = "secondlife://London%20City/144/92/24",
            ),
            fromMapBlock,
        )

        // 3. Live fetchLandmarkAsset matched against currentRegion when mapBlocks lacks entry.
        val regionInfo = RegionInfo(
            name = "Ahern",
            access = 13,
            handle = handle,
            waterHeight = 20f,
            regionId = UUID.randomUUID(),
        )
        val fromCurrentRegion = PlacesUiLogic.resolveLandmarkDestination(
            item = item,
            inv = inv,
            resolvedLandmarks = emptyMap(),
            mapBlocks = emptyMap(),
            currentRegion = regionInfo,
            fetchLandmarkAsset = { assetData },
        )
        assertEquals(
            ResolvedLandmarkDestination(
                destination = SlurlDestination(region = "Ahern", x = 144, y = 92, z = 24),
                slurl = "secondlife://Ahern/144/92/24",
            ),
            fromCurrentRegion,
        )

        // 4. Live fetchLandmarkAsset uses hint region name with asset coordinates.
        val fromAssetPlusHint = PlacesUiLogic.resolveLandmarkDestination(
            item = item,
            inv = inv,
            resolvedLandmarks = emptyMap(),
            mapBlocks = emptyMap(),
            currentRegion = null,
            fetchLandmarkAsset = { assetData },
        )
        assertEquals(
            ResolvedLandmarkDestination(
                destination = SlurlDestination(region = "HintRegion", x = 144, y = 92, z = 24),
                slurl = "secondlife://HintRegion/144/92/24",
            ),
            fromAssetPlusHint,
        )

        // 5. Fallback to parseLocationHint when asset fetch fails.
        val fromHintFallback = PlacesUiLogic.resolveLandmarkDestination(
            item = item,
            inv = inv,
            resolvedLandmarks = emptyMap(),
            mapBlocks = emptyMap(),
            currentRegion = null,
            fetchLandmarkAsset = { error("network failure") },
        )
        assertEquals(
            ResolvedLandmarkDestination(
                destination = SlurlDestination(region = "HintRegion", x = 10, y = 20, z = 30),
                slurl = "secondlife://HintRegion/10/20/30",
            ),
            fromHintFallback,
        )

        // 6. Unresolved when both asset fetch and hint parsing fail.
        val unresolvable = item.copy(name = "Mystery Landmark", description = "No coords", assetId = null)
        val unresolvedDest = PlacesUiLogic.resolveLandmarkDestination(
            item = unresolvable,
            inv = inv,
            resolvedLandmarks = emptyMap(),
            mapBlocks = emptyMap(),
            currentRegion = null,
            fetchLandmarkAsset = { null },
        )
        assertNull(unresolvedDest)
    }

    @Test
    fun canToggleLandmarkFavoriteRejectsEmbeddedNotecardAndMissingInventoryItems() {
        val rootId = UUID.randomUUID()
        val landmarksFolderId = UUID.randomUUID()
        val storedItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = landmarksFolderId,
            name = "Stored Landmark",
            assetType = 3,
            invType = 3,
            description = "",
            assetId = UUID.randomUUID(),
        )
        val embeddedItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = Messages.NULL_UUID,
            name = "Notecard Embedded Landmark",
            assetType = 3,
            invType = 3,
            description = "",
            assetId = UUID.randomUUID(),
        )
        val missingItem = storedItem.copy(id = UUID.randomUUID())

        val inv = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                landmarksFolderId to InventoryFolder(landmarksFolderId, rootId, "Landmarks", 3, 1),
            ),
            items = mapOf(landmarksFolderId to listOf(storedItem)),
        )

        assertTrue(PlacesUiLogic.canToggleLandmarkFavorite(storedItem, inv))
        assertFalse(PlacesUiLogic.canToggleLandmarkFavorite(embeddedItem, inv))
        assertFalse(PlacesUiLogic.canToggleLandmarkFavorite(missingItem, inv))
    }
}
