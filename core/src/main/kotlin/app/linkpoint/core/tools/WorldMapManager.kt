package app.linkpoint.core.tools

import java.util.UUID
import kotlin.math.abs

/**
 * Aligned grid rectangle (`minX..maxX`, `minY..maxY`) used to batch and cache
 * `MapBlockRequest` queries across the entire Second Life / OpenSimulator grid.
 */
data class MapBlockChunk(
    val minX: Int,
    val maxX: Int,
    val minY: Int,
    val maxY: Int,
) {
    val chunkKey: Pair<Int, Int> get() = minX to minY
}

/**
 * Pure-JVM planner & cache for grid-wide `MapBlockRequest` queries.
 *
 * Splits arbitrarily large viewports across the `0..65535` grid into aligned [chunkSize]x[chunkSize]
 * chunks, orders them nearest-to-viewport-center first, deduplicates recently queried chunks
 * (including empty/ocean chunks) via [chunkTtlMs], bounds tracked cache size via LRU eviction,
 * and caps bursts to [maxChunksPerBatch] so panning/zooming never floods the simulator circuit.
 */
class MapBlockChunkScheduler(
    val chunkSize: Int = DEFAULT_CHUNK_SIZE,
    val chunkTtlMs: Long = DEFAULT_CHUNK_TTL_MS,
    val maxChunksPerBatch: Int = DEFAULT_MAX_CHUNKS_PER_BATCH,
    val maxTrackedChunks: Int = DEFAULT_MAX_TRACKED_CHUNKS,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    init {
        require(chunkSize in 1..64) { "chunkSize must be in 1..64" }
        require(maxChunksPerBatch >= 1) { "maxChunksPerBatch must be >= 1" }
        require(maxTrackedChunks >= 1) { "maxTrackedChunks must be >= 1" }
    }

    private val requestedAtMs = object : LinkedHashMap<Pair<Int, Int>, Long>(maxTrackedChunks + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<Int, Int>, Long>?): Boolean = size > maxTrackedChunks
    }

    /**
     * Plan the list of [MapBlockChunk]s that should be requested right now for the given grid
     * rectangle, marking them as requested at the current clock timestamp.
     */
    @Synchronized
    fun planChunks(
        minX: Int,
        maxX: Int,
        minY: Int,
        maxY: Int,
        centerX: Float = (minX + maxX) / 2f,
        centerY: Float = (minY + maxY) / 2f,
        forceRefresh: Boolean = false,
    ): List<MapBlockChunk> {
        val loX = minOf(minX, maxX).coerceIn(0, MAX_GRID_COORD)
        val hiX = maxOf(minX, maxX).coerceIn(0, MAX_GRID_COORD)
        val loY = minOf(minY, maxY).coerceIn(0, MAX_GRID_COORD)
        val hiY = maxOf(minY, maxY).coerceIn(0, MAX_GRID_COORD)

        val startChunkX = (loX / chunkSize) * chunkSize
        val endChunkX = (hiX / chunkSize) * chunkSize
        val startChunkY = (loY / chunkSize) * chunkSize
        val endChunkY = (hiY / chunkSize) * chunkSize

        val now = clockMs()
        val candidates = ArrayList<MapBlockChunk>()
        var cy = startChunkY
        while (cy <= endChunkY) {
            var cx = startChunkX
            while (cx <= endChunkX) {
                val key = cx to cy
                val lastMs = requestedAtMs[key]
                val stale = forceRefresh || lastMs == null || (now - lastMs) >= chunkTtlMs
                if (stale) {
                    candidates += MapBlockChunk(
                        minX = cx,
                        maxX = (cx + chunkSize - 1).coerceAtMost(MAX_GRID_COORD),
                        minY = cy,
                        maxY = (cy + chunkSize - 1).coerceAtMost(MAX_GRID_COORD),
                    )
                }
                cx += chunkSize
            }
            cy += chunkSize
        }

        if (candidates.isEmpty()) return emptyList()

        // Order chunks nearest to the viewport center first so the user sees regions immediately.
        candidates.sortBy { chunk ->
            val midX = (chunk.minX + chunk.maxX) / 2f
            val midY = (chunk.minY + chunk.maxY) / 2f
            val dx = abs(midX - centerX)
            val dy = abs(midY - centerY)
            dx * dx + dy * dy
        }

        val selected = candidates.take(maxChunksPerBatch)
        for (chunk in selected) {
            requestedAtMs[chunk.chunkKey] = now
        }
        return selected
    }

    /** True if the chunk covering `(gridX, gridY)` was recently queried within [chunkTtlMs]. */
    @Synchronized
    fun isChunkFresh(gridX: Int, gridY: Int): Boolean {
        val cx = (gridX.coerceIn(0, MAX_GRID_COORD) / chunkSize) * chunkSize
        val cy = (gridY.coerceIn(0, MAX_GRID_COORD) / chunkSize) * chunkSize
        val lastMs = requestedAtMs[cx to cy] ?: return false
        return (clockMs() - lastMs) < chunkTtlMs
    }

    @Synchronized
    fun trackedChunkCount(): Int = requestedAtMs.size

    @Synchronized
    fun clear() {
        requestedAtMs.clear()
    }

    companion object {
        const val MAX_GRID_COORD = 65535
        const val DEFAULT_CHUNK_SIZE = 8
        const val DEFAULT_CHUNK_TTL_MS = 60_000L
        const val DEFAULT_MAX_CHUNKS_PER_BATCH = 9
        const val DEFAULT_MAX_TRACKED_CHUNKS = 512
    }
}

/** Parsed payload of a Second Life / OpenSimulator Landmark asset (`assetType = 3`). */
data class LandmarkAssetData(
    val version: Int,
    val regionId: UUID?,
    val regionHandle: Long?,
    val gridX: Int?,
    val gridY: Int?,
    val localX: Float,
    val localY: Float,
    val localZ: Float,
)

/** Optional region-name/coordinate hint extracted from a landmark's name or description. */
data class LandmarkLocationHint(
    val regionName: String,
    val localX: Float,
    val localY: Float,
    val localZ: Float,
)

/** A user landmark resolved onto World Map grid coordinates (or marked pending/unresolved). */
data class ResolvedLandmark(
    val itemId: UUID,
    val assetId: UUID?,
    val name: String,
    val description: String,
    val isFavorite: Boolean,
    val regionHandle: Long? = null,
    val regionName: String? = null,
    val gridX: Int? = null,
    val gridY: Int? = null,
    val localX: Float = 128f,
    val localY: Float = 128f,
    val localZ: Float = 30f,
    val status: Status = Status.PENDING,
) {
    enum class Status {
        PENDING,
        RESOLVED,
        UNRESOLVED,
    }
}

/**
 * Pure-JVM parser for Second Life / OpenSimulator Landmark assets (`Landmark version 2` / `version 1`)
 * and fallback name/description location hints.
 */
object LandmarkAssetParser {
    private val PAREN_COORDS_REGEX = Regex("""^(?:.*,\s*)?([^,(]+?)\s*\(\s*(\d{1,3})\s*,\s*(\d{1,3})\s*,\s*(\d{1,5})\s*\)\s*$""")

    /**
     * Parse a standard Landmark asset text payload:
     * ```
     * Landmark version 2
     * region_id 00000000-0000-0000-0000-000000000000
     * local_pos 128.0 128.0 25.0
     * region_handle 1099511627776000
     * ```
     */
    fun parse(raw: String): LandmarkAssetData? {
        if (raw.isBlank()) return null
        val lines = raw.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.isEmpty()) return null

        var version = 0
        var regionId: UUID? = null
        var regionHandle: Long? = null
        var localX = 128f
        var localY = 128f
        var localZ = 30f
        var hasPos = false

        for (line in lines) {
            val parts = line.split(Regex("\\s+"))
            if (parts.isEmpty()) continue
            when (parts[0].lowercase()) {
                "landmark" -> {
                    if (parts.size >= 3 && parts[1].equals("version", ignoreCase = true)) {
                        version = parts[2].toIntOrNull() ?: 0
                    }
                }

                "region_id" -> {
                    if (parts.size >= 2) {
                        regionId = runCatching { UUID.fromString(parts[1]) }.getOrNull()
                    }
                }

                "region_handle" -> {
                    if (parts.size >= 2) {
                        regionHandle = parts[1].toULongOrNull()?.toLong() ?: parts[1].toLongOrNull()
                    }
                }

                "local_pos" -> {
                    if (parts.size >= 4) {
                        val x = parts[1].toFloatOrNull()
                        val y = parts[2].toFloatOrNull()
                        val z = parts[3].toFloatOrNull()
                        if (x != null && y != null && z != null && x.isFinite() && y.isFinite() && z.isFinite()) {
                            localX = x.coerceIn(0f, 255f)
                            localY = y.coerceIn(0f, 255f)
                            localZ = z.coerceAtLeast(0f)
                            hasPos = true
                        }
                    }
                }
            }
        }

        if (version == 0 && regionHandle == null && !hasPos) return null
        val gridCoords = regionHandle?.takeIf { it > 0L }?.let { MapTiles.regionHandleToGrid(it) }
        return LandmarkAssetData(
            version = if (version > 0) version else 2,
            regionId = regionId,
            regionHandle = regionHandle?.takeIf { it > 0L },
            gridX = gridCoords?.first,
            gridY = gridCoords?.second,
            localX = localX,
            localY = localY,
            localZ = localZ,
        )
    }

    /**
     * Extract a region name + local `(x, y, z)` hint from a landmark's description or name
     * (e.g. `"Ahern (128, 128, 30)"`, `"Welcome Plaza, Ahern (64, 96, 22)"`, or a SLurl).
     * Never invents grid coordinates — callers must resolve the region name against live map blocks.
     */
    fun parseLocationHint(name: String, description: String): LandmarkLocationHint? {
        for (candidate in listOf(description.trim(), name.trim())) {
            if (candidate.isEmpty()) continue
            SlurlParser.parse(candidate)?.takeIf {
                candidate.contains("secondlife://", ignoreCase = true) ||
                    candidate.contains("maps.secondlife.com", ignoreCase = true) ||
                    candidate.contains("/")
            }?.let { slurl ->
                return LandmarkLocationHint(
                    regionName = slurl.region,
                    localX = slurl.x.toFloat().coerceIn(0f, 255f),
                    localY = slurl.y.toFloat().coerceIn(0f, 255f),
                    localZ = slurl.z.toFloat().coerceAtLeast(0f),
                )
            }
            val match = PAREN_COORDS_REGEX.matchEntire(candidate)
            if (match != null) {
                val region = match.groupValues[1].trim()
                val x = match.groupValues[2].toFloatOrNull()
                val y = match.groupValues[3].toFloatOrNull()
                val z = match.groupValues[4].toFloatOrNull()
                if (region.isNotEmpty() && x != null && y != null && z != null) {
                    return LandmarkLocationHint(
                        regionName = region,
                        localX = x.coerceIn(0f, 255f),
                        localY = y.coerceIn(0f, 255f),
                        localZ = z.coerceAtLeast(0f),
                    )
                }
            }
        }
        return null
    }
}
