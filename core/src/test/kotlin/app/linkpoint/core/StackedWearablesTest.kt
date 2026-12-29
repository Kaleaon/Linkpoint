package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WornWearable
import app.linkpoint.core.net.EndpointPolicy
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketAddress
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

class StackedWearablesTest {

    private class StackedFakeSim : Closeable {
        val sock = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 200 }
        val port: Int get() = sock.localPort
        val agent: UUID = UUID.randomUUID()

        @Volatile private var clientAddr: SocketAddress? = null

        @Volatile private var running = true
        private var seq = 0

        val wearablesUpdates = CopyOnWriteArrayList<Incoming.AgentWearablesUpdate>()
        val nowWearing = CopyOnWriteArrayList<List<Pair<UUID, Int>>>()
        val linkedItems = CopyOnWriteArrayList<Triple<UUID, UUID, Int>>() // folderId, oldItemId, assetType
        val removedItems = CopyOnWriteArrayList<UUID>()
        val signal = TestSignal()

        private val thread = Thread({
            val buf = ByteArray(65536)
            val dp = DatagramPacket(buf, buf.size)
            while (running) {
                try {
                    sock.receive(dp)
                } catch (_: java.net.SocketTimeoutException) {
                    continue
                } catch (_: Exception) {
                    break
                }
                clientAddr = dp.socketAddress
                val pkt = PacketCodec.decode(buf, dp.length)
                if (pkt.reliable) {
                    send(Messages.packetAck(listOf(pkt.sequence)))
                }
                when (pkt.messageId) {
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
                        val parsed = Messages.parse(pkt.messageId, pkt.body)
                        if (parsed is Incoming.AgentWearablesUpdate) {
                            wearablesUpdates += parsed
                        }
                    }

                    Msg.AgentIsNowWearing -> {
                        val r = WireReader(pkt.body)
                        r.uuid()
                        r.uuid()
                        val count = r.u8()
                        val entries = mutableListOf<Pair<UUID, Int>>()
                        repeat(count) {
                            val itemId = r.uuid()
                            val wType = r.u8()
                            entries += itemId to wType
                        }
                        nowWearing += entries
                    }

                    Msg.LinkInventoryItem -> {
                        val r = WireReader(pkt.body)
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

                    Msg.RemoveInventoryItem -> {
                        val r = WireReader(pkt.body)
                        r.uuid()
                        r.uuid()
                        val count = r.u8()
                        repeat(count) { removedItems += r.uuid() }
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

                    else -> Unit
                }
                signal.signal()
            }
        }, "stacked-wearables-fake-sim").apply {
            isDaemon = true
            start()
        }

        fun inject(outgoing: Outgoing) = send(outgoing)

        private fun send(m: Outgoing, zero: Boolean = false) {
            val addr = clientAddr ?: return
            val s = ++seq
            val flags = if (m.reliable) PacketFlags.RELIABLE else 0
            val bytes = if (zero) PacketCodec.encodeZeroCoded(s, flags, m.id, m.body) else PacketCodec.encode(s, flags, m.id, m.body)
            sock.send(DatagramPacket(bytes, bytes.size, addr))
        }

        override fun close() {
            running = false
            sock.close()
            thread.join(500)
        }
    }

    private fun noopHttp(): Http = object : Http {
        override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = HttpResponse(404, ByteArray(0))
    }

    private fun loginResult(
        sim: StackedFakeSim,
        rootId: UUID,
        cofId: UUID,
        myOutfitsId: UUID,
        outfitId: UUID,
    ): LoginResult = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 42,
        simIp = "127.0.0.1",
        simPort = sim.port,
        seedCapability = "",
        firstName = "Stacked",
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
            InventoryFolder(myOutfitsId, rootId, "My Outfits", 48, 1),
            InventoryFolder(outfitId, myOutfitsId, "BoM Layered Outfit", -1, 1),
        ),
    )

    private fun setInventoryItems(session: ViewerSession, items: Map<UUID, List<InventoryItem>>) {
        val field = ViewerSession::class.java.getDeclaredField("_inventory")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val flow = field.get(session) as MutableStateFlow<InventoryState>
        flow.value = flow.value.copy(items = items, loaded = items.keys)
    }

    private fun clothingItem(parentId: UUID, name: String, type: WearableType): InventoryItem = InventoryItem(
        id = UUID.randomUUID(),
        parentId = parentId,
        name = name,
        assetType = if (type.isBodyPart) 13 else 5,
        invType = 18,
        description = "",
        assetId = UUID.randomUUID(),
        flags = type.code,
    )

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

    private suspend fun syncInitialWearables(sim: StackedFakeSim, session: ViewerSession) {
        val marker = listOf(WornWearable(WearableType.SHAPE, UUID.randomUUID(), UUID.randomUUID()))
        sim.inject(simAgentWearablesUpdate(sim.agent, UUID.randomUUID(), 1L, marker))
        val _ = session.wornWearables.awaitState(what = "initial wearables non-empty") { it.isNotEmpty() }
        sim.inject(simAgentWearablesUpdate(sim.agent, UUID.randomUUID(), 2L, emptyList()))
        val _ = session.wornWearables.awaitState(what = "initial wearables empty") { it.isEmpty() }
    }

    @Test
    fun wearableTypeMultiplicityRulesMatchSecondLifeSpec() {
        val singleLayer = setOf(
            WearableType.SHAPE,
            WearableType.SKIN,
            WearableType.HAIR,
            WearableType.EYES,
            WearableType.PHYSICS,
        )
        for (type in WearableType.entries) {
            if (type in singleLayer) {
                assertFalse("${type.name} must allow only a single active layer", type.allowsMultipleLayers)
            } else {
                assertTrue("${type.name} must allow multiple stacked layers", type.allowsMultipleLayers)
            }
        }
        assertEquals(60, WearableType.MAX_WORN_WEARABLES)
    }

    @Test
    fun stackingTwoTattoosAndTwoAlphaMasksPreservesAllFourInStatePacketsAndCof() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()

        StackedFakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noopHttp(), scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId, outfitId))
                syncInitialWearables(sim, session)
                val tattoo1 = clothingItem(rootId, "Makeup Tattoo", WearableType.TATTOO)
                val tattoo2 = clothingItem(rootId, "Body Tattoo", WearableType.TATTOO)
                val alpha1 = clothingItem(rootId, "Head Alpha", WearableType.ALPHA)
                val alpha2 = clothingItem(rootId, "Feet Alpha", WearableType.ALPHA)
                setInventoryItems(session, mapOf(cofId to emptyList(), rootId to listOf(tattoo1, tattoo2, alpha1, alpha2)))

                assertTrue(session.wearItem(tattoo1))
                assertTrue(session.wearItem(tattoo2))
                assertTrue(session.wearItem(alpha1))
                assertTrue(session.wearItem(alpha2))

                // Re-wearing an already-worn tattoo must not duplicate it.
                assertTrue(session.wearItem(tattoo1))

                val worn = session.wornWearables.value
                assertEquals(listOf(tattoo1.id, tattoo2.id), worn[WearableType.TATTOO]?.map { it.itemId })
                assertEquals(listOf(alpha1.id, alpha2.id), worn[WearableType.ALPHA]?.map { it.itemId })

                sim.signal.awaitCondition(what = "5 nowWearing packets and 4 COF links") {
                    sim.nowWearing.size >= 5 && sim.linkedItems.count { it.first == cofId } == 4
                }
                val _ = session.inventory.awaitState(what = "4 COF items") {
                    it.items[cofId].orEmpty().size == 4
                }

                // Client must never send server-only AgentWearablesUpdate; AgentIsNowWearing must contain all 4 items sorted by WearableType.code (ALPHA=13, TATTOO=14)
                assertTrue("Client must not send outbound AgentWearablesUpdate", sim.wearablesUpdates.isEmpty())
                val lastNowWearing = sim.nowWearing.last().filter { it.first != Messages.NULL_UUID }
                assertEquals(
                    listOf(
                        alpha1.id to WearableType.ALPHA.code,
                        alpha2.id to WearableType.ALPHA.code,
                        tattoo1.id to WearableType.TATTOO.code,
                        tattoo2.id to WearableType.TATTOO.code,
                    ),
                    lastNowWearing,
                )

                // No earlier COF links should have been deleted.
                assertTrue("Stacking must not delete earlier COF links", sim.removedItems.isEmpty())
                val cofTargets = session.inventory.value.items[cofId].orEmpty().mapNotNull { it.assetId }.toSet()
                assertEquals(setOf(tattoo1.id, tattoo2.id, alpha1.id, alpha2.id), cofTargets)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun replaceModeAndSingleLayerSlotsReplaceOnlyTargetSlot() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()

        StackedFakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noopHttp(), scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId, outfitId))
                syncInitialWearables(sim, session)
                val shirt1 = clothingItem(rootId, "White Shirt", WearableType.SHIRT)
                val shirt2 = clothingItem(rootId, "Black Shirt", WearableType.SHIRT)
                val phys1 = clothingItem(rootId, "Soft Physics", WearableType.PHYSICS)
                val phys2 = clothingItem(rootId, "Firm Physics", WearableType.PHYSICS)
                val tattoo = clothingItem(rootId, "Sleeve Tattoo", WearableType.TATTOO)
                setInventoryItems(session, mapOf(cofId to emptyList(), rootId to listOf(shirt1, shirt2, phys1, phys2, tattoo)))

                assertTrue(session.wearItem(shirt1))
                assertTrue(session.wearItem(tattoo))
                assertTrue(session.wearItem(phys1))
                val _ = session.inventory.awaitState(what = "3 COF items") {
                    it.items[cofId].orEmpty().size == 3
                }

                // Replace shirt slot explicitly -> shirt1 removed, tattoo & physics intact.
                assertTrue(session.wearItem(shirt2, replace = true))
                assertEquals(listOf(shirt2.id), session.wornWearables.value[WearableType.SHIRT]?.map { it.itemId })
                assertEquals(listOf(tattoo.id), session.wornWearables.value[WearableType.TATTOO]?.map { it.itemId })

                // PHYSICS always replaces even with replace = false.
                assertTrue(session.wearItem(phys2, replace = false))
                assertEquals(listOf(phys2.id), session.wornWearables.value[WearableType.PHYSICS]?.map { it.itemId })

                val _ = session.inventory.awaitState(what = "replaced COF targets") {
                    val targets = it.items[cofId].orEmpty().mapNotNull { item -> item.assetId }.toSet()
                    targets == setOf(shirt2.id, tattoo.id, phys2.id)
                }
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun inboundAgentWearablesUpdatePreservesMultipleUniversalLayersInPacketOrder() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()

        StackedFakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noopHttp(), scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId, outfitId))
                val u1 = UUID.randomUUID()
                val u2 = UUID.randomUUID()
                val u3 = UUID.randomUUID()

                sim.inject(
                    simAgentWearablesUpdate(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 9L,
                        wearables = listOf(
                            WornWearable(WearableType.UNIVERSAL, u1, UUID.randomUUID()),
                            WornWearable(WearableType.UNIVERSAL, u2, UUID.randomUUID()),
                            WornWearable(WearableType.UNIVERSAL, u3, UUID.randomUUID()),
                        ),
                    ),
                )

                val _ = session.wornWearables.awaitState(what = "3 universal layers") {
                    it[WearableType.UNIVERSAL]?.size == 3
                }
                assertEquals(
                    listOf(u1, u2, u3),
                    session.wornWearables.value[WearableType.UNIVERSAL]?.map { it.itemId },
                )
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun wearOutfitFolderEquipsMultipleStackedLayersInOrderWithoutDroppingEarlierItems() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()

        StackedFakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noopHttp(), scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId, outfitId))
                syncInitialWearables(sim, session)
                val alpha1 = clothingItem(outfitId, "Alpha 1", WearableType.ALPHA)
                val alpha2 = clothingItem(outfitId, "Alpha 2", WearableType.ALPHA)
                val alpha3 = clothingItem(outfitId, "Alpha 3", WearableType.ALPHA)
                val univ1 = clothingItem(outfitId, "Universal 1", WearableType.UNIVERSAL)
                val univ2 = clothingItem(outfitId, "Universal 2", WearableType.UNIVERSAL)

                setInventoryItems(
                    session,
                    mapOf(
                        cofId to emptyList(),
                        outfitId to listOf(alpha1, alpha2, alpha3, univ1, univ2),
                    ),
                )

                assertTrue(session.wearOutfitFolder(outfitId, replace = true))

                val worn = session.wornWearables.value
                assertEquals(listOf(alpha1.id, alpha2.id, alpha3.id), worn[WearableType.ALPHA]?.map { it.itemId })
                assertEquals(listOf(univ1.id, univ2.id), worn[WearableType.UNIVERSAL]?.map { it.itemId })

                val cofTargets = session.inventory.value.items[cofId].orEmpty()
                    .filter { it.assetType == ViewerSession.AT_LINK }
                    .mapNotNull { it.assetId }
                assertEquals(listOf(alpha1.id, alpha2.id, alpha3.id, univ1.id, univ2.id), cofTargets)
                assertTrue("No stacked items from outfit folder should be removed", sim.removedItems.isEmpty())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun takeOffWearableItemAndDetachRemoveOnlyTargetLayerFromStatePacketsAndCof() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()

        StackedFakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noopHttp(), scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId, outfitId))
                syncInitialWearables(sim, session)
                val shape = clothingItem(rootId, "Base Shape", WearableType.SHAPE)
                val tattoo1 = clothingItem(rootId, "Face Tattoo", WearableType.TATTOO)
                val tattoo2 = clothingItem(rootId, "Arm Tattoo", WearableType.TATTOO)
                val tattoo3 = clothingItem(rootId, "Back Tattoo", WearableType.TATTOO)
                setInventoryItems(session, mapOf(cofId to emptyList(), rootId to listOf(shape, tattoo1, tattoo2, tattoo3)))

                assertTrue(session.wearItem(shape))
                assertTrue(session.wearItem(tattoo1))
                assertTrue(session.wearItem(tattoo2))
                assertTrue(session.wearItem(tattoo3))
                val _ = session.inventory.awaitState(what = "4 COF items") {
                    it.items[cofId].orEmpty().size == 4
                }

                // Mandatory body part cannot be removed via takeOffWearableItem.
                assertFalse(session.takeOffWearableItem(shape.id))
                assertEquals(listOf(shape.id), session.wornWearables.value[WearableType.SHAPE]?.map { it.itemId })

                // Remove tattoo1 via takeOffWearableItem -> tattoo2 & tattoo3 remain.
                val beforeUpdateCount = sim.nowWearing.size
                assertTrue(session.takeOffWearableItem(tattoo1.id))
                assertEquals(listOf(tattoo2.id, tattoo3.id), session.wornWearables.value[WearableType.TATTOO]?.map { it.itemId })
                sim.signal.awaitCondition(what = "nowWearing updated") { sim.nowWearing.size > beforeUpdateCount }
                val _ = session.inventory.awaitState(what = "3 COF items") {
                    it.items[cofId].orEmpty().size == 3
                }
                assertTrue("Client must not send outbound AgentWearablesUpdate", sim.wearablesUpdates.isEmpty())
                assertEquals(
                    listOf(shape.id, tattoo2.id, tattoo3.id),
                    sim.nowWearing.last().filter { it.first != Messages.NULL_UUID }.map { it.first },
                )
                assertEquals(
                    setOf(shape.id, tattoo2.id, tattoo3.id),
                    session.inventory.value.items[cofId].orEmpty().mapNotNull { it.assetId }.toSet(),
                )

                // Remove tattoo2 via detachInventoryItem -> tattoo3 remains.
                assertTrue(session.detachInventoryItem(tattoo2.id))
                assertEquals(listOf(tattoo3.id), session.wornWearables.value[WearableType.TATTOO]?.map { it.itemId })
                val _ = session.inventory.awaitState(what = "2 COF items") {
                    it.items[cofId].orEmpty().size == 2
                }
                assertEquals(
                    setOf(shape.id, tattoo3.id),
                    session.inventory.value.items[cofId].orEmpty().mapNotNull { it.assetId }.toSet(),
                )

                // takeOffWearable(TATTOO) removes all remaining tattoos in the slot.
                assertTrue(session.takeOffWearable(WearableType.TATTOO))
                assertNull(session.wornWearables.value[WearableType.TATTOO])
                val _ = session.inventory.awaitState(what = "1 COF item") {
                    it.items[cofId].orEmpty().size == 1
                }
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun rlvaAllowsAddingStackedLayerWhenRemOutfitIsLockedButBlocksReplaceAndRemove() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()

        StackedFakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noopHttp(), scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId, outfitId))
                syncInitialWearables(sim, session)
                val tattoo1 = clothingItem(rootId, "Tattoo 1", WearableType.TATTOO)
                val tattoo2 = clothingItem(rootId, "Tattoo 2", WearableType.TATTOO)
                val tattoo3 = clothingItem(rootId, "Tattoo 3", WearableType.TATTOO)
                setInventoryItems(session, mapOf(cofId to emptyList(), rootId to listOf(tattoo1, tattoo2, tattoo3)))

                assertTrue(session.wearItem(tattoo1))
                session.setRlvaEnabled(true)
                session.rlva.processCommand(UUID.randomUUID(), "Collar", "@remoutfit:tattoo=n")

                // Adding without replacing requires only canAddOutfit, NOT canRemoveOutfit.
                assertTrue("Adding a stacked layer must succeed under @remoutfit=n", session.wearItem(tattoo2, replace = false))
                assertEquals(listOf(tattoo1.id, tattoo2.id), session.wornWearables.value[WearableType.TATTOO]?.map { it.itemId })

                // Replacing requires canRemoveOutfit -> must be blocked.
                assertFalse("Replacing a layer must be blocked under @remoutfit=n", session.wearItem(tattoo3, replace = true))
                assertEquals(listOf(tattoo1.id, tattoo2.id), session.wornWearables.value[WearableType.TATTOO]?.map { it.itemId })

                // Removing a single layer requires canRemoveOutfit -> must be blocked.
                assertFalse(session.takeOffWearableItem(tattoo1.id))
                assertEquals(listOf(tattoo1.id, tattoo2.id), session.wornWearables.value[WearableType.TATTOO]?.map { it.itemId })
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun enforcesSixtyWearableLimitAndEmitsNotice() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()

        StackedFakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noopHttp(), scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            val notices = session.notices.recordIn(scope)
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId, outfitId))
                syncInitialWearables(sim, session)
                val items = (1..61).map { idx -> clothingItem(rootId, "Tattoo $idx", WearableType.TATTOO) }
                setInventoryItems(session, mapOf(cofId to emptyList(), rootId to items))

                for (i in 0 until 60) {
                    assertTrue("Item ${i + 1} should succeed", session.wearItem(items[i]))
                }
                assertEquals(60, session.wornWearables.value.values.sumOf { it.size })

                // 61st item must be rejected with a clear notice.
                assertFalse("61st wearable must be rejected", session.wearItem(items[60]))
                assertEquals(60, session.wornWearables.value.values.sumOf { it.size })
                val limitNotice = notices.awaitStateValue(what = "60 wearable limit notice") { list ->
                    list.firstOrNull { it is ViewerNotice.Error && it.text.contains("60") }
                }
                assertNotNull(limitNotice)

                // Replacing the slot while at 60 items is allowed because net count drops to 1.
                assertTrue("Replacing slot at limit must succeed", session.wearItem(items[60], replace = true))
                assertEquals(listOf(items[60].id), session.wornWearables.value[WearableType.TATTOO]?.map { it.itemId })
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun saveCurrentOutfitAsLinksAllStackedWearablesWithoutDuplicates() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()

        StackedFakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noopHttp(), scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId, outfitId))
                syncInitialWearables(sim, session)
                val tattoo1 = clothingItem(rootId, "Tattoo 1", WearableType.TATTOO)
                val tattoo2 = clothingItem(rootId, "Tattoo 2", WearableType.TATTOO)
                val alpha1 = clothingItem(rootId, "Alpha 1", WearableType.ALPHA)
                setInventoryItems(session, mapOf(cofId to emptyList(), rootId to listOf(tattoo1, tattoo2, alpha1)))

                assertTrue(session.wearItem(tattoo1))
                assertTrue(session.wearItem(tattoo2))
                assertTrue(session.wearItem(alpha1))
                val _ = session.inventory.awaitState(what = "3 COF items") {
                    it.items[cofId].orEmpty().size == 3
                }

                sim.linkedItems.clear()
                val savedFolderId = session.saveCurrentOutfitAs("Stacked Look")
                assertNotNull(savedFolderId)
                sim.signal.awaitCondition(what = "3 saved outfit links") {
                    sim.linkedItems.count { it.first == savedFolderId } == 3
                }

                val linkedTargets = sim.linkedItems.filter { it.first == savedFolderId }.map { it.second }
                assertEquals(3, linkedTargets.size)
                assertEquals(setOf(tattoo1.id, tattoo2.id, alpha1.id), linkedTargets.toSet())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }
}
