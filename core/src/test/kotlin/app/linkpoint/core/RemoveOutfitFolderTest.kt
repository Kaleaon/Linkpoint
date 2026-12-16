package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.OutfitActionResult
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

class RemoveOutfitFolderTest {

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000101")
    private val cofId = UUID.fromString("00000000-0000-4000-8000-000000000102")
    private val trashId = UUID.fromString("00000000-0000-4000-8000-000000000103")
    private val trashSubfolderId = UUID.fromString("00000000-0000-4000-8000-000000000104")
    private val myOutfitsId = UUID.fromString("00000000-0000-4000-8000-000000000105")
    private val outfitFolderId = UUID.fromString("00000000-0000-4000-8000-000000000106")
    private val nestedSubfolderId = UUID.fromString("00000000-0000-4000-8000-000000000107")
    private val linkedFolderId = UUID.fromString("00000000-0000-4000-8000-000000000108")
    private val otherFolderId = UUID.fromString("00000000-0000-4000-8000-000000000109")

    private data class RecordedCall(
        val method: String,
        val url: String,
        val body: String?,
    )

    private fun testItem(
        id: UUID = UUID.randomUUID(),
        parentId: UUID = outfitFolderId,
        name: String = "Item",
        assetType: Int = 5,
        invType: Int = 18,
        description: String = "",
        assetId: UUID? = UUID.randomUUID(),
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
        circuitCode = 101,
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
            InventoryFolder(trashId, rootId, "Trash", 14, 1),
            InventoryFolder(trashSubfolderId, trashId, "Trashed Outfit", -1, 1),
            InventoryFolder(myOutfitsId, rootId, "My Outfits", 48, 1),
            InventoryFolder(outfitFolderId, myOutfitsId, "Winter Accessories", 47, 1),
            InventoryFolder(nestedSubfolderId, outfitFolderId, "HUDs", -1, 1),
            InventoryFolder(linkedFolderId, rootId, "Linked Scarf Pack", -1, 1),
            InventoryFolder(otherFolderId, myOutfitsId, "Base Outfit", 47, 1),
        ),
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun testHttp(
        calls: CopyOnWriteArrayList<RecordedCall>,
        folderItems: Map<UUID, List<InventoryItem>> = emptyMap(),
        folderCategories: Map<UUID, List<InventoryFolder>> = mapOf(
            outfitFolderId to listOf(InventoryFolder(nestedSubfolderId, outfitFolderId, "HUDs", -1, 1)),
        ),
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
                        val categories = folderCategories[fid].orEmpty().map { child ->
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
                            "version" to 2,
                            "descendents" to (items.size + categories.size),
                            "categories" to categories,
                            "items" to items,
                        )
                    }
                    HttpResponse(200, Llsd.toXml(mapOf("folders" to respFolders)).toByteArray())
                }

                method == "DELETE" -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("_categories_state" to mapOf(cofId.toString() to 3))).toByteArray(),
                )

                else -> HttpResponse(404, ByteArray(0))
            }
        }
    }

    private fun buildAgentWearablesUpdate(
        agentId: UUID,
        sessionId: UUID,
        wearables: List<Triple<UUID, UUID, Int>>,
        serialNum: Int = 1,
    ): ByteArray {
        val w = WireWriter()
        w.uuid(agentId)
        w.uuid(sessionId)
        w.u32(serialNum.toLong())
        w.u8(wearables.size)
        for ((itemId, assetId, typeCode) in wearables) {
            w.uuid(itemId)
            w.uuid(assetId)
            w.u8(typeCode)
        }
        return w.toByteArray()
    }

    @Test
    fun removeOutfitFolderRejectsDisconnectedCofAndTrashTargets(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val disconnected = createTestViewerSession(
                http = testHttp(CopyOnWriteArrayList()),
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            assertEquals(OutfitActionResult.NotConnected, disconnected.removeOutfitFolderResult(outfitFolderId))
            assertFalse(disconnected.removeOutfitFolder(outfitFolderId))
        } finally {
            scope.cancel()
        }

        FakeSim().use { sim ->
            val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val session = createTestViewerSession(
                    http = testHttp(calls),
                    scope = scope2,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
                session.connect(testLogin(sim))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") {
                    it["FetchInventoryDescendents2"]
                }

                val cofRes = session.removeOutfitFolderResult(cofId)
                assertTrue("Expected Failed for COF, got $cofRes", cofRes is OutfitActionResult.Failed)

                val trashRes = session.removeOutfitFolderResult(trashId)
                assertTrue("Expected Failed for Trash root, got $trashRes", trashRes is OutfitActionResult.Failed)

                val trashSubRes = session.removeOutfitFolderResult(trashSubfolderId)
                assertTrue("Expected Failed for Trash subtree, got $trashSubRes", trashSubRes is OutfitActionResult.Failed)

                assertEquals(0, sim.packets.count { it.first == Msg.AgentIsNowWearing })
                assertEquals(0, sim.packets.count { it.first == Msg.ObjectDetach })
                assertEquals(0, sim.packets.count { it.first == Msg.DetachAttachmentIntoInv })
                assertEquals(0, sim.packets.count { it.first == Msg.DeactivateGestures })
            } finally {
                scope2.cancel()
            }
        }
    }

    @Test
    fun removeOutfitFolderBatchesWearablesSceneHudsFallbackAttachmentsGesturesAndCofCleanup(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val sessionId = UUID.randomUUID()

                // Wearables: mandatory shape, unrelated shirt, folder jacket, linked-folder gloves.
                val shapeId = UUID.randomUUID()
                val unrelatedShirtId = UUID.randomUUID()
                val folderJacketId = UUID.randomUUID()
                val linkedGlovesId = UUID.randomUUID()

                // Attachments: folder body attachment (in scene), nested subfolder HUD (in scene),
                // folder fallback attachment (COF only), unrelated body attachment (must stay worn).
                val sceneScarfId = UUID.randomUUID()
                val nestedHudId = UUID.randomUUID()
                val fallbackBeanieId = UUID.randomUUID()
                val unrelatedRingId = UUID.randomUUID()

                // Gestures: folder gesture + unrelated gesture.
                val folderGestureId = UUID.randomUUID()
                val unrelatedGestureId = UUID.randomUUID()

                val outfitItems = listOf(
                    testItem(
                        parentId = outfitFolderId,
                        name = "Jacket Link",
                        assetType = ViewerSession.AT_LINK,
                        invType = 18,
                        assetId = folderJacketId,
                        flags = WearableType.JACKET.code,
                    ),
                    testItem(
                        parentId = outfitFolderId,
                        name = "Scarf Link",
                        assetType = ViewerSession.AT_LINK,
                        invType = 6,
                        assetId = sceneScarfId,
                    ),
                    testItem(
                        parentId = outfitFolderId,
                        name = "Beanie Link",
                        assetType = ViewerSession.AT_LINK,
                        invType = 6,
                        assetId = fallbackBeanieId,
                    ),
                    testItem(
                        parentId = outfitFolderId,
                        name = "Gesture Link",
                        assetType = ViewerSession.AT_LINK,
                        invType = 20,
                        assetId = folderGestureId,
                    ),
                    testItem(
                        parentId = outfitFolderId,
                        name = "Linked Scarf Pack",
                        assetType = ViewerSession.AT_LINK_FOLDER,
                        invType = 8,
                        assetId = linkedFolderId,
                    ),
                )
                val nestedItems = listOf(
                    testItem(
                        id = nestedHudId,
                        parentId = nestedSubfolderId,
                        name = "Snow HUD",
                        assetType = 6,
                        invType = 6,
                    ),
                )
                val linkedFolderItems = listOf(
                    testItem(
                        id = linkedGlovesId,
                        parentId = linkedFolderId,
                        name = "Leather Gloves",
                        assetType = 5,
                        invType = 18,
                        flags = WearableType.GLOVES.code,
                    ),
                )
                val cofJacketLink = testItem(
                    parentId = cofId,
                    name = "Jacket",
                    assetType = ViewerSession.AT_LINK,
                    invType = 18,
                    assetId = folderJacketId,
                    flags = WearableType.JACKET.code,
                )
                val cofGlovesLink = testItem(
                    parentId = cofId,
                    name = "Leather Gloves",
                    assetType = ViewerSession.AT_LINK,
                    invType = 18,
                    assetId = linkedGlovesId,
                    flags = WearableType.GLOVES.code,
                )
                val cofScarfLink = testItem(
                    parentId = cofId,
                    name = "Scarf",
                    assetType = ViewerSession.AT_LINK,
                    invType = 6,
                    assetId = sceneScarfId,
                )
                val cofBeanieLink = testItem(
                    parentId = cofId,
                    name = "Beanie",
                    assetType = ViewerSession.AT_LINK,
                    invType = 6,
                    assetId = fallbackBeanieId,
                )
                val cofHudLink = testItem(
                    parentId = cofId,
                    name = "Snow HUD",
                    assetType = ViewerSession.AT_LINK,
                    invType = 6,
                    assetId = nestedHudId,
                )
                val cofGestureLink = testItem(
                    parentId = cofId,
                    name = "Wave",
                    assetType = ViewerSession.AT_LINK,
                    invType = 20,
                    assetId = folderGestureId,
                )
                val cofUnrelatedShirtLink = testItem(
                    parentId = cofId,
                    name = "Base Shirt",
                    assetType = ViewerSession.AT_LINK,
                    invType = 18,
                    assetId = unrelatedShirtId,
                    flags = WearableType.SHIRT.code,
                )
                val cofBaseFolderLink = testItem(
                    parentId = cofId,
                    name = "Winter Accessories",
                    assetType = ViewerSession.AT_LINK_FOLDER,
                    invType = 8,
                    assetId = outfitFolderId,
                )

                val http = testHttp(
                    calls = calls,
                    folderItems = mapOf(
                        outfitFolderId to outfitItems,
                        nestedSubfolderId to nestedItems,
                        linkedFolderId to linkedFolderItems,
                        cofId to listOf(
                            cofJacketLink,
                            cofGlovesLink,
                            cofScarfLink,
                            cofBeanieLink,
                            cofHudLink,
                            cofGestureLink,
                            cofUnrelatedShirtLink,
                            cofBaseFolderLink,
                        ),
                    ),
                )
                val session = createTestViewerSession(
                    http = http,
                    scope = scope,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
                session.connect(testLogin(sim, sessionId = sessionId))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                // Seed worn wearables.
                sim.inject(
                    Outgoing(
                        Msg.AgentWearablesUpdate,
                        buildAgentWearablesUpdate(
                            agentId = sim.agent,
                            sessionId = sessionId,
                            wearables = listOf(
                                Triple(shapeId, UUID.randomUUID(), WearableType.SHAPE.code),
                                Triple(unrelatedShirtId, UUID.randomUUID(), WearableType.SHIRT.code),
                                Triple(folderJacketId, UUID.randomUUID(), WearableType.JACKET.code),
                                Triple(linkedGlovesId, UUID.randomUUID(), WearableType.GLOVES.code),
                            ),
                        ),
                        true,
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "worn gloves") {
                    it[WearableType.GLOVES]?.isNotEmpty() == true
                }

                // Seed live scene avatar + attachments (body attachment, HUD, unrelated attachment).
                val selfLocalId = 100L
                session.scene.putForTest(SimObject(localId = selfLocalId, fullId = sim.agent, pcode = PCode.AVATAR))
                session.scene.putForTest(
                    SimObject(
                        localId = 201L,
                        fullId = UUID.randomUUID(),
                        parentId = selfLocalId,
                        pcode = PCode.PRIM,
                        attachmentPoint = 1, // Chest
                        attachItemId = sceneScarfId,
                    ),
                )
                session.scene.putForTest(
                    SimObject(
                        localId = 202L,
                        fullId = UUID.randomUUID(),
                        parentId = selfLocalId,
                        pcode = PCode.PRIM,
                        attachmentPoint = AttachmentPoint.HUD_TOP_RIGHT,
                        attachItemId = nestedHudId,
                    ),
                )
                session.scene.putForTest(
                    SimObject(
                        localId = 203L,
                        fullId = UUID.randomUUID(),
                        parentId = selfLocalId,
                        pcode = PCode.PRIM,
                        attachmentPoint = 6, // Right Hand
                        attachItemId = unrelatedRingId,
                    ),
                )

                // Seed active gestures.
                val _ = session.activateGesturesBatch(
                    listOf(
                        testItem(id = folderGestureId, parentId = outfitFolderId, name = "Wave", assetType = ViewerSession.AT_GESTURE, invType = 20),
                        testItem(id = unrelatedGestureId, parentId = otherFolderId, name = "Dance", assetType = ViewerSession.AT_GESTURE, invType = 20),
                    ),
                )

                val wearingBefore = sim.packets.count { it.first == Msg.AgentIsNowWearing }
                val detachBefore = sim.packets.count { it.first == Msg.ObjectDetach }
                val fallbackDetachBefore = sim.packets.count { it.first == Msg.DetachAttachmentIntoInv }
                val deactivateBefore = sim.packets.count { it.first == Msg.DeactivateGestures }

                val res = session.removeOutfitFolderResult(outfitFolderId)

                assertTrue("Expected Success, got $res", res is OutfitActionResult.Success)
                val ok = res as OutfitActionResult.Success
                // 2 wearables (jacket + gloves) + 2 scene attachments (scarf + HUD) + 1 fallback (beanie) + 1 gesture = 6
                assertEquals(6, ok.itemCount)

                // Remaining wearables: shape and unrelated shirt stay worn; jacket and gloves removed.
                val remainingWearables = session.wornWearables.value
                assertEquals(shapeId, remainingWearables[WearableType.SHAPE]?.single()?.itemId)
                assertEquals(unrelatedShirtId, remainingWearables[WearableType.SHIRT]?.single()?.itemId)
                assertNull(remainingWearables[WearableType.JACKET])
                assertNull(remainingWearables[WearableType.GLOVES])

                // Active gestures: folder gesture removed, unrelated gesture preserved.
                assertEquals(listOf(unrelatedGestureId), session.activeGestures.value.map { it.itemId })

                // Batched packets: exactly 1 AgentIsNowWearing, 1 ObjectDetach, 1 DetachAttachmentIntoInv, 1 DeactivateGestures.
                sim.awaitCondition(what = "batched removal packets") { f ->
                    f.packets.count { it.first == Msg.AgentIsNowWearing } > wearingBefore &&
                        f.packets.count { it.first == Msg.ObjectDetach } > detachBefore &&
                        f.packets.count { it.first == Msg.DetachAttachmentIntoInv } > fallbackDetachBefore &&
                        f.packets.count { it.first == Msg.DeactivateGestures } > deactivateBefore
                }
                assertEquals(1, sim.packets.count { it.first == Msg.AgentIsNowWearing } - wearingBefore)
                assertEquals(1, sim.packets.count { it.first == Msg.ObjectDetach } - detachBefore)
                assertEquals(1, sim.packets.count { it.first == Msg.DetachAttachmentIntoInv } - fallbackDetachBefore)
                assertEquals(1, sim.packets.count { it.first == Msg.DeactivateGestures } - deactivateBefore)

                // COF cleanup: matching item links AND active base outfit AT_LINK_FOLDER removed; unrelated shirt link preserved.
                val remainingCofIds = session.inventory.value.items[cofId].orEmpty().map { it.id }
                assertEquals(listOf(cofUnrelatedShirtLink.id), remainingCofIds)
                assertNull(session.activeBaseOutfitFolderId())
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun removeOutfitFolderProtectsMandatoryBodyPartsAndRlvaLocks(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val sessionId = UUID.randomUUID()

                val shapeId = UUID.randomUUID()
                val skinId = UUID.randomUUID()
                val hairId = UUID.randomUUID()
                val eyesId = UUID.randomUUID()
                val lockedPantsId = UUID.randomUUID()
                val unlockedJacketId = UUID.randomUUID()
                val lockedCollarId = UUID.randomUUID()
                val unlockedHatId = UUID.randomUUID()
                val lockedCollarFullId = UUID.randomUUID()
                val unlockedHatFullId = UUID.randomUUID()

                val folderItems = listOf(
                    testItem(id = shapeId, name = "Shape", assetType = 13, flags = WearableType.SHAPE.code),
                    testItem(id = skinId, name = "Skin", assetType = 13, flags = WearableType.SKIN.code),
                    testItem(id = hairId, name = "Hair", assetType = 13, flags = WearableType.HAIR.code),
                    testItem(id = eyesId, name = "Eyes", assetType = 13, flags = WearableType.EYES.code),
                    testItem(id = lockedPantsId, name = "Locked Pants", assetType = 5, flags = WearableType.PANTS.code),
                    testItem(id = unlockedJacketId, name = "Unlocked Jacket", assetType = 5, flags = WearableType.JACKET.code),
                    testItem(id = lockedCollarId, name = "Locked Collar", assetType = 6, invType = 6),
                    testItem(id = unlockedHatId, name = "Unlocked Hat", assetType = 6, invType = 6),
                )

                val cofLinks = listOf(
                    testItem(parentId = cofId, name = "Shape", assetType = ViewerSession.AT_LINK, assetId = shapeId, flags = WearableType.SHAPE.code),
                    testItem(parentId = cofId, name = "Locked Pants", assetType = ViewerSession.AT_LINK, assetId = lockedPantsId, flags = WearableType.PANTS.code),
                    testItem(parentId = cofId, name = "Unlocked Jacket", assetType = ViewerSession.AT_LINK, assetId = unlockedJacketId, flags = WearableType.JACKET.code),
                    testItem(parentId = cofId, name = "Locked Collar", assetType = ViewerSession.AT_LINK, invType = 6, assetId = lockedCollarId),
                    testItem(parentId = cofId, name = "Unlocked Hat", assetType = ViewerSession.AT_LINK, invType = 6, assetId = unlockedHatId),
                )

                val http = testHttp(
                    calls = calls,
                    folderItems = mapOf(
                        outfitFolderId to folderItems,
                        cofId to cofLinks,
                    ),
                )
                val session = createTestViewerSession(
                    http = http,
                    scope = scope,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
                session.connect(testLogin(sim, sessionId = sessionId))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                sim.inject(
                    Outgoing(
                        Msg.AgentWearablesUpdate,
                        buildAgentWearablesUpdate(
                            agentId = sim.agent,
                            sessionId = sessionId,
                            wearables = listOf(
                                Triple(shapeId, UUID.randomUUID(), WearableType.SHAPE.code),
                                Triple(skinId, UUID.randomUUID(), WearableType.SKIN.code),
                                Triple(hairId, UUID.randomUUID(), WearableType.HAIR.code),
                                Triple(eyesId, UUID.randomUUID(), WearableType.EYES.code),
                                Triple(lockedPantsId, UUID.randomUUID(), WearableType.PANTS.code),
                                Triple(unlockedJacketId, UUID.randomUUID(), WearableType.JACKET.code),
                            ),
                        ),
                        true,
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "worn jacket") {
                    it[WearableType.JACKET]?.isNotEmpty() == true
                }

                val selfLocalId = 300L
                session.scene.putForTest(SimObject(localId = selfLocalId, fullId = sim.agent, pcode = PCode.AVATAR))
                session.scene.putForTest(
                    SimObject(
                        localId = 301L,
                        fullId = lockedCollarFullId,
                        parentId = selfLocalId,
                        pcode = PCode.PRIM,
                        attachmentPoint = 39, // Neck
                        attachItemId = lockedCollarId,
                    ),
                )
                session.scene.putForTest(
                    SimObject(
                        localId = 302L,
                        fullId = unlockedHatFullId,
                        parentId = selfLocalId,
                        pcode = PCode.PRIM,
                        attachmentPoint = 2, // Skull
                        attachItemId = unlockedHatId,
                    ),
                )

                // Enable RLVa and lock pants + collar (and give unlocked hat a non-detach restriction to verify lock release).
                session.setRlvaEnabled(true)
                val _ = session.rlva.processCommand(lockedCollarFullId, "Collar", "@detach=n")
                val _ = session.rlva.processCommand(lockedCollarFullId, "Collar", "@remoutfit:pants=n")
                val _ = session.rlva.processCommand(unlockedHatFullId, "Hat", "@fly=n")
                assertFalse(session.rlva.canFly())

                val partialRes = session.removeOutfitFolderResult(outfitFolderId)
                assertTrue("Expected Success for partial removal, got $partialRes", partialRes is OutfitActionResult.Success)
                val ok = partialRes as OutfitActionResult.Success
                assertEquals(2, ok.itemCount)
                assertNotNull(ok.detail)
                assertTrue("Expected locked count in detail: ${ok.detail}", ok.detail!!.contains("2 locked by RLVa"))

                // Mandatory body parts and locked pants stay worn; unlocked jacket removed.
                val remaining = session.wornWearables.value
                assertEquals(shapeId, remaining[WearableType.SHAPE]?.single()?.itemId)
                assertEquals(skinId, remaining[WearableType.SKIN]?.single()?.itemId)
                assertEquals(hairId, remaining[WearableType.HAIR]?.single()?.itemId)
                assertEquals(eyesId, remaining[WearableType.EYES]?.single()?.itemId)
                assertEquals(lockedPantsId, remaining[WearableType.PANTS]?.single()?.itemId)
                assertNull(remaining[WearableType.JACKET])

                // Unlocked hat's RLVa restriction was released on detach; locked collar's restriction remains.
                assertTrue("Expected unlocked hat RLVa restriction to be released", session.rlva.canFly())
                assertFalse("Expected locked collar @remoutfit:pants=n to remain", session.rlva.canRemoveOutfit("pants"))
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun removeOutfitFolderReturnsBlockedByRlvaWithZeroPacketsWhenAllWornItemsLocked(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val sessionId = UUID.randomUUID()
                val lockedPantsId = UUID.randomUUID()
                val lockedCollarId = UUID.randomUUID()
                val lockedCollarFullId = UUID.randomUUID()

                val http = testHttp(
                    calls = calls,
                    folderItems = mapOf(
                        outfitFolderId to listOf(
                            testItem(id = lockedPantsId, name = "Locked Pants", assetType = 5, flags = WearableType.PANTS.code),
                            testItem(id = lockedCollarId, name = "Locked Collar", assetType = 6, invType = 6),
                        ),
                        cofId to listOf(
                            testItem(parentId = cofId, name = "Locked Pants", assetType = ViewerSession.AT_LINK, assetId = lockedPantsId, flags = WearableType.PANTS.code),
                            testItem(parentId = cofId, name = "Locked Collar", assetType = ViewerSession.AT_LINK, invType = 6, assetId = lockedCollarId),
                        ),
                    ),
                )
                val session = createTestViewerSession(
                    http = http,
                    scope = scope,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
                session.connect(testLogin(sim, sessionId = sessionId))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                sim.inject(
                    Outgoing(
                        Msg.AgentWearablesUpdate,
                        buildAgentWearablesUpdate(
                            agentId = sim.agent,
                            sessionId = sessionId,
                            wearables = listOf(Triple(lockedPantsId, UUID.randomUUID(), WearableType.PANTS.code)),
                        ),
                        true,
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "worn pants") {
                    it[WearableType.PANTS]?.isNotEmpty() == true
                }

                val selfLocalId = 400L
                session.scene.putForTest(SimObject(localId = selfLocalId, fullId = sim.agent, pcode = PCode.AVATAR))
                session.scene.putForTest(
                    SimObject(
                        localId = 401L,
                        fullId = lockedCollarFullId,
                        parentId = selfLocalId,
                        pcode = PCode.PRIM,
                        attachmentPoint = 39, // Neck
                        attachItemId = lockedCollarId,
                    ),
                )

                session.setRlvaEnabled(true)
                val _ = session.rlva.processCommand(lockedCollarFullId, "Collar", "@detach=n")
                val _ = session.rlva.processCommand(lockedCollarFullId, "Collar", "@remoutfit:pants=n")

                val wearingBefore = sim.packets.count { it.first == Msg.AgentIsNowWearing }
                val detachBefore = sim.packets.count { it.first == Msg.ObjectDetach }
                val fallbackBefore = sim.packets.count { it.first == Msg.DetachAttachmentIntoInv }

                val blockedRes = session.removeOutfitFolderResult(outfitFolderId)
                assertTrue("Expected BlockedByRlva, got $blockedRes", blockedRes is OutfitActionResult.BlockedByRlva)
                assertFalse(session.removeOutfitFolder(outfitFolderId))
                assertEquals(wearingBefore, sim.packets.count { it.first == Msg.AgentIsNowWearing })
                assertEquals(detachBefore, sim.packets.count { it.first == Msg.ObjectDetach })
                assertEquals(fallbackBefore, sim.packets.count { it.first == Msg.DetachAttachmentIntoInv })
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun removeOutfitFolderReturnsNotWornWhenNothingFromFolderIsWorn(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val calls = CopyOnWriteArrayList<RecordedCall>()
                val unwornJacketId = UUID.randomUUID()
                val http = testHttp(
                    calls = calls,
                    folderItems = mapOf(
                        outfitFolderId to listOf(
                            testItem(id = unwornJacketId, name = "Unworn Jacket", assetType = 5, flags = WearableType.JACKET.code),
                        ),
                        cofId to emptyList(),
                    ),
                )
                val session = createTestViewerSession(
                    http = http,
                    scope = scope,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
                session.connect(testLogin(sim))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                val res = session.removeOutfitFolderResult(outfitFolderId)
                assertTrue("Expected NotWorn, got $res", res is OutfitActionResult.NotWorn)
                assertFalse(session.removeOutfitFolder(outfitFolderId))
                assertEquals(0, sim.packets.count { it.first == Msg.AgentIsNowWearing })
                assertEquals(0, sim.packets.count { it.first == Msg.ObjectDetach })
                assertEquals(0, sim.packets.count { it.first == Msg.DetachAttachmentIntoInv })
            } finally {
                scope.cancel()
            }
        }
    }
}
