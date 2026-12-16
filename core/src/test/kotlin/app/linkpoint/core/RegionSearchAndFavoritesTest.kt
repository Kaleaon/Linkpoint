package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.MapBlockInfo
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class RegionSearchAndFavoritesTest {

    private fun mapBlockReplyPacket(agentId: UUID, blocks: List<MapBlockInfo>): Outgoing {
        val w = WireWriter().uuid(agentId).u32(0).u8(blocks.size)
        for (b in blocks) {
            w.u16(b.x)
                .u16(b.y)
                .str1(b.name)
                .u8(b.access)
                .u32(b.regionFlags)
                .u8(b.waterHeight)
                .u8(b.agents)
                .uuid(b.mapImageId)
        }
        return Outgoing(Msg.MapBlockReply, w.toByteArray(), true)
    }

    private fun sentinelBlock() = MapBlockInfo(
        x = 0,
        y = 0,
        name = "",
        access = 255,
        regionFlags = 0L,
        waterHeight = 0,
        agents = 0,
        mapImageId = Messages.NULL_UUID,
    )

    private fun fakeHttp() = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }

    private fun makeLogin(sim: FakeSim, folders: List<InventoryFolder> = emptyList(), rootId: UUID? = null): LoginResult = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = UUID.randomUUID().toString(),
        circuitCode = 99,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "",
        firstName = "Search",
        lastName = "Tester",
        regionX = 256_000,
        regionY = 256_256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = rootId?.toString(),
        mfaHash = null,
        raw = emptyMap(),
        inventorySkeleton = folders,
    )

    @Test
    fun searchRegionsByNameAccumulatesMultiPacketMatchesUntilSentinelAndFiltersOffline() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        FakeSim().use { sim ->
            val session = ViewerSession(fakeHttp(), scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            session.connect(makeLogin(sim))

            val searchDeferred = async { session.searchRegionsByName("Aher", timeoutMs = 4_000L) }
            val _ = sim.awaitPacket(Msg.MapNameRequest)
            assertTrue("Expected MapNameRequest to be sent", Msg.MapNameRequest in sim.received)

            // Packet 1: partial matches + an offline region + an unrelated viewport block
            sim.inject(
                mapBlockReplyPacket(
                    sim.agent,
                    listOf(
                        MapBlockInfo(1000, 1001, "Ahern North", access = 21, regionFlags = 0L, waterHeight = 20, agents = 4, mapImageId = Messages.NULL_UUID),
                        MapBlockInfo(1002, 1000, "Ahern Offline", access = 254, regionFlags = 0L, waterHeight = 20, agents = 0, mapImageId = Messages.NULL_UUID),
                        MapBlockInfo(999, 999, "Morris", access = 13, regionFlags = 0L, waterHeight = 20, agents = 2, mapImageId = Messages.NULL_UUID),
                    ),
                ),
            )
            delay(30)
            assertFalse("Search should wait for sentinel before completing", searchDeferred.isCompleted)

            // Packet 2: another match + canonical (0, 0, "") sentinel
            sim.inject(
                mapBlockReplyPacket(
                    sim.agent,
                    listOf(
                        MapBlockInfo(1000, 1000, "Ahern", access = 13, regionFlags = 0L, waterHeight = 20, agents = 18, mapImageId = Messages.NULL_UUID),
                        MapBlockInfo(1001, 1000, "Ahern Sandbox", access = 13, regionFlags = 0L, waterHeight = 20, agents = 9, mapImageId = Messages.NULL_UUID),
                        sentinelBlock(),
                    ),
                ),
            )

            val results = searchDeferred.await()
            assertEquals(listOf("Ahern", "Ahern North", "Ahern Sandbox"), results.map { it.name })
            assertEquals(18, results[0].agents)
            assertEquals(21, results[1].access)
            session.logout()
        }
        scope.cancel()
    }

    @Test
    fun searchRegionsByNameReturnsAccumulatedResultsOnTimeoutWhenSentinelMissing() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        FakeSim().use { sim ->
            val session = ViewerSession(fakeHttp(), scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            session.connect(makeLogin(sim))

            val searchDeferred = async { session.searchRegionsByName("Caledon", timeoutMs = 250L) }
            val _ = sim.awaitPacket(Msg.MapNameRequest)
            // Send a matching block with no trailing sentinel
            sim.inject(
                mapBlockReplyPacket(
                    sim.agent,
                    listOf(
                        MapBlockInfo(1010, 1010, "Caledon Oxbridge", access = 13, regionFlags = 0L, waterHeight = 20, agents = 12, mapImageId = Messages.NULL_UUID),
                    ),
                ),
            )

            val results = searchDeferred.await()
            assertEquals(listOf("Caledon Oxbridge"), results.map { it.name })

            // Blank query returns immediately with empty list
            assertTrue(session.searchRegionsByName("   ", timeoutMs = 100L).isEmpty())
            session.logout()
        }
        scope.cancel()
    }

    @Test
    fun searchRegionsByNameIsIsolatedFromConcurrentTeleportLookup() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        FakeSim().use { sim ->
            sim.knownRegions += Triple("TargetSim", 1050, 1060)
            val session = ViewerSession(fakeHttp(), scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            session.connect(makeLogin(sim))

            // Start a partial search for "Ahern"
            val searchJob = async { session.searchRegionsByName("Ahern", timeoutMs = 3_000L) }
            val _ = sim.awaitPacket(Msg.MapNameRequest)

            // Concurrently start a teleport lookup for "TargetSim" — must not overwrite searchRegionsByName
            val teleportJob = async { session.teleport("TargetSim", 128f, 128f, 30f) }

            // Wait for teleport to receive its exact MapBlockReply from FakeSim and issue TeleportLocationRequest
            val _ = sim.awaitTeleportRequest()
            teleportJob.await()
            assertEquals(1, sim.teleportRequests.size)

            // Search must still be alive and receive its own Ahern reply + sentinel
            sim.inject(
                mapBlockReplyPacket(
                    sim.agent,
                    listOf(
                        MapBlockInfo(1000, 1000, "Ahern", access = 13, regionFlags = 0L, waterHeight = 20, agents = 7, mapImageId = Messages.NULL_UUID),
                        sentinelBlock(),
                    ),
                ),
            )
            val results = searchJob.await()
            assertEquals(listOf("Ahern"), results.map { it.name })
            session.logout()
        }
        scope.cancel()
    }

    @Test
    fun emptyMapBlockReplyDuringActiveRegionSearchDoesNotFailConcurrentTeleportLookup() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        FakeSim().use { sim ->
            val session = ViewerSession(fakeHttp(), scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            session.connect(makeLogin(sim))

            val searchJob = async { session.searchRegionsByName("Ahern", timeoutMs = 3_000L) }
            val _ = sim.awaitPacket(Msg.MapNameRequest)

            // TargetSim is not in sim.knownRegions, so FakeSim replies with an empty MapBlockReply
            // while both activeRegionSearch and teleport's mapReply are in flight.
            val teleportJob = async { session.teleport("TargetSim", 128f, 128f, 30f) }
            sim.awaitCondition { sim.received.count { it == Msg.MapNameRequest } >= 2 }

            sim.inject(
                mapBlockReplyPacket(
                    sim.agent,
                    listOf(
                        MapBlockInfo(1050, 1060, "TargetSim", access = 13, regionFlags = 0L, waterHeight = 20, agents = 1, mapImageId = Messages.NULL_UUID),
                    ),
                ),
            )
            val _ = sim.awaitTeleportRequest()
            teleportJob.await()
            assertEquals(1, sim.teleportRequests.size)

            sim.inject(
                mapBlockReplyPacket(
                    sim.agent,
                    listOf(
                        MapBlockInfo(1000, 1000, "Ahern", access = 13, regionFlags = 0L, waterHeight = 20, agents = 7, mapImageId = Messages.NULL_UUID),
                        sentinelBlock(),
                    ),
                ),
            )
            val results = searchJob.await()
            assertEquals(listOf("Ahern"), results.map { it.name })
            session.logout()
        }
        scope.cancel()
    }

    @Test
    fun favoritesAndLandmarksFolderFilteringHandlesLinksAndTrashExclusion() {
        val rootId = UUID.randomUUID()
        val favId = UUID.randomUUID()
        val lmId = UUID.randomUUID()
        val trashId = UUID.randomUUID()
        val otherId = UUID.randomUUID()

        val ahernAsset = UUID.randomUUID()
        val caledonAsset = UUID.randomUUID()
        val favOnlyAsset = UUID.randomUUID()
        val trashedAsset = UUID.randomUUID()

        val ahernLm = InventoryItem(
            id = UUID.randomUUID(),
            parentId = lmId,
            name = "Ahern Hub",
            assetType = 3,
            invType = 3,
            description = "Ahern (128, 128, 30)",
            assetId = ahernAsset,
        )
        val caledonLm = InventoryItem(
            id = UUID.randomUUID(),
            parentId = otherId,
            name = "Caledon",
            assetType = 3,
            invType = 3,
            description = "Caledon (64, 64, 25)",
            assetId = caledonAsset,
        )
        val ahernFavLink = InventoryItem(
            id = UUID.randomUUID(),
            parentId = favId,
            name = "Ahern Hub",
            assetType = ViewerSession.AT_LINK,
            invType = 3,
            description = "",
            assetId = ahernLm.id,
        )
        val favOnlyLm = InventoryItem(
            id = UUID.randomUUID(),
            parentId = favId,
            name = "Home Base",
            assetType = 3,
            invType = 3,
            description = "Morris (128, 128, 25)",
            assetId = favOnlyAsset,
        )
        val nonLandmarkInFav = InventoryItem(
            id = UUID.randomUUID(),
            parentId = favId,
            name = "Readme Notecard",
            assetType = 7,
            invType = 7,
            description = "",
            assetId = UUID.randomUUID(),
        )
        val trashedLm = InventoryItem(
            id = UUID.randomUUID(),
            parentId = trashId,
            name = "Deleted Spot",
            assetType = 3,
            invType = 3,
            description = "",
            assetId = trashedAsset,
        )

        val inv = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                favId to InventoryFolder(favId, rootId, "Favorites", ViewerSession.FT_FAVORITES, 1),
                lmId to InventoryFolder(lmId, rootId, "Landmarks", ViewerSession.FT_LANDMARK, 1),
                trashId to InventoryFolder(trashId, rootId, "Trash", 14, 1),
                otherId to InventoryFolder(otherId, rootId, "Custom Places", -1, 1),
            ),
            items = mapOf(
                favId to listOf(ahernFavLink, favOnlyLm, nonLandmarkInFav),
                lmId to listOf(ahernLm),
                otherId to listOf(caledonLm),
                trashId to listOf(trashedLm),
            ),
            loaded = setOf(rootId, favId, lmId, trashId, otherId),
        )

        val favorites = ViewerSession.extractFavoriteLandmarks(inv)
        assertEquals(listOf("Ahern Hub", "Home Base"), favorites.map { it.name })

        val allLandmarks = ViewerSession.extractAllLandmarks(inv)
        assertEquals(listOf("Ahern Hub", "Caledon", "Home Base"), allLandmarks.map { it.name })
    }

    @Test
    fun createLandmarkHereWithAddToFavoritesPopulatesBothFoldersAndReactiveFlows() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val rootId = UUID.randomUUID()
        val favId = UUID.randomUUID()
        val lmId = UUID.randomUUID()
        val folders = listOf(
            InventoryFolder(rootId, null, "My Inventory", 8, 1),
            InventoryFolder(favId, rootId, "Favorites", ViewerSession.FT_FAVORITES, 1),
            InventoryFolder(lmId, rootId, "Landmarks", ViewerSession.FT_LANDMARK, 1),
        )
        FakeSim(regionName = "Morris").use { sim ->
            val session = ViewerSession(fakeHttp(), scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            session.connect(makeLogin(sim, folders = folders, rootId = rootId))

            assertEquals(favId, session.favoritesFolderId())
            assertEquals(lmId, session.landmarksFolderId())
            assertTrue(session.favoriteLandmarks.value.isEmpty())

            val createdId = session.createLandmarkHere(customName = "My Lookout", addToFavorites = true)
            assertNotNull(createdId)

            assertEquals(listOf("My Lookout"), session.favoriteLandmarks.value.map { it.name })
            assertEquals(listOf("My Lookout"), session.allLandmarks.value.map { it.name })
            assertEquals(1, session.inventory.value.items[lmId].orEmpty().size)
            assertEquals(1, session.inventory.value.items[favId].orEmpty().size)
            session.logout()
        }
        scope.cancel()
    }

    @Test
    fun extractAllLandmarksExcludesTrashedSubfoldersAndLibraryItems() {
        val rootId = UUID.randomUUID()
        val favId = UUID.randomUUID()
        val lmId = UUID.randomUUID()
        val trashId = UUID.randomUUID()
        val trashSubId = UUID.randomUUID()
        val trashNestedId = UUID.randomUUID()
        val libRootId = UUID.randomUUID()
        val libLandmarksId = UUID.randomUUID()
        val orphanLibFolderId = UUID.randomUUID()
        val libOwnerId = UUID.randomUUID()

        val activeLm = InventoryItem(
            id = UUID.randomUUID(),
            parentId = lmId,
            name = "Ahern Hub",
            assetType = 3,
            invType = 3,
            description = "",
            assetId = UUID.randomUUID(),
        )
        val trashedSubLm = InventoryItem(
            id = UUID.randomUUID(),
            parentId = trashSubId,
            name = "Trashed Trip",
            assetType = 3,
            invType = 3,
            description = "",
            assetId = UUID.randomUUID(),
        )
        val trashedNestedLm = InventoryItem(
            id = UUID.randomUUID(),
            parentId = trashNestedId,
            name = "Nested Trashed Trip",
            assetType = 3,
            invType = 3,
            description = "",
            assetId = UUID.randomUUID(),
        )
        val favLinkToTrashedSub = InventoryItem(
            id = UUID.randomUUID(),
            parentId = favId,
            name = "Pinned Trashed Link",
            assetType = ViewerSession.AT_LINK,
            invType = 3,
            description = "",
            assetId = trashedSubLm.id,
        )
        val libLm = InventoryItem(
            id = UUID.randomUUID(),
            parentId = libLandmarksId,
            name = "Library Hub",
            assetType = 3,
            invType = 3,
            description = "",
            assetId = UUID.randomUUID(),
            ownerId = libOwnerId,
        )
        val orphanLibLm = InventoryItem(
            id = UUID.randomUUID(),
            parentId = orphanLibFolderId,
            name = "Orphan Library Hub",
            assetType = 3,
            invType = 3,
            description = "",
            assetId = UUID.randomUUID(),
            ownerId = libOwnerId,
        )

        val inv = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                favId to InventoryFolder(favId, rootId, "Favorites", ViewerSession.FT_FAVORITES, 1),
                lmId to InventoryFolder(lmId, rootId, "Landmarks", ViewerSession.FT_LANDMARK, 1),
                trashId to InventoryFolder(trashId, rootId, "Trash", 14, 1),
                trashSubId to InventoryFolder(trashSubId, trashId, "Old Folder", -1, 1),
                trashNestedId to InventoryFolder(trashNestedId, trashSubId, "Deeper Folder", -1, 1),
                libRootId to InventoryFolder(libRootId, null, "Library", 8, 1),
                libLandmarksId to InventoryFolder(libLandmarksId, libRootId, "Landmarks", ViewerSession.FT_LANDMARK, 1),
            ),
            items = mapOf(
                favId to listOf(favLinkToTrashedSub),
                lmId to listOf(activeLm),
                trashSubId to listOf(trashedSubLm),
                trashNestedId to listOf(trashedNestedLm),
                libLandmarksId to listOf(libLm),
                orphanLibFolderId to listOf(orphanLibLm),
            ),
            loaded = setOf(rootId, favId, lmId, trashId, trashSubId, trashNestedId, libRootId, libLandmarksId),
            libraryRootId = libRootId,
            libraryOwnerId = libOwnerId,
        )

        val allLandmarks = ViewerSession.extractAllLandmarks(inv)
        assertEquals(listOf("Ahern Hub", "Pinned Trashed Link"), allLandmarks.map { it.name })
    }

    @Test
    fun unpinLandmarkFromFavoritesMovesToLandmarksWhenOnlyTrashedSubfolderOrLibraryCopyExists() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val rootId = UUID.randomUUID()
        val favId = UUID.randomUUID()
        val lmId = UUID.randomUUID()
        val customId = UUID.randomUUID()
        val trashId = UUID.randomUUID()
        val trashSubId = UUID.randomUUID()
        val libRootId = UUID.randomUUID()
        val libLandmarksId = UUID.randomUUID()
        val orphanLibFolderId = UUID.randomUUID()
        val libOwnerId = UUID.randomUUID()

        val folders = listOf(
            InventoryFolder(rootId, null, "My Inventory", 8, 1),
            InventoryFolder(favId, rootId, "Favorites", ViewerSession.FT_FAVORITES, 1),
            InventoryFolder(lmId, rootId, "Landmarks", ViewerSession.FT_LANDMARK, 1),
            InventoryFolder(customId, rootId, "Custom Places", -1, 1),
            InventoryFolder(trashId, rootId, "Trash", 14, 1),
            InventoryFolder(trashSubId, trashId, "Trashed Subfolder", -1, 1),
            InventoryFolder(libRootId, null, "Library", 8, 1),
            InventoryFolder(libLandmarksId, libRootId, "Landmarks", ViewerSession.FT_LANDMARK, 1),
        )

        val trashedSubAsset = UUID.randomUUID()
        val libAsset = UUID.randomUUID()
        val orphanLibAsset = UUID.randomUUID()
        val trashedLinkTargetAsset = UUID.randomUUID()
        val activeDuplicateAsset = UUID.randomUUID()

        val favWithTrashedSubCopy = InventoryItem(
            id = UUID.randomUUID(),
            parentId = favId,
            name = "Trashed Sub Copy",
            assetType = 3,
            invType = 3,
            description = "",
            assetId = trashedSubAsset,
        )
        val trashedSubCopy = InventoryItem(
            id = UUID.randomUUID(),
            parentId = trashSubId,
            name = "Trashed Sub Copy",
            assetType = 3,
            invType = 3,
            description = "",
            assetId = trashedSubAsset,
        )
        val favWithLibCopy = InventoryItem(
            id = UUID.randomUUID(),
            parentId = favId,
            name = "Library Copy",
            assetType = 3,
            invType = 3,
            description = "",
            assetId = libAsset,
        )
        val libCopy = InventoryItem(
            id = UUID.randomUUID(),
            parentId = libLandmarksId,
            name = "Library Copy",
            assetType = 3,
            invType = 3,
            description = "",
            assetId = libAsset,
            ownerId = libOwnerId,
        )
        val favWithOrphanLibCopy = InventoryItem(
            id = UUID.randomUUID(),
            parentId = favId,
            name = "Orphan Library Copy",
            assetType = 3,
            invType = 3,
            description = "",
            assetId = orphanLibAsset,
        )
        val orphanLibCopy = InventoryItem(
            id = UUID.randomUUID(),
            parentId = orphanLibFolderId,
            name = "Orphan Library Copy",
            assetType = 3,
            invType = 3,
            description = "",
            assetId = orphanLibAsset,
            ownerId = libOwnerId,
        )
        val trashedLinkTarget = InventoryItem(
            id = UUID.randomUUID(),
            parentId = trashSubId,
            name = "Trashed Link Target",
            assetType = 3,
            invType = 3,
            description = "",
            assetId = trashedLinkTargetAsset,
        )
        val favLinkToTrashedTarget = InventoryItem(
            id = UUID.randomUUID(),
            parentId = favId,
            name = "Trashed Link Target",
            assetType = ViewerSession.AT_LINK,
            invType = 3,
            description = "",
            assetId = trashedLinkTarget.id,
        )
        val favWithActiveCopy = InventoryItem(
            id = UUID.randomUUID(),
            parentId = favId,
            name = "Active Copy",
            assetType = 3,
            invType = 3,
            description = "",
            assetId = activeDuplicateAsset,
        )
        val activeCopy = InventoryItem(
            id = UUID.randomUUID(),
            parentId = customId,
            name = "Active Copy",
            assetType = 3,
            invType = 3,
            description = "",
            assetId = activeDuplicateAsset,
        )

        FakeSim(regionName = "UnpinGuard").use { sim ->
            val session = ViewerSession(fakeHttp(), scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            session.connect(makeLogin(sim, folders = folders, rootId = rootId))

            @Suppress("UNCHECKED_CAST")
            val invFlow = ViewerSession::class.java.getDeclaredField("_inventory").apply { isAccessible = true }
                .get(session) as kotlinx.coroutines.flow.MutableStateFlow<InventoryState>
            invFlow.value = session.inventory.value.copy(
                items = mapOf(
                    favId to listOf(
                        favWithTrashedSubCopy,
                        favWithLibCopy,
                        favWithOrphanLibCopy,
                        favLinkToTrashedTarget,
                        favWithActiveCopy,
                    ),
                    lmId to emptyList(),
                    customId to listOf(activeCopy),
                    trashId to emptyList(),
                    trashSubId to listOf(trashedSubCopy, trashedLinkTarget),
                    libLandmarksId to listOf(libCopy),
                    orphanLibFolderId to listOf(orphanLibCopy),
                ),
                loaded = setOf(rootId, favId, lmId, customId, trashId, trashSubId, libRootId, libLandmarksId),
                libraryRootId = libRootId,
                libraryOwnerId = libOwnerId,
            )

            assertTrue(session.unpinLandmarkFromFavoritesAsync(favWithTrashedSubCopy.id))
            assertTrue(session.unpinLandmarkFromFavoritesAsync(favWithLibCopy.id))
            assertTrue(session.unpinLandmarkFromFavoritesAsync(favWithOrphanLibCopy.id))
            assertTrue(session.unpinLandmarkFromFavoritesAsync(favLinkToTrashedTarget.id))
            assertTrue(session.unpinLandmarkFromFavoritesAsync(favWithActiveCopy.id))

            val landmarksIds = session.inventory.value.items[lmId].orEmpty().map { it.id }.toSet()
            val trashIds = session.inventory.value.items[trashId].orEmpty().map { it.id }.toSet()

            assertTrue("Copy only in trashed subfolder must move to Landmarks", favWithTrashedSubCopy.id in landmarksIds)
            assertTrue("Copy only in Library must move to Landmarks", favWithLibCopy.id in landmarksIds)
            assertTrue("Copy only in orphan Library must move to Landmarks", favWithOrphanLibCopy.id in landmarksIds)
            assertTrue("AT_LINK to trashed subfolder landmark must move to Landmarks", favLinkToTrashedTarget.id in landmarksIds)
            assertTrue("Copy with active personal backup should move to Trash", favWithActiveCopy.id in trashIds)
            assertFalse(favWithTrashedSubCopy.id in trashIds)
            assertFalse(favWithLibCopy.id in trashIds)
            assertFalse(favWithOrphanLibCopy.id in trashIds)
            assertFalse(favLinkToTrashedTarget.id in trashIds)
            assertTrue(session.inventory.value.items[favId].orEmpty().isEmpty())

            session.logout()
        }
        scope.cancel()
    }
}
