package app.linkpoint.core

import app.linkpoint.core.audio.SoundFetcher
import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.cache.BackgroundAssetCacheEngine
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.MapItemType
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Received
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.AnimFetcher
import app.linkpoint.core.scene.LegacyMaterialFetcher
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.Deflater

class RuntimeTierPropagationCoreTest {

    private fun fixture(name: String): ByteArray = File(javaClass.getResource("/j2k/$name")!!.toURI()).readBytes()

    @Test
    fun `SynchronizedLruMap updateMaxEntries trims oldest entries immediately and enforces new cap`() {
        val map = SynchronizedLruMap<Int, String>(maxEntries = 10)
        for (i in 1..10) {
            val _ = map.put(i, "v$i")
        }
        assertEquals(10, map.size)

        // Touch key 1 so it becomes most-recently-used; keys 2..8 should be evicted when shrinking to 3.
        assertEquals("v1", map[1])
        map.updateMaxEntries(3)

        assertEquals(3, map.size)
        assertEquals("v1", map[1])
        assertEquals("v9", map[9])
        assertEquals("v10", map[10])
        assertNull(map[2])
        assertNull(map[8])

        // Subsequent puts stay bounded by the updated cap of 3.
        val _ = map.put(11, "v11")
        assertEquals(3, map.size)
        assertEquals("v11", map[11])
    }

    @Test
    fun `ViewerSession applyDeviceTier lowers inventory, chat, and LRU map caps and trims live state`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = ViewerSession(
                http = noopHttp(),
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                deviceTier = DeviceTier.STANDARD,
                logoutTimeoutMs = 500L,
            )
            val standard = DeviceTierDefaults.STANDARD
            val constrained = DeviceTierDefaults.CONSTRAINED

            assertEquals(DeviceTier.STANDARD, session.deviceTier)
            assertEquals(standard.inventoryMaxLoadedItems, session.currentInventoryMaxLoadedItems)
            assertEquals(standard.inventoryMaxLoadedFolders, session.currentInventoryMaxLoadedFolders)
            assertEquals(standard.maxChatEntries, session.currentMaxChatEntries)
            assertEquals(standard.maxGroupChatEntriesPerSession, session.currentMaxGroupChatPerSession)
            assertEquals(standard.maxTotalGroupAndConferenceChatEntries, session.currentMaxTotalGroupAndConferenceChatEntries)
            assertEquals(standard.taskInventoryCacheCap, session.currentTaskInventoryCacheCap)
            assertEquals(standard.mapBlocksCacheCap, session.currentMapBlocksCacheCap)
            assertEquals(standard.mapItemsCacheCap, session.currentMapItemsCacheCap)

            // Populate local chat, group chat, and all 4 LRU maps above CONSTRAINED caps.
            val peerId = UUID.randomUUID()
            session.hydrateChatHistory(
                (1..450).map { i ->
                    ChatEntry(
                        id = -(500L - i),
                        kind = ChatKind.LOCAL,
                        fromId = peerId,
                        fromName = "Resident",
                        text = "local-$i",
                        timestampMs = i.toLong(),
                        isHistorical = true,
                    )
                },
            )
            val groupIds = List(10) { UUID.randomUUID() }
            session.hydrateGroupChatHistory(
                groupIds.associateWith { gid ->
                    (1..200).map { i ->
                        GroupChatEntry(
                            id = -(300L - i),
                            groupId = gid,
                            fromId = peerId,
                            fromName = "Member",
                            text = "grp-$i",
                            timestampMs = i.toLong(),
                            isHistorical = true,
                        )
                    }
                },
            )

            val agentId = UUID.randomUUID()
            val batch1 = (1..100).map { i -> Triple(2000 + i, 2000, "Region $i") }
            val batch2 = (101..180).map { i -> Triple(2000 + i, 2000, "Region $i") }
            session.dispatchMessageForTest(encodeMapBlockReply(agentId, batch1))
            session.dispatchMessageForTest(encodeMapBlockReply(agentId, batch2))

            for (i in 1..60) {
                session.dispatchMessageForTest(encodeMapItemReply(agentId, MapItemType.PG_EVENT, 3000 + i, 3000, "Event $i"))
            }
            for (i in 1..40) {
                session.dispatchMessageForTest(encodeReplyTaskInventory(UUID(0x5555L, i.toLong()), ""))
            }
            session.flushPendingMapState()

            assertEquals(450, session.chat.value.size)
            assertEquals(180, session.mapBlocks.value.size)
            assertEquals(60, session.mapItems.value.size)
            assertEquals(40, session.taskInventories.value.size)
            assertEquals(40, session.taskInventoryStates.value.size)

            // Downgrade runtime tier in place.
            session.applyDeviceTier(DeviceTier.CONSTRAINED)

            assertEquals(DeviceTier.CONSTRAINED, session.deviceTier)
            assertEquals(constrained.inventoryMaxLoadedItems, session.currentInventoryMaxLoadedItems)
            assertEquals(constrained.inventoryMaxLoadedFolders, session.currentInventoryMaxLoadedFolders)
            assertEquals(constrained.inventoryMaxKnownIds, session.currentMaxKnownInventoryIds)
            assertEquals(constrained.maxChatEntries, session.currentMaxChatEntries)
            assertEquals(constrained.maxGroupChatEntriesPerSession, session.currentMaxGroupChatPerSession)
            assertEquals(constrained.maxRetainedGroupChatSessions, session.currentMaxRetainedGroupChatSessions)
            assertEquals(constrained.maxRetainedConferenceChatSessions, session.currentMaxRetainedConferenceChatSessions)
            assertEquals(constrained.maxTotalGroupAndConferenceChatEntries, session.currentMaxTotalGroupAndConferenceChatEntries)
            assertEquals(constrained.taskInventoryCacheCap, session.currentTaskInventoryCacheCap)
            assertEquals(constrained.mapBlocksCacheCap, session.currentMapBlocksCacheCap)
            assertEquals(constrained.mapItemsCacheCap, session.currentMapItemsCacheCap)

            // Local chat trimmed to 300 newest entries.
            assertEquals(constrained.maxChatEntries, session.chat.value.size)
            assertEquals("local-151", session.chat.value.first().text)
            assertEquals("local-450", session.chat.value.last().text)

            // Group chat trimmed per-session (<= 150), session count (<= 8), and globally (<= 1000).
            assertTrue(session.groupChat.value.size <= constrained.maxRetainedGroupChatSessions)
            assertTrue(session.groupChat.value.values.all { it.size <= constrained.maxGroupChatEntriesPerSession })
            val totalGroupAndConf = session.groupChat.value.values.sumOf { it.size } +
                session.conferenceChat.value.values.sumOf { it.size }
            assertTrue(
                "Expected total group+conference chat <= ${constrained.maxTotalGroupAndConferenceChatEntries}, got $totalGroupAndConf",
                totalGroupAndConf <= constrained.maxTotalGroupAndConferenceChatEntries,
            )

            // Bounded LRU maps trimmed to CONSTRAINED caps and snapshots republished.
            assertEquals(constrained.taskInventoryCacheCap, session.taskInventories.value.size)
            assertEquals(constrained.taskInventoryCacheCap, session.taskInventoryStates.value.size)
            assertEquals(constrained.mapBlocksCacheCap, session.mapBlocks.value.size)
            assertEquals(constrained.mapItemsCacheCap, session.mapItems.value.size)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `ViewerSession startInventoryCrawl gates on live inventoryAutoCrawlAllFolders after downgrade`() {
        val sim = FakeSim()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val rootId = UUID.randomUUID()
            val outfitsId = UUID.randomUUID()
            val nonEssentialId = UUID.randomUUID()
            val skeleton = listOf(
                InventoryFolder(id = rootId, parentId = UUID(0L, 0L), name = "My Inventory", typeDefault = 8, version = 1),
                InventoryFolder(id = outfitsId, parentId = rootId, name = "Current Outfit", typeDefault = 46, version = 1),
                InventoryFolder(id = nonEssentialId, parentId = rootId, name = "Misc Archive", typeDefault = -1, version = 1),
            )
            val fetchedFolders = CopyOnWriteArrayList<UUID>()
            val seedUrl = "http://127.0.0.1/seed"
            val fetchCapUrl = "http://127.0.0.1/cap/FetchInventoryDescendents2"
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
                ): HttpResponse {
                    if (url == seedUrl) {
                        val caps = mapOf("FetchInventoryDescendents2" to fetchCapUrl)
                        return HttpResponse(200, Llsd.toXml(caps).toByteArray())
                    }
                    if (url == fetchCapUrl) {
                        val req = Llsd.parseXml(body) as? Map<*, *>
                        val reqFolders = (req?.get("folders") as? List<*>)
                            .orEmpty()
                            .mapNotNull { entry ->
                                val m = entry as? Map<*, *> ?: return@mapNotNull null
                                when (val raw = m["folder_id"]) {
                                    is UUID -> raw
                                    is String -> runCatching { UUID.fromString(raw) }.getOrNull()
                                    else -> null
                                }
                            }
                        val _ = fetchedFolders.addAll(reqFolders)
                        val resp = mapOf(
                            "folders" to reqFolders.map { fid ->
                                mapOf(
                                    "folder_id" to fid,
                                    "version" to 1,
                                    "descendents" to 0,
                                    "categories" to emptyList<Any>(),
                                    "items" to emptyList<Any>(),
                                )
                            },
                        )
                        return HttpResponse(200, Llsd.toXml(resp).toByteArray())
                    }
                    return HttpResponse(404, ByteArray(0))
                }
            }
            val login = LoginResult(
                agentId = sim.agent.toString(),
                sessionId = UUID.randomUUID().toString(),
                secureSessionId = "",
                circuitCode = 99,
                simIp = "127.0.0.1",
                simPort = sim.socket.localPort,
                seedCapability = seedUrl,
                firstName = "Crawl",
                lastName = "Gate",
                regionX = 256000,
                regionY = 256256,
                message = "",
                buddies = emptyList(),
                inventoryRootId = rootId.toString(),
                inventorySkeleton = skeleton,
                mfaHash = null,
                raw = emptyMap(),
            )
            val session = ViewerSession(
                http = http,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                deviceTier = DeviceTier.STANDARD,
                logoutTimeoutMs = 500L,
            )
            // Downgrade before connecting so the live inventoryAutoCrawlAllFolders flag is false.
            session.applyDeviceTier(DeviceTier.CONSTRAINED)
            runBlocking {
                session.connect(login)
                val _ = session.capabilities.awaitState(timeoutMs = 5_000L, what = "FetchInventoryDescendents2 cap") {
                    "FetchInventoryDescendents2" in it
                }
                session.startInventoryCrawl(batchSize = 2, maxConcurrentBatches = 1, batchDelayMs = 0L)
                val _ = session.inventory.awaitState(timeoutMs = 5_000L, what = "essential folder loaded") {
                    outfitsId in it.loaded
                }
                val _ = session.inventoryCrawlProgress.awaitState(timeoutMs = 5_000L, what = "inventory crawl complete") {
                    !it.isCrawling
                }
            }
            assertTrue("Essential folder should be crawled", outfitsId in fetchedFolders)
            assertFalse("Non-essential folder must not be auto-crawled on CONSTRAINED", nonEssentialId in fetchedFolders)
        } finally {
            scope.cancel()
            sim.close()
        }
    }

    @Test
    fun `asset fetchers and BackgroundAssetCacheEngine updateCacheLimits shrink caps and evict surplus`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val tempDir = Files.createTempDirectory("runtime_tier_core_cache").toFile()
        try {
            // 1. TextureFetcher: populate 3 decoded textures, then shrink decoded cache limit to 1 texture's size.
            val tex1 = UUID.randomUUID()
            val tex2 = UUID.randomUUID()
            val tex3 = UUID.randomUUID()
            val j2kBytes = fixture("rev5.j2k")
            val texHttp = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(200, j2kBytes)

                override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))
            }
            val textures = TextureFetcher(
                http = texHttp,
                scope = scope,
                capability = { "http://127.0.0.1/cap/GetTexture" },
                maxDecodedCacheBytes = 1024L * 1024L,
                maxMipCacheBytes = 512L * 1024L,
                maxStagedRawBytes = 512L * 1024L,
            )
            runBlocking {
                assertTrue(textures.request(tex1))
                assertTrue(textures.request(tex2))
                assertTrue(textures.request(tex3))
                scope.awaitIdle(timeoutMs = 5_000L, what = "decoded textures")
            }
            val decoded1 = textures.peek(tex1)
            assertNotNull(decoded1)
            assertNotNull(textures.peek(tex2))
            assertNotNull(textures.peek(tex3))

            // Shrink decoded cap to ~1.5x a single decoded image so oldest entries are evicted immediately.
            val singleImageBytes = decoded1!!.levels.sumOf { it.size.toLong() }
            val tightenedDecodedCap = singleImageBytes + singleImageBytes / 2L
            textures.updateCacheLimits(
                maxDecodedCacheBytes = tightenedDecodedCap,
                maxMipCacheBytes = 1024L,
                maxStagedRawBytes = 2048L,
            )
            assertEquals(tightenedDecodedCap, textures.maxDecodedCacheBytes)
            assertEquals(1024L, textures.maxMipCacheBytes)
            assertEquals(2048L, textures.maxStagedRawBytes)
            val remainingCount = listOf(tex1, tex2, tex3).count { textures.peek(it) != null }
            assertEquals("Expected only 1 decoded texture to fit in tightened budget", 1, remainingCount)

            // 2. LegacyMaterialFetcher: populate 4 materials, then shrink maxEntries to 2.
            val matIds = List(4) { UUID.randomUUID() }
            val matHttp = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))

                override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
                    val entries = matIds.map { id ->
                        mapOf(
                            "id" to uuidBytes(id),
                            "material" to mapOf(
                                "DiffuseAlphaMode" to 1,
                                "AlphaMaskCutoff" to 0,
                                "SpecExp" to 51,
                                "EnvIntensity" to 0,
                            ),
                        )
                    }
                    val rawXml = Llsd.toXml(entries).toByteArray(Charsets.UTF_8)
                    val zipped = zlibCompress(rawXml)
                    val respXml = Llsd.toXml(mapOf("Zipped" to zipped)).toByteArray(Charsets.UTF_8)
                    return HttpResponse(200, respXml)
                }
            }
            val legacyMaterials = LegacyMaterialFetcher(
                http = matHttp,
                scope = scope,
                capability = { "http://127.0.0.1/cap/RenderMaterials" },
                maxEntries = 16,
                batchDelayMs = 0L,
            )
            runBlocking {
                matIds.forEach { legacyMaterials.request(it) }
                val _ = legacyMaterials.completionVersionFlow.awaitState(timeoutMs = 5_000L, what = "legacy materials loaded") {
                    legacyMaterials.cachedCount >= 4
                }
            }
            assertEquals(4, legacyMaterials.cachedCount)
            legacyMaterials.updateCacheLimits(maxEntries = 2)
            assertEquals(2, legacyMaterials.maxEntries)
            assertEquals(2, legacyMaterials.cachedCount)

            // 3. AnimFetcher: update maxCachedBytes live.
            val anims = AnimFetcher(
                http = noopHttp(),
                scope = scope,
                capability = { null },
                maxCachedBytes = 8L * 1024L * 1024L,
            )
            anims.updateCacheLimits(maxCachedBytes = 2L * 1024L * 1024L)
            assertEquals(2L * 1024L * 1024L, anims.maxCachedBytes)

            // 4. SoundFetcher: update maxCacheBytes live and evict surplus cached Ogg sounds.
            val oggBytes = buildMinimalOggVorbisBytes(paddingBytes = 4096)
            val soundHttp = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(200, oggBytes)

                override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))
            }
            val sounds = SoundFetcher(
                http = soundHttp,
                scope = scope,
                capability = { "http://127.0.0.1/cap/ViewerAsset" },
                maxCacheBytes = 1024L * 1024L,
            )
            val s1 = UUID.randomUUID()
            val s2 = UUID.randomUUID()
            val s3 = UUID.randomUUID()
            runBlocking {
                assertTrue(sounds.fetch(s1).isSuccess)
                assertTrue(sounds.fetch(s2).isSuccess)
                assertTrue(sounds.fetch(s3).isSuccess)
            }
            assertNotNull(sounds.peek(s1))
            assertNotNull(sounds.peek(s3))

            sounds.updateCacheLimits(maxCacheBytes = oggBytes.size.toLong() + 128L)
            assertEquals(oggBytes.size.toLong() + 128L, sounds.maxCacheBytes)
            assertNull("Oldest sound should be evicted when maxCacheBytes shrinks", sounds.peek(s1))
            assertNotNull("Most recent sound should remain cached", sounds.peek(s3))

            // 5. BackgroundAssetCacheEngine: update maxPendingWriteBytes live.
            val cacheManager = AssetCacheManager(
                initialRootDir = tempDir,
                initialTotalLimitBytes = 64L * AssetCacheManager.BYTES_PER_MIB,
            )
            val bgCache = BackgroundAssetCacheEngine(
                cacheManager = cacheManager,
                scope = scope,
                maxPendingWriteBytes = 16L * 1024L * 1024L,
            )
            bgCache.updateCacheLimits(maxPendingWriteBytes = 4L * 1024L * 1024L)
            assertEquals(4L * 1024L * 1024L, bgCache.maxPendingWriteBytes)
        } finally {
            scope.cancel()
            val _ = tempDir.deleteRecursively()
        }
    }

    private fun noopHttp(): Http = object : Http {
        override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))

        override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))
    }

    private fun encodeMapBlockReply(
        agentId: UUID,
        blocks: List<Triple<Int, Int, String>>,
    ): Received {
        val w = WireWriter()
            .uuid(agentId)
            .u32(0L)
            .u8(blocks.size)
        for ((x, y, name) in blocks) {
            w.u16(x)
                .u16(y)
                .str1(name)
                .u8(13)
                .u32(0L)
                .u8(20)
                .u8(1)
                .uuid(Messages.NULL_UUID)
        }
        return Received(Msg.MapBlockReply, w.toByteArray())
    }

    private fun encodeMapItemReply(
        agentId: UUID,
        itemType: Int,
        gridX: Int,
        gridY: Int,
        name: String,
    ): Received {
        val body = WireWriter()
            .uuid(agentId)
            .u32(0L)
            .u32(itemType.toLong())
            .u8(1)
            .u32(gridX.toLong() * 256L + 64L)
            .u32(gridY.toLong() * 256L + 64L)
            .uuid(UUID.randomUUID())
            .s32(0)
            .s32(0)
            .str1(name)
            .toByteArray()
        return Received(Msg.MapItemReply, body)
    }

    private fun encodeReplyTaskInventory(
        taskId: UUID,
        filename: String,
    ): Received {
        val body = WireWriter()
            .uuid(taskId)
            .s16(0)
            .str1(filename)
            .toByteArray()
        return Received(Msg.ReplyTaskInventory, body)
    }

    private fun uuidBytes(id: UUID): ByteArray {
        val buf = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN)
        buf.putLong(id.mostSignificantBits)
        buf.putLong(id.leastSignificantBits)
        return buf.array()
    }

    private fun zlibCompress(input: ByteArray): ByteArray {
        val deflater = Deflater()
        deflater.setInput(input)
        deflater.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (!deflater.finished()) {
            val count = deflater.deflate(buf)
            out.write(buf, 0, count)
        }
        deflater.end()
        return out.toByteArray()
    }

    /** Build a minimal OggS + Vorbis identification header packet so [OggInfo.parse] succeeds. */
    private fun buildMinimalOggVorbisBytes(paddingBytes: Int): ByteArray {
        val vorbisId = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN).apply {
            put(1.toByte())
            put("vorbis".toByteArray(Charsets.US_ASCII))
            putInt(0) // vorbis_version
            put(1.toByte()) // audio_channels
            putInt(44100) // audio_sample_rate
            putInt(0) // bitrate_maximum
            putInt(0) // bitrate_nominal
            putInt(0) // bitrate_minimum
            put(0xB8.toByte()) // blocksize_0/1
            put(1.toByte()) // framing_flag
        }.array()

        val page1 = ByteBuffer.allocate(27 + 1 + vorbisId.size).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("OggS".toByteArray(Charsets.US_ASCII))
            put(0.toByte()) // version
            put(0x02.toByte()) // BOS
            putLong(0L) // granule position
            putInt(1) // serial
            putInt(0) // sequence
            putInt(0) // checksum
            put(1.toByte()) // page_segments
            put(vorbisId.size.toByte())
            put(vorbisId)
        }.array()

        return page1 + ByteArray(paddingBytes)
    }
}
