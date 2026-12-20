package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.ObjectInspectInfo
import app.linkpoint.core.model.ObjectPermissionsLogic
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.model.TaskInventoryItem
import app.linkpoint.core.model.TaskInventoryLoadState
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.SimObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class InventoryPushAndFetchRefreshTest {

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val landmarksId = UUID.fromString("00000000-0000-4000-8000-000000000003")
    private val objectsId = UUID.fromString("00000000-0000-4000-8000-000000000006")
    private val notecardsId = UUID.fromString("00000000-0000-4000-8000-000000000007")
    private val receivedId = UUID.fromString("00000000-0000-4000-8000-000000000050")
    private val customSubfolderId = UUID.fromString("00000000-0000-4000-8000-0000000000aa")
    private val nestedLeafFolderId = UUID.fromString("00000000-0000-4000-8000-0000000000bb")

    private fun buildLogin(sim: FakeSim, seedUrl: String) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 88,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = seedUrl,
        firstName = "Inv",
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
            InventoryFolder(receivedId, rootId, "Received Items", 50, 1),
            InventoryFolder(customSubfolderId, objectsId, "Saved Builds", -1, 1),
            InventoryFolder(nestedLeafFolderId, customSubfolderId, "Skyboxes", -1, 1),
        ),
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun buildUpdateCreateBody(
        agentId: UUID,
        simApproved: Boolean,
        txId: UUID,
        items: List<Triple<UUID, Long, Triple<UUID, UUID, String>>>,
        assetType: Int = 3,
        invType: Int = 3,
    ): ByteArray {
        val w = WireWriter()
            .uuid(agentId)
            .bool(simApproved)
            .uuid(txId)
            .u8(items.size)
        for ((itemId, callbackId, meta) in items) {
            val (folderId, assetId, name) = meta
            w.uuid(itemId)
                .uuid(folderId)
                .u32(callbackId)
                .uuid(agentId)
                .uuid(agentId)
                .uuid(Messages.NULL_UUID)
                .u32(0x7FFFFFFFL)
                .u32(0x7FFFFFFFL)
                .u32(0L)
                .u32(0L)
                .u32(0x7FFFFFFFL)
                .bool(false)
                .uuid(assetId)
                .u8(assetType and 0xFF)
                .u8(invType and 0xFF)
                .u32(0L)
                .u8(0)
                .s32(0)
                .str1(name)
                .str1("desc")
                .s32(1700000000)
                .u32(0x11223344L)
        }
        return w.toByteArray()
    }

    @Test
    fun parseOrThrowDecodesPushPacketsMultiItemBulkAndToleratesTruncation() {
        val agentId = UUID.randomUUID()
        val txId = UUID.randomUUID()
        val item1Id = UUID.randomUUID()
        val item2Id = UUID.randomUUID()
        val asset1Id = UUID.randomUUID()
        val asset2Id = UUID.randomUUID()

        // 1. UpdateCreateInventoryItem with callbackId preserved
        val uciBytes = buildUpdateCreateBody(
            agentId = agentId,
            simApproved = true,
            txId = txId,
            items = listOf(Triple(item1Id, 77L, Triple(landmarksId, asset1Id, "Home Spot"))),
        )
        val uci = Messages.parse(Msg.UpdateCreateInventoryItem, uciBytes) as Incoming.UpdateCreateInventoryItem
        assertEquals(agentId, uci.agentId)
        assertTrue(uci.simApproved)
        assertEquals(txId, uci.transactionId)
        assertEquals(listOf(77L), uci.callbackIds)
        assertEquals(1, uci.items.size)
        assertEquals(item1Id, uci.items[0].id)
        assertEquals(asset1Id, uci.items[0].assetId)

        // 2. Truncated trailing block in UpdateCreateInventoryItem returns complete first item without throwing
        val twoItemUci = buildUpdateCreateBody(
            agentId = agentId,
            simApproved = true,
            txId = txId,
            items = listOf(
                Triple(item1Id, 77L, Triple(landmarksId, asset1Id, "First Item")),
                Triple(item2Id, 78L, Triple(landmarksId, asset2Id, "Truncated Item")),
            ),
        )
        val truncatedUci = Messages.parse(
            Msg.UpdateCreateInventoryItem,
            twoItemUci.copyOf(twoItemUci.size - 25),
        ) as Incoming.UpdateCreateInventoryItem
        assertEquals(1, truncatedUci.items.size)
        assertEquals(item1Id, truncatedUci.items[0].id)
        assertEquals(listOf(77L), truncatedUci.callbackIds)

        // 3. Multi-item BulkUpdateInventory
        val folderA = UUID.randomUUID()
        val folderB = UUID.randomUUID()
        val bulkWriter = WireWriter()
            .uuid(agentId)
            .uuid(txId)
            .u8(2)
            .uuid(folderA).uuid(receivedId).u8((-1) and 0xFF).str1("Vendor Pack A")
            .uuid(folderB).uuid(receivedId).u8((-1) and 0xFF).str1("Vendor Pack B")
            .u8(2)
        for ((idx, pair) in listOf(item1Id to asset1Id, item2Id to asset2Id).withIndex()) {
            bulkWriter
                .uuid(pair.first)
                .u32(100L + idx)
                .uuid(if (idx == 0) folderA else folderB)
                .uuid(agentId)
                .uuid(agentId)
                .uuid(Messages.NULL_UUID)
                .u32(0x7FFFFFFFL)
                .u32(0x7FFFFFFFL)
                .u32(0L)
                .u32(0L)
                .u32(0x7FFFFFFFL)
                .bool(false)
                .uuid(pair.second)
                .u8(6)
                .u8(6)
                .u32(0L)
                .u8(0)
                .s32(0)
                .str1("Bulk Item ${idx + 1}")
                .str1("Item desc")
                .s32(1700000000 + idx)
                .u32(0x55667788L + idx)
        }
        val bulkBytes = bulkWriter.toByteArray()
        val bulk = Messages.parse(Msg.BulkUpdateInventory, bulkBytes) as Incoming.BulkUpdateInventory
        assertEquals(2, bulk.folders.size)
        assertEquals(2, bulk.items.size)
        assertEquals(listOf(100L, 101L), bulk.callbackIds)
        assertEquals("Bulk Item 1", bulk.items[0].name)
        assertEquals("Bulk Item 2", bulk.items[1].name)

        // 4. Truncated trailing item in BulkUpdateInventory keeps folders + complete first item
        val truncatedBulk = Messages.parse(
            Msg.BulkUpdateInventory,
            bulkBytes.copyOf(bulkBytes.size - 20),
        ) as Incoming.BulkUpdateInventory
        assertEquals(2, truncatedBulk.folders.size)
        assertEquals(1, truncatedBulk.items.size)
        assertEquals(item1Id, truncatedBulk.items[0].id)

        // 5. DeRezAck (Low 292)
        val derezTx = UUID.randomUUID()
        val ackOk = Messages.parse(
            Msg.DeRezAck,
            WireWriter().uuid(derezTx).bool(true).toByteArray(),
        ) as Incoming.DeRezAck
        assertEquals(derezTx, ackOk.transactionId)
        assertTrue(ackOk.success)

        val ackFail = Messages.parse(
            Msg.DeRezAck,
            WireWriter().uuid(derezTx).bool(false).toByteArray(),
        ) as Incoming.DeRezAck
        assertEquals(derezTx, ackFail.transactionId)
        assertFalse(ackFail.success)
    }

    @Test
    fun createLandmarkAndNotecardReplaceSyntheticIdsWithServerPushedIds() = runBlocking {
        val sim = FakeSim()
        val seedUrl = "http://fake.local/seed"
        val fetchCapUrl = "http://fake.local/fetch-descendents"
        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ) = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                if (url == seedUrl) {
                    return HttpResponse(200, Llsd.toXml(mapOf("FetchInventoryDescendents2" to fetchCapUrl)).toByteArray())
                }
                return HttpResponse(200, Llsd.toXml(mapOf("folders" to emptyList<Any>())).toByteArray())
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        try {
            session.connect(buildLogin(sim, seedUrl))
            val _ = session.region.awaitState(what = "region") { it != null }
            val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2") {
                "FetchInventoryDescendents2" in it
            }

            // 1. Landmark creation: sends unique callbackId and replaces synthetic txId item on push
            val syntheticLmId = session.createLandmarkHere(customName = "Plaza Landmark")
            assertNotNull(syntheticLmId)
            val createLmBody = sim.awaitPacket(Msg.CreateInventoryItem)
            val lmReader = WireReader(createLmBody)
            lmReader.uuid() // agentId
            lmReader.uuid() // sessionId
            val lmCallbackId = lmReader.u32()
            val lmFolderId = lmReader.uuid()
            val lmTxId = lmReader.uuid()
            assertTrue("Expected non-zero callbackId", lmCallbackId > 0L)
            assertEquals(landmarksId, lmFolderId)
            assertEquals(syntheticLmId, lmTxId)
            assertTrue(session.inventory.value.items[landmarksId].orEmpty().any { it.id == syntheticLmId })

            val realLmItemId = UUID.randomUUID()
            val realLmAssetId = UUID.randomUUID()
            sim.inject(
                Outgoing(
                    Msg.UpdateCreateInventoryItem,
                    buildUpdateCreateBody(
                        agentId = sim.agent,
                        simApproved = true,
                        txId = Messages.NULL_UUID, // Match purely via callbackId!
                        items = listOf(Triple(realLmItemId, lmCallbackId, Triple(landmarksId, realLmAssetId, "Plaza Landmark"))),
                        assetType = 3,
                        invType = 3,
                    ),
                    true,
                ),
            )
            val _ = session.inventory.awaitState(what = "pushed landmark item") { inv ->
                inv.items[landmarksId].orEmpty().any { it.id == realLmItemId }
            }
            val lmItems = session.inventory.value.items[landmarksId].orEmpty()
            assertFalse("Synthetic landmark txId must be replaced", lmItems.any { it.id == syntheticLmId })
            val storedLm = lmItems.single { it.id == realLmItemId }
            assertEquals(realLmAssetId, storedLm.assetId)

            // 2. Notecard creation: sends unique callbackId and returns server-assigned item_id & asset_id
            val realNcItemId = UUID.randomUUID()
            val realNcAssetId = UUID.randomUUID()
            val createDeferred = async {
                session.createNotecardAsync(notecardsId, name = "Meeting Notes")
            }
            val createNcBody = sim.awaitState(what = "2nd CreateInventoryItem packet") { s ->
                s.packets.filter { it.first == Msg.CreateInventoryItem }.getOrNull(1)?.second
            }
            val ncReader = WireReader(createNcBody)
            ncReader.uuid() // agentId
            ncReader.uuid() // sessionId
            val ncCallbackId = ncReader.u32()
            ncReader.uuid() // folderId
            val ncTxId = ncReader.uuid()
            assertNotEquals("Each creation must use a unique callbackId", lmCallbackId, ncCallbackId)

            sim.inject(
                Outgoing(
                    Msg.UpdateCreateInventoryItem,
                    buildUpdateCreateBody(
                        agentId = sim.agent,
                        simApproved = true,
                        txId = ncTxId, // Match via txId/callbackId
                        items = listOf(Triple(realNcItemId, ncCallbackId, Triple(notecardsId, realNcAssetId, "Meeting Notes"))),
                        assetType = 7,
                        invType = 7,
                    ),
                    true,
                ),
            )
            val createdNc = createDeferred.await()
            assertEquals(realNcItemId, createdNc.id)
            assertEquals(realNcAssetId, createdNc.assetId)
            val ncItems = session.inventory.value.items[notecardsId].orEmpty()
            assertTrue(ncItems.any { it.id == realNcItemId && it.assetId == realNcAssetId })
            assertFalse(ncItems.any { it.id == ncTxId })
        } finally {
            session.logout()
            scope.cancel()
            sim.close()
        }
    }

    @Test
    fun deRezAckAndAcquisitionFlowsInvalidateLoadedTargetFolders(): Unit = runBlocking {
        val sim = FakeSim()
        val seedUrl = "http://fake.local/seed"
        val fetchCapUrl = "http://fake.local/fetch-descendents"
        val fetchedFolders = CopyOnWriteArrayList<UUID>()
        val fetchSignal = TestSignal()
        val fetchGate = AtomicReference<CompletableDeferred<Unit>?>(null)
        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ) = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                if (url == seedUrl) {
                    return HttpResponse(200, Llsd.toXml(mapOf("FetchInventoryDescendents2" to fetchCapUrl)).toByteArray())
                }
                fetchGate.get()?.await()
                val req = Llsd.parseXml(body) as Map<*, *>
                val folderReq = (req["folders"] as List<*>).first() as Map<*, *>
                val fid = folderReq["folder_id"] as UUID
                fetchedFolders += fid
                fetchSignal.signal()
                return HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "folders" to listOf(
                                mapOf(
                                    "folder_id" to fid,
                                    "version" to 2,
                                    "descendents" to 0,
                                    "categories" to emptyList<Any>(),
                                    "items" to emptyList<Any>(),
                                ),
                            ),
                        ),
                    ).toByteArray(),
                )
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        try {
            session.connect(buildLogin(sim, seedUrl))
            val _ = session.region.awaitState(what = "region") { it != null }
            val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2") {
                "FetchInventoryDescendents2" in it
            }

            // Load folders into InventoryState.loaded
            session.fetchInventoryFolder(objectsId)
            session.fetchInventoryFolder(notecardsId)
            session.fetchInventoryFolder(receivedId)
            assertTrue(objectsId in session.inventory.value.loaded)
            assertTrue(notecardsId in session.inventory.value.loaded)
            assertTrue(receivedId in session.inventory.value.loaded)

            // 1. takeObject marks Objects stale immediately and DeRezAck(success=true) also invalidates
            session.takeObject(localId = 1001L)
            assertFalse("takeObject should invalidate Objects folder", objectsId in session.inventory.value.loaded)
            val derezBody = sim.awaitPacket(Msg.DeRezObject)
            val dr = WireReader(derezBody)
            dr.uuid()
            dr.uuid()
            dr.uuid()
            dr.u8()
            dr.uuid()
            val derezTxId = dr.uuid()
            // Re-load Objects, then confirm DeRezAck(success=true) refreshes it
            session.fetchInventoryFolder(objectsId)
            assertTrue(objectsId in session.inventory.value.loaded)
            val fetchesBeforeAck = fetchedFolders.count { it == objectsId }
            sim.inject(Outgoing(Msg.DeRezAck, WireWriter().uuid(derezTxId).bool(true).toByteArray(), true))
            fetchSignal.awaitCondition(what = "Objects folder re-fetched after DeRezAck") {
                fetchedFolders.count { it == objectsId } > fetchesBeforeAck
            }
            val _ = session.inventory.awaitState(what = "Objects folder loaded after DeRezAck") {
                objectsId in it.loaded
            }

            // 2. buyObject (Copy) marks destination folder (Received Items) stale
            session.fetchInventoryFolder(receivedId)
            assertTrue(receivedId in session.inventory.value.loaded)
            session.buyObject(localId = 1002L, saleType = 2, salePrice = 0, objectName = "Free Chair")
            assertFalse("buyObject(Copy) should invalidate Received Items folder", receivedId in session.inventory.value.loaded)

            // 3. copyTaskInventoryToFolder marks target folder stale
            assertTrue(notecardsId in session.inventory.value.loaded)
            session.copyTaskInventoryToFolder(localId = 1003L, folderId = notecardsId, itemId = UUID.randomUUID())
            assertFalse("copyTaskInventoryToFolder should invalidate target folder", notecardsId in session.inventory.value.loaded)

            // 4. acceptOffer marks target folder stale (task offer -> assetType folder; resident offer -> folder + Received Items)
            session.fetchInventoryFolder(notecardsId)
            assertTrue(notecardsId in session.inventory.value.loaded)
            val taskFetchGate = CompletableDeferred<Unit>()
            fetchGate.set(taskFetchGate)
            session.acceptOffer(
                PendingOffer.InventoryOffer(
                    id = UUID.randomUUID(),
                    fromId = UUID.randomUUID(),
                    fromName = "Vendor Box",
                    text = "Instructions",
                    assetType = 7,
                    isTaskOffer = true,
                ),
            )
            assertFalse("acceptOffer(task) should invalidate Notecards folder", notecardsId in session.inventory.value.loaded)
            fetchGate.set(null)
            taskFetchGate.complete(Unit)
            val _ = session.inventory.awaitState(what = "Notecards folder loaded") { notecardsId in it.loaded }

            session.fetchInventoryFolder(objectsId)
            session.fetchInventoryFolder(receivedId)
            val residentFetchGate = CompletableDeferred<Unit>()
            fetchGate.set(residentFetchGate)
            session.acceptOffer(
                PendingOffer.InventoryOffer(
                    id = UUID.randomUUID(),
                    fromId = UUID.randomUUID(),
                    fromName = "Alice",
                    text = "Gift Crate",
                    assetType = 6,
                    isTaskOffer = false,
                ),
            )
            assertFalse("acceptOffer(resident) should invalidate Objects folder", objectsId in session.inventory.value.loaded)
            assertFalse("acceptOffer(resident) should invalidate Received Items folder", receivedId in session.inventory.value.loaded)
            fetchGate.set(null)
            residentFetchGate.complete(Unit)
            val _ = session.inventory.awaitState(what = "Objects and Received Items folders loaded") {
                objectsId in it.loaded && receivedId in it.loaded
            }
        } finally {
            session.logout()
            scope.cancel()
            sim.close()
        }
    }

    @Test
    fun fetchInventoryFolderDeduplicatesParsesStringUuidsHandlesBadFoldersAndSkipsPartialPruning() = runBlocking {
        val sim = FakeSim()
        val seedUrl = "http://fake.local/seed"
        val fetchCapUrl = "http://fake.local/fetch-descendents"
        val postCount = AtomicInteger(0)
        val postSignal = TestSignal()
        val fetchGate = CompletableDeferred<Unit>()
        val mode = CopyOnWriteArrayList<String>()
        mode += "dedupe"

        val strItemId = UUID.randomUUID()
        val strAssetId = UUID.randomUUID()
        val strCreatorId = UUID.randomUUID()
        val strChildFolderId = UUID.randomUUID()

        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ) = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                if (url == seedUrl) {
                    return HttpResponse(200, Llsd.toXml(mapOf("FetchInventoryDescendents2" to fetchCapUrl)).toByteArray())
                }
                postCount.incrementAndGet()
                postSignal.signal()
                return when (mode.last()) {
                    "dedupe" -> {
                        fetchGate.await()
                        // String-encoded UUIDs + version & descendents metadata
                        HttpResponse(
                            200,
                            Llsd.toXml(
                                mapOf(
                                    "folders" to listOf(
                                        mapOf(
                                            "folder_id" to objectsId.toString(),
                                            "version" to 12,
                                            "descendents" to 3,
                                            "categories" to listOf(
                                                mapOf(
                                                    "category_id" to customSubfolderId.toString(),
                                                    "parent_id" to objectsId.toString(),
                                                    "name" to "Saved Builds",
                                                    "type_default" to -1,
                                                    "version" to 4,
                                                    "descendents" to 1,
                                                ),
                                                mapOf(
                                                    "category_id" to strChildFolderId.toString(),
                                                    "parent_id" to objectsId.toString(),
                                                    "name" to "String UUID Folder",
                                                    "type_default" to -1,
                                                    "version" to 2,
                                                    "descendents" to 0,
                                                ),
                                            ),
                                            "items" to listOf(
                                                mapOf(
                                                    "item_id" to strItemId.toString(),
                                                    "parent_id" to objectsId.toString(),
                                                    "name" to "String UUID Prim",
                                                    "desc" to "Parsed from string UUIDs",
                                                    "type" to 6,
                                                    "inv_type" to 6,
                                                    "asset_id" to strAssetId.toString(),
                                                    "permissions" to mapOf(
                                                        "creator_id" to strCreatorId.toString(),
                                                        "owner_id" to sim.agent.toString(),
                                                    ),
                                                ),
                                            ),
                                        ),
                                    ),
                                ),
                            ).toByteArray(),
                        )
                    }

                    "partial_descendents" -> {
                        // Reports descendents=5 but returns only 1 item and omits customSubfolderId -> must NOT prune!
                        HttpResponse(
                            200,
                            Llsd.toXml(
                                mapOf(
                                    "folders" to listOf(
                                        mapOf(
                                            "folder_id" to objectsId,
                                            "version" to 13,
                                            "descendents" to 5,
                                            "categories" to emptyList<Any>(),
                                            "items" to listOf(
                                                mapOf(
                                                    "item_id" to strItemId,
                                                    "parent_id" to objectsId,
                                                    "name" to "String UUID Prim",
                                                    "type" to 6,
                                                    "inv_type" to 6,
                                                    "asset_id" to strAssetId,
                                                ),
                                            ),
                                        ),
                                    ),
                                ),
                            ).toByteArray(),
                        )
                    }

                    "partial_skipped" -> {
                        // Contains 1 malformed item (skippedRecords > 0) and omits customSubfolderId -> must NOT prune!
                        HttpResponse(
                            200,
                            Llsd.toXml(
                                mapOf(
                                    "folders" to listOf(
                                        mapOf(
                                            "folder_id" to objectsId,
                                            "version" to 14,
                                            "descendents" to 1,
                                            "categories" to emptyList<Any>(),
                                            "items" to listOf(
                                                mapOf("name" to "Broken Item Without ID"),
                                                mapOf(
                                                    "item_id" to strItemId,
                                                    "parent_id" to objectsId,
                                                    "name" to "String UUID Prim",
                                                    "type" to 6,
                                                    "inv_type" to 6,
                                                    "asset_id" to strAssetId,
                                                ),
                                            ),
                                        ),
                                    ),
                                ),
                            ).toByteArray(),
                        )
                    }

                    "bad_folders" -> {
                        HttpResponse(
                            200,
                            Llsd.toXml(
                                mapOf(
                                    "folders" to emptyList<Any>(),
                                    "bad_folders" to listOf(
                                        mapOf(
                                            "folder_id" to notecardsId.toString(),
                                            "error" to "Folder not found on inventory service",
                                        ),
                                    ),
                                ),
                            ).toByteArray(),
                        )
                    }

                    else -> HttpResponse(500, ByteArray(0))
                }
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        try {
            session.connect(buildLogin(sim, seedUrl))
            val _ = session.region.awaitState(what = "region") { it != null }
            val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2") {
                "FetchInventoryDescendents2" in it
            }

            // 1. Concurrent fetch deduplication + string UUID parsing + version/descendents metadata
            val f1 = async { session.fetchInventoryFolder(objectsId) }
            val f2 = async { session.fetchInventoryFolder(objectsId) }
            postSignal.awaitCondition(what = "1 deduplicated fetch POST") { postCount.get() == 1 }
            delay(50)
            assertEquals("Concurrent fetches for same folder must deduplicate to 1 HTTP POST", 1, postCount.get())
            fetchGate.complete(Unit)
            f1.await()
            f2.await()
            assertEquals(1, postCount.get())

            val inv = session.inventory.value
            val objFolder = inv.folders[objectsId]
            assertNotNull(objFolder)
            assertEquals(12, objFolder!!.version)
            assertEquals(3, objFolder.descendents)
            assertNotNull("String-UUID child folder must be parsed", inv.folders[strChildFolderId])
            assertEquals(4, inv.folders[customSubfolderId]?.version)
            assertEquals(1, inv.folders[customSubfolderId]?.descendents)
            val parsedItem = inv.items[objectsId].orEmpty().singleOrNull { it.id == strItemId }
            assertNotNull("String-UUID item must be parsed", parsedItem)
            assertEquals(strAssetId, parsedItem!!.assetId)
            assertEquals(strCreatorId, parsedItem.creatorId)

            // 2. Partial response (returnedCount < descendents) must NOT prune cached subfolders/subtrees
            mode += "partial_descendents"
            session.fetchInventoryFolder(objectsId, force = true)
            assertNotNull("Cached subfolder must survive partial descendents response", session.inventory.value.folders[customSubfolderId])
            assertNotNull("Nested subtree must survive partial descendents response", session.inventory.value.folders[nestedLeafFolderId])

            // 3. Partial response (skippedRecords > 0) must NOT prune cached subfolders/subtrees
            mode += "partial_skipped"
            session.fetchInventoryFolder(objectsId, force = true)
            assertNotNull("Cached subfolder must survive skippedRecords response", session.inventory.value.folders[customSubfolderId])
            assertNotNull("Nested subtree must survive skippedRecords response", session.inventory.value.folders[nestedLeafFolderId])

            // 4. bad_folders throws descriptive IOException and does not mark folder loaded
            mode += "bad_folders"
            var badError: IOException? = null
            try {
                session.fetchInventoryFolder(notecardsId)
            } catch (e: IOException) {
                badError = e
            }
            assertNotNull("Expected IOException for bad_folders entry", badError)
            assertTrue(badError!!.message.orEmpty().contains("Folder not found", ignoreCase = true))
            assertFalse(notecardsId in session.inventory.value.loaded)
            assertNull(session.inventory.value.items[notecardsId])
        } finally {
            session.logout()
            scope.cancel()
            sim.close()
        }
    }

    @Test
    fun deRezAckReportsRejectionsAndRefreshesUnloadedObjectsAndTrashFolders(): Unit = runBlocking {
        val sim = FakeSim()
        val seedUrl = "http://fake.local/seed"
        val fetchCapUrl = "http://fake.local/fetch-descendents"
        val trashId = UUID.fromString("00000000-0000-4000-8000-000000000014")
        val fetchedFolders = CopyOnWriteArrayList<UUID>()
        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ) = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                if (url == seedUrl) {
                    return HttpResponse(200, Llsd.toXml(mapOf("FetchInventoryDescendents2" to fetchCapUrl)).toByteArray())
                }
                val req = Llsd.parseXml(body) as Map<*, *>
                val folderReq = (req["folders"] as List<*>).first() as Map<*, *>
                val fid = folderReq["folder_id"] as UUID
                fetchedFolders += fid
                val categories = if (fid == rootId) {
                    listOf(
                        mapOf(
                            "folder_id" to objectsId,
                            "parent_id" to rootId,
                            "name" to "Objects",
                            "type_default" to 6,
                            "version" to 1,
                        ),
                        mapOf(
                            "folder_id" to trashId,
                            "parent_id" to rootId,
                            "name" to "Trash",
                            "type_default" to 14,
                            "version" to 1,
                        ),
                    )
                } else {
                    emptyList<Any>()
                }
                return HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "folders" to listOf(
                                mapOf(
                                    "folder_id" to fid,
                                    "version" to 2,
                                    "descendents" to categories.size,
                                    "categories" to categories,
                                    "items" to emptyList<Any>(),
                                ),
                            ),
                        ),
                    ).toByteArray(),
                )
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        try {
            // Connect with an inventory skeleton that has ONLY root (neither Objects nor Trash loaded yet).
            val minimalLogin = buildLogin(sim, seedUrl).copy(
                inventorySkeleton = listOf(InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1)),
            )
            session.connect(minimalLogin)
            val _ = session.region.awaitState(what = "region") { it != null }
            val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }
            assertNull(session.inventory.value.folders[objectsId])
            assertNull(session.inventory.value.folders[trashId])

            fun readTxId(packet: ByteArray): UUID {
                val r = WireReader(packet)
                r.uuid() // AgentID
                r.uuid() // SessionID
                r.uuid() // GroupID
                r.u8() // Destination
                r.uuid() // DestinationID
                return r.uuid() // TransactionID
            }

            // 1. DeRezAck(success = false) on takeObject emits a user-visible system failure notice.
            sim.packets.clear()
            session.takeObject(localId = 2001L)
            val failTakeBody = sim.awaitPacket(Msg.DeRezObject)
            val failTakeTx = readTxId(failTakeBody)
            sim.inject(Outgoing(Msg.DeRezAck, WireWriter().uuid(failTakeTx).bool(false).toByteArray(), true))
            val errEntry = session.chat.awaitStateValue(what = "Could not take object chat") { lines ->
                lines.lastOrNull { it.text.contains("Could not take object", ignoreCase = true) }
            }
            assertTrue(errEntry.text.contains("rejected", ignoreCase = true))

            // 2. trashObject called before Trash is loaded still tracks folderType=14; once Trash exists in skeleton,
            //    DeRezAck(success = true) resolves Trash and fetches it.
            sim.packets.clear()
            session.trashObject(localId = 2002L)
            val trashBody = sim.awaitPacket(Msg.DeRezObject)
            val trashTx = readTxId(trashBody)

            // Load root so Objects (6) and Trash (14) enter _inventory.folders
            session.fetchInventoryFolder(rootId)
            assertNotNull(session.inventory.value.folders[trashId])
            assertFalse(trashId in session.inventory.value.loaded)

            fetchedFolders.clear()
            sim.inject(Outgoing(Msg.DeRezAck, WireWriter().uuid(trashTx).bool(true).toByteArray(), true))
            val _ = session.inventory.awaitState(what = "Trash folder loaded after DeRezAck") { trashId in it.loaded }
            assertTrue(trashId in fetchedFolders)

            // 3. takeCopyObject when Objects starts unloaded refreshes Objects on DeRezAck(success = true).
            assertFalse(objectsId in session.inventory.value.loaded)
            sim.packets.clear()
            session.takeCopyObject(localId = 2003L)
            val takeCopyBody = sim.awaitPacket(Msg.DeRezObject)
            val takeCopyTx = readTxId(takeCopyBody)
            fetchedFolders.clear()
            sim.inject(Outgoing(Msg.DeRezAck, WireWriter().uuid(takeCopyTx).bool(true).toByteArray(), true))
            val _ = session.inventory.awaitState(what = "Objects folder loaded after DeRezAck") { objectsId in it.loaded }
            assertTrue(objectsId in fetchedFolders)
            assertTrue(objectsId in session.inventory.value.loaded)
        } finally {
            session.logout()
            scope.cancel()
            sim.close()
        }
    }

    @Test
    fun acceptOfferAutomaticallyFetchesInvalidatedFoldersAndHandlesErrors() = runBlocking {
        val sim = FakeSim()
        val seedUrl = "http://fake.local/seed"
        val fetchCapUrl = "http://fake.local/fetch-descendents"
        val fetchedFolderIds = CopyOnWriteArrayList<UUID>()
        val fetchIdsSignal = TestSignal()
        val deliveredNotecardId = UUID.randomUUID()
        val deliveredObjectId = UUID.randomUUID()
        val deliveredReceivedId = UUID.randomUUID()
        val failFetches = AtomicBoolean(false)

        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ) = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                if (url == seedUrl) {
                    return HttpResponse(200, Llsd.toXml(mapOf("FetchInventoryDescendents2" to fetchCapUrl)).toByteArray())
                }
                val req = Llsd.parseXml(body) as Map<*, *>
                val folderReq = (req["folders"] as List<*>).first() as Map<*, *>
                val fid = folderReq["folder_id"] as UUID
                fetchedFolderIds += fid
                fetchIdsSignal.signal()
                if (failFetches.get()) {
                    return HttpResponse(500, ByteArray(0))
                }
                val items = when (fid) {
                    notecardsId -> listOf(
                        mapOf(
                            "item_id" to deliveredNotecardId,
                            "parent_id" to notecardsId,
                            "name" to "Vendor Instructions",
                            "type" to 7,
                            "inv_type" to 7,
                        ),
                    )

                    objectsId -> listOf(
                        mapOf(
                            "item_id" to deliveredObjectId,
                            "parent_id" to objectsId,
                            "name" to "Friend Crate",
                            "type" to 6,
                            "inv_type" to 6,
                        ),
                    )

                    receivedId -> listOf(
                        mapOf(
                            "item_id" to deliveredReceivedId,
                            "parent_id" to receivedId,
                            "name" to "Friend Received Gift",
                            "type" to 6,
                            "inv_type" to 6,
                        ),
                    )

                    else -> emptyList()
                }
                return HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "folders" to listOf(
                                mapOf(
                                    "folder_id" to fid,
                                    "version" to 3,
                                    "descendents" to items.size,
                                    "categories" to emptyList<Any>(),
                                    "items" to items,
                                ),
                            ),
                        ),
                    ).toByteArray(),
                )
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        try {
            session.connect(buildLogin(sim, seedUrl))
            val _ = session.region.awaitState(what = "region") { it != null }
            val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }

            // 1. Task offer accept triggers background fetch of destination folder and populates delivered item.
            session.acceptOffer(
                PendingOffer.InventoryOffer(
                    id = UUID.randomUUID(),
                    fromId = UUID.randomUUID(),
                    fromName = "Vendor Box",
                    text = "Vendor Instructions",
                    assetType = 7,
                    isTaskOffer = true,
                ),
            )
            val _ = session.inventory.awaitStateValue(what = "delivered notecard") { inv ->
                inv.items[notecardsId].orEmpty().firstOrNull { it.id == deliveredNotecardId }
            }
            assertTrue(notecardsId in session.inventory.value.loaded)
            assertTrue(notecardsId in fetchedFolderIds)

            // 2. Resident avatar offer accept fetches both destination folder and Received Items.
            fetchedFolderIds.clear()
            session.acceptOffer(
                PendingOffer.InventoryOffer(
                    id = UUID.randomUUID(),
                    fromId = UUID.randomUUID(),
                    fromName = "Alice",
                    text = "Friend Crate",
                    assetType = 6,
                    isTaskOffer = false,
                ),
            )
            val _ = session.inventory.awaitState(what = "delivered object and received item") { inv ->
                val hasObj = inv.items[objectsId].orEmpty().any { it.id == deliveredObjectId }
                val hasRec = inv.items[receivedId].orEmpty().any { it.id == deliveredReceivedId }
                hasObj && hasRec
            }
            assertTrue(objectsId in session.inventory.value.loaded)
            assertTrue(receivedId in session.inventory.value.loaded)
            assertTrue(objectsId in fetchedFolderIds)
            assertTrue(receivedId in fetchedFolderIds)

            // 3. Background fetch failure does not crash and leaves folder stale for retry.
            fetchedFolderIds.clear()
            failFetches.set(true)
            session.acceptOffer(
                PendingOffer.InventoryOffer(
                    id = UUID.randomUUID(),
                    fromId = UUID.randomUUID(),
                    fromName = "Broken Vendor",
                    text = "Unreachable Notecard",
                    assetType = 7,
                    isTaskOffer = true,
                ),
            )
            fetchIdsSignal.awaitCondition(what = "notecards fetch attempted") { notecardsId in fetchedFolderIds }
            delay(100)
            assertFalse(
                "Failed post-accept background fetch must leave folder stale",
                notecardsId in session.inventory.value.loaded,
            )
        } finally {
            session.logout()
            scope.cancel()
            sim.close()
        }
    }

    @Test
    fun copyTaskInventoryToFolderInvalidatesSourceTaskInventoryCacheAndMarksDestFolderStale(): Unit = runBlocking {
        val sim = FakeSim()
        val seedUrl = "http://fake.local/seed"
        val fetchCapUrl = "http://fake.local/fetch-descendents"
        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ) = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                if (url == seedUrl) {
                    return HttpResponse(200, Llsd.toXml(mapOf("FetchInventoryDescendents2" to fetchCapUrl)).toByteArray())
                }
                val req = Llsd.parseXml(body) as Map<*, *>
                val folderReq = (req["folders"] as List<*>).first() as Map<*, *>
                val fid = folderReq["folder_id"] as UUID
                return HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "folders" to listOf(
                                mapOf(
                                    "folder_id" to fid,
                                    "version" to 2,
                                    "descendents" to 0,
                                    "categories" to emptyList<Any>(),
                                    "items" to emptyList<Any>(),
                                ),
                            ),
                        ),
                    ).toByteArray(),
                )
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        try {
            session.connect(buildLogin(sim, seedUrl))
            val _ = session.region.awaitState(what = "region") { it != null }
            val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2") {
                "FetchInventoryDescendents2" in it
            }

            session.fetchInventoryFolder(notecardsId)
            assertTrue(notecardsId in session.inventory.value.loaded)

            val sourceLocalId = 2042L
            val sourceFullId = UUID.randomUUID()
            session.scene.putForTest(SimObject(localId = sourceLocalId, fullId = sourceFullId, ownerId = sim.agent))

            session.requestTaskInventory(sourceLocalId)
            val _ = session.taskInventoryStates.awaitState(what = "task inventory loading") {
                it[sourceFullId] == TaskInventoryLoadState.Loading
            }
            sim.inject(
                Outgoing(
                    Msg.ReplyTaskInventory,
                    WireWriter()
                        .uuid(sourceFullId)
                        .s16(1)
                        .str1("")
                        .toByteArray(),
                    true,
                ),
            )
            val _ = session.taskInventoryStates.awaitState(what = "task inventory loaded") {
                it[sourceFullId] is TaskInventoryLoadState.Loaded
            }
            assertTrue(sourceFullId in session.taskInventories.value)
            assertTrue(sourceFullId in session.taskInventoryStates.value)

            session.copyTaskInventoryToFolder(
                localId = sourceLocalId,
                folderId = notecardsId,
                itemId = UUID.randomUUID(),
            )

            assertFalse(
                "copyTaskInventoryToFolder must remove source object from taskInventories",
                sourceFullId in session.taskInventories.value,
            )
            assertFalse(
                "copyTaskInventoryToFolder must remove source object from taskInventoryStates",
                sourceFullId in session.taskInventoryStates.value,
            )
            assertFalse(
                "copyTaskInventoryToFolder must still mark destination folder stale",
                notecardsId in session.inventory.value.loaded,
            )
        } finally {
            session.logout()
            scope.cancel()
            sim.close()
        }
    }

    @Test
    fun evaluateTaskItemCopyEligibilityValidatesOwnershipCopyMaskAndMissingProperties() {
        val agentId = UUID.randomUUID()
        val otherId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        val objectId = UUID.randomUUID()

        val copyableItem = TaskInventoryItem(
            itemId = UUID.randomUUID(),
            parentId = objectId,
            assetId = UUID.randomUUID(),
            name = "Copyable Notecard",
            description = "",
            assetType = 7,
            invType = 7,
            ownerMask = ObjectPermissionsLogic.PERM_COPY,
            ownerId = agentId,
        )
        val noCopyItem = copyableItem.copy(
            name = "No-Copy Gacha Item",
            ownerMask = ObjectPermissionsLogic.PERM_TRANSFER,
        )
        val ownedProps = ObjectInspectInfo(
            objectId = objectId,
            ownerId = agentId,
            ownerMask = ObjectPermissionsLogic.PERM_ALL,
        )
        val otherOwnerProps = ObjectInspectInfo(
            objectId = objectId,
            ownerId = otherId,
            ownerMask = ObjectPermissionsLogic.PERM_ALL,
        )
        val unloadedProps = ObjectInspectInfo(objectId = objectId)
        val groupOwnedModProps = ObjectInspectInfo(
            objectId = objectId,
            ownerId = null,
            groupId = groupId,
            groupMask = ObjectPermissionsLogic.PERM_MODIFY,
        )

        assertEquals(
            ObjectPermissionsLogic.TaskItemCopyEligibility.ELIGIBLE,
            ObjectPermissionsLogic.evaluateTaskItemCopyEligibility(
                objectProperties = ownedProps,
                objectOwnerId = agentId,
                item = copyableItem,
                agentId = agentId,
            ),
        )
        assertEquals(
            ObjectPermissionsLogic.TaskItemCopyEligibility.ELIGIBLE,
            ObjectPermissionsLogic.evaluateTaskItemCopyEligibility(
                objectProperties = null,
                objectOwnerId = null,
                item = copyableItem.copy(ownerId = null),
                agentId = agentId,
            ),
        )
        assertEquals(
            ObjectPermissionsLogic.TaskItemCopyEligibility.ELIGIBLE,
            ObjectPermissionsLogic.evaluateTaskItemCopyEligibility(
                objectProperties = unloadedProps,
                objectOwnerId = null,
                item = copyableItem.copy(ownerId = null),
                agentId = agentId,
            ),
        )
        assertEquals(
            ObjectPermissionsLogic.TaskItemCopyEligibility.NOT_OWNER,
            ObjectPermissionsLogic.evaluateTaskItemCopyEligibility(
                objectProperties = otherOwnerProps,
                objectOwnerId = otherId,
                item = copyableItem,
                agentId = agentId,
            ),
        )
        assertEquals(
            ObjectPermissionsLogic.TaskItemCopyEligibility.NOT_OWNER,
            ObjectPermissionsLogic.evaluateTaskItemCopyEligibility(
                objectProperties = null,
                objectOwnerId = otherId,
                item = copyableItem.copy(ownerId = null),
                agentId = agentId,
            ),
        )
        assertEquals(
            ObjectPermissionsLogic.TaskItemCopyEligibility.NOT_OWNER,
            ObjectPermissionsLogic.evaluateTaskItemCopyEligibility(
                objectProperties = ownedProps,
                objectOwnerId = agentId,
                item = copyableItem.copy(ownerId = otherId),
                agentId = agentId,
            ),
        )
        assertEquals(
            ObjectPermissionsLogic.TaskItemCopyEligibility.ELIGIBLE,
            ObjectPermissionsLogic.evaluateTaskItemCopyEligibility(
                objectProperties = groupOwnedModProps,
                objectOwnerId = null,
                item = copyableItem.copy(ownerId = null),
                agentId = agentId,
                activeGroupId = groupId,
            ),
        )
        assertEquals(
            ObjectPermissionsLogic.TaskItemCopyEligibility.NOT_OWNER,
            ObjectPermissionsLogic.evaluateTaskItemCopyEligibility(
                objectProperties = groupOwnedModProps,
                objectOwnerId = null,
                item = copyableItem.copy(ownerId = null),
                agentId = agentId,
                activeGroupId = UUID.randomUUID(),
            ),
        )
        assertEquals(
            ObjectPermissionsLogic.TaskItemCopyEligibility.NO_COPY_PERMISSION,
            ObjectPermissionsLogic.evaluateTaskItemCopyEligibility(
                objectProperties = ownedProps,
                objectOwnerId = agentId,
                item = noCopyItem,
                agentId = agentId,
            ),
        )
    }
}
