package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.BuyObjectResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SimObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class PersonalSystemFolderLookupTest {

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val libRootId = UUID.fromString("00000000-0000-4000-8000-000000000100")
    private val libOwnerId = UUID.fromString("11111111-1111-0000-0000-000100bba000")

    private val libTexturesId = UUID.fromString("00000000-0000-4000-8000-000000000101")
    private val libCallingCardsId = UUID.fromString("00000000-0000-4000-8000-000000000102")
    private val libLandmarksId = UUID.fromString("00000000-0000-4000-8000-000000000103")
    private val libClothingId = UUID.fromString("00000000-0000-4000-8000-000000000105")
    private val libObjectsId = UUID.fromString("00000000-0000-4000-8000-000000000106")
    private val libBodyPartsId = UUID.fromString("00000000-0000-4000-8000-000000000113")
    private val libTrashId = UUID.fromString("00000000-0000-4000-8000-000000000114")
    private val libLostAndFoundId = UUID.fromString("00000000-0000-4000-8000-000000000116")
    private val libFavoritesId = UUID.fromString("00000000-0000-4000-8000-000000000123")
    private val libCofId = UUID.fromString("00000000-0000-4000-8000-000000000146")
    private val libMyOutfitsId = UUID.fromString("00000000-0000-4000-8000-000000000148")
    private val libReceivedId = UUID.fromString("00000000-0000-4000-8000-000000000150")

    private val personalTexturesId = UUID.fromString("00000000-0000-4000-8000-000000000201")
    private val personalCallingCardsId = UUID.fromString("00000000-0000-4000-8000-000000000202")
    private val personalLandmarksId = UUID.fromString("00000000-0000-4000-8000-000000000203")
    private val personalClothingId = UUID.fromString("00000000-0000-4000-8000-000000000205")
    private val personalObjectsId = UUID.fromString("00000000-0000-4000-8000-000000000206")
    private val personalObjectsDupId = UUID.fromString("00000000-0000-4000-8000-000000000296")
    private val personalBodyPartsId = UUID.fromString("00000000-0000-4000-8000-000000000213")
    private val personalTrashId = UUID.fromString("00000000-0000-4000-8000-000000000214")
    private val personalLostAndFoundId = UUID.fromString("00000000-0000-4000-8000-000000000216")
    private val personalFavoritesId = UUID.fromString("00000000-0000-4000-8000-000000000223")
    private val personalCofId = UUID.fromString("00000000-0000-4000-8000-000000000246")
    private val personalMyOutfitsId = UUID.fromString("00000000-0000-4000-8000-000000000248")
    private val personalReceivedId = UUID.fromString("00000000-0000-4000-8000-000000000250")
    private val normalUserFolderId = UUID.fromString("00000000-0000-4000-8000-000000000299")

    private fun buildLibraryFirstState(includePersonalSystemFolders: Boolean): InventoryState {
        val map = LinkedHashMap<UUID, InventoryFolder>()
        // Insert Library root and Library system folders FIRST so naive firstOrNull scans hit them first.
        map[libRootId] = InventoryFolder(libRootId, null, "Library", 8, 1)
        map[libTexturesId] = InventoryFolder(libTexturesId, libRootId, "Library Textures", 0, 1)
        map[libCallingCardsId] = InventoryFolder(libCallingCardsId, libRootId, "Library Calling Cards", 2, 1)
        map[libLandmarksId] = InventoryFolder(libLandmarksId, libRootId, "Library Landmarks", 3, 1)
        map[libClothingId] = InventoryFolder(libClothingId, libRootId, "Library Clothing", 5, 1)
        map[libObjectsId] = InventoryFolder(libObjectsId, libRootId, "Library Objects", 6, 1)
        map[libBodyPartsId] = InventoryFolder(libBodyPartsId, libRootId, "Library Body Parts", 13, 1)
        map[libTrashId] = InventoryFolder(libTrashId, libRootId, "Library Trash", 14, 1)
        map[libLostAndFoundId] = InventoryFolder(libLostAndFoundId, libRootId, "Library Lost And Found", 16, 1)
        map[libFavoritesId] = InventoryFolder(libFavoritesId, libRootId, "Library Favorites", 23, 1)
        map[libCofId] = InventoryFolder(libCofId, libRootId, "Library Current Outfit", 46, 1)
        map[libMyOutfitsId] = InventoryFolder(libMyOutfitsId, libRootId, "Library My Outfits", 48, 1)
        map[libReceivedId] = InventoryFolder(libReceivedId, libRootId, "Library Received Items", 50, 1)

        // Personal root and normal folder.
        map[rootId] = InventoryFolder(rootId, null, "My Inventory", 8, 1)
        map[normalUserFolderId] = InventoryFolder(normalUserFolderId, rootId, "Custom Folder", -1, 1)

        if (includePersonalSystemFolders) {
            map[personalTexturesId] = InventoryFolder(personalTexturesId, rootId, "Textures", 0, 1)
            map[personalCallingCardsId] = InventoryFolder(personalCallingCardsId, rootId, "Calling Cards", 2, 1)
            map[personalLandmarksId] = InventoryFolder(personalLandmarksId, rootId, "Landmarks", 3, 1)
            map[personalClothingId] = InventoryFolder(personalClothingId, rootId, "Clothing", 5, 1)
            map[personalObjectsId] = InventoryFolder(personalObjectsId, rootId, "Objects", 6, 1)
            map[personalObjectsDupId] = InventoryFolder(personalObjectsDupId, rootId, "Objects 2", 6, 1)
            map[personalBodyPartsId] = InventoryFolder(personalBodyPartsId, rootId, "Body Parts", 13, 1)
            map[personalTrashId] = InventoryFolder(personalTrashId, rootId, "Trash", 14, 1)
            map[personalLostAndFoundId] = InventoryFolder(personalLostAndFoundId, rootId, "Lost And Found", 16, 1)
            map[personalFavoritesId] = InventoryFolder(personalFavoritesId, rootId, "Favorites", 23, 1)
            map[personalCofId] = InventoryFolder(personalCofId, rootId, "Current Outfit", 46, 1)
            map[personalMyOutfitsId] = InventoryFolder(personalMyOutfitsId, rootId, "My Outfits", 48, 1)
            map[personalReceivedId] = InventoryFolder(personalReceivedId, rootId, "Received Items", 50, 1)
        }

        return InventoryState(
            rootId = rootId,
            libraryRootId = libRootId,
            libraryOwnerId = libOwnerId,
            folders = map,
        )
    }

    @Test
    fun `InventoryState canonical personal system folder lookup excludes Library when Library precedes personal`() {
        val state = buildLibraryFirstState(includePersonalSystemFolders = true)

        assertEquals(personalTexturesId, state.personalSystemFolderId(0))
        assertEquals("Textures", state.personalSystemFolder(0)?.name)
        assertEquals(personalCallingCardsId, state.personalSystemFolderId(2))
        assertEquals(personalLandmarksId, state.personalSystemFolderId(3))
        assertEquals(personalClothingId, state.personalSystemFolderId(5))
        assertEquals(personalObjectsId, state.personalSystemFolderId(6))
        assertEquals(listOf(personalObjectsId, personalObjectsDupId), state.personalSystemFolders(6).map { it.id })
        assertEquals(rootId, state.personalSystemFolderId(8))
        assertEquals(personalBodyPartsId, state.personalSystemFolderId(13))
        assertEquals(personalTrashId, state.trashFolderId())
        assertEquals(personalLostAndFoundId, state.lostAndFoundFolderId())
        assertEquals(personalFavoritesId, state.favoritesFolderId())
        assertEquals(personalCofId, state.currentOutfitFolderId())
        assertEquals(personalMyOutfitsId, state.personalSystemFolderId(48))
        assertEquals(personalReceivedId, state.receivedItemsFolderId())

        // Negative typeDefault (normal user folders) are never returned as system folders.
        assertNull(state.personalSystemFolder(-1))
        assertNull(state.personalSystemFolderId(-1))
        assertTrue(state.personalSystemFolders(-1).isEmpty())
    }

    @Test
    fun `InventoryState canonical personal system folder lookup returns null when only Library folders exist`() {
        val state = buildLibraryFirstState(includePersonalSystemFolders = false)

        assertNull(state.personalSystemFolder(0))
        assertNull(state.personalSystemFolderId(2))
        assertNull(state.personalSystemFolderId(3))
        assertNull(state.personalSystemFolderId(5))
        assertNull(state.personalSystemFolderId(6))
        assertTrue(state.personalSystemFolders(6).isEmpty())
        assertEquals(rootId, state.personalSystemFolderId(8))
        assertNull(state.personalSystemFolderId(13))
        assertNull(state.trashFolderId())
        assertNull(state.lostAndFoundFolderId())
        assertNull(state.favoritesFolderId())
        assertNull(state.currentOutfitFolderId())
        assertNull(state.personalSystemFolderId(48))
        assertNull(state.receivedItemsFolderId())

        // Copy adding a personal Favorites folder invalidates lazy index while preserving data-class equality.
        val updated = state.copy(
            folders = state.folders + (personalFavoritesId to InventoryFolder(personalFavoritesId, rootId, "Favorites", 23, 1)),
        )
        assertEquals(personalFavoritesId, updated.favoritesFolderId())
        assertNull(state.favoritesFolderId())
    }

    @Test
    fun `ViewerSession take, trash, buy, restore, outfit, wearable, and friend offer ignore Library folders`() = runBlocking {
        val sim = FakeSim()
        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

            override suspend fun request(
                method: String,
                url: String,
                body: ByteArray?,
                contentType: String?,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = when {
                url == "http://sim.test/seed" -> HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())
                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = createTestViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        try {
            val login = LoginResult(
                agentId = sim.agent.toString(),
                sessionId = UUID.randomUUID().toString(),
                secureSessionId = "",
                circuitCode = 91,
                simIp = "127.0.0.1",
                simPort = sim.socket.localPort,
                seedCapability = "http://sim.test/seed",
                firstName = "Personal",
                lastName = "Tester",
                regionX = 256000,
                regionY = 256256,
                message = "",
                buddies = emptyList(),
                inventoryRootId = rootId.toString(),
                inventorySkeleton = listOf(InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1)),
                libraryRootId = libRootId.toString(),
                libraryOwnerId = libOwnerId.toString(),
                librarySkeleton = listOf(InventoryFolder(libRootId, UUID(0, 0), "Library", 8, 1)),
                mfaHash = null,
                raw = emptyMap(),
            )
            session.connect(login)
            val _ = session.state.awaitState(what = "CONNECTED") { it == app.linkpoint.core.model.ConnectionState.CONNECTED }

            val invField = ViewerSession::class.java.getDeclaredField("_inventory").apply { isAccessible = true }

            @Suppress("UNCHECKED_CAST")
            val invFlow = invField.get(session) as MutableStateFlow<InventoryState>

            val resolveWearableMethod = ViewerSession::class.java.getDeclaredMethod(
                "resolveWearableTargetFolderId",
                Boolean::class.javaPrimitiveType,
                UUID::class.java,
            ).apply { isAccessible = true }

            val objLocalId = 7001L

            // --- Case 1: Library folders appear BEFORE personal system folders ---
            val trashedOutfitId = UUID.fromString("00000000-0000-4000-8000-000000000947")
            val stateWithPersonal = buildLibraryFirstState(includePersonalSystemFolders = true).let { base ->
                base.copy(
                    folders = base.folders + (
                        trashedOutfitId to InventoryFolder(trashedOutfitId, personalTrashId, "Old Outfit", 47, 1)
                        ),
                )
            }
            invFlow.value = stateWithPersonal

            assertEquals(personalCofId, session.currentOutfitFolderId())
            assertEquals(personalMyOutfitsId, session.myOutfitsFolderId())
            assertEquals(personalBodyPartsId, session.bodyPartsFolderId())
            assertEquals(personalFavoritesId, session.favoritesFolderId())
            assertEquals(personalLandmarksId, session.landmarksFolderId())
            assertEquals(personalReceivedId, session.receivedItemsOrObjectsFolderId())
            assertEquals(personalBodyPartsId, resolveWearableMethod.invoke(session, true, null))
            assertEquals(personalClothingId, resolveWearableMethod.invoke(session, false, null))

            // takeObject -> personal Objects
            sim.packets.clear()
            sim.received.clear()
            session.takeObject(objLocalId)
            val takeBody = sim.awaitPacket(Msg.DeRezObject)
            assertEquals(personalObjectsId, readDeRezDestFolderId(takeBody))

            // takeCopyObject -> personal Objects
            sim.packets.clear()
            sim.received.clear()
            session.takeCopyObject(objLocalId)
            val takeCopyBody = sim.awaitPacket(Msg.DeRezObject)
            assertEquals(personalObjectsId, readDeRezDestFolderId(takeCopyBody))

            // trashObject -> personal Trash
            sim.packets.clear()
            sim.received.clear()
            session.trashObject(objLocalId)
            val trashBody = sim.awaitPacket(Msg.DeRezObject)
            assertEquals(personalTrashId, readDeRezDestFolderId(trashBody))

            // buyObject (Copy) -> personal Received Items
            sim.packets.clear()
            sim.received.clear()
            val buyResult = session.buyObject(localId = objLocalId, saleType = 2, salePrice = 0, objectName = "Box")
            assertEquals(personalReceivedId, (buyResult as BuyObjectResult.Sent).destinationFolderId)
            assertEquals(personalReceivedId, readObjectBuyCategoryId(sim.awaitPacket(Msg.ObjectBuy)))

            // buyObjectAsync (Copy) -> personal Received Items
            sim.packets.clear()
            sim.received.clear()
            val buyCopyAsyncResult = session.buyObjectAsync(localId = objLocalId, saleType = 2, salePrice = 0, objectName = "Box")
            assertEquals(personalReceivedId, (buyCopyAsyncResult as BuyObjectResult.Sent).destinationFolderId)
            assertEquals(personalReceivedId, readObjectBuyCategoryId(sim.awaitPacket(Msg.ObjectBuy)))

            // buyObjectAsync (Original) -> personal Objects
            sim.packets.clear()
            sim.received.clear()
            val buyAsyncResult = session.buyObjectAsync(localId = objLocalId, saleType = 1, salePrice = 0, objectName = "Box")
            assertEquals(personalObjectsId, (buyAsyncResult as BuyObjectResult.Sent).destinationFolderId)
            assertEquals(personalObjectsId, readObjectBuyCategoryId(sim.awaitPacket(Msg.ObjectBuy)))

            // restoreFolderFromTrashAsync (outfit) -> personal My Outfits
            val restoredDest = session.restoreFolderFromTrashAsync(trashedOutfitId)
            assertEquals(personalMyOutfitsId, restoredDest)

            // PendingOffer.Friend -> personal Calling Cards
            val friendOffer = PendingOffer.Friend(
                id = UUID.randomUUID(),
                fromName = "Pal",
                text = "Add me",
                fromAgentId = UUID.randomUUID(),
            )
            sim.packets.clear()
            sim.received.clear()
            session.acceptOffer(friendOffer)
            assertEquals(personalCallingCardsId, readAcceptFriendshipFolderId(sim.awaitPacket(Msg.AcceptFriendship)))

            // --- Case 2: Personal system folders OMITTED (only Library folders + personal root + personal Trash for restore) ---
            val trashedOutfitId2 = UUID.fromString("00000000-0000-4000-8000-000000000948")
            val stateWithoutPersonal = buildLibraryFirstState(includePersonalSystemFolders = false)
            invFlow.value = stateWithoutPersonal

            assertNull(session.currentOutfitFolderId())
            assertNull(session.myOutfitsFolderId())
            assertNull(session.bodyPartsFolderId())
            assertNull(session.favoritesFolderId())
            assertNull(session.landmarksFolderId())
            assertEquals(rootId, session.receivedItemsOrObjectsFolderId())
            assertEquals(rootId, resolveWearableMethod.invoke(session, true, null))
            assertEquals(rootId, resolveWearableMethod.invoke(session, false, null))

            // takeObject / takeCopyObject / trashObject fall back to NULL_UUID, never a Library folder.
            sim.packets.clear()
            sim.received.clear()
            session.takeObject(objLocalId)
            assertEquals(Messages.NULL_UUID, readDeRezDestFolderId(sim.awaitPacket(Msg.DeRezObject)))

            sim.packets.clear()
            sim.received.clear()
            session.takeCopyObject(objLocalId)
            assertEquals(Messages.NULL_UUID, readDeRezDestFolderId(sim.awaitPacket(Msg.DeRezObject)))

            sim.packets.clear()
            sim.received.clear()
            session.trashObject(objLocalId)
            assertEquals(Messages.NULL_UUID, readDeRezDestFolderId(sim.awaitPacket(Msg.DeRezObject)))

            // buyObject / buyObjectAsync fall back to personal rootId, never Library Objects/Received Items.
            sim.packets.clear()
            sim.received.clear()
            val buyFallback = session.buyObject(localId = objLocalId, saleType = 2, salePrice = 0, objectName = "Box")
            assertEquals(rootId, (buyFallback as BuyObjectResult.Sent).destinationFolderId)
            assertNotEquals(libObjectsId, buyFallback.destinationFolderId)
            assertEquals(rootId, readObjectBuyCategoryId(sim.awaitPacket(Msg.ObjectBuy)))

            sim.packets.clear()
            sim.received.clear()
            val buyAsyncFallback = session.buyObjectAsync(localId = objLocalId, saleType = 1, salePrice = 0, objectName = "Box")
            assertEquals(rootId, (buyAsyncFallback as BuyObjectResult.Sent).destinationFolderId)
            assertEquals(rootId, readObjectBuyCategoryId(sim.awaitPacket(Msg.ObjectBuy)))

            // PendingOffer.Friend falls back to personal rootId, never Library Calling Cards.
            val friendOffer2 = PendingOffer.Friend(
                id = UUID.randomUUID(),
                fromName = "Pal2",
                text = "Add me",
                fromAgentId = UUID.randomUUID(),
            )
            sim.packets.clear()
            sim.received.clear()
            session.acceptOffer(friendOffer2)
            assertEquals(rootId, readAcceptFriendshipFolderId(sim.awaitPacket(Msg.AcceptFriendship)))

            // restoreFolderFromTrashAsync (outfit) with personal Trash present but personal My Outfits omitted -> falls back to personal rootId, never Library My Outfits.
            invFlow.value = stateWithoutPersonal.copy(
                folders = stateWithoutPersonal.folders +
                    (personalTrashId to InventoryFolder(personalTrashId, rootId, "Trash", 14, 1)) +
                    (trashedOutfitId2 to InventoryFolder(trashedOutfitId2, personalTrashId, "Old Outfit 2", 47, 1)),
            )
            val restoredFallback = session.restoreFolderFromTrashAsync(trashedOutfitId2)
            assertEquals(rootId, restoredFallback)
        } finally {
            val _ = runCatching { session.logout() }
            sim.close()
            scope.cancel()
        }
    }

    @Test
    fun buyObjectEncodesActiveGroupIdAndResolvesLinksetRoot() = runBlocking {
        val sim = FakeSim()
        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

            override suspend fun request(
                method: String,
                url: String,
                body: ByteArray?,
                contentType: String?,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = when {
                url == "http://sim.test/seed" -> HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())
                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = createTestViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        try {
            val lr = LoginResult(
                agentId = sim.agent.toString(),
                sessionId = UUID.randomUUID().toString(),
                secureSessionId = "",
                circuitCode = 92,
                simIp = "127.0.0.1",
                simPort = sim.socket.localPort,
                seedCapability = "http://sim.test/seed",
                firstName = "Test",
                lastName = "Buyer",
                regionX = 256000,
                regionY = 256256,
                message = "",
                buddies = emptyList(),
                inventoryRootId = rootId.toString(),
                inventorySkeleton = listOf(InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1)),
                libraryRootId = libRootId.toString(),
                libraryOwnerId = libOwnerId.toString(),
                librarySkeleton = listOf(InventoryFolder(libRootId, UUID(0, 0), "Library", 8, 1)),
                mfaHash = null,
                raw = emptyMap(),
            )
            session.connect(lr)
            val _ = session.state.awaitState(what = "CONNECTED") { it == app.linkpoint.core.model.ConnectionState.CONNECTED }

            @Suppress("UNCHECKED_CAST")
            val invFlow = ViewerSession::class.java.getDeclaredField("_inventory").apply { isAccessible = true }
                .get(session) as MutableStateFlow<InventoryState>
            invFlow.value = buildLibraryFirstState(includePersonalSystemFolders = true)

            @Suppress("UNCHECKED_CAST")
            val activeGroupFlow = ViewerSession::class.java.getDeclaredField("_activeGroupId").apply { isAccessible = true }
                .get(session) as MutableStateFlow<UUID?>
            val activeGroupId = UUID.fromString("00000000-0000-4000-8000-000000000777")
            activeGroupFlow.value = activeGroupId

            val rootLocalId = 5001L
            val childLocalId = 5002L
            val orphanChildLocalId = 5003L
            val rootFullId = UUID.fromString("00000000-0000-4000-8000-000000005001")
            val childFullId = UUID.fromString("00000000-0000-4000-8000-000000005002")
            val orphanFullId = UUID.fromString("00000000-0000-4000-8000-000000005003")

            session.scene.putForTest(SimObject(localId = rootLocalId, fullId = rootFullId, pcode = PCode.PRIM))
            session.scene.putForTest(SimObject(localId = childLocalId, fullId = childFullId, parentId = rootLocalId, pcode = PCode.PRIM))
            session.scene.putForTest(SimObject(localId = orphanChildLocalId, fullId = orphanFullId, parentId = 9999L, pcode = PCode.PRIM))

            // buyObjectAsync on child prim resolves linkset root, encodes active groupId, routes Copy to Received Items
            sim.packets.clear()
            sim.received.clear()
            val asyncRes = session.buyObjectAsync(
                localId = childLocalId,
                saleType = 2,
                salePrice = 10,
                objectName = "Vendor",
                objectId = childFullId,
            ) as BuyObjectResult.Sent
            assertEquals(personalReceivedId, asyncRes.destinationFolderId)
            assertEquals(rootFullId, asyncRes.notice?.targetId)
            val asyncPacket = readObjectBuyPacket(sim.awaitPacket(Msg.ObjectBuy))
            assertEquals(activeGroupId, asyncPacket.groupId)
            assertEquals(personalReceivedId, asyncPacket.categoryId)
            assertEquals(rootLocalId, asyncPacket.localId)
            assertEquals(2, asyncPacket.saleType)
            assertEquals(10, asyncPacket.salePrice)

            // buyObject on child prim resolves linkset root, encodes active groupId, routes Original to Objects
            sim.packets.clear()
            sim.received.clear()
            val syncRes = session.buyObject(
                localId = childLocalId,
                saleType = 1,
                salePrice = 25,
                objectName = "Original Lamp",
                objectId = childFullId,
            ) as BuyObjectResult.Sent
            assertEquals(personalObjectsId, syncRes.destinationFolderId)
            assertEquals(rootFullId, syncRes.notice?.targetId)
            val syncPacket = readObjectBuyPacket(sim.awaitPacket(Msg.ObjectBuy))
            assertEquals(activeGroupId, syncPacket.groupId)
            assertEquals(personalObjectsId, syncPacket.categoryId)
            assertEquals(rootLocalId, syncPacket.localId)
            assertEquals(1, syncPacket.saleType)
            assertEquals(25, syncPacket.salePrice)

            // Missing parent chain in scene falls back to tapped localId and NULL_UUID when activeGroupId is null
            activeGroupFlow.value = null
            sim.packets.clear()
            sim.received.clear()
            val orphanRes = session.buyObjectAsync(
                localId = orphanChildLocalId,
                saleType = 2,
                salePrice = 5,
                objectName = "Orphan Prim",
                objectId = orphanFullId,
            ) as BuyObjectResult.Sent
            assertEquals(orphanFullId, orphanRes.notice?.targetId)
            val orphanPacket = readObjectBuyPacket(sim.awaitPacket(Msg.ObjectBuy))
            assertEquals(Messages.NULL_UUID, orphanPacket.groupId)
            assertEquals(orphanChildLocalId, orphanPacket.localId)
        } finally {
            val _ = runCatching { session.logout() }
            sim.close()
            scope.cancel()
        }
    }

    private data class DecodedObjectBuy(
        val groupId: UUID,
        val categoryId: UUID,
        val localId: Long,
        val saleType: Int,
        val salePrice: Int,
    )

    private fun readObjectBuyPacket(body: ByteArray): DecodedObjectBuy {
        val r = WireReader(body)
        r.uuid() // AgentID
        r.uuid() // SessionID
        val groupId = r.uuid() // GroupID
        val categoryId = r.uuid() // CategoryID
        val count = r.u8()
        assertEquals(1, count)
        val localId = r.u32()
        val saleType = r.u8()
        val salePrice = r.s32()
        return DecodedObjectBuy(
            groupId = groupId,
            categoryId = categoryId,
            localId = localId,
            saleType = saleType,
            salePrice = salePrice,
        )
    }

    private fun readDeRezDestFolderId(body: ByteArray): UUID {
        val r = WireReader(body)
        r.uuid() // AgentID
        r.uuid() // SessionID
        r.uuid() // GroupID
        r.u8() // Destination
        return r.uuid() // DestinationID
    }

    private fun readObjectBuyCategoryId(body: ByteArray): UUID {
        val r = WireReader(body)
        r.uuid() // AgentID
        r.uuid() // SessionID
        r.uuid() // GroupID
        return r.uuid() // CategoryID
    }

    private fun readAcceptFriendshipFolderId(body: ByteArray): UUID {
        val r = WireReader(body)
        r.uuid() // AgentID
        r.uuid() // SessionID
        r.uuid() // TransactionID
        val count = r.u8()
        assertEquals(1, count)
        return r.uuid() // FolderID
    }
}
