package app.linkpoint.core

import app.linkpoint.core.inventory.NotecardEmbeddedItem
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.ImDialog
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class NotecardSafetyAndInventoryActionsTest {

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val landmarksId = UUID.fromString("00000000-0000-4000-8000-000000000003")
    private val objectsId = UUID.fromString("00000000-0000-4000-8000-000000000006")
    private val notecardsId = UUID.fromString("00000000-0000-4000-8000-000000000007")
    private val outfitFolderId = UUID.fromString("00000000-0000-4000-8000-000000000050")

    private fun buildLogin(sim: FakeSim, seedUrl: String) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 88,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = seedUrl,
        firstName = "Safety",
        lastName = "Tester",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = rootId.toString(),
        inventorySkeleton = listOf(
            InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1),
            InventoryFolder(landmarksId, rootId, "Landmarks", 3, 1),
            InventoryFolder(objectsId, rootId, "Objects", 6, 1),
            InventoryFolder(notecardsId, rootId, "Notecards", 7, 1),
            InventoryFolder(outfitFolderId, rootId, "Cyber Outfit", -1, 1),
        ),
        mfaHash = null,
        raw = emptyMap(),
    )

    @Test
    fun rezSingleAttachmentFromInvSetsAddBitAndEncodesPermissionMasks() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val itemId = UUID.randomUUID()
        val ownerId = UUID.randomUUID()

        val addPkt = Messages.rezSingleAttachmentFromInv(
            agentId = agentId,
            sessionId = sessionId,
            itemId = itemId,
            ownerId = ownerId,
            attachmentPt = 5,
            append = true,
            itemFlags = 0x12,
            groupMask = 0x00008000L,
            everyoneMask = 0x00002000L,
            nextOwnerMask = 0x0000C000L,
            name = "Cyber Jacket",
            description = "Mesh jacket",
        )
        assertEquals(Msg.RezSingleAttachmentFromInv, addPkt.id)
        val r = WireReader(addPkt.body)
        assertEquals(agentId, r.uuid())
        assertEquals(sessionId, r.uuid())
        assertEquals(itemId, r.uuid())
        assertEquals(ownerId, r.uuid())
        assertEquals(0x85, r.u8()) // 5 | 0x80
        assertEquals(0x12L, r.u32())
        assertEquals(0x00008000L, r.u32())
        assertEquals(0x00002000L, r.u32())
        assertEquals(0x0000C000L, r.u32())
        assertEquals("Cyber Jacket", r.str1())
        assertEquals("Mesh jacket", r.str1())
        assertEquals(0, r.remaining)

        val replacePkt = Messages.rezSingleAttachmentFromInv(
            agentId = agentId,
            sessionId = sessionId,
            itemId = itemId,
            ownerId = ownerId,
            attachmentPt = 0,
            append = false,
            itemFlags = 0,
            groupMask = 0L,
            everyoneMask = 0L,
            nextOwnerMask = 0x00008000L,
            name = "Cyber Jacket",
            description = "",
        )
        val rr = WireReader(replacePkt.body)
        rr.uuid()
        rr.uuid()
        rr.uuid()
        rr.uuid()
        assertEquals(0x00, rr.u8())
        rr.u32()
        rr.u32()
        rr.u32()
        assertEquals(0x00008000L, rr.u32())
    }

    @Test
    fun createNotecardAsyncThrowsIoExceptionAndDoesNotInsertSyntheticItemOnPollingTimeout() = runBlocking {
        val sim = FakeSim()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val http = object : Http {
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
            ): HttpResponse = when (url) {
                "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("FetchInventoryDescendents2" to "http://sim.test/inv")).toByteArray(),
                )

                "http://sim.test/inv" -> {
                    val resp = mapOf(
                        "folders" to listOf(
                            mapOf(
                                "folder_id" to notecardsId,
                                "owner_id" to sim.agent,
                                "version" to 1,
                                "descendents" to 0,
                                "categories" to emptyList<Any>(),
                                "items" to emptyList<Any>(),
                            ),
                        ),
                    )
                    HttpResponse(200, Llsd.toXml(resp).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val session = ViewerSession(http = http, scope = scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        try {
            session.connect(buildLogin(sim, "http://sim.test/seed"))
            val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { "FetchInventoryDescendents2" in it }

            try {
                session.createNotecardAsync(
                    folderId = notecardsId,
                    name = "Important Draft",
                    bodyText = "Do not lose this text!",
                )
                fail("Expected IOException when simulator does not materialize the notecard")
            } catch (e: IOException) {
                assertTrue(e.message.orEmpty().contains("Timed out"))
            }

            assertTrue(
                "Timed-out creation must not insert a synthetic item into inventory",
                session.inventory.value.items[notecardsId].orEmpty().isEmpty(),
            )
        } finally {
            session.logout()
            sim.close()
            scope.cancel()
        }
    }

    @Test
    fun createNotecardAsyncStopsFallbackPollingAfterFirstMatchAndKeepsItemOnLaterEmptySnapshots() = runBlocking {
        val sim = FakeSim()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val createdNotecardId = UUID.fromString("eeeeeeee-1111-4111-8111-111111111111")
        val fetchCount = AtomicInteger(0)
        val http = object : Http {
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
            ): HttpResponse = when (url) {
                "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("FetchInventoryDescendents2" to "http://sim.test/inv")).toByteArray(),
                )

                "http://sim.test/inv" -> {
                    val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                    val folderId = ((req["folders"] as List<*>).first() as Map<*, *>)["folder_id"] as UUID
                    val items = if (folderId == notecardsId && fetchCount.incrementAndGet() == 1) {
                        listOf(
                            mapOf(
                                "item_id" to createdNotecardId,
                                "parent_id" to notecardsId,
                                "name" to "Fallback Note",
                                "type" to 7,
                                "inv_type" to 7,
                                "desc" to "",
                                "asset_id" to Messages.NULL_UUID,
                                "flags" to 0,
                                "permissions" to mapOf(
                                    "creator_id" to sim.agent,
                                    "owner_id" to sim.agent,
                                    "base_mask" to InventoryItem.PERM_ALL.toInt(),
                                    "owner_mask" to InventoryItem.PERM_ALL.toInt(),
                                    "group_mask" to 0,
                                    "everyone_mask" to 0,
                                    "next_owner_mask" to InventoryItem.PERM_ALL.toInt(),
                                    "is_owner_group" to false,
                                ),
                            ),
                        )
                    } else {
                        emptyList()
                    }
                    val resp = mapOf(
                        "folders" to listOf(
                            mapOf(
                                "folder_id" to folderId,
                                "owner_id" to sim.agent,
                                "version" to 1,
                                "descendents" to items.size,
                                "categories" to emptyList<Any>(),
                                "items" to items,
                            ),
                        ),
                    )
                    HttpResponse(200, Llsd.toXml(resp).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val session = ViewerSession(http = http, scope = scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        try {
            session.connect(buildLogin(sim, "http://sim.test/seed"))
            val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { "FetchInventoryDescendents2" in it }

            val created = session.createNotecardAsync(
                folderId = notecardsId,
                name = "Fallback Note",
                bodyText = "",
            )

            assertEquals(createdNotecardId, created.id)
            assertEquals("Fallback Note", created.name)
            assertEquals("Fallback polling should stop after the first matching folder fetch", 1, fetchCount.get())
        } finally {
            session.logout()
            sim.close()
            scope.cancel()
        }
    }

    @Test
    fun fetchInventoryFolderPopulatesPermissionMasksAndFlagsFromLlsd() = runBlocking {
        val sim = FakeSim()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val creatorId = UUID.fromString("aaaaaaaa-1111-4111-8111-111111111111")
        val jacketId = UUID.fromString("bbbbbbbb-2222-4222-8222-222222222222")
        val jacketAssetId = UUID.fromString("cccccccc-3333-4333-8333-333333333333")
        val giftId = UUID.fromString("dddddddd-4444-4444-8444-444444444444")

        val http = object : Http {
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
            ): HttpResponse = when (url) {
                "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("FetchInventoryDescendents2" to "http://sim.test/inv")).toByteArray(),
                )

                "http://sim.test/inv" -> {
                    val resp = mapOf(
                        "folders" to listOf(
                            mapOf(
                                "folder_id" to objectsId,
                                "owner_id" to sim.agent,
                                "version" to 2,
                                "descendents" to 2,
                                "categories" to emptyList<Any>(),
                                "items" to listOf(
                                    mapOf(
                                        "item_id" to jacketId,
                                        "parent_id" to objectsId,
                                        "name" to "Cyber Jacket (Mesh)",
                                        "type" to 6,
                                        "inv_type" to 6,
                                        "desc" to "No-transfer mesh jacket",
                                        "asset_id" to jacketAssetId,
                                        "flags" to 4,
                                        "permissions" to mapOf(
                                            "creator_id" to creatorId,
                                            "owner_id" to sim.agent,
                                            "base_mask" to 0x0008C000,
                                            "owner_mask" to 0x0008C000, // Copy + Modify, No Transfer
                                            "group_mask" to 0x00008000,
                                            "everyone_mask" to 0,
                                            "next_owner_mask" to 0x00008000,
                                            "is_owner_group" to false,
                                        ),
                                    ),
                                    mapOf(
                                        "item_id" to giftId,
                                        "parent_id" to objectsId,
                                        "name" to "Gift Box",
                                        "type" to 6,
                                        "inv_type" to 6,
                                        "desc" to "Transferable box",
                                        "asset_id" to UUID.randomUUID(),
                                        "flags" to 0,
                                        "permissions" to mapOf(
                                            "creator_id" to creatorId,
                                            "owner_id" to sim.agent,
                                            "base_mask" to 0x0008E000,
                                            "owner_mask" to 0x00082000, // Transfer only (No Copy, No Modify)
                                            "group_mask" to 0,
                                            "everyone_mask" to 0,
                                            "next_owner_mask" to 0x00002000,
                                            "is_owner_group" to false,
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    )
                    HttpResponse(200, Llsd.toXml(resp).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val session = ViewerSession(http = http, scope = scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        try {
            session.connect(buildLogin(sim, "http://sim.test/seed"))
            val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { "FetchInventoryDescendents2" in it }

            session.fetchInventoryFolder(objectsId)
            val items = session.inventory.value.items[objectsId].orEmpty().associateBy { it.id }

            val jacket = items.getValue(jacketId)
            assertEquals(creatorId, jacket.creatorId)
            assertEquals(sim.agent, jacket.ownerId)
            assertEquals(0x0008C000L, jacket.ownerMask)
            assertEquals(0x00008000L, jacket.groupMask)
            assertEquals(0x00008000L, jacket.nextOwnerMask)
            assertTrue(jacket.canCopy)
            assertTrue(jacket.canModify)
            assertFalse(jacket.canTransfer)

            val gift = items.getValue(giftId)
            assertFalse(gift.canCopy)
            assertFalse(gift.canModify)
            assertTrue(gift.canTransfer)
        } finally {
            session.logout()
            sim.close()
            scope.cancel()
        }
    }

    @Test
    fun attachWearOutfitAndGiveInventoryRespectMasksAddBitAndRlva() = runBlocking {
        val sim = FakeSim()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val jacketId = UUID.fromString("11111111-aaaa-4aaa-8aaa-111111111111")
        val giftId = UUID.fromString("11111111-aaaa-4aaa-8aaa-222222222222")
        val recipientId = UUID.fromString("22222222-bbbb-4bbb-8bbb-222222222222")

        val http = object : Http {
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
            ): HttpResponse = when (url) {
                "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("FetchInventoryDescendents2" to "http://sim.test/inv")).toByteArray(),
                )

                "http://sim.test/inv" -> {
                    val resp = mapOf(
                        "folders" to listOf(
                            mapOf(
                                "folder_id" to outfitFolderId,
                                "owner_id" to sim.agent,
                                "version" to 1,
                                "descendents" to 2,
                                "categories" to emptyList<Any>(),
                                "items" to listOf(
                                    mapOf(
                                        "item_id" to jacketId,
                                        "parent_id" to outfitFolderId,
                                        "name" to "Cyber Jacket (Mesh)",
                                        "type" to 6,
                                        "inv_type" to 6,
                                        "desc" to "Jacket",
                                        "asset_id" to UUID.randomUUID(),
                                        "flags" to 7,
                                        "permissions" to mapOf(
                                            "creator_id" to sim.agent,
                                            "owner_id" to sim.agent,
                                            "base_mask" to 0x0008C000,
                                            "owner_mask" to 0x0008C000,
                                            "group_mask" to 0x00004000,
                                            "everyone_mask" to 0x00002000,
                                            "next_owner_mask" to 0x00008000,
                                            "is_owner_group" to false,
                                        ),
                                    ),
                                    mapOf(
                                        "item_id" to giftId,
                                        "parent_id" to outfitFolderId,
                                        "name" to "Gift Jacket",
                                        "type" to 3,
                                        "inv_type" to 3,
                                        "desc" to "Transferable no-copy gift",
                                        "asset_id" to UUID.randomUUID(),
                                        "flags" to 0,
                                        "permissions" to mapOf(
                                            "creator_id" to sim.agent,
                                            "owner_id" to sim.agent,
                                            "base_mask" to InventoryItem.PERM_TRANSFER,
                                            "owner_mask" to InventoryItem.PERM_TRANSFER,
                                            "group_mask" to 0,
                                            "everyone_mask" to 0,
                                            "next_owner_mask" to InventoryItem.PERM_TRANSFER,
                                            "is_owner_group" to false,
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    )
                    HttpResponse(200, Llsd.toXml(resp).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        val session = ViewerSession(http = http, scope = scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        try {
            session.connect(buildLogin(sim, "http://sim.test/seed"))
            val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { "FetchInventoryDescendents2" in it }
            session.fetchInventoryFolder(outfitFolderId)

            val noTransferJacket = session.inventory.value.findItem(jacketId)!!

            // 1. Add (add = true) sets bit 0x80 and encodes masks + tracks wornAttachmentIds
            assertTrue(session.attachInventoryItem(noTransferJacket, attachmentPt = 0, add = true))
            assertTrue(jacketId in session.wornAttachmentIds.value)
            val addPktBody = sim.awaitPacket(Msg.RezSingleAttachmentFromInv)
            val ar = WireReader(addPktBody)
            ar.uuid()
            ar.uuid()
            assertEquals(jacketId, ar.uuid())
            assertEquals(sim.agent, ar.uuid())
            assertEquals(0x80, ar.u8())
            assertEquals(7L, ar.u32())
            assertEquals(0x00004000L, ar.u32())
            assertEquals(0x00002000L, ar.u32())
            assertEquals(0x00008000L, ar.u32())

            // 2. Wear (Replace) (add = false) sends 0x00
            val countBeforeReplace = sim.packets.count { it.first == Msg.RezSingleAttachmentFromInv }
            assertTrue(session.attachInventoryItem(noTransferJacket, attachmentPt = 0, add = false))
            val replacePkt = sim.awaitState(what = "replace RezSingleAttachmentFromInv") { f ->
                f.packets.filter { it.first == Msg.RezSingleAttachmentFromInv }.drop(countBeforeReplace).firstOrNull()
            }
            val rr = WireReader(replacePkt.second)
            rr.uuid()
            rr.uuid()
            rr.uuid()
            rr.uuid()
            assertEquals(0x00, rr.u8())

            // 3. wearFolderOutfitItems sends RezMultipleAttachmentsFromInv with 0x80 (add) and permission masks
            val countBeforeOutfit = sim.packets.count { it.first == Msg.RezMultipleAttachmentsFromInv }
            assertEquals(1, session.wearFolderOutfitItems(outfitFolderId))
            val outfitPkt = sim.awaitState(what = "RezMultipleAttachmentsFromInv") { f ->
                f.packets.filter { it.first == Msg.RezMultipleAttachmentsFromInv }.drop(countBeforeOutfit).firstOrNull()
            }
            val or = WireReader(outfitPkt.second)
            or.uuid()
            or.uuid() // agentId, sessionId
            or.uuid() // compoundMsgId
            assertEquals(1, or.u8()) // totalObjects
            assertEquals(false, or.bool()) // firstDetachAll
            assertEquals(1, or.u8()) // objectCount
            assertEquals(jacketId, or.uuid())
            assertEquals(sim.agent, or.uuid())
            assertEquals(0x80, or.u8())
            assertEquals(7L, or.u32())
            assertEquals(0x00004000L, or.u32())
            assertEquals(0x00002000L, or.u32())
            assertEquals(0x00008000L, or.u32())

            // 4. Detach removes item from wornAttachmentIds
            assertTrue(session.detachInventoryItem(jacketId))
            assertFalse(jacketId in session.wornAttachmentIds.value)

            // 5. Share rejects No Transfer items
            try {
                session.shareInventoryItem(noTransferJacket.id, recipientId, "Alice")
                fail("No-transfer item must be rejected")
            } catch (_: IllegalArgumentException) {
                // Expected
            }
            assertTrue(sim.packets.none { it.first == Msg.ImprovedInstantMessage })

            // 6. Share sends ImprovedInstantMessage (INVENTORY_OFFERED) with random transaction UUID and removes no-copy item
            val offerSessionId = session.shareInventoryItem(giftId, recipientId, "Alice")
            assertTrue("Offer session ID must not reuse item ID", offerSessionId != giftId)
            val offerPktBody = sim.awaitPacket(Msg.ImprovedInstantMessage)
            val imr = WireReader(offerPktBody)
            imr.uuid()
            imr.uuid() // agent, session
            imr.bool() // fromGroup
            assertEquals(recipientId, imr.uuid())
            imr.u32()
            imr.uuid()
            imr.vec3() // parentEstate, region, pos
            imr.u8() // offline
            assertEquals(ImDialog.INVENTORY_OFFERED, imr.u8())
            assertEquals(offerSessionId, imr.uuid()) // offer session id
            imr.u32() // timestamp
            imr.str1() // fromName
            assertEquals("Gift Jacket", imr.str2())
            val parsedBucket = Messages.parseInventoryOfferBucket(imr.bin2())
            assertEquals(3, parsedBucket.assetType)
            assertEquals(giftId, parsedBucket.objectId)
            assertTrue("No-copy item must be removed locally after sharing", session.inventory.value.findItem(giftId) == null)
        } finally {
            session.logout()
            sim.close()
            scope.cancel()
        }
    }

    @Test
    fun copyInventoryFromNotecardEncodesAllFieldsWithMessageIdLow265() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val notecardItemId = UUID.randomUUID()
        val objectId = UUID.randomUUID()
        val itemId = UUID.randomUUID()
        val folderId = UUID.randomUUID()

        val pkt = Messages.copyInventoryFromNotecard(
            agentId = agentId,
            sessionId = sessionId,
            notecardItemId = notecardItemId,
            itemId = itemId,
            folderId = folderId,
        )
        assertEquals(Msg.CopyInventoryFromNotecard, pkt.id)
        assertEquals(0xFFFF0109.toInt(), pkt.id)
        assertTrue(pkt.reliable)
        val r = WireReader(pkt.body)
        assertEquals(agentId, r.uuid())
        assertEquals(sessionId, r.uuid())
        assertEquals(notecardItemId, r.uuid())
        assertEquals(Messages.NULL_UUID, r.uuid())
        assertEquals(1, r.u8())
        assertEquals(itemId, r.uuid())
        assertEquals(folderId, r.uuid())
        assertEquals(0, r.remaining)

        val taskPkt = Messages.copyInventoryFromNotecard(
            agentId = agentId,
            sessionId = sessionId,
            notecardItemId = notecardItemId,
            itemId = itemId,
            folderId = folderId,
            objectId = objectId,
        )
        val tr = WireReader(taskPkt.body)
        assertEquals(agentId, tr.uuid())
        assertEquals(sessionId, tr.uuid())
        assertEquals(notecardItemId, tr.uuid())
        assertEquals(objectId, tr.uuid())
        assertEquals(1, tr.u8())
        assertEquals(itemId, tr.uuid())
        assertEquals(folderId, tr.uuid())
        assertEquals(0, tr.remaining)
    }

    @Test
    fun copyInventoryFromNotecardAsyncResolvesDefaultFolderAndReconcilesLiveBulkUpdate() = runBlocking {
        val sim = FakeSim()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val http = object : Http {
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
            ): HttpResponse = HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())
        }
        val session = ViewerSession(scope = scope, http = http, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        try {
            session.connect(buildLogin(sim, "http://sim.test/seed"))
            val notecardItemId = UUID.randomUUID()
            val embeddedItemId = UUID.randomUUID()
            val copiedItemId = UUID.randomUUID()
            val copiedAssetId = UUID.randomUUID()
            val embedded = NotecardEmbeddedItem(
                extCharIndex = 0,
                itemId = embeddedItemId,
                name = "Autumn Plaza Landmark",
                description = "Main store entrance",
                assetType = 3,
                invType = 3,
            )

            val copyJob = async {
                session.copyInventoryFromNotecardAsync(
                    notecardItemId = notecardItemId,
                    embeddedItem = embedded,
                    deliveryTimeoutMs = 3_000L,
                )
            }

            val reqBody = sim.awaitPacket(Msg.CopyInventoryFromNotecard)
            val r = WireReader(reqBody)
            assertEquals(sim.agent, r.uuid())
            r.uuid() // sessionId
            assertEquals(notecardItemId, r.uuid())
            assertEquals(Messages.NULL_UUID, r.uuid())
            assertEquals(1, r.u8())
            assertEquals(embeddedItemId, r.uuid())
            assertEquals(landmarksId, r.uuid())
            assertEquals(0, r.remaining)

            // Deliver the copied item via BulkUpdateInventory (Low 281).
            val bulkBody = WireWriter()
                .uuid(sim.agent)
                .uuid(UUID.randomUUID()) // transactionId
                .u8(0) // FolderData count
                .u8(1) // ItemData count
                .uuid(copiedItemId)
                .u32(0L) // callbackId
                .uuid(landmarksId) // folderId
                .uuid(sim.agent) // creatorId
                .uuid(sim.agent) // ownerId
                .uuid(Messages.NULL_UUID) // groupId
                .u32(0x7fffffffL) // baseMask
                .u32(0x7fffffffL) // ownerMask
                .u32(0L) // groupMask
                .u32(0L) // everyoneMask
                .u32(0x00082000L) // nextOwnerMask
                .bool(false) // groupOwned
                .uuid(copiedAssetId) // assetId
                .u8(3) // assetType = landmark
                .u8(3) // invType = landmark
                .u32(0L) // flags
                .u8(0) // saleType
                .s32(0) // salePrice
                .str1("Autumn Plaza Landmark")
                .str1("Main store entrance")
                .s32(1700000000) // creationDate
                .u32(0L) // crc
                .toByteArray()
            sim.inject(Outgoing(Msg.BulkUpdateInventory, bulkBody, reliable = true))

            val returnedId = copyJob.await()
            assertEquals(copiedItemId, returnedId)
            val visible = session.inventory.value.items[landmarksId].orEmpty().firstOrNull { it.id == copiedItemId }
            assertTrue("Copied landmark should be visible in Landmarks folder", visible != null)
            assertEquals("Autumn Plaza Landmark", visible!!.name)
        } finally {
            session.logout()
            sim.close()
            scope.cancel()
        }
    }

    @Test
    fun copyInventoryFromNotecardAsyncFallsBackToFolderRefreshWhenNoBulkUpdateArrives() = runBlocking {
        val sim = FakeSim()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val copiedItemId = UUID.randomUUID()
        val copiedAssetId = UUID.randomUUID()
        val http = object : Http {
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
            ): HttpResponse = when (url) {
                "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("FetchInventoryDescendents2" to "http://sim.test/inv")).toByteArray(),
                )

                "http://sim.test/inv" -> {
                    val resp = mapOf(
                        "folders" to listOf(
                            mapOf(
                                "folder_id" to objectsId,
                                "owner_id" to sim.agent,
                                "version" to 2,
                                "descendents" to 1,
                                "categories" to emptyList<Any>(),
                                "items" to listOf(
                                    mapOf(
                                        "item_id" to copiedItemId,
                                        "parent_id" to objectsId,
                                        "asset_id" to copiedAssetId,
                                        "name" to "Velvet Jacket Demo",
                                        "desc" to "",
                                        "type" to 6,
                                        "inv_type" to 6,
                                        "flags" to 0,
                                        "created_at" to 1700000001,
                                    ),
                                ),
                            ),
                        ),
                    )
                    HttpResponse(200, Llsd.toXml(resp).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val session = ViewerSession(scope = scope, http = http, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        try {
            session.connect(buildLogin(sim, "http://sim.test/seed"))
            val notecardItemId = UUID.randomUUID()
            val embeddedItemId = UUID.randomUUID()
            val embedded = NotecardEmbeddedItem(
                extCharIndex = 1,
                itemId = embeddedItemId,
                name = "Velvet Jacket Demo",
                assetType = 6,
                invType = 6,
            )

            val returnedId = session.copyInventoryFromNotecardAsync(
                notecardItemId = notecardItemId,
                embeddedItem = embedded,
                deliveryTimeoutMs = 120L,
            )
            assertEquals(copiedItemId, returnedId)
            assertTrue(
                "Copied object should be visible in Objects folder after fallback refresh",
                session.inventory.value.items[objectsId].orEmpty().any { it.id == copiedItemId },
            )
        } finally {
            session.logout()
            sim.close()
            scope.cancel()
        }
    }
}
