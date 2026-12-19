package app.linkpoint.core

import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.MapItemType
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.sim.LocalGridServer
import app.linkpoint.core.tools.LandmarkAssetParser
import app.linkpoint.core.tools.MapBlockChunkScheduler
import app.linkpoint.core.tools.MapTiles
import app.linkpoint.core.tools.ResolvedLandmark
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
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class WorldMapProtocolAndLandmarksTest {

    @Test
    fun mapItemRequestAndReplyEncodeAndDecodeFaithfully() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val handle = MapTiles.regionHandle(1000, 1000)

        val req = Messages.mapItemRequest(
            agentId = agentId,
            sessionId = sessionId,
            itemType = MapItemType.AGENT_LOCATIONS,
            regionHandle = handle,
            flags = 2L,
        )
        assertEquals(Msg.MapItemRequest, req.id)
        val r = WireReader(req.body)
        assertEquals(agentId, r.uuid())
        assertEquals(sessionId, r.uuid())
        assertEquals(2L, r.u32())
        assertEquals(0L, r.u32())
        assertFalse(r.bool())
        assertEquals(MapItemType.AGENT_LOCATIONS.toLong(), r.u32())
        assertEquals(handle, r.u64())

        // Decode MapItemReply with 2 items (agent dot + event)
        val itemId1 = UUID.randomUUID()
        val itemId2 = UUID.randomUUID()
        val body = WireWriter()
            .uuid(agentId)
            .u32(0L)
            .u32(MapItemType.PG_EVENT.toLong())
            .u8(2)
            .u32(1000L * 256L + 64L)
            .u32(1000L * 256L + 192L)
            .uuid(itemId1)
            .s32(1700000000)
            .s32(42)
            .str1("Live Concert")
            .u32(1001L * 256L + 128L)
            .u32(1002L * 256L + 32L)
            .uuid(itemId2)
            .s32(1700003600)
            .s32(7)
            .str1("Gallery Opening")
            .toByteArray()

        val decoded = Messages.parse(Msg.MapItemReply, body)
        assertTrue(decoded is Incoming.MapItems)
        val mapItems = decoded as Incoming.MapItems
        assertEquals(MapItemType.PG_EVENT, mapItems.itemType)
        assertEquals(2, mapItems.items.size)

        val first = mapItems.items[0]
        assertEquals(1000, first.gridX)
        assertEquals(1000, first.gridY)
        assertEquals(64f, first.localX, 0.01f)
        assertEquals(192f, first.localY, 0.01f)
        assertEquals(handle, first.regionHandle)
        assertEquals("Live Concert", first.name)
        assertEquals(1700000000, first.extra)
        assertEquals(42, first.extra2)

        val second = mapItems.items[1]
        assertEquals(1001, second.gridX)
        assertEquals(1002, second.gridY)
        assertEquals(MapTiles.regionHandle(1001, 1002), second.regionHandle)
        assertEquals("Gallery Opening", second.name)
    }

    @Test
    fun mapBlockChunkSchedulerSplitsDeduplicatesOrdersCenterFirstAndExpiresByTtl() {
        var now = 1_000L
        val scheduler = MapBlockChunkScheduler(
            chunkSize = 8,
            chunkTtlMs = 30_000L,
            maxChunksPerBatch = 4,
            maxTrackedChunks = 6,
            clockMs = { now },
        )

        // Viewport spanning exact 2x2 aligned 8x8 chunks (992..1007 x 992..1007) -> 4 chunks
        val batch1 = scheduler.planChunks(
            minX = 992,
            maxX = 1007,
            minY = 992,
            maxY = 1007,
            centerX = 1004f,
            centerY = 1004f,
        )
        assertEquals(4, batch1.size)
        // Center chunk (1000..1007, 1000..1007) should be prioritized first
        assertEquals(1000, batch1.first().minX)
        assertEquals(1000, batch1.first().minY)
        assertTrue(scheduler.isChunkFresh(1004, 1004))

        // Immediate repeat of same viewport is deduplicated to 0 requests
        val batch2 = scheduler.planChunks(992, 1007, 992, 1007, 1004f, 1004f)
        assertTrue("Fresh chunks must not be re-requested", batch2.isEmpty())

        // Force refresh bypasses TTL
        val forced = scheduler.planChunks(1000, 1007, 1000, 1007, 1004f, 1004f, forceRefresh = true)
        assertEquals(1, forced.size)

        // Advance clock past TTL -> chunks expire and are requested again
        now += 35_000L
        assertFalse(scheduler.isChunkFresh(1004, 1004))
        val afterTtl = scheduler.planChunks(1000, 1007, 1000, 1007, 1004f, 1004f)
        assertEquals(1, afterTtl.size)

        // Eviction keeps tracked chunks bounded at maxTrackedChunks = 6
        for (i in 0 until 10) {
            val _ = scheduler.planChunks(i * 100, i * 100 + 2, 0, 2)
        }
        assertTrue(scheduler.trackedChunkCount() <= 6)
    }

    @Test
    fun mapTilesHelpersDecodeRegionHandleZoomFlagsAndSlurl() {
        val handle = MapTiles.regionHandle(1024, 998)
        assertEquals(1024 to 998, MapTiles.regionHandleToGrid(handle))

        assertEquals(1, MapTiles.zoomLevelForTileSize(96f))
        assertEquals(1, MapTiles.zoomLevelForTileSize(48f))
        assertEquals(2, MapTiles.zoomLevelForTileSize(32f))
        assertEquals(3, MapTiles.zoomLevelForTileSize(16f))
        assertEquals(4, MapTiles.zoomLevelForTileSize(8f))

        assertEquals(1, MapTiles.tileSpan(1))
        assertEquals(2, MapTiles.tileSpan(2))
        assertEquals(4, MapTiles.tileSpan(3))
        assertEquals(1000 to 1000, MapTiles.alignedTileCoords(1003, 1002, zoomLevel = 3))

        val flags = 0x00000001L or 0x00000002L or 0x00008000L or 0x00020000L or 0x02000000L
        val decoded = MapTiles.decodeRegionFlags(flags)
        assertTrue("Damage" in decoded)
        assertTrue("Allow Landmark" in decoded)
        assertTrue("Sandbox" in decoded)
        assertTrue("Direct TP" in decoded)
        assertTrue("Voice" in decoded)
        assertTrue(MapTiles.decodeRegionFlags(0L).isEmpty())

        assertEquals(
            "secondlife://Caledon%20Oxbridge/128/64/25",
            MapTiles.formatSlurl("Caledon Oxbridge", 128, 64, 25),
        )
    }

    @Test
    fun landmarkAssetParserParsesVersion2AssetAndLocationHints() {
        val handle = MapTiles.regionHandle(1005, 1012)
        val regionId = UUID.randomUUID()
        val payload = """
            Landmark version 2
            region_id $regionId
            local_pos 64.5 192.25 42.0
            region_handle ${handle.toULong()}
        """.trimIndent()

        val parsed = LandmarkAssetParser.parse(payload)
        assertNotNull(parsed)
        assertEquals(2, parsed!!.version)
        assertEquals(regionId, parsed.regionId)
        assertEquals(handle, parsed.regionHandle)
        assertEquals(1005, parsed.gridX)
        assertEquals(1012, parsed.gridY)
        assertEquals(64.5f, parsed.localX, 0.01f)
        assertEquals(192.25f, parsed.localY, 0.01f)
        assertEquals(42f, parsed.localZ, 0.01f)

        assertNull(LandmarkAssetParser.parse("not a landmark"))

        val hint1 = LandmarkAssetParser.parseLocationHint("Welcome Plaza, Ahern (128, 64, 25)", "")
        assertNotNull(hint1)
        assertEquals("Ahern", hint1!!.regionName)
        assertEquals(128f, hint1.localX, 0.01f)
        assertEquals(64f, hint1.localY, 0.01f)
        assertEquals(25f, hint1.localZ, 0.01f)

        val hint2 = LandmarkAssetParser.parseLocationHint("My Spot", "secondlife://Morris/10/20/30")
        assertNotNull(hint2)
        assertEquals("Morris", hint2!!.regionName)
        assertEquals(10f, hint2.localX, 0.01f)
        assertEquals(20f, hint2.localY, 0.01f)
        assertEquals(30f, hint2.localZ, 0.01f)
    }

    @Test
    fun viewerSessionLoadsViewportMapBlocksMapItemsAndResolvesCreatedLandmarks() = runBlocking {
        val dir = Files.createTempDirectory("linkpoint-world-map-test").toFile()
        val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            LocalGridServer(dir.resolve("residents.properties"), "127.0.0.1", httpPort = 0, udpPort = 0).use { server ->
                server.start()
                val session = ViewerSession(
                    http = http,
                    scope = scope,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
                val grid = Grid("local", "Linkpoint Local", server.endpoint.loginUrl)
                val login = LoginClient.login(http, LoginRequest(grid, "Map Explorer", "local", deviceId = "dev-map"))
                session.connect(login)

                val region = session.region.value
                assertNotNull(region)
                val handle = region!!.handle

                // 1. Chunked grid-wide viewport request loads blocks and deduplicates repeats
                val sent1 = session.requestMapBlocksForViewport(995, 1005, 995, 1005, 1000.5f, 1000.5f)
                assertTrue("Expected at least one chunk request", sent1 >= 1)
                val sent2 = session.requestMapBlocksForViewport(995, 1005, 995, 1005, 1000.5f, 1000.5f)
                assertEquals("Duplicate viewport query within TTL should be skipped", 0, sent2)

                // 2. Request region map items (agents + infohub) and verify MapItemReply populates state
                val itemReqCount = session.requestRegionMapItems(
                    regionHandle = handle,
                    itemTypes = listOf(MapItemType.AGENT_LOCATIONS, MapItemType.INFOHUB),
                )
                assertEquals(2, itemReqCount)

                val _ = session.mapItems.awaitState(timeoutMs = 5_000L, what = "MapItemReply entries for current region") { map ->
                    val items = map[handle]
                    items != null && items[MapItemType.AGENT_LOCATIONS]?.isNotEmpty() == true && items[MapItemType.INFOHUB]?.isNotEmpty() == true
                }

                val regionItems = session.mapItems.value[handle]
                assertNotNull("Expected MapItemReply entries for current region", regionItems)
                assertTrue(
                    "Expected agent locations from LocalGridServer",
                    regionItems!![MapItemType.AGENT_LOCATIONS]?.isNotEmpty() == true,
                )
                assertEquals(
                    "${LocalGridServer.REGION_NAME} Infohub",
                    regionItems[MapItemType.INFOHUB]?.firstOrNull()?.name,
                )

                // 3. Creating a landmark immediately records a resolved landmark for the World Map
                val createdId = session.createLandmarkHere(customName = "Lookout Point", addToFavorites = true)
                assertNotNull(createdId)
                val resolved = session.resolvedLandmarks.value[createdId!!]
                assertNotNull("Created landmark should be immediately resolved on World Map", resolved)
                assertEquals(ResolvedLandmark.Status.RESOLVED, resolved!!.status)
                assertEquals(region.gridX, resolved.gridX)
                assertEquals(region.gridY, resolved.gridY)
                assertEquals(handle, resolved.regionHandle)
                assertEquals("Lookout Point", resolved.name)

                session.logout()
                assertTrue(session.mapItems.value.isEmpty())
                assertTrue(session.resolvedLandmarks.value.isEmpty())
            }
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    @Suppress("UNCHECKED_CAST")
    fun resolveLandmarksForMapRunsBoundedParallelBatchesStateEmissionsAndDeduplicatesViewportRequests() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val rootId = UUID.randomUUID()
        val landmarksFolderId = UUID.randomUUID()

        val totalCount = 18
        val items = ArrayList<InventoryItem>(totalCount)
        val payloadsByAsset = HashMap<UUID, ByteArray>(totalCount)
        val handleA = MapTiles.regionHandle(1010, 1010)
        val handleB = MapTiles.regionHandle(1020, 1020)

        for (i in 0 until totalCount) {
            val assetId = UUID.randomUUID()
            val handle = if (i < 12) handleA else handleB
            items += InventoryItem(
                id = UUID.randomUUID(),
                parentId = landmarksFolderId,
                name = "Map Pin $i",
                description = "",
                assetType = ViewerSession.FT_LANDMARK,
                invType = ViewerSession.FT_LANDMARK,
                assetId = assetId,
            )
            payloadsByAsset[assetId] =
                "Landmark version 2\nlocal_pos 100.0 120.0 24.0\nregion_handle $handle".toByteArray()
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
                    InventoryFolder(landmarksFolderId, rootId, "Landmarks", ViewerSession.FT_LANDMARK, 1),
                )
                val session = ViewerSession(
                    http = http,
                    scope = scope,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                )
                session.connect(
                    LoginResult(
                        agentId = sim.agent.toString(),
                        sessionId = UUID.randomUUID().toString(),
                        secureSessionId = UUID.randomUUID().toString(),
                        circuitCode = 102,
                        simIp = "127.0.0.1",
                        simPort = sim.socket.localPort,
                        seedCapability = "",
                        firstName = "Map",
                        lastName = "Tester",
                        regionX = 256_000,
                        regionY = 256_256,
                        message = "",
                        buddies = emptyList(),
                        inventoryRootId = rootId.toString(),
                        mfaHash = null,
                        raw = emptyMap(),
                        inventorySkeleton = folders,
                    ),
                )

                val capsField = ViewerSession::class.java.getDeclaredField("_capabilities")
                capsField.isAccessible = true
                (capsField.get(session) as MutableStateFlow<Map<String, String>>).value =
                    mapOf("ViewerAsset" to "https://sim.example/cap/viewer_asset")

                val invField = ViewerSession::class.java.getDeclaredField("_inventory")
                invField.isAccessible = true
                (invField.get(session) as MutableStateFlow<InventoryState>).value = InventoryState(
                    rootId = rootId,
                    folders = folders.associateBy { it.id },
                    items = mapOf(landmarksFolderId to items),
                    loaded = setOf(rootId, landmarksFolderId),
                )

                val emissions = AtomicInteger(0)
                val collector = launch(Dispatchers.Unconfined) {
                    session.resolvedLandmarks.collect {
                        val _ = emissions.incrementAndGet()
                    }
                }
                val initialMapBlockReqs = sim.received.count { it == Msg.MapBlockRequest }

                val startNs = System.nanoTime()
                session.resolveLandmarksForMap()
                val resolvedMap = session.resolvedLandmarks.awaitState(
                    timeoutMs = 3_000L,
                    what = "all 18 map landmarks resolved",
                ) { map ->
                    map.size == totalCount && map.values.all { it.status == ResolvedLandmark.Status.RESOLVED }
                }
                val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                delay(100)
                collector.cancel()

                assertEquals(totalCount, resolvedMap.size)
                assertTrue(
                    "Expected bounded parallel HTTP concurrency in 2..${ViewerSession.LANDMARK_FETCH_CONCURRENCY}, got ${peakHttp.get()}",
                    peakHttp.get() in 2..ViewerSession.LANDMARK_FETCH_CONCURRENCY,
                )
                // Serial execution takes >= 18 * 80 ms = 1,440 ms; parallel with concurrency 6 takes ~240 ms.
                assertTrue(
                    "Expected parallel map landmark resolution (< 1,100 ms), took $elapsedMs ms",
                    elapsedMs < 1_100L,
                )
                // Initial empty + pending seed + 1 batched resolution update = 3 emissions (vs 20 serially).
                assertTrue(
                    "Expected batched _resolvedLandmarks emissions (<= 4), got ${emissions.get()}",
                    emissions.get() <= 4,
                )

                val sentMapBlockReqs = sim.received.count { it == Msg.MapBlockRequest } - initialMapBlockReqs
                assertTrue(
                    "Expected deduplicated MapBlockRequest calls for 2 unique grid coords (<= 2), got $sentMapBlockReqs",
                    sentMapBlockReqs in 1..2,
                )

                session.logout()
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun activeItemTypesForLayersMapsEnabledCategoriesAndIncludesLandForSale() {
        val defaults = MapItemType.activeItemTypesForLayers()
        assertEquals(
            listOf(
                MapItemType.AGENT_LOCATIONS,
                MapItemType.TELEHUB,
                MapItemType.INFOHUB,
                MapItemType.LAND_FOR_SALE,
                MapItemType.ADULT_LAND_FOR_SALE,
                MapItemType.PG_EVENT,
                MapItemType.MATURE_EVENT,
            ),
            defaults,
        )
        assertFalse("Adult events must default to disabled", MapItemType.ADULT_EVENT in defaults)

        val landOnly = MapItemType.activeItemTypesForLayers(
            showPeople = false,
            showInfohubs = false,
            showLandForSale = true,
            showGeneralEvents = false,
            showModerateEvents = false,
            showAdultEvents = false,
        )
        assertEquals(listOf(MapItemType.LAND_FOR_SALE, MapItemType.ADULT_LAND_FOR_SALE), landOnly)

        val allDisabled = MapItemType.activeItemTypesForLayers(
            showPeople = false,
            showInfohubs = false,
            showLandForSale = false,
            showGeneralEvents = false,
            showModerateEvents = false,
            showAdultEvents = false,
        )
        assertTrue(allDisabled.isEmpty())
    }

    @Test
    fun requestRegionMapItemsTracksCooldownPerTypeAndFetchesLandForSaleImmediately() = runBlocking {
        val dir = Files.createTempDirectory("linkpoint-world-map-cooldown-test").toFile()
        val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            LocalGridServer(dir.resolve("residents.properties"), "127.0.0.1", httpPort = 0, udpPort = 0).use { server ->
                server.start()
                var clockNow = 10_000L
                val session = ViewerSession(
                    http = http,
                    scope = scope,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                    monotonicClock = { clockNow },
                )
                val grid = Grid("local", "Linkpoint Local", server.endpoint.loginUrl)
                val login = LoginClient.login(http, LoginRequest(grid, "Land Browser", "local", deviceId = "dev-land"))
                session.connect(login)

                val handle = session.region.value!!.handle

                // Initial request fetches People + Infohubs
                val firstSent = session.requestRegionMapItems(
                    regionHandle = handle,
                    itemTypes = listOf(MapItemType.AGENT_LOCATIONS, MapItemType.INFOHUB),
                )
                assertEquals(2, firstSent)

                // Re-requesting the same types within the 15s cooldown sends 0 packets
                clockNow += 1_000L
                val duplicateSent = session.requestRegionMapItems(
                    regionHandle = handle,
                    itemTypes = listOf(MapItemType.AGENT_LOCATIONS, MapItemType.INFOHUB),
                )
                assertEquals(0, duplicateSent)

                // Enabling Land for Sale within the 15s cooldown fetches ONLY the newly enabled types immediately
                clockNow += 1_000L
                val landToggleSent = session.requestRegionMapItems(
                    regionHandle = handle,
                    itemTypes = listOf(
                        MapItemType.AGENT_LOCATIONS,
                        MapItemType.INFOHUB,
                        MapItemType.LAND_FOR_SALE,
                        MapItemType.ADULT_LAND_FOR_SALE,
                    ),
                )
                assertEquals(
                    "Expected only LAND_FOR_SALE and ADULT_LAND_FOR_SALE to dispatch immediately",
                    2,
                    landToggleSent,
                )

                val _ = session.mapItems.awaitState(timeoutMs = 5_000L, what = "LAND_FOR_SALE MapItemReply") { map ->
                    map[handle]?.get(MapItemType.LAND_FOR_SALE)?.isNotEmpty() == true
                }
                val landItem = session.mapItems.value[handle]?.get(MapItemType.LAND_FOR_SALE)?.firstOrNull()
                assertNotNull("Expected sample LAND_FOR_SALE item from LocalGridServer", landItem)
                assertEquals("${LocalGridServer.REGION_NAME} Parcel for Sale", landItem!!.name)
                assertEquals(512, landItem.extra)
                assertEquals(1500, landItem.extra2)

                // After 15s cooldown expires, all requested types dispatch again
                clockNow += 15_001L
                val afterCooldownSent = session.requestRegionMapItems(
                    regionHandle = handle,
                    itemTypes = listOf(MapItemType.AGENT_LOCATIONS, MapItemType.LAND_FOR_SALE),
                )
                assertEquals(2, afterCooldownSent)

                session.logout()
            }
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }
}
