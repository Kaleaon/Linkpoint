package app.linkpoint.core

import app.linkpoint.core.appearance.AvatarLayerCompositor
import app.linkpoint.core.appearance.BakedTextureLayer
import app.linkpoint.core.appearance.LegacyBakeHasher
import app.linkpoint.core.cache.DiskByteCache
import app.linkpoint.core.image.J2kDecoder
import app.linkpoint.core.image.J2kEncoder
import app.linkpoint.core.image.J2kImage
import app.linkpoint.core.inventory.AisClient
import app.linkpoint.core.inventory.AisHttpResponse
import app.linkpoint.core.inventory.AisTransport
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.UdpAssetUploader
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.AvatarTextureSlots
import app.linkpoint.core.scene.LLWearable
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.VisualParams
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class AppearanceBakingPipelineTest {

    private data class DecodedAgentSetAppearance(
        val serialNum: Long,
        val size: Vec3,
        val wearableData: List<Pair<Int, UUID>>,
        val textureEntry: ByteArray,
        val visualParams: ByteArray,
    )

    private data class RecordedAssetUploadRequest(
        val transactionId: UUID,
        val assetType: Int,
        val tempfile: Boolean,
        val storeLocal: Boolean,
        val inlineData: ByteArray,
    )

    private class BakingFakeSim(
        private val onCachedTexture: ((BakingFakeSim, Int, List<Pair<Int, UUID>>) -> Unit)? = null,
        private val onAssetUpload: ((BakingFakeSim, UUID, Int, ByteArray) -> Unit)? = null,
        private val onAssetUploadDetailed: ((BakingFakeSim, RecordedAssetUploadRequest) -> Unit)? = null,
        private val onTransferRequest: ((BakingFakeSim, UUID, UUID, Int) -> Unit)? = null,
        private val onRequestImage: ((BakingFakeSim, UUID, Int, Float, Long, Int) -> Unit)? = null,
        private val onCompleteAgentMovement: ((BakingFakeSim) -> Unit)? = null,
    ) : AutoCloseable {
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 200 }
        val agent: UUID = UUID.randomUUID()
        val sessionId: UUID = UUID.randomUUID()
        val receivedIds = CopyOnWriteArrayList<Int>()
        val wearablesUpdatesSentByClient = CopyOnWriteArrayList<Int>()
        val nowWearing = CopyOnWriteArrayList<List<Pair<UUID, Int>>>()
        val cachedTextureQueries = CopyOnWriteArrayList<Pair<Int, List<Pair<Int, UUID>>>>()
        val appearancePackets = CopyOnWriteArrayList<DecodedAgentSetAppearance>()
        val activitySignal = TestSignal()
        val transferRequests = CopyOnWriteArrayList<Triple<UUID, UUID, Int>>()
        val imageRequests = CopyOnWriteArrayList<Pair<UUID, Int>>()
        val assetUploadRequests = CopyOnWriteArrayList<RecordedAssetUploadRequest>()
        val completedXferUploads = CopyOnWriteArrayList<Pair<UUID, ByteArray>>()

        private class ActiveInboundXfer(
            val xferId: Long,
            val assetId: UUID,
            val assetType: Int,
            val buffer: ByteArrayOutputStream = ByteArrayOutputStream(),
        )

        private val nextXferId = java.util.concurrent.atomic.AtomicLong(100L)
        private val inboundXfers = java.util.concurrent.ConcurrentHashMap<Long, ActiveInboundXfer>()

        fun startInboundXferUpload(assetId: UUID, assetType: Int) {
            val xferId = nextXferId.getAndIncrement()
            inboundXfers[xferId] = ActiveInboundXfer(xferId, assetId, assetType)
            val body = WireWriter()
                .u64(xferId)
                .str1("")
                .u8(0)
                .bool(false)
                .bool(false)
                .uuid(assetId)
                .s16(assetType)
                .toByteArray()
            send(Outgoing(Msg.RequestXfer, body, true))
        }

        @Volatile var running = true

        @Volatile var lastUploadedAssetId: UUID? = null
        private val txLock = Any()
        private var seq = 0

        @Volatile
        private var client: java.net.SocketAddress? = null

        private val thread = Thread {
            val buf = ByteArray(8192)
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
                        onCompleteAgentMovement?.invoke(this)
                        send(
                            Outgoing(
                                Msg.AgentMovementComplete,
                                WireWriter()
                                    .uuid(agent).uuid(sessionId)
                                    .vec3(128f, 128f, 25f).vec3(1f, 0f, 0f)
                                    .u64((1000L * 256L shl 32) or (1000L * 256L))
                                    .u32(0).u16(0)
                                    .toByteArray(),
                                true,
                            ),
                            zero = true,
                        )
                    }

                    Msg.AgentWearablesRequest -> {
                        send(
                            Outgoing(
                                Msg.AgentWearablesUpdate,
                                WireWriter().uuid(agent).uuid(sessionId).u32(1L).u8(0).toByteArray(),
                                true,
                            ),
                        )
                    }

                    Msg.AgentWearablesUpdate -> {
                        wearablesUpdatesSentByClient += p.sequence
                    }

                    Msg.AgentIsNowWearing -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid()
                        val n = r.u8()
                        nowWearing += List(n) { r.uuid() to r.u8() }
                    }

                    Msg.AgentCachedTexture -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid()
                        val serial = r.s32()
                        val n = r.u8()
                        val items = List(n) {
                            val hash = r.uuid()
                            val idx = r.u8()
                            idx to hash
                        }
                        cachedTextureQueries += serial to items
                        onCachedTexture?.invoke(this, serial, items)
                    }

                    Msg.AgentSetAppearance -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid()
                        val serial = r.u32()
                        val sizeArr = r.vec3()
                        val size = Vec3(sizeArr[0], sizeArr[1], sizeArr[2])
                        val wCount = r.u8()
                        val wData = List(wCount) {
                            val cacheId = r.uuid()
                            val texIdx = r.u8()
                            texIdx to cacheId
                        }
                        val te = r.bin2()
                        val vpCount = r.u8()
                        val vps = ByteArray(vpCount) { r.u8().toByte() }
                        appearancePackets += DecodedAgentSetAppearance(serial, size, wData, te, vps)
                    }

                    Msg.AssetUploadRequest -> {
                        val r = WireReader(p.body)
                        val txId = r.uuid()
                        val assetType = r.u8()
                        val tempfile = r.bool()
                        val storeLocal = r.bool()
                        val inlineData = r.bin2()
                        val req = RecordedAssetUploadRequest(txId, assetType, tempfile, storeLocal, inlineData)
                        assetUploadRequests += req
                        when {
                            onAssetUploadDetailed != null -> onAssetUploadDetailed.invoke(this, req)
                            onAssetUpload != null -> onAssetUpload.invoke(this, txId, assetType, inlineData)
                        }
                    }

                    Msg.SendXferPacket -> {
                        val r = WireReader(p.body)
                        val xferId = r.u64()
                        val packetField = r.u32()
                        val data = r.bin2()
                        val packetNum = (packetField and 0x0FFFFFFFL).toInt()
                        val isLast = (packetField and 0x80000000L) != 0L
                        val active = inboundXfers[xferId]
                        if (active != null) {
                            if (packetNum == 0 && data.size >= 4) {
                                active.buffer.write(data, 4, data.size - 4)
                            } else {
                                active.buffer.write(data)
                            }
                            send(Outgoing(Msg.ConfirmXferPacket, WireWriter().u64(xferId).u32(packetField).toByteArray(), true))
                            if (isLast) {
                                inboundXfers.remove(xferId)
                                completedXferUploads += active.assetId to active.buffer.toByteArray()
                                val reply = WireWriter().uuid(active.assetId).u8(active.assetType).bool(true).toByteArray()
                                send(Outgoing(Msg.AssetUploadComplete, reply, true))
                            }
                        }
                    }

                    Msg.TransferRequest -> {
                        val r = WireReader(p.body)
                        val transferId = r.uuid()
                        val channelType = r.s32()
                        r.s32() // sourceType
                        r.f32() // priority
                        val params = r.bin2()
                        val pr = WireReader(params)
                        val assetId = pr.uuid()
                        val assetType = pr.s32()
                        transferRequests += Triple(transferId, assetId, assetType)
                        if (onTransferRequest != null) {
                            onTransferRequest.invoke(this, transferId, assetId, assetType)
                        } else {
                            send(
                                Messages.transferInfo(
                                    transferId = transferId,
                                    channelType = channelType,
                                    status = Messages.TRANSFER_STATUS_UNKNOWN_SOURCE,
                                    size = 0,
                                ),
                                zero = true,
                            )
                        }
                    }

                    Msg.RequestImage -> {
                        val r = WireReader(p.body)
                        r.uuid() // agentId
                        r.uuid() // sessionId
                        val count = r.u8()
                        repeat(count) {
                            val imageId = r.uuid()
                            val discard = r.s8()
                            val priority = r.f32()
                            val packet = r.u32()
                            val type = r.u8()
                            if (discard >= 0) {
                                imageRequests += imageId to discard
                                if (onRequestImage != null) {
                                    onRequestImage.invoke(this, imageId, discard, priority, packet, type)
                                } else {
                                    send(Messages.imageNotInDatabase(imageId))
                                }
                            }
                        }
                    }

                    Msg.UpdateInventoryItem -> {
                        val parsed = parseUpdateInventoryItemPacket(p.body)
                        val confirmedAsset = lastUploadedAssetId ?: parsed.transactionId
                        send(buildUpdateCreateInventoryItemConfirmation(agent, p.body, confirmedAsset))
                    }

                    Msg.LogoutRequest -> {
                        send(
                            Outgoing(
                                Msg.LogoutReply,
                                WireWriter().uuid(agent).uuid(sessionId).u8(1).uuid(UUID(0, 0)).toByteArray(),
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
            synchronized(txLock) {
                val c = client ?: return
                val s = ++seq
                val flags = if (m.reliable) PacketFlags.RELIABLE else 0
                val bytes = if (zero) PacketCodec.encodeZeroCoded(s, flags, m.id, m.body) else PacketCodec.encode(s, flags, m.id, m.body)
                socket.send(DatagramPacket(bytes, bytes.size, c))
            }
        }

        override fun close() {
            running = false
            socket.close()
        }
    }

    private fun loginResult(
        sim: BakingFakeSim,
        rootId: UUID,
        cofId: UUID,
        cofVersion: Int = 1,
        secureSessionId: UUID = UUID.randomUUID(),
    ): LoginResult {
        val skeleton = listOf(
            InventoryFolder(rootId, null, "My Inventory", 8, 1),
            InventoryFolder(cofId, rootId, "Current Outfit", ViewerSession.FT_CURRENT_OUTFIT, cofVersion),
        )
        return LoginResult(
            agentId = sim.agent.toString(),
            sessionId = sim.sessionId.toString(),
            secureSessionId = secureSessionId.toString(),
            circuitCode = 99,
            simIp = "127.0.0.1",
            simPort = sim.socket.localPort,
            seedCapability = "",
            firstName = "Bake",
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

    private fun injectCaps(session: ViewerSession, caps: Map<String, String>) {
        val field = ViewerSession::class.java.getDeclaredField("_capabilities")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val flow = field.get(session) as kotlinx.coroutines.flow.MutableStateFlow<Map<String, String>>
        flow.value = caps
    }

    private fun setInventoryItems(session: ViewerSession, folderItems: Map<UUID, List<InventoryItem>>) {
        val field = ViewerSession::class.java.getDeclaredField("_inventory")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val flow = field.get(session) as kotlinx.coroutines.flow.MutableStateFlow<InventoryState>
        val cur = flow.value
        flow.value = cur.copy(items = cur.items + folderItems, loaded = cur.loaded + folderItems.keys)
    }

    private suspend fun awaitInitialWearablesSynced(sim: BakingFakeSim, session: ViewerSession) {
        val _ = session.state.awaitState(what = "CONNECTED") { it == app.linkpoint.core.model.ConnectionState.CONNECTED }
        sim.activitySignal.awaitCondition(what = "AgentWearablesRequest") {
            Msg.AgentWearablesRequest in sim.receivedIds
        }
        val _ = session.wearablesSynced.awaitState(what = "initial AgentWearablesUpdate synced") { it }
    }

    private suspend fun awaitInitialLegacyAppearancePacket(sim: BakingFakeSim, session: ViewerSession) {
        awaitInitialWearablesSynced(sim, session)
        sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "initial AgentSetAppearance") {
            sim.appearancePackets.isNotEmpty()
        }
    }

    @Test
    fun capsWantedIncludesUpdateAvatarAppearanceAndUploadBakedTexture() {
        assertTrue("Caps.WANTED must request UpdateAvatarAppearance", "UpdateAvatarAppearance" in Caps.WANTED)
        assertTrue("Caps.WANTED must request UploadBakedTexture", "UploadBakedTexture" in Caps.WANTED)
    }

    @Test
    fun rebakeAvatarTexturesAndAgentCachedTextureResponseRoundTrip() {
        val texId = UUID.randomUUID()
        val rebakeOut = Messages.rebakeAvatarTextures(texId)
        assertEquals(Msg.RebakeAvatarTextures, rebakeOut.id)
        val rebakeDec = Messages.parse(rebakeOut.id, rebakeOut.body)
        assertTrue(rebakeDec is Incoming.RebakeAvatarTextures)
        assertEquals(texId, (rebakeDec as Incoming.RebakeAvatarTextures).textureId)

        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val headTex = UUID.randomUUID()
        val upperTex = UUID.randomUUID()
        val respOut = Messages.agentCachedTextureResponse(
            agentId = agentId,
            sessionId = sessionId,
            serialNum = 17,
            wearables = listOf(
                Incoming.CachedTextureEntry(0, headTex, "sim.example.test"),
                Incoming.CachedTextureEntry(1, upperTex, ""),
                Incoming.CachedTextureEntry(2, Messages.NULL_UUID, ""),
            ),
        )
        assertEquals(Msg.AgentCachedTextureResponse, respOut.id)
        val respDec = Messages.parse(respOut.id, respOut.body)
        assertTrue(respDec is Incoming.AgentCachedTextureResponse)
        val parsed = respDec as Incoming.AgentCachedTextureResponse
        assertEquals(agentId, parsed.agentId)
        assertEquals(sessionId, parsed.sessionId)
        assertEquals(17, parsed.serialNum)
        assertEquals(3, parsed.wearables.size)
        assertEquals(headTex, parsed.wearables[0].textureId)
        assertEquals(0, parsed.wearables[0].textureIndex)
        assertEquals("sim.example.test", parsed.wearables[0].hostName)
        assertEquals(upperTex, parsed.wearables[1].textureId)
        assertEquals(Messages.NULL_UUID, parsed.wearables[2].textureId)
    }

    @Test
    fun agentSetAppearanceEncodesWearableDataTextureEntryAndComputedSize() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val tallParams = VisualParams.defaultParams().also {
            it[VisualParams.IDX_HEIGHT] = 255.toByte()
            it[VisualParams.IDX_LEG_LENGTH] = 255.toByte()
        }
        val shortParams = VisualParams.defaultParams().also {
            it[VisualParams.IDX_HEIGHT] = 0.toByte()
            it[VisualParams.IDX_LEG_LENGTH] = 0.toByte()
        }
        val tallSize = VisualParams.computeAvatarSize(tallParams)
        val shortSize = VisualParams.computeAvatarSize(shortParams)
        assertTrue("Taller visual params must produce larger Z size", tallSize.z > shortSize.z + 0.5f)

        val headHash = UUID.randomUUID()
        val headBake = UUID.randomUUID()
        val teBytes = AvatarLayerCompositor.buildBakedTextureEntry(mapOf(0 to headBake), hasSkirt = false).serialize()
        val pkt = Messages.agentSetAppearance(
            agentId = agentId,
            sessionId = sessionId,
            serialNum = 12L,
            visualParams = tallParams,
            textureEntry = teBytes,
            wearableData = listOf(0 to headHash),
        )
        val r = WireReader(pkt.body)
        assertEquals(agentId, r.uuid())
        assertEquals(sessionId, r.uuid())
        assertEquals(12L, r.u32())
        val decodedSize = r.vec3()
        assertEquals(tallSize.z, decodedSize[2], 0.001f)
        assertEquals(1, r.u8())
        assertEquals(headHash, r.uuid())
        assertEquals(0, r.u8())
        val decodedTe = TextureEntry.parse(r.bin2())
        assertNotNull(decodedTe)
        assertEquals(headBake, decodedTe!!.face(AvatarTextureSlots.HEAD_BAKED).textureId)
        assertEquals(AvatarTextureSlots.IMG_INVISIBLE, decodedTe.face(AvatarTextureSlots.SKIRT_BAKED).textureId)
        assertEquals(tallParams.size, r.u8())
    }

    @Test
    fun j2kEncoderRoundTripsThroughJ2kDecoderLosslessly() {
        val w = 32
        val h = 32
        val rgba = ByteArray(w * h * 4)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = (y * w + x) * 4
                rgba[i] = ((x * 8) and 0xFF).toByte()
                rgba[i + 1] = ((y * 8) and 0xFF).toByte()
                rgba[i + 2] = (((x + y) * 4) and 0xFF).toByte()
                rgba[i + 3] = (if ((x + y) % 2 == 0) 255 else 128).toByte()
            }
        }
        val codestream = J2kEncoder.encode(w, h, 4, rgba).bytes
        val decoded = J2kDecoder.decode(codestream)
        assertEquals(w, decoded.width)
        assertEquals(h, decoded.height)
        assertEquals(4, decoded.components)
        assertTrue("Decoded J2K pixels must match input losslessly", rgba.contentEquals(decoded.data))
    }

    @Test
    fun aisClientAndFetchInventoryFolderTrackCofVersion() = runBlocking {
        val cofId = UUID.randomUUID()
        val observed = LinkedHashMap<String, Int>()
        val transport = object : AisTransport {
            override suspend fun execute(
                method: String,
                url: String,
                body: String?,
                headers: Map<String, String>,
            ): AisHttpResponse {
                val jsonResp = """{"category_id":"$cofId","version":42,"_embedded":{"links":[{"item_id":"${UUID.randomUUID()}"}]}}"""
                return AisHttpResponse(200, jsonResp)
            }
        }
        val ais = AisClient(transport, "https://sim.example/ais") { versions ->
            observed.putAll(versions)
        }
        ais.createLink(cofId.toString(), UUID.randomUUID().toString(), name = "Blue Shirt")
        assertEquals(42, observed[cofId.toString()])

        // Also verify LLSD XML version extraction from AISv3 responses
        val xmlResp = Llsd.toXml(
            mapOf(
                "_embedded" to mapOf(
                    "categories" to mapOf(
                        cofId.toString() to mapOf("category_id" to cofId.toString(), "version" to 43),
                    ),
                ),
            ),
        )
        val xmlVersions = ais.extractFolderVersions(xmlResp)
        assertEquals(43, xmlVersions[cofId.toString()])
    }

    @Test
    fun ssaGridTracksCofVersionAndUsesUpdateAvatarAppearanceWithoutLegacyCompositing() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val aisBase = "https://sim.ssa.test/ais"
        val ssaCap = "https://sim.ssa.test/cap/update-appearance"
        val fetchCap = "https://sim.ssa.test/cap/fetch-desc"
        val ssaCalls = CopyOnWriteArrayList<Int>()
        val ssaSignal = TestSignal()
        val currentCofVer = AtomicInteger(10)

        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = when {
                url == fetchCap -> {
                    val xml = Llsd.toXml(
                        mapOf(
                            "folders" to listOf(
                                mapOf(
                                    "folder_id" to cofId,
                                    "version" to currentCofVer.get(),
                                    "categories" to emptyList<Any>(),
                                    "items" to emptyList<Any>(),
                                ),
                            ),
                        ),
                    )
                    HttpResponse(200, xml.toByteArray())
                }

                url.startsWith(aisBase) -> {
                    val newVer = currentCofVer.incrementAndGet()
                    val linkId = UUID.randomUUID().toString()
                    val json = """{"category_id":"$cofId","version":$newVer,"_embedded":{"links":[{"item_id":"$linkId"}]}}"""
                    HttpResponse(200, json.toByteArray())
                }

                url == ssaCap -> {
                    val parsed = Llsd.parseXml(body).asLlsdMap()
                    val ver = (parsed?.get("cof_version") as? Number)?.toInt() ?: -1
                    ssaCalls += ver
                    ssaSignal.signal()
                    val resp = Llsd.toXml(mapOf("success" to true, "cof_version" to ver))
                    HttpResponse(200, resp.toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        BakingFakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, cofVersion = 1))
                injectCaps(
                    session,
                    mapOf(
                        "FetchInventoryDescendents2" to fetchCap,
                        "InventoryAPIv3" to aisBase,
                        "UpdateAvatarAppearance" to ssaCap,
                    ),
                )
                awaitInitialWearablesSynced(sim, session)

                // Fetch COF -> updates InventoryFolder.version from 1 to 10
                session.fetchInventoryFolder(cofId)
                assertEquals(10, session.inventory.value.folders[cofId]?.version)

                // Wear a shirt -> AISv3 bumps COF version to 11 -> UpdateAvatarAppearance receives cof_version = 11
                val shirt = InventoryItem(UUID.randomUUID(), rootId, "SSA Shirt", 5, 18, "", UUID.randomUUID(), flags = WearableType.SHIRT.code)
                assertTrue(session.wearItem(shirt))
                ssaSignal.awaitCondition(what = "SSA UpdateAvatarAppearance call with cof_version 11") { 11 in ssaCalls }

                assertEquals(11, session.inventory.value.folders[cofId]?.version)
                assertEquals(11, ssaCalls.last())
                assertTrue("SSA grids must NOT invoke AgentCachedTexture", sim.cachedTextureQueries.isEmpty())
                assertTrue("Client must NOT send server-only AgentWearablesUpdate", sim.wearablesUpdatesSentByClient.isEmpty())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun legacyGridRunsCachedTextureHandshakeCompositesUploadsAndHandlesRebakeAvatarTextures() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val skinAssetId = UUID.randomUUID()
        val skinTexId = UUID.randomUUID()
        val shirtAssetId = UUID.randomUUID()
        val shirtTexId = UUID.randomUUID()
        val cachedHeadTexId = UUID.randomUUID()
        val uploadBakedCap = "https://sim.legacy.test/cap/upload-baked"
        val uploaderUrl = "https://sim.legacy.test/cap/uploader"
        val viewerAssetCap = "https://sim.legacy.test/cap/viewer-asset"
        val getTextureCap = "https://sim.legacy.test/cap/get-texture"

        val uploadedPayloads = CopyOnWriteArrayList<Pair<UUID, ByteArray>>()
        val skinJ2k = J2kEncoder.encode(
            width = 16,
            height = 16,
            components = 4,
            pixels = ByteArray(16 * 16 * 4) { idx ->
                when (idx % 4) {
                    0 -> 210.toByte()
                    1 -> 170.toByte()
                    2 -> 140.toByte()
                    else -> (-1).toByte()
                }
            },
        ).bytes
        val skinWearableText = """
            LLWearable version 22
            Base Skin
            type 1
            parameters 0
            textures 3
            ${AvatarTextureSlots.HEAD_BODYPAINT} $skinTexId
            ${AvatarTextureSlots.UPPER_BODYPAINT} $skinTexId
            ${AvatarTextureSlots.LOWER_BODYPAINT} $skinTexId
        """.trimIndent().toByteArray()
        val shirtJ2k = J2kEncoder.encode(
            width = 16,
            height = 16,
            components = 4,
            pixels = ByteArray(16 * 16 * 4) { idx ->
                if (idx % 4 == 0) {
                    200.toByte()
                } else if (idx % 4 == 3) {
                    (-1).toByte()
                } else {
                    40.toByte()
                }
            },
        ).bytes
        val shirtWearableText = """
            LLWearable version 22
            Red Legacy Shirt
            type 4
            parameters 0
            textures 2
            ${AvatarTextureSlots.UPPER_SHIRT} $shirtTexId
            ${AvatarTextureSlots.LOWER_PANTS} ${Messages.NULL_UUID}
        """.trimIndent().toByteArray()

        // Verify canonical parser extracts wearable texture slots including NULL_UUID
        val parsedWearable = LLWearable.parse(shirtWearableText)
        assertEquals(shirtTexId, parsedWearable.textures[AvatarTextureSlots.UPPER_SHIRT])
        assertEquals(Messages.NULL_UUID, parsedWearable.textures[AvatarTextureSlots.LOWER_PANTS])

        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when {
                url.contains("bodypart_id=$skinAssetId") -> HttpResponse(200, skinWearableText)
                url.contains("clothing_id=$shirtAssetId") -> HttpResponse(200, shirtWearableText)
                url.contains("texture_id=$skinTexId") -> HttpResponse(200, skinJ2k)
                url.contains("texture_id=$shirtTexId") -> HttpResponse(200, shirtJ2k)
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
                uploadBakedCap -> {
                    val xml = Llsd.toXml(mapOf("state" to "upload", "uploader" to uploaderUrl))
                    HttpResponse(200, xml.toByteArray())
                }

                uploaderUrl -> {
                    // Verify uploaded bytes are a valid J2K codestream decodable by J2kDecoder
                    val dec = J2kDecoder.decode(body)
                    assertTrue(dec.width > 0 && dec.height > 0)
                    val newAsset = UUID.randomUUID()
                    uploadedPayloads += newAsset to body
                    val xml = Llsd.toXml(mapOf("state" to "complete", "new_asset" to newAsset))
                    HttpResponse(200, xml.toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        // Legacy sim answers AgentCachedTexture: cache hit for HEAD (0), cache miss (NULL_UUID) for all others
        BakingFakeSim(
            onCachedTexture = { sim, serial, items ->
                val entries = items.map { (idx, _) ->
                    val tex = if (idx == BakedTextureLayer.HEAD.bakeIndex) cachedHeadTexId else Messages.NULL_UUID
                    Incoming.CachedTextureEntry(textureIndex = idx, textureId = tex, hostName = "sim.legacy.test")
                }
                sim.inject(Messages.agentCachedTextureResponse(sim.agent, sim.sessionId, serial, entries))
            },
        ).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId))
                awaitInitialWearablesSynced(sim, session)
                injectCaps(
                    session,
                    mapOf(
                        "UploadBakedTexture" to uploadBakedCap,
                        "ViewerAsset" to viewerAssetCap,
                        "GetTexture" to getTextureCap,
                    ),
                )
                setInventoryItems(session, mapOf(cofId to emptyList()))

                val skin = InventoryItem(UUID.randomUUID(), rootId, "Base Skin", 13, 18, "", skinAssetId, flags = WearableType.SKIN.code)
                val shirt = InventoryItem(UUID.randomUUID(), rootId, "Red Legacy Shirt", 5, 18, "", shirtAssetId, flags = WearableType.SHIRT.code)
                val beforeWearCount = sim.appearancePackets.size
                assertTrue(session.wearItem(skin))
                assertTrue(session.wearItem(shirt))

                sim.activitySignal.awaitCondition(what = "baked AgentSetAppearance") {
                    sim.appearancePackets.drop(beforeWearCount).any { it.wearableData.isNotEmpty() } &&
                        uploadedPayloads.size >= 2
                }

                assertTrue("Legacy grid must send AgentCachedTexture", sim.cachedTextureQueries.isNotEmpty())
                assertTrue("Client must NOT send server-only AgentWearablesUpdate", sim.wearablesUpdatesSentByClient.isEmpty())

                val app = sim.appearancePackets.last()
                val expectedWearableDataIndices = BakedTextureLayer.entries
                    .filter { it != BakedTextureLayer.EYES && it != BakedTextureLayer.HAIR }
                    .map { it.bakeIndex }
                    .toSet()
                assertEquals(expectedWearableDataIndices, app.wearableData.map { it.first }.toSet())
                assertTrue("WearableData cache hashes must be non-null", app.wearableData.all { it.second != Messages.NULL_UUID })
                assertTrue("TextureEntry must be non-empty", app.textureEntry.isNotEmpty())

                val te = TextureEntry.parse(app.textureEntry)
                assertNotNull(te)
                // HEAD (0) was a cache hit -> preserved cachedHeadTexId
                assertEquals(cachedHeadTexId, te!!.face(AvatarTextureSlots.HEAD_BAKED).textureId)
                // UPPER (1) was a cache miss -> composited & uploaded
                val upperBakedId = te.face(AvatarTextureSlots.UPPER_BAKED).textureId
                assertNotEquals(Messages.NULL_UUID, upperBakedId)
                assertTrue("Uploaded baked textures must contain upper body bake", uploadedPayloads.any { it.first == upperBakedId })
                assertEquals(AvatarTextureSlots.IMG_INVISIBLE, te.face(AvatarTextureSlots.SKIRT_BAKED).textureId)
                // Non-BoM avatar: BoM-only channels (6..10) must be IMG_INVISIBLE with zero extra uploads.
                assertEquals(AvatarTextureSlots.IMG_INVISIBLE, te.face(AvatarTextureSlots.LEFTARM_BAKED).textureId)
                assertEquals(AvatarTextureSlots.IMG_INVISIBLE, te.face(AvatarTextureSlots.LEFTLEG_BAKED).textureId)
                assertEquals(AvatarTextureSlots.IMG_INVISIBLE, te.face(AvatarTextureSlots.AUX1_BAKED).textureId)
                assertEquals(AvatarTextureSlots.IMG_INVISIBLE, te.face(AvatarTextureSlots.AUX2_BAKED).textureId)
                assertEquals(AvatarTextureSlots.IMG_INVISIBLE, te.face(AvatarTextureSlots.AUX3_BAKED).textureId)
                // Only 2 classic cache-miss layers with worn inputs (UPPER, LOWER) should be uploaded; HEAD hit cache, unworn EYES/HAIR/SKIRT + 6..10 skipped.
                assertEquals(2, uploadedPayloads.size)

                // Now simulate simulator sending RebakeAvatarTextures (Low 87) for the cached HEAD texture
                val priorAppearanceCount = sim.appearancePackets.size
                val priorUploadCount = uploadedPayloads.size
                sim.inject(Messages.rebakeAvatarTextures(cachedHeadTexId))

                sim.activitySignal.awaitCondition(what = "rebaked AgentSetAppearance") {
                    sim.appearancePackets.size > priorAppearanceCount
                }
                assertTrue("RebakeAvatarTextures must trigger re-upload of requested baked texture", uploadedPayloads.size > priorUploadCount)
                val rebakedTe = TextureEntry.parse(sim.appearancePackets.last().textureEntry)!!
                val newHeadId = rebakedTe.face(AvatarTextureSlots.HEAD_BAKED).textureId
                assertNotEquals("Rebaked HEAD texture must replace the invalidated cached texture", cachedHeadTexId, newHeadId)
                assertTrue("Rebaked HEAD texture must come from a fresh upload", uploadedPayloads.any { it.first == newHeadId })
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun bakedTextureLayerCoversAll11ChannelsAndLegacyBakeHasherBumpsVersionPrefix() {
        assertEquals(11, BakedTextureLayer.entries.size)
        assertEquals((0..10).toList(), BakedTextureLayer.entries.map { it.bakeIndex })
        for (layer in BakedTextureLayer.entries) {
            assertEquals(AvatarTextureSlots.bakedIndexToSlot(layer.bakeIndex), layer.textureEntrySlot)
            assertTrue("${layer.name} must include WearableType.UNIVERSAL", WearableType.UNIVERSAL in layer.contributingWearables)
            assertEquals(layer.bakeIndex >= 6, layer.isBomOnly)
        }
        assertEquals("linkpoint-legacy-bake-v2", LegacyBakeHasher.HASH_VERSION_PREFIX)
        val hashes = LegacyBakeHasher.computeAllHashes(emptyMap(), VisualParams.defaultParams())
        assertEquals((0..10).toList(), hashes.map { it.first })
    }

    @Test
    fun legacyBakingCompositesClothingTattooAlphaAndUniversalOntoExactRegionsAndBakesBomOnDemand() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val uploadBakedCap = "https://sim.legacy.test/cap/upload-baked"
        val uploaderUrl = "https://sim.legacy.test/cap/uploader"
        val viewerAssetCap = "https://sim.legacy.test/cap/viewer-asset"
        val getTextureCap = "https://sim.legacy.test/cap/get-texture"

        fun solidJ2k(r: Int, g: Int, b: Int, a: Int): ByteArray = J2kEncoder.encode(
            width = 16,
            height = 16,
            components = 4,
            pixels = ByteArray(16 * 16 * 4) { idx ->
                when (idx % 4) {
                    0 -> r.toByte()
                    1 -> g.toByte()
                    2 -> b.toByte()
                    else -> a.toByte()
                }
            },
        ).bytes

        fun wearableBytes(name: String, type: WearableType, textures: Map<Int, UUID>): ByteArray = buildString {
            append("LLWearable version 22\n")
            append(name).append('\n')
            append("type ").append(type.code).append('\n')
            append("parameters 0\n")
            append("textures ").append(textures.size).append('\n')
            for ((slot, id) in textures) {
                append(slot).append(' ').append(id).append('\n')
            }
        }.toByteArray()

        // Distinct solid colors per wearable slot to verify exact target baked channel compositing.
        val jacketAssetId = UUID.randomUUID()
        val upperJacketTexId = UUID.randomUUID()
        val lowerJacketTexId = UUID.randomUUID()
        val glovesAssetId = UUID.randomUUID()
        val glovesTexId = UUID.randomUUID()
        val undershirtAssetId = UUID.randomUUID()
        val undershirtTexId = UUID.randomUUID()
        val underpantsAssetId = UUID.randomUUID()
        val underpantsTexId = UUID.randomUUID()
        val socksAssetId = UUID.randomUUID()
        val socksTexId = UUID.randomUUID()
        val tattooAssetId = UUID.randomUUID()
        val headTattooTexId = UUID.randomUUID()
        val alphaAssetId = UUID.randomUUID()
        val hairAlphaTexId = UUID.randomUUID()
        val universalAssetId = UUID.randomUUID()
        val leftArmUniTexId = UUID.randomUUID()
        val aux2UniTexId = UUID.randomUUID()

        val wearableAssets = mapOf(
            jacketAssetId to wearableBytes(
                "Two-Tone Jacket",
                WearableType.JACKET,
                mapOf(
                    AvatarTextureSlots.UPPER_JACKET to upperJacketTexId,
                    AvatarTextureSlots.LOWER_JACKET to lowerJacketTexId,
                ),
            ),
            glovesAssetId to wearableBytes(
                "Gloves",
                WearableType.GLOVES,
                mapOf(AvatarTextureSlots.UPPER_GLOVES to glovesTexId),
            ),
            undershirtAssetId to wearableBytes(
                "Undershirt",
                WearableType.UNDERSHIRT,
                mapOf(AvatarTextureSlots.UPPER_UNDERSHIRT to undershirtTexId),
            ),
            underpantsAssetId to wearableBytes(
                "Underpants",
                WearableType.UNDERPANTS,
                mapOf(AvatarTextureSlots.LOWER_UNDERPANTS to underpantsTexId),
            ),
            socksAssetId to wearableBytes(
                "Socks",
                WearableType.SOCKS,
                mapOf(AvatarTextureSlots.LOWER_SOCKS to socksTexId),
            ),
            tattooAssetId to wearableBytes(
                "Head Tattoo",
                WearableType.TATTOO,
                mapOf(AvatarTextureSlots.HEAD_TATTOO to headTattooTexId),
            ),
            alphaAssetId to wearableBytes(
                "Hair Alpha",
                WearableType.ALPHA,
                mapOf(AvatarTextureSlots.HAIR_ALPHA to hairAlphaTexId),
            ),
            universalAssetId to wearableBytes(
                "BoM Universal",
                WearableType.UNIVERSAL,
                mapOf(
                    AvatarTextureSlots.LEFT_ARM_UNIVERSAL_TATTOO to leftArmUniTexId,
                    AvatarTextureSlots.AUX2_UNIVERSAL_TATTOO to aux2UniTexId,
                ),
            ),
        )

        val textureAssets = mapOf(
            // UPPER: jacket (topmost opaque clothing layer on UPPER) -> (180, 30, 40, 255)
            undershirtTexId to solidJ2k(10, 20, 30, 255),
            glovesTexId to solidJ2k(20, 40, 60, 255),
            upperJacketTexId to solidJ2k(180, 30, 40, 255),
            // LOWER: jacket (topmost opaque clothing layer on LOWER) -> (30, 170, 50, 255)
            underpantsTexId to solidJ2k(15, 25, 35, 255),
            socksTexId to solidJ2k(25, 35, 45, 255),
            lowerJacketTexId to solidJ2k(30, 170, 50, 255),
            // HEAD: opaque tattoo -> (40, 50, 190, 255)
            headTattooTexId to solidJ2k(40, 50, 190, 255),
            // HAIR: alpha mask with alpha=0 -> makes HAIR_BAKED fully transparent (alpha=0)
            hairAlphaTexId to solidJ2k(255, 255, 255, 0),
            // BoM LEFTARM (6): (210, 120, 15, 255)
            leftArmUniTexId to solidJ2k(210, 120, 15, 255),
            // BoM AUX2 (9): (125, 20, 205, 255)
            aux2UniTexId to solidJ2k(125, 20, 205, 255),
        )

        val fetchedTextureIds = CopyOnWriteArrayList<UUID>()
        val uploadedById = java.util.concurrent.ConcurrentHashMap<UUID, J2kImage>()
        val uploadCount = AtomicInteger(0)

        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
                for ((assetId, bytes) in wearableAssets) {
                    if (url.contains("clothing_id=$assetId")) return HttpResponse(200, bytes)
                }
                for ((texId, bytes) in textureAssets) {
                    if (url.contains("texture_id=$texId")) {
                        fetchedTextureIds += texId
                        return HttpResponse(200, bytes)
                    }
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
                uploadBakedCap -> {
                    val xml = Llsd.toXml(mapOf("state" to "upload", "uploader" to uploaderUrl))
                    HttpResponse(200, xml.toByteArray())
                }

                uploaderUrl -> {
                    val dec = J2kDecoder.decode(body)
                    val newAsset = UUID.randomUUID()
                    uploadedById[newAsset] = dec
                    uploadCount.incrementAndGet()
                    val xml = Llsd.toXml(mapOf("state" to "complete", "new_asset" to newAsset))
                    HttpResponse(200, xml.toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        BakingFakeSim(
            onCachedTexture = { sim, serial, items ->
                val entries = items.map { (idx, _) ->
                    Incoming.CachedTextureEntry(textureIndex = idx, textureId = Messages.NULL_UUID, hostName = "sim.legacy.test")
                }
                sim.inject(Messages.agentCachedTextureResponse(sim.agent, sim.sessionId, serial, entries))
            },
        ).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId))
                awaitInitialWearablesSynced(sim, session)
                injectCaps(
                    session,
                    mapOf(
                        "UploadBakedTexture" to uploadBakedCap,
                        "ViewerAsset" to viewerAssetCap,
                        "GetTexture" to getTextureCap,
                    ),
                )
                setInventoryItems(session, mapOf(cofId to emptyList()))

                val wearItems = listOf(
                    InventoryItem(UUID.randomUUID(), rootId, "Two-Tone Jacket", 5, 18, "", jacketAssetId, flags = WearableType.JACKET.code),
                    InventoryItem(UUID.randomUUID(), rootId, "Gloves", 5, 18, "", glovesAssetId, flags = WearableType.GLOVES.code),
                    InventoryItem(UUID.randomUUID(), rootId, "Undershirt", 5, 18, "", undershirtAssetId, flags = WearableType.UNDERSHIRT.code),
                    InventoryItem(UUID.randomUUID(), rootId, "Underpants", 5, 18, "", underpantsAssetId, flags = WearableType.UNDERPANTS.code),
                    InventoryItem(UUID.randomUUID(), rootId, "Socks", 5, 18, "", socksAssetId, flags = WearableType.SOCKS.code),
                    InventoryItem(UUID.randomUUID(), rootId, "Head Tattoo", 5, 18, "", tattooAssetId, flags = WearableType.TATTOO.code),
                    InventoryItem(UUID.randomUUID(), rootId, "Hair Alpha", 5, 18, "", alphaAssetId, flags = WearableType.ALPHA.code),
                    InventoryItem(UUID.randomUUID(), rootId, "BoM Universal", 5, 18, "", universalAssetId, flags = WearableType.UNIVERSAL.code),
                )
                for (item in wearItems) {
                    assertTrue(session.wearItem(item))
                }

                // Wait for the final bake containing all wearables (including universal BoM LEFTARM & AUX2).
                sim.activitySignal.awaitCondition(what = "final BoM AgentSetAppearance") {
                    val last = sim.appearancePackets.lastOrNull() ?: return@awaitCondition false
                    val te = TextureEntry.parse(last.textureEntry) ?: return@awaitCondition false
                    val leftArmId = te.face(AvatarTextureSlots.LEFTARM_BAKED).textureId
                    val aux2Id = te.face(AvatarTextureSlots.AUX2_BAKED).textureId
                    uploadedById.containsKey(leftArmId) && uploadedById.containsKey(aux2Id)
                }

                val app = sim.appearancePackets.last()
                val expectedWearableDataIndices = BakedTextureLayer.entries
                    .filter { it != BakedTextureLayer.EYES }
                    .map { it.bakeIndex }
                    .toSet()
                assertEquals(expectedWearableDataIndices, app.wearableData.map { it.first }.toSet())
                val te = TextureEntry.parse(app.textureEntry)!!

                // Every wearable texture across jacket, gloves, undershirt, underpants, socks, tattoo, alpha, and universal was fetched.
                for (expectedTexId in textureAssets.keys) {
                    assertTrue("Expected wearable texture $expectedTexId to be fetched during legacy bake", expectedTexId in fetchedTextureIds)
                }

                // Verify composited pixel colors on each target baked region.
                fun firstPixelRgba(bakedSlot: Int): List<Int> {
                    val texId = te.face(bakedSlot).textureId
                    val img = uploadedById[texId]
                    assertNotNull("Expected uploaded baked image for slot $bakedSlot", img)
                    return listOf(
                        img!!.data[0].toInt() and 0xFF,
                        img.data[1].toInt() and 0xFF,
                        img.data[2].toInt() and 0xFF,
                        img.data[3].toInt() and 0xFF,
                    )
                }

                assertEquals(listOf(40, 50, 190, 255), firstPixelRgba(AvatarTextureSlots.HEAD_BAKED))
                assertEquals(listOf(180, 30, 40, 255), firstPixelRgba(AvatarTextureSlots.UPPER_BAKED))
                assertEquals(listOf(30, 170, 50, 255), firstPixelRgba(AvatarTextureSlots.LOWER_BAKED))
                assertEquals(0, firstPixelRgba(AvatarTextureSlots.HAIR_BAKED)[3])
                assertEquals(listOf(210, 120, 15, 255), firstPixelRgba(AvatarTextureSlots.LEFTARM_BAKED))
                assertEquals(listOf(125, 20, 205, 255), firstPixelRgba(AvatarTextureSlots.AUX2_BAKED))

                // Empty BoM channels (LEFTLEG, AUX1, AUX3) and unworn SKIRT must be IMG_INVISIBLE without uploads.
                assertEquals(AvatarTextureSlots.IMG_INVISIBLE, te.face(AvatarTextureSlots.SKIRT_BAKED).textureId)
                assertEquals(AvatarTextureSlots.IMG_INVISIBLE, te.face(AvatarTextureSlots.LEFTLEG_BAKED).textureId)
                assertEquals(AvatarTextureSlots.IMG_INVISIBLE, te.face(AvatarTextureSlots.AUX1_BAKED).textureId)
                assertEquals(AvatarTextureSlots.IMG_INVISIBLE, te.face(AvatarTextureSlots.AUX3_BAKED).textureId)

                // Verify RebakeAvatarTextures matches and rebakes a BoM channel (LEFTARM = bakeIndex 6).
                val oldLeftArmId = te.face(AvatarTextureSlots.LEFTARM_BAKED).textureId
                val priorAppearanceCount = sim.appearancePackets.size
                sim.inject(Messages.rebakeAvatarTextures(oldLeftArmId))

                sim.activitySignal.awaitCondition(what = "rebaked BoM LEFTARM AgentSetAppearance") {
                    sim.appearancePackets.size > priorAppearanceCount
                }
                val rebakedTe = TextureEntry.parse(sim.appearancePackets.last().textureEntry)!!
                val newLeftArmId = rebakedTe.face(AvatarTextureSlots.LEFTARM_BAKED).textureId
                assertNotEquals("RebakeAvatarTextures must re-upload BoM LEFTARM channel", oldLeftArmId, newLeftArmId)
                assertTrue("Rebaked LEFTARM must be freshly uploaded", uploadedById.containsKey(newLeftArmId))
                assertEquals(AvatarTextureSlots.IMG_INVISIBLE, rebakedTe.face(AvatarTextureSlots.LEFTLEG_BAKED).textureId)
                assertEquals(AvatarTextureSlots.IMG_INVISIBLE, rebakedTe.face(AvatarTextureSlots.AUX1_BAKED).textureId)
                assertEquals(AvatarTextureSlots.IMG_INVISIBLE, rebakedTe.face(AvatarTextureSlots.AUX3_BAKED).textureId)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun failedLegacyBakeUploadsNeverPoisonLastBakedTexturesOrAgentSetAppearanceAndSetRetryableFailure() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val skinAssetId = UUID.randomUUID()
        val shirtAssetId = UUID.randomUUID()
        val priorUpperBakedId = UUID.randomUUID()
        val cachedHeadTexId = UUID.randomUUID()
        val uploadBakedCap = "https://sim.legacy.test/cap/upload-baked"
        val newFileCap = "https://sim.legacy.test/cap/new-file"
        val paidUploaderUrl = "https://sim.legacy.test/cap/paid-uploader"
        val paidUploadConfirmed = AtomicInteger(0)

        val secureSessionId = UUID.randomUUID()
        val newFileCapCalls = AtomicInteger(0)
        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = when (url) {
                uploadBakedCap -> HttpResponse(503, ByteArray(0))

                newFileCap -> {
                    newFileCapCalls.incrementAndGet()
                    // Reject paid fallback quotes (uploadPrice > 0) so currency is never charged
                    val xml = Llsd.toXml(
                        mapOf(
                            "state" to "upload",
                            "uploader" to paidUploaderUrl,
                            "upload_price" to 10,
                        ),
                    )
                    HttpResponse(200, xml.toByteArray())
                }

                paidUploaderUrl -> {
                    paidUploadConfirmed.incrementAndGet()
                    HttpResponse(200, Llsd.toXml(mapOf("state" to "complete", "new_asset" to UUID.randomUUID())).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        // HEAD is a cache hit; UPPER (and others) miss cache and fail upload
        BakingFakeSim(
            onCachedTexture = { sim, serial, items ->
                val entries = items.map { (idx, _) ->
                    val tex = if (idx == BakedTextureLayer.HEAD.bakeIndex) cachedHeadTexId else Messages.NULL_UUID
                    Incoming.CachedTextureEntry(textureIndex = idx, textureId = tex, hostName = "sim.legacy.test")
                }
                sim.inject(Messages.agentCachedTextureResponse(sim.agent, sim.sessionId, serial, entries))
            },
            onAssetUploadDetailed = { sim, req ->
                val derivedAsset = UdpAssetUploader.deriveAssetId(req.transactionId, secureSessionId)
                val reply = WireWriter().uuid(derivedAsset).u8(req.assetType).bool(false).toByteArray()
                sim.inject(Outgoing(Msg.AssetUploadComplete, reply, true))
            },
        ).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, secureSessionId = secureSessionId))
                awaitInitialLegacyAppearancePacket(sim, session)
                injectCaps(
                    session,
                    mapOf(
                        "UploadBakedTexture" to uploadBakedCap,
                        "NewFileAgentInventory" to newFileCap,
                    ),
                )
                setInventoryItems(session, mapOf(cofId to emptyList()))

                // Seed a valid prior baked UUID for UPPER so we can verify it is preserved on failure
                val lastBakedField = ViewerSession::class.java.getDeclaredField("lastBakedTextures")
                lastBakedField.isAccessible = true
                @Suppress("UNCHECKED_CAST")
                val lastBakedMap = lastBakedField.get(session) as java.util.concurrent.ConcurrentHashMap<Int, UUID>
                lastBakedMap[BakedTextureLayer.UPPER.bakeIndex] = priorUpperBakedId

                val skin = InventoryItem(UUID.randomUUID(), rootId, "Base Skin", 13, 18, "", skinAssetId, flags = WearableType.SKIN.code)
                val shirt = InventoryItem(UUID.randomUUID(), rootId, "Shirt", 5, 18, "", shirtAssetId, flags = WearableType.SHIRT.code)
                val beforeWearCachedQueries = sim.cachedTextureQueries.size
                val beforeWearAppearanceCount = sim.appearancePackets.size
                assertTrue(session.wearItem(skin))
                assertTrue(session.wearItem(shirt))

                sim.activitySignal.awaitCondition(what = "AgentCachedTexture query") {
                    sim.cachedTextureQueries.size > beforeWearCachedQueries
                }
                val _ = session.appearanceSyncState.awaitState(what = "AppearanceSyncState.Failed") {
                    it is app.linkpoint.core.model.AppearanceSyncState.Failed
                }
                sim.activitySignal.awaitCondition(what = "post-failure AgentSetAppearance") {
                    sim.appearancePackets.size > beforeWearAppearanceCount
                }

                val syncState = session.appearanceSyncState.value
                assertTrue("Expected retryable Failed state, got $syncState", syncState is app.linkpoint.core.model.AppearanceSyncState.Failed)
                assertTrue("Failed state must be retryable", (syncState as app.linkpoint.core.model.AppearanceSyncState.Failed).retryable)
                assertEquals("NewFileAgentInventory must never be called for legacy bakes", 0, newFileCapCalls.get())
                assertEquals("Paid NewFileAgentInventory upload must never be confirmed", 0, paidUploadConfirmed.get())

                // Compute the MD5 cache hashes that would have been used as fallbackHashId
                val queriedHashes = sim.cachedTextureQueries.last().second.toMap()
                val upperHash = queriedHashes[BakedTextureLayer.UPPER.bakeIndex]
                val lowerHash = queriedHashes[BakedTextureLayer.LOWER.bakeIndex]
                assertNotNull(upperHash)
                assertNotNull(lowerHash)

                // Prior valid UPPER baked UUID must be preserved; failed channels must never store MD5 cache hashes
                assertEquals(priorUpperBakedId, lastBakedMap[BakedTextureLayer.UPPER.bakeIndex])
                assertNotEquals(upperHash, lastBakedMap[BakedTextureLayer.UPPER.bakeIndex])
                assertEquals(null, lastBakedMap[BakedTextureLayer.LOWER.bakeIndex])

                // Any AgentSetAppearance packet sent must preserve valid slots and never contain fallbackHashId
                assertTrue(sim.appearancePackets.isNotEmpty())
                val te = TextureEntry.parse(sim.appearancePackets.last().textureEntry)!!
                assertEquals(cachedHeadTexId, te.face(AvatarTextureSlots.HEAD_BAKED).textureId)
                assertEquals(priorUpperBakedId, te.face(AvatarTextureSlots.UPPER_BAKED).textureId)
                assertNotEquals(upperHash, te.face(AvatarTextureSlots.UPPER_BAKED).textureId)
                assertNotEquals(lowerHash, te.face(AvatarTextureSlots.LOWER_BAKED).textureId)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun savingEditedWearableOnNonSsaGridRebakesAndOverwritesStaleBakedTextureEntrySlot() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val shirtItemId = UUID.randomUUID()
        val oldShirtAssetId = UUID.randomUUID()
        val secureSessionId = UUID.randomUUID()
        val uploadedShirtAssetId = AtomicReference<UUID?>(null)
        val shirtTexId = UUID.randomUUID()
        val staleUpperBakeId = UUID.randomUUID()
        val cachedHeadId = UUID.randomUUID()
        val cachedLowerId = UUID.randomUUID()
        val cachedEyesId = UUID.randomUUID()
        val cachedHairId = UUID.randomUUID()
        val freshUpperBakeId = UUID.randomUUID()

        val uploadBakedCap = "https://sim.legacy.test/cap/upload-baked"
        val bakedUploaderUrl = "https://sim.legacy.test/cap/baked-uploader"
        val viewerAssetCap = "https://sim.legacy.test/cap/viewer-asset"
        val getTextureCap = "https://sim.legacy.test/cap/get-texture"

        val whiteShirtJ2k = J2kEncoder.encode(
            width = 16,
            height = 16,
            components = 4,
            pixels = ByteArray(16 * 16 * 4) { (-1).toByte() },
        ).bytes
        val latestSavedWearableBytes = AtomicReference(ByteArray(0))
        val uploadedBakedIds = CopyOnWriteArrayList<UUID>()

        val uploadedBakedPayloads = CopyOnWriteArrayList<Pair<UUID, ByteArray>>()
        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when {
                uploadedShirtAssetId.get()?.let { url.contains("clothing_id=$it") } == true -> HttpResponse(200, latestSavedWearableBytes.get())
                url.contains("texture_id=$shirtTexId") -> HttpResponse(200, whiteShirtJ2k)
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
                uploadBakedCap -> {
                    val xml = Llsd.toXml(mapOf("state" to "upload", "uploader" to bakedUploaderUrl))
                    HttpResponse(200, xml.toByteArray())
                }

                bakedUploaderUrl -> {
                    val decoded = J2kDecoder.decode(body)
                    assertTrue(decoded.width > 0 && decoded.height > 0)
                    uploadedBakedIds += freshUpperBakeId
                    uploadedBakedPayloads += freshUpperBakeId to body.copyOf()
                    val xml = Llsd.toXml(mapOf("state" to "complete", "new_asset" to freshUpperBakeId))
                    HttpResponse(200, xml.toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        // Simulator returns staleUpperBakeId in cache even for UPPER, so forced rebake must ignore cache for UPPER
        BakingFakeSim(
            onCachedTexture = { sim, serial, items ->
                val entries = items.map { (idx, _) ->
                    val tex = when (idx) {
                        BakedTextureLayer.HEAD.bakeIndex -> cachedHeadId
                        BakedTextureLayer.UPPER.bakeIndex -> staleUpperBakeId
                        BakedTextureLayer.LOWER.bakeIndex -> cachedLowerId
                        BakedTextureLayer.EYES.bakeIndex -> cachedEyesId
                        BakedTextureLayer.HAIR.bakeIndex -> cachedHairId
                        else -> Messages.NULL_UUID
                    }
                    Incoming.CachedTextureEntry(textureIndex = idx, textureId = tex, hostName = "sim.legacy.test")
                }
                sim.inject(Messages.agentCachedTextureResponse(sim.agent, sim.sessionId, serial, entries))
            },
            onAssetUpload = { sim, txId, assetType, payload ->
                val derivedAsset = UdpAssetUploader.deriveAssetId(txId, secureSessionId)
                latestSavedWearableBytes.set(payload.copyOf())
                uploadedShirtAssetId.set(derivedAsset)
                sim.lastUploadedAssetId = derivedAsset
                val reply = WireWriter().uuid(derivedAsset).u8(assetType).bool(true).toByteArray()
                sim.inject(Outgoing(Msg.AssetUploadComplete, reply, true))
            },
        ).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, secureSessionId = secureSessionId))
                injectCaps(
                    session,
                    mapOf(
                        "UploadBakedTexture" to uploadBakedCap,
                        "ViewerAsset" to viewerAssetCap,
                        "GetTexture" to getTextureCap,
                    ),
                )
                val shirtItem = InventoryItem(
                    id = shirtItemId,
                    parentId = rootId,
                    name = "Tinted Shirt",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = oldShirtAssetId,
                    flags = WearableType.SHIRT.code,
                    baseMask = InventoryItem.PERM_ALL,
                    ownerMask = InventoryItem.PERM_ALL,
                )
                setInventoryItems(session, mapOf(rootId to listOf(shirtItem), cofId to emptyList()))

                // Wait for initial AgentWearablesRequest -> AgentWearablesUpdate handshake to settle before wearing shirt
                awaitInitialWearablesSynced(sim, session)
                val initialPackets = sim.appearancePackets.size
                assertTrue(session.wearItem(shirtItem))
                sim.activitySignal.awaitCondition(what = "AgentSetAppearance after wearing shirt") {
                    sim.appearancePackets.size > initialPackets
                }
                uploadedBakedIds.clear()
                uploadedBakedPayloads.clear()

                // Seed an existing scene AvatarAppearance with a non-unset stale UPPER_BAKED slot
                val staleTeBytes = AvatarLayerCompositor.buildBakedTextureEntry(
                    mapOf(
                        BakedTextureLayer.HEAD.bakeIndex to cachedHeadId,
                        BakedTextureLayer.UPPER.bakeIndex to staleUpperBakeId,
                        BakedTextureLayer.LOWER.bakeIndex to cachedLowerId,
                        BakedTextureLayer.EYES.bakeIndex to cachedEyesId,
                        BakedTextureLayer.HAIR.bakeIndex to cachedHairId,
                    ),
                    hasSkirt = false,
                ).serialize()
                session.scene.applyAvatarAppearance(
                    avatarId = sim.agent,
                    textureEntryBytes = staleTeBytes,
                    visualParams = VisualParams.defaultParams(),
                    appearanceVersion = 1,
                    cofVersion = 1,
                    hoverHeight = Vec3.ZERO,
                )

                val editedShirt = app.linkpoint.core.scene.LLWearable(
                    version = 22,
                    name = "Tinted Shirt",
                    typeCode = WearableType.SHIRT.code,
                    parameters = mapOf(803 to 0.5f, 804 to 0.25f, 805 to 0.75f),
                    textures = mapOf(AvatarTextureSlots.UPPER_SHIRT to shirtTexId),
                )
                val beforeSavePackets = sim.appearancePackets.size
                val savedAsset = session.saveWearableInPlace(WearableType.SHIRT, editedShirt)
                assertNotNull("Expected UDP AssetUploadRequest for edited wearable", uploadedShirtAssetId.get())
                assertEquals(uploadedShirtAssetId.get(), savedAsset)

                assertTrue("Expected legacy bake upload for edited shirt", uploadedBakedIds.contains(freshUpperBakeId))
                sim.activitySignal.awaitCondition(what = "AgentSetAppearance after wearable save") {
                    sim.appearancePackets.size > beforeSavePackets
                }
                assertTrue("Expected AgentSetAppearance packet after wearable save", sim.appearancePackets.size > beforeSavePackets)
                val teAfterSave = TextureEntry.parse(sim.appearancePackets.last().textureEntry)!!
                assertEquals(
                    "UPPER_BAKED must be replaced with freshly uploaded baked UUID",
                    freshUpperBakeId,
                    teAfterSave.face(AvatarTextureSlots.UPPER_BAKED).textureId,
                )
                assertTrue(session.appearanceSyncState.value is app.linkpoint.core.model.AppearanceSyncState.Succeeded)

                // Verify the uploaded baked UPPER J2K reflects the white shirt multiplied by tint (0.5, 0.25, 0.75)
                val bakedImg = J2kDecoder.decode(uploadedBakedPayloads.last().second)
                assertEquals(128, bakedImg.data[0].toInt() and 0xFF)
                assertEquals(64, bakedImg.data[1].toInt() and 0xFF)
                assertEquals(191, bakedImg.data[2].toInt() and 0xFF)

                // Also verify buildAppearanceTextureEntry / sendAgentSetAppearance overwrites stale non-unset slot in scene TE
                val sendMethod = ViewerSession::class.java.getDeclaredMethod("sendAgentSetAppearance", ByteArray::class.java)
                sendMethod.isAccessible = true
                val beforeCount = sim.appearancePackets.size
                sendMethod.invoke(session, null)
                sim.activitySignal.awaitCondition(what = "AgentSetAppearance after direct send") {
                    sim.appearancePackets.size > beforeCount
                }
                val teAfterDirectSend = TextureEntry.parse(sim.appearancePackets.last().textureEntry)!!
                assertEquals(
                    "sendAgentSetAppearance must overwrite stale non-unset UPPER_BAKED slot with newer lastBakedTextures UUID",
                    freshUpperBakeId,
                    teAfterDirectSend.face(AvatarTextureSlots.UPPER_BAKED).textureId,
                )
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun compositorAppliesWearableRgbTintBeforeAlphaBlending() {
        val wearableText = """
            LLWearable version 22
            Tinted Shirt
            type 4
            parameters 3
            803 0.5000
            804 0.2500
            805 1.0000
            textures 0
        """.trimIndent()
        val parsed = LLWearable.parse(wearableText)
        val (tr, tg, tb) = AvatarLayerCompositor.extractWearableTint(WearableType.SHIRT, parsed.parameters)
        assertEquals(0.5f, tr, 0.001f)
        assertEquals(0.25f, tg, 0.001f)
        assertEquals(1.0f, tb, 0.001f)

        // Opaque 200x200x200 white-ish layer tinted by (0.5, 0.25, 1.0) -> (100, 50, 200)
        val pixels = ByteArray(16 * 16 * 4) { idx ->
            when (idx % 4) {
                3 -> (-1).toByte()
                else -> 200.toByte()
            }
        }
        val img = J2kImage(width = 16, height = 16, components = 4, data = pixels)
        val out = AvatarLayerCompositor.compositeToRgba(
            layer = BakedTextureLayer.UPPER,
            inputs = listOf(AvatarLayerCompositor.LayerInput(img, isAlphaMask = false, tintR = tr, tintG = tg, tintB = tb)),
            bakeSize = 16,
        )
        assertEquals(100, out[0].toInt() and 0xFF)
        assertEquals(50, out[1].toInt() and 0xFF)
        assertEquals(200, out[2].toInt() and 0xFF)
        assertEquals(255, out[3].toInt() and 0xFF)
    }

    @Test
    fun extractWearableTintUsesCanonicalIdsForAllClothingWearables() {
        val expectedIds = mapOf(
            WearableType.SHIRT to Triple(803, 804, 805),
            WearableType.PANTS to Triple(806, 807, 808),
            WearableType.SHOES to Triple(812, 813, 817),
            WearableType.SOCKS to Triple(818, 819, 820),
            WearableType.JACKET to Triple(834, 835, 836),
            WearableType.GLOVES to Triple(827, 829, 830),
            WearableType.UNDERSHIRT to Triple(821, 822, 823),
            WearableType.UNDERPANTS to Triple(824, 825, 826),
            WearableType.SKIRT to Triple(921, 922, 923),
        )

        for ((wearableType, ids) in expectedIds) {
            assertTrue(
                "$wearableType red tint id=${ids.first} must map to a valid wire index",
                VisualParams.wireIndexForParamId(ids.first) >= 0,
            )
            assertTrue(
                "$wearableType green tint id=${ids.second} must map to a valid wire index",
                VisualParams.wireIndexForParamId(ids.second) >= 0,
            )
            assertTrue(
                "$wearableType blue tint id=${ids.third} must map to a valid wire index",
                VisualParams.wireIndexForParamId(ids.third) >= 0,
            )

            val params = mapOf(
                ids.first to 0.2f,
                ids.second to 0.4f,
                ids.third to 0.6f,
            )
            val (r, g, b) = AvatarLayerCompositor.extractWearableTint(wearableType, params)
            assertEquals("Red tint mismatch for $wearableType", 0.2f, r, 0.0001f)
            assertEquals("Green tint mismatch for $wearableType", 0.4f, g, 0.0001f)
            assertEquals("Blue tint mismatch for $wearableType", 0.6f, b, 0.0001f)
        }

        // Shirt fit parameters 800..802 must not affect shirt tint.
        val shirtFitOnly = mapOf(800 to 0.1f, 801 to 0.2f, 802 to 0.3f)
        assertEquals(
            Triple(1f, 1f, 1f),
            AvatarLayerCompositor.extractWearableTint(WearableType.SHIRT, shirtFitOnly),
        )

        // Tattoo and Universal keep their dedicated tint parameter IDs.
        assertEquals(
            Triple(0.3f, 0.5f, 0.7f),
            AvatarLayerCompositor.extractWearableTint(
                WearableType.TATTOO,
                mapOf(1071 to 0.3f, 1072 to 0.5f, 1073 to 0.7f),
            ),
        )
        assertEquals(
            Triple(0.25f, 0.5f, 0.75f),
            AvatarLayerCompositor.extractWearableTint(
                WearableType.UNIVERSAL,
                mapOf(1200 to 0.25f, 1201 to 0.5f, 1202 to 0.75f),
            ),
        )

        // Missing, non-finite, and out-of-range channel values default to 1f or clamp to 0f..1f.
        assertEquals(
            Triple(0f, 1f, 1f),
            AvatarLayerCompositor.extractWearableTint(
                WearableType.SHIRT,
                mapOf(803 to -0.5f, 804 to Float.NaN, 805 to 1.5f),
            ),
        )
        assertEquals(
            Triple(1f, 0.4f, 1f),
            AvatarLayerCompositor.extractWearableTint(
                WearableType.PANTS,
                mapOf(807 to 0.4f, 808 to Float.POSITIVE_INFINITY),
            ),
        )

        // Non-clothing wearables always return neutral white tint (1f, 1f, 1f).
        val nonClothingTypes = listOf(
            WearableType.SKIN,
            WearableType.HAIR,
            WearableType.EYES,
            WearableType.SHAPE,
            WearableType.ALPHA,
            WearableType.PHYSICS,
        )
        val arbitraryParams = mapOf(803 to 0.1f, 804 to 0.2f, 805 to 0.3f)
        for (wearableType in nonClothingTypes) {
            assertEquals(
                "Non-clothing $wearableType must return neutral tint",
                Triple(1f, 1f, 1f),
                AvatarLayerCompositor.extractWearableTint(wearableType, arbitraryParams),
            )
        }
    }

    @Test
    fun extractWearableTintMatchesVisualParamsClothingTintSliders() {
        val tintSlidersByWearable = VisualParams.CLOTHING_SLIDERS
            .filter { it.label == "Tint Red" || it.label == "Tint Green" || it.label == "Tint Blue" }
            .groupBy { it.wearableType }

        assertTrue(
            "Expected clothing tint sliders in VisualParams.CLOTHING_SLIDERS",
            tintSlidersByWearable.keys.containsAll(listOf(WearableType.SHIRT, WearableType.PANTS, WearableType.SKIRT)),
        )

        for ((wearableType, sliders) in tintSlidersByWearable) {
            val redId = sliders.single { it.label == "Tint Red" }.id
            val greenId = sliders.single { it.label == "Tint Green" }.id
            val blueId = sliders.single { it.label == "Tint Blue" }.id

            val (r, g, b) = AvatarLayerCompositor.extractWearableTint(
                wearableType,
                mapOf(redId to 0.15f, greenId to 0.45f, blueId to 0.85f),
            )
            assertEquals("Red slider ID $redId mismatch for $wearableType", 0.15f, r, 0.0001f)
            assertEquals("Green slider ID $greenId mismatch for $wearableType", 0.45f, g, 0.0001f)
            assertEquals("Blue slider ID $blueId mismatch for $wearableType", 0.85f, b, 0.0001f)
        }

        // Fit sliders in VisualParams.CLOTHING_SLIDERS must not alter extracted tint.
        val fitSlidersByWearable = VisualParams.CLOTHING_SLIDERS
            .filter { it.label != "Tint Red" && it.label != "Tint Green" && it.label != "Tint Blue" }
            .groupBy { it.wearableType }
        for ((wearableType, fitSliders) in fitSlidersByWearable) {
            val fitParams = fitSliders.associate { it.id to 0.25f }
            assertEquals(
                "Fit sliders must not tint $wearableType",
                Triple(1f, 1f, 1f),
                AvatarLayerCompositor.extractWearableTint(wearableType, fitParams),
            )
        }
    }

    @Test
    fun compositorGrayscaleAlphaMaskReducesDestinationAlphaProportionally() {
        // 1-channel grayscale 16x16 mask: col 0 = 0 (black), col 1 = 128 (mid-gray), col 2 = 255 (white)
        val maskData = ByteArray(16 * 16) { idx ->
            when (idx % 16) {
                0 -> 0.toByte()
                1 -> 128.toByte()
                else -> (-1).toByte()
            }
        }
        val maskImg = J2kImage(width = 16, height = 16, components = 1, data = maskData)
        val out = AvatarLayerCompositor.compositeToRgba(
            layer = BakedTextureLayer.UPPER,
            inputs = listOf(AvatarLayerCompositor.LayerInput(maskImg, isAlphaMask = true)),
            bakeSize = 16,
        )
        assertEquals("Black mask pixel must yield alpha 0", 0, out[0 * 4 + 3].toInt() and 0xFF)
        assertEquals("Mid-gray mask pixel must yield alpha 128", 128, out[1 * 4 + 3].toInt() and 0xFF)
        assertEquals("White mask pixel must keep alpha 255", 255, out[2 * 4 + 3].toInt() and 0xFF)
    }

    @Test
    fun decodeBoundedProbesSizHeaderAndDecodes1024x1024CodestreamOnceAtDiscardLevel() {
        val pixels = ByteArray(1024 * 1024) { 180.toByte() }
        val encoded = J2kEncoder.encode(
            width = 1024,
            height = 1024,
            components = 1,
            pixels = pixels,
        ).bytes

        assertEquals(1024 to 1024, J2kDecoder.probeDimensions(encoded))

        val decodeCalls = ArrayList<Int>()
        val decoded = AvatarLayerCompositor.decodeBounded(
            j2kBytes = encoded,
            targetSize = AvatarLayerCompositor.DEFAULT_BAKE_SIZE,
            decoder = { bytes, discard ->
                decodeCalls += discard
                J2kDecoder.decode(bytes, discardLevels = discard)
            },
        )
        assertNotNull(decoded)
        assertEquals("decodeBounded must perform exactly one decode pass", listOf(1), decodeCalls)
        assertEquals(512, decoded!!.width)
        assertEquals(512, decoded.height)
    }

    @Test
    fun transferAndImageUdpMessagesRoundTripThroughMessagesParse() {
        val transferId = UUID.randomUUID()
        val assetId = UUID.randomUUID()
        val reqOut = Messages.transferAssetRequest(transferId, assetId, 5)
        assertEquals(Msg.TransferRequest, reqOut.id)
        val reqReader = WireReader(reqOut.body)
        assertEquals(transferId, reqReader.uuid())
        assertEquals(Messages.TRANSFER_CHANNEL_ASSET, reqReader.s32())
        assertEquals(Messages.TRANSFER_SOURCE_ASSET, reqReader.s32())
        reqReader.f32()
        val paramsReader = WireReader(reqReader.bin2())
        assertEquals(assetId, paramsReader.uuid())
        assertEquals(5, paramsReader.s32())

        val infoOut = Messages.transferInfo(transferId, size = 1234, status = Messages.TRANSFER_STATUS_OK, params = byteArrayOf(1, 2, 3))
        val infoParsed = Messages.parse(infoOut.id, infoOut.body) as Incoming.TransferInfo
        assertEquals(transferId, infoParsed.transferId)
        assertEquals(1234, infoParsed.size)
        assertEquals(Messages.TRANSFER_STATUS_OK, infoParsed.status)
        assertArrayEquals(byteArrayOf(1, 2, 3), infoParsed.params)

        val pktOut = Messages.transferPacket(transferId, packet = 2, status = Messages.TRANSFER_STATUS_DONE, data = byteArrayOf(9, 8, 7))
        val pktParsed = Messages.parse(pktOut.id, pktOut.body) as Incoming.TransferPacket
        assertEquals(transferId, pktParsed.transferId)
        assertEquals(2, pktParsed.packet)
        assertEquals(Messages.TRANSFER_STATUS_DONE, pktParsed.status)
        assertArrayEquals(byteArrayOf(9, 8, 7), pktParsed.data)

        val abortOut = Messages.transferAbort(transferId)
        val abortParsed = Messages.parse(abortOut.id, abortOut.body) as Incoming.TransferAbort
        assertEquals(transferId, abortParsed.transferId)
        assertEquals(Messages.TRANSFER_CHANNEL_ASSET, abortParsed.channelType)

        val imageId = UUID.randomUUID()
        val imgDataOut = Messages.imageData(imageId, codec = 2, size = 4096L, packets = 3, data = byteArrayOf(4, 5, 6))
        val imgDataParsed = Messages.parse(imgDataOut.id, imgDataOut.body) as Incoming.ImageData
        assertEquals(imageId, imgDataParsed.imageId)
        assertEquals(2, imgDataParsed.codec)
        assertEquals(4096L, imgDataParsed.size)
        assertEquals(3, imgDataParsed.packets)
        assertArrayEquals(byteArrayOf(4, 5, 6), imgDataParsed.data)

        val imgPktOut = Messages.imagePacket(imageId, packet = 1, data = byteArrayOf(7, 8))
        val imgPktParsed = Messages.parse(imgPktOut.id, imgPktOut.body) as Incoming.ImagePacket
        assertEquals(imageId, imgPktParsed.imageId)
        assertEquals(1, imgPktParsed.packet)
        assertArrayEquals(byteArrayOf(7, 8), imgPktParsed.data)

        val notFoundOut = Messages.imageNotInDatabase(imageId)
        val notFoundParsed = Messages.parse(notFoundOut.id, notFoundOut.body) as Incoming.ImageNotInDatabase
        assertEquals(imageId, notFoundParsed.imageId)
    }

    @Test
    fun udpTransferRequestAndRequestImageFallbackPersistsToAssetDiskCache() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val secureSessionId = UUID.randomUUID()
        val shirtAssetId = UUID.randomUUID()
        val shirtTexId = UUID.randomUUID()
        val cachedHeadId = UUID.randomUUID()
        val cachedLowerId = UUID.randomUUID()
        val cachedEyesId = UUID.randomUUID()
        val cachedHairId = UUID.randomUUID()
        val uploadBakedCap = "https://sim.legacy.test/cap/upload-baked"
        val uploaderUrl = "https://sim.legacy.test/cap/uploader"

        val shirtJ2k = J2kEncoder.encode(
            width = 16,
            height = 16,
            components = 4,
            pixels = ByteArray(16 * 16 * 4) { idx ->
                when (idx % 4) {
                    0 -> 25.toByte()
                    1 -> 185.toByte()
                    2 -> 95.toByte()
                    else -> (-1).toByte()
                }
            },
        ).bytes
        val shirtWearableBytes = """
            LLWearable version 22
            UDP Fallback Shirt
            type 4
            parameters 0
            textures 1
            ${AvatarTextureSlots.UPPER_SHIRT} $shirtTexId
        """.trimIndent().toByteArray()

        val uploadedById = java.util.concurrent.ConcurrentHashMap<UUID, J2kImage>()
        val httpGetCalls = AtomicInteger(0)
        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
                httpGetCalls.incrementAndGet()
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
                uploadBakedCap -> HttpResponse(200, Llsd.toXml(mapOf("state" to "upload", "uploader" to uploaderUrl)).toByteArray())

                uploaderUrl -> {
                    val newId = UUID.randomUUID()
                    uploadedById[newId] = J2kDecoder.decode(body)
                    HttpResponse(200, Llsd.toXml(mapOf("state" to "complete", "new_asset" to newId)).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        val tempDir = Files.createTempDirectory("linkpoint-udp-bake-cache").toFile()
        val diskCache = DiskByteCache(tempDir, initialMaxBytes = 4L * 1024L * 1024L)
        try {
            BakingFakeSim(
                onCachedTexture = { sim, serial, items ->
                    val entries = items.map { (idx, _) ->
                        val tex = when (idx) {
                            BakedTextureLayer.HEAD.bakeIndex -> cachedHeadId
                            BakedTextureLayer.LOWER.bakeIndex -> cachedLowerId
                            BakedTextureLayer.EYES.bakeIndex -> cachedEyesId
                            BakedTextureLayer.HAIR.bakeIndex -> cachedHairId
                            else -> Messages.NULL_UUID
                        }
                        Incoming.CachedTextureEntry(textureIndex = idx, textureId = tex, hostName = "sim.legacy.test")
                    }
                    sim.inject(Messages.agentCachedTextureResponse(sim.agent, sim.sessionId, serial, entries))
                },
                onTransferRequest = { sim, transferId, assetId, assetType ->
                    if (assetId == shirtAssetId && assetType == 5) {
                        val split = shirtWearableBytes.size / 2
                        val p0 = shirtWearableBytes.copyOfRange(0, split)
                        val p1 = shirtWearableBytes.copyOfRange(split, shirtWearableBytes.size)
                        sim.inject(Messages.transferInfo(transferId, size = shirtWearableBytes.size, status = Messages.TRANSFER_STATUS_OK))
                        // Deliver packet 1 before packet 0 to exercise out-of-order reassembly.
                        sim.inject(Messages.transferPacket(transferId, packet = 1, status = Messages.TRANSFER_STATUS_DONE, data = p1))
                        sim.inject(Messages.transferPacket(transferId, packet = 0, status = Messages.TRANSFER_STATUS_OK, data = p0))
                    } else {
                        sim.inject(Messages.transferInfo(transferId, status = Messages.TRANSFER_STATUS_UNKNOWN_SOURCE, size = 0))
                    }
                },
                onRequestImage = { sim, imageId, _, _, _, _ ->
                    if (imageId == shirtTexId) {
                        val split = shirtJ2k.size / 2
                        val p0 = shirtJ2k.copyOfRange(0, split)
                        val p1 = shirtJ2k.copyOfRange(split, shirtJ2k.size)
                        // Deliver ImagePacket 1 before ImageData 0 to exercise out-of-order reassembly.
                        sim.inject(Messages.imagePacket(imageId, packet = 1, data = p1))
                        sim.inject(Messages.imageData(imageId, codec = 2, size = shirtJ2k.size.toLong(), packets = 2, data = p0))
                    } else {
                        sim.inject(Messages.imageNotInDatabase(imageId))
                    }
                },
            ).use { sim ->
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val session = ViewerSession(
                    http = http,
                    scope = scope,
                    assetDiskCache = diskCache,
                    endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                )
                try {
                    session.connect(loginResult(sim, rootId, cofId, secureSessionId = secureSessionId))
                    awaitInitialWearablesSynced(sim, session)
                    // Intentionally omit ViewerAsset and GetTexture caps to force UDP fallbacks.
                    injectCaps(session, mapOf("UploadBakedTexture" to uploadBakedCap))
                    setInventoryItems(session, mapOf(cofId to emptyList()))

                    val shirt = InventoryItem(UUID.randomUUID(), rootId, "UDP Fallback Shirt", 5, 18, "", shirtAssetId, flags = WearableType.SHIRT.code)
                    assertTrue(session.wearItem(shirt))
                    sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "AgentSetAppearance with wearables") {
                        sim.appearancePackets.any { it.wearableData.isNotEmpty() }
                    }

                    assertEquals("No HTTP GET calls should occur when ViewerAsset/GetTexture caps are absent", 0, httpGetCalls.get())
                    assertEquals("Expected 1 UDP TransferRequest for shirt wearable", 1, sim.transferRequests.size)
                    assertEquals("Expected 1 UDP RequestImage for shirt texture", 1, sim.imageRequests.size)

                    val te = TextureEntry.parse(sim.appearancePackets.last().textureEntry)!!
                    val upperId = te.face(AvatarTextureSlots.UPPER_BAKED).textureId
                    val bakedUpper = uploadedById[upperId]
                    assertNotNull("Expected uploaded UPPER baked texture from UDP fallback", bakedUpper)
                    assertEquals(25, bakedUpper!!.data[0].toInt() and 0xFF)
                    assertEquals(185, bakedUpper.data[1].toInt() and 0xFF)
                    assertEquals(95, bakedUpper.data[2].toInt() and 0xFF)
                    assertEquals(255, bakedUpper.data[3].toInt() and 0xFF)

                    // Trigger a forced rebake of UPPER: both wearable and texture must be served from assetDiskCache with zero new UDP fetches.
                    val priorAppearanceCount = sim.appearancePackets.size
                    session.syncAppearanceToGrid(forcedRebakeIndices = setOf(BakedTextureLayer.UPPER.bakeIndex))
                    sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "forced rebake AgentSetAppearance") {
                        sim.appearancePackets.size > priorAppearanceCount
                    }

                    assertEquals("Subsequent bake must reuse cached wearable from assetDiskCache", 1, sim.transferRequests.size)
                    assertEquals("Subsequent bake must reuse cached texture from assetDiskCache", 1, sim.imageRequests.size)
                } finally {
                    session.logout()
                    scope.cancel()
                }
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun performLegacyBakeNeverUploadsPlaceholdersOnFetchFailureAndPreservesPriorBakedUuids() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val skinAssetId = UUID.randomUUID()
        val shirtAssetId = UUID.randomUUID()
        val missingTexId = UUID.randomUUID()
        val priorUpperFromLastBaked = UUID.randomUUID()
        val priorLowerFromExistingTe = UUID.randomUUID()
        val cachedHeadId = UUID.randomUUID()
        val cachedEyesId = UUID.randomUUID()
        val cachedHairId = UUID.randomUUID()
        val uploadBakedCap = "https://sim.legacy.test/cap/upload-baked"
        val uploaderUrl = "https://sim.legacy.test/cap/uploader"

        val shirtWearableBytes = """
            LLWearable version 22
            Broken Texture Shirt
            type 4
            parameters 0
            textures 1
            ${AvatarTextureSlots.UPPER_SHIRT} $missingTexId
        """.trimIndent().toByteArray()

        val uploadCount = AtomicInteger(0)
        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when {
                // Shirt wearable succeeds, but its texture (missingTexId) and skinAssetId both 404.
                url.contains("clothing_id=$shirtAssetId") -> HttpResponse(200, shirtWearableBytes)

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
                uploadBakedCap -> HttpResponse(200, Llsd.toXml(mapOf("state" to "upload", "uploader" to uploaderUrl)).toByteArray())

                uploaderUrl -> {
                    uploadCount.incrementAndGet()
                    HttpResponse(200, Llsd.toXml(mapOf("state" to "complete", "new_asset" to UUID.randomUUID())).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        BakingFakeSim(
            onCachedTexture = { sim, serial, items ->
                val entries = items.map { (idx, _) ->
                    val tex = when (idx) {
                        BakedTextureLayer.HEAD.bakeIndex -> cachedHeadId
                        BakedTextureLayer.EYES.bakeIndex -> cachedEyesId
                        BakedTextureLayer.HAIR.bakeIndex -> cachedHairId
                        else -> Messages.NULL_UUID
                    }
                    Incoming.CachedTextureEntry(textureIndex = idx, textureId = tex, hostName = "sim.legacy.test")
                }
                sim.inject(Messages.agentCachedTextureResponse(sim.agent, sim.sessionId, serial, entries))
            },
        ).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId))
                awaitInitialLegacyAppearancePacket(sim, session)
                injectCaps(
                    session,
                    mapOf(
                        "UploadBakedTexture" to uploadBakedCap,
                        "ViewerAsset" to "https://sim.legacy.test/cap/viewer-asset",
                        "GetTexture" to "https://sim.legacy.test/cap/get-texture",
                    ),
                )
                setInventoryItems(session, mapOf(cofId to emptyList()))

                // Seed UPPER in lastBakedTextures and LOWER in existing scene AvatarAppearance TextureEntry.
                val lastBakedField = ViewerSession::class.java.getDeclaredField("lastBakedTextures")
                lastBakedField.isAccessible = true
                @Suppress("UNCHECKED_CAST")
                val lastBakedMap = lastBakedField.get(session) as java.util.concurrent.ConcurrentHashMap<Int, UUID>
                lastBakedMap[BakedTextureLayer.UPPER.bakeIndex] = priorUpperFromLastBaked

                val existingTeBytes = AvatarLayerCompositor.buildBakedTextureEntry(
                    mapOf(BakedTextureLayer.LOWER.bakeIndex to priorLowerFromExistingTe),
                    hasSkirt = false,
                ).serialize()
                session.scene.applyAvatarAppearance(
                    avatarId = sim.agent,
                    textureEntryBytes = existingTeBytes,
                    visualParams = VisualParams.defaultParams(),
                    appearanceVersion = 1,
                    cofVersion = 1,
                    hoverHeight = Vec3.ZERO,
                )

                val priorAppearanceCount = sim.appearancePackets.size
                val skin = InventoryItem(UUID.randomUUID(), rootId, "Missing Skin", 13, 18, "", skinAssetId, flags = WearableType.SKIN.code)
                val shirt = InventoryItem(UUID.randomUUID(), rootId, "Broken Texture Shirt", 5, 18, "", shirtAssetId, flags = WearableType.SHIRT.code)
                assertTrue(session.wearItem(skin))
                assertTrue(session.wearItem(shirt))

                val _ = session.appearanceSyncState.awaitState(timeoutMs = 5_000, what = "Failed appearanceSyncState") {
                    it is app.linkpoint.core.model.AppearanceSyncState.Failed
                }
                sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "failed bake AgentSetAppearance") {
                    sim.appearancePackets.size > priorAppearanceCount
                }

                val syncState = session.appearanceSyncState.value
                assertTrue("Expected retryable Failed state on fetch failure", syncState is app.linkpoint.core.model.AppearanceSyncState.Failed && syncState.retryable)
                assertEquals("Must NEVER upload flat baseRgba placeholders when wearable or texture fetches fail", 0, uploadCount.get())
                assertTrue("Must NEVER fall back to UDP upload for failed layers", sim.assetUploadRequests.isEmpty())

                val te = TextureEntry.parse(sim.appearancePackets.last().textureEntry)!!
                assertEquals("Must preserve prior UPPER UUID from lastBakedTextures", priorUpperFromLastBaked, te.face(AvatarTextureSlots.UPPER_BAKED).textureId)
                assertEquals("Must preserve prior LOWER UUID from existingTe", priorLowerFromExistingTe, te.face(AvatarTextureSlots.LOWER_BAKED).textureId)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun invisibleAndTransparentAlphaMasksClearCanvasAlphaWithoutNetworkFetches() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val alphaAssetId = UUID.randomUUID()
        val shirtAssetId = UUID.randomUUID()
        val cachedEyesId = UUID.randomUUID()
        val cachedHairId = UUID.randomUUID()
        val uploadBakedCap = "https://sim.legacy.test/cap/upload-baked"
        val uploaderUrl = "https://sim.legacy.test/cap/uploader"
        val viewerAssetCap = "https://sim.legacy.test/cap/viewer-asset"
        val getTextureCap = "https://sim.legacy.test/cap/get-texture"

        val alphaWearableBytes = """
            LLWearable version 22
            Mesh Body Alpha
            type 14
            parameters 0
            textures 2
            ${AvatarTextureSlots.UPPER_ALPHA} ${AvatarTextureSlots.IMG_INVISIBLE}
            ${AvatarTextureSlots.LOWER_ALPHA} ${AvatarTextureSlots.IMG_TRANSPARENT}
        """.trimIndent().toByteArray()
        val invisibleShirtWearableBytes = """
            LLWearable version 22
            Invisible Shirt
            type 4
            parameters 0
            textures 1
            ${AvatarTextureSlots.UPPER_SHIRT} ${AvatarTextureSlots.IMG_INVISIBLE}
        """.trimIndent().toByteArray()

        val httpTextureRequests = CopyOnWriteArrayList<String>()
        val uploadedById = java.util.concurrent.ConcurrentHashMap<UUID, J2kImage>()
        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when {
                url.contains("clothing_id=$alphaAssetId") -> HttpResponse(200, alphaWearableBytes)

                url.contains("clothing_id=$shirtAssetId") -> HttpResponse(200, invisibleShirtWearableBytes)

                url.contains("texture_id=") -> {
                    httpTextureRequests += url
                    HttpResponse(404, ByteArray(0))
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
                uploadBakedCap -> HttpResponse(200, Llsd.toXml(mapOf("state" to "upload", "uploader" to uploaderUrl)).toByteArray())

                uploaderUrl -> {
                    val newId = UUID.randomUUID()
                    uploadedById[newId] = J2kDecoder.decode(body)
                    HttpResponse(200, Llsd.toXml(mapOf("state" to "complete", "new_asset" to newId)).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        BakingFakeSim(
            onCachedTexture = { sim, serial, items ->
                val entries = items.map { (idx, _) ->
                    val tex = when (idx) {
                        BakedTextureLayer.HEAD.bakeIndex -> UUID.randomUUID()
                        BakedTextureLayer.EYES.bakeIndex -> cachedEyesId
                        BakedTextureLayer.HAIR.bakeIndex -> cachedHairId
                        else -> Messages.NULL_UUID
                    }
                    Incoming.CachedTextureEntry(textureIndex = idx, textureId = tex, hostName = "sim.legacy.test")
                }
                sim.inject(Messages.agentCachedTextureResponse(sim.agent, sim.sessionId, serial, entries))
            },
        ).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId))
                awaitInitialWearablesSynced(sim, session)
                injectCaps(
                    session,
                    mapOf(
                        "UploadBakedTexture" to uploadBakedCap,
                        "ViewerAsset" to viewerAssetCap,
                        "GetTexture" to getTextureCap,
                    ),
                )
                setInventoryItems(session, mapOf(cofId to emptyList()))

                val alphaItem = InventoryItem(UUID.randomUUID(), rootId, "Mesh Body Alpha", 5, 18, "", alphaAssetId, flags = WearableType.ALPHA.code)
                val shirtItem = InventoryItem(UUID.randomUUID(), rootId, "Invisible Shirt", 5, 18, "", shirtAssetId, flags = WearableType.SHIRT.code)
                assertTrue(session.wearItem(alphaItem))
                assertTrue(session.wearItem(shirtItem))

                sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "UPPER and LOWER baked appearance") {
                    val last = sim.appearancePackets.lastOrNull() ?: return@awaitCondition false
                    val te = TextureEntry.parse(last.textureEntry) ?: return@awaitCondition false
                    uploadedById.containsKey(te.face(AvatarTextureSlots.UPPER_BAKED).textureId) &&
                        uploadedById.containsKey(te.face(AvatarTextureSlots.LOWER_BAKED).textureId)
                }

                assertTrue("IMG_INVISIBLE / IMG_TRANSPARENT must trigger zero HTTP texture fetches", httpTextureRequests.isEmpty())
                assertTrue("IMG_INVISIBLE / IMG_TRANSPARENT must trigger zero UDP RequestImage fetches", sim.imageRequests.isEmpty())

                val te = TextureEntry.parse(sim.appearancePackets.last().textureEntry)!!
                val upperBaked = uploadedById[te.face(AvatarTextureSlots.UPPER_BAKED).textureId]!!
                val lowerBaked = uploadedById[te.face(AvatarTextureSlots.LOWER_BAKED).textureId]!!
                assertEquals("UPPER_ALPHA=IMG_INVISIBLE must clear canvas alpha to 0", 0, upperBaked.data[3].toInt() and 0xFF)
                assertEquals("LOWER_ALPHA=IMG_TRANSPARENT must clear canvas alpha to 0", 0, lowerBaked.data[3].toInt() and 0xFF)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun removingAlphaMaskOverDefaultWearablesResetsBakedFaceToDefaultAndClearsStaleCacheState() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val skinAssetId = UUID.randomUUID()
        val alphaAssetId = UUID.randomUUID()
        val cachedHeadId = UUID.randomUUID()
        val cachedEyesId = UUID.randomUUID()
        val cachedHairId = UUID.randomUUID()
        val uploadBakedCap = "https://sim.legacy.test/cap/upload-baked"
        val uploaderUrl = "https://sim.legacy.test/cap/uploader"

        val defaultSkinWearableBytes = """
            LLWearable version 22
            Default Skin
            type 1
            parameters 0
            textures 2
            ${AvatarTextureSlots.UPPER_BODYPAINT} ${AvatarTextureSlots.IMG_DEFAULT_AVATAR}
            ${AvatarTextureSlots.LOWER_BODYPAINT} ${Messages.NULL_UUID}
        """.trimIndent().toByteArray()
        val alphaWearableBytes = """
            LLWearable version 22
            Mesh Body Alpha
            type 14
            parameters 0
            textures 2
            ${AvatarTextureSlots.UPPER_ALPHA} ${AvatarTextureSlots.IMG_INVISIBLE}
            ${AvatarTextureSlots.LOWER_ALPHA} ${AvatarTextureSlots.IMG_TRANSPARENT}
        """.trimIndent().toByteArray()

        val uploadCount = AtomicInteger(0)
        val uploadedIds = java.util.concurrent.ConcurrentHashMap.newKeySet<UUID>()
        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when {
                url.contains("bodypart_id=$skinAssetId") -> HttpResponse(200, defaultSkinWearableBytes)
                url.contains("clothing_id=$alphaAssetId") -> HttpResponse(200, alphaWearableBytes)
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
                uploadBakedCap -> HttpResponse(200, Llsd.toXml(mapOf("state" to "upload", "uploader" to uploaderUrl)).toByteArray())

                uploaderUrl -> {
                    uploadCount.incrementAndGet()
                    val newId = UUID.randomUUID()
                    uploadedIds += newId
                    HttpResponse(200, Llsd.toXml(mapOf("state" to "complete", "new_asset" to newId)).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        BakingFakeSim(
            onCachedTexture = { sim, serial, items ->
                val entries = items.map { (idx, _) ->
                    val tex = when (idx) {
                        BakedTextureLayer.HEAD.bakeIndex -> cachedHeadId
                        BakedTextureLayer.EYES.bakeIndex -> cachedEyesId
                        BakedTextureLayer.HAIR.bakeIndex -> cachedHairId
                        else -> Messages.NULL_UUID
                    }
                    Incoming.CachedTextureEntry(textureIndex = idx, textureId = tex, hostName = "sim.legacy.test")
                }
                sim.inject(Messages.agentCachedTextureResponse(sim.agent, sim.sessionId, serial, entries))
            },
        ).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId))
                awaitInitialWearablesSynced(sim, session)
                injectCaps(
                    session,
                    mapOf(
                        "UploadBakedTexture" to uploadBakedCap,
                        "ViewerAsset" to "https://sim.legacy.test/cap/viewer-asset",
                        "GetTexture" to "https://sim.legacy.test/cap/get-texture",
                    ),
                )
                setInventoryItems(session, mapOf(cofId to emptyList()))

                val skinItem = InventoryItem(UUID.randomUUID(), rootId, "Default Skin", 13, 18, "", skinAssetId, flags = WearableType.SKIN.code)
                val alphaItem = InventoryItem(UUID.randomUUID(), rootId, "Mesh Body Alpha", 5, 18, "", alphaAssetId, flags = WearableType.ALPHA.code)
                assertTrue(session.wearItem(skinItem))
                assertTrue(session.wearItem(alphaItem))

                sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "initial alpha-masked AgentSetAppearance") {
                    val last = sim.appearancePackets.lastOrNull() ?: return@awaitCondition false
                    val te = TextureEntry.parse(last.textureEntry) ?: return@awaitCondition false
                    uploadedIds.contains(te.face(AvatarTextureSlots.UPPER_BAKED).textureId) &&
                        uploadedIds.contains(te.face(AvatarTextureSlots.LOWER_BAKED).textureId)
                }
                val _ = session.appearanceSyncState.awaitState(timeoutMs = 5_000, what = "initial Succeeded state") {
                    it is app.linkpoint.core.model.AppearanceSyncState.Succeeded
                }

                // Echo the alpha-masked appearance into scene state as the simulator would.
                val alphaAppearancePacket = sim.appearancePackets.last()
                session.scene.applyAvatarAppearance(
                    avatarId = sim.agent,
                    textureEntryBytes = alphaAppearancePacket.textureEntry,
                    visualParams = alphaAppearancePacket.visualParams,
                    appearanceVersion = 1,
                    cofVersion = 1,
                    hoverHeight = Vec3.ZERO,
                )

                val uploadsBeforeRemoval = uploadCount.get()
                val packetsBeforeRemoval = sim.appearancePackets.size
                assertTrue(session.takeOffWearable(WearableType.ALPHA))

                sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "post-removal AgentSetAppearance") {
                    sim.appearancePackets.size > packetsBeforeRemoval
                }
                val _ = session.appearanceSyncState.awaitState(timeoutMs = 5_000, what = "post-removal Succeeded state") {
                    it is app.linkpoint.core.model.AppearanceSyncState.Succeeded
                }

                assertEquals(
                    "Removing alpha mask over default wearables must trigger zero placeholder uploads",
                    uploadsBeforeRemoval,
                    uploadCount.get(),
                )
                val afterPacket = sim.appearancePackets.last()
                val afterTe = TextureEntry.parse(afterPacket.textureEntry)!!
                assertEquals(
                    "UPPER_BAKED must reset to IMG_DEFAULT_AVATAR after removing alpha mask",
                    AvatarTextureSlots.IMG_DEFAULT_AVATAR,
                    afterTe.face(AvatarTextureSlots.UPPER_BAKED).textureId,
                )
                assertEquals(
                    "LOWER_BAKED must reset to IMG_DEFAULT_AVATAR after removing alpha mask",
                    AvatarTextureSlots.IMG_DEFAULT_AVATAR,
                    afterTe.face(AvatarTextureSlots.LOWER_BAKED).textureId,
                )
                val wearableDataIndices = afterPacket.wearableData.map { it.first }.toSet()
                assertFalse(
                    "wearableData must omit unbaked UPPER channel hash",
                    BakedTextureLayer.UPPER.bakeIndex in wearableDataIndices,
                )
                assertFalse(
                    "wearableData must omit unbaked LOWER channel hash",
                    BakedTextureLayer.LOWER.bakeIndex in wearableDataIndices,
                )
                assertTrue(
                    "Cached HEAD channel hash must remain in wearableData",
                    BakedTextureLayer.HEAD.bakeIndex in wearableDataIndices,
                )

                val lastBakedField = ViewerSession::class.java.getDeclaredField("lastBakedTextures")
                lastBakedField.isAccessible = true
                @Suppress("UNCHECKED_CAST")
                val lastBakedMap = lastBakedField.get(session) as java.util.concurrent.ConcurrentHashMap<Int, UUID>
                assertFalse("lastBakedTextures must clear UPPER", lastBakedMap.containsKey(BakedTextureLayer.UPPER.bakeIndex))
                assertFalse("lastBakedTextures must clear LOWER", lastBakedMap.containsKey(BakedTextureLayer.LOWER.bakeIndex))

                val lastHashesField = ViewerSession::class.java.getDeclaredField("lastBakeCacheHashes")
                lastHashesField.isAccessible = true
                @Suppress("UNCHECKED_CAST")
                val lastHashesMap = lastHashesField.get(session) as java.util.concurrent.ConcurrentHashMap<Int, UUID>
                assertFalse("lastBakeCacheHashes must clear UPPER", lastHashesMap.containsKey(BakedTextureLayer.UPPER.bakeIndex))
                assertFalse("lastBakeCacheHashes must clear LOWER", lastHashesMap.containsKey(BakedTextureLayer.LOWER.bakeIndex))

                // Echo the reset appearance back and verify stale alpha masks are cleared in scene state.
                session.scene.applyAvatarAppearance(
                    avatarId = sim.agent,
                    textureEntryBytes = afterPacket.textureEntry,
                    visualParams = afterPacket.visualParams,
                    appearanceVersion = 2,
                    cofVersion = 2,
                    hoverHeight = Vec3.ZERO,
                )
                val sceneTe = session.scene.avatarAppearance(sim.agent)!!.textures!!
                assertEquals(AvatarTextureSlots.IMG_DEFAULT_AVATAR, sceneTe.face(AvatarTextureSlots.UPPER_BAKED).textureId)
                assertEquals(AvatarTextureSlots.IMG_DEFAULT_AVATAR, sceneTe.face(AvatarTextureSlots.LOWER_BAKED).textureId)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun removingClothingOverlayOverDefaultWearablesResetsBakedFaceToDefaultWithoutUploading() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val skinAssetId = UUID.randomUUID()
        val shirtAssetId = UUID.randomUUID()
        val shirtTexId = UUID.randomUUID()
        val cachedHeadId = UUID.randomUUID()
        val cachedLowerId = UUID.randomUUID()
        val cachedEyesId = UUID.randomUUID()
        val cachedHairId = UUID.randomUUID()
        val uploadBakedCap = "https://sim.legacy.test/cap/upload-baked"
        val uploaderUrl = "https://sim.legacy.test/cap/uploader"

        val defaultSkinWearableBytes = """
            LLWearable version 22
            Default Skin
            type 1
            parameters 0
            textures 1
            ${AvatarTextureSlots.UPPER_BODYPAINT} ${AvatarTextureSlots.IMG_DEFAULT_AVATAR}
        """.trimIndent().toByteArray()
        val shirtWearableBytes = """
            LLWearable version 22
            Solid Shirt
            type 4
            parameters 0
            textures 1
            ${AvatarTextureSlots.UPPER_SHIRT} $shirtTexId
        """.trimIndent().toByteArray()
        val shirtJ2k = J2kEncoder.encode(
            width = 16,
            height = 16,
            components = 4,
            pixels = ByteArray(16 * 16 * 4) { i ->
                when (i % 4) {
                    0 -> 40.toByte()
                    1 -> 120.toByte()
                    2 -> 210.toByte()
                    else -> (-1).toByte()
                }
            },
        ).bytes

        val uploadCount = AtomicInteger(0)
        val uploadedIds = java.util.concurrent.ConcurrentHashMap.newKeySet<UUID>()
        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when {
                url.contains("bodypart_id=$skinAssetId") -> HttpResponse(200, defaultSkinWearableBytes)
                url.contains("clothing_id=$shirtAssetId") -> HttpResponse(200, shirtWearableBytes)
                url.contains("texture_id=$shirtTexId") -> HttpResponse(200, shirtJ2k)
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
                uploadBakedCap -> HttpResponse(200, Llsd.toXml(mapOf("state" to "upload", "uploader" to uploaderUrl)).toByteArray())

                uploaderUrl -> {
                    uploadCount.incrementAndGet()
                    val newId = UUID.randomUUID()
                    uploadedIds += newId
                    HttpResponse(200, Llsd.toXml(mapOf("state" to "complete", "new_asset" to newId)).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        BakingFakeSim(
            onCachedTexture = { sim, serial, items ->
                val entries = items.map { (idx, _) ->
                    val tex = when (idx) {
                        BakedTextureLayer.HEAD.bakeIndex -> cachedHeadId
                        BakedTextureLayer.LOWER.bakeIndex -> cachedLowerId
                        BakedTextureLayer.EYES.bakeIndex -> cachedEyesId
                        BakedTextureLayer.HAIR.bakeIndex -> cachedHairId
                        else -> Messages.NULL_UUID
                    }
                    Incoming.CachedTextureEntry(textureIndex = idx, textureId = tex, hostName = "sim.legacy.test")
                }
                sim.inject(Messages.agentCachedTextureResponse(sim.agent, sim.sessionId, serial, entries))
            },
        ).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId))
                awaitInitialWearablesSynced(sim, session)
                injectCaps(
                    session,
                    mapOf(
                        "UploadBakedTexture" to uploadBakedCap,
                        "ViewerAsset" to "https://sim.legacy.test/cap/viewer-asset",
                        "GetTexture" to "https://sim.legacy.test/cap/get-texture",
                    ),
                )
                setInventoryItems(session, mapOf(cofId to emptyList()))

                val skinItem = InventoryItem(UUID.randomUUID(), rootId, "Default Skin", 13, 18, "", skinAssetId, flags = WearableType.SKIN.code)
                val shirtItem = InventoryItem(UUID.randomUUID(), rootId, "Solid Shirt", 5, 18, "", shirtAssetId, flags = WearableType.SHIRT.code)
                assertTrue(session.wearItem(skinItem))
                assertTrue(session.wearItem(shirtItem))

                sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "shirt baked AgentSetAppearance") {
                    val last = sim.appearancePackets.lastOrNull() ?: return@awaitCondition false
                    val te = TextureEntry.parse(last.textureEntry) ?: return@awaitCondition false
                    uploadedIds.contains(te.face(AvatarTextureSlots.UPPER_BAKED).textureId)
                }
                val _ = session.appearanceSyncState.awaitState(timeoutMs = 5_000, what = "shirt Succeeded state") {
                    it is app.linkpoint.core.model.AppearanceSyncState.Succeeded
                }

                val uploadsBeforeRemoval = uploadCount.get()
                val packetsBeforeRemoval = sim.appearancePackets.size
                assertTrue(session.takeOffWearable(WearableType.SHIRT))

                sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "post-shirt-removal AgentSetAppearance") {
                    sim.appearancePackets.size > packetsBeforeRemoval
                }
                val _ = session.appearanceSyncState.awaitState(timeoutMs = 5_000, what = "post-shirt-removal Succeeded state") {
                    it is app.linkpoint.core.model.AppearanceSyncState.Succeeded
                }

                assertEquals(
                    "Removing clothing overlay over default wearables must trigger zero uploads",
                    uploadsBeforeRemoval,
                    uploadCount.get(),
                )
                val afterPacket = sim.appearancePackets.last()
                val afterTe = TextureEntry.parse(afterPacket.textureEntry)!!
                assertEquals(
                    "UPPER_BAKED must reset to IMG_DEFAULT_AVATAR after removing shirt",
                    AvatarTextureSlots.IMG_DEFAULT_AVATAR,
                    afterTe.face(AvatarTextureSlots.UPPER_BAKED).textureId,
                )
                val wearableDataIndices = afterPacket.wearableData.map { it.first }.toSet()
                assertFalse(
                    "wearableData must omit unbaked UPPER channel hash",
                    BakedTextureLayer.UPPER.bakeIndex in wearableDataIndices,
                )
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun equippingDefaultSkirtResetsSkirtBakedFaceToDefaultWithoutUploading() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val defaultSkirtAssetId = UUID.randomUUID()
        val cachedHeadId = UUID.randomUUID()
        val cachedUpperId = UUID.randomUUID()
        val cachedLowerId = UUID.randomUUID()
        val cachedEyesId = UUID.randomUUID()
        val cachedHairId = UUID.randomUUID()
        val priorSkirtBakedId = UUID.randomUUID()
        val priorSkirtHashId = UUID.randomUUID()
        val uploadBakedCap = "https://sim.legacy.test/cap/upload-baked"
        val uploaderUrl = "https://sim.legacy.test/cap/uploader"

        val defaultSkirtWearableBytes = """
            LLWearable version 22
            Default Skirt
            type 10
            parameters 0
            textures 1
            ${AvatarTextureSlots.SKIRT} ${AvatarTextureSlots.IMG_DEFAULT_AVATAR}
        """.trimIndent().toByteArray()

        val uploadCount = AtomicInteger(0)
        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when {
                url.contains("clothing_id=$defaultSkirtAssetId") -> HttpResponse(200, defaultSkirtWearableBytes)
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
                uploadBakedCap -> HttpResponse(200, Llsd.toXml(mapOf("state" to "upload", "uploader" to uploaderUrl)).toByteArray())

                uploaderUrl -> {
                    uploadCount.incrementAndGet()
                    HttpResponse(200, Llsd.toXml(mapOf("state" to "complete", "new_asset" to UUID.randomUUID())).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        BakingFakeSim(
            onCachedTexture = { sim, serial, items ->
                val entries = items.map { (idx, _) ->
                    val tex = when (idx) {
                        BakedTextureLayer.HEAD.bakeIndex -> cachedHeadId
                        BakedTextureLayer.UPPER.bakeIndex -> cachedUpperId
                        BakedTextureLayer.LOWER.bakeIndex -> cachedLowerId
                        BakedTextureLayer.EYES.bakeIndex -> cachedEyesId
                        BakedTextureLayer.HAIR.bakeIndex -> cachedHairId
                        else -> Messages.NULL_UUID
                    }
                    Incoming.CachedTextureEntry(textureIndex = idx, textureId = tex, hostName = "sim.legacy.test")
                }
                sim.inject(Messages.agentCachedTextureResponse(sim.agent, sim.sessionId, serial, entries))
            },
        ).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId))
                // Drain the initial empty-wearables AgentSetAppearance before
                // seeding the stale skirt bake: that packet is built from
                // lastBakedTextures, so seeding first lets it carry the prior
                // skirt texture and satisfy the packet wait below before the
                // skirt bake has run.
                awaitInitialLegacyAppearancePacket(sim, session)
                injectCaps(
                    session,
                    mapOf(
                        "UploadBakedTexture" to uploadBakedCap,
                        "ViewerAsset" to "https://sim.legacy.test/cap/viewer-asset",
                        "GetTexture" to "https://sim.legacy.test/cap/get-texture",
                    ),
                )
                setInventoryItems(session, mapOf(cofId to emptyList()))

                // Seed a stale prior skirt texture and cache hash to ensure equipping a default skirt clears both.
                val lastBakedField = ViewerSession::class.java.getDeclaredField("lastBakedTextures")
                lastBakedField.isAccessible = true
                @Suppress("UNCHECKED_CAST")
                val lastBakedMap = lastBakedField.get(session) as java.util.concurrent.ConcurrentHashMap<Int, UUID>
                lastBakedMap[BakedTextureLayer.SKIRT.bakeIndex] = priorSkirtBakedId

                val lastHashesField = ViewerSession::class.java.getDeclaredField("lastBakeCacheHashes")
                lastHashesField.isAccessible = true
                @Suppress("UNCHECKED_CAST")
                val lastHashesMap = lastHashesField.get(session) as java.util.concurrent.ConcurrentHashMap<Int, UUID>
                lastHashesMap[BakedTextureLayer.SKIRT.bakeIndex] = priorSkirtHashId

                val packetsBeforeSkirt = sim.appearancePackets.size
                val skirtItem = InventoryItem(UUID.randomUUID(), rootId, "Default Skirt", 5, 18, "", defaultSkirtAssetId, flags = WearableType.SKIRT.code)
                assertTrue(session.wearItem(skirtItem))

                // Wait for the skirt bake's own packet by content, not merely
                // any packet after wearing: an earlier sync packet can still
                // carry the seeded prior skirt texture.
                sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "default skirt AgentSetAppearance") {
                    if (sim.appearancePackets.size <= packetsBeforeSkirt) {
                        false
                    } else {
                        val last = sim.appearancePackets.last()
                        val lastTe = TextureEntry.parse(last.textureEntry)
                        lastTe != null &&
                            lastTe.face(AvatarTextureSlots.SKIRT_BAKED).textureId ==
                            AvatarTextureSlots.IMG_DEFAULT_AVATAR &&
                            BakedTextureLayer.SKIRT.bakeIndex !in last.wearableData.map { it.first } &&
                            !lastBakedMap.containsKey(BakedTextureLayer.SKIRT.bakeIndex) &&
                            !lastHashesMap.containsKey(BakedTextureLayer.SKIRT.bakeIndex)
                    }
                }
                val _ = session.appearanceSyncState.awaitState(timeoutMs = 5_000, what = "default skirt Succeeded state") {
                    it is app.linkpoint.core.model.AppearanceSyncState.Succeeded
                }

                assertEquals("Equipping a default skirt must trigger zero uploads", 0, uploadCount.get())
                val packet = sim.appearancePackets.last()
                val te = TextureEntry.parse(packet.textureEntry)!!
                assertEquals(
                    "SKIRT_BAKED must reset to IMG_DEFAULT_AVATAR instead of IMG_INVISIBLE or prior skirt texture",
                    AvatarTextureSlots.IMG_DEFAULT_AVATAR,
                    te.face(AvatarTextureSlots.SKIRT_BAKED).textureId,
                )
                val wearableDataIndices = packet.wearableData.map { it.first }.toSet()
                assertFalse(
                    "wearableData must omit unbaked SKIRT channel hash",
                    BakedTextureLayer.SKIRT.bakeIndex in wearableDataIndices,
                )
                assertFalse("lastBakedTextures must clear SKIRT", lastBakedMap.containsKey(BakedTextureLayer.SKIRT.bakeIndex))
                assertFalse("lastBakeCacheHashes must clear SKIRT", lastHashesMap.containsKey(BakedTextureLayer.SKIRT.bakeIndex))
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun compositorThreeChannelRgbAlphaMaskAppliesGrayscaleLuminance() {
        // 3-channel RGB 16x16 mask:
        // col 0 = (0, 0, 0) black -> luminance 0
        // col 1 = (128, 128, 128) gray -> luminance 128
        // col 2 = (255, 255, 255) white -> luminance 255 (leaves opaque pixel unchanged)
        val maskData = ByteArray(16 * 16 * 3)
        for (y in 0 until 16) {
            for (x in 0 until 16) {
                val idx = (y * 16 + x) * 3
                val v = when (x) {
                    0 -> 0
                    1 -> 128
                    else -> 255
                }
                maskData[idx] = v.toByte()
                maskData[idx + 1] = v.toByte()
                maskData[idx + 2] = v.toByte()
            }
        }
        val rgbMask = J2kImage(width = 16, height = 16, components = 3, data = maskData)
        val out = AvatarLayerCompositor.compositeToRgba(
            layer = BakedTextureLayer.UPPER,
            inputs = listOf(AvatarLayerCompositor.LayerInput(rgbMask, isAlphaMask = true)),
            bakeSize = 16,
        )
        assertEquals("RGB black alpha mask pixel must yield alpha 0", 0, out[0 * 4 + 3].toInt() and 0xFF)
        assertEquals("RGB mid-gray alpha mask pixel must yield alpha 128", 128, out[1 * 4 + 3].toInt() and 0xFF)
        assertEquals("RGB white alpha mask pixel must leave alpha 255 unchanged", 255, out[2 * 4 + 3].toInt() and 0xFF)
    }

    @Test
    fun bakedTextureLayerHeadExcludesHairAndHairEditsKeepHeadCacheHashStable() {
        assertFalse(
            "BakedTextureLayer.HEAD must exclude WearableType.HAIR",
            WearableType.HAIR in BakedTextureLayer.HEAD.contributingWearables,
        )
        assertTrue(
            "BakedTextureLayer.HAIR must include WearableType.HAIR",
            WearableType.HAIR in BakedTextureLayer.HAIR.contributingWearables,
        )

        val skin = app.linkpoint.core.model.WornWearable(WearableType.SKIN, UUID.randomUUID(), UUID.randomUUID())
        val hairA = app.linkpoint.core.model.WornWearable(WearableType.HAIR, UUID.randomUUID(), UUID.randomUUID())
        val hairB = app.linkpoint.core.model.WornWearable(WearableType.HAIR, hairA.itemId, UUID.randomUUID())
        val params = VisualParams.defaultParams()

        val outfitA = mapOf(WearableType.SKIN to listOf(skin), WearableType.HAIR to listOf(hairA))
        val outfitB = mapOf(WearableType.SKIN to listOf(skin), WearableType.HAIR to listOf(hairB))

        val headHashA = LegacyBakeHasher.computeCacheHash(BakedTextureLayer.HEAD, outfitA, params)
        val headHashB = LegacyBakeHasher.computeCacheHash(BakedTextureLayer.HEAD, outfitB, params)
        val hairHashA = LegacyBakeHasher.computeCacheHash(BakedTextureLayer.HAIR, outfitA, params)
        val hairHashB = LegacyBakeHasher.computeCacheHash(BakedTextureLayer.HAIR, outfitB, params)

        assertEquals("Editing hair must NOT invalidate HEAD cache hash", headHashA, headHashB)
        assertNotEquals("Editing hair must update HAIR cache hash", hairHashA, hairHashB)
    }

    @Test
    fun uploadLegacyBakedTextureFallsBackToTemporaryUdpAssetUploadAndNeverCallsNewFileAgentInventory() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val secureSessionId = UUID.randomUUID()
        val shirtAssetId = UUID.randomUUID()
        val shirtTexId = UUID.randomUUID()
        val cachedHeadId = UUID.randomUUID()
        val cachedLowerId = UUID.randomUUID()
        val cachedEyesId = UUID.randomUUID()
        val cachedHairId = UUID.randomUUID()
        val uploadBakedCap = "https://sim.legacy.test/cap/upload-baked"
        val newFileCap = "https://sim.legacy.test/cap/new-file"
        val viewerAssetCap = "https://sim.legacy.test/cap/viewer-asset"
        val getTextureCap = "https://sim.legacy.test/cap/get-texture"

        val shirtJ2k = J2kEncoder.encode(
            width = 16,
            height = 16,
            components = 4,
            pixels = ByteArray(16 * 16 * 4) { idx -> if (idx % 4 == 2) 220.toByte() else (-1).toByte() },
        ).bytes
        val shirtWearableBytes = """
            LLWearable version 22
            Blue Shirt
            type 4
            parameters 0
            textures 1
            ${AvatarTextureSlots.UPPER_SHIRT} $shirtTexId
        """.trimIndent().toByteArray()

        val uploadBakedCapCalls = AtomicInteger(0)
        val newFileCapCalls = AtomicInteger(0)
        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when {
                url.contains("clothing_id=$shirtAssetId") -> HttpResponse(200, shirtWearableBytes)
                url.contains("texture_id=$shirtTexId") -> HttpResponse(200, shirtJ2k)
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
                uploadBakedCap -> {
                    uploadBakedCapCalls.incrementAndGet()
                    HttpResponse(503, ByteArray(0))
                }

                newFileCap -> {
                    newFileCapCalls.incrementAndGet()
                    HttpResponse(200, Llsd.toXml(mapOf("state" to "upload", "uploader" to "https://sim.legacy.test/never")).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        BakingFakeSim(
            onCachedTexture = { sim, serial, items ->
                val entries = items.map { (idx, _) ->
                    val tex = when (idx) {
                        BakedTextureLayer.HEAD.bakeIndex -> cachedHeadId
                        BakedTextureLayer.LOWER.bakeIndex -> cachedLowerId
                        BakedTextureLayer.EYES.bakeIndex -> cachedEyesId
                        BakedTextureLayer.HAIR.bakeIndex -> cachedHairId
                        else -> Messages.NULL_UUID
                    }
                    Incoming.CachedTextureEntry(textureIndex = idx, textureId = tex, hostName = "sim.legacy.test")
                }
                sim.inject(Messages.agentCachedTextureResponse(sim.agent, sim.sessionId, serial, entries))
            },
            onAssetUploadDetailed = { sim, req ->
                val expectedAssetId = UdpAssetUploader.deriveAssetId(req.transactionId, secureSessionId)
                if (req.inlineData.isEmpty()) {
                    sim.startInboundXferUpload(expectedAssetId, req.assetType)
                } else {
                    sim.completedXferUploads += expectedAssetId to req.inlineData.copyOf()
                    val reply = WireWriter().uuid(expectedAssetId).u8(req.assetType).bool(true).toByteArray()
                    sim.inject(Outgoing(Msg.AssetUploadComplete, reply, true))
                }
            },
        ).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId, secureSessionId = secureSessionId))
                awaitInitialWearablesSynced(sim, session)
                injectCaps(
                    session,
                    mapOf(
                        "UploadBakedTexture" to uploadBakedCap,
                        "NewFileAgentInventory" to newFileCap,
                        "ViewerAsset" to viewerAssetCap,
                        "GetTexture" to getTextureCap,
                    ),
                )
                setInventoryItems(session, mapOf(cofId to emptyList()))

                val shirt = InventoryItem(UUID.randomUUID(), rootId, "Blue Shirt", 5, 18, "", shirtAssetId, flags = WearableType.SHIRT.code)
                assertTrue(session.wearItem(shirt))
                sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "UDP xfer upload and AgentSetAppearance") {
                    sim.completedXferUploads.isNotEmpty() && sim.appearancePackets.any { it.wearableData.isNotEmpty() }
                }

                assertTrue("uploadLegacyBakedTexture must attempt UploadBakedTexture first", uploadBakedCapCalls.get() >= 1)
                assertEquals("uploadLegacyBakedTexture must NEVER call NewFileAgentInventory", 0, newFileCapCalls.get())
                assertTrue("Expected UDP AssetUploadRequest fallback", sim.assetUploadRequests.isNotEmpty())
                val udpReq = sim.assetUploadRequests.last()
                assertEquals("Baked texture upload must use assetType=0 (Texture)", 0, udpReq.assetType)
                assertTrue("Baked texture UDP upload must set tempfile=true", udpReq.tempfile)
                assertTrue("Baked texture UDP upload must set storeLocal=true", udpReq.storeLocal)

                val (uploadedAssetId, uploadedJ2k) = sim.completedXferUploads.last()
                val decoded = J2kDecoder.decode(uploadedJ2k)
                assertTrue("Uploaded UDP J2K must decode cleanly", decoded.width > 0 && decoded.height > 0)

                val te = TextureEntry.parse(sim.appearancePackets.last().textureEntry)!!
                assertEquals(uploadedAssetId, te.face(AvatarTextureSlots.UPPER_BAKED).textureId)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun legacyColdBakeOverlapsWearableTextureAndUploadHttpRequestsWithinBounds() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val uploadBakedCap = "https://sim.legacy.test/cap/upload-baked"
        val uploaderUrl = "https://sim.legacy.test/cap/uploader"
        val viewerAssetCap = "https://sim.legacy.test/cap/viewer-asset"
        val getTextureCap = "https://sim.legacy.test/cap/get-texture"

        fun solidJ2k(r: Int, g: Int, b: Int): ByteArray = J2kEncoder.encode(
            width = 16,
            height = 16,
            components = 4,
            pixels = ByteArray(16 * 16 * 4) { idx ->
                when (idx % 4) {
                    0 -> r.toByte()
                    1 -> g.toByte()
                    2 -> b.toByte()
                    else -> (-1).toByte()
                }
            },
        ).bytes

        fun wearableBytes(name: String, type: WearableType, textures: Map<Int, UUID>): ByteArray = buildString {
            append("LLWearable version 22\n")
            append(name).append('\n')
            append("type ").append(type.code).append('\n')
            append("parameters 0\n")
            append("textures ").append(textures.size).append('\n')
            for ((slot, id) in textures) {
                append(slot).append(' ').append(id).append('\n')
            }
        }.toByteArray()

        val skinAssetId = UUID.randomUUID()
        val eyesAssetId = UUID.randomUUID()
        val hairAssetId = UUID.randomUUID()
        val shirtAssetId = UUID.randomUUID()
        val pantsAssetId = UUID.randomUUID()
        val skirtAssetId = UUID.randomUUID()

        val headSkinTex = UUID.randomUUID()
        val upperSkinTex = UUID.randomUUID()
        val lowerSkinTex = UUID.randomUUID()
        val eyesTex = UUID.randomUUID()
        val hairTex = UUID.randomUUID()
        val shirtTex = UUID.randomUUID()
        val pantsTex = UUID.randomUUID()
        val skirtTex = UUID.randomUUID()

        val wearableAssets = mapOf(
            skinAssetId to wearableBytes(
                "Skin",
                WearableType.SKIN,
                mapOf(
                    AvatarTextureSlots.HEAD_BODYPAINT to headSkinTex,
                    AvatarTextureSlots.UPPER_BODYPAINT to upperSkinTex,
                    AvatarTextureSlots.LOWER_BODYPAINT to lowerSkinTex,
                ),
            ),
            eyesAssetId to wearableBytes("Eyes", WearableType.EYES, mapOf(AvatarTextureSlots.EYES_IRIS to eyesTex)),
            hairAssetId to wearableBytes("Hair", WearableType.HAIR, mapOf(AvatarTextureSlots.HAIR to hairTex)),
            shirtAssetId to wearableBytes("Shirt", WearableType.SHIRT, mapOf(AvatarTextureSlots.UPPER_SHIRT to shirtTex)),
            pantsAssetId to wearableBytes("Pants", WearableType.PANTS, mapOf(AvatarTextureSlots.LOWER_PANTS to pantsTex)),
            skirtAssetId to wearableBytes("Skirt", WearableType.SKIRT, mapOf(AvatarTextureSlots.SKIRT to skirtTex)),
        )
        val textureAssets = mapOf(
            headSkinTex to solidJ2k(210, 170, 140),
            upperSkinTex to solidJ2k(210, 170, 140),
            lowerSkinTex to solidJ2k(210, 170, 140),
            eyesTex to solidJ2k(40, 120, 210),
            hairTex to solidJ2k(90, 60, 30),
            shirtTex to solidJ2k(200, 40, 50),
            pantsTex to solidJ2k(40, 60, 180),
            skirtTex to solidJ2k(180, 160, 40),
        )

        val activeWearableGets = AtomicInteger(0)
        val maxWearableGets = AtomicInteger(0)
        val activeTextureGets = AtomicInteger(0)
        val maxTextureGets = AtomicInteger(0)
        val activeUploadPosts = AtomicInteger(0)
        val maxUploadPosts = AtomicInteger(0)
        val uploadedCount = AtomicInteger(0)

        fun recordPeak(active: AtomicInteger, peak: AtomicInteger) {
            val now = active.incrementAndGet()
            peak.accumulateAndGet(now, Math::max)
        }

        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
                for ((assetId, bytes) in wearableAssets) {
                    if (url.contains("bodypart_id=$assetId") || url.contains("clothing_id=$assetId")) {
                        recordPeak(activeWearableGets, maxWearableGets)
                        try {
                            delay(60L)
                            return HttpResponse(200, bytes)
                        } finally {
                            activeWearableGets.decrementAndGet()
                        }
                    }
                }
                for ((texId, bytes) in textureAssets) {
                    if (url.contains("texture_id=$texId")) {
                        recordPeak(activeTextureGets, maxTextureGets)
                        try {
                            delay(60L)
                            return HttpResponse(200, bytes)
                        } finally {
                            activeTextureGets.decrementAndGet()
                        }
                    }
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
            ): HttpResponse {
                recordPeak(activeUploadPosts, maxUploadPosts)
                try {
                    delay(60L)
                    return when (url) {
                        uploadBakedCap -> HttpResponse(200, Llsd.toXml(mapOf("state" to "upload", "uploader" to uploaderUrl)).toByteArray())

                        uploaderUrl -> {
                            val newAsset = UUID.randomUUID()
                            uploadedCount.incrementAndGet()
                            HttpResponse(200, Llsd.toXml(mapOf("state" to "complete", "new_asset" to newAsset)).toByteArray())
                        }

                        else -> HttpResponse(404, ByteArray(0))
                    }
                } finally {
                    activeUploadPosts.decrementAndGet()
                }
            }
        }

        BakingFakeSim(
            onCachedTexture = { sim, serial, items ->
                val entries = items.map { (idx, _) ->
                    Incoming.CachedTextureEntry(textureIndex = idx, textureId = Messages.NULL_UUID, hostName = "sim.legacy.test")
                }
                sim.inject(Messages.agentCachedTextureResponse(sim.agent, sim.sessionId, serial, entries))
            },
        ).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(
                http,
                scope,
                appearanceBakeDebounceMs = 20L,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(loginResult(sim, rootId, cofId))
                awaitInitialWearablesSynced(sim, session)
                injectCaps(
                    session,
                    mapOf(
                        "UploadBakedTexture" to uploadBakedCap,
                        "ViewerAsset" to viewerAssetCap,
                        "GetTexture" to getTextureCap,
                    ),
                )
                setInventoryItems(session, mapOf(cofId to emptyList()))

                val wearItems = listOf(
                    InventoryItem(UUID.randomUUID(), rootId, "Skin", 13, 18, "", skinAssetId, flags = WearableType.SKIN.code),
                    InventoryItem(UUID.randomUUID(), rootId, "Eyes", 13, 18, "", eyesAssetId, flags = WearableType.EYES.code),
                    InventoryItem(UUID.randomUUID(), rootId, "Hair", 13, 18, "", hairAssetId, flags = WearableType.HAIR.code),
                    InventoryItem(UUID.randomUUID(), rootId, "Shirt", 5, 18, "", shirtAssetId, flags = WearableType.SHIRT.code),
                    InventoryItem(UUID.randomUUID(), rootId, "Pants", 5, 18, "", pantsAssetId, flags = WearableType.PANTS.code),
                    InventoryItem(UUID.randomUUID(), rootId, "Skirt", 5, 18, "", skirtAssetId, flags = WearableType.SKIRT.code),
                )
                assertTrue(session.wearItem(wearItems.first()))
                for (item in wearItems.drop(1)) {
                    assertTrue(session.wearItem(item))
                }

                sim.activitySignal.awaitCondition(timeoutMs = 8_000, what = "all 6 baked layers uploaded") {
                    val last = sim.appearancePackets.lastOrNull() ?: return@awaitCondition false
                    val te = TextureEntry.parse(last.textureEntry) ?: return@awaitCondition false
                    te.face(AvatarTextureSlots.SKIRT_BAKED).textureId != AvatarTextureSlots.IMG_INVISIBLE &&
                        uploadedCount.get() >= 6
                }

                assertTrue("Expected wearable GETs to overlap (>1), peak=${maxWearableGets.get()}", maxWearableGets.get() > 1)
                assertTrue("Expected wearable GETs bounded <=6, peak=${maxWearableGets.get()}", maxWearableGets.get() <= 6)
                assertTrue("Expected texture GETs to overlap (>1), peak=${maxTextureGets.get()}", maxTextureGets.get() > 1)
                assertTrue("Expected texture GETs bounded <=6, peak=${maxTextureGets.get()}", maxTextureGets.get() <= 6)
                assertTrue("Expected upload POSTs to overlap (>1), peak=${maxUploadPosts.get()}", maxUploadPosts.get() > 1)
                assertTrue("Expected upload POSTs bounded <=4, peak=${maxUploadPosts.get()}", maxUploadPosts.get() <= 4)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun legacyWarmRebakeServesWearablesAndTexturesFromDiskCacheWithZeroRedundantGets() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val skinAssetId = UUID.randomUUID()
        val shirtAssetId = UUID.randomUUID()
        val skinHeadTexId = UUID.randomUUID()
        val shirtTexId = UUID.randomUUID()
        val uploadBakedCap = "https://sim.legacy.test/cap/upload-baked"
        val uploaderUrl = "https://sim.legacy.test/cap/uploader"
        val viewerAssetCap = "https://sim.legacy.test/cap/viewer-asset"
        val getTextureCap = "https://sim.legacy.test/cap/get-texture"

        val assetCacheDir = Files.createTempDirectory("linkpoint-asset-cache-test").toFile()
        val textureCacheDir = Files.createTempDirectory("linkpoint-texture-cache-test").toFile()
        val assetDiskCache = DiskByteCache(assetCacheDir, initialMaxBytes = 8L * 1024L * 1024L)
        val textureDiskCache = DiskByteCache(textureCacheDir, initialMaxBytes = 8L * 1024L * 1024L)

        val skinWearableBytes = """
            LLWearable version 22
            Cached Skin
            type ${WearableType.SKIN.code}
            parameters 0
            textures 1
            ${AvatarTextureSlots.HEAD_BODYPAINT} $skinHeadTexId
        """.trimIndent().toByteArray()
        val shirtWearableBytes = """
            LLWearable version 22
            Cached Shirt
            type ${WearableType.SHIRT.code}
            parameters 0
            textures 1
            ${AvatarTextureSlots.UPPER_SHIRT} $shirtTexId
        """.trimIndent().toByteArray()
        val texJ2k = J2kEncoder.encode(
            width = 16,
            height = 16,
            components = 4,
            pixels = ByteArray(16 * 16 * 4) { idx -> if (idx % 4 == 0 || idx % 4 == 3) (-1).toByte() else 30.toByte() },
        ).bytes

        val wearableGetCount = AtomicInteger(0)
        val textureGetCount = AtomicInteger(0)
        val uploadCount = AtomicInteger(0)

        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when {
                url.contains("bodypart_id=$skinAssetId") -> {
                    wearableGetCount.incrementAndGet()
                    HttpResponse(200, skinWearableBytes)
                }

                url.contains("clothing_id=$shirtAssetId") -> {
                    wearableGetCount.incrementAndGet()
                    HttpResponse(200, shirtWearableBytes)
                }

                url.contains("texture_id=$skinHeadTexId") || url.contains("texture_id=$shirtTexId") -> {
                    textureGetCount.incrementAndGet()
                    HttpResponse(200, texJ2k)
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
                uploadBakedCap -> HttpResponse(200, Llsd.toXml(mapOf("state" to "upload", "uploader" to uploaderUrl)).toByteArray())

                uploaderUrl -> {
                    uploadCount.incrementAndGet()
                    HttpResponse(200, Llsd.toXml(mapOf("state" to "complete", "new_asset" to UUID.randomUUID())).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        try {
            BakingFakeSim(
                onCachedTexture = { sim, serial, items ->
                    val entries = items.map { (idx, _) ->
                        Incoming.CachedTextureEntry(textureIndex = idx, textureId = Messages.NULL_UUID, hostName = "sim.legacy.test")
                    }
                    sim.inject(Messages.agentCachedTextureResponse(sim.agent, sim.sessionId, serial, entries))
                },
            ).use { sim ->
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val session = ViewerSession(
                    http,
                    scope,
                    assetDiskCache = assetDiskCache,
                    textureDiskCache = textureDiskCache,
                    appearanceBakeDebounceMs = 20L,
                    endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                )
                try {
                    session.connect(loginResult(sim, rootId, cofId))
                    awaitInitialWearablesSynced(sim, session)
                    injectCaps(
                        session,
                        mapOf(
                            "UploadBakedTexture" to uploadBakedCap,
                            "ViewerAsset" to viewerAssetCap,
                            "GetTexture" to getTextureCap,
                        ),
                    )
                    setInventoryItems(session, mapOf(cofId to emptyList()))

                    val skin = InventoryItem(UUID.randomUUID(), rootId, "Cached Skin", 13, 18, "", skinAssetId, flags = WearableType.SKIN.code)
                    val shirt = InventoryItem(UUID.randomUUID(), rootId, "Cached Shirt", 5, 18, "", shirtAssetId, flags = WearableType.SHIRT.code)
                    assertTrue(session.wearItem(skin))
                    assertTrue(session.wearItem(shirt))

                    sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "initial cached bake appearance") {
                        sim.appearancePackets.any { it.wearableData.isNotEmpty() } && uploadCount.get() >= 2
                    }

                    assertEquals(2, wearableGetCount.get())
                    assertEquals(2, textureGetCount.get())
                    assertNotNull(assetDiskCache.get("wearable_bodypart_$skinAssetId"))
                    assertNotNull(assetDiskCache.get("wearable_clothing_$shirtAssetId"))
                    assertNotNull(textureDiskCache.get("tex_$skinHeadTexId"))
                    assertNotNull(textureDiskCache.get("tex_$shirtTexId"))

                    // Trigger RebakeAvatarTextures for the uploaded UPPER_BAKED texture and verify zero HTTP GETs.
                    val firstTe = TextureEntry.parse(sim.appearancePackets.last().textureEntry)!!
                    val upperBakedId = firstTe.face(AvatarTextureSlots.UPPER_BAKED).textureId
                    wearableGetCount.set(0)
                    textureGetCount.set(0)
                    val priorAppearanceCount = sim.appearancePackets.size
                    val priorUploads = uploadCount.get()

                    sim.inject(Messages.rebakeAvatarTextures(upperBakedId))
                    sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "warm rebake AgentSetAppearance") {
                        sim.appearancePackets.size > priorAppearanceCount
                    }

                    assertTrue("Expected rebake to upload fresh baked textures", uploadCount.get() > priorUploads)
                    assertEquals("Warm rebake must issue zero wearable HTTP GETs", 0, wearableGetCount.get())
                    assertEquals("Warm rebake must issue zero texture HTTP GETs", 0, textureGetCount.get())
                } finally {
                    session.logout()
                    scope.cancel()
                }
            }
        } finally {
            assetCacheDir.deleteRecursively()
            textureCacheDir.deleteRecursively()
        }
    }

    @Test
    fun cancellingSupersededLegacyBakeAbortsInFlightHttpAndSendsOnlyLatestAppearance() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val shirtAAssetId = UUID.randomUUID()
        val shirtBAssetId = UUID.randomUUID()
        val shirtATexId = UUID.randomUUID()
        val shirtBTexId = UUID.randomUUID()
        val uploadBakedCap = "https://sim.legacy.test/cap/upload-baked"
        val uploaderUrl = "https://sim.legacy.test/cap/uploader"
        val viewerAssetCap = "https://sim.legacy.test/cap/viewer-asset"
        val getTextureCap = "https://sim.legacy.test/cap/get-texture"

        fun solidJ2k(r: Int, g: Int, b: Int): ByteArray = J2kEncoder.encode(
            width = 16,
            height = 16,
            components = 4,
            pixels = ByteArray(16 * 16 * 4) { idx ->
                when (idx % 4) {
                    0 -> r.toByte()
                    1 -> g.toByte()
                    2 -> b.toByte()
                    else -> (-1).toByte()
                }
            },
        ).bytes

        val shirtABytes = """
            LLWearable version 22
            Slow Shirt A
            type ${WearableType.SHIRT.code}
            parameters 0
            textures 1
            ${AvatarTextureSlots.UPPER_SHIRT} $shirtATexId
        """.trimIndent().toByteArray()
        val shirtBBytes = """
            LLWearable version 22
            Fast Shirt B
            type ${WearableType.SHIRT.code}
            parameters 0
            textures 1
            ${AvatarTextureSlots.UPPER_SHIRT} $shirtBTexId
        """.trimIndent().toByteArray()
        val shirtATex = solidJ2k(220, 20, 20)
        val shirtBTex = solidJ2k(20, 220, 40)

        val shirtAStarted = CompletableDeferred<Unit>()
        val shirtACancelled = AtomicInteger(0)
        val uploadedById = java.util.concurrent.ConcurrentHashMap<UUID, J2kImage>()

        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when {
                url.contains("clothing_id=$shirtAAssetId") -> {
                    shirtAStarted.complete(Unit)
                    try {
                        delay(10_000L)
                        HttpResponse(200, shirtABytes)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        shirtACancelled.incrementAndGet()
                        throw e
                    }
                }

                url.contains("clothing_id=$shirtBAssetId") -> HttpResponse(200, shirtBBytes)

                url.contains("texture_id=$shirtATexId") -> HttpResponse(200, shirtATex)

                url.contains("texture_id=$shirtBTexId") -> HttpResponse(200, shirtBTex)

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
                uploadBakedCap -> HttpResponse(200, Llsd.toXml(mapOf("state" to "upload", "uploader" to uploaderUrl)).toByteArray())

                uploaderUrl -> {
                    val newAsset = UUID.randomUUID()
                    uploadedById[newAsset] = J2kDecoder.decode(body)
                    HttpResponse(200, Llsd.toXml(mapOf("state" to "complete", "new_asset" to newAsset)).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        BakingFakeSim(
            onCachedTexture = { sim, serial, items ->
                val entries = items.map { (idx, _) ->
                    Incoming.CachedTextureEntry(textureIndex = idx, textureId = Messages.NULL_UUID, hostName = "sim.legacy.test")
                }
                sim.inject(Messages.agentCachedTextureResponse(sim.agent, sim.sessionId, serial, entries))
            },
        ).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(
                http,
                scope,
                appearanceBakeDebounceMs = 15L,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(loginResult(sim, rootId, cofId))
                injectCaps(
                    session,
                    mapOf(
                        "UploadBakedTexture" to uploadBakedCap,
                        "ViewerAsset" to viewerAssetCap,
                        "GetTexture" to getTextureCap,
                    ),
                )
                setInventoryItems(session, mapOf(cofId to emptyList()))

                // Wait for initial empty wearables handshake before wearing Shirt A.
                sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "initial AgentSetAppearance") {
                    sim.appearancePackets.isNotEmpty()
                }
                val baselinePackets = sim.appearancePackets.size

                val shirtA = InventoryItem(UUID.randomUUID(), rootId, "Slow Shirt A", 5, 18, "", shirtAAssetId, flags = WearableType.SHIRT.code)
                val shirtB = InventoryItem(UUID.randomUUID(), rootId, "Fast Shirt B", 5, 18, "", shirtBAssetId, flags = WearableType.SHIRT.code)
                assertTrue(session.wearItem(shirtA))
                withTimeout(5_000L) { shirtAStarted.await() }

                // Supersede the in-flight Shirt A bake with Shirt B.
                assertTrue(session.wearItem(shirtB, replace = true))

                sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "superseded Shirt B AgentSetAppearance") {
                    sim.appearancePackets.size > baselinePackets
                }
                // Give a brief window to ensure no stale Shirt A appearance packet arrives.
                delay(150L)

                assertTrue("Expected in-flight Shirt A HTTP GET to be cancelled", shirtACancelled.get() > 0)
                val newPackets = sim.appearancePackets.drop(baselinePackets)
                assertEquals("Only the latest bake should send AgentSetAppearance", 1, newPackets.size)

                val finalTe = TextureEntry.parse(newPackets.single().textureEntry)!!
                val upperBakedImg = uploadedById[finalTe.face(AvatarTextureSlots.UPPER_BAKED).textureId]
                assertNotNull(upperBakedImg)
                assertEquals(20, upperBakedImg!!.data[0].toInt() and 0xFF)
                assertEquals(220, upperBakedImg.data[1].toInt() and 0xFF)
                assertEquals(40, upperBakedImg.data[2].toInt() and 0xFF)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun earlyAgentWearablesUpdateDuringConnectStillTriggersInitialLegacyAppearanceSync() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val http = object : Http {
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

        // Send AgentWearablesUpdate before AgentMovementComplete so ViewerSession deterministically
        // receives it while still in ConnectionState.CONNECTING.
        BakingFakeSim(
            onCompleteAgentMovement = { sim ->
                sim.inject(
                    Outgoing(
                        Msg.AgentWearablesUpdate,
                        WireWriter().uuid(sim.agent).uuid(sim.sessionId).u32(1L).u8(0).toByteArray(),
                        true,
                    ),
                )
            },
        ).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(
                http,
                scope,
                appearanceBakeDebounceMs = 15L,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(loginResult(sim, rootId, cofId))
                sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "initial AgentSetAppearance after early AgentWearablesUpdate") {
                    sim.appearancePackets.isNotEmpty()
                }
                assertTrue("Expected initial AgentSetAppearance to be sent after connect", sim.appearancePackets.isNotEmpty())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    private fun solidRgbaJ2k(r: Int, g: Int, b: Int, a: Int): ByteArray = J2kEncoder.encode(
        width = 16,
        height = 16,
        components = 4,
        pixels = ByteArray(16 * 16 * 4) { idx ->
            when (idx % 4) {
                0 -> r.toByte()
                1 -> g.toByte()
                2 -> b.toByte()
                else -> a.toByte()
            }
        },
    ).bytes

    private fun llWearableBytes(name: String, type: WearableType, textures: Map<Int, UUID>): ByteArray = buildString {
        append("LLWearable version 22\n")
        append(name).append('\n')
        append("type ").append(type.code).append('\n')
        append("parameters 0\n")
        append("textures ").append(textures.size).append('\n')
        for ((slot, id) in textures) {
            append(slot).append(' ').append(id).append('\n')
        }
    }.toByteArray()

    @Test
    fun transientUniversalFetchFailurePreservesPriorBomAndSkirtTexturesAndSetsRetryableFailure() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val uploadBakedCap = "https://sim.legacy.test/cap/upload-baked"
        val uploaderUrl = "https://sim.legacy.test/cap/uploader"
        val viewerAssetCap = "https://sim.legacy.test/cap/viewer-asset"
        val getTextureCap = "https://sim.legacy.test/cap/get-texture"

        val universalAssetId = UUID.randomUUID()
        val leftArmUniTexId = UUID.randomUUID()
        val aux2UniTexId = UUID.randomUUID()
        val skirtUniTexId = UUID.randomUUID()

        val universalBytes = llWearableBytes(
            "BoM Universal",
            WearableType.UNIVERSAL,
            mapOf(
                AvatarTextureSlots.LEFT_ARM_UNIVERSAL_TATTOO to leftArmUniTexId,
                AvatarTextureSlots.AUX2_UNIVERSAL_TATTOO to aux2UniTexId,
                AvatarTextureSlots.SKIRT_UNIVERSAL_TATTOO to skirtUniTexId,
            ),
        )
        val textureAssets = mapOf(
            leftArmUniTexId to solidRgbaJ2k(210, 120, 15, 255),
            aux2UniTexId to solidRgbaJ2k(125, 20, 205, 255),
            skirtUniTexId to solidRgbaJ2k(40, 180, 90, 255),
        )

        val failUniversalFetch = java.util.concurrent.atomic.AtomicBoolean(false)
        val uploadedById = java.util.concurrent.ConcurrentHashMap<UUID, J2kImage>()
        val uploadCount = AtomicInteger(0)

        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
                if (url.contains("clothing_id=$universalAssetId")) {
                    return if (failUniversalFetch.get()) {
                        HttpResponse(503, ByteArray(0))
                    } else {
                        HttpResponse(200, universalBytes)
                    }
                }
                for ((texId, bytes) in textureAssets) {
                    if (url.contains("texture_id=$texId")) return HttpResponse(200, bytes)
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
                uploadBakedCap -> HttpResponse(200, Llsd.toXml(mapOf("state" to "upload", "uploader" to uploaderUrl)).toByteArray())

                uploaderUrl -> {
                    val dec = J2kDecoder.decode(body)
                    val newAsset = UUID.randomUUID()
                    uploadedById[newAsset] = dec
                    uploadCount.incrementAndGet()
                    HttpResponse(200, Llsd.toXml(mapOf("state" to "complete", "new_asset" to newAsset)).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        BakingFakeSim(
            onCachedTexture = { sim, serial, items ->
                val entries = items.map { (idx, _) ->
                    Incoming.CachedTextureEntry(textureIndex = idx, textureId = Messages.NULL_UUID, hostName = "sim.legacy.test")
                }
                sim.inject(Messages.agentCachedTextureResponse(sim.agent, sim.sessionId, serial, entries))
            },
            onTransferRequest = { sim, transferId, _, _ ->
                sim.inject(Messages.transferInfo(transferId, status = Messages.TRANSFER_STATUS_UNKNOWN_SOURCE, size = 0))
            },
        ).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId))
                awaitInitialWearablesSynced(sim, session)
                injectCaps(
                    session,
                    mapOf(
                        "UploadBakedTexture" to uploadBakedCap,
                        "ViewerAsset" to viewerAssetCap,
                        "GetTexture" to getTextureCap,
                    ),
                )
                setInventoryItems(session, mapOf(cofId to emptyList()))

                val universalItem = InventoryItem(
                    UUID.randomUUID(),
                    rootId,
                    "BoM Universal",
                    5,
                    18,
                    "",
                    universalAssetId,
                    flags = WearableType.UNIVERSAL.code,
                )
                assertTrue(session.wearItem(universalItem))

                val _ = session.appearanceSyncState.awaitState(timeoutMs = 5_000, what = "initial BoM Succeeded") {
                    it is app.linkpoint.core.model.AppearanceSyncState.Succeeded
                }
                sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "initial BoM AgentSetAppearance") {
                    val last = sim.appearancePackets.lastOrNull() ?: return@awaitCondition false
                    val te = TextureEntry.parse(last.textureEntry) ?: return@awaitCondition false
                    uploadedById.containsKey(te.face(AvatarTextureSlots.LEFTARM_BAKED).textureId) &&
                        uploadedById.containsKey(te.face(AvatarTextureSlots.AUX2_BAKED).textureId) &&
                        uploadedById.containsKey(te.face(AvatarTextureSlots.SKIRT_BAKED).textureId)
                }

                val initialTe = TextureEntry.parse(sim.appearancePackets.last().textureEntry)!!
                val priorLeftArmId = initialTe.face(AvatarTextureSlots.LEFTARM_BAKED).textureId
                val priorAux2Id = initialTe.face(AvatarTextureSlots.AUX2_BAKED).textureId
                val priorSkirtId = initialTe.face(AvatarTextureSlots.SKIRT_BAKED).textureId
                assertEquals(3, uploadCount.get())
                assertEquals(AvatarTextureSlots.IMG_INVISIBLE, initialTe.face(AvatarTextureSlots.LEFTLEG_BAKED).textureId)
                assertEquals(AvatarTextureSlots.IMG_INVISIBLE, initialTe.face(AvatarTextureSlots.AUX1_BAKED).textureId)
                assertEquals(AvatarTextureSlots.IMG_INVISIBLE, initialTe.face(AvatarTextureSlots.AUX3_BAKED).textureId)

                // Simulate a transient UNIVERSAL fetch failure and trigger a rebake.
                failUniversalFetch.set(true)
                val priorAppearanceCount = sim.appearancePackets.size
                val priorUploads = uploadCount.get()
                sim.inject(Messages.rebakeAvatarTextures(priorLeftArmId))

                val _ = session.appearanceSyncState.awaitState(timeoutMs = 5_000, what = "retryable Failed on universal fetch error") {
                    it is app.linkpoint.core.model.AppearanceSyncState.Failed
                }
                sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "post-failure AgentSetAppearance") {
                    sim.appearancePackets.size > priorAppearanceCount
                }

                val syncState = session.appearanceSyncState.value
                assertTrue(
                    "Expected retryable Failed state on transient UNIVERSAL fetch error, got $syncState",
                    syncState is app.linkpoint.core.model.AppearanceSyncState.Failed && syncState.retryable,
                )
                assertEquals("Failed universal fetch must not upload replacement textures", priorUploads, uploadCount.get())

                val postFailureTe = TextureEntry.parse(sim.appearancePackets.last().textureEntry)!!
                assertEquals("LEFTARM prior baked texture must be preserved", priorLeftArmId, postFailureTe.face(AvatarTextureSlots.LEFTARM_BAKED).textureId)
                assertEquals("AUX2 prior baked texture must be preserved", priorAux2Id, postFailureTe.face(AvatarTextureSlots.AUX2_BAKED).textureId)
                assertEquals("SKIRT prior baked texture must be preserved", priorSkirtId, postFailureTe.face(AvatarTextureSlots.SKIRT_BAKED).textureId)

                val lastBakedField = ViewerSession::class.java.getDeclaredField("lastBakedTextures")
                lastBakedField.isAccessible = true
                @Suppress("UNCHECKED_CAST")
                val lastBakedMap = lastBakedField.get(session) as java.util.concurrent.ConcurrentHashMap<Int, UUID>
                assertEquals(priorLeftArmId, lastBakedMap[BakedTextureLayer.LEFTARM.bakeIndex])
                assertEquals(priorAux2Id, lastBakedMap[BakedTextureLayer.AUX2.bakeIndex])
                assertEquals(priorSkirtId, lastBakedMap[BakedTextureLayer.SKIRT.bakeIndex])
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun universalNullAssetIdAndPartialMultiUniversalFailureLeaveUncachedAndFailRetryably() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val uploadBakedCap = "https://sim.legacy.test/cap/upload-baked"
        val uploaderUrl = "https://sim.legacy.test/cap/uploader"
        val viewerAssetCap = "https://sim.legacy.test/cap/viewer-asset"
        val getTextureCap = "https://sim.legacy.test/cap/get-texture"

        val goodUniversalAssetId = UUID.randomUUID()
        val badUniversalAssetId = UUID.randomUUID()
        val leftArmUniTexId = UUID.randomUUID()

        val goodUniversalBytes = llWearableBytes(
            "Good BoM Universal",
            WearableType.UNIVERSAL,
            mapOf(AvatarTextureSlots.LEFT_ARM_UNIVERSAL_TATTOO to leftArmUniTexId),
        )
        val leftArmJ2k = solidRgbaJ2k(180, 90, 45, 255)
        val uploadCount = AtomicInteger(0)

        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when {
                url.contains("clothing_id=$goodUniversalAssetId") -> HttpResponse(200, goodUniversalBytes)
                url.contains("clothing_id=$badUniversalAssetId") -> HttpResponse(503, ByteArray(0))
                url.contains("texture_id=$leftArmUniTexId") -> HttpResponse(200, leftArmJ2k)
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
                uploadBakedCap -> HttpResponse(200, Llsd.toXml(mapOf("state" to "upload", "uploader" to uploaderUrl)).toByteArray())

                uploaderUrl -> {
                    uploadCount.incrementAndGet()
                    HttpResponse(200, Llsd.toXml(mapOf("state" to "complete", "new_asset" to UUID.randomUUID())).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        // Case 1: UNIVERSAL wearable with assetId == NULL_UUID and no prior baked textures.
        BakingFakeSim(
            onCachedTexture = { sim, serial, items ->
                val entries = items.map { (idx, _) ->
                    Incoming.CachedTextureEntry(textureIndex = idx, textureId = Messages.NULL_UUID, hostName = "sim.legacy.test")
                }
                sim.inject(Messages.agentCachedTextureResponse(sim.agent, sim.sessionId, serial, entries))
            },
            onTransferRequest = { sim, transferId, _, _ ->
                sim.inject(Messages.transferInfo(transferId, status = Messages.TRANSFER_STATUS_UNKNOWN_SOURCE, size = 0))
            },
        ).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId))
                awaitInitialWearablesSynced(sim, session)
                injectCaps(
                    session,
                    mapOf(
                        "UploadBakedTexture" to uploadBakedCap,
                        "ViewerAsset" to viewerAssetCap,
                        "GetTexture" to getTextureCap,
                    ),
                )
                setInventoryItems(session, mapOf(cofId to emptyList()))

                val nullAssetItemId = UUID.randomUUID()
                sim.inject(
                    Outgoing(
                        Msg.AgentWearablesUpdate,
                        WireWriter()
                            .uuid(sim.agent)
                            .uuid(sim.sessionId)
                            .u32(2L)
                            .u8(1)
                            .uuid(nullAssetItemId)
                            .uuid(Messages.NULL_UUID)
                            .u8(WearableType.UNIVERSAL.code)
                            .toByteArray(),
                        true,
                    ),
                )

                val _ = session.appearanceSyncState.awaitState(timeoutMs = 5_000, what = "Failed on NULL_UUID universal") {
                    it is app.linkpoint.core.model.AppearanceSyncState.Failed
                }
                val syncState = session.appearanceSyncState.value
                assertTrue(
                    "Expected retryable Failed state for NULL_UUID universal, got $syncState",
                    syncState is app.linkpoint.core.model.AppearanceSyncState.Failed && syncState.retryable,
                )
                assertEquals(0, uploadCount.get())

                val lastBakedField = ViewerSession::class.java.getDeclaredField("lastBakedTextures")
                lastBakedField.isAccessible = true
                @Suppress("UNCHECKED_CAST")
                val lastBakedMap = lastBakedField.get(session) as java.util.concurrent.ConcurrentHashMap<Int, UUID>

                val lastHashesField = ViewerSession::class.java.getDeclaredField("lastBakeCacheHashes")
                lastHashesField.isAccessible = true
                @Suppress("UNCHECKED_CAST")
                val lastHashesMap = lastHashesField.get(session) as java.util.concurrent.ConcurrentHashMap<Int, UUID>

                for (layer in listOf(
                    BakedTextureLayer.SKIRT,
                    BakedTextureLayer.LEFTARM,
                    BakedTextureLayer.LEFTLEG,
                    BakedTextureLayer.AUX1,
                    BakedTextureLayer.AUX2,
                    BakedTextureLayer.AUX3,
                )) {
                    assertFalse(
                        "lastBakedTextures must remain uncached for failed ${layer.name}",
                        lastBakedMap.containsKey(layer.bakeIndex),
                    )
                    assertFalse(
                        "lastBakeCacheHashes must remain uncached for failed ${layer.name}",
                        lastHashesMap.containsKey(layer.bakeIndex),
                    )
                }
            } finally {
                session.logout()
                scope.cancel()
            }
        }

        // Case 2: Two worn UNIVERSAL wearables where one succeeds and one fails.
        BakingFakeSim(
            onCachedTexture = { sim, serial, items ->
                val entries = items.map { (idx, _) ->
                    Incoming.CachedTextureEntry(textureIndex = idx, textureId = Messages.NULL_UUID, hostName = "sim.legacy.test")
                }
                sim.inject(Messages.agentCachedTextureResponse(sim.agent, sim.sessionId, serial, entries))
            },
            onTransferRequest = { sim, transferId, _, _ ->
                sim.inject(Messages.transferInfo(transferId, status = Messages.TRANSFER_STATUS_UNKNOWN_SOURCE, size = 0))
            },
        ).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId))
                awaitInitialWearablesSynced(sim, session)
                injectCaps(
                    session,
                    mapOf(
                        "UploadBakedTexture" to uploadBakedCap,
                        "ViewerAsset" to viewerAssetCap,
                        "GetTexture" to getTextureCap,
                    ),
                )
                setInventoryItems(session, mapOf(cofId to emptyList()))

                val goodUniversal = InventoryItem(
                    UUID.randomUUID(),
                    rootId,
                    "Good BoM Universal",
                    5,
                    18,
                    "",
                    goodUniversalAssetId,
                    flags = WearableType.UNIVERSAL.code,
                )
                val badUniversal = InventoryItem(
                    UUID.randomUUID(),
                    rootId,
                    "Bad BoM Universal",
                    5,
                    18,
                    "",
                    badUniversalAssetId,
                    flags = WearableType.UNIVERSAL.code,
                )
                assertTrue(session.wearItem(goodUniversal, replace = false))
                assertTrue(session.wearItem(badUniversal, replace = false))

                val _ = session.appearanceSyncState.awaitState(timeoutMs = 5_000, what = "Failed on partial universal fetch failure") {
                    it is app.linkpoint.core.model.AppearanceSyncState.Failed
                }
                val syncState = session.appearanceSyncState.value
                assertTrue(
                    "Expected retryable Failed state when one of multiple UNIVERSAL wearables fails, got $syncState",
                    syncState is app.linkpoint.core.model.AppearanceSyncState.Failed && syncState.retryable,
                )
                assertEquals(0, uploadCount.get())

                val lastBakedField = ViewerSession::class.java.getDeclaredField("lastBakedTextures")
                lastBakedField.isAccessible = true
                @Suppress("UNCHECKED_CAST")
                val lastBakedMap = lastBakedField.get(session) as java.util.concurrent.ConcurrentHashMap<Int, UUID>

                val lastHashesField = ViewerSession::class.java.getDeclaredField("lastBakeCacheHashes")
                lastHashesField.isAccessible = true
                @Suppress("UNCHECKED_CAST")
                val lastHashesMap = lastHashesField.get(session) as java.util.concurrent.ConcurrentHashMap<Int, UUID>

                for (layer in listOf(
                    BakedTextureLayer.SKIRT,
                    BakedTextureLayer.LEFTARM,
                    BakedTextureLayer.AUX1,
                )) {
                    assertFalse(
                        "lastBakedTextures must remain uncached for failed ${layer.name}",
                        lastBakedMap.containsKey(layer.bakeIndex),
                    )
                    assertFalse(
                        "lastBakeCacheHashes must remain uncached for failed ${layer.name}",
                        lastHashesMap.containsKey(layer.bakeIndex),
                    )
                }
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun parsedUniversalWithUnsetBomSlotsResolvesToInvisibleWithZeroUploads() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val uploadBakedCap = "https://sim.legacy.test/cap/upload-baked"
        val uploaderUrl = "https://sim.legacy.test/cap/uploader"
        val viewerAssetCap = "https://sim.legacy.test/cap/viewer-asset"
        val universalAssetId = UUID.randomUUID()

        val emptyUniversalBytes = llWearableBytes(
            "Empty BoM Universal",
            WearableType.UNIVERSAL,
            emptyMap(),
        )
        val uploadCount = AtomicInteger(0)

        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when {
                url.contains("clothing_id=$universalAssetId") -> HttpResponse(200, emptyUniversalBytes)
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
                uploadBakedCap -> HttpResponse(200, Llsd.toXml(mapOf("state" to "upload", "uploader" to uploaderUrl)).toByteArray())

                uploaderUrl -> {
                    uploadCount.incrementAndGet()
                    HttpResponse(200, Llsd.toXml(mapOf("state" to "complete", "new_asset" to UUID.randomUUID())).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        BakingFakeSim(
            onCachedTexture = { sim, serial, items ->
                val entries = items.map { (idx, _) ->
                    Incoming.CachedTextureEntry(textureIndex = idx, textureId = Messages.NULL_UUID, hostName = "sim.legacy.test")
                }
                sim.inject(Messages.agentCachedTextureResponse(sim.agent, sim.sessionId, serial, entries))
            },
        ).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, rootId, cofId))
                awaitInitialWearablesSynced(sim, session)
                injectCaps(
                    session,
                    mapOf(
                        "UploadBakedTexture" to uploadBakedCap,
                        "ViewerAsset" to viewerAssetCap,
                    ),
                )
                setInventoryItems(session, mapOf(cofId to emptyList()))

                val universalItem = InventoryItem(
                    UUID.randomUUID(),
                    rootId,
                    "Empty BoM Universal",
                    5,
                    18,
                    "",
                    universalAssetId,
                    flags = WearableType.UNIVERSAL.code,
                )
                val packetsBeforeWear = sim.appearancePackets.size
                assertTrue(session.wearItem(universalItem))

                sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "AgentCachedTexture query for unset BoM universal") {
                    sim.cachedTextureQueries.isNotEmpty()
                }
                val _ = session.appearanceSyncState.awaitState(timeoutMs = 5_000, what = "Succeeded for unset BoM universal") {
                    it is app.linkpoint.core.model.AppearanceSyncState.Succeeded
                }
                val expectedInvisibleIndices = BakedTextureLayer.entries
                    .filter { it == BakedTextureLayer.SKIRT || it.isBomOnly }
                    .map { it.bakeIndex }
                    .toSet()
                sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "AgentSetAppearance for unset BoM universal") {
                    sim.appearancePackets.size > packetsBeforeWear &&
                        sim.appearancePackets.last().wearableData.map { it.first }.toSet() == expectedInvisibleIndices
                }

                assertEquals("Legitimately unset BoM channels must require zero uploads", 0, uploadCount.get())
                val te = TextureEntry.parse(sim.appearancePackets.last().textureEntry)!!
                assertEquals(AvatarTextureSlots.IMG_INVISIBLE, te.face(AvatarTextureSlots.SKIRT_BAKED).textureId)
                assertEquals(AvatarTextureSlots.IMG_INVISIBLE, te.face(AvatarTextureSlots.LEFTARM_BAKED).textureId)
                assertEquals(AvatarTextureSlots.IMG_INVISIBLE, te.face(AvatarTextureSlots.LEFTLEG_BAKED).textureId)
                assertEquals(AvatarTextureSlots.IMG_INVISIBLE, te.face(AvatarTextureSlots.AUX1_BAKED).textureId)
                assertEquals(AvatarTextureSlots.IMG_INVISIBLE, te.face(AvatarTextureSlots.AUX2_BAKED).textureId)
                assertEquals(AvatarTextureSlots.IMG_INVISIBLE, te.face(AvatarTextureSlots.AUX3_BAKED).textureId)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun wearableSaveAndScheduledLegacyBakeSerializeAndCancelSupersededInFlightBake() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val secureSessionId = UUID.randomUUID()
        val shirtItemId = UUID.randomUUID()
        val oldShirtAssetId = UUID.randomUUID()
        val shirtTexId = UUID.randomUUID()
        val initialUpperBakeId = UUID.randomUUID()
        val scheduledUpperBakeId = UUID.randomUUID()
        val saveUpperBakeId = UUID.randomUUID()
        val uploadBakedCap = "https://sim.legacy.test/cap/upload-baked"
        val uploaderUrl = "https://sim.legacy.test/cap/uploader"
        val viewerAssetCap = "https://sim.legacy.test/cap/viewer-asset"
        val getTextureCap = "https://sim.legacy.test/cap/get-texture"

        val whiteShirtJ2k = J2kEncoder.encode(
            width = 16,
            height = 16,
            components = 4,
            pixels = ByteArray(16 * 16 * 4) { (-1).toByte() },
        ).bytes
        val initialShirtBytes = """
            LLWearable version 22
            Initial Shirt
            type ${WearableType.SHIRT.code}
            parameters 0
            textures 1
            ${AvatarTextureSlots.UPPER_SHIRT} $shirtTexId
        """.trimIndent().toByteArray()

        val uploadedShirtAssetId = AtomicReference<UUID?>(null)
        val latestSavedWearableBytes = AtomicReference<ByteArray?>(null)
        val activeBakes = AtomicInteger(0)
        val maxConcurrentBakes = AtomicInteger(0)
        val pauseNextUploadForPhase1 = java.util.concurrent.atomic.AtomicBoolean(false)
        val pauseNextUploadForPhase2 = java.util.concurrent.atomic.AtomicBoolean(false)
        val firstBakeStarted = CompletableDeferred<Unit>()
        val firstBakeCancelled = AtomicInteger(0)
        val secondBakeStarted = CompletableDeferred<Unit>()
        val secondBakeCancelled = AtomicInteger(0)
        val phase = AtomicInteger(0) // 0 = initial wear, 1 = save interrupted by schedule, 2 = schedule interrupted by save

        fun recordPeak(current: Int) {
            while (true) {
                val prev = maxConcurrentBakes.get()
                if (current <= prev || maxConcurrentBakes.compareAndSet(prev, current)) return
            }
        }

        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when {
                url.contains("clothing_id=$oldShirtAssetId") -> HttpResponse(200, initialShirtBytes)

                uploadedShirtAssetId.get()?.let { url.contains("clothing_id=$it") } == true ->
                    HttpResponse(200, latestSavedWearableBytes.get() ?: initialShirtBytes)

                url.contains("texture_id=$shirtTexId") -> HttpResponse(200, whiteShirtJ2k)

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
                uploadBakedCap -> {
                    val concurrent = activeBakes.incrementAndGet()
                    recordPeak(concurrent)
                    try {
                        if (pauseNextUploadForPhase1.compareAndSet(true, false)) {
                            firstBakeStarted.complete(Unit)
                            try {
                                delay(10_000L)
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                firstBakeCancelled.incrementAndGet()
                                throw e
                            }
                        } else if (pauseNextUploadForPhase2.compareAndSet(true, false)) {
                            secondBakeStarted.complete(Unit)
                            try {
                                delay(10_000L)
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                secondBakeCancelled.incrementAndGet()
                                throw e
                            }
                        }
                        HttpResponse(200, Llsd.toXml(mapOf("state" to "upload", "uploader" to uploaderUrl)).toByteArray())
                    } finally {
                        activeBakes.decrementAndGet()
                    }
                }

                uploaderUrl -> {
                    val assetId = when (phase.get()) {
                        0 -> initialUpperBakeId
                        1 -> scheduledUpperBakeId
                        else -> saveUpperBakeId
                    }
                    HttpResponse(200, Llsd.toXml(mapOf("state" to "complete", "new_asset" to assetId)).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        BakingFakeSim(
            onCachedTexture = { sim, serial, items ->
                val entries = items.map { (idx, _) ->
                    Incoming.CachedTextureEntry(textureIndex = idx, textureId = Messages.NULL_UUID, hostName = "sim.legacy.test")
                }
                sim.inject(Messages.agentCachedTextureResponse(sim.agent, sim.sessionId, serial, entries))
            },
            onAssetUpload = { sim, txId, assetType, payload ->
                val derivedAsset = UdpAssetUploader.deriveAssetId(txId, secureSessionId)
                latestSavedWearableBytes.set(payload.copyOf())
                uploadedShirtAssetId.set(derivedAsset)
                sim.lastUploadedAssetId = derivedAsset
                val reply = WireWriter().uuid(derivedAsset).u8(assetType).bool(true).toByteArray()
                sim.inject(Outgoing(Msg.AssetUploadComplete, reply, true))
            },
        ).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(
                http,
                scope,
                appearanceBakeDebounceMs = 10L,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(loginResult(sim, rootId, cofId, secureSessionId = secureSessionId))
                injectCaps(
                    session,
                    mapOf(
                        "UploadBakedTexture" to uploadBakedCap,
                        "ViewerAsset" to viewerAssetCap,
                        "GetTexture" to getTextureCap,
                    ),
                )
                val shirtItem = InventoryItem(
                    id = shirtItemId,
                    parentId = rootId,
                    name = "Initial Shirt",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = oldShirtAssetId,
                    flags = WearableType.SHIRT.code,
                    baseMask = InventoryItem.PERM_ALL,
                    ownerMask = InventoryItem.PERM_ALL,
                )
                setInventoryItems(session, mapOf(rootId to listOf(shirtItem), cofId to emptyList()))
                awaitInitialWearablesSynced(sim, session)

                assertTrue(session.wearItem(shirtItem))
                sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "initial wear bake") {
                    sim.appearancePackets.any { pkt ->
                        TextureEntry.parse(pkt.textureEntry)?.face(AvatarTextureSlots.UPPER_BAKED)?.textureId == initialUpperBakeId
                    }
                }
                val _ = session.appearanceSyncState.awaitState(timeoutMs = 5_000, what = "initial wear bake Succeeded") {
                    it is app.linkpoint.core.model.AppearanceSyncState.Succeeded
                }

                // Phase 1: Wearable save bake is in-flight and superseded by scheduleLegacyBake (syncAppearanceToGrid).
                phase.set(1)
                pauseNextUploadForPhase1.set(true)
                val beforePhase1Packets = sim.appearancePackets.size
                val editedShirt1 = LLWearable(
                    version = 22,
                    name = "Edited Shirt 1",
                    typeCode = WearableType.SHIRT.code,
                    parameters = mapOf(800 to 0.8f),
                    textures = mapOf(AvatarTextureSlots.UPPER_SHIRT to shirtTexId),
                )
                val save1Job = async(Dispatchers.Default) {
                    session.saveWearableInPlace(WearableType.SHIRT, editedShirt1)
                }
                withTimeout(5_000L) { firstBakeStarted.await() }
                session.syncAppearanceToGrid(forcedRebakeIndices = setOf(BakedTextureLayer.UPPER.bakeIndex))

                val _ = withTimeout(5_000L) { save1Job.await() }
                sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "scheduled bake after cancelling wearable save bake") {
                    sim.appearancePackets.size > beforePhase1Packets
                }
                val _ = session.appearanceSyncState.awaitState(timeoutMs = 5_000, what = "phase 1 scheduled bake Succeeded") {
                    it is app.linkpoint.core.model.AppearanceSyncState.Succeeded
                }
                assertTrue("Expected in-flight wearable save legacy bake to be cancelled", firstBakeCancelled.get() > 0)
                assertEquals("Legacy bakes must be strictly serialized", 1, maxConcurrentBakes.get())
                val phase1Packets = sim.appearancePackets.drop(beforePhase1Packets)
                assertEquals("Only the winning scheduled bake should emit AgentSetAppearance", 1, phase1Packets.size)
                val phase1Te = TextureEntry.parse(phase1Packets.single().textureEntry)!!
                assertEquals(scheduledUpperBakeId, phase1Te.face(AvatarTextureSlots.UPPER_BAKED).textureId)

                // Phase 2: Scheduled legacy bake is in-flight and superseded by saveWearableInPlace.
                phase.set(2)
                pauseNextUploadForPhase2.set(true)
                val beforePhase2Packets = sim.appearancePackets.size
                session.syncAppearanceToGrid(forcedRebakeIndices = setOf(BakedTextureLayer.UPPER.bakeIndex))
                withTimeout(5_000L) { secondBakeStarted.await() }

                val editedShirt2 = LLWearable(
                    version = 22,
                    name = "Edited Shirt 2",
                    typeCode = WearableType.SHIRT.code,
                    parameters = mapOf(800 to 0.4f),
                    textures = mapOf(AvatarTextureSlots.UPPER_SHIRT to shirtTexId),
                )
                val _ = withTimeout(5_000L) {
                    session.saveWearableInPlace(WearableType.SHIRT, editedShirt2)
                }
                sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "wearable save bake after cancelling scheduled bake") {
                    sim.appearancePackets.size > beforePhase2Packets
                }
                assertTrue("Expected in-flight scheduled legacy bake to be cancelled", secondBakeCancelled.get() > 0)
                assertEquals("Legacy bakes must remain strictly serialized", 1, maxConcurrentBakes.get())
                val phase2Packets = sim.appearancePackets.drop(beforePhase2Packets)
                assertEquals("Only the winning wearable save bake should emit AgentSetAppearance", 1, phase2Packets.size)
                val phase2Te = TextureEntry.parse(phase2Packets.single().textureEntry)!!
                assertEquals(saveUpperBakeId, phase2Te.face(AvatarTextureSlots.UPPER_BAKED).textureId)
                assertTrue(session.appearanceSyncState.value is app.linkpoint.core.model.AppearanceSyncState.Succeeded)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    private suspend fun assertWearableSaveLegacyBakeCancelledByLifecycle(
        triggerCancel: (ViewerSession) -> Unit,
    ) {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val secureSessionId = UUID.randomUUID()
        val shirtItemId = UUID.randomUUID()
        val oldShirtAssetId = UUID.randomUUID()
        val shirtTexId = UUID.randomUUID()
        val initialUpperBakeId = UUID.randomUUID()
        val uploadBakedCap = "https://sim.legacy.test/cap/upload-baked"
        val uploaderUrl = "https://sim.legacy.test/cap/uploader"
        val viewerAssetCap = "https://sim.legacy.test/cap/viewer-asset"
        val getTextureCap = "https://sim.legacy.test/cap/get-texture"

        val whiteShirtJ2k = J2kEncoder.encode(
            width = 16,
            height = 16,
            components = 4,
            pixels = ByteArray(16 * 16 * 4) { (-1).toByte() },
        ).bytes
        val initialShirtBytes = """
            LLWearable version 22
            Lifecycle Shirt
            type ${WearableType.SHIRT.code}
            parameters 0
            textures 1
            ${AvatarTextureSlots.UPPER_SHIRT} $shirtTexId
        """.trimIndent().toByteArray()

        val uploadedShirtAssetId = AtomicReference<UUID?>(null)
        val latestSavedWearableBytes = AtomicReference<ByteArray?>(null)
        val pauseNextUpload = java.util.concurrent.atomic.AtomicBoolean(false)
        val saveBakeStarted = CompletableDeferred<Unit>()
        val saveBakeCancelled = AtomicInteger(0)

        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when {
                url.contains("clothing_id=$oldShirtAssetId") -> HttpResponse(200, initialShirtBytes)

                uploadedShirtAssetId.get()?.let { url.contains("clothing_id=$it") } == true ->
                    HttpResponse(200, latestSavedWearableBytes.get() ?: initialShirtBytes)

                url.contains("texture_id=$shirtTexId") -> HttpResponse(200, whiteShirtJ2k)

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
                uploadBakedCap -> {
                    if (pauseNextUpload.compareAndSet(true, false)) {
                        saveBakeStarted.complete(Unit)
                        try {
                            delay(10_000L)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            saveBakeCancelled.incrementAndGet()
                            throw e
                        }
                    }
                    HttpResponse(200, Llsd.toXml(mapOf("state" to "upload", "uploader" to uploaderUrl)).toByteArray())
                }

                uploaderUrl -> {
                    HttpResponse(200, Llsd.toXml(mapOf("state" to "complete", "new_asset" to initialUpperBakeId)).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        BakingFakeSim(
            onCachedTexture = { sim, serial, items ->
                val entries = items.map { (idx, _) ->
                    Incoming.CachedTextureEntry(textureIndex = idx, textureId = Messages.NULL_UUID, hostName = "sim.legacy.test")
                }
                sim.inject(Messages.agentCachedTextureResponse(sim.agent, sim.sessionId, serial, entries))
            },
            onAssetUpload = { sim, txId, assetType, payload ->
                val derivedAsset = UdpAssetUploader.deriveAssetId(txId, secureSessionId)
                latestSavedWearableBytes.set(payload.copyOf())
                uploadedShirtAssetId.set(derivedAsset)
                sim.lastUploadedAssetId = derivedAsset
                val reply = WireWriter().uuid(derivedAsset).u8(assetType).bool(true).toByteArray()
                sim.inject(Outgoing(Msg.AssetUploadComplete, reply, true))
            },
        ).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(
                http,
                scope,
                appearanceBakeDebounceMs = 10L,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(loginResult(sim, rootId, cofId, secureSessionId = secureSessionId))
                injectCaps(
                    session,
                    mapOf(
                        "UploadBakedTexture" to uploadBakedCap,
                        "ViewerAsset" to viewerAssetCap,
                        "GetTexture" to getTextureCap,
                    ),
                )
                val shirtItem = InventoryItem(
                    id = shirtItemId,
                    parentId = rootId,
                    name = "Lifecycle Shirt",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = oldShirtAssetId,
                    flags = WearableType.SHIRT.code,
                    baseMask = InventoryItem.PERM_ALL,
                    ownerMask = InventoryItem.PERM_ALL,
                )
                setInventoryItems(session, mapOf(rootId to listOf(shirtItem), cofId to emptyList()))
                awaitInitialWearablesSynced(sim, session)

                assertTrue(session.wearItem(shirtItem))
                sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "initial wear bake") {
                    sim.appearancePackets.any { pkt ->
                        TextureEntry.parse(pkt.textureEntry)?.face(AvatarTextureSlots.UPPER_BAKED)?.textureId == initialUpperBakeId
                    }
                }
                val _ = session.appearanceSyncState.awaitState(timeoutMs = 5_000, what = "initial wear bake Succeeded") {
                    it is app.linkpoint.core.model.AppearanceSyncState.Succeeded
                }

                session.setAppearanceEditingDirty(true)
                pauseNextUpload.set(true)
                val beforeSavePackets = sim.appearancePackets.size
                val editedShirt = LLWearable(
                    version = 22,
                    name = "Lifecycle Shirt Edited",
                    typeCode = WearableType.SHIRT.code,
                    parameters = mapOf(800 to 0.5f),
                    textures = mapOf(AvatarTextureSlots.UPPER_SHIRT to shirtTexId),
                )
                val savedAssetId = coroutineScope {
                    val saveJob = async(Dispatchers.Default) {
                        session.saveWearableInPlace(WearableType.SHIRT, editedShirt)
                    }
                    withTimeout(5_000L) { saveBakeStarted.await() }

                    triggerCancel(session)

                    withTimeout(5_000L) { saveJob.await() }
                }
                assertEquals(uploadedShirtAssetId.get(), savedAssetId)
                assertTrue("Expected in-flight wearable save bake to be cancelled", saveBakeCancelled.get() > 0)
                assertEquals(
                    "Appearance sync state must remain Idle after lifecycle cancellation",
                    app.linkpoint.core.model.AppearanceSyncState.Idle,
                    session.appearanceSyncState.value,
                )
                assertTrue(
                    "Editing dirty flag must stay true when bake is cancelled before Succeeded",
                    session.isAppearanceEditingDirty.value,
                )
                delay(100L)
                assertEquals(
                    "Cancelled wearable save bake must not send AgentSetAppearance",
                    beforeSavePackets,
                    sim.appearancePackets.size,
                )
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun onRegionChangingCancelsInFlightWearableSaveLegacyBakeAndKeepsEditingDirty() = runBlocking {
        assertWearableSaveLegacyBakeCancelledByLifecycle { session ->
            val _ = session.appearanceBakeCoordinator.onRegionChanging()
        }
    }

    @Test
    fun onDisconnectedCancelsInFlightWearableSaveLegacyBakeAndKeepsEditingDirty() = runBlocking {
        assertWearableSaveLegacyBakeCancelledByLifecycle { session ->
            session.appearanceBakeCoordinator.onDisconnected()
        }
    }

    @Test
    fun lateTimedOutCachedTextureResponseDoesNotOverwriteFreshBakeOrSendAppearance() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val shirtItemId = UUID.randomUUID()
        val shirtAssetId = UUID.randomUUID()
        val shirtTexId = UUID.randomUUID()
        val freshUpperBakeId = UUID.randomUUID()
        val staleUpperBakeId = UUID.randomUUID()
        val uploadBakedCap = "https://sim.legacy.test/cap/upload-baked"
        val uploaderUrl = "https://sim.legacy.test/cap/uploader"
        val viewerAssetCap = "https://sim.legacy.test/cap/viewer-asset"
        val getTextureCap = "https://sim.legacy.test/cap/get-texture"

        val shirtBytes = llWearableBytes(
            name = "Fresh Shirt",
            type = WearableType.SHIRT,
            textures = mapOf(AvatarTextureSlots.UPPER_SHIRT to shirtTexId),
        )
        val shirtJ2k = solidRgbaJ2k(220, 40, 40, 255)
        val timedOutSerial = AtomicInteger(-1)

        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when {
                url.contains("clothing_id=$shirtAssetId") -> HttpResponse(200, shirtBytes)
                url.contains("texture_id=$shirtTexId") -> HttpResponse(200, shirtJ2k)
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
                uploadBakedCap -> HttpResponse(200, Llsd.toXml(mapOf("state" to "upload", "uploader" to uploaderUrl)).toByteArray())
                uploaderUrl -> HttpResponse(200, Llsd.toXml(mapOf("state" to "complete", "new_asset" to freshUpperBakeId)).toByteArray())
                else -> HttpResponse(404, ByteArray(0))
            }
        }

        BakingFakeSim(
            onCachedTexture = { _, serial, _ ->
                // Intentionally do not reply so performLegacyBake times out waiting for the cache response.
                val _ = timedOutSerial.compareAndSet(-1, serial)
            },
        ).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(
                http,
                scope,
                appearanceBakeDebounceMs = 10L,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(loginResult(sim, rootId, cofId))
                injectCaps(
                    session,
                    mapOf(
                        "UploadBakedTexture" to uploadBakedCap,
                        "ViewerAsset" to viewerAssetCap,
                        "GetTexture" to getTextureCap,
                    ),
                )
                val shirtItem = InventoryItem(
                    id = shirtItemId,
                    parentId = rootId,
                    name = "Fresh Shirt",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = shirtAssetId,
                    flags = WearableType.SHIRT.code,
                    baseMask = InventoryItem.PERM_ALL,
                    ownerMask = InventoryItem.PERM_ALL,
                )
                setInventoryItems(session, mapOf(rootId to listOf(shirtItem), cofId to emptyList()))
                awaitInitialLegacyAppearancePacket(sim, session)

                assertTrue(session.wearItem(shirtItem))
                sim.activitySignal.awaitCondition(timeoutMs = 6_000, what = "fresh upper bake after cache timeout") {
                    sim.appearancePackets.any { pkt ->
                        TextureEntry.parse(pkt.textureEntry)?.face(AvatarTextureSlots.UPPER_BAKED)?.textureId == freshUpperBakeId
                    }
                }
                val _ = session.appearanceSyncState.awaitState(timeoutMs = 5_000, what = "legacy bake Succeeded") {
                    it is app.linkpoint.core.model.AppearanceSyncState.Succeeded
                }
                val serial = timedOutSerial.get()
                assertTrue("Expected timed-out AgentCachedTexture serial to be recorded", serial >= 0)

                val beforeLatePackets = sim.appearancePackets.size
                sim.inject(
                    Messages.agentCachedTextureResponse(
                        agentId = sim.agent,
                        sessionId = sim.sessionId,
                        serialNum = serial,
                        wearables = listOf(
                            Incoming.CachedTextureEntry(
                                textureIndex = BakedTextureLayer.UPPER.bakeIndex,
                                textureId = staleUpperBakeId,
                                hostName = "sim.legacy.test",
                            ),
                        ),
                    ),
                )
                sim.inject(
                    Outgoing(
                        Msg.ChatFromSimulator,
                        WireWriter()
                            .str1("Sim")
                            .uuid(UUID(0, 0))
                            .uuid(UUID(0, 0))
                            .u8(1)
                            .u8(1)
                            .u8(1)
                            .vec3(0f, 0f, 0f)
                            .str2("late-cache-response-processed")
                            .toByteArray(),
                        true,
                    ),
                )
                val _ = session.chat.awaitState(timeoutMs = 5_000, what = "late cache response processed barrier") {
                    it.any { c -> c.text == "late-cache-response-processed" }
                }
                assertEquals(
                    "Late timed-out AgentCachedTextureResponse must not emit AgentSetAppearance",
                    beforeLatePackets,
                    sim.appearancePackets.size,
                )

                // A subsequent appearance broadcast reading lastBakedTextures must still carry freshUpperBakeId.
                session.syncAvatarAppearance(VisualParams.defaultParams())
                sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "AgentSetAppearance after late response") {
                    sim.appearancePackets.size > beforeLatePackets
                }
                val latestTe = TextureEntry.parse(sim.appearancePackets.last().textureEntry)!!
                assertEquals(
                    "Late timed-out AgentCachedTextureResponse must not overwrite freshly uploaded bake",
                    freshUpperBakeId,
                    latestTe.face(AvatarTextureSlots.UPPER_BAKED).textureId,
                )
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun lateCachedTextureResponseAfterClearedClothingLayerDoesNotRestoreStaleTexture() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val shapeItemId = UUID.randomUUID()
        val shapeAssetId = UUID.randomUUID()
        val shirtItemId = UUID.randomUUID()
        val shirtAssetId = UUID.randomUUID()
        val shirtTexId = UUID.randomUUID()
        val initialUpperBakeId = UUID.randomUUID()
        val staleUpperBakeId = UUID.randomUUID()
        val uploadBakedCap = "https://sim.legacy.test/cap/upload-baked"
        val uploaderUrl = "https://sim.legacy.test/cap/uploader"
        val viewerAssetCap = "https://sim.legacy.test/cap/viewer-asset"
        val getTextureCap = "https://sim.legacy.test/cap/get-texture"

        val shapeBytes = llWearableBytes(
            name = "Base Shape",
            type = WearableType.SHAPE,
            textures = emptyMap(),
        )
        val shirtBytes = llWearableBytes(
            name = "Removable Shirt",
            type = WearableType.SHIRT,
            textures = mapOf(AvatarTextureSlots.UPPER_SHIRT to shirtTexId),
        )
        val shirtJ2k = solidRgbaJ2k(40, 120, 220, 255)
        val firstBakeSerial = AtomicInteger(-1)

        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when {
                url.contains("bodypart_id=$shapeAssetId") -> HttpResponse(200, shapeBytes)
                url.contains("clothing_id=$shirtAssetId") -> HttpResponse(200, shirtBytes)
                url.contains("texture_id=$shirtTexId") -> HttpResponse(200, shirtJ2k)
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
                uploadBakedCap -> HttpResponse(200, Llsd.toXml(mapOf("state" to "upload", "uploader" to uploaderUrl)).toByteArray())
                uploaderUrl -> HttpResponse(200, Llsd.toXml(mapOf("state" to "complete", "new_asset" to initialUpperBakeId)).toByteArray())
                else -> HttpResponse(404, ByteArray(0))
            }
        }

        BakingFakeSim(
            onCachedTexture = { sim, serial, items ->
                val _ = firstBakeSerial.compareAndSet(-1, serial)
                val entries = items.map { (idx, _) ->
                    Incoming.CachedTextureEntry(textureIndex = idx, textureId = Messages.NULL_UUID, hostName = "sim.legacy.test")
                }
                sim.inject(Messages.agentCachedTextureResponse(sim.agent, sim.sessionId, serial, entries))
            },
        ).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(
                http,
                scope,
                appearanceBakeDebounceMs = 10L,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(loginResult(sim, rootId, cofId))
                injectCaps(
                    session,
                    mapOf(
                        "UploadBakedTexture" to uploadBakedCap,
                        "ViewerAsset" to viewerAssetCap,
                        "GetTexture" to getTextureCap,
                    ),
                )
                val shapeItem = InventoryItem(
                    id = shapeItemId,
                    parentId = rootId,
                    name = "Base Shape",
                    assetType = 13,
                    invType = 18,
                    description = "",
                    assetId = shapeAssetId,
                    flags = WearableType.SHAPE.code,
                    baseMask = InventoryItem.PERM_ALL,
                    ownerMask = InventoryItem.PERM_ALL,
                )
                val shirtItem = InventoryItem(
                    id = shirtItemId,
                    parentId = rootId,
                    name = "Removable Shirt",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = shirtAssetId,
                    flags = WearableType.SHIRT.code,
                    baseMask = InventoryItem.PERM_ALL,
                    ownerMask = InventoryItem.PERM_ALL,
                )
                setInventoryItems(session, mapOf(rootId to listOf(shapeItem, shirtItem), cofId to emptyList()))
                awaitInitialWearablesSynced(sim, session)

                assertTrue(session.wearItem(shapeItem))
                assertTrue(session.wearItem(shirtItem))
                sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "initial shirt bake") {
                    sim.appearancePackets.any { pkt ->
                        TextureEntry.parse(pkt.textureEntry)?.face(AvatarTextureSlots.UPPER_BAKED)?.textureId == initialUpperBakeId
                    }
                }
                val _ = session.appearanceSyncState.awaitState(timeoutMs = 5_000, what = "initial shirt bake Succeeded") {
                    it is app.linkpoint.core.model.AppearanceSyncState.Succeeded
                }

                // Remove the shirt so UPPER clears to default in Stage 4.
                val beforeClearPackets = sim.appearancePackets.size
                assertTrue(session.takeOffWearable(WearableType.SHIRT))
                sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "cleared upper layer AgentSetAppearance") {
                    sim.appearancePackets.size > beforeClearPackets &&
                        TextureEntry.parse(sim.appearancePackets.last().textureEntry)
                            ?.face(AvatarTextureSlots.UPPER_BAKED)
                            ?.textureId != initialUpperBakeId
                }
                val _ = session.appearanceSyncState.awaitState(timeoutMs = 5_000, what = "cleared layer bake Succeeded") {
                    it is app.linkpoint.core.model.AppearanceSyncState.Succeeded
                }

                val beforeLatePackets = sim.appearancePackets.size
                val recordedFirstSerial = firstBakeSerial.get()
                assertTrue("Expected first bake serial to be recorded", recordedFirstSerial >= 0)
                sim.inject(
                    Messages.agentCachedTextureResponse(
                        agentId = sim.agent,
                        sessionId = sim.sessionId,
                        serialNum = recordedFirstSerial,
                        wearables = listOf(
                            Incoming.CachedTextureEntry(
                                textureIndex = BakedTextureLayer.UPPER.bakeIndex,
                                textureId = staleUpperBakeId,
                                hostName = "sim.legacy.test",
                            ),
                        ),
                    ),
                )
                delay(150L)
                assertEquals(
                    "Late AgentCachedTextureResponse after clearing clothing layer must not emit AgentSetAppearance",
                    beforeLatePackets,
                    sim.appearancePackets.size,
                )

                session.syncAvatarAppearance(VisualParams.defaultParams())
                sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "AgentSetAppearance after late response on cleared layer") {
                    sim.appearancePackets.size > beforeLatePackets
                }
                val latestTe = TextureEntry.parse(sim.appearancePackets.last().textureEntry)!!
                assertNotEquals(
                    "Late AgentCachedTextureResponse must not re-populate cleared UPPER_BAKED slot",
                    staleUpperBakeId,
                    latestTe.face(AvatarTextureSlots.UPPER_BAKED).textureId,
                )
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun forcedRebakeIgnoresStaleCachedUuidEvenOnUploadFailureAndFiltersUnsetTexture() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val shirtItemId = UUID.randomUUID()
        val shirtAssetId = UUID.randomUUID()
        val shirtTexId = UUID.randomUUID()
        val initialUpperBakeId = UUID.randomUUID()
        val staleCachedUpperId = UUID.randomUUID()
        val rebakedUpperId = UUID.randomUUID()
        val uploadBakedCap = "https://sim.legacy.test/cap/upload-baked"
        val uploaderUrl = "https://sim.legacy.test/cap/uploader"
        val viewerAssetCap = "https://sim.legacy.test/cap/viewer-asset"
        val getTextureCap = "https://sim.legacy.test/cap/get-texture"

        val shirtBytes = llWearableBytes(
            name = "Rebake Shirt",
            type = WearableType.SHIRT,
            textures = mapOf(AvatarTextureSlots.UPPER_SHIRT to shirtTexId),
        )
        val shirtJ2k = solidRgbaJ2k(60, 180, 90, 255)
        val failUploads = java.util.concurrent.atomic.AtomicBoolean(false)
        val nextUploadedId = AtomicReference(initialUpperBakeId)
        val returnStaleCacheForUpper = java.util.concurrent.atomic.AtomicBoolean(false)

        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when {
                url.contains("clothing_id=$shirtAssetId") -> HttpResponse(200, shirtBytes)
                url.contains("texture_id=$shirtTexId") -> HttpResponse(200, shirtJ2k)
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
                uploadBakedCap -> {
                    if (failUploads.get()) {
                        HttpResponse(500, ByteArray(0))
                    } else {
                        HttpResponse(200, Llsd.toXml(mapOf("state" to "upload", "uploader" to uploaderUrl)).toByteArray())
                    }
                }

                uploaderUrl -> {
                    HttpResponse(200, Llsd.toXml(mapOf("state" to "complete", "new_asset" to nextUploadedId.get())).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        BakingFakeSim(
            onCachedTexture = { sim, serial, items ->
                val entries = items.map { (idx, _) ->
                    val texId = when {
                        returnStaleCacheForUpper.get() && idx == BakedTextureLayer.UPPER.bakeIndex -> staleCachedUpperId
                        idx == BakedTextureLayer.HEAD.bakeIndex -> AvatarTextureSlots.IMG_DEFAULT_AVATAR
                        else -> Messages.NULL_UUID
                    }
                    Incoming.CachedTextureEntry(textureIndex = idx, textureId = texId, hostName = "sim.legacy.test")
                }
                sim.inject(Messages.agentCachedTextureResponse(sim.agent, sim.sessionId, serial, entries))
            },
        ).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(
                http,
                scope,
                appearanceBakeDebounceMs = 10L,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(loginResult(sim, rootId, cofId, secureSessionId = Messages.NULL_UUID))
                injectCaps(
                    session,
                    mapOf(
                        "UploadBakedTexture" to uploadBakedCap,
                        "ViewerAsset" to viewerAssetCap,
                        "GetTexture" to getTextureCap,
                    ),
                )
                val shirtItem = InventoryItem(
                    id = shirtItemId,
                    parentId = rootId,
                    name = "Rebake Shirt",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = shirtAssetId,
                    flags = WearableType.SHIRT.code,
                    baseMask = InventoryItem.PERM_ALL,
                    ownerMask = InventoryItem.PERM_ALL,
                )
                setInventoryItems(session, mapOf(rootId to listOf(shirtItem), cofId to emptyList()))
                awaitInitialWearablesSynced(sim, session)

                assertTrue(session.wearItem(shirtItem))
                sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "initial rebake shirt upload") {
                    sim.appearancePackets.any { pkt ->
                        TextureEntry.parse(pkt.textureEntry)?.face(AvatarTextureSlots.UPPER_BAKED)?.textureId == initialUpperBakeId
                    }
                }
                val _ = session.appearanceSyncState.awaitState(timeoutMs = 5_000, what = "initial bake Succeeded") {
                    it is app.linkpoint.core.model.AppearanceSyncState.Succeeded
                }
                // HEAD returned IMG_DEFAULT_AVATAR in AgentCachedTextureResponse and must not be cached in wearableData.
                assertTrue(
                    "Unset texture UUID in AgentCachedTextureResponse must not be accepted as a cache hit",
                    sim.appearancePackets.last().wearableData.none { (idx, _) -> idx == BakedTextureLayer.HEAD.bakeIndex },
                )

                // Phase 1: Forced rebake where simulator returns staleCachedUpperId and upload fails.
                // lastBakedTextures must NOT be polluted with staleCachedUpperId before Stage 4 runs.
                returnStaleCacheForUpper.set(true)
                failUploads.set(true)
                val beforeFailedRebakePackets = sim.appearancePackets.size
                session.syncAppearanceToGrid(forcedRebakeIndices = setOf(BakedTextureLayer.UPPER.bakeIndex))
                sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "failed forced rebake AgentSetAppearance") {
                    sim.appearancePackets.size > beforeFailedRebakePackets
                }
                val failedRebakeTe = TextureEntry.parse(sim.appearancePackets.last().textureEntry)!!
                assertEquals(
                    "Failed forced rebake must preserve prior valid bake instead of stale cached UUID",
                    initialUpperBakeId,
                    failedRebakeTe.face(AvatarTextureSlots.UPPER_BAKED).textureId,
                )

                // Phase 2: Forced rebake succeeds and uploads rebakedUpperId despite stale cached UUID.
                failUploads.set(false)
                nextUploadedId.set(rebakedUpperId)
                val beforeSuccessRebakePackets = sim.appearancePackets.size
                session.syncAppearanceToGrid(forcedRebakeIndices = setOf(BakedTextureLayer.UPPER.bakeIndex))
                sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "successful forced rebake AgentSetAppearance") {
                    sim.appearancePackets.size > beforeSuccessRebakePackets
                }
                val successRebakeTe = TextureEntry.parse(sim.appearancePackets.last().textureEntry)!!
                assertEquals(
                    "Successful forced rebake must commit newly uploaded texture instead of stale cached UUID",
                    rebakedUpperId,
                    successRebakeTe.face(AvatarTextureSlots.UPPER_BAKED).textureId,
                )
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun mismatchedAgentIdCachedTextureResponseDoesNotConsumeActiveWaiter() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val shirtItemId = UUID.randomUUID()
        val shirtAssetId = UUID.randomUUID()
        val wrongAgentUpperId = UUID.randomUUID()
        val realAgentUpperId = UUID.randomUUID()
        val uploadCount = AtomicInteger(0)

        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                uploadCount.incrementAndGet()
                return HttpResponse(404, ByteArray(0))
            }
        }

        BakingFakeSim(
            onCachedTexture = { sim, serial, items ->
                // First inject a colliding serialNum addressed to another agent.
                val wrongEntries = items.map { (idx, _) ->
                    val texId = if (idx == BakedTextureLayer.UPPER.bakeIndex) wrongAgentUpperId else Messages.NULL_UUID
                    Incoming.CachedTextureEntry(textureIndex = idx, textureId = texId, hostName = "other.sim.test")
                }
                sim.inject(Messages.agentCachedTextureResponse(UUID.randomUUID(), UUID.randomUUID(), serial, wrongEntries))

                // Then inject the real response for the local agent on the same serial.
                val realEntries = items.map { (idx, _) ->
                    val texId = if (idx == BakedTextureLayer.UPPER.bakeIndex) realAgentUpperId else Messages.NULL_UUID
                    Incoming.CachedTextureEntry(textureIndex = idx, textureId = texId, hostName = "sim.legacy.test")
                }
                sim.inject(Messages.agentCachedTextureResponse(sim.agent, sim.sessionId, serial, realEntries))
            },
        ).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(
                http,
                scope,
                appearanceBakeDebounceMs = 10L,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(loginResult(sim, rootId, cofId))
                val shirtItem = InventoryItem(
                    id = shirtItemId,
                    parentId = rootId,
                    name = "Cached Shirt",
                    assetType = 5,
                    invType = 18,
                    description = "",
                    assetId = shirtAssetId,
                    flags = WearableType.SHIRT.code,
                    baseMask = InventoryItem.PERM_ALL,
                    ownerMask = InventoryItem.PERM_ALL,
                )
                setInventoryItems(session, mapOf(rootId to listOf(shirtItem), cofId to emptyList()))
                awaitInitialWearablesSynced(sim, session)

                assertTrue(session.wearItem(shirtItem))
                sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "AgentSetAppearance with real cached upper bake") {
                    sim.appearancePackets.any { pkt ->
                        TextureEntry.parse(pkt.textureEntry)?.face(AvatarTextureSlots.UPPER_BAKED)?.textureId == realAgentUpperId
                    }
                }
                assertEquals("Real cache hit should avoid redundant uploads", 0, uploadCount.get())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun uploadLegacyBakedTextureParsesWhitespacePaddedStringNewAssetWithoutUdpFallback() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val secureSessionId = UUID.randomUUID()
        val shirtAssetId = UUID.randomUUID()
        val shirtTexId = UUID.randomUUID()
        val cachedHeadId = UUID.randomUUID()
        val cachedLowerId = UUID.randomUUID()
        val cachedEyesId = UUID.randomUUID()
        val cachedHairId = UUID.randomUUID()
        val mintedUpperAssetId = UUID.randomUUID()
        val uploadBakedCap = "https://sim.legacy.test/cap/upload-baked"
        val uploaderUrl = "https://sim.legacy.test/cap/upload-baked/step2"
        val viewerAssetCap = "https://sim.legacy.test/cap/viewer-asset"
        val getTextureCap = "https://sim.legacy.test/cap/get-texture"

        val shirtJ2k = J2kEncoder.encode(
            width = 16,
            height = 16,
            components = 4,
            pixels = ByteArray(16 * 16 * 4) { idx -> if (idx % 4 == 0) 200.toByte() else (-1).toByte() },
        ).bytes
        val shirtWearableBytes = """
            LLWearable version 22
            String UUID Shirt
            type 4
            parameters 0
            textures 1
            ${AvatarTextureSlots.UPPER_SHIRT} $shirtTexId
        """.trimIndent().toByteArray()

        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when {
                url.contains("clothing_id=$shirtAssetId") -> HttpResponse(200, shirtWearableBytes)
                url.contains("texture_id=$shirtTexId") -> HttpResponse(200, shirtJ2k)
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
                uploadBakedCap -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("state" to "upload", "uploader" to uploaderUrl)).toByteArray(),
                )

                uploaderUrl -> {
                    val xml = Llsd.toXml(mapOf("state" to "complete", "new_asset" to "  $mintedUpperAssetId \n"))
                    HttpResponse(200, xml.toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        BakingFakeSim(
            onCachedTexture = { sim, serial, items ->
                val entries = items.map { (idx, _) ->
                    val tex = when (idx) {
                        BakedTextureLayer.HEAD.bakeIndex -> cachedHeadId
                        BakedTextureLayer.LOWER.bakeIndex -> cachedLowerId
                        BakedTextureLayer.EYES.bakeIndex -> cachedEyesId
                        BakedTextureLayer.HAIR.bakeIndex -> cachedHairId
                        else -> Messages.NULL_UUID
                    }
                    Incoming.CachedTextureEntry(textureIndex = idx, textureId = tex, hostName = "sim.legacy.test")
                }
                sim.inject(Messages.agentCachedTextureResponse(sim.agent, sim.sessionId, serial, entries))
            },
        ).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(
                http,
                scope,
                appearanceBakeDebounceMs = 10L,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(loginResult(sim, rootId, cofId, secureSessionId = secureSessionId))
                awaitInitialWearablesSynced(sim, session)
                injectCaps(
                    session,
                    mapOf(
                        "UploadBakedTexture" to uploadBakedCap,
                        "ViewerAsset" to viewerAssetCap,
                        "GetTexture" to getTextureCap,
                    ),
                )
                setInventoryItems(session, mapOf(cofId to emptyList()))

                val shirt = InventoryItem(UUID.randomUUID(), rootId, "String UUID Shirt", 5, 18, "", shirtAssetId, flags = WearableType.SHIRT.code)
                assertTrue(session.wearItem(shirt))
                sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "AgentSetAppearance with string-encoded new_asset") {
                    sim.appearancePackets.any { pkt ->
                        TextureEntry.parse(pkt.textureEntry)?.face(AvatarTextureSlots.UPPER_BAKED)?.textureId == mintedUpperAssetId
                    }
                }
                assertTrue("HTTP string new_asset must not trigger UDP fallback", sim.assetUploadRequests.isEmpty())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun uploadLegacyBakedTextureFallsBackToStringAssetIdWhenNewAssetIsNil() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val secureSessionId = UUID.randomUUID()
        val shirtAssetId = UUID.randomUUID()
        val shirtTexId = UUID.randomUUID()
        val cachedHeadId = UUID.randomUUID()
        val cachedLowerId = UUID.randomUUID()
        val cachedEyesId = UUID.randomUUID()
        val cachedHairId = UUID.randomUUID()
        val fallbackAssetId = UUID.randomUUID()
        val uploadBakedCap = "https://sim.legacy.test/cap/upload-baked"
        val uploaderUrl = "https://sim.legacy.test/cap/upload-baked/step2"
        val viewerAssetCap = "https://sim.legacy.test/cap/viewer-asset"
        val getTextureCap = "https://sim.legacy.test/cap/get-texture"

        val shirtJ2k = J2kEncoder.encode(
            width = 16,
            height = 16,
            components = 4,
            pixels = ByteArray(16 * 16 * 4) { idx -> if (idx % 4 == 1) 200.toByte() else (-1).toByte() },
        ).bytes
        val shirtWearableBytes = """
            LLWearable version 22
            Fallback AssetId Shirt
            type 4
            parameters 0
            textures 1
            ${AvatarTextureSlots.UPPER_SHIRT} $shirtTexId
        """.trimIndent().toByteArray()

        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when {
                url.contains("clothing_id=$shirtAssetId") -> HttpResponse(200, shirtWearableBytes)
                url.contains("texture_id=$shirtTexId") -> HttpResponse(200, shirtJ2k)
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
                uploadBakedCap -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("state" to "upload", "uploader" to uploaderUrl)).toByteArray(),
                )

                uploaderUrl -> {
                    val xml = Llsd.toXml(
                        mapOf(
                            "state" to "complete",
                            "new_asset" to Messages.NULL_UUID.toString(),
                            "asset_id" to " $fallbackAssetId ",
                        ),
                    )
                    HttpResponse(200, xml.toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        BakingFakeSim(
            onCachedTexture = { sim, serial, items ->
                val entries = items.map { (idx, _) ->
                    val tex = when (idx) {
                        BakedTextureLayer.HEAD.bakeIndex -> cachedHeadId
                        BakedTextureLayer.LOWER.bakeIndex -> cachedLowerId
                        BakedTextureLayer.EYES.bakeIndex -> cachedEyesId
                        BakedTextureLayer.HAIR.bakeIndex -> cachedHairId
                        else -> Messages.NULL_UUID
                    }
                    Incoming.CachedTextureEntry(textureIndex = idx, textureId = tex, hostName = "sim.legacy.test")
                }
                sim.inject(Messages.agentCachedTextureResponse(sim.agent, sim.sessionId, serial, entries))
            },
        ).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(
                http,
                scope,
                appearanceBakeDebounceMs = 10L,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(loginResult(sim, rootId, cofId, secureSessionId = secureSessionId))
                awaitInitialWearablesSynced(sim, session)
                injectCaps(
                    session,
                    mapOf(
                        "UploadBakedTexture" to uploadBakedCap,
                        "ViewerAsset" to viewerAssetCap,
                        "GetTexture" to getTextureCap,
                    ),
                )
                setInventoryItems(session, mapOf(cofId to emptyList()))

                val shirt = InventoryItem(UUID.randomUUID(), rootId, "Fallback AssetId Shirt", 5, 18, "", shirtAssetId, flags = WearableType.SHIRT.code)
                assertTrue(session.wearItem(shirt))
                sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "AgentSetAppearance with string-encoded asset_id fallback") {
                    sim.appearancePackets.any { pkt ->
                        TextureEntry.parse(pkt.textureEntry)?.face(AvatarTextureSlots.UPPER_BAKED)?.textureId == fallbackAssetId
                    }
                }
                assertTrue("HTTP string asset_id fallback must not trigger UDP fallback", sim.assetUploadRequests.isEmpty())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun uploadLegacyBakedTextureMalformedAndNilStringUuidsStillFallbackToUdpOrFailLayer() = runBlocking {
        val shirtAssetId = UUID.randomUUID()
        val shirtTexId = UUID.randomUUID()
        val cachedHeadId = UUID.randomUUID()
        val cachedLowerId = UUID.randomUUID()
        val cachedEyesId = UUID.randomUUID()
        val cachedHairId = UUID.randomUUID()
        val uploadBakedCap = "https://sim.legacy.test/cap/upload-baked"
        val uploaderUrl = "https://sim.legacy.test/cap/upload-baked/step2"
        val viewerAssetCap = "https://sim.legacy.test/cap/viewer-asset"
        val getTextureCap = "https://sim.legacy.test/cap/get-texture"

        val shirtJ2k = J2kEncoder.encode(
            width = 16,
            height = 16,
            components = 4,
            pixels = ByteArray(16 * 16 * 4) { idx -> if (idx % 4 == 2) 200.toByte() else (-1).toByte() },
        ).bytes
        val shirtWearableBytes = """
            LLWearable version 22
            Invalid UUID Shirt
            type 4
            parameters 0
            textures 1
            ${AvatarTextureSlots.UPPER_SHIRT} $shirtTexId
        """.trimIndent().toByteArray()

        fun buildHttp(step2Map: Map<String, Any?>): Http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when {
                url.contains("clothing_id=$shirtAssetId") -> HttpResponse(200, shirtWearableBytes)
                url.contains("texture_id=$shirtTexId") -> HttpResponse(200, shirtJ2k)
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
                uploadBakedCap -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("state" to "upload", "uploader" to uploaderUrl)).toByteArray(),
                )

                uploaderUrl -> HttpResponse(200, Llsd.toXml(step2Map).toByteArray())

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        // Case 1: Malformed new_asset and nil asset_id with valid secureSessionId -> falls back to UDP upload.
        val rootId1 = UUID.randomUUID()
        val cofId1 = UUID.randomUUID()
        val secureSessionId = UUID.randomUUID()
        BakingFakeSim(
            onCachedTexture = { sim, serial, items ->
                val entries = items.map { (idx, _) ->
                    val tex = when (idx) {
                        BakedTextureLayer.HEAD.bakeIndex -> cachedHeadId
                        BakedTextureLayer.LOWER.bakeIndex -> cachedLowerId
                        BakedTextureLayer.EYES.bakeIndex -> cachedEyesId
                        BakedTextureLayer.HAIR.bakeIndex -> cachedHairId
                        else -> Messages.NULL_UUID
                    }
                    Incoming.CachedTextureEntry(textureIndex = idx, textureId = tex, hostName = "sim.legacy.test")
                }
                sim.inject(Messages.agentCachedTextureResponse(sim.agent, sim.sessionId, serial, entries))
            },
            onAssetUploadDetailed = { sim, req ->
                val expectedAssetId = UdpAssetUploader.deriveAssetId(req.transactionId, secureSessionId)
                if (req.inlineData.isEmpty()) {
                    sim.startInboundXferUpload(expectedAssetId, req.assetType)
                } else {
                    sim.completedXferUploads += expectedAssetId to req.inlineData.copyOf()
                    val reply = WireWriter().uuid(expectedAssetId).u8(req.assetType).bool(true).toByteArray()
                    sim.inject(Outgoing(Msg.AssetUploadComplete, reply, true))
                }
            },
        ).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(
                buildHttp(
                    mapOf(
                        "state" to "complete",
                        "new_asset" to "not-a-valid-uuid",
                        "asset_id" to Messages.NULL_UUID.toString(),
                    ),
                ),
                scope,
                appearanceBakeDebounceMs = 10L,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(loginResult(sim, rootId1, cofId1, secureSessionId = secureSessionId))
                awaitInitialWearablesSynced(sim, session)
                injectCaps(
                    session,
                    mapOf(
                        "UploadBakedTexture" to uploadBakedCap,
                        "ViewerAsset" to viewerAssetCap,
                        "GetTexture" to getTextureCap,
                    ),
                )
                setInventoryItems(session, mapOf(cofId1 to emptyList()))

                val shirt = InventoryItem(UUID.randomUUID(), rootId1, "Malformed UUID Shirt", 5, 18, "", shirtAssetId, flags = WearableType.SHIRT.code)
                assertTrue(session.wearItem(shirt))
                sim.activitySignal.awaitCondition(timeoutMs = 5_000, what = "UDP fallback upload after malformed/nil string UUIDs") {
                    sim.completedXferUploads.isNotEmpty() && sim.appearancePackets.any { it.wearableData.isNotEmpty() }
                }
                assertTrue("Malformed/nil string UUIDs must trigger UDP fallback", sim.assetUploadRequests.isNotEmpty())
                val (udpAssetId, _) = sim.completedXferUploads.last()
                val te = TextureEntry.parse(sim.appearancePackets.last().textureEntry)!!
                assertEquals(udpAssetId, te.face(AvatarTextureSlots.UPPER_BAKED).textureId)
            } finally {
                session.logout()
                scope.cancel()
            }
        }

        // Case 2: Nil UUID string with NULL_UUID secureSessionId -> UDP fallback unavailable -> records layer failure.
        val rootId2 = UUID.randomUUID()
        val cofId2 = UUID.randomUUID()
        BakingFakeSim(
            onCachedTexture = { sim, serial, items ->
                val entries = items.map { (idx, _) ->
                    val tex = when (idx) {
                        BakedTextureLayer.HEAD.bakeIndex -> cachedHeadId
                        BakedTextureLayer.LOWER.bakeIndex -> cachedLowerId
                        BakedTextureLayer.EYES.bakeIndex -> cachedEyesId
                        BakedTextureLayer.HAIR.bakeIndex -> cachedHairId
                        else -> Messages.NULL_UUID
                    }
                    Incoming.CachedTextureEntry(textureIndex = idx, textureId = tex, hostName = "sim.legacy.test")
                }
                sim.inject(Messages.agentCachedTextureResponse(sim.agent, sim.sessionId, serial, entries))
            },
        ).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(
                buildHttp(
                    mapOf(
                        "state" to "complete",
                        "new_asset" to Messages.NULL_UUID.toString(),
                    ),
                ),
                scope,
                appearanceBakeDebounceMs = 10L,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(loginResult(sim, rootId2, cofId2, secureSessionId = Messages.NULL_UUID))
                awaitInitialWearablesSynced(sim, session)
                injectCaps(
                    session,
                    mapOf(
                        "UploadBakedTexture" to uploadBakedCap,
                        "ViewerAsset" to viewerAssetCap,
                        "GetTexture" to getTextureCap,
                    ),
                )
                setInventoryItems(session, mapOf(cofId2 to emptyList()))

                val shirt = InventoryItem(UUID.randomUUID(), rootId2, "Nil UUID Shirt", 5, 18, "", shirtAssetId, flags = WearableType.SHIRT.code)
                assertTrue(session.wearItem(shirt))
                val _ = session.appearanceSyncState.awaitState(timeoutMs = 5_000, what = "AppearanceSyncState.Failed on nil string UUID") {
                    it is app.linkpoint.core.model.AppearanceSyncState.Failed
                }
                assertTrue("UDP fallback must not run when secureSessionId is NULL_UUID", sim.assetUploadRequests.isEmpty())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }
}
