package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.BuyObjectResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.PaymentDirection
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

class InventoryStreamingAndShoppingTest {

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val objectsId = UUID.fromString("00000000-0000-4000-8000-000000000006")
    private val receivedId = UUID.fromString("00000000-0000-4000-8000-000000000050")
    private val createdFolderId = UUID.fromString("00000000-0000-4000-8000-000000000099")

    private fun buildLogin(sim: FakeSim, seedUrl: String) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 77,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = seedUrl,
        firstName = "Shopper",
        lastName = "Tester",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = rootId.toString(),
        inventorySkeleton = listOf(
            InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1),
            InventoryFolder(objectsId, rootId, "Objects", 6, 1),
            InventoryFolder(receivedId, rootId, "Received Items", 50, 1),
        ),
        mfaHash = null,
        raw = emptyMap(),
    )

    @Test
    fun rezObjectPacksAuthenticMetadataAndNonZeroCrc32() {
        val agentId = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val sessionId = UUID.fromString("66666666-7777-8888-9999-aaaaaaaaaaaa")
        val itemId = UUID.fromString("aaaaaaaa-1111-4111-8111-111111111111")
        val folderId = objectsId
        val creatorId = UUID.fromString("bbbbbbbb-2222-4222-8222-222222222222")
        val groupId = UUID.fromString("cccccccc-3333-4333-8333-333333333333")
        val assetId = UUID.fromString("dddddddd-4444-4444-8444-444444444444")

        val item = InventoryItem(
            id = itemId,
            parentId = folderId,
            name = "Cyberpunk Box",
            assetType = 6,
            invType = 6,
            description = "Unpack me",
            assetId = assetId,
            flags = 0x10,
            creatorId = creatorId,
            ownerId = agentId,
            groupId = groupId,
            groupOwned = false,
            baseMask = 0x0008C000L,
            ownerMask = 0x0008C000L,
            groupMask = 0x00008000L,
            everyoneMask = 0x00000000L,
            nextOwnerMask = 0x00008000L,
            saleType = 2,
            salePrice = 250,
            creationDate = 1710000000,
        )
        val crc = item.effectiveCrc32
        assertNotEquals(0L, crc)

        val activeGroupId = UUID.randomUUID()
        val out = Messages.rezObject(
            agentId = agentId,
            sessionId = sessionId,
            itemId = item.id,
            folderId = item.parentId,
            assetId = assetId,
            invType = item.invType,
            assetType = item.assetType,
            rayStart = Vec3(128f, 128f, 25.5f),
            rayEnd = Vec3(130f, 128f, 25f),
            name = item.name,
            description = item.description,
            agentGroupId = activeGroupId,
            itemGroupId = item.groupId,
            creatorId = item.creatorId,
            ownerId = item.ownerId,
            baseMask = item.baseMask,
            ownerMask = item.ownerMask,
            groupMask = item.groupMask,
            everyoneMask = item.everyoneMask,
            nextOwnerMask = item.nextOwnerMask,
            groupOwned = item.groupOwned,
            flags = item.flags,
            saleType = item.saleType,
            salePrice = item.salePrice,
            creationDate = item.creationDate,
            crc32 = crc,
        )
        assertEquals(Msg.RezObject, out.id)
        val r = WireReader(out.body)
        assertEquals(agentId, r.uuid())
        assertEquals(sessionId, r.uuid())
        assertEquals(activeGroupId, r.uuid())
        // RezData
        assertEquals(Messages.NULL_UUID, r.uuid()) // FromTaskID
        assertEquals(1, r.u8()) // BypassRaycast
        r.vec3()
        r.vec3() // RayStart, RayEnd
        assertEquals(Messages.NULL_UUID, r.uuid()) // RayTargetID
        assertEquals(0, r.u8()) // RayEndIsIntersection
        assertEquals(0, r.u8()) // RezSelected
        assertEquals(0, r.u8()) // RemoveItem
        assertEquals(0x10L, r.u32()) // ItemFlags
        assertEquals(0x00008000L, r.u32()) // RezData GroupMask
        assertEquals(0L, r.u32()) // RezData EveryoneMask
        assertEquals(0x00008000L, r.u32()) // RezData NextOwnerMask
        // InventoryData
        assertEquals(itemId, r.uuid())
        assertEquals(folderId, r.uuid())
        assertEquals(creatorId, r.uuid())
        assertEquals(agentId, r.uuid())
        assertEquals(groupId, r.uuid())
        assertEquals(0x0008C000L, r.u32()) // BaseMask
        assertEquals(0x0008C000L, r.u32()) // OwnerMask
        assertEquals(0x00008000L, r.u32()) // GroupMask
        assertEquals(0L, r.u32()) // EveryoneMask
        assertEquals(0x00008000L, r.u32()) // NextOwnerMask
        assertFalse(r.bool()) // GroupOwned
        val txId = r.uuid() // TransactionID
        assertNotEquals(Messages.NULL_UUID, txId)
        assertNotEquals(assetId, txId)
        assertEquals(6, r.u8()) // Type
        assertEquals(6, r.u8()) // InvType
        assertEquals(0x10L, r.u32()) // Flags
        assertEquals(2, r.u8()) // SaleType
        assertEquals(250, r.s32()) // SalePrice
        assertEquals("Cyberpunk Box", r.str1())
        assertEquals("Unpack me", r.str1())
        assertEquals(1710000000, r.s32())
        assertEquals(crc, r.u32())
        assertEquals(0, r.remaining)
    }

    @Test
    fun messagesParseDecodesUpdateCreateInventoryItemAndBulkUpdateInventory() {
        val agentId = UUID.randomUUID()
        val txId = UUID.randomUUID()
        val itemId = UUID.randomUUID()
        val folderId = UUID.randomUUID()
        val creatorId = UUID.randomUUID()
        val assetId = UUID.randomUUID()

        val uciBytes = WireWriter()
            .uuid(agentId)
            .bool(true)
            .uuid(txId)
            .u8(1)
            .uuid(itemId)
            .uuid(folderId)
            .u32(42L) // CallbackID
            .uuid(creatorId)
            .uuid(agentId)
            .uuid(Messages.NULL_UUID)
            .u32(0x7FFFFFFFL)
            .u32(0x0008C000L)
            .u32(0L)
            .u32(0L)
            .u32(0x00008000L)
            .bool(false)
            .uuid(assetId)
            .u8(6) // Object
            .u8(6)
            .u32(3L)
            .u8(2)
            .s32(150)
            .str1("Jacket [M]")
            .str1("Mesh jacket")
            .s32(1700001234)
            .u32(0x12345678L)
            .toByteArray()

        val parsedUci = Messages.parse(Msg.UpdateCreateInventoryItem, uciBytes) as Incoming.UpdateCreateInventoryItem
        assertEquals(agentId, parsedUci.agentId)
        assertTrue(parsedUci.simApproved)
        assertEquals(txId, parsedUci.transactionId)
        assertEquals(listOf(42L), parsedUci.callbackIds)
        assertEquals(1, parsedUci.items.size)
        val uciItem = parsedUci.items.single()
        assertEquals(itemId, uciItem.id)
        assertEquals(folderId, uciItem.parentId)
        assertEquals(creatorId, uciItem.creatorId)
        assertEquals(assetId, uciItem.assetId)
        assertEquals(0x00008000L, uciItem.nextOwnerMask)
        assertEquals(2, uciItem.saleType)
        assertEquals(150, uciItem.salePrice)
        assertEquals("Jacket [M]", uciItem.name)
        assertEquals(1700001234, uciItem.creationDate)
        assertEquals(0x12345678L, uciItem.crc32)

        val bulkFolderId = UUID.randomUUID()
        val bulkItemId = UUID.randomUUID()
        val bulkBytes = WireWriter()
            .uuid(agentId)
            .uuid(txId)
            .u8(1) // FolderData count
            .uuid(bulkFolderId)
            .uuid(receivedId)
            .u8((-1) and 0xFF) // FT_NONE = -1 (S8)
            .str1("Cyberpunk Jacket Vendor")
            .u8(1) // ItemData count
            .uuid(bulkItemId)
            .u32(99L) // CallbackID precedes FolderID in BulkUpdateInventory
            .uuid(bulkFolderId)
            .uuid(creatorId)
            .uuid(agentId)
            .uuid(Messages.NULL_UUID)
            .u32(0x7FFFFFFFL)
            .u32(0x0008C000L)
            .u32(0L)
            .u32(0L)
            .u32(0x0000C000L)
            .bool(false)
            .uuid(assetId)
            .u8(7) // Notecard
            .u8(7)
            .u32(0L)
            .u8(0)
            .s32(0)
            .str1("Styling Guide")
            .str1("Tips")
            .s32(1700005678)
            .u32(0x87654321L)
            .toByteArray()

        val parsedBulk = Messages.parse(Msg.BulkUpdateInventory, bulkBytes) as Incoming.BulkUpdateInventory
        assertEquals(agentId, parsedBulk.agentId)
        assertEquals(txId, parsedBulk.transactionId)
        assertEquals(1, parsedBulk.folders.size)
        assertEquals(bulkFolderId, parsedBulk.folders[0].id)
        assertEquals(receivedId, parsedBulk.folders[0].parentId)
        assertEquals(-1, parsedBulk.folders[0].typeDefault)
        assertEquals("Cyberpunk Jacket Vendor", parsedBulk.folders[0].name)

        assertEquals(listOf(99L), parsedBulk.callbackIds)
        assertEquals(1, parsedBulk.items.size)
        val bulkItem = parsedBulk.items[0]
        assertEquals(bulkItemId, bulkItem.id)
        assertEquals(bulkFolderId, bulkItem.parentId)
        assertEquals(assetId, bulkItem.assetId)
        assertEquals(7, bulkItem.assetType)
        assertEquals("Styling Guide", bulkItem.name)
        assertEquals(0x0000C000L, bulkItem.nextOwnerMask)
        assertEquals(0x87654321L, bulkItem.crc32)
    }

    private fun WireWriter.writeInventoryItemBlock(
        itemId: UUID,
        folderId: UUID,
        callbackId: Long,
        callbackBeforeFolder: Boolean,
        creatorId: UUID,
        ownerId: UUID,
        assetId: UUID,
        assetType: Int,
        invType: Int,
        name: String,
        description: String,
        crc: Long,
    ): WireWriter {
        val base = uuid(itemId)
        val withOrder = if (callbackBeforeFolder) {
            base.u32(callbackId).uuid(folderId)
        } else {
            base.uuid(folderId).u32(callbackId)
        }
        return withOrder
            .uuid(creatorId)
            .uuid(ownerId)
            .uuid(Messages.NULL_UUID)
            .u32(0x7FFFFFFFL)
            .u32(0x0008C000L)
            .u32(0L)
            .u32(0L)
            .u32(0x00008000L)
            .bool(false)
            .uuid(assetId)
            .u8(assetType and 0xFF)
            .u8(invType and 0xFF)
            .u32(0L)
            .u8(0)
            .s32(0)
            .str1(name)
            .str1(description)
            .s32(1700000000)
            .u32(crc)
    }

    @Test
    fun messagesParseDecodesMultiItemNullAssetAndTruncatedInventoryBlocks() {
        val agentId = UUID.randomUUID()
        val txId = UUID.randomUUID()
        val creatorId = UUID.randomUUID()
        val folderA = UUID.randomUUID()
        val folderB = UUID.randomUUID()
        val item1 = UUID.randomUUID()
        val item2 = UUID.randomUUID()
        val asset1 = UUID.randomUUID()

        // Multi-item UpdateCreateInventoryItem with NULL_UUID asset on second item
        val multiUciBytes = WireWriter()
            .uuid(agentId)
            .bool(true)
            .uuid(txId)
            .u8(2)
            .writeInventoryItemBlock(
                itemId = item1,
                folderId = folderA,
                callbackId = 101L,
                callbackBeforeFolder = false,
                creatorId = creatorId,
                ownerId = agentId,
                assetId = asset1,
                assetType = 6,
                invType = 6,
                name = "Item One",
                description = "First",
                crc = 0x11111111L,
            )
            .writeInventoryItemBlock(
                itemId = item2,
                folderId = folderB,
                callbackId = 202L,
                callbackBeforeFolder = false,
                creatorId = creatorId,
                ownerId = agentId,
                assetId = Messages.NULL_UUID,
                assetType = 7,
                invType = 7,
                name = "Item Two",
                description = "No asset",
                crc = 0x22222222L,
            )
            .toByteArray()

        val parsedMultiUci = Messages.parse(Msg.UpdateCreateInventoryItem, multiUciBytes) as Incoming.UpdateCreateInventoryItem
        assertEquals(listOf(101L, 202L), parsedMultiUci.callbackIds)
        assertEquals(2, parsedMultiUci.items.size)
        assertEquals(item1, parsedMultiUci.items[0].id)
        assertEquals(folderA, parsedMultiUci.items[0].parentId)
        assertEquals(asset1, parsedMultiUci.items[0].assetId)
        assertEquals(item2, parsedMultiUci.items[1].id)
        assertEquals(folderB, parsedMultiUci.items[1].parentId)
        assertNull(parsedMultiUci.items[1].assetId)

        // Multi-item BulkUpdateInventory with NULL_UUID asset on first item
        val multiBulkBytes = WireWriter()
            .uuid(agentId)
            .uuid(txId)
            .u8(0) // FolderData count
            .u8(2) // ItemData count
            .writeInventoryItemBlock(
                itemId = item1,
                folderId = folderA,
                callbackId = 303L,
                callbackBeforeFolder = true,
                creatorId = creatorId,
                ownerId = agentId,
                assetId = Messages.NULL_UUID,
                assetType = 7,
                invType = 7,
                name = "Bulk Null Asset",
                description = "First bulk",
                crc = 0x33333333L,
            )
            .writeInventoryItemBlock(
                itemId = item2,
                folderId = folderB,
                callbackId = 404L,
                callbackBeforeFolder = true,
                creatorId = creatorId,
                ownerId = agentId,
                assetId = asset1,
                assetType = 6,
                invType = 6,
                name = "Bulk Real Asset",
                description = "Second bulk",
                crc = 0x44444444L,
            )
            .toByteArray()

        val parsedMultiBulk = Messages.parse(Msg.BulkUpdateInventory, multiBulkBytes) as Incoming.BulkUpdateInventory
        assertEquals(listOf(303L, 404L), parsedMultiBulk.callbackIds)
        assertEquals(2, parsedMultiBulk.items.size)
        assertEquals(item1, parsedMultiBulk.items[0].id)
        assertEquals(folderA, parsedMultiBulk.items[0].parentId)
        assertNull(parsedMultiBulk.items[0].assetId)
        assertEquals(item2, parsedMultiBulk.items[1].id)
        assertEquals(folderB, parsedMultiBulk.items[1].parentId)
        assertEquals(asset1, parsedMultiBulk.items[1].assetId)

        // Truncated second item block (mid-block IllegalArgumentException) preserves first item & callbackId
        val truncatedUciBytes = WireWriter()
            .uuid(agentId)
            .bool(true)
            .uuid(txId)
            .u8(2)
            .writeInventoryItemBlock(
                itemId = item1,
                folderId = folderA,
                callbackId = 505L,
                callbackBeforeFolder = false,
                creatorId = creatorId,
                ownerId = agentId,
                assetId = asset1,
                assetType = 6,
                invType = 6,
                name = "Complete Item",
                description = "Survives truncation",
                crc = 0x55555555L,
            )
            .uuid(item2) // Incomplete second item block
            .toByteArray()

        val parsedTruncatedUci = Messages.parse(Msg.UpdateCreateInventoryItem, truncatedUciBytes) as Incoming.UpdateCreateInventoryItem
        assertEquals(1, parsedTruncatedUci.items.size)
        assertEquals(listOf(505L), parsedTruncatedUci.callbackIds)
        assertEquals(item1, parsedTruncatedUci.items[0].id)

        // Truncated second item block in BulkUpdateInventory (0 remaining bytes after first item)
        val eofBulkBytes = WireWriter()
            .uuid(agentId)
            .uuid(txId)
            .u8(0) // FolderData count
            .u8(2) // Claims 2 items, only 1 encoded
            .writeInventoryItemBlock(
                itemId = item1,
                folderId = folderA,
                callbackId = 606L,
                callbackBeforeFolder = true,
                creatorId = creatorId,
                ownerId = agentId,
                assetId = asset1,
                assetType = 6,
                invType = 6,
                name = "Only Complete Bulk Item",
                description = "Survives EOF",
                crc = 0x66666666L,
            )
            .toByteArray()

        val parsedEofBulk = Messages.parse(Msg.BulkUpdateInventory, eofBulkBytes) as Incoming.BulkUpdateInventory
        assertEquals(1, parsedEofBulk.items.size)
        assertEquals(listOf(606L), parsedEofBulk.callbackIds)
        assertEquals(item1, parsedEofBulk.items[0].id)

        // Truncated FolderData in BulkUpdateInventory gates ItemData decoding
        val truncatedFolderBulkBytes = WireWriter()
            .uuid(agentId)
            .uuid(txId)
            .u8(2) // Claims 2 folders, second is truncated
            .uuid(folderA)
            .uuid(receivedId)
            .u8((-1) and 0xFF)
            .str1("Complete Folder")
            .uuid(folderB) // Incomplete second folder
            .toByteArray()

        val parsedTruncatedFolderBulk = Messages.parse(Msg.BulkUpdateInventory, truncatedFolderBulkBytes) as Incoming.BulkUpdateInventory
        assertEquals(1, parsedTruncatedFolderBulk.folders.size)
        assertEquals(folderA, parsedTruncatedFolderBulk.folders[0].id)
        assertTrue(parsedTruncatedFolderBulk.items.isEmpty())
        assertTrue(parsedTruncatedFolderBulk.callbackIds.isEmpty())
    }

    @Test
    fun sessionStreamsLiveInventoryPacketsParsesMetadataAndHardensBuyObject() = runBlocking {
        val sim = FakeSim()
        val creatorId = UUID.fromString("22222222-3333-4444-5555-666666666666")
        val fetchedItemId = UUID.fromString("33333333-4444-4555-8666-777777777777")
        val fetchedAssetId = UUID.fromString("44444444-5555-4666-8777-888888888888")
        val httpCalls = CopyOnWriteArrayList<String>()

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
            ): HttpResponse {
                httpCalls += "$method $url"
                return when {
                    url == "http://sim.test/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "FetchInventoryDescendents2" to "http://sim.test/fetch",
                                "InventoryAPIv3" to "http://sim.test/ais",
                            ),
                        ).toByteArray(),
                    )

                    url == "http://sim.test/fetch" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "folders" to listOf(
                                    mapOf(
                                        "folder_id" to objectsId,
                                        "categories" to emptyList<Any>(),
                                        "items" to listOf(
                                            mapOf(
                                                "item_id" to fetchedItemId,
                                                "parent_id" to objectsId,
                                                "name" to "Vendor Box",
                                                "desc" to "Boxed outfit",
                                                "type" to 6,
                                                "inv_type" to 6,
                                                "asset_id" to fetchedAssetId,
                                                "flags" to 2,
                                                "created_at" to 1712345678,
                                                "permissions" to mapOf(
                                                    "creator_id" to creatorId,
                                                    "owner_id" to sim.agent,
                                                    "group_id" to Messages.NULL_UUID,
                                                    "is_owner_group" to false,
                                                    "base_mask" to 0x0008C000,
                                                    "owner_mask" to 0x0008C000,
                                                    "group_mask" to 0,
                                                    "everyone_mask" to 0,
                                                    "next_owner_mask" to 0x00008000,
                                                ),
                                                "sale_info" to mapOf(
                                                    "sale_type" to "copy",
                                                    "sale_price" to 199,
                                                ),
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ).toByteArray(),
                    )

                    url.startsWith("http://sim.test/ais/") && method == "POST" -> HttpResponse(
                        201,
                        """{"_embedded":{"categories":[{"category_id":"$createdFolderId","name":"Jacket Vendor"}]}}"""
                            .toByteArray(Charsets.UTF_8),
                    )

                    else -> HttpResponse(404, ByteArray(0))
                }
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        try {
            session.connect(buildLogin(sim, "http://sim.test/seed"))
            val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2") {
                "FetchInventoryDescendents2" in it
            }

            // 1. fetchInventoryFolder parses full metadata & CRC32
            session.fetchInventoryFolder(objectsId)
            val fetched = session.inventory.value.items[objectsId].orEmpty().single()
            assertEquals(creatorId, fetched.creatorId)
            assertEquals(sim.agent, fetched.ownerId)
            assertEquals(0x0008C000L, fetched.ownerMask)
            assertEquals(0x00008000L, fetched.nextOwnerMask)
            assertEquals(2, fetched.saleType)
            assertEquals(199, fetched.salePrice)
            assertEquals(1712345678, fetched.creationDate)
            assertNotEquals(0L, fetched.crc32)

            // 2. Live UpdateCreateInventoryItem merges into _inventory and emits inventoryDeliveries
            val deliveredItemId = UUID.randomUUID()
            val deliveries = session.inventoryDeliveries.recordIn(scope)
            val uciPayload = WireWriter()
                .uuid(sim.agent)
                .bool(true)
                .uuid(UUID.randomUUID())
                .u8(1)
                .uuid(deliveredItemId)
                .uuid(receivedId)
                .u32(1L)
                .uuid(creatorId)
                .uuid(sim.agent)
                .uuid(Messages.NULL_UUID)
                .u32(0x7FFFFFFFL).u32(0x7FFFFFFFL).u32(0L).u32(0L).u32(0x00008000L)
                .bool(false)
                .uuid(UUID.randomUUID())
                .u8(6).u8(6)
                .u32(0L).u8(0).s32(0)
                .str1("Live Delivered Jacket").str1("")
                .s32(1712345679).u32(0xCAFEBABEL)
                .toByteArray()
            sim.inject(app.linkpoint.core.net.Outgoing(Msg.UpdateCreateInventoryItem, uciPayload, true))

            val delivery = deliveries.awaitStateValue(what = "inventory delivery") { it.firstOrNull() }
            assertTrue(receivedId in delivery.folderIds)
            assertTrue(session.inventory.value.items[receivedId].orEmpty().any { it.id == deliveredItemId && it.name == "Live Delivered Jacket" })

            // 3. Balance check blocks unaffordable buyObjectAsync without sending ObjectBuy
            val balPayload = WireWriter()
                .uuid(sim.agent)
                .uuid(Messages.NULL_UUID)
                .bool(true)
                .s32(100) // L$100 balance
                .s32(0).s32(0)
                .str1("")
                .toByteArray()
            sim.inject(app.linkpoint.core.net.Outgoing(Msg.MoneyBalanceReply, balPayload, true))
            val _ = session.balance.awaitState(what = "balance 100") { it == 100 }

            val rejected = session.buyObjectAsync(localId = 500L, saleType = 2, salePrice = 250, objectName = "Expensive Jacket")
            assertTrue(rejected is BuyObjectResult.InsufficientBalance)
            assertTrue(sim.received.none { it == Msg.ObjectBuy })

            // 4. Affordable Contents sale creates named folder via InventoryRepository, logs PaymentNotice, and sends ObjectBuy + MoneyBalanceRequest
            val sent = session.buyObjectAsync(localId = 501L, saleType = 3, salePrice = 80, objectName = "Jacket Vendor")
            assertTrue(sent is BuyObjectResult.Sent)
            val sentResult = sent as BuyObjectResult.Sent
            assertEquals(createdFolderId, sentResult.destinationFolderId)
            assertNotNull(sentResult.notice)
            assertEquals(PaymentDirection.OUTGOING, sentResult.notice?.direction)
            assertEquals(80, sentResult.notice?.amount)

            val buyBody = sim.awaitPacket(Msg.ObjectBuy)
            val br = WireReader(buyBody)
            br.uuid()
            br.uuid()
            br.uuid() // AgentID, SessionID, GroupID
            assertEquals(createdFolderId, br.uuid()) // CategoryID is the newly created folder
            assertEquals(1, br.u8())
            assertEquals(501L, br.u32())
            assertEquals(3, br.u8())
            assertEquals(80, br.s32())
            assertTrue(sim.received.any { it == Msg.MoneyBalanceRequest })

            // 5. ObjectProperties resets saleType to 0 after Original sale (does not latch old saleType)
            val saleObjId = UUID.randomUUID()
            fun sendObjProps(saleType: Int, salePrice: Int) {
                val w = WireWriter()
                    .u8(1)
                    .uuid(saleObjId)
                    .uuid(creatorId).uuid(sim.agent).uuid(Messages.NULL_UUID)
                    .u64(0L)
                    .u32(0x7FFFFFFFL).u32(0x7FFFFFFFL).u32(0L).u32(0L).u32(0x7FFFFFFFL)
                    .s32(0) // OwnershipCost
                    .u8(saleType).s32(salePrice)
                    .u8(0).u8(0).u8(0) // AggregatePerms, AggregatePermTextures, AggregatePermTexturesOwner
                    .u32(0L) // Category
                    .s16(0) // InventorySerial
                    .uuid(Messages.NULL_UUID).uuid(Messages.NULL_UUID).uuid(Messages.NULL_UUID).uuid(Messages.NULL_UUID) // ItemID, FolderID, FromTaskID, LastOwnerID
                    .str1("Original Vase").str1("").str1("").str1("")
                    .bin1(ByteArray(0))
                sim.inject(app.linkpoint.core.net.Outgoing(Msg.ObjectProperties, w.toByteArray(), true))
            }
            sendObjProps(saleType = 1, salePrice = 50)
            val _ = session.objectProperties.awaitStateValue(what = "for-sale ObjectProperties") {
                it[saleObjId]?.takeIf { p -> p.saleType == 1 && p.salePrice == 50 }
            }
            sendObjProps(saleType = 0, salePrice = 0)
            val resetProps = session.objectProperties.awaitStateValue(what = "reset ObjectProperties") {
                it[saleObjId]?.takeIf { p -> p.saleType == 0 && p.salePrice == 0 }
            }
            assertFalse(resetProps.isForSale)
        } finally {
            val _ = runCatching { session.logout() }
            sim.close()
            scope.cancel()
        }
    }
}
