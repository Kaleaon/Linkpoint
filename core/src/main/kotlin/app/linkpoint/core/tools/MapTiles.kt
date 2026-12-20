package app.linkpoint.core.tools

import app.linkpoint.core.net.MapBlockInfo
import java.io.ByteArrayOutputStream
import java.net.URI
import java.util.zip.CRC32
import java.util.zip.Deflater
import kotlin.math.floor
import kotlin.math.roundToInt

/** Layout and labelling for the world map, following the official viewer's map floater. */
data class MapTile(val x: Int, val y: Int, val column: Int, val row: Int, val center: Boolean)

object MapTiles {
    /** The tiles of a (2r+1) square around a region, north at the top (row 0). */
    fun around(centerX: Int, centerY: Int, radius: Int): List<MapTile> {
        val tiles = ArrayList<MapTile>()
        for (row in 0..radius * 2) {
            for (col in 0..radius * 2) {
                tiles += MapTile(centerX + col - radius, centerY + radius - row, col, row, col == radius && row == radius)
            }
        }
        return tiles.filter { it.x >= 0 && it.y >= 0 }
    }

    /** SimAccess: 13 PG, 21 Mature, 42 Adult, 254 Down/Offline, 255 Nonexistent/Water. */
    fun ratingName(access: Int?): String = when (access) {
        13 -> "General"
        21 -> "Moderate"
        42 -> "Adult"
        254 -> "Offline"
        255 -> "Water"
        else -> "Unknown"
    }

    /** True when a [MapBlockInfo] represents an allocated, reachable online simulator. */
    fun isBlockOnline(block: MapBlockInfo?): Boolean = block != null && block.name.isNotBlank() && block.access != 254 && block.access != 255

    /**
     * Destination health verdict from held map-block data only.
     * UNKNOWN renders no badge: no held block, held data older
     * than [REGION_HEALTH_FRESHNESS_MS], or water/nonexistent
     * (access 255 / blank name) never fabricates a verdict.
     * Capacity is never held, so FULL is never claimed from map
     * data alone.
     */
    enum class RegionHealth { UNKNOWN, ONLINE, OFFLINE }

    const val REGION_HEALTH_FRESHNESS_MS: Long = 120_000L

    fun regionHealth(block: MapBlockInfo?, fetchedAtMs: Long, nowMs: Long): RegionHealth {
        if (block == null || fetchedAtMs <= 0L) return RegionHealth.UNKNOWN
        if (nowMs - fetchedAtMs > REGION_HEALTH_FRESHNESS_MS) return RegionHealth.UNKNOWN
        if (block.access == 254) return RegionHealth.OFFLINE
        return if (isBlockOnline(block)) RegionHealth.ONLINE else RegionHealth.UNKNOWN
    }

    /** True when [health] should render a destination badge. */
    fun showsDestinationBadge(health: RegionHealth): Boolean = health != RegionHealth.UNKNOWN

    /** Build a 64-bit Second Life / OpenSim region handle from grid coordinates ([gridX], [gridY]). */
    fun regionHandle(gridX: Int, gridY: Int): Long = ((gridX.toLong() * 256L) shl 32) or ((gridY.toLong() * 256L) and 0xFFFFFFFFL)

    /** Extract `(gridX, gridY)` region grid coordinates from a 64-bit region handle. */
    fun regionHandleToGrid(handle: Long): Pair<Int, Int> {
        val gx = ((handle ushr 32) / 256L).toInt().coerceAtLeast(0)
        val gy = ((handle and 0xFFFFFFFFL) / 256L).toInt().coerceAtLeast(0)
        return gx to gy
    }

    /** Convert global meters ([globalX], [globalY]) into a 64-bit region handle. */
    fun globalToRegionHandle(globalX: Double, globalY: Double): Long {
        val gx = floor(globalX / 256.0).toInt().coerceAtLeast(0)
        val gy = floor(globalY / 256.0).toInt().coerceAtLeast(0)
        return regionHandle(gx, gy)
    }

    /** Convert a global coordinate in meters to a local region coordinate in `1..254`. */
    fun globalToLocal(globalCoord: Double): Float = ((((globalCoord % 256.0) + 256.0) % 256.0).toFloat()).coerceIn(1f, 254f)

    /** Number of regions along each axis covered by a single tile at [zoomLevel] (`1..8`). */
    fun tileSpan(zoomLevel: Int): Int = 1 shl (zoomLevel.coerceIn(1, 8) - 1)

    /** Align region coordinates `(x, y)` to the lower-left tile boundary for [zoomLevel]. */
    fun alignedTileCoords(x: Int, y: Int, zoomLevel: Int): Pair<Int, Int> {
        val step = tileSpan(zoomLevel)
        return ((x.coerceAtLeast(0) / step) * step) to ((y.coerceAtLeast(0) / step) * step)
    }

    /** Choose an appropriate map tile zoom level (`1..8`) from rendered per-region pixel size. */
    fun zoomLevelForTileSize(regionTileSizePx: Float): Int = when {
        regionTileSizePx >= 48f -> 1
        regionTileSizePx >= 24f -> 2
        regionTileSizePx >= 12f -> 3
        regionTileSizePx >= 6f -> 4
        regionTileSizePx >= 3f -> 5
        regionTileSizePx >= 1.5f -> 6
        regionTileSizePx >= 0.75f -> 7
        else -> 8
    }

    /**
     * Decode standard Second Life / OpenSimulator `RegionFlags` bitmask into human-readable labels.
     * Unknown/unset bits are omitted; returns empty list when `flags == 0L`.
     */
    fun decodeRegionFlags(flags: Long): List<String> {
        if (flags == 0L) return emptyList()
        val out = ArrayList<String>()
        if ((flags and 0x00000001L) != 0L) out += "Damage"
        if ((flags and 0x00000002L) != 0L) out += "Allow Landmark"
        if ((flags and 0x00000004L) != 0L) out += "Allow Set Home"
        if ((flags and 0x00000010L) != 0L) out += "Fixed Sun"
        if ((flags and 0x00000040L) != 0L) out += "No Collisions"
        if ((flags and 0x00000080L) != 0L) out += "No Scripts"
        if ((flags and 0x00000100L) != 0L) out += "No Physics"
        if ((flags and 0x00008000L) != 0L) out += "Sandbox"
        if ((flags and 0x00010000L) != 0L) out += "No Fly"
        if ((flags and 0x00020000L) != 0L) out += "Direct TP"
        if ((flags and 0x00100000L) != 0L) out += "No Push"
        if ((flags and 0x02000000L) != 0L) out += "Voice"
        return out
    }

    /** Format a canonical SLurl (`secondlife://Region%20Name/x/y/z`) for copying or sharing. */
    fun formatSlurl(regionName: String, localX: Int, localY: Int, localZ: Int): String {
        val encoded = regionName.trim().ifEmpty { "Region" }.replace(" ", "%20")
        val cx = localX.coerceIn(0, 255)
        val cy = localY.coerceIn(0, 255)
        val cz = localZ.coerceAtLeast(0)
        return "secondlife://$encoded/$cx/$cy/$cz"
    }

    /**
     * Grid-aware map tile URL built from the `map-server-url` advertised at login.
     * Returns `null` whenever the connected grid advertises no HTTP map server (or an invalid URL),
     * ensuring non-Second Life grids never fall back to Second Life Agni imagery (`FAKE_DATA_POLICY`).
     */
    fun tileUrl(x: Int, y: Int, mapServerUrl: String?, zoomLevel: Int = 1): String? {
        if (x < 0 || y < 0) return null
        val base = sanitizeMapServerBase(mapServerUrl) ?: return null
        val z = zoomLevel.coerceIn(1, 8)
        val step = 1 shl (z - 1)
        val alignedX = (x / step) * step
        val alignedY = (y / step) * step
        return "$base/map-$z-$alignedX-$alignedY-objects.jpg"
    }

    private fun sanitizeMapServerBase(raw: String?): String? {
        val trimmed = raw?.trim()?.trimEnd('/') ?: return null
        if (trimmed.isEmpty()) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if ((scheme != "http" && scheme != "https") || uri.host.isNullOrBlank() || uri.userInfo != null) {
            return null
        }
        return trimmed
    }

    /**
     * Render a top-down procedural heightfield tile (ARGB_8888 pixels, north at row 0) from a
     * 256x256 terrain heightmap and [waterHeight]. Pure JVM — zero Android imports.
     */
    fun renderTerrainTileArgb(
        heights: FloatArray,
        waterHeight: Float = 20f,
        size: Int = 128,
        objectFootprints: List<Triple<Float, Float, Float>> = emptyList(),
    ): IntArray {
        require(size in 16..512) { "Tile size must be in 16..512" }
        val pixels = IntArray(size * size)
        val hasTerrain = heights.size >= 256 * 256
        for (py in 0 until size) {
            // Row 0 is North (region y = 255), bottom row is South (region y = 0).
            val ry = ((size - 1 - py) * 255f / (size - 1).coerceAtLeast(1)).roundToInt().coerceIn(0, 255)
            for (px in 0 until size) {
                val rx = (px * 255f / (size - 1).coerceAtLeast(1)).roundToInt().coerceIn(0, 255)
                val h = if (hasTerrain) heights[ry * 256 + rx] else waterHeight + 4f
                val hEast = if (hasTerrain) heights[ry * 256 + (rx + 1).coerceAtMost(255)] else h
                val hNorth = if (hasTerrain) heights[(ry + 1).coerceAtMost(255) * 256 + rx] else h
                val slope = ((hEast - h) * 0.6f + (hNorth - h) * 0.6f).coerceIn(-4f, 4f)
                val shade = (1f + slope * 0.08f).coerceIn(0.75f, 1.25f)

                val baseColor = when {
                    h < waterHeight - 2f -> 0xFF19354F.toInt()
                    h < waterHeight -> 0xFF214A6B.toInt()
                    h < waterHeight + 1.5f -> 0xFF8C8668.toInt()
                    h < waterHeight + 10f -> 0xFF3A5A46.toInt()
                    h < waterHeight + 25f -> 0xFF4B6451.toInt()
                    else -> 0xFF6B7375.toInt()
                }
                // Subtle elevation contour lines every 4 meters above water.
                val contour = if (h >= waterHeight && ((h - waterHeight) % 4f) < 0.25f) 0.92f else 1f
                // Subtle 32m grid hairlines on terrain for spatial orientation.
                val gridLine = if (rx % 32 == 0 || ry % 32 == 0) 0.94f else 1f
                val factor = shade * contour * gridLine
                val r = (((baseColor ushr 16) and 0xFF) * factor).roundToInt().coerceIn(0, 255)
                val g = (((baseColor ushr 8) and 0xFF) * factor).roundToInt().coerceIn(0, 255)
                val b = ((baseColor and 0xFF) * factor).roundToInt().coerceIn(0, 255)
                pixels[py * size + px] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        // Overlay known region landmarks / prim footprints (x, y, radiusMeters).
        for ((ox, oy, radius) in objectFootprints) {
            val cx = (ox / 256f * size).roundToInt()
            val cy = ((1f - oy / 256f) * size).roundToInt()
            val rPx = ((radius / 256f * size).roundToInt()).coerceAtLeast(2)
            for (dy in -rPx..rPx) {
                val py = cy + dy
                if (py !in 0 until size) continue
                for (dx in -rPx..rPx) {
                    val px = cx + dx
                    if (px !in 0 until size) continue
                    pixels[py * size + px] = 0xFF80E8B8.toInt()
                }
            }
        }
        return pixels
    }

    /** Encode an ARGB pixel buffer into a standard 24-bit RGB PNG byte array (pure JVM). */
    fun encodePng(width: Int, height: Int, argb: IntArray): ByteArray {
        require(width > 0 && height > 0 && argb.size == width * height)
        val raw = ByteArrayOutputStream(height * (1 + width * 3))
        for (y in 0 until height) {
            raw.write(0) // filter type 0 (None)
            val rowOff = y * width
            for (x in 0 until width) {
                val c = argb[rowOff + x]
                raw.write((c ushr 16) and 0xFF)
                raw.write((c ushr 8) and 0xFF)
                raw.write(c and 0xFF)
            }
        }
        val compressed = deflate(raw.toByteArray())
        val out = ByteArrayOutputStream(compressed.size + 64)
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        val ihdr = ByteArrayOutputStream(13).apply {
            writeBe32(this, width)
            writeBe32(this, height)
            write(8) // bit depth
            write(2) // color type: Truecolor RGB
            write(0) // compression
            write(0) // filter
            write(0) // interlace
        }.toByteArray()
        writePngChunk(out, "IHDR", ihdr)
        writePngChunk(out, "IDAT", compressed)
        writePngChunk(out, "IEND", ByteArray(0))
        return out.toByteArray()
    }

    private fun deflate(input: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.BEST_SPEED)
        deflater.setInput(input)
        deflater.finish()
        val out = ByteArrayOutputStream(input.size / 2 + 32)
        val buf = ByteArray(4096)
        while (!deflater.finished()) {
            val count = deflater.deflate(buf)
            if (count > 0) out.write(buf, 0, count)
        }
        deflater.end()
        return out.toByteArray()
    }

    private fun writePngChunk(out: ByteArrayOutputStream, type: String, data: ByteArray) {
        val typeBytes = type.toByteArray(Charsets.US_ASCII)
        writeBe32(out, data.size)
        out.write(typeBytes)
        out.write(data)
        val crc = CRC32()
        crc.update(typeBytes)
        crc.update(data)
        writeBe32(out, crc.value.toInt())
    }

    private fun writeBe32(out: ByteArrayOutputStream, v: Int) {
        out.write((v ushr 24) and 0xFF)
        out.write((v ushr 16) and 0xFF)
        out.write((v ushr 8) and 0xFF)
        out.write(v and 0xFF)
    }

    const val WATER_COLOR = 0xFF1B3A5C.toInt()
}
