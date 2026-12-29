package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.MuteType
import app.linkpoint.core.model.NoticeAttachmentState
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.ImDialog
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.tools.Ics
import app.linkpoint.core.tools.PresenceConfig
import app.linkpoint.core.tools.PresenceStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketAddress
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * End-to-end wire & session tests for inventory offers, group invitations (with L$ fees),
 * lazy/bounded group chat sessions, group notices, and .ics calendar export.
 */
class GroupAndOffersTest {

    private class GroupTestSim : AutoCloseable {
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 150 }
        val agent: UUID = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val imsReceived = CopyOnWriteArrayList<Incoming.InstantMessage>()
        val movedItems = CopyOnWriteArrayList<Pair<UUID, UUID>>()
        val movedFolders = CopyOnWriteArrayList<Pair<UUID, UUID>>()
        val createdItemTxIds = CopyOnWriteArrayList<Pair<UUID, UUID>>()
        val groupNameRequests = CopyOnWriteArrayList<UUID>()
        val agentDataUpdateRequests = AtomicInteger(0)
        val moneyBalanceRequests = AtomicInteger(0)
        val knownGroupNames = java.util.concurrent.ConcurrentHashMap<UUID, String>()
        val udpFolderFetchRequests = CopyOnWriteArrayList<UUID>()
        val udpFolderReplies = java.util.concurrent.ConcurrentHashMap<UUID, Pair<List<InventoryFolder>, List<Triple<UUID, UUID, String>>>>()
        val activitySignal = TestSignal()

        @Volatile private var running = true

        @Volatile private var client: SocketAddress? = null
        private var seq = 0

        private val thread = Thread {
            val buf = ByteArray(4096)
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
                val pkt = PacketCodec.decode(buf, dp.length)
                if (pkt.reliable) send(Messages.packetAck(listOf(pkt.sequence)))
                when (pkt.messageId) {
                    Msg.CompleteAgentMovement -> {
                        send(
                            Outgoing(
                                Msg.AgentMovementComplete,
                                WireWriter()
                                    .uuid(agent)
                                    .uuid(UUID.randomUUID())
                                    .vec3(128f, 128f, 30f)
                                    .vec3(1f, 0f, 0f)
                                    .u64((1000L * 256 shl 32) or (1001L * 256))
                                    .u32(0)
                                    .u16(0)
                                    .toByteArray(),
                                true,
                            ),
                        )
                        send(
                            Outgoing(
                                Msg.RegionHandshake,
                                WireWriter()
                                    .u32(0)
                                    .u8(13)
                                    .str1("Group Region")
                                    .uuid(UUID.randomUUID())
                                    .bool(false)
                                    .f32(20f)
                                    .toByteArray(),
                                true,
                            ),
                        )
                    }

                    Msg.ImprovedInstantMessage -> {
                        val parsed = Messages.parse(Msg.ImprovedInstantMessage, pkt.body)
                        if (parsed is Incoming.InstantMessage) imsReceived += parsed
                    }

                    Msg.MoveInventoryItem -> {
                        val r = WireReader(pkt.body)
                        r.uuid()
                        r.uuid()
                        r.bool()
                        val count = r.u8()
                        repeat(count) {
                            val itemId = r.uuid()
                            val destFolder = r.uuid()
                            r.str1()
                            movedItems += itemId to destFolder
                        }
                    }

                    Msg.MoveInventoryFolder -> {
                        val r = WireReader(pkt.body)
                        r.uuid()
                        r.uuid()
                        r.bool()
                        val count = r.u8()
                        repeat(count) {
                            val folderId = r.uuid()
                            val destParent = r.uuid()
                            movedFolders += folderId to destParent
                        }
                    }

                    Msg.CreateInventoryItem -> {
                        val r = WireReader(pkt.body)
                        r.uuid()
                        r.uuid() // AgentID, SessionID
                        r.u32() // CallbackID
                        val folderId = r.uuid()
                        val txId = r.uuid()
                        createdItemTxIds += folderId to txId
                    }

                    Msg.FetchInventoryDescendents -> {
                        val r = WireReader(pkt.body)
                        r.uuid() // AgentID
                        r.uuid() // SessionID
                        val folderId = r.uuid()
                        udpFolderFetchRequests += folderId
                        udpFolderReplies[folderId]?.let { (folders, items) ->
                            injectInventoryDescendents(
                                folderId = folderId,
                                folders = folders,
                                items = items,
                            )
                        }
                    }

                    Msg.UUIDGroupNameRequest -> {
                        val r = WireReader(pkt.body)
                        val count = r.u8()
                        val asked = List(count) { r.uuid() }
                        groupNameRequests.addAll(asked)
                        val resolved = asked.mapNotNull { id -> knownGroupNames[id]?.let { id to it } }
                        if (resolved.isNotEmpty()) {
                            val w = WireWriter().u8(resolved.size)
                            resolved.forEach { (id, name) -> w.uuid(id).str1(name) }
                            send(Outgoing(Msg.UUIDGroupNameReply, w.toByteArray(), true))
                        }
                    }

                    Msg.AgentDataUpdateRequest -> {
                        agentDataUpdateRequests.incrementAndGet()
                    }

                    Msg.MoneyBalanceRequest -> {
                        moneyBalanceRequests.incrementAndGet()
                    }

                    Msg.LogoutRequest -> {
                        send(
                            Outgoing(
                                Msg.LogoutReply,
                                WireWriter().uuid(agent).uuid(UUID.randomUUID()).u8(1).uuid(UUID(0, 0)).toByteArray(),
                                true,
                            ),
                        )
                    }
                }
                activitySignal.signal()
            }
        }.apply {
            isDaemon = true
            start()
        }

        fun send(msg: Outgoing) {
            val dest = client ?: return
            val encoded = PacketCodec.encode(++seq, if (msg.reliable) PacketFlags.RELIABLE else 0, msg.id, msg.body)
            val _ = runCatching { socket.send(DatagramPacket(encoded, encoded.size, dest)) }
        }

        fun injectIm(
            fromId: UUID,
            fromName: String,
            dialog: Int,
            sessionId: UUID,
            message: String,
            binaryBucket: ByteArray = ByteArray(0),
            fromGroup: Boolean = false,
            timestampSec: Long = 1_765_000_000L,
            offline: Int = 0,
        ) {
            val body = WireWriter()
                .uuid(fromId)
                .uuid(UUID(0, 0))
                .bool(fromGroup)
                .uuid(agent)
                .u32(0)
                .uuid(UUID(0, 0))
                .vec3(0f, 0f, 0f)
                .u8(offline)
                .u8(dialog)
                .uuid(sessionId)
                .u32(timestampSec)
                .str1(fromName)
                .str2(message)
                .bin2(binaryBucket)
                .u32(0)
                .toByteArray()
            send(Outgoing(Msg.ImprovedInstantMessage, body, true))
        }

        fun injectBulkUpdateInventory(
            folders: List<InventoryFolder> = emptyList(),
            items: List<Triple<UUID, UUID, String>> = emptyList(),
            assetType: Int = 6,
            targetAgent: UUID = agent,
            transactionId: UUID = UUID.randomUUID(),
        ) {
            val w = WireWriter()
                .uuid(targetAgent)
                .uuid(transactionId)
                .u8(folders.size)
            for (folder in folders) {
                w.uuid(folder.id)
                    .uuid(folder.parentId ?: Messages.NULL_UUID)
                    .u8(folder.typeDefault and 0xFF)
                    .str1(folder.name)
            }
            w.u8(items.size)
            for ((itemId, parentFolderId, name) in items) {
                w.uuid(itemId)
                    .u32(0L) // CallbackID precedes FolderID in BulkUpdateInventory.ItemData
                    .uuid(parentFolderId)
                    .uuid(UUID.randomUUID()) // CreatorID
                    .uuid(targetAgent) // OwnerID
                    .uuid(Messages.NULL_UUID) // GroupID
                    .u32(0x7FFFFFFFL).u32(0x7FFFFFFFL).u32(0L).u32(0L).u32(0x7FFFFFFFL)
                    .bool(false)
                    .uuid(UUID.randomUUID()) // AssetID
                    .u8(assetType and 0xFF)
                    .u8(assetType and 0xFF)
                    .u32(0L)
                    .u8(0)
                    .s32(0)
                    .str1(name)
                    .str1("")
                    .s32(1_765_000_000)
                    .u32(0x12345678L)
            }
            send(Outgoing(Msg.BulkUpdateInventory, w.toByteArray(), true))
        }

        fun injectUpdateCreateInventoryItem(
            itemId: UUID,
            parentFolderId: UUID,
            name: String,
            assetType: Int = 6,
            targetAgent: UUID = agent,
            transactionId: UUID = UUID.randomUUID(),
        ) {
            val body = WireWriter()
                .uuid(targetAgent)
                .bool(true)
                .uuid(transactionId)
                .u8(1)
                .uuid(itemId)
                .uuid(parentFolderId)
                .u32(0L) // CallbackID follows FolderID in UpdateCreateInventoryItem
                .uuid(UUID.randomUUID()) // CreatorID
                .uuid(targetAgent) // OwnerID
                .uuid(Messages.NULL_UUID) // GroupID
                .u32(0x7FFFFFFFL).u32(0x7FFFFFFFL).u32(0L).u32(0L).u32(0x7FFFFFFFL)
                .bool(false)
                .uuid(UUID.randomUUID()) // AssetID
                .u8(assetType and 0xFF)
                .u8(assetType and 0xFF)
                .u32(0L)
                .u8(0)
                .s32(0)
                .str1(name)
                .str1("")
                .s32(1_765_000_000)
                .u32(0x12345678L)
                .toByteArray()
            send(Outgoing(Msg.UpdateCreateInventoryItem, body, true))
        }

        fun injectInventoryDescendents(
            folderId: UUID,
            folders: List<InventoryFolder> = emptyList(),
            items: List<Triple<UUID, UUID, String>> = emptyList(),
            assetType: Int = 6,
            ownerId: UUID = agent,
        ) {
            val w = WireWriter()
                .uuid(folderId)
                .uuid(ownerId)
                .s32(1)
                .s32(folders.size + items.size)
                .u8(folders.size)
            for (folder in folders) {
                w.uuid(folder.id)
                    .uuid(folder.parentId ?: folderId)
                    .u8(folder.typeDefault and 0xFF)
                    .str1(folder.name)
            }
            w.u8(items.size)
            for ((itemId, parentFolderId, name) in items) {
                w.uuid(itemId)
                    .uuid(parentFolderId)
                    .uuid(UUID.randomUUID()) // CreatorID
                    .uuid(ownerId) // OwnerID
                    .uuid(Messages.NULL_UUID) // GroupID
                    .u32(0x7FFFFFFFL).u32(0x7FFFFFFFL).u32(0L).u32(0L).u32(0x7FFFFFFFL)
                    .bool(false)
                    .uuid(UUID.randomUUID()) // AssetID
                    .u8(assetType and 0xFF)
                    .u8(assetType and 0xFF)
                    .u32(0L)
                    .u8(0)
                    .s32(0)
                    .str1(name)
                    .str1("")
                    .s32(1_765_000_000)
                    .u32(0x12345678L)
            }
            send(Outgoing(Msg.InventoryDescendents, w.toByteArray(), true))
        }

        override fun close() {
            running = false
            val _ = runCatching { socket.close() }
        }
    }

    private val invRoot = UUID.fromString("e0e0e0e0-0000-4000-8000-000000000000")
    private val landmarksFolder = UUID.fromString("e0e0e0e0-0000-4000-8000-000000000003")
    private val objectsFolder = UUID.fromString("e0e0e0e0-0000-4000-8000-000000000006")
    private val notecardsFolder = UUID.fromString("e0e0e0e0-0000-4000-8000-000000000007")
    private val trashFolder = UUID.fromString("e0e0e0e0-0000-4000-8000-000000000014")
    private val customUserFolder = UUID.fromString("e0e0e0e0-0000-4000-8000-000000000099")

    private fun defaultSkeleton() = listOf(
        InventoryFolder(invRoot, UUID(0, 0), "My Inventory", 8, 1),
        InventoryFolder(landmarksFolder, invRoot, "Landmarks", 3, 1),
        InventoryFolder(objectsFolder, invRoot, "Objects", 6, 1),
        InventoryFolder(notecardsFolder, invRoot, "Notecards", 7, 1),
        InventoryFolder(trashFolder, invRoot, "Trash", 14, 1),
        InventoryFolder(customUserFolder, invRoot, "Gift Box Folder", -1, 1),
    )

    private fun login(
        sim: GroupTestSim,
        seedCap: String = "",
        inventoryRootId: UUID? = invRoot,
        inventorySkeleton: List<InventoryFolder> = defaultSkeleton(),
        libraryRootId: UUID? = null,
        libraryOwnerId: UUID? = null,
        librarySkeleton: List<InventoryFolder> = emptyList(),
    ) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 777,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = seedCap,
        firstName = "Tester",
        lastName = "Resident",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = inventoryRootId?.toString(),
        inventorySkeleton = inventorySkeleton,
        libraryRootId = libraryRootId?.toString(),
        libraryOwnerId = libraryOwnerId?.toString(),
        librarySkeleton = librarySkeleton,
        mfaHash = null,
        raw = emptyMap(),
    )

    private val noHttp = object : Http {
        override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
        override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
    }

    @Test
    fun avatarInventoryOfferSurfacesInBannerAndSendsAcceptOrSafeTrashDecline() = runBlocking {
        GroupTestSim().use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))

            val giver = UUID.randomUUID()
            val offer1Id = UUID.randomUUID()
            val offeredItemId = UUID.randomUUID()
            sim.injectIm(
                fromId = giver,
                fromName = "Creator Friend",
                dialog = ImDialog.INVENTORY_OFFERED,
                sessionId = offer1Id,
                message = "Cyberpunk Jacket",
                binaryBucket = Messages.encodeInventoryOfferBucket(assetType = 6, objectId = offeredItemId),
            )

            val offer1 =
                s.offers.awaitStateValue(what = "avatar inventory offer") { list ->
                    list.filterIsInstance<PendingOffer.InventoryOffer>().firstOrNull()
                }
            assertFalse(offer1.isTaskOffer)
            assertEquals("Creator Friend", offer1.fromName)
            assertEquals("Cyberpunk Jacket", offer1.text)
            assertEquals("Object", offer1.assetTypeLabel)
            assertEquals(offeredItemId, offer1.objectId)

            s.acceptOffer(offer1)
            val acceptMsg =
                sim.activitySignal.awaitValue(what = "INVENTORY_ACCEPTED IM") {
                    sim.imsReceived.firstOrNull { it.sessionId == offer1Id }
                }
            assertEquals(ImDialog.INVENTORY_ACCEPTED, acceptMsg.dialog)
            assertEquals(giver, acceptMsg.toAgentId)
            assertArrayEquals(
                "Avatar accept binaryBucket must carry Objects folder UUID",
                Messages.uuidBytes(objectsFolder),
                acceptMsg.binaryBucket,
            )
            assertTrue(s.offers.value.none { it.id == offer1Id })

            // Decline a simulator-delivered item offer -> sends IM_INVENTORY_DECLINED (6) and moves item to Trash.
            val offer2Id = UUID.randomUUID()
            val unwantedItem = UUID.randomUUID()
            sim.injectBulkUpdateInventory(
                items = listOf(Triple(unwantedItem, notecardsFolder, "Promo Flyer")),
                assetType = 7,
            )
            val _ = s.inventory.awaitStateValue(what = "unwantedItem in inventory") { it.findItem(unwantedItem) }
            sim.injectIm(
                fromId = giver,
                fromName = "Creator Friend",
                dialog = ImDialog.INVENTORY_OFFERED,
                sessionId = offer2Id,
                message = "Promo Flyer",
                binaryBucket = Messages.encodeInventoryOfferBucket(assetType = 7, objectId = unwantedItem),
            )
            val offer2 =
                s.offers.awaitStateValue(what = "offer2") { list ->
                    list.filterIsInstance<PendingOffer.InventoryOffer>().firstOrNull { it.id == offer2Id }
                }
            s.declineOffer(offer2)

            val declineMsg =
                sim.activitySignal.awaitValue(what = "offer2 decline IM") {
                    sim.imsReceived.firstOrNull { it.sessionId == offer2Id }
                }
            assertEquals(ImDialog.INVENTORY_DECLINED, declineMsg.dialog)
            assertEquals(giver, declineMsg.toAgentId)
            val movedItem =
                sim.activitySignal.awaitValue(what = "unwantedItem moved to trash") {
                    sim.movedItems.firstOrNull { it.first == unwantedItem }
                }
            assertEquals(trashFolder, movedItem.second)

            // Decline a simulator-delivered non-system folder offer (typeDefault = -1) -> moves delivered folder to Trash.
            val offer3Id = UUID.randomUUID()
            val deliveredGiftFolder = UUID.randomUUID()
            sim.injectBulkUpdateInventory(
                folders = listOf(InventoryFolder(deliveredGiftFolder, invRoot, "Gift Box Folder", -1, 1)),
            )
            val _ = s.inventory.awaitStateValue(what = "deliveredGiftFolder in inventory") { it.folders[deliveredGiftFolder] }
            sim.injectIm(
                fromId = giver,
                fromName = "Creator Friend",
                dialog = ImDialog.INVENTORY_OFFERED,
                sessionId = offer3Id,
                message = "Gift Box Folder",
                binaryBucket = Messages.encodeInventoryOfferBucket(assetType = 8, objectId = deliveredGiftFolder),
            )
            val offer3 =
                s.offers.awaitStateValue(what = "offer3") { list ->
                    list.filterIsInstance<PendingOffer.InventoryOffer>().firstOrNull { it.id == offer3Id }
                }
            s.declineOffer(offer3)
            val movedFolder =
                sim.activitySignal.awaitValue(what = "deliveredGiftFolder moved to trash") {
                    sim.movedFolders.firstOrNull { it.first == deliveredGiftFolder }
                }
            assertEquals(trashFolder, movedFolder.second)

            // Guardrail: declining an offer referencing a system folder (typeDefault >= 0) or rootId NEVER moves or mutates it.
            val badOfferSysId = UUID.randomUUID()
            sim.injectIm(
                fromId = giver,
                fromName = "Spoofed Sender",
                dialog = ImDialog.INVENTORY_OFFERED,
                sessionId = badOfferSysId,
                message = "Objects",
                binaryBucket = Messages.encodeInventoryOfferBucket(assetType = 8, objectId = objectsFolder),
            )
            val badOfferSys =
                s.offers.awaitStateValue(what = "badOfferSys") { list ->
                    list.filterIsInstance<PendingOffer.InventoryOffer>().firstOrNull { it.id == badOfferSysId }
                }
            s.declineOffer(badOfferSys)
            val _ =
                sim.activitySignal.awaitValue(what = "badOfferSys decline IM") {
                    sim.imsReceived.firstOrNull { it.sessionId == badOfferSysId && it.dialog == ImDialog.INVENTORY_DECLINED }
                }
            delay(150)
            assertTrue("System folder must never be moved to Trash", sim.movedFolders.none { it.first == objectsFolder || it.first == invRoot })
            assertTrue("System folder must never be moved as item", sim.movedItems.none { it.first == objectsFolder || it.first == invRoot })
            val preservedObjects = s.inventory.value.folders[objectsFolder]
            assertNotNull(preservedObjects)
            assertEquals(6, preservedObjects!!.typeDefault)
            assertEquals(invRoot, preservedObjects.parentId)

            s.logout()
            sc.cancel()
        }
    }

    @Test
    fun spoofedInventoryOfferCannotTrashPreExistingFoldersOrItems() = runBlocking {
        GroupTestSim().use { sim ->
            val userExistingItem = UUID.fromString("e0e0e0e0-0000-4000-8000-000000000123")
            val aisMovedItems = CopyOnWriteArrayList<Pair<String, String>>()
            val capHttp = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = request("GET", url, null, null, headers, timeoutMs)

                override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = request("POST", url, body, contentType, headers, timeoutMs)

                override suspend fun request(
                    method: String,
                    url: String,
                    body: ByteArray?,
                    contentType: String?,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = when {
                    url == "http://127.0.0.1/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "FetchInventoryDescendents2" to "http://127.0.0.1/fetch",
                                "InventoryAPIv3" to "http://127.0.0.1/ais",
                            ),
                        ).toByteArray(),
                    )

                    url == "http://127.0.0.1/fetch" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "folders" to listOf(
                                    mapOf(
                                        "folder_id" to customUserFolder,
                                        "categories" to emptyList<Any>(),
                                        "items" to listOf(
                                            mapOf(
                                                "item_id" to userExistingItem,
                                                "parent_id" to customUserFolder,
                                                "name" to "Precious Attachment",
                                                "desc" to "",
                                                "type" to 6,
                                                "inv_type" to 6,
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ).toByteArray(),
                    )

                    url.startsWith("http://127.0.0.1/ais/item/") && method == "PATCH" -> {
                        val itemId = url.substringAfter("/ais/item/")
                        val parentId = body?.let { bytes ->
                            runCatching { Llsd.parseXml(bytes).asLlsdMap()?.get("parent_id")?.toString() }.getOrNull()
                                ?: Regex("\"parent_id\"\\s*:\\s*\"([^\"]+)\"").find(bytes.toString(Charsets.UTF_8))?.groupValues?.get(1)
                        }.orEmpty()
                        aisMovedItems += itemId to parentId
                        HttpResponse(200, "{}".toByteArray())
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(capHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            session.connect(login(sim, seedCap = "http://127.0.0.1/seed"))
            val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }
            session.fetchInventoryFolder(customUserFolder)
            assertNotNull(session.inventory.value.findItem(userExistingItem))

            val foreignSender = UUID.randomUUID()
            val spoofFolderOfferId = UUID.randomUUID()
            val spoofItemOfferId = UUID.randomUUID()

            sim.injectIm(
                fromId = foreignSender,
                fromName = "Foreign Peer",
                dialog = ImDialog.INVENTORY_OFFERED,
                sessionId = spoofFolderOfferId,
                message = "INERT_FOLDER_OFFER",
                binaryBucket = Messages.encodeInventoryOfferBucket(assetType = 8, objectId = customUserFolder),
            )
            sim.injectIm(
                fromId = foreignSender,
                fromName = "Foreign Peer",
                dialog = ImDialog.INVENTORY_OFFERED,
                sessionId = spoofItemOfferId,
                message = "INERT_ITEM_OFFER",
                binaryBucket = Messages.encodeInventoryOfferBucket(assetType = 6, objectId = userExistingItem),
            )

            val folderOffer =
                session.offers.awaitStateValue(what = "spoofFolderOffer") { list ->
                    list.filterIsInstance<PendingOffer.InventoryOffer>().firstOrNull { it.id == spoofFolderOfferId }
                }
            val itemOffer =
                session.offers.awaitStateValue(what = "spoofItemOffer") { list ->
                    list.filterIsInstance<PendingOffer.InventoryOffer>().firstOrNull { it.id == spoofItemOfferId }
                }

            session.declineOffer(folderOffer)
            session.declineOffer(itemOffer)

            val _ =
                sim.activitySignal.awaitValue(what = "spoofFolderOffer decline IM") {
                    sim.imsReceived.firstOrNull { it.sessionId == spoofFolderOfferId && it.dialog == ImDialog.INVENTORY_DECLINED }
                }
            val _ =
                sim.activitySignal.awaitValue(what = "spoofItemOffer decline IM") {
                    sim.imsReceived.firstOrNull { it.sessionId == spoofItemOfferId && it.dialog == ImDialog.INVENTORY_DECLINED }
                }
            assertTrue("Declined spoofed offers must still dismiss from banner", session.offers.value.isEmpty())

            delay(150)
            val folderMovedUdp = sim.movedFolders.any { it.first == customUserFolder && it.second == trashFolder }
            val itemMovedAis = aisMovedItems.any {
                it.first == userExistingItem.toString() && it.second == trashFolder.toString()
            }
            val itemMovedUdp = sim.movedItems.any { it.first == userExistingItem && it.second == trashFolder }
            assertFalse("Pre-existing custom folder must never be moved to Trash by a spoofed offer", folderMovedUdp)
            assertFalse("Pre-existing user item must never be moved to Trash over AIS by a spoofed offer", itemMovedAis)
            assertFalse("Pre-existing user item must never be moved to Trash over UDP by a spoofed offer", itemMovedUdp)
            assertEquals(invRoot, session.inventory.value.folders[customUserFolder]?.parentId)
            assertEquals(customUserFolder, session.inventory.value.findItem(userExistingItem)?.parentId)

            session.logout()
            sc.cancel()
        }
    }

    @Test
    fun reorderedDeliveryAcceptedOfferAndLocalCreateProvenanceGuardrails() = runBlocking {
        GroupTestSim().use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            session.connect(login(sim))

            val sender = UUID.randomUUID()

            // 1. Packet reordering: ImprovedInstantMessage arrives BEFORE BulkUpdateInventory.
            val reorderedOfferId = UUID.randomUUID()
            val reorderedItemId = UUID.randomUUID()
            sim.injectIm(
                fromId = sender,
                fromName = "Giver",
                dialog = ImDialog.INVENTORY_OFFERED,
                sessionId = reorderedOfferId,
                message = "Reordered Gift",
                binaryBucket = Messages.encodeInventoryOfferBucket(assetType = 6, objectId = reorderedItemId),
            )
            val reorderedOffer =
                session.offers.awaitStateValue(what = "reorderedOffer") { list ->
                    list.filterIsInstance<PendingOffer.InventoryOffer>().firstOrNull { it.id == reorderedOfferId }
                }
            sim.injectBulkUpdateInventory(
                items = listOf(Triple(reorderedItemId, objectsFolder, "Reordered Gift")),
                assetType = 6,
            )
            val _ = session.inventory.awaitStateValue(what = "reorderedItemId") { it.findItem(reorderedItemId) }
            session.declineOffer(reorderedOffer)
            val reorderedMoved =
                sim.activitySignal.awaitValue(what = "reorderedItemId moved") {
                    sim.movedItems.firstOrNull { it.first == reorderedItemId }
                }
            assertEquals(trashFolder, reorderedMoved.second)

            // 2. Accepting a delivered gift removes it from the incoming set so a later spoofed offer cannot trash it.
            val acceptedOfferId = UUID.randomUUID()
            val acceptedItemId = UUID.randomUUID()
            sim.injectUpdateCreateInventoryItem(
                itemId = acceptedItemId,
                parentFolderId = objectsFolder,
                name = "Accepted Gift",
                assetType = 6,
            )
            val _ = session.inventory.awaitStateValue(what = "acceptedItemId") { it.findItem(acceptedItemId) }
            sim.injectIm(
                fromId = sender,
                fromName = "Giver",
                dialog = ImDialog.INVENTORY_OFFERED,
                sessionId = acceptedOfferId,
                message = "Accepted Gift",
                binaryBucket = Messages.encodeInventoryOfferBucket(assetType = 6, objectId = acceptedItemId),
            )
            val acceptedOffer =
                session.offers.awaitStateValue(what = "acceptedOffer") { list ->
                    list.filterIsInstance<PendingOffer.InventoryOffer>().firstOrNull { it.id == acceptedOfferId }
                }
            session.acceptOffer(acceptedOffer)
            val _ =
                sim.activitySignal.awaitValue(what = "acceptedOffer accept IM") {
                    sim.imsReceived.firstOrNull { it.sessionId == acceptedOfferId && it.dialog == ImDialog.INVENTORY_ACCEPTED }
                }

            val replaySpoofId = UUID.randomUUID()
            sim.injectIm(
                fromId = UUID.randomUUID(),
                fromName = "Attacker",
                dialog = ImDialog.INVENTORY_OFFERED,
                sessionId = replaySpoofId,
                message = "Replay Accepted Gift",
                binaryBucket = Messages.encodeInventoryOfferBucket(assetType = 6, objectId = acceptedItemId),
            )
            val replayOffer =
                session.offers.awaitStateValue(what = "replayOffer") { list ->
                    list.filterIsInstance<PendingOffer.InventoryOffer>().firstOrNull { it.id == replaySpoofId }
                }
            session.declineOffer(replayOffer)
            val _ =
                sim.activitySignal.awaitValue(what = "replayOffer decline IM") {
                    sim.imsReceived.firstOrNull { it.sessionId == replaySpoofId && it.dialog == ImDialog.INVENTORY_DECLINED }
                }
            delay(150)
            assertTrue("Accepted gift must never be trashed by a later spoofed offer", sim.movedItems.none { it.first == acceptedItemId })

            // 3. Solicited local create (CreateInventoryItem -> UpdateCreateInventoryItem with matching txId)
            //    is treated as known local inventory, not an unsolicited incoming offer.
            val _ = session.region.awaitStateValue(what = "region") { it }
            val landmarkTxId = session.createLandmarkHere("My Home")
            assertNotNull(landmarkTxId)
            val _ =
                sim.activitySignal.awaitValue(what = "landmark CreateInventoryItem") {
                    sim.createdItemTxIds.firstOrNull { it.second == landmarkTxId }
                }
            val serverLandmarkId = UUID.randomUUID()
            sim.injectUpdateCreateInventoryItem(
                itemId = serverLandmarkId,
                parentFolderId = landmarksFolder,
                name = "My Home",
                assetType = 3,
                transactionId = landmarkTxId!!,
            )
            val _ = session.inventory.awaitStateValue(what = "serverLandmarkId") { it.findItem(serverLandmarkId) }

            val spoofLocalCreateId = UUID.randomUUID()
            sim.injectIm(
                fromId = UUID.randomUUID(),
                fromName = "Attacker",
                dialog = ImDialog.INVENTORY_OFFERED,
                sessionId = spoofLocalCreateId,
                message = "Spoofed Landmark",
                binaryBucket = Messages.encodeInventoryOfferBucket(assetType = 3, objectId = serverLandmarkId),
            )
            val spoofLocalOffer =
                session.offers.awaitStateValue(what = "spoofLocalOffer") { list ->
                    list.filterIsInstance<PendingOffer.InventoryOffer>().firstOrNull { it.id == spoofLocalCreateId }
                }
            session.declineOffer(spoofLocalOffer)
            val _ =
                sim.activitySignal.awaitValue(what = "spoofLocalOffer decline IM") {
                    sim.imsReceived.firstOrNull { it.sessionId == spoofLocalCreateId && it.dialog == ImDialog.INVENTORY_DECLINED }
                }
            delay(150)
            assertTrue("Locally created item must never be trashed by a spoofed offer", sim.movedItems.none { it.first == serverLandmarkId })

            session.logout()
            sc.cancel()
        }
    }

    @Test
    fun scriptedTaskInventoryOfferSendsDialog10WithDestinationFolderOrDialog11OnDecline() = runBlocking {
        GroupTestSim().use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))

            val vendorPrim = UUID.randomUUID()
            val txAccept = UUID.randomUUID()
            sim.injectIm(
                fromId = vendorPrim,
                fromName = "Vendor Kiosk",
                dialog = ImDialog.TASK_INVENTORY_OFFERED,
                sessionId = txAccept,
                message = "Store Manual",
                binaryBucket = byteArrayOf(7), // Notecard asset type
            )

            val taskOffer =
                s.offers.awaitStateValue(what = "taskOffer") { list ->
                    list.filterIsInstance<PendingOffer.InventoryOffer>().firstOrNull { it.id == txAccept }
                }
            assertTrue(taskOffer.isTaskOffer)
            assertEquals("Notecard", taskOffer.assetTypeLabel)

            s.acceptOffer(taskOffer)
            val accepted =
                sim.activitySignal.awaitValue(what = "taskOffer accept IM") {
                    sim.imsReceived.firstOrNull { it.sessionId == txAccept }
                }
            assertEquals(ImDialog.TASK_INVENTORY_ACCEPTED, accepted.dialog)
            assertEquals(vendorPrim, accepted.toAgentId)
            assertArrayEquals("Task accept binaryBucket must carry Notecards folder UUID", Messages.uuidBytes(notecardsFolder), accepted.binaryBucket)

            val txDecline = UUID.randomUUID()
            sim.injectIm(
                fromId = vendorPrim,
                fromName = "Vendor Kiosk",
                dialog = ImDialog.TASK_INVENTORY_OFFERED,
                sessionId = txDecline,
                message = "Spam Landmark",
                binaryBucket = byteArrayOf(3),
            )
            val taskOffer2 =
                s.offers.awaitStateValue(what = "taskOffer2") { list ->
                    list.filterIsInstance<PendingOffer.InventoryOffer>().firstOrNull { it.id == txDecline }
                }
            s.declineOffer(taskOffer2)
            val declined =
                sim.activitySignal.awaitValue(what = "taskOffer2 decline IM") {
                    sim.imsReceived.firstOrNull { it.sessionId == txDecline }
                }
            assertEquals(ImDialog.TASK_INVENTORY_DECLINED, declined.dialog)
            assertEquals(vendorPrim, declined.toAgentId)
            assertTrue(sim.movedItems.isEmpty())

            s.logout()
            sc.cancel()
        }
    }

    @Test
    fun groupInvitationDecodesEnrollmentFeeResolvesGroupNameAndUpdatesGroupsOnAccept() = runBlocking {
        GroupTestSim().use { sim ->
            val paidGroupId = UUID.randomUUID()
            val freeGroupId = UUID.randomUUID()
            val roleId = UUID.randomUUID()
            sim.knownGroupNames[paidGroupId] = "Mainland Architects"

            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))
            val initialBalanceReqs = sim.moneyBalanceRequests.get()

            val inviteTx1 = UUID.randomUUID()
            sim.injectIm(
                fromId = paidGroupId,
                fromName = "Founder Resident",
                dialog = ImDialog.GROUP_INVITATION,
                sessionId = inviteTx1,
                message = "Join our build guild! Membership fee is L$250.",
                binaryBucket = Messages.encodeGroupInvitationBucket(membershipFee = 250, roleId = roleId, useOfflineCap = false),
                fromGroup = true,
            )

            // UUIDGroupNameRequest resolves "Mainland Architects" onto the pending invitation card.
            val invite1 =
                s.offers.awaitStateValue(what = "invite1 resolved") { list ->
                    list.filterIsInstance<PendingOffer.GroupInvitation>()
                        .firstOrNull { it.id == inviteTx1 && it.groupName == "Mainland Architects" }
                }
            assertEquals("Founder Resident", invite1.fromName)
            assertEquals(250, invite1.membershipFee)
            assertEquals(roleId, invite1.roleId)

            s.acceptOffer(invite1)
            val acceptIm =
                sim.activitySignal.awaitValue(what = "invite1 accept IM") {
                    sim.imsReceived.firstOrNull { it.sessionId == inviteTx1 }
                }
            assertEquals(ImDialog.GROUP_INVITATION_ACCEPT, acceptIm.dialog)
            assertEquals(paidGroupId, acceptIm.toAgentId)
            val _ =
                sim.activitySignal.awaitValue(what = "AgentDataUpdateRequest") {
                    sim.agentDataUpdateRequests.get().takeIf { it >= 1 }
                }
            val _ =
                sim.activitySignal.awaitValue(what = "MoneyBalanceRequest") {
                    sim.moneyBalanceRequests.get().takeIf { it > initialBalanceReqs }
                }
            val joined = s.groups.value.firstOrNull { it.id == paidGroupId }
            assertNotNull("Accepted group must appear in resident group list", joined)
            assertEquals("Mainland Architects", joined!!.name)

            // Declining a free group invite sends dialog = 36 and does not add the group.
            val inviteTx2 = UUID.randomUUID()
            sim.injectIm(
                fromId = freeGroupId,
                fromName = "Host Resident",
                dialog = ImDialog.GROUP_INVITATION,
                sessionId = inviteTx2,
                message = "Host Resident has invited you to join a group:\nOpen Sandbox Crew\nThere is no cost to join.",
                binaryBucket = Messages.encodeGroupInvitationBucket(membershipFee = 0),
                fromGroup = true,
            )
            val invite2 =
                s.offers.awaitStateValue(what = "invite2") { list ->
                    list.filterIsInstance<PendingOffer.GroupInvitation>().firstOrNull { it.id == inviteTx2 }
                }
            assertEquals("Open Sandbox Crew", invite2.groupName)
            assertEquals(0, invite2.membershipFee)

            s.declineOffer(invite2)
            val declineIm =
                sim.activitySignal.awaitValue(what = "invite2 decline IM") {
                    sim.imsReceived.firstOrNull { it.sessionId == inviteTx2 }
                }
            assertEquals(ImDialog.GROUP_INVITATION_DECLINE, declineIm.dialog)
            assertEquals(freeGroupId, declineIm.toAgentId)
            assertFalse(s.groups.value.any { it.id == freeGroupId })

            s.logout()
            sc.cancel()
        }
    }

    @Test
    fun groupChatJoinsLazilyIsolatesMessagesFromDirectImAndEnforcesSessionCap() = runBlocking {
        GroupTestSim().use { sim ->
            val groupA = UUID.randomUUID()
            val groupB = UUID.randomUUID()
            val chatCapCalls = CopyOnWriteArrayList<Pair<String, UUID>>()
            val chatCapSignal = TestSignal()
            val eq = ScriptedEventQueue()
            eq.enqueue(
                mapOf(
                    "message" to "AgentGroupDataUpdate",
                    "body" to mapOf(
                        "GroupData" to listOf(
                            mapOf("GroupID" to groupA, "GroupName" to "Builders Guild", "AcceptNotices" to true),
                            mapOf("GroupID" to groupB, "GroupName" to "Sailors Club", "AcceptNotices" to true),
                        ),
                    ),
                ),
            )

            val capHttp = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
                override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when {
                    url.endsWith("/seed") -> {
                        val caps = mapOf(
                            "EventQueueGet" to "http://127.0.0.1/eq",
                            "ChatSessionRequest" to "http://127.0.0.1/chat-session",
                        )
                        HttpResponse(200, Llsd.toXml(caps).toByteArray())
                    }

                    url.endsWith("/chat-session") -> {
                        val req = Llsd.parseXml(body).asLlsdMap().orEmpty()
                        val method = req["method"]?.toString().orEmpty()
                        val sid = req["session-id"] as? UUID ?: UUID(0, 0)
                        chatCapCalls += method to sid
                        chatCapSignal.signal()
                        HttpResponse(200, Llsd.toXml(mapOf("ok" to true)).toByteArray())
                    }

                    url.endsWith("/eq") -> eq.pollResponse()

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s = ViewerSession(capHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim, seedCap = "http://127.0.0.1/seed"))

            val _ = s.groups.awaitStateValue(what = "2 groups") { it.takeIf { list -> list.size == 2 } }
            delay(150)
            // Guardrail: zero group sessions started automatically at login.
            assertTrue("Groups must not auto-join at login", s.activeGroupSessions.value.isEmpty())
            assertTrue(chatCapCalls.isEmpty())

            // Start groupA lazily when opened -> uses ChatSessionRequest capability.
            s.startGroupSession(groupA)
            assertTrue(groupA in s.activeGroupSessions.value)
            val capStart =
                chatCapSignal.awaitValue(what = "start session cap call") {
                    chatCapCalls.firstOrNull { it.first == "start session" && it.second == groupA }
                }
            assertEquals(groupA, capStart.second)

            // Live incoming group message (dialog = 17) lands in groupChat[groupA], NEVER in 1-to-1 s.chat.
            val speaker = UUID.randomUUID()
            sim.injectIm(
                fromId = speaker,
                fromName = "Builder Bob",
                dialog = ImDialog.SESSION_SEND,
                sessionId = groupA,
                message = "Anyone have spare sculpt maps?",
                fromGroup = true,
            )
            val receivedLine = s.groupChat.awaitStateValue(what = "received group chat line") { it[groupA]?.firstOrNull() }
            assertEquals("Builder Bob", receivedLine.fromName)
            assertEquals("Anyone have spare sculpt maps?", receivedLine.text)
            assertFalse(receivedLine.outgoing)
            assertTrue("Group messages must stay out of 1-to-1 IM list", s.chat.value.none { it.kind == ChatKind.IM })

            // Outgoing reply sends dialog = 17 and deduplicates simulator echo.
            s.sendGroupChat(groupA, "I have a full perm pack!")
            val sentGroupIm =
                sim.activitySignal.awaitValue(what = "outgoing group chat IM") {
                    sim.imsReceived.firstOrNull { it.dialog == ImDialog.SESSION_SEND && it.sessionId == groupA }
                }
            assertEquals(groupA, sentGroupIm.toAgentId)
            assertEquals("I have a full perm pack!", sentGroupIm.message)

            sim.injectIm(
                fromId = sim.agent,
                fromName = "Tester Resident",
                dialog = ImDialog.SESSION_SEND,
                sessionId = groupA,
                message = "I have a full perm pack!",
                fromGroup = true,
            )
            delay(150)
            assertEquals("Self-echo must not duplicate outgoing group line", 2, s.groupChat.value[groupA]?.size)

            // Bounded session cap: opening MAX_ACTIVE_GROUP_SESSIONS + 1 sessions evicts the oldest (groupA) via dialog = 18.
            repeat(MAX_ACTIVE_GROUP_SESSIONS) {
                s.startGroupSession(UUID.randomUUID())
            }
            assertEquals(MAX_ACTIVE_GROUP_SESSIONS, s.activeGroupSessions.value.size)
            assertFalse("Oldest session should be evicted past cap", groupA in s.activeGroupSessions.value)
            assertFalse("Evicted group session history must be pruned from groupChat", groupA in s.groupChat.value)
            val leaveMsg =
                sim.activitySignal.awaitValue(what = "SESSION_LEAVE IM") {
                    sim.imsReceived.firstOrNull { it.dialog == ImDialog.SESSION_LEAVE && it.sessionId == groupA }
                }
            assertEquals(groupA, leaveMsg.toAgentId)

            s.logout()
            sc.cancel()
        }
    }

    @Test
    fun groupNoticesRenderFieldsHandleOneTapAttachmentsAndExportValidIcs() = runBlocking {
        GroupTestSim().use { sim ->
            val groupId = UUID.randomUUID()
            sim.knownGroupNames[groupId] = "Live Music Collective"

            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))

            val notice1Id = UUID.randomUUID()
            sim.injectIm(
                fromId = groupId,
                fromName = "DJ Aria",
                dialog = ImDialog.GROUP_NOTICE,
                sessionId = notice1Id,
                message = "Friday Rooftop Set|Live synthwave on 2026-12-05 20:00 SLT at secondlife://Mock%20Isle/128/64/40",
                binaryBucket = Messages.encodeGroupNoticeBucket(
                    groupId = groupId,
                    hasAttachment = true,
                    assetType = 3, // Landmark
                    itemName = "Rooftop Stage LM",
                ),
                fromGroup = true,
            )

            val notice1 =
                s.groupNotices.awaitStateValue(what = "notice1 resolved") { list ->
                    list.firstOrNull { it.id == notice1Id && it.groupName == "Live Music Collective" }
                }
            assertEquals("Friday Rooftop Set", notice1.subject)
            assertEquals("DJ Aria", notice1.senderName)
            assertTrue(notice1.body.contains("secondlife://Mock%20Isle/128/64/40"))
            assertTrue(notice1.hasAttachment)
            assertEquals("Rooftop Stage LM", notice1.attachmentName)
            assertEquals("Landmark", notice1.attachmentTypeLabel)
            assertEquals(NoticeAttachmentState.AVAILABLE, notice1.attachmentState)
            assertTrue("Group notice must not leak into chat transcript", s.chat.value.none { it.text.contains("Friday Rooftop Set") })

            // Pre-load Landmarks folder so we can verify acceptGroupNoticeAttachment invalidates and re-fetches it.
            sim.udpFolderReplies[landmarksFolder] = emptyList<InventoryFolder>() to emptyList()
            s.fetchInventoryFolder(landmarksFolder)
            assertTrue("Landmarks folder should be loaded before accept", landmarksFolder in s.inventory.value.loaded)
            val _ = sim.udpFolderReplies.remove(landmarksFolder)
            sim.udpFolderFetchRequests.clear()

            // One-tap attachment accept -> sends dialog = 33 with Landmarks folder UUID in binaryBucket,
            // marks Landmarks stale, and triggers a background folder fetch.
            s.acceptGroupNoticeAttachment(notice1)
            assertFalse("Target folder must be marked stale immediately on accept", landmarksFolder in s.inventory.value.loaded)
            val acceptedNoticeIm =
                sim.activitySignal.awaitValue(what = "notice1 accept IM") {
                    sim.imsReceived.firstOrNull { it.sessionId == notice1Id }
                }
            assertEquals(ImDialog.GROUP_NOTICE_INVENTORY_ACCEPTED, acceptedNoticeIm.dialog)
            assertEquals(groupId, acceptedNoticeIm.toAgentId)
            assertArrayEquals(Messages.uuidBytes(landmarksFolder), acceptedNoticeIm.binaryBucket)
            assertEquals(NoticeAttachmentState.ACCEPTED, s.groupNotices.value.first { it.id == notice1Id }.attachmentState)
            val fetchedFolder =
                sim.activitySignal.awaitValue(what = "notice1 target folder fetch") {
                    sim.udpFolderFetchRequests.firstOrNull { it == landmarksFolder }
                }
            assertEquals(landmarksFolder, fetchedFolder)
            val acceptedLandmarkId = UUID.randomUUID()
            sim.injectInventoryDescendents(
                folderId = landmarksFolder,
                items = listOf(Triple(acceptedLandmarkId, landmarksFolder, "Rooftop Stage LM")),
                assetType = 3,
            )
            val deliveredItem =
                s.inventory.awaitStateValue(what = "notice1 attachment refreshed into Landmarks") { inv ->
                    inv.items[landmarksFolder]?.firstOrNull { it.id == acceptedLandmarkId }
                }
            assertEquals("Rooftop Stage LM", deliveredItem.name)
            assertTrue("Target folder should be loaded after background refresh completes", landmarksFolder in s.inventory.value.loaded)

            // One-tap attachment decline -> sends dialog = 34.
            val notice2Id = UUID.randomUUID()
            sim.injectIm(
                fromId = groupId,
                fromName = "DJ Aria",
                dialog = ImDialog.GROUP_NOTICE,
                sessionId = notice2Id,
                message = "Merch Drop|Grab the promo poster if you want one.",
                binaryBucket = Messages.encodeGroupNoticeBucket(
                    groupId = groupId,
                    hasAttachment = true,
                    assetType = 0,
                    itemName = "Promo Poster",
                ),
                fromGroup = true,
            )
            val notice2 = s.groupNotices.awaitStateValue(what = "notice2") { list -> list.firstOrNull { it.id == notice2Id } }
            s.declineGroupNoticeAttachment(notice2)
            val declinedNoticeIm =
                sim.activitySignal.awaitValue(what = "notice2 decline IM") {
                    sim.imsReceived.firstOrNull { it.sessionId == notice2Id }
                }
            assertEquals(ImDialog.GROUP_NOTICE_INVENTORY_DECLINED, declinedNoticeIm.dialog)
            assertEquals(groupId, declinedNoticeIm.toAgentId)
            assertEquals(NoticeAttachmentState.DECLINED, s.groupNotices.value.first { it.id == notice2Id }.attachmentState)

            // .ics calendar export reuses Ics and extracts SLT event start + SLurl location.
            assertTrue(Ics.looksLikeEventNotice(notice1.subject, notice1.body))
            val icsEvent = Ics.fromGroupNotice(notice1, now = Instant.parse("2026-12-01T12:00:00Z"))
            val icsText = Ics.build(icsEvent)
            assertTrue(icsText.contains("BEGIN:VCALENDAR"))
            assertTrue(icsText.contains("SUMMARY:Friday Rooftop Set"))
            assertTrue(icsText.contains("DTSTART:20261206T040000Z")) // 2026-12-05 20:00 PST (SLT) == 2026-12-06 04:00 UTC
            assertTrue(icsText.contains("LOCATION:secondlife://Mock%20Isle/128/64/40"))
            assertTrue(icsText.contains("TRIGGER:-PT15M"))

            s.logout()
            sc.cancel()
        }
    }

    @Test
    fun decliningFolderOfferRoutesThroughAisv3InventoryRepositoryWhenAvailable() = runBlocking {
        GroupTestSim().use { sim ->
            val aisRequests = CopyOnWriteArrayList<Pair<String, String>>()
            val aisSignal = TestSignal()
            val aisHttp = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = when {
                    url.endsWith("/seed") -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("InventoryAPIv3" to "http://127.0.0.1/ais")).toByteArray(),
                    )

                    else -> HttpResponse(404, ByteArray(0))
                }

                override suspend fun request(
                    method: String,
                    url: String,
                    body: ByteArray?,
                    contentType: String?,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse {
                    aisRequests += method to url
                    aisSignal.signal()
                    return if (url.startsWith("http://127.0.0.1/ais/")) {
                        HttpResponse(200, """{"status":"ok"}""".toByteArray(Charsets.UTF_8))
                    } else {
                        HttpResponse(404, ByteArray(0))
                    }
                }
            }

            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s = ViewerSession(aisHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim, seedCap = "http://127.0.0.1/seed"))
            val _ = s.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

            val giver = UUID.randomUUID()
            val offerId = UUID.randomUUID()
            val deliveredGiftFolder = UUID.randomUUID()
            sim.injectBulkUpdateInventory(
                folders = listOf(InventoryFolder(deliveredGiftFolder, invRoot, "Gift Box Folder", typeDefault = -1, version = 1)),
            )
            val _ = s.inventory.awaitStateValue(what = "deliveredGiftFolder") { it.folders[deliveredGiftFolder] }
            sim.injectIm(
                fromId = giver,
                fromName = "Creator Friend",
                dialog = ImDialog.INVENTORY_OFFERED,
                sessionId = offerId,
                message = "Gift Box Folder",
                binaryBucket = Messages.encodeInventoryOfferBucket(assetType = 8, objectId = deliveredGiftFolder),
            )

            val offer =
                s.offers.awaitStateValue(what = "folder offer") { list ->
                    list.filterIsInstance<PendingOffer.InventoryOffer>().firstOrNull { it.id == offerId }
                }
            s.declineOffer(offer)

            val moveCall =
                aisSignal.awaitValue(what = "AIS move call") {
                    aisRequests.firstOrNull { it.second.contains(deliveredGiftFolder.toString()) }
                }
            assertEquals("PATCH", moveCall.first)
            val _ =
                s.inventory.awaitStateValue(what = "deliveredGiftFolder moved to trash") { inv ->
                    inv.folders[deliveredGiftFolder]?.parentId?.takeIf { it == trashFolder }
                }
            assertTrue("AISv3 folder move should not fall back to raw UDP MoveInventoryFolder", sim.movedFolders.isEmpty())

            s.logout()
            sc.cancel()
        }
    }

    @Test
    fun mutedInventoryOffersAutoDeclineAndTrashNonSystemAvatarItems() = runBlocking {
        GroupTestSim().use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))

            val mutedAvatar = UUID.randomUUID()
            val mutedGroup = UUID.randomUUID()
            s.muteEntity(mutedAvatar, "Spam Resident", muteType = MuteType.AGENT)
            s.muteEntity(mutedGroup, "Spam Group", muteType = MuteType.GROUP)

            val itemOfferId = UUID.randomUUID()
            val offeredItemId = UUID.randomUUID()
            val folderOfferId = UUID.randomUUID()
            val offeredFolderId = UUID.randomUUID()
            sim.injectBulkUpdateInventory(
                folders = listOf(InventoryFolder(offeredFolderId, invRoot, "Unwanted Folder", typeDefault = -1, version = 1)),
                items = listOf(Triple(offeredItemId, objectsFolder, "Unwanted Notecard")),
                assetType = 7,
            )
            val _ = s.inventory.awaitStateValue(what = "offeredFolderId") { it.folders[offeredFolderId] }
            val _ = s.inventory.awaitStateValue(what = "offeredItemId") { it.findItem(offeredItemId) }
            sim.injectIm(
                fromId = mutedAvatar,
                fromName = "Spam Resident",
                dialog = ImDialog.INVENTORY_OFFERED,
                sessionId = itemOfferId,
                message = "Unwanted Notecard",
                binaryBucket = Messages.encodeInventoryOfferBucket(assetType = 7, objectId = offeredItemId),
            )

            sim.injectIm(
                fromId = mutedAvatar,
                fromName = "Spam Resident",
                dialog = ImDialog.INVENTORY_OFFERED,
                sessionId = folderOfferId,
                message = "Unwanted Folder",
                binaryBucket = Messages.encodeInventoryOfferBucket(assetType = 8, objectId = offeredFolderId),
            )

            val sysFolderOfferId = UUID.randomUUID()
            sim.injectIm(
                fromId = mutedAvatar,
                fromName = "Spam Resident",
                dialog = ImDialog.INVENTORY_OFFERED,
                sessionId = sysFolderOfferId,
                message = "Objects",
                binaryBucket = Messages.encodeInventoryOfferBucket(assetType = 8, objectId = objectsFolder),
            )

            val taskOfferId = UUID.randomUUID()
            sim.injectIm(
                fromId = mutedGroup,
                fromName = "Group Vendor",
                dialog = ImDialog.TASK_INVENTORY_OFFERED,
                sessionId = taskOfferId,
                message = "Group Ad",
                binaryBucket = byteArrayOf(3),
                fromGroup = true,
            )

            val declineItem =
                sim.activitySignal.awaitValue(what = "itemOfferId decline IM") {
                    sim.imsReceived.firstOrNull { it.sessionId == itemOfferId }
                }
            assertEquals(ImDialog.INVENTORY_DECLINED, declineItem.dialog)
            assertEquals(mutedAvatar, declineItem.toAgentId)
            val trashedItem =
                sim.activitySignal.awaitValue(what = "offeredItemId trashed") {
                    sim.movedItems.firstOrNull { it.first == offeredItemId }
                }
            assertEquals(trashFolder, trashedItem.second)

            val declineFolder =
                sim.activitySignal.awaitValue(what = "folderOfferId decline IM") {
                    sim.imsReceived.firstOrNull { it.sessionId == folderOfferId }
                }
            assertEquals(ImDialog.INVENTORY_DECLINED, declineFolder.dialog)
            val trashedFolder =
                sim.activitySignal.awaitValue(what = "offeredFolderId trashed") {
                    sim.movedFolders.firstOrNull { it.first == offeredFolderId }
                }
            assertEquals(trashFolder, trashedFolder.second)

            val declineSys =
                sim.activitySignal.awaitValue(what = "sysFolderOfferId decline IM") {
                    sim.imsReceived.firstOrNull { it.sessionId == sysFolderOfferId }
                }
            assertEquals(ImDialog.INVENTORY_DECLINED, declineSys.dialog)

            val declineTask =
                sim.activitySignal.awaitValue(what = "taskOfferId decline IM") {
                    sim.imsReceived.firstOrNull { it.sessionId == taskOfferId }
                }
            assertEquals(ImDialog.TASK_INVENTORY_DECLINED, declineTask.dialog)
            assertEquals(mutedGroup, declineTask.toAgentId)

            delay(150)
            assertTrue("Muted offers must not appear in active offers", s.offers.value.isEmpty())
            assertTrue("Protected system folder must never be trashed", sim.movedFolders.none { it.first == objectsFolder || it.first == invRoot })

            s.logout()
            sc.cancel()
        }
    }

    @Test
    fun busyModeAutoDeclinesLiveInventoryOffersButPreservesOfflineOffers() = runBlocking {
        GroupTestSim().use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))

            s.updatePresenceConfig(
                PresenceConfig(
                    status = PresenceStatus.BUSY,
                    busyMessage = "Do not disturb",
                    busyAutoDeclineTp = true,
                    busyAutoDeclineInventory = true,
                ),
            )

            val giver = UUID.randomUUID()
            val liveAvatarOfferId = UUID.randomUUID()
            val liveAvatarItemId = UUID.randomUUID()
            sim.injectBulkUpdateInventory(
                items = listOf(Triple(liveAvatarItemId, objectsFolder, "Live Gift")),
                assetType = 6,
            )
            val _ = s.inventory.awaitStateValue(what = "liveAvatarItemId") { it.findItem(liveAvatarItemId) }
            sim.injectIm(
                fromId = giver,
                fromName = "Busy Tester",
                dialog = ImDialog.INVENTORY_OFFERED,
                sessionId = liveAvatarOfferId,
                message = "Live Gift",
                binaryBucket = Messages.encodeInventoryOfferBucket(assetType = 6, objectId = liveAvatarItemId),
                offline = 0,
            )

            val liveTaskOfferId = UUID.randomUUID()
            sim.injectIm(
                fromId = giver,
                fromName = "Live Vendor",
                dialog = ImDialog.TASK_INVENTORY_OFFERED,
                sessionId = liveTaskOfferId,
                message = "Live Vendor Item",
                binaryBucket = byteArrayOf(7),
                offline = 0,
            )

            val declinedAvatar =
                sim.activitySignal.awaitValue(what = "liveAvatarOfferId decline IM") {
                    sim.imsReceived.firstOrNull { it.sessionId == liveAvatarOfferId }
                }
            assertEquals(ImDialog.INVENTORY_DECLINED, declinedAvatar.dialog)
            val trashedLiveItem =
                sim.activitySignal.awaitValue(what = "liveAvatarItemId trashed") {
                    sim.movedItems.firstOrNull { it.first == liveAvatarItemId }
                }
            assertEquals(trashFolder, trashedLiveItem.second)

            val declinedTask =
                sim.activitySignal.awaitValue(what = "liveTaskOfferId decline IM") {
                    sim.imsReceived.firstOrNull { it.sessionId == liveTaskOfferId }
                }
            assertEquals(ImDialog.TASK_INVENTORY_DECLINED, declinedTask.dialog)
            assertTrue("Live offers while Busy must not surface in pending offers", s.offers.value.isEmpty())

            // Offline inventory offer (offline != 0) must NOT be auto-declined while Busy and must keep isOffline = true.
            val offlineOfferId = UUID.randomUUID()
            val offlineItemId = UUID.randomUUID()
            sim.injectIm(
                fromId = giver,
                fromName = "Offline Giver",
                dialog = ImDialog.INVENTORY_OFFERED,
                sessionId = offlineOfferId,
                message = "Delivered While Offline",
                binaryBucket = Messages.encodeInventoryOfferBucket(assetType = 6, objectId = offlineItemId),
                offline = 1,
            )

            val offlineOffer =
                s.offers.awaitStateValue(what = "offlineOffer") { list ->
                    list.filterIsInstance<PendingOffer.InventoryOffer>().firstOrNull { it.id == offlineOfferId }
                }
            assertTrue("Offline offer must record isOffline = true", offlineOffer.isOffline)
            assertEquals(offlineItemId, offlineOffer.objectId)
            delay(100)
            assertTrue(
                "Offline offer must not be auto-declined when Busy",
                sim.imsReceived.none { it.sessionId == offlineOfferId },
            )

            s.logout()
            sc.cancel()
        }
    }

    @Test
    fun doNotDisturbAutoDeclinesLiveInventoryOffersWithoutBusyReplyAndPreservesOfflineOffers() = runBlocking {
        GroupTestSim().use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))

            assertEquals(PresenceStatus.ONLINE, s.presenceConfig.value.status)
            s.setDoNotDisturb(true)
            assertTrue(s.doNotDisturb.value)

            val giver = UUID.randomUUID()
            val liveAvatarOfferId = UUID.randomUUID()
            val liveAvatarItemId = UUID.randomUUID()
            sim.injectBulkUpdateInventory(
                items = listOf(Triple(liveAvatarItemId, objectsFolder, "DND Live Gift")),
                assetType = 6,
            )
            val _ = s.inventory.awaitStateValue(what = "DND live gift item") { it.findItem(liveAvatarItemId) }
            sim.injectIm(
                fromId = giver,
                fromName = "DND Giver",
                dialog = ImDialog.INVENTORY_OFFERED,
                sessionId = liveAvatarOfferId,
                message = "DND Live Gift",
                binaryBucket = Messages.encodeInventoryOfferBucket(assetType = 6, objectId = liveAvatarItemId),
                offline = 0,
            )

            val liveTaskOfferId = UUID.randomUUID()
            sim.injectIm(
                fromId = giver,
                fromName = "DND Vendor",
                dialog = ImDialog.TASK_INVENTORY_OFFERED,
                sessionId = liveTaskOfferId,
                message = "DND Vendor Item",
                binaryBucket = byteArrayOf(7),
                offline = 0,
            )

            val declinedAvatar = sim.activitySignal.awaitValue(what = "declined live avatar offer") {
                sim.imsReceived.firstOrNull { it.sessionId == liveAvatarOfferId }
            }
            assertEquals(ImDialog.INVENTORY_DECLINED, declinedAvatar.dialog)
            assertEquals("DND-only auto-decline must not send a Busy auto-reply while ONLINE", "", declinedAvatar.message)
            val trashedLiveItem = sim.activitySignal.awaitValue(what = "trashed live item") {
                sim.movedItems.firstOrNull { it.first == liveAvatarItemId }
            }
            assertEquals(trashFolder, trashedLiveItem.second)

            val declinedTask = sim.activitySignal.awaitValue(what = "declined live task offer") {
                sim.imsReceived.firstOrNull { it.sessionId == liveTaskOfferId }
            }
            assertEquals(ImDialog.TASK_INVENTORY_DECLINED, declinedTask.dialog)
            assertEquals("", declinedTask.message)

            val _ = s.chat.awaitStateValue(what = "DND auto-decline chat") { lines ->
                lines.firstOrNull {
                    it.text.contains("Auto-declined inventory offer from DND Giver while Do Not Disturb")
                }
            }
            assertTrue("Live offers during DND must not queue in pending offers", s.offers.value.isEmpty())
            assertTrue(
                "Live offers during DND must not queue into Notification Center",
                s.notifications.value.none {
                    it.referenceId == liveAvatarOfferId.toString() || it.referenceId == liveTaskOfferId.toString()
                },
            )

            // Offline inventory offer (offline != 0) must still be preserved during DND.
            val offlineOfferId = UUID.randomUUID()
            val offlineItemId = UUID.randomUUID()
            sim.injectIm(
                fromId = giver,
                fromName = "Offline Friend",
                dialog = ImDialog.INVENTORY_OFFERED,
                sessionId = offlineOfferId,
                message = "Queued Before Login",
                binaryBucket = Messages.encodeInventoryOfferBucket(assetType = 6, objectId = offlineItemId),
                offline = 1,
            )

            val offlineOffer = s.offers.awaitStateValue(what = "offline inventory offer") { offers ->
                offers.filterIsInstance<PendingOffer.InventoryOffer>().firstOrNull { it.id == offlineOfferId }
            }
            assertTrue("Offline offer must record isOffline = true", offlineOffer.isOffline)
            assertEquals(offlineItemId, offlineOffer.objectId)
            delay(100)
            assertTrue(
                "Offline offer must not be auto-declined during DND",
                sim.imsReceived.none { it.sessionId == offlineOfferId },
            )

            s.logout()
            sc.cancel()
        }
    }

    @Test
    fun historicalGroupNoticeRequestedPopulatesGroupNoticesAndSupportsAttachmentAccept() = runBlocking {
        GroupTestSim().use { sim ->
            val groupId = UUID.randomUUID()
            sim.knownGroupNames[groupId] = "Historical Guild"

            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))

            val historicalNoticeId = UUID.randomUUID()
            sim.injectIm(
                fromId = groupId,
                fromName = "Archivist",
                dialog = ImDialog.GROUP_NOTICE_REQUESTED,
                sessionId = historicalNoticeId,
                message = "Archive Pack|Here is last week's landmark.",
                binaryBucket = Messages.encodeGroupNoticeBucket(
                    groupId = groupId,
                    hasAttachment = true,
                    assetType = 3,
                    itemName = "Guild Hall LM",
                ),
                fromGroup = true,
            )

            val notice =
                s.groupNotices.awaitStateValue(what = "historical notice") { list ->
                    list.firstOrNull { it.id == historicalNoticeId && it.groupName == "Historical Guild" }
                }
            assertEquals("Archive Pack", notice.subject)
            assertEquals("Here is last week's landmark.", notice.body)
            assertTrue(notice.hasAttachment)
            assertEquals("Guild Hall LM", notice.attachmentName)
            assertEquals(3, notice.attachmentAssetType)
            assertEquals(NoticeAttachmentState.AVAILABLE, notice.attachmentState)
            assertTrue(
                "Legacy receivedGroupNotices must not be written for requested notices",
                s.receivedGroupNotices.value.isEmpty(),
            )
            assertEquals(0, s.unreadNoticeCount.value)
            assertEquals(0, s.unreadNotificationCount.value)
            assertTrue(s.notifications.value.isEmpty())

            sim.udpFolderReplies[landmarksFolder] = emptyList<InventoryFolder>() to emptyList()
            s.fetchInventoryFolder(landmarksFolder)
            assertTrue("Landmarks folder should be loaded before accept", landmarksFolder in s.inventory.value.loaded)
            val _ = sim.udpFolderReplies.remove(landmarksFolder)
            sim.udpFolderFetchRequests.clear()

            s.acceptGroupNoticeAttachment(notice)
            assertFalse("Target folder must be marked stale immediately on accept", landmarksFolder in s.inventory.value.loaded)
            val accepted =
                sim.activitySignal.awaitValue(what = "historical notice accept IM") {
                    sim.imsReceived.firstOrNull { it.sessionId == historicalNoticeId }
                }
            assertEquals(ImDialog.GROUP_NOTICE_INVENTORY_ACCEPTED, accepted.dialog)
            assertEquals(groupId, accepted.toAgentId)
            assertArrayEquals(Messages.uuidBytes(landmarksFolder), accepted.binaryBucket)
            assertEquals(NoticeAttachmentState.ACCEPTED, s.groupNotices.value.first { it.id == historicalNoticeId }.attachmentState)
            val fetchedFolder =
                sim.activitySignal.awaitValue(what = "historical notice target folder fetch") {
                    sim.udpFolderFetchRequests.firstOrNull { it == landmarksFolder }
                }
            assertEquals(landmarksFolder, fetchedFolder)
            val historicalLmId = UUID.randomUUID()
            sim.injectInventoryDescendents(
                folderId = landmarksFolder,
                items = listOf(Triple(historicalLmId, landmarksFolder, "Guild Hall LM")),
                assetType = 3,
            )
            val deliveredItem =
                s.inventory.awaitStateValue(what = "historical notice attachment refreshed into Landmarks") { inv ->
                    inv.items[landmarksFolder]?.firstOrNull { it.id == historicalLmId }
                }
            assertEquals("Guild Hall LM", deliveredItem.name)

            s.logout()
            sc.cancel()
        }
    }

    @Test
    fun acceptGroupNoticeAttachmentSkipsRefreshWhenInventoryRootUnloaded() = runBlocking {
        GroupTestSim().use { sim ->
            val groupId = UUID.randomUUID()
            sim.knownGroupNames[groupId] = "Unloaded Inventory Group"

            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s = createTestViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim, inventoryRootId = null, inventorySkeleton = emptyList()))

            val noticeId = UUID.randomUUID()
            sim.injectIm(
                fromId = groupId,
                fromName = "Archivist",
                dialog = ImDialog.GROUP_NOTICE,
                sessionId = noticeId,
                message = "No Root|Attachment when inventory root is unloaded.",
                binaryBucket = Messages.encodeGroupNoticeBucket(
                    groupId = groupId,
                    hasAttachment = true,
                    assetType = 3,
                    itemName = "Fallback LM",
                ),
                fromGroup = true,
            )

            val notice =
                s.groupNotices.awaitStateValue(what = "notice with unloaded inventory root") { list ->
                    list.firstOrNull { it.id == noticeId }
                }

            s.acceptGroupNoticeAttachment(notice)
            val accepted =
                sim.activitySignal.awaitValue(what = "unloaded root accept IM") {
                    sim.imsReceived.firstOrNull { it.sessionId == noticeId }
                }
            assertEquals(ImDialog.GROUP_NOTICE_INVENTORY_ACCEPTED, accepted.dialog)
            assertArrayEquals(Messages.uuidBytes(Messages.NULL_UUID), accepted.binaryBucket)
            assertEquals(NoticeAttachmentState.ACCEPTED, s.groupNotices.value.first { it.id == noticeId }.attachmentState)
            assertTrue("Must not fetch NULL_UUID folder when inventory root is unloaded", sim.udpFolderFetchRequests.isEmpty())

            s.logout()
            sc.cancel()
        }
    }

    @Test
    fun muteEntitySupportsGroupAgentAndObjectMuteTypes() = runBlocking {
        GroupTestSim().use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))

            val groupId = UUID.randomUUID()
            val agentId = UUID.randomUUID()
            val objId = UUID.randomUUID()

            s.muteEntity(groupId, "Noisy Group", muteType = MuteType.GROUP)
            s.muteEntity(agentId, "Noisy Resident", muteType = MuteType.AGENT)
            s.muteEntity(objId, "Noisy Prim", isObject = true)

            val byId = s.muteList.value.associateBy { it.id }
            assertEquals(MuteType.GROUP, byId[groupId]?.type)
            assertEquals(MuteType.AGENT, byId[agentId]?.type)
            assertEquals(MuteType.OBJECT, byId[objId]?.type)

            s.logout()
            sc.cancel()
        }
    }

    @Test
    fun decliningOfflineAvatarOfferAlreadyInPersonalInventoryMovesItemAndFolderToTrash() = runBlocking {
        GroupTestSim().use { sim ->
            val offlineItemId = UUID.fromString("e0e0e0e0-0000-4000-8000-000000000456")
            val capHttp = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = when (url) {
                    "http://127.0.0.1/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("FetchInventoryDescendents2" to "http://127.0.0.1/fetch")).toByteArray(),
                    )

                    "http://127.0.0.1/fetch" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "folders" to listOf(
                                    mapOf(
                                        "folder_id" to objectsFolder,
                                        "categories" to emptyList<Any>(),
                                        "items" to listOf(
                                            mapOf(
                                                "item_id" to offlineItemId,
                                                "parent_id" to objectsFolder,
                                                "name" to "Offline Delivered Crate",
                                                "desc" to "",
                                                "type" to 6,
                                                "inv_type" to 6,
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ).toByteArray(),
                    )

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s = ViewerSession(capHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim, seedCap = "http://127.0.0.1/seed"))
            val _ = s.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }
            s.fetchInventoryFolder(objectsFolder)
            assertNotNull(s.inventory.value.findItem(offlineItemId))
            assertNotNull(s.inventory.value.folders[customUserFolder])

            val giver = UUID.randomUUID()
            val offlineItemOfferId = UUID.randomUUID()
            val offlineFolderOfferId = UUID.randomUUID()
            sim.injectIm(
                fromId = giver,
                fromName = "Offline Giver",
                dialog = ImDialog.INVENTORY_OFFERED,
                sessionId = offlineItemOfferId,
                message = "Offline Delivered Crate",
                binaryBucket = Messages.encodeInventoryOfferBucket(assetType = 6, objectId = offlineItemId),
                offline = 1,
            )
            sim.injectIm(
                fromId = giver,
                fromName = "Offline Giver",
                dialog = ImDialog.INVENTORY_OFFERED,
                sessionId = offlineFolderOfferId,
                message = "Gift Box Folder",
                binaryBucket = Messages.encodeInventoryOfferBucket(assetType = 8, objectId = customUserFolder),
                offline = 1,
            )

            val itemOffer = s.offers.awaitStateValue(what = "offline item offer") { list ->
                list.filterIsInstance<PendingOffer.InventoryOffer>().firstOrNull { it.id == offlineItemOfferId }
            }
            val folderOffer = s.offers.awaitStateValue(what = "offline folder offer") { list ->
                list.filterIsInstance<PendingOffer.InventoryOffer>().firstOrNull { it.id == offlineFolderOfferId }
            }
            assertTrue(itemOffer.isOffline)
            assertTrue(folderOffer.isOffline)

            s.declineOffer(itemOffer)
            s.declineOffer(folderOffer)

            val itemDeclineIm = sim.activitySignal.awaitValue(what = "offline item decline IM") {
                sim.imsReceived.firstOrNull { it.sessionId == offlineItemOfferId && it.dialog == ImDialog.INVENTORY_DECLINED }
            }
            assertEquals(giver, itemDeclineIm.toAgentId)
            val movedItem = sim.activitySignal.awaitValue(what = "offline item moved to trash") {
                sim.movedItems.firstOrNull { it.first == offlineItemId }
            }
            assertEquals(trashFolder, movedItem.second)

            val folderDeclineIm = sim.activitySignal.awaitValue(what = "offline folder decline IM") {
                sim.imsReceived.firstOrNull { it.sessionId == offlineFolderOfferId && it.dialog == ImDialog.INVENTORY_DECLINED }
            }
            assertEquals(giver, folderDeclineIm.toAgentId)
            val movedFolder = sim.activitySignal.awaitValue(what = "offline folder moved to trash") {
                sim.movedFolders.firstOrNull { it.first == customUserFolder }
            }
            assertEquals(trashFolder, movedFolder.second)

            s.logout()
            sc.cancel()
        }
    }

    @Test
    fun dndAutoDeclineBeforeDeliveryPacketArrivesTrashesOnDeliveryAndRespectsTtl() = runBlocking {
        GroupTestSim().use { sim ->
            val nowMs = AtomicLong(1_000_000L)
            val expiredOfferId = UUID.randomUUID()
            val trackExpiredDeclineClock = AtomicBoolean(false)
            val expiredDeclineClockReadBeforePacket = AtomicBoolean(false)
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s = ViewerSession(
                http = noHttp,
                scope = sc,
                clock = {
                    val declineReceived = sim.imsReceived.any {
                        it.sessionId == expiredOfferId && it.dialog == ImDialog.INVENTORY_DECLINED
                    }
                    if (trackExpiredDeclineClock.get() && !declineReceived) {
                        expiredDeclineClockReadBeforePacket.set(true)
                    }
                    nowMs.get()
                },
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            s.connect(login(sim))
            s.setDoNotDisturb(true)

            val giver = UUID.randomUUID()

            // 1. Auto-declined item whose UpdateCreateInventoryItem packet arrives AFTER the IM.
            val itemOfferId = UUID.randomUUID()
            val lateItemId = UUID.randomUUID()
            sim.injectIm(
                fromId = giver,
                fromName = "DND Sender",
                dialog = ImDialog.INVENTORY_OFFERED,
                sessionId = itemOfferId,
                message = "Late Delivered Gift",
                binaryBucket = Messages.encodeInventoryOfferBucket(assetType = 6, objectId = lateItemId),
                offline = 0,
            )
            val _ = sim.activitySignal.awaitValue(what = "late item DND decline IM") {
                sim.imsReceived.firstOrNull { it.sessionId == itemOfferId && it.dialog == ImDialog.INVENTORY_DECLINED }
            }
            assertTrue("Nothing moved before delivery packet arrives", sim.movedItems.none { it.first == lateItemId })

            sim.injectUpdateCreateInventoryItem(
                itemId = lateItemId,
                parentFolderId = objectsFolder,
                name = "Late Delivered Gift",
                assetType = 6,
            )
            val movedLateItem = sim.activitySignal.awaitValue(what = "late item moved to trash") {
                sim.movedItems.firstOrNull { it.first == lateItemId }
            }
            assertEquals(trashFolder, movedLateItem.second)

            // 2. Auto-declined folder whose InventoryDescendents packet arrives AFTER the IM.
            val folderOfferId = UUID.randomUUID()
            val lateFolderId = UUID.randomUUID()
            sim.injectIm(
                fromId = giver,
                fromName = "DND Sender",
                dialog = ImDialog.INVENTORY_OFFERED,
                sessionId = folderOfferId,
                message = "Late Delivered Folder",
                binaryBucket = Messages.encodeInventoryOfferBucket(assetType = 8, objectId = lateFolderId),
                offline = 0,
            )
            val _ = sim.activitySignal.awaitValue(what = "late folder DND decline IM") {
                sim.imsReceived.firstOrNull { it.sessionId == folderOfferId && it.dialog == ImDialog.INVENTORY_DECLINED }
            }

            sim.injectInventoryDescendents(
                folderId = invRoot,
                folders = listOf(InventoryFolder(lateFolderId, invRoot, "Late Delivered Folder", typeDefault = -1, version = 1)),
            )
            val movedLateFolder = sim.activitySignal.awaitValue(what = "late folder moved to trash") {
                sim.movedFolders.firstOrNull { it.first == lateFolderId }
            }
            assertEquals(trashFolder, movedLateFolder.second)

            // 3. Pending declined ID expires after TTL and is no longer trashed if a packet arrives later.
            val expiredItemId = UUID.randomUUID()
            trackExpiredDeclineClock.set(true)
            sim.injectIm(
                fromId = giver,
                fromName = "DND Sender",
                dialog = ImDialog.INVENTORY_OFFERED,
                sessionId = expiredOfferId,
                message = "Expired Decline Item",
                binaryBucket = Messages.encodeInventoryOfferBucket(assetType = 6, objectId = expiredItemId),
                offline = 0,
            )
            val _ = sim.activitySignal.awaitValue(what = "expired item DND decline IM") {
                sim.imsReceived.firstOrNull { it.sessionId == expiredOfferId && it.dialog == ImDialog.INVENTORY_DECLINED }
            }
            trackExpiredDeclineClock.set(false)
            assertTrue(
                "Session clock() must be read before INVENTORY_DECLINED arrives",
                expiredDeclineClockReadBeforePacket.get(),
            )

            nowMs.addAndGet(ViewerSession.PENDING_DECLINED_OFFER_TTL_MS + 1_000L)
            sim.injectUpdateCreateInventoryItem(
                itemId = expiredItemId,
                parentFolderId = objectsFolder,
                name = "Expired Decline Item",
                assetType = 6,
            )
            val _ = s.inventory.awaitStateValue(what = "expired item delivered") { it.findItem(expiredItemId) }
            delay(150)
            assertTrue(
                "Expired pending declined offer must not be trashed after TTL",
                sim.movedItems.none { it.first == expiredItemId },
            )

            s.logout()
            sc.cancel()
        }
    }

    @Test
    fun decliningOfflineOffersNeverTrashesSystemFoldersLibraryItemsOrZeroUuid() = runBlocking {
        GroupTestSim().use { sim ->
            val libRootId = UUID.fromString("f0f0f0f0-0000-4000-8000-000000000001")
            val libOwnerId = UUID.fromString("f0f0f0f0-0000-4000-8000-000000000002")
            val libObjectsFolderId = UUID.fromString("f0f0f0f0-0000-4000-8000-000000000003")
            val libItemId = UUID.fromString("f0f0f0f0-0000-4000-8000-000000000004")
            val libSkeleton = listOf(
                InventoryFolder(libRootId, Messages.NULL_UUID, "Library", typeDefault = 8, version = 1),
                InventoryFolder(libObjectsFolderId, libRootId, "Library Objects", typeDefault = -1, version = 1),
            )
            val capHttp = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = when (url) {
                    "http://127.0.0.1/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("FetchInventoryDescendents2" to "http://127.0.0.1/fetch")).toByteArray(),
                    )

                    "http://127.0.0.1/fetch" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "folders" to listOf(
                                    mapOf(
                                        "folder_id" to libObjectsFolderId,
                                        "categories" to emptyList<Any>(),
                                        "items" to listOf(
                                            mapOf(
                                                "item_id" to libItemId,
                                                "parent_id" to libObjectsFolderId,
                                                "owner_id" to libOwnerId,
                                                "name" to "Library Default Chair",
                                                "desc" to "",
                                                "type" to 6,
                                                "inv_type" to 6,
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ).toByteArray(),
                    )

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s = ViewerSession(capHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(
                login(
                    sim = sim,
                    seedCap = "http://127.0.0.1/seed",
                    libraryRootId = libRootId,
                    libraryOwnerId = libOwnerId,
                    librarySkeleton = libSkeleton,
                ),
            )
            val _ = s.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }
            s.fetchInventoryFolder(libObjectsFolderId)
            val loadedLibItem = s.inventory.value.findItem(libItemId)
            assertNotNull(loadedLibItem)
            assertTrue(s.inventory.value.isLibraryItem(loadedLibItem!!))

            val giver = UUID.randomUUID()
            val protectedTargets = listOf(
                Triple(UUID.randomUUID(), 6, Messages.NULL_UUID),
                Triple(UUID.randomUUID(), 8, objectsFolder),
                Triple(UUID.randomUUID(), 8, trashFolder),
                Triple(UUID.randomUUID(), 8, libObjectsFolderId),
                Triple(UUID.randomUUID(), 6, libItemId),
            )
            for ((offerId, assetType, targetId) in protectedTargets) {
                sim.injectIm(
                    fromId = giver,
                    fromName = "Protected Target Offer",
                    dialog = ImDialog.INVENTORY_OFFERED,
                    sessionId = offerId,
                    message = "Protected",
                    binaryBucket = Messages.encodeInventoryOfferBucket(assetType = assetType, objectId = targetId),
                    offline = 1,
                )
                val offer = s.offers.awaitStateValue(what = "offer $offerId") { list ->
                    list.filterIsInstance<PendingOffer.InventoryOffer>().firstOrNull { it.id == offerId }
                }
                s.declineOffer(offer)
                val _ = sim.activitySignal.awaitValue(what = "decline IM for $offerId") {
                    sim.imsReceived.firstOrNull { it.sessionId == offerId && it.dialog == ImDialog.INVENTORY_DECLINED }
                }
            }

            delay(150)
            assertTrue("Protected folders must never be moved to Trash", sim.movedFolders.isEmpty())
            assertTrue("Protected items and UUID.ZERO must never be moved to Trash", sim.movedItems.isEmpty())

            s.logout()
            sc.cancel()
        }
    }

    @Test
    fun decliningUnloadedOfflineItemOfferFetchesItemDirectlyViaFetchInventory2WithoutFolderFetch() = runBlocking {
        GroupTestSim().use { sim ->
            val unloadedItemId = UUID.randomUUID()
            val fetchItemCalls = AtomicInteger(0)
            val fetchFolderCalls = AtomicInteger(0)
            val capHttp = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = when (url) {
                    "http://127.0.0.1/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "FetchInventory2" to "http://127.0.0.1/fetch-items",
                                "FetchInventoryDescendents2" to "http://127.0.0.1/fetch-folders",
                            ),
                        ).toByteArray(),
                    )

                    "http://127.0.0.1/fetch-items" -> {
                        fetchItemCalls.incrementAndGet()
                        HttpResponse(
                            200,
                            Llsd.toXml(
                                mapOf(
                                    "items" to listOf(
                                        mapOf(
                                            "item_id" to unloadedItemId,
                                            "parent_id" to objectsFolder,
                                            "owner_id" to sim.agent,
                                            "name" to "Unloaded Offline Gift",
                                            "desc" to "",
                                            "type" to 6,
                                            "inv_type" to 6,
                                        ),
                                    ),
                                ),
                            ).toByteArray(),
                        )
                    }

                    "http://127.0.0.1/fetch-folders" -> {
                        fetchFolderCalls.incrementAndGet()
                        HttpResponse(200, Llsd.toXml(mapOf("folders" to emptyList<Any>())).toByteArray())
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s = ViewerSession(capHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim, seedCap = "http://127.0.0.1/seed"))
            val _ = s.capabilities.awaitStateValue(what = "FetchInventory2 cap") { it["FetchInventory2"] }

            val giver = UUID.randomUUID()
            val offerId = UUID.randomUUID()
            sim.injectIm(
                fromId = giver,
                fromName = "Offline Giver",
                dialog = ImDialog.INVENTORY_OFFERED,
                sessionId = offerId,
                message = "Unloaded Offline Gift",
                binaryBucket = Messages.encodeInventoryOfferBucket(assetType = 6, objectId = unloadedItemId),
                offline = 1,
            )
            val offer = s.offers.awaitStateValue(what = "offline item offer") { list ->
                list.filterIsInstance<PendingOffer.InventoryOffer>().firstOrNull { it.id == offerId }
            }
            assertTrue(offer.isOffline)
            assertEquals(null, s.inventory.value.findItem(unloadedItemId))

            s.declineOffer(offer)

            val movedItem = sim.activitySignal.awaitValue(what = "unloaded offline item moved to trash") {
                sim.movedItems.firstOrNull { it.first == unloadedItemId }
            }
            assertEquals(trashFolder, movedItem.second)
            assertEquals(1, fetchItemCalls.get())
            assertEquals("Direct item lookup must not fetch full parent folders", 0, fetchFolderCalls.get())
            assertTrue("Direct item lookup must not fall back to UDP folder fetch", sim.udpFolderFetchRequests.isEmpty())

            s.logout()
            sc.cancel()
        }
    }

    @Test
    fun decliningUnloadedOfflineItemOfferFallsBackToAisV3WhenFetchInventory2Unavailable() = runBlocking {
        GroupTestSim().use { sim ->
            val unloadedNotecardId = UUID.randomUUID()
            val aisGetCalls = AtomicInteger(0)
            val fetchFolderCalls = AtomicInteger(0)
            val aisMovedItems = CopyOnWriteArrayList<Pair<UUID, UUID>>()
            val aisMoveSignal = TestSignal()
            val capHttp = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
                    if (url == "http://127.0.0.1/ais/item/$unloadedNotecardId") {
                        aisGetCalls.incrementAndGet()
                        return HttpResponse(
                            200,
                            Llsd.toXml(
                                mapOf(
                                    "item_id" to unloadedNotecardId,
                                    "parent_id" to notecardsFolder,
                                    "owner_id" to sim.agent,
                                    "name" to "Offline Notecard",
                                    "desc" to "",
                                    "type" to 7,
                                    "inv_type" to 7,
                                ),
                            ).toByteArray(),
                        )
                    }
                    return HttpResponse(404, ByteArray(0))
                }

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = when (url) {
                    "http://127.0.0.1/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "InventoryAPIv3" to "http://127.0.0.1/ais",
                                "FetchInventoryDescendents2" to "http://127.0.0.1/fetch-folders",
                            ),
                        ).toByteArray(),
                    )

                    "http://127.0.0.1/fetch-folders" -> {
                        fetchFolderCalls.incrementAndGet()
                        HttpResponse(200, Llsd.toXml(mapOf("folders" to emptyList<Any>())).toByteArray())
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }

                override suspend fun request(
                    method: String,
                    url: String,
                    body: ByteArray?,
                    contentType: String?,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse {
                    if (method.equals("PATCH", ignoreCase = true) && url == "http://127.0.0.1/ais/item/$unloadedNotecardId") {
                        val payload = body?.let { Llsd.parseXml(it).asLlsdMap() }
                        val targetParent = payload?.get("parent_id") as? UUID
                        if (targetParent != null) {
                            aisMovedItems += unloadedNotecardId to targetParent
                            aisMoveSignal.signal()
                        }
                        return HttpResponse(
                            200,
                            Llsd.toXml(mapOf("item_id" to unloadedNotecardId)).toByteArray(),
                        )
                    }
                    return super.request(method, url, body, contentType, headers, timeoutMs, maxResponseBytes)
                }
            }

            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s = ViewerSession(capHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim, seedCap = "http://127.0.0.1/seed"))
            val _ = s.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

            val giver = UUID.randomUUID()
            val offerId = UUID.randomUUID()
            sim.injectIm(
                fromId = giver,
                fromName = "Offline Giver",
                dialog = ImDialog.INVENTORY_OFFERED,
                sessionId = offerId,
                message = "Offline Notecard",
                binaryBucket = Messages.encodeInventoryOfferBucket(assetType = 7, objectId = unloadedNotecardId),
                offline = 1,
            )
            val offer = s.offers.awaitStateValue(what = "offline notecard offer") { list ->
                list.filterIsInstance<PendingOffer.InventoryOffer>().firstOrNull { it.id == offerId }
            }

            s.declineOffer(offer)

            val movedItem = aisMoveSignal.awaitValue(what = "AISv3-resolved offline item moved to trash") {
                aisMovedItems.firstOrNull { it.first == unloadedNotecardId }
            }
            assertEquals(trashFolder, movedItem.second)
            assertEquals(1, aisGetCalls.get())
            assertEquals("AISv3 direct lookup must not fetch full parent folders", 0, fetchFolderCalls.get())

            s.logout()
            sc.cancel()
        }
    }

    @Test
    fun decliningUnloadedOfflineItemOfferFallsBackToUdpFolderFetchWhenHttpItemCapsUnavailable() = runBlocking {
        GroupTestSim().use { sim ->
            val unloadedItemId = UUID.randomUUID()
            sim.udpFolderReplies[objectsFolder] = emptyList<InventoryFolder>() to listOf(
                Triple(unloadedItemId, objectsFolder, "UDP Offline Gift"),
            )

            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))

            val giver = UUID.randomUUID()
            val offerId = UUID.randomUUID()
            sim.injectIm(
                fromId = giver,
                fromName = "UDP Offline Giver",
                dialog = ImDialog.INVENTORY_OFFERED,
                sessionId = offerId,
                message = "UDP Offline Gift",
                binaryBucket = Messages.encodeInventoryOfferBucket(assetType = 6, objectId = unloadedItemId),
                offline = 1,
            )
            val offer = s.offers.awaitStateValue(what = "UDP offline item offer") { list ->
                list.filterIsInstance<PendingOffer.InventoryOffer>().firstOrNull { it.id == offerId }
            }

            s.declineOffer(offer)

            val movedItem = sim.activitySignal.awaitValue(what = "UDP-resolved offline item moved to trash") {
                sim.movedItems.firstOrNull { it.first == unloadedItemId }
            }
            assertEquals(trashFolder, movedItem.second)
            assertTrue("Expected UDP folder fetch for Objects folder", objectsFolder in sim.udpFolderFetchRequests)

            s.logout()
            sc.cancel()
        }
    }

    @Test
    fun autoDecliningMutedOfflineOfferFetchesUnloadedItemAndMovesToTrash() = runBlocking {
        GroupTestSim().use { sim ->
            val unloadedItemId = UUID.randomUUID()
            val fetchItemCalls = AtomicInteger(0)
            val capHttp = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = when (url) {
                    "http://127.0.0.1/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("FetchInventory2" to "http://127.0.0.1/fetch-items")).toByteArray(),
                    )

                    "http://127.0.0.1/fetch-items" -> {
                        fetchItemCalls.incrementAndGet()
                        HttpResponse(
                            200,
                            Llsd.toXml(
                                mapOf(
                                    "items" to listOf(
                                        mapOf(
                                            "item_id" to unloadedItemId,
                                            "parent_id" to objectsFolder,
                                            "owner_id" to sim.agent,
                                            "name" to "Spam Offline Object",
                                            "desc" to "",
                                            "type" to 6,
                                            "inv_type" to 6,
                                        ),
                                    ),
                                ),
                            ).toByteArray(),
                        )
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s = ViewerSession(capHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim, seedCap = "http://127.0.0.1/seed"))
            val _ = s.capabilities.awaitStateValue(what = "FetchInventory2 cap") { it["FetchInventory2"] }

            val mutedGiver = UUID.randomUUID()
            s.muteEntity(mutedGiver, "Muted Spammer", muteType = MuteType.AGENT)

            val offerId = UUID.randomUUID()
            sim.injectIm(
                fromId = mutedGiver,
                fromName = "Muted Spammer",
                dialog = ImDialog.INVENTORY_OFFERED,
                sessionId = offerId,
                message = "Spam Offline Object",
                binaryBucket = Messages.encodeInventoryOfferBucket(assetType = 6, objectId = unloadedItemId),
                offline = 1,
            )

            val declineIm = sim.activitySignal.awaitValue(what = "muted offline decline IM") {
                sim.imsReceived.firstOrNull { it.sessionId == offerId && it.dialog == ImDialog.INVENTORY_DECLINED }
            }
            assertEquals(mutedGiver, declineIm.toAgentId)
            val movedItem = sim.activitySignal.awaitValue(what = "muted offline item moved to trash") {
                sim.movedItems.firstOrNull { it.first == unloadedItemId }
            }
            assertEquals(trashFolder, movedItem.second)
            assertEquals(1, fetchItemCalls.get())

            s.logout()
            sc.cancel()
        }
    }

    @Test
    fun decliningUnloadedOfflineFolderOfferFetchesCandidateParentFoldersAndMovesFolderToTrash() = runBlocking {
        GroupTestSim().use { sim ->
            val unloadedFolderId = UUID.randomUUID()
            val fetchItemCalls = AtomicInteger(0)
            val fetchedFolderIds = CopyOnWriteArrayList<UUID>()
            val capHttp = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = when (url) {
                    "http://127.0.0.1/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "FetchInventory2" to "http://127.0.0.1/fetch-items",
                                "FetchInventoryDescendents2" to "http://127.0.0.1/fetch-folders",
                            ),
                        ).toByteArray(),
                    )

                    "http://127.0.0.1/fetch-items" -> {
                        fetchItemCalls.incrementAndGet()
                        HttpResponse(200, Llsd.toXml(mapOf("items" to emptyList<Any>())).toByteArray())
                    }

                    "http://127.0.0.1/fetch-folders" -> {
                        val reqMap = Llsd.parseXml(body).asLlsdMap()
                        val reqFolders = (reqMap?.get("folders") as? List<*>)
                            ?.mapNotNull { it.asLlsdMap()?.get("folder_id") as? UUID }
                            .orEmpty()
                        fetchedFolderIds.addAll(reqFolders)
                        val responseFolders = reqFolders.map { fid ->
                            val categories = if (fid == invRoot) {
                                listOf(
                                    mapOf(
                                        "category_id" to trashFolder,
                                        "parent_id" to invRoot,
                                        "name" to "Trash",
                                        "type_default" to 14,
                                        "version" to 1,
                                    ),
                                    mapOf(
                                        "category_id" to objectsFolder,
                                        "parent_id" to invRoot,
                                        "name" to "Objects",
                                        "type_default" to 6,
                                        "version" to 1,
                                    ),
                                    mapOf(
                                        "category_id" to unloadedFolderId,
                                        "parent_id" to invRoot,
                                        "name" to "Unloaded Offline Folder",
                                        "type_default" to -1,
                                        "version" to 1,
                                    ),
                                )
                            } else {
                                emptyList()
                            }
                            mapOf(
                                "folder_id" to fid,
                                "categories" to categories,
                                "items" to emptyList<Any>(),
                            )
                        }
                        HttpResponse(200, Llsd.toXml(mapOf("folders" to responseFolders)).toByteArray())
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s = ViewerSession(capHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim, seedCap = "http://127.0.0.1/seed"))
            val _ = s.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }

            val giver = UUID.randomUUID()
            val offerId = UUID.randomUUID()
            sim.injectIm(
                fromId = giver,
                fromName = "Offline Folder Giver",
                dialog = ImDialog.INVENTORY_OFFERED,
                sessionId = offerId,
                message = "Unloaded Offline Folder",
                binaryBucket = Messages.encodeInventoryOfferBucket(assetType = 8, objectId = unloadedFolderId),
                offline = 1,
            )
            val offer = s.offers.awaitStateValue(what = "offline folder offer") { list ->
                list.filterIsInstance<PendingOffer.InventoryOffer>().firstOrNull { it.id == offerId }
            }

            s.declineOffer(offer)

            val movedFolder = sim.activitySignal.awaitValue(what = "unloaded offline folder moved to trash") {
                sim.movedFolders.firstOrNull { it.first == unloadedFolderId }
            }
            assertEquals(trashFolder, movedFolder.second)
            assertEquals("Folder offers must not query FetchInventory2", 0, fetchItemCalls.get())
            assertTrue("Expected root folder to be fetched for assetType == 8", invRoot in fetchedFolderIds)

            s.logout()
            sc.cancel()
        }
    }

    @Test
    fun slowOfflineDeclinedOfferLookupDoesNotExpireBeforeResponseArrives() = runBlocking {
        GroupTestSim().use { sim ->
            val nowMs = AtomicLong(2_000_000L)
            val unloadedItemId = UUID.randomUUID()
            val lookupStarted = CompletableDeferred<Unit>()
            val releaseResponse = CompletableDeferred<Unit>()
            val capHttp = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = when (url) {
                    "http://127.0.0.1/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("FetchInventory2" to "http://127.0.0.1/fetch-items")).toByteArray(),
                    )

                    "http://127.0.0.1/fetch-items" -> {
                        val _ = lookupStarted.complete(Unit)
                        releaseResponse.await()
                        HttpResponse(
                            200,
                            Llsd.toXml(
                                mapOf(
                                    "items" to listOf(
                                        mapOf(
                                            "item_id" to unloadedItemId,
                                            "parent_id" to objectsFolder,
                                            "owner_id" to sim.agent,
                                            "name" to "Slow Offline Gift",
                                            "desc" to "",
                                            "type" to 6,
                                            "inv_type" to 6,
                                        ),
                                    ),
                                ),
                            ).toByteArray(),
                        )
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s = ViewerSession(
                http = capHttp,
                scope = sc,
                clock = { nowMs.get() },
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            s.connect(login(sim, seedCap = "http://127.0.0.1/seed"))
            val _ = s.capabilities.awaitStateValue(what = "FetchInventory2 cap") { it["FetchInventory2"] }

            val giver = UUID.randomUUID()
            val offerId = UUID.randomUUID()
            sim.injectIm(
                fromId = giver,
                fromName = "Slow Offline Giver",
                dialog = ImDialog.INVENTORY_OFFERED,
                sessionId = offerId,
                message = "Slow Offline Gift",
                binaryBucket = Messages.encodeInventoryOfferBucket(assetType = 6, objectId = unloadedItemId),
                offline = 1,
            )
            val offer = s.offers.awaitStateValue(what = "slow offline item offer") { list ->
                list.filterIsInstance<PendingOffer.InventoryOffer>().firstOrNull { it.id == offerId }
            }

            s.declineOffer(offer)
            lookupStarted.await()
            // Advance clock beyond the 60s TTL while the lookup is still in flight.
            nowMs.addAndGet(ViewerSession.PENDING_DECLINED_OFFER_TTL_MS + 10_000L)
            val _ = releaseResponse.complete(Unit)

            val movedItem = sim.activitySignal.awaitValue(what = "slow offline item moved to trash") {
                sim.movedItems.firstOrNull { it.first == unloadedItemId }
            }
            assertEquals(trashFolder, movedItem.second)

            s.logout()
            sc.cancel()
        }
    }

    @Test
    fun decliningUnloadedOfflineOfferResolvingToLibraryItemNeverTrashesIt() = runBlocking {
        GroupTestSim().use { sim ->
            val libRootId = UUID.fromString("f1f1f1f1-0000-4000-8000-000000000001")
            val libOwnerId = UUID.fromString("f1f1f1f1-0000-4000-8000-000000000002")
            val libObjectsFolderId = UUID.fromString("f1f1f1f1-0000-4000-8000-000000000003")
            val unloadedLibItemId = UUID.fromString("f1f1f1f1-0000-4000-8000-000000000004")
            val libSkeleton = listOf(
                InventoryFolder(libRootId, Messages.NULL_UUID, "Library", typeDefault = 8, version = 1),
                InventoryFolder(libObjectsFolderId, libRootId, "Library Objects", typeDefault = -1, version = 1),
            )
            val fetchFolderCalls = AtomicInteger(0)
            val capHttp = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = when (url) {
                    "http://127.0.0.1/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "FetchInventory2" to "http://127.0.0.1/fetch-items",
                                "FetchInventoryDescendents2" to "http://127.0.0.1/fetch-folders",
                            ),
                        ).toByteArray(),
                    )

                    "http://127.0.0.1/fetch-items" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "items" to listOf(
                                    mapOf(
                                        "item_id" to unloadedLibItemId,
                                        "parent_id" to libObjectsFolderId,
                                        "owner_id" to libOwnerId,
                                        "name" to "Unloaded Library Item",
                                        "desc" to "",
                                        "type" to 6,
                                        "inv_type" to 6,
                                    ),
                                ),
                            ),
                        ).toByteArray(),
                    )

                    "http://127.0.0.1/fetch-folders" -> {
                        fetchFolderCalls.incrementAndGet()
                        HttpResponse(200, Llsd.toXml(mapOf("folders" to emptyList<Any>())).toByteArray())
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s = ViewerSession(capHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(
                login(
                    sim = sim,
                    seedCap = "http://127.0.0.1/seed",
                    libraryRootId = libRootId,
                    libraryOwnerId = libOwnerId,
                    librarySkeleton = libSkeleton,
                ),
            )
            val _ = s.capabilities.awaitStateValue(what = "FetchInventory2 cap") { it["FetchInventory2"] }

            val giver = UUID.randomUUID()
            val offerId = UUID.randomUUID()
            sim.injectIm(
                fromId = giver,
                fromName = "Spoofed Library Offer",
                dialog = ImDialog.INVENTORY_OFFERED,
                sessionId = offerId,
                message = "Library Item",
                binaryBucket = Messages.encodeInventoryOfferBucket(assetType = 6, objectId = unloadedLibItemId),
                offline = 1,
            )
            val offer = s.offers.awaitStateValue(what = "spoofed library offer") { list ->
                list.filterIsInstance<PendingOffer.InventoryOffer>().firstOrNull { it.id == offerId }
            }

            s.declineOffer(offer)
            val resolvedItem = s.inventory.awaitStateValue(what = "library item resolved") { it.findItem(unloadedLibItemId) }
            assertTrue(s.inventory.value.isLibraryItem(resolvedItem))
            delay(150)
            assertTrue("Library item resolved via FetchInventory2 must never be trashed", sim.movedItems.isEmpty())
            assertEquals("Resolved library item must not trigger folder fallback", 0, fetchFolderCalls.get())

            s.logout()
            sc.cancel()
        }
    }

    @Test
    fun groupNoticeSummaryAttachmentTypeLabelReflectsAttachmentAndAssetType() {
        val groupId = UUID.fromString("00000000-0000-0000-0000-000000000100")
        val noAttachment = app.linkpoint.core.model.GroupNoticeSummary(
            groupId = groupId,
            noticeId = UUID.fromString("00000000-0000-0000-0000-000000000101"),
            timestamp = 1_700_000_000L,
            fromName = "Alice",
            subject = "Plain notice",
            hasAttachment = false,
            assetType = 7,
        )
        val notecardAttachment = noAttachment.copy(
            noticeId = UUID.fromString("00000000-0000-0000-0000-000000000102"),
            hasAttachment = true,
            assetType = 7,
        )
        val landmarkAttachment = noAttachment.copy(
            noticeId = UUID.fromString("00000000-0000-0000-0000-000000000103"),
            hasAttachment = true,
            assetType = 3,
        )
        val objectAttachment = noAttachment.copy(
            noticeId = UUID.fromString("00000000-0000-0000-0000-000000000104"),
            hasAttachment = true,
            assetType = 6,
        )
        val unknownAttachment = noAttachment.copy(
            noticeId = UUID.fromString("00000000-0000-0000-0000-000000000105"),
            hasAttachment = true,
            assetType = 255,
        )

        assertEquals(null, noAttachment.attachmentTypeLabel)
        assertEquals("Notecard", notecardAttachment.attachmentTypeLabel)
        assertEquals("Landmark", landmarkAttachment.attachmentTypeLabel)
        assertEquals("Object", objectAttachment.attachmentTypeLabel)
        assertEquals("Item", unknownAttachment.attachmentTypeLabel)
    }
}
