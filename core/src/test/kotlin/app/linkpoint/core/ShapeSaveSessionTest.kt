package app.linkpoint.core

import app.linkpoint.core.cache.DiskByteCache
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.ShapeSaveResult
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WornWearable
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.UdpAssetUploader
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.LLWearable
import app.linkpoint.core.scene.VisualParams
import app.linkpoint.core.scene.WearablePermissions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

class ShapeSaveSessionTest {

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val bodyPartsId = UUID.fromString("00000000-0000-4000-8000-000000000013")
    private val cofId = UUID.fromString("00000000-0000-4000-8000-000000000046")
    private val myOutfitsId = UUID.fromString("00000000-0000-4000-8000-000000000048")

    private val shapeItemId = UUID.fromString("11111111-0000-4000-8000-000000000011")
    private val shapeAssetId = UUID.fromString("22222222-0000-4000-8000-000000000011")
    private val uploadedAssetId = UUID.fromString("33333333-0000-4000-8000-000000000022")
    private val newShapeItemId = UUID.fromString("11111111-0000-4000-8000-000000000099")
    private val newShapeAssetId = UUID.fromString("33333333-0000-4000-8000-000000000099")
    private val cofShapeLinkId = UUID.fromString("44444444-0000-4000-8000-000000000011")

    private data class HttpCall(val method: String, val url: String, val body: ByteArray?)

    private fun skeleton() = listOf(
        InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1),
        InventoryFolder(bodyPartsId, rootId, "Body Parts", 13, 1),
        InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
        InventoryFolder(myOutfitsId, rootId, "My Outfits", 48, 1),
    )

    private fun buildLogin(sim: FakeSim) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = UUID.randomUUID().toString(),
        circuitCode = 101,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "http://sim.test/seed",
        firstName = "Shape",
        lastName = "Tester",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = rootId.toString(),
        inventorySkeleton = skeleton(),
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun existingShapeAssetText(ownerMaskHex: String = "7fffffff"): String = """
        LLWearable version 22
        Classic Female Shape
        Baseline shape
        	permissions 0
        	{
        		base_mask	7fffffff
        		owner_mask	$ownerMaskHex
        		group_mask	00000000
        		everyone_mask	00000000
        		next_owner_mask	00082000
        		creator_id	00000000-0000-0000-0000-000000000000
        		owner_id	00000000-0000-0000-0000-000000000000
        		last_owner_id	00000000-0000-0000-0000-000000000000
        		group_id	00000000-0000-0000-0000-000000000000
        	}
        	sale_info	0
        	{
        		sale_type	not
        		sale_price	10
        	}
        type 0
        parameters 2
        33 0.5
        8888 0.37
        textures 0
    """.trimIndent()

    private fun buildHttp(
        includeUpdateCap: Boolean,
        shapeOwnerMask: Long = WearablePermissions.PERM_ALL,
        calls: MutableList<HttpCall>,
        createdShapeItems: MutableList<Map<String, Any?>> = mutableListOf(),
        includeViewerAssetCap: Boolean = true,
        viewerAssetHandler: (String) -> HttpResponse = { HttpResponse(200, existingShapeAssetText().toByteArray(Charsets.UTF_8)) },
    ): Http = object : Http {
        override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("GET", url, null, null, headers, timeoutMs)

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs)

        override suspend fun request(
            method: String,
            url: String,
            body: ByteArray?,
            contentType: String?,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse {
            calls += HttpCall(method, url, body)
            return when {
                url == "http://sim.test/seed" -> {
                    val caps = LinkedHashMap<String, String>().apply {
                        put("FetchInventoryDescendents2", "http://sim.test/inv")
                        put("InventoryAPIv3", "http://sim.test/ais")
                        if (includeViewerAssetCap) put("ViewerAsset", "http://sim.test/asset")
                        if (includeUpdateCap) put("UpdateAgentInventory", "http://sim.test/update_inv")
                    }
                    HttpResponse(200, Llsd.toXml(caps).toByteArray())
                }

                url.startsWith("http://sim.test/asset") -> {
                    viewerAssetHandler(url)
                }

                url == "http://sim.test/update_inv" -> {
                    HttpResponse(
                        200,
                        Llsd.toXml(mapOf("uploader" to "http://sim.test/uploader", "state" to "upload")).toByteArray(),
                    )
                }

                url == "http://sim.test/uploader" -> {
                    val assigned = if (createdShapeItems.isNotEmpty()) newShapeAssetId else uploadedAssetId
                    HttpResponse(
                        200,
                        Llsd.toXml(mapOf("state" to "complete", "new_asset" to assigned)).toByteArray(),
                    )
                }

                url == "http://sim.test/inv" -> {
                    val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                    val folderId = ((req["folders"] as List<*>).first() as Map<*, *>)["folder_id"] as UUID
                    val items: List<Map<String, Any?>> = when (folderId) {
                        bodyPartsId -> buildList<Map<String, Any?>> {
                            add(
                                mapOf<String, Any?>(
                                    "item_id" to shapeItemId,
                                    "parent_id" to bodyPartsId,
                                    "name" to "Classic Female Shape",
                                    "type" to 13,
                                    "inv_type" to 18,
                                    "flags" to WearableType.SHAPE.code,
                                    "desc" to "Baseline shape",
                                    "asset_id" to shapeAssetId,
                                    "permissions" to mapOf(
                                        "base_mask" to shapeOwnerMask.toInt(),
                                        "owner_mask" to shapeOwnerMask.toInt(),
                                        "group_mask" to 0,
                                        "everyone_mask" to 0,
                                        "next_owner_mask" to 0x00082000,
                                    ),
                                ),
                            )
                            addAll(createdShapeItems)
                        }

                        cofId -> listOf(
                            mapOf<String, Any?>(
                                "item_id" to cofShapeLinkId,
                                "parent_id" to cofId,
                                "name" to "Classic Female Shape",
                                "type" to 24,
                                "inv_type" to 18,
                                "flags" to WearableType.SHAPE.code,
                                "desc" to "",
                                "linked_id" to shapeItemId,
                            ),
                        )

                        else -> emptyList()
                    }
                    val resp = mapOf(
                        "folders" to listOf(
                            mapOf(
                                "folder_id" to folderId,
                                "categories" to emptyList<Any>(),
                                "items" to items,
                            ),
                        ),
                    )
                    HttpResponse(200, Llsd.toXml(resp).toByteArray())
                }

                url.startsWith("http://sim.test/ais/category/") && method == "POST" -> {
                    val createdLinkId = UUID.randomUUID().toString()
                    HttpResponse(200, """{"_embedded":{"links":[{"item_id":"$createdLinkId"}]}}""".toByteArray())
                }

                url.startsWith("http://sim.test/ais/item/") && method == "DELETE" -> {
                    HttpResponse(200, ByteArray(0))
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }
    }

    private fun injectWornShapeFromSim(sim: FakeSim) {
        val w = WireWriter()
            .uuid(sim.agent)
            .uuid(UUID.randomUUID())
            .u32(1L)
            .u8(1)
            .uuid(shapeItemId)
            .uuid(shapeAssetId)
            .u8(WearableType.SHAPE.code and 0xFF)
        sim.inject(Outgoing(Msg.AgentWearablesUpdate, w.toByteArray(), true))
    }

    @Test
    fun updateAgentInventoryIsExcludedFromCapsWanted() {
        assertFalse("UpdateAgentInventory" in Caps.WANTED)
        assertFalse("UpdateWearableAgentInventory" in Caps.WANTED)
    }

    @Test
    fun saveWornShapeUploadsV22AssetViaUdpAndSyncsWearables(): Unit = runBlocking {
        FakeSim().use { sim ->
            val calls = CopyOnWriteArrayList<HttpCall>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(
                buildHttp(includeUpdateCap = false, calls = calls),
                scope,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                val login = buildLogin(sim)
                val secureId = UUID.fromString(login.secureSessionId)
                session.connect(login)
                val _ = session.capabilities.awaitState(what = "ViewerAsset capability") {
                    it["ViewerAsset"] != null
                }
                session.fetchInventoryFolder(bodyPartsId)
                session.fetchInventoryFolder(cofId)
                injectWornShapeFromSim(sim)
                val _ = session.wornWearables.awaitState(what = "worn shape") {
                    it[WearableType.SHAPE]?.isNotEmpty() == true
                }

                assertTrue(session.canModifyWornShape())

                val eggHead = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_EGG_HEAD }
                val editedParams = VisualParams.writeSlider(VisualParams.defaultParams(), eggHead, 0.80f)

                var uploadedBytes: ByteArray? = null
                var derivedAssetId: UUID? = null
                val responder = scope.launch {
                    val req = sim.awaitState(what = "AssetUploadRequest packet") { f ->
                        f.packets.firstOrNull { it.first == Msg.AssetUploadRequest }
                    }
                    val r = WireReader(req.second)
                    val txId = r.uuid()
                    val assetType = r.u8()
                    r.bool()
                    r.bool()
                    val inlineData = r.bin2()
                    val expectedAsset = UdpAssetUploader.deriveAssetId(txId, secureId)
                    derivedAssetId = expectedAsset
                    uploadedBytes = if (inlineData.isNotEmpty()) {
                        inlineData
                    } else {
                        val xferId = 5001L
                        sim.inject(
                            Messages.requestXfer(
                                xferId = xferId,
                                filename = "",
                                filePath = 0,
                                deleteOnCompletion = false,
                                useBigPackets = false,
                                vFileId = expectedAsset,
                                vFileType = assetType,
                            ),
                        )
                        val out = java.io.ByteArrayOutputStream()
                        var nextPkt = 0
                        while (true) {
                            val pkt = sim.awaitState(what = "SendXferPacket #$nextPkt") { f ->
                                f.packets.asSequence()
                                    .filter { it.first == Msg.SendXferPacket }
                                    .map { Messages.parse(Msg.SendXferPacket, it.second) as app.linkpoint.core.net.Incoming.SendXferPacket }
                                    .firstOrNull { it.xferId == xferId && it.packetNum == nextPkt }
                            }
                            if (pkt.packetNum == 0) out.write(pkt.data, 4, pkt.data.size - 4) else out.write(pkt.data)
                            sim.inject(Messages.confirmXferPacket(xferId, pkt.packetNum.toLong()))
                            if (pkt.isLastPacket) break
                            nextPkt++
                        }
                        out.toByteArray()
                    }
                    val reply = WireWriter().uuid(expectedAsset).u8(assetType).bool(true).toByteArray()
                    sim.inject(Outgoing(Msg.AssetUploadComplete, reply, true))
                    val updateBody = sim.awaitPacket(Msg.UpdateInventoryItem)
                    sim.inject(buildUpdateCreateInventoryItemConfirmation(sim.agent, updateBody, expectedAsset))
                }

                val result = session.saveWornShape(editedParams)
                responder.join()
                assertTrue("Expected Success, got $result", result is ShapeSaveResult.Success)
                val ok = result as ShapeSaveResult.Success
                assertEquals(derivedAssetId, ok.assetId)
                assertTrue(ok.usedUdpFallback)

                // Verify ViewerAsset fetch & UDP AssetUploadRequest payload
                assertTrue(calls.any { it.url.contains("bodypart_id=$shapeAssetId") })
                assertNotNull("Expected UDP AssetUploadRequest payload", uploadedBytes)
                val uploadedWearable = LLWearable.parse(uploadedBytes!!)
                assertEquals(22, uploadedWearable.version)
                assertEquals(0.37f, uploadedWearable.parameters[8888]!!, 0.001f)
                assertEquals(VisualParams.normalizedToWearableFloat(eggHead, 0.80f), uploadedWearable.parameters[646]!!, 0.02f)

                // Verify UpdateInventoryItem, AgentIsNowWearing & AgentSetAppearance were transmitted
                val _ = sim.awaitPacket(Msg.UpdateInventoryItem)
                val _ = sim.awaitPacket(Msg.AgentIsNowWearing)
                val _ = sim.awaitPacket(Msg.AgentSetAppearance)
                assertFalse(sim.received.any { it == Msg.AgentWearablesUpdate })
                assertEquals(derivedAssetId, session.wornWearables.value[WearableType.SHAPE]?.lastOrNull()?.assetId)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun saveWornShapeUsesUdpAssetUploadWithoutCapabilities(): Unit = runBlocking {
        FakeSim().use { sim ->
            val calls = CopyOnWriteArrayList<HttpCall>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(
                buildHttp(includeUpdateCap = false, calls = calls),
                scope,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                val login = buildLogin(sim)
                val secureId = UUID.fromString(login.secureSessionId)
                session.connect(login)
                val _ = session.capabilities.awaitState(what = "ViewerAsset capability") {
                    it["ViewerAsset"] != null
                }
                session.fetchInventoryFolder(bodyPartsId)
                injectWornShapeFromSim(sim)
                val _ = session.wornWearables.awaitState(what = "worn shape") {
                    it[WearableType.SHAPE]?.isNotEmpty() == true
                }

                var derivedAssetId: UUID? = null
                val responder = scope.launch {
                    val req = sim.awaitState(what = "AssetUploadRequest packet") { f ->
                        f.packets.firstOrNull { it.first == Msg.AssetUploadRequest }
                    }
                    val r = WireReader(req.second)
                    val txId = r.uuid()
                    val assetType = r.u8()
                    val expectedAsset = UdpAssetUploader.deriveAssetId(txId, secureId)
                    derivedAssetId = expectedAsset
                    val reply = WireWriter()
                        .uuid(expectedAsset)
                        .u8(assetType)
                        .bool(true)
                        .toByteArray()
                    sim.inject(Outgoing(Msg.AssetUploadComplete, reply, true))
                    val updateBody = sim.awaitPacket(Msg.UpdateInventoryItem)
                    sim.inject(buildUpdateCreateInventoryItemConfirmation(sim.agent, updateBody, expectedAsset))
                }

                val result = session.saveWornShape(VisualParams.defaultParams())
                responder.join()
                assertTrue("Expected Success via UDP upload, got $result", result is ShapeSaveResult.Success)
                val ok = result as ShapeSaveResult.Success
                assertTrue(ok.usedUdpFallback)
                assertEquals(derivedAssetId, ok.assetId)
                val _ = sim.awaitPacket(Msg.AssetUploadRequest)
                val _ = sim.awaitPacket(Msg.UpdateInventoryItem)
                val _ = sim.awaitPacket(Msg.AgentIsNowWearing)
                assertFalse(sim.received.any { it == Msg.AgentWearablesUpdate })
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun saveWornShapeRejectsNoModifyShape(): Unit = runBlocking {
        FakeSim().use { sim ->
            val calls = CopyOnWriteArrayList<HttpCall>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val noModMask = WearablePermissions.PERM_COPY or WearablePermissions.PERM_TRANSFER
            val session = ViewerSession(
                buildHttp(includeUpdateCap = true, shapeOwnerMask = noModMask, calls = calls),
                scope,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitState(what = "UpdateAgentInventory capability") {
                    it["UpdateAgentInventory"] != null
                }
                session.fetchInventoryFolder(bodyPartsId)
                injectWornShapeFromSim(sim)
                val _ = session.wornWearables.awaitState(what = "worn shape") {
                    it[WearableType.SHAPE]?.isNotEmpty() == true
                }

                assertFalse(session.canModifyWornShape())
                val result = session.saveWornShape(VisualParams.defaultParams())
                assertTrue("Expected NotModifiable, got $result", result is ShapeSaveResult.NotModifiable)
                assertFalse(calls.any { it.url == "http://sim.test/update_inv" })
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun saveWornShapeAsCreatesBodyPartUploadsEquipsAndReplacesCofLink(): Unit = runBlocking {
        FakeSim().use { sim ->
            val calls = CopyOnWriteArrayList<HttpCall>()
            val createdItems = CopyOnWriteArrayList<Map<String, Any?>>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(
                buildHttp(includeUpdateCap = true, calls = calls, createdShapeItems = createdItems),
                scope,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                val login = buildLogin(sim)
                val secureId = UUID.fromString(login.secureSessionId)
                session.connect(login)
                val _ = session.capabilities.awaitState(what = "ViewerAsset capability") {
                    it["ViewerAsset"] != null
                }
                session.fetchInventoryFolder(bodyPartsId)
                session.fetchInventoryFolder(cofId)
                injectWornShapeFromSim(sim)
                val _ = session.wornWearables.awaitState(what = "worn shape") {
                    it[WearableType.SHAPE]?.isNotEmpty() == true
                }

                var derivedAssetId: UUID? = null
                var uploadedBytes: ByteArray? = null
                val responder = scope.launch {
                    val createBody = sim.awaitPacket(Msg.CreateInventoryItem)
                    val created = parseCreateInventoryItem(createBody)
                    assertEquals(WearableType.SHAPE.code, created.wearableType)
                    createdItems += mapOf<String, Any?>(
                        "item_id" to newShapeItemId,
                        "parent_id" to bodyPartsId,
                        "name" to "Tall Cyber Shape",
                        "type" to 13,
                        "inv_type" to 18,
                        "flags" to WearableType.SHAPE.code,
                        "desc" to "",
                        "asset_id" to Messages.NULL_UUID,
                    )
                    sim.inject(
                        encodeUpdateCreateInventoryItem(
                            agentId = sim.agent,
                            transactionId = created.transactionId,
                            callbackId = created.callbackId,
                            item = InventoryItem(
                                id = newShapeItemId,
                                parentId = created.folderId,
                                name = created.name,
                                assetType = created.assetType,
                                invType = created.invType,
                                description = created.description,
                                assetId = null,
                                flags = created.wearableType,
                                creatorId = sim.agent,
                                ownerId = sim.agent,
                                baseMask = InventoryItem.PERM_ALL,
                                ownerMask = InventoryItem.PERM_ALL,
                                nextOwnerMask = created.nextOwnerMask,
                            ),
                        ),
                    )
                    val req = sim.awaitState(what = "AssetUploadRequest packet") { f ->
                        f.packets.firstOrNull { it.first == Msg.AssetUploadRequest }
                    }
                    val r = WireReader(req.second)
                    val txId = r.uuid()
                    val assetType = r.u8()
                    r.bool()
                    r.bool()
                    val inlineData = r.bin2()
                    val expectedAsset = UdpAssetUploader.deriveAssetId(txId, secureId)
                    derivedAssetId = expectedAsset
                    uploadedBytes = if (inlineData.isNotEmpty()) {
                        inlineData
                    } else {
                        val xferId = 5002L
                        sim.inject(
                            Messages.requestXfer(
                                xferId = xferId,
                                filename = "",
                                filePath = 0,
                                deleteOnCompletion = false,
                                useBigPackets = false,
                                vFileId = expectedAsset,
                                vFileType = assetType,
                            ),
                        )
                        val out = java.io.ByteArrayOutputStream()
                        var nextPkt = 0
                        while (true) {
                            val pkt = sim.awaitState(what = "SendXferPacket #$nextPkt") { f ->
                                f.packets.asSequence()
                                    .filter { it.first == Msg.SendXferPacket }
                                    .map { Messages.parse(Msg.SendXferPacket, it.second) as app.linkpoint.core.net.Incoming.SendXferPacket }
                                    .firstOrNull { it.xferId == xferId && it.packetNum == nextPkt }
                            }
                            if (pkt.packetNum == 0) out.write(pkt.data, 4, pkt.data.size - 4) else out.write(pkt.data)
                            sim.inject(Messages.confirmXferPacket(xferId, pkt.packetNum.toLong()))
                            if (pkt.isLastPacket) break
                            nextPkt++
                        }
                        out.toByteArray()
                    }
                    val reply = WireWriter().uuid(expectedAsset).u8(assetType).bool(true).toByteArray()
                    sim.inject(Outgoing(Msg.AssetUploadComplete, reply, true))
                    val updateBody = sim.awaitPacket(Msg.UpdateInventoryItem)
                    sim.inject(buildUpdateCreateInventoryItemConfirmation(sim.agent, updateBody, expectedAsset))
                }

                val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
                val shoulderSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_SHOULDER_WIDTH }
                var params = VisualParams.writeSlider(VisualParams.defaultParams(), heightSpec, 0.90f)
                params = VisualParams.writeSlider(params, shoulderSpec, 0.10f)
                val result = session.saveWornShapeAs("Tall Cyber Shape", params)
                responder.join()
                assertTrue("Expected Success, got $result", result is ShapeSaveResult.Success)
                val ok = result as ShapeSaveResult.Success
                assertEquals(newShapeItemId, ok.item.id)
                assertEquals(derivedAssetId, ok.assetId)

                assertNotNull("Expected UDP AssetUploadRequest payload for Save As", uploadedBytes)
                val uploadedWearable = LLWearable.parse(uploadedBytes!!)
                assertEquals(VisualParams.normalizedToWearableFloat(heightSpec, 0.90f), uploadedWearable.parameters[33]!!, 0.03f)
                assertEquals(VisualParams.normalizedToWearableFloat(shoulderSpec, 0.10f), uploadedWearable.parameters[36]!!, 0.03f)

                // Verify new shape is worn, transmitted, and COF old link replaced with new link
                assertEquals(newShapeItemId, session.wornWearables.value[WearableType.SHAPE]?.lastOrNull()?.itemId)
                val _ = sim.awaitPacket(Msg.CreateInventoryItem)
                val _ = sim.awaitPacket(Msg.AgentIsNowWearing)
                val _ = sim.awaitPacket(Msg.AgentSetAppearance)
                assertFalse(sim.received.any { it == Msg.AgentWearablesUpdate })
                assertTrue(calls.any { it.method == "DELETE" && it.url.contains(cofShapeLinkId.toString()) })
                assertTrue(calls.any { it.method == "POST" && it.url.contains("/ais/category/$cofId") })
                val cofItems = session.inventory.value.items[cofId].orEmpty()
                assertTrue(cofItems.any { it.assetId == newShapeItemId })
                assertFalse(cofItems.any { it.id == cofShapeLinkId })
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun rlvaOutfitLocksBlockSaveAndSaveAsWithoutMutatingCof(): Unit = runBlocking {
        FakeSim().use { sim ->
            val calls = CopyOnWriteArrayList<HttpCall>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(
                buildHttp(includeUpdateCap = true, calls = calls),
                scope,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitState(what = "UpdateAgentInventory capability") {
                    it["UpdateAgentInventory"] != null
                }
                session.fetchInventoryFolder(bodyPartsId)
                session.fetchInventoryFolder(cofId)
                injectWornShapeFromSim(sim)
                val _ = session.wornWearables.awaitState(what = "worn shape") {
                    it[WearableType.SHAPE]?.isNotEmpty() == true
                }

                session.rlva.enabled = true
                val collarId = UUID.randomUUID()
                session.rlva.processCommand(collarId, "Lock Collar", "@remoutfit:shape=n")

                val saveRes = session.saveWornShape(VisualParams.defaultParams())
                assertTrue("Expected BlockedByRlva on saveWornShape, got $saveRes", saveRes is ShapeSaveResult.BlockedByRlva)

                val saveAsRes = session.saveWornShapeAs("Blocked Shape", VisualParams.defaultParams())
                assertTrue("Expected BlockedByRlva on saveWornShapeAs, got $saveAsRes", saveAsRes is ShapeSaveResult.BlockedByRlva)

                // Neither upload nor COF mutation occurred
                assertFalse(calls.any { it.url == "http://sim.test/update_inv" })
                assertFalse(calls.any { it.method == "DELETE" && it.url.contains("/ais/item/") })
                assertEquals(shapeItemId, session.wornWearables.value[WearableType.SHAPE]?.lastOrNull()?.itemId)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    private fun serveUdpWearable(sim: FakeSim, transferId: UUID, payload: ByteArray) {
        val split = (payload.size / 2).coerceAtLeast(1)
        val p0 = payload.copyOfRange(0, split)
        val p1 = payload.copyOfRange(split, payload.size)
        sim.inject(Messages.transferInfo(transferId, size = payload.size, status = Messages.TRANSFER_STATUS_OK))
        if (p1.isEmpty()) {
            sim.inject(Messages.transferPacket(transferId, packet = 0, status = Messages.TRANSFER_STATUS_DONE, data = p0))
        } else {
            sim.inject(Messages.transferPacket(transferId, packet = 0, status = Messages.TRANSFER_STATUS_OK, data = p0))
            sim.inject(Messages.transferPacket(transferId, packet = 1, status = Messages.TRANSFER_STATUS_DONE, data = p1))
        }
    }

    @Test
    fun fetchWearableAssetAndFetchWornWearableFallbackToUdpWithoutViewerAssetCap(): Unit = runBlocking {
        val cacheDir = Files.createTempDirectory("linkpoint-udp-wearable-cache").toFile()
        val diskCache = DiskByteCache(cacheDir, initialMaxBytes = 1024L * 1024L)
        val shirtItemId = UUID.fromString("11111111-0000-4000-8000-000000000055")
        val shirtAssetId = UUID.fromString("22222222-0000-4000-8000-000000000055")
        val shapeBytes = existingShapeAssetText().toByteArray(Charsets.UTF_8)
        val shirtBytes = LLWearable.createDefault(WearableType.SHIRT, "Legacy OpenSim Shirt")
            .copy(parameters = linkedMapOf(606 to 0.42f))
            .serializeBytes()
        val transferLog = CopyOnWriteArrayList<Pair<UUID, Int>>()

        FakeSim().use { sim ->
            sim.onTransferRequest = { fakeSim, transferId, assetId, assetType ->
                transferLog += assetId to assetType
                when {
                    assetId == shapeAssetId && assetType == 13 -> serveUdpWearable(fakeSim, transferId, shapeBytes)
                    assetId == shirtAssetId && assetType == 5 -> serveUdpWearable(fakeSim, transferId, shirtBytes)
                    else -> fakeSim.inject(Messages.transferInfo(transferId, status = Messages.TRANSFER_STATUS_UNKNOWN_SOURCE, size = 0))
                }
            }
            val calls = CopyOnWriteArrayList<HttpCall>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(
                buildHttp(includeUpdateCap = false, calls = calls, includeViewerAssetCap = false),
                scope,
                assetDiskCache = diskCache,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitState(what = "seed capabilities") {
                    it["FetchInventoryDescendents2"] != null
                }
                assertTrue(session.capabilities.value["ViewerAsset"] == null)

                // Inject both a bodypart (SHAPE) and clothing (SHIRT) wearable.
                val wearablesBody = WireWriter()
                    .uuid(sim.agent)
                    .uuid(UUID.randomUUID())
                    .u32(1L)
                    .u8(2)
                    .uuid(shapeItemId).uuid(shapeAssetId).u8(WearableType.SHAPE.code)
                    .uuid(shirtItemId).uuid(shirtAssetId).u8(WearableType.SHIRT.code)
                    .toByteArray()
                sim.inject(Outgoing(Msg.AgentWearablesUpdate, wearablesBody, true))
                val _ = session.wornWearables.awaitState(what = "worn shape and shirt") {
                    it[WearableType.SHAPE]?.isNotEmpty() == true && it[WearableType.SHIRT]?.isNotEmpty() == true
                }

                val fetchedShape = session.fetchWearableAsset(shapeAssetId, WearableType.SHAPE)
                assertEquals("Classic Female Shape", fetchedShape.name)
                assertEquals(0.37f, fetchedShape.parameters[8888]!!, 0.001f)

                val fetchedShirt = session.fetchWornWearable(WearableType.SHIRT)
                assertNotNull(fetchedShirt)
                assertEquals("Legacy OpenSim Shirt", fetchedShirt!!.name)
                assertEquals(0.42f, fetchedShirt.parameters[606]!!, 0.001f)

                assertEquals(listOf(shapeAssetId to 13, shirtAssetId to 5), transferLog.toList())
                assertNotNull(diskCache.get("wearable_bodypart_$shapeAssetId"))
                assertNotNull(diskCache.get("wearable_clothing_$shirtAssetId"))

                // Subsequent fetches must hit disk cache with zero new UDP requests.
                val cachedShape = session.fetchWornWearable(WearableType.SHAPE)
                val cachedShirt = session.fetchWearableAsset(shirtAssetId, WearableType.SHIRT)
                assertEquals("Classic Female Shape", cachedShape?.name)
                assertEquals("Legacy OpenSim Shirt", cachedShirt.name)
                assertEquals(2, transferLog.size)
            } finally {
                session.logout()
                scope.cancel()
                cacheDir.deleteRecursively()
            }
        }
    }

    @Test
    fun fetchWearableAssetFallsBackToUdpOnHttp500AndEmptyBody(): Unit = runBlocking {
        val cacheDir = Files.createTempDirectory("linkpoint-http-fallback-cache").toFile()
        val diskCache = DiskByteCache(cacheDir, initialMaxBytes = 1024L * 1024L)
        val shirtAssetId = UUID.fromString("22222222-0000-4000-8000-000000000066")
        val shapeBytes = existingShapeAssetText().toByteArray(Charsets.UTF_8)
        val shirtBytes = LLWearable.createDefault(WearableType.SHIRT, "UDP Fallback Shirt").serializeBytes()
        val transferLog = CopyOnWriteArrayList<Pair<UUID, Int>>()

        FakeSim().use { sim ->
            sim.onTransferRequest = { fakeSim, transferId, assetId, assetType ->
                transferLog += assetId to assetType
                when {
                    assetId == shapeAssetId && assetType == 13 -> serveUdpWearable(fakeSim, transferId, shapeBytes)
                    assetId == shirtAssetId && assetType == 5 -> serveUdpWearable(fakeSim, transferId, shirtBytes)
                    else -> fakeSim.inject(Messages.transferInfo(transferId, status = Messages.TRANSFER_STATUS_UNKNOWN_SOURCE, size = 0))
                }
            }
            val calls = CopyOnWriteArrayList<HttpCall>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(
                buildHttp(
                    includeUpdateCap = false,
                    calls = calls,
                    includeViewerAssetCap = true,
                    viewerAssetHandler = { url ->
                        if (url.contains("bodypart_id=$shapeAssetId")) {
                            HttpResponse(500, "Internal Server Error".toByteArray())
                        } else {
                            HttpResponse(200, ByteArray(0))
                        }
                    },
                ),
                scope,
                assetDiskCache = diskCache,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitState(what = "ViewerAsset capability") {
                    it["ViewerAsset"] != null
                }

                val shape = session.fetchWearableAsset(shapeAssetId, WearableType.SHAPE)
                assertEquals("Classic Female Shape", shape.name)

                val shirt = session.fetchWearableAsset(shirtAssetId, WearableType.SHIRT)
                assertEquals("UDP Fallback Shirt", shirt.name)

                assertEquals(listOf(shapeAssetId to 13, shirtAssetId to 5), transferLog.toList())
                assertTrue(calls.any { it.url.contains("bodypart_id=$shapeAssetId") })
                assertTrue(calls.any { it.url.contains("clothing_id=$shirtAssetId") })
            } finally {
                session.logout()
                scope.cancel()
                cacheDir.deleteRecursively()
            }
        }
    }

    @Test
    fun fetchWearableAssetRefetchesWhenDiskCacheHasCorruptBytes(): Unit = runBlocking {
        val cacheDir = Files.createTempDirectory("linkpoint-corrupt-cache").toFile()
        val diskCache = DiskByteCache(cacheDir, initialMaxBytes = 1024L * 1024L)
        diskCache.put("wearable_bodypart_$shapeAssetId", "NOT A VALID LLWEARABLE".toByteArray(Charsets.UTF_8))
        diskCache.put("wearable_$shapeAssetId", "ALSO CORRUPT".toByteArray(Charsets.UTF_8))
        val shapeBytes = existingShapeAssetText().toByteArray(Charsets.UTF_8)

        FakeSim().use { sim ->
            sim.onTransferRequest = { fakeSim, transferId, assetId, assetType ->
                if (assetId == shapeAssetId && assetType == 13) {
                    serveUdpWearable(fakeSim, transferId, shapeBytes)
                } else {
                    fakeSim.inject(Messages.transferInfo(transferId, status = Messages.TRANSFER_STATUS_UNKNOWN_SOURCE, size = 0))
                }
            }
            val calls = CopyOnWriteArrayList<HttpCall>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(
                buildHttp(includeUpdateCap = false, calls = calls, includeViewerAssetCap = false),
                scope,
                assetDiskCache = diskCache,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitState(what = "seed capabilities") {
                    it["FetchInventoryDescendents2"] != null
                }

                val shape = session.fetchWearableAsset(shapeAssetId, WearableType.SHAPE)
                assertEquals("Classic Female Shape", shape.name)
                // Cache must now hold valid wearable bytes.
                val healed = LLWearable.parse(diskCache.get("wearable_bodypart_$shapeAssetId")!!)
                assertEquals("Classic Female Shape", healed.name)
            } finally {
                session.logout()
                scope.cancel()
                cacheDir.deleteRecursively()
            }
        }
    }

    @Test
    fun fetchWearableAssetThrowsIOExceptionWithTransportContextWhenBothHttpAndUdpFail(): Unit = runBlocking {
        FakeSim().use { sim ->
            val calls = CopyOnWriteArrayList<HttpCall>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(
                buildHttp(
                    includeUpdateCap = false,
                    calls = calls,
                    includeViewerAssetCap = true,
                    viewerAssetHandler = { HttpResponse(503, ByteArray(0)) },
                ),
                scope,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitState(what = "ViewerAsset capability") {
                    it["ViewerAsset"] != null
                }

                try {
                    val _ = session.fetchWearableAsset(shapeAssetId, WearableType.SHAPE)
                    fail("Expected IOException when both HTTP ViewerAsset and UDP TransferRequest fail")
                } catch (e: IOException) {
                    val msg = e.message.orEmpty()
                    assertTrue("Expected HTTP status in error: $msg", msg.contains("HTTP 503"))
                    assertTrue("Expected UDP context in error: $msg", msg.contains("UDP TransferRequest"))
                }
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun saveWornShapeFailsClosedWhenExistingAssetFailsToDownloadOrParse(): Unit = runBlocking {
        FakeSim().use { sim ->
            val calls = CopyOnWriteArrayList<HttpCall>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(
                buildHttp(
                    includeUpdateCap = false,
                    calls = calls,
                    includeViewerAssetCap = true,
                    viewerAssetHandler = { HttpResponse(500, ByteArray(0)) },
                ),
                scope,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitState(what = "ViewerAsset capability") {
                    it["ViewerAsset"] != null
                }
                session.fetchInventoryFolder(bodyPartsId)
                injectWornShapeFromSim(sim)
                val _ = session.wornWearables.awaitState(what = "worn shape") {
                    it[WearableType.SHAPE]?.isNotEmpty() == true
                }

                val result = session.saveWornShape(VisualParams.defaultParams())
                assertTrue("Expected ShapeSaveResult.Error on fetch failure, got $result", result is ShapeSaveResult.Error)
                assertFalse("Must not send AssetUploadRequest when existing shape fetch fails", sim.received.any { it == Msg.AssetUploadRequest })
                assertFalse("Must not send UpdateInventoryItem when existing shape fetch fails", sim.received.any { it == Msg.UpdateInventoryItem })
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun saveWornShapePreservesAssetLevelIsModifiableCheckOverUdpFallback(): Unit = runBlocking {
        val noModAssetBytes = existingShapeAssetText(ownerMaskHex = "00080000").toByteArray(Charsets.UTF_8)
        FakeSim().use { sim ->
            sim.onTransferRequest = { fakeSim, transferId, assetId, assetType ->
                if (assetId == shapeAssetId && assetType == 13) {
                    serveUdpWearable(fakeSim, transferId, noModAssetBytes)
                } else {
                    fakeSim.inject(Messages.transferInfo(transferId, status = Messages.TRANSFER_STATUS_UNKNOWN_SOURCE, size = 0))
                }
            }
            val calls = CopyOnWriteArrayList<HttpCall>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(
                buildHttp(
                    includeUpdateCap = false,
                    shapeOwnerMask = WearablePermissions.PERM_ALL,
                    calls = calls,
                    includeViewerAssetCap = false,
                ),
                scope,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitState(what = "seed capabilities") {
                    it["FetchInventoryDescendents2"] != null
                }
                session.fetchInventoryFolder(bodyPartsId)
                injectWornShapeFromSim(sim)
                val _ = session.wornWearables.awaitState(what = "worn shape") {
                    it[WearableType.SHAPE]?.isNotEmpty() == true
                }

                val result = session.saveWornShape(VisualParams.defaultParams())
                assertTrue("Expected NotModifiable from asset permissions over UDP fallback, got $result", result is ShapeSaveResult.NotModifiable)
                assertFalse(sim.received.any { it == Msg.AssetUploadRequest })
                assertFalse(sim.received.any { it == Msg.UpdateInventoryItem })
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun saveWornShapeAsFailsClosedWhenExistingAssetFailsToDownloadOrParse(): Unit = runBlocking {
        FakeSim().use { sim ->
            sim.onTransferRequest = { fakeSim, transferId, assetId, assetType ->
                if (assetId == shapeAssetId && assetType == 13) {
                    // Return corrupt unparseable bytes over UDP as well.
                    serveUdpWearable(fakeSim, transferId, "CORRUPT_WEARABLE_PAYLOAD".toByteArray(Charsets.UTF_8))
                } else {
                    fakeSim.inject(Messages.transferInfo(transferId, status = Messages.TRANSFER_STATUS_UNKNOWN_SOURCE, size = 0))
                }
            }
            val calls = CopyOnWriteArrayList<HttpCall>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(
                buildHttp(
                    includeUpdateCap = false,
                    calls = calls,
                    includeViewerAssetCap = true,
                    viewerAssetHandler = { HttpResponse(200, "ALSO_CORRUPT".toByteArray(Charsets.UTF_8)) },
                ),
                scope,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitState(what = "ViewerAsset capability") {
                    it["ViewerAsset"] != null
                }
                session.fetchInventoryFolder(bodyPartsId)
                injectWornShapeFromSim(sim)
                val _ = session.wornWearables.awaitState(what = "worn shape") {
                    it[WearableType.SHAPE]?.isNotEmpty() == true
                }

                val result = session.saveWornShapeAs("Copy Should Fail Closed", VisualParams.defaultParams())
                assertTrue("Expected ShapeSaveResult.Error when existing shape asset is corrupt, got $result", result is ShapeSaveResult.Error)
                assertFalse("Must not send CreateInventoryItem when existing shape fetch/parse fails", sim.received.any { it == Msg.CreateInventoryItem })
                assertFalse("Must not send AssetUploadRequest when existing shape fetch/parse fails", sim.received.any { it == Msg.AssetUploadRequest })
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }
}
