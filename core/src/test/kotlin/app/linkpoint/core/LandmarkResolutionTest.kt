package app.linkpoint.core

import app.linkpoint.core.cache.DiskByteCache
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.MapBlockInfo
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.tools.LandmarkParser
import app.linkpoint.core.tools.MapTiles
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class LandmarkResolutionTest {

    private fun mapBlockReplyPacket(agentId: UUID, blocks: List<MapBlockInfo>): Outgoing {
        val w = WireWriter().uuid(agentId).u32(0).u8(blocks.size)
        for (b in blocks) {
            w.u16(b.x)
                .u16(b.y)
                .str1(b.name)
                .u8(b.access)
                .u32(b.regionFlags)
                .u8(b.waterHeight)
                .u8(b.agents)
                .uuid(b.mapImageId)
        }
        return Outgoing(Msg.MapBlockReply, w.toByteArray(), true)
    }

    private fun makeLogin(sim: FakeSim, folders: List<InventoryFolder> = emptyList(), rootId: UUID? = null): LoginResult = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = UUID.randomUUID().toString(),
        circuitCode = 101,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "",
        firstName = "Landmark",
        lastName = "Tester",
        regionX = 256_000,
        regionY = 256_256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = rootId?.toString(),
        mfaHash = null,
        raw = emptyMap(),
        inventorySkeleton = folders,
    )

    @Suppress("UNCHECKED_CAST")
    private fun setSessionInventory(session: ViewerSession, state: InventoryState) {
        val field = ViewerSession::class.java.getDeclaredField("_inventory")
        field.isAccessible = true
        (field.get(session) as MutableStateFlow<InventoryState>).value = state
    }

    @Suppress("UNCHECKED_CAST")
    private fun setSessionCapabilities(session: ViewerSession, caps: Map<String, String>) {
        val field = ViewerSession::class.java.getDeclaredField("_capabilities")
        field.isAccessible = true
        (field.get(session) as MutableStateFlow<Map<String, String>>).value = caps
    }

    @Test
    fun landmarkParserDecodesValidPayloadAndClampsCoordinates() {
        val regionId = UUID.randomUUID()
        val handle = MapTiles.regionHandle(1000, 1001)
        val raw = """
            Landmark version 2
            region_id $regionId
            local_pos 128.6 95.2 24.4
            region_handle $handle
        """.trimIndent()

        val parsed = LandmarkParser.parse(raw)
        assertNotNull(parsed)
        assertEquals(regionId, parsed!!.regionId)
        assertEquals(1000, parsed.gridX)
        assertEquals(1001, parsed.gridY)
        assertEquals(129, parsed.localX)
        assertEquals(95, parsed.localY)
        assertEquals(24, parsed.localZ)
        assertEquals(handle, parsed.regionHandle)

        val clamped = LandmarkParser.parse(
            """
            Landmark version 2
            local_pos -10.0 999.0 9000.0
            region_handle $handle
            """.trimIndent(),
        )
        assertNotNull(clamped)
        assertEquals(0, clamped!!.localX)
        assertEquals(255, clamped.localY)
        assertEquals(4095, clamped.localZ)
    }

    @Test
    fun landmarkParserRejectsMissingOrZeroRegionHandle() {
        assertNull(LandmarkParser.parse(""))
        assertNull(LandmarkParser.parse("Landmark version 2\nlocal_pos 128 128 30"))
        assertNull(LandmarkParser.parse("Landmark version 2\nregion_handle 0\nlocal_pos 128 128 30"))
        assertNull(LandmarkParser.parse("not a landmark"))
    }

    @Test
    fun sessionResolvesFavoritesAndUpdatesOnAddRenameAndRemove() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val rootId = UUID.randomUUID()
        val favId = UUID.randomUUID()
        val item1Id = UUID.randomUUID()
        val asset1Id = UUID.randomUUID()
        val item2Id = UUID.randomUUID()
        val asset2Id = UUID.randomUUID()
        val ahernHandle = MapTiles.regionHandle(1000, 1000)
        val cordovaHandle = MapTiles.regionHandle(1001, 1002)

        val requestedUrls = java.util.concurrent.CopyOnWriteArrayList<String>()
        val http = FakeHttp { url, _ ->
            requestedUrls += url
            when {
                url.contains("landmark_id=$asset1Id") -> HttpResponse(
                    200,
                    "Landmark version 2\nlocal_pos 128.0 128.0 30.0\nregion_handle $ahernHandle".toByteArray(),
                )

                url.contains("landmark_id=$asset2Id") -> HttpResponse(
                    200,
                    "Landmark version 2\nlocal_pos 110.2 120.4 26.0\nregion_handle $cordovaHandle".toByteArray(),
                )

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val folders = listOf(
                InventoryFolder(rootId, Messages.NULL_UUID, "My Inventory", 8, 1),
                InventoryFolder(favId, rootId, "Favorites", ViewerSession.FT_FAVORITES, 1),
            )
            val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            session.connect(makeLogin(sim, folders = folders, rootId = rootId))
            setSessionCapabilities(session, mapOf("ViewerAsset" to "https://sim.example/cap/viewer_asset"))

            // Seed MapBlocks so Ahern and Cordova resolve cleanly.
            sim.inject(
                mapBlockReplyPacket(
                    sim.agent,
                    listOf(
                        MapBlockInfo(1000, 1000, "Ahern", 13, 0L, 20, 5, Messages.NULL_UUID),
                        MapBlockInfo(1001, 1002, "Cordova", 13, 0L, 20, 3, Messages.NULL_UUID),
                    ),
                ),
            )
            delay(50)

            // 1. Initial load with 1 favorite.
            val lm1 = InventoryItem(item1Id, favId, "Ahern Welcome Hub", description = "", assetType = 3, invType = 3, assetId = asset1Id)
            setSessionInventory(
                session,
                InventoryState(
                    rootId = rootId,
                    folders = folders.associateBy { it.id },
                    items = mapOf(favId to listOf(lm1)),
                    loaded = setOf(rootId, favId),
                ),
            )

            val snap1 = session.resolvedFavoriteLandmarks.awaitState(timeoutMs = 3_000L, what = "1 favorite landmark") {
                it.items.size == 1
            }
            assertTrue(snap1.loaded)
            assertEquals(1, snap1.items.size)
            assertEquals("Ahern Welcome Hub", snap1.items[0].name)
            assertEquals("uri:Ahern&128&128&30", LoginClient.normalizeStart(snap1.items[0].toStartLocationUri()))
            assertTrue(
                "Expected ViewerAsset landmark_id query param",
                requestedUrls.any { it.contains("landmark_id=$asset1Id") },
            )

            // 2. Rename lm1 and add lm2.
            val lm1Renamed = lm1.copy(name = "Ahern Plaza")
            val lm2 = InventoryItem(item2Id, favId, "Sandbox Cordova", description = "", assetType = 3, invType = 3, assetId = asset2Id)
            setSessionInventory(
                session,
                InventoryState(
                    rootId = rootId,
                    folders = folders.associateBy { it.id },
                    items = mapOf(favId to listOf(lm1Renamed, lm2)),
                    loaded = setOf(rootId, favId),
                ),
            )
            val snap2 = session.resolvedFavoriteLandmarks.awaitState(timeoutMs = 3_000L, what = "2 favorite landmarks") {
                it.items.size == 2
            }
            assertTrue(snap2.loaded)
            assertEquals(listOf("Ahern Plaza", "Sandbox Cordova"), snap2.items.map { it.name })
            assertEquals("uri:Cordova&110&120&26", snap2.items[1].toStartLocationUri())

            // 3. Remove all favorites -> cache updates to empty list with loaded = true.
            setSessionInventory(
                session,
                InventoryState(
                    rootId = rootId,
                    folders = folders.associateBy { it.id },
                    items = mapOf(favId to emptyList()),
                    loaded = setOf(rootId, favId),
                ),
            )
            val snap3 = session.resolvedFavoriteLandmarks.awaitState(timeoutMs = 3_000L, what = "empty favorite landmarks") {
                it.items.isEmpty()
            }
            assertTrue(snap3.loaded)
            assertTrue(snap3.items.isEmpty())

            session.logout()
        }
        scope.cancel()
    }

    @Test
    fun sessionSkipsUnresolvedLandmarksGracefullyWhenViewerAssetMissingOrFails() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val rootId = UUID.randomUUID()
        val favId = UUID.randomUUID()
        val goodAssetId = UUID.randomUUID()
        val missingAssetId = UUID.randomUUID()
        val ahernHandle = MapTiles.regionHandle(1000, 1000)

        val http = FakeHttp { url, _ ->
            if (url.contains("landmark_id=$goodAssetId")) {
                HttpResponse(200, "Landmark version 2\nlocal_pos 100 200 25\nregion_handle $ahernHandle".toByteArray())
            } else {
                HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val folders = listOf(
                InventoryFolder(rootId, Messages.NULL_UUID, "My Inventory", 8, 1),
                InventoryFolder(favId, rootId, "Favorites", ViewerSession.FT_FAVORITES, 1),
            )
            val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            session.connect(makeLogin(sim, folders = folders, rootId = rootId))
            sim.inject(
                mapBlockReplyPacket(
                    sim.agent,
                    listOf(MapBlockInfo(1000, 1000, "Ahern", 13, 0L, 20, 5, Messages.NULL_UUID)),
                ),
            )
            delay(40)

            val goodLm = InventoryItem(UUID.randomUUID(), favId, "Good Spot", description = "", assetType = 3, invType = 3, assetId = goodAssetId)
            val brokenLm = InventoryItem(UUID.randomUUID(), favId, "Broken Spot", description = "", assetType = 3, invType = 3, assetId = missingAssetId)

            // Without ViewerAsset capability, nothing crashes and loaded stays false so prior cache isn't wiped.
            setSessionInventory(
                session,
                InventoryState(
                    rootId = rootId,
                    folders = folders.associateBy { it.id },
                    items = mapOf(favId to listOf(goodLm, brokenLm)),
                    loaded = setOf(rootId, favId),
                ),
            )
            delay(150)
            assertFalse(session.resolvedFavoriteLandmarks.value.loaded)
            assertTrue(session.resolvedFavoriteLandmarks.value.items.isEmpty())

            // Once ViewerAsset arrives, the good landmark resolves while the 404 landmark is skipped cleanly.
            setSessionCapabilities(session, mapOf("ViewerAsset" to "https://sim.example/cap/viewer_asset"))
            val snap = session.resolvedFavoriteLandmarks.awaitState(timeoutMs = 3_000L, what = "resolved good landmark") {
                it.items.isNotEmpty()
            }
            assertTrue(snap.loaded)
            assertEquals(1, snap.items.size)
            assertEquals("Good Spot", snap.items[0].name)
            assertEquals("uri:Ahern&100&200&25", snap.items[0].toStartLocationUri())

            session.logout()
        }
        scope.cancel()
    }

    @Test
    fun fetchAssetTextPopulatesUnifiedCacheHitForFetchLandmarkAssetWithZeroExtraHttpCalls() = runBlocking {
        val dir = Files.createTempDirectory("linkpoint-landmark-unified-cache").toFile()
        val diskCache = DiskByteCache(dir, initialMaxBytes = 4L * 1024L * 1024L)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val assetId = UUID.randomUUID()
        val legacyAssetId = UUID.randomUUID()
        val handle = MapTiles.regionHandle(1004, 1007)
        val legacyHandle = MapTiles.regionHandle(1012, 1015)
        val payload = "Landmark version 2\nlocal_pos 64.0 128.0 32.0\nregion_handle $handle".toByteArray()
        val legacyPayload = "Landmark version 2\nlocal_pos 90.0 45.0 21.0\nregion_handle $legacyHandle".toByteArray()
        val httpCalls = AtomicInteger(0)

        val http = FakeHttp { url, _ ->
            val _ = httpCalls.incrementAndGet()
            if (url.contains("landmark_id=$assetId")) {
                HttpResponse(200, payload)
            } else {
                HttpResponse(404, ByteArray(0))
            }
        }

        try {
            FakeSim().use { sim ->
                val session = ViewerSession(
                    http = http,
                    scope = scope,
                    assetDiskCache = diskCache,
                    endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                )
                session.connect(makeLogin(sim))
                setSessionCapabilities(session, mapOf("ViewerAsset" to "https://sim.example/cap/viewer_asset"))

                val rawText = session.fetchAssetText(assetId, ViewerSession.FT_LANDMARK)
                assertTrue(rawText.contains("region_handle $handle"))
                assertEquals(1, httpCalls.get())
                assertNotNull(
                    "Canonical landmark_id_<uuid> cache key should be populated",
                    diskCache.get("landmark_id_$assetId"),
                )
                assertNull(
                    "Legacy landmark_<uuid> key should not be written",
                    diskCache.get("landmark_$assetId"),
                )

                val parsed = session.fetchLandmarkAsset(assetId)
                assertNotNull(parsed)
                assertEquals(1004, parsed!!.gridX)
                assertEquals(1007, parsed.gridY)
                assertEquals(64f, parsed.localX, 0.01f)
                assertEquals(128f, parsed.localY, 0.01f)
                assertEquals(32f, parsed.localZ, 0.01f)
                assertEquals("fetchLandmarkAsset should hit unified disk cache with zero extra HTTP calls", 1, httpCalls.get())

                // Read-only fallback to legacy landmark_<uuid> cache entry.
                diskCache.put("landmark_$legacyAssetId", legacyPayload)
                val legacyText = session.fetchAssetText(legacyAssetId, ViewerSession.FT_LANDMARK)
                assertTrue(legacyText.contains("region_handle $legacyHandle"))
                val legacyParsed = session.fetchLandmarkAsset(legacyAssetId)
                assertNotNull(legacyParsed)
                assertEquals(1012, legacyParsed!!.gridX)
                assertEquals(1015, legacyParsed.gridY)
                assertEquals("Legacy cache fallback should not trigger HTTP requests", 1, httpCalls.get())

                session.logout()
            }
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    fun concurrentFetchAssetTextAndFetchLandmarkAssetDeduplicateInFlightHttpRequest() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val assetId = UUID.randomUUID()
        val handle = MapTiles.regionHandle(1020, 1025)
        val payload = "Landmark version 2\nlocal_pos 50.0 75.0 28.0\nregion_handle $handle".toByteArray()
        val httpCalls = AtomicInteger(0)
        val firstRequestStarted = CompletableDeferred<Unit>()
        val releaseHttp = CompletableDeferred<Unit>()

        val http = FakeHttp { url, _ ->
            val _ = httpCalls.incrementAndGet()
            val _ = firstRequestStarted.complete(Unit)
            releaseHttp.await()
            if (url.contains("landmark_id=$assetId")) {
                HttpResponse(200, payload)
            } else {
                HttpResponse(404, ByteArray(0))
            }
        }

        try {
            FakeSim().use { sim ->
                val session = ViewerSession(
                    http = http,
                    scope = scope,
                    endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                )
                session.connect(makeLogin(sim))
                setSessionCapabilities(session, mapOf("ViewerAsset" to "https://sim.example/cap/viewer_asset"))

                val textDeferred = async(Dispatchers.IO) {
                    session.fetchAssetText(assetId, ViewerSession.FT_LANDMARK)
                }
                firstRequestStarted.await()
                val assetDeferred = async(Dispatchers.IO) {
                    session.fetchLandmarkAsset(assetId)
                }
                // Allow the second caller to join the in-flight deduplication map.
                delay(50)
                val _ = releaseHttp.complete(Unit)

                val rawText = textDeferred.await()
                val parsed = assetDeferred.await()

                assertTrue(rawText.contains("region_handle $handle"))
                assertNotNull(parsed)
                assertEquals(1020, parsed!!.gridX)
                assertEquals(1025, parsed.gridY)
                assertEquals(
                    "Concurrent fetchAssetText and fetchLandmarkAsset should share one HTTP request",
                    1,
                    httpCalls.get(),
                )

                session.logout()
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun favoriteLandmarksResolveInParallelPreservingOrderWithoutStallingBehindOfflineRegion() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val rootId = UUID.randomUUID()
        val favId = UUID.randomUUID()

        val totalCount = 20
        val offlineIndex = 0
        val items = ArrayList<InventoryItem>(totalCount)
        val payloadsByAsset = HashMap<UUID, ByteArray>(totalCount)
        val onlineBlocks = ArrayList<MapBlockInfo>(totalCount - 1)

        for (i in 0 until totalCount) {
            val gridX = 1100 + i
            val gridY = 1200 + i
            val handle = MapTiles.regionHandle(gridX, gridY)
            val assetId = UUID.randomUUID()
            items += InventoryItem(
                id = UUID.randomUUID(),
                parentId = favId,
                name = "Favorite ${i.toString().padStart(2, '0')}",
                description = "",
                assetType = ViewerSession.FT_LANDMARK,
                invType = ViewerSession.FT_LANDMARK,
                assetId = assetId,
            )
            payloadsByAsset[assetId] =
                "Landmark version 2\nlocal_pos 128.0 128.0 25.0\nregion_handle $handle".toByteArray()
            if (i != offlineIndex) {
                onlineBlocks += MapBlockInfo(gridX, gridY, "Region$i", 13, 0L, 20, 2, Messages.NULL_UUID)
            }
        }

        val activeHttp = AtomicInteger(0)
        val peakHttp = AtomicInteger(0)
        val http = FakeHttp { url, _ ->
            val current = activeHttp.incrementAndGet()
            peakHttp.accumulateAndGet(current, ::maxOf)
            try {
                delay(80)
                val matched = payloadsByAsset.entries.firstOrNull { (id, _) -> url.contains("landmark_id=$id") }
                if (matched != null) {
                    HttpResponse(200, matched.value)
                } else {
                    HttpResponse(404, ByteArray(0))
                }
            } finally {
                val _ = activeHttp.decrementAndGet()
            }
        }

        try {
            FakeSim().use { sim ->
                val folders = listOf(
                    InventoryFolder(rootId, Messages.NULL_UUID, "My Inventory", 8, 1),
                    InventoryFolder(favId, rootId, "Favorites", ViewerSession.FT_FAVORITES, 1),
                )
                val session = ViewerSession(
                    http = http,
                    scope = scope,
                    endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                )
                session.connect(makeLogin(sim, folders = folders, rootId = rootId))
                setSessionCapabilities(session, mapOf("ViewerAsset" to "https://sim.example/cap/viewer_asset"))
                sim.inject(mapBlockReplyPacket(sim.agent, onlineBlocks))
                delay(50)

                val startNs = System.nanoTime()
                setSessionInventory(
                    session,
                    InventoryState(
                        rootId = rootId,
                        folders = folders.associateBy { it.id },
                        items = mapOf(favId to items),
                        loaded = setOf(rootId, favId),
                    ),
                )

                val snap = session.resolvedFavoriteLandmarks.awaitState(
                    timeoutMs = 6_000L,
                    what = "19 online favorite landmarks resolved in parallel",
                ) { it.loaded && it.items.size == totalCount - 1 }
                val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

                val expectedOrder = items.drop(1).map { it.name }
                assertEquals(
                    "Resolved favorites must preserve original inventory order",
                    expectedOrder,
                    snap.items.map { it.name },
                )
                assertTrue(
                    "Expected bounded parallel HTTP concurrency in 2..${ViewerSession.LANDMARK_FETCH_CONCURRENCY}, got ${peakHttp.get()}",
                    peakHttp.get() in 2..ViewerSession.LANDMARK_FETCH_CONCURRENCY,
                )
                // Serial execution takes >= 20 * 80 ms + 3,000 ms = 4,600 ms.
                // Parallel execution with concurrency 6 finishes in ~3,100 ms.
                assertTrue(
                    "Expected parallel resolution without stalling behind offline region (< 4,000 ms), took $elapsedMs ms",
                    elapsedMs < 4_000L,
                )

                session.logout()
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun resolvedLandmarksCacheUpdatesOnRenameAndClearsOnDelete() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val rootId = UUID.randomUUID()
        val lmFolderId = UUID.randomUUID()
        val itemId = UUID.randomUUID()
        val assetId = UUID.randomUUID()
        val ahernHandle = MapTiles.regionHandle(1000, 1000)

        val http = FakeHttp { url, _ ->
            if (url.contains("landmark_id=$assetId")) {
                HttpResponse(
                    200,
                    "Landmark version 2\nlocal_pos 128.0 128.0 30.0\nregion_handle $ahernHandle".toByteArray(),
                )
            } else {
                HttpResponse(404, ByteArray(0))
            }
        }

        try {
            FakeSim().use { sim ->
                val folders = listOf(
                    InventoryFolder(rootId, Messages.NULL_UUID, "My Inventory", 8, 1),
                    InventoryFolder(lmFolderId, rootId, "Landmarks", ViewerSession.FT_LANDMARK, 1),
                )
                val session = createTestViewerSession(
                    http = http,
                    scope = scope,
                    endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                )
                session.connect(makeLogin(sim, folders = folders, rootId = rootId))
                setSessionCapabilities(session, mapOf("ViewerAsset" to "https://sim.example/cap/viewer_asset"))
                sim.inject(
                    mapBlockReplyPacket(
                        sim.agent,
                        listOf(MapBlockInfo(1000, 1000, "Ahern", 13, 0L, 20, 5, Messages.NULL_UUID)),
                    ),
                )
                val _ = session.mapBlocks.awaitState(timeoutMs = 3_000L, what = "Ahern map block") {
                    (1000 to 1000) in it
                }

                val lm = InventoryItem(
                    id = itemId,
                    parentId = lmFolderId,
                    name = "Old Plaza",
                    assetType = 3,
                    invType = 3,
                    description = "Initial desc",
                    assetId = assetId,
                )
                setSessionInventory(
                    session,
                    InventoryState(
                        rootId = rootId,
                        folders = folders.associateBy { it.id },
                        items = mapOf(lmFolderId to listOf(lm)),
                        loaded = setOf(rootId, lmFolderId),
                    ),
                )
                session.resolveLandmarksForMap()
                val resolved = session.resolvedLandmarks.awaitState(timeoutMs = 3_000L, what = "resolved landmark") {
                    it[itemId]?.status == app.linkpoint.core.tools.ResolvedLandmark.Status.RESOLVED
                }
                assertEquals("Old Plaza", resolved[itemId]?.name)
                assertEquals("Ahern", resolved[itemId]?.regionName)

                // Rename updates cached resolvedLandmarks entry name in place
                session.renameInventoryItemAsync(itemId, "Renamed Plaza")
                val afterRename = session.resolvedLandmarks.awaitState(timeoutMs = 3_000L, what = "renamed landmark in cache") {
                    it[itemId]?.name == "Renamed Plaza"
                }
                assertEquals("Renamed Plaza", afterRename[itemId]?.name)
                assertEquals("Ahern", afterRename[itemId]?.regionName)

                // Removing the item clears the stale entry from resolvedLandmarks
                session.removeInventoryItemAsync(itemId)
                val afterDelete = session.resolvedLandmarks.awaitState(timeoutMs = 3_000L, what = "deleted landmark removed from cache") {
                    itemId !in it
                }
                assertNull(afterDelete[itemId])

                session.logout()
            }
        } finally {
            scope.cancel()
        }
    }
}
