package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.WearableCategory
import app.linkpoint.core.model.WearableLayerOrder
import app.linkpoint.core.model.WearableLayerOrderCodec
import app.linkpoint.core.model.WearableLayerOrderPlanner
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
import java.util.concurrent.atomic.AtomicInteger

class MultiLayerBomWearablesTest {

    private class LayerFakeSim : AutoCloseable {
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 200 }
        val agent: UUID = UUID.randomUUID()
        val nowWearing = CopyOnWriteArrayList<List<Pair<UUID, Int>>>()
        val linkedItems = CopyOnWriteArrayList<Triple<UUID, UUID, Int>>() // folderId, targetId, assetType
        val linkedItemDescriptions = CopyOnWriteArrayList<Triple<UUID, UUID, String>>() // folderId, targetId, description
        val updatedItems = CopyOnWriteArrayList<Pair<UUID, String>>() // itemId, description
        val createdFolders = CopyOnWriteArrayList<Pair<UUID, String>>() // folderId, name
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
                        activitySignal.signal()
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
                        activitySignal.signal()
                    }

                    Msg.LinkInventoryItem -> {
                        val r = WireReader(p.body)
                        val _ = r.uuid()
                        val _ = r.uuid()
                        val callbackId = r.u32() // CallbackID
                        val folderId = r.uuid()
                        val transactionId = r.uuid() // TransactionID
                        val oldItemId = r.uuid()
                        val assetType = r.u8()
                        val invType = r.u8()
                        val name = r.str1()
                        val description = r.str1()
                        val _ = linkedItems.add(Triple(folderId, oldItemId, assetType))
                        val _ = linkedItemDescriptions.add(Triple(folderId, oldItemId, description))
                        send(
                            Outgoing(
                                Msg.UpdateCreateInventoryItem,
                                WireWriter()
                                    .uuid(agent)
                                    .bool(true)
                                    .uuid(transactionId)
                                    .u8(1)
                                    .uuid(UUID.randomUUID())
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
                        activitySignal.signal()
                    }

                    Msg.UpdateInventoryItem -> {
                        val r = WireReader(p.body)
                        val _ = r.uuid() // AgentID
                        val _ = r.uuid() // SessionID
                        val _ = r.uuid() // TransactionID
                        val count = r.u8()
                        repeat(count) {
                            val itemId = r.uuid()
                            val _ = r.uuid() // FolderID
                            val _ = r.u32() // CallbackID
                            val _ = r.uuid() // CreatorID
                            val _ = r.uuid() // OwnerID
                            val _ = r.uuid() // GroupID
                            val _ = r.u32() // BaseMask
                            val _ = r.u32() // OwnerMask
                            val _ = r.u32() // GroupMask
                            val _ = r.u32() // EveryoneMask
                            val _ = r.u32() // NextOwnerMask
                            val _ = r.u8() // GroupOwned
                            val _ = r.uuid() // TransactionID
                            val _ = r.u8() // Type
                            val _ = r.u8() // InvType
                            val _ = r.u32() // Flags
                            val _ = r.u8() // SaleType
                            val _ = r.s32() // SalePrice
                            val _ = r.str1() // Name
                            val description = r.str1() // Description
                            val _ = r.s32() // CreationDate
                            val _ = r.u32() // CRC
                            val _ = updatedItems.add(itemId to description)
                        }
                        activitySignal.signal()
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

        @Synchronized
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
        val _ = session.wornWearables.awaitState(timeoutMs = 2_000L, what = "initial worn wearables") {
            it.isNotEmpty()
        }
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
                sim.activitySignal.awaitCondition(timeoutMs = 2_000L, what = "reordered AgentIsNowWearing packet") {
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
                sim.activitySignal.awaitCondition(timeoutMs = 2_000L, what = "saved outfit LinkInventoryItem packets") {
                    sim.linkedItems.any { it.first == savedFolderId && it.second == tat2.id }
                }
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

                val _ = session.wornWearables.awaitState(timeoutMs = 2_000L, what = "two ALPHA wearable layers") {
                    it[WearableType.ALPHA]?.size == 2
                }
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

    @Test
    fun wearableLayerOrderCodecFormatsAndParsesStackableSlotsOnly() {
        assertEquals("@400", WearableLayerOrderCodec.format(WearableType.SHIRT, 0))
        assertEquals("@401", WearableLayerOrderCodec.format(WearableType.SHIRT, 1))
        assertEquals("@1400", WearableLayerOrderCodec.format(WearableType.TATTOO, 0))
        assertEquals("@1412", WearableLayerOrderCodec.format(WearableType.TATTOO, 12))
        assertEquals("@1600", WearableLayerOrderCodec.format(WearableType.UNIVERSAL, 0))

        // Body parts and Physics are single-layer slots and must not receive ordering prefixes.
        assertEquals(null, WearableLayerOrderCodec.format(WearableType.SHAPE, 0))
        assertEquals(null, WearableLayerOrderCodec.format(WearableType.SKIN, 0))
        assertEquals(null, WearableLayerOrderCodec.format(WearableType.HAIR, 0))
        assertEquals(null, WearableLayerOrderCodec.format(WearableType.EYES, 0))
        assertEquals(null, WearableLayerOrderCodec.format(WearableType.PHYSICS, 0))
        assertEquals(null, WearableLayerOrderCodec.format(WearableType.TATTOO, -1))
        assertEquals(null, WearableLayerOrderCodec.format(WearableType.TATTOO, 100))

        assertEquals(WearableLayerOrder(WearableType.SHIRT, 0), WearableLayerOrderCodec.parse("@400"))
        assertEquals(WearableLayerOrder(WearableType.SHIRT, 1), WearableLayerOrderCodec.parse("@0401"))
        assertEquals(WearableLayerOrder(WearableType.TATTOO, 2), WearableLayerOrderCodec.parse(" @1402 "))
        assertEquals(null, WearableLayerOrderCodec.parse(""))
        assertEquals(null, WearableLayerOrderCodec.parse("Normal description"))
        assertEquals(null, WearableLayerOrderCodec.parse("@alice"))
        assertEquals(null, WearableLayerOrderCodec.parse("@14"))
        assertEquals(null, WearableLayerOrderCodec.parse("@9900"))

        assertEquals(2, WearableLayerOrderCodec.parseForSlot("@1402", WearableType.TATTOO))
        assertEquals(null, WearableLayerOrderCodec.parseForSlot("@1402", WearableType.SHIRT))
        assertEquals(null, WearableLayerOrderCodec.parseForSlot("@000", WearableType.SHAPE))
    }

    @Test
    fun moveWearableLayerPatchesOnlyChangedCofLinksAndTriggersSsaBakeWithIncrementedCofVersion() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()

        val tat1 = InventoryItem(UUID.randomUUID(), rootId, "Blush BOM", 5, 18, "", UUID.randomUUID(), flags = WearableType.TATTOO.code)
        val tat2 = InventoryItem(UUID.randomUUID(), rootId, "Eyeliner BOM", 5, 18, "", UUID.randomUUID(), flags = WearableType.TATTOO.code)
        val tat3 = InventoryItem(UUID.randomUUID(), rootId, "Freckles BOM", 5, 18, "", UUID.randomUUID(), flags = WearableType.TATTOO.code)

        val tat1LinkId = UUID.randomUUID()
        val tat2LinkId = UUID.randomUUID()
        val tat3LinkId = UUID.randomUUID()

        val patchCalls = CopyOnWriteArrayList<Pair<String, String>>() // itemId, desc
        val deleteCalls = CopyOnWriteArrayList<String>()
        val ssaVersions = CopyOnWriteArrayList<Int>()
        val httpSignal = TestSignal()
        var currentCofVersion = 5

        LayerFakeSim().use { sim ->
            val http = object : Http {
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
                ): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

                override suspend fun request(
                    method: String,
                    url: String,
                    body: ByteArray?,
                    contentType: String?,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = when {
                    url == "http://sim.test/seed" -> {
                        val caps = mapOf(
                            "InventoryAPIv3" to "http://sim.test/ais",
                            "UpdateAvatarAppearance" to "http://sim.test/ssa",
                        )
                        HttpResponse(200, Llsd.toXml(caps).toByteArray(Charsets.UTF_8))
                    }

                    method == "PATCH" && url.startsWith("http://sim.test/ais/item/") -> {
                        val itemId = url.substringAfterLast('/')
                        val parsed = Llsd.parseXml(body ?: ByteArray(0)) as? Map<*, *>
                        val desc = parsed?.get("desc")?.toString().orEmpty()
                        val _ = patchCalls.add(itemId to desc)
                        currentCofVersion += 1
                        val respBody = Llsd.toXml(
                            mapOf(
                                "item_id" to itemId,
                                "_categories_versions" to mapOf(cofId.toString() to currentCofVersion),
                            ),
                        ).toByteArray(Charsets.UTF_8)
                        httpSignal.signal()
                        HttpResponse(200, respBody)
                    }

                    method == "DELETE" && url.startsWith("http://sim.test/ais/item/") -> {
                        val itemId = url.substringAfterLast('/')
                        val _ = deleteCalls.add(itemId)
                        currentCofVersion += 1
                        val respBody = Llsd.toXml(
                            mapOf("_categories_versions" to mapOf(cofId.toString() to currentCofVersion)),
                        ).toByteArray(Charsets.UTF_8)
                        httpSignal.signal()
                        HttpResponse(200, respBody)
                    }

                    method == "POST" && url == "http://sim.test/ssa" -> {
                        val parsed = Llsd.parseXml(body ?: ByteArray(0)) as? Map<*, *>
                        val ver = (parsed?.get("cof_version") as? Number)?.toInt() ?: -1
                        val _ = ssaVersions.add(ver)
                        httpSignal.signal()
                        HttpResponse(
                            200,
                            Llsd.toXml(mapOf("success" to true, "cof_version" to ver)).toByteArray(Charsets.UTF_8),
                        )
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(
                http = http,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                appearanceBakeDebounceMs = 10L,
            )
            try {
                val login = loginResult(sim, rootId, cofId, myOutfitsId).copy(
                    seedCapability = "http://sim.test/seed",
                    inventorySkeleton = listOf(
                        InventoryFolder(rootId, null, "My Inventory", 8, 1),
                        InventoryFolder(cofId, rootId, "Current Outfit", ViewerSession.FT_CURRENT_OUTFIT, currentCofVersion),
                        InventoryFolder(myOutfitsId, rootId, "My Outfits", 48, 1),
                    ),
                )
                session.connect(login)
                val _ = session.capabilities.awaitState(what = "SSA & AISv3 caps") {
                    it["InventoryAPIv3"] != null && it["UpdateAvatarAppearance"] != null
                }
                setInventoryItems(
                    session,
                    mapOf(
                        rootId to listOf(tat1, tat2, tat3),
                        cofId to listOf(
                            InventoryItem(tat1LinkId, cofId, tat1.name, ViewerSession.AT_LINK, 18, "@1400", tat1.id, flags = tat1.flags),
                            InventoryItem(tat2LinkId, cofId, tat2.name, ViewerSession.AT_LINK, 18, "@1401", tat2.id, flags = tat2.flags),
                            InventoryItem(tat3LinkId, cofId, tat3.name, ViewerSession.AT_LINK, 18, "@1402", tat3.id, flags = tat3.flags),
                        ),
                    ),
                )
                syncInitialWearables(
                    sim,
                    session,
                    wearables = listOf(
                        WornWearable(WearableType.SHAPE, UUID.randomUUID(), UUID.randomUUID(), "Starter Shape"),
                        WornWearable(WearableType.TATTOO, tat1.id, tat1.assetId!!, tat1.name),
                        WornWearable(WearableType.TATTOO, tat2.id, tat2.assetId!!, tat2.name),
                        WornWearable(WearableType.TATTOO, tat3.id, tat3.assetId!!, tat3.name),
                    ),
                )

                // Move tat3 down from index 2 to index 1 -> [tat1, tat3, tat2].
                assertTrue(session.moveWearableLayer(tat3.id, -1))
                httpSignal.awaitCondition(what = "SSA bake with incremented cof_version after reorder") {
                    ssaVersions.contains(7)
                }

                // Only tat3LinkId and tat2LinkId should have been PATCHed; tat1LinkId remained @1400.
                assertEquals(
                    listOf(tat3LinkId.toString() to "@1401", tat2LinkId.toString() to "@1402"),
                    patchCalls.toList(),
                )
                assertTrue("Reorder must not delete or recreate existing COF links", deleteCalls.isEmpty())
                val cofAfterReorder = session.inventory.value.items[cofId].orEmpty().associateBy { it.id }
                assertEquals("@1400", cofAfterReorder[tat1LinkId]?.description)
                assertEquals("@1401", cofAfterReorder[tat3LinkId]?.description)
                assertEquals("@1402", cofAfterReorder[tat2LinkId]?.description)
                assertEquals(7, session.inventory.value.folders[cofId]?.version)

                // Removing middle layer tat3 deletes tat3LinkId and compacts tat2LinkId from @1402 -> @1401.
                patchCalls.clear()
                assertTrue(session.takeOffWearableItem(tat3.id))
                httpSignal.awaitCondition(what = "SSA bake after removing middle layer and compacting") {
                    ssaVersions.contains(9)
                }
                assertEquals(listOf(tat3LinkId.toString()), deleteCalls.toList())
                assertEquals(listOf(tat2LinkId.toString() to "@1401"), patchCalls.toList())
                val cofAfterRemove = session.inventory.value.items[cofId].orEmpty().associateBy { it.id }
                assertEquals("@1400", cofAfterRemove[tat1LinkId]?.description)
                assertEquals("@1401", cofAfterRemove[tat2LinkId]?.description)
                assertFalse(tat3LinkId in cofAfterRemove)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun moveWearableLayerFallsBackToUdpUpdateInventoryItemWhenAisUnavailable() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()

        val tat1 = InventoryItem(UUID.randomUUID(), rootId, "Blush BOM", 5, 18, "", UUID.randomUUID(), flags = WearableType.TATTOO.code)
        val tat2 = InventoryItem(UUID.randomUUID(), rootId, "Eyeliner BOM", 5, 18, "", UUID.randomUUID(), flags = WearableType.TATTOO.code)
        val tat1LinkId = UUID.randomUUID()
        val tat2LinkId = UUID.randomUUID()

        LayerFakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(noopHttp(), scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId))
                setInventoryItems(
                    session,
                    mapOf(
                        rootId to listOf(tat1, tat2),
                        cofId to listOf(
                            InventoryItem(tat1LinkId, cofId, tat1.name, ViewerSession.AT_LINK, 18, "@1400", tat1.id, flags = tat1.flags),
                            InventoryItem(tat2LinkId, cofId, tat2.name, ViewerSession.AT_LINK, 18, "@1401", tat2.id, flags = tat2.flags),
                        ),
                    ),
                )
                syncInitialWearables(
                    sim,
                    session,
                    wearables = listOf(
                        WornWearable(WearableType.SHAPE, UUID.randomUUID(), UUID.randomUUID(), "Starter Shape"),
                        WornWearable(WearableType.TATTOO, tat1.id, tat1.assetId!!, tat1.name),
                        WornWearable(WearableType.TATTOO, tat2.id, tat2.assetId!!, tat2.name),
                    ),
                )

                assertTrue(session.moveWearableLayer(tat2.id, -1))
                sim.activitySignal.awaitCondition(what = "UDP UpdateInventoryItem for both reordered links") {
                    sim.updatedItems.size >= 2
                }
                assertEquals(
                    listOf(tat2LinkId to "@1400", tat1LinkId to "@1401"),
                    sim.updatedItems.toList(),
                )
                assertEquals(
                    listOf(tat2.id, tat1.id),
                    sim.nowWearing.last().filter { it.second == WearableType.TATTOO.code }.map { it.first },
                )
                // UDP folder mutation incremented COF version from 1 -> 3.
                assertEquals(3, session.inventory.value.folders[cofId]?.version)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun saveCurrentOutfitAndWearOutfitFolderRoundTripPreservesStackedLayerOrder() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val myOutfitsId = UUID.randomUUID()

        val shape = InventoryItem(UUID.randomUUID(), rootId, "Base Shape", 13, 18, "Original shape", UUID.randomUUID(), flags = WearableType.SHAPE.code)
        val tat1 = InventoryItem(UUID.randomUUID(), rootId, "Blush BOM", 5, 18, "", UUID.randomUUID(), flags = WearableType.TATTOO.code)
        val tat2 = InventoryItem(UUID.randomUUID(), rootId, "Eyeliner BOM", 5, 18, "", UUID.randomUUID(), flags = WearableType.TATTOO.code)
        val tat3 = InventoryItem(UUID.randomUUID(), rootId, "Freckles BOM", 5, 18, "", UUID.randomUUID(), flags = WearableType.TATTOO.code)

        val savedFolderId = UUID.randomUUID()
        val savedLinkDescriptions = CopyOnWriteArrayList<Pair<String, String>>() // linked_id -> desc

        LayerFakeSim().use { sim ->
            val http = object : Http {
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
                ): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

                override suspend fun request(
                    method: String,
                    url: String,
                    body: ByteArray?,
                    contentType: String?,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = when {
                    url == "http://sim.test/seed" -> {
                        val caps = mapOf("InventoryAPIv3" to "http://sim.test/ais")
                        HttpResponse(200, Llsd.toXml(caps).toByteArray(Charsets.UTF_8))
                    }

                    method == "POST" && url.startsWith("http://sim.test/ais/category/$myOutfitsId?tid=") -> {
                        HttpResponse(
                            200,
                            Llsd.toXml(
                                mapOf(
                                    "_embedded" to mapOf(
                                        "categories" to listOf(mapOf("category_id" to savedFolderId)),
                                    ),
                                ),
                            ).toByteArray(Charsets.UTF_8),
                        )
                    }

                    method == "POST" && url.startsWith("http://sim.test/ais/category/") -> {
                        val folderIdStr = url.substringAfter("category/").substringBefore('?')
                        val parsed = Llsd.parseXml(body ?: ByteArray(0)) as? Map<*, *>
                        val links = (parsed?.get("links") as? List<*>).orEmpty()
                        val createdItems = links.map { rawLink ->
                            val linkMap = rawLink as? Map<*, *>
                            val linkedId = linkMap?.get("linked_id")?.toString().orEmpty()
                            val desc = linkMap?.get("desc")?.toString().orEmpty()
                            if (folderIdStr == savedFolderId.toString()) {
                                val _ = savedLinkDescriptions.add(linkedId to desc)
                            }
                            mapOf("item_id" to UUID.randomUUID())
                        }
                        HttpResponse(
                            200,
                            Llsd.toXml(mapOf("_embedded" to mapOf("links" to createdItems))).toByteArray(Charsets.UTF_8),
                        )
                    }

                    method == "PATCH" && url.startsWith("http://sim.test/ais/item/") -> {
                        val itemId = url.substringAfterLast('/')
                        HttpResponse(200, Llsd.toXml(mapOf("item_id" to itemId)).toByteArray(Charsets.UTF_8))
                    }

                    method == "DELETE" && url.startsWith("http://sim.test/ais/item/") -> {
                        HttpResponse(200, ByteArray(0))
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId).copy(seedCapability = "http://sim.test/seed"))
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] != null }
                setInventoryItems(session, mapOf(rootId to listOf(shape, tat1, tat2, tat3), cofId to emptyList()))
                syncInitialWearables(
                    sim,
                    session,
                    wearables = listOf(
                        WornWearable(WearableType.SHAPE, shape.id, shape.assetId!!, shape.name),
                        WornWearable(WearableType.TATTOO, tat1.id, tat1.assetId!!, tat1.name),
                        WornWearable(WearableType.TATTOO, tat3.id, tat3.assetId!!, tat3.name),
                        WornWearable(WearableType.TATTOO, tat2.id, tat2.assetId!!, tat2.name),
                    ),
                )

                val createdFolderId = session.saveCurrentOutfitAs("Ordered Makeup")
                assertEquals(savedFolderId, createdFolderId)
                val savedByTarget = savedLinkDescriptions.toMap()
                assertEquals("@1400", savedByTarget[tat1.id.toString()])
                assertEquals("@1401", savedByTarget[tat3.id.toString()])
                assertEquals("@1402", savedByTarget[tat2.id.toString()])
                assertEquals("Original shape", savedByTarget[shape.id.toString()])

                // Simulate wearing the saved outfit when the server returns folder links in shuffled order.
                setInventoryItems(
                    session,
                    mapOf(
                        rootId to listOf(shape, tat1, tat2, tat3),
                        cofId to emptyList(),
                        savedFolderId to listOf(
                            InventoryItem(UUID.randomUUID(), savedFolderId, tat2.name, ViewerSession.AT_LINK, 18, "@1402", tat2.id, flags = tat2.flags),
                            InventoryItem(UUID.randomUUID(), savedFolderId, tat3.name, ViewerSession.AT_LINK, 18, "@1401", tat3.id, flags = tat3.flags),
                            InventoryItem(UUID.randomUUID(), savedFolderId, tat1.name, ViewerSession.AT_LINK, 18, "@1400", tat1.id, flags = tat1.flags),
                            InventoryItem(UUID.randomUUID(), savedFolderId, shape.name, ViewerSession.AT_LINK, 18, "Original shape", shape.id, flags = shape.flags),
                        ),
                    ),
                )
                assertTrue(session.wearOutfitFolder(savedFolderId, replace = true))
                assertEquals(
                    listOf(tat1.id, tat3.id, tat2.id),
                    session.wornWearables.value[WearableType.TATTOO].orEmpty().map { it.itemId },
                )
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    private fun wearableItem(
        parentId: UUID,
        name: String,
        slot: WearableType,
    ): InventoryItem = InventoryItem(
        id = UUID.randomUUID(),
        parentId = parentId,
        name = name,
        assetType = if (slot.isBodyPart) 13 else 5,
        invType = 18,
        description = "",
        assetId = UUID.randomUUID(),
        flags = slot.code,
    )

    @Test
    fun wearableLayerOrderPlannerPlansReplacesAndReconcilesConsistently() {
        val shape = WornWearable(WearableType.SHAPE, UUID.randomUUID(), UUID.randomUUID(), "Shape")
        val physics = WornWearable(WearableType.PHYSICS, UUID.randomUUID(), UUID.randomUUID(), "Physics")
        val tat0 = WornWearable(WearableType.TATTOO, UUID.randomUUID(), UUID.randomUUID(), "Tat 0")
        val tat1 = WornWearable(WearableType.TATTOO, UUID.randomUUID(), UUID.randomUUID(), "Tat 1")
        val tat2 = WornWearable(WearableType.TATTOO, UUID.randomUUID(), UUID.randomUUID(), "Tat 2")
        val tat1Copy = WornWearable(WearableType.TATTOO, UUID.randomUUID(), UUID.randomUUID(), "Tat 1 Copy")

        val initial = mapOf(
            WearableType.SHAPE to listOf(shape),
            WearableType.PHYSICS to listOf(physics),
            WearableType.TATTOO to listOf(tat0, tat1, tat2),
        )
        val plan = WearableLayerOrderPlanner.plan(initial)
        assertEquals(
            mapOf(
                tat0.itemId to "@1400",
                tat1.itemId to "@1401",
                tat2.itemId to "@1402",
            ),
            plan.descriptionsByTargetId,
        )
        assertEquals(listOf(tat0.itemId, tat1.itemId, tat2.itemId), plan.orderedTargetIdsBySlot[WearableType.TATTOO])
        assertFalse(WearableType.SHAPE in plan.orderedTargetIdsBySlot)
        assertFalse(WearableType.PHYSICS in plan.orderedTargetIdsBySlot)

        // Non-stackable descriptions are preserved unchanged.
        assertEquals(
            "My shape desc",
            WearableLayerOrderPlanner.resolveLinkDescription(
                slot = WearableType.SHAPE,
                targetId = shape.itemId,
                desiredDescriptions = plan.descriptionsByTargetId,
                cofLinkDescription = "@000",
                fallbackDescription = "My shape desc",
            ),
        )
        assertEquals(
            "My physics desc",
            WearableLayerOrderPlanner.resolveLinkDescription(
                slot = WearableType.PHYSICS,
                targetId = physics.itemId,
                desiredDescriptions = plan.descriptionsByTargetId,
                cofLinkDescription = "@1500",
                fallbackDescription = "My physics desc",
            ),
        )
        // Stackable fallback uses valid COF token when not in desiredDescriptions.
        val extraTatId = UUID.randomUUID()
        assertEquals(
            "@1405",
            WearableLayerOrderPlanner.resolveLinkDescription(
                slot = WearableType.TATTOO,
                targetId = extraTatId,
                desiredDescriptions = plan.descriptionsByTargetId,
                cofLinkDescription = "@1405",
                fallbackDescription = "Fallback",
            ),
        )

        // Replacing middle layer keeps its index 1.
        val replaced = WearableLayerOrderPlanner.planReplacement(
            currentWearables = initial,
            slot = WearableType.TATTOO,
            newWorn = tat1Copy,
            replacedItemId = tat1.itemId,
        )
        assertEquals(listOf(tat0.itemId, tat1Copy.itemId, tat2.itemId), replaced[WearableType.TATTOO]?.map { it.itemId })

        // Reconciling reversed wearables against COF tokens restores COF order.
        val cofFolderId = UUID.randomUUID()
        val cofItems = listOf(
            InventoryItem(UUID.randomUUID(), cofFolderId, tat0.name, ViewerSession.AT_LINK, 18, "@1400", tat0.itemId),
            InventoryItem(UUID.randomUUID(), cofFolderId, tat1.name, ViewerSession.AT_LINK, 18, "@1401", tat1.itemId),
            InventoryItem(UUID.randomUUID(), cofFolderId, tat2.name, ViewerSession.AT_LINK, 18, "@1402", tat2.itemId),
        )
        val reversed = mapOf(WearableType.TATTOO to listOf(tat2, tat1, tat0))
        val reconciled = WearableLayerOrderPlanner.reconcileWithCof(reversed, cofItems) { it.assetId ?: it.id }
        assertEquals(listOf(tat0.itemId, tat1.itemId, tat2.itemId), reconciled[WearableType.TATTOO]?.map { it.itemId })
    }

    @Test
    fun agentWearablesUpdateInReverseOrderReconcilesWhenCofLoads(): Unit = runBlocking {
        LayerFakeSim().use { sim ->
            val rootId = UUID.randomUUID()
            val cofId = UUID.randomUUID()
            val myOutfitsId = UUID.randomUUID()
            val tat1 = wearableItem(rootId, "Tat 1", WearableType.TATTOO)
            val tat2 = wearableItem(rootId, "Tat 2", WearableType.TATTOO)
            val tat3 = wearableItem(rootId, "Tat 3", WearableType.TATTOO)
            val cofLinks = listOf(
                mapOf(
                    "item_id" to UUID.randomUUID(),
                    "parent_id" to cofId,
                    "name" to tat1.name,
                    "type" to ViewerSession.AT_LINK,
                    "inv_type" to 18,
                    "asset_id" to tat1.id,
                    "flags" to tat1.flags,
                    "desc" to "@1400",
                ),
                mapOf(
                    "item_id" to UUID.randomUUID(),
                    "parent_id" to cofId,
                    "name" to tat2.name,
                    "type" to ViewerSession.AT_LINK,
                    "inv_type" to 18,
                    "asset_id" to tat2.id,
                    "flags" to tat2.flags,
                    "desc" to "@1401",
                ),
                mapOf(
                    "item_id" to UUID.randomUUID(),
                    "parent_id" to cofId,
                    "name" to tat3.name,
                    "type" to ViewerSession.AT_LINK,
                    "inv_type" to 18,
                    "asset_id" to tat3.id,
                    "flags" to tat3.flags,
                    "desc" to "@1402",
                ),
            )
            val http = object : Http {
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
                ): HttpResponse = when (url) {
                    "http://sim.test/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("FetchInventoryDescendents2" to "http://sim.test/fetch")).toByteArray(Charsets.UTF_8),
                    )

                    "http://sim.test/fetch" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "folders" to listOf(
                                    mapOf(
                                        "folder_id" to cofId,
                                        "version" to 3,
                                        "descendents" to cofLinks.size,
                                        "categories" to emptyList<Any>(),
                                        "items" to cofLinks,
                                    ),
                                ),
                            ),
                        ).toByteArray(Charsets.UTF_8),
                    )

                    else -> HttpResponse(404, ByteArray(0))
                }
            }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId).copy(seedCapability = "http://sim.test/seed"))
                val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] != null }

                // Receive AgentWearablesUpdate in reverse wire order before COF is loaded.
                syncInitialWearables(
                    sim,
                    session,
                    wearables = listOf(
                        WornWearable(WearableType.TATTOO, tat3.id, tat3.assetId!!, tat3.name),
                        WornWearable(WearableType.TATTOO, tat2.id, tat2.assetId!!, tat2.name),
                        WornWearable(WearableType.TATTOO, tat1.id, tat1.assetId!!, tat1.name),
                    ),
                )
                assertEquals(
                    listOf(tat3.id, tat2.id, tat1.id),
                    session.wornWearables.value[WearableType.TATTOO].orEmpty().map { it.itemId },
                )

                // Loading COF re-sorts _wornWearables to match COF @1400/@1401/@1402 tokens.
                session.fetchInventoryFolders(listOf(cofId))
                assertEquals(
                    listOf(tat1.id, tat2.id, tat3.id),
                    session.wornWearables.value[WearableType.TATTOO].orEmpty().map { it.itemId },
                )

                // Subsequent reverse-order AgentWearablesUpdate (e.g. region crossing) sorts immediately while COF is loaded.
                val w = WireWriter().uuid(sim.agent).uuid(UUID.randomUUID()).u32(2L).u8(3)
                for (t in listOf(tat3, tat2, tat1)) {
                    w.uuid(t.id).uuid(t.assetId!!).u8(WearableType.TATTOO.code)
                }
                sim.inject(Outgoing(Msg.AgentWearablesUpdate, w.toByteArray(), true))
                val _ = session.wornWearables.awaitState(what = "reconciled after second AgentWearablesUpdate") {
                    it[WearableType.TATTOO]?.map { entry -> entry.itemId } == listOf(tat1.id, tat2.id, tat3.id)
                }
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun staleCofFetchDoesNotOverwriteInFlightMoveWearableLayer(): Unit = runBlocking {
        LayerFakeSim().use { sim ->
            val rootId = UUID.randomUUID()
            val cofId = UUID.randomUUID()
            val myOutfitsId = UUID.randomUUID()
            val tat1 = wearableItem(rootId, "Tat 1", WearableType.TATTOO)
            val tat2 = wearableItem(rootId, "Tat 2", WearableType.TATTOO)
            val tat3 = wearableItem(rootId, "Tat 3", WearableType.TATTOO)
            val link1Id = UUID.randomUUID()
            val link2Id = UUID.randomUUID()
            val link3Id = UUID.randomUUID()

            val patchStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
            val releasePatch = kotlinx.coroutines.CompletableDeferred<Unit>()
            val staleCofLinks = listOf(
                mapOf(
                    "item_id" to link1Id,
                    "parent_id" to cofId,
                    "name" to tat1.name,
                    "type" to ViewerSession.AT_LINK,
                    "inv_type" to 18,
                    "asset_id" to tat1.id,
                    "flags" to tat1.flags,
                    "desc" to "@1400",
                ),
                mapOf(
                    "item_id" to link2Id,
                    "parent_id" to cofId,
                    "name" to tat2.name,
                    "type" to ViewerSession.AT_LINK,
                    "inv_type" to 18,
                    "asset_id" to tat2.id,
                    "flags" to tat2.flags,
                    "desc" to "@1401",
                ),
                mapOf(
                    "item_id" to link3Id,
                    "parent_id" to cofId,
                    "name" to tat3.name,
                    "type" to ViewerSession.AT_LINK,
                    "inv_type" to 18,
                    "asset_id" to tat3.id,
                    "flags" to tat3.flags,
                    "desc" to "@1402",
                ),
            )
            val http = object : Http {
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
                ): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

                override suspend fun request(
                    method: String,
                    url: String,
                    body: ByteArray?,
                    contentType: String?,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = when {
                    method == "POST" && url == "http://sim.test/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "InventoryAPIv3" to "http://sim.test/ais",
                                "FetchInventoryDescendents2" to "http://sim.test/fetch",
                            ),
                        ).toByteArray(Charsets.UTF_8),
                    )

                    method == "POST" && url == "http://sim.test/fetch" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "folders" to listOf(
                                    mapOf(
                                        "folder_id" to cofId,
                                        "version" to 4,
                                        "descendents" to staleCofLinks.size,
                                        "categories" to emptyList<Any>(),
                                        "items" to staleCofLinks,
                                    ),
                                ),
                            ),
                        ).toByteArray(Charsets.UTF_8),
                    )

                    method == "PATCH" && url.startsWith("http://sim.test/ais/item/") -> {
                        val _ = patchStarted.complete(Unit)
                        releasePatch.await()
                        val itemId = url.substringAfterLast('/')
                        HttpResponse(200, Llsd.toXml(mapOf("item_id" to itemId)).toByteArray(Charsets.UTF_8))
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId).copy(seedCapability = "http://sim.test/seed"))
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] != null }
                session.fetchInventoryFolders(listOf(cofId))
                syncInitialWearables(
                    sim,
                    session,
                    wearables = listOf(
                        WornWearable(WearableType.TATTOO, tat1.id, tat1.assetId!!, tat1.name),
                        WornWearable(WearableType.TATTOO, tat2.id, tat2.assetId!!, tat2.name),
                        WornWearable(WearableType.TATTOO, tat3.id, tat3.assetId!!, tat3.name),
                    ),
                )

                val moveRes = session.moveWearableLayerResult(tat3.id, -2)
                assertTrue("Expected move success, got $moveRes", moveRes.isSuccess)
                assertEquals(
                    listOf(tat3.id, tat1.id, tat2.id),
                    session.wornWearables.value[WearableType.TATTOO].orEmpty().map { it.itemId },
                )

                // Wait until the COF layer-order PATCH is in flight, then complete a stale COF fetch.
                patchStarted.await()
                session.fetchInventoryFolders(listOf(cofId))
                assertEquals(
                    "Stale COF fetch must not overwrite in-flight moveWearableLayerResult",
                    listOf(tat3.id, tat1.id, tat2.id),
                    session.wornWearables.value[WearableType.TATTOO].orEmpty().map { it.itemId },
                )
                val _ = releasePatch.complete(Unit)
            } finally {
                val _ = releasePatch.complete(Unit)
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun wearFolderOutfitItemsEquipsInSlotOrderAndWritesCofOrderTokens(): Unit = runBlocking {
        LayerFakeSim().use { sim ->
            val rootId = UUID.randomUUID()
            val cofId = UUID.randomUUID()
            val myOutfitsId = UUID.randomUUID()
            val shoppingFolderId = UUID.randomUUID()
            val shape = wearableItem(rootId, "Base Shape", WearableType.SHAPE)
            val tat1 = wearableItem(rootId, "Tat Base", WearableType.TATTOO)
            val tat2 = wearableItem(rootId, "Tat Mid", WearableType.TATTOO)
            val tat3 = wearableItem(rootId, "Tat Top", WearableType.TATTOO)
            val createdCofLinkDescriptions = CopyOnWriteArrayList<Pair<String, String>>()

            val http = object : Http {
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
                ): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

                override suspend fun request(
                    method: String,
                    url: String,
                    body: ByteArray?,
                    contentType: String?,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = when {
                    method == "POST" && url == "http://sim.test/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("InventoryAPIv3" to "http://sim.test/ais")).toByteArray(Charsets.UTF_8),
                    )

                    method == "POST" && url.startsWith("http://sim.test/ais/category/$cofId") -> {
                        val parsed = Llsd.parseXml(body ?: ByteArray(0)) as? Map<*, *>
                        val links = (parsed?.get("links") as? List<*>).orEmpty()
                        val created = links.map { rawLink ->
                            val linkMap = rawLink as? Map<*, *>
                            val linkedId = linkMap?.get("linked_id")?.toString().orEmpty()
                            val desc = linkMap?.get("desc")?.toString().orEmpty()
                            val _ = createdCofLinkDescriptions.add(linkedId to desc)
                            mapOf("item_id" to UUID.randomUUID())
                        }
                        HttpResponse(
                            200,
                            Llsd.toXml(mapOf("_embedded" to mapOf("links" to created))).toByteArray(Charsets.UTF_8),
                        )
                    }

                    method == "PATCH" && url.startsWith("http://sim.test/ais/item/") -> {
                        val itemId = url.substringAfterLast('/')
                        HttpResponse(200, Llsd.toXml(mapOf("item_id" to itemId)).toByteArray(Charsets.UTF_8))
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                val baseLogin = loginResult(sim, rootId, cofId, myOutfitsId)
                session.connect(
                    baseLogin.copy(
                        seedCapability = "http://sim.test/seed",
                        inventorySkeleton = baseLogin.inventorySkeleton + InventoryFolder(shoppingFolderId, rootId, "Tattoo Pack", -1, 1),
                    ),
                )
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] != null }
                syncInitialWearables(
                    sim,
                    session,
                    wearables = listOf(WornWearable(WearableType.SHAPE, shape.id, shape.assetId!!, shape.name)),
                )
                setInventoryItems(
                    session,
                    mapOf(
                        rootId to listOf(shape, tat1, tat2, tat3),
                        cofId to emptyList(),
                        shoppingFolderId to listOf(
                            InventoryItem(UUID.randomUUID(), shoppingFolderId, tat3.name, ViewerSession.AT_LINK, 18, "@1402", tat3.id, flags = tat3.flags),
                            InventoryItem(UUID.randomUUID(), shoppingFolderId, tat1.name, ViewerSession.AT_LINK, 18, "@1400", tat1.id, flags = tat1.flags),
                            InventoryItem(UUID.randomUUID(), shoppingFolderId, tat2.name, ViewerSession.AT_LINK, 18, "@1401", tat2.id, flags = tat2.flags),
                        ),
                    ),
                )

                val dispatched = session.wearFolderOutfitItems(shoppingFolderId)
                assertEquals(3, dispatched)
                assertEquals(
                    listOf(tat1.id, tat2.id, tat3.id),
                    session.wornWearables.value[WearableType.TATTOO].orEmpty().map { it.itemId },
                )

                val _ = session.inventory.awaitState(what = "COF links created for folder wear") { inv ->
                    inv.items[cofId].orEmpty().size == 3
                }
                val cofDescByTarget = createdCofLinkDescriptions.toMap()
                assertEquals("@1400", cofDescByTarget[tat1.id.toString()])
                assertEquals("@1401", cofDescByTarget[tat2.id.toString()])
                assertEquals("@1402", cofDescByTarget[tat3.id.toString()])
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun pendingLayerOrderMutationFinishingAfterLogoutResetDoesNotUnderflow(): Unit = runBlocking {
        LayerFakeSim().use { sim ->
            val rootId = UUID.randomUUID()
            val cofId = UUID.randomUUID()
            val myOutfitsId = UUID.randomUUID()
            val tat1 = wearableItem(rootId, "Tat 1", WearableType.TATTOO)
            val tat2 = wearableItem(rootId, "Tat 2", WearableType.TATTOO)
            val tat3 = wearableItem(rootId, "Tat 3", WearableType.TATTOO)
            val cofLink1 = InventoryItem(UUID.randomUUID(), cofId, tat1.name, ViewerSession.AT_LINK, 18, "@1400", tat1.id, flags = tat1.flags)
            val cofLink2 = InventoryItem(UUID.randomUUID(), cofId, tat2.name, ViewerSession.AT_LINK, 18, "@1401", tat2.id, flags = tat2.flags)
            val cofLink3 = InventoryItem(UUID.randomUUID(), cofId, tat3.name, ViewerSession.AT_LINK, 18, "@1402", tat3.id, flags = tat3.flags)
            val firstPatchStarted = CompletableDeferred<Unit>()
            val releaseFirstPatch = CompletableDeferred<Unit>()
            val secondPatchStarted = CompletableDeferred<Unit>()
            val releaseSecondPatch = CompletableDeferred<Unit>()
            val patchCount = AtomicInteger(0)

            val staleCofPayload = Llsd.toXml(
                mapOf(
                    "folders" to listOf(
                        mapOf(
                            "folder_id" to cofId,
                            "version" to 5,
                            "descendents" to 3,
                            "categories" to emptyList<Any>(),
                            "items" to listOf(
                                mapOf("item_id" to cofLink1.id, "parent_id" to cofId, "name" to tat1.name, "type" to ViewerSession.AT_LINK, "inv_type" to 18, "asset_id" to tat1.id, "flags" to tat1.flags, "desc" to "@1400"),
                                mapOf("item_id" to cofLink2.id, "parent_id" to cofId, "name" to tat2.name, "type" to ViewerSession.AT_LINK, "inv_type" to 18, "asset_id" to tat2.id, "flags" to tat2.flags, "desc" to "@1401"),
                                mapOf("item_id" to cofLink3.id, "parent_id" to cofId, "name" to tat3.name, "type" to ViewerSession.AT_LINK, "inv_type" to 18, "asset_id" to tat3.id, "flags" to tat3.flags, "desc" to "@1402"),
                            ),
                        ),
                    ),
                ),
            ).toByteArray(Charsets.UTF_8)

            val http = object : Http {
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
                ): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

                override suspend fun request(
                    method: String,
                    url: String,
                    body: ByteArray?,
                    contentType: String?,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = when {
                    method == "POST" && url == "http://sim.test/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "InventoryAPIv3" to "http://sim.test/ais",
                                "FetchInventoryDescendents2" to "http://sim.test/fetch",
                            ),
                        ).toByteArray(Charsets.UTF_8),
                    )

                    method == "POST" && url == "http://sim.test/fetch" -> HttpResponse(200, staleCofPayload)

                    method == "PATCH" && url.startsWith("http://sim.test/ais/item/") -> {
                        val n = patchCount.incrementAndGet()
                        if (n == 1) {
                            val _ = firstPatchStarted.complete(Unit)
                            try {
                                releaseFirstPatch.await()
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            }
                        } else if (n == 2) {
                            val _ = secondPatchStarted.complete(Unit)
                            releaseSecondPatch.await()
                        }
                        val itemId = url.substringAfterLast('/')
                        HttpResponse(200, Llsd.toXml(mapOf("item_id" to itemId)).toByteArray(Charsets.UTF_8))
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                // Session 1: start a layer reorder whose PATCH hangs across logout/resetSharedSessionState.
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId).copy(seedCapability = "http://sim.test/seed"))
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap") { it["InventoryAPIv3"] != null }
                setInventoryItems(session, mapOf(rootId to listOf(tat1, tat2, tat3), cofId to listOf(cofLink1, cofLink2, cofLink3)))
                syncInitialWearables(
                    sim,
                    session,
                    wearables = listOf(
                        WornWearable(WearableType.TATTOO, tat1.id, tat1.assetId!!, tat1.name),
                        WornWearable(WearableType.TATTOO, tat2.id, tat2.assetId!!, tat2.name),
                        WornWearable(WearableType.TATTOO, tat3.id, tat3.assetId!!, tat3.name),
                    ),
                )
                assertTrue(session.moveWearableLayerResult(tat3.id, -2).isSuccess)
                firstPatchStarted.await()
                session.logout()
                val _ = releaseFirstPatch.complete(Unit)

                // Session 2: reconnect and verify an in-flight reorder still blocks stale COF reconciliation
                // (would fail if the previous session's finally block had underflowed an AtomicInteger to -1).
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId).copy(seedCapability = "http://sim.test/seed"))
                val _ = session.capabilities.awaitState(what = "InventoryAPIv3 cap (reconnect)") { it["InventoryAPIv3"] != null }
                setInventoryItems(session, mapOf(rootId to listOf(tat1, tat2, tat3), cofId to listOf(cofLink1, cofLink2, cofLink3)))
                syncInitialWearables(
                    sim,
                    session,
                    wearables = listOf(
                        WornWearable(WearableType.TATTOO, tat1.id, tat1.assetId, tat1.name),
                        WornWearable(WearableType.TATTOO, tat2.id, tat2.assetId, tat2.name),
                        WornWearable(WearableType.TATTOO, tat3.id, tat3.assetId, tat3.name),
                    ),
                )
                assertTrue(session.moveWearableLayerResult(tat3.id, -2).isSuccess)
                secondPatchStarted.await()
                session.fetchInventoryFolders(listOf(cofId))
                assertEquals(
                    "In-flight reorder after previous logout/reset must still block stale COF reconciliation",
                    listOf(tat3.id, tat1.id, tat2.id),
                    session.wornWearables.value[WearableType.TATTOO].orEmpty().map { it.itemId },
                )
                val _ = releaseSecondPatch.complete(Unit)
            } finally {
                val _ = releaseFirstPatch.complete(Unit)
                val _ = releaseSecondPatch.complete(Unit)
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun moveWearableLayerReordersCofOnlyStackBeforeAgentWearablesUpdateAndUnwrapsLinkIds(): Unit = runBlocking {
        LayerFakeSim().use { sim ->
            val rootId = UUID.randomUUID()
            val cofId = UUID.randomUUID()
            val myOutfitsId = UUID.randomUUID()
            val tat1 = wearableItem(rootId, "Tat Base", WearableType.TATTOO)
            val tat2 = wearableItem(rootId, "Tat Mid", WearableType.TATTOO)
            val tat3 = wearableItem(rootId, "Tat Top", WearableType.TATTOO)
            val shirt = wearableItem(rootId, "Unrelated Shirt", WearableType.SHIRT)
            val cofLink1 = InventoryItem(UUID.randomUUID(), cofId, tat1.name, ViewerSession.AT_LINK, 18, "@1400", tat1.id, flags = tat1.flags)
            val cofLink2 = InventoryItem(UUID.randomUUID(), cofId, tat2.name, ViewerSession.AT_LINK, 18, "@1401", tat2.id, flags = tat2.flags)
            val cofLink3 = InventoryItem(UUID.randomUUID(), cofId, tat3.name, ViewerSession.AT_LINK, 18, "@1402", tat3.id, flags = tat3.flags)
            val cofShirtLink = InventoryItem(UUID.randomUUID(), cofId, shirt.name, ViewerSession.AT_LINK, 18, "@400", shirt.id, flags = shirt.flags)
            val cofFolderLink = InventoryItem(UUID.randomUUID(), cofId, "Outfit Link", 25, 8, "", myOutfitsId)

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(noopHttp(), scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId))
                // Do NOT send AgentWearablesUpdate: wearablesSyncedFromServer remains false and _wornWearables is empty.
                // Store COF links in unsorted order so WearableLayerOrderCodec.sortBySlotOrder is exercised.
                setInventoryItems(
                    session,
                    mapOf(
                        rootId to listOf(tat1, tat2, tat3, shirt),
                        cofId to listOf(cofFolderLink, cofLink3, cofShirtLink, cofLink1, cofLink2),
                    ),
                )

                val moveRes = session.moveWearableLayerResult(tat3.id, -2)
                assertTrue("Expected COF-only move success, got $moveRes", moveRes.isSuccess)
                assertTrue(
                    "Live _wornWearables must not be mutated before AgentWearablesUpdate",
                    session.wornWearables.value.isEmpty(),
                )
                assertTrue(
                    "AgentIsNowWearing must not be sent before AgentWearablesUpdate",
                    sim.nowWearing.isEmpty(),
                )

                val updatedInv = session.inventory.awaitState(timeoutMs = 2_000L, what = "COF descriptions updated for COF-only reorder") { inv ->
                    val byId = inv.items[cofId].orEmpty().associateBy { it.id }
                    byId[cofLink3.id]?.description == "@1400" &&
                        byId[cofLink1.id]?.description == "@1401" &&
                        byId[cofLink2.id]?.description == "@1402"
                }
                val firstOrderById = updatedInv.items[cofId].orEmpty().associateBy { it.id }
                assertEquals("@1400", firstOrderById[cofLink3.id]?.description)
                assertEquals("@1401", firstOrderById[cofLink1.id]?.description)
                assertEquals("@1402", firstOrderById[cofLink2.id]?.description)
                assertEquals("@400", firstOrderById[cofShirtLink.id]?.description)

                // Passing the COF link ID itself (cofLink2.id) unwraps to tat2.id and moves it from index 2 to 1.
                val moveByLinkId = session.moveWearableLayerResult(cofLink2.id, -1)
                assertTrue("Expected COF link ID move success, got $moveByLinkId", moveByLinkId.isSuccess)
                val secondInv = session.inventory.awaitState(timeoutMs = 2_000L, what = "COF descriptions updated after link-ID reorder") { inv ->
                    val byId = inv.items[cofId].orEmpty().associateBy { it.id }
                    byId[cofLink3.id]?.description == "@1400" &&
                        byId[cofLink2.id]?.description == "@1401" &&
                        byId[cofLink1.id]?.description == "@1402"
                }
                val secondOrderById = secondInv.items[cofId].orEmpty().associateBy { it.id }
                assertEquals("@1400", secondOrderById[cofLink3.id]?.description)
                assertEquals("@1401", secondOrderById[cofLink2.id]?.description)
                assertEquals("@1402", secondOrderById[cofLink1.id]?.description)
                assertTrue(session.wornWearables.value.isEmpty())
                assertTrue(sim.nowWearing.isEmpty())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun moveWearableLayerReordersMixedLiveAndCofOnlyStackAndTransmitsWhenSynced(): Unit = runBlocking {
        LayerFakeSim().use { sim ->
            val rootId = UUID.randomUUID()
            val cofId = UUID.randomUUID()
            val myOutfitsId = UUID.randomUUID()
            val tat1 = wearableItem(rootId, "Live Tat", WearableType.TATTOO)
            val tat2 = wearableItem(rootId, "COF-Only Tat", WearableType.TATTOO)
            val cofLink1 = InventoryItem(UUID.randomUUID(), cofId, tat1.name, ViewerSession.AT_LINK, 18, "@1400", tat1.id, flags = tat1.flags)
            val cofLink2 = InventoryItem(UUID.randomUUID(), cofId, tat2.name, ViewerSession.AT_LINK, 18, "@1401", tat2.id, flags = tat2.flags)

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(noopHttp(), scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId))
                setInventoryItems(
                    session,
                    mapOf(
                        rootId to listOf(tat1, tat2),
                        cofId to listOf(cofLink1, cofLink2),
                    ),
                )
                // Only tat1 is reported in AgentWearablesUpdate; tat2 is COF-only.
                syncInitialWearables(
                    sim,
                    session,
                    wearables = listOf(WornWearable(WearableType.TATTOO, tat1.id, tat1.assetId!!, tat1.name)),
                )

                // Reorder the live layer up past its COF-only sibling (index 0 -> 1).
                val moveLiveUp = session.moveWearableLayerResult(tat1.id, 1)
                assertTrue("Expected mixed-stack live move success, got $moveLiveUp", moveLiveUp.isSuccess)
                assertEquals(
                    listOf(tat2.id, tat1.id),
                    session.wornWearables.value[WearableType.TATTOO].orEmpty().map { it.itemId },
                )
                sim.activitySignal.awaitCondition(timeoutMs = 2_000L, what = "mixed-stack AgentIsNowWearing") {
                    sim.nowWearing.lastOrNull()?.filter { it.second == WearableType.TATTOO.code }?.map { it.first } ==
                        listOf(tat2.id, tat1.id)
                }
                val _ = session.inventory.awaitState(timeoutMs = 2_000L, what = "mixed-stack COF order persisted") { inv ->
                    val byId = inv.items[cofId].orEmpty().associateBy { it.id }
                    byId[cofLink2.id]?.description == "@1400" && byId[cofLink1.id]?.description == "@1401"
                }

                // Reorder again using the COF link ID of tat1 (now at index 1 -> 0).
                val moveBackByLinkId = session.moveWearableLayerResult(cofLink1.id, -1)
                assertTrue("Expected link-ID move success on synced stack, got $moveBackByLinkId", moveBackByLinkId.isSuccess)
                assertEquals(
                    listOf(tat1.id, tat2.id),
                    session.wornWearables.value[WearableType.TATTOO].orEmpty().map { it.itemId },
                )
                val _ = session.inventory.awaitState(timeoutMs = 2_000L, what = "link-ID COF order persisted") { inv ->
                    val byId = inv.items[cofId].orEmpty().associateBy { it.id }
                    byId[cofLink1.id]?.description == "@1400" && byId[cofLink2.id]?.description == "@1401"
                }
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun stackingWearableOntoUnlabeledBaseLinkNormalizesSiblingCofOrderAndPreservesStackAfterReconcile(): Unit = runBlocking {
        LayerFakeSim().use { sim ->
            val rootId = UUID.randomUUID()
            val cofId = UUID.randomUUID()
            val myOutfitsId = UUID.randomUUID()
            val tat1 = wearableItem(rootId, "Base Tattoo", WearableType.TATTOO)
            val tat2 = wearableItem(rootId, "Stacked Tattoo", WearableType.TATTOO)
            val tat3 = wearableItem(rootId, "Top Tattoo", WearableType.TATTOO)
            val tat1LinkId = UUID.randomUUID()
            val tat2LinkId = UUID.randomUUID()
            val tat3LinkId = UUID.randomUUID()

            val createdLinkDescriptions = CopyOnWriteArrayList<Pair<String, String>>()
            val patchCalls = CopyOnWriteArrayList<Pair<String, String>>()
            val ssaVersions = CopyOnWriteArrayList<Int>()
            val httpSignal = TestSignal()
            var currentCofVersion = 3
            val serverCofLinks = linkedMapOf(
                tat1LinkId to mutableMapOf<String, Any>(
                    "item_id" to tat1LinkId,
                    "parent_id" to cofId,
                    "name" to tat1.name,
                    "type" to ViewerSession.AT_LINK,
                    "inv_type" to 18,
                    "asset_id" to tat1.id,
                    "flags" to tat1.flags,
                    "desc" to "",
                ),
            )

            val http = object : Http {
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
                ): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

                override suspend fun request(
                    method: String,
                    url: String,
                    body: ByteArray?,
                    contentType: String?,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = when {
                    method == "POST" && url == "http://sim.test/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "InventoryAPIv3" to "http://sim.test/ais",
                                "FetchInventoryDescendents2" to "http://sim.test/fetch",
                                "UpdateAvatarAppearance" to "http://sim.test/ssa",
                            ),
                        ).toByteArray(Charsets.UTF_8),
                    )

                    method == "POST" && url.startsWith("http://sim.test/ais/category/$cofId") -> {
                        val parsed = Llsd.parseXml(body ?: ByteArray(0)) as? Map<*, *>
                        val links = (parsed?.get("links") as? List<*>).orEmpty()
                        val created = links.map { rawLink ->
                            val linkMap = rawLink as? Map<*, *>
                            val linkedId = linkMap?.get("linked_id")?.toString().orEmpty()
                            val desc = linkMap?.get("desc")?.toString().orEmpty()
                            val newLinkId = when (linkedId) {
                                tat2.id.toString() -> tat2LinkId
                                tat3.id.toString() -> tat3LinkId
                                else -> UUID.randomUUID()
                            }
                            val targetItem = when (linkedId) {
                                tat2.id.toString() -> tat2
                                tat3.id.toString() -> tat3
                                else -> tat1
                            }
                            val _ = createdLinkDescriptions.add(linkedId to desc)
                            synchronized(serverCofLinks) {
                                serverCofLinks[newLinkId] = mutableMapOf(
                                    "item_id" to newLinkId,
                                    "parent_id" to cofId,
                                    "name" to targetItem.name,
                                    "type" to ViewerSession.AT_LINK,
                                    "inv_type" to 18,
                                    "asset_id" to targetItem.id,
                                    "flags" to targetItem.flags,
                                    "desc" to desc,
                                )
                            }
                            mapOf("item_id" to newLinkId)
                        }
                        currentCofVersion += 1
                        httpSignal.signal()
                        HttpResponse(
                            200,
                            Llsd.toXml(
                                mapOf(
                                    "_embedded" to mapOf("links" to created),
                                    "_categories_versions" to mapOf(cofId.toString() to currentCofVersion),
                                ),
                            ).toByteArray(Charsets.UTF_8),
                        )
                    }

                    method == "PATCH" && url.startsWith("http://sim.test/ais/item/") -> {
                        val itemId = url.substringAfterLast('/')
                        val parsed = Llsd.parseXml(body ?: ByteArray(0)) as? Map<*, *>
                        val desc = parsed?.get("desc")?.toString().orEmpty()
                        val _ = patchCalls.add(itemId to desc)
                        synchronized(serverCofLinks) {
                            serverCofLinks[UUID.fromString(itemId)]?.set("desc", desc)
                        }
                        currentCofVersion += 1
                        httpSignal.signal()
                        HttpResponse(
                            200,
                            Llsd.toXml(
                                mapOf(
                                    "item_id" to itemId,
                                    "_categories_versions" to mapOf(cofId.toString() to currentCofVersion),
                                ),
                            ).toByteArray(Charsets.UTF_8),
                        )
                    }

                    method == "POST" && url == "http://sim.test/fetch" -> {
                        val snapshot = synchronized(serverCofLinks) {
                            serverCofLinks.values.map { it.toMap() }
                        }
                        HttpResponse(
                            200,
                            Llsd.toXml(
                                mapOf(
                                    "folders" to listOf(
                                        mapOf(
                                            "folder_id" to cofId,
                                            "version" to currentCofVersion,
                                            "descendents" to snapshot.size,
                                            "categories" to emptyList<Any>(),
                                            "items" to snapshot,
                                        ),
                                    ),
                                ),
                            ).toByteArray(Charsets.UTF_8),
                        )
                    }

                    method == "POST" && url == "http://sim.test/ssa" -> {
                        val parsed = Llsd.parseXml(body ?: ByteArray(0)) as? Map<*, *>
                        val ver = (parsed?.get("cof_version") as? Number)?.toInt() ?: -1
                        val _ = ssaVersions.add(ver)
                        httpSignal.signal()
                        HttpResponse(
                            200,
                            Llsd.toXml(mapOf("success" to true, "cof_version" to ver)).toByteArray(Charsets.UTF_8),
                        )
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(
                http = http,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                appearanceBakeDebounceMs = 10L,
            )
            try {
                val login = loginResult(sim, rootId, cofId, myOutfitsId).copy(
                    seedCapability = "http://sim.test/seed",
                    inventorySkeleton = listOf(
                        InventoryFolder(rootId, null, "My Inventory", 8, 1),
                        InventoryFolder(cofId, rootId, "Current Outfit", ViewerSession.FT_CURRENT_OUTFIT, currentCofVersion),
                        InventoryFolder(myOutfitsId, rootId, "My Outfits", 48, 1),
                    ),
                )
                session.connect(login)
                val _ = session.capabilities.awaitState(what = "AISv3, Fetch, and SSA caps") {
                    it["InventoryAPIv3"] != null && it["FetchInventoryDescendents2"] != null && it["UpdateAvatarAppearance"] != null
                }
                setInventoryItems(
                    session,
                    mapOf(
                        rootId to listOf(tat1, tat2, tat3),
                        cofId to listOf(
                            InventoryItem(tat1LinkId, cofId, tat1.name, ViewerSession.AT_LINK, 18, "", tat1.id, flags = tat1.flags),
                        ),
                    ),
                )
                syncInitialWearables(
                    sim,
                    session,
                    wearables = listOf(
                        WornWearable(WearableType.SHAPE, UUID.randomUUID(), UUID.randomUUID(), "Starter Shape"),
                        WornWearable(WearableType.TATTOO, tat1.id, tat1.assetId!!, tat1.name),
                    ),
                )

                assertTrue(session.wearItem(tat2, replace = false))
                httpSignal.awaitCondition(what = "SSA bake after stacking tat2 and normalizing unlabeled tat1") {
                    ssaVersions.contains(5)
                }

                assertEquals(listOf(tat2.id.toString() to "@1401"), createdLinkDescriptions.toList())
                assertEquals(listOf(tat1LinkId.toString() to "@1400"), patchCalls.toList())

                // Reconciling against COF after sync must preserve bottom-to-top [tat1, tat2] order.
                session.fetchInventoryFolders(listOf(cofId))
                assertEquals(
                    listOf(tat1.id, tat2.id),
                    session.wornWearables.value[WearableType.TATTOO].orEmpty().map { it.itemId },
                )

                // Stacking a third layer must not re-patch already normalized sibling links.
                patchCalls.clear()
                assertTrue(session.wearItem(tat3, replace = false))
                httpSignal.awaitCondition(what = "SSA bake after stacking tat3") {
                    ssaVersions.contains(6)
                }
                assertTrue("Already normalized sibling links must not be re-patched", patchCalls.isEmpty())
                session.fetchInventoryFolders(listOf(cofId))
                assertEquals(
                    listOf(tat1.id, tat2.id, tat3.id),
                    session.wornWearables.value[WearableType.TATTOO].orEmpty().map { it.itemId },
                )
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun staleCofFetchDoesNotOverwriteInFlightWearItemLayerOrder(): Unit = runBlocking {
        LayerFakeSim().use { sim ->
            val rootId = UUID.randomUUID()
            val cofId = UUID.randomUUID()
            val myOutfitsId = UUID.randomUUID()
            val tat1 = wearableItem(rootId, "Tat 1", WearableType.TATTOO)
            val tat2 = wearableItem(rootId, "Tat 2", WearableType.TATTOO)
            val link1Id = UUID.randomUUID()
            val link2Id = UUID.randomUUID()

            val wearPatchStarted = CompletableDeferred<Unit>()
            val releaseWearPatch = CompletableDeferred<Unit>()

            val http = object : Http {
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
                ): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

                override suspend fun request(
                    method: String,
                    url: String,
                    body: ByteArray?,
                    contentType: String?,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = when {
                    method == "POST" && url == "http://sim.test/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "InventoryAPIv3" to "http://sim.test/ais",
                                "FetchInventoryDescendents2" to "http://sim.test/fetch",
                            ),
                        ).toByteArray(Charsets.UTF_8),
                    )

                    method == "POST" && url.startsWith("http://sim.test/ais/category/$cofId") -> {
                        HttpResponse(
                            200,
                            Llsd.toXml(mapOf("_embedded" to mapOf("links" to listOf(mapOf("item_id" to link2Id))))).toByteArray(Charsets.UTF_8),
                        )
                    }

                    method == "PATCH" && url.startsWith("http://sim.test/ais/item/") -> {
                        val _ = wearPatchStarted.complete(Unit)
                        releaseWearPatch.await()
                        val itemId = url.substringAfterLast('/')
                        HttpResponse(200, Llsd.toXml(mapOf("item_id" to itemId)).toByteArray(Charsets.UTF_8))
                    }

                    method == "POST" && url == "http://sim.test/fetch" -> {
                        // Unlabeled tat1 + @1401 tat2 would invert to [tat2, tat1] if reconciliation ran.
                        val items = listOf(
                            mapOf("item_id" to link1Id, "parent_id" to cofId, "name" to tat1.name, "type" to ViewerSession.AT_LINK, "inv_type" to 18, "asset_id" to tat1.id, "flags" to tat1.flags, "desc" to ""),
                            mapOf("item_id" to link2Id, "parent_id" to cofId, "name" to tat2.name, "type" to ViewerSession.AT_LINK, "inv_type" to 18, "asset_id" to tat2.id, "flags" to tat2.flags, "desc" to "@1401"),
                        )
                        HttpResponse(
                            200,
                            Llsd.toXml(
                                mapOf(
                                    "folders" to listOf(
                                        mapOf(
                                            "folder_id" to cofId,
                                            "version" to 10,
                                            "descendents" to items.size,
                                            "categories" to emptyList<Any>(),
                                            "items" to items,
                                        ),
                                    ),
                                ),
                            ).toByteArray(Charsets.UTF_8),
                        )
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId).copy(seedCapability = "http://sim.test/seed"))
                val _ = session.capabilities.awaitState(what = "AISv3 & Fetch caps") {
                    it["InventoryAPIv3"] != null && it["FetchInventoryDescendents2"] != null
                }
                setInventoryItems(
                    session,
                    mapOf(
                        rootId to listOf(tat1, tat2),
                        cofId to listOf(
                            InventoryItem(link1Id, cofId, tat1.name, ViewerSession.AT_LINK, 18, "", tat1.id, flags = tat1.flags),
                        ),
                    ),
                )
                syncInitialWearables(
                    sim,
                    session,
                    wearables = listOf(
                        WornWearable(WearableType.SHAPE, UUID.randomUUID(), UUID.randomUUID(), "Starter Shape"),
                        WornWearable(WearableType.TATTOO, tat1.id, tat1.assetId!!, tat1.name),
                    ),
                )

                assertTrue(session.wearItem(tat2, replace = false))
                kotlinx.coroutines.withTimeout(5_000L) { wearPatchStarted.await() }
                session.fetchInventoryFolders(listOf(cofId))
                assertEquals(
                    "Stale COF fetch must not overwrite in-flight wearItem layer order",
                    listOf(tat1.id, tat2.id),
                    session.wornWearables.value[WearableType.TATTOO].orEmpty().map { it.itemId },
                )
                val _ = releaseWearPatch.complete(Unit)
                val _ = session.inventory.awaitState(what = "link1Id normalized to @1400") { inv ->
                    inv.items[cofId].orEmpty().firstOrNull { it.id == link1Id }?.description == "@1400"
                }
            } finally {
                val _ = releaseWearPatch.complete(Unit)
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun staleCofFetchDoesNotOverwriteInFlightTakeOffWearableItemLayerOrder(): Unit = runBlocking {
        LayerFakeSim().use { sim ->
            val rootId = UUID.randomUUID()
            val cofId = UUID.randomUUID()
            val myOutfitsId = UUID.randomUUID()
            val tat1 = wearableItem(rootId, "Tat 1", WearableType.TATTOO)
            val tat2 = wearableItem(rootId, "Tat 2", WearableType.TATTOO)
            val tat3 = wearableItem(rootId, "Tat 3", WearableType.TATTOO)
            val link1Id = UUID.randomUUID()
            val link2Id = UUID.randomUUID()
            val link3Id = UUID.randomUUID()

            val takeOffPatchStarted = CompletableDeferred<Unit>()
            val releaseTakeOffPatch = CompletableDeferred<Unit>()

            val http = object : Http {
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
                ): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

                override suspend fun request(
                    method: String,
                    url: String,
                    body: ByteArray?,
                    contentType: String?,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = when {
                    method == "POST" && url == "http://sim.test/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "InventoryAPIv3" to "http://sim.test/ais",
                                "FetchInventoryDescendents2" to "http://sim.test/fetch",
                            ),
                        ).toByteArray(Charsets.UTF_8),
                    )

                    method == "DELETE" && url.startsWith("http://sim.test/ais/item/") -> {
                        HttpResponse(200, ByteArray(0))
                    }

                    method == "PATCH" && url.startsWith("http://sim.test/ais/item/") -> {
                        val _ = takeOffPatchStarted.complete(Unit)
                        releaseTakeOffPatch.await()
                        val itemId = url.substringAfterLast('/')
                        HttpResponse(200, Llsd.toXml(mapOf("item_id" to itemId)).toByteArray(Charsets.UTF_8))
                    }

                    method == "POST" && url == "http://sim.test/fetch" -> {
                        // Inverted tokens for [tat1, tat3] would flip order if takeOff guard were missing.
                        val items = listOf(
                            mapOf("item_id" to link1Id, "parent_id" to cofId, "name" to tat1.name, "type" to ViewerSession.AT_LINK, "inv_type" to 18, "asset_id" to tat1.id, "flags" to tat1.flags, "desc" to "@1402"),
                            mapOf("item_id" to link3Id, "parent_id" to cofId, "name" to tat3.name, "type" to ViewerSession.AT_LINK, "inv_type" to 18, "asset_id" to tat3.id, "flags" to tat3.flags, "desc" to "@1400"),
                        )
                        HttpResponse(
                            200,
                            Llsd.toXml(
                                mapOf(
                                    "folders" to listOf(
                                        mapOf(
                                            "folder_id" to cofId,
                                            "version" to 10,
                                            "descendents" to items.size,
                                            "categories" to emptyList<Any>(),
                                            "items" to items,
                                        ),
                                    ),
                                ),
                            ).toByteArray(Charsets.UTF_8),
                        )
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, myOutfitsId).copy(seedCapability = "http://sim.test/seed"))
                val _ = session.capabilities.awaitState(what = "AISv3 & Fetch caps") {
                    it["InventoryAPIv3"] != null && it["FetchInventoryDescendents2"] != null
                }
                setInventoryItems(
                    session,
                    mapOf(
                        rootId to listOf(tat1, tat2, tat3),
                        cofId to listOf(
                            InventoryItem(link1Id, cofId, tat1.name, ViewerSession.AT_LINK, 18, "@1400", tat1.id, flags = tat1.flags),
                            InventoryItem(link2Id, cofId, tat2.name, ViewerSession.AT_LINK, 18, "@1401", tat2.id, flags = tat2.flags),
                            InventoryItem(link3Id, cofId, tat3.name, ViewerSession.AT_LINK, 18, "@1402", tat3.id, flags = tat3.flags),
                        ),
                    ),
                )
                syncInitialWearables(
                    sim,
                    session,
                    wearables = listOf(
                        WornWearable(WearableType.SHAPE, UUID.randomUUID(), UUID.randomUUID(), "Starter Shape"),
                        WornWearable(WearableType.TATTOO, tat1.id, tat1.assetId!!, tat1.name),
                        WornWearable(WearableType.TATTOO, tat2.id, tat2.assetId!!, tat2.name),
                        WornWearable(WearableType.TATTOO, tat3.id, tat3.assetId!!, tat3.name),
                    ),
                )

                val takeOffRes = session.takeOffWearableItemResult(tat2.id)
                assertTrue("Expected takeOff success, got $takeOffRes", takeOffRes.isSuccess)
                kotlinx.coroutines.withTimeout(5_000L) { takeOffPatchStarted.await() }
                session.fetchInventoryFolders(listOf(cofId))
                assertEquals(
                    "Stale COF fetch must not overwrite in-flight takeOffWearableItemResult layer order",
                    listOf(tat1.id, tat3.id),
                    session.wornWearables.value[WearableType.TATTOO].orEmpty().map { it.itemId },
                )
                val _ = releaseTakeOffPatch.complete(Unit)
                val _ = session.inventory.awaitState(what = "link3Id compacted to @1401") { inv ->
                    inv.items[cofId].orEmpty().firstOrNull { it.id == link3Id }?.description == "@1401"
                }
            } finally {
                val _ = releaseTakeOffPatch.complete(Unit)
                session.logout()
                scope.cancel()
            }
        }
    }
}
