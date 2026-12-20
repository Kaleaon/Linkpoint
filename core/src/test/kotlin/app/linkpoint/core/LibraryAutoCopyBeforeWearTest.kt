package app.linkpoint.core

import app.linkpoint.core.inventory.AisLinkRequest
import app.linkpoint.core.inventory.AisOperations
import app.linkpoint.core.inventory.InventoryRepository
import app.linkpoint.core.inventory.UdpInventoryDataSource
import app.linkpoint.core.inventory.UdpInventoryPacketSender
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.OutfitActionResult
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WornWearable
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class LibraryAutoCopyBeforeWearTest {

    private val libOwnerId = UUID.fromString("11111111-1111-0000-0000-000100bba000")

    private class FakeSim : AutoCloseable {
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 200 }
        val agent: UUID = UUID.randomUUID()
        val rezzedAttachments = CopyOnWriteArrayList<UUID>()
        val rezzedAttachmentsSignal = TestSignal()
        val activatedGestures = CopyOnWriteArrayList<UUID>()

        @Volatile var running = true
        private var seq = 0

        @Volatile private var client: java.net.SocketAddress? = null

        private val thread = Thread {
            val buf = ByteArray(8192)
            while (running) {
                val dp = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(dp)
                } catch (_: java.net.SocketTimeoutException) {
                    continue
                } catch (_: Exception) {
                    return@Thread
                }
                client = dp.socketAddress
                val p = PacketCodec.decode(buf, dp.length)
                if (p.reliable) send(Messages.packetAck(listOf(p.sequence)))
                when (p.messageId) {
                    Msg.CompleteAgentMovement -> {
                        send(
                            Outgoing(
                                Msg.AgentMovementComplete,
                                WireWriter()
                                    .uuid(agent).uuid(UUID.randomUUID())
                                    .vec3(128f, 128f, 25f).vec3(1f, 0f, 0f)
                                    .u64((1000L * 256L shl 32) or (1000L * 256L))
                                    .u32(0).u16(0)
                                    .toByteArray(),
                                true,
                            ),
                            zero = true,
                        )
                    }

                    Msg.RezSingleAttachmentFromInv -> {
                        val r = WireReader(p.body)
                        val _ = r.uuid()
                        val _ = r.uuid()
                        val itemId = r.uuid()
                        val _ = rezzedAttachments.add(itemId)
                        rezzedAttachmentsSignal.signal()
                    }

                    Msg.RezMultipleAttachmentsFromInv -> {
                        val r = WireReader(p.body)
                        val _ = r.uuid() // AgentID
                        val _ = r.uuid() // SessionID
                        val _ = r.uuid() // CompoundMsgID
                        val _ = r.u8() // TotalObjects
                        val _ = r.u8() // FirstDetachAll
                        val count = r.u8()
                        repeat(count) {
                            val itemId = r.uuid()
                            val _ = r.uuid() // OwnerID
                            val _ = r.u8() // AttachmentPt
                            val _ = r.u32() // ItemFlags
                            val _ = r.u32() // GroupMask
                            val _ = r.u32() // EveryoneMask
                            val _ = r.u32() // NextOwnerMask
                            val _ = r.str1() // Name
                            val _ = r.str1() // Description
                            val _ = rezzedAttachments.add(itemId)
                        }
                        if (count > 0) rezzedAttachmentsSignal.signal()
                    }

                    Msg.ActivateGestures -> {
                        val r = WireReader(p.body)
                        val _ = r.uuid() // AgentID
                        val _ = r.uuid() // SessionID
                        val _ = r.u32() // Flags
                        val count = r.u8()
                        repeat(count) {
                            val itemId = r.uuid()
                            val _ = r.uuid() // AssetID
                            val _ = r.u32() // GestureFlags
                            val _ = activatedGestures.add(itemId)
                        }
                    }

                    Msg.LogoutRequest -> {
                        send(
                            Outgoing(
                                Msg.LogoutReply,
                                WireWriter().uuid(agent).uuid(agent).u8(1).uuid(UUID(0, 0)).toByteArray(),
                                true,
                            ),
                        )
                    }
                }
            }
        }.apply {
            isDaemon = true
            start()
        }

        fun send(msg: Outgoing, zero: Boolean = false) {
            val dst = client ?: return
            val s = ++seq
            val flags = if (msg.reliable) PacketFlags.RELIABLE else 0
            val raw = if (zero) {
                PacketCodec.encodeZeroCoded(s, flags, msg.id, msg.body)
            } else {
                PacketCodec.encode(s, flags, msg.id, msg.body)
            }
            socket.send(DatagramPacket(raw, raw.size, dst))
        }

        override fun close() {
            running = false
            socket.close()
            thread.join(1000)
        }
    }

    private class RecordingAis(
        private val onCreateFolder: suspend (parentId: String, name: String, folderType: Int) -> String = { _, _, _ ->
            UUID.randomUUID().toString()
        },
        private val onCopyItem: suspend (itemId: String, targetFolderId: String, newName: String) -> String = { _, _, _ ->
            UUID.randomUUID().toString()
        },
        private val onCreateLink: suspend (
            folderId: String,
            targetId: String,
            assetType: Int,
            invType: Int,
            name: String,
            description: String,
        ) -> String = { _, _, _, _, _, _ -> UUID.randomUUID().toString() },
        private val onPurgeFolder: suspend (folderId: String) -> Boolean = { true },
        private val onDeleteFolder: suspend (folderId: String) -> Boolean = { true },
    ) : AisOperations {
        val createdFolders = CopyOnWriteArrayList<Triple<String, String, Int>>()
        val purgedFolders = CopyOnWriteArrayList<String>()
        val deletedFolders = CopyOnWriteArrayList<String>()
        val copiedItems = CopyOnWriteArrayList<Triple<String, String, String>>()
        val copiedOldAgentIds = CopyOnWriteArrayList<UUID?>()
        val createdLinks = CopyOnWriteArrayList<CreatedLink>()

        data class CreatedLink(
            val folderId: String,
            val targetId: String,
            val assetType: Int,
            val invType: Int,
            val name: String,
            val description: String,
        )

        override suspend fun copyCategory(folderId: String, targetFolderId: String): String = error("unused")
        override suspend fun moveCategory(folderId: String, targetFolderId: String): String = error("unused")
        override suspend fun createFolder(parentId: String, name: String, folderType: Int): String {
            val _ = createdFolders.add(Triple(parentId, name, folderType))
            return onCreateFolder(parentId, name, folderType)
        }
        override suspend fun renameFolder(folderId: String, newName: String): String = error("unused")
        override suspend fun deleteFolder(folderId: String): Boolean {
            val _ = deletedFolders.add(folderId)
            return onDeleteFolder(folderId)
        }
        override suspend fun purgeFolder(folderId: String): Boolean {
            val _ = purgedFolders.add(folderId)
            return onPurgeFolder(folderId)
        }
        override suspend fun moveItem(itemId: String, targetFolderId: String, newName: String): String = error("unused")
        override suspend fun copyItem(itemId: String, targetFolderId: String, newName: String): String {
            val _ = copiedItems.add(Triple(itemId, targetFolderId, newName))
            return onCopyItem(itemId, targetFolderId, newName)
        }
        override suspend fun renameItem(itemId: String, newName: String): String = error("unused")
        override suspend fun deleteItem(itemId: String): Boolean = true
        override suspend fun postInventory(folderId: String, jsonPayload: String): String = error("unused")
        override suspend fun createLink(
            folderId: String,
            targetId: String,
            assetType: Int,
            invType: Int,
            name: String,
            description: String,
        ): String {
            val _ = createdLinks.add(CreatedLink(folderId, targetId, assetType, invType, name, description))
            return onCreateLink(folderId, targetId, assetType, invType, name, description)
        }

        override suspend fun createLinks(folderId: String, links: List<AisLinkRequest>): List<String?> = links.map { link ->
            createLink(folderId, link.targetId, link.assetType, link.invType, link.name, link.description)
        }
    }

    private fun stubHttp(): Http = object : Http {
        override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse {
            if (url.endsWith("/seed")) {
                val xml = Llsd.toXml(mapOf("InventoryAPIv3" to "http://sim.test/ais"))
                return HttpResponse(200, xml.toByteArray(Charsets.UTF_8))
            }
            return HttpResponse(404, ByteArray(0))
        }
    }

    private fun injectRepository(session: ViewerSession, ais: RecordingAis) {
        val udpSender = object : UdpInventoryPacketSender {
            override fun createFolder(folderId: UUID, parentId: UUID, name: String, folderType: Int) = Unit
            override fun updateFolder(folderId: UUID, parentId: UUID, name: String, folderType: Int) = Unit
            override fun moveFolder(folderId: UUID, targetFolderId: UUID) = Unit
            override fun removeFolder(folderId: UUID) = Unit
            override fun purgeFolder(folderId: UUID) = Unit
            override fun moveItem(itemId: UUID, targetFolderId: UUID, newName: String) = Unit
            override fun removeItem(itemId: UUID) = Unit
            override suspend fun copyItem(
                itemId: UUID,
                targetFolderId: UUID,
                newName: String,
                oldAgentId: UUID?,
            ): String {
                val _ = ais.copiedOldAgentIds.add(oldAgentId)
                return ais.copyItem(itemId.toString(), targetFolderId.toString(), newName)
            }
        }
        val repo = InventoryRepository(aisClient = ais, udpDataSource = UdpInventoryDataSource(packetSender = udpSender))
        val repoField = ViewerSession::class.java.getDeclaredField("cachedInventoryRepo").apply { isAccessible = true }
        val urlField = ViewerSession::class.java.getDeclaredField("cachedInventoryAisUrl").apply { isAccessible = true }
        repoField.set(session, repo)
        urlField.set(session, "http://sim.test/ais")
    }

    private fun markWearablesSynced(session: ViewerSession, initialWearables: Map<WearableType, List<WornWearable>> = emptyMap()) {
        session.wornWearablesStore.seedForTest(initialWearables, syncedFromServer = true)
    }

    @Suppress("UNCHECKED_CAST")
    private fun setInventory(session: ViewerSession, state: InventoryState) {
        val invField = ViewerSession::class.java.getDeclaredField("_inventory").apply { isAccessible = true }
        (invField.get(session) as MutableStateFlow<InventoryState>).value = state
    }

    private suspend fun connectSession(
        sim: FakeSim,
        scope: CoroutineScope,
        rootId: UUID,
        cofId: UUID,
        clothingId: UUID,
        objectsId: UUID,
        myOutfitsId: UUID,
        libRootId: UUID,
        libOutfitId: UUID,
    ): ViewerSession {
        val session = createTestViewerSession(stubHttp(), scope)
        val login = LoginResult(
            agentId = sim.agent.toString(),
            sessionId = UUID.randomUUID().toString(),
            secureSessionId = "",
            circuitCode = 42,
            simIp = "127.0.0.1",
            simPort = sim.socket.localPort,
            seedCapability = "http://sim.test/seed",
            firstName = "Ava",
            lastName = "Tester",
            regionX = 256000,
            regionY = 256000,
            message = "",
            buddies = emptyList(),
            inventoryRootId = rootId.toString(),
            libraryRootId = libRootId.toString(),
            libraryOwnerId = libOwnerId.toString(),
            mfaHash = null,
            raw = emptyMap(),
            inventorySkeleton = listOf(
                InventoryFolder(rootId, null, "My Inventory", 8, 1),
                InventoryFolder(cofId, rootId, "Current Outfit", ViewerSession.FT_CURRENT_OUTFIT, 1),
                InventoryFolder(clothingId, rootId, "Clothing", 5, 1),
                InventoryFolder(objectsId, rootId, "Objects", 6, 1),
                InventoryFolder(myOutfitsId, rootId, "My Outfits", 48, 1),
            ),
            librarySkeleton = listOf(
                InventoryFolder(libRootId, null, "Library", 8, 1),
                InventoryFolder(libOutfitId, libRootId, "Starter Outfit", 5, 1),
            ),
        )
        session.connect(login)
        withTimeout(5_000L) {
            session.state.first { it == ConnectionState.CONNECTED }
            session.capabilities.first { "InventoryAPIv3" in it }
        }
        return session
    }

    @Test
    fun cofSyncCoordinatorSyncAddItemsSkipsLibraryItemsAndClearsLibraryBaseOutfitFolder(): Unit = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val clothingId = UUID.randomUUID()
        val libRootId = UUID.randomUUID()
        val libOutfitId = UUID.randomUUID()

        val personalShirt = InventoryItem(
            id = UUID.randomUUID(),
            parentId = clothingId,
            name = "Personal Shirt",
            assetType = 5,
            invType = 18,
            description = "",
            assetId = UUID.randomUUID(),
            flags = WearableType.SHIRT.code,
        )
        val libraryJacket = InventoryItem(
            id = UUID.randomUUID(),
            parentId = libOutfitId,
            name = "Library Jacket",
            assetType = 5,
            invType = 18,
            description = "",
            assetId = UUID.randomUUID(),
            flags = WearableType.JACKET.code,
            ownerId = libOwnerId,
        )
        val personalLinkToLibrary = InventoryItem(
            id = UUID.randomUUID(),
            parentId = clothingId,
            name = "Link to Library Jacket",
            assetType = ViewerSession.AT_LINK,
            invType = 18,
            description = "",
            assetId = libraryJacket.id,
            flags = WearableType.JACKET.code,
        )
        val libFolder = InventoryFolder(libOutfitId, libRootId, "Starter Outfit", 5, 1)
        val invFlow = MutableStateFlow(
            InventoryState(
                rootId = rootId,
                libraryRootId = libRootId,
                libraryOwnerId = libOwnerId,
                folders = mapOf(
                    rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                    cofId to InventoryFolder(cofId, rootId, "Current Outfit", ViewerSession.FT_CURRENT_OUTFIT, 1),
                    clothingId to InventoryFolder(clothingId, rootId, "Clothing", 5, 1),
                    libRootId to InventoryFolder(libRootId, null, "Library", 8, 1),
                    libOutfitId to libFolder,
                ),
                items = mapOf(
                    cofId to emptyList(),
                    clothingId to listOf(personalShirt, personalLinkToLibrary),
                    libOutfitId to listOf(libraryJacket),
                ),
                loaded = setOf(cofId, clothingId, libOutfitId),
            ),
        )
        val ais = RecordingAis()
        val repo = InventoryRepository(ais, UdpInventoryDataSource())
        val coordinator = CofSyncCoordinator(
            mutex = Mutex(),
            currentCofId = { cofId },
            inventoryFlow = invFlow,
            fetchFolder = {},
            repositoryProvider = { repo },
            onSyncFailure = { _, _ -> },
        )

        val ok = coordinator.syncAddItems(
            itemsToLink = listOf(personalShirt, libraryJacket, personalLinkToLibrary),
            baseOutfitFolder = libFolder,
        )
        assertTrue(ok)
        assertEquals(1, ais.createdLinks.size)
        assertEquals(personalShirt.id.toString(), ais.createdLinks.single().targetId)
        assertEquals(ViewerSession.AT_LINK, ais.createdLinks.single().assetType)
        assertTrue(ais.createdLinks.none { it.targetId == libraryJacket.id.toString() })
        assertTrue(ais.createdLinks.none { it.assetType == ViewerSession.AT_LINK_FOLDER })
    }

    @Test
    fun wearItemResultCopiesLibraryWearableToPersonalInventoryAndLinksPersonalCopyInCof(): Unit = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val clothingId = UUID.randomUUID()
        val objectsId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val libRootId = UUID.randomUUID()
        val libOutfitId = UUID.randomUUID()
        val libShirtId = UUID.randomUUID()
        val copiedShirtId = UUID.randomUUID()
        val cofLinkedSignal = CompletableDeferred<Unit>()

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = connectSession(sim, scope, rootId, cofId, clothingId, objectsId, myOutfitsId, libRootId, libOutfitId)
            try {
                val ais = RecordingAis(
                    onCopyItem = { _, _, _ -> copiedShirtId.toString() },
                    onCreateLink = { _, targetId, _, _, _, _ ->
                        if (targetId == copiedShirtId.toString()) {
                            val _ = cofLinkedSignal.complete(Unit)
                        }
                        UUID.randomUUID().toString()
                    },
                )
                injectRepository(session, ais)
                markWearablesSynced(session)

                val libShirt = InventoryItem(
                    id = libShirtId,
                    parentId = libOutfitId,
                    name = "Starter Shirt",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = UUID.randomUUID(),
                    flags = WearableType.SHIRT.code,
                    ownerId = libOwnerId,
                )
                setInventory(
                    session,
                    session.inventory.value.copy(
                        items = mapOf(
                            cofId to emptyList(),
                            clothingId to emptyList(),
                            libOutfitId to listOf(libShirt),
                        ),
                        loaded = setOf(rootId, cofId, clothingId, objectsId, myOutfitsId, libOutfitId),
                    ),
                )

                val result = session.wearItemResult(libShirt, replace = true)
                assertTrue("Expected Success, got $result", result is OutfitActionResult.Success)
                assertTrue(
                    "Expected copy notice detail, got ${(result as OutfitActionResult.Success).detail}",
                    result.detail.orEmpty().contains("My Inventory", ignoreCase = true),
                )

                withTimeout(5_000L) { cofLinkedSignal.await() }

                assertEquals(1, ais.copiedItems.size)
                assertEquals(libShirtId.toString(), ais.copiedItems.single().first)
                assertEquals(clothingId.toString(), ais.copiedItems.single().second)

                val personalCopy = session.inventory.value.findItem(copiedShirtId)
                assertNotNull(personalCopy)
                assertEquals(sim.agent, personalCopy!!.ownerId)
                assertFalse(session.inventory.value.isLibraryItem(personalCopy))

                val wornShirts = session.wornWearables.value[WearableType.SHIRT].orEmpty()
                assertEquals(listOf(copiedShirtId), wornShirts.map { it.itemId })
                assertEquals(listOf(copiedShirtId.toString()), ais.createdLinks.map { it.targetId })
                assertTrue(ais.createdLinks.none { it.targetId == libShirtId.toString() })
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun wearItemResultBlockedByRlvaDoesNotCopyLibraryItem(): Unit = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val clothingId = UUID.randomUUID()
        val objectsId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val libRootId = UUID.randomUUID()
        val libOutfitId = UUID.randomUUID()

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = connectSession(sim, scope, rootId, cofId, clothingId, objectsId, myOutfitsId, libRootId, libOutfitId)
            try {
                val ais = RecordingAis()
                injectRepository(session, ais)
                markWearablesSynced(session)
                session.rlva.enabled = true
                val _ = session.rlva.processCommand(UUID.randomUUID(), "Collar", "@addoutfit=n")

                val libShirt = InventoryItem(
                    id = UUID.randomUUID(),
                    parentId = libOutfitId,
                    name = "Starter Shirt",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = UUID.randomUUID(),
                    flags = WearableType.SHIRT.code,
                    ownerId = libOwnerId,
                )
                setInventory(
                    session,
                    session.inventory.value.copy(
                        items = mapOf(cofId to emptyList(), libOutfitId to listOf(libShirt)),
                        loaded = setOf(rootId, cofId, clothingId, objectsId, myOutfitsId, libOutfitId),
                    ),
                )

                val result = session.wearItemResult(libShirt, replace = true)
                assertTrue("Expected BlockedByRlva, got $result", result is OutfitActionResult.BlockedByRlva)
                assertTrue("RLVa block must prevent copying Library item", ais.copiedItems.isEmpty())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun wearItemResultCopyFailureEmitsErrorNoticeAndDoesNotWear(): Unit = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val clothingId = UUID.randomUUID()
        val objectsId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val libRootId = UUID.randomUUID()
        val libOutfitId = UUID.randomUUID()

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = connectSession(sim, scope, rootId, cofId, clothingId, objectsId, myOutfitsId, libRootId, libOutfitId)
            try {
                val ais = RecordingAis(
                    onCopyItem = { _, _, _ -> throw IOException("Copy service unavailable") },
                )
                injectRepository(session, ais)
                markWearablesSynced(session)

                val libShirt = InventoryItem(
                    id = UUID.randomUUID(),
                    parentId = libOutfitId,
                    name = "Starter Shirt",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = UUID.randomUUID(),
                    flags = WearableType.SHIRT.code,
                    ownerId = libOwnerId,
                )
                setInventory(
                    session,
                    session.inventory.value.copy(
                        items = mapOf(cofId to emptyList(), libOutfitId to listOf(libShirt)),
                        loaded = setOf(rootId, cofId, clothingId, objectsId, myOutfitsId, libOutfitId),
                    ),
                )

                val errorNotice = CompletableDeferred<ViewerNotice.Error>()
                val collector = launch(start = CoroutineStart.UNDISPATCHED) {
                    val err = session.notices.first { it is ViewerNotice.Error } as ViewerNotice.Error
                    val _ = errorNotice.complete(err)
                }
                val _ = session.wearItemResult(libShirt, replace = true)
                val received = withTimeout(5_000L) { errorNotice.await() }
                collector.cancel()

                assertTrue(received.text.contains("Copy service unavailable"))
                assertTrue(session.wornWearables.value.isEmpty())
                assertTrue(ais.createdLinks.isEmpty())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun attachInventoryItemResultCopiesLibraryAttachmentToPersonalInventoryAndLinksPersonalCopyInCof(): Unit = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val clothingId = UUID.randomUUID()
        val objectsId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val libRootId = UUID.randomUUID()
        val libOutfitId = UUID.randomUUID()
        val libObjId = UUID.randomUUID()
        val copiedObjId = UUID.randomUUID()
        val cofLinkedSignal = CompletableDeferred<Unit>()

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = connectSession(sim, scope, rootId, cofId, clothingId, objectsId, myOutfitsId, libRootId, libOutfitId)
            try {
                val ais = RecordingAis(
                    onCopyItem = { _, _, _ -> copiedObjId.toString() },
                    onCreateLink = { _, targetId, _, _, _, _ ->
                        if (targetId == copiedObjId.toString()) {
                            val _ = cofLinkedSignal.complete(Unit)
                        }
                        UUID.randomUUID().toString()
                    },
                )
                injectRepository(session, ais)

                val libObj = InventoryItem(
                    id = libObjId,
                    parentId = libOutfitId,
                    name = "Starter Hat",
                    assetType = 6,
                    invType = 6,
                    description = "",
                    assetId = UUID.randomUUID(),
                    ownerId = libOwnerId,
                )
                setInventory(
                    session,
                    session.inventory.value.copy(
                        items = mapOf(
                            cofId to emptyList(),
                            objectsId to emptyList(),
                            libOutfitId to listOf(libObj),
                        ),
                        loaded = setOf(rootId, cofId, clothingId, objectsId, myOutfitsId, libOutfitId),
                    ),
                )

                val result = session.attachInventoryItemResult(libObj, attachmentPt = 2, add = true)
                assertTrue("Expected Success, got $result", result is OutfitActionResult.Success)
                assertTrue((result as OutfitActionResult.Success).detail.orEmpty().contains("My Inventory", ignoreCase = true))

                withTimeout(5_000L) { cofLinkedSignal.await() }

                assertEquals(1, ais.copiedItems.size)
                assertEquals(libObjId.toString(), ais.copiedItems.single().first)
                assertEquals(objectsId.toString(), ais.copiedItems.single().second)

                val personalCopy = session.inventory.value.findItem(copiedObjId)
                assertNotNull(personalCopy)
                assertEquals(sim.agent, personalCopy!!.ownerId)
                assertFalse(session.inventory.value.isLibraryItem(personalCopy))
                sim.rezzedAttachmentsSignal.awaitCondition(what = "copied attachment rezzed") {
                    copiedObjId in sim.rezzedAttachments
                }
                assertEquals(listOf(copiedObjId), sim.rezzedAttachments.toList())
                assertEquals(listOf(copiedObjId.toString()), ais.createdLinks.map { it.targetId })
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun wearOutfitFolderResultCopiesLibraryOutfitFolderToPersonalInventoryAndLinksPersonalCopiesInCof(): Unit = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val clothingId = UUID.randomUUID()
        val objectsId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val libRootId = UUID.randomUUID()
        val libOutfitId = UUID.randomUUID()
        val createdFolderId = UUID.randomUUID()

        val libShirtId = UUID.randomUUID()
        val libHatId = UUID.randomUUID()
        val libWaveId = UUID.randomUUID()
        val copiedIdsBySource = mapOf(
            libShirtId.toString() to UUID.randomUUID(),
            libHatId.toString() to UUID.randomUUID(),
            libWaveId.toString() to UUID.randomUUID(),
        )

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = connectSession(sim, scope, rootId, cofId, clothingId, objectsId, myOutfitsId, libRootId, libOutfitId)
            try {
                val ais = RecordingAis(
                    onCreateFolder = { _, _, _ -> createdFolderId.toString() },
                    onCopyItem = { itemId, _, _ -> copiedIdsBySource.getValue(itemId).toString() },
                )
                injectRepository(session, ais)
                markWearablesSynced(session)

                val libShirt = InventoryItem(
                    id = libShirtId,
                    parentId = libOutfitId,
                    name = "Starter Shirt",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = UUID.randomUUID(),
                    flags = WearableType.SHIRT.code,
                    ownerId = libOwnerId,
                )
                val libHat = InventoryItem(
                    id = libHatId,
                    parentId = libOutfitId,
                    name = "Starter Hat",
                    assetType = 6,
                    invType = 6,
                    description = "",
                    assetId = UUID.randomUUID(),
                    ownerId = libOwnerId,
                )
                val libWave = InventoryItem(
                    id = libWaveId,
                    parentId = libOutfitId,
                    name = "Starter Wave",
                    assetType = ViewerSession.AT_GESTURE,
                    invType = 20,
                    description = "",
                    assetId = UUID.randomUUID(),
                    ownerId = libOwnerId,
                )
                setInventory(
                    session,
                    session.inventory.value.copy(
                        items = mapOf(
                            cofId to emptyList(),
                            libOutfitId to listOf(libShirt, libHat, libWave),
                        ),
                        loaded = setOf(rootId, cofId, clothingId, objectsId, myOutfitsId, libOutfitId),
                    ),
                )

                val result = session.wearOutfitFolderResult(libOutfitId, replace = true)
                assertTrue("Expected Success, got $result", result is OutfitActionResult.Success)
                val ok = result as OutfitActionResult.Success
                assertEquals(3, ok.itemCount)
                assertTrue(ok.detail.orEmpty().contains("My Inventory", ignoreCase = true))

                // Personal folder created under My Outfits with FT_OUTFIT (47).
                assertEquals(1, ais.createdFolders.size)
                assertEquals(myOutfitsId.toString(), ais.createdFolders.single().first)
                assertEquals("Starter Outfit", ais.createdFolders.single().second)
                assertEquals(47, ais.createdFolders.single().third)
                assertEquals(47, session.inventory.value.folders[createdFolderId]?.typeDefault)
                assertTrue(ais.purgedFolders.isEmpty())
                assertTrue(ais.deletedFolders.isEmpty())

                // All three items copied into the new personal folder.
                assertEquals(3, ais.copiedItems.size)
                assertTrue(ais.copiedItems.all { it.second == createdFolderId.toString() })

                val expectedShirtCopy = copiedIdsBySource.getValue(libShirtId.toString())
                val expectedHatCopy = copiedIdsBySource.getValue(libHatId.toString())
                val expectedWaveCopy = copiedIdsBySource.getValue(libWaveId.toString())

                // Personal copies worn/attached/activated, never Library UUIDs.
                assertEquals(listOf(expectedShirtCopy), session.wornWearables.value[WearableType.SHIRT]?.map { it.itemId })
                sim.rezzedAttachmentsSignal.awaitCondition(what = "copied outfit attachment rezzed") {
                    expectedHatCopy in sim.rezzedAttachments
                }
                assertTrue(expectedHatCopy in sim.rezzedAttachments)
                assertFalse(libHatId in sim.rezzedAttachments)

                // COF links point ONLY to personal copies and the new personal folder.
                val linkedTargets = ais.createdLinks.filter { it.assetType == ViewerSession.AT_LINK }.map { it.targetId }.toSet()
                assertEquals(
                    setOf(expectedShirtCopy.toString(), expectedHatCopy.toString(), expectedWaveCopy.toString()),
                    linkedTargets,
                )
                val folderLinks = ais.createdLinks.filter { it.assetType == ViewerSession.AT_LINK_FOLDER }
                assertEquals(1, folderLinks.size)
                assertEquals(createdFolderId.toString(), folderLinks.single().targetId)
                assertNotEquals(libOutfitId.toString(), folderLinks.single().targetId)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun wearOutfitFolderResultBlockedByRlvaCreatesNoPersonalFolderOrCopies(): Unit = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val clothingId = UUID.randomUUID()
        val objectsId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val libRootId = UUID.randomUUID()
        val libOutfitId = UUID.randomUUID()

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = connectSession(sim, scope, rootId, cofId, clothingId, objectsId, myOutfitsId, libRootId, libOutfitId)
            try {
                val ais = RecordingAis()
                injectRepository(session, ais)
                markWearablesSynced(session)
                session.rlva.enabled = true
                val _ = session.rlva.processCommand(UUID.randomUUID(), "Collar", "@addoutfit=n")

                val libShirt = InventoryItem(
                    id = UUID.randomUUID(),
                    parentId = libOutfitId,
                    name = "Starter Shirt",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = UUID.randomUUID(),
                    flags = WearableType.SHIRT.code,
                    ownerId = libOwnerId,
                )
                setInventory(
                    session,
                    session.inventory.value.copy(
                        items = mapOf(cofId to emptyList(), libOutfitId to listOf(libShirt)),
                        loaded = setOf(rootId, cofId, clothingId, objectsId, myOutfitsId, libOutfitId),
                    ),
                )

                val result = session.wearOutfitFolderResult(libOutfitId, replace = false)
                assertTrue("Expected BlockedByRlva, got $result", result is OutfitActionResult.BlockedByRlva)
                assertTrue("RLVa block must not create a personal folder", ais.createdFolders.isEmpty())
                assertTrue("RLVa block must not copy Library items", ais.copiedItems.isEmpty())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun wearOutfitFolderResultCopyFailureEmitsErrorAndAbortsWithoutStrippingCurrentOutfit(): Unit = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val clothingId = UUID.randomUUID()
        val objectsId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val libRootId = UUID.randomUUID()
        val libOutfitId = UUID.randomUUID()
        val createdFolderId = UUID.randomUUID()

        val existingShirtId = UUID.randomUUID()
        val existingWornShirt = WornWearable(WearableType.SHIRT, existingShirtId, UUID.randomUUID(), "Existing Shirt")

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = connectSession(sim, scope, rootId, cofId, clothingId, objectsId, myOutfitsId, libRootId, libOutfitId)
            try {
                val ais = RecordingAis(
                    onCreateFolder = { _, _, _ -> createdFolderId.toString() },
                    onCopyItem = { _, _, _ -> throw IOException("Inventory copy rejected") },
                )
                injectRepository(session, ais)
                markWearablesSynced(session, mapOf(WearableType.SHIRT to listOf(existingWornShirt)))

                val libShirt = InventoryItem(
                    id = UUID.randomUUID(),
                    parentId = libOutfitId,
                    name = "Starter Shirt",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = UUID.randomUUID(),
                    flags = WearableType.SHIRT.code,
                    ownerId = libOwnerId,
                )
                setInventory(
                    session,
                    session.inventory.value.copy(
                        items = mapOf(cofId to emptyList(), libOutfitId to listOf(libShirt)),
                        loaded = setOf(rootId, cofId, clothingId, objectsId, myOutfitsId, libOutfitId),
                    ),
                )

                val errorNotice = CompletableDeferred<ViewerNotice.Error>()
                val collector = launch(start = CoroutineStart.UNDISPATCHED) {
                    val err = session.notices.first { it is ViewerNotice.Error } as ViewerNotice.Error
                    val _ = errorNotice.complete(err)
                }

                val result = session.wearOutfitFolderResult(libOutfitId, replace = true)
                val received = withTimeout(5_000L) { errorNotice.await() }
                collector.cancel()

                assertTrue("Expected Failed, got $result", result is OutfitActionResult.Failed)
                assertTrue(received.text.contains("Inventory copy rejected"))
                // Empty destination folder created with FT_OUTFIT (47) must be purged and removed on total copy failure.
                assertEquals(1, ais.createdFolders.size)
                assertEquals(47, ais.createdFolders.single().third)
                assertEquals(listOf(createdFolderId.toString()), ais.purgedFolders)
                assertEquals(listOf(createdFolderId.toString()), ais.deletedFolders)
                assertEquals(null, session.inventory.value.folders[createdFolderId])
                // Current outfit must remain intact.
                assertEquals(listOf(existingShirtId), session.wornWearables.value[WearableType.SHIRT]?.map { it.itemId })
                assertTrue(ais.createdLinks.isEmpty())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun wearOutfitFolderResultCopyFailurePreservesOriginalFailureWhenRollbackThrows(): Unit = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val clothingId = UUID.randomUUID()
        val objectsId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val libRootId = UUID.randomUUID()
        val libOutfitId = UUID.randomUUID()
        val createdFolderId = UUID.randomUUID()

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = connectSession(sim, scope, rootId, cofId, clothingId, objectsId, myOutfitsId, libRootId, libOutfitId)
            try {
                val ais = RecordingAis(
                    onCreateFolder = { _, _, _ -> createdFolderId.toString() },
                    onCopyItem = { _, _, _ -> throw IOException("Inventory copy rejected") },
                    onPurgeFolder = { throw IllegalStateException("Purge rejected") },
                    onDeleteFolder = { throw IllegalStateException("Delete rejected") },
                )
                injectRepository(session, ais)
                markWearablesSynced(session)

                val libShirt = InventoryItem(
                    id = UUID.randomUUID(),
                    parentId = libOutfitId,
                    name = "Starter Shirt",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = UUID.randomUUID(),
                    flags = WearableType.SHIRT.code,
                    ownerId = libOwnerId,
                )
                setInventory(
                    session,
                    session.inventory.value.copy(
                        items = mapOf(cofId to emptyList(), libOutfitId to listOf(libShirt)),
                        loaded = setOf(rootId, cofId, clothingId, objectsId, myOutfitsId, libOutfitId),
                    ),
                )

                val result = session.wearOutfitFolderResult(libOutfitId, replace = true)

                assertTrue("Expected Failed, got $result", result is OutfitActionResult.Failed)
                assertTrue(
                    "Expected original copy failure message, got $result",
                    (result as OutfitActionResult.Failed).reason.contains("Inventory copy rejected"),
                )
                // Both purge and delete were attempted even though purge threw.
                assertEquals(listOf(createdFolderId.toString()), ais.purgedFolders)
                assertEquals(listOf(createdFolderId.toString()), ais.deletedFolders)
                assertTrue(ais.createdLinks.isEmpty())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun wearOutfitFolderResultPartialCopySuccessKeepsDestinationFolder(): Unit = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val clothingId = UUID.randomUUID()
        val objectsId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val libRootId = UUID.randomUUID()
        val libOutfitId = UUID.randomUUID()
        val createdFolderId = UUID.randomUUID()

        val libShirtId = UUID.randomUUID()
        val libHatId = UUID.randomUUID()
        val copiedShirtId = UUID.randomUUID()

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = connectSession(sim, scope, rootId, cofId, clothingId, objectsId, myOutfitsId, libRootId, libOutfitId)
            try {
                val ais = RecordingAis(
                    onCreateFolder = { _, _, _ -> createdFolderId.toString() },
                    onCopyItem = { itemId, _, _ ->
                        if (itemId == libShirtId.toString()) {
                            copiedShirtId.toString()
                        } else {
                            throw IOException("Attachment copy rejected")
                        }
                    },
                )
                injectRepository(session, ais)
                markWearablesSynced(session)

                val libShirt = InventoryItem(
                    id = libShirtId,
                    parentId = libOutfitId,
                    name = "Starter Shirt",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = UUID.randomUUID(),
                    flags = WearableType.SHIRT.code,
                    ownerId = libOwnerId,
                )
                val libHat = InventoryItem(
                    id = libHatId,
                    parentId = libOutfitId,
                    name = "Starter Hat",
                    assetType = 6,
                    invType = 6,
                    description = "",
                    assetId = UUID.randomUUID(),
                    ownerId = libOwnerId,
                )
                setInventory(
                    session,
                    session.inventory.value.copy(
                        items = mapOf(cofId to emptyList(), libOutfitId to listOf(libShirt, libHat)),
                        loaded = setOf(rootId, cofId, clothingId, objectsId, myOutfitsId, libOutfitId),
                    ),
                )

                val result = session.wearOutfitFolderResult(libOutfitId, replace = true)

                assertTrue("Expected Success, got $result", result is OutfitActionResult.Success)
                assertEquals(1, ais.createdFolders.size)
                assertEquals(47, ais.createdFolders.single().third)
                assertTrue("Partial copy success must not purge destination folder", ais.purgedFolders.isEmpty())
                assertTrue("Partial copy success must not delete destination folder", ais.deletedFolders.isEmpty())
                assertEquals(47, session.inventory.value.folders[createdFolderId]?.typeDefault)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun wearOutfitFolderResultRejectsConcurrentDuplicateLibraryFolderCopy(): Unit = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val clothingId = UUID.randomUUID()
        val objectsId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val libRootId = UUID.randomUUID()
        val libOutfitId = UUID.randomUUID()

        val copyStarted = CompletableDeferred<Unit>()
        val releaseCopy = CompletableDeferred<Unit>()
        val createFolderCalls = AtomicInteger(0)

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = connectSession(sim, scope, rootId, cofId, clothingId, objectsId, myOutfitsId, libRootId, libOutfitId)
            try {
                val ais = RecordingAis(
                    onCreateFolder = { _, _, _ ->
                        val _ = createFolderCalls.incrementAndGet()
                        val _ = copyStarted.complete(Unit)
                        releaseCopy.await()
                        UUID.randomUUID().toString()
                    },
                )
                injectRepository(session, ais)
                markWearablesSynced(session)

                val libShirt = InventoryItem(
                    id = UUID.randomUUID(),
                    parentId = libOutfitId,
                    name = "Starter Shirt",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = UUID.randomUUID(),
                    flags = WearableType.SHIRT.code,
                    ownerId = libOwnerId,
                )
                setInventory(
                    session,
                    session.inventory.value.copy(
                        items = mapOf(cofId to emptyList(), libOutfitId to listOf(libShirt)),
                        loaded = setOf(rootId, cofId, clothingId, objectsId, myOutfitsId, libOutfitId),
                    ),
                )

                val firstJob = async { session.wearOutfitFolderResult(libOutfitId, replace = true) }
                withTimeout(5_000L) { copyStarted.await() }

                val secondResult = session.wearOutfitFolderResult(libOutfitId, replace = true)
                assertTrue("Expected concurrent tap to be rejected, got $secondResult", secondResult is OutfitActionResult.Failed)
                assertTrue((secondResult as OutfitActionResult.Failed).reason.contains("Already copying", ignoreCase = true))

                val _ = releaseCopy.complete(Unit)
                val firstResult = firstJob.await()
                assertTrue("Expected first copy to succeed, got $firstResult", firstResult is OutfitActionResult.Success)
                assertEquals(1, createFolderCalls.get())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun wearOutfitFolderResultParallelizesLibraryCopiesWithBoundedConcurrencyAndCoalescedSortedInventoryUpdate(): Unit = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val clothingId = UUID.randomUUID()
        val objectsId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val libRootId = UUID.randomUUID()
        val libOutfitId = UUID.randomUUID()
        val createdFolderId = UUID.randomUUID()

        val wearableDefs = listOf(
            WearableType.SHIRT to "Zulu Shirt",
            WearableType.PANTS to "alpha Pants",
            WearableType.JACKET to "Mike Jacket",
            WearableType.SHOES to "bravo Shoes",
        )
        val attachmentNames = listOf("Yankee Hat", "charlie Ring", "Oscar Cape", "delta Boots")
        val gestureNames = listOf("Whiskey Wave", "echo Bow")

        val libWearables = wearableDefs.map { (slot, name) ->
            InventoryItem(
                id = UUID.randomUUID(),
                parentId = libOutfitId,
                name = name,
                assetType = 5,
                invType = 18,
                description = "",
                assetId = UUID.randomUUID(),
                flags = slot.code,
                ownerId = libOwnerId,
            )
        }
        val libAttachments = attachmentNames.map { name ->
            InventoryItem(
                id = UUID.randomUUID(),
                parentId = libOutfitId,
                name = name,
                assetType = 6,
                invType = 6,
                description = "",
                assetId = UUID.randomUUID(),
                ownerId = libOwnerId,
            )
        }
        val libGestures = gestureNames.map { name ->
            InventoryItem(
                id = UUID.randomUUID(),
                parentId = libOutfitId,
                name = name,
                assetType = ViewerSession.AT_GESTURE,
                invType = 20,
                description = "",
                assetId = UUID.randomUUID(),
                ownerId = libOwnerId,
            )
        }
        val allLibItems = libWearables + libAttachments + libGestures
        val copiedIdsBySource = allLibItems.associate { it.id.toString() to UUID.randomUUID() }

        val maxConcurrency = ViewerSession.LIBRARY_OUTFIT_COPY_CONCURRENCY
        val inFlight = AtomicInteger(0)
        val peakInFlight = AtomicInteger(0)
        val batchBarrierReached = CompletableDeferred<Unit>()
        val releaseFirstWave = CompletableDeferred<Unit>()

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = connectSession(sim, scope, rootId, cofId, clothingId, objectsId, myOutfitsId, libRootId, libOutfitId)
            try {
                val ais = RecordingAis(
                    onCreateFolder = { _, _, _ -> createdFolderId.toString() },
                    onCopyItem = { itemId, _, _ ->
                        val active = inFlight.incrementAndGet()
                        while (true) {
                            val prev = peakInFlight.get()
                            if (active <= prev || peakInFlight.compareAndSet(prev, active)) break
                        }
                        try {
                            if (active >= maxConcurrency) {
                                val _ = batchBarrierReached.complete(Unit)
                            }
                            releaseFirstWave.await()
                            copiedIdsBySource.getValue(itemId).toString()
                        } finally {
                            val _ = inFlight.decrementAndGet()
                        }
                    },
                )
                injectRepository(session, ais)
                markWearablesSynced(session)

                setInventory(
                    session,
                    session.inventory.value.copy(
                        items = mapOf(
                            cofId to emptyList(),
                            libOutfitId to allLibItems,
                        ),
                        loaded = setOf(rootId, cofId, clothingId, objectsId, myOutfitsId, libOutfitId),
                    ),
                )

                val destFolderItemCounts = CopyOnWriteArrayList<Int>()
                val collector = launch(start = CoroutineStart.UNDISPATCHED) {
                    var lastList: List<InventoryItem>? = null
                    session.inventory.collect { st ->
                        val current = st.items[createdFolderId]
                        if (current != null && current !== lastList) {
                            lastList = current
                            val _ = destFolderItemCounts.add(current.size)
                        }
                    }
                }

                val wearJob = async { session.wearOutfitFolderResult(libOutfitId, replace = true) }

                // All maxConcurrency workers must enter onCopyItem concurrently before any finishes.
                withTimeout(5_000L) { batchBarrierReached.await() }
                assertEquals(
                    "Concurrency must be bounded to LIBRARY_OUTFIT_COPY_CONCURRENCY",
                    maxConcurrency,
                    peakInFlight.get(),
                )

                val _ = releaseFirstWave.complete(Unit)
                val result = withTimeout(5_000L) { wearJob.await() }
                collector.cancel()

                assertTrue("Expected Success, got $result", result is OutfitActionResult.Success)
                assertEquals(allLibItems.size, (result as OutfitActionResult.Success).itemCount)
                assertEquals(allLibItems.size, ais.copiedItems.size)
                assertEquals(
                    "Peak concurrent copies must equal bounded concurrency",
                    maxConcurrency,
                    peakInFlight.get(),
                )

                // Inventory state updates for the copied items must be coalesced into a single batch emission.
                val nonEmptyCounts = destFolderItemCounts.filter { it > 0 }
                assertEquals(
                    "Expected a single coalesced inventory state update for all ${allLibItems.size} copied items, got counts=$destFolderItemCounts",
                    listOf(allLibItems.size),
                    nonEmptyCounts,
                )

                val destItems = session.inventory.value.items[createdFolderId].orEmpty()
                assertEquals(allLibItems.size, destItems.size)
                val expectedSortedNames = allLibItems.map { it.name }.sortedBy { it.lowercase() }
                assertEquals(
                    "Destination folder items must be sorted case-insensitively by name",
                    expectedSortedNames,
                    destItems.map { it.name },
                )

                // Verify all copied wearables, attachments, and gestures were applied.
                for ((def, item) in wearableDefs.zip(libWearables)) {
                    val slot = def.first
                    val expectedCopyId = copiedIdsBySource.getValue(item.id.toString())
                    assertEquals(listOf(expectedCopyId), session.wornWearables.value[slot]?.map { it.itemId })
                }
                val expectedAttachmentCopies = libAttachments.map { copiedIdsBySource.getValue(it.id.toString()) }.toSet()
                sim.rezzedAttachmentsSignal.awaitCondition(what = "all copied attachments rezzed") {
                    expectedAttachmentCopies.all { it in sim.rezzedAttachments }
                }
                assertEquals(expectedAttachmentCopies, sim.rezzedAttachments.toSet())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun wearOutfitFolderResultReleasesOutfitMutationMutexDuringLibraryCopyWaterfall(): Unit = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val clothingId = UUID.randomUUID()
        val objectsId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val libRootId = UUID.randomUUID()
        val libOutfitId = UUID.randomUUID()
        val createdFolderId = UUID.randomUUID()
        val libShirtId = UUID.randomUUID()
        val copiedShirtId = UUID.randomUUID()
        val personalJacketId = UUID.randomUUID()

        val copyEntered = CompletableDeferred<Unit>()
        val releaseCopy = CompletableDeferred<Unit>()

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = connectSession(sim, scope, rootId, cofId, clothingId, objectsId, myOutfitsId, libRootId, libOutfitId)
            try {
                val ais = RecordingAis(
                    onCreateFolder = { _, _, _ -> createdFolderId.toString() },
                    onCopyItem = { _, _, _ ->
                        val _ = copyEntered.complete(Unit)
                        releaseCopy.await()
                        copiedShirtId.toString()
                    },
                )
                injectRepository(session, ais)
                markWearablesSynced(session)

                val libShirt = InventoryItem(
                    id = libShirtId,
                    parentId = libOutfitId,
                    name = "Starter Shirt",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = UUID.randomUUID(),
                    flags = WearableType.SHIRT.code,
                    ownerId = libOwnerId,
                )
                val personalJacket = InventoryItem(
                    id = personalJacketId,
                    parentId = clothingId,
                    name = "Personal Jacket",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = UUID.randomUUID(),
                    flags = WearableType.JACKET.code,
                    ownerId = sim.agent,
                )
                setInventory(
                    session,
                    session.inventory.value.copy(
                        items = mapOf(
                            cofId to emptyList(),
                            clothingId to listOf(personalJacket),
                            libOutfitId to listOf(libShirt),
                        ),
                        loaded = setOf(rootId, cofId, clothingId, objectsId, myOutfitsId, libOutfitId),
                    ),
                )

                val libWearJob = async { session.wearOutfitFolderResult(libOutfitId, replace = false) }
                withTimeout(5_000L) { copyEntered.await() }

                // outfitMutationMutex must NOT be held during the network copy waterfall.
                assertFalse(
                    "outfitMutationMutex should not be held during library item copy waterfall",
                    session.isOutfitMutationBusy.value,
                )

                // An unrelated personal outfit action must succeed immediately without blocking.
                val personalResult = session.wearItemResult(personalJacket, replace = false)
                assertTrue("Expected personal wear to succeed while library copy is in flight, got $personalResult", personalResult is OutfitActionResult.Success)
                assertEquals(listOf(personalJacketId), session.wornWearables.value[WearableType.JACKET]?.map { it.itemId })

                // Duplicate taps on the same library folder must still be rejected by inFlightLibraryFolderCopies.
                val duplicateResult = session.wearOutfitFolderResult(libOutfitId, replace = false)
                assertTrue("Expected duplicate library wear to fail fast, got $duplicateResult", duplicateResult is OutfitActionResult.Failed)
                assertTrue((duplicateResult as OutfitActionResult.Failed).reason.contains("Already copying", ignoreCase = true))

                val _ = releaseCopy.complete(Unit)
                val libResult = withTimeout(5_000L) { libWearJob.await() }
                assertTrue("Expected library wear to succeed, got $libResult", libResult is OutfitActionResult.Success)

                // Both the personal jacket worn mid-copy and the copied library shirt must be worn.
                assertEquals(listOf(personalJacketId), session.wornWearables.value[WearableType.JACKET]?.map { it.itemId })
                assertEquals(listOf(copiedShirtId), session.wornWearables.value[WearableType.SHIRT]?.map { it.itemId })
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun wearOutfitFolderResultDeduplicatesLibrarySourcesAndContinuesOnPartialCopyFailure(): Unit = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val clothingId = UUID.randomUUID()
        val objectsId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val libRootId = UUID.randomUUID()
        val libOutfitId = UUID.randomUUID()
        val personalOutfitId = UUID.randomUUID()

        val libShirtId = UUID.randomUUID()
        val libHatId = UUID.randomUUID()
        val libWaveId = UUID.randomUUID()
        val copiedShirtId = UUID.randomUUID()
        val copiedWaveId = UUID.randomUUID()

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = connectSession(sim, scope, rootId, cofId, clothingId, objectsId, myOutfitsId, libRootId, libOutfitId)
            try {
                val ais = RecordingAis(
                    onCopyItem = { itemId, _, _ ->
                        when (itemId) {
                            libShirtId.toString() -> copiedShirtId.toString()
                            libHatId.toString() -> throw IOException("Hat copy failed")
                            libWaveId.toString() -> copiedWaveId.toString()
                            else -> error("Unexpected copy item $itemId")
                        }
                    },
                )
                injectRepository(session, ais)
                markWearablesSynced(session)

                val libShirt = InventoryItem(
                    id = libShirtId,
                    parentId = libOutfitId,
                    name = "Starter Shirt",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = UUID.randomUUID(),
                    flags = WearableType.SHIRT.code,
                    ownerId = libOwnerId,
                )
                val libHat = InventoryItem(
                    id = libHatId,
                    parentId = libOutfitId,
                    name = "Broken Hat",
                    assetType = 6,
                    invType = 6,
                    description = "",
                    assetId = UUID.randomUUID(),
                    ownerId = libOwnerId,
                )
                val libWave = InventoryItem(
                    id = libWaveId,
                    parentId = libOutfitId,
                    name = "Starter Wave",
                    assetType = ViewerSession.AT_GESTURE,
                    invType = 20,
                    description = "",
                    assetId = UUID.randomUUID(),
                    ownerId = libOwnerId,
                )
                // Personal folder with two links to the same library shirt + a failing library hat + a library gesture.
                val linkShirt1 = InventoryItem(
                    id = UUID.randomUUID(),
                    parentId = personalOutfitId,
                    name = "Starter Shirt Link 1",
                    assetType = ViewerSession.AT_LINK,
                    invType = 18,
                    description = "",
                    assetId = libShirtId,
                    flags = WearableType.SHIRT.code,
                )
                val linkShirt2 = InventoryItem(
                    id = UUID.randomUUID(),
                    parentId = personalOutfitId,
                    name = "Starter Shirt Link 2",
                    assetType = ViewerSession.AT_LINK,
                    invType = 18,
                    description = "",
                    assetId = libShirtId,
                    flags = WearableType.SHIRT.code,
                )
                val linkHat = InventoryItem(
                    id = UUID.randomUUID(),
                    parentId = personalOutfitId,
                    name = "Broken Hat Link",
                    assetType = ViewerSession.AT_LINK,
                    invType = 6,
                    description = "",
                    assetId = libHatId,
                )
                val linkWave = InventoryItem(
                    id = UUID.randomUUID(),
                    parentId = personalOutfitId,
                    name = "Starter Wave Link",
                    assetType = ViewerSession.AT_LINK,
                    invType = 20,
                    description = "",
                    assetId = libWaveId,
                )
                setInventory(
                    session,
                    session.inventory.value.copy(
                        folders = session.inventory.value.folders + (
                            personalOutfitId to InventoryFolder(personalOutfitId, myOutfitsId, "Mixed Outfit", 47, 1)
                            ),
                        items = mapOf(
                            cofId to emptyList(),
                            clothingId to emptyList(),
                            objectsId to emptyList(),
                            libOutfitId to listOf(libShirt, libHat, libWave),
                            personalOutfitId to listOf(linkShirt1, linkShirt2, linkHat, linkWave),
                        ),
                        loaded = setOf(rootId, cofId, clothingId, objectsId, myOutfitsId, libOutfitId, personalOutfitId),
                    ),
                )

                val skippedNotice = CompletableDeferred<ViewerNotice.Error>()
                val collector = launch(start = CoroutineStart.UNDISPATCHED) {
                    val err = session.notices.first { it is ViewerNotice.Error && it.text.contains("Skipped 1 item") } as ViewerNotice.Error
                    val _ = skippedNotice.complete(err)
                }

                val result = session.wearOutfitFolderResult(personalOutfitId, replace = true)
                val notice = withTimeout(5_000L) { skippedNotice.await() }
                collector.cancel()

                assertTrue("Expected partial Success, got $result", result is OutfitActionResult.Success)
                assertTrue(notice.text.contains("Mixed Outfit"))
                // Duplicate links to libShirt must result in only 1 copy request for libShirtId.
                assertEquals(1, ais.copiedItems.count { it.first == libShirtId.toString() })
                assertEquals(1, ais.copiedItems.count { it.first == libHatId.toString() })
                assertEquals(1, ais.copiedItems.count { it.first == libWaveId.toString() })
                assertEquals(listOf(copiedShirtId), session.wornWearables.value[WearableType.SHIRT]?.map { it.itemId })
                assertTrue(sim.rezzedAttachments.isEmpty())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun wearFolderOutfitItemsReleasesOutfitMutationMutexDuringLibraryCopy(): Unit = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val clothingId = UUID.randomUUID()
        val objectsId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val libRootId = UUID.randomUUID()
        val libOutfitId = UUID.randomUUID()
        val shoppingFolderId = UUID.randomUUID()
        val libShirtId = UUID.randomUUID()
        val copiedShirtId = UUID.randomUUID()
        val personalJacketId = UUID.randomUUID()

        val copyEntered = CompletableDeferred<Unit>()
        val releaseCopy = CompletableDeferred<Unit>()

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = connectSession(sim, scope, rootId, cofId, clothingId, objectsId, myOutfitsId, libRootId, libOutfitId)
            try {
                val ais = RecordingAis(
                    onCopyItem = { _, _, _ ->
                        val _ = copyEntered.complete(Unit)
                        releaseCopy.await()
                        copiedShirtId.toString()
                    },
                )
                injectRepository(session, ais)
                markWearablesSynced(session)

                val libShirt = InventoryItem(
                    id = libShirtId,
                    parentId = libOutfitId,
                    name = "Starter Shirt",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = UUID.randomUUID(),
                    flags = WearableType.SHIRT.code,
                    ownerId = libOwnerId,
                )
                val libShirtLink = InventoryItem(
                    id = UUID.randomUUID(),
                    parentId = shoppingFolderId,
                    name = "Starter Shirt Link",
                    assetType = ViewerSession.AT_LINK,
                    invType = 18,
                    description = "",
                    assetId = libShirtId,
                    flags = WearableType.SHIRT.code,
                )
                val personalJacket = InventoryItem(
                    id = personalJacketId,
                    parentId = clothingId,
                    name = "Personal Jacket",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = UUID.randomUUID(),
                    flags = WearableType.JACKET.code,
                    ownerId = sim.agent,
                )
                setInventory(
                    session,
                    session.inventory.value.copy(
                        folders = session.inventory.value.folders + (
                            shoppingFolderId to InventoryFolder(shoppingFolderId, rootId, "Shopping Box", -1, 1)
                            ),
                        items = mapOf(
                            cofId to emptyList(),
                            clothingId to listOf(personalJacket),
                            libOutfitId to listOf(libShirt),
                            shoppingFolderId to listOf(libShirtLink),
                        ),
                        loaded = setOf(rootId, cofId, clothingId, objectsId, myOutfitsId, libOutfitId, shoppingFolderId),
                    ),
                )

                val dispatched = session.wearFolderOutfitItems(shoppingFolderId)
                assertEquals(1, dispatched)
                withTimeout(5_000L) { copyEntered.await() }

                assertFalse(
                    "outfitMutationMutex should not be held while wearFolderOutfitItems copies library items",
                    session.isOutfitMutationBusy.value,
                )
                val personalResult = session.wearItemResult(personalJacket, replace = false)
                assertTrue("Expected personal wear to succeed while folder library copy is in flight, got $personalResult", personalResult is OutfitActionResult.Success)

                val _ = releaseCopy.complete(Unit)
                withTimeout(5_000L) {
                    session.wornWearables.first { worn ->
                        worn[WearableType.SHIRT]?.any { it.itemId == copiedShirtId } == true
                    }
                }
                assertEquals(listOf(personalJacketId), session.wornWearables.value[WearableType.JACKET]?.map { it.itemId })
                assertEquals(listOf(copiedShirtId), session.wornWearables.value[WearableType.SHIRT]?.map { it.itemId })
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }
}
