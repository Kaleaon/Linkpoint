package app.linkpoint.core

import app.linkpoint.core.inventory.AisLinkRequest
import app.linkpoint.core.inventory.AisOperations
import app.linkpoint.core.inventory.InventoryRepository
import app.linkpoint.core.inventory.UdpInventoryDataSource
import app.linkpoint.core.inventory.UdpInventoryPacketSender
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.mock.ObjectPackets
import app.linkpoint.core.mock.ObjectSpec
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.OutfitActionResult
import app.linkpoint.core.model.SessionNoticeReason
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.HudLayout
import app.linkpoint.core.scene.HudPickPrim
import app.linkpoint.core.scene.HudPrimPlacement
import app.linkpoint.core.scene.LlMesh
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Ray3
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SculptInfo
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WorldPicker
import app.linkpoint.core.tools.GestureAsset
import app.linkpoint.core.tools.GestureEngine
import app.linkpoint.core.tools.GestureStep
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.Deflater
import kotlin.math.sqrt

private class LlsdBinBuilder {
    val out = ByteArrayOutputStream()
    fun raw(vararg b: Int) = apply { b.forEach { out.write(it) } }
    fun i32(v: Int) = apply { out.write(ByteBuffer.allocate(4).putInt(v).array()) }
    fun key(k: String) = apply {
        raw('k'.code).i32(k.length)
        out.write(k.toByteArray())
    }
    fun str(s: String) = apply {
        raw('s'.code).i32(s.length)
        out.write(s.toByteArray())
    }
    fun int(v: Int) = apply { raw('i'.code).i32(v) }
    fun real(v: Double) = apply {
        raw('r'.code)
        out.write(ByteBuffer.allocate(8).putDouble(v).array())
    }
    fun bin(b: ByteArray) = apply {
        raw('b'.code).i32(b.size)
        out.write(b)
    }
    fun map(n: Int) = raw('{'.code).i32(n)
    fun endMap() = raw('}'.code)
    fun arr(n: Int) = raw('['.code).i32(n)
    fun endArr() = raw(']'.code)
    fun bytes() = out.toByteArray()
}

private fun u16Bytes(vararg v: Int): ByteArray {
    val o = ByteArrayOutputStream()
    for (x in v) {
        o.write(x and 0xFF)
        o.write((x ushr 8) and 0xFF)
    }
    return o.toByteArray()
}

private fun deflateBytes(b: ByteArray): ByteArray {
    val d = Deflater()
    d.setInput(b)
    d.finish()
    val out = ByteArrayOutputStream()
    val buf = ByteArray(1024)
    while (!d.finished()) out.write(buf, 0, d.deflate(buf))
    d.end()
    return out.toByteArray()
}

class OutfitWearablesAndAttachmentTest {

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val cofId = UUID.fromString("00000000-0000-4000-8000-000000000046")
    private val myOutfitsId = UUID.fromString("00000000-0000-4000-8000-000000000048")
    private val casualOutfitId = UUID.fromString("00000000-0000-4000-8000-000000000050")
    private val clothingFolderId = UUID.fromString("00000000-0000-4000-8000-000000000051")

    private val shapeTargetId = UUID.fromString("10000000-0000-4000-8000-000000000010")
    private val shapeAssetId = UUID.fromString("20000000-0000-4000-8000-000000000010")
    private val skinTargetId = UUID.fromString("10000000-0000-4000-8000-000000000011")
    private val skinAssetId = UUID.fromString("20000000-0000-4000-8000-000000000011")
    private val tattooTargetId = UUID.fromString("10000000-0000-4000-8000-000000000012")
    private val tattooAssetId = UUID.fromString("20000000-0000-4000-8000-000000000012")
    private val oldHudTargetId = UUID.fromString("10000000-0000-4000-8000-000000000013")
    private val newRingTargetId = UUID.fromString("10000000-0000-4000-8000-000000000014")
    private val cofTattooLinkId = UUID.fromString("30000000-0000-4000-8000-000000000012")
    private val cofOldHudLinkId = UUID.fromString("30000000-0000-4000-8000-000000000013")
    private val cofShapeLinkId = UUID.fromString("30000000-0000-4000-8000-000000000010")
    private val cofRingLinkId = UUID.fromString("30000000-0000-4000-8000-000000000014")
    private val cofBaseOutfitLinkId = UUID.fromString("30000000-0000-4000-8000-000000000050")
    private val outfitTattooLinkId = UUID.fromString("30000000-0000-4000-8000-000000000022")
    private val outfitRingLinkId = UUID.fromString("30000000-0000-4000-8000-000000000024")

    private suspend fun syncEmptyInitialWearables(sim: FakeSim, session: ViewerSession) {
        val _ = sim.awaitPacket(Msg.AgentWearablesRequest)
        val w = WireWriter().uuid(sim.agent).uuid(UUID.randomUUID()).u32(1L).u8(0)
        sim.inject(Outgoing(Msg.AgentWearablesUpdate, w.toByteArray(), true))
        val _ = session.wearablesSynced.awaitState(what = "wearables synced") { it }
    }

    private fun skeletonFolders() = listOf(
        InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1),
        InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
        InventoryFolder(myOutfitsId, rootId, "My Outfits", 48, 1),
        InventoryFolder(casualOutfitId, myOutfitsId, "Casual Outfit", -1, 1),
        InventoryFolder(clothingFolderId, rootId, "Clothing", 5, 1),
    )

    private fun testHttp(sim: FakeSim): Http = object : Http {
        private var cofFetchCount = 0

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
                val items = when (folderId) {
                    cofId -> {
                        cofFetchCount++
                        if (cofFetchCount == 1) {
                            listOf(
                                mapOf(
                                    "item_id" to cofShapeLinkId,
                                    "parent_id" to cofId,
                                    "name" to "Classic Shape",
                                    "type" to 24,
                                    "inv_type" to 18,
                                    "flags" to 0,
                                    "asset_id" to shapeTargetId,
                                ),
                                mapOf(
                                    "item_id" to cofOldHudLinkId,
                                    "parent_id" to cofId,
                                    "name" to "Old AO HUD",
                                    "type" to 24,
                                    "inv_type" to 6,
                                    "flags" to 0,
                                    "asset_id" to oldHudTargetId,
                                ),
                                mapOf(
                                    "item_id" to cofTattooLinkId,
                                    "parent_id" to cofId,
                                    "name" to "BoM Tattoo",
                                    "type" to 24,
                                    "inv_type" to 18,
                                    "flags" to 14,
                                    "asset_id" to tattooTargetId,
                                ),
                            )
                        } else {
                            val baseLink = if (cofFetchCount >= 3) {
                                sim.awaitState(what = "base outfit link in COF") { f ->
                                    f.packets
                                        .filter { it.first == Msg.LinkInventoryItem }
                                        .mapNotNull { (_, payload) ->
                                            val r = WireReader(payload)
                                            r.uuid()
                                            r.uuid()
                                            r.u32()
                                            val targetFolder = r.uuid()
                                            r.uuid()
                                            val oldItem = r.uuid()
                                            val aType = r.s8()
                                            r.s8()
                                            val linkName = r.str1()
                                            if (targetFolder == cofId && aType == 25 && oldItem != casualOutfitId) {
                                                oldItem to linkName
                                            } else {
                                                null
                                            }
                                        }
                                        .lastOrNull()
                                }
                            } else {
                                null
                            }
                            listOf(
                                mapOf(
                                    "item_id" to cofShapeLinkId,
                                    "parent_id" to cofId,
                                    "name" to "Classic Shape",
                                    "type" to 24,
                                    "inv_type" to 18,
                                    "flags" to 0,
                                    "asset_id" to shapeTargetId,
                                ),
                                mapOf(
                                    "item_id" to cofTattooLinkId,
                                    "parent_id" to cofId,
                                    "name" to "BoM Tattoo",
                                    "type" to 24,
                                    "inv_type" to 18,
                                    "flags" to 14,
                                    "asset_id" to tattooTargetId,
                                ),
                                mapOf(
                                    "item_id" to cofRingLinkId,
                                    "parent_id" to cofId,
                                    "name" to "Gold Ring",
                                    "type" to 24,
                                    "inv_type" to 6,
                                    "flags" to 0,
                                    "asset_id" to newRingTargetId,
                                ),
                                mapOf(
                                    "item_id" to if (baseLink == null) cofBaseOutfitLinkId else UUID.randomUUID(),
                                    "parent_id" to cofId,
                                    "name" to (baseLink?.second ?: "Casual Outfit"),
                                    "type" to 25,
                                    "inv_type" to 8,
                                    "flags" to 0,
                                    "asset_id" to (baseLink?.first ?: casualOutfitId),
                                ),
                            )
                        }
                    }

                    casualOutfitId -> listOf(
                        mapOf(
                            "item_id" to outfitTattooLinkId,
                            "parent_id" to casualOutfitId,
                            "name" to "BoM Tattoo",
                            "type" to 24,
                            "inv_type" to 18,
                            "flags" to 14,
                            "asset_id" to tattooTargetId,
                        ),
                        mapOf(
                            "item_id" to outfitRingLinkId,
                            "parent_id" to casualOutfitId,
                            "name" to "Gold Ring",
                            "type" to 24,
                            "inv_type" to 6,
                            "flags" to 0,
                            "asset_id" to newRingTargetId,
                        ),
                    )

                    else -> emptyList()
                }
                val categories = skeletonFolders()
                    .filter { it.parentId == folderId }
                    .map {
                        mapOf(
                            "category_id" to it.id,
                            "parent_id" to folderId,
                            "name" to it.name,
                            "type_default" to it.typeDefault,
                            "version" to 1,
                        )
                    }
                val resp = mapOf(
                    "folders" to listOf(
                        mapOf(
                            "folder_id" to folderId,
                            "owner_id" to UUID(0, 1),
                            "version" to 1,
                            "descendents" to categories.size + items.size,
                            "categories" to categories,
                            "items" to items,
                        ),
                    ),
                )
                HttpResponse(200, Llsd.toXml(resp).toByteArray())
            }

            else -> HttpResponse(404, ByteArray(0))
        }
    }

    private fun buildLogin(sim: FakeSim) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 99,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "http://sim.test/seed",
        firstName = "Test",
        lastName = "Resident",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = rootId.toString(),
        inventorySkeleton = skeletonFolders(),
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun buildAgentWearablesUpdatePacket(
        agentId: UUID,
        sessionId: UUID,
        serialNum: Long,
        wearables: List<Triple<UUID, UUID, Int>>,
    ): Outgoing {
        val w = WireWriter()
        w.uuid(agentId).uuid(sessionId).u32(serialNum)
        w.u8(wearables.size)
        for ((itemId, assetId, wearableType) in wearables) {
            w.uuid(itemId).uuid(assetId).u8(wearableType)
        }
        return Outgoing(Msg.AgentWearablesUpdate, w.toByteArray(), reliable = true)
    }

    /**
     * Deliver the simulator's initial `AgentWearablesUpdate` (shape only) and wait until it is
     * applied. `ViewerSession.wearItem` refuses to run before this sync (it would transmit
     * `AgentIsNowWearing` without knowing the mandatory body parts), and FakeSim does not
     * answer `AgentWearablesRequest`, so tests that wear items must seed it.
     */
    private suspend fun syncInitialWearables(sim: FakeSim, session: ViewerSession) {
        sim.inject(
            buildAgentWearablesUpdatePacket(
                agentId = sim.agent,
                sessionId = UUID.randomUUID(),
                serialNum = 1L,
                wearables = listOf(Triple(shapeTargetId, shapeAssetId, WearableType.SHAPE.code)),
            ),
        )
        val _ = session.wornWearables.awaitState(what = "SHAPE worn") { WearableType.SHAPE in it }
    }

    private fun decodeAgentIsNowWearing(body: ByteArray): List<Pair<UUID, Int>> {
        val r = WireReader(body)
        r.uuid() // agentId
        r.uuid() // sessionId
        val count = r.u8()
        return List(count) { r.uuid() to r.u8() }
    }

    private fun decodeAgentWearablesUpdate(body: ByteArray): List<Triple<UUID, UUID, Int>> {
        val r = WireReader(body)
        r.uuid() // agentId
        r.uuid() // sessionId
        r.u32() // serialNum
        val count = r.u8()
        return List(count) { Triple(r.uuid(), r.uuid(), r.u8()) }
    }

    private fun decodeRezAttachment(body: ByteArray): Pair<UUID, Int> {
        val r = WireReader(body)
        r.uuid() // agentId
        r.uuid() // sessionId
        val itemId = r.uuid()
        r.uuid() // ownerId
        val attachPt = r.u8()
        return itemId to attachPt
    }

    @Test
    fun agentWearablesUpdatePopulatesSessionAndWearOutfitHandlesLinksCorrectly(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(testHttp(sim), scope)
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { "FetchInventoryDescendents2" in it }
                session.fetchInventoryFolder(cofId)

                // Simulator sends initial AgentWearablesUpdate with Shape(0), Skin(1), Undershirt(10)
                val undershirtId = UUID.fromString("10000000-0000-4000-8000-000000000019")
                val undershirtAssetId = UUID.fromString("20000000-0000-4000-8000-000000000019")
                sim.inject(
                    buildAgentWearablesUpdatePacket(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 4L,
                        wearables = listOf(
                            Triple(shapeTargetId, shapeAssetId, WearableType.SHAPE.code),
                            Triple(skinTargetId, skinAssetId, WearableType.SKIN.code),
                            Triple(undershirtId, undershirtAssetId, WearableType.UNDERSHIRT.code),
                        ),
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "SKIN worn") { WearableType.SKIN in it }
                assertEquals(3, session.wornWearables.value.size)

                // Wear Casual Outfit (replace = true) containing AT_LINKs to Tattoo (14) + Object Ring.
                val applied = session.wearOutfitFolder(casualOutfitId, replace = true)
                assertTrue(applied)

                // Existing COF attachment link must detach via unwrapped target UUID (never the link's own ID),
                // and NO DetachAttachmentIntoInv may be sent for COF wearables!
                val detachedIds = sim.awaitState(what = "DetachAttachmentIntoInv") { f ->
                    f.packets.filter { it.first == Msg.DetachAttachmentIntoInv }
                        .takeIf { it.isNotEmpty() }
                        ?.map { WireReader(it.second).also { r -> r.uuid() }.uuid() }
                }
                assertEquals(listOf(oldHudTargetId), detachedIds)

                // Outfit attachment link must attach via RezMultipleAttachmentsFromInv with unwrapped target UUID and 0x80 addToPoint bit.
                val rezzedAttachments = sim.awaitState(what = "RezMultipleAttachmentsFromInv") { f ->
                    f.packets.filter { it.first == Msg.RezMultipleAttachmentsFromInv }
                        .takeIf { it.isNotEmpty() }
                        ?.flatMap { (_, body) ->
                            val r = WireReader(body)
                            r.uuid()
                            r.uuid() // AgentID, SessionID
                            r.uuid() // CompoundMsgID
                            r.u8() // TotalObjects
                            r.bool() // FirstDetachAll
                            val count = r.u8()
                            List(count) {
                                val itemId = r.uuid()
                                r.uuid() // OwnerID
                                val pt = r.u8()
                                r.u32()
                                r.u32()
                                r.u32()
                                r.u32()
                                r.str1()
                                r.str1()
                                itemId to pt
                            }
                        }
                }
                assertEquals(listOf(newRingTargetId to 0x80), rezzedAttachments)

                // Wearables must travel via AgentIsNowWearing across all wearable slots, preserving mandatory bodyparts (Shape, Skin),
                // clearing replaced non-bodypart clothing (Undershirt -> NULL_UUID), and wearing Tattoo (14).
                val wearingPayload = sim.awaitState(what = "AgentIsNowWearing") { f ->
                    f.packets.lastOrNull { it.first == Msg.AgentIsNowWearing }
                        ?.let { decodeAgentIsNowWearing(it.second) }
                }
                val wearingMap = wearingPayload.associate { (id, code) -> code to id }
                assertEquals(WearableType.entries.size, wearingMap.size)
                assertEquals(shapeTargetId, wearingMap[WearableType.SHAPE.code])
                assertEquals(skinTargetId, wearingMap[WearableType.SKIN.code])
                assertEquals(tattooTargetId, wearingMap[WearableType.TATTOO.code])
                assertEquals(Messages.NULL_UUID, wearingMap[WearableType.UNDERSHIRT.code])
                assertEquals(
                    mapOf(
                        WearableType.SHAPE.code to shapeTargetId,
                        WearableType.SKIN.code to skinTargetId,
                        WearableType.TATTOO.code to tattooTargetId,
                    ),
                    wearingMap.filterValues { it != Messages.NULL_UUID },
                )
                assertFalse(sim.packets.any { it.first == Msg.AgentWearablesUpdate })

                // Taking off a linked bodypart must be blocked cleanly; taking off linked Tattoo routes via AgentIsNowWearing.
                val cofItems = session.inventory.value.items[cofId]!!
                val cofShapeLink = cofItems.first { it.id == cofShapeLinkId }
                val cofTattooLink = cofItems.first { it.id == cofTattooLinkId }
                assertTrue(session.isBodyPartItem(cofShapeLink, session.inventory.value))
                assertFalse(session.takeOffOrDetachItem(cofShapeLink))

                val countBeforeTakeOff = sim.packets.count { it.first == Msg.AgentIsNowWearing }
                assertTrue(session.takeOffOrDetachItem(cofTattooLink))
                val afterTakeOff = sim.awaitState(what = "AgentIsNowWearing after takeOff") { f ->
                    f.packets.filter { it.first == Msg.AgentIsNowWearing }
                        .takeIf { it.size > countBeforeTakeOff }
                        ?.last()
                        ?.let { decodeAgentIsNowWearing(it.second) }
                }
                val afterTakeOffMap = afterTakeOff.associate { (id, code) -> code to id }
                assertEquals(WearableType.entries.size, afterTakeOffMap.size)
                assertEquals(shapeTargetId, afterTakeOffMap[WearableType.SHAPE.code])
                assertEquals(skinTargetId, afterTakeOffMap[WearableType.SKIN.code])
                assertEquals(Messages.NULL_UUID, afterTakeOffMap[WearableType.TATTOO.code])
                assertEquals(
                    setOf(WearableType.SHAPE.code, WearableType.SKIN.code),
                    afterTakeOff.filter { it.first != Messages.NULL_UUID }.map { it.second }.toSet(),
                )

                // Saving current outfit creates an FT_OUTFIT (47) folder, unwraps AT_LINKs so new
                // LinkInventoryItem never creates link-to-link chains, and updates the COF AT_LINK_FOLDER link.
                val linkCountBeforeSave = sim.packets.count { it.first == Msg.LinkInventoryItem }
                val savedId = session.saveCurrentOutfitAs("Clean Saved Outfit")
                assertNotNull(savedId)
                assertEquals(47, session.inventory.value.folders[savedId]?.typeDefault)
                val createdLinks = sim.awaitState(what = "4 LinkInventoryItem packets") { f ->
                    f.packets.filter { it.first == Msg.LinkInventoryItem }
                        .drop(linkCountBeforeSave)
                        .takeIf { it.size >= 4 }
                        ?.map {
                            val r = WireReader(it.second)
                            r.uuid()
                            r.uuid()
                            r.u32()
                            val folderId = r.uuid()
                            r.uuid()
                            val oldItemId = r.uuid()
                            val assetType = r.s8()
                            Triple(folderId, oldItemId, assetType)
                        }
                }
                val outfitItemTargets = createdLinks.filter { it.first == savedId }.map { it.second }
                assertTrue("Save outfit must link target IDs rather than COF link IDs", shapeTargetId in outfitItemTargets)
                assertFalse("COF link ID must be unwrapped before linking", cofShapeLinkId in outfitItemTargets)
                assertEquals(
                    "Save outfit must not emit duplicate item links",
                    outfitItemTargets.toSet().size,
                    outfitItemTargets.size,
                )
                assertTrue(
                    "Save outfit must link the new outfit folder into COF as AT_LINK_FOLDER (25)",
                    Triple(cofId, savedId!!, 25) in createdLinks,
                )
                val cofFolderLinks = session.inventory.value.items[cofId].orEmpty().filter { it.assetType == 25 }
                assertEquals(1, cofFolderLinks.size)
                assertEquals(savedId, cofFolderLinks.single().assetId)
                assertEquals("Clean Saved Outfit", cofFolderLinks.single().name)
            } finally {
                scope.cancel()
            }
        }
    }

    private fun decodeRemoveInventoryItem(body: ByteArray): List<UUID> {
        val r = WireReader(body)
        r.uuid() // agentId
        r.uuid() // sessionId
        val count = r.u8()
        return List(count) { r.uuid() }
    }

    @Test
    fun udpLinkCreationRefreshesCofAndTakeOffDeletesServerLinkIdNotOriginalItem(): Unit = runBlocking {
        val jacketTargetId = UUID.fromString("10000000-0000-4000-8000-000000000055")
        val jacketAssetId = UUID.fromString("20000000-0000-4000-8000-000000000055")
        val serverJacketLinkId = UUID.fromString("30000000-0000-4000-8000-000000000055")
        var cofFetchCount = 0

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
                    val items = when (folderId) {
                        cofId -> {
                            cofFetchCount++
                            if (cofFetchCount == 1) {
                                listOf(
                                    mapOf(
                                        "item_id" to cofShapeLinkId,
                                        "parent_id" to cofId,
                                        "name" to "Classic Shape",
                                        "type" to 24,
                                        "inv_type" to 18,
                                        "flags" to 0,
                                        "asset_id" to shapeTargetId,
                                    ),
                                )
                            } else {
                                listOf(
                                    mapOf(
                                        "item_id" to cofShapeLinkId,
                                        "parent_id" to cofId,
                                        "name" to "Classic Shape",
                                        "type" to 24,
                                        "inv_type" to 18,
                                        "flags" to 0,
                                        "asset_id" to shapeTargetId,
                                    ),
                                    mapOf(
                                        "item_id" to serverJacketLinkId,
                                        "parent_id" to cofId,
                                        "name" to "Denim Jacket",
                                        "type" to 24,
                                        "inv_type" to 18,
                                        "flags" to WearableType.JACKET.code,
                                        "asset_id" to jacketTargetId,
                                    ),
                                )
                            }
                        }

                        clothingFolderId -> listOf(
                            mapOf(
                                "item_id" to jacketTargetId,
                                "parent_id" to clothingFolderId,
                                "name" to "Denim Jacket",
                                "type" to 5,
                                "inv_type" to 18,
                                "flags" to WearableType.JACKET.code,
                                "asset_id" to jacketAssetId,
                            ),
                        )

                        else -> emptyList()
                    }
                    val resp = mapOf(
                        "folders" to listOf(
                            mapOf(
                                "folder_id" to folderId,
                                "owner_id" to UUID(0, 1),
                                "version" to cofFetchCount.coerceAtLeast(1),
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

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(http, scope)
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { "FetchInventoryDescendents2" in it }
                syncEmptyInitialWearables(sim, session)
                session.fetchInventoryFolder(cofId)
                session.fetchInventoryFolder(clothingFolderId)
                assertEquals(1, cofFetchCount)
                syncInitialWearables(sim, session)

                val jacket = session.inventory.value.items[clothingFolderId]!!.single()
                assertTrue(session.wearItem(jacket))

                // UDP link creation learns a distinct server-assigned link ID (via UpdateCreateInventoryItem or COF refresh) and never stores jacketTargetId.
                val jacketCofEntry = session.inventory.awaitStateValue(what = "jacket COF link entry") { inv ->
                    inv.items[cofId]
                        ?.firstOrNull { it.isLink && it.assetId == jacketTargetId && it.id != jacketTargetId }
                }
                assertFalse(
                    "COF must never store the original item UUID as a link ID",
                    session.inventory.value.items[cofId].orEmpty().any { it.id == jacketTargetId },
                )

                assertTrue(session.takeOffWearable(WearableType.JACKET))
                val removedIds = sim.awaitState(what = "RemoveInventoryItem") { f ->
                    f.packets
                        .filter { it.first == Msg.RemoveInventoryItem }
                        .takeIf { it.isNotEmpty() }
                        ?.flatMap { decodeRemoveInventoryItem(it.second) }
                }
                assertEquals(listOf(jacketCofEntry.id), removedIds)
                assertFalse(
                    "Taking off a wearable must never delete the original inventory item",
                    jacketTargetId in removedIds,
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun failedCofRefreshAndNonLinkEntriesNeverSendRemoveInventoryItemForOriginalItem(): Unit = runBlocking {
        val jacketTargetId = UUID.fromString("10000000-0000-4000-8000-000000000066")
        val jacketAssetId = UUID.fromString("20000000-0000-4000-8000-000000000066")
        val realHudTargetId = UUID.fromString("10000000-0000-4000-8000-000000000067")
        val bogusSelfLinkTargetId = UUID.fromString("10000000-0000-4000-8000-000000000068")
        var failCofRefresh = false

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
                    if (folderId == cofId && failCofRefresh) {
                        HttpResponse(500, ByteArray(0))
                    } else {
                        val items = when (folderId) {
                            cofId -> listOf(
                                // Non-link item mistakenly present in COF
                                mapOf(
                                    "item_id" to realHudTargetId,
                                    "parent_id" to cofId,
                                    "name" to "Original HUD Object",
                                    "type" to 6,
                                    "inv_type" to 6,
                                    "flags" to 0,
                                    "asset_id" to UUID.fromString("20000000-0000-4000-8000-000000000067"),
                                ),
                                // Bogus self-referencing link where id == assetId
                                mapOf(
                                    "item_id" to bogusSelfLinkTargetId,
                                    "parent_id" to cofId,
                                    "name" to "Bogus Self Link",
                                    "type" to 24,
                                    "inv_type" to 6,
                                    "flags" to 0,
                                    "asset_id" to bogusSelfLinkTargetId,
                                ),
                                // Valid link entry that IS safe to delete
                                mapOf(
                                    "item_id" to cofOldHudLinkId,
                                    "parent_id" to cofId,
                                    "name" to "Valid HUD Link",
                                    "type" to 24,
                                    "inv_type" to 6,
                                    "flags" to 0,
                                    "asset_id" to oldHudTargetId,
                                ),
                            )

                            clothingFolderId -> listOf(
                                mapOf(
                                    "item_id" to jacketTargetId,
                                    "parent_id" to clothingFolderId,
                                    "name" to "Leather Jacket",
                                    "type" to 5,
                                    "inv_type" to 18,
                                    "flags" to WearableType.JACKET.code,
                                    "asset_id" to jacketAssetId,
                                ),
                            )

                            else -> emptyList()
                        }
                        val resp = mapOf(
                            "folders" to listOf(
                                mapOf(
                                    "folder_id" to folderId,
                                    "owner_id" to UUID(0, 1),
                                    "version" to 1,
                                    "descendents" to items.size,
                                    "categories" to emptyList<Any>(),
                                    "items" to items,
                                ),
                            ),
                        )
                        HttpResponse(200, Llsd.toXml(resp).toByteArray())
                    }
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(http, scope)
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { "FetchInventoryDescendents2" in it }
                syncEmptyInitialWearables(sim, session)
                session.fetchInventoryFolder(cofId)
                session.fetchInventoryFolder(clothingFolderId)

                syncInitialWearables(sim, session)

                // Wear jacket while COF refresh fails: no fake targetId link is stored, so takeOff deletes nothing.
                failCofRefresh = true
                val jacket = session.inventory.value.items[clothingFolderId]!!.single()
                assertTrue(session.wearItem(jacket))
                val _ = sim.awaitPacket(Msg.LinkInventoryItem)
                delay(150)
                assertFalse(
                    "Failed COF refresh must not fabricate a COF entry using targetId",
                    session.inventory.value.items[cofId].orEmpty().any { it.id == jacketTargetId },
                )

                val expectedJacketLinkId = session.inventory.value.items[cofId]
                    .orEmpty()
                    .firstOrNull { it.isLink && it.assetId == jacketTargetId && it.id != jacketTargetId }
                    ?.id
                assertTrue(session.takeOffWearable(WearableType.JACKET))
                assertTrue(session.detachInventoryItem(realHudTargetId))
                assertTrue(session.detachInventoryItem(bogusSelfLinkTargetId))
                assertTrue(session.detachInventoryItem(oldHudTargetId))

                val _ = sim.awaitState(what = "RemoveInventoryItem for cofOldHudLinkId") { f ->
                    f.packets
                        .filter { it.first == Msg.RemoveInventoryItem }
                        .flatMap { decodeRemoveInventoryItem(it.second) }
                        .takeIf { cofOldHudLinkId in it }
                }
                delay(150)
                val allRemovedIds = sim.packets
                    .filter { it.first == Msg.RemoveInventoryItem }
                    .flatMap { decodeRemoveInventoryItem(it.second) }

                val expectedRemovedIds = listOfNotNull(expectedJacketLinkId, cofOldHudLinkId)
                assertEquals(expectedRemovedIds, allRemovedIds)
                assertFalse(jacketTargetId in allRemovedIds)
                assertFalse(realHudTargetId in allRemovedIds)
                assertFalse(bogusSelfLinkTargetId in allRemovedIds)
                assertFalse(oldHudTargetId in allRemovedIds)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun wearOutfitFolderPreservesStackedUniversalAndTattooLayersAndSavesAllLinksWithoutDuplicates(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(testHttp(sim), scope)
            try {
                val bomOutfitId = UUID.randomUUID()
                val clothingFolderId = UUID.randomUUID()

                val shapeId = UUID.randomUUID()
                val shapeAssetId = UUID.randomUUID()
                val tattoo1Id = UUID.randomUUID()
                val tattoo2Id = UUID.randomUUID()
                val universal1Id = UUID.randomUUID()
                val universal2Id = UUID.randomUUID()
                val tattoo1LinkId = UUID.randomUUID()
                val tattoo2LinkId = UUID.randomUUID()
                val universal1LinkId = UUID.randomUUID()
                val universal2LinkId = UUID.randomUUID()

                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { "FetchInventoryDescendents2" in it }

                val folders = mapOf(
                    rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                    cofId to InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
                    myOutfitsId to InventoryFolder(myOutfitsId, rootId, "My Outfits", 48, 1),
                    bomOutfitId to InventoryFolder(bomOutfitId, myOutfitsId, "BoM Layered Outfit", 47, 1),
                    clothingFolderId to InventoryFolder(clothingFolderId, rootId, "Clothing", 5, 1),
                )
                val items = mapOf(
                    clothingFolderId to listOf(
                        InventoryItem(shapeId, clothingFolderId, "Base Shape", 13, 18, "", shapeAssetId, flags = WearableType.SHAPE.code),
                        InventoryItem(tattoo1Id, clothingFolderId, "Body Tattoo", 5, 18, "", UUID.randomUUID(), flags = WearableType.TATTOO.code),
                        InventoryItem(tattoo2Id, clothingFolderId, "Face Tattoo", 5, 18, "", UUID.randomUUID(), flags = WearableType.TATTOO.code),
                        InventoryItem(universal1Id, clothingFolderId, "Head Universal", 5, 18, "", UUID.randomUUID(), flags = WearableType.UNIVERSAL.code),
                        InventoryItem(universal2Id, clothingFolderId, "Body Universal", 5, 18, "", UUID.randomUUID(), flags = WearableType.UNIVERSAL.code),
                    ),
                    bomOutfitId to listOf(
                        InventoryItem(tattoo1LinkId, bomOutfitId, "Body Tattoo", 24, 18, "", tattoo1Id, flags = WearableType.TATTOO.code),
                        InventoryItem(tattoo2LinkId, bomOutfitId, "Face Tattoo", 24, 18, "", tattoo2Id, flags = WearableType.TATTOO.code),
                        InventoryItem(universal1LinkId, bomOutfitId, "Head Universal", 24, 18, "", universal1Id, flags = WearableType.UNIVERSAL.code),
                        InventoryItem(universal2LinkId, bomOutfitId, "Body Universal", 24, 18, "", universal2Id, flags = WearableType.UNIVERSAL.code),
                    ),
                    cofId to listOf(
                        InventoryItem(UUID.randomUUID(), cofId, "Base Shape", 24, 18, "", shapeId, flags = WearableType.SHAPE.code),
                    ),
                )
                val invField = ViewerSession::class.java.getDeclaredField("_inventory")
                invField.isAccessible = true
                @Suppress("UNCHECKED_CAST")
                val invFlow = invField.get(session) as kotlinx.coroutines.flow.MutableStateFlow<InventoryState>
                invFlow.value = InventoryState(
                    rootId = rootId,
                    folders = folders,
                    items = items,
                    loaded = folders.keys,
                )

                sim.inject(
                    buildAgentWearablesUpdatePacket(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 1L,
                        wearables = listOf(Triple(shapeId, shapeAssetId, WearableType.SHAPE.code)),
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "SHAPE worn") { WearableType.SHAPE in it }

                assertTrue(session.wearOutfitFolder(bomOutfitId, replace = true))

                val worn = session.wornWearables.value
                assertEquals(listOf(shapeId), worn[WearableType.SHAPE]?.map { it.itemId })
                assertEquals(listOf(tattoo1Id, tattoo2Id), worn[WearableType.TATTOO]?.map { it.itemId })
                assertEquals(listOf(universal1Id, universal2Id), worn[WearableType.UNIVERSAL]?.map { it.itemId })

                val wearingPayload = sim.awaitState(what = "AgentIsNowWearing") { f ->
                    f.packets.lastOrNull { it.first == Msg.AgentIsNowWearing }
                        ?.let { decodeAgentIsNowWearing(it.second) }
                }
                assertEquals(
                    listOf(
                        shapeId to WearableType.SHAPE.code,
                        tattoo1Id to WearableType.TATTOO.code,
                        tattoo2Id to WearableType.TATTOO.code,
                        universal1Id to WearableType.UNIVERSAL.code,
                        universal2Id to WearableType.UNIVERSAL.code,
                    ),
                    wearingPayload.filter { it.first != Messages.NULL_UUID },
                )

                // All stacked BoM links are preserved in COF and recognized as wearables (never attachments).
                val invNow = session.inventory.value
                val cofItems = invNow.items[cofId].orEmpty()
                val cofTargetIds = cofItems.filter { it.assetType == ViewerSession.AT_LINK }.mapNotNull { it.assetId }.toSet()
                assertTrue(tattoo1Id in cofTargetIds)
                assertTrue(tattoo2Id in cofTargetIds)
                assertTrue(universal1Id in cofTargetIds)
                assertTrue(universal2Id in cofTargetIds)
                for (cofEntry in cofItems.filter { it.assetType == ViewerSession.AT_LINK }) {
                    assertTrue("COF AT_LINK wearable must be recognized by isWearableItem", session.isWearableItem(cofEntry, invNow))
                }

                // saveCurrentOutfitAs links every stacked layer once without duplicates.
                val linkCountBeforeSave = sim.packets.count { it.first == Msg.LinkInventoryItem }
                val savedId = session.saveCurrentOutfitAs("Saved BoM Stack")
                assertNotNull(savedId)
                val savedTargets = sim.awaitState(what = "5 saved LinkInventoryItem targets") { f ->
                    f.packets.filter { it.first == Msg.LinkInventoryItem }
                        .drop(linkCountBeforeSave)
                        .mapNotNull {
                            val r = WireReader(it.second)
                            r.uuid()
                            r.uuid()
                            r.u32()
                            val folderId = r.uuid()
                            r.uuid()
                            val targetId = r.uuid()
                            if (folderId == savedId) targetId else null
                        }
                        .takeIf { it.size >= 5 }
                }
                assertEquals(5, savedTargets.size)
                assertEquals(setOf(shapeId, tattoo1Id, tattoo2Id, universal1Id, universal2Id), savedTargets.toSet())
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun meshDecoderDropsOnlyCorruptTriangleAndNormalizesNormalsAndRetainsBrokenAltInverseBind() {
        // Two triangles: triangle 0 is corrupt (references vertex 99), triangle 1 is valid (0, 1, 2).
        // PositionDomain spans [-1, 1]; Normal is encoded unnormalized (0.2, 0.2, 0.8) -> must normalize to unit length.
        val posBytes = u16Bytes(
            0, 0, 0,
            65535, 0, 0,
            0, 65535, 0,
        )
        // Normal center 32768 => 0. Put (0.2, 0.2, 0.8) mapped as (0.5 + 0.1) * 65535 etc.
        val n0 = 32768 + 6553
        val nz = 32768 + 26214
        val normBytes = u16Bytes(n0, n0, nz, n0, n0, nz, n0, n0, nz)
        val sub = LlsdBinBuilder().arr(1).map(5)
            .key("Position").bin(posBytes)
            .key("Normal").bin(normBytes)
            .key("TexCoord0").bin(u16Bytes(0, 0, 65535, 0, 0, 65535))
            .key("TriangleList").bin(u16Bytes(0, 99, 2, 0, 1, 2))
            .key("PositionDomain").map(2)
            .key("Min").arr(3).real(-1.0).real(-1.0).real(-1.0).endArr()
            .key("Max").arr(3).real(1.0).real(1.0).real(1.0).endArr()
            .endMap().endMap().endArr().bytes()
        val lodBlock = deflateBytes(sub)

        fun LlsdBinBuilder.mat16(): LlsdBinBuilder {
            val m = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)
            arr(16)
            for (v in m) real(v.toDouble())
            endArr()
            return this
        }
        // Malformed alt_inverse_bind_matrix (only 3 elements instead of 16) should NOT discard the MeshSkin!
        val skinLlsd = LlsdBinBuilder().map(4)
            .key("joint_names").arr(1).str("mPelvis").endArr()
            .key("bind_shape_matrix").mat16()
            .key("inverse_bind_matrix").arr(1).mat16().endArr()
            .key("alt_inverse_bind_matrix").arr(1).arr(3).real(1.0).real(2.0).real(3.0).endArr().endArr()
            .endMap().bytes()
        val skinBlock = deflateBytes(skinLlsd)

        val header = LlsdBinBuilder().map(2)
            .key("high_lod").map(2).key("offset").int(0).key("size").int(lodBlock.size).endMap()
            .key("skin").map(2).key("offset").int(lodBlock.size).key("size").int(skinBlock.size).endMap()
            .endMap().bytes()

        val decoded = LlMesh.decode(header + lodBlock + skinBlock)
        assertNotNull("Malformed optional alt_inverse_bind_matrix must preserve core MeshSkin", decoded.skin)
        assertNull(decoded.skin?.altInverseBind)

        val face = decoded.faces.single()
        assertArrayEquals(
            "Only intact triangle (0, 1, 2) remains without shifting indices",
            intArrayOf(0, 1, 2),
            face.indices,
        )
        val nx = face.normals[0]
        val ny = face.normals[1]
        val nzDec = face.normals[2]
        val len = sqrt(nx * nx + ny * ny + nzDec * nzDec)
        assertEquals("Decoded U16 normals must be unit-normalized", 1f, len, 1e-3f)
    }

    @Test
    fun hudLayoutPickHandlesZeroScaleAndMalformedMeshIndicesSafely() {
        val goodFace = MeshFace(
            faceIndex = 0,
            positions = floatArrayOf(
                -0.5f, -0.5f, -0.5f, -0.5f, 0.5f, -0.5f, -0.5f, 0.5f, 0.5f,
                -0.5f, -0.5f, -0.5f, -0.5f, 0.5f, 0.5f, -0.5f, -0.5f, 0.5f,
            ),
            normals = FloatArray(18),
            uvs = floatArrayOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 0f, 1f, 1f, 0f, 1f),
            indices = intArrayOf(0, 1, 2, 3, 4, 5),
        )
        val zeroScalePrim = HudPickPrim(
            localId = 1L,
            placement = HudPrimPlacement(SimObject(localId = 1L, scale = Vec3.ZERO), Vec3.ZERO, Quat.IDENTITY),
            scale = Vec3.ZERO,
            faces = listOf(goodFace),
        )
        val corruptFaces = listOf(
            MeshFace(
                faceIndex = 0,
                positions = floatArrayOf(-0.5f, -0.5f, -0.5f, -0.5f, 0.5f, -0.5f, -0.5f, 0.5f, 0.5f),
                normals = FloatArray(9),
                uvs = floatArrayOf(0f, 0f), // shorter than vertex count!
                indices = intArrayOf(0, 99, 2, 0, 1, 2),
            ),
        )
        val validPrim = HudPickPrim(
            localId = 2L,
            placement = HudPrimPlacement(SimObject(localId = 2L, scale = Vec3(0.05f, 0.4f, 0.4f)), Vec3.ZERO, Quat.IDENTITY),
            scale = Vec3(0.05f, 0.4f, 0.4f),
            faces = corruptFaces,
        )
        val hit = HudLayout.pick(
            origin = Vec3(-1f, 0f, 0f),
            dir = Vec3(1f, 0f, 0f),
            prims = listOf(zeroScalePrim, validPrim),
        )
        assertNotNull(hit)
        assertEquals(2L, hit!!.localId)
    }

    @Test
    fun sceneStoreCleansMultiHopDescendantsAndWorldPickerSupportsPosedAttachmentsAndRiggedMeshes() {
        val store = SceneStore()
        // Root parent -> child -> grandchild (grandchild is animesh mesh + indexed in spatial index)
        store.putForTest(SimObject(localId = 10L, fullId = UUID(0x2, 10L), position = Vec3(128f, 128f, 25f)))
        store.putForTest(SimObject(localId = 11L, fullId = UUID(0x2, 11L), parentId = 10L, position = Vec3(1f, 0f, 0f)))
        store.putForTest(
            SimObject(
                localId = 12L,
                fullId = UUID(0x2, 12L),
                parentId = 11L,
                position = Vec3(0f, 1f, 0f),
                sculpt = SculptInfo(UUID(0x3, 12L), type = 5),
                isAnimesh = true,
            ),
        )
        assertTrue(store.animeshObjects().any { it.localId == 12L })
        assertEquals(3, store.spatialIndexSize())

        store.process(
            app.linkpoint.core.net.Received(
                Msg.KillObject,
                WireWriter().u8(1).u32(10L).toByteArray(),
            ),
        )
        assertFalse(
            "Multi-hop descendant animesh entry must be cleaned when root dies",
            store.animeshObjects().any { it.localId == 12L },
        )
        assertEquals(0, store.spatialIndexSize())

        // Posed bone-anchored rigid attachment + rigged mesh attachment picking
        val avatar = SimObject(
            localId = 100L,
            fullId = UUID(0x1, 100L),
            pcode = PCode.AVATAR,
            position = Vec3(50f, 50f, 25f),
            scale = Vec3(0.5f, 0.5f, 1.8f),
        )
        val rigidAttachment = SimObject(
            localId = 101L,
            fullId = UUID(0x1, 101L),
            pcode = PCode.PRIM,
            parentId = 100L,
            attachmentPoint = 2, // Skull
            position = Vec3(0f, 0f, 0f),
            scale = Vec3(0.4f, 0.4f, 0.4f),
        )
        val riggedShirt = SimObject(
            localId = 102L,
            fullId = UUID(0x1, 102L),
            pcode = PCode.PRIM,
            parentId = 100L,
            attachmentPoint = 1, // Chest
            position = Vec3(0f, 0f, 0f),
            scale = Vec3(0.01f, 0.01f, 0.01f), // raw attach offset scale differs from rigged vertex space
            sculpt = SculptInfo(UUID(0x2, 102L), type = 5),
        )
        store.putForTest(avatar)
        store.putForTest(rigidAttachment)
        store.putForTest(riggedShirt)

        val posedHatWorldPos = Vec3(50f, 50f, 27.5f) // well above avatar OBB
        val hitHat = WorldPicker.pick(
            ray = Ray3(origin = Vec3(45f, 50f, 27.5f), dir = Vec3(1f, 0f, 0f)),
            scene = store,
            ignoreLocalId = null, // third-person / remote avatar attachment picking
            transformProvider = { obj ->
                if (obj.localId == 101L) posedHatWorldPos to Quat.IDENTITY else null
            },
        )
        assertNotNull("Custom bone-anchored transformProvider must allow picking posed attachment", hitHat)
        assertEquals(101L, hitHat!!.obj.localId)

        // Mouselook (ignoreLocalId == avatar.localId) skips own attachments cleanly.
        assertNull(
            WorldPicker.pick(
                ray = Ray3(origin = Vec3(45f, 50f, 27.5f), dir = Vec3(1f, 0f, 0f)),
                scene = store,
                ignoreLocalId = 100L,
                transformProvider = { obj ->
                    if (obj.localId == 101L) posedHatWorldPos to Quat.IDENTITY else null
                },
            ),
        )

        val shirtQuad = MeshFace(
            faceIndex = 0,
            positions = floatArrayOf(
                0.45f, -0.3f, -0.3f,
                0.45f, 0.3f, -0.3f,
                0.45f, 0.3f, 0.3f,
                0.45f, -0.3f, 0.3f,
            ),
            normals = floatArrayOf(1f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f),
            uvs = floatArrayOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f),
            indices = intArrayOf(0, 1, 2, 0, 2, 3),
        )
        val hitRigged = WorldPicker.pick(
            ray = Ray3(origin = Vec3(55f, 50f, 25f), dir = Vec3(-1f, 0f, 0f)),
            scene = store,
            ignoreLocalId = null,
            transformProvider = { obj ->
                if (obj.localId == 102L) avatar.position to Quat.IDENTITY else null
            },
            isRiggedProvider = { obj -> obj.localId == 102L },
            geometryProvider = { obj, _ ->
                if (obj.localId == 102L) listOf(shirtQuad) else WorldPicker.primFaces(obj.params)
            },
        )
        assertNotNull("Rigged mesh attachment must pick using posed rigged geometry regardless of small prim scale", hitRigged)
        assertEquals(102L, hitRigged!!.obj.localId)
    }

    @Test
    fun unloadedShapeLinkClassificationAndSlotResolutionStayConsistent() = runBlocking {
        assertTrue("Caps.WANTED must request FetchInventory2", "FetchInventory2" in Caps.WANTED)

        val unloadedShapeLink = InventoryItem(
            id = cofShapeLinkId,
            parentId = cofId,
            name = "Classic Shape",
            assetType = ViewerSession.AT_LINK,
            invType = 18,
            description = "",
            assetId = shapeTargetId,
            flags = 0,
        )
        val uninitializedShirt = InventoryItem(
            id = UUID.randomUUID(),
            parentId = clothingFolderId,
            name = "Legacy Shirt",
            assetType = 5,
            invType = 18,
            description = "",
            assetId = UUID.randomUUID(),
            flags = 0,
        )
        val directShape = InventoryItem(
            id = shapeTargetId,
            parentId = clothingFolderId,
            name = "Direct Shape",
            assetType = 13,
            invType = 18,
            description = "",
            assetId = shapeAssetId,
            flags = 0,
        )

        val inv = InventoryState(
            rootId = rootId,
            items = mapOf(cofId to listOf(unloadedShapeLink), clothingFolderId to listOf(uninitializedShirt)),
        )

        // Unloaded zero-flag wearable link (flags == 0) must default to clothing (5) and unknown slot (null),
        // rather than misclassifying AISv3-created clothing links as mandatory SHAPE body parts.
        assertEquals(5, inv.effectiveAssetType(unloadedShapeLink))
        assertNull(inv.resolveWearableType(unloadedShapeLink))

        // Direct clothing with flags == 0 must stay clothing (5) and WearableType.SHIRT so it never overwrites SHAPE.
        assertEquals(5, inv.effectiveAssetType(uninitializedShirt))
        assertEquals(WearableType.SHIRT, inv.resolveWearableType(uninitializedShirt))

        // Direct body part with flags == 0 stays body part (13) and WearableType.SHAPE.
        assertEquals(13, inv.effectiveAssetType(directShape))
        assertEquals(WearableType.SHAPE, inv.resolveWearableType(directShape))

        // Loaded link to a direct Shape still classifies as body part (13) and WearableType.SHAPE.
        val loadedInv = inv.copy(
            items = inv.items + (clothingFolderId to listOf(uninitializedShirt, directShape)),
        )
        assertEquals(13, loadedInv.effectiveAssetType(unloadedShapeLink))
        assertEquals(WearableType.SHAPE, loadedInv.resolveWearableType(unloadedShapeLink))

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(testHttp(sim), scope)
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { "FetchInventoryDescendents2" in it }
                session.fetchInventoryFolder(cofId)

                val cofShapeLink = session.inventory.value.items[cofId]!!.first { it.id == cofShapeLinkId }
                // Before AgentWearablesUpdate arrives, the unloaded zero-flag link is not misclassified as SHAPE,
                // and takeOffWearableItemResult returns NotWorn without deleting the unverified COF link.
                assertEquals(5, session.inventory.value.effectiveAssetType(cofShapeLink))
                assertNull(session.resolveWearableType(cofShapeLink))
                assertNull(session.resolveWearableSlot(cofShapeLink))
                assertFalse(session.isBodyPartItem(cofShapeLink))
                val preSyncTakeOff = session.takeOffWearableItemResult(cofShapeLink.id)
                assertTrue("Unverified zero-flag COF link must return NotWorn, got $preSyncTakeOff", preSyncTakeOff is OutfitActionResult.NotWorn)
                assertTrue("Must not delete unverified COF link before sync", sim.packets.none { it.first == Msg.RemoveInventoryItem })

                // Once AgentWearablesUpdate reports the target as a worn Shape, live worn state protects it.
                sim.inject(
                    buildAgentWearablesUpdatePacket(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 1L,
                        wearables = listOf(Triple(shapeTargetId, shapeAssetId, WearableType.SHAPE.code)),
                    ),
                )
                val _ = session.wornWearables.awaitStateValue(what = "worn shape") { it[WearableType.SHAPE] }

                assertEquals(WearableType.SHAPE, session.resolveWearableType(cofShapeLink))
                assertEquals(WearableType.SHAPE, session.resolveWearableSlot(cofShapeLink))
                assertTrue(session.isBodyPartItem(cofShapeLink))
                val shapeTakeOff = session.takeOffOrDetachItemResult(cofShapeLink)
                assertEquals(OutfitActionResult.MandatoryBodyPart(WearableType.SHAPE), shapeTakeOff)

                assertEquals(WearableType.SHIRT, session.resolveWearableType(uninitializedShirt))
                assertEquals(WearableType.SHIRT, session.resolveWearableSlot(uninitializedShirt))
                assertFalse(session.isBodyPartItem(uninitializedShirt))
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun unloadedZeroFlagClothingLinkCanBeTakenOffAndCleanedUpOnOutfitReplace(): Unit = runBlocking {
        val zeroFlagShirtLinkId = UUID.fromString("30000000-0000-4000-8000-000000000601")
        val shirtTargetId = UUID.fromString("10000000-0000-4000-8000-000000000601")
        val shirtAssetId = UUID.fromString("20000000-0000-4000-8000-000000000601")
        val staleZeroFlagPantsLinkId = UUID.fromString("30000000-0000-4000-8000-000000000602")
        val stalePantsTargetId = UUID.fromString("10000000-0000-4000-8000-000000000602")
        val replacementJacketId = UUID.fromString("10000000-0000-4000-8000-000000000603")
        val replacementJacketAssetId = UUID.fromString("20000000-0000-4000-8000-000000000603")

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
                    val items = when (folderId) {
                        cofId -> listOf(
                            mapOf(
                                "item_id" to cofShapeLinkId,
                                "parent_id" to cofId,
                                "name" to "Classic Shape",
                                "type" to 24,
                                "inv_type" to 18,
                                "flags" to 0,
                                "asset_id" to shapeTargetId,
                            ),
                            mapOf(
                                "item_id" to zeroFlagShirtLinkId,
                                "parent_id" to cofId,
                                "name" to "AIS Zero-Flag Shirt",
                                "type" to 24,
                                "inv_type" to 18,
                                "flags" to 0,
                                "asset_id" to shirtTargetId,
                            ),
                            mapOf(
                                "item_id" to staleZeroFlagPantsLinkId,
                                "parent_id" to cofId,
                                "name" to "Stale Zero-Flag Pants",
                                "type" to 24,
                                "inv_type" to 18,
                                "flags" to 0,
                                "asset_id" to stalePantsTargetId,
                            ),
                        )

                        casualOutfitId -> listOf(
                            mapOf(
                                "item_id" to replacementJacketId,
                                "parent_id" to casualOutfitId,
                                "name" to "Replacement Jacket",
                                "type" to 5,
                                "inv_type" to 18,
                                "flags" to WearableType.JACKET.code,
                                "asset_id" to replacementJacketAssetId,
                            ),
                        )

                        else -> emptyList()
                    }
                    HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "folders" to listOf(
                                    mapOf(
                                        "folder_id" to folderId,
                                        "owner_id" to UUID(0, 1),
                                        "version" to 1,
                                        "descendents" to items.size,
                                        "categories" to emptyList<Any>(),
                                        "items" to items,
                                    ),
                                ),
                            ),
                        ).toByteArray(),
                    )
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(http, scope)
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }
                session.fetchInventoryFolder(cofId)

                sim.inject(
                    buildAgentWearablesUpdatePacket(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 2L,
                        wearables = listOf(
                            Triple(shapeTargetId, shapeAssetId, WearableType.SHAPE.code),
                            Triple(shirtTargetId, shirtAssetId, WearableType.SHIRT.code),
                        ),
                    ),
                )
                val _ = session.wornWearables.awaitStateValue(what = "worn shirt") { it[WearableType.SHIRT] }

                val cofItems = session.inventory.value.items[cofId].orEmpty()
                val cofShapeLink = cofItems.first { it.id == cofShapeLinkId }
                val cofShirtLink = cofItems.first { it.id == zeroFlagShirtLinkId }

                // Live worn state identifies the zero-flag shirt link as clothing and lets the user take it off.
                assertEquals(WearableType.SHIRT, session.resolveWearableSlot(cofShirtLink))
                assertFalse(session.isBodyPartItem(cofShirtLink))
                val takeOffResult = session.takeOffOrDetachItemResult(cofShirtLink)
                assertTrue("Expected zero-flag worn shirt link to take off cleanly, got $takeOffResult", takeOffResult.isSuccess)
                assertNull(session.wornWearables.value[WearableType.SHIRT])

                // Worn zero-flag Shape link remains protected from take-off.
                assertTrue(session.isBodyPartItem(cofShapeLink))
                assertEquals(
                    OutfitActionResult.MandatoryBodyPart(WearableType.SHAPE),
                    session.takeOffOrDetachItemResult(cofShapeLink),
                )

                // Replacing outfit cleans up the stale unloaded zero-flag clothing link while keeping the worn Shape link.
                val replaceResult = session.wearOutfitFolderResult(casualOutfitId, replace = true)
                assertTrue("Expected outfit replacement to succeed, got $replaceResult", replaceResult.isSuccess)
                val removedIds = sim.awaitState(what = "RemoveInventoryItem for stale zero-flag pants link") { f ->
                    val ids = f.packets
                        .filter { it.first == Msg.RemoveInventoryItem }
                        .flatMap { decodeRemoveInventoryItem(it.second) }
                        .toSet()
                    ids.takeIf { staleZeroFlagPantsLinkId in it }
                }
                assertTrue("Stale zero-flag clothing COF link must be removed on outfit replace", staleZeroFlagPantsLinkId in removedIds)
                assertFalse("Worn zero-flag Shape COF link must be preserved on outfit replace", cofShapeLinkId in removedIds)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun fetchInventory2ResolvesUnloadedLinkTargetsForWearItemWearOutfitFolderAndWearFolderOutfitItems(): Unit = runBlocking {
        val zeroFlagShirtLinkId = UUID.fromString("30000000-0000-4000-8000-000000000031")
        val shirtTargetId = UUID.fromString("10000000-0000-4000-8000-000000000031")
        val shirtAssetId = UUID.fromString("20000000-0000-4000-8000-000000000031")
        val newShapeLinkId = UUID.fromString("30000000-0000-4000-8000-000000000032")
        val newShapeTargetId = UUID.fromString("10000000-0000-4000-8000-000000000032")
        val newShapeAssetId = UUID.fromString("20000000-0000-4000-8000-000000000032")
        val pantsLinkId = UUID.fromString("30000000-0000-4000-8000-000000000033")
        val pantsTargetId = UUID.fromString("10000000-0000-4000-8000-000000000033")
        val pantsAssetId = UUID.fromString("20000000-0000-4000-8000-000000000033")

        val fetchInventory2Requests = mutableListOf<List<UUID>>()
        val httpWithFetch2 = object : Http {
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
                    Llsd.toXml(
                        mapOf(
                            "FetchInventoryDescendents2" to "http://sim.test/inv",
                            "FetchInventory2" to "http://sim.test/fetch_items",
                        ),
                    ).toByteArray(),
                )

                "http://sim.test/inv" -> {
                    val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                    val folderId = ((req["folders"] as List<*>).first() as Map<*, *>)["folder_id"] as UUID
                    val items = when (folderId) {
                        cofId -> listOf(
                            mapOf(
                                "item_id" to cofShapeLinkId,
                                "parent_id" to cofId,
                                "name" to "Classic Shape",
                                "type" to 24,
                                "inv_type" to 18,
                                "flags" to 0,
                                "asset_id" to shapeTargetId,
                            ),
                        )

                        casualOutfitId -> listOf(
                            // Link with flags == 0 whose real target is a Shirt (assetType 5, flags 4)
                            mapOf(
                                "item_id" to zeroFlagShirtLinkId,
                                "parent_id" to casualOutfitId,
                                "name" to "Cotton Shirt",
                                "type" to 24,
                                "inv_type" to 18,
                                "flags" to 0,
                                "asset_id" to shirtTargetId,
                            ),
                            mapOf(
                                "item_id" to outfitTattooLinkId,
                                "parent_id" to casualOutfitId,
                                "name" to "BoM Tattoo",
                                "type" to 24,
                                "inv_type" to 18,
                                "flags" to 14,
                                "asset_id" to tattooTargetId,
                            ),
                        )

                        myOutfitsId -> listOf(
                            mapOf(
                                "item_id" to pantsLinkId,
                                "parent_id" to myOutfitsId,
                                "name" to "Denim Pants",
                                "type" to 24,
                                "inv_type" to 18,
                                "flags" to 0,
                                "asset_id" to pantsTargetId,
                            ),
                        )

                        else -> emptyList()
                    }
                    val resp = mapOf(
                        "folders" to listOf(
                            mapOf(
                                "folder_id" to folderId,
                                "owner_id" to UUID(0, 1),
                                "version" to 1,
                                "descendents" to items.size,
                                "categories" to emptyList<Any>(),
                                "items" to items,
                            ),
                        ),
                    )
                    HttpResponse(200, Llsd.toXml(resp).toByteArray())
                }

                "http://sim.test/fetch_items" -> {
                    val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                    val requestedIds = (req["items"] as List<*>).map { (it as Map<*, *>)["item_id"] as UUID }
                    fetchInventory2Requests += requestedIds
                    val catalog = mapOf(
                        shapeTargetId to mapOf(
                            "item_id" to shapeTargetId,
                            "parent_id" to clothingFolderId,
                            "name" to "Classic Shape",
                            "type" to 13,
                            "inv_type" to 18,
                            "flags" to WearableType.SHAPE.code,
                            "asset_id" to shapeAssetId,
                        ),
                        newShapeTargetId to mapOf(
                            "item_id" to newShapeTargetId,
                            "parent_id" to clothingFolderId,
                            "name" to "Tall Shape",
                            "type" to 13,
                            "inv_type" to 18,
                            "flags" to WearableType.SHAPE.code,
                            "asset_id" to newShapeAssetId,
                        ),
                        shirtTargetId to mapOf(
                            "item_id" to shirtTargetId,
                            "parent_id" to clothingFolderId,
                            "name" to "Cotton Shirt",
                            "type" to 5,
                            "inv_type" to 18,
                            "flags" to WearableType.SHIRT.code,
                            "asset_id" to shirtAssetId,
                        ),
                        tattooTargetId to mapOf(
                            "item_id" to tattooTargetId,
                            "parent_id" to clothingFolderId,
                            "name" to "BoM Tattoo",
                            "type" to 5,
                            "inv_type" to 18,
                            "flags" to WearableType.TATTOO.code,
                            "asset_id" to tattooAssetId,
                        ),
                        pantsTargetId to mapOf(
                            "item_id" to pantsTargetId,
                            "parent_id" to clothingFolderId,
                            "name" to "Denim Pants",
                            "type" to 5,
                            "inv_type" to 18,
                            "flags" to WearableType.PANTS.code,
                            "asset_id" to pantsAssetId,
                        ),
                    )
                    val returnedItems = requestedIds.mapNotNull { catalog[it] }
                    HttpResponse(200, Llsd.toXml(mapOf("items" to returnedItems)).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(httpWithFetch2, scope)
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitState(what = "FetchInventory2 cap") { "FetchInventory2" in it }

                // Seed initial worn mandatory body parts (Shape + Skin)
                sim.inject(
                    buildAgentWearablesUpdatePacket(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 2L,
                        wearables = listOf(
                            Triple(shapeTargetId, shapeAssetId, WearableType.SHAPE.code),
                            Triple(skinTargetId, skinAssetId, WearableType.SKIN.code),
                        ),
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "SKIN worn") { WearableType.SKIN in it }

                // 1) wearOutfitFolder fetches unloaded AT_LINK targets via FetchInventory2 before classifying,
                //    so zeroFlagShirtLink resolves to SHIRT (not SHAPE) with its real assetId, while preserving Shape + Skin.
                assertTrue(session.wearOutfitFolder(casualOutfitId, replace = true))
                val outfitWearing = sim.awaitState(what = "outfit AgentIsNowWearing") { f ->
                    f.packets.lastOrNull { it.first == Msg.AgentIsNowWearing }
                        ?.let { decodeAgentIsNowWearing(it.second) }
                }
                val outfitWearingByCode = outfitWearing.associate { (id, code) -> code to id }
                assertEquals(shapeTargetId, outfitWearingByCode[WearableType.SHAPE.code])
                assertEquals(skinTargetId, outfitWearingByCode[WearableType.SKIN.code])
                assertEquals(shirtTargetId, outfitWearingByCode[WearableType.SHIRT.code])
                assertEquals(tattooTargetId, outfitWearingByCode[WearableType.TATTOO.code])
                assertTrue("Client must never send server-only AgentWearablesUpdate", sim.packets.none { it.first == Msg.AgentWearablesUpdate })
                val wornAfterOutfit = session.wornWearables.value
                assertEquals(shapeTargetId to shapeAssetId, wornAfterOutfit[WearableType.SHAPE]?.firstOrNull()?.let { it.itemId to it.assetId })
                assertEquals(skinTargetId to skinAssetId, wornAfterOutfit[WearableType.SKIN]?.firstOrNull()?.let { it.itemId to it.assetId })
                assertEquals(shirtTargetId to shirtAssetId, wornAfterOutfit[WearableType.SHIRT]?.firstOrNull()?.let { it.itemId to it.assetId })
                assertEquals(tattooTargetId to tattooAssetId, wornAfterOutfit[WearableType.TATTOO]?.firstOrNull()?.let { it.itemId to it.assetId })
                assertTrue("Worn wearables must never store NULL_UUID", wornAfterOutfit.values.flatten().none { it.assetId == Messages.NULL_UUID })
                assertFalse("Fetching single items must not mark parent folder as fully loaded", clothingFolderId in session.inventory.value.loaded)

                // 2) wearItem on an unloaded Shape link fetches its target asynchronously via FetchInventory2
                //    and transmits the real newShapeTargetId in AgentIsNowWearing with newShapeAssetId in wornWearables.
                val countBeforeWearItem = sim.packets.count { it.first == Msg.AgentIsNowWearing }
                val unloadedNewShapeLink = InventoryItem(
                    id = newShapeLinkId,
                    parentId = myOutfitsId,
                    name = "Tall Shape",
                    assetType = ViewerSession.AT_LINK,
                    invType = 18,
                    description = "",
                    assetId = newShapeTargetId,
                    flags = 0,
                )
                assertTrue(session.wearItem(unloadedNewShapeLink))
                val shapeWearing = sim.awaitState(what = "shape AgentIsNowWearing") { f ->
                    f.packets.filter { it.first == Msg.AgentIsNowWearing }
                        .drop(countBeforeWearItem)
                        .lastOrNull()
                        ?.let { decodeAgentIsNowWearing(it.second) }
                }
                val shapeWearingByCode = shapeWearing.associate { (id, code) -> code to id }
                assertEquals(newShapeTargetId, shapeWearingByCode[WearableType.SHAPE.code])
                val wornShape = session.wornWearables.value[WearableType.SHAPE]?.firstOrNull()
                assertNotNull(wornShape)
                assertEquals(newShapeTargetId, wornShape!!.itemId)
                assertEquals(newShapeAssetId, wornShape.assetId)
                assertTrue(fetchInventory2Requests.any { newShapeTargetId in it })

                // 3) wearFolderOutfitItems on a folder with an unloaded link fetches via FetchInventory2 before AgentIsNowWearing.
                session.fetchInventoryFolder(myOutfitsId)
                assertNull(session.inventory.value.findItem(pantsTargetId))
                val folderCountBefore = sim.packets.count { it.first == Msg.AgentIsNowWearing }
                val dispatched = session.wearFolderOutfitItems(myOutfitsId)
                assertEquals(1, dispatched)
                val folderWearing = sim.awaitState(what = "folder AgentIsNowWearing") { f ->
                    f.packets.filter { it.first == Msg.AgentIsNowWearing }
                        .drop(folderCountBefore)
                        .lastOrNull()
                        ?.let { decodeAgentIsNowWearing(it.second) }
                }
                val folderWearingByCode = folderWearing.associate { (id, code) -> code to id }
                assertEquals(pantsTargetId, folderWearingByCode[WearableType.PANTS.code])
                assertTrue(session.wornWearables.value.values.flatten().none { it.assetId == Messages.NULL_UUID })
                assertEquals(pantsAssetId, session.wornWearables.value[WearableType.PANTS]?.firstOrNull()?.assetId)
                assertTrue(fetchInventory2Requests.any { pantsTargetId in it })
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun capsWantedRequestsFetchInventory2() {
        assertTrue("Caps.WANTED must request FetchInventory2", "FetchInventory2" in Caps.WANTED)
    }

    @Test
    fun wearOutfitFolderBatchFetchesUnloadedLinkTargetsViaFetchInventory2WithoutMarkingParentLoaded(): Unit = runBlocking {
        val jacketTargetId = UUID.fromString("10000000-0000-4000-8000-000000000101")
        val jacketAssetId = UUID.fromString("20000000-0000-4000-8000-000000000101")
        val pantsTargetId = UUID.fromString("10000000-0000-4000-8000-000000000102")
        val pantsAssetId = UUID.fromString("20000000-0000-4000-8000-000000000102")
        val jacketLinkId = UUID.fromString("30000000-0000-4000-8000-000000000101")
        val pantsLinkId = UUID.fromString("30000000-0000-4000-8000-000000000102")
        val fetchInventoryBatches = mutableListOf<List<UUID>>()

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
                    Llsd.toXml(
                        mapOf(
                            "FetchInventoryDescendents2" to "http://sim.test/inv",
                            "FetchInventory2" to "http://sim.test/fetch_items",
                        ),
                    ).toByteArray(),
                )

                "http://sim.test/inv" -> {
                    val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                    val folderId = ((req["folders"] as List<*>).first() as Map<*, *>)["folder_id"] as UUID
                    val items = when (folderId) {
                        casualOutfitId -> listOf(
                            mapOf(
                                "item_id" to jacketLinkId,
                                "parent_id" to casualOutfitId,
                                "name" to "Denim Jacket",
                                "type" to 24,
                                "inv_type" to 18,
                                "flags" to 0,
                                "asset_id" to jacketTargetId,
                            ),
                            mapOf(
                                "item_id" to pantsLinkId,
                                "parent_id" to casualOutfitId,
                                "name" to "Dark Jeans",
                                "type" to 24,
                                "inv_type" to 18,
                                "flags" to 0,
                                "asset_id" to pantsTargetId,
                            ),
                        )

                        else -> emptyList()
                    }
                    val resp = mapOf(
                        "folders" to listOf(
                            mapOf(
                                "folder_id" to folderId,
                                "owner_id" to UUID(0, 1),
                                "version" to 1,
                                "descendents" to items.size,
                                "categories" to emptyList<Any>(),
                                "items" to items,
                            ),
                        ),
                    )
                    HttpResponse(200, Llsd.toXml(resp).toByteArray())
                }

                "http://sim.test/fetch_items" -> {
                    val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                    val requestedIds = (req["items"] as List<*>).map { (it as Map<*, *>)["item_id"] as UUID }
                    fetchInventoryBatches += requestedIds
                    val items = listOf(
                        mapOf(
                            "item_id" to jacketTargetId,
                            "parent_id" to clothingFolderId,
                            "name" to "Denim Jacket",
                            "type" to 5,
                            "inv_type" to 18,
                            "flags" to WearableType.JACKET.code,
                            "asset_id" to jacketAssetId,
                        ),
                        mapOf(
                            "item_id" to pantsTargetId,
                            "parent_id" to clothingFolderId,
                            "name" to "Dark Jeans",
                            "type" to 5,
                            "inv_type" to 18,
                            "flags" to WearableType.PANTS.code,
                            "asset_id" to pantsAssetId,
                        ),
                    ).filter { it["item_id"] in requestedIds }
                    HttpResponse(200, Llsd.toXml(mapOf("items" to items)).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(http, scope)
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitState(what = "FetchInventory2 cap") { "FetchInventory2" in it }

                sim.inject(
                    buildAgentWearablesUpdatePacket(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 1L,
                        wearables = listOf(Triple(shapeTargetId, shapeAssetId, WearableType.SHAPE.code)),
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "SHAPE worn") { WearableType.SHAPE in it }

                assertTrue(session.wearOutfitFolder(casualOutfitId, replace = true))

                assertEquals(1, fetchInventoryBatches.size)
                assertEquals(setOf(jacketTargetId, pantsTargetId), fetchInventoryBatches.single().toSet())

                val worn = session.wornWearables.value
                assertEquals(shapeTargetId, worn[WearableType.SHAPE]?.singleOrNull()?.itemId)
                assertEquals(shapeAssetId, worn[WearableType.SHAPE]?.singleOrNull()?.assetId)
                assertEquals(jacketTargetId, worn[WearableType.JACKET]?.singleOrNull()?.itemId)
                assertEquals(jacketAssetId, worn[WearableType.JACKET]?.singleOrNull()?.assetId)
                assertEquals(pantsTargetId, worn[WearableType.PANTS]?.singleOrNull()?.itemId)
                assertEquals(pantsAssetId, worn[WearableType.PANTS]?.singleOrNull()?.assetId)

                assertFalse(
                    "Parent folder of individually fetched link targets must not be marked loaded",
                    clothingFolderId in session.inventory.value.loaded,
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun brokenLinkAndMissingFetchInventory2NeverTransmitNullUuid(): Unit = runBlocking {
        val brokenLinkId = UUID.fromString("30000000-0000-4000-8000-000000000099")
        val missingTargetId = UUID.fromString("10000000-0000-4000-8000-000000000099")

        val brokenHttp = object : Http {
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
                    Llsd.toXml(
                        mapOf(
                            "FetchInventoryDescendents2" to "http://sim.test/inv",
                            "FetchInventory2" to "http://sim.test/fetch_items",
                        ),
                    ).toByteArray(),
                )

                "http://sim.test/inv" -> {
                    val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                    val folderId = ((req["folders"] as List<*>).first() as Map<*, *>)["folder_id"] as UUID
                    val items = if (folderId == casualOutfitId) {
                        listOf(
                            mapOf(
                                "item_id" to brokenLinkId,
                                "parent_id" to casualOutfitId,
                                "name" to "Deleted Shirt",
                                "type" to 24,
                                "inv_type" to 18,
                                "flags" to WearableType.SHIRT.code,
                                "asset_id" to missingTargetId,
                            ),
                        )
                    } else {
                        emptyList()
                    }
                    HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "folders" to listOf(
                                    mapOf(
                                        "folder_id" to folderId,
                                        "owner_id" to UUID(0, 1),
                                        "version" to 1,
                                        "descendents" to items.size,
                                        "categories" to emptyList<Any>(),
                                        "items" to items,
                                    ),
                                ),
                            ),
                        ).toByteArray(),
                    )
                }

                // Deleted target on grid: FetchInventory2 returns empty items list
                "http://sim.test/fetch_items" -> HttpResponse(200, Llsd.toXml(mapOf("items" to emptyList<Any>())).toByteArray())

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(brokenHttp, scope)
                val notices = session.notices.recordIn(scope)
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitState(what = "FetchInventory2 cap") { "FetchInventory2" in it }
                sim.inject(
                    buildAgentWearablesUpdatePacket(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 1L,
                        wearables = listOf(
                            Triple(shapeTargetId, shapeAssetId, WearableType.SHAPE.code),
                        ),
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "SHAPE worn") { WearableType.SHAPE in it }

                val brokenLink = InventoryItem(
                    id = brokenLinkId,
                    parentId = casualOutfitId,
                    name = "Deleted Shirt",
                    assetType = ViewerSession.AT_LINK,
                    invType = 18,
                    description = "",
                    assetId = missingTargetId,
                    flags = WearableType.SHIRT.code,
                )

                val reqCountBefore = sim.packets.count { it.first == Msg.AgentWearablesRequest }
                assertTrue(session.wearItem(brokenLink))
                val _ = sim.awaitState(what = "AgentWearablesRequest after broken link") { f ->
                    f.packets.count { it.first == Msg.AgentWearablesRequest }.takeIf { it > reqCountBefore }
                }
                val _ = notices.awaitStateValue(what = "error notice for broken link") {
                    it.filterIsInstance<ViewerNotice.Error>().firstOrNull()
                }
                assertTrue(
                    "wearItem must never send AgentWearablesUpdate with NULL_UUID for broken link",
                    sim.packets.none { it.first == Msg.AgentWearablesUpdate },
                )

                val reqCountBeforeOutfit = sim.packets.count { it.first == Msg.AgentWearablesRequest }
                assertFalse(session.wearOutfitFolder(casualOutfitId, replace = false))
                val _ = sim.awaitState(what = "AgentWearablesRequest after broken outfit") { f ->
                    f.packets.count { it.first == Msg.AgentWearablesRequest }.takeIf { it > reqCountBeforeOutfit }
                }
                assertTrue(
                    "wearOutfitFolder must never send AgentWearablesUpdate with NULL_UUID for broken link",
                    sim.packets.none { it.first == Msg.AgentWearablesUpdate },
                )
            } finally {
                scope.cancel()
            }
        }

        // Also verify missing FetchInventory2 capability falls back without transmitting NULL_UUID
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(testHttp(sim), scope)
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { "FetchInventoryDescendents2" in it }
                val unloadedLink = InventoryItem(
                    id = brokenLinkId,
                    parentId = casualOutfitId,
                    name = "Unloaded Shape",
                    assetType = ViewerSession.AT_LINK,
                    invType = 18,
                    description = "",
                    assetId = missingTargetId,
                    flags = 0,
                )
                val reqCountBefore = sim.packets.count { it.first == Msg.AgentWearablesRequest }
                assertFalse(session.wearItem(unloadedLink))
                val _ = sim.awaitState(what = "AgentWearablesRequest for unloadedLink") { f ->
                    f.packets.count { it.first == Msg.AgentWearablesRequest }.takeIf { it > reqCountBefore }
                }
                assertTrue(
                    "Missing FetchInventory2 must never send AgentWearablesUpdate with NULL_UUID",
                    sim.packets.none { it.first == Msg.AgentWearablesUpdate },
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun wearOutfitFolderFallsBackToAisV3GetItemWhenFetchInventory2Unavailable(): Unit = runBlocking {
        val shirtTargetId = UUID.fromString("10000000-0000-4000-8000-000000000201")
        val shirtAssetId = UUID.fromString("20000000-0000-4000-8000-000000000201")
        val shoesTargetId = UUID.fromString("10000000-0000-4000-8000-000000000202")
        val shoesAssetId = UUID.fromString("20000000-0000-4000-8000-000000000202")
        val shirtLinkId = UUID.fromString("30000000-0000-4000-8000-000000000201")
        val shoesLinkId = UUID.fromString("30000000-0000-4000-8000-000000000202")
        val aisGets = mutableListOf<String>()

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
            ): HttpResponse = when {
                url == "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "FetchInventoryDescendents2" to "http://sim.test/inv",
                            "InventoryAPIv3" to "http://sim.test/ais",
                        ),
                    ).toByteArray(),
                )

                url == "http://sim.test/inv" -> {
                    val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                    val folderId = ((req["folders"] as List<*>).first() as Map<*, *>)["folder_id"] as UUID
                    val items = when (folderId) {
                        casualOutfitId -> listOf(
                            mapOf(
                                "item_id" to shirtLinkId,
                                "parent_id" to casualOutfitId,
                                "name" to "Linen Shirt",
                                "type" to 24,
                                "inv_type" to 18,
                                "flags" to 0,
                                "asset_id" to shirtTargetId,
                            ),
                            mapOf(
                                "item_id" to shoesLinkId,
                                "parent_id" to casualOutfitId,
                                "name" to "Leather Boots",
                                "type" to 24,
                                "inv_type" to 18,
                                "flags" to 0,
                                "asset_id" to shoesTargetId,
                            ),
                        )

                        else -> emptyList()
                    }
                    val resp = mapOf(
                        "folders" to listOf(
                            mapOf(
                                "folder_id" to folderId,
                                "owner_id" to UUID(0, 1),
                                "version" to 1,
                                "descendents" to items.size,
                                "categories" to emptyList<Any>(),
                                "items" to items,
                            ),
                        ),
                    )
                    HttpResponse(200, Llsd.toXml(resp).toByteArray())
                }

                method == "GET" && url == "http://sim.test/ais/item/$shirtTargetId" -> {
                    aisGets += url
                    val xml = Llsd.toXml(
                        mapOf(
                            "item_id" to shirtTargetId,
                            "parent_id" to clothingFolderId,
                            "name" to "Linen Shirt",
                            "type" to 5,
                            "inv_type" to 18,
                            "flags" to WearableType.SHIRT.code,
                            "asset_id" to shirtAssetId,
                        ),
                    )
                    HttpResponse(200, xml.toByteArray())
                }

                method == "GET" && url == "http://sim.test/ais/item/$shoesTargetId" -> {
                    aisGets += url
                    val json = """
                        {
                          "item_id": "$shoesTargetId",
                          "parent_id": "$clothingFolderId",
                          "name": "Leather Boots",
                          "type": 5,
                          "inv_type": 18,
                          "flags": ${WearableType.SHOES.code},
                          "asset_id": "$shoesAssetId"
                        }
                    """.trimIndent()
                    HttpResponse(200, json.toByteArray())
                }

                method == "POST" && url.startsWith("http://sim.test/ais/category/") -> {
                    HttpResponse(200, """{"item_id":"${UUID.randomUUID()}"}""".toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(http, scope)
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { "InventoryAPIv3" in it }

                sim.inject(
                    buildAgentWearablesUpdatePacket(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 1L,
                        wearables = listOf(Triple(shapeTargetId, shapeAssetId, WearableType.SHAPE.code)),
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "SHAPE worn") { WearableType.SHAPE in it }

                assertTrue(session.wearOutfitFolder(casualOutfitId, replace = true))

                assertEquals(
                    setOf("http://sim.test/ais/item/$shirtTargetId", "http://sim.test/ais/item/$shoesTargetId"),
                    aisGets.toSet(),
                )
                val worn = session.wornWearables.value
                assertEquals(shapeTargetId, worn[WearableType.SHAPE]?.singleOrNull()?.itemId)
                assertEquals(shapeAssetId, worn[WearableType.SHAPE]?.singleOrNull()?.assetId)
                assertEquals(shirtTargetId, worn[WearableType.SHIRT]?.singleOrNull()?.itemId)
                assertEquals(shirtAssetId, worn[WearableType.SHIRT]?.singleOrNull()?.assetId)
                assertEquals(shoesTargetId, worn[WearableType.SHOES]?.singleOrNull()?.itemId)
                assertEquals(shoesAssetId, worn[WearableType.SHOES]?.singleOrNull()?.assetId)
                assertFalse(
                    "Parent folder of AIS-fetched link targets must not be marked loaded",
                    clothingFolderId in session.inventory.value.loaded,
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun brokenZeroFlagLinksNeverOverwriteWornShape(): Unit = runBlocking {
        val deletedTargetId = UUID.fromString("10000000-0000-4000-8000-000000000399")
        val brokenLinkId = UUID.fromString("30000000-0000-4000-8000-000000000399")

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
                    Llsd.toXml(
                        mapOf(
                            "FetchInventoryDescendents2" to "http://sim.test/inv",
                            "FetchInventory2" to "http://sim.test/fetch_items",
                            "InventoryAPIv3" to "http://sim.test/ais",
                        ),
                    ).toByteArray(),
                )

                "http://sim.test/inv" -> {
                    val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                    val folderId = ((req["folders"] as List<*>).first() as Map<*, *>)["folder_id"] as UUID
                    val items = if (folderId == casualOutfitId) {
                        listOf(
                            mapOf(
                                "item_id" to brokenLinkId,
                                "parent_id" to casualOutfitId,
                                "name" to "Deleted Wearable Link",
                                "type" to 24,
                                "inv_type" to 18,
                                "flags" to 0,
                                "asset_id" to deletedTargetId,
                            ),
                        )
                    } else {
                        emptyList()
                    }
                    val resp = mapOf(
                        "folders" to listOf(
                            mapOf(
                                "folder_id" to folderId,
                                "owner_id" to UUID(0, 1),
                                "version" to 1,
                                "descendents" to items.size,
                                "categories" to emptyList<Any>(),
                                "items" to items,
                            ),
                        ),
                    )
                    HttpResponse(200, Llsd.toXml(resp).toByteArray())
                }

                "http://sim.test/fetch_items" -> HttpResponse(200, Llsd.toXml(mapOf("items" to emptyList<Any>())).toByteArray())

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(http, scope)
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitState(what = "FetchInventory2 cap") { "FetchInventory2" in it }

                sim.inject(
                    buildAgentWearablesUpdatePacket(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 1L,
                        wearables = listOf(Triple(shapeTargetId, shapeAssetId, WearableType.SHAPE.code)),
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "SHAPE worn") { WearableType.SHAPE in it }

                assertFalse(session.wearOutfitFolder(casualOutfitId, replace = true))

                val brokenLink = session.inventory.value.items[casualOutfitId]!!.single()
                assertNull(
                    "Unresolved AT_LINK with flags == 0 must not guess SHAPE when not worn",
                    session.resolveWearableSlot(brokenLink, session.inventory.value),
                )

                val reqBeforeItem = sim.packets.count { it.first == Msg.AgentWearablesRequest }
                session.wearItem(brokenLink)
                val _ = sim.awaitState(what = "AgentWearablesRequest for brokenLink") { f ->
                    f.packets.count { it.first == Msg.AgentWearablesRequest }.takeIf { it > reqBeforeItem }
                }

                val reqBeforeFolder = sim.packets.count { it.first == Msg.AgentWearablesRequest }
                session.wearFolderOutfitItems(casualOutfitId)
                val _ = sim.awaitState(what = "AgentWearablesRequest for brokenFolder") { f ->
                    f.packets.count { it.first == Msg.AgentWearablesRequest }.takeIf { it > reqBeforeFolder }
                }

                // Active SHAPE must remain intact with its real itemId and assetId (never NULL_UUID).
                val activeShape = session.wornWearables.value[WearableType.SHAPE]?.singleOrNull()
                assertNotNull(activeShape)
                assertEquals(shapeTargetId, activeShape!!.itemId)
                assertEquals(shapeAssetId, activeShape.assetId)

                // Even an unresolved AT_LINK with a non-zero body-part flag (SKIN) must not overwrite an active body part with NULL_UUID.
                val brokenSkinLink = InventoryItem(
                    id = UUID.randomUUID(),
                    parentId = casualOutfitId,
                    name = "Broken Skin Link",
                    assetType = ViewerSession.AT_LINK,
                    invType = 18,
                    description = "",
                    assetId = UUID.randomUUID(),
                    flags = WearableType.SKIN.code,
                )
                val reqBeforeSkin = sim.packets.count { it.first == Msg.AgentWearablesRequest }
                session.wearItem(brokenSkinLink)
                val _ = sim.awaitState(what = "AgentWearablesRequest for brokenSkinLink") { f ->
                    f.packets.count { it.first == Msg.AgentWearablesRequest }.takeIf { it > reqBeforeSkin }
                }
                assertNull(session.wornWearables.value[WearableType.SKIN])
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun wearOutfitFolderReplaceRejectsNonWearableFolderWithoutStrippingClothingOrAttachments(): Unit = runBlocking {
        val nonWearableFolderId = UUID.fromString("00000000-0000-4000-8000-000000000501")
        val notecardId = UUID.fromString("10000000-0000-4000-8000-000000000501")
        val landmarkId = UUID.fromString("10000000-0000-4000-8000-000000000502")
        val shirtId = UUID.fromString("10000000-0000-4000-8000-000000000503")
        val shirtAssetId = UUID.fromString("20000000-0000-4000-8000-000000000503")
        val cofShirtLinkId = UUID.fromString("30000000-0000-4000-8000-000000000503")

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
                    val items = when (folderId) {
                        cofId -> listOf(
                            mapOf(
                                "item_id" to cofShapeLinkId,
                                "parent_id" to cofId,
                                "name" to "Classic Shape",
                                "type" to 24,
                                "inv_type" to 18,
                                "flags" to 0,
                                "asset_id" to shapeTargetId,
                            ),
                            mapOf(
                                "item_id" to cofShirtLinkId,
                                "parent_id" to cofId,
                                "name" to "Cotton Shirt",
                                "type" to 24,
                                "inv_type" to 18,
                                "flags" to WearableType.SHIRT.code,
                                "asset_id" to shirtId,
                            ),
                            mapOf(
                                "item_id" to cofOldHudLinkId,
                                "parent_id" to cofId,
                                "name" to "Old AO HUD",
                                "type" to 24,
                                "inv_type" to 6,
                                "flags" to 0,
                                "asset_id" to oldHudTargetId,
                            ),
                        )

                        nonWearableFolderId -> listOf(
                            mapOf(
                                "item_id" to notecardId,
                                "parent_id" to nonWearableFolderId,
                                "name" to "Readme Notecard",
                                "type" to 7,
                                "inv_type" to 7,
                                "flags" to 0,
                                "asset_id" to UUID.fromString("20000000-0000-4000-8000-000000000501"),
                            ),
                            mapOf(
                                "item_id" to landmarkId,
                                "parent_id" to nonWearableFolderId,
                                "name" to "Store Landmark",
                                "type" to 3,
                                "inv_type" to 3,
                                "flags" to 0,
                                "asset_id" to UUID.fromString("20000000-0000-4000-8000-000000000502"),
                            ),
                        )

                        else -> emptyList()
                    }
                    HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "folders" to listOf(
                                    mapOf(
                                        "folder_id" to folderId,
                                        "owner_id" to UUID(0, 1),
                                        "version" to 1,
                                        "descendents" to items.size,
                                        "categories" to emptyList<Any>(),
                                        "items" to items,
                                    ),
                                ),
                            ),
                        ).toByteArray(),
                    )
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(http, scope)
                val folders = skeletonFolders() + InventoryFolder(nonWearableFolderId, myOutfitsId, "Notes Only", -1, 1)
                session.connect(buildLogin(sim).copy(inventorySkeleton = folders))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }
                session.fetchInventoryFolder(cofId)

                sim.inject(
                    buildAgentWearablesUpdatePacket(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 2L,
                        wearables = listOf(
                            Triple(shapeTargetId, shapeAssetId, WearableType.SHAPE.code),
                            Triple(shirtId, shirtAssetId, WearableType.SHIRT.code),
                        ),
                    ),
                )
                val _ = session.wornWearables.awaitStateValue(what = "worn shirt") { it[WearableType.SHIRT] }

                val result = session.wearOutfitFolderResult(nonWearableFolderId, replace = true)
                assertTrue("Non-wearable folder must return Failed, got $result", result is OutfitActionResult.Failed)
                assertEquals(shirtId, session.wornWearables.value[WearableType.SHIRT]?.singleOrNull()?.itemId)
                assertEquals(shapeTargetId, session.wornWearables.value[WearableType.SHAPE]?.singleOrNull()?.itemId)
                assertTrue("Must not send AgentIsNowWearing on failed replace", sim.packets.none { it.first == Msg.AgentIsNowWearing })
                assertTrue("Must not detach attachments on failed replace", sim.packets.none { it.first == Msg.DetachAttachmentIntoInv })
                assertTrue("Must not remove COF links on failed replace", sim.packets.none { it.first == Msg.RemoveInventoryItem })
                assertEquals(3, session.inventory.value.items[cofId].orEmpty().size)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun wearOutfitFolderReplaceWithOnlyBrokenLinksPreservesWornClothingAndAttachments(): Unit = runBlocking {
        val brokenLinkId = UUID.fromString("30000000-0000-4000-8000-000000000511")
        val missingTargetId = UUID.fromString("10000000-0000-4000-8000-000000000511")
        val shirtId = UUID.fromString("10000000-0000-4000-8000-000000000512")
        val shirtAssetId = UUID.fromString("20000000-0000-4000-8000-000000000512")
        val cofShirtLinkId = UUID.fromString("30000000-0000-4000-8000-000000000512")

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
                    Llsd.toXml(
                        mapOf(
                            "FetchInventoryDescendents2" to "http://sim.test/inv",
                            "FetchInventory2" to "http://sim.test/fetch_items",
                        ),
                    ).toByteArray(),
                )

                "http://sim.test/inv" -> {
                    val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                    val folderId = ((req["folders"] as List<*>).first() as Map<*, *>)["folder_id"] as UUID
                    val items = when (folderId) {
                        cofId -> listOf(
                            mapOf(
                                "item_id" to cofShapeLinkId,
                                "parent_id" to cofId,
                                "name" to "Classic Shape",
                                "type" to 24,
                                "inv_type" to 18,
                                "flags" to 0,
                                "asset_id" to shapeTargetId,
                            ),
                            mapOf(
                                "item_id" to cofShirtLinkId,
                                "parent_id" to cofId,
                                "name" to "Existing Shirt",
                                "type" to 24,
                                "inv_type" to 18,
                                "flags" to WearableType.SHIRT.code,
                                "asset_id" to shirtId,
                            ),
                            mapOf(
                                "item_id" to cofOldHudLinkId,
                                "parent_id" to cofId,
                                "name" to "Existing HUD",
                                "type" to 24,
                                "inv_type" to 6,
                                "flags" to 0,
                                "asset_id" to oldHudTargetId,
                            ),
                        )

                        casualOutfitId -> listOf(
                            mapOf(
                                "item_id" to brokenLinkId,
                                "parent_id" to casualOutfitId,
                                "name" to "Broken Jacket Link",
                                "type" to 24,
                                "inv_type" to 18,
                                "flags" to WearableType.JACKET.code,
                                "asset_id" to missingTargetId,
                            ),
                        )

                        else -> emptyList()
                    }
                    HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "folders" to listOf(
                                    mapOf(
                                        "folder_id" to folderId,
                                        "owner_id" to UUID(0, 1),
                                        "version" to 1,
                                        "descendents" to items.size,
                                        "categories" to emptyList<Any>(),
                                        "items" to items,
                                    ),
                                ),
                            ),
                        ).toByteArray(),
                    )
                }

                "http://sim.test/fetch_items" -> HttpResponse(200, Llsd.toXml(mapOf("items" to emptyList<Any>())).toByteArray())

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(http, scope)
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventory2 cap") { it["FetchInventory2"] }
                session.fetchInventoryFolder(cofId)

                sim.inject(
                    buildAgentWearablesUpdatePacket(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 2L,
                        wearables = listOf(
                            Triple(shapeTargetId, shapeAssetId, WearableType.SHAPE.code),
                            Triple(shirtId, shirtAssetId, WearableType.SHIRT.code),
                        ),
                    ),
                )
                val _ = session.wornWearables.awaitStateValue(what = "worn shirt") { it[WearableType.SHIRT] }

                val reqBefore = sim.packets.count { it.first == Msg.AgentWearablesRequest }
                val result = session.wearOutfitFolderResult(casualOutfitId, replace = true)
                assertTrue("Broken-link-only folder must return Failed, got $result", result is OutfitActionResult.Failed)
                val _ = sim.awaitState(what = "AgentWearablesRequest after broken link replace") { f ->
                    f.packets.count { it.first == Msg.AgentWearablesRequest }.takeIf { it > reqBefore }
                }
                assertEquals(shirtId, session.wornWearables.value[WearableType.SHIRT]?.singleOrNull()?.itemId)
                assertEquals(shapeTargetId, session.wornWearables.value[WearableType.SHAPE]?.singleOrNull()?.itemId)
                assertTrue("Broken-link replace must not send AgentIsNowWearing", sim.packets.none { it.first == Msg.AgentIsNowWearing })
                assertTrue("Broken-link replace must not detach COF attachments", sim.packets.none { it.first == Msg.DetachAttachmentIntoInv })
                assertTrue("Broken-link replace must not delete COF links", sim.packets.none { it.first == Msg.RemoveInventoryItem })
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun wearOutfitFolderReplaceDetachesLiveNonCofAttachmentsFromTrackedIdsBodyAndHud(): Unit = runBlocking {
        val trackedExtraAttachmentId = UUID.fromString("10000000-0000-4000-8000-000000000521")
        val liveBodyAttachmentId = UUID.fromString("10000000-0000-4000-8000-000000000522")
        val liveHudAttachmentId = UUID.fromString("10000000-0000-4000-8000-000000000523")

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(testHttp(sim), scope)
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }
                session.fetchInventoryFolder(cofId)

                sim.inject(
                    buildAgentWearablesUpdatePacket(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 2L,
                        wearables = listOf(Triple(shapeTargetId, shapeAssetId, WearableType.SHAPE.code)),
                    ),
                )
                val _ = session.wornWearables.awaitStateValue(what = "worn shape") { it[WearableType.SHAPE] }

                // 1) Non-COF attachment tracked via attachedItemIds (e.g. attached directly without COF entry)
                val trackedItem = InventoryItem(
                    id = trackedExtraAttachmentId,
                    parentId = rootId,
                    name = "Loose Bracelet",
                    assetType = 6,
                    invType = 6,
                    description = "",
                    assetId = UUID.fromString("20000000-0000-4000-8000-000000000521"),
                )
                assertTrue(session.attachInventoryItem(trackedItem, attachmentPt = 0, add = true))

                // 2) Live scene body attachment + HUD attachment + incoming carried-over attachment outside COF
                val selfLocalId = 7001L
                session.scene.putForTest(
                    SimObject(
                        localId = selfLocalId,
                        fullId = sim.agent,
                        pcode = PCode.AVATAR,
                    ),
                )
                session.scene.putForTest(
                    SimObject(
                        localId = 7002L,
                        fullId = UUID.randomUUID(),
                        parentId = selfLocalId,
                        attachmentPoint = 1, // Chest (body attachment)
                        attachItemId = liveBodyAttachmentId,
                    ),
                )
                session.scene.putForTest(
                    SimObject(
                        localId = 7003L,
                        fullId = UUID.randomUUID(),
                        parentId = selfLocalId,
                        attachmentPoint = 35, // HUD Center
                        attachItemId = liveHudAttachmentId,
                    ),
                )
                // Also attach the incoming ring in the live scene; it must NOT be detached on replace.
                session.scene.putForTest(
                    SimObject(
                        localId = 7004L,
                        fullId = UUID.randomUUID(),
                        parentId = selfLocalId,
                        attachmentPoint = 6, // Right Hand
                        attachItemId = newRingTargetId,
                    ),
                )

                val result = session.wearOutfitFolderResult(casualOutfitId, replace = true)
                assertTrue("Valid outfit replace must succeed, got $result", result is OutfitActionResult.Success)

                val expectedDetached = setOf(
                    oldHudTargetId,
                    trackedExtraAttachmentId,
                    liveBodyAttachmentId,
                    liveHudAttachmentId,
                )
                val detachedIds = sim.awaitState(what = "all expected attachments detached") { f ->
                    f.packets
                        .filter { it.first == Msg.DetachAttachmentIntoInv }
                        .map { WireReader(it.second).also { r -> r.uuid() }.uuid() }
                        .takeIf { it.toSet().containsAll(expectedDetached) }
                }
                assertEquals(expectedDetached, detachedIds.toSet())
                assertEquals("Each detached attachment must be sent once", expectedDetached.size, detachedIds.size)
                assertFalse("Incoming outfit attachment must not be detached", newRingTargetId in detachedIds)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun wearFolderOutfitItemsGuardsUnsyncedWearablesButStillAllowsAttachmentOnlyFolders(): Unit = runBlocking {
        val unpackWearableFolderId = UUID.fromString("00000000-0000-4000-8000-000000000531")
        val unpackAttachFolderId = UUID.fromString("00000000-0000-4000-8000-000000000532")
        val shirtId = UUID.fromString("10000000-0000-4000-8000-000000000531")
        val shirtAssetId = UUID.fromString("20000000-0000-4000-8000-000000000531")
        val hatId = UUID.fromString("10000000-0000-4000-8000-000000000532")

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
                    val items = when (folderId) {
                        unpackWearableFolderId -> listOf(
                            mapOf(
                                "item_id" to shirtId,
                                "parent_id" to unpackWearableFolderId,
                                "name" to "Unpacked Shirt",
                                "type" to 5,
                                "inv_type" to 18,
                                "flags" to WearableType.SHIRT.code,
                                "asset_id" to shirtAssetId,
                            ),
                        )

                        unpackAttachFolderId -> listOf(
                            mapOf(
                                "item_id" to hatId,
                                "parent_id" to unpackAttachFolderId,
                                "name" to "Unpacked Mesh Hat",
                                "type" to 6,
                                "inv_type" to 6,
                                "flags" to 0,
                                "asset_id" to UUID.fromString("20000000-0000-4000-8000-000000000532"),
                            ),
                        )

                        else -> emptyList()
                    }
                    HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "folders" to listOf(
                                    mapOf(
                                        "folder_id" to folderId,
                                        "owner_id" to UUID(0, 1),
                                        "version" to 1,
                                        "descendents" to items.size,
                                        "categories" to emptyList<Any>(),
                                        "items" to items,
                                    ),
                                ),
                            ),
                        ).toByteArray(),
                    )
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(http, scope)
                val notices = session.notices.recordIn(scope)
                val folders = skeletonFolders() +
                    InventoryFolder(unpackWearableFolderId, rootId, "Unpacked Shirt Box", -1, 1) +
                    InventoryFolder(unpackAttachFolderId, rootId, "Unpacked Hat Box", -1, 1)
                session.connect(buildLogin(sim).copy(inventorySkeleton = folders))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }
                // Wait for initial login AgentWearablesRequest, but do NOT inject AgentWearablesUpdate.
                val _ = sim.awaitPacket(Msg.AgentWearablesRequest)
                session.fetchInventoryFolder(unpackWearableFolderId)
                session.fetchInventoryFolder(unpackAttachFolderId)

                val reqCountBefore = sim.packets.count { it.first == Msg.AgentWearablesRequest }
                val linkCountBefore = sim.packets.count { it.first == Msg.LinkInventoryItem }
                val wearableDispatched = session.wearFolderOutfitItems(unpackWearableFolderId)
                assertEquals("Unsynced wearable folder must not dispatch wearables", 0, wearableDispatched)
                val _ = sim.awaitState(what = "AgentWearablesRequest after unsynced folder") { f ->
                    f.packets.count { it.first == Msg.AgentWearablesRequest }.takeIf { it > reqCountBefore }
                }
                val _ = notices.awaitStateValue(what = "error notice for unsynced wearables") { list ->
                    list.filterIsInstance<ViewerNotice.Error>().firstOrNull()
                }
                assertTrue("_wornWearables must remain untouched before sync", session.wornWearables.value.isEmpty())
                assertTrue("Must not send AgentIsNowWearing before sync", sim.packets.none { it.first == Msg.AgentIsNowWearing })
                assertEquals(
                    "Must not enqueue COF links for skipped unsynced wearables",
                    linkCountBefore,
                    sim.packets.count { it.first == Msg.LinkInventoryItem },
                )

                // Attachment-only folder must still work before wearable sync completes.
                val attachDispatched = session.wearFolderOutfitItems(unpackAttachFolderId)
                assertEquals(1, attachDispatched)
                val _ = sim.awaitPacket(Msg.RezMultipleAttachmentsFromInv)
                assertTrue(hatId in session.wornAttachmentIds.value)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun attachmentOnlyOutfitReplaceBeforeWearablesSyncFailsRequestsWearablesAndPreservesShapeLink(): Unit = runBlocking {
        val attachmentOnlyFolderId = UUID.fromString("00000000-0000-4000-8000-000000000621")
        val meshHudId = UUID.fromString("10000000-0000-4000-8000-000000000621")
        val meshHudAssetId = UUID.fromString("20000000-0000-4000-8000-000000000621")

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
                    val folderReqs = req["folders"] as List<*>
                    val responseFolders = folderReqs.map { entry ->
                        val folderId = (entry as Map<*, *>)["folder_id"] as UUID
                        val items = when (folderId) {
                            cofId -> listOf(
                                mapOf(
                                    "item_id" to cofShapeLinkId,
                                    "parent_id" to cofId,
                                    "name" to "Classic Shape",
                                    "type" to 24,
                                    "inv_type" to 18,
                                    "flags" to 0,
                                    "asset_id" to shapeTargetId,
                                ),
                            )

                            attachmentOnlyFolderId -> listOf(
                                mapOf(
                                    "item_id" to meshHudId,
                                    "parent_id" to attachmentOnlyFolderId,
                                    "name" to "Mesh HUD",
                                    "type" to 6,
                                    "inv_type" to 6,
                                    "flags" to 0,
                                    "asset_id" to meshHudAssetId,
                                ),
                            )

                            else -> emptyList()
                        }
                        mapOf(
                            "folder_id" to folderId,
                            "owner_id" to UUID(0, 1),
                            "version" to 1,
                            "descendents" to items.size,
                            "categories" to emptyList<Any>(),
                            "items" to items,
                        )
                    }
                    HttpResponse(200, Llsd.toXml(mapOf("folders" to responseFolders)).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(http, scope)
                val folders = skeletonFolders() +
                    InventoryFolder(attachmentOnlyFolderId, myOutfitsId, "Attachment Only Outfit", -1, 1)
                session.connect(buildLogin(sim).copy(inventorySkeleton = folders))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }
                session.fetchInventoryFolder(cofId)

                val result = session.wearOutfitFolderResult(attachmentOnlyFolderId, replace = true)
                assertTrue("Attachment-only replace before AgentWearablesUpdate must fail, got $result", result is OutfitActionResult.Failed)
                val _ = sim.awaitPacket(Msg.AgentWearablesRequest)
                assertTrue(
                    "Must not send RemoveInventoryItem for COF SHAPE link before wearable sync",
                    sim.packets.none { it.first == Msg.RemoveInventoryItem },
                )
                assertTrue(
                    "COF SHAPE link must remain in local inventory",
                    session.inventory.value.items[cofId].orEmpty().any { it.id == cofShapeLinkId },
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun attachmentOnlyOutfitReplaceAfterWearablesSyncPreservesUnloadedZeroFlagShapeLink(): Unit = runBlocking {
        val attachmentOnlyFolderId = UUID.fromString("00000000-0000-4000-8000-000000000622")
        val meshHudId = UUID.fromString("10000000-0000-4000-8000-000000000622")
        val meshHudAssetId = UUID.fromString("20000000-0000-4000-8000-000000000622")
        val staleShirtLinkId = UUID.fromString("30000000-0000-4000-8000-000000000622")
        val staleShirtTargetId = UUID.fromString("10000000-0000-4000-8000-000000000623")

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
                    val folderReqs = req["folders"] as List<*>
                    val responseFolders = folderReqs.map { entry ->
                        val folderId = (entry as Map<*, *>)["folder_id"] as UUID
                        val items = when (folderId) {
                            cofId -> listOf(
                                mapOf(
                                    "item_id" to cofShapeLinkId,
                                    "parent_id" to cofId,
                                    "name" to "Classic Shape",
                                    "type" to 24,
                                    "inv_type" to 18,
                                    "flags" to 0,
                                    "asset_id" to shapeTargetId,
                                ),
                                mapOf(
                                    "item_id" to staleShirtLinkId,
                                    "parent_id" to cofId,
                                    "name" to "Old Zero-Flag Shirt",
                                    "type" to 24,
                                    "inv_type" to 18,
                                    "flags" to 0,
                                    "asset_id" to staleShirtTargetId,
                                ),
                            )

                            attachmentOnlyFolderId -> listOf(
                                mapOf(
                                    "item_id" to meshHudId,
                                    "parent_id" to attachmentOnlyFolderId,
                                    "name" to "Mesh HUD",
                                    "type" to 6,
                                    "inv_type" to 6,
                                    "flags" to 0,
                                    "asset_id" to meshHudAssetId,
                                ),
                            )

                            else -> emptyList()
                        }
                        mapOf(
                            "folder_id" to folderId,
                            "owner_id" to UUID(0, 1),
                            "version" to 1,
                            "descendents" to items.size,
                            "categories" to emptyList<Any>(),
                            "items" to items,
                        )
                    }
                    HttpResponse(200, Llsd.toXml(mapOf("folders" to responseFolders)).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(http, scope)
                val folders = skeletonFolders() +
                    InventoryFolder(attachmentOnlyFolderId, myOutfitsId, "Attachment Only Outfit", -1, 1)
                session.connect(buildLogin(sim).copy(inventorySkeleton = folders))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }
                session.fetchInventoryFolder(cofId)

                sim.inject(
                    buildAgentWearablesUpdatePacket(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 1L,
                        wearables = listOf(Triple(shapeTargetId, shapeAssetId, WearableType.SHAPE.code)),
                    ),
                )
                val _ = session.wornWearables.awaitStateValue(what = "worn shape") { it[WearableType.SHAPE] }

                val result = session.wearOutfitFolderResult(attachmentOnlyFolderId, replace = true)
                assertTrue("Attachment-only replace after sync must succeed, got $result", result.isSuccess)
                val removedIds = sim.awaitState(what = "RemoveInventoryItem for stale zero-flag shirt") { f ->
                    val ids = f.packets
                        .filter { it.first == Msg.RemoveInventoryItem }
                        .flatMap { decodeRemoveInventoryItem(it.second) }
                        .toSet()
                    ids.takeIf { staleShirtLinkId in it }
                }
                assertTrue("Stale zero-flag shirt COF link must be removed", staleShirtLinkId in removedIds)
                assertFalse("Unloaded zero-flag SHAPE COF link must be preserved", cofShapeLinkId in removedIds)
                assertTrue(
                    "SHAPE COF link must remain in local inventory",
                    session.inventory.value.items[cofId].orEmpty().any { it.id == cofShapeLinkId },
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun wearOutfitFolderReplaceRetriesCofSeparatelyWhenCombinedFetchFails(): Unit = runBlocking {
        val staleShirtLinkId = UUID.fromString("30000000-0000-4000-8000-000000000624")
        val staleShirtTargetId = UUID.fromString("10000000-0000-4000-8000-000000000624")
        val newJacketId = UUID.fromString("10000000-0000-4000-8000-000000000625")
        val newJacketAssetId = UUID.fromString("20000000-0000-4000-8000-000000000625")
        val fetchRequests = java.util.concurrent.CopyOnWriteArrayList<List<UUID>>()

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
                    val requestedIds = (req["folders"] as List<*>).map { (it as Map<*, *>)["folder_id"] as UUID }
                    fetchRequests += requestedIds
                    if (requestedIds.size > 1) {
                        HttpResponse(500, "combined fetch failed".toByteArray())
                    } else {
                        val folderId = requestedIds.single()
                        val items = when (folderId) {
                            cofId -> listOf(
                                mapOf(
                                    "item_id" to cofShapeLinkId,
                                    "parent_id" to cofId,
                                    "name" to "Classic Shape",
                                    "type" to 24,
                                    "inv_type" to 18,
                                    "flags" to 0,
                                    "asset_id" to shapeTargetId,
                                ),
                                mapOf(
                                    "item_id" to staleShirtLinkId,
                                    "parent_id" to cofId,
                                    "name" to "Stale Shirt",
                                    "type" to 24,
                                    "inv_type" to 18,
                                    "flags" to WearableType.SHIRT.code,
                                    "asset_id" to staleShirtTargetId,
                                ),
                            )

                            casualOutfitId -> listOf(
                                mapOf(
                                    "item_id" to newJacketId,
                                    "parent_id" to casualOutfitId,
                                    "name" to "New Jacket",
                                    "type" to 5,
                                    "inv_type" to 18,
                                    "flags" to WearableType.JACKET.code,
                                    "asset_id" to newJacketAssetId,
                                ),
                            )

                            else -> emptyList()
                        }
                        HttpResponse(
                            200,
                            Llsd.toXml(
                                mapOf(
                                    "folders" to listOf(
                                        mapOf(
                                            "folder_id" to folderId,
                                            "owner_id" to UUID(0, 1),
                                            "version" to 1,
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

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(http, scope)
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }
                sim.inject(
                    buildAgentWearablesUpdatePacket(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 1L,
                        wearables = listOf(Triple(shapeTargetId, shapeAssetId, WearableType.SHAPE.code)),
                    ),
                )
                val _ = session.wornWearables.awaitStateValue(what = "worn shape") { it[WearableType.SHAPE] }

                // Both casualOutfitId and cofId are unloaded initially.
                assertFalse(casualOutfitId in session.inventory.value.loaded)
                assertFalse(cofId in session.inventory.value.loaded)

                val result = session.wearOutfitFolderResult(casualOutfitId, replace = true)
                assertTrue("Outfit replace must succeed after separate fallback fetches, got $result", result.isSuccess)
                assertTrue("Combined fetch must be attempted first", fetchRequests.any { it == listOf(casualOutfitId, cofId) })
                assertTrue("Outfit folder must be retried separately", fetchRequests.any { it == listOf(casualOutfitId) })
                assertTrue("COF must be retried separately", fetchRequests.any { it == listOf(cofId) })
                assertTrue("COF must be loaded after fallback", cofId in session.inventory.value.loaded)

                val removedIds = sim.awaitState(what = "RemoveInventoryItem for stale shirt after fallback COF load") { f ->
                    val ids = f.packets
                        .filter { it.first == Msg.RemoveInventoryItem }
                        .flatMap { decodeRemoveInventoryItem(it.second) }
                        .toSet()
                    ids.takeIf { staleShirtLinkId in it }
                }
                assertTrue("Stale shirt link must be removed once COF loads via fallback", staleShirtLinkId in removedIds)
                assertFalse("SHAPE link must be preserved", cofShapeLinkId in removedIds)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun wearOutfitFolderReplaceSkipsDestructiveRemovalAndReportsErrorWhenCofRetryFails(): Unit = runBlocking {
        val newJacketId = UUID.fromString("10000000-0000-4000-8000-000000000626")
        val newJacketAssetId = UUID.fromString("20000000-0000-4000-8000-000000000626")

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
                    val requestedIds = (req["folders"] as List<*>).map { (it as Map<*, *>)["folder_id"] as UUID }
                    if (cofId in requestedIds) {
                        HttpResponse(500, "COF unavailable".toByteArray())
                    } else {
                        HttpResponse(
                            200,
                            Llsd.toXml(
                                mapOf(
                                    "folders" to listOf(
                                        mapOf(
                                            "folder_id" to casualOutfitId,
                                            "owner_id" to UUID(0, 1),
                                            "version" to 1,
                                            "descendents" to 1,
                                            "categories" to emptyList<Any>(),
                                            "items" to listOf(
                                                mapOf(
                                                    "item_id" to newJacketId,
                                                    "parent_id" to casualOutfitId,
                                                    "name" to "New Jacket",
                                                    "type" to 5,
                                                    "inv_type" to 18,
                                                    "flags" to WearableType.JACKET.code,
                                                    "asset_id" to newJacketAssetId,
                                                ),
                                            ),
                                        ),
                                    ),
                                ),
                            ).toByteArray(),
                        )
                    }
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(http, scope)
                val notices = session.notices.recordIn(scope)
                session.connect(buildLogin(sim))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }
                sim.inject(
                    buildAgentWearablesUpdatePacket(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 1L,
                        wearables = listOf(Triple(shapeTargetId, shapeAssetId, WearableType.SHAPE.code)),
                    ),
                )
                val _ = session.wornWearables.awaitStateValue(what = "worn shape") { it[WearableType.SHAPE] }

                val _ = session.wearOutfitFolderResult(casualOutfitId, replace = true)
                val err = notices.awaitStateValue(what = "COF load sync error notice") { list ->
                    list.filterIsInstance<ViewerNotice.Error>().firstOrNull { it.text.contains("Current Outfit Folder") }
                }
                assertTrue(err.text.contains("Current Outfit Folder"))
                assertTrue(
                    "Must skip destructive link removal when COF fails to load",
                    sim.packets.none { it.first == Msg.RemoveInventoryItem },
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun wearOutfitFolderResultLoadsNestedSubfoldersLinksAndSyncsGesturesToCof(): Unit = runBlocking {
        val nestedOutfitId = UUID.fromString("00000000-0000-4000-8000-000000000601")
        val clothesSubId = UUID.fromString("00000000-0000-4000-8000-000000000602")
        val gesturesSubId = UUID.fromString("00000000-0000-4000-8000-000000000603")
        val sharedAccFolderId = UUID.fromString("00000000-0000-4000-8000-000000000604")

        val jacketId = UUID.fromString("10000000-0000-4000-8000-000000000601")
        val jacketAssetId = UUID.fromString("20000000-0000-4000-8000-000000000601")
        val braceletId = UUID.fromString("10000000-0000-4000-8000-000000000602")
        val braceletAssetId = UUID.fromString("20000000-0000-4000-8000-000000000602")
        val waveGestureId = UUID.fromString("10000000-0000-4000-8000-000000000603")
        val waveGestureAssetId = UUID.fromString("20000000-0000-4000-8000-000000000603")
        val sharedLinkId = UUID.fromString("30000000-0000-4000-8000-000000000604")
        val cycleLinkId = UUID.fromString("30000000-0000-4000-8000-000000000605")

        val gestureAssetPayload = "2\n0\n0\n/wave\nWaves hello!\n1\n2\nHello everyone!\n0\n".toByteArray(Charsets.UTF_8)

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
            ): HttpResponse = when {
                url == "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "FetchInventoryDescendents2" to "http://sim.test/inv",
                            "ViewerAsset" to "http://sim.test/asset",
                        ),
                    ).toByteArray(),
                )

                url == "http://sim.test/inv" -> {
                    val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                    val requestedFolders = (req["folders"] as List<*>).map { (it as Map<*, *>)["folder_id"] as UUID }
                    val folderResponses = requestedFolders.map { fid ->
                        val (cats, items) = when (fid) {
                            nestedOutfitId -> listOf(
                                mapOf("folder_id" to clothesSubId, "parent_id" to nestedOutfitId, "name" to "Clothes", "type_default" to -1, "version" to 1),
                                mapOf("folder_id" to gesturesSubId, "parent_id" to nestedOutfitId, "name" to "Gestures", "type_default" to -1, "version" to 1),
                            ) to listOf(
                                mapOf(
                                    "item_id" to sharedLinkId,
                                    "parent_id" to nestedOutfitId,
                                    "name" to "Shared Accessories Link",
                                    "type" to 25,
                                    "inv_type" to 8,
                                    "flags" to 0,
                                    "asset_id" to sharedAccFolderId,
                                ),
                            )

                            clothesSubId -> emptyList<Map<String, Any>>() to listOf(
                                mapOf(
                                    "item_id" to jacketId,
                                    "parent_id" to clothesSubId,
                                    "name" to "Leather Jacket",
                                    "type" to 5,
                                    "inv_type" to 18,
                                    "flags" to WearableType.JACKET.code,
                                    "asset_id" to jacketAssetId,
                                ),
                            )

                            gesturesSubId -> emptyList<Map<String, Any>>() to listOf(
                                mapOf(
                                    "item_id" to waveGestureId,
                                    "parent_id" to gesturesSubId,
                                    "name" to "Outfit Wave",
                                    "type" to 21,
                                    "inv_type" to 20,
                                    "flags" to 0,
                                    "asset_id" to waveGestureAssetId,
                                ),
                            )

                            sharedAccFolderId -> emptyList<Map<String, Any>>() to listOf(
                                mapOf(
                                    "item_id" to braceletId,
                                    "parent_id" to sharedAccFolderId,
                                    "name" to "Silver Bracelet",
                                    "type" to 6,
                                    "inv_type" to 6,
                                    "flags" to 0,
                                    "asset_id" to braceletAssetId,
                                ),
                                mapOf(
                                    "item_id" to cycleLinkId,
                                    "parent_id" to sharedAccFolderId,
                                    "name" to "Back To Outfit Cycle",
                                    "type" to 25,
                                    "inv_type" to 8,
                                    "flags" to 0,
                                    "asset_id" to nestedOutfitId,
                                ),
                            )

                            else -> emptyList<Map<String, Any>>() to emptyList()
                        }
                        mapOf(
                            "folder_id" to fid,
                            "owner_id" to UUID(0, 1),
                            "version" to 1,
                            "descendents" to cats.size + items.size,
                            "categories" to cats,
                            "items" to items,
                        )
                    }
                    HttpResponse(200, Llsd.toXml(mapOf("folders" to folderResponses)).toByteArray())
                }

                url.startsWith("http://sim.test/asset") && "gesture_id=$waveGestureAssetId" in url ->
                    HttpResponse(200, gestureAssetPayload)

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(http, scope)
                val folders = skeletonFolders() +
                    InventoryFolder(nestedOutfitId, myOutfitsId, "Marketplace Box", -1, 1) +
                    InventoryFolder(sharedAccFolderId, rootId, "Shared Accessories", -1, 1)
                session.connect(buildLogin(sim).copy(inventorySkeleton = folders))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }
                syncEmptyInitialWearables(sim, session)

                val result = session.wearOutfitFolderResult(nestedOutfitId, replace = true)
                assertTrue("Nested outfit wear must succeed, got $result", result is OutfitActionResult.Success)
                assertEquals(3, (result as OutfitActionResult.Success).itemCount)

                // Wearable and attachment equipped
                assertTrue(session.wornWearables.value[WearableType.JACKET]?.any { it.itemId == jacketId } == true)
                assertTrue(braceletId in session.wornAttachmentIds.value)

                // Batched ActivateGestures packet sent with waveGestureId -> waveGestureAssetId
                val activatePayload = sim.awaitPacket(Msg.ActivateGestures)
                val ar = WireReader(activatePayload)
                ar.uuid() // agentId
                ar.uuid() // sessionId
                ar.u32() // flags
                val count = ar.u8()
                assertEquals(1, count)
                assertEquals(waveGestureId, ar.uuid())
                assertEquals(waveGestureAssetId, ar.uuid())

                // Active gesture recorded and asset loaded asynchronously
                val loadedGesture = session.activeGestures.awaitStateValue(what = "loaded wave gesture") { list ->
                    list.firstOrNull { it.itemId == waveGestureId && it.loaded }
                }
                assertEquals("/wave", loadedGesture.trigger)

                // COF received an AT_LINK (assetType=24, invType=20) targeting waveGestureId
                val gestureCofLink = sim.awaitState(what = "COF gesture link packet") { f ->
                    f.packets
                        .filter { it.first == Msg.LinkInventoryItem }
                        .mapNotNull { (_, payload) ->
                            val r = WireReader(payload)
                            r.uuid() // agentId
                            r.uuid() // sessionId
                            r.u32() // callbackId
                            val folder = r.uuid()
                            r.uuid() // transactionId
                            val target = r.uuid()
                            val aType = r.s8()
                            val invType = r.s8()
                            if (folder == cofId && target == waveGestureId) Triple(target, aType, invType) else null
                        }
                        .firstOrNull()
                }
                assertEquals(ViewerSession.AT_LINK, gestureCofLink.second)
                assertEquals(20, gestureCofLink.third)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun wearOutfitFolderResultReplaceDeactivatesStaleCofGesturesPreservingCarriedOverAndNonCof(): Unit = runBlocking {
        val nextOutfitId = UUID.fromString("00000000-0000-4000-8000-000000000611")
        val staleGestureId = UUID.fromString("10000000-0000-4000-8000-000000000611")
        val staleGestureAssetId = UUID.fromString("20000000-0000-4000-8000-000000000611")
        val carriedGestureId = UUID.fromString("10000000-0000-4000-8000-000000000612")
        val carriedGestureAssetId = UUID.fromString("20000000-0000-4000-8000-000000000612")
        val newGestureId = UUID.fromString("10000000-0000-4000-8000-000000000613")
        val newGestureAssetId = UUID.fromString("20000000-0000-4000-8000-000000000613")
        val personalGestureId = UUID.fromString("10000000-0000-4000-8000-000000000614")
        val personalGestureAssetId = UUID.fromString("20000000-0000-4000-8000-000000000614")

        val cofStaleGestureLinkId = UUID.fromString("30000000-0000-4000-8000-000000000611")
        val cofCarriedGestureLinkId = UUID.fromString("30000000-0000-4000-8000-000000000612")
        val outfitCarriedLinkId = UUID.fromString("30000000-0000-4000-8000-000000000613")
        val outfitNewLinkId = UUID.fromString("30000000-0000-4000-8000-000000000614")
        val gesturesLibraryId = UUID.fromString("00000000-0000-4000-8000-000000000615")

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
                    val requestedFolders = (req["folders"] as List<*>).map { (it as Map<*, *>)["folder_id"] as UUID }
                    val folderResponses = requestedFolders.map { fid ->
                        val items = when (fid) {
                            cofId -> listOf(
                                mapOf(
                                    "item_id" to cofStaleGestureLinkId,
                                    "parent_id" to cofId,
                                    "name" to "Old Outfit Dance",
                                    "type" to 24,
                                    "inv_type" to 20,
                                    "flags" to 0,
                                    "asset_id" to staleGestureId,
                                ),
                                mapOf(
                                    "item_id" to cofCarriedGestureLinkId,
                                    "parent_id" to cofId,
                                    "name" to "Carried Bow",
                                    "type" to 24,
                                    "inv_type" to 20,
                                    "flags" to 0,
                                    "asset_id" to carriedGestureId,
                                ),
                            )

                            gesturesLibraryId -> listOf(
                                mapOf(
                                    "item_id" to staleGestureId,
                                    "parent_id" to gesturesLibraryId,
                                    "name" to "Old Outfit Dance",
                                    "type" to 21,
                                    "inv_type" to 20,
                                    "flags" to 0,
                                    "asset_id" to staleGestureAssetId,
                                ),
                                mapOf(
                                    "item_id" to carriedGestureId,
                                    "parent_id" to gesturesLibraryId,
                                    "name" to "Carried Bow",
                                    "type" to 21,
                                    "inv_type" to 20,
                                    "flags" to 0,
                                    "asset_id" to carriedGestureAssetId,
                                ),
                                mapOf(
                                    "item_id" to newGestureId,
                                    "parent_id" to gesturesLibraryId,
                                    "name" to "New Cheer",
                                    "type" to 21,
                                    "inv_type" to 20,
                                    "flags" to 0,
                                    "asset_id" to newGestureAssetId,
                                ),
                                mapOf(
                                    "item_id" to personalGestureId,
                                    "parent_id" to gesturesLibraryId,
                                    "name" to "Personal Laugh",
                                    "type" to 21,
                                    "inv_type" to 20,
                                    "flags" to 0,
                                    "asset_id" to personalGestureAssetId,
                                ),
                            )

                            nextOutfitId -> listOf(
                                mapOf(
                                    "item_id" to outfitCarriedLinkId,
                                    "parent_id" to nextOutfitId,
                                    "name" to "Carried Bow",
                                    "type" to 24,
                                    "inv_type" to 20,
                                    "flags" to 0,
                                    "asset_id" to carriedGestureId,
                                ),
                                mapOf(
                                    "item_id" to outfitNewLinkId,
                                    "parent_id" to nextOutfitId,
                                    "name" to "New Cheer",
                                    "type" to 24,
                                    "inv_type" to 20,
                                    "flags" to 0,
                                    "asset_id" to newGestureId,
                                ),
                            )

                            else -> emptyList()
                        }
                        mapOf(
                            "folder_id" to fid,
                            "owner_id" to UUID(0, 1),
                            "version" to 1,
                            "descendents" to items.size,
                            "categories" to emptyList<Any>(),
                            "items" to items,
                        )
                    }
                    HttpResponse(200, Llsd.toXml(mapOf("folders" to folderResponses)).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(http, scope)
                val folders = skeletonFolders() +
                    InventoryFolder(nextOutfitId, myOutfitsId, "Gesture Outfit", -1, 1) +
                    InventoryFolder(gesturesLibraryId, rootId, "Gestures", 21, 1)
                session.connect(
                    buildLogin(sim).copy(
                        inventorySkeleton = folders,
                        activeGestures = listOf(
                            staleGestureId to staleGestureAssetId,
                            carriedGestureId to carriedGestureAssetId,
                            personalGestureId to personalGestureAssetId,
                        ),
                    ),
                )
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }
                syncEmptyInitialWearables(sim, session)
                session.fetchInventoryFolder(gesturesLibraryId)

                val result = session.wearOutfitFolderResult(nextOutfitId, replace = true)
                assertTrue("Gesture-only outfit replacement must succeed, got $result", result is OutfitActionResult.Success)

                // Stale COF gesture and unlinked active gesture are both deactivated via DeactivateGestures; carried-over stays untouched
                val deactivatePayload = sim.awaitPacket(Msg.DeactivateGestures)
                val dr = WireReader(deactivatePayload)
                dr.uuid() // agentId
                dr.uuid() // sessionId
                dr.u32() // flags
                val deactivatedCount = dr.u8()
                assertEquals(2, deactivatedCount)
                val deactivatedIds = (0 until deactivatedCount).map {
                    val id = dr.uuid()
                    dr.u32() // gestureFlags
                    id
                }.toSet()
                assertEquals(setOf(staleGestureId, personalGestureId), deactivatedIds)

                // Active gestures state updated properly
                val activeIds = session.activeGestures.value.map { it.itemId }.toSet()
                assertFalse("Stale COF gesture must be removed", staleGestureId in activeIds)
                assertFalse("Unlinked active gesture must be deactivated on outfit replace", personalGestureId in activeIds)
                assertTrue("Carried-over COF gesture must stay active", carriedGestureId in activeIds)
                assertTrue("New outfit gesture must be active", newGestureId in activeIds)

                // Stale COF link deleted
                val deletedLinkId = sim.awaitState(what = "RemoveInventoryItem for stale COF gesture link") { f ->
                    f.packets
                        .filter { it.first == Msg.RemoveInventoryItem }
                        .flatMap { decodeRemoveInventoryItem(it.second) }
                        .firstOrNull { it == cofStaleGestureLinkId }
                }
                assertEquals(cofStaleGestureLinkId, deletedLinkId)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun wearOutfitFolderResultRejectsNonWearableAndBrokenGestureSubfoldersWithoutStripping(): Unit = runBlocking {
        val trashId = UUID.fromString("00000000-0000-4000-8000-000000000014")
        val nonWearableOutfitId = UUID.fromString("00000000-0000-4000-8000-000000000621")
        val nonWearableSubId = UUID.fromString("00000000-0000-4000-8000-000000000622")
        val brokenGestureOutfitId = UUID.fromString("00000000-0000-4000-8000-000000000623")
        val existingShirtId = UUID.fromString("10000000-0000-4000-8000-000000000621")
        val existingShirtAssetId = UUID.fromString("20000000-0000-4000-8000-000000000621")
        val existingGestureId = UUID.fromString("10000000-0000-4000-8000-000000000622")
        val existingGestureAssetId = UUID.fromString("20000000-0000-4000-8000-000000000622")
        val trashedGestureId = UUID.fromString("10000000-0000-4000-8000-000000000623")
        val missingGestureTargetId = UUID.fromString("10000000-0000-4000-8000-000000000624")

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
                    val requestedFolders = (req["folders"] as List<*>).map { (it as Map<*, *>)["folder_id"] as UUID }
                    val folderResponses = requestedFolders.map { fid ->
                        val (cats, items) = when (fid) {
                            nonWearableOutfitId -> listOf(
                                mapOf("folder_id" to nonWearableSubId, "parent_id" to nonWearableOutfitId, "name" to "Docs", "type_default" to -1, "version" to 1),
                            ) to emptyList()

                            nonWearableSubId -> emptyList<Map<String, Any>>() to listOf(
                                mapOf(
                                    "item_id" to UUID.randomUUID(),
                                    "parent_id" to nonWearableSubId,
                                    "name" to "Readme Notecard",
                                    "type" to 7,
                                    "inv_type" to 7,
                                    "flags" to 0,
                                    "asset_id" to UUID.randomUUID(),
                                ),
                            )

                            brokenGestureOutfitId -> emptyList<Map<String, Any>>() to listOf(
                                mapOf(
                                    "item_id" to UUID.randomUUID(),
                                    "parent_id" to brokenGestureOutfitId,
                                    "name" to "Missing Gesture Link",
                                    "type" to 24,
                                    "inv_type" to 20,
                                    "flags" to 0,
                                    "asset_id" to missingGestureTargetId,
                                ),
                                mapOf(
                                    "item_id" to UUID.randomUUID(),
                                    "parent_id" to brokenGestureOutfitId,
                                    "name" to "Trashed Gesture Link",
                                    "type" to 24,
                                    "inv_type" to 20,
                                    "flags" to 0,
                                    "asset_id" to trashedGestureId,
                                ),
                            )

                            trashId -> emptyList<Map<String, Any>>() to listOf(
                                mapOf(
                                    "item_id" to trashedGestureId,
                                    "parent_id" to trashId,
                                    "name" to "Trashed Gesture",
                                    "type" to 21,
                                    "inv_type" to 20,
                                    "flags" to 0,
                                    "asset_id" to UUID.randomUUID(),
                                ),
                            )

                            cofId -> emptyList<Map<String, Any>>() to listOf(
                                mapOf(
                                    "item_id" to UUID.randomUUID(),
                                    "parent_id" to cofId,
                                    "name" to "Existing Shirt",
                                    "type" to 24,
                                    "inv_type" to 18,
                                    "flags" to WearableType.SHIRT.code,
                                    "asset_id" to existingShirtId,
                                ),
                                mapOf(
                                    "item_id" to UUID.randomUUID(),
                                    "parent_id" to cofId,
                                    "name" to "Existing Gesture",
                                    "type" to 24,
                                    "inv_type" to 20,
                                    "flags" to 0,
                                    "asset_id" to existingGestureId,
                                ),
                            )

                            else -> emptyList<Map<String, Any>>() to emptyList()
                        }
                        mapOf(
                            "folder_id" to fid,
                            "owner_id" to UUID(0, 1),
                            "version" to 1,
                            "descendents" to cats.size + items.size,
                            "categories" to cats,
                            "items" to items,
                        )
                    }
                    HttpResponse(200, Llsd.toXml(mapOf("folders" to folderResponses)).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(http, scope)
                val folders = skeletonFolders() +
                    InventoryFolder(trashId, rootId, "Trash", 14, 1) +
                    InventoryFolder(nonWearableOutfitId, myOutfitsId, "Notecards Only", -1, 1) +
                    InventoryFolder(brokenGestureOutfitId, myOutfitsId, "Broken Gestures", -1, 1)
                session.connect(
                    buildLogin(sim).copy(
                        inventorySkeleton = folders,
                        activeGestures = listOf(existingGestureId to existingGestureAssetId),
                    ),
                )
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }
                val _ = sim.awaitPacket(Msg.AgentWearablesRequest)
                val wearablesPacket = WireWriter()
                    .uuid(sim.agent)
                    .uuid(UUID.randomUUID())
                    .u32(1L)
                    .u8(1)
                    .uuid(existingShirtId)
                    .uuid(existingShirtAssetId)
                    .u8(WearableType.SHIRT.code)
                sim.inject(Outgoing(Msg.AgentWearablesUpdate, wearablesPacket.toByteArray(), true))
                val _ = session.wornWearables.awaitStateValue(what = "initial worn shirt") { it[WearableType.SHIRT]?.firstOrNull() }
                session.fetchInventoryFolder(trashId)

                val nonWearableResult = session.wearOutfitFolderResult(nonWearableOutfitId, replace = true)
                assertTrue("Non-wearable subfolder outfit must fail, got $nonWearableResult", nonWearableResult is OutfitActionResult.Failed)

                val brokenResult = session.wearOutfitFolderResult(brokenGestureOutfitId, replace = true)
                assertTrue("Broken/trashed gesture-only outfit must fail, got $brokenResult", brokenResult is OutfitActionResult.Failed)

                // Existing shirt and gesture must remain untouched and no DeactivateGestures sent
                assertTrue(session.wornWearables.value[WearableType.SHIRT]?.any { it.itemId == existingShirtId } == true)
                assertTrue(session.activeGestures.value.any { it.itemId == existingGestureId })
                assertTrue(sim.packets.none { it.first == Msg.DeactivateGestures })
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun batchedGestureHelpersChunkUdpPacketsAt255Entries(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(testHttp(sim), scope)
                session.connect(buildLogin(sim).copy(inventorySkeleton = skeletonFolders()))
                val _ = sim.awaitPacket(Msg.CompleteAgentMovement)

                val gestures = (1..260).map { idx ->
                    InventoryItem(
                        id = UUID(0x1000L, idx.toLong()),
                        parentId = rootId,
                        name = "Gesture $idx",
                        assetType = ViewerSession.AT_GESTURE,
                        invType = 20,
                        description = "",
                        assetId = UUID(0x2000L, idx.toLong()),
                    )
                }

                val activated = session.activateGesturesBatch(gestures)
                assertEquals(260, activated.size)
                assertEquals(260, session.activeGestures.value.size)

                val activateCounts = sim.awaitState(what = "2 chunked ActivateGestures packets") { f ->
                    val packets = f.packets.filter { it.first == Msg.ActivateGestures }
                    if (packets.size >= 2) {
                        packets.map { (_, payload) ->
                            val r = WireReader(payload)
                            r.uuid()
                            r.uuid()
                            r.u32()
                            r.u8()
                        }
                    } else {
                        null
                    }
                }
                assertEquals(listOf(255, 5), activateCounts)

                session.deactivateGesturesBatch(gestures.map { it.id })
                assertTrue(session.activeGestures.value.isEmpty())

                val deactivateCounts = sim.awaitState(what = "2 chunked DeactivateGestures packets") { f ->
                    val packets = f.packets.filter { it.first == Msg.DeactivateGestures }
                    if (packets.size >= 2) {
                        packets.map { (_, payload) ->
                            val r = WireReader(payload)
                            r.uuid()
                            r.uuid()
                            r.u32()
                            r.u8()
                        }
                    } else {
                        null
                    }
                }
                assertEquals(listOf(255, 5), deactivateCounts)
            } finally {
                scope.cancel()
            }
        }
    }

    private fun gestureAssetPayload(trigger: String): ByteArray = "2\n0\n0\n$trigger\n\n0\n".toByteArray(Charsets.UTF_8)

    @Test
    fun activateGesturesBatchLoadsAssetsInParallelWithSingleCommit(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val gestureCount = 18
                val perRequestDelayMs = 60L
                val inFlight = AtomicInteger(0)
                val maxConcurrent = AtomicInteger(0)
                val requestCounts = ConcurrentHashMap<String, AtomicInteger>()

                val http = object : Http {
                    override suspend fun get(
                        url: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ) = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

                    override suspend fun post(
                        url: String,
                        body: ByteArray,
                        contentType: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ) = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

                    override suspend fun request(
                        method: String,
                        url: String,
                        body: ByteArray?,
                        contentType: String?,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse = when {
                        url == "http://sim.test/seed" -> HttpResponse(
                            200,
                            Llsd.toXml(mapOf("ViewerAsset" to "http://sim.test/asset")).toByteArray(),
                        )

                        url.startsWith("http://sim.test/asset?gesture_id=") -> {
                            val assetId = url.substringAfter("gesture_id=")
                            val _ = requestCounts.computeIfAbsent(assetId) { AtomicInteger(0) }.incrementAndGet()
                            val cur = inFlight.incrementAndGet()
                            maxConcurrent.accumulateAndGet(cur, Math::max)
                            try {
                                delay(perRequestDelayMs)
                            } finally {
                                val _ = inFlight.decrementAndGet()
                            }
                            HttpResponse(200, gestureAssetPayload("/trig_$assetId"))
                        }

                        else -> HttpResponse(404, ByteArray(0))
                    }
                }

                val session = createTestViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim).copy(inventorySkeleton = skeletonFolders()))
                val _ = sim.awaitPacket(Msg.CompleteAgentMovement)
                val _ = withTimeout(5_000L) {
                    session.capabilities.first { it.containsKey("ViewerAsset") }
                }

                val gestures = (1..gestureCount).map { idx ->
                    InventoryItem(
                        id = UUID(0x3000L, idx.toLong()),
                        parentId = rootId,
                        name = "Gesture $idx",
                        assetType = ViewerSession.AT_GESTURE,
                        invType = 20,
                        description = "",
                        assetId = UUID(0x4000L, idx.toLong()),
                    )
                }

                val emissions = Collections.synchronizedList(ArrayList<List<app.linkpoint.core.tools.ActiveGesture>>())
                val collectorReady = CompletableDeferred<Unit>()
                val loadedEmissionSeen = CompletableDeferred<Unit>()
                val collectorJob = scope.launch {
                    session.activeGestures.collect { snapshot ->
                        val _ = emissions.add(snapshot)
                        if (!collectorReady.isCompleted) {
                            val _ = collectorReady.complete(Unit)
                        }
                        if (snapshot.count { it.loaded } == gestureCount &&
                            !loadedEmissionSeen.isCompleted
                        ) {
                            val _ = loadedEmissionSeen.complete(Unit)
                        }
                    }
                }
                withTimeout(5_000L) { collectorReady.await() }

                val startMs = System.currentTimeMillis()
                val activated = session.activateGesturesBatch(gestures)
                assertEquals(gestureCount, activated.size)

                val loadedList = withTimeout(5_000L) {
                    session.activeGestures.first { list -> list.size == gestureCount && list.all { it.loaded } }
                }
                val elapsedMs = System.currentTimeMillis() - startMs
                // The collector runs on Dispatchers.Default, so it may not have
                // processed the loaded emission yet even though the StateFlow
                // value already shows it; wait for it to observe that emission
                // before cancelling and counting emissions.
                withTimeout(5_000L) { loadedEmissionSeen.await() }
                collectorJob.cancel()

                assertEquals(gestures.map { it.id }, loadedList.map { it.itemId })
                for (g in loadedList) {
                    assertTrue("Gesture ${g.itemId} should be loaded", g.loaded)
                    assertEquals("/trig_${g.assetId}", g.trigger)
                }

                val peak = maxConcurrent.get()
                assertTrue(
                    "Expected concurrency in 2..${ViewerSession.GESTURE_FETCH_CONCURRENCY}, got $peak",
                    peak in 2..ViewerSession.GESTURE_FETCH_CONCURRENCY,
                )

                val loadedEmissions = emissions.filter { list -> list.any { it.loaded } }
                assertEquals(
                    "Expected a single batched _activeGestures emission for loaded gestures, got ${loadedEmissions.size}",
                    1,
                    loadedEmissions.size,
                )
                assertEquals(gestureCount, loadedEmissions.single().count { it.loaded })

                val sequentialFloorMs = gestureCount * perRequestDelayMs
                assertTrue(
                    "Expected parallel batch (${elapsedMs}ms) to beat sequential (${sequentialFloorMs}ms)",
                    elapsedMs < sequentialFloorMs * 3 / 4,
                )
                assertEquals(gestureCount, requestCounts.size)
                assertTrue(requestCounts.values.all { it.get() == 1 })
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun fetchPendingGestureAssetsDeduplicatesOverlappingBatchAndBoundsConcurrency(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val gestureCount = 12
                val inFlight = AtomicInteger(0)
                val maxConcurrent = AtomicInteger(0)
                val requestCounts = ConcurrentHashMap<String, AtomicInteger>()
                val reachedConcurrency = CompletableDeferred<Unit>()
                val releaseGate = CompletableDeferred<Unit>()

                val http = object : Http {
                    override suspend fun get(
                        url: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ) = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

                    override suspend fun post(
                        url: String,
                        body: ByteArray,
                        contentType: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ) = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

                    override suspend fun request(
                        method: String,
                        url: String,
                        body: ByteArray?,
                        contentType: String?,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse = when {
                        url == "http://sim.test/seed" -> HttpResponse(
                            200,
                            Llsd.toXml(mapOf("ViewerAsset" to "http://sim.test/asset")).toByteArray(),
                        )

                        url.startsWith("http://sim.test/asset?gesture_id=") -> {
                            val assetId = url.substringAfter("gesture_id=")
                            val _ = requestCounts.computeIfAbsent(assetId) { AtomicInteger(0) }.incrementAndGet()
                            val cur = inFlight.incrementAndGet()
                            maxConcurrent.accumulateAndGet(cur, Math::max)
                            if (cur >= 2 && !reachedConcurrency.isCompleted) {
                                val _ = reachedConcurrency.complete(Unit)
                            }
                            try {
                                releaseGate.await()
                            } finally {
                                val _ = inFlight.decrementAndGet()
                            }
                            HttpResponse(200, gestureAssetPayload("/login_$assetId"))
                        }

                        else -> HttpResponse(404, ByteArray(0))
                    }
                }

                val loginGestures = (1..gestureCount).map { idx ->
                    UUID(0x5000L, idx.toLong()) to UUID(0x6000L, idx.toLong())
                }
                val overlappingItems = loginGestures.mapIndexed { idx, (itemId, assetId) ->
                    InventoryItem(
                        id = itemId,
                        parentId = rootId,
                        name = "Login Gesture ${idx + 1}",
                        assetType = ViewerSession.AT_GESTURE,
                        invType = 20,
                        description = "",
                        assetId = assetId,
                    )
                }

                val session = createTestViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(
                    buildLogin(sim).copy(
                        inventorySkeleton = skeletonFolders(),
                        activeGestures = loginGestures,
                    ),
                )
                val _ = sim.awaitPacket(Msg.CompleteAgentMovement)

                withTimeout(5_000L) { reachedConcurrency.await() }
                // Overlap activateGesturesBatch while fetchPendingGestureAssets is already in-flight.
                val _ = session.activateGesturesBatch(overlappingItems)
                val _ = releaseGate.complete(Unit)

                val loaded = withTimeout(5_000L) {
                    session.activeGestures.first { list -> list.size == gestureCount && list.all { it.loaded } }
                }

                assertEquals(loginGestures.map { it.first }, loaded.map { it.itemId })
                val peak = maxConcurrent.get()
                assertTrue(
                    "Expected concurrency in 2..${ViewerSession.GESTURE_FETCH_CONCURRENCY}, got $peak",
                    peak in 2..ViewerSession.GESTURE_FETCH_CONCURRENCY,
                )
                assertEquals(gestureCount, requestCounts.size)
                for ((assetId, count) in requestCounts) {
                    assertEquals("Expected asset $assetId to be fetched once, got ${count.get()}", 1, count.get())
                }
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun loadGestureAssetsBatchSkipsDeactivatedItemsAndIsolatesFailures(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val gestures = (1..6).map { idx ->
                    InventoryItem(
                        id = UUID(0x7000L, idx.toLong()),
                        parentId = rootId,
                        name = "Gesture $idx",
                        assetType = ViewerSession.AT_GESTURE,
                        invType = 20,
                        description = "",
                        assetId = UUID(0x8000L, idx.toLong()),
                    )
                }
                val deactivatedGesture = gestures[1]
                val failingGesture = gestures[3]
                val deactivatedFetchStarted = CompletableDeferred<Unit>()
                val releaseFetches = CompletableDeferred<Unit>()

                val http = object : Http {
                    override suspend fun get(
                        url: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ) = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

                    override suspend fun post(
                        url: String,
                        body: ByteArray,
                        contentType: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ) = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

                    override suspend fun request(
                        method: String,
                        url: String,
                        body: ByteArray?,
                        contentType: String?,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse = when {
                        url == "http://sim.test/seed" -> HttpResponse(
                            200,
                            Llsd.toXml(mapOf("ViewerAsset" to "http://sim.test/asset")).toByteArray(),
                        )

                        url.startsWith("http://sim.test/asset?gesture_id=") -> {
                            val assetId = url.substringAfter("gesture_id=")
                            if (assetId == deactivatedGesture.assetId.toString()) {
                                val _ = deactivatedFetchStarted.complete(Unit)
                            }
                            releaseFetches.await()
                            if (assetId == failingGesture.assetId.toString()) {
                                throw IllegalStateException("simulated fetch failure")
                            }
                            HttpResponse(200, gestureAssetPayload("/ok_$assetId"))
                        }

                        else -> HttpResponse(404, ByteArray(0))
                    }
                }

                val session = createTestViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim).copy(inventorySkeleton = skeletonFolders()))
                val _ = sim.awaitPacket(Msg.CompleteAgentMovement)
                val _ = withTimeout(5_000L) {
                    session.capabilities.first { it.containsKey("ViewerAsset") }
                }

                val _ = session.activateGesturesBatch(gestures)
                withTimeout(5_000L) { deactivatedFetchStarted.await() }
                session.deactivateGesture(deactivatedGesture.id)
                val _ = releaseFetches.complete(Unit)

                val finalList = withTimeout(5_000L) {
                    session.activeGestures.first { list -> list.size == 5 && list.count { it.loaded } == 4 }
                }

                assertTrue(
                    "Deactivated gesture must not reappear after in-flight fetch completes",
                    finalList.none { it.itemId == deactivatedGesture.id },
                )
                val expectedOrder = gestures.filterNot { it.id == deactivatedGesture.id }.map { it.id }
                assertEquals(expectedOrder, finalList.map { it.itemId })
                val failedEntry = finalList.first { it.itemId == failingGesture.id }
                assertFalse("Failed gesture should remain unloaded", failedEntry.loaded)
                val succeeded = finalList.filterNot { it.itemId == failingGesture.id }
                assertEquals(4, succeeded.size)
                assertTrue(succeeded.all { it.loaded && it.trigger == "/ok_${it.assetId}" })
            } finally {
                scope.cancel()
            }
        }
    }

    private fun decodeChatFromViewerMessages(sim: FakeSim): List<Pair<Int, String>> = sim.packets
        .filter { (msgId, _) -> msgId == Msg.ChatFromViewer }
        .map { (_, body) ->
            val r = WireReader(body)
            val _ = r.uuid()
            val _ = r.uuid()
            val msg = r.str2()
            val _ = r.u8()
            val channel = r.s32()
            channel to msg
        }

    @Test
    fun playGestureItemOnInactiveGesturePlaysStepsWithoutActivatingOrHijackingChat(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val inactiveGesture = InventoryItem(
                    id = UUID(0x7100L, 1L),
                    parentId = rootId,
                    name = "Inactive Wave",
                    assetType = ViewerSession.AT_GESTURE,
                    invType = 20,
                    description = "",
                    assetId = UUID(0x8100L, 1L),
                )
                val payload = GestureEngine.serializeAsset(
                    GestureAsset(
                        trigger = "/wave",
                        replaceWith = "waves enthusiastically",
                        steps = listOf(GestureStep.Chat("one-shot wave")),
                    ),
                )
                val http = object : Http {
                    override suspend fun get(
                        url: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ) = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

                    override suspend fun post(
                        url: String,
                        body: ByteArray,
                        contentType: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ) = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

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
                            Llsd.toXml(mapOf("ViewerAsset" to "http://sim.test/asset")).toByteArray(),
                        )

                        "http://sim.test/asset?gesture_id=${inactiveGesture.assetId}" -> HttpResponse(200, payload)

                        else -> HttpResponse(404, ByteArray(0))
                    }
                }

                val session = createTestViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim).copy(inventorySkeleton = skeletonFolders()))
                val _ = sim.awaitPacket(Msg.CompleteAgentMovement)
                val _ = withTimeout(5_000L) {
                    session.capabilities.first { it.containsKey("ViewerAsset") }
                }

                session.playGestureItem(inactiveGesture)
                val _ = sim.awaitState(what = "one-shot gesture chat step") {
                    decodeChatFromViewerMessages(sim).firstOrNull { it == (0 to "one-shot wave") }
                }

                assertTrue(
                    "Playing an inactive gesture must not add it to activeGestures",
                    session.activeGestures.value.isEmpty(),
                )
                assertTrue(
                    "Playing an inactive gesture must not send ActivateGestures",
                    sim.packets.none { (msgId, _) -> msgId == Msg.ActivateGestures },
                )

                session.sendChat("/wave")
                val _ = sim.awaitState(what = "unmodified channel-0 chat after inactive preview") {
                    decodeChatFromViewerMessages(sim).firstOrNull { it == (0 to "/wave") }
                }
                assertTrue(
                    "Inactive gesture trigger must not replace outgoing local chat",
                    decodeChatFromViewerMessages(sim).none { (_, msg) -> msg == "waves enthusiastically" },
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun activateGestureDeactivatedMidFetchDoesNotResurrectOrHijackChat(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val gesture = InventoryItem(
                    id = UUID(0x7100L, 2L),
                    parentId = rootId,
                    name = "Mid-Fetch Deactivate",
                    assetType = ViewerSession.AT_GESTURE,
                    invType = 20,
                    description = "",
                    assetId = UUID(0x8100L, 2L),
                )
                val fetchStarted = CompletableDeferred<Unit>()
                val releaseFetch = CompletableDeferred<Unit>()
                val payload = GestureEngine.serializeAsset(
                    GestureAsset(
                        trigger = "/cheer",
                        replaceWith = "cheers loudly",
                        steps = listOf(GestureStep.Chat("hooray!")),
                    ),
                )

                val http = object : Http {
                    override suspend fun get(
                        url: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ) = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

                    override suspend fun post(
                        url: String,
                        body: ByteArray,
                        contentType: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ) = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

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
                            Llsd.toXml(mapOf("ViewerAsset" to "http://sim.test/asset")).toByteArray(),
                        )

                        "http://sim.test/asset?gesture_id=${gesture.assetId}" -> {
                            val _ = fetchStarted.complete(Unit)
                            releaseFetch.await()
                            HttpResponse(200, payload)
                        }

                        else -> HttpResponse(404, ByteArray(0))
                    }
                }

                val session = createTestViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim).copy(inventorySkeleton = skeletonFolders()))
                val _ = sim.awaitPacket(Msg.CompleteAgentMovement)
                val _ = withTimeout(5_000L) {
                    session.capabilities.first { it.containsKey("ViewerAsset") }
                }

                session.activateGesture(gesture)
                withTimeout(5_000L) { fetchStarted.await() }
                val fetchJobs = session.gestureFetchJobs.toList()
                assertTrue("Expected tracked gesture fetch job", fetchJobs.isNotEmpty())

                session.deactivateGesture(gesture.id)
                assertTrue(session.activeGestures.value.isEmpty())

                val _ = releaseFetch.complete(Unit)
                withTimeout(5_000L) { fetchJobs.forEach { it.join() } }

                assertTrue(
                    "Deactivated gesture must not reappear after in-flight single fetch completes",
                    session.activeGestures.value.isEmpty(),
                )

                session.sendChat("/cheer")
                val _ = sim.awaitState(what = "unmodified channel-0 chat after mid-fetch deactivation") {
                    decodeChatFromViewerMessages(sim).firstOrNull { it == (0 to "/cheer") }
                }
                assertTrue(
                    "Deactivated gesture trigger must not hijack outgoing local chat",
                    decodeChatFromViewerMessages(sim).none { (_, msg) -> msg == "cheers loudly" || msg == "hooray!" },
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun activateGestureHydratesInPlaceAndHandlesDeactivateReactivateWithSameAssetId(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val gesture = InventoryItem(
                    id = UUID(0x7100L, 3L),
                    parentId = rootId,
                    name = "Hydrate Gesture",
                    assetType = ViewerSession.AT_GESTURE,
                    invType = 20,
                    description = "",
                    assetId = UUID(0x8100L, 3L),
                )
                val firstFetchStarted = CompletableDeferred<Unit>()
                val releaseFirstFetch = CompletableDeferred<Unit>()
                val fetchCount = AtomicInteger(0)
                val payload = GestureEngine.serializeAsset(
                    GestureAsset(
                        trigger = "/salute",
                        replaceWith = "salutes crisply",
                        steps = listOf(GestureStep.Chat("at attention!")),
                    ),
                )

                val http = object : Http {
                    override suspend fun get(
                        url: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ) = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

                    override suspend fun post(
                        url: String,
                        body: ByteArray,
                        contentType: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ) = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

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
                            Llsd.toXml(mapOf("ViewerAsset" to "http://sim.test/asset")).toByteArray(),
                        )

                        "http://sim.test/asset?gesture_id=${gesture.assetId}" -> {
                            val attempt = fetchCount.incrementAndGet()
                            if (attempt == 1) {
                                val _ = firstFetchStarted.complete(Unit)
                                releaseFirstFetch.await()
                            }
                            HttpResponse(200, payload)
                        }

                        else -> HttpResponse(404, ByteArray(0))
                    }
                }

                val session = createTestViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim).copy(inventorySkeleton = skeletonFolders()))
                val _ = sim.awaitPacket(Msg.CompleteAgentMovement)
                val _ = withTimeout(5_000L) {
                    session.capabilities.first { it.containsKey("ViewerAsset") }
                }

                session.activateGesture(gesture)
                withTimeout(5_000L) { firstFetchStarted.await() }
                assertEquals(1, session.activeGestures.value.size)
                assertFalse("Active entry should start unloaded", session.activeGestures.value.single().loaded)

                // Deactivate and immediately re-activate with the same assetId while the first fetch is in flight.
                session.deactivateGesture(gesture.id)
                session.activateGesture(gesture)
                val _ = releaseFirstFetch.complete(Unit)

                val hydrated = withTimeout(5_000L) {
                    session.activeGestures.first { list -> list.size == 1 && list.single().loaded }
                }.single()
                assertEquals(gesture.id, hydrated.itemId)
                assertEquals(gesture.assetId, hydrated.assetId)
                assertEquals("/salute", hydrated.trigger)
                assertEquals("salutes crisply", hydrated.replaceWith)
                assertEquals(listOf(GestureStep.Chat("at attention!")), hydrated.steps)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun loadGestureAssetIgnoresStaleAssetIdAfterSaveGestureAsset(): Unit = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val oldAssetId = UUID(0x8100L, 4L)
                val newAssetId = UUID(0x8100L, 5L)
                val gesture = InventoryItem(
                    id = UUID(0x7100L, 4L),
                    parentId = rootId,
                    name = "Editable Gesture",
                    assetType = ViewerSession.AT_GESTURE,
                    invType = 20,
                    description = "",
                    assetId = oldAssetId,
                    baseMask = 0x7FFFFFFF,
                    ownerMask = 0x7FFFFFFF,
                )
                val oldFetchStarted = CompletableDeferred<Unit>()
                val releaseOldFetch = CompletableDeferred<Unit>()
                val oldPayload = GestureEngine.serializeAsset(
                    GestureAsset(
                        trigger = "/old",
                        replaceWith = "old replacement",
                    ),
                )

                val http = object : Http {
                    override suspend fun get(
                        url: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ) = request("GET", url, null, null, headers, timeoutMs, maxResponseBytes)

                    override suspend fun post(
                        url: String,
                        body: ByteArray,
                        contentType: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ) = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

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
                            Llsd.toXml(
                                mapOf(
                                    "ViewerAsset" to "http://sim.test/asset",
                                    "UpdateGestureAgentInventory" to "http://sim.test/update_gesture",
                                ),
                            ).toByteArray(),
                        )

                        "http://sim.test/asset?gesture_id=$oldAssetId" -> {
                            val _ = oldFetchStarted.complete(Unit)
                            releaseOldFetch.await()
                            HttpResponse(200, oldPayload)
                        }

                        "http://sim.test/update_gesture" -> HttpResponse(
                            200,
                            Llsd.toXml(mapOf("uploader" to "http://sim.test/upload_gesture")).toByteArray(),
                        )

                        "http://sim.test/upload_gesture" -> HttpResponse(
                            200,
                            Llsd.toXml(mapOf("state" to "complete", "new_asset" to newAssetId)).toByteArray(),
                        )

                        else -> HttpResponse(404, ByteArray(0))
                    }
                }

                val session = createTestViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(buildLogin(sim).copy(inventorySkeleton = skeletonFolders()))
                val _ = sim.awaitPacket(Msg.CompleteAgentMovement)
                val _ = withTimeout(5_000L) {
                    session.capabilities.first {
                        it.containsKey("ViewerAsset") && it.containsKey("UpdateGestureAgentInventory")
                    }
                }

                session.activateGesture(gesture)
                withTimeout(5_000L) { oldFetchStarted.await() }
                val oldFetchJobs = session.gestureFetchJobs.toList()
                assertTrue("Expected tracked gesture fetch job for old asset", oldFetchJobs.isNotEmpty())

                val savedAssetId = session.saveGestureAsset(
                    gesture,
                    GestureAsset(
                        trigger = "/new",
                        replaceWith = "new replacement",
                        steps = listOf(GestureStep.Chat("updated step")),
                    ),
                )
                assertEquals(newAssetId, savedAssetId)

                val _ = releaseOldFetch.complete(Unit)
                withTimeout(5_000L) { oldFetchJobs.forEach { it.join() } }

                val active = session.activeGestures.value.single()
                assertEquals(gesture.id, active.itemId)
                assertEquals(newAssetId, active.assetId)
                assertEquals("/new", active.trigger)
                assertEquals("new replacement", active.replaceWith)
                assertEquals(listOf(GestureStep.Chat("updated step")), active.steps)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun wearOutfitFolderResultRejectsAllTrashedAndBrokenWearableAndAttachmentLinksWithoutStripping(): Unit = runBlocking {
        val trashId = UUID.fromString("00000000-0000-4000-8000-000000000014")
        val brokenOutfitId = UUID.fromString("00000000-0000-4000-8000-000000000701")
        val existingShirtId = UUID.fromString("10000000-0000-4000-8000-000000000701")
        val existingShirtAssetId = UUID.fromString("20000000-0000-4000-8000-000000000701")
        val trashedShirtId = UUID.fromString("10000000-0000-4000-8000-000000000702")
        val trashedShirtAssetId = UUID.fromString("20000000-0000-4000-8000-000000000702")
        val trashedHatId = UUID.fromString("10000000-0000-4000-8000-000000000703")
        val missingAttachTargetId = UUID.fromString("10000000-0000-4000-8000-000000000704")
        val fetchedItemIds = java.util.Collections.synchronizedList(mutableListOf<UUID>())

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
            ): HttpResponse = when (url) {
                "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "FetchInventoryDescendents2" to "http://sim.test/inv",
                            "FetchInventory2" to "http://sim.test/fetch_items",
                        ),
                    ).toByteArray(),
                )

                "http://sim.test/inv" -> {
                    val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                    val requestedFolders = (req["folders"] as List<*>).map { (it as Map<*, *>)["folder_id"] as UUID }
                    val folderResponses = requestedFolders.map { fid ->
                        val items = when (fid) {
                            brokenOutfitId -> listOf(
                                mapOf(
                                    "item_id" to UUID.randomUUID(),
                                    "parent_id" to brokenOutfitId,
                                    "name" to "Trashed Shirt Link",
                                    "type" to 24,
                                    "inv_type" to 18,
                                    "flags" to WearableType.SHIRT.code,
                                    "asset_id" to trashedShirtId,
                                ),
                                mapOf(
                                    "item_id" to UUID.randomUUID(),
                                    "parent_id" to brokenOutfitId,
                                    "name" to "Trashed Hat Link",
                                    "type" to 24,
                                    "inv_type" to 6,
                                    "flags" to 0,
                                    "asset_id" to trashedHatId,
                                ),
                                mapOf(
                                    "item_id" to UUID.randomUUID(),
                                    "parent_id" to brokenOutfitId,
                                    "name" to "Deleted Attachment Link",
                                    "type" to 24,
                                    "inv_type" to 6,
                                    "flags" to 0,
                                    "asset_id" to missingAttachTargetId,
                                ),
                                mapOf(
                                    "item_id" to UUID.randomUUID(),
                                    "parent_id" to brokenOutfitId,
                                    "name" to "Null UUID Mesh Link",
                                    "type" to 24,
                                    "inv_type" to 22,
                                    "flags" to 0,
                                    "asset_id" to Messages.NULL_UUID,
                                ),
                            )

                            trashId -> listOf(
                                mapOf(
                                    "item_id" to trashedShirtId,
                                    "parent_id" to trashId,
                                    "name" to "Trashed Shirt",
                                    "type" to 5,
                                    "inv_type" to 18,
                                    "flags" to WearableType.SHIRT.code,
                                    "asset_id" to trashedShirtAssetId,
                                ),
                                mapOf(
                                    "item_id" to trashedHatId,
                                    "parent_id" to trashId,
                                    "name" to "Trashed Hat",
                                    "type" to 6,
                                    "inv_type" to 6,
                                    "flags" to 0,
                                    "asset_id" to UUID.randomUUID(),
                                ),
                            )

                            else -> emptyList()
                        }
                        mapOf(
                            "folder_id" to fid,
                            "owner_id" to UUID(0, 1),
                            "version" to 1,
                            "descendents" to items.size,
                            "categories" to emptyList<Any>(),
                            "items" to items,
                        )
                    }
                    HttpResponse(200, Llsd.toXml(mapOf("folders" to folderResponses)).toByteArray())
                }

                "http://sim.test/fetch_items" -> {
                    val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                    val reqItems = (req["items"] as List<*>).map { (it as Map<*, *>)["item_id"] as UUID }
                    fetchedItemIds.addAll(reqItems)
                    HttpResponse(200, Llsd.toXml(mapOf("items" to emptyList<Any>())).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(http, scope)
                val notices = session.notices.recordIn(scope)
                val folders = skeletonFolders() +
                    InventoryFolder(trashId, rootId, "Trash", 14, 1) +
                    InventoryFolder(brokenOutfitId, myOutfitsId, "All Broken Outfit", -1, 1)
                session.connect(buildLogin(sim).copy(inventorySkeleton = folders))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventory2 cap") { it["FetchInventory2"] }
                val _ = sim.awaitPacket(Msg.AgentWearablesRequest)
                val wearablesPacket = WireWriter()
                    .uuid(sim.agent)
                    .uuid(UUID.randomUUID())
                    .u32(1L)
                    .u8(1)
                    .uuid(existingShirtId)
                    .uuid(existingShirtAssetId)
                    .u8(WearableType.SHIRT.code)
                sim.inject(Outgoing(Msg.AgentWearablesUpdate, wearablesPacket.toByteArray(), true))
                val _ = session.wornWearables.awaitStateValue(what = "initial worn shirt") { it[WearableType.SHIRT]?.firstOrNull() }
                session.fetchInventoryFolder(trashId)

                val result = session.wearOutfitFolderResult(brokenOutfitId, replace = true)
                assertTrue("All-trashed/broken outfit must fail, got $result", result is OutfitActionResult.Failed)
                assertTrue("FetchInventory2 must be queried for missing attachment link", missingAttachTargetId in fetchedItemIds)

                val errorNotice = notices.awaitStateValue(what = "broken outfit link notice") { list ->
                    list.filterIsInstance<ViewerNotice.Error>().firstOrNull { "Skipped 4 broken outfit links" in it.text }
                }
                assertTrue(errorNotice.text.contains("Skipped 4 broken outfit links"))
                assertTrue(
                    "Existing worn shirt must not be stripped when outfit has no valid items",
                    session.wornWearables.value[WearableType.SHIRT]?.any { it.itemId == existingShirtId } == true,
                )
                assertTrue("Must not send AgentIsNowWearing", sim.packets.none { it.first == Msg.AgentIsNowWearing })
                assertTrue("Must not send RezMultipleAttachmentsFromInv", sim.packets.none { it.first == Msg.RezMultipleAttachmentsFromInv })
                assertTrue("Must not send LinkInventoryItem", sim.packets.none { it.first == Msg.LinkInventoryItem })
                assertTrue("Must not record phantom pending attachments", session.wornAttachmentIds.value.isEmpty())
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun wearOutfitFolderResultEquipsOnlyValidItemsFromMixedBrokenAndTrashedOutfit(): Unit = runBlocking {
        val trashId = UUID.fromString("00000000-0000-4000-8000-000000000014")
        val objectsId = UUID.fromString("00000000-0000-4000-8000-000000000006")
        val mixedOutfitId = UUID.fromString("00000000-0000-4000-8000-000000000702")
        val validShirtId = UUID.fromString("10000000-0000-4000-8000-000000000711")
        val validShirtAssetId = UUID.fromString("20000000-0000-4000-8000-000000000711")
        val trashedPantsId = UUID.fromString("10000000-0000-4000-8000-000000000712")
        val trashedPantsAssetId = UUID.fromString("20000000-0000-4000-8000-000000000712")
        val validHatId = UUID.fromString("10000000-0000-4000-8000-000000000713")
        val trashedHatId = UUID.fromString("10000000-0000-4000-8000-000000000714")
        val missingAttachTargetId = UUID.fromString("10000000-0000-4000-8000-000000000715")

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
            ): HttpResponse = when (url) {
                "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "FetchInventoryDescendents2" to "http://sim.test/inv",
                            "FetchInventory2" to "http://sim.test/fetch_items",
                        ),
                    ).toByteArray(),
                )

                "http://sim.test/inv" -> {
                    val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                    val requestedFolders = (req["folders"] as List<*>).map { (it as Map<*, *>)["folder_id"] as UUID }
                    val folderResponses = requestedFolders.map { fid ->
                        val items = when (fid) {
                            mixedOutfitId -> listOf(
                                mapOf(
                                    "item_id" to validShirtId,
                                    "parent_id" to mixedOutfitId,
                                    "name" to "Valid Shirt",
                                    "type" to 5,
                                    "inv_type" to 18,
                                    "flags" to WearableType.SHIRT.code,
                                    "asset_id" to validShirtAssetId,
                                ),
                                mapOf(
                                    "item_id" to UUID.randomUUID(),
                                    "parent_id" to mixedOutfitId,
                                    "name" to "Trashed Pants Link",
                                    "type" to 24,
                                    "inv_type" to 18,
                                    "flags" to WearableType.PANTS.code,
                                    "asset_id" to trashedPantsId,
                                ),
                                mapOf(
                                    "item_id" to UUID.randomUUID(),
                                    "parent_id" to mixedOutfitId,
                                    "name" to "Valid Hat Link",
                                    "type" to 24,
                                    "inv_type" to 6,
                                    "flags" to 0,
                                    "asset_id" to validHatId,
                                ),
                                mapOf(
                                    "item_id" to UUID.randomUUID(),
                                    "parent_id" to mixedOutfitId,
                                    "name" to "Trashed Hat Link",
                                    "type" to 24,
                                    "inv_type" to 6,
                                    "flags" to 0,
                                    "asset_id" to trashedHatId,
                                ),
                                mapOf(
                                    "item_id" to UUID.randomUUID(),
                                    "parent_id" to mixedOutfitId,
                                    "name" to "Missing Hat Link",
                                    "type" to 24,
                                    "inv_type" to 22,
                                    "flags" to 0,
                                    "asset_id" to missingAttachTargetId,
                                ),
                            )

                            else -> emptyList()
                        }
                        mapOf(
                            "folder_id" to fid,
                            "owner_id" to UUID(0, 1),
                            "version" to 1,
                            "descendents" to items.size,
                            "categories" to emptyList<Any>(),
                            "items" to items,
                        )
                    }
                    HttpResponse(200, Llsd.toXml(mapOf("folders" to folderResponses)).toByteArray())
                }

                "http://sim.test/fetch_items" -> {
                    val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                    val reqItems = (req["items"] as List<*>).map { (it as Map<*, *>)["item_id"] as UUID }
                    val found = reqItems.mapNotNull { id ->
                        when (id) {
                            trashedPantsId -> mapOf(
                                "item_id" to trashedPantsId,
                                "parent_id" to trashId,
                                "name" to "Trashed Pants",
                                "type" to 5,
                                "inv_type" to 18,
                                "flags" to WearableType.PANTS.code,
                                "asset_id" to trashedPantsAssetId,
                            )

                            validHatId -> mapOf(
                                "item_id" to validHatId,
                                "parent_id" to objectsId,
                                "name" to "Valid Hat",
                                "type" to 6,
                                "inv_type" to 6,
                                "flags" to 0,
                                "asset_id" to UUID.randomUUID(),
                            )

                            trashedHatId -> mapOf(
                                "item_id" to trashedHatId,
                                "parent_id" to trashId,
                                "name" to "Trashed Hat",
                                "type" to 6,
                                "inv_type" to 6,
                                "flags" to 0,
                                "asset_id" to UUID.randomUUID(),
                            )

                            else -> null
                        }
                    }
                    HttpResponse(200, Llsd.toXml(mapOf("items" to found)).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(http, scope)
                val notices = session.notices.recordIn(scope)
                val folders = skeletonFolders() +
                    InventoryFolder(trashId, rootId, "Trash", 14, 1) +
                    InventoryFolder(objectsId, rootId, "Objects", 6, 1) +
                    InventoryFolder(mixedOutfitId, myOutfitsId, "Mixed Outfit", -1, 1)
                session.connect(buildLogin(sim).copy(inventorySkeleton = folders))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventory2 cap") { it["FetchInventory2"] }
                syncEmptyInitialWearables(sim, session)

                val result = session.wearOutfitFolderResult(mixedOutfitId, replace = false)
                assertTrue("Mixed outfit with valid items must succeed, got $result", result is OutfitActionResult.Success)
                assertEquals(2, (result as OutfitActionResult.Success).itemCount)

                val _ = notices.awaitStateValue(what = "3 skipped links notice") { list ->
                    list.filterIsInstance<ViewerNotice.Error>().firstOrNull { "Skipped 3 broken outfit links" in it.text }
                }
                assertTrue(session.wornWearables.value[WearableType.SHIRT]?.any { it.itemId == validShirtId } == true)
                assertTrue(session.wornWearables.value[WearableType.PANTS].isNullOrEmpty())

                val rezzedIds = sim.awaitState(what = "RezMultipleAttachmentsFromInv for valid hat") { f ->
                    f.packets.filter { it.first == Msg.RezMultipleAttachmentsFromInv }
                        .takeIf { it.isNotEmpty() }
                        ?.flatMap { decodeRezMultipleAttachments(it.second) }
                }
                assertEquals(listOf(validHatId), rezzedIds)
                assertTrue(validHatId in session.wornAttachmentIds.value)
                assertFalse(trashedHatId in session.wornAttachmentIds.value)
                assertFalse(missingAttachTargetId in session.wornAttachmentIds.value)

                val linkedTargets = sim.awaitState(what = "COF links for valid outfit items") { f ->
                    f.packets.filter { it.first == Msg.LinkInventoryItem }
                        .map { decodeLinkInventoryItemTarget(it.second) }
                        .takeIf { validShirtId in it && validHatId in it }
                }
                assertFalse("Trashed pants must not link into COF", trashedPantsId in linkedTargets)
                assertFalse("Trashed hat must not link into COF", trashedHatId in linkedTargets)
                assertFalse("Missing attachment must not link into COF", missingAttachTargetId in linkedTargets)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun wearOutfitFolderResultAllowsValidUnloadedAttachmentLinkWithoutItemFetchCap(): Unit = runBlocking {
        val trashId = UUID.fromString("00000000-0000-4000-8000-000000000014")
        val legacyOutfitId = UUID.fromString("00000000-0000-4000-8000-000000000703")
        val unloadedHatTargetId = UUID.fromString("10000000-0000-4000-8000-000000000721")
        val trashedHatId = UUID.fromString("10000000-0000-4000-8000-000000000722")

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
            ): HttpResponse = when (url) {
                "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("FetchInventoryDescendents2" to "http://sim.test/inv")).toByteArray(),
                )

                "http://sim.test/inv" -> {
                    val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                    val requestedFolders = (req["folders"] as List<*>).map { (it as Map<*, *>)["folder_id"] as UUID }
                    val folderResponses = requestedFolders.map { fid ->
                        val items = when (fid) {
                            legacyOutfitId -> listOf(
                                mapOf(
                                    "item_id" to UUID.randomUUID(),
                                    "parent_id" to legacyOutfitId,
                                    "name" to "Unloaded Hat Link",
                                    "type" to 24,
                                    "inv_type" to 6,
                                    "flags" to 0,
                                    "asset_id" to unloadedHatTargetId,
                                ),
                                mapOf(
                                    "item_id" to UUID.randomUUID(),
                                    "parent_id" to legacyOutfitId,
                                    "name" to "Trashed Hat Link",
                                    "type" to 24,
                                    "inv_type" to 6,
                                    "flags" to 0,
                                    "asset_id" to trashedHatId,
                                ),
                                mapOf(
                                    "item_id" to UUID.randomUUID(),
                                    "parent_id" to legacyOutfitId,
                                    "name" to "Null UUID Attachment Link",
                                    "type" to 24,
                                    "inv_type" to 17,
                                    "flags" to 0,
                                    "asset_id" to Messages.NULL_UUID,
                                ),
                            )

                            trashId -> listOf(
                                mapOf(
                                    "item_id" to trashedHatId,
                                    "parent_id" to trashId,
                                    "name" to "Trashed Hat",
                                    "type" to 6,
                                    "inv_type" to 6,
                                    "flags" to 0,
                                    "asset_id" to UUID.randomUUID(),
                                ),
                            )

                            else -> emptyList()
                        }
                        mapOf(
                            "folder_id" to fid,
                            "owner_id" to UUID(0, 1),
                            "version" to 1,
                            "descendents" to items.size,
                            "categories" to emptyList<Any>(),
                            "items" to items,
                        )
                    }
                    HttpResponse(200, Llsd.toXml(mapOf("folders" to folderResponses)).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(http, scope)
                val notices = session.notices.recordIn(scope)
                val folders = skeletonFolders() +
                    InventoryFolder(trashId, rootId, "Trash", 14, 1) +
                    InventoryFolder(legacyOutfitId, myOutfitsId, "Legacy OpenSim Outfit", -1, 1)
                session.connect(buildLogin(sim).copy(inventorySkeleton = folders))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }
                session.fetchInventoryFolder(trashId)

                val result = session.wearOutfitFolderResult(legacyOutfitId, replace = false)
                assertTrue("Valid unloaded attachment link must succeed without item-fetch cap, got $result", result is OutfitActionResult.Success)
                assertEquals(1, (result as OutfitActionResult.Success).itemCount)

                val _ = notices.awaitStateValue(what = "2 skipped links notice") { list ->
                    list.filterIsInstance<ViewerNotice.Error>().firstOrNull { "Skipped 2 broken outfit links" in it.text }
                }
                val rezzedIds = sim.awaitState(what = "RezMultipleAttachmentsFromInv for unloaded hat") { f ->
                    f.packets.filter { it.first == Msg.RezMultipleAttachmentsFromInv }
                        .takeIf { it.isNotEmpty() }
                        ?.flatMap { decodeRezMultipleAttachments(it.second) }
                }
                assertEquals(listOf(unloadedHatTargetId), rezzedIds)
                assertTrue(unloadedHatTargetId in session.wornAttachmentIds.value)
                assertFalse(trashedHatId in session.wornAttachmentIds.value)
                assertFalse(Messages.NULL_UUID in session.wornAttachmentIds.value)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun wearFolderOutfitItemsPrefetchesAttachmentLinksAndFiltersTrashedAndBrokenItems(): Unit = runBlocking {
        val trashId = UUID.fromString("00000000-0000-4000-8000-000000000014")
        val objectsId = UUID.fromString("00000000-0000-4000-8000-000000000006")
        val folderId = UUID.fromString("00000000-0000-4000-8000-000000000704")
        val trashedShirtId = UUID.fromString("10000000-0000-4000-8000-000000000731")
        val trashedShirtAssetId = UUID.fromString("20000000-0000-4000-8000-000000000731")
        val validHatId = UUID.fromString("10000000-0000-4000-8000-000000000732")
        val trashedHatId = UUID.fromString("10000000-0000-4000-8000-000000000733")
        val missingAttachTargetId = UUID.fromString("10000000-0000-4000-8000-000000000734")
        val fetchedItemIds = java.util.Collections.synchronizedList(mutableListOf<UUID>())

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
            ): HttpResponse = when (url) {
                "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "FetchInventoryDescendents2" to "http://sim.test/inv",
                            "FetchInventory2" to "http://sim.test/fetch_items",
                        ),
                    ).toByteArray(),
                )

                "http://sim.test/inv" -> {
                    val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                    val requestedFolders = (req["folders"] as List<*>).map { (it as Map<*, *>)["folder_id"] as UUID }
                    val folderResponses = requestedFolders.map { fid ->
                        val items = when (fid) {
                            folderId -> listOf(
                                mapOf(
                                    "item_id" to UUID.randomUUID(),
                                    "parent_id" to folderId,
                                    "name" to "Trashed Shirt Link",
                                    "type" to 24,
                                    "inv_type" to 18,
                                    "flags" to WearableType.SHIRT.code,
                                    "asset_id" to trashedShirtId,
                                ),
                                mapOf(
                                    "item_id" to UUID.randomUUID(),
                                    "parent_id" to folderId,
                                    "name" to "Valid Hat Link",
                                    "type" to 24,
                                    "inv_type" to 6,
                                    "flags" to 0,
                                    "asset_id" to validHatId,
                                ),
                                mapOf(
                                    "item_id" to UUID.randomUUID(),
                                    "parent_id" to folderId,
                                    "name" to "Trashed Hat Link",
                                    "type" to 24,
                                    "inv_type" to 17,
                                    "flags" to 0,
                                    "asset_id" to trashedHatId,
                                ),
                                mapOf(
                                    "item_id" to UUID.randomUUID(),
                                    "parent_id" to folderId,
                                    "name" to "Broken Mesh Link",
                                    "type" to 24,
                                    "inv_type" to 22,
                                    "flags" to 0,
                                    "asset_id" to missingAttachTargetId,
                                ),
                            )

                            else -> emptyList()
                        }
                        mapOf(
                            "folder_id" to fid,
                            "owner_id" to UUID(0, 1),
                            "version" to 1,
                            "descendents" to items.size,
                            "categories" to emptyList<Any>(),
                            "items" to items,
                        )
                    }
                    HttpResponse(200, Llsd.toXml(mapOf("folders" to folderResponses)).toByteArray())
                }

                "http://sim.test/fetch_items" -> {
                    val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                    val reqItems = (req["items"] as List<*>).map { (it as Map<*, *>)["item_id"] as UUID }
                    fetchedItemIds.addAll(reqItems)
                    val found = reqItems.mapNotNull { id ->
                        when (id) {
                            trashedShirtId -> mapOf(
                                "item_id" to trashedShirtId,
                                "parent_id" to trashId,
                                "name" to "Trashed Shirt",
                                "type" to 5,
                                "inv_type" to 18,
                                "flags" to WearableType.SHIRT.code,
                                "asset_id" to trashedShirtAssetId,
                            )

                            validHatId -> mapOf(
                                "item_id" to validHatId,
                                "parent_id" to objectsId,
                                "name" to "Valid Hat",
                                "type" to 6,
                                "inv_type" to 6,
                                "flags" to 0,
                                "asset_id" to UUID.randomUUID(),
                            )

                            trashedHatId -> mapOf(
                                "item_id" to trashedHatId,
                                "parent_id" to trashId,
                                "name" to "Trashed Hat",
                                "type" to 6,
                                "inv_type" to 6,
                                "flags" to 0,
                                "asset_id" to UUID.randomUUID(),
                            )

                            else -> null
                        }
                    }
                    HttpResponse(200, Llsd.toXml(mapOf("items" to found)).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(http, scope)
                val notices = session.notices.recordIn(scope)
                val folders = skeletonFolders() +
                    InventoryFolder(trashId, rootId, "Trash", 14, 1) +
                    InventoryFolder(objectsId, rootId, "Objects", 6, 1) +
                    InventoryFolder(folderId, rootId, "Received Box", -1, 1)
                session.connect(buildLogin(sim).copy(inventorySkeleton = folders))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventory2 cap") { it["FetchInventory2"] }
                syncEmptyInitialWearables(sim, session)
                session.fetchInventoryFolder(folderId)

                val _ = session.wearFolderOutfitItems(folderId)

                val rezzedIds = sim.awaitState(what = "RezMultipleAttachmentsFromInv for valid hat") { f ->
                    f.packets.filter { it.first == Msg.RezMultipleAttachmentsFromInv }
                        .takeIf { it.isNotEmpty() }
                        ?.flatMap { decodeRezMultipleAttachments(it.second) }
                }
                assertTrue("FetchInventory2 must prefetch attachment links", validHatId in fetchedItemIds && missingAttachTargetId in fetchedItemIds)
                assertEquals(listOf(validHatId), rezzedIds)
                assertTrue(validHatId in session.wornAttachmentIds.value)
                assertFalse(trashedHatId in session.wornAttachmentIds.value)
                assertFalse(missingAttachTargetId in session.wornAttachmentIds.value)
                assertTrue(session.wornWearables.value.isEmpty())

                val _ = notices.awaitStateValue(what = "3 skipped links notice") { list ->
                    list.filterIsInstance<ViewerNotice.Error>().firstOrNull { "Skipped 3 broken outfit links" in it.text }
                }
                val linkedTargets = sim.awaitState(what = "COF link for valid hat") { f ->
                    f.packets.filter { it.first == Msg.LinkInventoryItem }
                        .map { decodeLinkInventoryItemTarget(it.second) }
                        .takeIf { validHatId in it }
                }
                assertFalse("Trashed shirt must not link into COF", trashedShirtId in linkedTargets)
                assertFalse("Trashed hat must not link into COF", trashedHatId in linkedTargets)
                assertFalse("Missing attachment must not link into COF", missingAttachTargetId in linkedTargets)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun wearFolderOutfitItemsAllowsValidUnloadedAttachmentLinkWithoutItemFetchCap(): Unit = runBlocking {
        val trashId = UUID.fromString("00000000-0000-4000-8000-000000000014")
        val folderId = UUID.fromString("00000000-0000-4000-8000-000000000705")
        val unloadedHatTargetId = UUID.fromString("10000000-0000-4000-8000-000000000741")
        val trashedHatId = UUID.fromString("10000000-0000-4000-8000-000000000742")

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
            ): HttpResponse = when (url) {
                "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("FetchInventoryDescendents2" to "http://sim.test/inv")).toByteArray(),
                )

                "http://sim.test/inv" -> {
                    val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                    val requestedFolders = (req["folders"] as List<*>).map { (it as Map<*, *>)["folder_id"] as UUID }
                    val folderResponses = requestedFolders.map { fid ->
                        val items = when (fid) {
                            folderId -> listOf(
                                mapOf(
                                    "item_id" to UUID.randomUUID(),
                                    "parent_id" to folderId,
                                    "name" to "Unloaded Hat Link",
                                    "type" to 24,
                                    "inv_type" to 6,
                                    "flags" to 0,
                                    "asset_id" to unloadedHatTargetId,
                                ),
                                mapOf(
                                    "item_id" to UUID.randomUUID(),
                                    "parent_id" to folderId,
                                    "name" to "Null UUID Mesh Link",
                                    "type" to 24,
                                    "inv_type" to 22,
                                    "flags" to 0,
                                    "asset_id" to Messages.NULL_UUID,
                                ),
                                mapOf(
                                    "item_id" to UUID.randomUUID(),
                                    "parent_id" to folderId,
                                    "name" to "Trashed Hat Link",
                                    "type" to 24,
                                    "inv_type" to 6,
                                    "flags" to 0,
                                    "asset_id" to trashedHatId,
                                ),
                            )

                            trashId -> listOf(
                                mapOf(
                                    "item_id" to trashedHatId,
                                    "parent_id" to trashId,
                                    "name" to "Trashed Hat",
                                    "type" to 6,
                                    "inv_type" to 6,
                                    "flags" to 0,
                                    "asset_id" to UUID.randomUUID(),
                                ),
                            )

                            else -> emptyList()
                        }
                        mapOf(
                            "folder_id" to fid,
                            "owner_id" to UUID(0, 1),
                            "version" to 1,
                            "descendents" to items.size,
                            "categories" to emptyList<Any>(),
                            "items" to items,
                        )
                    }
                    HttpResponse(200, Llsd.toXml(mapOf("folders" to folderResponses)).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(http, scope)
                val notices = session.notices.recordIn(scope)
                val folders = skeletonFolders() +
                    InventoryFolder(trashId, rootId, "Trash", 14, 1) +
                    InventoryFolder(folderId, rootId, "Legacy Box", -1, 1)
                session.connect(buildLogin(sim).copy(inventorySkeleton = folders))
                val _ = session.capabilities.awaitStateValue(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] }
                session.fetchInventoryFolder(trashId)
                session.fetchInventoryFolder(folderId)

                val dispatched = session.wearFolderOutfitItems(folderId)
                assertEquals(1, dispatched)

                val _ = notices.awaitStateValue(what = "2 skipped links notice") { list ->
                    list.filterIsInstance<ViewerNotice.Error>().firstOrNull { "Skipped 2 broken outfit links" in it.text }
                }
                val rezzedIds = sim.awaitState(what = "RezMultipleAttachmentsFromInv for unloaded hat") { f ->
                    f.packets.filter { it.first == Msg.RezMultipleAttachmentsFromInv }
                        .takeIf { it.isNotEmpty() }
                        ?.flatMap { decodeRezMultipleAttachments(it.second) }
                }
                assertEquals(listOf(unloadedHatTargetId), rezzedIds)
                assertTrue(unloadedHatTargetId in session.wornAttachmentIds.value)
                assertFalse(trashedHatId in session.wornAttachmentIds.value)
                assertFalse(Messages.NULL_UUID in session.wornAttachmentIds.value)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun wearablesSyncedReflectsServerSyncAndResetsOnLogout() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(testHttp(sim), scope)
                assertFalse("New session must start with wearablesSynced == false", session.wearablesSynced.value)

                session.connect(buildLogin(sim))
                syncEmptyInitialWearables(sim, session)
                assertTrue("wearablesSynced must be true after AgentWearablesUpdate", session.wearablesSynced.value)

                session.logout()
                assertFalse("wearablesSynced must reset to false on logout", session.wearablesSynced.value)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun wearFolderOutfitItemsCopiesLinkedLibraryWearableAndAttachmentToDefaultFolders(): Unit = runBlocking {
        val objectsId = UUID.fromString("00000000-0000-4000-8000-000000000006")
        val shoppingFolderId = UUID.fromString("00000000-0000-4000-8000-000000000706")
        val libRootId = UUID.fromString("00000000-0000-4000-8000-000000000900")
        val libOutfitId = UUID.fromString("00000000-0000-4000-8000-000000000901")
        val libOwnerId = UUID.fromString("11111111-1111-0000-0000-000100bba000")

        val libShirtId = UUID.fromString("20000000-0000-4000-8000-000000000751")
        val libHatId = UUID.fromString("20000000-0000-4000-8000-000000000752")
        val personalPantsId = UUID.fromString("10000000-0000-4000-8000-000000000753")
        val copiedShirtId = UUID.fromString("40000000-0000-4000-8000-000000000751")
        val copiedHatId = UUID.fromString("40000000-0000-4000-8000-000000000752")

        val copiedItems = Collections.synchronizedList(mutableListOf<Pair<String, String>>())
        val createdLinks = Collections.synchronizedList(mutableListOf<String>())
        val linksSignal = TestSignal()
        val ais = object : AisOperations {
            override suspend fun copyCategory(folderId: String, targetFolderId: String): String = error("unused")
            override suspend fun moveCategory(folderId: String, targetFolderId: String): String = error("unused")
            override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = error("unused")
            override suspend fun renameFolder(folderId: String, newName: String): String = error("unused")
            override suspend fun deleteFolder(folderId: String): Boolean = true
            override suspend fun purgeFolder(folderId: String): Boolean = true
            override suspend fun moveItem(itemId: String, targetFolderId: String, newName: String): String = error("unused")
            override suspend fun copyItem(itemId: String, targetFolderId: String, newName: String): String {
                val _ = copiedItems.add(itemId to targetFolderId)
                return when (itemId) {
                    libShirtId.toString() -> copiedShirtId.toString()
                    libHatId.toString() -> copiedHatId.toString()
                    else -> error("Unexpected copy for $itemId")
                }
            }
            override suspend fun renameItem(itemId: String, newName: String): String = error("unused")
            override suspend fun deleteItem(itemId: String): Boolean = true
            override suspend fun postInventory(folderId: String, jsonPayload: String): String = error("unused")
            override suspend fun createLink(
                folderId: String,
                targetId: String,
                assetType: Int,
                invType: Int,
                name: String,
                description: String,
            ): String {
                val _ = createdLinks.add(targetId)
                linksSignal.signal()
                return UUID.randomUUID().toString()
            }

            override suspend fun createLinks(folderId: String, links: List<AisLinkRequest>): List<String?> = links.map { link ->
                createLink(folderId, link.targetId, link.assetType, link.invType, link.name, link.description)
            }
        }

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
            ): HttpResponse = when (url) {
                "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("InventoryAPIv3" to "http://sim.test/ais")).toByteArray(),
                )

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(http, scope)
                val folders = skeletonFolders() +
                    InventoryFolder(objectsId, rootId, "Objects", 6, 1) +
                    InventoryFolder(shoppingFolderId, rootId, "Unpacked Box", -1, 1)
                val libFolders = listOf(
                    InventoryFolder(libRootId, null, "Library", 8, 1),
                    InventoryFolder(libOutfitId, libRootId, "Library Starter", 5, 1),
                )
                session.connect(
                    buildLogin(sim).copy(
                        inventorySkeleton = folders,
                        libraryRootId = libRootId.toString(),
                        libraryOwnerId = libOwnerId.toString(),
                        librarySkeleton = libFolders,
                    ),
                )
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }
                syncInitialWearables(sim, session)

                val udpSender = object : UdpInventoryPacketSender {
                    override fun createFolder(folderId: UUID, parentId: UUID, name: String, folderType: Int) = Unit
                    override fun updateFolder(folderId: UUID, parentId: UUID, name: String, folderType: Int) = Unit
                    override fun moveFolder(folderId: UUID, targetFolderId: UUID) = Unit
                    override fun removeFolder(folderId: UUID) = Unit
                    override fun purgeFolder(folderId: UUID) = Unit
                    override fun moveItem(itemId: UUID, targetFolderId: UUID, newName: String) = Unit
                    override fun removeItem(itemId: UUID) = Unit
                    override suspend fun copyItem(
                        itemId: UUID,
                        targetFolderId: UUID,
                        newName: String,
                        oldAgentId: UUID?,
                    ): String = ais.copyItem(itemId.toString(), targetFolderId.toString(), newName)
                }
                val repo = InventoryRepository(aisClient = ais, udpDataSource = UdpInventoryDataSource(packetSender = udpSender))
                ViewerSession::class.java.getDeclaredField("cachedInventoryRepo").apply { isAccessible = true }.set(session, repo)
                ViewerSession::class.java.getDeclaredField("cachedInventoryAisUrl").apply { isAccessible = true }.set(session, "http://sim.test/ais")

                val libShirt = InventoryItem(
                    id = libShirtId,
                    parentId = libOutfitId,
                    name = "Library Shirt",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = UUID.randomUUID(),
                    flags = WearableType.SHIRT.code,
                    ownerId = libOwnerId,
                )
                val libHat = InventoryItem(
                    id = libHatId,
                    parentId = libOutfitId,
                    name = "Library Hat",
                    assetType = 6,
                    invType = 6,
                    description = "",
                    assetId = UUID.randomUUID(),
                    ownerId = libOwnerId,
                )
                val personalPants = InventoryItem(
                    id = personalPantsId,
                    parentId = shoppingFolderId,
                    name = "Personal Pants",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = UUID.randomUUID(),
                    flags = WearableType.PANTS.code,
                )
                val libShirtLink = InventoryItem(
                    id = UUID.randomUUID(),
                    parentId = shoppingFolderId,
                    name = "Library Shirt",
                    assetType = ViewerSession.AT_LINK,
                    invType = 18,
                    description = "",
                    assetId = libShirtId,
                    flags = WearableType.SHIRT.code,
                )
                val libHatLink = InventoryItem(
                    id = UUID.randomUUID(),
                    parentId = shoppingFolderId,
                    name = "Library Hat",
                    assetType = ViewerSession.AT_LINK,
                    invType = 6,
                    description = "",
                    assetId = libHatId,
                )

                val invField = ViewerSession::class.java.getDeclaredField("_inventory").apply { isAccessible = true }

                @Suppress("UNCHECKED_CAST")
                val invFlow = invField.get(session) as kotlinx.coroutines.flow.MutableStateFlow<InventoryState>
                invFlow.value = invFlow.value.copy(
                    items = mapOf(
                        cofId to emptyList(),
                        shoppingFolderId to listOf(libShirtLink, libHatLink, personalPants),
                        libOutfitId to listOf(libShirt, libHat),
                    ),
                    loaded = setOf(rootId, cofId, clothingFolderId, objectsId, shoppingFolderId, libOutfitId),
                )

                val dispatched = session.wearFolderOutfitItems(shoppingFolderId)
                assertEquals(3, dispatched)

                val rezzedIds = sim.awaitState(what = "RezMultipleAttachmentsFromInv for copied hat") { f ->
                    f.packets.filter { it.first == Msg.RezMultipleAttachmentsFromInv }
                        .takeIf { it.isNotEmpty() }
                        ?.flatMap { decodeRezMultipleAttachments(it.second) }
                }
                assertEquals(listOf(copiedHatId), rezzedIds)
                assertFalse("Raw Library attachment UUID must never be rezzed", libHatId in rezzedIds)

                val wearingIds = sim.awaitState(what = "AgentIsNowWearing for copied shirt and personal pants") { f ->
                    f.packets.lastOrNull { it.first == Msg.AgentIsNowWearing }
                        ?.let { decodeAgentIsNowWearing(it.second).map { (id, _) -> id }.filter { it != Messages.NULL_UUID }.toSet() }
                        ?.takeIf { copiedShirtId in it && personalPantsId in it }
                }
                assertTrue(shapeTargetId in wearingIds)
                assertTrue(copiedShirtId in wearingIds)
                assertTrue(personalPantsId in wearingIds)
                assertFalse("Raw Library wearable UUID must never be worn", libShirtId in wearingIds)

                assertEquals(
                    mapOf(
                        libShirtId.toString() to clothingFolderId.toString(),
                        libHatId.toString() to objectsId.toString(),
                    ),
                    copiedItems.toMap(),
                )

                linksSignal.awaitCondition(what = "3 COF links created") { createdLinks.size >= 3 }
                assertEquals(
                    setOf(copiedShirtId.toString(), personalPantsId.toString(), copiedHatId.toString()),
                    createdLinks.toSet(),
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun wearFolderOutfitItemsSkipsNonCopyableLibraryItemsAndPreservesPriorBodyParts(): Unit = runBlocking {
        val objectsId = UUID.fromString("00000000-0000-4000-8000-000000000006")
        val shoppingFolderId = UUID.fromString("00000000-0000-4000-8000-000000000707")
        val libRootId = UUID.fromString("00000000-0000-4000-8000-000000000910")
        val libOutfitId = UUID.fromString("00000000-0000-4000-8000-000000000911")
        val libOwnerId = UUID.fromString("11111111-1111-0000-0000-000100bba000")

        val noCopyLibShapeId = UUID.fromString("20000000-0000-4000-8000-000000000761")
        val personalPantsId = UUID.fromString("10000000-0000-4000-8000-000000000762")

        val createdLinks = Collections.synchronizedList(mutableListOf<String>())
        val linksSignal = TestSignal()
        val ais = object : AisOperations {
            override suspend fun copyCategory(folderId: String, targetFolderId: String): String = error("unused")
            override suspend fun moveCategory(folderId: String, targetFolderId: String): String = error("unused")
            override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = error("unused")
            override suspend fun renameFolder(folderId: String, newName: String): String = error("unused")
            override suspend fun deleteFolder(folderId: String): Boolean = true
            override suspend fun purgeFolder(folderId: String): Boolean = true
            override suspend fun moveItem(itemId: String, targetFolderId: String, newName: String): String = error("unused")
            override suspend fun copyItem(itemId: String, targetFolderId: String, newName: String): String = error("non-copyable item must not invoke copyItem")
            override suspend fun renameItem(itemId: String, newName: String): String = error("unused")
            override suspend fun deleteItem(itemId: String): Boolean = true
            override suspend fun postInventory(folderId: String, jsonPayload: String): String = error("unused")
            override suspend fun createLink(
                folderId: String,
                targetId: String,
                assetType: Int,
                invType: Int,
                name: String,
                description: String,
            ): String {
                val _ = createdLinks.add(targetId)
                linksSignal.signal()
                return UUID.randomUUID().toString()
            }

            override suspend fun createLinks(folderId: String, links: List<AisLinkRequest>): List<String?> = links.map { link ->
                createLink(folderId, link.targetId, link.assetType, link.invType, link.name, link.description)
            }
        }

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
            ): HttpResponse = when (url) {
                "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("InventoryAPIv3" to "http://sim.test/ais")).toByteArray(),
                )

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(http, scope)
                val notices = session.notices.recordIn(scope)
                val folders = skeletonFolders() +
                    InventoryFolder(objectsId, rootId, "Objects", 6, 1) +
                    InventoryFolder(shoppingFolderId, rootId, "Unpacked Box", -1, 1)
                val libFolders = listOf(
                    InventoryFolder(libRootId, null, "Library", 8, 1),
                    InventoryFolder(libOutfitId, libRootId, "Library Starter", 5, 1),
                )
                session.connect(
                    buildLogin(sim).copy(
                        inventorySkeleton = folders,
                        libraryRootId = libRootId.toString(),
                        libraryOwnerId = libOwnerId.toString(),
                        librarySkeleton = libFolders,
                    ),
                )
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }
                syncInitialWearables(sim, session)

                val udpSender = object : UdpInventoryPacketSender {
                    override fun createFolder(folderId: UUID, parentId: UUID, name: String, folderType: Int) = Unit
                    override fun updateFolder(folderId: UUID, parentId: UUID, name: String, folderType: Int) = Unit
                    override fun moveFolder(folderId: UUID, targetFolderId: UUID) = Unit
                    override fun removeFolder(folderId: UUID) = Unit
                    override fun purgeFolder(folderId: UUID) = Unit
                    override fun moveItem(itemId: UUID, targetFolderId: UUID, newName: String) = Unit
                    override fun removeItem(itemId: UUID) = Unit
                    override suspend fun copyItem(
                        itemId: UUID,
                        targetFolderId: UUID,
                        newName: String,
                        oldAgentId: UUID?,
                    ): String = ais.copyItem(itemId.toString(), targetFolderId.toString(), newName)
                }
                val repo = InventoryRepository(aisClient = ais, udpDataSource = UdpInventoryDataSource(packetSender = udpSender))
                ViewerSession::class.java.getDeclaredField("cachedInventoryRepo").apply { isAccessible = true }.set(session, repo)
                ViewerSession::class.java.getDeclaredField("cachedInventoryAisUrl").apply { isAccessible = true }.set(session, "http://sim.test/ais")

                val noCopyLibShape = InventoryItem(
                    id = noCopyLibShapeId,
                    parentId = libOutfitId,
                    name = "No-Copy Library Shape",
                    assetType = 13,
                    invType = 18,
                    description = "",
                    assetId = UUID.randomUUID(),
                    flags = WearableType.SHAPE.code,
                    ownerMask = 0,
                    ownerId = libOwnerId,
                )
                val personalPants = InventoryItem(
                    id = personalPantsId,
                    parentId = shoppingFolderId,
                    name = "Personal Pants",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = UUID.randomUUID(),
                    flags = WearableType.PANTS.code,
                )
                val shapeLink = InventoryItem(
                    id = UUID.randomUUID(),
                    parentId = shoppingFolderId,
                    name = "No-Copy Library Shape",
                    assetType = ViewerSession.AT_LINK,
                    invType = 18,
                    description = "",
                    assetId = noCopyLibShapeId,
                    flags = WearableType.SHAPE.code,
                )

                val invField = ViewerSession::class.java.getDeclaredField("_inventory").apply { isAccessible = true }

                @Suppress("UNCHECKED_CAST")
                val invFlow = invField.get(session) as kotlinx.coroutines.flow.MutableStateFlow<InventoryState>
                invFlow.value = invFlow.value.copy(
                    items = mapOf(
                        cofId to emptyList(),
                        shoppingFolderId to listOf(shapeLink, personalPants),
                        libOutfitId to listOf(noCopyLibShape),
                    ),
                    loaded = setOf(rootId, cofId, clothingFolderId, objectsId, shoppingFolderId, libOutfitId),
                )

                val _ = session.wearFolderOutfitItems(shoppingFolderId)

                val _ = notices.awaitStateValue(what = "skipped Library item notice") { list ->
                    list.filterIsInstance<ViewerNotice.Error>().firstOrNull { "Skipped 1 item that could not be copied" in it.text }
                }
                val wearingIds = sim.awaitState(what = "AgentIsNowWearing preserving prior shape") { f ->
                    f.packets.lastOrNull { it.first == Msg.AgentIsNowWearing }
                        ?.let { decodeAgentIsNowWearing(it.second).map { (id, _) -> id }.filter { it != Messages.NULL_UUID }.toSet() }
                        ?.takeIf { personalPantsId in it }
                }
                assertEquals(setOf(shapeTargetId, personalPantsId), wearingIds)
                assertFalse("Non-copyable Library Shape UUID must never be worn", noCopyLibShapeId in wearingIds)
                assertEquals(listOf(shapeTargetId), session.wornWearables.value[WearableType.SHAPE]?.map { it.itemId })

                linksSignal.awaitCondition(what = "COF link created for personal pants") { createdLinks.isNotEmpty() }
                assertEquals(setOf(personalPantsId.toString()), createdLinks.toSet())
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun wearFolderOutfitItemsPrefetchesUnloadedLibraryAttachmentLinkBeforeWearablesSync(): Unit = runBlocking {
        val objectsId = UUID.fromString("00000000-0000-4000-8000-000000000006")
        val shoppingFolderId = UUID.fromString("00000000-0000-4000-8000-000000000708")
        val libRootId = UUID.fromString("00000000-0000-4000-8000-000000000920")
        val libOutfitId = UUID.fromString("00000000-0000-4000-8000-000000000921")
        val libOwnerId = UUID.fromString("11111111-1111-0000-0000-000100bba000")

        val libShirtId = UUID.fromString("20000000-0000-4000-8000-000000000771")
        val libHatId = UUID.fromString("20000000-0000-4000-8000-000000000772")
        val copiedHatId = UUID.fromString("40000000-0000-4000-8000-000000000772")

        val fetchedItemIds = Collections.synchronizedList(mutableListOf<UUID>())
        val copiedItems = Collections.synchronizedList(mutableListOf<Pair<String, String>>())
        val createdLinks = Collections.synchronizedList(mutableListOf<String>())
        val linksSignal = TestSignal()
        val ais = object : AisOperations {
            override suspend fun copyCategory(folderId: String, targetFolderId: String): String = error("unused")
            override suspend fun moveCategory(folderId: String, targetFolderId: String): String = error("unused")
            override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = error("unused")
            override suspend fun renameFolder(folderId: String, newName: String): String = error("unused")
            override suspend fun deleteFolder(folderId: String): Boolean = true
            override suspend fun purgeFolder(folderId: String): Boolean = true
            override suspend fun moveItem(itemId: String, targetFolderId: String, newName: String): String = error("unused")
            override suspend fun copyItem(itemId: String, targetFolderId: String, newName: String): String {
                val _ = copiedItems.add(itemId to targetFolderId)
                return when (itemId) {
                    libHatId.toString() -> copiedHatId.toString()
                    else -> error("Unexpected copy for $itemId")
                }
            }
            override suspend fun renameItem(itemId: String, newName: String): String = error("unused")
            override suspend fun deleteItem(itemId: String): Boolean = true
            override suspend fun postInventory(folderId: String, jsonPayload: String): String = error("unused")
            override suspend fun createLink(
                folderId: String,
                targetId: String,
                assetType: Int,
                invType: Int,
                name: String,
                description: String,
            ): String {
                val _ = createdLinks.add(targetId)
                linksSignal.signal()
                return UUID.randomUUID().toString()
            }

            override suspend fun createLinks(folderId: String, links: List<AisLinkRequest>): List<String?> = links.map { link ->
                createLink(folderId, link.targetId, link.assetType, link.invType, link.name, link.description)
            }
        }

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
            ): HttpResponse = when (url) {
                "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "InventoryAPIv3" to "http://sim.test/ais",
                            "FetchInventory2" to "http://sim.test/fetch_items",
                        ),
                    ).toByteArray(),
                )

                "http://sim.test/fetch_items" -> {
                    val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                    val reqItems = (req["items"] as List<*>).map { (it as Map<*, *>)["item_id"] as UUID }
                    val _ = fetchedItemIds.addAll(reqItems)
                    val found = reqItems.mapNotNull { id ->
                        when (id) {
                            libHatId -> mapOf(
                                "item_id" to libHatId,
                                "parent_id" to libOutfitId,
                                "name" to "Library Hat",
                                "type" to 6,
                                "inv_type" to 6,
                                "flags" to 0,
                                "asset_id" to UUID.randomUUID(),
                                "permissions" to mapOf("owner_id" to libOwnerId, "owner_mask" to 0x7FFFFFFF),
                            )

                            libShirtId -> mapOf(
                                "item_id" to libShirtId,
                                "parent_id" to libOutfitId,
                                "name" to "Library Shirt",
                                "type" to 5,
                                "inv_type" to 18,
                                "flags" to WearableType.SHIRT.code,
                                "asset_id" to UUID.randomUUID(),
                                "permissions" to mapOf("owner_id" to libOwnerId, "owner_mask" to 0x7FFFFFFF),
                            )

                            else -> null
                        }
                    }
                    HttpResponse(200, Llsd.toXml(mapOf("items" to found)).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(http, scope)
                val notices = session.notices.recordIn(scope)
                val folders = skeletonFolders() +
                    InventoryFolder(objectsId, rootId, "Objects", 6, 1) +
                    InventoryFolder(shoppingFolderId, rootId, "Unpacked Box", -1, 1)
                val libFolders = listOf(
                    InventoryFolder(libRootId, null, "Library", 8, 1),
                    InventoryFolder(libOutfitId, libRootId, "Library Starter", 5, 1),
                )
                session.connect(
                    buildLogin(sim).copy(
                        inventorySkeleton = folders,
                        libraryRootId = libRootId.toString(),
                        libraryOwnerId = libOwnerId.toString(),
                        librarySkeleton = libFolders,
                    ),
                )
                val _ = session.capabilities.awaitStateValue(what = "FetchInventory2 cap") { it["FetchInventory2"] }
                // Wait for initial login AgentWearablesRequest, but do NOT inject AgentWearablesUpdate.
                val _ = sim.awaitPacket(Msg.AgentWearablesRequest)

                val udpSender = object : UdpInventoryPacketSender {
                    override fun createFolder(folderId: UUID, parentId: UUID, name: String, folderType: Int) = Unit
                    override fun updateFolder(folderId: UUID, parentId: UUID, name: String, folderType: Int) = Unit
                    override fun moveFolder(folderId: UUID, targetFolderId: UUID) = Unit
                    override fun removeFolder(folderId: UUID) = Unit
                    override fun purgeFolder(folderId: UUID) = Unit
                    override fun moveItem(itemId: UUID, targetFolderId: UUID, newName: String) = Unit
                    override fun removeItem(itemId: UUID) = Unit
                    override suspend fun copyItem(
                        itemId: UUID,
                        targetFolderId: UUID,
                        newName: String,
                        oldAgentId: UUID?,
                    ): String = ais.copyItem(itemId.toString(), targetFolderId.toString(), newName)
                }
                val repo = InventoryRepository(aisClient = ais, udpDataSource = UdpInventoryDataSource(packetSender = udpSender))
                ViewerSession::class.java.getDeclaredField("cachedInventoryRepo").apply { isAccessible = true }.set(session, repo)
                ViewerSession::class.java.getDeclaredField("cachedInventoryAisUrl").apply { isAccessible = true }.set(session, "http://sim.test/ais")

                val libShirtLink = InventoryItem(
                    id = UUID.randomUUID(),
                    parentId = shoppingFolderId,
                    name = "Library Shirt",
                    assetType = ViewerSession.AT_LINK,
                    invType = 18,
                    description = "",
                    assetId = libShirtId,
                    flags = WearableType.SHIRT.code,
                )
                val libHatLink = InventoryItem(
                    id = UUID.randomUUID(),
                    parentId = shoppingFolderId,
                    name = "Library Hat",
                    assetType = ViewerSession.AT_LINK,
                    invType = 6,
                    description = "",
                    assetId = libHatId,
                )

                val invField = ViewerSession::class.java.getDeclaredField("_inventory").apply { isAccessible = true }

                @Suppress("UNCHECKED_CAST")
                val invFlow = invField.get(session) as kotlinx.coroutines.flow.MutableStateFlow<InventoryState>
                invFlow.value = invFlow.value.copy(
                    items = mapOf(
                        cofId to emptyList(),
                        shoppingFolderId to listOf(libShirtLink, libHatLink),
                    ),
                    loaded = setOf(rootId, cofId, clothingFolderId, objectsId, shoppingFolderId),
                )

                val dispatched = session.wearFolderOutfitItems(shoppingFolderId)
                assertEquals("Unsynced wearFolderOutfitItems should return attachment-only count", 1, dispatched)

                val rezzedIds = sim.awaitState(what = "RezMultipleAttachmentsFromInv for copied prefetched Library hat") { f ->
                    f.packets.filter { it.first == Msg.RezMultipleAttachmentsFromInv }
                        .takeIf { it.isNotEmpty() }
                        ?.flatMap { decodeRezMultipleAttachments(it.second) }
                }
                assertTrue("FetchInventory2 must prefetch unloaded Library attachment link", libHatId in fetchedItemIds)
                assertEquals(listOf(copiedHatId), rezzedIds)
                assertFalse("Raw Library attachment UUID must never be rezzed", libHatId in rezzedIds)
                assertEquals(mapOf(libHatId.toString() to objectsId.toString()), copiedItems.toMap())
                assertTrue("Must not send AgentIsNowWearing before wearable sync", sim.packets.none { it.first == Msg.AgentIsNowWearing })

                linksSignal.awaitCondition(what = "COF link created for copied hat") { createdLinks.isNotEmpty() }
                assertEquals(setOf(copiedHatId.toString()), createdLinks.toSet())
                val _ = notices.awaitStateValue(what = "unsynced wearables notice") { list ->
                    list.filterIsInstance<ViewerNotice.Error>().firstOrNull { "Syncing current wearables" in it.text }
                }
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun wearFolderOutfitItemsDirectLibraryPathReturnsAttachmentOnlyCountBeforeWearablesSync(): Unit = runBlocking {
        val objectsId = UUID.fromString("00000000-0000-4000-8000-000000000006")
        val shoppingFolderId = UUID.fromString("00000000-0000-4000-8000-000000000709")
        val libRootId = UUID.fromString("00000000-0000-4000-8000-000000000930")
        val libOutfitId = UUID.fromString("00000000-0000-4000-8000-000000000931")
        val libOwnerId = UUID.fromString("11111111-1111-0000-0000-000100bba000")

        val libShirtId = UUID.fromString("20000000-0000-4000-8000-000000000781")
        val libHatId = UUID.fromString("20000000-0000-4000-8000-000000000782")
        val copiedHatId = UUID.fromString("40000000-0000-4000-8000-000000000782")

        val copiedItems = Collections.synchronizedList(mutableListOf<Pair<String, String>>())
        val ais = object : AisOperations {
            override suspend fun copyCategory(folderId: String, targetFolderId: String): String = error("unused")
            override suspend fun moveCategory(folderId: String, targetFolderId: String): String = error("unused")
            override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = error("unused")
            override suspend fun renameFolder(folderId: String, newName: String): String = error("unused")
            override suspend fun deleteFolder(folderId: String): Boolean = true
            override suspend fun purgeFolder(folderId: String): Boolean = true
            override suspend fun moveItem(itemId: String, targetFolderId: String, newName: String): String = error("unused")
            override suspend fun copyItem(itemId: String, targetFolderId: String, newName: String): String {
                val _ = copiedItems.add(itemId to targetFolderId)
                return when (itemId) {
                    libHatId.toString() -> copiedHatId.toString()
                    else -> error("Unexpected copy for $itemId")
                }
            }
            override suspend fun renameItem(itemId: String, newName: String): String = error("unused")
            override suspend fun deleteItem(itemId: String): Boolean = true
            override suspend fun postInventory(folderId: String, jsonPayload: String): String = error("unused")
            override suspend fun createLink(
                folderId: String,
                targetId: String,
                assetType: Int,
                invType: Int,
                name: String,
                description: String,
            ): String = UUID.randomUUID().toString()

            override suspend fun createLinks(folderId: String, links: List<AisLinkRequest>): List<String?> = links.map { UUID.randomUUID().toString() }
        }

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
            ): HttpResponse = when (url) {
                "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("InventoryAPIv3" to "http://sim.test/ais")).toByteArray(),
                )

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(http, scope)
                val notices = session.notices.recordIn(scope)
                val folders = skeletonFolders() +
                    InventoryFolder(objectsId, rootId, "Objects", 6, 1) +
                    InventoryFolder(shoppingFolderId, rootId, "Unpacked Box", -1, 1)
                val libFolders = listOf(
                    InventoryFolder(libRootId, null, "Library", 8, 1),
                    InventoryFolder(libOutfitId, libRootId, "Library Starter", 5, 1),
                )
                session.connect(
                    buildLogin(sim).copy(
                        inventorySkeleton = folders,
                        libraryRootId = libRootId.toString(),
                        libraryOwnerId = libOwnerId.toString(),
                        librarySkeleton = libFolders,
                    ),
                )
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }
                // Wait for initial login AgentWearablesRequest, but do NOT inject AgentWearablesUpdate.
                val _ = sim.awaitPacket(Msg.AgentWearablesRequest)

                val udpSender = object : UdpInventoryPacketSender {
                    override fun createFolder(folderId: UUID, parentId: UUID, name: String, folderType: Int) = Unit
                    override fun updateFolder(folderId: UUID, parentId: UUID, name: String, folderType: Int) = Unit
                    override fun moveFolder(folderId: UUID, targetFolderId: UUID) = Unit
                    override fun removeFolder(folderId: UUID) = Unit
                    override fun purgeFolder(folderId: UUID) = Unit
                    override fun moveItem(itemId: UUID, targetFolderId: UUID, newName: String) = Unit
                    override fun removeItem(itemId: UUID) = Unit
                    override suspend fun copyItem(
                        itemId: UUID,
                        targetFolderId: UUID,
                        newName: String,
                        oldAgentId: UUID?,
                    ): String = ais.copyItem(itemId.toString(), targetFolderId.toString(), newName)
                }
                val repo = InventoryRepository(aisClient = ais, udpDataSource = UdpInventoryDataSource(packetSender = udpSender))
                ViewerSession::class.java.getDeclaredField("cachedInventoryRepo").apply { isAccessible = true }.set(session, repo)
                ViewerSession::class.java.getDeclaredField("cachedInventoryAisUrl").apply { isAccessible = true }.set(session, "http://sim.test/ais")

                val libShirt = InventoryItem(
                    id = libShirtId,
                    parentId = libOutfitId,
                    name = "Library Shirt",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = UUID.randomUUID(),
                    flags = WearableType.SHIRT.code,
                    ownerId = libOwnerId,
                )
                val libHat = InventoryItem(
                    id = libHatId,
                    parentId = libOutfitId,
                    name = "Library Hat",
                    assetType = 6,
                    invType = 6,
                    description = "",
                    assetId = UUID.randomUUID(),
                    ownerId = libOwnerId,
                )
                val libShirtLink = InventoryItem(
                    id = UUID.randomUUID(),
                    parentId = shoppingFolderId,
                    name = "Library Shirt",
                    assetType = ViewerSession.AT_LINK,
                    invType = 18,
                    description = "",
                    assetId = libShirtId,
                    flags = WearableType.SHIRT.code,
                )
                val libHatLink = InventoryItem(
                    id = UUID.randomUUID(),
                    parentId = shoppingFolderId,
                    name = "Library Hat",
                    assetType = ViewerSession.AT_LINK,
                    invType = 6,
                    description = "",
                    assetId = libHatId,
                )

                val invField = ViewerSession::class.java.getDeclaredField("_inventory").apply { isAccessible = true }

                @Suppress("UNCHECKED_CAST")
                val invFlow = invField.get(session) as kotlinx.coroutines.flow.MutableStateFlow<InventoryState>
                invFlow.value = invFlow.value.copy(
                    items = mapOf(
                        cofId to emptyList(),
                        shoppingFolderId to listOf(libShirtLink, libHatLink),
                        libOutfitId to listOf(libShirt, libHat),
                    ),
                    loaded = setOf(rootId, cofId, clothingFolderId, objectsId, shoppingFolderId, libOutfitId),
                )

                val dispatched = session.wearFolderOutfitItems(shoppingFolderId)
                assertEquals("Direct Library path before wearable sync must return attachment-only count", 1, dispatched)

                val rezzedIds = sim.awaitState(what = "RezMultipleAttachmentsFromInv for copied Library hat") { f ->
                    f.packets.filter { it.first == Msg.RezMultipleAttachmentsFromInv }
                        .takeIf { it.isNotEmpty() }
                        ?.flatMap { decodeRezMultipleAttachments(it.second) }
                }
                assertEquals(listOf(copiedHatId), rezzedIds)
                assertEquals(mapOf(libHatId.toString() to objectsId.toString()), copiedItems.toMap())
                assertTrue("Must not send AgentIsNowWearing before wearable sync", sim.packets.none { it.first == Msg.AgentIsNowWearing })
                assertTrue("_wornWearables must remain empty before wearable sync", session.wornWearables.value.isEmpty())
                val _ = notices.awaitStateValue(what = "unsynced wearables notice") { list ->
                    list.filterIsInstance<ViewerNotice.Error>().firstOrNull { "Syncing current wearables" in it.text }
                }
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun wearFolderOutfitItemsAbortsCommitWhenDisconnectedDuringLibraryCopy(): Unit = runBlocking {
        val objectsId = UUID.fromString("00000000-0000-4000-8000-000000000006")
        val shoppingFolderId = UUID.fromString("00000000-0000-4000-8000-00000000070a")
        val libRootId = UUID.fromString("00000000-0000-4000-8000-000000000940")
        val libOutfitId = UUID.fromString("00000000-0000-4000-8000-000000000941")
        val libOwnerId = UUID.fromString("11111111-1111-0000-0000-000100bba000")

        val libShirtId = UUID.fromString("20000000-0000-4000-8000-000000000791")
        val libHatId = UUID.fromString("20000000-0000-4000-8000-000000000792")
        val copiedShirtId = UUID.fromString("40000000-0000-4000-8000-000000000791")
        val copiedHatId = UUID.fromString("40000000-0000-4000-8000-000000000792")

        val copyStarted = CompletableDeferred<Unit>()
        val allowCopyToFinish = CompletableDeferred<Unit>()
        val uncaughtErrors = Collections.synchronizedList(mutableListOf<Throwable>())
        val exceptionHandler = kotlinx.coroutines.CoroutineExceptionHandler { _, throwable ->
            val _ = uncaughtErrors.add(throwable)
        }

        val ais = object : AisOperations {
            override suspend fun copyCategory(folderId: String, targetFolderId: String): String = error("unused")
            override suspend fun moveCategory(folderId: String, targetFolderId: String): String = error("unused")
            override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = error("unused")
            override suspend fun renameFolder(folderId: String, newName: String): String = error("unused")
            override suspend fun deleteFolder(folderId: String): Boolean = true
            override suspend fun purgeFolder(folderId: String): Boolean = true
            override suspend fun moveItem(itemId: String, targetFolderId: String, newName: String): String = error("unused")
            override suspend fun copyItem(itemId: String, targetFolderId: String, newName: String): String {
                val _ = copyStarted.complete(Unit)
                allowCopyToFinish.await()
                return when (itemId) {
                    libShirtId.toString() -> copiedShirtId.toString()
                    libHatId.toString() -> copiedHatId.toString()
                    else -> error("Unexpected copy for $itemId")
                }
            }
            override suspend fun renameItem(itemId: String, newName: String): String = error("unused")
            override suspend fun deleteItem(itemId: String): Boolean = true
            override suspend fun postInventory(folderId: String, jsonPayload: String): String = error("unused")
            override suspend fun createLink(
                folderId: String,
                targetId: String,
                assetType: Int,
                invType: Int,
                name: String,
                description: String,
            ): String = UUID.randomUUID().toString()

            override suspend fun createLinks(folderId: String, links: List<AisLinkRequest>): List<String?> = links.map { UUID.randomUUID().toString() }
        }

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
            ): HttpResponse = when (url) {
                "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("InventoryAPIv3" to "http://sim.test/ais")).toByteArray(),
                )

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + exceptionHandler)
            try {
                val session = createTestViewerSession(http, scope)
                val folders = skeletonFolders() +
                    InventoryFolder(objectsId, rootId, "Objects", 6, 1) +
                    InventoryFolder(shoppingFolderId, rootId, "Unpacked Box", -1, 1)
                val libFolders = listOf(
                    InventoryFolder(libRootId, null, "Library", 8, 1),
                    InventoryFolder(libOutfitId, libRootId, "Library Starter", 5, 1),
                )
                session.connect(
                    buildLogin(sim).copy(
                        inventorySkeleton = folders,
                        libraryRootId = libRootId.toString(),
                        libraryOwnerId = libOwnerId.toString(),
                        librarySkeleton = libFolders,
                    ),
                )
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }
                syncInitialWearables(sim, session)

                val udpSender = object : UdpInventoryPacketSender {
                    override fun createFolder(folderId: UUID, parentId: UUID, name: String, folderType: Int) = Unit
                    override fun updateFolder(folderId: UUID, parentId: UUID, name: String, folderType: Int) = Unit
                    override fun moveFolder(folderId: UUID, targetFolderId: UUID) = Unit
                    override fun removeFolder(folderId: UUID) = Unit
                    override fun purgeFolder(folderId: UUID) = Unit
                    override fun moveItem(itemId: UUID, targetFolderId: UUID, newName: String) = Unit
                    override fun removeItem(itemId: UUID) = Unit
                    override suspend fun copyItem(
                        itemId: UUID,
                        targetFolderId: UUID,
                        newName: String,
                        oldAgentId: UUID?,
                    ): String = ais.copyItem(itemId.toString(), targetFolderId.toString(), newName)
                }
                val repo = InventoryRepository(aisClient = ais, udpDataSource = UdpInventoryDataSource(packetSender = udpSender))
                ViewerSession::class.java.getDeclaredField("cachedInventoryRepo").apply { isAccessible = true }.set(session, repo)
                ViewerSession::class.java.getDeclaredField("cachedInventoryAisUrl").apply { isAccessible = true }.set(session, "http://sim.test/ais")

                val libShirt = InventoryItem(
                    id = libShirtId,
                    parentId = libOutfitId,
                    name = "Library Shirt",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = UUID.randomUUID(),
                    flags = WearableType.SHIRT.code,
                    ownerId = libOwnerId,
                )
                val libHat = InventoryItem(
                    id = libHatId,
                    parentId = libOutfitId,
                    name = "Library Hat",
                    assetType = 6,
                    invType = 6,
                    description = "",
                    assetId = UUID.randomUUID(),
                    ownerId = libOwnerId,
                )
                val libShirtLink = InventoryItem(
                    id = UUID.randomUUID(),
                    parentId = shoppingFolderId,
                    name = "Library Shirt",
                    assetType = ViewerSession.AT_LINK,
                    invType = 18,
                    description = "",
                    assetId = libShirtId,
                    flags = WearableType.SHIRT.code,
                )
                val libHatLink = InventoryItem(
                    id = UUID.randomUUID(),
                    parentId = shoppingFolderId,
                    name = "Library Hat",
                    assetType = ViewerSession.AT_LINK,
                    invType = 6,
                    description = "",
                    assetId = libHatId,
                )

                val invField = ViewerSession::class.java.getDeclaredField("_inventory").apply { isAccessible = true }

                @Suppress("UNCHECKED_CAST")
                val invFlow = invField.get(session) as kotlinx.coroutines.flow.MutableStateFlow<InventoryState>
                invFlow.value = invFlow.value.copy(
                    items = mapOf(
                        cofId to emptyList(),
                        shoppingFolderId to listOf(libShirtLink, libHatLink),
                        libOutfitId to listOf(libShirt, libHat),
                    ),
                    loaded = setOf(rootId, cofId, clothingFolderId, objectsId, shoppingFolderId, libOutfitId),
                )

                val wearingCountBefore = sim.packets.count { it.first == Msg.AgentIsNowWearing }
                val rezCountBefore = sim.packets.count { it.first == Msg.RezMultipleAttachmentsFromInv }

                val dispatched = session.wearFolderOutfitItems(shoppingFolderId)
                assertEquals(2, dispatched)

                // Wait until Library copy is in flight, then disconnect before it finishes.
                copyStarted.await()
                val stateField = ViewerSession::class.java.getDeclaredField("_state").apply { isAccessible = true }

                @Suppress("UNCHECKED_CAST")
                val stateFlow = stateField.get(session) as kotlinx.coroutines.flow.MutableStateFlow<app.linkpoint.core.model.ConnectionState>
                stateFlow.value = app.linkpoint.core.model.ConnectionState.DISCONNECTED
                ViewerSession::class.java.getDeclaredField("circuit").apply { isAccessible = true }.set(session, null)

                val _ = allowCopyToFinish.complete(Unit)

                // Wait until the outfit mutation lock is released (applyFolderOutfitItemsAsync finished).
                val mutexField = ViewerSession::class.java.getDeclaredField("outfitMutationMutex").apply { isAccessible = true }
                val mutex = mutexField.get(session) as kotlinx.coroutines.sync.Mutex
                mutex.lock()
                mutex.unlock()

                assertTrue("Mid-copy disconnect must not throw uncaught exceptions: $uncaughtErrors", uncaughtErrors.isEmpty())
                assertEquals(
                    "Mid-copy disconnect must not mutate _wornWearables",
                    listOf(shapeTargetId),
                    session.wornWearables.value.values.flatten().map { it.itemId },
                )
                assertEquals(
                    "Mid-copy disconnect must not send AgentIsNowWearing",
                    wearingCountBefore,
                    sim.packets.count { it.first == Msg.AgentIsNowWearing },
                )
                assertEquals(
                    "Mid-copy disconnect must not send RezMultipleAttachmentsFromInv",
                    rezCountBefore,
                    sim.packets.count { it.first == Msg.RezMultipleAttachmentsFromInv },
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `wearOutfitFolderResult replace skips re-rezzing shared worn attachments, deduplicates targets, and keeps COF complete`() = runBlocking {
        val sharedBodyId = UUID.randomUUID()
        val sharedHudId = UUID.randomUUID()
        val removedHatId = UUID.randomUUID()
        val newRingId = UUID.randomUUID()
        val staleCofItemId = UUID.randomUUID()
        val tempCuffId = UUID.randomUUID()
        val nextOutfitId = UUID.randomUUID()
        val allWornOutfitId = UUID.randomUUID()

        val folders = skeletonFolders() +
            InventoryFolder(nextOutfitId, myOutfitsId, "Next Outfit", -1, 1) +
            InventoryFolder(allWornOutfitId, myOutfitsId, "All Worn Outfit", -1, 1)

        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
            override suspend fun request(
                method: String,
                url: String,
                body: ByteArray?,
                contentType: String?,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(404, ByteArray(0))
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val notices = Collections.synchronizedList(mutableListOf<ViewerNotice>())
            val session = createTestViewerSession(http, scope)
            val noticeJob = scope.launch { session.notices.collect { notices += it } }
            try {
                session.connect(buildLogin(sim).copy(inventorySkeleton = folders))
                syncInitialWearables(sim, session)

                val selfLocalId = 100L
                session.scene.putForTest(SimObject(localId = selfLocalId, fullId = sim.agent, pcode = PCode.AVATAR))
                session.scene.putForTest(
                    SimObject(
                        localId = 101L,
                        fullId = UUID.randomUUID(),
                        parentId = selfLocalId,
                        attachmentPoint = 1, // Chest
                        attachItemId = sharedBodyId,
                    ),
                )
                session.scene.putForTest(
                    SimObject(
                        localId = 102L,
                        fullId = UUID.randomUUID(),
                        parentId = selfLocalId,
                        attachmentPoint = 35, // HUD Center
                        attachItemId = sharedHudId,
                    ),
                )
                session.scene.putForTest(
                    SimObject(
                        localId = 103L,
                        fullId = UUID.randomUUID(),
                        parentId = selfLocalId,
                        attachmentPoint = 2, // Skull
                        attachItemId = removedHatId,
                    ),
                )
                session.scene.putForTest(
                    SimObject(
                        localId = 104L,
                        fullId = UUID.randomUUID(),
                        parentId = selfLocalId,
                        attachmentPoint = 6, // Right Hand
                        attachItemId = tempCuffId,
                        updateFlags = SimObject.FLAGS_TEMPORARY_ON_REZ,
                    ),
                )
                session.attachmentStateReconciler.recordAttach(listOf(sharedBodyId), attachmentPt = 1)
                session.attachmentStateReconciler.recordAttach(listOf(sharedHudId), attachmentPt = 35)
                session.attachmentStateReconciler.recordAttach(listOf(removedHatId), attachmentPt = 2)

                val sharedBodyItem = InventoryItem(sharedBodyId, clothingFolderId, "Mesh Body", 6, 6, "", UUID.randomUUID())
                val sharedHudItem = InventoryItem(sharedHudId, clothingFolderId, "AO HUD", 6, 6, "", UUID.randomUUID())
                val removedHatItem = InventoryItem(removedHatId, clothingFolderId, "Old Hat", 6, 6, "", UUID.randomUUID())
                val newRingItem = InventoryItem(newRingId, clothingFolderId, "New Ring", 6, 6, "", UUID.randomUUID())
                val staleCofItem = InventoryItem(staleCofItemId, clothingFolderId, "Missing Cape", 6, 6, "", UUID.randomUUID())
                val tempCuffItem = InventoryItem(tempCuffId, clothingFolderId, "Cuff", 6, 6, "", UUID.randomUUID())

                val cofShapeLink = InventoryItem(cofShapeLinkId, cofId, "Classic Shape", ViewerSession.AT_LINK, 18, "", shapeTargetId, flags = 0)
                val cofSharedBodyLink = InventoryItem(UUID.randomUUID(), cofId, "Mesh Body", ViewerSession.AT_LINK, 6, "", sharedBodyId)
                val cofSharedHudLink = InventoryItem(UUID.randomUUID(), cofId, "AO HUD", ViewerSession.AT_LINK, 6, "", sharedHudId)
                val cofRemovedHatLink = InventoryItem(UUID.randomUUID(), cofId, "Old Hat", ViewerSession.AT_LINK, 6, "", removedHatId)
                val cofStaleLink = InventoryItem(UUID.randomUUID(), cofId, "Missing Cape", ViewerSession.AT_LINK, 6, "", staleCofItemId)

                val nextOutfitLinks = listOf(
                    InventoryItem(UUID.randomUUID(), nextOutfitId, "Mesh Body", ViewerSession.AT_LINK, 6, "", sharedBodyId),
                    InventoryItem(UUID.randomUUID(), nextOutfitId, "AO HUD", ViewerSession.AT_LINK, 6, "", sharedHudId),
                    InventoryItem(UUID.randomUUID(), nextOutfitId, "New Ring", ViewerSession.AT_LINK, 6, "", newRingId),
                    InventoryItem(UUID.randomUUID(), nextOutfitId, "New Ring (dup)", ViewerSession.AT_LINK, 6, "", newRingId),
                    InventoryItem(UUID.randomUUID(), nextOutfitId, "Missing Cape", ViewerSession.AT_LINK, 6, "", staleCofItemId),
                    InventoryItem(UUID.randomUUID(), nextOutfitId, "Cuff", ViewerSession.AT_LINK, 6, "", tempCuffId),
                )
                val allWornLinks = listOf(
                    InventoryItem(UUID.randomUUID(), allWornOutfitId, "Mesh Body", ViewerSession.AT_LINK, 6, "", sharedBodyId),
                    InventoryItem(UUID.randomUUID(), allWornOutfitId, "AO HUD", ViewerSession.AT_LINK, 6, "", sharedHudId),
                )

                val invField = ViewerSession::class.java.getDeclaredField("_inventory").apply { isAccessible = true }

                @Suppress("UNCHECKED_CAST")
                val invFlow = invField.get(session) as kotlinx.coroutines.flow.MutableStateFlow<InventoryState>
                invFlow.value = invFlow.value.copy(
                    items = mapOf(
                        clothingFolderId to listOf(sharedBodyItem, sharedHudItem, removedHatItem, newRingItem, staleCofItem, tempCuffItem),
                        cofId to listOf(cofShapeLink, cofSharedBodyLink, cofSharedHudLink, cofRemovedHatLink, cofStaleLink),
                        nextOutfitId to nextOutfitLinks,
                        allWornOutfitId to allWornLinks,
                    ),
                    loaded = setOf(rootId, cofId, myOutfitsId, clothingFolderId, nextOutfitId, allWornOutfitId),
                )

                val packetCountBefore = sim.packets.size
                val result = session.wearOutfitFolderResult(nextOutfitId, replace = true)
                assertTrue("Expected Success, got $result", result is OutfitActionResult.Success)

                val rezPackets = sim.packets.drop(packetCountBefore).filter { it.first == Msg.RezMultipleAttachmentsFromInv }
                val rezzedIds = rezPackets.flatMap { decodeRezMultipleAttachments(it.second) }
                assertEquals(
                    "Only unworn deduplicated items (including stale COF and temp-only item) should be rezzed",
                    listOf(newRingId, staleCofItemId, tempCuffId),
                    rezzedIds,
                )
                assertFalse("Already-worn body must not be re-rezzed", sharedBodyId in rezzedIds)
                assertFalse("Already-worn HUD must not be re-rezzed", sharedHudId in rezzedIds)

                val pendingUnknown = session.attachmentStateReconciler.snapshotPendingUnknownPointItemIds()
                assertFalse("Already-worn body must not enter pendingUnknownPointItemIds", sharedBodyId in pendingUnknown)
                assertFalse("Already-worn HUD must not enter pendingUnknownPointItemIds", sharedHudId in pendingUnknown)
                assertTrue("Newly rezzed ring should be pending unknown-point confirmation", newRingId in pendingUnknown)
                assertTrue("Stale-COF item should be pending unknown-point confirmation", staleCofItemId in pendingUnknown)
                assertTrue("Inventory cuff replacing temp cuff should be pending unknown-point confirmation", tempCuffId in pendingUnknown)

                val linkTargets = sim.packets
                    .filter { it.first == Msg.LinkInventoryItem }
                    .map { decodeLinkInventoryItemTarget(it.second) }
                assertTrue("New ring should be linked in COF", newRingId in linkTargets)
                assertTrue("Cuff should be linked in COF", tempCuffId in linkTargets)

                // Now replace with an outfit whose attachments are ALL already worn.
                val packetCountBeforeAllWorn = sim.packets.size
                val noticesBeforeAllWorn = notices.size
                val allWornResult = session.wearOutfitFolderResult(allWornOutfitId, replace = true)
                assertTrue("All-worn outfit replace must succeed, got $allWornResult", allWornResult is OutfitActionResult.Success)
                val allWornRezPackets = sim.packets.drop(packetCountBeforeAllWorn).filter { it.first == Msg.RezMultipleAttachmentsFromInv }
                assertTrue("All-worn outfit replace must send zero RezMultipleAttachmentsFromInv packets", allWornRezPackets.isEmpty())
                val newNotices = notices.drop(noticesBeforeAllWorn)
                assertFalse(
                    "All-worn outfit replace must not emit a false RLVa restriction notice",
                    newNotices.any { it is ViewerNotice.Error && it.typedReason == SessionNoticeReason.RlvaOutfitRestricted },
                )
            } finally {
                noticeJob.cancel()
                scope.cancel()
            }
        }
    }

    @Test
    fun `wearFolderOutfitItems skips already-worn HUD, deduplicates targets, keeps COF complete, and handles all-worn folder`() = runBlocking {
        val wornHudId = UUID.randomUUID()
        val newNecklaceId = UUID.randomUUID()
        val newBraceletId = UUID.randomUUID()
        val accessoryFolderId = UUID.randomUUID()
        val allWornFolderId = UUID.randomUUID()

        val folders = skeletonFolders() +
            InventoryFolder(accessoryFolderId, rootId, "Accessories", -1, 1) +
            InventoryFolder(allWornFolderId, rootId, "Already Worn", -1, 1)

        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
            override suspend fun request(
                method: String,
                url: String,
                body: ByteArray?,
                contentType: String?,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(404, ByteArray(0))
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val notices = Collections.synchronizedList(mutableListOf<ViewerNotice>())
            val session = createTestViewerSession(http, scope)
            val noticeJob = scope.launch { session.notices.collect { notices += it } }
            try {
                session.connect(buildLogin(sim).copy(inventorySkeleton = folders))
                syncInitialWearables(sim, session)

                val selfLocalId = 100L
                session.scene.putForTest(SimObject(localId = selfLocalId, fullId = sim.agent, pcode = PCode.AVATAR))
                session.scene.putForTest(
                    SimObject(
                        localId = 101L,
                        fullId = UUID.randomUUID(),
                        parentId = selfLocalId,
                        attachmentPoint = 35, // HUD Center
                        attachItemId = wornHudId,
                    ),
                )
                session.attachmentStateReconciler.recordAttach(listOf(wornHudId), attachmentPt = 35)

                val wornHudItem = InventoryItem(wornHudId, clothingFolderId, "Worn HUD", 6, 6, "", UUID.randomUUID())
                val necklaceItem = InventoryItem(newNecklaceId, clothingFolderId, "Necklace", 6, 6, "", UUID.randomUUID())
                val braceletItem = InventoryItem(newBraceletId, clothingFolderId, "Bracelet", 6, 6, "", UUID.randomUUID())

                val accessoryItems = listOf(
                    InventoryItem(UUID.randomUUID(), accessoryFolderId, "Worn HUD", ViewerSession.AT_LINK, 6, "", wornHudId),
                    InventoryItem(UUID.randomUUID(), accessoryFolderId, "Necklace", ViewerSession.AT_LINK, 6, "", newNecklaceId),
                    InventoryItem(UUID.randomUUID(), accessoryFolderId, "Necklace (dup)", ViewerSession.AT_LINK, 6, "", newNecklaceId),
                    InventoryItem(UUID.randomUUID(), accessoryFolderId, "Bracelet", ViewerSession.AT_LINK, 6, "", newBraceletId),
                )
                val allWornItems = listOf(
                    InventoryItem(UUID.randomUUID(), allWornFolderId, "Worn HUD", ViewerSession.AT_LINK, 6, "", wornHudId),
                )

                val invField = ViewerSession::class.java.getDeclaredField("_inventory").apply { isAccessible = true }

                @Suppress("UNCHECKED_CAST")
                val invFlow = invField.get(session) as kotlinx.coroutines.flow.MutableStateFlow<InventoryState>
                invFlow.value = invFlow.value.copy(
                    items = mapOf(
                        clothingFolderId to listOf(wornHudItem, necklaceItem, braceletItem),
                        cofId to emptyList(),
                        accessoryFolderId to accessoryItems,
                        allWornFolderId to allWornItems,
                    ),
                    loaded = setOf(rootId, cofId, clothingFolderId, accessoryFolderId, allWornFolderId),
                )

                val packetCountBefore = sim.packets.size
                val appliedCount = session.wearFolderOutfitItems(accessoryFolderId)
                assertEquals(4, appliedCount)

                // awaitCondition, not awaitState: FakeSim.awaitState returns
                // the first non-null check result, and a Boolean false is
                // non-null, so a predicate passed to it never actually waits
                // for the UDP packets to reach the fake sim.
                sim.awaitCondition(what = "folder rez and COF links sent") { f ->
                    val hasRez = f.packets.drop(packetCountBefore).any { it.first == Msg.RezMultipleAttachmentsFromInv }
                    val linkTargets = f.packets
                        .filter { it.first == Msg.LinkInventoryItem }
                        .map { decodeLinkInventoryItemTarget(it.second) }
                        .toSet()
                    hasRez && wornHudId in linkTargets && newNecklaceId in linkTargets && newBraceletId in linkTargets
                }

                val rezPackets = sim.packets.drop(packetCountBefore).filter { it.first == Msg.RezMultipleAttachmentsFromInv }
                val rezzedIds = rezPackets.flatMap { decodeRezMultipleAttachments(it.second) }
                assertEquals(
                    "Only unworn deduplicated folder attachments should be rezzed",
                    listOf(newNecklaceId, newBraceletId),
                    rezzedIds,
                )
                assertFalse("Already-worn HUD must not be re-rezzed", wornHudId in rezzedIds)
                assertFalse(
                    "Already-worn HUD must not enter pendingUnknownPointItemIds",
                    wornHudId in session.attachmentStateReconciler.snapshotPendingUnknownPointItemIds(),
                )

                // Now wear a folder where every attachment is already worn.
                val packetCountBeforeAllWorn = sim.packets.size
                val noticesBeforeAllWorn = notices.size
                val allWornCount = session.wearFolderOutfitItems(allWornFolderId)
                assertEquals(1, allWornCount)

                val mutexField = ViewerSession::class.java.getDeclaredField("outfitMutationMutex").apply { isAccessible = true }
                val mutex = mutexField.get(session) as kotlinx.coroutines.sync.Mutex
                mutex.lock()
                mutex.unlock()

                val allWornRezPackets = sim.packets.drop(packetCountBeforeAllWorn).filter { it.first == Msg.RezMultipleAttachmentsFromInv }
                assertTrue("All-worn folder must send zero RezMultipleAttachmentsFromInv packets", allWornRezPackets.isEmpty())
                val newNotices = notices.drop(noticesBeforeAllWorn)
                assertFalse(
                    "All-worn folder must not emit a false RLVa restriction notice",
                    newNotices.any { it is ViewerNotice.Error && it.typedReason == SessionNoticeReason.RlvaOutfitRestricted },
                )
            } finally {
                noticeJob.cancel()
                scope.cancel()
            }
        }
    }

    @Test
    fun `wearOutfitFolderResult guards batch attachments in pendingOptimisticCofAdds during COF sync and clears on completion and error`(): Unit = runBlocking {
        val outfit1Id = UUID.randomUUID()
        val outfit2Id = UUID.randomUUID()
        val att1Id = UUID.randomUUID()
        val att2Id = UUID.randomUUID()
        val att3Id = UUID.randomUUID()

        val folders = skeletonFolders() +
            InventoryFolder(outfit1Id, rootId, "Batch Outfit 1", 5, 1) +
            InventoryFolder(outfit2Id, rootId, "Batch Outfit 2", 5, 1)

        val createLinksBatches = Collections.synchronizedList(mutableListOf<List<String>>())
        var enteredSync = CompletableDeferred<Unit>()
        var releaseSync = CompletableDeferred<Unit>()
        var failSync = false

        val ais = object : AisOperations {
            override suspend fun copyCategory(folderId: String, targetFolderId: String): String = error("unused")
            override suspend fun moveCategory(folderId: String, targetFolderId: String): String = error("unused")
            override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = error("unused")
            override suspend fun renameFolder(folderId: String, newName: String): String = error("unused")
            override suspend fun deleteFolder(folderId: String): Boolean = true
            override suspend fun purgeFolder(folderId: String): Boolean = true
            override suspend fun moveItem(itemId: String, targetFolderId: String, newName: String): String = error("unused")
            override suspend fun copyItem(itemId: String, targetFolderId: String, newName: String): String = error("unused")
            override suspend fun renameItem(itemId: String, newName: String): String = error("unused")
            override suspend fun deleteItem(itemId: String): Boolean = true
            override suspend fun postInventory(folderId: String, jsonPayload: String): String = error("unused")
            override suspend fun createLink(
                folderId: String,
                targetId: String,
                assetType: Int,
                invType: Int,
                name: String,
                description: String,
            ): String = UUID.randomUUID().toString()

            override suspend fun createLinks(folderId: String, links: List<AisLinkRequest>): List<String?> {
                val _ = createLinksBatches.add(links.map { it.targetId })
                val _ = enteredSync.complete(Unit)
                releaseSync.await()
                if (failSync) {
                    throw java.io.IOException("Simulated COF sync failure")
                }
                return links.map { UUID.randomUUID().toString() }
            }
        }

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
            ): HttpResponse = when (url) {
                "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("InventoryAPIv3" to "http://sim.test/ais")).toByteArray(),
                )

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(http, scope)
                session.connect(buildLogin(sim).copy(inventorySkeleton = folders))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }
                syncInitialWearables(sim, session)

                val udpSender = object : UdpInventoryPacketSender {
                    override fun createFolder(folderId: UUID, parentId: UUID, name: String, folderType: Int) = Unit
                    override fun updateFolder(folderId: UUID, parentId: UUID, name: String, folderType: Int) = Unit
                    override fun moveFolder(folderId: UUID, targetFolderId: UUID) = Unit
                    override fun removeFolder(folderId: UUID) = Unit
                    override fun purgeFolder(folderId: UUID) = Unit
                    override fun moveItem(itemId: UUID, targetFolderId: UUID, newName: String) = Unit
                    override fun removeItem(itemId: UUID) = Unit
                    override suspend fun copyItem(itemId: UUID, targetFolderId: UUID, newName: String, oldAgentId: UUID?): String = error("unused")
                }
                val repo = InventoryRepository(aisClient = ais, udpDataSource = UdpInventoryDataSource(packetSender = udpSender))
                ViewerSession::class.java.getDeclaredField("cachedInventoryRepo").apply { isAccessible = true }.set(session, repo)
                ViewerSession::class.java.getDeclaredField("cachedInventoryAisUrl").apply { isAccessible = true }.set(session, "http://sim.test/ais")

                val selfLocalId = 100L
                session.scene.putForTest(SimObject(localId = selfLocalId, fullId = sim.agent, pcode = PCode.AVATAR))

                val att1 = InventoryItem(att1Id, clothingFolderId, "Crown", 6, 6, "", UUID.randomUUID())
                val att2 = InventoryItem(att2Id, clothingFolderId, "Cape", 6, 6, "", UUID.randomUUID())
                val att3 = InventoryItem(att3Id, clothingFolderId, "Staff", 6, 6, "", UUID.randomUUID())

                val invField = ViewerSession::class.java.getDeclaredField("_inventory").apply { isAccessible = true }

                @Suppress("UNCHECKED_CAST")
                val invFlow = invField.get(session) as kotlinx.coroutines.flow.MutableStateFlow<InventoryState>
                invFlow.value = invFlow.value.copy(
                    items = mapOf(
                        clothingFolderId to listOf(att1, att2, att3),
                        cofId to emptyList(),
                        outfit1Id to listOf(
                            InventoryItem(UUID.randomUUID(), outfit1Id, "Crown", ViewerSession.AT_LINK, 6, "", att1Id),
                            InventoryItem(UUID.randomUUID(), outfit1Id, "Cape", ViewerSession.AT_LINK, 6, "", att2Id),
                        ),
                        outfit2Id to listOf(
                            InventoryItem(UUID.randomUUID(), outfit2Id, "Staff", ViewerSession.AT_LINK, 6, "", att3Id),
                        ),
                    ),
                    loaded = setOf(rootId, cofId, clothingFolderId, outfit1Id, outfit2Id),
                )

                val reconcileMethod = ViewerSession::class.java.getDeclaredMethod("reconcileAttachmentLifecycle").apply { isAccessible = true }

                // 1. Success path: simulator Attached events arriving mid-COF-sync must not enqueue duplicate syncAddItems.
                val wearJob = scope.launch {
                    val result = session.wearOutfitFolderResult(outfit1Id, replace = false)
                    assertTrue("Expected wearOutfitFolderResult to succeed, got $result", result.isSuccess)
                }
                withTimeout(5_000L) { enteredSync.await() }

                assertTrue("att1 must be guarded in pendingOptimisticCofAdds during COF sync", session.attachmentStateReconciler.isPendingOptimisticCofAdd(att1Id))
                assertTrue("att2 must be guarded in pendingOptimisticCofAdds during COF sync", session.attachmentStateReconciler.isPendingOptimisticCofAdd(att2Id))

                session.scene.putForTest(SimObject(localId = 201L, fullId = UUID.randomUUID(), parentId = selfLocalId, attachmentPoint = 2, attachItemId = att1Id))
                session.scene.putForTest(SimObject(localId = 202L, fullId = UUID.randomUUID(), parentId = selfLocalId, attachmentPoint = 9, attachItemId = att2Id))
                val _ = reconcileMethod.invoke(session)

                val _ = releaseSync.complete(Unit)
                withTimeout(5_000L) { wearJob.join() }

                assertEquals("Simulator Attached events must not enqueue duplicate COF syncAddItems jobs", 1, createLinksBatches.size)
                assertEquals(setOf(att1Id.toString(), att2Id.toString()), createLinksBatches.single().toSet())
                assertFalse("att1 guard must be cleared after COF sync completes", session.attachmentStateReconciler.isPendingOptimisticCofAdd(att1Id))
                assertFalse("att2 guard must be cleared after COF sync completes", session.attachmentStateReconciler.isPendingOptimisticCofAdd(att2Id))

                // 2. Error path: throwing inside COF sync must still clear pendingOptimisticCofAdds.
                enteredSync = CompletableDeferred()
                releaseSync = CompletableDeferred()
                failSync = true
                val errorJob = scope.launch {
                    val _ = runCatching { session.wearOutfitFolderResult(outfit2Id, replace = false) }
                }
                withTimeout(5_000L) { enteredSync.await() }
                assertTrue("att3 must be guarded during COF sync", session.attachmentStateReconciler.isPendingOptimisticCofAdd(att3Id))
                val _ = releaseSync.complete(Unit)
                withTimeout(5_000L) { errorJob.join() }
                assertFalse("att3 guard must be cleared when COF sync throws", session.attachmentStateReconciler.isPendingOptimisticCofAdd(att3Id))
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `wearFolderOutfitItems guards batch attachments in pendingOptimisticCofAdds during async COF sync and clears on completion and error`(): Unit = runBlocking {
        val folder1Id = UUID.randomUUID()
        val folder2Id = UUID.randomUUID()
        val att1Id = UUID.randomUUID()
        val att2Id = UUID.randomUUID()
        val att3Id = UUID.randomUUID()

        val folders = skeletonFolders() +
            InventoryFolder(folder1Id, rootId, "Folder Wear 1", -1, 1) +
            InventoryFolder(folder2Id, rootId, "Folder Wear 2", -1, 1)

        val createLinksBatches = Collections.synchronizedList(mutableListOf<List<String>>())
        var enteredSync = CompletableDeferred<Unit>()
        var releaseSync = CompletableDeferred<Unit>()
        var failSync = false

        val ais = object : AisOperations {
            override suspend fun copyCategory(folderId: String, targetFolderId: String): String = error("unused")
            override suspend fun moveCategory(folderId: String, targetFolderId: String): String = error("unused")
            override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = error("unused")
            override suspend fun renameFolder(folderId: String, newName: String): String = error("unused")
            override suspend fun deleteFolder(folderId: String): Boolean = true
            override suspend fun purgeFolder(folderId: String): Boolean = true
            override suspend fun moveItem(itemId: String, targetFolderId: String, newName: String): String = error("unused")
            override suspend fun copyItem(itemId: String, targetFolderId: String, newName: String): String = error("unused")
            override suspend fun renameItem(itemId: String, newName: String): String = error("unused")
            override suspend fun deleteItem(itemId: String): Boolean = true
            override suspend fun postInventory(folderId: String, jsonPayload: String): String = error("unused")
            override suspend fun createLink(
                folderId: String,
                targetId: String,
                assetType: Int,
                invType: Int,
                name: String,
                description: String,
            ): String = UUID.randomUUID().toString()

            override suspend fun createLinks(folderId: String, links: List<AisLinkRequest>): List<String?> {
                val _ = createLinksBatches.add(links.map { it.targetId })
                val _ = enteredSync.complete(Unit)
                releaseSync.await()
                if (failSync) {
                    throw java.io.IOException("Simulated folder COF sync failure")
                }
                return links.map { UUID.randomUUID().toString() }
            }
        }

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
            ): HttpResponse = when (url) {
                "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("InventoryAPIv3" to "http://sim.test/ais")).toByteArray(),
                )

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(http, scope)
                session.connect(buildLogin(sim).copy(inventorySkeleton = folders))
                val _ = session.capabilities.awaitStateValue(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] }
                syncInitialWearables(sim, session)

                val udpSender = object : UdpInventoryPacketSender {
                    override fun createFolder(folderId: UUID, parentId: UUID, name: String, folderType: Int) = Unit
                    override fun updateFolder(folderId: UUID, parentId: UUID, name: String, folderType: Int) = Unit
                    override fun moveFolder(folderId: UUID, targetFolderId: UUID) = Unit
                    override fun removeFolder(folderId: UUID) = Unit
                    override fun purgeFolder(folderId: UUID) = Unit
                    override fun moveItem(itemId: UUID, targetFolderId: UUID, newName: String) = Unit
                    override fun removeItem(itemId: UUID) = Unit
                    override suspend fun copyItem(itemId: UUID, targetFolderId: UUID, newName: String, oldAgentId: UUID?): String = error("unused")
                }
                val repo = InventoryRepository(aisClient = ais, udpDataSource = UdpInventoryDataSource(packetSender = udpSender))
                ViewerSession::class.java.getDeclaredField("cachedInventoryRepo").apply { isAccessible = true }.set(session, repo)
                ViewerSession::class.java.getDeclaredField("cachedInventoryAisUrl").apply { isAccessible = true }.set(session, "http://sim.test/ais")

                val selfLocalId = 100L
                session.scene.putForTest(SimObject(localId = selfLocalId, fullId = sim.agent, pcode = PCode.AVATAR))

                val att1 = InventoryItem(att1Id, clothingFolderId, "Ring", 6, 6, "", UUID.randomUUID())
                val att2 = InventoryItem(att2Id, clothingFolderId, "Watch", 6, 6, "", UUID.randomUUID())
                val att3 = InventoryItem(att3Id, clothingFolderId, "Brooch", 6, 6, "", UUID.randomUUID())

                val invField = ViewerSession::class.java.getDeclaredField("_inventory").apply { isAccessible = true }

                @Suppress("UNCHECKED_CAST")
                val invFlow = invField.get(session) as kotlinx.coroutines.flow.MutableStateFlow<InventoryState>
                invFlow.value = invFlow.value.copy(
                    items = mapOf(
                        clothingFolderId to listOf(att1, att2, att3),
                        cofId to emptyList(),
                        folder1Id to listOf(
                            InventoryItem(UUID.randomUUID(), folder1Id, "Ring", ViewerSession.AT_LINK, 6, "", att1Id),
                            InventoryItem(UUID.randomUUID(), folder1Id, "Watch", ViewerSession.AT_LINK, 6, "", att2Id),
                        ),
                        folder2Id to listOf(
                            InventoryItem(UUID.randomUUID(), folder2Id, "Brooch", ViewerSession.AT_LINK, 6, "", att3Id),
                        ),
                    ),
                    loaded = setOf(rootId, cofId, clothingFolderId, folder1Id, folder2Id),
                )

                val reconcileMethod = ViewerSession::class.java.getDeclaredMethod("reconcileAttachmentLifecycle").apply { isAccessible = true }

                // 1. Success path: simulator Attached events arriving while async folder COF sync is in flight.
                val appliedCount = session.wearFolderOutfitItems(folder1Id)
                assertEquals(2, appliedCount)
                withTimeout(5_000L) { enteredSync.await() }

                assertTrue("att1 must be guarded in pendingOptimisticCofAdds during folder COF sync", session.attachmentStateReconciler.isPendingOptimisticCofAdd(att1Id))
                assertTrue("att2 must be guarded in pendingOptimisticCofAdds during folder COF sync", session.attachmentStateReconciler.isPendingOptimisticCofAdd(att2Id))

                session.scene.putForTest(SimObject(localId = 301L, fullId = UUID.randomUUID(), parentId = selfLocalId, attachmentPoint = 5, attachItemId = att1Id))
                session.scene.putForTest(SimObject(localId = 302L, fullId = UUID.randomUUID(), parentId = selfLocalId, attachmentPoint = 6, attachItemId = att2Id))
                val _ = reconcileMethod.invoke(session)

                val _ = releaseSync.complete(Unit)
                withTimeout(5_000L) {
                    session.appearanceBakeCoordinator.runCofMutationAndSync(triggerSync = false) {}
                }
                assertFalse("att1 guard must be cleared after async COF sync completes", session.attachmentStateReconciler.isPendingOptimisticCofAdd(att1Id))
                assertFalse("att2 guard must be cleared after async COF sync completes", session.attachmentStateReconciler.isPendingOptimisticCofAdd(att2Id))

                assertEquals("Simulator Attached events must not enqueue duplicate COF syncAddItems jobs", 1, createLinksBatches.size)
                assertEquals(setOf(att1Id.toString(), att2Id.toString()), createLinksBatches.single().toSet())

                // 2. Error path: throwing inside async folder COF sync must still clear pendingOptimisticCofAdds.
                enteredSync = CompletableDeferred()
                releaseSync = CompletableDeferred()
                failSync = true
                val errCount = session.wearFolderOutfitItems(folder2Id)
                assertEquals(1, errCount)
                withTimeout(5_000L) { enteredSync.await() }
                assertTrue("att3 must be guarded during folder COF sync", session.attachmentStateReconciler.isPendingOptimisticCofAdd(att3Id))
                val _ = releaseSync.complete(Unit)
                withTimeout(5_000L) {
                    session.appearanceBakeCoordinator.runCofMutationAndSync(triggerSync = false) {}
                }
                assertFalse("att3 guard must be cleared after async COF sync error", session.attachmentStateReconciler.isPendingOptimisticCofAdd(att3Id))
            } finally {
                scope.cancel()
            }
        }
    }

    private fun decodeRezMultipleAttachments(body: ByteArray): List<UUID> {
        val r = WireReader(body)
        val _ = r.uuid()
        val _ = r.uuid()
        val _ = r.uuid()
        val _ = r.u8()
        val _ = r.bool()
        val count = r.u8()
        return List(count) {
            val itemId = r.uuid()
            val _ = r.uuid()
            val _ = r.u8()
            val _ = r.u32()
            val _ = r.u32()
            val _ = r.u32()
            val _ = r.u32()
            val _ = r.str1()
            val _ = r.str1()
            itemId
        }
    }

    private fun decodeLinkInventoryItemTarget(body: ByteArray): UUID {
        val r = WireReader(body)
        val _ = r.uuid()
        val _ = r.uuid()
        val _ = r.u32()
        val _ = r.uuid()
        val _ = r.uuid()
        return r.uuid()
    }

    private fun assertArrayEquals(message: String, expected: IntArray, actual: IntArray) {
        assertTrue("$message: expected=${expected.contentToString()} actual=${actual.contentToString()}", expected.contentEquals(actual))
    }
}
