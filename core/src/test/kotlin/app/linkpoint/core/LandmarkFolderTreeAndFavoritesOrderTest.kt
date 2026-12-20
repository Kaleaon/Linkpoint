package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.net.HttpResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class LandmarkFolderTreeAndFavoritesOrderTest {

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
        firstName = "Folder",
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

    private fun lmItem(
        id: UUID = UUID.randomUUID(),
        parentId: UUID,
        name: String,
        description: String = "",
        assetId: UUID = UUID.randomUUID(),
        creatorId: UUID = UUID.randomUUID(),
    ): InventoryItem = InventoryItem(
        id = id,
        parentId = parentId,
        name = name,
        assetType = ViewerSession.FT_LANDMARK,
        invType = ViewerSession.FT_LANDMARK,
        description = description,
        assetId = assetId,
        creatorId = creatorId,
    )

    @Test
    fun extractLandmarkFolderTreePreservesHierarchyExcludesTrashAndLibraryAndGroupsOtherFolders() {
        val rootId = UUID.randomUUID()
        val landmarksRootId = UUID.randomUUID()
        val clubsFolderId = UUID.randomUUID()
        val jazzSubfolderId = UUID.randomUUID()
        val unloadedSubfolderId = UUID.randomUUID()
        val shoppingFolderId = UUID.randomUUID()
        val favoritesFolderId = UUID.randomUUID()
        val customRootFolderId = UUID.randomUUID()
        val trashFolderId = UUID.randomUUID()
        val trashSubfolderId = UUID.randomUUID()
        val libraryRootId = UUID.randomUUID()
        val libraryLandmarksId = UUID.randomUUID()
        val libraryOwnerId = UUID.randomUUID()

        val rootLm = lmItem(parentId = landmarksRootId, name = "Home Base")
        val clubLmZ = lmItem(parentId = clubsFolderId, name = "Zeta Club")
        val clubLmA = lmItem(parentId = clubsFolderId, name = "Alpha Lounge")
        val jazzLm = lmItem(parentId = jazzSubfolderId, name = "Blue Note")
        val shopLm = lmItem(parentId = shoppingFolderId, name = "Mall Central")
        val externalLm = lmItem(parentId = customRootFolderId, name = "Secret Cave")
        val favDuplicateAsset = rootLm.assetId!!
        val favDuplicateLm = lmItem(
            parentId = favoritesFolderId,
            name = "Home Base",
            assetId = favDuplicateAsset,
        )
        val favOnlyLm = lmItem(parentId = favoritesFolderId, name = "Pinned Pier")
        val trashLm = lmItem(parentId = trashFolderId, name = "Old Deleted Spot")
        val trashNestedLm = lmItem(parentId = trashSubfolderId, name = "Deep Trashed Spot")
        val libraryLm = lmItem(
            parentId = libraryLandmarksId,
            name = "Library Welcome",
            creatorId = libraryOwnerId,
        )

        val state = InventoryState(
            rootId = rootId,
            libraryRootId = libraryRootId,
            libraryOwnerId = libraryOwnerId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                landmarksRootId to InventoryFolder(landmarksRootId, rootId, "Landmarks", ViewerSession.FT_LANDMARK, 1),
                clubsFolderId to InventoryFolder(clubsFolderId, landmarksRootId, "Clubs", -1, 1),
                jazzSubfolderId to InventoryFolder(jazzSubfolderId, clubsFolderId, "Jazz", -1, 1),
                unloadedSubfolderId to InventoryFolder(unloadedSubfolderId, landmarksRootId, "Art Galleries", -1, 1),
                shoppingFolderId to InventoryFolder(shoppingFolderId, landmarksRootId, "Shopping", -1, 1),
                favoritesFolderId to InventoryFolder(favoritesFolderId, rootId, "Favorites", ViewerSession.FT_FAVORITES, 1),
                customRootFolderId to InventoryFolder(customRootFolderId, rootId, "RP Notes", -1, 1),
                trashFolderId to InventoryFolder(trashFolderId, rootId, "Trash", 14, 1),
                trashSubfolderId to InventoryFolder(trashSubfolderId, trashFolderId, "Old Landmarks", -1, 1),
                libraryRootId to InventoryFolder(libraryRootId, null, "Library", 8, 1),
                libraryLandmarksId to InventoryFolder(libraryLandmarksId, libraryRootId, "Landmarks", ViewerSession.FT_LANDMARK, 1),
            ),
            items = mapOf(
                landmarksRootId to listOf(rootLm),
                clubsFolderId to listOf(clubLmZ, clubLmA),
                jazzSubfolderId to listOf(jazzLm),
                shoppingFolderId to listOf(shopLm),
                customRootFolderId to listOf(externalLm),
                favoritesFolderId to listOf(favDuplicateLm, favOnlyLm),
                trashFolderId to listOf(trashLm),
                trashSubfolderId to listOf(trashNestedLm),
                libraryLandmarksId to listOf(libraryLm),
            ),
            loaded = setOf(
                landmarksRootId,
                clubsFolderId,
                jazzSubfolderId,
                shoppingFolderId,
                customRootFolderId,
                favoritesFolderId,
                trashFolderId,
                trashSubfolderId,
                libraryLandmarksId,
            ),
        )

        val tree = state.extractLandmarkFolderTree()

        assertEquals(landmarksRootId, tree.rootFolderId)
        assertEquals(listOf("Home Base"), tree.rootLandmarks.map { it.name })
        // Subfolders under Landmarks sorted alphabetically: Art Galleries, Clubs, Shopping
        assertEquals(listOf("Art Galleries", "Clubs", "Shopping"), tree.subfolders.map { it.name })

        val artNode = tree.subfolders[0]
        assertFalse("Unloaded subfolder must report isLoaded = false", artNode.isLoaded)
        assertEquals(0, artNode.totalLandmarkCount)

        val clubsNode = tree.subfolders[1]
        assertTrue(clubsNode.isLoaded)
        assertEquals(listOf("Alpha Lounge", "Zeta Club"), clubsNode.directLandmarks.map { it.name })
        assertEquals(listOf("Jazz"), clubsNode.subfolders.map { it.name })
        assertEquals(listOf("Blue Note"), clubsNode.subfolders[0].directLandmarks.map { it.name })
        assertEquals(3, clubsNode.totalLandmarkCount)

        // Other Folders contains external + non-duplicate Favorites-only landmarks, sorted alphabetically
        val otherNode = tree.otherFoldersNode
        assertNotNull("Expected Other Folders node for external and Favorites-only landmarks", otherNode)
        assertTrue(otherNode!!.isVirtualOther)
        assertEquals(listOf("Pinned Pier", "Secret Cave"), otherNode.directLandmarks.map { it.name })

        // Total excludes Trash and Library and deduplicates Favorites duplicate
        assertEquals(7, tree.folderPathByItemId.size)
        assertNull(tree.folderPathByItemId[trashLm.id])
        assertNull(tree.folderPathByItemId[trashNestedLm.id])
        assertNull(tree.folderPathByItemId[libraryLm.id])

        // Folder paths for search result subtitles
        assertEquals("Landmarks", tree.folderPathByItemId[rootLm.id])
        assertEquals("Landmarks / Clubs", tree.folderPathByItemId[clubLmA.id])
        assertEquals("Landmarks / Clubs / Jazz", tree.folderPathByItemId[jazzLm.id])
        assertEquals("RP Notes", tree.folderPathByItemId[externalLm.id])
        assertEquals("Favorites", tree.folderPathByItemId[favOnlyLm.id])

        // Destination folders include Landmarks + its nested subfolders, never Trash or Library
        val destIds = tree.destinationFolders.map { it.folderId }
        assertTrue(landmarksRootId in destIds)
        assertTrue(clubsFolderId in destIds)
        assertTrue(jazzSubfolderId in destIds)
        assertTrue(unloadedSubfolderId in destIds)
        assertTrue(shoppingFolderId in destIds)
        assertFalse(trashFolderId in destIds)
        assertFalse(trashSubfolderId in destIds)
        assertFalse(libraryRootId in destIds)
        assertFalse(libraryLandmarksId in destIds)
    }

    @Test
    fun extractFavoriteLandmarksAppliesCustomOrderIgnoresStaleAndAppendsNewAlphabetically() {
        val rootId = UUID.randomUUID()
        val favId = UUID.randomUUID()
        val lmAlpha = lmItem(parentId = favId, name = "Alpha Cove")
        val lmBravo = lmItem(parentId = favId, name = "Bravo Bay")
        val lmCharlie = lmItem(parentId = favId, name = "Charlie Ridge")
        val lmDelta = lmItem(parentId = favId, name = "Delta Harbor")
        val deletedId = UUID.randomUUID()

        val state = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                favId to InventoryFolder(favId, rootId, "Favorites", ViewerSession.FT_FAVORITES, 1),
            ),
            items = mapOf(
                favId to listOf(lmDelta, lmBravo, lmAlpha, lmCharlie),
            ),
            loaded = setOf(favId),
        )

        // Default order is alphabetical
        assertEquals(
            listOf("Alpha Cove", "Bravo Bay", "Charlie Ridge", "Delta Harbor"),
            state.extractFavoriteLandmarks().map { it.name },
        )

        // Custom order puts Delta first, Charlie second, ignores deletedId and duplicate Delta;
        // Alpha and Bravo (newly added / unordered) sort alphabetically at the end.
        val customOrder = listOf(deletedId, lmDelta.id, lmCharlie.id, lmDelta.id)
        assertEquals(
            listOf("Delta Harbor", "Charlie Ridge", "Alpha Cove", "Bravo Bay"),
            state.extractFavoriteLandmarks(customOrder).map { it.name },
        )
    }

    @Test
    fun viewerSessionSetFavoriteOrderCreateLandmarkInSubfolderAndOnDemandSubfolderLoad() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val rootId = UUID.randomUUID()
        val favId = UUID.randomUUID()
        val lmRootId = UUID.randomUUID()
        val clubsFolderId = UUID.randomUUID()
        val unloadedFolderId = UUID.randomUUID()
        val trashId = UUID.randomUUID()
        val libraryRootId = UUID.randomUUID()
        val libraryLmId = UUID.randomUUID()

        val folders = listOf(
            InventoryFolder(rootId, null, "My Inventory", 8, 1),
            InventoryFolder(favId, rootId, "Favorites", ViewerSession.FT_FAVORITES, 1),
            InventoryFolder(lmRootId, rootId, "Landmarks", ViewerSession.FT_LANDMARK, 1),
            InventoryFolder(clubsFolderId, lmRootId, "Clubs", -1, 1),
            InventoryFolder(unloadedFolderId, lmRootId, "Events", -1, 1),
            InventoryFolder(trashId, rootId, "Trash", 14, 1),
            InventoryFolder(libraryRootId, null, "Library", 8, 1),
            InventoryFolder(libraryLmId, libraryRootId, "Landmarks", ViewerSession.FT_LANDMARK, 1),
        )

        FakeSim(regionName = "FolderSim").use { sim ->
            val session = createTestViewerSession(fakeHttp(), scope)
            // Disconnected subfolder load returns false
            assertFalse(session.ensureLandmarkSubfolderLoaded(unloadedFolderId))

            session.connect(makeLogin(sim, folders = folders, rootId = rootId))

            // Create two favorite landmarks
            val idA = session.createLandmarkHere(
                customName = "Alpha Spot",
                addToFavorites = true,
                targetFolderId = clubsFolderId,
            )
            val idB = session.createLandmarkHere(
                customName = "Beta Spot",
                addToFavorites = true,
                targetFolderId = lmRootId,
            )
            assertNotNull(idA)
            assertNotNull(idB)

            // Verify Alpha Spot was placed in the chosen Clubs subfolder
            val clubsItems = session.inventory.value.items[clubsFolderId].orEmpty()
            assertTrue("Expected Alpha Spot in Clubs subfolder", clubsItems.any { it.name == "Alpha Spot" })

            // Verify Trash target is rejected with IllegalArgumentException
            var trashRejected = false
            try {
                val _ = session.createLandmarkHere(customName = "Bad Trash", targetFolderId = trashId)
            } catch (_: IllegalArgumentException) {
                trashRejected = true
            }
            assertTrue("Expected Trash targetFolderId to be rejected", trashRejected)

            // Verify custom Favorites order updates session.favoriteLandmarks immediately
            val favsBefore = session.favoriteLandmarks.value
            assertEquals(listOf("Alpha Spot", "Beta Spot"), favsBefore.map { it.name })
            val betaFavId = favsBefore.first { it.name == "Beta Spot" }.id
            val alphaFavId = favsBefore.first { it.name == "Alpha Spot" }.id

            session.setFavoriteLandmarkOrder(listOf(betaFavId, alphaFavId))
            assertEquals(listOf("Beta Spot", "Alpha Spot"), session.favoriteLandmarks.value.map { it.name })

            // Creating a third favorite appends it alphabetically at the end
            val idC = session.createLandmarkHere(customName = "Aardvark Spot", addToFavorites = true)
            assertNotNull(idC)
            assertEquals(
                listOf("Beta Spot", "Alpha Spot", "Aardvark Spot"),
                session.favoriteLandmarks.value.map { it.name },
            )

            // On-demand subfolder loading: returns true for a loaded personal subfolder,
            // and rejects Trash and Library folders even when present in loaded.
            val invField = ViewerSession::class.java.getDeclaredField("_inventory").apply { isAccessible = true }

            @Suppress("UNCHECKED_CAST")
            val invFlow = invField.get(session) as kotlinx.coroutines.flow.MutableStateFlow<InventoryState>
            invFlow.value = invFlow.value.copy(
                libraryRootId = libraryRootId,
                loaded = invFlow.value.loaded + setOf(clubsFolderId, trashId, libraryLmId),
            )
            assertTrue(session.ensureLandmarkSubfolderLoaded(clubsFolderId))
            assertFalse(session.ensureLandmarkSubfolderLoaded(trashId))
            assertFalse(session.ensureLandmarkSubfolderLoaded(libraryLmId))

            session.logout()
            assertFalse(session.ensureLandmarkSubfolderLoaded(clubsFolderId))
        }
        scope.cancel()
    }
}
