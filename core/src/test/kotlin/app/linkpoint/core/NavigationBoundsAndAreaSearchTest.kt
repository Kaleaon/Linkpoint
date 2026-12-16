package app.linkpoint.core

import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.mock.MockGrid
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.RegionInfo
import app.linkpoint.core.model.TaskInventoryLoadState
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.MapItemType
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Received
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.AreaSearchEngine
import app.linkpoint.core.scene.AreaSearchQuery
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.tools.MapTiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class NavigationBoundsAndAreaSearchTest {

    private fun stubHttp(): Http = object : Http {
        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = HttpResponse(200, ByteArray(0))

        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = HttpResponse(200, ByteArray(0))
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

    private fun readCoreSource(relativePath: String): String {
        val file = listOf(
            File(relativePath),
            File("core/$relativePath"),
        ).firstOrNull { it.exists() }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun constrainedSessionEnforcesLruCapsAndPreservesActiveRegionMapBlock() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = ViewerSession(stubHttp(), scope, deviceTier = DeviceTier.CONSTRAINED)
            val constrained = DeviceTierDefaults.forTier(DeviceTier.CONSTRAINED)
            val agentId = UUID.randomUUID()

            // Seed active region at (1000, 1000) so it must never be evicted by LRU pressure.
            val activeHandle = MapTiles.regionHandle(1000, 1000)
            session.setRegionForTest(
                RegionInfo(
                    name = "Home Region",
                    access = 13,
                    handle = activeHandle,
                ),
            )
            assertTrue(session.mapBlocks.value.containsKey(1000 to 1000))

            // Push more map blocks than CONSTRAINED cap (128) in two batches.
            val batch1 = (1..80).map { i -> Triple(2000 + i, 2000, "Region $i") }
            val batch2 = (81..160).map { i -> Triple(2000 + i, 2000, "Region $i") }
            session.dispatchMessageForTest(encodeMapBlockReply(agentId, batch1))
            session.dispatchMessageForTest(encodeMapBlockReply(agentId, batch2))

            assertEquals(constrained.mapBlocksCacheCap, session.mapBlocks.value.size)
            assertTrue(
                "Active current region block (1000, 1000) must never be evicted",
                session.mapBlocks.value.containsKey(1000 to 1000),
            )
            assertFalse(
                "Oldest non-current map block must be evicted under LRU cap",
                session.mapBlocks.value.containsKey(2001 to 2000),
            )
            assertTrue(
                "Most recently inserted map block must remain cached",
                session.mapBlocks.value.containsKey(2160 to 2000),
            )

            // Push more map items than CONSTRAINED cap (32).
            val totalItems = constrained.mapItemsCacheCap + 12
            for (i in 1..totalItems) {
                session.dispatchMessageForTest(
                    encodeMapItemReply(agentId, MapItemType.PG_EVENT, 3000 + i, 3000, "Event $i"),
                )
            }
            assertEquals(constrained.mapItemsCacheCap, session.mapItems.value.size)
            assertFalse(
                "Oldest map item region must be evicted",
                session.mapItems.value.containsKey(MapTiles.regionHandle(3001, 3000)),
            )
            assertTrue(
                "Newest map item region must remain cached",
                session.mapItems.value.containsKey(MapTiles.regionHandle(3000 + totalItems, 3000)),
            )

            // Push more task inventories than CONSTRAINED cap (16).
            val totalTasks = constrained.taskInventoryCacheCap + 8
            val taskIds = (1..totalTasks).map { UUID(0x5555L, it.toLong()) }
            for (taskId in taskIds) {
                session.dispatchMessageForTest(encodeReplyTaskInventory(taskId, ""))
            }
            assertEquals(constrained.taskInventoryCacheCap, session.taskInventories.value.size)
            assertEquals(constrained.taskInventoryCacheCap, session.taskInventoryStates.value.size)
            assertFalse("Oldest task inventory must be evicted", session.taskInventories.value.containsKey(taskIds.first()))
            assertTrue("Newest task inventory must remain cached", session.taskInventories.value.containsKey(taskIds.last()))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun trimNavigationCachesEvictsMapItemsNonCurrentBlocksAndStaleTaskInventories() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = ViewerSession(stubHttp(), scope, deviceTier = DeviceTier.STANDARD)
            val agentId = UUID.randomUUID()
            val activeHandle = MapTiles.regionHandle(1000, 1000)
            session.setRegionForTest(RegionInfo(name = "Active Sim", access = 13, handle = activeHandle))

            session.dispatchMessageForTest(
                encodeMapBlockReply(
                    agentId,
                    listOf(
                        Triple(1001, 1000, "Neighbor East"),
                        Triple(1002, 1000, "Neighbor Far"),
                    ),
                ),
            )
            session.dispatchMessageForTest(encodeMapItemReply(agentId, MapItemType.PG_EVENT, 1000, 1000, "Active Event"))
            session.dispatchMessageForTest(encodeMapItemReply(agentId, MapItemType.PG_EVENT, 1001, 1000, "Remote Event"))

            val loadedTask = UUID(0x7777L, 1L)
            val inFlightTask = UUID(0x7777L, 2L)
            session.dispatchMessageForTest(encodeReplyTaskInventory(loadedTask, ""))
            session.dispatchMessageForTest(encodeReplyTaskInventory(inFlightTask, "pending_inv.txt"))
            assertEquals(1, session.activeTaskInventoryXferCount())

            // MODERATE trim evicts non-current map items while keeping active region's items.
            session.trimNavigationCaches(MemoryTrimTier.MODERATE)
            assertTrue(session.mapItems.value.containsKey(activeHandle))
            assertFalse(session.mapItems.value.containsKey(MapTiles.regionHandle(1001, 1000)))

            // NORMAL trim clears all map items, evicts non-current map blocks, and evicts stale task inventories.
            session.trimNavigationCaches(MemoryTrimTier.NORMAL)
            assertTrue(session.mapItems.value.isEmpty())
            assertEquals(setOf(1000 to 1000), session.mapBlocks.value.keys)
            assertFalse(session.taskInventories.value.containsKey(loadedTask))
            assertFalse(session.taskInventoryStates.value.containsKey(loadedTask))
            assertTrue(
                "In-flight task inventory loading state must survive NORMAL trim",
                session.taskInventoryStates.value[inFlightTask] is TaskInventoryLoadState.Loading,
            )

            // AGGRESSIVE trim preserves current region block for accurate tap resolution.
            session.trimNavigationCaches(MemoryTrimTier.AGGRESSIVE)
            assertEquals(setOf(1000 to 1000), session.mapBlocks.value.keys)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun regionTransitionClearsTaskInventoriesAndInFlightXfersWhilePreservingActiveRegionMetadata() = runBlocking<Unit> {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "region-clear-test"),
                )
                val session = ViewerSession(
                    http,
                    scope,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                    deviceTier = DeviceTier.CONSTRAINED,
                )
                session.connect(login)
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                val initialRegion = session.region.value
                assertNotNull(initialRegion)
                val seeded = session.mapBlocks.awaitStateValue(what = "initial region map block seeded") {
                    if (it.containsKey(initialRegion!!.gridX to initialRegion.gridY)) true else null
                }
                assertTrue(seeded)

                // Populate both completed and in-flight task inventories in the initial region.
                val completedTask = UUID(0x8888L, 1L)
                val inFlightTask = UUID(0x8888L, 2L)
                session.dispatchMessageForTest(encodeReplyTaskInventory(completedTask, ""))
                session.dispatchMessageForTest(encodeReplyTaskInventory(inFlightTask, "in_flight.txt"))
                assertTrue(session.taskInventories.value.containsKey(completedTask))
                assertTrue(session.taskInventoryStates.value.containsKey(inFlightTask))
                assertEquals(1, session.activeTaskInventoryXferCount())

                // Trigger a real region transition via TeleportFinish to the MockGrid simulator.
                val ipOctets = login.simIp.split('.').map { it.toInt() }
                val tpBody = WireWriter()
                    .uuid(UUID.fromString(login.agentId))
                    .u32(0L)
                    .u8(ipOctets[0]).u8(ipOctets[1]).u8(ipOctets[2]).u8(ipOctets[3])
                    .u16(login.simPort)
                    .u64(initialRegion!!.handle)
                    .str2("")
                    .u8(initialRegion.access ?: 13)
                    .u32(0L)
                    .toByteArray()
                session.dispatchMessageForTest(Received(Msg.TeleportFinish, tpBody))
                val inventoriesCleared = session.taskInventories.awaitStateValue(what = "task inventories cleared on teleport") {
                    if (it.isEmpty()) true else null
                }
                val statesCleared = session.taskInventoryStates.awaitStateValue(what = "task inventory states cleared on teleport") {
                    if (it.isEmpty()) true else null
                }
                assertTrue(inventoriesCleared)
                assertTrue(statesCleared)
                assertEquals(0, session.activeTaskInventoryXferCount())
                val activeRegion = session.region.value
                assertNotNull("Active region metadata must remain intact after transition", activeRegion)
                assertTrue(activeRegion!!.handle != 0L)
                assertTrue(
                    "Current region map block must remain present after transition",
                    session.mapBlocks.value.containsKey(activeRegion.gridX to activeRegion.gridY),
                )

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun areaSearchEngineUsesForEachObjectWithoutSnapshotAndReturnsIdenticalSortedResults() {
        val areaSearchSrc = readCoreSource("src/main/kotlin/app/linkpoint/core/scene/AreaSearch.kt")
        assertTrue("AreaSearchEngine.search must iterate via scene.forEachObject", areaSearchSrc.contains("scene.forEachObject"))
        assertFalse("AreaSearchEngine.search must not call scene.snapshot()", areaSearchSrc.contains("scene.snapshot()"))

        val scene = SceneStore()
        val refPos = Vec3(128f, 128f, 30f)
        val names = mapOf(
            UUID(1L, 1L) to "Zeta Bench",
            UUID(1L, 2L) to "Alpha Lamp",
            UUID(1L, 3L) to "Beta Crate",
        )
        scene.putForTest(SimObject(localId = 1L, fullId = UUID(1L, 1L), pcode = PCode.PRIM, position = Vec3(130f, 128f, 30f)))
        scene.putForTest(SimObject(localId = 2L, fullId = UUID(1L, 2L), pcode = PCode.PRIM, position = Vec3(158f, 128f, 30f)))
        scene.putForTest(SimObject(localId = 3L, fullId = UUID(1L, 3L), pcode = PCode.PRIM, position = Vec3(138f, 128f, 30f)))

        val byDistance = AreaSearchEngine.search(
            scene = scene,
            referencePos = refPos,
            query = AreaSearchQuery(sortByDistance = true),
            nameLookup = { names[it] },
        )
        assertEquals(listOf(1L, 3L, 2L), byDistance.map { it.localId })

        val byName = AreaSearchEngine.search(
            scene = scene,
            referencePos = refPos,
            query = AreaSearchQuery(sortByDistance = false),
            nameLookup = { names[it] },
        )
        assertEquals(listOf("Alpha Lamp", "Beta Crate", "Zeta Bench"), byName.map { it.name })
    }

    @Test
    fun prefetchMissingObjectNamesRespectsMaxRequestsSelectsNearestFirstAndAvoidsSnapshot() = runBlocking<Unit> {
        val sessionSrc = readCoreSource("src/main/kotlin/app/linkpoint/core/ViewerSession.kt")
        val prefetchBody = sessionSrc.substringAfter("suspend fun prefetchMissingObjectNames(")
            .substringBefore("fun requestAgentName(")
        assertTrue("prefetchMissingObjectNames must scan via scene.forEachObject", prefetchBody.contains("scene.forEachObject"))
        assertFalse("prefetchMissingObjectNames must not call scene.snapshot()", prefetchBody.contains("scene.snapshot()"))

        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "prefetch-cap-test"),
                )
                val session = ViewerSession(
                    http,
                    scope,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                    deviceTier = DeviceTier.CONSTRAINED,
                )
                session.connect(login)
                assertEquals(ConnectionState.CONNECTED, session.state.value)

                session.setAgentPositionForTest(Vec3(128f, 128f, 30f))
                // Insert 10 unnamed root prims at very close known distances from (128, 128, 30),
                // using high localIds distinct from MockGrid's initial objects.
                val injected = (1..10).map { idx ->
                    val localId = 900_000L + idx
                    val fullId = UUID(0x9999L, idx.toLong())
                    // idx=10 is nearest (0.1m), idx=9 is 0.2m, idx=8 is 0.3m, ..., idx=1 is 1.0m
                    val offset = (11 - idx) * 0.1f
                    session.scene.putForTest(
                        SimObject(
                            localId = localId,
                            fullId = fullId,
                            pcode = PCode.PRIM,
                            position = Vec3(128f + offset, 128f, 30f),
                        ),
                    )
                    localId to fullId
                }

                // Cap prefetch to 3 requests: must send exactly the 3 nearest objects (idx=10, 9, 8).
                val sentFirst = session.prefetchMissingObjectNames(
                    batchSize = 2,
                    batchDelayMs = 0L,
                    maxRequests = 3,
                )
                assertEquals(3, sentFirst)
                assertTrue("Nearest object (0.1m) must be prefetched first", session.hasRequestedObjectPropsForTest(900_010L))
                assertTrue("2nd nearest object (0.2m) must be prefetched first", session.hasRequestedObjectPropsForTest(900_009L))
                assertTrue("3rd nearest object (0.3m) must be prefetched first", session.hasRequestedObjectPropsForTest(900_008L))
                assertFalse("Farthest injected object must not be marked requested on first capped pass", session.hasRequestedObjectPropsForTest(900_001L))

                // A second capped call must prefetch the next 3 nearest objects (idx=7, 6, 5).
                val sentSecond = session.prefetchMissingObjectNames(
                    batchSize = 2,
                    batchDelayMs = 0L,
                    maxRequests = 3,
                )
                assertEquals(3, sentSecond)
                assertTrue(session.hasRequestedObjectPropsForTest(900_007L))
                assertTrue(session.hasRequestedObjectPropsForTest(900_006L))
                assertTrue(session.hasRequestedObjectPropsForTest(900_005L))
                assertFalse(session.hasRequestedObjectPropsForTest(900_001L))

                // Sanity check that our nearest injected object exists in scene.
                assertNotNull(session.scene.get(injected.last().first))

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }
}
