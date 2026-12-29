package app.linkpoint.core

import app.linkpoint.core.appearance.AvatarLayerCompositor
import app.linkpoint.core.appearance.BakedTextureLayer
import app.linkpoint.core.benchmark.BenchmarkReporter
import app.linkpoint.core.cache.DiskByteCache
import app.linkpoint.core.image.J2kEncoder
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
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
import app.linkpoint.core.scene.AvatarTextureSlots
import app.linkpoint.core.scene.LLWearable
import app.linkpoint.core.scene.TextureEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Repeatable CPU-bound benchmark for 6-layer legacy avatar baking (8 wearables, 14 patterned
 * 128x128 J2K textures composited onto 256x256 baked layers without synthetic network sleeps).
 *
 * Verifies real decoding, compositing, and J2K encoding cost, parallel cold-bake speedup over
 * sequential baking on multi-core hosts, and zero redundant HTTP GETs on a subsequent warm rebake
 * backed by [DiskByteCache].
 */
class LegacyBakingBenchmarkTest {

    private class BenchmarkSim : AutoCloseable {
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 200 }
        val agent: UUID = UUID.randomUUID()
        val sessionId: UUID = UUID.randomUUID()
        val appearanceTextureEntries = CopyOnWriteArrayList<ByteArray>()
        val appearanceSignal = TestSignal()

        @Volatile var running = true
        private var seq = 0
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
                if (p.reliable) send(Messages.packetAck(listOf(p.sequence)))
                when (p.messageId) {
                    Msg.CompleteAgentMovement -> {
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
                        val body = WireWriter().uuid(agent).uuid(sessionId).u32(1L).u8(0).toByteArray()
                        send(Outgoing(Msg.AgentWearablesUpdate, body, true))
                    }

                    Msg.AgentCachedTexture -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid()
                        val serial = r.s32()
                        val count = r.u8()
                        val entries = (0 until count).map {
                            r.uuid()
                            val texIdx = r.u8()
                            Incoming.CachedTextureEntry(textureIndex = texIdx, textureId = Messages.NULL_UUID, hostName = "bench.test")
                        }
                        send(Messages.agentCachedTextureResponse(agent, sessionId, serial, entries))
                    }

                    Msg.AgentSetAppearance -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid()
                        r.u32()
                        r.vec3()
                        val wCount = r.u8()
                        repeat(wCount) {
                            r.uuid()
                            r.u8()
                        }
                        val te = r.bin2()
                        appearanceTextureEntries += te
                        appearanceSignal.signal()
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
            }
        }.apply {
            isDaemon = true
            start()
        }

        private fun send(out: Outgoing, zero: Boolean = false) {
            val dest = client ?: return
            val s = ++seq
            val flags = if (out.reliable) PacketFlags.RELIABLE else 0
            val bytes = if (zero) PacketCodec.encodeZeroCoded(s, flags, out.id, out.body) else PacketCodec.encode(s, flags, out.id, out.body)
            socket.send(DatagramPacket(bytes, bytes.size, dest))
        }

        override fun close() {
            running = false
            socket.close()
            thread.join(1_000)
        }
    }

    @Test
    fun sixLayerColdBakeAchievesParallelSpeedupAndZeroRedundantGetsOnWarmRebake() = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val uploadBakedCap = "https://bench.legacy.test/cap/upload-baked"
        val uploaderUrl = "https://bench.legacy.test/cap/uploader"
        val viewerAssetCap = "https://bench.legacy.test/cap/viewer-asset"
        val getTextureCap = "https://bench.legacy.test/cap/get-texture"

        // Use realistic 128x128 patterned RGBA J2K textures so decode, 256x256 compositing,
        // and J2K encoding perform real wavelet/EBCOT work instead of collapsing 16x16 solids.
        fun patternedJ2k(r: Int, g: Int, b: Int, a: Int = 255, size: Int = 128): ByteArray {
            val pixels = ByteArray(size * size * 4)
            var out = 0
            for (y in 0 until size) {
                for (x in 0 until size) {
                    val checker = if (((x shr 3) xor (y shr 3)) and 1 == 0) 14 else -14
                    val gradX = (x * 24) / size
                    val gradY = (y * 24) / size
                    pixels[out++] = (r + checker + gradX).coerceIn(0, 255).toByte()
                    pixels[out++] = (g + checker + gradY).coerceIn(0, 255).toByte()
                    pixels[out++] = (b - checker + ((gradX + gradY) shr 1)).coerceIn(0, 255).toByte()
                    pixels[out++] = a.coerceIn(0, 255).toByte()
                }
            }
            return J2kEncoder.encode(
                width = size,
                height = size,
                components = 4,
                pixels = pixels,
            ).bytes
        }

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

        // 8 wearables, 14 unique textures spanning all 6 classic baked layers (HEAD, UPPER, LOWER, EYES, SKIRT, HAIR).
        val skinAssetId = UUID.randomUUID()
        val eyesAssetId = UUID.randomUUID()
        val hairAssetId = UUID.randomUUID()
        val shirtAssetId = UUID.randomUUID()
        val jacketAssetId = UUID.randomUUID()
        val tattooAssetId = UUID.randomUUID()
        val alphaAssetId = UUID.randomUUID()
        val skirtAssetId = UUID.randomUUID()

        val headSkinTex = UUID.randomUUID()
        val upperSkinTex = UUID.randomUUID()
        val lowerSkinTex = UUID.randomUUID()
        val eyesTex = UUID.randomUUID()
        val hairTex = UUID.randomUUID()
        val shirtTex = UUID.randomUUID()
        val upperJacketTex = UUID.randomUUID()
        val lowerJacketTex = UUID.randomUUID()
        val headTattooTex = UUID.randomUUID()
        val upperTattooTex = UUID.randomUUID()
        val lowerTattooTex = UUID.randomUUID()
        val lowerAlphaTex = UUID.randomUUID()
        val hairAlphaTex = UUID.randomUUID()
        val skirtTex = UUID.randomUUID()

        val wearableAssets = mapOf(
            skinAssetId to wearableBytes(
                "Bench Skin",
                WearableType.SKIN,
                mapOf(
                    AvatarTextureSlots.HEAD_BODYPAINT to headSkinTex,
                    AvatarTextureSlots.UPPER_BODYPAINT to upperSkinTex,
                    AvatarTextureSlots.LOWER_BODYPAINT to lowerSkinTex,
                ),
            ),
            eyesAssetId to wearableBytes("Bench Eyes", WearableType.EYES, mapOf(AvatarTextureSlots.EYES_IRIS to eyesTex)),
            hairAssetId to wearableBytes("Bench Hair", WearableType.HAIR, mapOf(AvatarTextureSlots.HAIR to hairTex)),
            shirtAssetId to wearableBytes("Bench Shirt", WearableType.SHIRT, mapOf(AvatarTextureSlots.UPPER_SHIRT to shirtTex)),
            jacketAssetId to wearableBytes(
                "Bench Jacket",
                WearableType.JACKET,
                mapOf(
                    AvatarTextureSlots.UPPER_JACKET to upperJacketTex,
                    AvatarTextureSlots.LOWER_JACKET to lowerJacketTex,
                ),
            ),
            tattooAssetId to wearableBytes(
                "Bench Tattoo",
                WearableType.TATTOO,
                mapOf(
                    AvatarTextureSlots.HEAD_TATTOO to headTattooTex,
                    AvatarTextureSlots.UPPER_TATTOO to upperTattooTex,
                    AvatarTextureSlots.LOWER_TATTOO to lowerTattooTex,
                ),
            ),
            alphaAssetId to wearableBytes(
                "Bench Alpha",
                WearableType.ALPHA,
                mapOf(
                    AvatarTextureSlots.LOWER_ALPHA to lowerAlphaTex,
                    AvatarTextureSlots.HAIR_ALPHA to hairAlphaTex,
                ),
            ),
            skirtAssetId to wearableBytes("Bench Skirt", WearableType.SKIRT, mapOf(AvatarTextureSlots.SKIRT to skirtTex)),
        )
        val textureAssets = mapOf(
            headSkinTex to patternedJ2k(220, 180, 150),
            upperSkinTex to patternedJ2k(220, 180, 150),
            lowerSkinTex to patternedJ2k(220, 180, 150),
            eyesTex to patternedJ2k(60, 130, 210),
            hairTex to patternedJ2k(80, 55, 35),
            shirtTex to patternedJ2k(190, 40, 40),
            upperJacketTex to patternedJ2k(40, 60, 160),
            lowerJacketTex to patternedJ2k(40, 60, 160),
            headTattooTex to patternedJ2k(30, 30, 30, 180),
            upperTattooTex to patternedJ2k(30, 30, 30, 180),
            lowerTattooTex to patternedJ2k(30, 30, 30, 180),
            lowerAlphaTex to patternedJ2k(255, 255, 255, 255),
            hairAlphaTex to patternedJ2k(255, 255, 255, 255),
            skirtTex to patternedJ2k(170, 140, 50),
        )
        assertEquals(8, wearableAssets.size)
        assertEquals(14, textureAssets.size)

        // Warm up J2K decoder/encoder and compositor so JIT compilation does not skew timings.
        repeat(2) {
            val warmupImg = AvatarLayerCompositor.decodeBounded(textureAssets.values.first())!!
            val _ = AvatarLayerCompositor.compositeToJ2k(
                BakedTextureLayer.EYES,
                listOf(AvatarLayerCompositor.LayerInput(warmupImg)),
            )
        }

        val wearItems = listOf(
            InventoryItem(UUID.randomUUID(), rootId, "Bench Skin", 13, 18, "", skinAssetId, flags = WearableType.SKIN.code),
            InventoryItem(UUID.randomUUID(), rootId, "Bench Eyes", 13, 18, "", eyesAssetId, flags = WearableType.EYES.code),
            InventoryItem(UUID.randomUUID(), rootId, "Bench Hair", 13, 18, "", hairAssetId, flags = WearableType.HAIR.code),
            InventoryItem(UUID.randomUUID(), rootId, "Bench Shirt", 5, 18, "", shirtAssetId, flags = WearableType.SHIRT.code),
            InventoryItem(UUID.randomUUID(), rootId, "Bench Jacket", 5, 18, "", jacketAssetId, flags = WearableType.JACKET.code),
            InventoryItem(UUID.randomUUID(), rootId, "Bench Tattoo", 5, 18, "", tattooAssetId, flags = WearableType.TATTOO.code),
            InventoryItem(UUID.randomUUID(), rootId, "Bench Alpha", 5, 18, "", alphaAssetId, flags = WearableType.ALPHA.code),
            InventoryItem(UUID.randomUUID(), rootId, "Bench Skirt", 5, 18, "", skirtAssetId, flags = WearableType.SKIRT.code),
        )

        // Measure sequential CPU-bound baseline (parse, J2K decode, 256x256 composite, J2K encode)
        // with zero synthetic network sleeps.
        val classicLayers = BakedTextureLayer.entries.filter { !it.isBomOnly }
        assertEquals(6, classicLayers.size)
        val wearablesByType = wearItems.groupBy { WearableType.fromCode(it.flags)!! }
            .mapValues { (wType, items) ->
                items.map { WornWearable(wearableType = wType, itemId = it.id, assetId = it.assetId!!, name = it.name) }
            }
        val seqRunsMs = DoubleArray(3)
        for (seqRun in seqRunsMs.indices) {
            val seqStartNs = System.nanoTime()
            val seqParsed = HashMap<UUID, LLWearable>()
            for (layer in classicLayers) {
                val inputs = ArrayList<AvatarLayerCompositor.LayerInput>()
                for (wType in layer.contributingWearables) {
                    val slots = layer.textureSlotsFor(wType)
                    for (worn in wearablesByType[wType].orEmpty()) {
                        val parsed = seqParsed.getOrPut(worn.assetId) {
                            LLWearable.parse(wearableAssets.getValue(worn.assetId))
                        }
                        for (slot in slots) {
                            val texId = parsed.textures[slot.teIndex] ?: continue
                            val decoded = AvatarLayerCompositor.decodeBounded(textureAssets.getValue(texId)) ?: continue
                            inputs += AvatarLayerCompositor.LayerInput(decoded, isAlphaMask = slot.isAlphaMask)
                        }
                    }
                }
                val _ = AvatarLayerCompositor.compositeToJ2k(layer, inputs)
            }
            seqRunsMs[seqRun] = (System.nanoTime() - seqStartNs) / 1_000_000.0
        }
        seqRunsMs.sort()
        val sequentialMs = seqRunsMs[seqRunsMs.size / 2]

        val wearableGets = AtomicInteger(0)
        val textureGets = AtomicInteger(0)
        val uploadStep1Posts = AtomicInteger(0)
        val uploadStep2Posts = AtomicInteger(0)

        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
                for ((assetId, bytes) in wearableAssets) {
                    if (url.contains("bodypart_id=$assetId") || url.contains("clothing_id=$assetId")) {
                        wearableGets.incrementAndGet()
                        return HttpResponse(200, bytes)
                    }
                }
                for ((texId, bytes) in textureAssets) {
                    if (url.contains("texture_id=$texId")) {
                        textureGets.incrementAndGet()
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
                    uploadStep1Posts.incrementAndGet()
                    HttpResponse(200, Llsd.toXml(mapOf("state" to "upload", "uploader" to uploaderUrl)).toByteArray())
                }

                uploaderUrl -> {
                    uploadStep2Posts.incrementAndGet()
                    HttpResponse(200, Llsd.toXml(mapOf("state" to "complete", "new_asset" to UUID.randomUUID())).toByteArray())
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        val sampleCount = 5
        val coldLatenciesMs = DoubleArray(sampleCount)
        val coldSpeedups = DoubleArray(sampleCount)
        val warmLatenciesMs = DoubleArray(sampleCount)

        val skeleton = listOf(
            InventoryFolder(rootId, null, "My Inventory", 8, 1),
            InventoryFolder(cofId, rootId, "Current Outfit", ViewerSession.FT_CURRENT_OUTFIT, 1),
        )

        for (sampleIdx in 0 until sampleCount) {
            wearableGets.set(0)
            textureGets.set(0)
            uploadStep1Posts.set(0)
            uploadStep2Posts.set(0)

            val assetCacheDir = Files.createTempDirectory("linkpoint-bench-asset-cache").toFile()
            val textureCacheDir = Files.createTempDirectory("linkpoint-bench-texture-cache").toFile()
            val assetDiskCache = DiskByteCache(assetCacheDir, initialMaxBytes = 16L * 1024L * 1024L)
            val textureDiskCache = DiskByteCache(textureCacheDir, initialMaxBytes = 16L * 1024L * 1024L)

            BenchmarkSim().use { sim ->
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val session = ViewerSession(
                    http = http,
                    scope = scope,
                    assetDiskCache = assetDiskCache,
                    textureDiskCache = textureDiskCache,
                    appearanceBakeDebounceMs = 5L,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
                try {
                    session.connect(
                        LoginResult(
                            agentId = sim.agent.toString(),
                            sessionId = sim.sessionId.toString(),
                            secureSessionId = UUID.randomUUID().toString(),
                            circuitCode = 99 + sampleIdx,
                            simIp = "127.0.0.1",
                            simPort = sim.socket.localPort,
                            seedCapability = "",
                            firstName = "Bench",
                            lastName = "Tester",
                            regionX = 256000,
                            regionY = 256000,
                            message = "",
                            buddies = emptyList(),
                            inventoryRootId = rootId.toString(),
                            mfaHash = null,
                            raw = emptyMap(),
                            inventorySkeleton = skeleton,
                        ),
                    )
                    val capsField = ViewerSession::class.java.getDeclaredField("_capabilities")
                    capsField.isAccessible = true
                    @Suppress("UNCHECKED_CAST")
                    (capsField.get(session) as MutableStateFlow<Map<String, String>>).value = mapOf(
                        "UploadBakedTexture" to uploadBakedCap,
                        "ViewerAsset" to viewerAssetCap,
                        "GetTexture" to getTextureCap,
                    )
                    val invField = ViewerSession::class.java.getDeclaredField("_inventory")
                    invField.isAccessible = true
                    @Suppress("UNCHECKED_CAST")
                    val invFlow = invField.get(session) as MutableStateFlow<InventoryState>
                    val curInv = invFlow.value
                    invFlow.value = curInv.copy(items = curInv.items + (cofId to emptyList()), loaded = curInv.loaded + cofId)

                    // Wait for initial empty wearables handshake to settle.
                    sim.appearanceSignal.awaitCondition(timeoutMs = 5_000L, what = "initial AgentSetAppearance") {
                        sim.appearanceTextureEntries.isNotEmpty()
                    }
                    val beforeColdCount = sim.appearanceTextureEntries.size

                    // Seed worn wearables directly so we measure a single cold performLegacyBake() cleanly without debounce noise.
                    session.wornWearablesStore.seedForTest(wearablesByType, syncedFromServer = true)

                    val coldStartNs = System.nanoTime()
                    session.syncAppearanceToGrid()
                    sim.appearanceSignal.awaitCondition(timeoutMs = 8_000L, what = "cold bake AgentSetAppearance") {
                        sim.appearanceTextureEntries.size > beforeColdCount
                    }
                    val parallelColdMs = (System.nanoTime() - coldStartNs) / 1_000_000.0
                    coldLatenciesMs[sampleIdx] = parallelColdMs
                    coldSpeedups[sampleIdx] = sequentialMs / parallelColdMs

                    assertTrue("Expected AgentSetAppearance after cold bake", sim.appearanceTextureEntries.size > beforeColdCount)
                    assertEquals(8, wearableGets.get())
                    assertEquals(14, textureGets.get())
                    assertEquals(6, uploadStep1Posts.get())
                    assertEquals(6, uploadStep2Posts.get())

                    val coldTe = TextureEntry.parse(sim.appearanceTextureEntries.last())!!
                    for (layer in classicLayers) {
                        val bakedId = coldTe.face(layer.textureEntrySlot).textureId
                        assertNotEquals("Expected baked UUID for ${layer.name}", Messages.NULL_UUID, bakedId)
                        assertNotEquals("Expected non-invisible UUID for ${layer.name}", AvatarTextureSlots.IMG_INVISIBLE, bakedId)
                    }

                    // Warm rebake: reset counters, rebake all 6 layers, and verify zero redundant HTTP GETs.
                    wearableGets.set(0)
                    textureGets.set(0)
                    uploadStep1Posts.set(0)
                    uploadStep2Posts.set(0)
                    val beforeWarmCount = sim.appearanceTextureEntries.size

                    val warmStartNs = System.nanoTime()
                    session.syncAppearanceToGrid()
                    sim.appearanceSignal.awaitCondition(timeoutMs = 8_000L, what = "warm rebake AgentSetAppearance") {
                        sim.appearanceTextureEntries.size > beforeWarmCount
                    }
                    warmLatenciesMs[sampleIdx] = (System.nanoTime() - warmStartNs) / 1_000_000.0

                    assertTrue("Expected AgentSetAppearance after warm rebake", sim.appearanceTextureEntries.size > beforeWarmCount)
                    assertEquals("Warm rebake must issue zero wearable GETs", 0, wearableGets.get())
                    assertEquals("Warm rebake must issue zero texture GETs", 0, textureGets.get())
                    assertEquals(6, uploadStep1Posts.get())
                    assertEquals(6, uploadStep2Posts.get())
                } finally {
                    session.logout()
                    scope.cancel()
                    val _ = assetCacheDir.deleteRecursively()
                    val _ = textureCacheDir.deleteRecursively()
                }
            }
        }

        BenchmarkReporter.recordSamples(
            suite = "LegacyBakingBenchmarkTest",
            metric = "cold_bake_6_layers_latency",
            unit = "ms",
            samples = coldLatenciesMs,
        )
        BenchmarkReporter.recordSamples(
            suite = "LegacyBakingBenchmarkTest",
            metric = "cold_bake_speedup_vs_sequential",
            unit = "ratio",
            samples = coldSpeedups,
            direction = BenchmarkReporter.Direction.HIGHER_IS_BETTER,
        )
        BenchmarkReporter.recordSamples(
            suite = "LegacyBakingBenchmarkTest",
            metric = "warm_rebake_6_layers_latency",
            unit = "ms",
            samples = warmLatenciesMs,
        )

        val medianColdMs = coldLatenciesMs.sorted()[sampleCount / 2]
        val medianSpeedup = coldSpeedups.sorted()[sampleCount / 2]
        if (Runtime.getRuntime().availableProcessors() >= 2) {
            assertTrue(
                "Expected parallel 6-layer cold bake to beat sequential CPU-bound baking " +
                    "(sequential=${"%.1f".format(sequentialMs)}ms, parallel=${"%.1f".format(medianColdMs)}ms, " +
                    "speedup=${"%.2f".format(medianSpeedup)}x)",
                medianSpeedup > 1.0,
            )
        }
    }
}
