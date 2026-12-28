package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.mock.MockGrid
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WornWearable
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.UdpAssetUploader
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.LLWearable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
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
        extraFolderItemsProvider: ((UUID) -> List<Map<String, Any>>?)? = null,
        onAisPatch: (suspend (String, String?) -> Unit)? = null,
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

                        else -> extraFolderItemsProvider?.invoke(folderId).orEmpty()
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

                url.startsWith("http://sim.test/ais/item/") && method == "PATCH" -> {
                    onAisPatch?.invoke(url, body?.toString(Charsets.UTF_8))
                    HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())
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

    @Test
    fun stackingSingleWearableOverUntaggedBaseLinkNormalizesCofOrderAndSuppressesMidFlightReconcile(): Unit = runBlocking {
        FakeSim().use { sim ->
            val baseShirtLinkId = UUID.fromString("33333333-0000-4000-8000-000000000101")
            val shirt2ItemId = UUID.fromString("11111111-0000-4000-8000-000000000102")
            val shirt2AssetId = UUID.fromString("22222222-0000-4000-8000-000000000102")
            val calls = CopyOnWriteArrayList<HttpCall>()
            val httpSignal = TestSignal()
            val patchStarted = CompletableDeferred<Unit>()
            val allowPatchFinish = CompletableDeferred<Unit>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(
                buildHttp(
                    includeAis = true,
                    calls = calls,
                    signal = httpSignal,
                    cofItemsProvider = {
                        listOf(
                            mapOf(
                                "item_id" to baseShirtLinkId,
                                "parent_id" to cofId,
                                "name" to "Base Shirt",
                                "type" to 24,
                                "inv_type" to 18,
                                "flags" to WearableType.SHIRT.code,
                                "desc" to "",
                                "linked_id" to shirtItemId,
                            ),
                        )
                    },
                    onAisPatch = { url, _ ->
                        if (url.endsWith("/item/$baseShirtLinkId")) {
                            val _ = patchStarted.complete(Unit)
                            allowPatchFinish.await()
                        }
                    },
                ),
                scope,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                // Seed initial worn base shirt and load COF containing its untagged link.
                sim.inject(
                    simAgentWearablesUpdate(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 1L,
                        wearables = listOf(
                            WornWearable(WearableType.SHAPE, shapeItemId, shapeAssetId),
                            WornWearable(WearableType.SKIN, skinItemId, skinAssetId),
                            WornWearable(WearableType.HAIR, hairItemId, hairAssetId),
                            WornWearable(WearableType.EYES, eyesItemId, eyesAssetId),
                            WornWearable(WearableType.SHIRT, shirtItemId, shirtAssetId, "Base Shirt"),
                        ),
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "5 initial wearables") { it.size == 5 }
                session.fetchInventoryFolder(cofId)
                val _ = session.inventory.awaitState(what = "COF loaded with untagged base shirt") { inv ->
                    cofId in inv.loaded && inv.items[cofId].orEmpty().any { it.id == baseShirtLinkId }
                }

                // Stack a second shirt on top of the untagged base shirt.
                val topShirt = InventoryItem(
                    id = shirt2ItemId,
                    parentId = clothingFolderId,
                    name = "Top Shirt",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = shirt2AssetId,
                    flags = WearableType.SHIRT.code,
                )
                assertTrue(session.wearItem(topShirt, replace = false))
                assertEquals(
                    listOf(shirtItemId, shirt2ItemId),
                    session.wornWearables.value[WearableType.SHIRT].orEmpty().map { it.itemId },
                )

                // Wait until syncWearableLayerOrder starts patching the untagged base link.
                // At this point, COF has baseShirtLinkId ("") and topShirt ("@401") while the
                // pendingLayerOrderMutations token is held. An inbound AgentWearablesUpdate must
                // NOT invert the stack via COF reconciliation.
                patchStarted.await()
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
                            WornWearable(WearableType.SHIRT, shirtItemId, shirtAssetId, "Base Shirt"),
                            WornWearable(WearableType.SHIRT, shirt2ItemId, shirt2AssetId, "Top Shirt"),
                        ),
                    ),
                )
                // Release the PATCH and wait for both COF links to carry @400 and @401.
                assertEquals(
                    "Mid-flight COF reconciliation must not invert stacked shirts",
                    listOf(shirtItemId, shirt2ItemId),
                    session.wornWearables.value[WearableType.SHIRT].orEmpty().map { it.itemId },
                )
                val _ = allowPatchFinish.complete(Unit)

                val cofAfter = session.inventory.awaitStateValue(what = "COF shirt links normalized to @400 and @401") { inv ->
                    val descByTarget = inv.items[cofId].orEmpty().associate { it.assetId to it.description }
                    descByTarget.takeIf { it[shirtItemId] == "@400" && it[shirt2ItemId] == "@401" }
                }
                assertEquals("@400", cofAfter[shirtItemId])
                assertEquals("@401", cofAfter[shirt2ItemId])
                assertTrue(
                    "Base shirt COF link should have been patched to @400 via AIS PATCH",
                    calls.any {
                        it.method == "PATCH" &&
                            it.url == "http://sim.test/ais/item/$baseShirtLinkId" &&
                            it.body?.contains("@400") == true
                    },
                )

                // After completion, the guard token is released so reconciliation resumes and
                // restores bottom-to-top order from COF even if the simulator reports layers reversed.
                sim.inject(
                    simAgentWearablesUpdate(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 3L,
                        wearables = listOf(
                            WornWearable(WearableType.SHAPE, shapeItemId, shapeAssetId),
                            WornWearable(WearableType.SKIN, skinItemId, skinAssetId),
                            WornWearable(WearableType.HAIR, hairItemId, hairAssetId),
                            WornWearable(WearableType.EYES, eyesItemId, eyesAssetId),
                            WornWearable(WearableType.SHIRT, shirt2ItemId, shirt2AssetId, "Top Shirt"),
                            WornWearable(WearableType.SHIRT, shirtItemId, shirtAssetId, "Base Shirt"),
                        ),
                    ),
                )
                val reconciledOrder = session.wornWearables.awaitStateValue(what = "reconciled shirt order") { worn ->
                    worn[WearableType.SHIRT]?.map { it.itemId }?.takeIf { it == listOf(shirtItemId, shirt2ItemId) }
                }
                assertEquals(listOf(shirtItemId, shirt2ItemId), reconciledOrder)
            } finally {
                val _ = allowPatchFinish.complete(Unit)
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun partialOutfitRemovalCompactsRemainingCofLayerIndicesSoSubsequentStackDoesNotCollide(): Unit = runBlocking {
        FakeSim().use { sim ->
            val removeFolderId = UUID.fromString("00000000-0000-4000-8000-000000000199")
            val shirt1LinkId = UUID.fromString("33333333-0000-4000-8000-000000000201")
            val shirt2LinkId = UUID.fromString("33333333-0000-4000-8000-000000000202")
            val shirt3LinkId = UUID.fromString("33333333-0000-4000-8000-000000000203")
            val shirt2ItemId = UUID.fromString("11111111-0000-4000-8000-000000000202")
            val shirt2AssetId = UUID.fromString("22222222-0000-4000-8000-000000000202")
            val shirt3ItemId = UUID.fromString("11111111-0000-4000-8000-000000000203")
            val shirt3AssetId = UUID.fromString("22222222-0000-4000-8000-000000000203")
            val shirt4ItemId = UUID.fromString("11111111-0000-4000-8000-000000000204")
            val shirt4AssetId = UUID.fromString("22222222-0000-4000-8000-000000000204")
            val calls = CopyOnWriteArrayList<HttpCall>()
            val httpSignal = TestSignal()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val login = buildLogin(sim).copy(
                inventorySkeleton = skeleton() + InventoryFolder(removeFolderId, myOutfitsId, "Base Layer Outfit", -1, 1),
            )
            val session = ViewerSession(
                buildHttp(
                    includeAis = true,
                    calls = calls,
                    signal = httpSignal,
                    cofItemsProvider = {
                        listOf(
                            mapOf(
                                "item_id" to shirt1LinkId,
                                "parent_id" to cofId,
                                "name" to "Shirt Layer 0",
                                "type" to 24,
                                "inv_type" to 18,
                                "flags" to WearableType.SHIRT.code,
                                "desc" to "@400",
                                "linked_id" to shirtItemId,
                            ),
                            mapOf(
                                "item_id" to shirt2LinkId,
                                "parent_id" to cofId,
                                "name" to "Shirt Layer 1",
                                "type" to 24,
                                "inv_type" to 18,
                                "flags" to WearableType.SHIRT.code,
                                "desc" to "@401",
                                "linked_id" to shirt2ItemId,
                            ),
                            mapOf(
                                "item_id" to shirt3LinkId,
                                "parent_id" to cofId,
                                "name" to "Shirt Layer 2",
                                "type" to 24,
                                "inv_type" to 18,
                                "flags" to WearableType.SHIRT.code,
                                "desc" to "@402",
                                "linked_id" to shirt3ItemId,
                            ),
                        )
                    },
                    extraFolderItemsProvider = { folderId ->
                        if (folderId == removeFolderId) {
                            listOf(
                                mapOf(
                                    "item_id" to UUID.fromString("44444444-0000-4000-8000-000000000201"),
                                    "parent_id" to removeFolderId,
                                    "name" to "Shirt Layer 0",
                                    "type" to 24,
                                    "inv_type" to 18,
                                    "flags" to WearableType.SHIRT.code,
                                    "desc" to "@400",
                                    "linked_id" to shirtItemId,
                                ),
                            )
                        } else {
                            null
                        }
                    },
                ),
                scope,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(login)
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                sim.inject(
                    simAgentWearablesUpdate(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 1L,
                        wearables = listOf(
                            WornWearable(WearableType.SHAPE, shapeItemId, shapeAssetId),
                            WornWearable(WearableType.SKIN, skinItemId, skinAssetId),
                            WornWearable(WearableType.HAIR, hairItemId, hairAssetId),
                            WornWearable(WearableType.EYES, eyesItemId, eyesAssetId),
                            WornWearable(WearableType.SHIRT, shirtItemId, shirtAssetId, "Shirt Layer 0"),
                            WornWearable(WearableType.SHIRT, shirt2ItemId, shirt2AssetId, "Shirt Layer 1"),
                            WornWearable(WearableType.SHIRT, shirt3ItemId, shirt3AssetId, "Shirt Layer 2"),
                        ),
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "3 stacked shirts worn") { worn ->
                    worn[WearableType.SHIRT]?.size == 3
                }

                // Remove the outfit folder owning layer 0 (shirtItemId).
                assertTrue(session.removeOutfitFolder(removeFolderId))
                assertEquals(
                    listOf(shirt2ItemId, shirt3ItemId),
                    session.wornWearables.value[WearableType.SHIRT].orEmpty().map { it.itemId },
                )

                val cofAfterRemove = session.inventory.value.items[cofId].orEmpty().associate { it.assetId to it.description }
                assertNull("Removed shirt link must be deleted from COF", cofAfterRemove[shirtItemId])
                assertEquals("@400", cofAfterRemove[shirt2ItemId])
                assertEquals("@401", cofAfterRemove[shirt3ItemId])
                assertTrue(
                    calls.any {
                        it.method == "PATCH" &&
                            it.url == "http://sim.test/ais/item/$shirt2LinkId" &&
                            it.body?.contains("@400") == true
                    },
                )
                assertTrue(
                    calls.any {
                        it.method == "PATCH" &&
                            it.url == "http://sim.test/ais/item/$shirt3LinkId" &&
                            it.body?.contains("@401") == true
                    },
                )

                // Stacking a fourth shirt must assign @402 with no index collision.
                val shirt4 = InventoryItem(
                    id = shirt4ItemId,
                    parentId = clothingFolderId,
                    name = "Shirt Layer 4",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = shirt4AssetId,
                    flags = WearableType.SHIRT.code,
                )
                assertTrue(session.wearItem(shirt4, replace = false))
                val cofAfterStack = session.inventory.awaitStateValue(what = "COF links compacted to @400, @401, @402") { inv ->
                    val descByTarget = inv.items[cofId].orEmpty().associate { it.assetId to it.description }
                    descByTarget.takeIf {
                        it[shirt2ItemId] == "@400" &&
                            it[shirt3ItemId] == "@401" &&
                            it[shirt4ItemId] == "@402"
                    }
                }
                assertEquals("@400", cofAfterStack[shirt2ItemId])
                assertEquals("@401", cofAfterStack[shirt3ItemId])
                assertEquals("@402", cofAfterStack[shirt4ItemId])
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun rlvaSharedFolderDetachCompactsRemainingCofLayerIndices(): Unit = runBlocking {
        val mockCofId = UUID.randomUUID()
        val clothingId = UUID.randomUUID()
        val rlvRootId = UUID.randomUUID()
        val outfitsId = UUID.randomUUID()
        val layerZeroFolderId = UUID.randomUUID()
        val shirt1Id = UUID.randomUUID()
        val shirt1Asset = UUID.randomUUID()
        val shirt2Id = UUID.randomUUID()
        val shirt2Asset = UUID.randomUUID()
        val shirt3Id = UUID.randomUUID()
        val shirt3Asset = UUID.randomUUID()
        val shirt1CofLinkId = UUID.randomUUID()
        val shirt2CofLinkId = UUID.randomUUID()
        val shirt3CofLinkId = UUID.randomUUID()
        val layerZeroLinkId = UUID.randomUUID()

        val grid = MockGrid().apply {
            suppressAgentWearablesUpdate = true
            extraSkeletonFolders += listOf(
                MockGrid.MockInventoryFolderSpec(mockCofId, MockGrid.INV_ROOT, "Current Outfit", typeDefault = 46),
                MockGrid.MockInventoryFolderSpec(clothingId, MockGrid.INV_ROOT, "Clothing", typeDefault = 5),
                MockGrid.MockInventoryFolderSpec(rlvRootId, MockGrid.INV_ROOT, "#RLV", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(outfitsId, rlvRootId, "Outfits", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(layerZeroFolderId, outfitsId, "LayerZero", typeDefault = -1),
            )
            extraFolderItems[clothingId] = listOf(
                MockGrid.MockInventoryItemSpec(
                    id = shirt1Id,
                    parentId = clothingId,
                    name = "Base Shirt",
                    assetType = 5,
                    invType = 18,
                    assetId = shirt1Asset,
                    flags = WearableType.SHIRT.code,
                ),
                MockGrid.MockInventoryItemSpec(
                    id = shirt2Id,
                    parentId = clothingId,
                    name = "Mid Shirt",
                    assetType = 5,
                    invType = 18,
                    assetId = shirt2Asset,
                    flags = WearableType.SHIRT.code,
                ),
                MockGrid.MockInventoryItemSpec(
                    id = shirt3Id,
                    parentId = clothingId,
                    name = "Top Shirt",
                    assetType = 5,
                    invType = 18,
                    assetId = shirt3Asset,
                    flags = WearableType.SHIRT.code,
                ),
            )
            extraFolderItems[mockCofId] = listOf(
                MockGrid.MockInventoryItemSpec(
                    id = shirt1CofLinkId,
                    parentId = mockCofId,
                    name = "Base Shirt",
                    assetType = 24,
                    invType = 18,
                    assetId = shirt1Id,
                    flags = WearableType.SHIRT.code,
                    desc = "@400",
                ),
                MockGrid.MockInventoryItemSpec(
                    id = shirt2CofLinkId,
                    parentId = mockCofId,
                    name = "Mid Shirt",
                    assetType = 24,
                    invType = 18,
                    assetId = shirt2Id,
                    flags = WearableType.SHIRT.code,
                    desc = "@401",
                ),
                MockGrid.MockInventoryItemSpec(
                    id = shirt3CofLinkId,
                    parentId = mockCofId,
                    name = "Top Shirt",
                    assetType = 24,
                    invType = 18,
                    assetId = shirt3Id,
                    flags = WearableType.SHIRT.code,
                    desc = "@402",
                ),
            )
            extraFolderItems[layerZeroFolderId] = listOf(
                MockGrid.MockInventoryItemSpec(
                    id = layerZeroLinkId,
                    parentId = layerZeroFolderId,
                    name = "Base Shirt",
                    assetType = 24,
                    invType = 18,
                    assetId = shirt1Id,
                    flags = WearableType.SHIRT.code,
                ),
            )
        }

        grid.start().use {
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "rlv-detach-order-test"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                grid.sendAgentWearablesUpdate(
                    listOf(
                        WornWearable(WearableType.SHIRT, shirt1Id, shirt1Asset, "Base Shirt"),
                        WornWearable(WearableType.SHIRT, shirt2Id, shirt2Asset, "Mid Shirt"),
                        WornWearable(WearableType.SHIRT, shirt3Id, shirt3Asset, "Top Shirt"),
                    ),
                )
                val _ = grid.awaitState(timeoutMs = 5_000L, what = "3 initial shirts synced") {
                    session.wornWearables.value[WearableType.SHIRT]?.takeIf { it.size == 3 }
                }
                session.setRlvaEnabled(true)

                val relayId = UUID.randomUUID()
                grid.sendOwnerSay(
                    relayId,
                    "Relay",
                    "@detach:Outfits/LayerZero=force,getinvworn:Outfits=119",
                )
                val _ = grid.awaitState(timeoutMs = 5_000L, what = "reply on channel 119") { g ->
                    g.chatMessagesWithChannel.firstOrNull { it.first == 119 }?.second
                }

                assertEquals(
                    listOf(shirt2Id, shirt3Id),
                    session.wornWearables.value[WearableType.SHIRT].orEmpty().map { it.itemId },
                )

                val localDescByTarget = session.inventory.value.items[mockCofId].orEmpty().associate { it.assetId to it.description }
                assertNull("Detached shirt link must be removed from local COF", localDescByTarget[shirt1Id])
                assertEquals("@400", localDescByTarget[shirt2Id])
                assertEquals("@401", localDescByTarget[shirt3Id])

                val serverDescByTarget = grid.extraFolderItems[mockCofId].orEmpty().associate { it.assetId to it.desc }
                assertNull("Detached shirt link must be removed from server COF", serverDescByTarget[shirt1Id])
                assertEquals("@400", serverDescByTarget[shirt2Id])
                assertEquals("@401", serverDescByTarget[shirt3Id])

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun reversedAgentWearablesUpdateDuringRunGuardedMutationReconcilesWhenGuardDrains(): Unit = runBlocking {
        FakeSim().use { sim ->
            val stackOutfitFolderId = UUID.fromString("00000000-0000-4000-8000-000000000198")
            val baseShirtLinkId = UUID.fromString("33333333-0000-4000-8000-000000000301")
            val shirt2ItemId = UUID.fromString("11111111-0000-4000-8000-000000000302")
            val shirt2AssetId = UUID.fromString("22222222-0000-4000-8000-000000000302")
            val calls = CopyOnWriteArrayList<HttpCall>()
            val httpSignal = TestSignal()
            val patchStarted = CompletableDeferred<Unit>()
            val allowPatchFinish = CompletableDeferred<Unit>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val login = buildLogin(sim).copy(
                inventorySkeleton = skeleton() + InventoryFolder(stackOutfitFolderId, myOutfitsId, "Stack Outfit", -1, 1),
            )
            val session = ViewerSession(
                buildHttp(
                    includeAis = true,
                    calls = calls,
                    signal = httpSignal,
                    cofItemsProvider = {
                        listOf(
                            mapOf(
                                "item_id" to baseShirtLinkId,
                                "parent_id" to cofId,
                                "name" to "Base Shirt",
                                "type" to 24,
                                "inv_type" to 18,
                                "flags" to WearableType.SHIRT.code,
                                "desc" to "",
                                "linked_id" to shirtItemId,
                            ),
                        )
                    },
                    extraFolderItemsProvider = { folderId ->
                        if (folderId == stackOutfitFolderId) {
                            listOf(
                                mapOf(
                                    "item_id" to shirt2ItemId,
                                    "parent_id" to stackOutfitFolderId,
                                    "name" to "Top Shirt",
                                    "type" to 5,
                                    "inv_type" to 18,
                                    "flags" to WearableType.SHIRT.code,
                                    "desc" to "",
                                    "asset_id" to shirt2AssetId,
                                ),
                            )
                        } else {
                            null
                        }
                    },
                    onAisPatch = { url, _ ->
                        if (url.endsWith("/item/$baseShirtLinkId")) {
                            val _ = patchStarted.complete(Unit)
                            allowPatchFinish.await()
                        }
                    },
                ),
                scope,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(login)
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                sim.inject(
                    simAgentWearablesUpdate(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 1L,
                        wearables = listOf(
                            WornWearable(WearableType.SHAPE, shapeItemId, shapeAssetId),
                            WornWearable(WearableType.SKIN, skinItemId, skinAssetId),
                            WornWearable(WearableType.HAIR, hairItemId, hairAssetId),
                            WornWearable(WearableType.EYES, eyesItemId, eyesAssetId),
                            WornWearable(WearableType.SHIRT, shirtItemId, shirtAssetId, "Base Shirt"),
                        ),
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "5 initial wearables") { it.size == 5 }
                session.fetchInventoryFolder(cofId)
                session.fetchInventoryFolder(stackOutfitFolderId)
                val _ = session.inventory.awaitState(what = "COF and stack outfit loaded") { inv ->
                    cofId in inv.loaded && stackOutfitFolderId in inv.loaded
                }

                // wearOutfitFolder(..., replace = false) runs through runGuardedWearableLayerOrderMutation.
                val wearDeferred = scope.async { session.wearOutfitFolder(stackOutfitFolderId, replace = false) }
                patchStarted.await()

                // Deliver a reversed AgentWearablesUpdate while the guard token is held.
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
                            WornWearable(WearableType.SHIRT, shirt2ItemId, shirt2AssetId, "Top Shirt"),
                            WornWearable(WearableType.SHIRT, shirtItemId, shirtAssetId, "Base Shirt"),
                        ),
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "raw reversed shirt order while guard held") { worn ->
                    worn[WearableType.SHIRT]?.map { it.itemId } == listOf(shirt2ItemId, shirtItemId)
                }

                // Release the PATCH so runGuardedWearableLayerOrderMutation finishes and drains its guard token.
                val _ = allowPatchFinish.complete(Unit)
                assertTrue(wearDeferred.await())

                // Without any additional AgentWearablesUpdate, COF reconciliation must restore bottom-to-top order.
                assertEquals(
                    listOf(shirtItemId, shirt2ItemId),
                    session.wornWearables.value[WearableType.SHIRT].orEmpty().map { it.itemId },
                )
            } finally {
                val _ = allowPatchFinish.complete(Unit)
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun reversedAgentWearablesUpdateDuringSaveWearableAsCopyReconcilesWhenGuardDrains(): Unit = runBlocking {
        FakeSim().use { sim ->
            val baseShirtLinkId = UUID.fromString("33333333-0000-4000-8000-000000000401")
            val shirt2LinkId = UUID.fromString("33333333-0000-4000-8000-000000000402")
            val shirt2ItemId = UUID.fromString("11111111-0000-4000-8000-000000000402")
            val shirt2AssetId = UUID.fromString("22222222-0000-4000-8000-000000000402")
            val copiedShirt2ItemId = UUID.fromString("11111111-0000-4000-8000-000000000403")
            val calls = CopyOnWriteArrayList<HttpCall>()
            val httpSignal = TestSignal()
            val preSyncPatchStarted = CompletableDeferred<Unit>()
            val allowPreSyncPatchFinish = CompletableDeferred<Unit>()
            val postSyncPatchStarted = CompletableDeferred<Unit>()
            val allowPostSyncPatchFinish = CompletableDeferred<Unit>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val login = buildLogin(sim).copy(secureSessionId = UUID.randomUUID().toString())
            val secureId = UUID.fromString(login.secureSessionId)
            val session = ViewerSession(
                buildHttp(
                    includeAis = true,
                    calls = calls,
                    signal = httpSignal,
                    cofItemsProvider = {
                        listOf(
                            mapOf(
                                "item_id" to baseShirtLinkId,
                                "parent_id" to cofId,
                                "name" to "Base Shirt",
                                "type" to 24,
                                "inv_type" to 18,
                                "flags" to WearableType.SHIRT.code,
                                "desc" to "",
                                "linked_id" to shirtItemId,
                            ),
                            mapOf(
                                "item_id" to shirt2LinkId,
                                "parent_id" to cofId,
                                "name" to "Top Shirt",
                                "type" to 24,
                                "inv_type" to 18,
                                "flags" to WearableType.SHIRT.code,
                                "desc" to "",
                                "linked_id" to shirt2ItemId,
                            ),
                        )
                    },
                    extraFolderItemsProvider = { folderId ->
                        if (folderId == clothingFolderId) {
                            listOf(
                                mapOf(
                                    "item_id" to shirtItemId,
                                    "parent_id" to clothingFolderId,
                                    "name" to "Base Shirt",
                                    "type" to 5,
                                    "inv_type" to 18,
                                    "flags" to WearableType.SHIRT.code,
                                    "desc" to "",
                                    "asset_id" to shirtAssetId,
                                ),
                                mapOf(
                                    "item_id" to shirt2ItemId,
                                    "parent_id" to clothingFolderId,
                                    "name" to "Top Shirt",
                                    "type" to 5,
                                    "inv_type" to 18,
                                    "flags" to WearableType.SHIRT.code,
                                    "desc" to "",
                                    "asset_id" to shirt2AssetId,
                                ),
                            )
                        } else {
                            null
                        }
                    },
                    onAisPatch = { url, body ->
                        if (url.endsWith("/item/$baseShirtLinkId")) {
                            if (body?.contains("@400") == true) {
                                val _ = preSyncPatchStarted.complete(Unit)
                                allowPreSyncPatchFinish.await()
                            } else if (body?.contains("@401") == true) {
                                val _ = postSyncPatchStarted.complete(Unit)
                                allowPostSyncPatchFinish.await()
                            }
                        }
                    },
                ),
                scope,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(login)
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                sim.inject(
                    simAgentWearablesUpdate(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 1L,
                        wearables = listOf(
                            WornWearable(WearableType.SHAPE, shapeItemId, shapeAssetId),
                            WornWearable(WearableType.SKIN, skinItemId, skinAssetId),
                            WornWearable(WearableType.HAIR, hairItemId, hairAssetId),
                            WornWearable(WearableType.EYES, eyesItemId, eyesAssetId),
                            WornWearable(WearableType.SHIRT, shirtItemId, shirtAssetId, "Base Shirt"),
                            WornWearable(WearableType.SHIRT, shirt2ItemId, shirt2AssetId, "Top Shirt"),
                        ),
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "2 initial worn shirts") { worn ->
                    worn[WearableType.SHIRT]?.map { it.itemId } == listOf(shirtItemId, shirt2ItemId)
                }
                session.fetchInventoryFolder(cofId)
                session.fetchInventoryFolder(clothingFolderId)
                val _ = session.inventory.awaitState(what = "COF and clothing loaded") { inv ->
                    cofId in inv.loaded && clothingFolderId in inv.loaded
                }

                val copyResponder = scope.launch {
                    val createBody = sim.awaitPacket(Msg.CreateInventoryItem)
                    val created = parseCreateInventoryItem(createBody)
                    sim.inject(
                        encodeUpdateCreateInventoryItem(
                            agentId = sim.agent,
                            transactionId = created.transactionId,
                            callbackId = created.callbackId,
                            item = InventoryItem(
                                id = copiedShirt2ItemId,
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
                    val expectedAsset = UdpAssetUploader.deriveAssetId(txId, secureId)
                    sim.inject(
                        Outgoing(
                            Msg.AssetUploadComplete,
                            WireWriter().uuid(expectedAsset).u8(assetType).bool(true).toByteArray(),
                            true,
                        ),
                    )
                    val updBody = sim.awaitPacket(Msg.UpdateInventoryItem)
                    val upd = parseUpdateInventoryItem(updBody)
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
                                assetId = expectedAsset,
                                flags = upd.flags,
                                creatorId = sim.agent,
                                ownerId = sim.agent,
                                baseMask = InventoryItem.PERM_ALL,
                                ownerMask = InventoryItem.PERM_ALL,
                            ),
                        ),
                    )
                }

                val saveDeferred = scope.async {
                    session.saveWearableAsCopy(
                        wearableType = WearableType.SHIRT,
                        wearable = LLWearable.createDefault(WearableType.SHIRT, "Top Shirt"),
                        newName = "Top Shirt Copy",
                        itemId = shirt2ItemId,
                    )
                }

                // Pause inside syncWearableCofLinks and inject a concurrent reorder so saveWearableAsCopy
                // enters its post-sync syncWearableLayerOrder block for [copiedShirt2ItemId, shirtItemId].
                preSyncPatchStarted.await()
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
                            WornWearable(WearableType.SHIRT, shirt2ItemId, shirt2AssetId, "Top Shirt"),
                            WornWearable(WearableType.SHIRT, shirtItemId, shirtAssetId, "Base Shirt"),
                        ),
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "concurrent reorder during syncWearableCofLinks") { worn ->
                    worn[WearableType.SHIRT]?.map { it.itemId } == listOf(shirt2ItemId, shirtItemId)
                }
                val _ = allowPreSyncPatchFinish.complete(Unit)

                // Now paused inside saveWearableAsCopy's post-sync syncWearableLayerOrder while its guard token is held.
                // Deliver a reversed AgentWearablesUpdate ([shirtItemId, copiedShirt2ItemId]).
                postSyncPatchStarted.await()
                sim.inject(
                    simAgentWearablesUpdate(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 3L,
                        wearables = listOf(
                            WornWearable(WearableType.SHAPE, shapeItemId, shapeAssetId),
                            WornWearable(WearableType.SKIN, skinItemId, skinAssetId),
                            WornWearable(WearableType.HAIR, hairItemId, hairAssetId),
                            WornWearable(WearableType.EYES, eyesItemId, eyesAssetId),
                            WornWearable(WearableType.SHIRT, shirtItemId, shirtAssetId, "Base Shirt"),
                            WornWearable(WearableType.SHIRT, copiedShirt2ItemId, shirt2AssetId, "Top Shirt Copy"),
                        ),
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "raw reversed shirt order while saveWearableAsCopy guard held") { worn ->
                    worn[WearableType.SHIRT]?.map { it.itemId } == listOf(shirtItemId, copiedShirt2ItemId)
                }

                // Release the post-sync PATCH so saveWearableAsCopy drains its guard token.
                val _ = allowPostSyncPatchFinish.complete(Unit)
                val savedCopy = saveDeferred.await()
                copyResponder.join()
                assertEquals(copiedShirt2ItemId, savedCopy.itemId)

                // Without any additional AgentWearablesUpdate, COF reconciliation must restore [copiedShirt2ItemId, shirtItemId].
                assertEquals(
                    listOf(copiedShirt2ItemId, shirtItemId),
                    session.wornWearables.value[WearableType.SHIRT].orEmpty().map { it.itemId },
                )
            } finally {
                val _ = allowPreSyncPatchFinish.complete(Unit)
                val _ = allowPostSyncPatchFinish.complete(Unit)
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun overlappingGuardTokensSuppressReconcileUntilFinalTokenDrains(): Unit = runBlocking {
        FakeSim().use { sim ->
            val baseShirtLinkId = UUID.fromString("33333333-0000-4000-8000-000000000501")
            val basePantsLinkId = UUID.fromString("33333333-0000-4000-8000-000000000502")
            val shirt2ItemId = UUID.fromString("11111111-0000-4000-8000-000000000502")
            val shirt2AssetId = UUID.fromString("22222222-0000-4000-8000-000000000502")
            val pants1ItemId = UUID.fromString("11111111-0000-4000-8000-000000000503")
            val pants1AssetId = UUID.fromString("22222222-0000-4000-8000-000000000503")
            val pants2ItemId = UUID.fromString("11111111-0000-4000-8000-000000000504")
            val pants2AssetId = UUID.fromString("22222222-0000-4000-8000-000000000504")
            val calls = CopyOnWriteArrayList<HttpCall>()
            val httpSignal = TestSignal()
            val shirtPatchStarted = CompletableDeferred<Unit>()
            val allowShirtPatchFinish = CompletableDeferred<Unit>()
            val pantsPatchStarted = CompletableDeferred<Unit>()
            val allowPantsPatchFinish = CompletableDeferred<Unit>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(
                buildHttp(
                    includeAis = true,
                    calls = calls,
                    signal = httpSignal,
                    cofItemsProvider = {
                        listOf(
                            mapOf(
                                "item_id" to baseShirtLinkId,
                                "parent_id" to cofId,
                                "name" to "Base Shirt",
                                "type" to 24,
                                "inv_type" to 18,
                                "flags" to WearableType.SHIRT.code,
                                "desc" to "",
                                "linked_id" to shirtItemId,
                            ),
                            mapOf(
                                "item_id" to basePantsLinkId,
                                "parent_id" to cofId,
                                "name" to "Base Pants",
                                "type" to 24,
                                "inv_type" to 18,
                                "flags" to WearableType.PANTS.code,
                                "desc" to "",
                                "linked_id" to pants1ItemId,
                            ),
                        )
                    },
                    onAisPatch = { url, _ ->
                        when {
                            url.endsWith("/item/$baseShirtLinkId") -> {
                                val _ = shirtPatchStarted.complete(Unit)
                                allowShirtPatchFinish.await()
                            }

                            url.endsWith("/item/$basePantsLinkId") -> {
                                val _ = pantsPatchStarted.complete(Unit)
                                allowPantsPatchFinish.await()
                            }
                        }
                    },
                ),
                scope,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }

                sim.inject(
                    simAgentWearablesUpdate(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 1L,
                        wearables = listOf(
                            WornWearable(WearableType.SHAPE, shapeItemId, shapeAssetId),
                            WornWearable(WearableType.SKIN, skinItemId, skinAssetId),
                            WornWearable(WearableType.HAIR, hairItemId, hairAssetId),
                            WornWearable(WearableType.EYES, eyesItemId, eyesAssetId),
                            WornWearable(WearableType.SHIRT, shirtItemId, shirtAssetId, "Base Shirt"),
                            WornWearable(WearableType.PANTS, pants1ItemId, pants1AssetId, "Base Pants"),
                        ),
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "6 initial wearables") { it.size == 6 }
                session.fetchInventoryFolder(cofId)
                val _ = session.inventory.awaitState(what = "COF loaded with base shirt and pants") { inv ->
                    cofId in inv.loaded && inv.items[cofId].orEmpty().size == 2
                }

                val topShirt = InventoryItem(
                    id = shirt2ItemId,
                    parentId = clothingFolderId,
                    name = "Top Shirt",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = shirt2AssetId,
                    flags = WearableType.SHIRT.code,
                )
                val topPants = InventoryItem(
                    id = pants2ItemId,
                    parentId = clothingFolderId,
                    name = "Top Pants",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = pants2AssetId,
                    flags = WearableType.PANTS.code,
                )

                // Start mutation 1 (shirt stack) and wait until its guard token is held in-flight.
                assertTrue(session.wearItem(topShirt, replace = false))
                shirtPatchStarted.await()

                // Enqueue mutation 2 (pants stack) while mutation 1 is still active so two guard tokens overlap.
                assertTrue(session.wearItem(topPants, replace = false))

                // Deliver a reversed AgentWearablesUpdate for both slots while both guard tokens are held.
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
                            WornWearable(WearableType.SHIRT, shirt2ItemId, shirt2AssetId, "Top Shirt"),
                            WornWearable(WearableType.SHIRT, shirtItemId, shirtAssetId, "Base Shirt"),
                            WornWearable(WearableType.PANTS, pants2ItemId, pants2AssetId, "Top Pants"),
                            WornWearable(WearableType.PANTS, pants1ItemId, pants1AssetId, "Base Pants"),
                        ),
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "raw reversed shirt and pants while overlapping guards held") { worn ->
                    worn[WearableType.SHIRT]?.map { it.itemId } == listOf(shirt2ItemId, shirtItemId) &&
                        worn[WearableType.PANTS]?.map { it.itemId } == listOf(pants2ItemId, pants1ItemId)
                }

                // Release mutation 1's PATCH; mutation 1 finishes and releases token 1, then mutation 2 begins.
                val _ = allowShirtPatchFinish.complete(Unit)
                pantsPatchStarted.await()

                // Token 2 is still held, so COF reconciliation must remain suppressed even though shirt COF is normalized.
                assertEquals(
                    "Reconciliation must stay suppressed while overlapping guard token 2 is still held",
                    listOf(shirt2ItemId, shirtItemId),
                    session.wornWearables.value[WearableType.SHIRT].orEmpty().map { it.itemId },
                )

                // Release mutation 2's PATCH so the final guard token drains.
                val _ = allowPantsPatchFinish.complete(Unit)

                // Without any additional AgentWearablesUpdate, both slots must reconcile to COF order.
                val _ = session.wornWearables.awaitState(what = "both shirt and pants reconciled after final guard drains") { worn ->
                    worn[WearableType.SHIRT]?.map { it.itemId } == listOf(shirtItemId, shirt2ItemId) &&
                        worn[WearableType.PANTS]?.map { it.itemId } == listOf(pants1ItemId, pants2ItemId)
                }
            } finally {
                val _ = allowShirtPatchFinish.complete(Unit)
                val _ = allowPantsPatchFinish.complete(Unit)
                session.logout()
                scope.cancel()
            }
        }
    }
}
