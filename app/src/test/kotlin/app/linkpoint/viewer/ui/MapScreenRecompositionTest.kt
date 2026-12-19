package app.linkpoint.viewer.ui

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.unit.IntSize
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.model.RegionInfo
import app.linkpoint.core.net.MapBlockInfo
import app.linkpoint.core.net.Messages
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class MapScreenRecompositionTest {
    private object EmptyApplier : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(
            index: Int,
            instance: Unit,
        ) = Unit

        override fun insertBottomUp(
            index: Int,
            instance: Unit,
        ) = Unit

        override fun remove(
            index: Int,
            count: Int,
        ) = Unit

        override fun move(
            from: Int,
            to: Int,
            count: Int,
        ) = Unit

        override fun onClear() = Unit
    }

    private object ImmediateFrameClock : MonotonicFrameClock {
        private var frameTimeNanos = 0L

        override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R {
            frameTimeNanos += 16_000_000L
            return onFrame(frameTimeNanos)
        }
    }

    private fun TestScope.flushCompose() {
        Snapshot.sendApplyNotifications()
        advanceUntilIdle()
        Snapshot.sendApplyNotifications()
        advanceUntilIdle()
    }

    private fun readMapScreenSource(): String {
        val file =
            listOf(
                File("src/main/kotlin/app/linkpoint/viewer/ui/MapScreen.kt"),
                File("app/src/main/kotlin/app/linkpoint/viewer/ui/MapScreen.kt"),
            ).first { it.exists() }
        return file.readText()
    }

    private fun sampleRegion(): RegionInfo = RegionInfo(
        name = "Ahern",
        access = 13,
        handle = MapScreenAccessibility.regionHandleForGrid(1000, 1000),
    )

    private fun fullSpanViewport(): WorldMapViewport = WorldMapViewport(
        centerGridX = 1000.5f,
        centerGridY = 1000.5f,
        tileSizePx = WorldMapViewport.MIN_TILE_SIZE_PX,
    )

    @Composable
    private fun SkippableTileProbe(
        spec: WorldMapTileSpec,
        onTileComposed: (Int, Int) -> Unit,
    ) {
        onTileComposed(spec.gx, spec.gy)
    }

    @Test
    fun recompositionBenchmarkUnder50MovementAnd20NearbyUpdates() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val frameContext = dispatcher + ImmediateFrameClock
        val recomposer = Recomposer(frameContext)
        val recomposerJob = launch(frameContext) { recomposer.runRecomposeAndApplyChanges() }
        val composition = Composition(EmptyApplier, recomposer)

        val region = sampleRegion()
        val viewport = fullSpanViewport()
        // Large canvas zoomed out so renderBounds spans full 25x25 = 625 tiles (MAX_RENDER_HALF_SPAN = 12)
        val canvasSize = IntSize(2200, 1600)
        val mapBlocks =
            mapOf(
                (1000 to 1000) to MapBlockInfo(
                    x = 1000,
                    y = 1000,
                    name = "Ahern",
                    access = 13,
                    regionFlags = 0L,
                    waterHeight = 20,
                    agents = 3,
                    mapImageId = Messages.NULL_UUID,
                ),
            )
        val agentPositionFlow = MutableStateFlow<Vec3?>(Vec3(128.0f, 128.0f, 25.0f))
        val nearbyFlow = MutableStateFlow<List<NearbyAvatar>>(emptyList())

        var tileLayerCompositions = 0
        var totalTileNodeCompositions = 0
        var liveOverlayCompositions = 0
        var inspectorBodyCompositions = 0
        var inspectorSubtitleCompositions = 0
        var miniNearbyBadgeCompositions = 0
        var lastSubtitle = ""
        var lastMiniCount = -1
        var capturedAgentPosState: State<Vec3?>? = null
        var capturedNearbyState: State<List<NearbyAvatar>>? = null

        val onSelectTile: (MapTapResult) -> Unit = {}

        try {
            advanceUntilIdle()
            Snapshot.sendApplyNotifications()
            composition.setContent {
                WorldMapTileLayer(
                    viewport = viewport,
                    canvasSize = canvasSize,
                    region = region,
                    mapBlocks = mapBlocks,
                    mapServerUrl = null,
                    localTerrainTile = null,
                    onSelectTile = onSelectTile,
                    onComposed = { tileLayerCompositions++ },
                    tileSlot = { spec ->
                        SkippableTileProbe(
                            spec = spec,
                            onTileComposed = { _, _ -> totalTileNodeCompositions++ },
                        )
                    },
                )

                WorldMapLiveOverlay(
                    viewport = viewport,
                    canvasSize = canvasSize,
                    region = region,
                    trackedFriend = null,
                    agentPositionFlow = agentPositionFlow,
                    nearbyFlow = nearbyFlow,
                    onComposed = { liveOverlayCompositions++ },
                    overlayContent = { agentPosState, nearbyState ->
                        // Store State handles without reading .value in composition (mirrors Canvas draw + Modifier.offset)
                        capturedAgentPosState = agentPosState
                        capturedNearbyState = nearbyState
                    },
                )

                // Inspector sheet body containing leaf MapInspectorSubtitle
                inspectorBodyCompositions++
                MapInspectorSubtitle(
                    selectedTarget = null,
                    region = region,
                    agentPositionFlow = agentPositionFlow,
                    onComposed = { inspectorSubtitleCompositions++ },
                ) { subtitle ->
                    lastSubtitle = subtitle
                }

                // Mini-Map nearby count leaf composable
                MiniMapNearbyCountBadge(
                    nearbyFlow = nearbyFlow,
                    onComposed = { miniNearbyBadgeCompositions++ },
                ) { count ->
                    lastMiniCount = count
                }
            }
            flushCompose()

            // Verify initial mount
            assertEquals("Initial WorldMapTileLayer composition count", 1, tileLayerCompositions)
            assertEquals("25x25 viewport must mount exactly 625 tiles", 625, totalTileNodeCompositions)
            assertEquals("Initial WorldMapLiveOverlay composition count", 1, liveOverlayCompositions)
            assertEquals("Initial inspector body composition count", 1, inspectorBodyCompositions)
            assertEquals("Initial MapInspectorSubtitle composition count", 1, inspectorSubtitleCompositions)
            assertEquals("Initial MiniMapNearbyCountBadge composition count", 1, miniNearbyBadgeCompositions)
            assertTrue("Initial subtitle must show (128, 128, 25)", lastSubtitle.contains("(128, 128, 25)"))
            assertEquals(0, lastMiniCount)

            // Emit 50 sub-meter agentPosition updates (0.05m step: 128.0 -> 130.5, crossing 129 and 130)
            for (step in 1..50) {
                agentPositionFlow.value = Vec3(128.0f + step * 0.05f, 128.0f, 25.0f)
                flushCompose()
            }

            // Emit 20 nearby avatar updates (1st changes count 0 -> 1; remaining 19 keep count = 1 while moving)
            for (step in 1..20) {
                nearbyFlow.value =
                    listOf(
                        NearbyAvatar(
                            id = UUID(0L, 1L),
                            name = "Resident One",
                            x = 128 + (step % 10),
                            y = 128,
                            z = 25,
                            distance = 5.0 + step * 0.25,
                        ),
                    )
                flushCompose()
            }

            val tileLayerRecompositions = tileLayerCompositions - 1
            val tileNodeRecompositions = totalTileNodeCompositions - 625
            val liveOverlayRecompositions = liveOverlayCompositions - 1
            val inspectorBodyRecompositions = inspectorBodyCompositions - 1
            val inspectorSubtitleRecompositions = inspectorSubtitleCompositions - 1
            val miniNearbyBadgeRecompositions = miniNearbyBadgeCompositions - 1

            assertEquals("WorldMapTileLayer must have 0 recompositions during movement and radar updates", 0, tileLayerRecompositions)
            assertEquals("All 625 tile nodes must be skipped during movement and radar updates", 0, tileNodeRecompositions)
            assertEquals("WorldMapLiveOverlay must have 0 recompositions (draw/layout phases only)", 0, liveOverlayRecompositions)
            assertEquals("Inspector sheet body must have 0 recompositions during movement", 0, inspectorBodyRecompositions)
            assertEquals(
                "MapInspectorSubtitle must only recompose on the 2 integer-meter boundary crossings (129, 130)",
                2,
                inspectorSubtitleRecompositions,
            )
            assertTrue("Final subtitle must reflect integer coordinates (130, 128, 25)", lastSubtitle.contains("(130, 128, 25)"))
            assertEquals(
                "MiniMapNearbyCountBadge must only recompose once when count changes 0 -> 1",
                1,
                miniNearbyBadgeRecompositions,
            )
            assertEquals(1, lastMiniCount)

            // Verify deferred draw/layout phase reads see the latest values
            val latestPos = capturedAgentPosState?.value
            assertEquals(130.5f, latestPos?.x ?: -1f, 0.001f)
            assertEquals(1, capturedNearbyState?.value?.size)
            assertEquals(128, capturedNearbyState?.value?.first()?.x)
        } finally {
            composition.dispose()
            recomposer.cancel()
            recomposerJob.cancel()
        }
    }

    @Test
    fun tileLayerSkipsUnchangedTilesAndDoesNotRecomposeOnMovementOrNearby() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val frameContext = dispatcher + ImmediateFrameClock
        val recomposer = Recomposer(frameContext)
        val recomposerJob = launch(frameContext) { recomposer.runRecomposeAndApplyChanges() }
        val composition = Composition(EmptyApplier, recomposer)

        val region = sampleRegion()
        val viewport = fullSpanViewport()
        val canvasSize = IntSize(2200, 1600)
        val agentPositionFlow = MutableStateFlow<Vec3?>(Vec3(128f, 128f, 25f))
        val nearbyFlow = MutableStateFlow<List<NearbyAvatar>>(emptyList())
        var mapBlocks by mutableStateOf<Map<Pair<Int, Int>, MapBlockInfo>>(emptyMap())

        var tileLayerCompositions = 0
        val perTileCompositions = mutableMapOf<Pair<Int, Int>, Int>()
        val onSelectTile: (MapTapResult) -> Unit = {}

        try {
            advanceUntilIdle()
            Snapshot.sendApplyNotifications()
            composition.setContent {
                WorldMapTileLayer(
                    viewport = viewport,
                    canvasSize = canvasSize,
                    region = region,
                    mapBlocks = mapBlocks,
                    mapServerUrl = null,
                    localTerrainTile = null,
                    onSelectTile = onSelectTile,
                    onComposed = { tileLayerCompositions++ },
                    tileSlot = { spec ->
                        SkippableTileProbe(
                            spec = spec,
                            onTileComposed = { x, y ->
                                perTileCompositions[x to y] = (perTileCompositions[x to y] ?: 0) + 1
                            },
                        )
                    },
                )
                WorldMapLiveOverlay(
                    viewport = viewport,
                    canvasSize = canvasSize,
                    region = region,
                    trackedFriend = null,
                    agentPositionFlow = agentPositionFlow,
                    nearbyFlow = nearbyFlow,
                    overlayContent = { _, _ -> },
                )
            }
            flushCompose()

            assertEquals(1, tileLayerCompositions)
            assertEquals(625, perTileCompositions.size)

            // Emit agentPosition and nearby changes while viewport and mapBlocks remain unchanged
            repeat(15) { i ->
                agentPositionFlow.value = Vec3(128f + i * 0.2f, 128f + i * 0.1f, 25f)
                nearbyFlow.value =
                    listOf(
                        NearbyAvatar(
                            id = UUID(0L, i.toLong() + 1L),
                            name = "Avatar $i",
                            x = 120 + i,
                            y = 130,
                            z = 25,
                            distance = 10.0,
                        ),
                    )
                flushCompose()
            }

            assertEquals(
                "WorldMapTileLayer must not recompose more than once when agentPosition or nearby emits",
                1,
                tileLayerCompositions,
            )

            // Updating a single tile in mapBlocks must recompose only that keyed tile and skip the other 624
            mapBlocks =
                mapOf(
                    (1001 to 1000) to MapBlockInfo(
                        x = 1001,
                        y = 1000,
                        name = "Neighbor East",
                        access = 21,
                        regionFlags = 0L,
                        waterHeight = 20,
                        agents = 5,
                        mapImageId = Messages.NULL_UUID,
                    ),
                )
            flushCompose()

            assertEquals("Updated tile (1001, 1000) should recompose once", 2, perTileCompositions[1001 to 1000])
            val unchangedTilesRecomposed = perTileCompositions.count { (coord, count) ->
                coord != (1001 to 1000) && count > 1
            }
            assertEquals("All 624 unchanged tiles must be skipped via key(gx, gy)", 0, unchangedTilesRecomposed)
        } finally {
            composition.dispose()
            recomposer.cancel()
            recomposerJob.cancel()
        }
    }

    @Test
    fun mapScreenSourceEnforcesLayerIsolationAndDeferredStateReads() {
        val src = readMapScreenSource()
        val tileLayerIdx = src.indexOf("internal fun WorldMapTileLayer(")
        assertTrue("WorldMapTileLayer must be extracted in MapScreen.kt", tileLayerIdx > 0)

        val mapScreenStart = src.indexOf("fun MapScreen(host: ViewerHost)")
        assertTrue("MapScreen root must precede extracted composables", mapScreenStart in 0 until tileLayerIdx)
        val mapScreenRoot = src.substring(mapScreenStart, tileLayerIdx)

        assertFalse(
            "MapScreen root must not collect host.session.nearby",
            mapScreenRoot.contains("host.session.nearby.collectAsState()"),
        )
        assertFalse(
            "MapScreen root must not collect host.session.agentPosition",
            mapScreenRoot.contains("host.session.agentPosition.collectAsState()"),
        )
        assertTrue("MapScreen must delegate tile grid to WorldMapTileLayer", mapScreenRoot.contains("WorldMapTileLayer("))
        assertTrue("MapScreen must scale tile cache and span from host.deviceTier", mapScreenRoot.contains("DeviceTierDefaults.forTier(host.deviceTier)"))
        assertTrue("MapScreen must clear tileBitmapCache when host.mapTileCacheTrimSignal fires", mapScreenRoot.contains("host.mapTileCacheTrimSignal"))
        assertTrue("MapScreen must pass tier-scaled maxHalfSpan to WorldMapTileLayer", mapScreenRoot.contains("maxHalfSpan = tierDefaults.worldMapRenderHalfSpan"))
        assertTrue("MapScreen must delegate live overlay to WorldMapLiveOverlay", mapScreenRoot.contains("WorldMapLiveOverlay("))
        assertTrue("MapScreen must delegate inspector subtitle to MapInspectorSubtitle", mapScreenRoot.contains("MapInspectorSubtitle("))
        assertTrue("MapScreen must delegate mini-map to MiniMapView", mapScreenRoot.contains("MiniMapView("))

        val tileLayerEnd = src.indexOf("internal fun WorldMapTile(")
        assertTrue("WorldMapTile must be extracted", tileLayerEnd > tileLayerIdx)
        val tileLayerBody = src.substring(tileLayerIdx, tileLayerEnd)
        assertTrue("WorldMapTileLayer must key each tile with key(gx, gy)", tileLayerBody.contains("key(gx, gy)"))
        assertTrue("WorldMapTileLayer must invoke WorldMapTile", tileLayerBody.contains("WorldMapTile("))

        val liveOverlayIdx = src.indexOf("private fun WorldMapLiveOverlayContent(")
        val subtitleIdx = src.indexOf("internal fun MapInspectorSubtitle(")
        assertTrue("WorldMapLiveOverlayContent must precede MapInspectorSubtitle", liveOverlayIdx in 0 until subtitleIdx)
        val liveOverlayBody = src.substring(liveOverlayIdx, subtitleIdx)
        val canvasIdx = liveOverlayBody.indexOf("Canvas(")
        val surfaceIdx = liveOverlayBody.indexOf("Surface(")
        val offsetIdx = liveOverlayBody.indexOf(".offset {")
        assertTrue("Canvas must precede YOU badge Surface", canvasIdx in 0 until surfaceIdx)
        assertTrue("YOU badge must use Modifier.offset lambda", offsetIdx > surfaceIdx)
        val betweenCanvasAndSurface = liveOverlayBody.substring(0, canvasIdx)
        assertFalse(
            "WorldMapLiveOverlayContent must not read agentPosState.value before Canvas draw lambda",
            betweenCanvasAndSurface.contains("agentPosState.value"),
        )
        assertFalse(
            "WorldMapLiveOverlayContent must not read nearbyState.value before Canvas draw lambda",
            betweenCanvasAndSurface.contains("nearbyState.value"),
        )
        val betweenSurfaceAndOffset = liveOverlayBody.substring(surfaceIdx, offsetIdx)
        assertFalse(
            "YOU badge must not read agentPosState.value before Modifier.offset lambda",
            betweenSurfaceAndOffset.contains("agentPosState.value"),
        )

        val miniMapIdx = src.indexOf("internal fun MiniMapView(")
        assertTrue("MapInspectorSubtitle must precede MiniMapView", miniMapIdx > subtitleIdx)
        val subtitleBody = src.substring(subtitleIdx, miniMapIdx)
        assertTrue("MapInspectorSubtitle must use derivedStateOf", subtitleBody.contains("derivedStateOf"))
    }

    @Test
    fun tileLayerRespectsDeviceTierHalfSpanCapOnConstrainedVsStandard() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val frameContext = dispatcher + ImmediateFrameClock
        val recomposer = Recomposer(frameContext)
        val recomposerJob = launch(frameContext) { recomposer.runRecomposeAndApplyChanges() }
        val composition = Composition(EmptyApplier, recomposer)

        val region = sampleRegion()
        val viewport = fullSpanViewport()
        val canvasSize = IntSize(2200, 1600)
        val constrainedHalfSpan = DeviceTierDefaults.forTier(DeviceTier.CONSTRAINED).worldMapRenderHalfSpan
        var maxHalfSpan by mutableStateOf(constrainedHalfSpan)
        val composedTiles = mutableSetOf<Pair<Int, Int>>()

        try {
            advanceUntilIdle()
            Snapshot.sendApplyNotifications()
            composition.setContent {
                composedTiles.clear()
                WorldMapTileLayer(
                    viewport = viewport,
                    canvasSize = canvasSize,
                    region = region,
                    mapBlocks = emptyMap(),
                    mapServerUrl = null,
                    localTerrainTile = null,
                    onSelectTile = {},
                    maxHalfSpan = maxHalfSpan,
                    tileSlot = { spec ->
                        composedTiles += spec.gx to spec.gy
                    },
                )
            }
            flushCompose()

            val expectedConstrainedCount = (2 * constrainedHalfSpan + 1) * (2 * constrainedHalfSpan + 1)
            assertEquals("CONSTRAINED tier must bound composed tiles to 13x13 = 169", 169, expectedConstrainedCount)
            assertEquals(expectedConstrainedCount, composedTiles.size)

            maxHalfSpan = DeviceTierDefaults.forTier(DeviceTier.STANDARD).worldMapRenderHalfSpan
            flushCompose()
            assertEquals("STANDARD tier must retain full 25x25 = 625 tile span", 625, composedTiles.size)
        } finally {
            composition.dispose()
            recomposer.cancel()
            recomposerJob.cancel()
        }
    }
}
