package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WornWearable
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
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

class AgentWearablesAndCofSyncTest {

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val cofId = UUID.fromString("00000000-0000-4000-8000-000000000046")
    private val myOutfitsId = UUID.fromString("00000000-0000-4000-8000-000000000048")
    private val clothingFolderId = UUID.fromString("00000000-0000-4000-8000-000000000005")
    private val outfitFolderId = UUID.fromString("00000000-0000-4000-8000-000000000099")

    private val shapeItemId = UUID.fromString("11111111-0000-4000-8000-000000000001")
    private val shapeAssetId = UUID.fromString("22222222-0000-4000-8000-000000000001")
    private val skinItemId = UUID.fromString("11111111-0000-4000-8000-000000000002")
    private val skinAssetId = UUID.fromString("22222222-0000-4000-8000-000000000002")
    private val hairItemId = UUID.fromString("11111111-0000-4000-8000-000000000003")
    private val hairAssetId = UUID.fromString("22222222-0000-4000-8000-000000000003")
    private val eyesItemId = UUID.fromString("11111111-0000-4000-8000-000000000004")
    private val eyesAssetId = UUID.fromString("22222222-0000-4000-8000-000000000004")
    private val shirtItemId = UUID.fromString("11111111-0000-4000-8000-000000000005")
    private val shirtAssetId = UUID.fromString("22222222-0000-4000-8000-000000000005")
    private val jacketItemId = UUID.fromString("11111111-0000-4000-8000-000000000006")
    private val jacketAssetId = UUID.fromString("22222222-0000-4000-8000-000000000006")
    private val newShapeItemId = UUID.fromString("11111111-0000-4000-8000-000000000007")
    private val newShapeAssetId = UUID.fromString("22222222-0000-4000-8000-000000000007")
    private val attachObjItemId = UUID.fromString("11111111-0000-4000-8000-000000000008")
    private val attachObjAssetId = UUID.fromString("22222222-0000-4000-8000-000000000008")

    private data class HttpCall(
        val method: String,
        val url: String,
        val body: String?,
    )

    private fun skeleton() = listOf(
        InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1),
        InventoryFolder(clothingFolderId, rootId, "Clothing", 5, 1),
        InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
        InventoryFolder(myOutfitsId, rootId, "My Outfits", 48, 1),
        InventoryFolder(outfitFolderId, myOutfitsId, "Cyberpunk Streetwear", -1, 1),
    )

    private fun buildLogin(sim: FakeSim) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 99,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "http://sim.test/seed",
        firstName = "Wearable",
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

    private fun buildHttp(
        includeAis: Boolean,
        calls: MutableList<HttpCall>,
        signal: TestSignal = TestSignal(),
        cofItemsProvider: ((Int) -> List<Map<String, Any>>)? = null,
    ): Http = object : Http {
        private var cofFetchCount = 0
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
            calls += HttpCall(method, url, body?.toString(Charsets.UTF_8))
            signal.signal()
            return when {
                url == "http://sim.test/seed" -> {
                    val caps = LinkedHashMap<String, String>().apply {
                        put("FetchInventoryDescendents2", "http://sim.test/inv")
                        if (includeAis) put("InventoryAPIv3", "http://sim.test/ais")
                    }
                    HttpResponse(200, Llsd.toXml(caps).toByteArray())
                }

                url == "http://sim.test/inv" -> {
                    val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                    val folderId = ((req["folders"] as List<*>).first() as Map<*, *>)["folder_id"] as UUID
                    val items = when (folderId) {
                        outfitFolderId -> listOf(
                            mapOf(
                                "item_id" to jacketItemId,
                                "parent_id" to outfitFolderId,
                                "name" to "Neon Jacket",
                                "type" to 5,
                                "inv_type" to 18,
                                "flags" to WearableType.JACKET.code,
                                "desc" to "",
                                "asset_id" to jacketAssetId,
                            ),
                            mapOf(
                                "item_id" to newShapeItemId,
                                "parent_id" to outfitFolderId,
                                "name" to "Tall Shape",
                                "type" to 13,
                                "inv_type" to 18,
                                "flags" to WearableType.SHAPE.code,
                                "desc" to "",
                                "asset_id" to newShapeAssetId,
                            ),
                            mapOf(
                                "item_id" to attachObjItemId,
                                "parent_id" to outfitFolderId,
                                "name" to "Cyber Visor",
                                "type" to 6,
                                "inv_type" to 6,
                                "flags" to 0,
                                "desc" to "",
                                "asset_id" to attachObjAssetId,
                            ),
                        )

                        cofId -> {
                            cofFetchCount++
                            cofItemsProvider?.invoke(cofFetchCount) ?: listOf(
                                mapOf(
                                    "item_id" to UUID.fromString("33333333-0000-4000-8000-000000000001"),
                                    "parent_id" to cofId,
                                    "name" to "Classic Shirt",
                                    "type" to 24,
                                    "inv_type" to 18,
                                    "flags" to WearableType.SHIRT.code,
                                    "desc" to "",
                                    "linked_id" to shirtItemId,
                                ),
                            )
                        }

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

    private fun decodeAgentIsNowWearing(body: ByteArray): Map<Int, UUID> {
        val r = WireReader(body)
        r.uuid() // AgentID
        r.uuid() // SessionID
        val count = r.u8()
        val slots = LinkedHashMap<Int, UUID>(count)
        repeat(count) {
            val itemId = r.uuid()
            val wearableType = r.u8()
            slots[wearableType] = itemId
        }
        return slots
    }

    private fun simAgentWearablesUpdate(
        agentId: UUID,
        sessionId: UUID,
        serialNum: Long,
        wearables: List<WornWearable>,
    ): Outgoing {
        val w = WireWriter().uuid(agentId).uuid(sessionId).u32(serialNum).u8(wearables.size)
        for (entry in wearables) {
            w.uuid(entry.itemId).uuid(entry.assetId).u8(entry.wearableType.code and 0xFF)
        }
        return Outgoing(Msg.AgentWearablesUpdate, w.toByteArray(), true)
    }

    @Test
    fun inboundAgentWearablesUpdatePopulatesWornWearablesAndIgnoresNullSlots() = runBlocking {
        FakeSim().use { sim ->
            val calls = CopyOnWriteArrayList<HttpCall>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(buildHttp(includeAis = true, calls = calls), scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(buildLogin(sim))
                val _ = sim.awaitPacket(Msg.AgentWearablesRequest)

                sim.inject(
                    simAgentWearablesUpdate(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 7L,
                        wearables = listOf(
                            WornWearable(WearableType.SHAPE, shapeItemId, shapeAssetId),
                            WornWearable(WearableType.SKIN, skinItemId, skinAssetId),
                            WornWearable(WearableType.PANTS, Messages.NULL_UUID, Messages.NULL_UUID),
                            WornWearable(WearableType.SHIRT, shirtItemId, shirtAssetId),
                        ),
                    ),
                )

                val _ = session.wornWearables.awaitState(what = "3 worn wearables") { it.size == 3 }
                val worn = session.wornWearables.value
                assertEquals(shapeItemId, worn[WearableType.SHAPE]?.single()?.itemId)
                assertEquals(skinItemId, worn[WearableType.SKIN]?.single()?.itemId)
                assertEquals(shirtItemId, worn[WearableType.SHIRT]?.single()?.itemId)
                assertNull(worn[WearableType.PANTS])
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun wearItemAndRemoveWearableSendAgentWearablesUpdateSyncCofAisv3AndProtectBodyParts(): Unit = runBlocking {
        FakeSim().use { sim ->
            val calls = CopyOnWriteArrayList<HttpCall>()
            val httpSignal = TestSignal()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(buildHttp(includeAis = true, calls = calls, signal = httpSignal), scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                // Seed base mandatory body parts from simulator
                sim.inject(
                    simAgentWearablesUpdate(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 5L,
                        wearables = listOf(
                            WornWearable(WearableType.SHAPE, shapeItemId, shapeAssetId),
                            WornWearable(WearableType.SKIN, skinItemId, skinAssetId),
                            WornWearable(WearableType.HAIR, hairItemId, hairAssetId),
                            WornWearable(WearableType.EYES, eyesItemId, eyesAssetId),
                        ),
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "4 worn wearables") { it.size == 4 }

                // Guardrail: mandatory base body parts cannot be removed without replacement
                assertFalse(session.removeWearable(WearableType.SHAPE))
                assertFalse(session.removeWearable(WearableType.SKIN))
                assertFalse(session.removeWearable(WearableType.HAIR))
                assertFalse(session.removeWearable(WearableType.EYES))
                assertEquals(4, session.wornWearables.value.size)

                // Equip a jacket via attachInventoryItem -> must route to wearItem (AgentIsNowWearing, NOT RezSingleAttachmentFromInv or outbound AgentWearablesUpdate)
                val jacket = InventoryItem(
                    id = jacketItemId,
                    parentId = clothingFolderId,
                    name = "Leather Jacket",
                    assetType = 5,
                    invType = 18,
                    description = "Biker jacket",
                    assetId = jacketAssetId,
                    flags = WearableType.JACKET.code,
                )
                assertTrue(session.attachInventoryItem(jacket))
                assertEquals(jacketItemId, session.wornWearables.value[WearableType.JACKET]?.single()?.itemId)

                val wearingSlots =
                    sim.awaitState(what = "AgentIsNowWearing packet") {
                        sim.receivedPackets.lastOrNull { it.first == Msg.AgentIsNowWearing }
                            ?.let { decodeAgentIsNowWearing(it.second) }
                    }
                assertEquals(WearableType.entries.size, wearingSlots.size)
                assertEquals(jacketItemId, wearingSlots[WearableType.JACKET.code])
                assertEquals(shapeItemId, wearingSlots[WearableType.SHAPE.code])
                assertEquals(Messages.NULL_UUID, wearingSlots[WearableType.SHIRT.code])
                assertFalse(
                    "Client must never send simulator-only AgentWearablesUpdate",
                    sim.received.any { it == Msg.AgentWearablesUpdate },
                )
                assertFalse(
                    "Clothing must never be sent via RezSingleAttachmentFromInv",
                    sim.received.any { it == Msg.RezSingleAttachmentFromInv },
                )
                val _ = sim.awaitPacket(Msg.AgentSetAppearance)
                val _ =
                    httpSignal.awaitValue(what = "AIS POST COF link") {
                        calls.firstOrNull {
                            it.method == "POST" &&
                                it.url.startsWith("http://sim.test/ais/category/$cofId?tid=") &&
                                it.body?.contains(jacketItemId.toString()) == true
                        }
                    }

                // Remove the jacket -> updates wornWearables, sends AgentIsNowWearing with NULL_UUID for jacket slot, deletes COF link
                val beforeUpdateCount = sim.receivedPackets.count { it.first == Msg.AgentIsNowWearing }
                assertTrue(session.removeWearable(WearableType.JACKET))
                assertNull(session.wornWearables.value[WearableType.JACKET])
                val afterRemoveSlots =
                    sim.awaitState(what = "AgentIsNowWearing after remove") {
                        sim.receivedPackets.filter { it.first == Msg.AgentIsNowWearing }
                            .takeIf { it.size > beforeUpdateCount }
                            ?.last()
                            ?.let { decodeAgentIsNowWearing(it.second) }
                    }
                assertEquals(WearableType.entries.size, afterRemoveSlots.size)
                assertEquals(Messages.NULL_UUID, afterRemoveSlots[WearableType.JACKET.code])
                assertFalse(sim.received.any { it == Msg.AgentWearablesUpdate })
                val _ =
                    httpSignal.awaitValue(what = "AIS DELETE COF link") {
                        calls.firstOrNull { it.method == "DELETE" && it.url.startsWith("http://sim.test/ais/item/") }
                    }
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun wearOutfitFolderEquipsWearablesAndAttachmentsSyncsCofAndPreservesUnreplacedBodyParts() = runBlocking {
        FakeSim().use { sim ->
            val calls = CopyOnWriteArrayList<HttpCall>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(
                buildHttp(
                    includeAis = false,
                    calls = calls,
                    cofItemsProvider = { fetchCount ->
                        if (fetchCount == 1) {
                            listOf(
                                mapOf(
                                    "item_id" to UUID.fromString("33333333-0000-4000-8000-000000000001"),
                                    "parent_id" to cofId,
                                    "name" to "Classic Shirt",
                                    "type" to 24,
                                    "inv_type" to 18,
                                    "flags" to WearableType.SHIRT.code,
                                    "desc" to "",
                                    "linked_id" to shirtItemId,
                                ),
                            )
                        } else {
                            listOf(
                                mapOf(
                                    "item_id" to UUID.fromString("33333333-0000-4000-8000-000000000010"),
                                    "parent_id" to cofId,
                                    "name" to "Cyberpunk Streetwear",
                                    "type" to 25,
                                    "inv_type" to 8,
                                    "flags" to 0,
                                    "desc" to "",
                                    "linked_id" to outfitFolderId,
                                ),
                                mapOf(
                                    "item_id" to UUID.fromString("33333333-0000-4000-8000-000000000011"),
                                    "parent_id" to cofId,
                                    "name" to "Neon Jacket",
                                    "type" to 24,
                                    "inv_type" to 18,
                                    "flags" to WearableType.JACKET.code,
                                    "desc" to "",
                                    "linked_id" to jacketItemId,
                                ),
                                mapOf(
                                    "item_id" to UUID.fromString("33333333-0000-4000-8000-000000000012"),
                                    "parent_id" to cofId,
                                    "name" to "Tall Shape",
                                    "type" to 24,
                                    "inv_type" to 18,
                                    "flags" to WearableType.SHAPE.code,
                                    "desc" to "",
                                    "linked_id" to newShapeItemId,
                                ),
                                mapOf(
                                    "item_id" to UUID.fromString("33333333-0000-4000-8000-000000000013"),
                                    "parent_id" to cofId,
                                    "name" to "Cyber Visor",
                                    "type" to 24,
                                    "inv_type" to 6,
                                    "flags" to 0,
                                    "desc" to "",
                                    "linked_id" to attachObjItemId,
                                ),
                            )
                        }
                    },
                ),
                scope,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }

                // Seed initial wearables: 4 mandatory body parts + an old shirt
                sim.inject(
                    simAgentWearablesUpdate(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 2L,
                        wearables = listOf(
                            WornWearable(WearableType.SHAPE, shapeItemId, shapeAssetId),
                            WornWearable(WearableType.SKIN, skinItemId, skinAssetId),
                            WornWearable(WearableType.HAIR, hairItemId, hairAssetId),
                            WornWearable(WearableType.EYES, eyesItemId, eyesAssetId),
                            WornWearable(WearableType.SHIRT, shirtItemId, shirtAssetId),
                        ),
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "5 worn wearables") { it.size == 5 }

                assertTrue(session.wearOutfitFolder(outfitFolderId, replace = true))

                val worn = session.wornWearables.value
                // Old shirt replaced/removed; new jacket worn; shape replaced; skin/hair/eyes preserved!
                assertNull("Old shirt should be removed on replace=true", worn[WearableType.SHIRT])
                assertEquals(jacketItemId, worn[WearableType.JACKET]?.single()?.itemId)
                assertEquals(newShapeItemId, worn[WearableType.SHAPE]?.single()?.itemId)
                assertEquals(skinItemId, worn[WearableType.SKIN]?.single()?.itemId)
                assertEquals(hairItemId, worn[WearableType.HAIR]?.single()?.itemId)
                assertEquals(eyesItemId, worn[WearableType.EYES]?.single()?.itemId)

                // Verify AgentIsNowWearing carried all wearable slots (with NULL_UUID for removed shirt),
                // RezSingleAttachmentFromInv was sent ONLY for the 3D object,
                // UDP LinkInventoryItem fallback was used for COF links, and AgentSetAppearance was sent.
                val wearingSlots =
                    sim.awaitState(what = "AgentIsNowWearing after wearOutfitFolder") {
                        sim.receivedPackets.lastOrNull { it.first == Msg.AgentIsNowWearing }
                            ?.let { decodeAgentIsNowWearing(it.second) }
                    }
                assertEquals(WearableType.entries.size, wearingSlots.size)
                assertEquals(jacketItemId, wearingSlots[WearableType.JACKET.code])
                assertEquals(newShapeItemId, wearingSlots[WearableType.SHAPE.code])
                assertEquals(Messages.NULL_UUID, wearingSlots[WearableType.SHIRT.code])
                assertFalse(
                    "Client must never send simulator-only AgentWearablesUpdate",
                    sim.received.any { it == Msg.AgentWearablesUpdate },
                )

                val _ = sim.awaitPacket(Msg.LinkInventoryItem)
                val _ = sim.awaitPacket(Msg.AgentSetAppearance)
                assertEquals(
                    "Only the 3D object attachment should use RezMultipleAttachmentsFromInv",
                    1,
                    sim.received.count { it == Msg.RezMultipleAttachmentsFromInv },
                )

                val cofItems =
                    session.inventory.awaitStateValue(what = "COF links populated") { inv ->
                        inv.items[cofId].orEmpty().takeIf { items ->
                            items.any { it.assetType == 25 && it.assetId == outfitFolderId }
                        }
                    }
                assertTrue("COF should contain AT_LINK_FOLDER (25) for the outfit folder", cofItems.any { it.assetType == 25 && it.assetId == outfitFolderId && it.id != outfitFolderId })
                assertTrue("COF should contain AT_LINK (24) for the new jacket", cofItems.any { it.assetType == 24 && it.assetId == jacketItemId && it.id != jacketItemId })
                assertTrue("COF should contain AT_LINK (24) for the attachment", cofItems.any { it.assetType == 24 && it.assetId == attachObjItemId && it.id != attachObjItemId })
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun rlvaAddOutfitAndRemOutfitRestrictionsBlockWearableMutationsAndCofSync() = runBlocking {
        FakeSim().use { sim ->
            val calls = CopyOnWriteArrayList<HttpCall>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(buildHttp(includeAis = true, calls = calls), scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }
                sim.inject(
                    simAgentWearablesUpdate(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 1L,
                        wearables = listOf(WornWearable(WearableType.SHAPE, shapeItemId, shapeAssetId)),
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "1 worn wearable") { it.size == 1 }

                val jacket = InventoryItem(
                    id = jacketItemId,
                    parentId = clothingFolderId,
                    name = "Locked Jacket",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = jacketAssetId,
                    flags = WearableType.JACKET.code,
                )

                // Restrict @addoutfit:jacket=n
                val controllerObj = UUID.randomUUID()
                session.rlva.enabled = true
                session.rlva.processCommand(controllerObj, "RLV Collar", "@addoutfit:jacket=n")
                assertFalse(session.wearItem(jacket))
                assertNull(session.wornWearables.value[WearableType.JACKET])
                assertFalse(sim.received.any { it == Msg.AgentIsNowWearing })
                assertFalse(sim.received.any { it == Msg.AgentWearablesUpdate })

                // Lift @addoutfit:jacket=y, equip jacket, then lock @remoutfit:jacket=n
                session.rlva.processCommand(controllerObj, "RLV Collar", "@addoutfit:jacket=y")
                assertTrue(session.wearItem(jacket))
                assertNotNull(session.wornWearables.value[WearableType.JACKET])
                val beforeCount =
                    sim.awaitState(what = "AgentIsNowWearing count >= 1") {
                        sim.received.count { it == Msg.AgentIsNowWearing }.takeIf { it >= 1 }
                    }

                session.rlva.processCommand(controllerObj, "RLV Collar", "@remoutfit:jacket=n")
                assertFalse(session.removeWearable(WearableType.JACKET))
                assertNotNull(session.wornWearables.value[WearableType.JACKET])
                assertEquals(beforeCount, sim.received.count { it == Msg.AgentIsNowWearing })
                assertFalse(sim.received.any { it == Msg.AgentWearablesUpdate })
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }
}
