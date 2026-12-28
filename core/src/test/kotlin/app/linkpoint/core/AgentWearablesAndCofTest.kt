package app.linkpoint.core

import app.linkpoint.core.inventory.InventoryRepository
import app.linkpoint.core.inventory.UdpInventoryDataSource
import app.linkpoint.core.inventory.UdpInventoryPacketSender
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.SessionNoticeReason
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WornWearable
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.AvatarTextureSlots
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.VisualParams
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class AgentWearablesAndCofTest {

    private class WearableFakeSim(
        private val replyToLinkInventoryItem: Boolean = true,
    ) : AutoCloseable {
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 200 }
        val agent: UUID = UUID.randomUUID()
        val receivedIds = CopyOnWriteArrayList<Int>()
        val wearablesUpdates = CopyOnWriteArrayList<Incoming.AgentWearablesUpdate>()
        val nowWearing = CopyOnWriteArrayList<List<Pair<UUID, Int>>>()
        val rezzedAttachments = CopyOnWriteArrayList<UUID>()
        val detachedAttachments = CopyOnWriteArrayList<UUID>()
        val linkedItems = CopyOnWriteArrayList<Triple<UUID, UUID, Int>>() // folderId, targetId, assetType
        val createdLinkIds = ConcurrentHashMap<UUID, UUID>() // targetId -> server-assigned linkId
        val removedItems = CopyOnWriteArrayList<UUID>()
        val appearanceUpdates = CopyOnWriteArrayList<Long>()
        data class CapturedAppearance(
            val flags: Int,
            val serialNum: Long,
            val size: Vec3,
            val wearableData: List<Pair<UUID, Int>>,
            val textureEntry: ByteArray,
            val visualParams: ByteArray,
        )
        val appearancePackets = CopyOnWriteArrayList<CapturedAppearance>()
        val cachedTextureRequests = CopyOnWriteArrayList<Pair<Int, List<Pair<UUID, Int>>>>()
        val activitySignal = TestSignal()

        @Volatile var running = true
        private var seq = 0
        private var client: java.net.SocketAddress? = null

        private val thread = Thread {
            val buf = ByteArray(4096)
            while (running) {
                val dp = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(dp)
                } catch (_: java.net.SocketTimeoutException) {
                    continue
                } catch (_: Exception) {
                    return@Thread
                }
                client = dp.socketAddress
                val p = PacketCodec.decode(buf, dp.length)
                receivedIds += p.messageId
                if (p.reliable) send(Messages.packetAck(listOf(p.sequence)))
                when (p.messageId) {
                    Msg.CompleteAgentMovement -> {
                        send(
                            Outgoing(
                                Msg.AgentMovementComplete,
                                WireWriter()
                                    .uuid(agent).uuid(UUID.randomUUID())
                                    .vec3(128f, 128f, 25f).vec3(1f, 0f, 0f)
                                    .u64((1000L * 256L shl 32) or (1000L * 256L))
                                    .u32(0).u16(0)
                                    .toByteArray(),
                                true,
                            ),
                            zero = true,
                        )
                    }

                    Msg.AgentWearablesUpdate -> {
                        val parsed = Messages.parse(Msg.AgentWearablesUpdate, p.body) as Incoming.AgentWearablesUpdate
                        wearablesUpdates += parsed
                    }

                    Msg.AgentIsNowWearing -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid()
                        val n = r.u8()
                        nowWearing += List(n) { r.uuid() to r.u8() }
                    }

                    Msg.RezSingleAttachmentFromInv -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid()
                        rezzedAttachments += r.uuid()
                    }

                    Msg.RezMultipleAttachmentsFromInv -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid() // AgentID, SessionID
                        r.uuid() // CompoundMsgID
                        r.u8() // TotalObjects
                        r.bool() // FirstDetachAll
                        val count = r.u8()
                        repeat(count) {
                            rezzedAttachments += r.uuid() // ItemID
                            r.uuid() // OwnerID
                            r.u8() // AttachmentPt
                            r.u32()
                            r.u32()
                            r.u32()
                            r.u32() // Flags & masks
                            r.str1()
                            r.str1() // Name, Description
                        }
                    }

                    Msg.DetachAttachmentIntoInv -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        detachedAttachments += r.uuid()
                    }

                    Msg.LinkInventoryItem -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid()
                        val callbackId = r.u32()
                        val folderId = r.uuid()
                        val transactionId = r.uuid()
                        val oldItemId = r.uuid()
                        val assetType = r.u8()
                        val invType = r.u8()
                        val name = r.str1()
                        val description = r.str1()
                        linkedItems += Triple(folderId, oldItemId, assetType)
                        if (replyToLinkInventoryItem) {
                            val linkId = UUID.randomUUID()
                            createdLinkIds[oldItemId] = linkId
                            send(
                                Outgoing(
                                    Msg.UpdateCreateInventoryItem,
                                    WireWriter()
                                        .uuid(agent)
                                        .bool(true)
                                        .uuid(transactionId)
                                        .u8(1)
                                        .uuid(linkId)
                                        .uuid(folderId)
                                        .u32(callbackId)
                                        .uuid(agent)
                                        .uuid(agent)
                                        .uuid(Messages.NULL_UUID)
                                        .u32(0x7FFFFFFFL)
                                        .u32(0x7FFFFFFFL)
                                        .u32(0L)
                                        .u32(0L)
                                        .u32(0x7FFFFFFFL)
                                        .bool(false)
                                        .uuid(oldItemId)
                                        .u8(assetType and 0xFF)
                                        .u8(invType and 0xFF)
                                        .u32(0L)
                                        .u8(0)
                                        .s32(0)
                                        .str1(name)
                                        .str1(description)
                                        .s32(0)
                                        .u32(0L)
                                        .toByteArray(),
                                    true,
                                ),
                            )
                        }
                    }

                    Msg.RemoveInventoryItem -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid()
                        val count = r.u8()
                        repeat(count) { removedItems += r.uuid() }
                    }

                    Msg.AgentSetAppearance -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid()
                        val serial = r.u32()
                        val sz = r.vec3()
                        val wdCount = r.u8()
                        val wd = List(wdCount) { r.uuid() to r.u8() }
                        val te = r.bin2()
                        val vpCount = r.u8()
                        val vp = ByteArray(vpCount) { r.u8().toByte() }
                        appearanceUpdates += serial
                        appearancePackets += CapturedAppearance(
                            flags = p.flags,
                            serialNum = serial,
                            size = Vec3(sz[0], sz[1], sz[2]),
                            wearableData = wd,
                            textureEntry = te,
                            visualParams = vp,
                        )
                    }

                    Msg.AgentCachedTexture -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid()
                        val serial = r.s32()
                        val count = r.u8()
                        val entries = List(count) { r.uuid() to r.u8() }
                        cachedTextureRequests += serial to entries
                    }

                    Msg.TransferRequest -> {
                        val r = WireReader(p.body)
                        val transferId = r.uuid()
                        val channelType = r.s32()
                        val targetType = r.s32()
                        send(
                            Messages.transferInfo(
                                transferId = transferId,
                                channelType = channelType,
                                targetType = targetType,
                                status = Messages.TRANSFER_STATUS_UNKNOWN_SOURCE,
                                size = 0,
                            ),
                        )
                    }

                    Msg.RequestImage -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid()
                        val count = r.u8()
                        repeat(count) {
                            val imageId = r.uuid()
                            r.s8()
                            r.u8()
                            r.f32()
                            r.u32()
                            r.u8()
                            send(Messages.imageNotInDatabase(imageId))
                        }
                    }

                    Msg.LogoutRequest -> {
                        send(
                            Outgoing(
                                Msg.LogoutReply,
                                WireWriter().uuid(agent).uuid(agent).u8(1).uuid(UUID(0, 0)).toByteArray(),
                                true,
                            ),
                        )
                    }
                }
                activitySignal.signal()
            }
        }.apply {
            isDaemon = true
            start()
        }

        fun inject(m: Outgoing) = send(m)

        private fun send(m: Outgoing, zero: Boolean = false) {
            val c = client ?: return
            val s = ++seq
            val flags = if (m.reliable) PacketFlags.RELIABLE else 0
            val bytes = if (zero) PacketCodec.encodeZeroCoded(s, flags, m.id, m.body) else PacketCodec.encode(s, flags, m.id, m.body)
            socket.send(DatagramPacket(bytes, bytes.size, c))
        }

        override fun close() {
            running = false
            socket.close()
        }
    }

    private fun loginResult(
        sim: WearableFakeSim,
        rootId: UUID,
        cofId: UUID,
        myOutfitsId: UUID,
        outfitFolderId: UUID,
        seedCap: String = "",
    ): LoginResult {
        val skeleton = listOf(
            InventoryFolder(rootId, null, "My Inventory", 8, 1),
            InventoryFolder(cofId, rootId, "Current Outfit", ViewerSession.FT_CURRENT_OUTFIT, 1),
            InventoryFolder(myOutfitsId, rootId, "My Outfits", 48, 1),
            InventoryFolder(outfitFolderId, myOutfitsId, "Evening Suit", -1, 1),
        )
        return LoginResult(
            agentId = sim.agent.toString(),
            sessionId = UUID.randomUUID().toString(),
            secureSessionId = "",
            circuitCode = 42,
            simIp = "127.0.0.1",
            simPort = sim.socket.localPort,
            seedCapability = seedCap,
            firstName = "Ava",
            lastName = "Tester",
            regionX = 256000,
            regionY = 256000,
            message = "",
            buddies = emptyList(),
            inventoryRootId = rootId.toString(),
            mfaHash = null,
            raw = emptyMap(),
            inventorySkeleton = skeleton,
        )
    }

    private fun setInventoryItems(session: ViewerSession, folderItems: Map<UUID, List<InventoryItem>>) {
        val field = ViewerSession::class.java.getDeclaredField("_inventory")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val flow = field.get(session) as kotlinx.coroutines.flow.MutableStateFlow<InventoryState>
        val cur = flow.value
        flow.value = cur.copy(
            items = cur.items + folderItems,
            loaded = cur.loaded + folderItems.keys,
        )
    }

    private fun noopHttp(): Http = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }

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

    private suspend fun syncInitialWearables(
        sim: WearableFakeSim,
        session: ViewerSession,
        wearables: List<WornWearable> = emptyList(),
    ) {
        val marker = if (wearables.isEmpty()) {
            listOf(WornWearable(WearableType.SHAPE, UUID.randomUUID(), UUID.randomUUID()))
        } else {
            wearables
        }
        sim.inject(simAgentWearablesUpdate(sim.agent, UUID.randomUUID(), 1L, marker))
        val expectedCount = marker.count { it.itemId != Messages.NULL_UUID }
        val _ = session.wornWearables.awaitState(what = "initial wearables") { it.size >= expectedCount }
        if (wearables.isEmpty()) {
            // Reset to empty after sync flag is set if caller wanted an empty starting map
            sim.inject(simAgentWearablesUpdate(sim.agent, UUID.randomUUID(), 2L, emptyList()))
            val _ = session.wornWearables.awaitState(what = "empty wearables") { it.isEmpty() }
        }
    }

    @Test
    fun agentWearablesUpdateRoundTripsWireCodec() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val shapeItem = UUID.randomUUID()
        val shapeAsset = UUID.randomUUID()
        val jacketItem = UUID.randomUUID()
        val jacketAsset = UUID.randomUUID()

        val outgoing = simAgentWearablesUpdate(
            agentId = agentId,
            sessionId = sessionId,
            serialNum = 7L,
            wearables = listOf(
                WornWearable(WearableType.SHAPE, shapeItem, shapeAsset),
                WornWearable(WearableType.JACKET, jacketItem, jacketAsset),
            ),
        )
        assertEquals(Msg.AgentWearablesUpdate, outgoing.id)

        val decoded = Messages.parse(Msg.AgentWearablesUpdate, outgoing.body)
        assertTrue(decoded is Incoming.AgentWearablesUpdate)
        val msg = decoded as Incoming.AgentWearablesUpdate
        assertEquals(agentId, msg.agentId)
        assertEquals(sessionId, msg.sessionId)
        assertEquals(7L, msg.serialNum)
        assertEquals(2, msg.wearables.size)
        assertEquals(WearableType.SHAPE, msg.wearables[0].wearableType)
        assertEquals(shapeItem, msg.wearables[0].itemId)
        assertEquals(shapeAsset, msg.wearables[0].assetId)
        assertEquals(WearableType.JACKET, msg.wearables[1].wearableType)
        assertEquals(jacketItem, msg.wearables[1].itemId)
        assertEquals(jacketAsset, msg.wearables[1].assetId)
    }

    @Test
    fun sessionRequestsAndDecodesIncomingAgentWearablesUpdate() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()

        WearableFakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noopHttp(), scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId, outfitId))
                sim.activitySignal.awaitCondition(what = "AgentWearablesRequest") {
                    Msg.AgentWearablesRequest in sim.receivedIds
                }
                assertTrue("Expected AgentWearablesRequest on login", Msg.AgentWearablesRequest in sim.receivedIds)

                val shapeId = UUID.randomUUID()
                val shirtId = UUID.randomUUID()
                setInventoryItems(
                    session,
                    mapOf(
                        rootId to listOf(
                            InventoryItem(shapeId, rootId, "Default Shape", 13, 18, "", UUID.randomUUID(), flags = WearableType.SHAPE.code),
                            InventoryItem(shirtId, rootId, "Blue Tee", 5, 18, "", UUID.randomUUID(), flags = WearableType.SHIRT.code),
                        ),
                    ),
                )

                sim.inject(
                    simAgentWearablesUpdate(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 3L,
                        wearables = listOf(
                            WornWearable(WearableType.SHAPE, shapeId, UUID.randomUUID()),
                            WornWearable(WearableType.SHIRT, shirtId, UUID.randomUUID()),
                            WornWearable(WearableType.PANTS, Messages.NULL_UUID, Messages.NULL_UUID),
                        ),
                    ),
                )

                val _ = session.wornWearables.awaitState(what = "2 worn wearables") { it.size == 2 }
                val worn = session.wornWearables.value
                assertEquals(2, worn.size)
                assertEquals("Default Shape", worn[WearableType.SHAPE]?.single()?.name)
                assertEquals("Blue Tee", worn[WearableType.SHIRT]?.single()?.name)
                assertNull("NULL_UUID slot must not appear as worn", worn[WearableType.PANTS])
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun wearItemRoutesClothingAndBodyPartsToAgentWearablesUpdateAndSyncsCof() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()

        WearableFakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noopHttp(), scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId, outfitId))
                syncInitialWearables(sim, session)
                setInventoryItems(session, mapOf(cofId to emptyList()))

                val jacket = InventoryItem(
                    id = UUID.randomUUID(),
                    parentId = rootId,
                    name = "Leather Jacket",
                    assetType = 5,
                    invType = 18,
                    description = "Classic jacket",
                    assetId = UUID.randomUUID(),
                    flags = WearableType.JACKET.code,
                )
                val hudObject = InventoryItem(
                    id = UUID.randomUUID(),
                    parentId = rootId,
                    name = "Mesh Watch",
                    assetType = 6,
                    invType = 6,
                    description = "Wrist attachment",
                    assetId = UUID.randomUUID(),
                    flags = 0,
                )

                // Even if called via attachInventoryItem, clothing must route to wearItem (AgentIsNowWearing, never outbound AgentWearablesUpdate).
                assertTrue(session.attachInventoryItem(jacket, 0))
                sim.activitySignal.awaitCondition(what = "AgentIsNowWearing, COF link, and appearance update") {
                    sim.nowWearing.isNotEmpty() &&
                        sim.linkedItems.any { it.first == cofId && it.second == jacket.id } &&
                        sim.appearanceUpdates.isNotEmpty()
                }

                assertEquals(jacket.id, session.wornWearables.value[WearableType.JACKET]?.single()?.itemId)
                assertTrue("Clothing must NOT send RezSingleAttachmentFromInv", sim.rezzedAttachments.isEmpty())
                assertTrue("Client must NOT send simulator-only AgentWearablesUpdate", sim.wearablesUpdates.isEmpty())
                assertTrue("Clothing must send AgentIsNowWearing", sim.nowWearing.isNotEmpty())
                val wearingSlots = sim.nowWearing.last().associate { (itemId, code) -> code to itemId }
                assertEquals(WearableType.entries.size, wearingSlots.size)
                assertEquals(jacket.id, wearingSlots[WearableType.JACKET.code])
                assertEquals(Messages.NULL_UUID, wearingSlots[WearableType.SHIRT.code])
                assertTrue(
                    "Clothing must link into COF with AT_LINK (24)",
                    sim.linkedItems.any { it.first == cofId && it.second == jacket.id && it.third == ViewerSession.AT_LINK },
                )
                assertTrue("Wearing clothing must trigger AgentSetAppearance", sim.appearanceUpdates.isNotEmpty())

                // Object attachments stay on RezSingleAttachmentFromInv.
                assertTrue(session.attachInventoryItem(hudObject, 0))
                sim.activitySignal.awaitCondition(what = "rezzed hudObject") { hudObject.id in sim.rezzedAttachments }
                assertTrue(hudObject.id in sim.rezzedAttachments)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun takeOffWearableRemovesClothingAndProtectsMandatoryBodyParts() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()

        WearableFakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noopHttp(), scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId, outfitId))
                syncInitialWearables(sim, session)
                setInventoryItems(session, mapOf(cofId to emptyList()))

                val shape = InventoryItem(UUID.randomUUID(), rootId, "Base Shape", 13, 18, "", UUID.randomUUID(), flags = WearableType.SHAPE.code)
                val skin = InventoryItem(UUID.randomUUID(), rootId, "Base Skin", 13, 18, "", UUID.randomUUID(), flags = WearableType.SKIN.code)
                val hair = InventoryItem(UUID.randomUUID(), rootId, "Base Hair", 13, 18, "", UUID.randomUUID(), flags = WearableType.HAIR.code)
                val eyes = InventoryItem(UUID.randomUUID(), rootId, "Base Eyes", 13, 18, "", UUID.randomUUID(), flags = WearableType.EYES.code)
                val shirt = InventoryItem(UUID.randomUUID(), rootId, "Red Shirt", 5, 18, "", UUID.randomUUID(), flags = WearableType.SHIRT.code)

                for (item in listOf(shape, skin, hair, eyes, shirt)) {
                    assertTrue(session.wearItem(item))
                }
                sim.activitySignal.awaitCondition(what = "5 linked wearables") { sim.linkedItems.size >= 5 }

                // Mandatory body parts must NEVER be removed without a replacement.
                assertFalse(session.takeOffWearable(WearableType.SHAPE))
                assertFalse(session.takeOffWearable(WearableType.SKIN))
                assertFalse(session.takeOffWearable(WearableType.HAIR))
                assertFalse(session.takeOffWearable(WearableType.EYES))
                assertNotNull(session.wornWearables.value[WearableType.SHAPE])
                assertNotNull(session.wornWearables.value[WearableType.SKIN])
                assertNotNull(session.wornWearables.value[WearableType.HAIR])
                assertNotNull(session.wornWearables.value[WearableType.EYES])

                // Clothing can be removed, sending updated AgentIsNowWearing (with NULL_UUID for Shirt) & removing the server COF link (never the original item).
                val prevWearing = sim.nowWearing.size
                val shirtLinkId = sim.createdLinkIds[shirt.id]
                assertNotNull("Expected server-assigned link ID for shirt", shirtLinkId)
                assertTrue(session.takeOffWearable(WearableType.SHIRT))
                assertNull(session.wornWearables.value[WearableType.SHIRT])
                sim.activitySignal.awaitCondition(what = "updated nowWearing and removed shirt link") {
                    sim.nowWearing.size > prevWearing && shirtLinkId in sim.removedItems
                }
                assertTrue("Client must NOT send simulator-only AgentWearablesUpdate", sim.wearablesUpdates.isEmpty())
                val lastWearing = sim.nowWearing.last().associate { (id, code) -> code to id }
                assertEquals(Messages.NULL_UUID, lastWearing[WearableType.SHIRT.code])
                assertTrue("Expected server-assigned COF link ID to be removed", shirtLinkId in sim.removedItems)
                assertFalse("Original shirt item must NEVER be deleted during COF cleanup", shirt.id in sim.removedItems)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun rlvaRestrictionsBlockWearAndTakeOffAndOutfitChanges() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()

        WearableFakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noopHttp(), scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId, outfitId))
                syncInitialWearables(sim, session)
                setInventoryItems(session, mapOf(cofId to emptyList()))

                val shirt = InventoryItem(UUID.randomUUID(), rootId, "Locked Shirt", 5, 18, "", UUID.randomUUID(), flags = WearableType.SHIRT.code)
                val jacket = InventoryItem(UUID.randomUUID(), rootId, "Locked Jacket", 5, 18, "", UUID.randomUUID(), flags = WearableType.JACKET.code)

                assertTrue(session.wearItem(shirt))
                sim.activitySignal.awaitCondition(what = "1 nowWearing packet") { sim.nowWearing.size == 1 }

                // Enable RLVa and lock @remoutfit:shirt=n and @addoutfit:jacket=n
                session.setRlvaEnabled(true)
                val lockerId = UUID.randomUUID()
                session.rlva.processCommand(lockerId, "Collar", "@remoutfit:shirt=n,addoutfit:jacket=n")

                assertFalse("RLVa @remoutfit:shirt=n must block takeOffWearable", session.takeOffWearable(WearableType.SHIRT))
                assertNotNull(session.wornWearables.value[WearableType.SHIRT])

                assertFalse("RLVa @addoutfit:jacket=n must block wearItem", session.wearItem(jacket))
                assertNull(session.wornWearables.value[WearableType.JACKET])
                assertTrue("Client must NOT send simulator-only AgentWearablesUpdate", sim.wearablesUpdates.isEmpty())
                assertEquals("No extra AgentIsNowWearing should be sent while RLVa-blocked", 1, sim.nowWearing.size)
                assertTrue("Client must NOT send server-only AgentWearablesUpdate", sim.wearablesUpdates.isEmpty())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun wearOutfitFolderEquipsWearablesAndAttachmentsUpdatesCofAndTriggersAppearance() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()

        WearableFakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noopHttp(), scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId, outfitId))
                syncInitialWearables(sim, session)

                val baseShape = InventoryItem(UUID.randomUUID(), rootId, "Base Shape", 13, 18, "", UUID.randomUUID(), flags = WearableType.SHAPE.code)
                val oldShirt = InventoryItem(UUID.randomUUID(), rootId, "Old Shirt", 5, 18, "", UUID.randomUUID(), flags = WearableType.SHIRT.code)
                val oldHat = InventoryItem(UUID.randomUUID(), rootId, "Old Hat", 6, 6, "", UUID.randomUUID())

                val newJacket = InventoryItem(UUID.randomUUID(), outfitId, "Tuxedo Jacket", 5, 18, "", UUID.randomUUID(), flags = WearableType.JACKET.code)
                val newPants = InventoryItem(UUID.randomUUID(), outfitId, "Tuxedo Pants", 5, 18, "", UUID.randomUUID(), flags = WearableType.PANTS.code)
                val newBowtie = InventoryItem(UUID.randomUUID(), outfitId, "Mesh Bowtie", 6, 6, "", UUID.randomUUID())

                setInventoryItems(
                    session,
                    mapOf(
                        cofId to listOf(oldShirt, oldHat),
                        outfitId to listOf(newJacket, newPants, newBowtie),
                    ),
                )

                assertTrue(session.wearItem(baseShape))
                assertTrue(session.wearItem(oldShirt))
                sim.activitySignal.awaitCondition(what = "2 nowWearing packets") { sim.nowWearing.size >= 2 }

                sim.rezzedAttachments.clear()
                sim.linkedItems.clear()
                sim.appearanceUpdates.clear()

                assertTrue(session.wearOutfitFolder(outfitId, replace = true))
                sim.activitySignal.awaitCondition(what = "outfit worn and COF linked") {
                    newBowtie.id in sim.rezzedAttachments &&
                        sim.appearanceUpdates.isNotEmpty() &&
                        sim.linkedItems.any { it.second == outfitId && it.third == ViewerSession.AT_LINK_FOLDER }
                }

                // Mandatory base shape preserved; old shirt removed; new jacket & pants worn.
                val worn = session.wornWearables.value
                assertEquals(baseShape.id, worn[WearableType.SHAPE]?.single()?.itemId)
                assertNull(worn[WearableType.SHIRT])
                assertEquals(newJacket.id, worn[WearableType.JACKET]?.single()?.itemId)
                assertEquals(newPants.id, worn[WearableType.PANTS]?.single()?.itemId)

                // Only the mesh bowtie attachment used RezSingleAttachmentFromInv; wearables did not.
                assertEquals(listOf(newBowtie.id), sim.rezzedAttachments.toList())
                assertTrue(oldHat.id in sim.detachedAttachments)

                // COF links updated with AT_LINK for items and AT_LINK_FOLDER for outfit folder.
                assertTrue(sim.linkedItems.any { it.first == cofId && it.second == newJacket.id && it.third == ViewerSession.AT_LINK })
                assertTrue(sim.linkedItems.any { it.first == cofId && it.second == newPants.id && it.third == ViewerSession.AT_LINK })
                assertTrue(sim.linkedItems.any { it.first == cofId && it.second == newBowtie.id && it.third == ViewerSession.AT_LINK })
                assertTrue(sim.linkedItems.any { it.first == cofId && it.second == outfitId && it.third == ViewerSession.AT_LINK_FOLDER })
                assertTrue(sim.appearanceUpdates.isNotEmpty())
                assertFalse("Pre-existing non-link oldShirt must not be deleted", oldShirt.id in sim.removedItems)
                assertFalse("Pre-existing non-link oldHat must not be deleted", oldHat.id in sim.removedItems)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun wearFolderOutfitItemsSplitsWearablesFromAttachments() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()

        WearableFakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noopHttp(), scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId, outfitId))
                syncInitialWearables(sim, session)
                val socks = InventoryItem(UUID.randomUUID(), outfitId, "Wool Socks", 5, 18, "", UUID.randomUUID(), flags = WearableType.SOCKS.code)
                val ring = InventoryItem(UUID.randomUUID(), outfitId, "Gold Ring", 6, 6, "", UUID.randomUUID())
                setInventoryItems(session, mapOf(cofId to emptyList(), outfitId to listOf(socks, ring)))

                val count = session.wearFolderOutfitItems(outfitId)
                assertEquals(2, count)
                sim.activitySignal.awaitCondition(what = "nowWearing and rezzed ring") {
                    sim.nowWearing.isNotEmpty() && ring.id in sim.rezzedAttachments
                }

                assertEquals(socks.id, session.wornWearables.value[WearableType.SOCKS]?.single()?.itemId)
                assertEquals(listOf(ring.id), sim.rezzedAttachments.toList())
                assertTrue("Client must NOT send server-only AgentWearablesUpdate", sim.wearablesUpdates.isEmpty())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun cofLinkSyncUsesAisV3WhenInventoryAPIv3CapabilityIsAvailable() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()
        val aisPosts = CopyOnWriteArrayList<Pair<String, String>>()
        val aisSignal = TestSignal()
        val fakeAisBase = "https://sim.example.test/ais"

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
                if (url.startsWith(fakeAisBase)) {
                    aisPosts += url to body.decodeToString()
                    aisSignal.signal()
                    val createdId = UUID.randomUUID().toString()
                    return HttpResponse(200, """{"item_id":"$createdId"}""".toByteArray())
                }
                return HttpResponse(404, ByteArray(0))
            }
        }

        WearableFakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(fakeHttp, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId, outfitId))
                syncInitialWearables(sim, session)
                // Inject InventoryAPIv3 capability directly.
                val capsField = ViewerSession::class.java.getDeclaredField("_capabilities")
                capsField.isAccessible = true
                @Suppress("UNCHECKED_CAST")
                val capsFlow = capsField.get(session) as kotlinx.coroutines.flow.MutableStateFlow<Map<String, String>>
                capsFlow.value = mapOf("InventoryAPIv3" to fakeAisBase)
                setInventoryItems(session, mapOf(cofId to emptyList()))

                val gloves = InventoryItem(UUID.randomUUID(), rootId, "Silk Gloves", 5, 18, "", UUID.randomUUID(), flags = WearableType.GLOVES.code)
                assertTrue(session.wearItem(gloves))

                aisSignal.awaitCondition(what = "AISv3 POST") { aisPosts.isNotEmpty() }
                assertEquals(1, aisPosts.size)
                assertTrue(aisPosts[0].first.startsWith("$fakeAisBase/category/$cofId?tid="))
                UUID.fromString(aisPosts[0].first.substringAfter("?tid="))
                assertTrue(aisPosts[0].second.contains(gloves.id.toString()))
                assertTrue("UDP LinkInventoryItem should not be sent when AISv3 succeeded", sim.linkedItems.isEmpty())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun loginSendsSingleAgentWearablesRequestAndLegacyBakeHandshakePopulatesAgentSetAppearance() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()

        WearableFakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noopHttp(), scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId, outfitId))
                sim.activitySignal.awaitCondition(what = "AgentWearablesRequest") {
                    Msg.AgentWearablesRequest in sim.receivedIds
                }
                delay(150)
                assertEquals(
                    "Login must send AgentWearablesRequest exactly once",
                    1,
                    sim.receivedIds.count { it == Msg.AgentWearablesRequest },
                )

                val skinAsset = UUID.randomUUID()
                val shirtAsset = UUID.randomUUID()
                sim.inject(
                    Messages.agentWearablesUpdate(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 4L,
                        wearables = listOf(
                            WornWearable(WearableType.SKIN, UUID.randomUUID(), skinAsset),
                            WornWearable(WearableType.SHIRT, UUID.randomUUID(), shirtAsset),
                        ),
                    ),
                )

                sim.activitySignal.awaitCondition(what = "AgentCachedTexture") {
                    sim.cachedTextureRequests.isNotEmpty()
                }
                val (reqSerial, reqEntries) = sim.cachedTextureRequests.last()
                assertTrue("AgentCachedTexture must query baked layers", reqEntries.isNotEmpty())

                val bakedHeadUuid = UUID.randomUUID()
                sim.inject(
                    Messages.agentCachedTextureResponse(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = reqSerial,
                        wearables = listOf(
                            Incoming.CachedTextureEntry(textureIndex = 0, textureId = bakedHeadUuid, hostName = "bake-cache.example"),
                            Incoming.CachedTextureEntry(textureIndex = 1, textureId = Messages.NULL_UUID, hostName = ""),
                        ),
                    ),
                )

                sim.activitySignal.awaitCondition(what = "AgentSetAppearance") {
                    sim.appearancePackets.isNotEmpty()
                }
                val pkt = sim.appearancePackets.last()
                assertTrue("AgentSetAppearance must be zero-coded", pkt.flags and PacketFlags.ZEROCODE != 0)
                assertTrue("WearableData must be populated from bake cache IDs", pkt.wearableData.isNotEmpty())
                assertTrue("TextureEntry must not be empty on initial login", pkt.textureEntry.isNotEmpty())
                val parsedTe = TextureEntry.parse(pkt.textureEntry)
                assertNotNull(parsedTe)
                assertEquals(bakedHeadUuid, parsedTe!!.face(AvatarTextureSlots.HEAD_BAKED).textureId)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun allAppearanceCallersPreserveBakedTexturesComputeSizeAndZeroCode() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()

        WearableFakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noopHttp(), scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId, outfitId))
                val bakedUpper = UUID.randomUUID()
                val te = TextureEntry(
                    FaceAppearance(AvatarTextureSlots.IMG_DEFAULT_AVATAR, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
                    mapOf(AvatarTextureSlots.UPPER_BAKED to FaceAppearance(bakedUpper, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f)),
                )
                val tallParams = VisualParams.defaultParams().apply {
                    this[VisualParams.IDX_HEIGHT] = 255.toByte()
                }
                val expectedSize = VisualParams.computeAvatarSize(tallParams)
                val staleSceneScale = Vec3(0.45f, 0.60f, 1.50f)
                session.scene.putForTest(
                    SimObject(
                        localId = 42L,
                        fullId = sim.agent,
                        pcode = PCode.AVATAR,
                        scale = staleSceneScale,
                    ),
                )
                session.scene.applyAvatarAppearance(
                    avatarId = sim.agent,
                    textureEntryBytes = te.serialize(),
                    visualParams = tallParams,
                    appearanceVersion = 1,
                    cofVersion = 2,
                    hoverHeight = Vec3.ZERO,
                )

                sim.appearancePackets.clear()
                session.syncAppearanceToGrid()
                session.syncAvatarAppearance(tallParams)
                session.rebakeAvatarTextures()

                sim.activitySignal.awaitCondition(what = "3 AgentSetAppearance packets") {
                    sim.appearancePackets.size >= 3
                }
                assertTrue("Expected 3 AgentSetAppearance packets", sim.appearancePackets.size >= 3)
                for (pkt in sim.appearancePackets.takeLast(3)) {
                    assertTrue("Every AgentSetAppearance must be zero-coded", pkt.flags and PacketFlags.ZEROCODE != 0)
                    assertEquals(
                        "Width (x) should reflect VisualParams.computeAvatarSize instead of stale scene scale",
                        expectedSize.x,
                        pkt.size.x,
                        1e-3f,
                    )
                    assertEquals(
                        "Depth (y) should reflect VisualParams.computeAvatarSize instead of stale scene scale",
                        expectedSize.y,
                        pkt.size.y,
                        1e-3f,
                    )
                    assertEquals(
                        "Height (z) should reflect VisualParams.computeAvatarSize for IDX_HEIGHT=255 instead of stale scene scale",
                        expectedSize.z,
                        pkt.size.z,
                        1e-3f,
                    )
                    val parsedTe = TextureEntry.parse(pkt.textureEntry)
                    assertNotNull("TextureEntry must deserialize", parsedTe)
                    assertEquals("Baked upper texture must be preserved", bakedUpper, parsedTe!!.face(AvatarTextureSlots.UPPER_BAKED).textureId)
                }

                // Unsolicited AgentCachedTextureResponse (unmatched serialNum) must neither emit
                // AgentSetAppearance nor clear known baked slots.
                val beforeCount = sim.appearancePackets.size
                sim.inject(
                    Messages.agentCachedTextureResponse(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 99,
                        wearables = listOf(Incoming.CachedTextureEntry(textureIndex = 1, textureId = Messages.NULL_UUID, hostName = "")),
                    ),
                )
                delay(150L)
                assertEquals(
                    "Unsolicited AgentCachedTextureResponse must not send AgentSetAppearance",
                    beforeCount,
                    sim.appearancePackets.size,
                )
                session.syncAppearanceToGrid()
                sim.activitySignal.awaitCondition(what = "AgentSetAppearance after unsolicited cached response") {
                    sim.appearancePackets.size > beforeCount
                }
                val afterUnsolicitedTe = TextureEntry.parse(sim.appearancePackets.last().textureEntry)
                assertEquals(
                    "Unsolicited cached response must preserve existing baked slot",
                    bakedUpper,
                    afterUnsolicitedTe!!.face(AvatarTextureSlots.UPPER_BAKED).textureId,
                )
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun selfAvatarBoundingSizeFallsBackToSceneScaleOrDefaultWhenVisualParamsAbsent() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()

        WearableFakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noopHttp(), scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId, outfitId))
                val method = ViewerSession::class.java.getDeclaredMethod("selfAvatarBoundingSize", ByteArray::class.java).apply {
                    isAccessible = true
                }

                // Without local avatar SimObject and without visualParams -> DEFAULT_AVATAR_SIZE.
                assertEquals(VisualParams.DEFAULT_AVATAR_SIZE, method.invoke(session, null))
                assertEquals(VisualParams.DEFAULT_AVATAR_SIZE, method.invoke(session, ByteArray(0)))

                // With valid scene scale and null/empty visualParams -> scene scale fallback.
                val sceneScale = Vec3(0.48f, 0.62f, 1.63f)
                session.scene.putForTest(
                    SimObject(
                        localId = 43L,
                        fullId = sim.agent,
                        pcode = PCode.AVATAR,
                        scale = sceneScale,
                    ),
                )
                assertEquals(sceneScale, method.invoke(session, null))
                assertEquals(sceneScale, method.invoke(session, ByteArray(0)))

                // With non-empty visualParams -> computed avatar size takes precedence over scene scale.
                val tallParams = VisualParams.defaultParams().apply {
                    this[VisualParams.IDX_HEIGHT] = 255.toByte()
                }
                assertEquals(VisualParams.computeAvatarSize(tallParams), method.invoke(session, tallParams))

                // With invalid scene scale and null/empty visualParams -> DEFAULT_AVATAR_SIZE.
                session.scene.putForTest(
                    SimObject(
                        localId = 43L,
                        fullId = sim.agent,
                        pcode = PCode.AVATAR,
                        scale = Vec3(0f, Float.NaN, 1.63f),
                    ),
                )
                assertEquals(VisualParams.DEFAULT_AVATAR_SIZE, method.invoke(session, null))
                assertEquals(VisualParams.DEFAULT_AVATAR_SIZE, method.invoke(session, ByteArray(0)))
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun missingUdpUpdateCreateInventoryItemSkipsSyntheticCofEntryRefreshesCofAndProtectsOriginalItem() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()
        val fetchCapUrl = "https://sim.example.test/cap/fetch-descendents"
        val fetchCalls = AtomicInteger(0)
        val fetchSignal = TestSignal()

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
                if (url == fetchCapUrl) {
                    fetchCalls.incrementAndGet()
                    fetchSignal.signal()
                    val emptyLlsd = """
                        <llsd><map>
                          <key>folders</key><array><map>
                            <key>folder_id</key><uuid>$cofId</uuid>
                            <key>version</key><integer>2</integer>
                            <key>categories</key><array/>
                            <key>items</key><array/>
                          </map></array>
                        </map></llsd>
                    """.trimIndent()
                    return HttpResponse(200, emptyLlsd.toByteArray())
                }
                return HttpResponse(404, ByteArray(0))
            }
        }

        WearableFakeSim(replyToLinkInventoryItem = false).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(fakeHttp, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            session.udpLinkReplyTimeoutMs = 150L
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId, outfitId))
                syncInitialWearables(sim, session)
                val capsField = ViewerSession::class.java.getDeclaredField("_capabilities")
                capsField.isAccessible = true
                @Suppress("UNCHECKED_CAST")
                val capsFlow = capsField.get(session) as kotlinx.coroutines.flow.MutableStateFlow<Map<String, String>>
                capsFlow.value = mapOf("FetchInventoryDescendents2" to fetchCapUrl)
                setInventoryItems(session, mapOf(cofId to emptyList()))

                val shirt = InventoryItem(UUID.randomUUID(), rootId, "Dropped Reply Shirt", 5, 18, "", UUID.randomUUID(), flags = WearableType.SHIRT.code)
                assertTrue(session.wearItem(shirt))
                sim.activitySignal.awaitCondition(what = "LinkInventoryItem for shirt") {
                    sim.linkedItems.any { it.second == shirt.id }
                }
                fetchSignal.awaitCondition(what = "COF refresh fetch") { fetchCalls.get() > 0 }

                assertTrue("Expected FetchInventoryDescendents2 refresh when UDP reply timed out", fetchCalls.get() > 0)
                val cofEntries = session.inventory.value.items[cofId].orEmpty()
                assertTrue("No synthetic COF entry should be inserted when UDP reply is missing", cofEntries.isEmpty())

                assertTrue(session.takeOffWearable(WearableType.SHIRT))
                delay(150)
                assertFalse("Original shirt item must never be deleted when UDP reply was missing", shirt.id in sim.removedItems)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun aisV3OmittedOrTargetMatchingLinkIdSkipsSyntheticCofEntryAndRefreshesCof() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()
        val fakeAisBase = "https://sim.example.test/ais"
        val fetchCapUrl = "https://sim.example.test/cap/fetch-descendents"
        val fetchCalls = AtomicInteger(0)
        val aisCalls = AtomicInteger(0)
        val httpSignal = TestSignal()

        val shirt = InventoryItem(UUID.randomUUID(), rootId, "AIS Blank Shirt", 5, 18, "", UUID.randomUUID(), flags = WearableType.SHIRT.code)
        val pants = InventoryItem(UUID.randomUUID(), rootId, "AIS Echo Pants", 5, 18, "", UUID.randomUUID(), flags = WearableType.PANTS.code)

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
                if (url.startsWith(fakeAisBase)) {
                    val callNum = aisCalls.incrementAndGet()
                    httpSignal.signal()
                    val resp = if (callNum == 1) "{}" else """{"item_id":"${pants.id}"}"""
                    return HttpResponse(200, resp.toByteArray())
                }
                if (url == fetchCapUrl) {
                    fetchCalls.incrementAndGet()
                    httpSignal.signal()
                    val emptyLlsd = """
                        <llsd><map>
                          <key>folders</key><array><map>
                            <key>folder_id</key><uuid>$cofId</uuid>
                            <key>version</key><integer>3</integer>
                            <key>categories</key><array/>
                            <key>items</key><array/>
                          </map></array>
                        </map></llsd>
                    """.trimIndent()
                    return HttpResponse(200, emptyLlsd.toByteArray())
                }
                return HttpResponse(404, ByteArray(0))
            }
        }

        WearableFakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(fakeHttp, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId, outfitId))
                syncInitialWearables(sim, session)
                val capsField = ViewerSession::class.java.getDeclaredField("_capabilities")
                capsField.isAccessible = true
                @Suppress("UNCHECKED_CAST")
                val capsFlow = capsField.get(session) as kotlinx.coroutines.flow.MutableStateFlow<Map<String, String>>
                capsFlow.value = mapOf(
                    "InventoryAPIv3" to fakeAisBase,
                    "FetchInventoryDescendents2" to fetchCapUrl,
                )
                setInventoryItems(session, mapOf(cofId to emptyList()))

                assertTrue(session.wearItem(shirt))
                assertTrue(session.wearItem(pants))
                httpSignal.awaitCondition(what = "2 AIS and 2 fetch calls") {
                    aisCalls.get() >= 2 && fetchCalls.get() >= 2
                }

                assertEquals(2, aisCalls.get())
                assertTrue("Expected COF refresh via FetchInventoryDescendents2", fetchCalls.get() >= 2)
                assertTrue("No synthetic COF entry should be inserted on omitted/target-matching AIS IDs", session.inventory.value.items[cofId].orEmpty().isEmpty())
                assertTrue("UDP LinkInventoryItem should not run on AIS 200 responses", sim.linkedItems.isEmpty())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun outfitReplacementAndDetachmentDeleteOnlyValidServerAssignedLinks() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()

        WearableFakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noopHttp(), scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId, outfitId))
                syncInitialWearables(sim, session)

                val oldShirt = InventoryItem(UUID.randomUUID(), rootId, "Old Shirt", 5, 18, "", UUID.randomUUID(), flags = WearableType.SHIRT.code)
                val oldHat = InventoryItem(UUID.randomUUID(), rootId, "Old Hat", 6, 6, "", UUID.randomUUID())
                val selfRefItem = InventoryItem(UUID.randomUUID(), rootId, "Corrupt Self-Link Jacket", 5, 18, "", UUID.randomUUID(), flags = WearableType.JACKET.code)
                val nonLinkPants = InventoryItem(UUID.randomUUID(), rootId, "Non-Link Pants", 5, 18, "", UUID.randomUUID(), flags = WearableType.PANTS.code)

                val validShirtLinkId = UUID.randomUUID()
                val validHatLinkId = UUID.randomUUID()
                val oldFolderLinkId = UUID.randomUUID()
                val oldFolderTargetId = UUID.randomUUID()

                val newSocks = InventoryItem(UUID.randomUUID(), outfitId, "New Socks", 5, 18, "", UUID.randomUUID(), flags = WearableType.SOCKS.code)

                setInventoryItems(
                    session,
                    mapOf(
                        rootId to listOf(oldShirt, oldHat, selfRefItem, nonLinkPants),
                        cofId to listOf(
                            InventoryItem(validShirtLinkId, cofId, oldShirt.name, ViewerSession.AT_LINK, 18, "", oldShirt.id, flags = oldShirt.flags),
                            InventoryItem(validHatLinkId, cofId, oldHat.name, ViewerSession.AT_LINK, 6, "", oldHat.id, flags = 0),
                            InventoryItem(selfRefItem.id, cofId, selfRefItem.name, ViewerSession.AT_LINK, 18, "", selfRefItem.id, flags = selfRefItem.flags),
                            nonLinkPants.copy(parentId = cofId),
                            InventoryItem(oldFolderLinkId, cofId, "Old Outfit", ViewerSession.AT_LINK_FOLDER, 8, "", oldFolderTargetId, flags = 0),
                        ),
                        outfitId to listOf(newSocks),
                    ),
                )

                // Detaching oldHat removes its valid COF link UUID, never oldHat.id.
                assertTrue(session.detachInventoryItem(oldHat.id))
                sim.activitySignal.awaitCondition(what = "validHatLinkId removed and oldHat detached") {
                    validHatLinkId in sim.removedItems && oldHat.id in sim.detachedAttachments
                }
                assertTrue(validHatLinkId in sim.removedItems)
                assertFalse("Original attachment item must never be deleted on detach", oldHat.id in sim.removedItems)

                // Replacing outfit deletes validShirtLinkId and oldFolderLinkId, but NEVER deletes
                // oldShirt.id, selfRefItem.id (id == assetId), or nonLinkPants.id (non-link assetType).
                assertTrue(session.wearOutfitFolder(outfitId, replace = true))
                sim.activitySignal.awaitCondition(what = "outfit links removed and newSocks linked") {
                    validShirtLinkId in sim.removedItems &&
                        oldFolderLinkId in sim.removedItems &&
                        sim.linkedItems.any { it.second == newSocks.id }
                }

                assertTrue(validShirtLinkId in sim.removedItems)
                assertTrue(oldFolderLinkId in sim.removedItems)
                assertFalse("Original shirt item must never be deleted", oldShirt.id in sim.removedItems)
                assertFalse("Self-referencing COF link (id == assetId) must not be deleted on grid", selfRefItem.id in sim.removedItems)
                assertFalse("Non-link COF entry must not be deleted on grid", nonLinkPants.id in sim.removedItems)

                // Stale local references should still be cleared from local COF state.
                val remainingCofIds = session.inventory.value.items[cofId].orEmpty().map { it.id }.toSet()
                assertFalse(selfRefItem.id in remainingCofIds)
                assertFalse(nonLinkPants.id in remainingCofIds)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun inboundAgentWearablesUpdatePreservesMultiLayerBomOrderAndEnforcesSingleSlotPhysics() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()

        WearableFakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noopHttp(), scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId, outfitId))
                val tattoo1 = UUID.randomUUID()
                val tattoo2 = UUID.randomUUID()
                val alpha1 = UUID.randomUUID()
                val alpha2 = UUID.randomUUID()
                val physics1 = UUID.randomUUID()
                val physics2 = UUID.randomUUID()
                setInventoryItems(
                    session,
                    mapOf(
                        rootId to listOf(
                            InventoryItem(tattoo1, rootId, "Body Tattoo", 5, 18, "", UUID.randomUUID(), flags = WearableType.TATTOO.code),
                            InventoryItem(tattoo2, rootId, "Face Tattoo", 5, 18, "", UUID.randomUUID(), flags = WearableType.TATTOO.code),
                            InventoryItem(alpha1, rootId, "Head Alpha", 5, 18, "", UUID.randomUUID(), flags = WearableType.ALPHA.code),
                            InventoryItem(alpha2, rootId, "Body Alpha", 5, 18, "", UUID.randomUUID(), flags = WearableType.ALPHA.code),
                            InventoryItem(physics1, rootId, "Physics A", 5, 18, "", UUID.randomUUID(), flags = WearableType.PHYSICS.code),
                            InventoryItem(physics2, rootId, "Physics B", 5, 18, "", UUID.randomUUID(), flags = WearableType.PHYSICS.code),
                        ),
                    ),
                )

                sim.inject(
                    simAgentWearablesUpdate(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 4L,
                        wearables = listOf(
                            WornWearable(WearableType.TATTOO, tattoo1, UUID.randomUUID()),
                            WornWearable(WearableType.ALPHA, alpha1, UUID.randomUUID()),
                            WornWearable(WearableType.TATTOO, tattoo2, UUID.randomUUID()),
                            WornWearable(WearableType.ALPHA, alpha2, UUID.randomUUID()),
                            WornWearable(WearableType.PHYSICS, physics1, UUID.randomUUID()),
                            WornWearable(WearableType.PHYSICS, physics2, UUID.randomUUID()),
                        ),
                    ),
                )

                val _ = session.wornWearables.awaitState(what = "2 tattoos and 2 alphas worn") { worn ->
                    worn[WearableType.TATTOO]?.size == 2 && worn[WearableType.ALPHA]?.size == 2
                }
                val worn = session.wornWearables.value
                assertEquals(listOf(tattoo1, tattoo2), worn[WearableType.TATTOO]?.map { it.itemId })
                assertEquals(listOf("Body Tattoo", "Face Tattoo"), worn[WearableType.TATTOO]?.map { it.name })
                assertEquals(listOf(alpha1, alpha2), worn[WearableType.ALPHA]?.map { it.itemId })
                assertEquals(listOf(physics2), worn[WearableType.PHYSICS]?.map { it.itemId })
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun wearItemStacksOrReplacesAndTakeOffWearableItemRemovesOnlyTargetLayer() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()

        WearableFakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noopHttp(), scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId, outfitId))
                syncInitialWearables(sim, session)
                val tattoo1 = InventoryItem(UUID.randomUUID(), rootId, "Body Tattoo", 5, 18, "", UUID.randomUUID(), flags = WearableType.TATTOO.code)
                val tattoo2 = InventoryItem(UUID.randomUUID(), rootId, "Face Tattoo", 5, 18, "", UUID.randomUUID(), flags = WearableType.TATTOO.code)
                val tattoo3 = InventoryItem(UUID.randomUUID(), rootId, "Replacement Tattoo", 5, 18, "", UUID.randomUUID(), flags = WearableType.TATTOO.code)
                val physics1 = InventoryItem(UUID.randomUUID(), rootId, "Physics 1", 5, 18, "", UUID.randomUUID(), flags = WearableType.PHYSICS.code)
                val physics2 = InventoryItem(UUID.randomUUID(), rootId, "Physics 2", 5, 18, "", UUID.randomUUID(), flags = WearableType.PHYSICS.code)
                setInventoryItems(session, mapOf(cofId to emptyList(), rootId to listOf(tattoo1, tattoo2, tattoo3, physics1, physics2)))

                // Stack two tattoos with replace = false
                assertTrue(session.wearItem(tattoo1, replace = false))
                assertTrue(session.wearItem(tattoo2, replace = false))
                sim.activitySignal.awaitCondition(what = "2 stacked tattoos linked and worn") {
                    sim.linkedItems.any { it.second == tattoo1.id } &&
                        sim.linkedItems.any { it.second == tattoo2.id } &&
                        sim.nowWearing.lastOrNull()?.count { it.first != Messages.NULL_UUID } == 2
                }
                val _ = session.inventory.awaitState(what = "COF links for both tattoos") { inv ->
                    val cof = inv.items[cofId].orEmpty()
                    cof.any { it.assetId == tattoo1.id } && cof.any { it.assetId == tattoo2.id }
                }
                assertEquals(listOf(tattoo1.id, tattoo2.id), session.wornWearables.value[WearableType.TATTOO]?.map { it.itemId })
                assertEquals(
                    listOf(tattoo1.id to WearableType.TATTOO.code, tattoo2.id to WearableType.TATTOO.code),
                    sim.nowWearing.last().filter { it.first != Messages.NULL_UUID },
                )
                val cofAfterStack = session.inventory.value.items[cofId].orEmpty()
                assertTrue(cofAfterStack.any { it.assetId == tattoo1.id })
                assertTrue(cofAfterStack.any { it.assetId == tattoo2.id })

                // Remove only tattoo2 via takeOffWearableItem -> tattoo1 remains worn and linked in COF
                val prevNowWearing = sim.nowWearing.size
                assertTrue(session.takeOffWearableItem(tattoo2.id))
                sim.activitySignal.awaitCondition(what = "nowWearing after tattoo2 takeoff") {
                    sim.nowWearing.size > prevNowWearing
                }
                val _ = session.inventory.awaitState(what = "tattoo2 removed from COF") { inv ->
                    inv.items[cofId].orEmpty().none { it.assetId == tattoo2.id }
                }
                assertEquals(listOf(tattoo1.id), session.wornWearables.value[WearableType.TATTOO]?.map { it.itemId })
                assertEquals(
                    listOf(tattoo1.id to WearableType.TATTOO.code),
                    sim.nowWearing.last().filter { it.first != Messages.NULL_UUID },
                )
                assertTrue(session.inventory.value.items[cofId].orEmpty().any { it.assetId == tattoo1.id })

                // Replace slot explicitly with replace = true
                assertTrue(session.wearItem(tattoo3, replace = true))
                val _ = session.inventory.awaitState(what = "tattoo3 replaced tattoo1 in COF") { inv ->
                    val cof = inv.items[cofId].orEmpty()
                    cof.any { it.assetId == tattoo3.id } && cof.none { it.assetId == tattoo1.id }
                }
                assertEquals(listOf(tattoo3.id), session.wornWearables.value[WearableType.TATTOO]?.map { it.itemId })

                // Physics is always single-item even with replace = false
                assertTrue(session.wearItem(physics1, replace = false))
                assertTrue(session.wearItem(physics2, replace = false))
                assertEquals(listOf(physics2.id), session.wornWearables.value[WearableType.PHYSICS]?.map { it.itemId })

                // takeOffWearable(slot) clears all stacked layers in the slot
                assertTrue(session.wearItem(tattoo1, replace = false))
                assertEquals(2, session.wornWearables.value[WearableType.TATTOO]?.size)
                assertTrue(session.takeOffWearable(WearableType.TATTOO))
                assertNull(session.wornWearables.value[WearableType.TATTOO])
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun wearFolderOutfitItemsStacksSameSlotWearablesAndEnforcesSixtyWearableCap() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()

        WearableFakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noopHttp(), scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId, outfitId))
                syncInitialWearables(sim, session)
                val universal1 = InventoryItem(UUID.randomUUID(), outfitId, "Universal 1", 5, 18, "", UUID.randomUUID(), flags = WearableType.UNIVERSAL.code)
                val universal2 = InventoryItem(UUID.randomUUID(), outfitId, "Universal 2", 5, 18, "", UUID.randomUUID(), flags = WearableType.UNIVERSAL.code)
                setInventoryItems(session, mapOf(cofId to emptyList(), outfitId to listOf(universal1, universal2)))

                val count = session.wearFolderOutfitItems(outfitId)
                assertEquals(2, count)
                sim.activitySignal.awaitCondition(what = "nowWearing for universal outfit") {
                    sim.nowWearing.isNotEmpty()
                }
                assertEquals(listOf(universal1.id, universal2.id), session.wornWearables.value[WearableType.UNIVERSAL]?.map { it.itemId })
                assertEquals(
                    listOf(universal1.id to WearableType.UNIVERSAL.code, universal2.id to WearableType.UNIVERSAL.code),
                    sim.nowWearing.last().filter { it.first != Messages.NULL_UUID },
                )

                // Fill up to 60 total wearables; the 61st stackable item must be rejected.
                for (i in 3..ViewerSession.MAX_WORN_WEARABLES) {
                    val item = InventoryItem(UUID.randomUUID(), rootId, "Tattoo $i", 5, 18, "", UUID.randomUUID(), flags = WearableType.TATTOO.code)
                    assertTrue("Wearable #$i should fit within 60-wearable cap", session.wearItem(item, replace = false))
                }
                assertEquals(ViewerSession.MAX_WORN_WEARABLES, session.wornWearables.value.values.sumOf { it.size })
                val overflow = InventoryItem(UUID.randomUUID(), rootId, "Overflow Tattoo", 5, 18, "", UUID.randomUUID(), flags = WearableType.TATTOO.code)
                assertFalse("61st wearable must be rejected", session.wearItem(overflow, replace = false))
                assertEquals(ViewerSession.MAX_WORN_WEARABLES, session.wornWearables.value.values.sumOf { it.size })
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun cofSyncAddItemsFailsAndInvokesOnSyncFailureOnUdpRejectionOrMissingRefreshedLink() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val shirt = InventoryItem(
            id = UUID.randomUUID(),
            parentId = rootId,
            name = "UDP Test Shirt",
            assetType = 5,
            invType = 18,
            description = "",
            assetId = UUID.randomUUID(),
            flags = WearableType.SHIRT.code,
        )
        val initialFolders = mapOf(
            rootId to InventoryFolder(rootId, Messages.NULL_UUID, "My Inventory", 8, 1),
            cofId to InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
        )

        fun buildCoordinator(
            inventoryFlow: MutableStateFlow<InventoryState>,
            linkResult: suspend () -> String?,
            onRefresh: suspend (UUID) -> Unit,
            failures: MutableList<Pair<String, Throwable?>>,
        ): CofSyncCoordinator {
            val sender = object : UdpInventoryPacketSender {
                override fun createFolder(folderId: UUID, parentId: UUID, name: String, folderType: Int) {}
                override fun updateFolder(folderId: UUID, parentId: UUID, name: String, folderType: Int) {}
                override fun moveFolder(folderId: UUID, targetFolderId: UUID) {}
                override fun removeFolder(folderId: UUID) {}
                override fun purgeFolder(folderId: UUID) {}
                override fun moveItem(itemId: UUID, targetFolderId: UUID, newName: String) {}
                override fun removeItem(itemId: UUID) {}
                override suspend fun linkItem(
                    folderId: UUID,
                    targetId: UUID,
                    assetType: Int,
                    invType: Int,
                    name: String,
                    description: String,
                ): String? = linkResult()
            }
            val repo = InventoryRepository(
                aisClient = null,
                udpDataSource = UdpInventoryDataSource(packetSender = sender),
            )
            return CofSyncCoordinator(
                currentCofId = { cofId },
                inventoryFlow = inventoryFlow,
                fetchFolder = onRefresh,
                refreshFolder = onRefresh,
                repositoryProvider = { repo },
                onSyncFailure = { message, cause -> failures += message to cause },
                canFetchCof = { true },
            )
        }

        // 1) Explicit UDP rejection throws IOException -> syncAddItems returns false and invokes onSyncFailure.
        run {
            val inventoryFlow = MutableStateFlow(
                InventoryState(
                    rootId = rootId,
                    folders = initialFolders,
                    items = mapOf(rootId to listOf(shirt), cofId to emptyList()),
                    loaded = setOf(rootId, cofId),
                ),
            )
            val failures = mutableListOf<Pair<String, Throwable?>>()
            val coordinator = buildCoordinator(
                inventoryFlow = inventoryFlow,
                linkResult = { throw IOException("Simulator rejected inventory link for ${shirt.id}") },
                onRefresh = {},
                failures = failures,
            )

            val ok = coordinator.syncAddItems(listOf(shirt))
            assertFalse("syncAddItems must return false on UDP rejection", ok)
            assertEquals(1, failures.size)
            assertTrue("Expected IOException cause on UDP rejection", failures.single().second is IOException)
            assertFalse("COF must be marked stale after UDP rejection", cofId in inventoryFlow.value.loaded)
        }

        // 2) Dropped UDP reply (null) + folder refresh returns empty COF -> syncAddItems returns false and invokes onSyncFailure.
        run {
            val inventoryFlow = MutableStateFlow(
                InventoryState(
                    rootId = rootId,
                    folders = initialFolders,
                    items = mapOf(rootId to listOf(shirt), cofId to emptyList()),
                    loaded = setOf(rootId, cofId),
                ),
            )
            val failures = mutableListOf<Pair<String, Throwable?>>()
            val refreshCalls = AtomicInteger(0)
            val coordinator = buildCoordinator(
                inventoryFlow = inventoryFlow,
                linkResult = { null },
                onRefresh = { refreshCalls.incrementAndGet() },
                failures = failures,
            )

            val ok = coordinator.syncAddItems(listOf(shirt))
            assertFalse("syncAddItems must return false when unconfirmed UDP link is absent after COF refresh", ok)
            assertEquals(1, refreshCalls.get())
            assertEquals(1, failures.size)
            assertTrue("Expected IOException cause when refreshed COF is missing link", failures.single().second is IOException)
            assertFalse("COF must be marked stale when unconfirmed UDP link is missing", cofId in inventoryFlow.value.loaded)
        }

        // 3) Dropped UDP reply (null) + folder refresh returns the newly created link -> syncAddItems returns true.
        run {
            val inventoryFlow = MutableStateFlow(
                InventoryState(
                    rootId = rootId,
                    folders = initialFolders,
                    items = mapOf(rootId to listOf(shirt), cofId to emptyList()),
                    loaded = setOf(rootId, cofId),
                ),
            )
            val failures = mutableListOf<Pair<String, Throwable?>>()
            val refreshCalls = AtomicInteger(0)
            val reconciledLink = InventoryItem(
                id = UUID.randomUUID(),
                parentId = cofId,
                name = shirt.name,
                assetType = ViewerSession.AT_LINK,
                invType = 18,
                description = "",
                assetId = shirt.id,
                flags = shirt.flags,
            )
            val coordinator = buildCoordinator(
                inventoryFlow = inventoryFlow,
                linkResult = { null },
                onRefresh = {
                    refreshCalls.incrementAndGet()
                    inventoryFlow.value = inventoryFlow.value.copy(
                        items = inventoryFlow.value.items + (cofId to listOf(reconciledLink)),
                    )
                },
                failures = failures,
            )

            val ok = coordinator.syncAddItems(listOf(shirt))
            assertTrue("syncAddItems must return true when forced COF refresh confirms the UDP link", ok)
            assertEquals(1, refreshCalls.get())
            assertTrue("No sync failure should be reported when refreshed COF contains the link", failures.isEmpty())
        }
    }

    @Test
    fun sixtyWearableCapDoesNotOverCountReplacementsDuplicatesOrAttachmentsAndEmitsExpectedUserError() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()

        WearableFakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noopHttp(), scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val notices = session.notices.recordIn(scope)
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId, outfitId))
                syncInitialWearables(sim, session)

                val bodyParts = listOf(
                    InventoryItem(UUID.randomUUID(), rootId, "Base Shape", 13, 18, "", UUID.randomUUID(), flags = WearableType.SHAPE.code),
                    InventoryItem(UUID.randomUUID(), rootId, "Base Skin", 13, 18, "", UUID.randomUUID(), flags = WearableType.SKIN.code),
                    InventoryItem(UUID.randomUUID(), rootId, "Base Hair", 13, 18, "", UUID.randomUUID(), flags = WearableType.HAIR.code),
                    InventoryItem(UUID.randomUUID(), rootId, "Base Eyes", 13, 18, "", UUID.randomUUID(), flags = WearableType.EYES.code),
                )
                val initialTattoos = (1..(WearableType.MAX_WORN_WEARABLES - bodyParts.size)).map { idx ->
                    InventoryItem(UUID.randomUUID(), rootId, "Tattoo $idx", 5, 18, "", UUID.randomUUID(), flags = WearableType.TATTOO.code)
                }
                val replacementShape = InventoryItem(UUID.randomUUID(), rootId, "Alt Shape", 13, 18, "", UUID.randomUUID(), flags = WearableType.SHAPE.code)
                val overflowTattoo = InventoryItem(UUID.randomUUID(), rootId, "Overflow Tattoo", 5, 18, "", UUID.randomUUID(), flags = WearableType.TATTOO.code)
                val singleReplacementUniversal = InventoryItem(UUID.randomUUID(), rootId, "Solo Universal", 5, 18, "", UUID.randomUUID(), flags = WearableType.UNIVERSAL.code)
                val meshAttachment = InventoryItem(UUID.randomUUID(), rootId, "Mesh Hair", 6, 6, "", UUID.randomUUID(), flags = 0)

                // Build a full replacement outfit with 60 wearables + 5 attachments + 3 gestures.
                val swapBodyParts = listOf(
                    InventoryItem(UUID.randomUUID(), outfitId, "Swap Shape", 13, 18, "", UUID.randomUUID(), flags = WearableType.SHAPE.code),
                    InventoryItem(UUID.randomUUID(), outfitId, "Swap Skin", 13, 18, "", UUID.randomUUID(), flags = WearableType.SKIN.code),
                    InventoryItem(UUID.randomUUID(), outfitId, "Swap Hair", 13, 18, "", UUID.randomUUID(), flags = WearableType.HAIR.code),
                    InventoryItem(UUID.randomUUID(), outfitId, "Swap Eyes", 13, 18, "", UUID.randomUUID(), flags = WearableType.EYES.code),
                )
                val swapWearables = (1..(WearableType.MAX_WORN_WEARABLES - swapBodyParts.size)).map { idx ->
                    InventoryItem(UUID.randomUUID(), outfitId, "Swap Layer $idx", 5, 18, "", UUID.randomUUID(), flags = WearableType.UNIVERSAL.code)
                }
                val swapAttachments = (1..5).map { idx ->
                    InventoryItem(UUID.randomUUID(), outfitId, "Swap Attachment $idx", 6, 6, "", UUID.randomUUID(), flags = 0)
                }
                val swapGestures = (1..3).map { idx ->
                    InventoryItem(UUID.randomUUID(), outfitId, "Swap Gesture $idx", ViewerSession.AT_GESTURE, 21, "", UUID.randomUUID(), flags = 0)
                }

                setInventoryItems(
                    session,
                    mapOf(
                        cofId to emptyList(),
                        rootId to (bodyParts + initialTattoos + replacementShape + overflowTattoo + singleReplacementUniversal + meshAttachment),
                        outfitId to (swapBodyParts + swapWearables + swapAttachments + swapGestures),
                    ),
                )

                for (item in bodyParts + initialTattoos) {
                    assertTrue("Wearable ${item.name} must fit within 60-wearable cap", session.wearItem(item, replace = false))
                }
                assertEquals(WearableType.MAX_WORN_WEARABLES, session.wornWearables.value.values.sumOf { it.size })

                // Re-wearing an already-worn wearable must not double-count or reject.
                assertTrue("Re-wearing already-worn tattoo at cap must succeed", session.wearItem(initialTattoos.first(), replace = false))
                assertEquals(WearableType.MAX_WORN_WEARABLES, session.wornWearables.value.values.sumOf { it.size })

                // Replacing a single-layer wearable at cap must not over-count.
                assertTrue("Replacing SHAPE at 60-wearable cap must succeed", session.wearItem(replacementShape, replace = false))
                assertEquals(WearableType.MAX_WORN_WEARABLES, session.wornWearables.value.values.sumOf { it.size })
                assertEquals(replacementShape.id, session.wornWearables.value[WearableType.SHAPE]?.single()?.itemId)

                // Wearing an object attachment at cap must not be counted as a wearable.
                assertTrue("Attaching an object at 60-wearable cap must succeed", session.wearItem(meshAttachment, replace = false))
                assertTrue(
                    "No MaxWornWearablesExceeded error should be emitted for valid cap operations",
                    notices.value.filterIsInstance<ViewerNotice.Error>()
                        .none { it.typedReason is SessionNoticeReason.MaxWornWearablesExceeded },
                )

                // Wearing a 61st distinct wearable must fail and emit typed MaxWornWearablesExceeded with expectedUserError = true.
                assertFalse("61st distinct wearable must be rejected", session.wearItem(overflowTattoo, replace = false))
                assertEquals(WearableType.MAX_WORN_WEARABLES, session.wornWearables.value.values.sumOf { it.size })
                val capError = notices.awaitStateValue(what = "61st wearable rejection MaxWornWearablesExceeded notice") { list ->
                    list.filterIsInstance<ViewerNotice.Error>()
                        .lastOrNull { it.typedReason is SessionNoticeReason.MaxWornWearablesExceeded }
                }
                assertEquals(
                    SessionNoticeReason.MaxWornWearablesExceeded(WearableType.MAX_WORN_WEARABLES),
                    capError.typedReason,
                )
                assertTrue("MaxWornWearablesExceeded must be marked expectedUserError", capError.expectedUserError)
                val capErrorsBeforeSwap = notices.value.filterIsInstance<ViewerNotice.Error>()
                    .count { it.typedReason is SessionNoticeReason.MaxWornWearablesExceeded }

                // Swapping to a full 60-wearable outfit that also contains attachments and gestures must succeed without cap error.
                val swapResult = session.wearOutfitFolderResult(outfitId, replace = true)
                assertTrue("Full 60-wearable outfit swap with attachments/gestures must succeed: $swapResult", swapResult.isSuccess)
                assertEquals(WearableType.MAX_WORN_WEARABLES, session.wornWearables.value.values.sumOf { it.size })
                assertEquals(
                    "Outfit swap must not emit MaxWornWearablesExceeded",
                    capErrorsBeforeSwap,
                    notices.value.filterIsInstance<ViewerNotice.Error>()
                        .count { it.typedReason is SessionNoticeReason.MaxWornWearablesExceeded },
                )

                // Replacing a stackable slot at cap must subtract the replaced layers before checking the limit.
                assertTrue(
                    "Replacing UNIVERSAL slot at 60-wearable cap must succeed",
                    session.wearItem(singleReplacementUniversal, replace = true),
                )
                assertEquals(5, session.wornWearables.value.values.sumOf { it.size })
                assertEquals(
                    "Replacing stackable slot must not emit MaxWornWearablesExceeded",
                    capErrorsBeforeSwap,
                    notices.value.filterIsInstance<ViewerNotice.Error>()
                        .count { it.typedReason is SessionNoticeReason.MaxWornWearablesExceeded },
                )
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }
}
