package app.linkpoint.core.tools

import app.linkpoint.core.login.LoginClient
import java.util.UUID
import kotlin.math.roundToInt
import app.linkpoint.core.inventory.NotecardParser as InventoryNotecardParser

/**
 * Parsed payload of a Second Life / OpenSim landmark asset (`AT_LANDMARK = 3`, `Landmark version 2`).
 */
data class ParsedLandmarkAsset(
    val regionId: UUID?,
    val localX: Int,
    val localY: Int,
    val localZ: Int,
    val regionHandle: Long,
) {
    val gridX: Int get() = ((regionHandle ushr 32) / 256L).toInt()
    val gridY: Int get() = ((regionHandle and 0xFFFFFFFFL) / 256L).toInt()
}

/**
 * A resident's favorite landmark resolved to a simulator region name and local coordinates,
 * suitable for caching and formatting as a login start URI (`uri:Region&x&y&z`).
 */
data class ResolvedFavoriteLandmark(
    val itemId: UUID,
    val assetId: UUID?,
    val name: String,
    val regionName: String,
    val x: Int,
    val y: Int,
    val z: Int,
) {
    /** Login `start` parameter format validated through [LoginClient.normalizeStart]. */
    fun toStartLocationUri(): String = LoginClient.normalizeStart("uri:$regionName&$x&$y&$z")

    fun coordinatesLabel(): String = "$regionName ($x, $y, $z)"
}

/**
 * Snapshot emitted by [app.linkpoint.core.ViewerSession.resolvedFavoriteLandmarks].
 * [loaded] is `true` only once the session's `Favorites` folder has been fetched from the grid
 * (preventing pre-load empty emissions from wiping an existing on-disk login cache).
 */
data class ResolvedFavoritesSnapshot(
    val loaded: Boolean = false,
    val items: List<ResolvedFavoriteLandmark> = emptyList(),
)

/**
 * Pure-Kotlin parser for Second Life / OpenSim `Landmark version 2` text assets.
 *
 * Example payload:
 * ```
 * Landmark version 2
 * region_id 12345678-1234-1234-1234-123456789abc
 * local_pos 128.5 128.25 30.0
 * region_handle 1099511628032000
 * ```
 */
object LandmarkParser {
    private val WHITESPACE = Regex("""\s+""")

    fun parse(raw: String): ParsedLandmarkAsset? {
        if (raw.isBlank()) return null
        var regionId: UUID? = null
        var localX: Int? = null
        var localY: Int? = null
        var localZ: Int? = null
        var regionHandle: Long? = null

        for (rawLine in raw.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val tokens = line.split(WHITESPACE)
            when (tokens[0].lowercase()) {
                "region_id" -> {
                    if (tokens.size >= 2) {
                        regionId = runCatching { UUID.fromString(tokens[1]) }.getOrNull()
                    }
                }

                "local_pos" -> {
                    if (tokens.size >= 4) {
                        val x = tokens[1].toFloatOrNull()
                        val y = tokens[2].toFloatOrNull()
                        val z = tokens[3].toFloatOrNull()
                        if (x != null && y != null && z != null && x.isFinite() && y.isFinite() && z.isFinite()) {
                            localX = x.roundToInt().coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY)
                            localY = y.roundToInt().coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY)
                            localZ = z.roundToInt().coerceIn(SlurlParser.MIN_Z, SlurlParser.MAX_Z)
                        }
                    }
                }

                "region_handle" -> {
                    if (tokens.size >= 2) {
                        regionHandle = tokens[1].toULongOrNull()?.toLong()
                    }
                }
            }
        }

        val handle = regionHandle ?: return null
        if (handle == 0L) return null
        val gridX = ((handle ushr 32) / 256L).toInt()
        val gridY = ((handle and 0xFFFFFFFFL) / 256L).toInt()
        if (gridX <= 0 && gridY <= 0) return null

        return ParsedLandmarkAsset(
            regionId = regionId,
            localX = localX ?: SlurlParser.DEFAULT_X,
            localY = localY ?: SlurlParser.DEFAULT_Y,
            localZ = localZ ?: SlurlParser.DEFAULT_Z,
            regionHandle = handle,
        )
    }
}

/**
 * Pure-Kotlin parser for Second Life Notecard assets (`AssetType = 7`).
 *
 * Official SL notecards use the `Linden text version 2` container framing
 * `LLEmbeddedItems version 1` and `Text length <N>` followed by `<N>` UTF-8 bytes
 * of body text. Also handles plain-text notecards from OpenSim grids gracefully.
 */
object NotecardParser {
    private val urlRegex = Regex("""(?:secondlife://[^\s<>"']+|hop://[^\s<>"']+|https?://maps\.secondlife\.com/secondlife/[^\s<>"']+)""", RegexOption.IGNORE_CASE)

    fun parseText(rawBytes: ByteArray): String = InventoryNotecardParser.extractBodyText(rawBytes)

    /** Extract distinct SLurl destinations embedded inside notecard body text. */
    fun extractSlurls(text: String): List<SlurlDestination> = urlRegex.findAll(text)
        .mapNotNull { SlurlParser.parseUrl(it.value.trimEnd('.', ',', ')', ']')) }
        .distinct()
        .toList()
}
