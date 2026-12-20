package app.linkpoint.viewer

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.linkpoint.core.model.RegionInfo
import app.linkpoint.core.terrain.Heightmap
import app.linkpoint.core.tools.MapTiles
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext

/**
 * Shared session-scoped background pipeline that coalesces [Heightmap] terrain bursts and
 * rasterizes a single 128x128 procedural [ImageBitmap] for the minimap, world map, and radar.
 *
 * Uses [Heightmap.snapshotHeights] so the 3D terrain mesh builder's dirty-patch flags are never
 * consumed by 2D map consumers.
 */
internal class TerrainTileBitmapPipeline(
    private val regionFlow: StateFlow<RegionInfo?>,
    private val terrainVersionFlow: StateFlow<Int>,
    private val heightmap: Heightmap,
    scope: CoroutineScope,
    private val rasterDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val coalesceWindowMs: Long = DEFAULT_COALESCE_WINDOW_MS,
    stopTimeoutMillis: Long = DEFAULT_STOP_TIMEOUT_MS,
    private val renderTile: (heights: FloatArray, waterHeight: Float, size: Int) -> ImageBitmap = ::defaultRenderTerrainTile,
) {
    private val _trimGeneration = MutableStateFlow(0L)

    val terrainTileBitmap: StateFlow<ImageBitmap?> = channelFlow<ImageBitmap?> {
        val signals = Channel<TerrainSignal>(Channel.CONFLATED)
        val flushTicks = Channel<Unit>(Channel.CONFLATED)

        val _ = launch {
            combine(regionFlow, terrainVersionFlow, _trimGeneration) { region, version, trimGen ->
                TerrainSignal(region = region, terrainVersion = version, trimGeneration = trimGen)
            }.collect { signal ->
                signals.send(signal)
            }
        }

        var lastTrimGeneration = _trimGeneration.value
        var lastRegionHandle: Long? = null
        var flushedFirstPatch = false
        var flushedComplete = false
        var pendingFlushJob: Job? = null
        var latestRegion: RegionInfo? = null

        suspend fun rasterizeAndSend(region: RegionInfo) {
            val heights = heightmap.snapshotHeights()
            if (heightmap.patchCount == 0) {
                send(null)
                return
            }
            val waterHeight = region.waterHeight ?: DEFAULT_WATER_HEIGHT
            val bitmap = withContext(rasterDispatcher) {
                renderTile(heights, waterHeight, TILE_SIZE)
            }
            send(bitmap)
        }

        while (true) {
            val event: Any = select {
                signals.onReceive { it }
                flushTicks.onReceive { Unit }
            }
            when (event) {
                is TerrainSignal -> {
                    if (event.trimGeneration != lastTrimGeneration) {
                        lastTrimGeneration = event.trimGeneration
                        pendingFlushJob?.cancel()
                        pendingFlushJob = null
                        val _ = flushTicks.tryReceive()
                        flushedFirstPatch = false
                        flushedComplete = false
                        send(null)
                        continue
                    }

                    val region = event.region
                    if (region == null || region.handle == 0L || heightmap.patchCount == 0) {
                        pendingFlushJob?.cancel()
                        pendingFlushJob = null
                        val _ = flushTicks.tryReceive()
                        lastRegionHandle = region?.handle?.takeIf { it != 0L }
                        latestRegion = null
                        flushedFirstPatch = false
                        flushedComplete = false
                        send(null)
                        continue
                    }

                    if (lastRegionHandle != region.handle) {
                        pendingFlushJob?.cancel()
                        pendingFlushJob = null
                        val _ = flushTicks.tryReceive()
                        lastRegionHandle = region.handle
                        flushedFirstPatch = false
                        flushedComplete = false
                    }

                    latestRegion = region
                    val isComplete = heightmap.isComplete
                    val flushNow = !flushedFirstPatch || (isComplete && !flushedComplete)
                    if (flushNow) {
                        pendingFlushJob?.cancel()
                        pendingFlushJob = null
                        val _ = flushTicks.tryReceive()
                        flushedFirstPatch = true
                        if (isComplete) {
                            flushedComplete = true
                        }
                        rasterizeAndSend(region)
                    } else if (pendingFlushJob?.isActive != true) {
                        pendingFlushJob = launch {
                            delay(coalesceWindowMs)
                            flushTicks.send(Unit)
                        }
                    }
                }

                Unit -> {
                    pendingFlushJob = null
                    val region = latestRegion
                    if (region != null && region.handle != 0L && heightmap.patchCount > 0) {
                        if (heightmap.isComplete) {
                            flushedComplete = true
                        }
                        rasterizeAndSend(region)
                    }
                }
            }
        }
    }.stateIn(
        scope = scope,
        started = SharingStarted.WhileSubscribed(
            stopTimeoutMillis = stopTimeoutMillis,
            replayExpirationMillis = 0L,
        ),
        initialValue = null,
    )

    /** Clear any retained terrain tile bitmap under aggressive memory pressure. */
    fun clear() {
        _trimGeneration.value += 1L
    }

    private data class TerrainSignal(
        val region: RegionInfo?,
        val terrainVersion: Int,
        val trimGeneration: Long,
    )

    companion object {
        const val TILE_SIZE = 128
        const val DEFAULT_WATER_HEIGHT = 20f
        const val DEFAULT_COALESCE_WINDOW_MS = 150L
        const val DEFAULT_STOP_TIMEOUT_MS = 5_000L

        internal fun defaultRenderTerrainTile(
            heights: FloatArray,
            waterHeight: Float,
            size: Int,
        ): ImageBitmap {
            val pixels = MapTiles.renderTerrainTileArgb(
                heights = heights,
                waterHeight = waterHeight,
                size = size,
            )
            return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888).asImageBitmap()
        }
    }
}
