package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.MapBlockInfo
import app.linkpoint.core.net.MapItemType
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Received
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.net.WireWriter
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
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Verifies coalesced `MapBlockReply` / `MapItemReply` StateFlow publication, clean teardown
 * cancellation, and affected-only landmark enrichment without cloning or scanning unchanged
 * `_resolvedLandmarks` snapshots.
 */
class MapReplyCoalescingAndLandmarkEnrichmentTest {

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
        blocks: List<MapBlockInfo>,
    ): Received {
        val w = WireWriter()
            .uuid(agentId)
            .u32(0L) // Flags
            .u8(blocks.size)
        for (block in blocks) {
            val _ = w.u16(block.x)
                .u16(block.y)
                .str1(block.name)
                .u8(block.access)
                .u32(block.regionFlags)
                .u8(block.waterHeight)
                .u8(block.agents)
                .uuid(block.mapImageId)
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
            .u32(0L) // Flags
            .u32(itemType.toLong())
            .u8(1)
            .u32(gridX.toLong() * 256L + 128L)
            .u32(gridY.toLong() * 256L + 128L)
            .uuid(UUID.randomUUID())
            .s32(1)
            .s32(0)
            .str1(name)
            .toByteArray()
        return Received(Msg.MapItemReply, body)
    }

    private fun block(
        x: Int,
        y: Int,
        name: String,
        access: Int = 13,
    ): MapBlockInfo = MapBlockInfo(
        x = x,
        y = y,
        name = name,
        access = access,
        regionFlags = 0L,
        waterHeight = 20,
        agents = 1,
        mapImageId = Messages.NULL_UUID,
    )

    private fun fakeLogin(sim: FakeSim): LoginResult = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = UUID.randomUUID().toString(),
        circuitCode = 42,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "",
        firstName = "Map",
        lastName = "Tester",
        regionX = 256_000,
        regionY = 256_256,
        message = "",
        inventoryRootId = null,
        inventorySkeleton = emptyList(),
        buddies = emptyList(),
        activeGestures = emptyList(),
        mapServerUrl = null,
        mfaHash = null,
        raw = emptyMap(),
    )

    @Test
    fun mapBlockAndItemRepliesCoalesceIntoSingleSnapshotOnManualFlush() = runBlocking<Unit> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = createTestViewerSession(
                http = stubHttp(),
                scope = scope,
                mapStateFlushWindowMs = 5_000L,
            )
            val agentId = UUID.randomUUID()

            val blockEmissions = AtomicInteger(0)
            val itemEmissions = AtomicInteger(0)
            val blockCollector = launch(Dispatchers.Unconfined) {
                session.mapBlocks.collect {
                    val _ = blockEmissions.incrementAndGet()
                }
            }
            val itemCollector = launch(Dispatchers.Unconfined) {
                session.mapItems.collect {
                    val _ = itemEmissions.incrementAndGet()
                }
            }
            assertEquals(1, blockEmissions.get())
            assertEquals(1, itemEmissions.get())

            for (i in 1..40) {
                session.dispatchMessageForTest(
                    encodeMapBlockReply(agentId, listOf(block(2000 + i, 2000, "Region $i"))),
                )
                session.dispatchMessageForTest(
                    encodeMapItemReply(agentId, MapItemType.PG_EVENT, 3000 + i, 3000, "Event $i"),
                )
            }

            // Before flush, StateFlows remain unpublished despite 40 block + 40 item replies.
            assertTrue("mapBlocks should remain coalesced before flush", session.mapBlocks.value.isEmpty())
            assertTrue("mapItems should remain coalesced before flush", session.mapItems.value.isEmpty())
            assertEquals(1, blockEmissions.get())
            assertEquals(1, itemEmissions.get())

            session.flushPendingMapState()

            assertEquals(40, session.mapBlocks.value.size)
            assertEquals(40, session.mapItems.value.size)
            assertEquals("Region 40", session.mapBlocks.value[2040 to 2000]?.name)
            assertEquals(
                "Event 40",
                session.mapItems.value[MapTiles.regionHandle(3040, 3000)]
                    ?.get(MapItemType.PG_EVENT)
                    ?.firstOrNull()
                    ?.name,
            )
            assertEquals("40 block replies should coalesce into 1 new emission", 2, blockEmissions.get())
            assertEquals("40 item replies should coalesce into 1 new emission", 2, itemEmissions.get())

            // Flushing again when clean must not emit duplicate snapshots.
            val blocksRef = session.mapBlocks.value
            val itemsRef = session.mapItems.value
            session.flushPendingMapState()
            assertSame(blocksRef, session.mapBlocks.value)
            assertSame(itemsRef, session.mapItems.value)
            assertEquals(2, blockEmissions.get())
            assertEquals(2, itemEmissions.get())

            blockCollector.cancel()
            itemCollector.cancel()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun mapBlockAndItemRepliesAutoFlushAfterCoalescingWindow() = runBlocking<Unit> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = createTestViewerSession(
                http = stubHttp(),
                scope = scope,
                mapStateFlushWindowMs = 100L,
            )
            val agentId = UUID.randomUUID()

            val blockEmissions = AtomicInteger(0)
            val itemEmissions = AtomicInteger(0)
            val blockCollector = launch(Dispatchers.Unconfined) {
                session.mapBlocks.collect {
                    val _ = blockEmissions.incrementAndGet()
                }
            }
            val itemCollector = launch(Dispatchers.Unconfined) {
                session.mapItems.collect {
                    val _ = itemEmissions.incrementAndGet()
                }
            }

            for (i in 1..25) {
                session.dispatchMessageForTest(
                    encodeMapBlockReply(agentId, listOf(block(2100 + i, 2100, "AutoRegion $i"))),
                )
                session.dispatchMessageForTest(
                    encodeMapItemReply(agentId, MapItemType.INFOHUB, 3100 + i, 3100, "Infohub $i"),
                )
            }

            val publishedBlocks = session.mapBlocks.awaitState(timeoutMs = 2_000L, what = "auto-flushed mapBlocks") {
                it.size == 25
            }
            val publishedItems = session.mapItems.awaitState(timeoutMs = 2_000L, what = "auto-flushed mapItems") {
                it.size == 25
            }

            assertEquals(25, publishedBlocks.size)
            assertEquals(25, publishedItems.size)
            assertTrue(
                "Expected coalesced mapBlocks emissions (<= 3 including initial), got ${blockEmissions.get()}",
                blockEmissions.get() <= 3,
            )
            assertTrue(
                "Expected coalesced mapItems emissions (<= 3 including initial), got ${itemEmissions.get()}",
                itemEmissions.get() <= 3,
            )

            blockCollector.cancel()
            itemCollector.cancel()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun teardownCancelsPendingMapStateFlush() = runBlocking<Unit> {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val session = createTestViewerSession(
                    http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL),
                    scope = scope,
                    mapStateFlushWindowMs = 120L,
                )
                session.connect(fakeLogin(sim))
                assertEquals(ConnectionState.CONNECTED, session.state.value)

                session.dispatchMessageForTest(
                    encodeMapBlockReply(sim.agent, listOf(block(2500, 2500, "Ephemeral Region"))),
                )
                session.dispatchMessageForTest(
                    encodeMapItemReply(sim.agent, MapItemType.PG_EVENT, 2500, 2500, "Ephemeral Event"),
                )

                session.logout()
                delay(250L)

                assertTrue("Pending mapBlocks flush must be cancelled on teardown", session.mapBlocks.value.isEmpty())
                assertTrue("Pending mapItems flush must be cancelled on teardown", session.mapItems.value.isEmpty())
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun enrichResolvedLandmarksSkipsCloneAndEmissionWhenNoLandmarksNeedUpdate() = runBlocking<Unit> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = createTestViewerSession(
                http = stubHttp(),
                scope = scope,
                mapStateFlushWindowMs = 5_000L,
            )
            val agentId = UUID.randomUUID()
            val landmarks = (1..200).associate { i ->
                val id = UUID(0x1000L, i.toLong())
                id to ResolvedLandmark(
                    itemId = id,
                    assetId = UUID(0x2000L, i.toLong()),
                    name = "Resolved #$i",
                    description = "",
                    isFavorite = i <= 5,
                    regionHandle = MapTiles.regionHandle(1000 + i, 1000),
                    regionName = "Region $i",
                    gridX = 1000 + i,
                    gridY = 1000,
                    localX = 128f,
                    localY = 128f,
                    localZ = 25f,
                    status = ResolvedLandmark.Status.RESOLVED,
                )
            }
            session.setResolvedLandmarksForTest(landmarks)

            val beforeSnapshot = session.resolvedLandmarks.value
            val emissions = AtomicInteger(0)
            val collector = launch(Dispatchers.Unconfined) {
                session.resolvedLandmarks.collect {
                    val _ = emissions.incrementAndGet()
                }
            }
            assertEquals(1, emissions.get())

            // Dispatch replies overlapping both existing coords and unrelated coords.
            session.dispatchMessageForTest(
                encodeMapBlockReply(
                    agentId,
                    listOf(
                        block(1001, 1000, "Region 1"),
                        block(1050, 1000, "Region 50"),
                        block(9999, 9999, "Unrelated Sim"),
                    ),
                ),
            )

            assertSame(
                "resolvedLandmarks map must not be cloned when no landmarks need enrichment",
                beforeSnapshot,
                session.resolvedLandmarks.value,
            )
            assertEquals("No new resolvedLandmarks emissions should occur", 1, emissions.get())

            collector.cancel()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun enrichResolvedLandmarksSkipsCloneAndEmissionWhenBlocksDoNotMatchEnrichableLandmarks() = runBlocking<Unit> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = createTestViewerSession(
                http = stubHttp(),
                scope = scope,
                mapStateFlushWindowMs = 5_000L,
            )
            val agentId = UUID.randomUUID()
            val needsNameId = UUID(0x3000L, 1L)
            val unresolvedHintId = UUID(0x3000L, 2L)
            session.setResolvedLandmarksForTest(
                mapOf(
                    needsNameId to ResolvedLandmark(
                        itemId = needsNameId,
                        assetId = UUID.randomUUID(),
                        name = "Unnamed Coord Pin",
                        description = "",
                        isFavorite = false,
                        regionHandle = MapTiles.regionHandle(1010, 1020),
                        regionName = null,
                        gridX = 1010,
                        gridY = 1020,
                        status = ResolvedLandmark.Status.RESOLVED,
                    ),
                    unresolvedHintId to ResolvedLandmark(
                        itemId = unresolvedHintId,
                        assetId = UUID.randomUUID(),
                        name = "Ahern Hint Pin",
                        description = "",
                        isFavorite = false,
                        regionName = "Ahern",
                        status = ResolvedLandmark.Status.UNRESOLVED,
                    ),
                ),
            )

            val beforeSnapshot = session.resolvedLandmarks.value
            val emissions = AtomicInteger(0)
            val collector = launch(Dispatchers.Unconfined) {
                session.resolvedLandmarks.collect {
                    val _ = emissions.incrementAndGet()
                }
            }
            assertEquals(1, emissions.get())

            // Unrelated block, blank-name block at (1010, 1020), and offline block for "Ahern" (access = 255).
            session.dispatchMessageForTest(
                encodeMapBlockReply(
                    agentId,
                    listOf(
                        block(2000, 2000, "OtherSim", access = 13),
                        block(1010, 1020, "   ", access = 13),
                        block(1000, 1000, "Ahern", access = 255),
                    ),
                ),
            )

            assertSame(
                "Non-matching / blank / offline blocks must not clone resolvedLandmarks",
                beforeSnapshot,
                session.resolvedLandmarks.value,
            )
            assertEquals(1, emissions.get())

            collector.cancel()
        } finally {
            scope.cancel()
        }
    }

    @Test
    @Suppress("UNCHECKED_CAST")
    fun enrichResolvedLandmarksMutatesOnlyAffectedEntriesAndReindexesAfterEnrichment() = runBlocking<Unit> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = createTestViewerSession(
                http = stubHttp(),
                scope = scope,
                mapStateFlushWindowMs = 5_000L,
            )
            val agentId = UUID.randomUUID()
            val stableId = UUID(0x4000L, 1L)
            val needsNameId = UUID(0x4000L, 2L)
            val unresolvedHintId = UUID(0x4000L, 3L)

            val stableEntry = ResolvedLandmark(
                itemId = stableId,
                assetId = UUID.randomUUID(),
                name = "Stable Landmark",
                description = "",
                isFavorite = true,
                regionHandle = MapTiles.regionHandle(1500, 1500),
                regionName = "StableSim",
                gridX = 1500,
                gridY = 1500,
                status = ResolvedLandmark.Status.RESOLVED,
            )
            val needsNameEntry = ResolvedLandmark(
                itemId = needsNameId,
                assetId = UUID.randomUUID(),
                name = "Needs Name",
                description = "",
                isFavorite = false,
                regionHandle = MapTiles.regionHandle(1010, 1020),
                regionName = null,
                gridX = 1010,
                gridY = 1020,
                status = ResolvedLandmark.Status.RESOLVED,
            )
            val unresolvedHintEntry = ResolvedLandmark(
                itemId = unresolvedHintId,
                assetId = UUID.randomUUID(),
                name = "Ahern Landmark",
                description = "",
                isFavorite = false,
                regionName = "ahern",
                status = ResolvedLandmark.Status.UNRESOLVED,
            )

            // Also verify reflection-seeded _resolvedLandmarks triggers automatic index rebuild.
            val resolvedField = ViewerSession::class.java.getDeclaredField("_resolvedLandmarks")
            resolvedField.isAccessible = true
            (resolvedField.get(session) as MutableStateFlow<Map<UUID, ResolvedLandmark>>).value = mapOf(
                stableId to stableEntry,
                needsNameId to needsNameEntry,
                unresolvedHintId to unresolvedHintEntry,
            )

            val beforeSnapshot = session.resolvedLandmarks.value
            val emissions = AtomicInteger(0)
            val collector = launch(Dispatchers.Unconfined) {
                session.resolvedLandmarks.collect {
                    val _ = emissions.incrementAndGet()
                }
            }
            assertEquals(1, emissions.get())

            session.dispatchMessageForTest(
                encodeMapBlockReply(
                    agentId,
                    listOf(
                        block(1010, 1020, "TargetSim", access = 13),
                        block(1000, 1000, "Ahern", access = 13),
                    ),
                ),
            )

            val afterSnapshot = session.resolvedLandmarks.value
            assertNotSame(beforeSnapshot, afterSnapshot)
            assertEquals(2, emissions.get())

            // Unaffected landmark must preserve exact instance identity.
            assertSame(stableEntry, afterSnapshot[stableId])

            // Affected landmarks are enriched.
            val enrichedByGrid = afterSnapshot[needsNameId]!!
            assertEquals("TargetSim", enrichedByGrid.regionName)
            assertEquals(1010, enrichedByGrid.gridX)
            assertEquals(1020, enrichedByGrid.gridY)

            val enrichedByName = afterSnapshot[unresolvedHintId]!!
            assertEquals(ResolvedLandmark.Status.RESOLVED, enrichedByName.status)
            assertEquals("Ahern", enrichedByName.regionName)
            assertEquals(1000, enrichedByName.gridX)
            assertEquals(1000, enrichedByName.gridY)
            assertEquals(MapTiles.regionHandle(1000, 1000), enrichedByName.regionHandle)

            // Subsequent replies for the same blocks must now be a no-op (no clone, no emission).
            session.dispatchMessageForTest(
                encodeMapBlockReply(
                    agentId,
                    listOf(
                        block(1010, 1020, "TargetSim", access = 13),
                        block(1000, 1000, "Ahern", access = 13),
                    ),
                ),
            )
            assertSame(afterSnapshot, session.resolvedLandmarks.value)
            assertEquals(2, emissions.get())

            collector.cancel()
        } finally {
            scope.cancel()
        }
    }
}
