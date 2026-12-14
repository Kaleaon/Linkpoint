package app.linkpoint.core.inventory

import app.linkpoint.core.FakeSim
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.awaitState
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdList
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryItemPropertiesUpdate
import app.linkpoint.core.model.InventoryPermissions
import app.linkpoint.core.model.InventorySaleType
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.ImDialog
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.WireReader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class InventoryPermissionsAndPropertiesTest {

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val inboxId = UUID.fromString("00000000-0000-4000-8000-000000000050")
    private val userFolderId = UUID.fromString("00000000-0000-4000-8000-0000000000aa")
    private val itemId = UUID.fromString("10000000-0000-4000-8000-000000000001")
    private val noTransferItemId = UUID.fromString("10000000-0000-4000-8000-000000000002")
    private val recipientId = UUID.fromString("20000000-0000-4000-8000-000000000099")

    @Test
    fun inventoryItemPermissionBitmaskHelpersDecodeOwnerBaseNextOwnerGroupAndEveryone() {
        val copyModOnly = InventoryPermissions.PERM_COPY or InventoryPermissions.PERM_MODIFY
        val transOnly = InventoryPermissions.PERM_TRANSFER
        val item = InventoryItem(
            id = itemId,
            parentId = userFolderId,
            name = "Mesh Jacket - Onyx",
            assetType = 5,
            invType = 18,
            description = "Tailored jacket",
            assetId = UUID.randomUUID(),
            baseMask = copyModOnly or InventoryPermissions.PERM_TRANSFER,
            ownerMask = copyModOnly,
            groupMask = InventoryPermissions.PERM_COPY,
            everyoneMask = 0L,
            nextOwnerMask = transOnly,
        )

        assertTrue(item.canOwnerCopy)
        assertTrue(item.canOwnerModify)
        assertFalse(item.canOwnerTransfer)
        assertTrue(item.canBaseCopy)
        assertTrue(item.canBaseModify)
        assertTrue(item.canBaseTransfer)
        assertFalse(item.canNextOwnerCopy)
        assertFalse(item.canNextOwnerModify)
        assertTrue(item.canNextOwnerTransfer)
        assertTrue(item.canGroupCopy)
        assertFalse(item.canGroupModify)
        assertFalse(item.canGroupTransfer)
        assertFalse(item.canEveryoneCopy)
        assertEquals(copyModOnly, item.effectiveAllowedMask())
        assertEquals("Copy · Mod · No Trans", item.permissionSummary())
    }

    @Test
    fun encodeInventoryOfferBucketEncodesSingleItemAndCategoryFolder() {
        val itemBucket = Messages.encodeInventoryOfferBucket(assetType = 3, objectId = itemId)
        val parsedItem = Messages.parseInventoryOfferBucket(itemBucket)
        assertEquals(17, itemBucket.size)
        assertEquals(3, parsedItem.assetType)
        assertEquals(itemId, parsedItem.objectId)

        val folderBucket = Messages.encodeInventoryOfferBucket(assetType = 8, objectId = userFolderId)
        val parsedFolder = Messages.parseInventoryOfferBucket(folderBucket)
        assertEquals(17, folderBucket.size)
        assertEquals(8, parsedFolder.assetType)
        assertEquals(userFolderId, parsedFolder.objectId)
    }

    @Test
    fun updateInventoryItemEncodesWirePacketWithCrc() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val item = InventoryItem(
            id = itemId,
            parentId = userFolderId,
            name = "Club Landmark",
            assetType = 3,
            invType = 3,
            description = "Updated description",
            assetId = UUID.randomUUID(),
            creatorId = agentId,
            ownerId = agentId,
            baseMask = InventoryPermissions.PERM_ALL,
            ownerMask = InventoryPermissions.PERM_ALL,
            groupMask = InventoryPermissions.PERM_COPY,
            everyoneMask = 0L,
            nextOwnerMask = InventoryPermissions.PERM_COPY or InventoryPermissions.PERM_TRANSFER,
            saleType = InventorySaleType.COPY,
            salePrice = 250,
            creationDate = 1700000000,
        )

        val packet = Messages.updateInventoryItem(agentId, sessionId, item)
        assertEquals(Msg.UpdateInventoryItem, packet.id)
        assertTrue(packet.reliable)

        val r = WireReader(packet.body)
        assertEquals(agentId, r.uuid())
        assertEquals(sessionId, r.uuid())
        assertEquals(Messages.NULL_UUID, r.uuid()) // AgentData.TransactionID
        assertEquals(1, r.u8()) // InventoryData block count
        assertEquals(item.id, r.uuid())
        assertEquals(item.parentId, r.uuid())
        assertEquals(0L, r.u32()) // CallbackID
        assertEquals(item.creatorId, r.uuid())
        assertEquals(item.ownerId, r.uuid())
        assertEquals(item.groupId, r.uuid())
        assertEquals(item.baseMask, r.u32())
        assertEquals(item.ownerMask, r.u32())
        assertEquals(item.groupMask, r.u32())
        assertEquals(item.everyoneMask, r.u32())
        assertEquals(item.nextOwnerMask, r.u32())
        assertEquals(item.groupOwned, r.bool())
        assertEquals(Messages.NULL_UUID, r.uuid()) // InventoryData.TransactionID
        assertEquals(item.assetType, r.s8())
        assertEquals(item.invType, r.s8())
        assertEquals(item.flags.toLong() and 0xFFFFFFFFL, r.u32())
        assertEquals(item.saleType, r.u8())
        assertEquals(item.salePrice, r.s32())
        assertEquals(item.name, r.str1())
        assertEquals(item.description, r.str1())
        assertEquals(item.creationDate, r.s32())
        assertEquals(item.computeCrc32(), r.u32())
    }

    @Test
    fun aisClientPatchItemPropertiesAndRepositoryFallbackToUdp() = runBlocking {
        val calls = mutableListOf<Triple<String, String, Pair<String?, Map<String, String>>>>()
        val transport = OkHttpAisTransport { method, url, body, headers ->
            calls += Triple(method, url, body to headers)
            AisHttpResponse(200, """{"item_id":"$itemId"}""")
        }
        val aisClient = AisClient(transport, "http://grid.example/ais")
        val groupUuid = UUID.fromString("30000000-0000-4000-8000-000000000077")
        val update = InventoryItemPropertiesUpdate(
            description = "New vendor notes",
            nextOwnerMask = InventoryPermissions.PERM_COPY or InventoryPermissions.PERM_TRANSFER,
            groupMask = InventoryPermissions.PERM_COPY,
            everyoneMask = 0L,
            saleType = InventorySaleType.COPY,
            salePrice = 150,
            groupId = groupUuid,
            groupOwned = false,
        )
        val updatedItem = InventoryItem(
            id = itemId,
            parentId = userFolderId,
            name = "Demo Box",
            assetType = 6,
            invType = 6,
            description = "New vendor notes",
            assetId = null,
            groupId = groupUuid,
            nextOwnerMask = InventoryPermissions.PERM_COPY or InventoryPermissions.PERM_TRANSFER,
            groupMask = InventoryPermissions.PERM_COPY,
            everyoneMask = 0L,
            saleType = InventorySaleType.COPY,
            salePrice = 150,
        )

        val udpPackets = mutableListOf<InventoryItem>()
        val udpSource = UdpInventoryDataSource(
            packetSender = object : UdpInventoryPacketSender {
                override fun createFolder(folderId: UUID, parentId: UUID, name: String, folderType: Int) = Unit
                override fun updateFolder(folderId: UUID, parentId: UUID, name: String, folderType: Int) = Unit
                override fun moveFolder(folderId: UUID, targetFolderId: UUID) = Unit
                override fun removeFolder(folderId: UUID) = Unit
                override fun purgeFolder(folderId: UUID) = Unit
                override fun moveItem(itemId: UUID, targetFolderId: UUID, newName: String) = Unit
                override fun updateItem(item: InventoryItem) {
                    udpPackets += item
                }
                override fun removeItem(itemId: UUID) = Unit
            },
        )

        val primaryRepo = InventoryRepository(aisClient, udpSource)
        assertEquals(itemId.toString(), primaryRepo.updateItemProperties(updatedItem, update))
        assertEquals(1, calls.size)
        assertEquals("PATCH", calls[0].first)
        assertEquals("http://grid.example/ais/item/$itemId", calls[0].second)
        assertEquals(AisClient.CONTENT_TYPE_LLSD_XML, calls[0].third.second["Content-Type"])
        val body = calls[0].third.first!!
        assertTrue(body.contains("<key>group_id</key><uuid>$groupUuid</uuid>"))
        val parsed = Llsd.parseXml(body).asLlsdMap()!!
        assertEquals("New vendor notes", parsed["desc"])
        val permissions = parsed["permissions"].asLlsdMap()!!
        assertEquals((InventoryPermissions.PERM_COPY or InventoryPermissions.PERM_TRANSFER).toInt(), permissions["next_owner_mask"])
        assertEquals(InventoryPermissions.PERM_COPY.toInt(), permissions["group_mask"])
        assertEquals(0, permissions["everyone_mask"])
        assertEquals(groupUuid, permissions["group_id"])
        assertEquals(false, permissions["is_owner_group"])
        val saleInfo = parsed["sale_info"].asLlsdMap()!!
        assertEquals(InventorySaleType.COPY, saleInfo["sale_type"])
        assertEquals(150, saleInfo["sale_price"])
        assertTrue(udpPackets.isEmpty())

        // Fallback to UDP when AISv3 returns 405 without disabling AISv3 for later calls
        val fallbackAis = AisClient(
            OkHttpAisTransport { _, _, _, _ -> AisHttpResponse(405, "Method Not Allowed") },
            "http://grid.example/ais",
        )
        val fallbackRepo = InventoryRepository(fallbackAis, udpSource)
        assertEquals(itemId.toString(), fallbackRepo.updateItemProperties(updatedItem, update))
        assertFalse(fallbackRepo.isAisDisabled)
        assertEquals(1, udpPackets.size)
        assertEquals(itemId, udpPackets[0].id)
        assertTrue(udpSource.operationLog.any { it.contains("UDP:UpdateInventoryItem") })
    }

    @Test
    fun viewerSessionSharesTransferableItemAndBlocksNonTransferableAndProtectedFolders() = runBlocking {
        val sim = FakeSim()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val trashFolderId = UUID.fromString("00000000-0000-4000-8000-000000000099")
        val noCopyItemId = UUID.fromString("00000000-0000-4000-8000-0000000000a1")
        val trashedItemId = UUID.fromString("00000000-0000-4000-8000-0000000000a2")
        try {
            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

                override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

                override suspend fun request(
                    method: String,
                    url: String,
                    body: ByteArray?,
                    contentType: String?,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = when {
                    url.endsWith("/seed") -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("FetchInventoryDescendents2" to "http://fake.grid/fetch")).toByteArray(),
                    )

                    url.endsWith("/fetch") -> {
                        val reply = mapOf(
                            "folders" to listOf(
                                mapOf(
                                    "folder_id" to userFolderId,
                                    "categories" to emptyList<Any>(),
                                    "items" to listOf(
                                        mapOf(
                                            "item_id" to itemId,
                                            "parent_id" to userFolderId,
                                            "name" to "Gift Landmark",
                                            "type" to 3,
                                            "inv_type" to 3,
                                            "desc" to "Transferable",
                                            "permissions" to mapOf(
                                                "base_mask" to InventoryPermissions.PERM_ALL,
                                                "owner_mask" to (InventoryPermissions.PERM_COPY or InventoryPermissions.PERM_TRANSFER),
                                                "next_owner_mask" to InventoryPermissions.PERM_TRANSFER,
                                            ),
                                        ),
                                        mapOf(
                                            "item_id" to noTransferItemId,
                                            "parent_id" to userFolderId,
                                            "name" to "Personal Jacket",
                                            "type" to 5,
                                            "inv_type" to 18,
                                            "desc" to "No transfer",
                                            "permissions" to mapOf(
                                                "base_mask" to InventoryPermissions.PERM_COPY,
                                                "owner_mask" to InventoryPermissions.PERM_COPY,
                                                "next_owner_mask" to 0L,
                                            ),
                                        ),
                                        mapOf(
                                            "item_id" to noCopyItemId,
                                            "parent_id" to userFolderId,
                                            "name" to "Rare Token",
                                            "type" to 6,
                                            "inv_type" to 6,
                                            "desc" to "No copy",
                                            "permissions" to mapOf(
                                                "base_mask" to InventoryPermissions.PERM_TRANSFER,
                                                "owner_mask" to InventoryPermissions.PERM_TRANSFER,
                                                "next_owner_mask" to InventoryPermissions.PERM_TRANSFER,
                                            ),
                                        ),
                                    ),
                                ),
                                mapOf(
                                    "folder_id" to trashFolderId,
                                    "categories" to emptyList<Any>(),
                                    "items" to listOf(
                                        mapOf(
                                            "item_id" to trashedItemId,
                                            "parent_id" to trashFolderId,
                                            "name" to "Trashed Gift",
                                            "type" to 3,
                                            "inv_type" to 3,
                                            "desc" to "In trash",
                                            "permissions" to mapOf(
                                                "base_mask" to InventoryPermissions.PERM_ALL,
                                                "owner_mask" to (InventoryPermissions.PERM_COPY or InventoryPermissions.PERM_TRANSFER),
                                                "next_owner_mask" to InventoryPermissions.PERM_TRANSFER,
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        )
                        HttpResponse(200, Llsd.toXml(reply).toByteArray())
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val skeleton = listOf(
                InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1),
                InventoryFolder(inboxId, rootId, "Received Items", 50, 1),
                InventoryFolder(userFolderId, rootId, "Gifts", -1, 1),
                InventoryFolder(trashFolderId, rootId, "Trash", 14, 1),
            )
            val login = LoginResult(
                agentId = sim.agent.toString(),
                sessionId = UUID.randomUUID().toString(),
                secureSessionId = "",
                circuitCode = 42,
                simIp = "127.0.0.1",
                simPort = sim.socket.localPort,
                seedCapability = "http://fake.grid/seed",
                firstName = "Alice",
                lastName = "Tester",
                regionX = 256000,
                regionY = 256256,
                message = "",
                buddies = emptyList(),
                inventoryRootId = rootId.toString(),
                inventorySkeleton = skeleton,
                mfaHash = null,
                raw = emptyMap(),
            )

            val session = ViewerSession(
                http = http,
                scope = scope,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            session.connect(login)
            val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 capability") {
                it["FetchInventoryDescendents2"] != null
            }
            session.fetchInventoryFolder(userFolderId)

            // Share transferable item
            val offerSessionId = session.shareInventoryItem(itemId, recipientId, "Bob Resident")
            assertTrue("Offer session ID must be a fresh UUID", offerSessionId != itemId && offerSessionId != Messages.NULL_UUID)
            val offerBody = sim.awaitState(what = "ImprovedInstantMessage inventory offer") {
                sim.packets.firstOrNull { (msgId, pktBody) ->
                    if (msgId != Msg.ImprovedInstantMessage) return@firstOrNull false
                    val r = WireReader(pktBody)
                    r.uuid()
                    r.uuid() // AgentData
                    r.bool() // fromGroup
                    val toId = r.uuid()
                    r.u32()
                    r.uuid()
                    r.vec3()
                    r.u8()
                    val dialog = r.u8()
                    val imSession = r.uuid()
                    toId == recipientId && dialog == ImDialog.INVENTORY_OFFERED && imSession == offerSessionId
                }?.second
            }
            val r = WireReader(offerBody)
            r.uuid()
            r.uuid()
            r.bool()
            r.uuid()
            r.u32()
            r.uuid()
            r.vec3()
            r.u8()
            r.u8()
            assertEquals(offerSessionId, r.uuid())
            r.u32()
            r.str1() // fromName
            assertEquals("Gift Landmark", r.str2())
            val parsedBucket = Messages.parseInventoryOfferBucket(r.bin2())
            assertEquals(3, parsedBucket.assetType)
            assertEquals(itemId, parsedBucket.objectId)
            assertTrue("Copyable item stays in local inventory", session.inventory.value.findItem(itemId) != null)

            // No-copy transferable item is removed locally after sending
            val noCopyOfferId = session.shareInventoryItem(noCopyItemId, recipientId, "Bob Resident")
            assertTrue("No-copy offer must use a distinct transaction UUID", noCopyOfferId != offerSessionId && noCopyOfferId != noCopyItemId)
            assertTrue("No-copy item must be removed locally", session.inventory.value.findItem(noCopyItemId) == null)

            // Non-transferable item must be blocked
            try {
                session.shareInventoryItem(noTransferItemId, recipientId, "Bob Resident")
                fail("Non-transferable item should not be shareable")
            } catch (_: IllegalArgumentException) {
                // Expected
            }

            // Trashed item must be blocked
            try {
                session.shareInventoryItem(trashedItemId, recipientId, "Bob Resident")
                fail("Trashed item should not be shareable")
            } catch (_: IllegalArgumentException) {
                // Expected
            }

            // Self recipient must be blocked
            try {
                session.shareInventoryItem(itemId, sim.agent, "Alice Tester")
                fail("Self recipient should not be shareable")
            } catch (_: IllegalArgumentException) {
                // Expected
            }

            // Protected system folder must be blocked
            try {
                session.shareInventoryFolder(inboxId, recipientId, "Bob Resident")
                fail("Protected system folder should not be shareable")
            } catch (_: IllegalArgumentException) {
                // Expected
            }

            // Update item properties clamps disallowed bits against ownerMask & baseMask
            val updated = session.updateInventoryItemPropertiesAsync(
                noTransferItemId,
                InventoryItemPropertiesUpdate(
                    description = "Updated jacket desc",
                    nextOwnerMask = InventoryPermissions.PERM_COPY or InventoryPermissions.PERM_TRANSFER,
                    saleType = InventorySaleType.COPY,
                    salePrice = 99,
                ),
            )
            assertEquals("Updated jacket desc", updated.description)
            assertTrue("Copy bit is allowed by ownerMask & baseMask", updated.canNextOwnerCopy)
            assertFalse("Transfer bit must be clamped out when owner lacks PERM_TRANSFER", updated.canNextOwnerTransfer)
            assertEquals(InventorySaleType.COPY, updated.saleType)
            assertEquals(99, updated.salePrice)
            assertEquals(updated, session.inventory.value.findItem(noTransferItemId))

            session.logout()
        } finally {
            scope.cancel()
            sim.close()
        }
    }

    @Test
    fun backgroundCrawlerBatchesFoldersRespectsConcurrencyLimitAndStopsOnCancel() = runBlocking {
        val sim = FakeSim()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val inFlight = AtomicInteger(0)
        val maxInFlight = AtomicInteger(0)
        val batchSizes = CopyOnWriteArrayList<Int>()
        try {
            val folderIds = (1..20).map { idx ->
                UUID.fromString("00000000-0000-4000-8000-%012x".format(idx + 100))
            }
            val skeleton = listOf(InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1)) +
                folderIds.mapIndexed { idx, id -> InventoryFolder(id, rootId, "Folder $idx", -1, 1) }

            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

                override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

                override suspend fun request(
                    method: String,
                    url: String,
                    body: ByteArray?,
                    contentType: String?,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse {
                    return when {
                        url.endsWith("/seed") -> HttpResponse(
                            200,
                            Llsd.toXml(mapOf("FetchInventoryDescendents2" to "http://fake.grid/fetch")).toByteArray(),
                        )

                        url.endsWith("/fetch") -> {
                            val current = inFlight.incrementAndGet()
                            maxInFlight.accumulateAndGet(current, ::maxOf)
                            try {
                                val parsed = Llsd.parseXml(body ?: ByteArray(0)).asLlsdMap()
                                val reqFolders = parsed?.get("folders").asLlsdList().orEmpty()
                                batchSizes += reqFolders.size
                                delay(40)
                                val replyFolders = reqFolders.mapNotNull { entry ->
                                    val fid = entry.asLlsdMap()?.get("folder_id") as? UUID ?: return@mapNotNull null
                                    val childCategories = skeleton
                                        .filter { it.parentId == fid }
                                        .map { child ->
                                            mapOf(
                                                "category_id" to child.id,
                                                "parent_id" to fid,
                                                "name" to child.name,
                                                "type_default" to child.typeDefault,
                                                "version" to child.version,
                                            )
                                        }
                                    mapOf(
                                        "folder_id" to fid,
                                        "categories" to childCategories,
                                        "items" to listOf(
                                            mapOf(
                                                "item_id" to UUID.randomUUID(),
                                                "parent_id" to fid,
                                                "name" to "Item in $fid",
                                                "type" to 7,
                                                "inv_type" to 7,
                                                "desc" to "",
                                            ),
                                        ),
                                    )
                                }
                                HttpResponse(200, Llsd.toXml(mapOf("folders" to replyFolders)).toByteArray())
                            } finally {
                                inFlight.decrementAndGet()
                            }
                        }

                        else -> HttpResponse(404, ByteArray(0))
                    }
                }
            }

            val login = LoginResult(
                agentId = sim.agent.toString(),
                sessionId = UUID.randomUUID().toString(),
                secureSessionId = "",
                circuitCode = 43,
                simIp = "127.0.0.1",
                simPort = sim.socket.localPort,
                seedCapability = "http://fake.grid/seed",
                firstName = "Crawl",
                lastName = "Tester",
                regionX = 256000,
                regionY = 256256,
                message = "",
                buddies = emptyList(),
                inventoryRootId = rootId.toString(),
                inventorySkeleton = skeleton,
                mfaHash = null,
                raw = emptyMap(),
            )

            val session = ViewerSession(
                http = http,
                scope = scope,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            session.connect(login)
            val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 capability") {
                it["FetchInventoryDescendents2"] != null
            }

            session.startInventoryCrawl(batchSize = 8, maxConcurrentBatches = 2, batchDelayMs = 10L)
            val _ = session.inventoryCrawlProgress.awaitState(timeoutMs = 6_000L, what = "inventory crawl complete") { p ->
                !p.isCrawling && p.loadedFolders >= skeleton.size
            }

            assertTrue("All batches must be <= 8 folders", batchSizes.all { it in 1..8 })
            assertTrue("Concurrency must stay capped at <= 2 in-flight batches", maxInFlight.get() <= 2)
            assertEquals(skeleton.size, session.inventory.value.loaded.size)
            assertEquals(skeleton.size, session.inventoryCrawlProgress.value.indexedItems)

            // Calling stopInventoryCrawl is safe and leaves isCrawling = false
            session.stopInventoryCrawl()
            assertFalse(session.inventoryCrawlProgress.value.isCrawling)

            session.logout()
        } finally {
            scope.cancel()
            sim.close()
        }
    }
}
