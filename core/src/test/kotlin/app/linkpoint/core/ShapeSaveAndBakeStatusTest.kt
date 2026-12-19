package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.AppearanceSyncState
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
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.VisualParams
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class ShapeSaveAndBakeStatusTest {

    private suspend fun syncInitialWearables(sim: FakeSim, session: ViewerSession) {
        val marker = WornWearable(WearableType.SHAPE, UUID.randomUUID(), UUID.randomUUID())
        val w = WireWriter().uuid(sim.agent).uuid(UUID.randomUUID()).u32(1L).u8(1)
            .uuid(marker.itemId).uuid(marker.assetId).u8(marker.wearableType.code and 0xFF)
        sim.inject(Outgoing(Msg.AgentWearablesUpdate, w.toByteArray(), true))
        val _ = session.wornWearables.awaitState(what = "initial shape wearable") {
            it[WearableType.SHAPE]?.any { worn -> worn.itemId == marker.itemId } == true
        }
    }

    private fun buildLogin(
        sim: FakeSim,
        rootId: UUID,
        cofId: UUID,
        bodyPartsId: UUID,
        cofInitialVersion: Int = 2,
    ): LoginResult = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = UUID.randomUUID().toString(),
        circuitCode = 5151,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "http://sim.test/seed",
        firstName = "Shape",
        lastName = "Tester",
        regionX = 256000,
        regionY = 256000,
        message = "",
        buddies = emptyList(),
        inventoryRootId = rootId.toString(),
        inventorySkeleton = listOf(
            InventoryFolder(rootId, null, "My Inventory", 8, 1),
            InventoryFolder(cofId, rootId, "Current Outfit", ViewerSession.FT_CURRENT_OUTFIT, cofInitialVersion),
            InventoryFolder(bodyPartsId, rootId, "Body Parts", 13, 1),
        ),
        mfaHash = null,
        raw = emptyMap(),
    )

    @Test
    fun capsWantedExcludesUpdateAgentInventoryAndIncludesNewFileAgentInventory() = runBlocking {
        assertFalse("Caps.WANTED must not request nonexistent UpdateAgentInventory", "UpdateAgentInventory" in Caps.WANTED)
        assertFalse("Caps.WANTED must not request nonexistent UpdateWearableAgentInventory", "UpdateWearableAgentInventory" in Caps.WANTED)
        assertTrue("Caps.WANTED must request NewFileAgentInventory", "NewFileAgentInventory" in Caps.WANTED)
        var requested: List<String> = emptyList()
        val fakeHttp = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                requested = (Llsd.parseXml(body) as? List<*>)?.mapNotNull { it?.toString() }.orEmpty()
                return HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "NewFileAgentInventory" to "https://sim.test/cap/new-file-agent-inv",
                        ),
                    ).toByteArray(),
                )
            }
        }
        val caps = Caps.fetch(fakeHttp, "https://sim.test/seed")
        assertFalse("UpdateAgentInventory" in requested)
        assertFalse("UpdateWearableAgentInventory" in requested)
        assertTrue("NewFileAgentInventory" in requested)
        assertEquals("https://sim.test/cap/new-file-agent-inv", caps["NewFileAgentInventory"])
    }

    @Test
    fun wearableAssetSerializerRoundTripsVisualParamsAndPreservesMetadata() {
        val texId = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val creatorId = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa")
        val existingRaw = """
            LLWearable version 22
            Classic Tall
            Custom tall description
            	permissions 0
            	{
            		base_mask	7fffffff
            		owner_mask	7fffffff
            		group_mask	00000000
            		everyone_mask	00000000
            		next_owner_mask	00082000
            		creator_id	$creatorId
            		owner_id	bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb
            		last_owner_id	00000000-0000-0000-0000-000000000000
            		group_id	00000000-0000-0000-0000-000000000000
            	}
            	sale_info	0
            	{
            		sale_type	not
            		sale_price	25
            	}
            type 0
            parameters 2
            33 0.5000
            999 0.7700
            textures 2
            0 $texId
            1 ${Messages.NULL_UUID}
        """.trimIndent()

        val parsedExisting = LLWearable.parse(existingRaw)
        assertEquals("Classic Tall", parsedExisting.name)
        assertEquals(22, parsedExisting.version)
        assertEquals(creatorId, parsedExisting.permissions.creatorId)
        assertEquals(25, parsedExisting.saleInfo.salePrice)
        assertEquals(Messages.NULL_UUID, parsedExisting.textures[1])

        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.id == 33 }
        val shoulderSpec = VisualParams.EDITABLE_SLIDERS.first { it.id == 36 }
        val hipSpec = VisualParams.EDITABLE_SLIDERS.first { it.id == 37 }
        var params = VisualParams.defaultParams()
        params = VisualParams.writeSlider(params, heightSpec, 0.80f)
        params = VisualParams.writeSlider(params, shoulderSpec, 0.65f)
        params = VisualParams.writeSlider(params, hipSpec, 0.35f)

        val serializedText = parsedExisting.withVisualParams(params).serialize()
        val serializedBytes = serializedText.toByteArray(Charsets.UTF_8)
        assertFalse(
            "Canonical serializer must not emit an extra blank line before permissions",
            serializedText.contains("Custom tall description\n\n\tpermissions"),
        )
        val reparsed = LLWearable.parse(serializedBytes)
        assertEquals("Classic Tall", reparsed.name)
        assertEquals(WearableType.SHAPE.code, reparsed.typeCode)
        assertEquals(VisualParams.normalizedToWearableFloat(heightSpec, 0.80f), reparsed.parameters[33]!!, 0.03f)
        assertEquals(VisualParams.normalizedToWearableFloat(shoulderSpec, 0.65f), reparsed.parameters[36]!!, 0.03f)
        assertEquals(VisualParams.normalizedToWearableFloat(hipSpec, 0.35f), reparsed.parameters[37]!!, 0.03f)
        // Unedited parameter 999 and texture slots (including NULL_UUID) must be preserved
        assertEquals(0.77f, reparsed.parameters[999]!!, 0.001f)
        assertEquals(texId, reparsed.textures[0])
        assertEquals(Messages.NULL_UUID, reparsed.textures[1])
        assertEquals(creatorId, reparsed.permissions.creatorId)
        assertEquals(25, reparsed.saleInfo.salePrice)
        assertTrue(serializedText.contains("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"))
        assertTrue(serializedText.contains("sale_price\t25"))
    }

    @Test
    fun saveAndSyncShapeOnSsaGridUploadsShapeAndAwaitsBakeWithLiveState() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val bodyPartsId = UUID.randomUUID()
        val shapeItemId = UUID.randomUUID()
        val oldAssetId = UUID.randomUUID()
        val newAssetId = UUID.randomUUID()
        val callOrder = CopyOnWriteArrayList<String>()
        val callSignal = TestSignal()
        var uploadedShapeText = ""

        val existingAssetText = """
            LLWearable version 22
            My Custom Shape

            	permissions 0
            	{
            		base_mask	7fffffff
            		owner_mask	7fffffff
            		group_mask	00000000
            		everyone_mask	00000000
            		next_owner_mask	00082000
            		creator_id	00000000-0000-0000-0000-000000000000
            		owner_id	00000000-0000-0000-0000-000000000000
            		last_owner_id	00000000-0000-0000-0000-000000000000
            		group_id	00000000-0000-0000-0000-000000000000
            	}
            type 0
            parameters 1
            777 0.4200
            textures 0
        """.trimIndent()

        val fakeHttp = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
                if (url.startsWith("http://sim.test/viewer-asset") && url.contains("bodypart_id=$oldAssetId")) {
                    callOrder += "viewer_asset"
                    return HttpResponse(200, existingAssetText.toByteArray(Charsets.UTF_8))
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
                "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "FetchInventoryDescendents2" to "http://sim.test/fetch",
                            "ViewerAsset" to "http://sim.test/viewer-asset",
                            "UpdateAgentInventory" to "http://sim.test/update-agent-inv",
                            "UpdateAvatarAppearance" to "http://sim.test/ssa-bake",
                        ),
                    ).toByteArray(),
                )

                "http://sim.test/fetch" -> {
                    val folderMap = mapOf(
                        "folder_id" to bodyPartsId,
                        "version" to 1,
                        "categories" to emptyList<Any>(),
                        "items" to listOf(
                            mapOf(
                                "item_id" to shapeItemId,
                                "parent_id" to bodyPartsId,
                                "name" to "My Custom Shape",
                                "type" to 13,
                                "inv_type" to 18,
                                "asset_id" to oldAssetId,
                                "flags" to WearableType.SHAPE.code,
                                "permissions" to mapOf(
                                    "base_mask" to 0x7FFFFFFF,
                                    "owner_mask" to 0x7FFFFFFF,
                                ),
                            ),
                        ),
                    )
                    HttpResponse(200, Llsd.toXml(mapOf("folders" to listOf(folderMap))).toByteArray())
                }

                "http://sim.test/update-agent-inv" -> {
                    val req = Llsd.parseXml(body).asLlsdMap()
                    assertEquals(shapeItemId, req?.get("item_id"))
                    callOrder += "update_step1"
                    HttpResponse(
                        200,
                        Llsd.toXml(mapOf("state" to "upload", "uploader" to "http://sim.test/upload-shape")).toByteArray(),
                    )
                }

                "http://sim.test/upload-shape" -> {
                    callOrder += "update_step2"
                    uploadedShapeText = body.toString(Charsets.UTF_8)
                    HttpResponse(
                        200,
                        Llsd.toXml(mapOf("state" to "complete", "new_asset" to newAssetId)).toByteArray(),
                    )
                }

                "http://sim.test/ssa-bake" -> {
                    callOrder += "ssa_bake"
                    callSignal.signal()
                    HttpResponse(200, Llsd.toXml(mapOf("success" to true)).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(
                fakeHttp,
                scope,
                appearanceBakeDebounceMs = 10L,
            )
            val observedStates = CopyOnWriteArrayList<AppearanceSyncState>()
            val collector = scope.launch {
                session.appearanceSyncState.collect { observedStates += it }
            }
            try {
                val login = buildLogin(sim, rootId, cofId, bodyPartsId)
                val secureId = UUID.fromString(login.secureSessionId)
                session.connect(login)
                val _ = session.capabilities.awaitState(what = "UpdateAvatarAppearance capability") {
                    it["UpdateAvatarAppearance"] != null
                }
                syncInitialWearables(sim, session)
                session.fetchInventoryFolder(bodyPartsId)
                val shapeItem = session.inventory.value.findItem(shapeItemId)!!
                assertTrue("wearItem must succeed after initial wearables sync", session.wearItem(shapeItem))
                val _ = session.wornWearables.awaitState(what = "worn shape item") {
                    it[WearableType.SHAPE]?.any { w -> w.itemId == shapeItemId } == true
                }
                callSignal.awaitCondition(what = "ssa_bake call") { callOrder.any { it == "ssa_bake" } }
                callOrder.clear()
                observedStates.clear()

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
                    val receivedBytes = if (inlineData.isNotEmpty()) {
                        inlineData
                    } else {
                        val xferId = 6001L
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
                    callOrder += "udp_upload"
                    uploadedShapeText = receivedBytes.toString(Charsets.UTF_8)
                    val reply = WireWriter().uuid(expectedAsset).u8(assetType).bool(true).toByteArray()
                    sim.inject(Outgoing(Msg.AssetUploadComplete, reply, true))
                    val updateBody = sim.awaitPacket(Msg.UpdateInventoryItem)
                    callOrder += "update_inventory_ack"
                    sim.inject(buildUpdateCreateInventoryItemConfirmation(sim.agent, updateBody, expectedAsset))
                }

                val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.id == 33 }
                val shoulderSpec = VisualParams.EDITABLE_SLIDERS.first { it.id == 36 }
                var edited = VisualParams.writeSlider(VisualParams.defaultParams(), heightSpec, 0.90f)
                edited = VisualParams.writeSlider(edited, shoulderSpec, 0.10f)

                val ok = session.saveAndSyncShape(edited)
                responder.join()
                assertTrue("saveAndSyncShape must succeed on SSA grid", ok)
                assertTrue("Final state must be Succeeded", session.appearanceSyncState.value is AppearanceSyncState.Succeeded)
                assertEquals(listOf("viewer_asset", "udp_upload", "update_inventory_ack", "ssa_bake"), callOrder)
                val _ = sim.awaitPacket(Msg.UpdateInventoryItem)

                val parsedUploaded = LLWearable.parse(uploadedShapeText)
                assertEquals(VisualParams.normalizedToWearableFloat(heightSpec, 0.90f), parsedUploaded.parameters[33]!!, 0.03f)
                assertEquals(VisualParams.normalizedToWearableFloat(shoulderSpec, 0.10f), parsedUploaded.parameters[36]!!, 0.03f)
                assertEquals(0.42f, parsedUploaded.parameters[777]!!, 0.001f)
                assertEquals(derivedAssetId, session.wornWearables.value[WearableType.SHAPE]?.firstOrNull()?.assetId)
            } finally {
                collector.cancel()
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun noModifyShapeIsNotOverwrittenAndSaveAsNewCreatesWearableAndUpdatesCof() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val bodyPartsId = UUID.randomUUID()
        val noModShapeId = UUID.randomUUID()
        val noModShapeAssetId = UUID.randomUUID()
        val newShapeItemId = UUID.randomUUID()
        val updateCapCalled = CopyOnWriteArrayList<String>()
        val newFileCapCalled = CopyOnWriteArrayList<String>()
        var bakeCount = 0
        val noModShapeBytes = LLWearable.createDefault(WearableType.SHAPE, "Purchased NoMod Shape").serializeBytes()

        val fakeHttp = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when {
                url.contains("bodypart_id=$noModShapeAssetId") -> HttpResponse(200, noModShapeBytes)
                else -> HttpResponse(404, ByteArray(0))
            }

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = when (url) {
                "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "FetchInventoryDescendents2" to "http://sim.test/fetch",
                            "ViewerAsset" to "http://sim.test/viewer-asset",
                            "UpdateAgentInventory" to "http://sim.test/update-agent-inv",
                            "NewFileAgentInventory" to "http://sim.test/new-file-agent-inv",
                            "UpdateAvatarAppearance" to "http://sim.test/ssa-bake",
                        ),
                    ).toByteArray(),
                )

                "http://sim.test/fetch" -> {
                    val requestedIds = ((Llsd.parseXml(body) as? Map<*, *>)?.get("folders") as? List<*>)
                        .orEmpty()
                        .mapNotNull { (it as? Map<*, *>)?.get("folder_id") as? UUID }
                    val folders = buildList {
                        if (bodyPartsId in requestedIds || requestedIds.isEmpty()) {
                            add(
                                mapOf(
                                    "folder_id" to bodyPartsId,
                                    "version" to 1,
                                    "categories" to emptyList<Any>(),
                                    "items" to listOf(
                                        mapOf(
                                            "item_id" to noModShapeId,
                                            "parent_id" to bodyPartsId,
                                            "name" to "Purchased NoMod Shape",
                                            "type" to 13,
                                            "inv_type" to 18,
                                            "asset_id" to noModShapeAssetId,
                                            "flags" to WearableType.SHAPE.code,
                                            "permissions" to mapOf(
                                                "base_mask" to 0x00008000, // copy only, no PERM_MODIFY
                                                "owner_mask" to 0x00008000,
                                            ),
                                        ),
                                    ),
                                ),
                            )
                        }
                        if (cofId in requestedIds) {
                            add(
                                mapOf(
                                    "folder_id" to cofId,
                                    "version" to 1,
                                    "categories" to emptyList<Any>(),
                                    "items" to emptyList<Any>(),
                                ),
                            )
                        }
                    }
                    HttpResponse(200, Llsd.toXml(mapOf("folders" to folders)).toByteArray())
                }

                "http://sim.test/update-agent-inv" -> {
                    updateCapCalled += "called"
                    HttpResponse(200, Llsd.toXml(mapOf("state" to "upload", "uploader" to "http://sim.test/bad")).toByteArray())
                }

                "http://sim.test/new-file-agent-inv" -> {
                    newFileCapCalled += "called"
                    HttpResponse(500, ByteArray(0))
                }

                "http://sim.test/ssa-bake" -> {
                    bakeCount++
                    HttpResponse(200, Llsd.toXml(mapOf("success" to true)).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(fakeHttp, scope)
            try {
                val login = buildLogin(sim, rootId, cofId, bodyPartsId)
                val secureId = UUID.fromString(login.secureSessionId)
                session.connect(login)
                val _ = session.capabilities.awaitState(what = "NewFileAgentInventory capability") {
                    it["NewFileAgentInventory"] != null
                }
                syncInitialWearables(sim, session)
                session.fetchInventoryFolder(bodyPartsId)
                val noModItem = session.inventory.value.findItem(noModShapeId)!!
                assertFalse("Purchased shape should report canModify == false", noModItem.canModify)
                assertTrue("wearItem must succeed after initial wearables sync", session.wearItem(noModItem))
                val _ = session.wornWearables.awaitState(what = "worn no-mod shape") {
                    it[WearableType.SHAPE]?.any { w -> w.itemId == noModShapeId } == true
                }
                delay(100)
                bakeCount = 0

                val params = VisualParams.defaultParams()
                val overwriteOk = session.saveAndSyncShape(params, saveAsNew = false)
                assertFalse("Must refuse to overwrite no-modify shape", overwriteOk)
                assertTrue("UpdateAgentInventory must NOT be called for no-modify shape", updateCapCalled.isEmpty())
                val failedState = session.appearanceSyncState.value as? AppearanceSyncState.Failed
                assertNotNull(failedState)
                assertTrue("Failed state must indicate requiresSaveAsNew", failedState!!.requiresSaveAsNew)

                var expectedNewAssetId: UUID? = null
                var uploadedWearableName: String? = null
                val responder = scope.launch {
                    val createBody = sim.awaitPacket(Msg.CreateInventoryItem)
                    val created = parseCreateInventoryItem(createBody)
                    assertEquals(WearableType.SHAPE.code, created.wearableType)
                    assertEquals(13, created.assetType)
                    assertEquals(18, created.invType)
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
                    val reqBody = sim.awaitPacket(Msg.AssetUploadRequest)
                    val rr = WireReader(reqBody)
                    val txId = rr.uuid()
                    val assetType = rr.u8()
                    rr.bool()
                    rr.bool()
                    val inlineData = rr.bin2()
                    val derivedAsset = UdpAssetUploader.deriveAssetId(txId, secureId)
                    expectedNewAssetId = derivedAsset
                    val receivedBytes = if (inlineData.isNotEmpty()) {
                        inlineData
                    } else {
                        val xferId = 6002L
                        sim.inject(
                            Messages.requestXfer(
                                xferId = xferId,
                                filename = "",
                                filePath = 0,
                                deleteOnCompletion = false,
                                useBigPackets = false,
                                vFileId = derivedAsset,
                                vFileType = assetType,
                            ),
                        )
                        val out = java.io.ByteArrayOutputStream()
                        var nextPkt = 0
                        while (true) {
                            val pkt = sim.awaitState(what = "SendXferPacket $nextPkt") { f ->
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
                    uploadedWearableName = LLWearable.parse(receivedBytes).name
                    val reply = WireWriter().uuid(derivedAsset).u8(assetType).bool(true).toByteArray()
                    sim.inject(Outgoing(Msg.AssetUploadComplete, reply, true))
                    val updateBody = sim.awaitPacket(Msg.UpdateInventoryItem)
                    val upd = parseUpdateInventoryItem(updateBody)
                    sim.inject(
                        encodeUpdateCreateInventoryItem(
                            agentId = sim.agent,
                            transactionId = upd.headerTransactionId,
                            callbackId = upd.callbackId,
                            item = InventoryItem(
                                id = upd.itemId,
                                parentId = upd.parentId,
                                name = upd.name,
                                assetType = upd.assetType,
                                invType = upd.invType,
                                description = upd.description,
                                assetId = derivedAsset,
                                flags = upd.flags,
                                creatorId = sim.agent,
                                ownerId = sim.agent,
                                baseMask = InventoryItem.PERM_ALL,
                                ownerMask = InventoryItem.PERM_ALL,
                            ),
                        ),
                    )
                }

                val saveAsNewOk = session.saveAndSyncShape(params, saveAsNew = true, newShapeName = "Custom Tall Copy")
                responder.join()
                assertTrue("saveAsNew must create, wear, and bake new shape", saveAsNewOk)
                assertTrue("NewFileAgentInventory must NOT be called for wearable copies", newFileCapCalled.isEmpty())
                assertEquals("Custom Tall Copy", uploadedWearableName)
                assertEquals(newShapeItemId, session.wornWearables.value[WearableType.SHAPE]?.firstOrNull()?.itemId)
                assertEquals(expectedNewAssetId, session.wornWearables.value[WearableType.SHAPE]?.firstOrNull()?.assetId)
                assertTrue("SSA bake must have been requested after wearing new shape", bakeCount >= 1)
                assertTrue(session.appearanceSyncState.value is AppearanceSyncState.Succeeded)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun disconnectedAndBakeFailureEmitFailedStateWithoutThrowing() = runBlocking {
        val fakeHttp = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(500, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = when (url) {
                "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("UpdateAvatarAppearance" to "http://sim.test/ssa-bake-fail")).toByteArray(),
                )

                "http://sim.test/ssa-bake-fail" -> HttpResponse(500, ByteArray(0))

                else -> HttpResponse(500, ByteArray(0))
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = createTestViewerSession(
            fakeHttp,
            scope,
            udpFolderFetchTimeoutMs = 10L,
        )
        try {
            // 1. Disconnected calls must never throw and must emit Failed state.
            assertFalse(session.saveAndSyncShape(VisualParams.defaultParams()))
            assertTrue(session.appearanceSyncState.value is AppearanceSyncState.Failed)

            session.clearAppearanceSyncStatus()
            assertEquals(AppearanceSyncState.Idle, session.appearanceSyncState.value)

            session.rebakeAvatarTextures()
            assertTrue(session.appearanceSyncState.value is AppearanceSyncState.Failed)

            session.syncAvatarAppearance(VisualParams.defaultParams())
            assertTrue(session.appearanceSyncState.value is AppearanceSyncState.Failed)

            // 2. Connected SSA rebake returning HTTP 500 must transition to Failed.
            FakeSim().use { sim ->
                try {
                    val rootId = UUID.randomUUID()
                    val cofId = UUID.randomUUID()
                    val bodyPartsId = UUID.randomUUID()
                    session.connect(buildLogin(sim, rootId, cofId, bodyPartsId))
                    val _ = session.appearanceBakeCoordinator.regionConfig.awaitState(what = "SSA enabled") {
                        it.isSsaEnabled
                    }

                    session.rebakeAvatarTextures()
                    val finalState = session.appearanceSyncState.awaitStateValue(what = "Failed appearance sync state") {
                        it as? AppearanceSyncState.Failed
                    }
                    assertTrue(finalState.retryable)
                } finally {
                    session.logout()
                }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun dirtyFlagClearsOnlyOnConfirmedBakeSuccessForShapeAndWearableSaves() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val bodyPartsId = UUID.randomUUID()
        val shapeItemId = UUID.randomUUID()
        val shapeAssetId = UUID.randomUUID()
        val skinItemId = UUID.randomUUID()
        val skinAssetId = UUID.randomUUID()
        val updatedAssetId = UUID.randomUUID()
        val copyItemId = UUID.randomUUID()
        val copyAssetId = UUID.randomUUID()
        val baseShapeBytes = LLWearable.createDefault(WearableType.SHAPE, "Mod Shape").serializeBytes()
        val baseSkin = LLWearable.createDefault(WearableType.SKIN, "Mod Skin")
        val uploadedAssets = java.util.concurrent.ConcurrentHashMap<UUID, ByteArray>()
        var bakeSucceeds = false

        val fakeHttp = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when {
                url.contains(shapeAssetId.toString()) -> HttpResponse(200, baseShapeBytes)

                url.contains(skinAssetId.toString()) -> HttpResponse(200, baseSkin.serializeBytes())

                else -> uploadedAssets.entries.firstOrNull { url.contains(it.key.toString()) }
                    ?.let { HttpResponse(200, it.value) }
                    ?: HttpResponse(404, ByteArray(0))
            }

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = when (url) {
                "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "FetchInventoryDescendents2" to "http://sim.test/fetch-inv",
                            "ViewerAsset" to "http://sim.test/asset",
                            "UpdateAgentInventory" to "http://sim.test/update-agent-inv",
                            "NewFileAgentInventory" to "http://sim.test/new-file-agent-inv",
                            "UpdateAvatarAppearance" to "http://sim.test/ssa-bake",
                        ),
                    ).toByteArray(),
                )

                "http://sim.test/fetch-inv" -> {
                    val requestedIds = ((Llsd.parseXml(body) as? Map<*, *>)?.get("folders") as? List<*>)
                        .orEmpty()
                        .mapNotNull { (it as? Map<*, *>)?.get("folder_id") as? UUID }
                    val folders = buildList {
                        if (bodyPartsId in requestedIds || requestedIds.isEmpty()) {
                            add(
                                mapOf(
                                    "folder_id" to bodyPartsId,
                                    "version" to 1,
                                    "categories" to emptyList<Any>(),
                                    "items" to listOf(
                                        mapOf(
                                            "item_id" to shapeItemId,
                                            "parent_id" to bodyPartsId,
                                            "name" to "Mod Shape",
                                            "type" to 13,
                                            "inv_type" to 18,
                                            "asset_id" to shapeAssetId,
                                            "flags" to WearableType.SHAPE.code,
                                            "permissions" to mapOf(
                                                "base_mask" to InventoryItem.PERM_ALL.toInt(),
                                                "owner_mask" to InventoryItem.PERM_ALL.toInt(),
                                            ),
                                        ),
                                        mapOf(
                                            "item_id" to skinItemId,
                                            "parent_id" to bodyPartsId,
                                            "name" to "Mod Skin",
                                            "type" to 13,
                                            "inv_type" to 18,
                                            "asset_id" to skinAssetId,
                                            "flags" to WearableType.SKIN.code,
                                            "permissions" to mapOf(
                                                "base_mask" to InventoryItem.PERM_ALL.toInt(),
                                                "owner_mask" to InventoryItem.PERM_ALL.toInt(),
                                            ),
                                        ),
                                    ),
                                ),
                            )
                        }
                        if (cofId in requestedIds) {
                            add(
                                mapOf(
                                    "folder_id" to cofId,
                                    "version" to 1,
                                    "categories" to emptyList<Any>(),
                                    "items" to emptyList<Any>(),
                                ),
                            )
                        }
                    }
                    HttpResponse(200, Llsd.toXml(mapOf("folders" to folders)).toByteArray())
                }

                "http://sim.test/update-agent-inv" -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("state" to "upload", "uploader" to "http://sim.test/upload-inplace")).toByteArray(),
                )

                "http://sim.test/upload-inplace" -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("state" to "complete", "new_asset" to updatedAssetId)).toByteArray(),
                )

                "http://sim.test/new-file-agent-inv" -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "state" to "upload",
                            "uploader" to "http://sim.test/upload-copy",
                            "upload_price" to 0,
                        ),
                    ).toByteArray(),
                )

                "http://sim.test/upload-copy" -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "state" to "complete",
                            "new_asset" to copyAssetId,
                            "new_inventory_item" to copyItemId,
                        ),
                    ).toByteArray(),
                )

                "http://sim.test/ssa-bake" -> if (bakeSucceeds) {
                    HttpResponse(200, Llsd.toXml(mapOf("success" to true)).toByteArray())
                } else {
                    HttpResponse(500, ByteArray(0))
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(fakeHttp, scope)
            val secureId = UUID.randomUUID()
            var handledUploads = 0
            val txToAsset = java.util.concurrent.ConcurrentHashMap<UUID, UUID>()
            val uploadResponder = scope.launch {
                var nextXferId = 7001L
                while (true) {
                    val req = sim.awaitState(what = "AssetUploadRequest #$handledUploads") { s ->
                        s.packets.filter { it.first == Msg.AssetUploadRequest }.getOrNull(handledUploads)
                    }
                    handledUploads++
                    val r = WireReader(req.second)
                    val txId = r.uuid()
                    val assetType = r.u8()
                    r.bool()
                    r.bool()
                    val inlineData = r.bin2()
                    val expectedAsset = UdpAssetUploader.deriveAssetId(txId, secureId)
                    txToAsset[txId] = expectedAsset
                    val receivedBytes = if (inlineData.isNotEmpty()) {
                        inlineData
                    } else {
                        val xferId = nextXferId++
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
                            val pkt = sim.awaitState(what = "SendXferPacket $xferId#$nextPkt") { s ->
                                s.packets.asSequence()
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
                    uploadedAssets[expectedAsset] = receivedBytes
                    val reply = WireWriter().uuid(expectedAsset).u8(assetType).bool(true).toByteArray()
                    sim.inject(Outgoing(Msg.AssetUploadComplete, reply, true))
                    val updateIndex = handledUploads - 1
                    val updatePkt = sim.awaitState(what = "UpdateInventoryItem #$updateIndex") { f ->
                        f.packets.filter { it.first == Msg.UpdateInventoryItem }.getOrNull(updateIndex)
                    }
                    sim.inject(buildUpdateCreateInventoryItemConfirmation(sim.agent, updatePkt.second, expectedAsset))
                }
            }
            var handledCreates = 0
            val createResponder = scope.launch {
                while (true) {
                    val pkt = sim.awaitState(what = "CreateInventoryItem #$handledCreates") { s ->
                        s.packets.filter { it.first == Msg.CreateInventoryItem }.getOrNull(handledCreates)
                    }
                    handledCreates++
                    val created = parseCreateInventoryItem(pkt.second)
                    sim.inject(
                        encodeUpdateCreateInventoryItem(
                            agentId = sim.agent,
                            transactionId = created.transactionId,
                            callbackId = created.callbackId,
                            item = InventoryItem(
                                id = UUID.randomUUID(),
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
                }
            }
            var handledUpdates = 0
            val updateResponder = scope.launch {
                while (true) {
                    val pkt = sim.awaitState(what = "UpdateInventoryItem #$handledUpdates") { s ->
                        s.packets.filter { it.first == Msg.UpdateInventoryItem }.getOrNull(handledUpdates)
                    }
                    handledUpdates++
                    val upd = parseUpdateInventoryItem(pkt.second)
                    val derivedAsset = txToAsset[upd.itemTransactionId]
                        ?: UdpAssetUploader.deriveAssetId(upd.itemTransactionId, secureId)
                    sim.inject(
                        encodeUpdateCreateInventoryItem(
                            agentId = sim.agent,
                            transactionId = upd.headerTransactionId,
                            callbackId = upd.callbackId,
                            item = InventoryItem(
                                id = upd.itemId,
                                parentId = upd.parentId,
                                name = upd.name,
                                assetType = upd.assetType,
                                invType = upd.invType,
                                description = upd.description,
                                assetId = derivedAsset,
                                flags = upd.flags,
                                creatorId = sim.agent,
                                ownerId = sim.agent,
                                baseMask = InventoryItem.PERM_ALL,
                                ownerMask = InventoryItem.PERM_ALL,
                            ),
                        ),
                    )
                }
            }
            try {
                session.connect(buildLogin(sim, rootId, cofId, bodyPartsId).copy(secureSessionId = secureId.toString()))
                val _ = session.capabilities.awaitStateValue(what = "UpdateAvatarAppearance cap") { it["UpdateAvatarAppearance"] }
                syncInitialWearables(sim, session)
                session.fetchInventoryFolder(bodyPartsId)
                assertTrue(session.wearItem(session.inventory.value.findItem(shapeItemId)!!))
                assertTrue(session.wearItem(session.inventory.value.findItem(skinItemId)!!))
                val _ = session.wornWearables.awaitStateValue(what = "worn skin") {
                    it[WearableType.SKIN]?.firstOrNull { w -> w.itemId == skinItemId }
                }

                val params = VisualParams.defaultParams()

                // 1. saveAndSyncShape: failed SSA bake keeps dirty true; succeeded bake clears dirty.
                bakeSucceeds = false
                session.setAppearanceEditingDirty(true)
                assertFalse(session.saveAndSyncShape(params))
                assertTrue(session.appearanceSyncState.value is AppearanceSyncState.Failed)
                assertTrue("Failed shape bake must keep isAppearanceEditingDirty true", session.isAppearanceEditingDirty.value)

                bakeSucceeds = true
                assertTrue(session.saveAndSyncShape(params))
                assertTrue(session.appearanceSyncState.value is AppearanceSyncState.Succeeded)
                assertFalse("Confirmed shape bake must clear isAppearanceEditingDirty", session.isAppearanceEditingDirty.value)

                // 2. saveWearableInPlace: failed bake keeps dirty true; succeeded bake clears dirty.
                bakeSucceeds = false
                session.setAppearanceEditingDirty(true)
                val _ = session.saveWearableInPlace(WearableType.SKIN, baseSkin, params)
                assertTrue(session.appearanceSyncState.value is AppearanceSyncState.Failed)
                assertTrue("Failed wearable in-place bake must keep isAppearanceEditingDirty true", session.isAppearanceEditingDirty.value)

                bakeSucceeds = true
                val _ = session.saveWearableInPlace(WearableType.SKIN, baseSkin, params)
                assertTrue(session.appearanceSyncState.value is AppearanceSyncState.Succeeded)
                assertFalse("Confirmed wearable in-place bake must clear isAppearanceEditingDirty", session.isAppearanceEditingDirty.value)

                // 3. saveWearableAsCopy: failed bake keeps dirty true; succeeded bake clears dirty.
                bakeSucceeds = false
                session.setAppearanceEditingDirty(true)
                val _ = session.saveWearableAsCopy(WearableType.SKIN, baseSkin, "Skin Copy", params)
                assertTrue(session.appearanceSyncState.value is AppearanceSyncState.Failed)
                assertTrue("Failed wearable copy bake must keep isAppearanceEditingDirty true", session.isAppearanceEditingDirty.value)

                bakeSucceeds = true
                val _ = session.saveWearableAsCopy(WearableType.SKIN, baseSkin, "Skin Copy 2", params)
                assertTrue(session.appearanceSyncState.value is AppearanceSyncState.Succeeded)
                assertFalse("Confirmed wearable copy bake must clear isAppearanceEditingDirty", session.isAppearanceEditingDirty.value)
            } finally {
                uploadResponder.cancel()
                createResponder.cancel()
                updateResponder.cancel()
                session.logout()
                scope.cancel()
            }
        }
    }

    private fun injectAvatarAppearance(
        sim: FakeSim,
        avatarId: UUID,
        visualParams: ByteArray,
        appearanceVersion: Int,
        cofVersion: Int = 2,
    ) {
        val w = WireWriter()
            .uuid(avatarId)
            .bool(false)
            .bin2(ByteArray(0))
            .u8(visualParams.size)
        for (b in visualParams) {
            w.u8(b.toInt() and 0xFF)
        }
        w.u8(1)
            .u8(appearanceVersion)
            .s32(cofVersion)
            .u32(0L)
            .u8(1)
            .vec3(0f, 0f, 0f)
        sim.inject(Outgoing(Msg.AvatarAppearance, w.toByteArray(), true))
    }

    @Test
    fun multiWearableSaveAppliesLocalParamsBeforeBakeAndMergesIncomingAvatarAppearancePerSlot(): Unit = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val bodyPartsId = UUID.randomUUID()
        val shapeItemId = UUID.randomUUID()
        val shapeAssetId = UUID.randomUUID()
        val skinItemId = UUID.randomUUID()
        val skinAssetId = UUID.randomUUID()

        val baseShape = LLWearable.createDefault(WearableType.SHAPE, "My Shape")
        val baseSkin = LLWearable.createDefault(WearableType.SKIN, "My Skin")
        val uploadedAssets = java.util.concurrent.ConcurrentHashMap<UUID, ByteArray>()
        val bakeSucceeds = AtomicBoolean(true)
        val bakeEntered = AtomicReference<CompletableDeferred<Unit>?>(null)
        val bakeRelease = AtomicReference<CompletableDeferred<Unit>?>(null)

        val fakeHttp = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = when {
                url.contains("bodypart_id=$shapeAssetId") -> HttpResponse(200, baseShape.serializeBytes())

                url.contains("bodypart_id=$skinAssetId") -> HttpResponse(200, baseSkin.serializeBytes())

                url.contains("bodypart_id=") -> {
                    val requestedId = runCatching { UUID.fromString(url.substringAfter("bodypart_id=").substringBefore('&')) }.getOrNull()
                    val bytes = requestedId?.let { uploadedAssets[it] }
                    if (bytes != null) HttpResponse(200, bytes) else HttpResponse(404, ByteArray(0))
                }

                else -> HttpResponse(404, ByteArray(0))
            }

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = when (url) {
                "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "FetchInventoryDescendents2" to "http://sim.test/fetch-inv",
                            "ViewerAsset" to "http://sim.test/viewer-asset",
                            "UpdateAvatarAppearance" to "http://sim.test/ssa-bake",
                        ),
                    ).toByteArray(),
                )

                "http://sim.test/fetch-inv" -> {
                    val req = Llsd.parseXml(body).asLlsdMap()
                    val folders = (req?.get("folders") as? List<*>).orEmpty().mapNotNull { entry ->
                        val fid = entry.asLlsdMap()?.get("folder_id") as? UUID ?: return@mapNotNull null
                        when (fid) {
                            bodyPartsId -> mapOf(
                                "folder_id" to fid,
                                "version" to 1,
                                "categories" to emptyList<Any>(),
                                "items" to listOf(
                                    mapOf(
                                        "item_id" to shapeItemId,
                                        "parent_id" to bodyPartsId,
                                        "name" to "My Shape",
                                        "type" to 13,
                                        "inv_type" to 18,
                                        "flags" to WearableType.SHAPE.code,
                                        "desc" to "",
                                        "asset_id" to shapeAssetId,
                                        "permissions" to mapOf(
                                            "base_mask" to InventoryItem.PERM_ALL.toInt(),
                                            "owner_mask" to InventoryItem.PERM_ALL.toInt(),
                                            "group_mask" to 0,
                                            "everyone_mask" to 0,
                                            "next_owner_mask" to InventoryItem.PERM_ALL.toInt(),
                                        ),
                                    ),
                                    mapOf(
                                        "item_id" to skinItemId,
                                        "parent_id" to bodyPartsId,
                                        "name" to "My Skin",
                                        "type" to 13,
                                        "inv_type" to 18,
                                        "flags" to WearableType.SKIN.code,
                                        "desc" to "",
                                        "asset_id" to skinAssetId,
                                        "permissions" to mapOf(
                                            "base_mask" to InventoryItem.PERM_ALL.toInt(),
                                            "owner_mask" to InventoryItem.PERM_ALL.toInt(),
                                            "group_mask" to 0,
                                            "everyone_mask" to 0,
                                            "next_owner_mask" to InventoryItem.PERM_ALL.toInt(),
                                        ),
                                    ),
                                ),
                            )

                            else -> mapOf(
                                "folder_id" to fid,
                                "version" to 1,
                                "categories" to emptyList<Any>(),
                                "items" to emptyList<Any>(),
                            )
                        }
                    }
                    HttpResponse(200, Llsd.toXml(mapOf("folders" to folders)).toByteArray())
                }

                "http://sim.test/ssa-bake" -> {
                    bakeEntered.get()?.complete(Unit)
                    bakeRelease.get()?.await()
                    if (bakeSucceeds.get()) {
                        HttpResponse(200, Llsd.toXml(mapOf("success" to true)).toByteArray())
                    } else {
                        HttpResponse(500, ByteArray(0))
                    }
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(fakeHttp, scope)
            val secureId = UUID.randomUUID()
            var handledUploads = 0
            val txToAsset = java.util.concurrent.ConcurrentHashMap<UUID, UUID>()
            val uploadResponder = scope.launch {
                var nextXferId = 8001L
                while (true) {
                    val req = sim.awaitState(what = "AssetUploadRequest #$handledUploads") { s ->
                        s.packets.filter { it.first == Msg.AssetUploadRequest }.getOrNull(handledUploads)
                    }
                    handledUploads++
                    val r = WireReader(req.second)
                    val txId = r.uuid()
                    val assetType = r.u8()
                    r.bool()
                    r.bool()
                    val inlineData = r.bin2()
                    val expectedAsset = UdpAssetUploader.deriveAssetId(txId, secureId)
                    txToAsset[txId] = expectedAsset
                    val receivedBytes = if (inlineData.isNotEmpty()) {
                        inlineData
                    } else {
                        val xferId = nextXferId++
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
                            val pkt = sim.awaitState(what = "SendXferPacket $xferId#$nextPkt") { s ->
                                s.packets.asSequence()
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
                    uploadedAssets[expectedAsset] = receivedBytes
                    val reply = WireWriter().uuid(expectedAsset).u8(assetType).bool(true).toByteArray()
                    sim.inject(Outgoing(Msg.AssetUploadComplete, reply, true))
                    val updateIndex = handledUploads - 1
                    val updatePkt = sim.awaitState(what = "UpdateInventoryItem #$updateIndex") { f ->
                        f.packets.filter { it.first == Msg.UpdateInventoryItem }.getOrNull(updateIndex)
                    }
                    sim.inject(buildUpdateCreateInventoryItemConfirmation(sim.agent, updatePkt.second, expectedAsset))
                }
            }
            var handledCreates = 0
            val createResponder = scope.launch {
                while (true) {
                    val pkt = sim.awaitState(what = "CreateInventoryItem #$handledCreates") { s ->
                        s.packets.filter { it.first == Msg.CreateInventoryItem }.getOrNull(handledCreates)
                    }
                    handledCreates++
                    val created = parseCreateInventoryItem(pkt.second)
                    sim.inject(
                        encodeUpdateCreateInventoryItem(
                            agentId = sim.agent,
                            transactionId = created.transactionId,
                            callbackId = created.callbackId,
                            item = InventoryItem(
                                id = UUID.randomUUID(),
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
                }
            }
            try {
                session.connect(buildLogin(sim, rootId, cofId, bodyPartsId).copy(secureSessionId = secureId.toString()))
                val _ = session.capabilities.awaitStateValue(what = "UpdateAvatarAppearance cap") { it["UpdateAvatarAppearance"] }
                syncInitialWearables(sim, session)
                session.fetchInventoryFolder(bodyPartsId)
                assertTrue(session.wearItem(session.inventory.value.findItem(shapeItemId)!!))
                assertTrue(session.wearItem(session.inventory.value.findItem(skinItemId)!!))
                val _ = session.wornWearables.awaitStateValue(what = "worn skin") {
                    it[WearableType.SKIN]?.firstOrNull { w -> w.itemId == skinItemId }
                }

                val skinSlider = VisualParams.slidersFor(WearableType.SKIN).first { it.paramIndex >= 0 }
                val skinIdx = skinSlider.paramIndex
                val shapeIdx = VisualParams.IDX_HEIGHT

                val initialParams = VisualParams.defaultParams().also {
                    it[shapeIdx] = 220.toByte()
                    it[skinIdx] = 100.toByte()
                }
                val _ = session.scene.applyAvatarAppearance(
                    avatarId = sim.agent,
                    textureEntryBytes = ByteArray(0),
                    visualParams = initialParams,
                    appearanceVersion = 1,
                    cofVersion = 2,
                    hoverHeight = Vec3.ZERO,
                )

                // Both SHAPE and SKIN have unsaved edits.
                session.setDirtyAppearanceSlots(setOf(WearableType.SHAPE, WearableType.SKIN))
                assertTrue(session.isAppearanceEditingDirty.value)
                assertEquals(setOf(WearableType.SHAPE, WearableType.SKIN), session.dirtyAppearanceSlots.value)

                // Save SKIN in-place and gate the SSA bake to verify applyLocalVisualParams ran BEFORE bake finishes.
                val skinSaveParams = initialParams.copyOf().also { it[skinIdx] = 195.toByte() }
                val inPlaceBakeEntered = CompletableDeferred<Unit>()
                val inPlaceBakeRelease = CompletableDeferred<Unit>()
                bakeEntered.set(inPlaceBakeEntered)
                bakeRelease.set(inPlaceBakeRelease)
                val inPlaceJob = async {
                    session.saveWearableInPlace(WearableType.SKIN, baseSkin, skinSaveParams)
                }
                inPlaceBakeEntered.await()
                val preBakeSkinByte = session.scene.avatarAppearance(sim.agent)!!.visualParams[skinIdx].toInt() and 0xFF
                assertEquals(
                    "saveWearableInPlace must write effectiveVisualParams to SceneStore before grid bake finishes",
                    195,
                    preBakeSkinByte,
                )
                inPlaceBakeRelease.complete(Unit)
                val _ = inPlaceJob.await()
                assertTrue(session.appearanceSyncState.value is AppearanceSyncState.Succeeded)
                assertEquals(
                    "Saving SKIN must clear only SKIN while keeping SHAPE dirty",
                    setOf(WearableType.SHAPE),
                    session.dirtyAppearanceSlots.value,
                )
                assertTrue(session.isAppearanceEditingDirty.value)

                // Incoming AvatarAppearance packet: server tries to overwrite SHAPE (45) and updates SKIN (77).
                val serverParams = VisualParams.defaultParams().also {
                    it[shapeIdx] = 45.toByte()
                    it[skinIdx] = 77.toByte()
                }
                injectAvatarAppearance(sim, sim.agent, serverParams, appearanceVersion = 6, cofVersion = 3)
                val _ = session.scene.awaitSceneValue(what = "AvatarAppearance v6") { sc ->
                    sc.avatarAppearance(sim.agent)?.takeIf { it.appearanceVersion == 6 }
                }
                val mergedAfterSkinSave = session.scene.avatarAppearance(sim.agent)!!.visualParams
                assertEquals("Dirty SHAPE slot must keep local preview byte", 220, mergedAfterSkinSave[shapeIdx].toInt() and 0xFF)
                assertEquals("Clean SKIN slot must adopt server byte", 77, mergedAfterSkinSave[skinIdx].toInt() and 0xFF)

                // Save SKIN as copy: must also write effectiveVisualParams before grid bake finishes and clear only SKIN.
                session.setDirtyAppearanceSlots(setOf(WearableType.SHAPE, WearableType.SKIN))
                val skinCopyParams = mergedAfterSkinSave.copyOf().also { it[skinIdx] = 211.toByte() }
                val copyBakeEntered = CompletableDeferred<Unit>()
                val copyBakeRelease = CompletableDeferred<Unit>()
                bakeEntered.set(copyBakeEntered)
                bakeRelease.set(copyBakeRelease)
                val copyJob = async {
                    session.saveWearableAsCopy(WearableType.SKIN, baseSkin, "Skin Copy Live", skinCopyParams)
                }
                copyBakeEntered.await()
                val preBakeCopySkinByte = session.scene.avatarAppearance(sim.agent)!!.visualParams[skinIdx].toInt() and 0xFF
                assertEquals(
                    "saveWearableAsCopy must write effectiveVisualParams to SceneStore before grid bake finishes",
                    211,
                    preBakeCopySkinByte,
                )
                copyBakeRelease.complete(Unit)
                val _ = copyJob.await()
                assertEquals(setOf(WearableType.SHAPE), session.dirtyAppearanceSlots.value)
                assertTrue(session.isAppearanceEditingDirty.value)

                // Save last remaining dirty slot (SHAPE) -> clears dirtyAppearanceSlots and isAppearanceEditingDirty.
                bakeEntered.set(null)
                bakeRelease.set(null)
                assertTrue(session.saveAndSyncShape(mergedAfterSkinSave))
                assertTrue(session.dirtyAppearanceSlots.value.isEmpty())
                assertFalse(session.isAppearanceEditingDirty.value)
            } finally {
                bakeRelease.get()?.complete(Unit)
                uploadResponder.cancel()
                createResponder.cancel()
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun saveWornShapeAndSaveWornShapeAsClearShapeDirtySlotOnSuccessAndPreserveOnFailure(): Unit = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val bodyPartsId = UUID.randomUUID()
        val shapeItemId = UUID.randomUUID()
        val shapeAssetId = UUID.randomUUID()
        val baseShape = LLWearable.createDefault(WearableType.SHAPE, "My Shape")
        val uploadedAssets = java.util.concurrent.ConcurrentHashMap<UUID, ByteArray>()
        val bakeSucceeds = AtomicBoolean(true)

        val fakeHttp = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = when {
                url.contains("bodypart_id=$shapeAssetId") -> HttpResponse(200, baseShape.serializeBytes())

                url.contains("bodypart_id=") -> {
                    val requestedId = runCatching { UUID.fromString(url.substringAfter("bodypart_id=").substringBefore('&')) }.getOrNull()
                    val bytes = requestedId?.let { uploadedAssets[it] }
                    if (bytes != null) HttpResponse(200, bytes) else HttpResponse(404, ByteArray(0))
                }

                else -> HttpResponse(404, ByteArray(0))
            }

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = when (url) {
                "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "FetchInventoryDescendents2" to "http://sim.test/fetch-inv",
                            "ViewerAsset" to "http://sim.test/viewer-asset",
                            "UpdateAvatarAppearance" to "http://sim.test/ssa-bake",
                        ),
                    ).toByteArray(),
                )

                "http://sim.test/fetch-inv" -> {
                    val req = Llsd.parseXml(body).asLlsdMap()
                    val folders = (req?.get("folders") as? List<*>).orEmpty().mapNotNull { entry ->
                        val fid = entry.asLlsdMap()?.get("folder_id") as? UUID ?: return@mapNotNull null
                        when (fid) {
                            bodyPartsId -> mapOf(
                                "folder_id" to fid,
                                "version" to 1,
                                "categories" to emptyList<Any>(),
                                "items" to listOf(
                                    mapOf(
                                        "item_id" to shapeItemId,
                                        "parent_id" to bodyPartsId,
                                        "name" to "My Shape",
                                        "type" to 13,
                                        "inv_type" to 18,
                                        "flags" to WearableType.SHAPE.code,
                                        "desc" to "",
                                        "asset_id" to shapeAssetId,
                                        "permissions" to mapOf(
                                            "base_mask" to InventoryItem.PERM_ALL.toInt(),
                                            "owner_mask" to InventoryItem.PERM_ALL.toInt(),
                                            "group_mask" to 0,
                                            "everyone_mask" to 0,
                                            "next_owner_mask" to InventoryItem.PERM_ALL.toInt(),
                                        ),
                                    ),
                                ),
                            )

                            else -> mapOf(
                                "folder_id" to fid,
                                "version" to 1,
                                "categories" to emptyList<Any>(),
                                "items" to emptyList<Any>(),
                            )
                        }
                    }
                    HttpResponse(200, Llsd.toXml(mapOf("folders" to folders)).toByteArray())
                }

                "http://sim.test/ssa-bake" -> if (bakeSucceeds.get()) {
                    HttpResponse(200, Llsd.toXml(mapOf("success" to true)).toByteArray())
                } else {
                    HttpResponse(500, ByteArray(0))
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(fakeHttp, scope)
            val secureId = UUID.randomUUID()
            var handledUploads = 0
            val uploadResponder = scope.launch {
                var nextXferId = 9001L
                while (true) {
                    val req = sim.awaitState(what = "AssetUploadRequest #$handledUploads") { s ->
                        s.packets.filter { it.first == Msg.AssetUploadRequest }.getOrNull(handledUploads)
                    }
                    handledUploads++
                    val r = WireReader(req.second)
                    val txId = r.uuid()
                    val assetType = r.u8()
                    r.bool()
                    r.bool()
                    val inlineData = r.bin2()
                    val expectedAsset = UdpAssetUploader.deriveAssetId(txId, secureId)
                    val receivedBytes = if (inlineData.isNotEmpty()) {
                        inlineData
                    } else {
                        val xferId = nextXferId++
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
                            val pkt = sim.awaitState(what = "SendXferPacket $xferId#$nextPkt") { s ->
                                s.packets.asSequence()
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
                    uploadedAssets[expectedAsset] = receivedBytes
                    val reply = WireWriter().uuid(expectedAsset).u8(assetType).bool(true).toByteArray()
                    sim.inject(Outgoing(Msg.AssetUploadComplete, reply, true))
                    val updateIndex = handledUploads - 1
                    val updatePkt = sim.awaitState(what = "UpdateInventoryItem #$updateIndex") { f ->
                        f.packets.filter { it.first == Msg.UpdateInventoryItem }.getOrNull(updateIndex)
                    }
                    sim.inject(buildUpdateCreateInventoryItemConfirmation(sim.agent, updatePkt.second, expectedAsset))
                }
            }
            var handledCreates = 0
            val createResponder = scope.launch {
                while (true) {
                    val pkt = sim.awaitState(what = "CreateInventoryItem #$handledCreates") { s ->
                        s.packets.filter { it.first == Msg.CreateInventoryItem }.getOrNull(handledCreates)
                    }
                    handledCreates++
                    val created = parseCreateInventoryItem(pkt.second)
                    sim.inject(
                        encodeUpdateCreateInventoryItem(
                            agentId = sim.agent,
                            transactionId = created.transactionId,
                            callbackId = created.callbackId,
                            item = InventoryItem(
                                id = UUID.randomUUID(),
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
                }
            }
            try {
                session.connect(buildLogin(sim, rootId, cofId, bodyPartsId).copy(secureSessionId = secureId.toString()))
                val _ = session.capabilities.awaitStateValue(what = "UpdateAvatarAppearance cap") { it["UpdateAvatarAppearance"] }
                syncInitialWearables(sim, session)
                session.fetchInventoryFolder(bodyPartsId)
                assertTrue(session.wearItem(session.inventory.value.findItem(shapeItemId)!!))
                val _ = session.wornWearables.awaitStateValue(what = "worn shape") {
                    it[WearableType.SHAPE]?.firstOrNull { w -> w.itemId == shapeItemId }
                }

                val params = VisualParams.defaultParams().also { it[VisualParams.IDX_HEIGHT] = 210.toByte() }

                // 1. RLVa block preserves SHAPE dirty slot.
                session.setDirtyAppearanceSlots(setOf(WearableType.SHAPE, WearableType.SKIN))
                session.rlva.enabled = true
                val _ = session.rlva.processCommand(UUID.randomUUID(), "Relay", "@remoutfit:shape=n")
                assertTrue(session.saveWornShape(params) is ShapeSaveResult.BlockedByRlva)
                assertEquals(setOf(WearableType.SHAPE, WearableType.SKIN), session.dirtyAppearanceSlots.value)
                assertTrue(session.saveWornShapeAs("Blocked", params) is ShapeSaveResult.BlockedByRlva)
                assertEquals(setOf(WearableType.SHAPE, WearableType.SKIN), session.dirtyAppearanceSlots.value)
                session.rlva.clearAll()

                // 2. saveWornShape: failed bake preserves SHAPE; succeeded bake clears only SHAPE.
                bakeSucceeds.set(false)
                assertTrue(session.saveWornShape(params) is ShapeSaveResult.Error)
                assertEquals(setOf(WearableType.SHAPE, WearableType.SKIN), session.dirtyAppearanceSlots.value)

                bakeSucceeds.set(true)
                assertTrue(session.saveWornShape(params) is ShapeSaveResult.Success)
                assertEquals(setOf(WearableType.SKIN), session.dirtyAppearanceSlots.value)
                assertTrue(session.isAppearanceEditingDirty.value)

                // 3. saveWornShapeAs: failed bake preserves SHAPE; succeeded bake clears last slot.
                session.setDirtyAppearanceSlots(setOf(WearableType.SHAPE))
                bakeSucceeds.set(false)
                assertTrue(session.saveWornShapeAs("Failed Copy", params) is ShapeSaveResult.Error)
                assertEquals(setOf(WearableType.SHAPE), session.dirtyAppearanceSlots.value)
                assertTrue(session.isAppearanceEditingDirty.value)

                bakeSucceeds.set(true)
                assertTrue(session.saveWornShapeAs("Saved Copy", params) is ShapeSaveResult.Success)
                assertTrue(session.dirtyAppearanceSlots.value.isEmpty())
                assertFalse(session.isAppearanceEditingDirty.value)
            } finally {
                uploadResponder.cancel()
                createResponder.cancel()
                session.logout()
                scope.cancel()
            }
        }
    }
}
