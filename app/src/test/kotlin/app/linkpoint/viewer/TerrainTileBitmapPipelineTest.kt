package app.linkpoint.viewer

import androidx.compose.ui.graphics.asAndroidBitmap
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.model.RegionInfo
import app.linkpoint.core.terrain.Heightmap
import app.linkpoint.core.terrain.TerrainPatch
import app.linkpoint.core.tools.MapTiles
import app.linkpoint.viewer.ui.MapTileBitmapLruCache
import app.linkpoint.viewer.ui.localTerrainTileCacheKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class TerrainTileBitmapPipelineTest {

    private fun testRegion(gridX: Int = 1000, gridY: Int = 1000, waterHeight: Float = 20f): RegionInfo {
        val handle = ((gridX.toLong() * 256L) shl 32) or (gridY.toLong() * 256L)
        return RegionInfo(
            name = "Sandbox",
            access = 13,
            handle = handle,
            waterHeight = waterHeight,
        )
    }

    private fun makePatch(px: Int, py: Int): TerrainPatch = TerrainPatch(
        x = px,
        y = py,
        heights = FloatArray(256) { i ->
            val rx = px * 16 + (i % 16)
            val ry = py * 16 + (i / 16)
            16f + (rx * 0.08f) + (ry * 0.12f)
        },
    )

    @Test
    fun burstOf256TerrainPatchesCoalescesToFewerThan10InvocationsAndMatchesPixelForPixel() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val heightmap = Heightmap()
        val regionFlow = MutableStateFlow<RegionInfo?>(testRegion(waterHeight = 20f))
        val versionFlow = MutableStateFlow(0)
        val renderCount = AtomicInteger(0)

        val pipeline = TerrainTileBitmapPipeline(
            regionFlow = regionFlow,
            terrainVersionFlow = versionFlow,
            heightmap = heightmap,
            scope = backgroundScope,
            rasterDispatcher = dispatcher,
            renderTile = { heights, waterHeight, size ->
                renderCount.incrementAndGet()
                TerrainTileBitmapPipeline.defaultRenderTerrainTile(heights, waterHeight, size)
            },
        )

        val collectJob = backgroundScope.launch(dispatcher) {
            pipeline.terrainTileBitmap.collect {}
        }
        runCurrent()
        assertEquals(0, renderCount.get())
        assertNull(pipeline.terrainTileBitmap.value)

        // Feed a 256-patch burst at 1 ms per packet.
        for (py in 0 until Heightmap.PATCHES_PER_EDGE) {
            for (px in 0 until Heightmap.PATCHES_PER_EDGE) {
                heightmap.put(makePatch(px, py))
                versionFlow.value = heightmap.version
                advanceTimeBy(1L)
                runCurrent()
            }
        }
        runCurrent()

        val invocations = renderCount.get()
        assertTrue(
            "Expected 256-packet burst to coalesce to < 10 rasterizations, got $invocations",
            invocations in 1 until 10,
        )
        assertTrue(
            "Expected 256-packet burst over 256ms to coalesce to <= 4 rasterizations, got $invocations",
            invocations <= 4,
        )

        val finalBitmap = pipeline.terrainTileBitmap.value
        assertNotNull("Final terrain bitmap must be emitted", finalBitmap)
        val androidBitmap = finalBitmap!!.asAndroidBitmap()
        assertEquals(TerrainTileBitmapPipeline.TILE_SIZE, androidBitmap.width)
        assertEquals(TerrainTileBitmapPipeline.TILE_SIZE, androidBitmap.height)

        val actualPixels = IntArray(TerrainTileBitmapPipeline.TILE_SIZE * TerrainTileBitmapPipeline.TILE_SIZE)
        androidBitmap.getPixels(
            actualPixels,
            0,
            TerrainTileBitmapPipeline.TILE_SIZE,
            0,
            0,
            TerrainTileBitmapPipeline.TILE_SIZE,
            TerrainTileBitmapPipeline.TILE_SIZE,
        )
        val expectedPixels = MapTiles.renderTerrainTileArgb(
            heights = heightmap.heights,
            waterHeight = 20f,
            size = TerrainTileBitmapPipeline.TILE_SIZE,
        )
        assertArrayEquals(
            "Final pipeline bitmap must match MapTiles.renderTerrainTileArgb pixel for pixel",
            expectedPixels,
            actualPixels,
        )

        // 2D pipeline must never consume dirty patches needed by the 3D terrain mesh builder.
        for (py in 0 until Heightmap.PATCHES_PER_EDGE) {
            for (px in 0 until Heightmap.PATCHES_PER_EDGE) {
                assertTrue("Patch ($px,$py) dirty flag must remain intact", heightmap.isPatchDirty(px, py))
            }
        }

        collectJob.cancel()
    }

    @Test
    fun pipelineRespectsWhileSubscribedFlushesFirstPatchAndResetsOnRegionChangeAndTrim() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val heightmap = Heightmap()
        val regionFlow = MutableStateFlow<RegionInfo?>(testRegion(1000, 1000))
        val versionFlow = MutableStateFlow(0)
        val renderCount = AtomicInteger(0)

        val pipeline = TerrainTileBitmapPipeline(
            regionFlow = regionFlow,
            terrainVersionFlow = versionFlow,
            heightmap = heightmap,
            scope = backgroundScope,
            rasterDispatcher = dispatcher,
            renderTile = { heights, waterHeight, size ->
                renderCount.incrementAndGet()
                TerrainTileBitmapPipeline.defaultRenderTerrainTile(heights, waterHeight, size)
            },
        )

        // Without subscribers, incoming patches must trigger zero background rasterizations.
        heightmap.put(makePatch(0, 0))
        versionFlow.value = heightmap.version
        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(0, renderCount.get())
        assertNull(pipeline.terrainTileBitmap.value)

        // Subscribing flushes immediately on the first non-empty patch.
        val collectJob = backgroundScope.launch(dispatcher) {
            pipeline.terrainTileBitmap.collect {}
        }
        runCurrent()
        assertEquals(1, renderCount.get())
        assertNotNull(pipeline.terrainTileBitmap.value)

        // A second patch within the 150 ms trailing window is coalesced until 150 ms elapses.
        heightmap.put(makePatch(1, 0))
        versionFlow.value = heightmap.version
        advanceTimeBy(100L)
        runCurrent()
        assertEquals(1, renderCount.get())

        advanceTimeBy(50L)
        runCurrent()
        assertEquals(2, renderCount.get())

        // Aggressive memory trim clears the retained bitmap immediately.
        pipeline.clear()
        runCurrent()
        assertNull(pipeline.terrainTileBitmap.value)

        // Next patch re-renders immediately after trim.
        heightmap.put(makePatch(2, 0))
        versionFlow.value = heightmap.version
        runCurrent()
        assertEquals(3, renderCount.get())
        assertNotNull(pipeline.terrainTileBitmap.value)

        // Region reset clears the bitmap immediately.
        heightmap.clear()
        versionFlow.value = heightmap.version
        runCurrent()
        assertNull(pipeline.terrainTileBitmap.value)
        assertEquals(3, renderCount.get())

        // Unsubscribing and waiting past the 5s WhileSubscribed timeout stops background work.
        collectJob.cancel()
        advanceTimeBy(TerrainTileBitmapPipeline.DEFAULT_STOP_TIMEOUT_MS + 100L)
        runCurrent()

        heightmap.put(makePatch(0, 0))
        versionFlow.value = heightmap.version
        advanceTimeBy(500L)
        runCurrent()
        assertEquals(3, renderCount.get())
        assertNull(pipeline.terrainTileBitmap.value)
    }

    @Test
    fun stableRegionCacheKeyAddsAtMostOneLruEntryAcross256TerrainVersions() {
        val tiers = listOf(
            DeviceTierDefaults.forTier(DeviceTier.CONSTRAINED),
            DeviceTierDefaults.forTier(DeviceTier.STANDARD),
        )
        assertEquals(24, tiers[0].worldMapTileBitmapCacheEntries)
        assertEquals(64, tiers[1].worldMapTileBitmapCacheEntries)

        for (tierDefaults in tiers) {
            val cache = MapTileBitmapLruCache<Int>(maxEntries = tierDefaults.worldMapTileBitmapCacheEntries)
            // Pre-seed 10 neighbor region tiles.
            for (i in 0 until 10) {
                cache.put(localTerrainTileCacheKey(1001 + i, 1000), i)
            }
            assertEquals(10, cache.size())

            // Simulate 256 terrain version updates for the current region (1000, 1000).
            val regionKey = localTerrainTileCacheKey(1000, 1000)
            for (version in 1..256) {
                cache.put(regionKey, version)
            }

            assertEquals(
                "256 terrain versions on ${tierDefaults.tier} must add at most 1 cache entry",
                11,
                cache.size(),
            )
            assertEquals(256, cache.get(regionKey))
            for (i in 0 until 10) {
                assertEquals(
                    "Neighbor tile $i must not be evicted on ${tierDefaults.tier}",
                    i,
                    cache.get(localTerrainTileCacheKey(1001 + i, 1000)),
                )
            }
        }
    }
}
