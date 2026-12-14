package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.OutfitActionResult
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.computeOutfitLinkDiff
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SimObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

class OutfitsSearchSaveAndQuickStripTest {

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val cofId = UUID.fromString("00000000-0000-4000-8000-000000000002")
    private val myOutfitsId = UUID.fromString("00000000-0000-4000-8000-000000000003")
    private val activeOutfitId = UUID.fromString("00000000-0000-4000-8000-000000000004")

    private data class RecordedCall(
        val method: String,
        val url: String,
        val body: String?,
    )

    private fun testItem(
        id: UUID = UUID.randomUUID(),
        parentId: UUID = cofId,
        name: String = "Item",
        assetType: Int = 5,
        invType: Int = 18,
        description: String = "",
        assetId: UUID? = null,
        flags: Int = 0,
    ) = InventoryItem(
        id = id,
        parentId = parentId,
        name = name,
        assetType = assetType,
        invType = invType,
        description = description,
        assetId = assetId,
        flags = flags,
    )

    private fun testLogin(sim: FakeSim, sessionId: UUID = UUID.randomUUID()) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = sessionId.toString(),
        secureSessionId = "",
        circuitCode = 99,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "http://sim.test/seed",
        firstName = "Test",
        lastName = "Resident",
        regionX = 256000,
        regionY = 256000,
        message = "",
        buddies = emptyList(),
        inventoryRootId = rootId.toString(),
        inventorySkeleton = listOf(
            InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1),
            InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
            InventoryFolder(myOutfitsId, rootId, "My Outfits", 48, 1),
            InventoryFolder(activeOutfitId, myOutfitsId, "Formal Evening", 47, 1),
        ),
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun testHttp(
        calls: CopyOnWriteArrayList<RecordedCall>,
        folderItems: Map<UUID, List<InventoryItem>> = emptyMap(),
        failCreateLink: Boolean = false,
    ): Http = object : Http {
        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

        override suspend fun request(
            method: String,
            url: String,
            body: ByteArray?,
            contentType: String?,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse {
            val bodyStr = body?.toString(Charsets.UTF_8)
            calls += RecordedCall(method, url, bodyStr)
            return when {
                method == "POST" && url == "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "InventoryAPIv3" to "http://sim.test/ais",
                            "FetchInventoryDescendents2" to "http://sim.test/fetch",
                        ),
                    ).toByteArray(),
                )

                method == "POST" && url == "http://sim.test/fetch" -> {
                    val req = Llsd.parseXml(body ?: ByteArray(0)) as? Map<*, *>
                    val requested = (req?.get("folders") as? List<*>).orEmpty().mapNotNull { entry ->
                        (entry as? Map<*, *>)?.get("folder_id") as? UUID
                    }
                    val respFolders = requested.map { fid ->
                        val items = folderItems[fid].orEmpty().map { item ->
                            mapOf(
                                "item_id" to item.id,
                                "parent_id" to fid,
                                "name" to item.name,
                                "type" to item.assetType,
                                "inv_type" to item.invType,
                                "asset_id" to (item.assetId ?: Messages.NULL_UUID),
                                "flags" to item.flags,
                                "desc" to item.description,
                            )
                        }
                        mapOf(
                            "folder_id" to fid,
                            "version" to 2,
                            "descendents" to items.size,
                            "categories" to emptyList<Any>(),
                            "items" to items,
                        )
                    }
                    HttpResponse(200, Llsd.toXml(mapOf("folders" to respFolders)).toByteArray())
                }

                method == "POST" && url.startsWith("http://sim.test/ais/category/") -> {
                    if (failCreateLink) {
                        HttpResponse(403, "Forbidden".toByteArray())
                    } else {
                        val req = Llsd.parseXml(body ?: ByteArray(0)) as? Map<*, *>
                        val links = (req?.get("links") as? List<*>).orEmpty()
                        val createdLinks = links.map { entry ->
                            val m = entry as? Map<*, *>
                            mapOf(
                                "item_id" to UUID.randomUUID(),
                                "linked_id" to (m?.get("linked_id") ?: UUID.randomUUID()),
                                "name" to (m?.get("name") ?: ""),
                            )
                        }
                        HttpResponse(
                            200,
                            Llsd.toXml(
                                mapOf(
                                    "_embedded" to mapOf("links" to createdLinks),
                                    "_categories_state" to mapOf(activeOutfitId.toString() to 3),
                                ),
                            ).toByteArray(),
                        )
                    }
                }

                method == "DELETE" -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("_categories_state" to mapOf(activeOutfitId.toString() to 4))).toByteArray(),
                )

                else -> HttpResponse(404, ByteArray(0))
            }
        }
    }

    @Test
    fun computeOutfitLinkDiffComputesStaleMissingAndDeduplicates() {
        val keepTarget = UUID.randomUUID()
        val staleTarget = UUID.randomUUID()
        val newTarget = UUID.randomUUID()
        val keepLink1 = testItem(parentId = activeOutfitId, name = "Shape", assetType = 24, assetId = keepTarget)
        val keepLinkDup = testItem(parentId = activeOutfitId, name = "Shape dup", assetType = 24, assetId = keepTarget)
        val staleLink = testItem(parentId = activeOutfitId, name = "Old Hat", assetType = 24, assetId = staleTarget)
        val folderMarker = testItem(parentId = activeOutfitId, name = "Nested", assetType = 25, assetId = UUID.randomUUID())

        val diff = computeOutfitLinkDiff(
            existingItems = listOf(keepLink1, keepLinkDup, staleLink, folderMarker),
            desiredTargetIds = listOf(keepTarget, newTarget, keepTarget),
        )

        assertEquals(listOf(keepLinkDup.id, staleLink.id), diff.staleLinkIds)
        assertEquals(listOf(newTarget), diff.missingTargetIds)
        assertFalse(diff.isEmpty)

        val identical = computeOutfitLinkDiff(
            existingItems = listOf(keepLink1),
            desiredTargetIds = listOf(keepTarget),
        )
        assertTrue(identical.isEmpty)
    }

    @Test
    fun chunkObjectDetachIdsSplitsIntoMax255Chunks() {
        assertEquals(emptyList<List<Long>>(), ViewerSession.chunkObjectDetachIds(emptyList()))
        assertEquals(listOf(listOf(1L)), ViewerSession.chunkObjectDetachIds(listOf(1L)))
        val exact255 = (1L..255L).toList()
        val exactChunks = ViewerSession.chunkObjectDetachIds(exact255)
        assertEquals(1, exactChunks.size)
        assertEquals(255, exactChunks[0].size)

        val ids260 = (1L..260L).toList()
        val chunks260 = ViewerSession.chunkObjectDetachIds(ids260)
        assertEquals(2, chunks260.size)
        assertEquals(255, chunks260[0].size)
        assertEquals(5, chunks260[1].size)
        assertEquals(ids260, chunks260.flatten())
    }

    @Test
    fun activeBaseOutfitFolderIdResolvesCofFolderLink(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val folderLink = testItem(
                    parentId = cofId,
                    name = "Formal Evening",
                    assetType = ViewerSession.AT_LINK_FOLDER,
                    invType = 8,
                    assetId = activeOutfitId,
                )
                val session = ViewerSession(
                    testHttp(calls, folderItems = mapOf(cofId to listOf(folderLink))),
                    scope,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
                session.connect(testLogin(sim))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }

                assertNull(session.activeBaseOutfitFolderId())
                session.fetchInventoryFolders(listOf(cofId))
                assertEquals(activeOutfitId, session.activeBaseOutfitFolderId())
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun updateCurrentOutfitInPlaceUpdatesDiffWithoutCreatingNewFolder(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val shapeTarget = UUID.randomUUID()
                val oldShirtTarget = UUID.randomUUID()
                val newJacketTarget = UUID.randomUUID()

                val existingShapeLink = testItem(parentId = activeOutfitId, name = "Shape", assetType = 24, assetId = shapeTarget)
                val existingOldShirtLink = testItem(parentId = activeOutfitId, name = "Old Shirt", assetType = 24, assetId = oldShirtTarget)
                val cofShapeLink = testItem(parentId = cofId, name = "Shape", assetType = 24, assetId = shapeTarget)
                val cofNewJacketLink = testItem(parentId = cofId, name = "New Jacket", assetType = 24, assetId = newJacketTarget)
                val cofFolderLink = testItem(parentId = cofId, name = "Formal Evening", assetType = 25, invType = 8, assetId = activeOutfitId)

                val http = testHttp(
                    calls = calls,
                    folderItems = mapOf(
                        cofId to listOf(cofShapeLink, cofNewJacketLink, cofFolderLink),
                        activeOutfitId to listOf(existingShapeLink, existingOldShirtLink),
                    ),
                )
                val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(testLogin(sim))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                val folderCountBefore = session.inventory.value.folders.size
                val res = session.updateCurrentOutfitInPlace(activeOutfitId)

                assertTrue("Expected Success, got $res", res is OutfitActionResult.Success)
                assertEquals(2, (res as OutfitActionResult.Success).itemCount)
                assertEquals(folderCountBefore, session.inventory.value.folders.size)

                // Must NOT create any new folder under My Outfits.
                assertTrue(
                    "Must not POST new category under My Outfits",
                    calls.none { it.method == "POST" && it.url.contains("/category/$myOutfitsId") },
                )
                // Must create only the missing New Jacket link in activeOutfitId.
                val createPosts = calls.filter { it.method == "POST" && it.url.contains("/category/$activeOutfitId") }
                assertEquals(1, createPosts.size)
                val createdBody = createPosts.single().body.orEmpty()
                assertTrue(createdBody.contains(newJacketTarget.toString()))
                assertFalse(createdBody.contains(shapeTarget.toString()))

                // Must delete only the stale Old Shirt link.
                val deletes = calls.filter { it.method == "DELETE" }
                assertEquals(1, deletes.size)
                assertTrue(deletes.single().url.contains(existingOldShirtLink.id.toString()))
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun updateCurrentOutfitInPlacePreservesExistingLinksOnNetworkError(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val oldShirtTarget = UUID.randomUUID()
                val newJacketTarget = UUID.randomUUID()

                val existingOldShirtLink = testItem(parentId = activeOutfitId, name = "Old Shirt", assetType = 24, assetId = oldShirtTarget)
                val cofNewJacketLink = testItem(parentId = cofId, name = "New Jacket", assetType = 24, assetId = newJacketTarget)
                val cofFolderLink = testItem(parentId = cofId, name = "Formal Evening", assetType = 25, invType = 8, assetId = activeOutfitId)

                val http = testHttp(
                    calls = calls,
                    folderItems = mapOf(
                        cofId to listOf(cofNewJacketLink, cofFolderLink),
                        activeOutfitId to listOf(existingOldShirtLink),
                    ),
                    failCreateLink = true,
                )
                val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(testLogin(sim))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                val res = session.updateCurrentOutfitInPlace(activeOutfitId)

                assertTrue("Expected Failed on AIS 403, got $res", res is OutfitActionResult.Failed)
                assertTrue(
                    "Must NOT delete existing links via AIS when creating missing links fails",
                    calls.none { it.method == "DELETE" },
                )
                assertTrue(
                    "Must NOT delete existing links via UDP when creating missing links fails",
                    sim.packets.none { it.first == Msg.RemoveInventoryItem },
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun removeAllClothesResultPreservesBodyPartsAndRlvaLocksInSingleBatch(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val sessionId = UUID.randomUUID()
                val shapeId = UUID.randomUUID()
                val skinId = UUID.randomUUID()
                val hairId = UUID.randomUUID()
                val eyesId = UUID.randomUUID()
                val shirtId = UUID.randomUUID()
                val pantsId = UUID.randomUUID()
                val jacketId = UUID.randomUUID()

                val session = ViewerSession(testHttp(calls), scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(testLogin(sim, sessionId = sessionId))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                // Inject worn wearables via AgentWearablesUpdate.
                val wearablesPacket = buildAgentWearablesUpdate(
                    agentId = sim.agent,
                    sessionId = sessionId,
                    wearables = listOf(
                        Triple(shapeId, UUID.randomUUID(), WearableType.SHAPE.code),
                        Triple(skinId, UUID.randomUUID(), WearableType.SKIN.code),
                        Triple(hairId, UUID.randomUUID(), WearableType.HAIR.code),
                        Triple(eyesId, UUID.randomUUID(), WearableType.EYES.code),
                        Triple(shirtId, UUID.randomUUID(), WearableType.SHIRT.code),
                        Triple(pantsId, UUID.randomUUID(), WearableType.PANTS.code),
                        Triple(jacketId, UUID.randomUUID(), WearableType.JACKET.code),
                    ),
                )
                sim.inject(Outgoing(Msg.AgentWearablesUpdate, wearablesPacket, true))
                val _ = session.wornWearables.awaitState(what = "worn JACKET") {
                    it[WearableType.JACKET]?.isNotEmpty() == true
                }

                // Lock pants via RLVa @remoutfit:pants=n.
                session.setRlvaEnabled(true)
                val rlvaOwner = UUID.randomUUID()
                val _ = session.rlva.processCommand(rlvaOwner, "RLVa Lock", "@remoutfit:pants=n")

                val packetsBefore = sim.packets.count { it.first == Msg.AgentIsNowWearing }
                val res = session.removeAllClothesResult()

                assertTrue("Expected Success, got $res", res is OutfitActionResult.Success)
                val ok = res as OutfitActionResult.Success
                assertEquals(2, ok.itemCount)
                assertTrue("Expected locked RLVa count in detail: ${ok.detail}", ok.detail?.contains("1 locked by RLVa") == true)

                // Mandatory body parts and RLVa-locked pants remain worn; shirt & jacket removed.
                val remaining = session.wornWearables.value
                assertEquals(shapeId, remaining[WearableType.SHAPE]?.single()?.itemId)
                assertEquals(skinId, remaining[WearableType.SKIN]?.single()?.itemId)
                assertEquals(hairId, remaining[WearableType.HAIR]?.single()?.itemId)
                assertEquals(eyesId, remaining[WearableType.EYES]?.single()?.itemId)
                assertEquals(pantsId, remaining[WearableType.PANTS]?.single()?.itemId)
                assertNull(remaining[WearableType.SHIRT])
                assertNull(remaining[WearableType.JACKET])

                // Exactly one AgentIsNowWearing packet sent.
                sim.awaitCondition(what = "AgentIsNowWearing packet") {
                    it.packets.count { p -> p.first == Msg.AgentIsNowWearing } > packetsBefore
                }
                assertEquals(1, sim.packets.count { it.first == Msg.AgentIsNowWearing } - packetsBefore)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun detachAllAttachmentsResultBatches255ObjectDetachFallsBackAndRespectsRlvaAndHuds(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val unresolvedAttachTarget = UUID.randomUUID()
                val cofUnresolvedLink = testItem(
                    parentId = cofId,
                    name = "Unresolved Necklace",
                    assetType = 24,
                    invType = 6,
                    assetId = unresolvedAttachTarget,
                )
                val http = testHttp(calls, folderItems = mapOf(cofId to listOf(cofUnresolvedLink)))
                val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
                session.connect(testLogin(sim))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }
                session.fetchInventoryFolders(listOf(cofId))

                // Populate self avatar + 260 removable body attachments + 1 RLVa-locked chest attachment + 1 HUD.
                val selfLocalId = 100L
                session.scene.putForTest(
                    SimObject(
                        localId = selfLocalId,
                        fullId = sim.agent,
                        pcode = PCode.AVATAR,
                    ),
                )
                val removableLocalIds = (1000L until 1260L).toList()
                for (lid in removableLocalIds) {
                    session.scene.putForTest(
                        SimObject(
                            localId = lid,
                            fullId = UUID.randomUUID(),
                            parentId = selfLocalId,
                            pcode = PCode.PRIM,
                            attachmentPoint = 2, // Skull
                            attachItemId = UUID.randomUUID(),
                        ),
                    )
                }
                val lockedLocalId = 2000L
                session.scene.putForTest(
                    SimObject(
                        localId = lockedLocalId,
                        fullId = UUID.randomUUID(),
                        parentId = selfLocalId,
                        pcode = PCode.PRIM,
                        attachmentPoint = 1, // Chest
                        attachItemId = UUID.randomUUID(),
                    ),
                )
                val hudLocalId = 3000L
                session.scene.putForTest(
                    SimObject(
                        localId = hudLocalId,
                        fullId = UUID.randomUUID(),
                        parentId = selfLocalId,
                        pcode = PCode.PRIM,
                        attachmentPoint = AttachmentPoint.HUD_TOP_RIGHT,
                        attachItemId = UUID.randomUUID(),
                    ),
                )

                session.setRlvaEnabled(true)
                val _ = session.rlva.processCommand(UUID.randomUUID(), "RLVa Lock", "@detach:chest=n")

                val res = session.detachAllAttachmentsResult(includeHuds = false)

                assertTrue("Expected Success, got $res", res is OutfitActionResult.Success)
                val ok = res as OutfitActionResult.Success
                assertEquals(261, ok.itemCount) // 260 scene + 1 unresolved COF
                assertTrue("Expected locked RLVa count in detail: ${ok.detail}", ok.detail?.contains("1 locked by RLVa") == true)

                val detachPackets = sim.awaitState(what = "2 ObjectDetach packets") {
                    it.packets.filter { p -> p.first == Msg.ObjectDetach }.takeIf { list -> list.size == 2 }
                }
                val decodedChunks = detachPackets.map { decodeObjectDetachLocalIds(it.second) }
                assertEquals(listOf(255, 5), decodedChunks.map { it.size })
                val allSentLocalIds = decodedChunks.flatten().toSet()
                assertEquals(removableLocalIds.toSet(), allSentLocalIds)
                assertFalse("RLVa-locked attachment must not be detached", lockedLocalId in allSentLocalIds)
                assertFalse("HUD must not be detached when includeHuds=false", hudLocalId in allSentLocalIds)

                val fallbackPackets = sim.awaitState(what = "DetachAttachmentIntoInv packet") {
                    it.packets.filter { p -> p.first == Msg.DetachAttachmentIntoInv }.takeIf { list -> list.isNotEmpty() }
                }
                assertEquals(1, fallbackPackets.size)
                val fbReader = WireReader(fallbackPackets.single().second)
                assertEquals(sim.agent, fbReader.uuid())
                assertEquals(unresolvedAttachTarget, fbReader.uuid())
            } finally {
                scope.cancel()
            }
        }
    }

    private fun decodeObjectDetachLocalIds(body: ByteArray): List<Long> {
        val r = WireReader(body)
        r.uuid() // agentId
        r.uuid() // sessionId
        val count = r.u8()
        return List(count) { r.u32() }
    }

    private fun buildAgentWearablesUpdate(
        agentId: UUID,
        sessionId: UUID,
        wearables: List<Triple<UUID, UUID, Int>>,
    ): ByteArray {
        val w = WireWriter()
            .uuid(agentId)
            .uuid(sessionId)
            .u32(1L) // serialNum
            .u8(wearables.size)
        for ((itemId, assetId, typeCode) in wearables) {
            w.uuid(itemId).uuid(assetId).u8(typeCode)
        }
        return w.toByteArray()
    }
}
