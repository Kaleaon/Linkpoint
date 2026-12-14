package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.WearableCategory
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
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.AvatarTextureSlots
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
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

class MultiLayerBomWearablesTest {

    private class LayerFakeSim : AutoCloseable {
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 200 }
        val agent: UUID = UUID.randomUUID()
        val nowWearing = CopyOnWriteArrayList<List<Pair<UUID, Int>>>()
        val linkedItems = CopyOnWriteArrayList<Triple<UUID, UUID, Int>>() // folderId, targetId, assetType
        val createdFolders = CopyOnWriteArrayList<Pair<UUID, String>>() // folderId, name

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

                    Msg.AgentIsNowWearing -> {
                        val r = WireReader(p.body)
                        val _ = r.uuid()
                        val _ = r.uuid()
                        val n = r.u8()
                        val _ = nowWearing.add(List(n) { r.uuid() to r.u8() })
                    }

                    Msg.CreateInventoryFolder -> {
                        val r = WireReader(p.body)
                        val _ = r.uuid()
                        val _ = r.uuid()
                        val folderId = r.uuid()
                        val _ = r.uuid() // parent
                        val _ = r.u8() // type
                        val name = r.str1()
                        val _ = createdFolders.add(folderId to name)
                    }

                    Msg.LinkInventoryItem -> {
                        val r = WireReader(p.body)
                        val _ = r.uuid()
                        val _ = r.uuid()
                        val _ = r.u32() // CallbackID
                        val folderId = r.uuid()
                        val _ = r.uuid() // TransactionID
                        val oldItemId = r.uuid()
                        val assetType = r.u8()
                        val _ = linkedItems.add(Triple(folderId, oldItemId, assetType))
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
            }
        }.apply {
            isDaemon = true
            start()
        }

        fun inject(m: Outgoing) = send(m)

        private fun send(m: Outgoing, zero: Boolean = false) {
            val dest = client ?: return
            val s = ++seq
            val flags = if (m.reliable) PacketFlags.RELIABLE else 0
            val pkt = if (zero) PacketCodec.encodeZeroCoded(s, flags, m.id, m.body) else PacketCodec.encode(s, flags, m.id, m.body)
            socket.send(DatagramPacket(pkt, pkt.size, dest))
        }

        override fun close() {
            running = false
            socket.close()
            thread.join(500)
        }
    }

    private fun noopHttp() = object : Http {
        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = HttpResponse(404, ByteArray(0))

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
        sim: LayerFakeSim,
        rootId: UUID,
        cofId: UUID,
        myOutfitsId: UUID,
    ): LoginResult = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 42,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "",
        firstName = "Layer",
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
        ),
    )

    private fun setInventoryItems(session: ViewerSession, items: Map<UUID, List<InventoryItem>>) {
        val field = ViewerSession::class.java.getDeclaredField("_inventory")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val flow = field.get(session) as MutableStateFlow<InventoryState>
        flow.value = flow.value.copy(items = items, loaded = items.keys)
    }

    private suspend fun waitUntil(timeoutMs: Long = 2_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            delay(20)
        }
    }

    private suspend fun syncInitialWearables(
        sim: LayerFakeSim,
        session: ViewerSession,
        wearables: List<WornWearable> = listOf(
            WornWearable(WearableType.SHAPE, UUID.randomUUID(), UUID.randomUUID(), "Starter Shape"),
            WornWearable(WearableType.SKIN, UUID.randomUUID(), UUID.randomUUID(), "Starter Skin"),
            WornWearable(WearableType.HAIR, UUID.randomUUID(), UUID.randomUUID(), "Starter Hair"),
            WornWearable(WearableType.EYES, UUID.randomUUID(), UUID.randomUUID(), "Starter Eyes"),
        ),
    ) {
        sim.inject(
            Messages.agentWearablesUpdate(
                agentId = sim.agent,
                sessionId = UUID.randomUUID(),
                serialNum = 1L,
                wearables = wearables,
            ),
        )
        waitUntil { session.wornWearables.value.isNotEmpty() }
    }

    @Test
    fun wearableTypeCategoriesAndBomChannelMappingsCoverAll11Channels() {
        assertEquals(11, AvatarTextureSlots.BOM_CHANNELS.size)
        assertEquals(WearableCategory.BODY_PART, WearableType.SKIN.category)
        assertEquals(WearableCategory.CLOTHING, WearableType.JACKET.category)
        assertEquals(WearableCategory.BOM_COMPOSITE, WearableType.TATTOO.category)
        assertEquals(WearableCategory.BOM_COMPOSITE, WearableType.ALPHA.category)
        assertEquals(WearableCategory.BOM_COMPOSITE, WearableType.UNIVERSAL.category)

        assertFalse(WearableType.SHAPE.allowsMultipleLayers)
        assertFalse(WearableType.PHYSICS.allowsMultipleLayers)
        assertTrue(WearableType.TATTOO.allowsMultipleLayers)
        assertTrue(WearableType.ALPHA.allowsMultipleLayers)
        assertTrue(WearableType.UNIVERSAL.allowsMultipleLayers)
        assertTrue(WearableType.SHIRT.allowsMultipleLayers)

        val universalSlots = AvatarTextureSlots.affectedBakedSlots(WearableType.UNIVERSAL)
        assertEquals(11, universalSlots.size)
        assertTrue(AvatarTextureSlots.AUX1_BAKED in universalSlots)
        assertTrue(AvatarTextureSlots.LEFTARM_BAKED in universalSlots)

        val tattooSlots = AvatarTextureSlots.affectedBakedSlots(WearableType.TATTOO)
        assertEquals(
            setOf(AvatarTextureSlots.HEAD_BAKED, AvatarTextureSlots.UPPER_BAKED, AvatarTextureSlots.LOWER_BAKED),
            tattooSlots,
        )
        assertTrue(AvatarTextureSlots.affectedBakedSlots(WearableType.SHAPE).isEmpty())
    }

    @Test
    fun agentIsNowWearingEncodesMultipleStackedLayersPerSlot() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val t1 = UUID.randomUUID()
        val t2 = UUID.randomUUID()
        val shirt = UUID.randomUUID()

        val msg = Messages.agentIsNowWearing(
            agentId = agentId,
            sessionId = sessionId,
            wearables = listOf(
                t1 to WearableType.TATTOO.code,
                t2 to WearableType.TATTOO.code,
                shirt to WearableType.SHIRT.code,
            ),
            includeAllSlots = true,
        )
        val r = WireReader(msg.body)
        assertEquals(agentId, r.uuid())
        assertEquals(sessionId, r.uuid())
        val count = r.u8()
        val entries = List(count) { r.uuid() to r.u8() }
        // 17 standard wearable slots + 1 extra stacked TATTOO entry = 18 entries
        assertEquals(WearableType.entries.size + 1, entries.size)
        val tattooIds = entries.filter { it.second == WearableType.TATTOO.code }.map { it.first }
        assertEquals(listOf(t1, t2), tattooIds)
        val shirtIds = entries.filter { it.second == WearableType.SHIRT.code }.map { it.first }
        assertEquals(listOf(shirt), shirtIds)
        val pantsIds = entries.filter { it.second == WearableType.PANTS.code }.map { it.first }
        assertEquals(listOf(Messages.NULL_UUID), pantsIds)
    }

    @Test
    fun wearItemStacksReordersRemovesSingleLayerAndProtectsMandatoryParts() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()

        LayerFakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noopHttp(), scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId))
                syncInitialWearables(sim, session)
                setInventoryItems(session, mapOf(cofId to emptyList()))

                val shape1 = InventoryItem(UUID.randomUUID(), rootId, "Shape One", 13, 18, "", UUID.randomUUID(), flags = WearableType.SHAPE.code)
                val shape2 = InventoryItem(UUID.randomUUID(), rootId, "Shape Two", 13, 18, "", UUID.randomUUID(), flags = WearableType.SHAPE.code)
                val physics1 = InventoryItem(UUID.randomUUID(), rootId, "Physics One", 5, 18, "", UUID.randomUUID(), flags = WearableType.PHYSICS.code)
                val physics2 = InventoryItem(UUID.randomUUID(), rootId, "Physics Two", 5, 18, "", UUID.randomUUID(), flags = WearableType.PHYSICS.code)
                val tat1 = InventoryItem(UUID.randomUUID(), rootId, "Blush BOM", 5, 18, "", UUID.randomUUID(), flags = WearableType.TATTOO.code)
                val tat2 = InventoryItem(UUID.randomUUID(), rootId, "Eyeliner BOM", 5, 18, "", UUID.randomUUID(), flags = WearableType.TATTOO.code)
                val tat3 = InventoryItem(UUID.randomUUID(), rootId, "Freckles BOM", 5, 18, "", UUID.randomUUID(), flags = WearableType.TATTOO.code)

                // Body parts and PHYSICS always replace rather than stack, even with replace = false.
                assertTrue(session.wearItem(shape1, replace = false))
                assertTrue(session.wearItem(shape2, replace = false))
                assertEquals(listOf(shape2.id), session.wornWearables.value[WearableType.SHAPE].orEmpty().map { it.itemId })

                assertTrue(session.wearItem(physics1, replace = false))
                assertTrue(session.wearItem(physics2, replace = false))
                assertEquals(listOf(physics2.id), session.wornWearables.value[WearableType.PHYSICS].orEmpty().map { it.itemId })

                // Mandatory body parts cannot be removed via takeOffWearableItem.
                assertFalse(session.takeOffWearableItem(shape2.id))
                assertTrue(session.wornWearables.value[WearableType.SHAPE].orEmpty().any { it.itemId == shape2.id })

                // Stack 3 BoM Tattoo layers bottom-to-top.
                assertTrue(session.wearItem(tat1, replace = false))
                assertTrue(session.wearItem(tat2, replace = false))
                assertTrue(session.wearItem(tat3, replace = false))

                val tattooLayers = session.wornWearables.value[WearableType.TATTOO].orEmpty()
                assertEquals(listOf(tat1.id, tat2.id, tat3.id), tattooLayers.map { it.itemId })

                // Reorder tat3 down toward skin (index 2 -> 1).
                assertTrue(session.moveWearableLayer(tat3.id, -1))
                val reordered = session.wornWearables.value[WearableType.TATTOO].orEmpty()
                assertEquals(listOf(tat1.id, tat3.id, tat2.id), reordered.map { it.itemId })
                waitUntil {
                    sim.nowWearing.lastOrNull()?.filter { it.second == WearableType.TATTOO.code }?.map { it.first } ==
                        listOf(tat1.id, tat3.id, tat2.id)
                }
                assertEquals(
                    listOf(tat1.id, tat3.id, tat2.id),
                    sim.nowWearing.last().filter { it.second == WearableType.TATTOO.code }.map { it.first },
                )

                // Remove middle layer tat3 while leaving tat1 and tat2 stacked in order.
                assertTrue(session.takeOffWearableItem(tat3.id))
                val afterRemove = session.wornWearables.value[WearableType.TATTOO].orEmpty()
                assertEquals(listOf(tat1.id, tat2.id), afterRemove.map { it.itemId })

                // Save outfit includes all remaining stacked layers.
                sim.linkedItems.clear()
                val savedFolderId = session.saveCurrentOutfitAs("Layered Glow")
                assertTrue(savedFolderId != null)
                waitUntil { sim.linkedItems.any { it.first == savedFolderId && it.second == tat2.id } }
                val savedLinks = sim.linkedItems.filter { it.first == savedFolderId }.map { it.second }
                assertTrue(tat1.id in savedLinks)
                assertTrue(tat2.id in savedLinks)
                assertTrue(physics2.id in savedLinks)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun incomingAgentWearablesUpdatePreservesMultiLayerOrderAndRlvaRespectsLayerRemove() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()

        LayerFakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noopHttp(), scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId))
                val a1 = UUID.randomUUID()
                val a2 = UUID.randomUUID()
                setInventoryItems(
                    session,
                    mapOf(
                        rootId to listOf(
                            InventoryItem(a1, rootId, "Alpha Upper Hide", 5, 18, "", UUID.randomUUID(), flags = WearableType.ALPHA.code),
                            InventoryItem(a2, rootId, "Alpha Feet Hide", 5, 18, "", UUID.randomUUID(), flags = WearableType.ALPHA.code),
                        ),
                    ),
                )

                sim.inject(
                    Messages.agentWearablesUpdate(
                        agentId = sim.agent,
                        sessionId = UUID.randomUUID(),
                        serialNum = 12L,
                        wearables = listOf(
                            WornWearable(WearableType.ALPHA, a1, UUID.randomUUID()),
                            WornWearable(WearableType.ALPHA, a2, UUID.randomUUID()),
                        ),
                    ),
                )

                waitUntil { session.wornWearables.value[WearableType.ALPHA]?.size == 2 }
                val alphas = session.wornWearables.value[WearableType.ALPHA].orEmpty()
                assertEquals(listOf(a1, a2), alphas.map { it.itemId })
                assertEquals(listOf("Alpha Upper Hide", "Alpha Feet Hide"), alphas.map { it.name })

                // RLVa @remoutfit:alpha=n blocks removing a single alpha layer.
                session.rlva.enabled = true
                val _ = session.rlva.processCommand(UUID.randomUUID(), "Relay", "@remoutfit:alpha=n")
                assertFalse(session.takeOffWearableItem(a1))
                assertEquals(2, session.wornWearables.value[WearableType.ALPHA]?.size)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }
}
