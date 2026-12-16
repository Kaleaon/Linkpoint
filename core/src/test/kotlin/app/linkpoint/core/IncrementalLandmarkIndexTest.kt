package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.HttpResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

class IncrementalLandmarkIndexTest {

    private fun fakeHttp() = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }

    private fun makeLogin(
        sim: FakeSim,
        folders: List<InventoryFolder>,
        rootId: UUID,
    ): LoginResult = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = UUID.randomUUID().toString(),
        circuitCode = 42,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "",
        firstName = "Index",
        lastName = "Tester",
        regionX = 256_000,
        regionY = 256_256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = rootId.toString(),
        mfaHash = null,
        raw = emptyMap(),
        inventorySkeleton = folders,
    )

    private fun referenceExtractFavoriteLandmarks(inv: InventoryState): List<InventoryItem> {
        val favFolderId = inv.folders.values.firstOrNull { it.typeDefault == ViewerSession.FT_FAVORITES }?.id
            ?: return emptyList()
        return inv.items[favFolderId].orEmpty()
            .filter { inv.effectiveAssetType(it) == ViewerSession.FT_LANDMARK }
            .sortedBy { it.name.lowercase() }
    }

    private fun referenceExtractAllLandmarks(inv: InventoryState): List<InventoryItem> {
        val trashId = inv.trashFolderId()
        val favId = inv.folders.values.firstOrNull { it.typeDefault == ViewerSession.FT_FAVORITES }?.id
        val primary = ArrayList<InventoryItem>()
        val seenAssetIds = HashSet<UUID>()
        val seenNameDesc = HashSet<Pair<String, String>>()
        for ((folderId, items) in inv.items) {
            if (folderId == trashId || folderId == favId || inv.isFolderInTrash(folderId) || inv.isLibraryFolder(folderId)) continue
            val checkOrphanLibrary = folderId !in inv.folders
            for (item in items) {
                if (checkOrphanLibrary && inv.isLibraryItem(item)) continue
                if (inv.effectiveAssetType(item) != ViewerSession.FT_LANDMARK) continue
                primary += item
                inv.resolveItem(item).assetId?.let { seenAssetIds += it }
                seenNameDesc += item.name.lowercase() to item.description.lowercase()
            }
        }
        if (favId != null) {
            for (item in inv.items[favId].orEmpty()) {
                if (inv.effectiveAssetType(item) != ViewerSession.FT_LANDMARK) continue
                val resolvedAsset = inv.resolveItem(item).assetId
                val alreadyPresent = (resolvedAsset != null && resolvedAsset in seenAssetIds) ||
                    (item.name.lowercase() to item.description.lowercase()) in seenNameDesc
                if (!alreadyPresent) {
                    primary += item
                }
            }
        }
        return primary.sortedBy { it.name.lowercase() }
    }

    private fun assertParityWithReference(incremental: InventoryState) {
        // Run incremental extraction first and verify it never initializes itemById.
        val incFav = ViewerSession.extractFavoriteLandmarks(incremental)
        val incAll = ViewerSession.extractAllLandmarks(incremental)
        assertFalse(
            "Incremental landmark extraction must not initialize InventoryState.itemById",
            incremental.isItemByIdInitialized(),
        )

        // Compare against a fresh reference copy where reference helpers use resolveItem/itemById.
        val refState = InventoryState(
            rootId = incremental.rootId,
            folders = incremental.folders,
            items = incremental.items,
            loaded = incremental.loaded,
            libraryRootId = incremental.libraryRootId,
            libraryOwnerId = incremental.libraryOwnerId,
        )
        val refFav = referenceExtractFavoriteLandmarks(refState)
        val refAll = referenceExtractAllLandmarks(refState)
        assertEquals("Favorite landmarks must match reference extraction", refFav, incFav)
        assertEquals("All landmarks must match reference extraction", refAll, incAll)
    }

    @Test
    fun landmarkFlowEmissionsNeverHoldInventoryLock() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val rootId = UUID.randomUUID()
        val favId = UUID.randomUUID()
        val lmId = UUID.randomUUID()
        val folders = listOf(
            InventoryFolder(rootId, null, "My Inventory", 8, 1),
            InventoryFolder(favId, rootId, "Favorites", ViewerSession.FT_FAVORITES, 1),
            InventoryFolder(lmId, rootId, "Landmarks", ViewerSession.FT_LANDMARK, 1),
        )
        FakeSim(regionName = "LockCheck").use { sim ->
            val session = ViewerSession(fakeHttp(), scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            val lockField = ViewerSession::class.java.getDeclaredField("inventoryLock").apply { isAccessible = true }
            val inventoryLock = lockField.get(session)!!

            val lockHeldDuringFavEmission = CopyOnWriteArrayList<Boolean>()
            val lockHeldDuringAllEmission = CopyOnWriteArrayList<Boolean>()
            val favJob = scope.launch(Dispatchers.Unconfined) {
                session.favoriteLandmarks.collect {
                    lockHeldDuringFavEmission += Thread.holdsLock(inventoryLock)
                }
            }
            val allJob = scope.launch(Dispatchers.Unconfined) {
                session.allLandmarks.collect {
                    lockHeldDuringAllEmission += Thread.holdsLock(inventoryLock)
                }
            }

            session.connect(makeLogin(sim, folders = folders, rootId = rootId))
            val createdId = session.createLandmarkHere(customName = "Post Lock Plaza", addToFavorites = true)
            assertNotNull(createdId)
            assertEquals(listOf("Post Lock Plaza"), session.favoriteLandmarks.value.map { it.name })
            assertEquals(listOf("Post Lock Plaza"), session.allLandmarks.value.map { it.name })

            // Trigger resetSessionState via logout + grid switch and verify lock is never held.
            session.logout()
            val resetMethod = ViewerSession::class.java.getDeclaredMethod("resetSessionState").apply { isAccessible = true }
            val _ = resetMethod.invoke(session)
            assertTrue(session.favoriteLandmarks.value.isEmpty())
            assertTrue(session.allLandmarks.value.isEmpty())

            favJob.cancel()
            allJob.cancel()

            assertTrue("Expected at least 3 favoriteLandmarks emissions", lockHeldDuringFavEmission.size >= 3)
            assertTrue("Expected at least 3 allLandmarks emissions", lockHeldDuringAllEmission.size >= 3)
            assertFalse(
                "inventoryLock must never be held during favoriteLandmarks emission",
                lockHeldDuringFavEmission.any { it },
            )
            assertFalse(
                "inventoryLock must never be held during allLandmarks emission",
                lockHeldDuringAllEmission.any { it },
            )
        }
        scope.cancel()
    }

    @Test
    fun incrementalIndexMatchesReferenceAcrossAdditionsMovesDeletionsTrashAndMultiHopLinks() {
        val rootId = UUID.randomUUID()
        val favId = UUID.randomUUID()
        val lmId = UUID.randomUUID()
        val customId = UUID.randomUUID()
        val trashId = UUID.randomUUID()
        val folderMap = mapOf(
            rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
            favId to InventoryFolder(favId, rootId, "Favorites", ViewerSession.FT_FAVORITES, 1),
            lmId to InventoryFolder(lmId, rootId, "Landmarks", ViewerSession.FT_LANDMARK, 1),
            customId to InventoryFolder(customId, rootId, "Custom Places", -1, 1),
            trashId to InventoryFolder(trashId, rootId, "Trash", 14, 1),
        )

        val targetLmId = UUID.randomUUID()
        val targetLmAsset = UUID.randomUUID()
        val hop1Id = UUID.randomUUID()
        val hop2Id = UUID.randomUUID()
        val unloadedLinkId = UUID.randomUUID()
        val favOnlyId = UUID.randomUUID()
        val cycleAId = UUID.randomUUID()
        val cycleBId = UUID.randomUUID()
        val trashLmId = UUID.randomUUID()

        val targetLm = InventoryItem(
            id = targetLmId,
            parentId = lmId,
            name = "Ahern Welcome",
            assetType = 3,
            invType = 3,
            description = "Main hub",
            assetId = targetLmAsset,
        )
        val hop2Link = InventoryItem(
            id = hop2Id,
            parentId = customId,
            name = "Ahern Hop 2",
            assetType = 24,
            invType = 0, // Relies on target resolution rather than invType fallback
            description = "",
            assetId = targetLmId,
        )
        val hop1FavLink = InventoryItem(
            id = hop1Id,
            parentId = favId,
            name = "Ahern Welcome",
            assetType = 24,
            invType = 0, // Multi-hop chain: hop1FavLink -> hop2Link -> targetLm
            description = "Main hub",
            assetId = hop2Id,
        )
        val unloadedFavLink = InventoryItem(
            id = unloadedLinkId,
            parentId = favId,
            name = "Pending Region",
            assetType = 24,
            invType = 3, // Unloaded target, relies on invType == 3 fallback
            description = "Loaded in later wave",
            assetId = UUID.randomUUID(),
        )
        val favOnlyLm = InventoryItem(
            id = favOnlyId,
            parentId = favId,
            name = "Alpha Favorite Only",
            assetType = 3,
            invType = 3,
            description = "Unique",
            assetId = UUID.randomUUID(),
        )
        val nonLandmarkTexture = InventoryItem(
            id = UUID.randomUUID(),
            parentId = customId,
            name = "Brick Texture",
            assetType = 0,
            invType = 0,
            description = "",
            assetId = UUID.randomUUID(),
        )
        val cycleA = InventoryItem(
            id = cycleAId,
            parentId = customId,
            name = "Cycle A",
            assetType = 24,
            invType = 3,
            description = "",
            assetId = cycleBId,
        )
        val cycleB = InventoryItem(
            id = cycleBId,
            parentId = customId,
            name = "Cycle B",
            assetType = 24,
            invType = 3,
            description = "",
            assetId = cycleAId,
        )
        val trashLm = InventoryItem(
            id = trashLmId,
            parentId = trashId,
            name = "Deleted Spot",
            assetType = 3,
            invType = 3,
            description = "",
            assetId = UUID.randomUUID(),
        )

        var state = InventoryState(rootId = rootId, folders = folderMap)
        assertParityWithReference(state)

        // Wave 1: Favorites arrives BEFORE target folder (unresolved multi-hop link + invType fallback).
        val wave1Fav = listOf(hop1FavLink, unloadedFavLink, favOnlyLm)
        state = state.copyWithFolderItemsDelta(
            items = state.items + (favId to wave1Fav),
            loaded = state.loaded + favId,
            updatedFolders = mapOf(favId to wave1Fav),
        )
        assertParityWithReference(state)
        // hop1FavLink has invType=0 and hop2Link isn't loaded yet, so only unloadedFavLink & favOnlyLm appear.
        assertEquals(listOf("Alpha Favorite Only", "Pending Region"), ViewerSession.extractFavoriteLandmarks(state).map { it.name })

        // Wave 2: Custom folder arrives with hop2Link, cyclic links, and non-landmark texture.
        val wave2Custom = listOf(hop2Link, nonLandmarkTexture, cycleA, cycleB)
        state = state.copyWithFolderItemsDelta(
            items = state.items + (customId to wave2Custom),
            loaded = state.loaded + customId,
            updatedFolders = mapOf(customId to wave2Custom),
        )
        assertParityWithReference(state)

        // Wave 3: Landmarks folder arrives with targetLm + Trash arrives with trashLm.
        // Multi-hop chain hop1FavLink -> hop2Link -> targetLm now resolves cleanly!
        val wave3Updated = mapOf(lmId to listOf(targetLm), trashId to listOf(trashLm))
        state = state.copyWithFolderItemsDelta(
            items = state.items + wave3Updated,
            loaded = state.loaded + lmId + trashId,
            updatedFolders = wave3Updated,
        )
        assertParityWithReference(state)
        assertEquals(
            listOf("Ahern Welcome", "Alpha Favorite Only", "Pending Region"),
            ViewerSession.extractFavoriteLandmarks(state).map { it.name },
        )
        assertFalse(ViewerSession.extractAllLandmarks(state).any { it.id == trashLmId })

        // Wave 4: Move targetLm from Landmarks into Trash -> multi-hop link still resolves target asset,
        // while targetLm itself is excluded from non-Trash primary scan.
        val movedTargetInTrash = targetLm.copy(parentId = trashId)
        val wave4Updated = mapOf(lmId to emptyList(), trashId to listOf(trashLm, movedTargetInTrash))
        state = state.copyWithFolderItemsDelta(
            items = state.items + wave4Updated,
            updatedFolders = wave4Updated,
        )
        assertParityWithReference(state)

        // Wave 5: Delete customId folder completely -> hop1FavLink becomes unresolved again.
        state = state.copyWithFolderItemsDelta(
            items = state.items - customId,
            loaded = state.loaded - customId,
            removedFolderIds = listOf(customId),
        )
        assertParityWithReference(state)

        // Wave 6: Shared item ID in two folders (like createLandmarkHere) then delete from Favorites.
        val sharedId = UUID.randomUUID()
        val sharedLm = InventoryItem(sharedId, lmId, "Shared Spot", assetType = 3, invType = 3, description = "", assetId = sharedId)
        val sharedFav = sharedLm.copy(parentId = favId)
        val wave6Add = mapOf(lmId to listOf(sharedLm), favId to (state.items[favId].orEmpty() + sharedFav))
        state = state.copyWithFolderItemsDelta(items = state.items + wave6Add, updatedFolders = wave6Add)
        assertParityWithReference(state)

        val wave6RemoveFav = mapOf(favId to state.items[favId].orEmpty().filterNot { it.id == sharedId })
        state = state.copyWithFolderItemsDelta(items = state.items + wave6RemoveFav, updatedFolders = wave6RemoveFav)
        assertParityWithReference(state)
        assertTrue(ViewerSession.extractAllLandmarks(state).any { it.id == sharedId })
    }

    @Test
    fun multiWaveCrawlWithAtLinksNeverRebuildsItemById() {
        val rootId = UUID.randomUUID()
        val favId = UUID.randomUUID()
        val lmId = UUID.randomUUID()
        val folders = LinkedHashMap<UUID, InventoryFolder>()
        folders[rootId] = InventoryFolder(rootId, null, "My Inventory", 8, 1)
        folders[favId] = InventoryFolder(favId, rootId, "Favorites", ViewerSession.FT_FAVORITES, 1)
        folders[lmId] = InventoryFolder(lmId, rootId, "Landmarks", ViewerSession.FT_LANDMARK, 1)

        val targetIds = List(20) { UUID.randomUUID() }
        val favLinks = targetIds.mapIndexed { idx, targetId ->
            InventoryItem(
                id = UUID.randomUUID(),
                parentId = favId,
                name = "Pinned $idx",
                assetType = 24,
                invType = 3,
                description = "Pinned landmark $idx",
                assetId = targetId,
            )
        }

        var state = InventoryState(rootId = rootId, folders = folders)
        state = state.copyWithFolderItemsDelta(
            items = state.items + (favId to favLinks),
            loaded = state.loaded + favId,
            updatedFolders = mapOf(favId to favLinks),
        )
        assertEquals(20, ViewerSession.extractFavoriteLandmarks(state).size)
        assertFalse(state.isItemByIdInitialized())

        // Simulate 25 crawl waves of 16 folders each (4,000 non-landmark items + 20 target landmarks in the final wave).
        for (wave in 0 until 25) {
            val waveFolders = LinkedHashMap<UUID, InventoryFolder>(16)
            val waveItems = LinkedHashMap<UUID, List<InventoryItem>>(16)
            for (f in 0 until 16) {
                val fid = UUID.randomUUID()
                waveFolders[fid] = InventoryFolder(fid, rootId, "Wave${wave}_F$f", -1, 1)
                val items = List(10) { i ->
                    InventoryItem(
                        id = UUID.randomUUID(),
                        parentId = fid,
                        name = "Item_${wave}_${f}_$i",
                        assetType = 0,
                        invType = 0,
                        description = "",
                        assetId = UUID.randomUUID(),
                    )
                }
                waveItems[fid] = items
            }
            if (wave == 24) {
                waveItems[lmId] = targetIds.mapIndexed { idx, targetId ->
                    InventoryItem(
                        id = targetId,
                        parentId = lmId,
                        name = "Pinned $idx",
                        assetType = 3,
                        invType = 3,
                        description = "Pinned landmark $idx",
                        assetId = UUID.randomUUID(),
                    )
                }
            }
            val nextFolders = LinkedHashMap<UUID, InventoryFolder>(state.folders.size + waveFolders.size).apply {
                putAll(state.folders)
                putAll(waveFolders)
            }
            val nextItems = LinkedHashMap<UUID, List<InventoryItem>>(state.items.size + waveItems.size).apply {
                putAll(state.items)
                putAll(waveItems)
            }
            val nextLoaded = LinkedHashSet<UUID>(state.loaded.size + waveItems.size).apply {
                addAll(state.loaded)
                addAll(waveItems.keys)
            }
            state = state.copyWithFolderItemsDelta(
                folders = nextFolders,
                items = nextItems,
                loaded = nextLoaded,
                updatedFolders = waveItems,
            )

            val favs = ViewerSession.extractFavoriteLandmarks(state)
            val all = ViewerSession.extractAllLandmarks(state)
            assertEquals(20, favs.size)
            assertEquals(20, all.size)
            assertFalse(
                "InventoryState.itemById must not initialize during wave $wave",
                state.isItemByIdInitialized(),
            )
        }
    }

    @Test
    fun directInventoryStateConstructionLazilyInitializesLandmarkIndexWithoutItemById() {
        val rootId = UUID.randomUUID()
        val favId = UUID.randomUUID()
        val lmId = UUID.randomUUID()
        val targetId = UUID.randomUUID()
        val target = InventoryItem(targetId, lmId, "Direct Target", assetType = 3, invType = 3, description = "", assetId = UUID.randomUUID())
        val link = InventoryItem(UUID.randomUUID(), favId, "Direct Target", assetType = 24, invType = 0, description = "", assetId = targetId)

        val direct = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                favId to InventoryFolder(favId, rootId, "Favorites", ViewerSession.FT_FAVORITES, 1),
                lmId to InventoryFolder(lmId, rootId, "Landmarks", ViewerSession.FT_LANDMARK, 1),
            ),
            items = mapOf(
                favId to listOf(link),
                lmId to listOf(target),
            ),
            loaded = setOf(rootId, favId, lmId),
        )

        assertEquals(listOf("Direct Target"), ViewerSession.extractFavoriteLandmarks(direct).map { it.name })
        assertEquals(listOf("Direct Target"), ViewerSession.extractAllLandmarks(direct).map { it.name })
        assertFalse(direct.isItemByIdInitialized())

        // Direct _inventory.value assignment in tests still updates derived flows synchronously without holding inventoryLock.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = ViewerSession(fakeHttp(), scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)

        @Suppress("UNCHECKED_CAST")
        val invFlow = ViewerSession::class.java.getDeclaredField("_inventory").apply { isAccessible = true }
            .get(session) as MutableStateFlow<InventoryState>
        invFlow.value = direct
        assertEquals(listOf("Direct Target"), session.favoriteLandmarks.value.map { it.name })
        assertEquals(listOf("Direct Target"), session.allLandmarks.value.map { it.name })
        assertFalse(direct.isItemByIdInitialized())
        scope.cancel()
    }

    @Test
    fun excludesTrashedSubfoldersLibraryFoldersAndOrphanLibraryItemsWithoutInitializingItemById() {
        val rootId = UUID.randomUUID()
        val favId = UUID.randomUUID()
        val lmId = UUID.randomUUID()
        val trashId = UUID.randomUUID()
        val trashSubId = UUID.randomUUID()
        val trashNestedId = UUID.randomUUID()
        val libRootId = UUID.randomUUID()
        val libLandmarksId = UUID.randomUUID()
        val orphanLibFolderId = UUID.randomUUID()
        val orphanPersonalFolderId = UUID.randomUUID()
        val libOwnerId = UUID.randomUUID()
        val personalOwnerId = UUID.randomUUID()

        val activeLm = InventoryItem(
            id = UUID.randomUUID(),
            parentId = lmId,
            name = "Active Harbor",
            assetType = 3,
            invType = 3,
            description = "",
            assetId = UUID.randomUUID(),
            ownerId = personalOwnerId,
        )
        val trashSubLm = InventoryItem(
            id = UUID.randomUUID(),
            parentId = trashSubId,
            name = "Trashed Subfolder Spot",
            assetType = 3,
            invType = 3,
            description = "",
            assetId = UUID.randomUUID(),
            ownerId = personalOwnerId,
        )
        val trashNestedLm = InventoryItem(
            id = UUID.randomUUID(),
            parentId = trashNestedId,
            name = "Deeply Trashed Spot",
            assetType = 3,
            invType = 3,
            description = "",
            assetId = UUID.randomUUID(),
            ownerId = personalOwnerId,
        )
        val libLm = InventoryItem(
            id = UUID.randomUUID(),
            parentId = libLandmarksId,
            name = "Library Welcome",
            assetType = 3,
            invType = 3,
            description = "",
            assetId = UUID.randomUUID(),
            ownerId = libOwnerId,
        )
        val orphanLibLm = InventoryItem(
            id = UUID.randomUUID(),
            parentId = orphanLibFolderId,
            name = "Orphan Library Welcome",
            assetType = 3,
            invType = 3,
            description = "",
            assetId = UUID.randomUUID(),
            ownerId = libOwnerId,
        )
        val orphanPersonalLm = InventoryItem(
            id = UUID.randomUUID(),
            parentId = orphanPersonalFolderId,
            name = "Orphan Personal Spot",
            assetType = 3,
            invType = 3,
            description = "",
            assetId = UUID.randomUUID(),
            ownerId = personalOwnerId,
        )

        val state = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                favId to InventoryFolder(favId, rootId, "Favorites", ViewerSession.FT_FAVORITES, 1),
                lmId to InventoryFolder(lmId, rootId, "Landmarks", ViewerSession.FT_LANDMARK, 1),
                trashId to InventoryFolder(trashId, rootId, "Trash", 14, 1),
                trashSubId to InventoryFolder(trashSubId, trashId, "Old Places", -1, 1),
                trashNestedId to InventoryFolder(trashNestedId, trashSubId, "Archive", -1, 1),
                libRootId to InventoryFolder(libRootId, null, "Library", 8, 1),
                libLandmarksId to InventoryFolder(libLandmarksId, libRootId, "Landmarks", ViewerSession.FT_LANDMARK, 1),
            ),
            items = mapOf(
                lmId to listOf(activeLm),
                trashSubId to listOf(trashSubLm),
                trashNestedId to listOf(trashNestedLm),
                libLandmarksId to listOf(libLm),
                orphanLibFolderId to listOf(orphanLibLm),
                orphanPersonalFolderId to listOf(orphanPersonalLm),
            ),
            loaded = setOf(rootId, favId, lmId, trashId, trashSubId, trashNestedId, libRootId, libLandmarksId),
            libraryRootId = libRootId,
            libraryOwnerId = libOwnerId,
        )

        assertParityWithReference(state)
        assertEquals(
            listOf("Active Harbor", "Orphan Personal Spot"),
            ViewerSession.extractAllLandmarks(state).map { it.name },
        )
        assertFalse(state.isItemByIdInitialized())
    }

    @Test
    fun movingFolderIntoAndOutOfTrashRefreshesDerivedAllLandmarksWhenIndexUnchanged() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val rootId = UUID.randomUUID()
        val favId = UUID.randomUUID()
        val lmId = UUID.randomUUID()
        val customId = UUID.randomUUID()
        val trashId = UUID.randomUUID()
        val folders = listOf(
            InventoryFolder(rootId, null, "My Inventory", 8, 1),
            InventoryFolder(favId, rootId, "Favorites", ViewerSession.FT_FAVORITES, 1),
            InventoryFolder(lmId, rootId, "Landmarks", ViewerSession.FT_LANDMARK, 1),
            InventoryFolder(customId, rootId, "Trip Spots", -1, 1),
            InventoryFolder(trashId, rootId, "Trash", 14, 1),
        )
        val activeLm = InventoryItem(
            id = UUID.randomUUID(),
            parentId = lmId,
            name = "Home Plaza",
            assetType = 3,
            invType = 3,
            description = "",
            assetId = UUID.randomUUID(),
        )
        val folderLm = InventoryItem(
            id = UUID.randomUUID(),
            parentId = customId,
            name = "Beach Cove",
            assetType = 3,
            invType = 3,
            description = "",
            assetId = UUID.randomUUID(),
        )

        FakeSim(regionName = "FolderTrashRefresh").use { sim ->
            val session = ViewerSession(fakeHttp(), scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            session.connect(makeLogin(sim, folders = folders, rootId = rootId))

            @Suppress("UNCHECKED_CAST")
            val invFlow = ViewerSession::class.java.getDeclaredField("_inventory").apply { isAccessible = true }
                .get(session) as MutableStateFlow<InventoryState>
            invFlow.value = session.inventory.value.copy(
                items = mapOf(
                    lmId to listOf(activeLm),
                    customId to listOf(folderLm),
                ),
                loaded = setOf(rootId, favId, lmId, customId, trashId),
            )
            assertEquals(listOf("Beach Cove", "Home Plaza"), session.allLandmarks.value.map { it.name })

            // Moving the folder into Trash preserves items/landmarkIndex while changing folders.
            session.trashInventoryFolderAsync(customId)
            assertEquals(listOf("Home Plaza"), session.allLandmarks.value.map { it.name })

            // Restoring the folder out of Trash restores its landmarks in allLandmarks.
            session.moveInventoryFolderAsync(customId, rootId)
            assertEquals(listOf("Beach Cove", "Home Plaza"), session.allLandmarks.value.map { it.name })

            session.logout()
        }
        scope.cancel()
    }
}
