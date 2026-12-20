package app.linkpoint.core

import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.mock.MockGrid
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.OutfitActionResult
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WornWearable
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.tools.RlvaEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Unit and [ViewerSession] regression tests for the unified RLVa attachment policy and
 * [AttachmentRlvaGate].
 */
class RlvaAttachmentPolicyGateTest {

    private class MiniSim : AutoCloseable {
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 200 }
        val agent: UUID = UUID.randomUUID()
        val receivedIds = CopyOnWriteArrayList<Int>()
        val receivedPackets = CopyOnWriteArrayList<Pair<Int, ByteArray>>()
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
                receivedPackets += p.messageId to p.body
                activitySignal.signal()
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

                    Msg.LogoutRequest -> {
                        send(
                            Outgoing(
                                Msg.LogoutReply,
                                WireWriter().uuid(agent).uuid(agent).u8(1).uuid(UUID(0, 0)).toByteArray(),
                                true,
                            ),
                        )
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
                        val linkId = UUID.randomUUID()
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
            }
        }.apply {
            isDaemon = true
            start()
        }

        fun inject(m: Outgoing) = send(m)

        fun sendOwnerSay(sourceId: UUID, fromName: String, message: String) {
            val body = WireWriter()
                .str1(fromName)
                .uuid(sourceId)
                .uuid(agent)
                .u8(2) // CHAT_SOURCE_OBJECT
                .u8(8) // CHAT_TYPE_OWNER
                .u8(1) // audible
                .vec3(128f, 128f, 25f)
                .str2(message)
                .toByteArray()
            send(Outgoing(Msg.ChatFromSimulator, body, true))
        }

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

    private fun noopHttp(): Http = object : Http {
        override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ) = HttpResponse(404, ByteArray(0))
    }

    private fun buildLogin(
        sim: MiniSim,
        rootId: UUID,
        cofId: UUID,
        extraFolders: List<InventoryFolder> = emptyList(),
    ): LoginResult = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 77,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "",
        firstName = "Policy",
        lastName = "Tester",
        regionX = 256000,
        regionY = 256000,
        message = "",
        buddies = emptyList(),
        inventoryRootId = rootId.toString(),
        mfaHash = null,
        raw = emptyMap(),
        inventorySkeleton = listOf(
            InventoryFolder(rootId, null, "My Inventory", 8, 1),
            InventoryFolder(cofId, rootId, "Current Outfit", ViewerSession.FT_CURRENT_OUTFIT, 1),
        ) + extraFolders,
    )

    private fun setInventory(session: ViewerSession, items: Map<UUID, List<InventoryItem>>, loaded: Set<UUID>) {
        val invField = ViewerSession::class.java.getDeclaredField("_inventory")
        invField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val invFlow = invField.get(session) as kotlinx.coroutines.flow.MutableStateFlow<InventoryState>
        invFlow.value = invFlow.value.copy(
            items = invFlow.value.items + items,
            loaded = invFlow.value.loaded + loaded,
        )
    }

    private fun simAgentWearablesUpdate(agentId: UUID, serialNum: Long, wearables: List<WornWearable>): Outgoing {
        val w = WireWriter().uuid(agentId).uuid(UUID.randomUUID()).u32(serialNum).u8(wearables.size)
        for (entry in wearables) {
            w.uuid(entry.itemId).uuid(entry.assetId).u8(entry.wearableType.code and 0xFF)
        }
        return Outgoing(Msg.AgentWearablesUpdate, w.toByteArray(), true)
    }

    @Test
    fun `RlvaEngine separates bare detach self-lock from global remattach per-point locks and addattach locks`() {
        val rlva = RlvaEngine(enabled = true)
        val collarId = UUID.randomUUID()
        val hudId = UUID.randomUUID()

        // Bare @detach=n is a self-lock scoped ONLY to collarId.
        val _ = rlva.processCommand(collarId, "Collar", "@detach=n")
        assertTrue(rlva.isObjectDetachLocked(collarId))
        assertFalse(rlva.isObjectDetachLocked(hudId))
        assertFalse(rlva.canDetach(objectIds = listOf(collarId)))
        assertTrue("Bare @detach=n must not lock unrelated objects", rlva.canDetach(objectIds = listOf(hudId)))
        assertTrue("Bare @detach=n must not act as global detach lock", rlva.canDetach())
        assertTrue("Bare @detach=n must not lock unrelated attachment points", rlva.canDetach("chest"))

        // Per-point @remattach:chest=n and @detach:neck=n lock only those points.
        val _ = rlva.processCommand(collarId, "Collar", "@remattach:Chest=n,detach:Neck=n")
        assertFalse(rlva.canDetach("chest"))
        assertFalse(rlva.canDetach("neck"))
        assertTrue(rlva.canDetach("left hand"))
        assertFalse(rlva.canRemoveAttach("chest"))
        assertTrue(rlva.canRemoveAttach("left hand"))

        // Global @remattach=n blocks all manual detaches.
        val _ = rlva.processCommand(collarId, "Collar", "@remattach=n")
        assertFalse(rlva.canDetach())
        assertFalse(rlva.canDetach("left hand"))
        assertFalse(rlva.canRemoveAttach())

        // Attachment add/wear locks are independent of clothing locks.
        rlva.clearAll()
        val _ = rlva.processCommand(collarId, "Collar", "@addoutfit=n")
        assertFalse(rlva.canAddOutfit())
        assertTrue(rlva.canRemoveOutfit())
        assertTrue(rlva.canAddAttach())
        assertTrue(rlva.canDefaultWear())

        rlva.clearAll()
        val _ = rlva.processCommand(collarId, "Collar", "@addattach:Right Hand=n,attach:Chest=n,defaultwear=n")
        assertTrue(rlva.canAddOutfit())
        assertTrue(rlva.canRemoveOutfit())
        assertTrue(rlva.canAddAttach())
        assertFalse(rlva.canAddAttach("right hand"))
        assertFalse(rlva.canAddAttach("chest"))
        assertTrue(rlva.canAddAttach("left hand"))
        assertFalse(rlva.canDefaultWear())

        val _ = rlva.processCommand(collarId, "Collar", "@addattach=n")
        assertFalse(rlva.canAddAttach())
        assertFalse(rlva.canAddAttach("left hand"))
        assertTrue(rlva.canAddOutfit())

        // Disabled RLVa always permits everything (opt-in guarantee).
        rlva.enabled = false
        assertTrue(rlva.canDetach(objectIds = listOf(collarId)))
        assertTrue(rlva.canAddAttach("right hand"))
        assertTrue(rlva.canDefaultWear())
        assertFalse(rlva.isObjectDetachLocked(collarId))
    }

    @Test
    fun `self-locked collar blocks only its own detachment across inventory scene detachAll and outfit replace`() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()
        val collarItemId = UUID.randomUUID()
        val collarFullId = UUID.randomUUID()
        val collarChildFullId = UUID.randomUUID()
        val hudItemId = UUID.randomUUID()
        val hudFullId = UUID.randomUUID()
        val watchItemId = UUID.randomUUID()
        val watchFullId = UUID.randomUUID()
        val newHatItemId = UUID.randomUUID()

        MiniSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(noopHttp(), scope)
            try {
                session.connect(
                    buildLogin(
                        sim,
                        rootId,
                        cofId,
                        extraFolders = listOf(InventoryFolder(outfitId, rootId, "Casual Outfit", -1, 1)),
                    ),
                )
                sim.inject(
                    simAgentWearablesUpdate(
                        sim.agent,
                        serialNum = 1L,
                        wearables = emptyList(),
                    ),
                )
                val collarItem = InventoryItem(collarItemId, rootId, "RLV Collar", 6, 6, "", UUID.randomUUID())
                val hudItem = InventoryItem(hudItemId, rootId, "Combat HUD", 6, 6, "", UUID.randomUUID())
                val watchItem = InventoryItem(watchItemId, rootId, "Wrist Watch", 6, 6, "", UUID.randomUUID())
                val newHatItem = InventoryItem(newHatItemId, outfitId, "Sun Hat", 6, 6, "", UUID.randomUUID())
                val collarLink = InventoryItem(UUID.randomUUID(), cofId, "RLV Collar", ViewerSession.AT_LINK, 6, "", collarItemId)
                val hudLink = InventoryItem(UUID.randomUUID(), cofId, "Combat HUD", ViewerSession.AT_LINK, 6, "", hudItemId)
                val watchLink = InventoryItem(UUID.randomUUID(), cofId, "Wrist Watch", ViewerSession.AT_LINK, 6, "", watchItemId)
                setInventory(
                    session,
                    items = mapOf(
                        rootId to listOf(collarItem, hudItem, watchItem),
                        cofId to listOf(collarLink, hudLink, watchLink),
                        outfitId to listOf(newHatItem),
                    ),
                    loaded = setOf(rootId, cofId, outfitId),
                )

                val selfLocalId = 100L
                val collarLocalId = 200L
                val collarChildLocalId = 201L
                val hudLocalId = 300L
                val watchLocalId = 400L
                session.scene.putForTest(SimObject(localId = selfLocalId, fullId = sim.agent, pcode = PCode.AVATAR))
                session.scene.putForTest(
                    SimObject(
                        localId = collarLocalId,
                        fullId = collarFullId,
                        parentId = selfLocalId,
                        attachmentPoint = 39, // Neck
                        attachItemId = collarItemId,
                    ),
                )
                session.scene.putForTest(
                    SimObject(
                        localId = collarChildLocalId,
                        fullId = collarChildFullId,
                        parentId = collarLocalId,
                    ),
                )
                session.scene.putForTest(
                    SimObject(
                        localId = hudLocalId,
                        fullId = hudFullId,
                        parentId = selfLocalId,
                        attachmentPoint = AttachmentPoint.HUD_TOP_RIGHT,
                        attachItemId = hudItemId,
                    ),
                )
                session.scene.putForTest(
                    SimObject(
                        localId = watchLocalId,
                        fullId = watchFullId,
                        parentId = selfLocalId,
                        attachmentPoint = 5, // Left Hand
                        attachItemId = watchItemId,
                    ),
                )

                session.setRlvaEnabled(true)
                val _ = session.rlva.processCommand(collarFullId, "RLV Collar", "@detach=n")

                // 1. Self-locked collar cannot be detached by inventory ID, scene root ID, or linkset child ID.
                assertTrue(session.detachInventoryItemResult(collarItemId) is OutfitActionResult.BlockedByRlva)
                assertTrue(session.detachWornObjectResult(collarLocalId) is OutfitActionResult.BlockedByRlva)
                assertTrue(session.detachWornObjectResult(collarChildLocalId) is OutfitActionResult.BlockedByRlva)

                // 2. Unrelated HUD can still be detached freely.
                val hudDetach = session.detachWornObjectResult(hudLocalId)
                assertTrue("Unrelated HUD must be detachable while collar has @detach=n, got $hudDetach", hudDetach.isSuccess)
                sim.inject(Outgoing(Msg.KillObject, WireWriter().u8(1).u32(hudLocalId).toByteArray(), true))
                session.scene.awaitSceneValue(what = "HUD killed") {
                    if (it.get(hudLocalId) == null) Unit else null
                }
                val _ = session.inventory.awaitState(what = "HUD link removed from COF") { inv ->
                    inv.items[cofId].orEmpty().none { it.assetId == hudItemId }
                }

                // 3. detachAllAttachmentsResult does NOT abort early; it detaches unlocked watch and skips only locked collar.
                val detachAllRes = session.detachAllAttachmentsResult(includeHuds = true)
                assertTrue("detachAllAttachmentsResult must detach unlocked watch, got $detachAllRes", detachAllRes is OutfitActionResult.Success)
                val ok = detachAllRes as OutfitActionResult.Success
                assertEquals(1, ok.itemCount)
                assertTrue("Expected 1 locked by RLVa in detail: ${ok.detail}", ok.detail?.contains("1 locked by RLVa") == true)

                // 4. wearOutfitFolderResult(replace = true) keeps self-locked collar while applying new outfit attachment.
                val outfitRes = session.wearOutfitFolderResult(outfitId, replace = true)
                assertTrue("Outfit replace must succeed while keeping locked collar, got $outfitRes", outfitRes is OutfitActionResult.Success)
                val detachedItemIds = sim.receivedPackets
                    .filter { it.first == Msg.DetachAttachmentIntoInv }
                    .map { (_, body) ->
                        val r = app.linkpoint.core.net.WireReader(body)
                        r.uuid() // agentId
                        r.uuid() // itemId
                    }
                    .toSet()
                assertFalse(
                    "Locked collar must not receive DetachAttachmentIntoInv during outfit replace",
                    collarItemId in detachedItemIds,
                )
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun `clothing and attachment locks are enforced independently across removeAllClothes attach and outfit paths`() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val attOutfitId = UUID.randomUUID()
        val clothOutfitId = UUID.randomUUID()
        val shapeId = UUID.randomUUID()
        val shirtId = UUID.randomUUID()
        val newShirtId = UUID.randomUUID()
        val ringId = UUID.randomUUID()

        MiniSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(noopHttp(), scope)
            try {
                session.connect(
                    buildLogin(
                        sim,
                        rootId,
                        cofId,
                        extraFolders = listOf(
                            InventoryFolder(attOutfitId, rootId, "Attachments Only", -1, 1),
                            InventoryFolder(clothOutfitId, rootId, "Clothes Only", -1, 1),
                        ),
                    ),
                )
                sim.inject(
                    simAgentWearablesUpdate(
                        sim.agent,
                        serialNum = 1L,
                        wearables = listOf(
                            WornWearable(WearableType.SHAPE, shapeId, UUID.randomUUID(), "Shape"),
                            WornWearable(WearableType.SHIRT, shirtId, UUID.randomUUID(), "Old Shirt"),
                        ),
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "2 worn wearables") { it.size == 2 }

                val ringItem = InventoryItem(ringId, attOutfitId, "Ring", 6, 6, "", UUID.randomUUID())
                val newShirtItem = InventoryItem(
                    id = newShirtId,
                    parentId = clothOutfitId,
                    name = "New Shirt",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = UUID.randomUUID(),
                    flags = WearableType.SHIRT.code,
                )
                setInventory(
                    session,
                    items = mapOf(
                        cofId to emptyList(),
                        attOutfitId to listOf(ringItem),
                        clothOutfitId to listOf(newShirtItem),
                    ),
                    loaded = setOf(rootId, cofId, attOutfitId, clothOutfitId),
                )

                session.setRlvaEnabled(true)
                val controller = UUID.randomUUID()

                // 1. @addoutfit=n blocks adding clothing, allows removeAllClothesResult, allows attaching objects & attachment-only outfits.
                val _ = session.rlva.processCommand(controller, "Controller", "@addoutfit=n")
                assertFalse("Adding clothing must be blocked by @addoutfit=n", session.wearItem(newShirtItem))
                assertTrue("Attaching object must succeed under @addoutfit=n", session.attachInventoryItem(ringItem, attachmentPt = 6, add = true))
                assertTrue("World attach must succeed under @addoutfit=n", session.attachWorldObject(localId = 555L, attachmentPt = 6, add = true))
                assertEquals(1, session.wearFolderOutfitItems(attOutfitId))
                assertTrue(session.wearOutfitFolderResult(attOutfitId, replace = false) is OutfitActionResult.Success)
                val stripRes = session.removeAllClothesResult()
                assertTrue("removeAllClothesResult must succeed under @addoutfit=n, got $stripRes", stripRes is OutfitActionResult.Success)
                assertFalse(WearableType.SHIRT in session.wornWearables.value)

                // 2. @addattach:right hand=n, @defaultwear=n, and @addattach=n block matching attachments without blocking clothing.
                val _ = session.rlva.processCommand(controller, "Controller", "@clear")
                val _ = session.rlva.processCommand(controller, "Controller", "@addattach:right hand=n,defaultwear=n")
                assertTrue(
                    "Right hand (pt 6) must be blocked by @addattach:right hand=n",
                    session.attachInventoryItemResult(ringItem, attachmentPt = 6, add = true) is OutfitActionResult.BlockedByRlva,
                )
                assertTrue(
                    "Default point (pt 0) must be blocked by @defaultwear=n",
                    session.attachInventoryItemResult(ringItem, attachmentPt = 0, add = true) is OutfitActionResult.BlockedByRlva,
                )
                assertFalse(
                    "World attach at pt 0 must be blocked by @defaultwear=n",
                    session.attachWorldObject(localId = 556L, attachmentPt = 0, add = true),
                )
                assertTrue(
                    "Left hand (pt 5) must still be allowed",
                    session.attachInventoryItemResult(ringItem, attachmentPt = 5, add = true).isSuccess,
                )
                assertTrue("Clothing wear must still succeed under attachment locks", session.wearItem(newShirtItem))
                assertEquals(1, session.wearFolderOutfitItems(clothOutfitId))
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun `default point replace guards against defaultwear self-locks and point-locked worn attachments`() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val collarItemId = UUID.randomUUID()
        val collarFullId = UUID.randomUUID()
        val hatItemId = UUID.randomUUID()

        MiniSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(noopHttp(), scope)
            try {
                session.connect(buildLogin(sim, rootId, cofId))
                val hatItem = InventoryItem(hatItemId, rootId, "New Hat", 6, 6, "", UUID.randomUUID())
                setInventory(session, items = mapOf(rootId to listOf(hatItem), cofId to emptyList()), loaded = setOf(rootId, cofId))

                val selfLocalId = 100L
                session.scene.putForTest(SimObject(localId = selfLocalId, fullId = sim.agent, pcode = PCode.AVATAR))
                session.scene.putForTest(
                    SimObject(
                        localId = 200L,
                        fullId = collarFullId,
                        parentId = selfLocalId,
                        attachmentPoint = 1, // Chest
                        attachItemId = collarItemId,
                    ),
                )

                session.setRlvaEnabled(true)

                // 1. Self-locked worn collar blocks default-point (0) replace in both inventory and world attach.
                val _ = session.rlva.processCommand(collarFullId, "Collar", "@detach=n")
                assertTrue(
                    session.attachInventoryItemResult(hatItem, attachmentPt = 0, add = false) is OutfitActionResult.BlockedByRlva,
                )
                assertFalse(session.attachWorldObject(localId = 800L, attachmentPt = 0, add = false))
                // Add mode (add = true) at default point is still allowed when @defaultwear is not restricted.
                assertTrue(session.attachInventoryItemResult(hatItem, attachmentPt = 0, add = true).isSuccess)

                // 2. Point-locked worn attachment (@remattach:chest=n) blocks default-point (0) replace.
                val _ = session.rlva.processCommand(collarFullId, "Collar", "@clear")
                val _ = session.rlva.processCommand(collarFullId, "Collar", "@remattach:chest=n")
                assertTrue(
                    session.attachInventoryItemResult(hatItem, attachmentPt = 0, add = false) is OutfitActionResult.BlockedByRlva,
                )
                assertFalse(session.attachWorldObject(localId = 801L, attachmentPt = 0, add = false))

                // 3. Clearing locks allows default-point replace.
                val _ = session.rlva.processCommand(collarFullId, "Collar", "@clear")
                assertTrue(session.attachInventoryItemResult(hatItem, attachmentPt = 0, add = false).isSuccess)
                assertTrue(session.attachWorldObject(localId = 802L, attachmentPt = 0, add = false))
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun `detaching renamed uncached attachment releases RLVa locks by attachItemId and shared detach enforces self-lock`(): Unit = runBlocking {
        val cofId = UUID(0, 46)
        val rlvRootId = UUID(0, 50)
        val gearId = UUID(0, 51)
        val collarItemId = UUID(10, 1)
        val collarFullId = UUID(10, 100)
        val cuffItemId = UUID(10, 2)
        val cuffFullId = UUID(10, 200)

        val grid = MockGrid().apply {
            extraSkeletonFolders += listOf(
                MockGrid.MockInventoryFolderSpec(cofId, MockGrid.INV_ROOT, "Current Outfit", typeDefault = 46),
                MockGrid.MockInventoryFolderSpec(rlvRootId, MockGrid.INV_ROOT, "#RLV", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(gearId, rlvRootId, "Gear", typeDefault = -1),
            )
            extraFolderItems[gearId] = listOf(
                MockGrid.MockInventoryItemSpec(
                    id = collarItemId,
                    parentId = gearId,
                    name = "Original Collar Name",
                    assetType = 6,
                    invType = 6,
                    assetId = UUID(20, 1),
                ),
                MockGrid.MockInventoryItemSpec(
                    id = cuffItemId,
                    parentId = gearId,
                    name = "Uncached Cuff",
                    assetType = 6,
                    invType = 6,
                    assetId = UUID(20, 2),
                ),
            )
        }

        grid.start().use {
            val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "RLV Gate", "pw", deviceId = "rlv-gate-test"),
                )
                val session = createTestViewerSession(http, scope)
                session.connect(login)
                session.setRlvaEnabled(true)

                val selfLocalId = 100L
                val collarLocalId = 500L
                val cuffLocalId = 501L
                session.scene.putForTest(SimObject(localId = selfLocalId, fullId = session.selfId!!, pcode = PCode.AVATAR))
                session.scene.putForTest(
                    SimObject(
                        localId = collarLocalId,
                        fullId = collarFullId,
                        parentId = selfLocalId,
                        attachmentPoint = 39, // Neck
                        attachItemId = collarItemId,
                    ),
                )
                session.scene.putForTest(
                    SimObject(
                        localId = cuffLocalId,
                        fullId = cuffFullId,
                        parentId = selfLocalId,
                        attachmentPoint = 5, // Left Hand
                        attachItemId = cuffItemId,
                    ),
                )

                // Self-lock collar via its in-world fullId; cuff owns @fly=n (no _objectProperties cached!).
                val _ = session.rlva.processCommand(collarFullId, "Renamed Collar In World", "@detach=n")
                val _ = session.rlva.processCommand(cuffFullId, "Renamed Cuff In World", "@fly=n")
                assertFalse(session.rlva.canFly())

                // 1. Scripted #RLV @detach:Gear=force must skip self-locked collar and detach unlocked cuff, releasing cuff's @fly=n!
                val relayId = UUID.randomUUID()
                grid.sendOwnerSay(relayId, "Relay", "@detach:Gear=force,getinvworn:Gear=301")
                val _ = grid.awaitState(timeoutMs = 5_000L, what = "reply on channel 301") { g ->
                    g.chatMessagesWithChannel.firstOrNull { it.first == 301 }?.second
                }
                assertTrue("Detaching uncached cuff via #RLV must release its @fly=n lock by attachItemId", session.rlva.canFly())
                assertTrue("Self-locked collar must keep its @detach=n lock after #RLV detach", session.rlva.isObjectDetachLocked(collarFullId))

                // 2. Lift @detach=n on collar, add @sit=n, and detach by inventory itemId without cached ObjectProperties.
                val _ = session.rlva.processCommand(collarFullId, "Renamed Collar In World", "@detach=y,sit=n")
                assertFalse(session.rlva.canSit())
                assertTrue(session.detachInventoryItem(collarItemId))
                assertTrue("Detaching renamed/uncached collar by itemId must release @sit=n via attachItemId", session.rlva.canSit())

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `attachable type allowlist accepts objects meshes and unloaded attachment links only`() {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val loadedObjId = UUID.randomUUID()
        val loadedMeshId = UUID.randomUUID()
        val loadedGestureId = UUID.randomUUID()
        val loadedShirtId = UUID.randomUUID()

        val loadedObj = InventoryItem(loadedObjId, rootId, "Loaded Object", 6, 6, "", UUID.randomUUID())
        val loadedMesh = InventoryItem(loadedMeshId, rootId, "Loaded Mesh", 49, 22, "", UUID.randomUUID())
        val loadedGesture = InventoryItem(loadedGestureId, rootId, "Wave Gesture", ViewerSession.AT_GESTURE, 20, "", UUID.randomUUID())
        val loadedShirt = InventoryItem(loadedShirtId, rootId, "Shirt", 5, 18, "", UUID.randomUUID(), flags = WearableType.SHIRT.code)

        val loadedObjLink = InventoryItem(UUID.randomUUID(), cofId, "Loaded Object", ViewerSession.AT_LINK, 6, "", loadedObjId)
        val loadedMeshLink = InventoryItem(UUID.randomUUID(), cofId, "Loaded Mesh", ViewerSession.AT_LINK, 22, "", loadedMeshId)
        val unloadedObjLink = InventoryItem(UUID.randomUUID(), cofId, "Unloaded Object", ViewerSession.AT_LINK, 6, "", UUID.randomUUID())
        val unloadedAttachLink = InventoryItem(UUID.randomUUID(), cofId, "Unloaded Attachment", ViewerSession.AT_LINK, 17, "", UUID.randomUUID())
        val unloadedMeshLink = InventoryItem(UUID.randomUUID(), cofId, "Unloaded Mesh", ViewerSession.AT_LINK, 22, "", UUID.randomUUID())
        val loadedGestureLink = InventoryItem(UUID.randomUUID(), cofId, "Wave Gesture", ViewerSession.AT_LINK, 20, "", loadedGestureId)
        val unloadedGestureLink = InventoryItem(UUID.randomUUID(), cofId, "Dance Gesture", ViewerSession.AT_LINK, 20, "", UUID.randomUUID())
        val unresolvedUnknownLink = InventoryItem(UUID.randomUUID(), cofId, "Mystery Link", ViewerSession.AT_LINK, -1, "", UUID.randomUUID())
        val folderLink = InventoryItem(UUID.randomUUID(), cofId, "Base Outfit", ViewerSession.AT_LINK_FOLDER, 8, "", UUID.randomUUID())
        val shirtLink = InventoryItem(UUID.randomUUID(), cofId, "Shirt", ViewerSession.AT_LINK, 18, "", loadedShirtId)

        val inv = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                cofId to InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
            ),
            items = mapOf(
                rootId to listOf(loadedObj, loadedMesh, loadedGesture, loadedShirt),
                cofId to listOf(
                    loadedObjLink,
                    loadedMeshLink,
                    unloadedObjLink,
                    unloadedAttachLink,
                    unloadedMeshLink,
                    loadedGestureLink,
                    unloadedGestureLink,
                    unresolvedUnknownLink,
                    folderLink,
                    shirtLink,
                ),
            ),
            loaded = setOf(rootId, cofId),
        )

        assertTrue(InventoryState.isAttachableAssetType(6))
        assertTrue(InventoryState.isAttachableAssetType(49))
        assertFalse(InventoryState.isAttachableAssetType(ViewerSession.AT_GESTURE))
        assertFalse(InventoryState.isAttachableAssetType(ViewerSession.AT_LINK))
        assertFalse(InventoryState.isAttachableAssetType(ViewerSession.AT_LINK_FOLDER))
        assertFalse(InventoryState.isAttachableAssetType(5))
        assertFalse(InventoryState.isAttachableAssetType(13))

        assertTrue(inv.isAttachableItem(loadedObjLink))
        assertTrue(inv.isAttachableItem(loadedMeshLink))
        assertTrue(inv.isAttachableItem(unloadedObjLink))
        assertTrue(inv.isAttachableItem(unloadedAttachLink))
        assertTrue(inv.isAttachableItem(unloadedMeshLink))

        assertFalse(inv.isAttachableItem(loadedGestureLink))
        assertFalse(inv.isAttachableItem(unloadedGestureLink))
        assertFalse(inv.isAttachableItem(unresolvedUnknownLink))
        assertFalse(inv.isAttachableItem(folderLink))
        assertFalse(inv.isAttachableItem(shirtLink))
    }

    @Test
    fun `detachAllAttachmentsResult skips COF gestures and unresolved links while detaching attachables and scene objects`() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val shapeId = UUID.randomUUID()
        val loadedGestureId = UUID.randomUUID()
        val unloadedGestureId = UUID.randomUUID()
        val unresolvedLinkTargetId = UUID.randomUUID()
        val unloadedObjTargetId = UUID.randomUUID()
        val unloadedAttachTargetId = UUID.randomUUID()
        val unloadedMeshTargetId = UUID.randomUUID()
        val sceneOnlyAttachItemId = UUID.randomUUID()

        MiniSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(noopHttp(), scope)
            try {
                session.connect(buildLogin(sim, rootId, cofId))
                sim.inject(
                    simAgentWearablesUpdate(
                        sim.agent,
                        serialNum = 1L,
                        wearables = listOf(
                            WornWearable(WearableType.SHAPE, shapeId, UUID.randomUUID(), "Base Shape"),
                        ),
                    ),
                )
                val _ = session.wornWearables.awaitState(what = "1 worn wearable") { it.size == 1 }

                val loadedGestureItem = InventoryItem(loadedGestureId, rootId, "Wave", ViewerSession.AT_GESTURE, 20, "", UUID.randomUUID())
                val shapeLink = InventoryItem(UUID.randomUUID(), cofId, "Base Shape", ViewerSession.AT_LINK, 18, "", shapeId, flags = WearableType.SHAPE.code)
                val loadedGestureLink = InventoryItem(UUID.randomUUID(), cofId, "Wave", ViewerSession.AT_LINK, 20, "", loadedGestureId)
                val unloadedGestureLink = InventoryItem(UUID.randomUUID(), cofId, "Dance", ViewerSession.AT_LINK, 20, "", unloadedGestureId)
                val unresolvedUnknownLink = InventoryItem(UUID.randomUUID(), cofId, "Unknown Link", ViewerSession.AT_LINK, -1, "", unresolvedLinkTargetId)
                val unloadedObjLink = InventoryItem(UUID.randomUUID(), cofId, "Ring", ViewerSession.AT_LINK, 6, "", unloadedObjTargetId)
                val unloadedAttachLink = InventoryItem(UUID.randomUUID(), cofId, "Necklace", ViewerSession.AT_LINK, 17, "", unloadedAttachTargetId)
                val unloadedMeshLink = InventoryItem(UUID.randomUUID(), cofId, "Mesh Boots", ViewerSession.AT_LINK, 22, "", unloadedMeshTargetId)

                // Case 1: COF has only base wearable, active gestures, and unknown unresolved link -> NotWorn, zero packets.
                setInventory(
                    session,
                    items = mapOf(
                        rootId to listOf(loadedGestureItem),
                        cofId to listOf(shapeLink, loadedGestureLink, unloadedGestureLink, unresolvedUnknownLink),
                    ),
                    loaded = setOf(rootId, cofId),
                )

                val noAttachRes = session.detachAllAttachmentsResult(includeHuds = true)
                assertTrue("Expected NotWorn when only wearables and gestures are in COF, got $noAttachRes", noAttachRes is OutfitActionResult.NotWorn)
                assertTrue(
                    "No DetachAttachmentIntoInv packets should be sent for gestures or unresolved links",
                    sim.receivedPackets.none { it.first == Msg.DetachAttachmentIntoInv },
                )

                // Case 2: Direct detachInventoryItemResult on a known gesture (by COF link ID or target ID) returns UnsupportedItem and sends no packet.
                val detachByLink = session.detachInventoryItemResult(loadedGestureLink.id)
                assertTrue("Expected UnsupportedItem for gesture COF link, got $detachByLink", detachByLink is OutfitActionResult.UnsupportedItem)
                assertFalse(detachByLink.isSuccess)
                val detachByLoadedTarget = session.detachInventoryItemResult(loadedGestureId)
                assertTrue("Expected UnsupportedItem for loaded gesture target, got $detachByLoadedTarget", detachByLoadedTarget is OutfitActionResult.UnsupportedItem)
                val detachByUnloadedTarget = session.detachInventoryItemResult(unloadedGestureId)
                assertTrue("Expected UnsupportedItem for unloaded gesture target via COF link, got $detachByUnloadedTarget", detachByUnloadedTarget is OutfitActionResult.UnsupportedItem)
                assertTrue(
                    "No DetachAttachmentIntoInv packets should be sent when detaching gestures directly",
                    sim.receivedPackets.none { it.first == Msg.DetachAttachmentIntoInv },
                )
                assertTrue(
                    "Gesture COF links must remain intact after rejected detach",
                    session.inventory.value.items[cofId].orEmpty().any { it.id == loadedGestureLink.id } &&
                        session.inventory.value.items[cofId].orEmpty().any { it.id == unloadedGestureLink.id },
                )

                // Case 3: COF has gestures + unknown link + unloaded object/attachment/mesh links + a live scene attachment with no COF link.
                setInventory(
                    session,
                    items = mapOf(
                        rootId to listOf(loadedGestureItem),
                        cofId to listOf(
                            shapeLink,
                            loadedGestureLink,
                            unloadedGestureLink,
                            unresolvedUnknownLink,
                            unloadedObjLink,
                            unloadedAttachLink,
                            unloadedMeshLink,
                        ),
                    ),
                    loaded = setOf(rootId, cofId),
                )
                val selfLocalId = 100L
                val sceneAttachLocalId = 505L
                session.scene.putForTest(SimObject(localId = selfLocalId, fullId = sim.agent, pcode = PCode.AVATAR))
                session.scene.putForTest(
                    SimObject(
                        localId = sceneAttachLocalId,
                        fullId = UUID.randomUUID(),
                        parentId = selfLocalId,
                        attachmentPoint = 5,
                        attachItemId = sceneOnlyAttachItemId,
                    ),
                )

                val detachRes = session.detachAllAttachmentsResult(includeHuds = true)
                assertTrue("Expected Success detaching 3 COF attachables + 1 scene attachment, got $detachRes", detachRes is OutfitActionResult.Success)
                assertEquals(4, (detachRes as OutfitActionResult.Success).itemCount)

                sim.activitySignal.awaitCondition(what = "3 DetachAttachmentIntoInv and 1 ObjectDetach") {
                    sim.receivedPackets.count { it.first == Msg.DetachAttachmentIntoInv } == 3 &&
                        sim.receivedPackets.any { it.first == Msg.ObjectDetach }
                }
                val detachedInvIds = sim.receivedPackets
                    .filter { it.first == Msg.DetachAttachmentIntoInv }
                    .map { (_, body) ->
                        val r = app.linkpoint.core.net.WireReader(body)
                        val _ = r.uuid() // agentId
                        r.uuid() // itemId
                    }
                    .toSet()
                assertEquals(
                    setOf(unloadedObjTargetId, unloadedAttachTargetId, unloadedMeshTargetId),
                    detachedInvIds,
                )
                assertFalse("Loaded gesture must never be detached", loadedGestureId in detachedInvIds)
                assertFalse("Unloaded gesture must never be detached", unloadedGestureId in detachedInvIds)
                assertFalse("Unknown unresolved link must never be detached", unresolvedLinkTargetId in detachedInvIds)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun `multi-prim HUD child prim RLVa detach lock is enforced across scene inventory replace detachAll and releases immediately on detach`() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val hudItemId = UUID.randomUUID()
        val hudRootFullId = UUID.randomUUID()
        val hudChildFullId = UUID.randomUUID()
        val hudGrandchildFullId = UUID.randomUUID()
        val replacementHudItemId = UUID.randomUUID()
        val watchItemId = UUID.randomUUID()
        val watchFullId = UUID.randomUUID()

        MiniSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(noopHttp(), scope)
            try {
                session.connect(buildLogin(sim, rootId, cofId))
                sim.inject(
                    simAgentWearablesUpdate(
                        sim.agent,
                        serialNum = 1L,
                        wearables = emptyList(),
                    ),
                )
                val hudItem = InventoryItem(hudItemId, rootId, "Multi-Prim RLV HUD", 6, 6, "", UUID.randomUUID())
                val replacementHudItem = InventoryItem(replacementHudItemId, rootId, "Replacement HUD", 6, 6, "", UUID.randomUUID())
                val watchItem = InventoryItem(watchItemId, rootId, "Wrist Watch", 6, 6, "", UUID.randomUUID())
                val hudLink = InventoryItem(UUID.randomUUID(), cofId, "Multi-Prim RLV HUD", ViewerSession.AT_LINK, 6, "", hudItemId)
                val watchLink = InventoryItem(UUID.randomUUID(), cofId, "Wrist Watch", ViewerSession.AT_LINK, 6, "", watchItemId)
                setInventory(
                    session,
                    items = mapOf(
                        rootId to listOf(hudItem, replacementHudItem, watchItem),
                        cofId to listOf(hudLink, watchLink),
                    ),
                    loaded = setOf(rootId, cofId),
                )

                val selfLocalId = 100L
                val hudRootLocalId = 300L
                val hudChildLocalId = 301L
                val hudGrandchildLocalId = 302L
                val watchLocalId = 400L
                session.scene.putForTest(SimObject(localId = selfLocalId, fullId = sim.agent, pcode = PCode.AVATAR))
                session.scene.putForTest(
                    SimObject(
                        localId = hudRootLocalId,
                        fullId = hudRootFullId,
                        parentId = selfLocalId,
                        attachmentPoint = AttachmentPoint.HUD_TOP_RIGHT,
                        attachItemId = hudItemId,
                    ),
                )
                session.scene.putForTest(
                    SimObject(
                        localId = hudChildLocalId,
                        fullId = hudChildFullId,
                        parentId = hudRootLocalId,
                    ),
                )
                session.scene.putForTest(
                    SimObject(
                        localId = hudGrandchildLocalId,
                        fullId = hudGrandchildFullId,
                        parentId = hudChildLocalId,
                    ),
                )
                session.scene.putForTest(
                    SimObject(
                        localId = watchLocalId,
                        fullId = watchFullId,
                        parentId = selfLocalId,
                        attachmentPoint = 5, // Left Hand
                        attachItemId = watchItemId,
                    ),
                )

                session.setRlvaEnabled(true)
                // HUD child prim (not root) owns @detach=n and @fly=n; grandchild owns @sit=n.
                val _ = session.rlva.processCommand(hudChildFullId, "HUD Child Script", "@detach=n,fly=n")
                val _ = session.rlva.processCommand(hudGrandchildFullId, "HUD Grandchild Script", "@sit=n")
                assertFalse(session.rlva.canFly())
                assertFalse(session.rlva.canSit())

                // 1. Scene detach by HUD root, child, or grandchild localId must be blocked.
                assertTrue(
                    "HUD root scene detach must be blocked by child prim @detach=n",
                    session.detachWornObjectResult(hudRootLocalId) is OutfitActionResult.BlockedByRlva,
                )
                assertTrue(
                    "HUD child scene detach must be blocked by child prim @detach=n",
                    session.detachWornObjectResult(hudChildLocalId) is OutfitActionResult.BlockedByRlva,
                )
                assertTrue(
                    "HUD grandchild scene detach must be blocked by sibling child prim @detach=n",
                    session.detachWornObjectResult(hudGrandchildLocalId) is OutfitActionResult.BlockedByRlva,
                )

                // 2. Inventory detach by itemId or COF link ID must be blocked.
                assertTrue(
                    "HUD inventory item detach must be blocked by child prim @detach=n",
                    session.detachInventoryItemResult(hudItemId) is OutfitActionResult.BlockedByRlva,
                )
                assertTrue(
                    "HUD COF link detach must be blocked by child prim @detach=n",
                    session.detachInventoryItemResult(hudLink.id) is OutfitActionResult.BlockedByRlva,
                )

                // 3. Replacing on the same HUD attachment point or default point (0) must be blocked.
                assertTrue(
                    "Replacing locked multi-prim HUD on HUD_TOP_RIGHT must be blocked",
                    session.attachInventoryItemResult(
                        replacementHudItem,
                        attachmentPt = AttachmentPoint.HUD_TOP_RIGHT,
                        add = false,
                    ) is OutfitActionResult.BlockedByRlva,
                )
                assertTrue(
                    "Default-point replace must be blocked while HUD child prim holds @detach=n",
                    session.attachInventoryItemResult(
                        replacementHudItem,
                        attachmentPt = 0,
                        add = false,
                    ) is OutfitActionResult.BlockedByRlva,
                )

                // 4. detachAllAttachmentsResult(includeHuds = true) skips the locked HUD and detaches unlocked watch.
                val detachAllRes = session.detachAllAttachmentsResult(includeHuds = true)
                assertTrue("detachAllAttachmentsResult must detach unlocked watch, got $detachAllRes", detachAllRes is OutfitActionResult.Success)
                val ok = detachAllRes as OutfitActionResult.Success
                assertEquals(1, ok.itemCount)
                assertTrue("Expected 1 locked by RLVa in detail: ${ok.detail}", ok.detail?.contains("1 locked by RLVa") == true)
                assertFalse("HUD child prim @fly=n must remain active while HUD is still worn", session.rlva.canFly())

                // Additive attach on HUD_TOP_RIGHT must still be allowed while the locked HUD is worn.
                assertTrue(
                    "Additive attach on HUD_TOP_RIGHT must still be allowed",
                    session.attachInventoryItemResult(
                        replacementHudItem,
                        attachmentPt = AttachmentPoint.HUD_TOP_RIGHT,
                        add = true,
                    ).isSuccess,
                )

                // 5. Lift @detach=n and detach by scene root: child and grandchild restrictions must release immediately.
                val _ = session.rlva.processCommand(hudChildFullId, "HUD Child Script", "@detach=y")
                val sceneDetachRes = session.detachWornObjectResult(hudRootLocalId)
                assertTrue("Unlocked multi-prim HUD must detach by scene root, got $sceneDetachRes", sceneDetachRes.isSuccess)
                assertTrue("HUD child prim @fly=n must release immediately on scene detach", session.rlva.canFly())
                assertTrue("HUD grandchild prim @sit=n must release immediately on scene detach", session.rlva.canSit())

                // 6. Re-apply child restrictions and detach via inventory itemId: child restrictions must release immediately.
                val _ = session.rlva.processCommand(hudChildFullId, "HUD Child Script", "@fly=n")
                val _ = session.rlva.processCommand(hudGrandchildFullId, "HUD Grandchild Script", "@sit=n")
                assertFalse(session.rlva.canFly())
                assertFalse(session.rlva.canSit())
                val invDetachRes = session.detachInventoryItemResult(hudItemId)
                assertTrue("Unlocked multi-prim HUD must detach by inventory itemId, got $invDetachRes", invDetachRes.isSuccess)
                assertTrue("HUD child prim @fly=n must release immediately on inventory detach", session.rlva.canFly())
                assertTrue("HUD grandchild prim @sit=n must release immediately on inventory detach", session.rlva.canSit())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    private fun decodeSingleAttachPackets(sim: MiniSim): List<Pair<UUID, Int>> = sim.receivedPackets
        .filter { it.first == Msg.RezSingleAttachmentFromInv }
        .map { (_, body) ->
            val r = WireReader(body)
            val _ = r.uuid() // agentId
            val _ = r.uuid() // sessionId
            val itemId = r.uuid()
            val _ = r.uuid() // ownerId
            val attachmentPt = r.u8()
            itemId to attachmentPt
        }

    private fun decodeMultipleAttachPackets(sim: MiniSim): List<Pair<UUID, Int>> = sim.receivedPackets
        .filter { it.first == Msg.RezMultipleAttachmentsFromInv }
        .flatMap { (_, body) ->
            val r = WireReader(body)
            val _ = r.uuid() // agentId
            val _ = r.uuid() // sessionId
            val _ = r.uuid() // compoundMsgId
            val _ = r.u8() // totalObjects
            val _ = r.bool() // firstDetachAll
            val count = r.u8()
            buildList(count) {
                repeat(count) {
                    val itemId = r.uuid()
                    val _ = r.uuid() // ownerId
                    val attachmentPt = r.u8()
                    val _ = r.u32() // itemFlags
                    val _ = r.u32() // groupMask
                    val _ = r.u32() // everyoneMask
                    val _ = r.u32() // nextOwnerMask
                    val _ = r.str1() // name
                    val _ = r.str1() // description
                    add(itemId to attachmentPt)
                }
            }
        }

    @Test
    fun `AttachmentRlvaGate resolves known points internally and preserves opt-in guarantee`() {
        val rlva = RlvaEngine(enabled = false)
        val tracker = WornAttachmentTracker()
        val scene = app.linkpoint.core.scene.SceneStore()
        val selfId = UUID.randomUUID()
        val collarItemId = UUID.randomUUID()
        val collarFullId = UUID.randomUUID()
        val ringItemId = UUID.randomUUID()
        val watchItemId = UUID.randomUUID()
        val unknownItemId = UUID.randomUUID()
        val worldObjFullId = UUID.randomUUID()

        var selfProviderCalls = 0
        var invProviderCalls = 0
        var attachedProviderCalls = 0
        var expandCalls = 0

        val gate = AttachmentRlvaGate(
            rlva = rlva,
            wornAttachmentTracker = tracker,
            scene = scene,
            selfIdProvider = {
                selfProviderCalls++
                selfId
            },
            inventoryProvider = {
                invProviderCalls++
                InventoryState()
            },
            attachedItemIdsProvider = {
                attachedProviderCalls++
                setOf(collarItemId)
            },
            expandAttachmentItemIds = {
                expandCalls++
                it
            },
        )

        // Opt-in guarantee: disabled RLVa returns Allowed immediately with zero provider/scene traversal.
        assertTrue(gate.canAttachInventoryItem(ringItemId, ringItemId, attachmentPt = 0, add = false).isAllowed)
        assertTrue(gate.canAttachWorldObject(localId = 600L, attachmentPt = 0, add = false).isAllowed)
        assertTrue(gate.canAttachSharedItem("Gear", listOf(ringItemId), replaceExisting = true).isAllowed)
        assertEquals(0, selfProviderCalls)
        assertEquals(0, invProviderCalls)
        assertEquals(0, attachedProviderCalls)
        assertEquals(0, expandCalls)

        // Populate scene and tracker: locked collar on Neck (39), known ring on Right Hand (6), known watch on Left Hand (5).
        val selfLocalId = 100L
        scene.putForTest(SimObject(localId = selfLocalId, fullId = selfId, pcode = PCode.AVATAR))
        scene.putForTest(
            SimObject(
                localId = 200L,
                fullId = collarFullId,
                parentId = selfLocalId,
                attachmentPoint = 39, // Neck
                attachItemId = collarItemId,
            ),
        )
        val worldRing = SimObject(
            localId = 600L,
            fullId = worldObjFullId,
            attachmentPoint = 6, // Right Hand
        )
        scene.putForTest(worldRing)
        tracker.recordFallback(ringItemId, 6) // Right Hand
        tracker.recordFallback(watchItemId, 5) // Left Hand

        rlva.enabled = true
        val _ = rlva.processCommand(collarFullId, "Collar", "@detach=n,addattach:right hand=n,defaultwear=n")

        // Known-point items on locked Right Hand (6) are blocked even when requesting point 0.
        assertFalse(gate.canAttachInventoryItem(ringItemId, ringItemId, attachmentPt = 0, add = true).isAllowed)
        assertFalse(gate.canAttachWorldObject(localId = 600L, worldObj = worldRing, attachmentPt = 0, add = true).isAllowed)
        assertFalse(gate.canAttachSharedItem("Gear", listOf(ringItemId), replaceExisting = false).isAllowed)

        // Known-point item on unlocked Left Hand (5) is NOT blocked by @defaultwear=n or unrelated collar @detach=n.
        assertTrue(gate.canAttachInventoryItem(watchItemId, watchItemId, attachmentPt = 0, add = true).isAllowed)
        assertTrue(gate.canAttachInventoryItem(watchItemId, watchItemId, attachmentPt = 0, add = false).isAllowed)
        assertTrue(gate.canAttachSharedItem("Gear", listOf(watchItemId), replaceExisting = true).isAllowed)

        // Re-attaching the self-locked collar itself with replaceExisting=true succeeds (own aliases excluded).
        assertTrue(gate.canAttachSharedItem("Gear", listOf(collarItemId), replaceExisting = true).isAllowed)

        // Truly unknown-point item still falls back to point 0: blocked by @defaultwear=n and hasUnresolvableReplaceLock.
        assertFalse(gate.canAttachInventoryItem(unknownItemId, unknownItemId, attachmentPt = 0, add = true).isAllowed)
        val _ = rlva.processCommand(collarFullId, "Collar", "@defaultwear=y")
        assertTrue(gate.canAttachInventoryItem(unknownItemId, unknownItemId, attachmentPt = 0, add = true).isAllowed)
        assertFalse(gate.canAttachInventoryItem(unknownItemId, unknownItemId, attachmentPt = 0, add = false).isAllowed)
        assertFalse(gate.canAttachSharedItem("Gear", listOf(unknownItemId), replaceExisting = true).isAllowed)
    }

    @Test
    fun `inventory and world object attach resolve known points before evaluating RLVa locks`() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val collarItemId = UUID.randomUUID()
        val collarFullId = UUID.randomUUID()
        val rightRingItemId = UUID.randomUUID()
        val leftWatchItemId = UUID.randomUUID()
        val unknownHatItemId = UUID.randomUUID()

        MiniSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(noopHttp(), scope)
            try {
                session.connect(buildLogin(sim, rootId, cofId))
                val rightRing = InventoryItem(rightRingItemId, rootId, "Right Ring", 6, 6, "", UUID.randomUUID())
                val leftWatch = InventoryItem(leftWatchItemId, rootId, "Left Watch", 6, 6, "", UUID.randomUUID())
                val unknownHat = InventoryItem(unknownHatItemId, rootId, "Unknown Hat", 6, 6, "", UUID.randomUUID())
                setInventory(
                    session,
                    items = mapOf(rootId to listOf(rightRing, leftWatch, unknownHat), cofId to emptyList()),
                    loaded = setOf(rootId, cofId),
                )

                val selfLocalId = 100L
                val worldRightLocalId = 700L
                val worldLeftLocalId = 701L
                val worldUnknownLocalId = 702L
                session.scene.putForTest(SimObject(localId = selfLocalId, fullId = sim.agent, pcode = PCode.AVATAR))
                session.scene.putForTest(
                    SimObject(
                        localId = 200L,
                        fullId = collarFullId,
                        parentId = selfLocalId,
                        attachmentPoint = 39, // Neck
                        attachItemId = collarItemId,
                    ),
                )
                session.scene.putForTest(
                    SimObject(
                        localId = worldRightLocalId,
                        fullId = UUID.randomUUID(),
                        attachmentPoint = 6, // Right Hand
                    ),
                )
                session.scene.putForTest(
                    SimObject(
                        localId = worldLeftLocalId,
                        fullId = UUID.randomUUID(),
                        attachmentPoint = 1, // Chest (unlocked; separate from Left Hand so it doesn't displace leftWatch)
                    ),
                )

                // Record known points for rightRing (pt 6) and leftWatch (pt 5) before enabling RLVa.
                assertTrue(session.attachInventoryItemResult(rightRing, attachmentPt = 6, add = true).isSuccess)
                assertTrue(session.attachInventoryItemResult(leftWatch, attachmentPt = 5, add = true).isSuccess)

                session.setRlvaEnabled(true)
                val _ = session.rlva.processCommand(collarFullId, "Collar", "@detach=n,addattach:right hand=n,defaultwear=n")

                // 1. Known-point item/world-object on locked Right Hand (pt 6) is blocked even when requested with pt 0.
                assertTrue(
                    "Known-point inventory item on locked Right Hand must be blocked at pt 0",
                    session.attachInventoryItemResult(rightRing, attachmentPt = 0, add = true) is OutfitActionResult.BlockedByRlva,
                )
                assertFalse(
                    "Known-point world object on locked Right Hand must be blocked at pt 0",
                    session.attachWorldObject(localId = worldRightLocalId, attachmentPt = 0, add = true),
                )

                // 2. Known-point item/world-object on unlocked Left Hand (pt 5) is allowed under @defaultwear=n and unrelated collar @detach=n.
                assertTrue(
                    "Known-point inventory replace on unlocked Left Hand must succeed while collar is self-locked",
                    session.attachInventoryItemResult(leftWatch, attachmentPt = 0, add = false).isSuccess,
                )
                assertTrue(
                    "Known-point world object replace on unlocked Left Hand must succeed while collar is self-locked",
                    session.attachWorldObject(localId = worldLeftLocalId, attachmentPt = 0, add = false),
                )

                // 3. Also verify with unrelated point lock (@remattach:neck=n) instead of self-lock.
                val _ = session.rlva.processCommand(collarFullId, "Collar", "@clear")
                val _ = session.rlva.processCommand(collarFullId, "Collar", "@remattach:neck=n,attach:right hand=n")
                assertTrue(
                    "Known-point inventory item on @attach:right hand=n slot must be blocked at pt 0",
                    session.attachInventoryItemResult(rightRing, attachmentPt = 0, add = true) is OutfitActionResult.BlockedByRlva,
                )
                assertFalse(
                    "Known-point world object on @attach:right hand=n slot must be blocked at pt 0",
                    session.attachWorldObject(localId = worldRightLocalId, attachmentPt = 0, add = true),
                )
                assertTrue(
                    "Known-point inventory replace on unlocked Left Hand must succeed while Neck is point-locked",
                    session.attachInventoryItemResult(leftWatch, attachmentPt = 0, add = false).isSuccess,
                )
                assertTrue(
                    "Known-point world object replace on unlocked Left Hand must succeed while Neck is point-locked",
                    session.attachWorldObject(localId = worldLeftLocalId, attachmentPt = 0, add = false),
                )

                // 4. Truly unknown-point item/world-object still enforces hasUnresolvableReplaceLock and @defaultwear=n.
                assertTrue(
                    "Unknown-point inventory replace must remain blocked when Neck is point-locked",
                    session.attachInventoryItemResult(unknownHat, attachmentPt = 0, add = false) is OutfitActionResult.BlockedByRlva,
                )
                assertFalse(
                    "Unknown-point world object replace must remain blocked when Neck is point-locked",
                    session.attachWorldObject(localId = worldUnknownLocalId, attachmentPt = 0, add = false),
                )
                val _ = session.rlva.processCommand(collarFullId, "Collar", "@defaultwear=n")
                assertTrue(
                    "Unknown-point inventory add must remain blocked by @defaultwear=n",
                    session.attachInventoryItemResult(unknownHat, attachmentPt = 0, add = true) is OutfitActionResult.BlockedByRlva,
                )
                assertFalse(
                    "Unknown-point world object add must remain blocked by @defaultwear=n",
                    session.attachWorldObject(localId = worldUnknownLocalId, attachmentPt = 0, add = true),
                )
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun `wearOutfitFolderResult and wearFolderOutfitItems evaluate per-item resolved attachment points`() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()
        val rightGloveId = UUID.randomUUID()
        val leftGloveId = UUID.randomUUID()
        val unknownBadgeId = UUID.randomUUID()

        MiniSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(noopHttp(), scope)
            try {
                session.connect(
                    buildLogin(
                        sim,
                        rootId,
                        cofId,
                        extraFolders = listOf(InventoryFolder(outfitId, rootId, "Mixed Outfit", -1, 1)),
                    ),
                )
                sim.inject(simAgentWearablesUpdate(sim.agent, serialNum = 1L, wearables = emptyList()))

                val rightGlove = InventoryItem(rightGloveId, outfitId, "Right Glove", 6, 6, "", UUID.randomUUID())
                val leftGlove = InventoryItem(leftGloveId, outfitId, "Left Glove", 6, 6, "", UUID.randomUUID())
                val unknownBadge = InventoryItem(unknownBadgeId, outfitId, "Mystery Badge", 6, 6, "", UUID.randomUUID())
                setInventory(
                    session,
                    items = mapOf(
                        cofId to emptyList(),
                        outfitId to listOf(rightGlove, leftGlove, unknownBadge),
                    ),
                    loaded = setOf(rootId, cofId, outfitId),
                )

                // Teach tracker known points for rightGlove (Right Hand = 6) and leftGlove (Left Hand = 5)
                // without leaving them currently worn so batch outfit/folder attach will rez unworn items.
                session.attachmentStateReconciler.tracker.recordFallback(rightGloveId, 6)
                session.attachmentStateReconciler.tracker.recordFallback(leftGloveId, 5)
                sim.receivedPackets.clear()

                session.setRlvaEnabled(true)
                val controller = UUID.randomUUID()
                val _ = session.rlva.processCommand(controller, "Controller", "@addattach:right hand=n")

                // 1. wearOutfitFolderResult blocks only rightGlove and still attaches leftGlove and unknownBadge.
                val outfitRes = session.wearOutfitFolderResult(outfitId, replace = false)
                assertTrue("Expected Success wearing allowed items in outfit, got $outfitRes", outfitRes is OutfitActionResult.Success)
                sim.activitySignal.awaitCondition(what = "RezMultipleAttachmentsFromInv for outfit") {
                    sim.receivedPackets.any { it.first == Msg.RezMultipleAttachmentsFromInv }
                }
                val outfitAttachedIds = decodeMultipleAttachPackets(sim).map { it.first }.toSet()
                assertEquals(setOf(leftGloveId, unknownBadgeId), outfitAttachedIds)
                assertFalse("Locked rightGlove must not be attached by wearOutfitFolderResult", rightGloveId in outfitAttachedIds)

                // 2. wearFolderOutfitItems (applyFolderOutfitItems) blocks only rightGlove and still attaches leftGlove and unknownBadge.
                session.attachmentStateReconciler.recordDetach(setOf(leftGloveId, unknownBadgeId), recordOptimisticCofRemoval = false)
                session.attachmentStateReconciler.tracker.recordFallback(leftGloveId, 5)
                sim.receivedPackets.clear()
                val folderCount = session.wearFolderOutfitItems(outfitId)
                assertEquals(2, folderCount)
                sim.activitySignal.awaitCondition(what = "RezMultipleAttachmentsFromInv for folder items") {
                    sim.receivedPackets.any { it.first == Msg.RezMultipleAttachmentsFromInv }
                }
                val folderAttachedIds = decodeMultipleAttachPackets(sim).map { it.first }.toSet()
                assertEquals(setOf(leftGloveId, unknownBadgeId), folderAttachedIds)
                assertFalse("Locked rightGlove must not be attached by wearFolderOutfitItems", rightGloveId in folderAttachedIds)

                // 3. Under @defaultwear=n, only unknownBadge is blocked while known-point rightGlove and leftGlove are allowed.
                session.attachmentStateReconciler.recordDetach(setOf(leftGloveId, unknownBadgeId), recordOptimisticCofRemoval = false)
                session.attachmentStateReconciler.tracker.recordFallback(leftGloveId, 5)
                val _ = session.rlva.processCommand(controller, "Controller", "@clear")
                val _ = session.rlva.processCommand(controller, "Controller", "@defaultwear=n")
                sim.receivedPackets.clear()
                val defaultWearRes = session.wearOutfitFolderResult(outfitId, replace = false)
                assertTrue("Expected Success for known-point items under @defaultwear=n, got $defaultWearRes", defaultWearRes is OutfitActionResult.Success)
                sim.activitySignal.awaitCondition(what = "RezMultipleAttachmentsFromInv under @defaultwear=n") {
                    sim.receivedPackets.any { it.first == Msg.RezMultipleAttachmentsFromInv }
                }
                val knownAttachedIds = decodeMultipleAttachPackets(sim).map { it.first }.toSet()
                assertEquals(setOf(rightGloveId, leftGloveId), knownAttachedIds)
                assertFalse("Unknown-point badge must be blocked by @defaultwear=n", unknownBadgeId in knownAttachedIds)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun `RLV shared attach resolves known points excludes self-lock aliases and honors replaceExisting for multi-item unknown-point batches`() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val rlvRootId = UUID.randomUUID()
        val mixedFolderId = UUID.randomUUID()
        val collarFolderId = UUID.randomUUID()
        val unknownMultiFolderId = UUID.randomUUID()

        val collarItemId = UUID.randomUUID()
        val collarFullId = UUID.randomUUID()
        val rightItemId = UUID.randomUUID()
        val leftItemId = UUID.randomUUID()
        val unknownOneId = UUID.randomUUID()
        val unknownTwoId = UUID.randomUUID()

        MiniSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(noopHttp(), scope)
            try {
                session.connect(
                    buildLogin(
                        sim,
                        rootId,
                        cofId,
                        extraFolders = listOf(
                            InventoryFolder(rlvRootId, rootId, "#RLV", -1, 1),
                            InventoryFolder(mixedFolderId, rlvRootId, "Mixed", -1, 1),
                            InventoryFolder(collarFolderId, rlvRootId, "Collar", -1, 1),
                            InventoryFolder(unknownMultiFolderId, rlvRootId, "UnknownMulti", -1, 1),
                        ),
                    ),
                )
                sim.inject(simAgentWearablesUpdate(sim.agent, serialNum = 1L, wearables = emptyList()))

                val collarItem = InventoryItem(collarItemId, collarFolderId, "Self-Locked Collar", 6, 6, "", UUID.randomUUID())
                val rightItem = InventoryItem(rightItemId, mixedFolderId, "Right Cuffs", 6, 6, "", UUID.randomUUID())
                val leftItem = InventoryItem(leftItemId, mixedFolderId, "Left Cuffs", 6, 6, "", UUID.randomUUID())
                val unknownOne = InventoryItem(unknownOneId, unknownMultiFolderId, "Unknown One", 6, 6, "", UUID.randomUUID())
                val unknownTwo = InventoryItem(unknownTwoId, unknownMultiFolderId, "Unknown Two", 6, 6, "", UUID.randomUUID())
                setInventory(
                    session,
                    items = mapOf(
                        cofId to emptyList(),
                        mixedFolderId to listOf(rightItem, leftItem),
                        collarFolderId to listOf(collarItem),
                        unknownMultiFolderId to listOf(unknownOne, unknownTwo),
                    ),
                    loaded = setOf(rootId, cofId, rlvRootId, mixedFolderId, collarFolderId, unknownMultiFolderId),
                )

                val selfLocalId = 100L
                session.scene.putForTest(SimObject(localId = selfLocalId, fullId = sim.agent, pcode = PCode.AVATAR))
                session.scene.putForTest(
                    SimObject(
                        localId = 200L,
                        fullId = collarFullId,
                        parentId = selfLocalId,
                        attachmentPoint = 39, // Neck
                        attachItemId = collarItemId,
                    ),
                )

                // Teach known points for rightItem (Right Hand = 6) and leftItem (Left Hand = 5).
                assertTrue(session.attachInventoryItemResult(rightItem, attachmentPt = 6, add = true).isSuccess)
                assertTrue(session.attachInventoryItemResult(leftItem, attachmentPt = 5, add = true).isSuccess)
                sim.activitySignal.awaitCondition(what = "initial teaching RezSingleAttachmentFromInv packets") {
                    val sent = decodeSingleAttachPackets(sim)
                    sent.any { it.first == rightItemId } && sent.any { it.first == leftItemId }
                }
                sim.receivedPackets.clear()

                session.setRlvaEnabled(true)
                val relayId = UUID.randomUUID()
                val _ = session.rlva.processCommand(collarFullId, "Collar", "@detach=n,addattach:right hand=n")

                // 1. @attach:Mixed=force (replaceExisting = true) blocks rightItem (pt 6 locked) and attaches leftItem (pt 5 unlocked) despite self-locked collar on Neck.
                sim.sendOwnerSay(relayId, "Relay", "@attach:Mixed=force")
                sim.activitySignal.awaitCondition(what = "RezSingleAttachmentFromInv for leftItem") {
                    decodeSingleAttachPackets(sim).any { it.first == leftItemId }
                }
                val mixedSent = decodeSingleAttachPackets(sim)
                assertEquals(listOf(leftItemId to 5), mixedSent)

                // 2. Re-attaching self-locked collar via @attach:Collar=force (replaceExisting = true) succeeds because own aliases are excluded.
                sim.receivedPackets.clear()
                sim.sendOwnerSay(relayId, "Relay", "@attach:Collar=force")
                sim.activitySignal.awaitCondition(what = "RezSingleAttachmentFromInv for collarItem") {
                    decodeSingleAttachPackets(sim).any { it.first == collarItemId }
                }
                val collarSent = decodeSingleAttachPackets(sim)
                assertEquals(listOf(collarItemId to 39), collarSent)

                // 3. Clear collar lock and verify multi-item unknown-point @attach:UnknownMulti=force sends attachmentPt = 0 (not ATTACHMENT_ADD_FLAG).
                val _ = session.rlva.processCommand(collarFullId, "Collar", "@clear")
                sim.receivedPackets.clear()
                sim.sendOwnerSay(relayId, "Relay", "@attach:UnknownMulti=force")
                sim.activitySignal.awaitCondition(what = "RezMultipleAttachmentsFromInv for UnknownMulti replace") {
                    sim.receivedPackets.any { it.first == Msg.RezMultipleAttachmentsFromInv }
                }
                val replaceMulti = decodeMultipleAttachPackets(sim)
                assertEquals(
                    setOf(unknownOneId to 0, unknownTwoId to 0),
                    replaceMulti.toSet(),
                )

                // 4. Verify multi-item unknown-point @attachover:UnknownMulti=force still sends ATTACHMENT_ADD_FLAG.
                sim.receivedPackets.clear()
                sim.sendOwnerSay(relayId, "Relay", "@attachover:UnknownMulti=force")
                sim.activitySignal.awaitCondition(what = "RezMultipleAttachmentsFromInv for UnknownMulti add") {
                    sim.receivedPackets.any { it.first == Msg.RezMultipleAttachmentsFromInv }
                }
                val addMulti = decodeMultipleAttachPackets(sim)
                assertEquals(
                    setOf(unknownOneId to Messages.ATTACHMENT_ADD_FLAG, unknownTwoId to Messages.ATTACHMENT_ADD_FLAG),
                    addMulti.toSet(),
                )
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun `RlvaEngine per-target lock queries ignore global manual locks and preserve opt-in guarantee`() {
        val rlva = RlvaEngine()
        val collarId = UUID.randomUUID()

        // Opt-in guarantee: disabled engine always allows.
        val _ = rlva.processCommand(
            collarId,
            "Collar",
            "@addattach=n,defaultwear=n,addoutfit=n,remoutfit=n,addattach:chest=n,attach:spine=n,addoutfit:shirt=n,remoutfit:tattoo=n",
        )
        assertTrue(rlva.canAddAttachPoint("chest"))
        assertTrue(rlva.canAddAttachPoint("spine"))
        assertTrue(rlva.canAddOutfitLayer("shirt"))
        assertTrue(rlva.canRemoveOutfitLayer("tattoo"))

        rlva.enabled = true
        val _ = rlva.processCommand(
            collarId,
            "Collar",
            "@addattach=n,defaultwear=n,addoutfit=n,remoutfit=n",
        )
        // Global manual locks still block existing manual queries.
        assertFalse(rlva.canAddAttach())
        assertFalse(rlva.canAddAttach("chest"))
        assertFalse(rlva.canDefaultWear())
        assertFalse(rlva.canAddOutfit())
        assertFalse(rlva.canAddOutfit("shirt"))
        assertFalse(rlva.canRemoveOutfit())
        assertFalse(rlva.canRemoveOutfit("tattoo"))

        // Per-target queries ignore global manual locks when no per-target lock is set.
        assertTrue(rlva.canAddAttachPoint("chest"))
        assertTrue(rlva.canAddAttachPoint("spine"))
        assertTrue(rlva.canAddAttachPoint(""))
        assertTrue(rlva.canAddOutfitLayer("shirt"))
        assertTrue(rlva.canAddOutfitLayer(""))
        assertTrue(rlva.canRemoveOutfitLayer("tattoo"))
        assertTrue(rlva.canRemoveOutfitLayer(""))

        // Per-target locks block matching targets case-insensitively while leaving other targets unlocked.
        val _ = rlva.processCommand(
            collarId,
            "Collar",
            "@addattach:chest=n,attach:spine=n,addoutfit:shirt=n,remoutfit:tattoo=n",
        )
        assertFalse(rlva.canAddAttachPoint("chest"))
        assertFalse(rlva.canAddAttachPoint("Chest"))
        assertFalse(rlva.canAddAttachPoint("spine"))
        assertTrue(rlva.canAddAttachPoint("pelvis"))

        assertFalse(rlva.canAddOutfitLayer("shirt"))
        assertFalse(rlva.canAddOutfitLayer("Shirt"))
        assertTrue(rlva.canAddOutfitLayer("pants"))

        assertFalse(rlva.canRemoveOutfitLayer("tattoo"))
        assertFalse(rlva.canRemoveOutfitLayer("Tattoo"))
        assertTrue(rlva.canRemoveOutfitLayer("jacket"))
    }

    @Test
    fun `AttachmentRlvaGate canAttachSharedItem bypasses global attach locks while enforcing folder point and self locks`() {
        val rlva = RlvaEngine()
        val tracker = WornAttachmentTracker()
        val scene = app.linkpoint.core.scene.SceneStore()
        val selfId = UUID.randomUUID()
        val collarFullId = UUID.randomUUID()
        val collarItemId = UUID.randomUUID()
        val chestItemId = UUID.randomUUID()
        val spineItemId = UUID.randomUUID()
        val pelvisItemId = UUID.randomUUID()
        val unknownItemId = UUID.randomUUID()

        val selfLocalId = 100L
        scene.putForTest(SimObject(localId = selfLocalId, fullId = selfId, pcode = PCode.AVATAR))
        scene.putForTest(
            SimObject(
                localId = 200L,
                fullId = collarFullId,
                parentId = selfLocalId,
                attachmentPoint = 39, // Neck
                attachItemId = collarItemId,
            ),
        )
        tracker.recordFallback(chestItemId, 1) // Chest
        tracker.recordFallback(spineItemId, 9) // Spine
        tracker.recordFallback(pelvisItemId, 10) // Pelvis

        val gate = AttachmentRlvaGate(
            rlva = rlva,
            wornAttachmentTracker = tracker,
            scene = scene,
            selfIdProvider = { selfId },
            inventoryProvider = { InventoryState() },
            attachedItemIdsProvider = { setOf(collarItemId) },
        )

        rlva.enabled = true
        val _ = rlva.processCommand(collarFullId, "Collar", "@addattach=n,defaultwear=n,remattach=n")

        // Manual attach paths remain blocked by global @addattach=n and @defaultwear=n.
        assertFalse(gate.canAttach(attachmentPt = 1, add = true).isAllowed)
        assertFalse(gate.canAttach(attachmentPt = 0, add = true).isAllowed)
        assertFalse(gate.canAttachInventoryItem(pelvisItemId, pelvisItemId, attachmentPt = 0, add = true).isAllowed)
        assertFalse(gate.canAttachInventoryItem(unknownItemId, unknownItemId, attachmentPt = 0, add = true).isAllowed)

        // Scripted #RLV attach bypasses global @addattach=n, @defaultwear=n, and @remattach=n when unlocked.
        assertTrue(gate.canAttach(attachmentPt = 1, add = true, ignoreGlobalAddAttach = true).isAllowed)
        assertTrue(gate.canAttach(attachmentPt = 0, add = true, ignoreGlobalAddAttach = true).isAllowed)
        assertTrue(gate.canAttachSharedItem("Outfits/Formal", listOf(pelvisItemId), replaceExisting = true).isAllowed)
        assertTrue(gate.canAttachSharedItem("Outfits/Formal", listOf(unknownItemId), replaceExisting = false).isAllowed)
        assertTrue(gate.canAttachSharedItem("Outfits/Formal", listOf(unknownItemId), replaceExisting = true).isAllowed)

        // Per-point locks (@addattach:<point>=n, @attach:<point>=n, @detach:<point>=n) still block scripted #RLV attach.
        val _ = rlva.processCommand(collarFullId, "Collar", "@addattach:chest=n,attach:spine=n,detach:pelvis=n")
        assertFalse(gate.canAttachSharedItem("Outfits/Formal", listOf(chestItemId), replaceExisting = false).isAllowed)
        assertFalse(gate.canAttachSharedItem("Outfits/Formal", listOf(spineItemId), replaceExisting = false).isAllowed)
        assertTrue(gate.canAttachSharedItem("Outfits/Formal", listOf(pelvisItemId), replaceExisting = false).isAllowed)
        assertFalse(gate.canAttachSharedItem("Outfits/Formal", listOf(pelvisItemId), replaceExisting = true).isAllowed)

        // Folder locks (@attach:<folder>=n, @sharedwear=n) still block scripted #RLV attach.
        val _ = rlva.processCommand(collarFullId, "Collar", "@attach:Outfits/Locked=n")
        assertFalse(gate.canAttachSharedItem("Outfits/Locked", listOf(unknownItemId), replaceExisting = false).isAllowed)
        assertTrue(gate.canAttachSharedItem("Outfits/Formal", listOf(unknownItemId), replaceExisting = false).isAllowed)
        val _ = rlva.processCommand(collarFullId, "Collar", "@sharedwear=n")
        assertFalse(gate.canAttachSharedItem("Outfits/Formal", listOf(unknownItemId), replaceExisting = false).isAllowed)
        val _ = rlva.processCommand(collarFullId, "Collar", "@sharedwear=y")

        // Per-object @detach=n self-lock blocks unresolvable default-point replace on unknownItemId.
        val _ = rlva.processCommand(collarFullId, "Collar", "@detach=n")
        assertFalse(gate.canAttachSharedItem("Outfits/Formal", listOf(unknownItemId), replaceExisting = true).isAllowed)
        assertTrue(gate.canAttachSharedItem("Outfits/Formal", listOf(unknownItemId), replaceExisting = false).isAllowed)
    }

    @Test
    fun `single-item #RLV attach sends resolved ownerId flags and permission masks for known and unknown points`() = runBlocking {
        data class DecodedSingleRez(
            val itemId: UUID,
            val ownerId: UUID,
            val attachmentPt: Int,
            val itemFlags: Long,
            val groupMask: Long,
            val everyoneMask: Long,
            val nextOwnerMask: Long,
            val name: String,
            val description: String,
        )

        fun decodeFullSingleAttachPackets(sim: MiniSim): List<DecodedSingleRez> = sim.receivedPackets
            .filter { it.first == Msg.RezSingleAttachmentFromInv }
            .map { (_, body) ->
                val r = WireReader(body)
                r.uuid() // AgentID
                r.uuid() // SessionID
                DecodedSingleRez(
                    itemId = r.uuid(),
                    ownerId = r.uuid(),
                    attachmentPt = r.u8(),
                    itemFlags = r.u32(),
                    groupMask = r.u32(),
                    everyoneMask = r.u32(),
                    nextOwnerMask = r.u32(),
                    name = r.str1(),
                    description = r.str1(),
                )
            }

        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val rlvRootId = UUID.randomUUID()
        val knownFolderId = UUID.randomUUID()
        val unknownFolderId = UUID.randomUUID()
        val nullOwnerFolderId = UUID.randomUUID()

        val knownOwnerId = UUID.randomUUID()
        val unknownOwnerId = UUID.randomUUID()
        val knownItemId = UUID.randomUUID()
        val unknownItemId = UUID.randomUUID()
        val nullOwnerItemId = UUID.randomUUID()

        MiniSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(noopHttp(), scope)
            try {
                session.connect(buildLogin(sim, rootId, cofId))

                val knownItem = InventoryItem(
                    id = knownItemId,
                    parentId = knownFolderId,
                    name = "Known Bracelet",
                    assetType = 6,
                    invType = 6,
                    description = "Known bracelet desc",
                    assetId = UUID.randomUUID(),
                    flags = 0x1234,
                    ownerId = knownOwnerId,
                    groupMask = 0x0000A001L,
                    everyoneMask = 0x0000B002L,
                    nextOwnerMask = 0x0008C003L,
                )
                val unknownItem = InventoryItem(
                    id = unknownItemId,
                    parentId = unknownFolderId,
                    name = "Unknown Hat",
                    assetType = 6,
                    invType = 6,
                    description = "Unknown hat desc",
                    assetId = UUID.randomUUID(),
                    flags = 0x5678,
                    ownerId = unknownOwnerId,
                    groupMask = 0x0000D004L,
                    everyoneMask = 0x0000E005L,
                    nextOwnerMask = 0x0008F006L,
                )
                val nullOwnerItem = InventoryItem(
                    id = nullOwnerItemId,
                    parentId = nullOwnerFolderId,
                    name = "Fallback Owner Ring",
                    assetType = 6,
                    invType = 6,
                    description = "Null owner desc",
                    assetId = UUID.randomUUID(),
                    flags = 0x0042,
                    ownerId = Messages.NULL_UUID,
                    groupMask = 0x00001111L,
                    everyoneMask = 0x00002222L,
                    nextOwnerMask = 0x00003333L,
                )

                val inv = InventoryState(
                    rootId = rootId,
                    folders = mapOf(
                        rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                        cofId to InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
                        rlvRootId to InventoryFolder(rlvRootId, rootId, "#RLV", -1, 1),
                        knownFolderId to InventoryFolder(knownFolderId, rlvRootId, "KnownSingle", -1, 1),
                        unknownFolderId to InventoryFolder(unknownFolderId, rlvRootId, "UnknownSingle", -1, 1),
                        nullOwnerFolderId to InventoryFolder(nullOwnerFolderId, rlvRootId, "NullOwnerSingle", -1, 1),
                    ),
                    items = mapOf(
                        rootId to emptyList(),
                        cofId to emptyList(),
                        rlvRootId to emptyList(),
                        knownFolderId to listOf(knownItem),
                        unknownFolderId to listOf(unknownItem),
                        nullOwnerFolderId to listOf(nullOwnerItem),
                    ),
                    loaded = setOf(rootId, cofId, rlvRootId, knownFolderId, unknownFolderId, nullOwnerFolderId),
                )
                val invField = ViewerSession::class.java.getDeclaredField("_inventory")
                invField.isAccessible = true
                @Suppress("UNCHECKED_CAST")
                (invField.get(session) as kotlinx.coroutines.flow.MutableStateFlow<InventoryState>).value = inv

                // Teach known point (Left Hand = 5) for knownItem via manual attach before enabling RLVa.
                assertTrue(session.attachInventoryItem(knownItem, attachmentPt = 5, add = true))
                sim.activitySignal.awaitCondition(what = "seed manual attach packet") {
                    decodeFullSingleAttachPackets(sim).any { it.itemId == knownItemId }
                }
                val manualPkt = decodeFullSingleAttachPackets(sim).single { it.itemId == knownItemId }
                assertEquals(knownOwnerId, manualPkt.ownerId)
                assertEquals(0x1234L, manualPkt.itemFlags)
                assertEquals(0x0000A001L, manualPkt.groupMask)
                assertEquals(0x0000B002L, manualPkt.everyoneMask)
                assertEquals(0x0008C003L, manualPkt.nextOwnerMask)

                session.setRlvaEnabled(true)
                val relayId = UUID.randomUUID()
                // Also hold global manual attach locks to confirm scripted single-item #RLV attach succeeds.
                val _ = session.rlva.processCommand(relayId, "Relay", "@addattach=n,defaultwear=n")

                // 1. Known-point single-item #RLV attach.
                sim.receivedPackets.clear()
                sim.sendOwnerSay(relayId, "Relay", "@attachover:KnownSingle=force")
                sim.activitySignal.awaitCondition(what = "known-point #RLV RezSingleAttachmentFromInv") {
                    decodeFullSingleAttachPackets(sim).any { it.itemId == knownItemId }
                }
                val knownRlvaPkt = decodeFullSingleAttachPackets(sim).single { it.itemId == knownItemId }
                assertEquals(knownOwnerId, knownRlvaPkt.ownerId)
                assertEquals(5 or Messages.ATTACHMENT_ADD_FLAG, knownRlvaPkt.attachmentPt)
                assertEquals(0x1234L, knownRlvaPkt.itemFlags)
                assertEquals(0x0000A001L, knownRlvaPkt.groupMask)
                assertEquals(0x0000B002L, knownRlvaPkt.everyoneMask)
                assertEquals(0x0008C003L, knownRlvaPkt.nextOwnerMask)
                assertEquals("Known Bracelet", knownRlvaPkt.name)
                assertEquals("Known bracelet desc", knownRlvaPkt.description)

                // 2. Unknown-point single-item #RLV attach.
                sim.receivedPackets.clear()
                sim.sendOwnerSay(relayId, "Relay", "@attachover:UnknownSingle=force")
                sim.activitySignal.awaitCondition(what = "unknown-point #RLV RezSingleAttachmentFromInv") {
                    decodeFullSingleAttachPackets(sim).any { it.itemId == unknownItemId }
                }
                val unknownRlvaPkt = decodeFullSingleAttachPackets(sim).single { it.itemId == unknownItemId }
                assertEquals(unknownOwnerId, unknownRlvaPkt.ownerId)
                assertEquals(Messages.ATTACHMENT_ADD_FLAG, unknownRlvaPkt.attachmentPt)
                assertEquals(0x5678L, unknownRlvaPkt.itemFlags)
                assertEquals(0x0000D004L, unknownRlvaPkt.groupMask)
                assertEquals(0x0000E005L, unknownRlvaPkt.everyoneMask)
                assertEquals(0x0008F006L, unknownRlvaPkt.nextOwnerMask)
                assertEquals("Unknown Hat", unknownRlvaPkt.name)
                assertEquals("Unknown hat desc", unknownRlvaPkt.description)

                // 3. Unknown-point single-item #RLV attach with NULL_UUID owner falls back to agentId.
                sim.receivedPackets.clear()
                sim.sendOwnerSay(relayId, "Relay", "@attach:NullOwnerSingle=force")
                sim.activitySignal.awaitCondition(what = "null-owner #RLV RezSingleAttachmentFromInv") {
                    decodeFullSingleAttachPackets(sim).any { it.itemId == nullOwnerItemId }
                }
                val nullOwnerPkt = decodeFullSingleAttachPackets(sim).single { it.itemId == nullOwnerItemId }
                assertEquals(sim.agent, nullOwnerPkt.ownerId)
                assertEquals(0, nullOwnerPkt.attachmentPt)
                assertEquals(0x0042L, nullOwnerPkt.itemFlags)
                assertEquals(0x00001111L, nullOwnerPkt.groupMask)
                assertEquals(0x00002222L, nullOwnerPkt.everyoneMask)
                assertEquals(0x00003333L, nullOwnerPkt.nextOwnerMask)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }
}
