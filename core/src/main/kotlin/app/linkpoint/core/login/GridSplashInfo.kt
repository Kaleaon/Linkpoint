package app.linkpoint.core.login

import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http

/** Re-exported from [app.linkpoint.core.tools.SlurlDestination] for backwards compatibility. */
typealias SlurlDestination = app.linkpoint.core.tools.SlurlDestination

/** Re-exported from [app.linkpoint.core.tools.SlurlParser] for backwards compatibility. */
typealias SlurlParser = app.linkpoint.core.tools.SlurlParser

/** Live metadata fetched from a grid's OpenSim `get_grid_info` XML or Second Life Status API. */
data class GridLiveInfo(
    val gridName: String,
    val statusIndicator: String = "",
    val statusDescription: String = "",
    val welcomeUrl: String = "",
    val economyUrl: String = "",
    val helpUrl: String = "",
    val registerUrl: String = "",
    val passwordUrl: String = "",
    val activeIncidents: List<String> = emptyList(),
    val error: String? = null,
)

/**
 * Fetches live grid status and OpenSim `get_grid_info` metadata over HTTP without inventing fake values.
 */
object GridInfoClient {
    private const val MAX_GRID_METADATA_BYTES: Int = 1 * 1024 * 1024

    suspend fun fetchLiveInfo(http: Http, grid: Grid): GridLiveInfo {
        if (grid.gridInfoUrl.isNotBlank()) {
            return runCatching {
                val validatedUrl = EndpointPolicy.requireHttpsOrLoopback(grid.gridInfoUrl).toASCIIString()
                val r = http.get(
                    validatedUrl,
                    mapOf("Accept" to "application/xml, text/xml"),
                    12_000,
                    maxResponseBytes = MAX_GRID_METADATA_BYTES,
                )
                if (!r.ok) {
                    GridLiveInfo(gridName = grid.label, error = "Grid info returned HTTP ${r.status}")
                } else {
                    parseOpenSimGridInfo(r.text, grid.label)
                }
            }.getOrElse { e ->
                GridLiveInfo(gridName = grid.label, error = e.message ?: "Unable to reach grid info")
            }
        }
        if (grid.statusApiUrl.isNotBlank()) {
            return runCatching {
                val validatedUrl = EndpointPolicy.requireHttpsOrLoopback(grid.statusApiUrl).toASCIIString()
                val r = http.get(
                    validatedUrl,
                    mapOf("Accept" to "application/json"),
                    12_000,
                    maxResponseBytes = MAX_GRID_METADATA_BYTES,
                )
                if (!r.ok) {
                    GridLiveInfo(gridName = grid.label, error = "Grid status returned HTTP ${r.status}")
                } else {
                    parseStatusPageSummary(r.text, grid.label)
                }
            }.getOrElse { e ->
                GridLiveInfo(gridName = grid.label, error = e.message ?: "Unable to reach grid status")
            }
        }
        return GridLiveInfo(gridName = grid.label, statusDescription = "Custom / local development grid")
    }

    /** Parse standard OpenSim `get_grid_info` XML response. */
    fun parseOpenSimGridInfo(xml: String, fallbackName: String): GridLiveInfo {
        fun tag(name: String): String {
            val regex = Regex("<$name[^>]*>(.*?)</$name>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            return regex.find(xml)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        }
        val gridName = tag("gridname").ifBlank { tag("gridnick").ifBlank { fallbackName } }
        return GridLiveInfo(
            gridName = gridName,
            statusIndicator = "online",
            statusDescription = "OpenSim Grid Info reachable",
            welcomeUrl = LoginClient.sanitizeOptionalHttpUrl(tag("welcome")),
            economyUrl = LoginClient.sanitizeOptionalHttpUrl(tag("economy")),
            helpUrl = LoginClient.sanitizeOptionalHttpUrl(tag("help")),
            registerUrl = LoginClient.sanitizeOptionalHttpUrl(tag("register")),
            passwordUrl = LoginClient.sanitizeOptionalHttpUrl(tag("password")),
        )
    }

    /** Parse Statuspage v2 `/api/v2/summary.json` (used by Second Life Grid Status). */
    fun parseStatusPageSummary(json: String, fallbackName: String): GridLiveInfo {
        val statusBlock = Regex("\"status\"\\s*:\\s*\\{([^}]*)\\}").find(json)?.groupValues?.getOrNull(1).orEmpty()
        val indicator = Regex("\"indicator\"\\s*:\\s*\"([^\"]*)\"").find(statusBlock)?.groupValues?.getOrNull(1).orEmpty()
        val description = Regex("\"description\"\\s*:\\s*\"([^\"]*)\"").find(statusBlock)?.groupValues?.getOrNull(1).orEmpty()
        val incidentsSection = Regex("\"incidents\"\\s*:\\s*\\[(.*?)\\](,\\s*\"scheduled_maintenances\"|\\s*\\})", RegexOption.DOT_MATCHES_ALL)
            .find(json)?.groupValues?.getOrNull(1).orEmpty()
        val incidents = Regex("\"name\"\\s*:\\s*\"([^\"]+)\"")
            .findAll(incidentsSection)
            .map { it.groupValues[1] }
            .distinct()
            .take(5)
            .toList()
        return GridLiveInfo(
            gridName = fallbackName,
            statusIndicator = indicator.ifBlank { "unknown" },
            statusDescription = description.ifBlank { "Status received" },
            activeIncidents = incidents,
        )
    }
}
