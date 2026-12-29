package app.linkpoint.core.model

import java.util.Locale

/**
 * Active simulator region restart countdown state maintained by [app.linkpoint.core.ViewerSession].
 *
 * Pure JVM model (no Android imports): [restartAtMs] is computed from `ViewerSession`'s injected
 * clock so countdowns remain deterministic and testable.
 */
data class RegionRestartState(
    val regionName: String,
    val restartAtMs: Long?,
    val rawMessage: String,
    val notificationId: String,
    val updatedAtMs: Long,
) {
    /**
     * Remaining seconds until [restartAtMs] at [nowMs], clamped to `0L` and rounded up to whole
     * seconds so 1-second UI ticks never skip a second due to minor timer jitter. Returns `null`
     * when the simulator did not include a parseable duration.
     */
    fun remainingSeconds(nowMs: Long): Long? {
        val targetMs = restartAtMs ?: return null
        val diffMs = (targetMs - nowMs).coerceAtLeast(0L)
        return if (diffMs == 0L) 0L else (diffMs + 999L) / 1000L
    }
}

/** Classification of a simulator `AlertMessage` with respect to region restarts. */
sealed class RegionRestartAlertResult {
    data object None : RegionRestartAlertResult()

    data class Restarting(
        val regionName: String,
        val remainingSeconds: Long?,
    ) : RegionRestartAlertResult()

    data class Cancelled(
        val regionName: String,
    ) : RegionRestartAlertResult()
}

/**
 * Pure-JVM parser for Second Life / OpenSimulator region restart and restart-cancellation alerts.
 *
 * Prefers structured `AlertInfo` key-value parameters (`extraParams`) from UDP `AlertMessage` or
 * EventQueue `AlertMessage`, and falls back to plain-text duration and region-name extraction when
 * structured parameters are absent.
 */
object RegionRestartAlertParser {
    private val RESTART_PATTERNS = listOf(
        "region restart",
        "region is restarting",
        "region will restart",
        "region restarts in",
        "simulator is restarting",
        "simulator will restart",
        "will restart in",
        "restarting in",
        "restarts in",
        "restart for maintenance",
        "shutting down",
        "shut down in",
        "going down for",
        "rolling restart",
    )

    private val CANCEL_PATTERNS = listOf(
        "restart has been cancel",
        "restart was cancel",
        "restart is cancel",
        "restart cancel",
        "cancelled the restart",
        "canceled the restart",
        "shutdown has been cancel",
        "shutdown was cancel",
        "shutdown cancel",
        "will not restart",
        "restart aborted",
    )

    private val CANCEL_PARAM_TOKENS = setOf(
        "regionrestartcancelled",
        "regionrestartcanceled",
        "restartcancelled",
        "restartcanceled",
        "regionrestartabort",
        "regionrestartaborted",
    )

    private val RESTART_PARAM_TOKENS = setOf(
        "regionrestart",
        "regionrestarting",
        "simulatorrestart",
    )

    private val SECONDS_PARAM_KEYS = setOf(
        "seconds",
        "time",
        "remaining",
        "restart_seconds",
        "countdown",
        "sec",
    )

    private val MINUTES_PARAM_KEYS = setOf(
        "minutes",
        "mins",
        "min",
    )

    private val REGION_NAME_PARAM_KEYS = setOf(
        "name",
        "region",
        "region_name",
        "regionname",
        "sim",
        "sim_name",
        "simname",
    )

    private val GENERIC_PREFIXES = setOf(
        "this region",
        "the region",
        "region",
        "this simulator",
        "the simulator",
        "simulator",
        "this sim",
        "the sim",
        "sim",
        "alert",
        "notice",
        "warning",
    )

    private val HMS_REGEX = Regex("""\b(\d{1,2}):([0-5]\d):([0-5]\d)\b""")
    private val MS_REGEX = Regex("""\b(\d{1,3}):([0-5]\d)\b""")
    private val HOURS_REGEX = Regex("""\b(\d+)\s*(?:hours?|hrs?|h)\b""", RegexOption.IGNORE_CASE)
    private val MINUTES_REGEX = Regex("""\b(\d+)\s*(?:minutes?|mins?|m)\b""", RegexOption.IGNORE_CASE)
    private val SECONDS_REGEX = Regex("""\b(\d+)\s*(?:seconds?|secs?|s)\b""", RegexOption.IGNORE_CASE)
    private val REGION_PREFIX_REGEX = Regex(
        """^\s*([A-Za-z0-9][A-Za-z0-9 .,'_-]{1,48}?)\s+(?:will restart|is restarting|restarts in|is shutting down)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** Returns true if [title] + [body] represents a restart cancellation alert. */
    fun isCancellationMessage(title: String = "", body: String): Boolean {
        val combined = "${title.lowercase(Locale.ROOT)} ${body.lowercase(Locale.ROOT)}".trim()
        return CANCEL_PATTERNS.any { combined.contains(it) }
    }

    /** Returns true if [title] + [body] represents an active region restart alert (excluding cancellations). */
    fun isRestartMessage(title: String = "", body: String): Boolean {
        if (isCancellationMessage(title, body)) return false
        val combined = "${title.lowercase(Locale.ROOT)} ${body.lowercase(Locale.ROOT)}".trim()
        if (combined == "regionrestart") return true
        return RESTART_PATTERNS.any { combined.contains(it) }
    }

    /**
     * Parses a simulator `AlertMessage` (with optional `AlertInfo` [extraParams]) into a
     * [RegionRestartAlertResult].
     */
    fun parse(
        message: String,
        extraParams: List<Pair<String, String>> = emptyList(),
        currentRegionName: String? = null,
    ): RegionRestartAlertResult {
        val cleanMessage = message.trim()
        val normalizedParams = extraParams
            .map { (k, v) -> k.trim().trimEnd('\u0000') to v.trim().trimEnd('\u0000') }
            .filter { (k, v) -> k.isNotEmpty() || v.isNotEmpty() }

        val regionName = extractRegionName(cleanMessage, normalizedParams, currentRegionName)

        if (isCancellationParams(normalizedParams) || isCancellationMessage(body = cleanMessage)) {
            return RegionRestartAlertResult.Cancelled(regionName = regionName)
        }

        val structuredSeconds = extractStructuredSeconds(normalizedParams)
        val hasRestartParam = isRestartParams(normalizedParams)
        val isRestartText = isRestartMessage(body = cleanMessage)

        if (!hasRestartParam && !isRestartText) {
            return RegionRestartAlertResult.None
        }

        val remainingSeconds = structuredSeconds ?: extractTextSeconds(cleanMessage)
        return RegionRestartAlertResult.Restarting(
            regionName = regionName,
            remainingSeconds = remainingSeconds,
        )
    }

    /**
     * Extracts `AlertInfo` key-value pairs from an EventQueue `AlertMessage` LLSD body.
     * Supports standard SL LLSD `AlertInfo` lists of `{Message, ExtraParams}` maps as well as
     * flat key-value maps.
     */
    fun extractAlertExtraParams(body: Map<String, Any?>): List<Pair<String, String>> {
        val result = ArrayList<Pair<String, String>>()

        fun valueToString(raw: Any?): String = when (raw) {
            null -> ""
            is ByteArray -> raw.toString(Charsets.UTF_8).trimEnd('\u0000').trim()
            else -> raw.toString().trimEnd('\u0000').trim()
        }

        fun ingestMap(map: Map<*, *>) {
            val msgKey = map["Message"] ?: map["Key"]
            val hasExtra = map.containsKey("ExtraParams") || map.containsKey("Value")
            if (msgKey != null && hasExtra) {
                val k = valueToString(msgKey)
                val v = valueToString(map["ExtraParams"] ?: map["Value"])
                if (k.isNotEmpty() || v.isNotEmpty()) {
                    result += k to v
                }
                return
            }
            for ((rawK, rawV) in map) {
                val k = valueToString(rawK)
                val v = valueToString(rawV)
                if (k.isNotEmpty()) {
                    result += k to v
                }
            }
        }

        when (val alertInfo = body["AlertInfo"]) {
            is List<*> -> {
                for (entry in alertInfo) {
                    if (entry is Map<*, *>) {
                        ingestMap(entry)
                    }
                }
            }

            is Map<*, *> -> ingestMap(alertInfo)
        }

        val topExtra = body["ExtraParams"]
        if (topExtra is Map<*, *>) {
            ingestMap(topExtra)
        }

        return result
    }

    /** Formats [remainingSeconds] as `MM:SS` (or `H:MM:SS` when >= 1 hour). */
    fun formatCountdown(remainingSeconds: Long): String {
        val clamped = remainingSeconds.coerceAtLeast(0L)
        val hours = clamped / 3600L
        val minutes = (clamped % 3600L) / 60L
        val seconds = clamped % 60L
        return if (hours > 0L) {
            String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.ROOT, "%02d:%02d", minutes, seconds)
        }
    }

    private fun isCancellationParams(params: List<Pair<String, String>>): Boolean = params.any { (k, v) ->
        val lk = k.lowercase(Locale.ROOT)
        val lv = v.lowercase(Locale.ROOT)
        lk in CANCEL_PARAM_TOKENS ||
            lv in CANCEL_PARAM_TOKENS ||
            (lk == "message" && CANCEL_PATTERNS.any { lv.contains(it) })
    }

    private fun isRestartParams(params: List<Pair<String, String>>): Boolean = params.any { (k, v) ->
        val lk = k.lowercase(Locale.ROOT)
        val lv = v.lowercase(Locale.ROOT)
        lk in RESTART_PARAM_TOKENS || lv in RESTART_PARAM_TOKENS
    }

    private fun extractStructuredSeconds(params: List<Pair<String, String>>): Long? {
        for ((k, v) in params) {
            val lk = k.lowercase(Locale.ROOT)
            if (lk in SECONDS_PARAM_KEYS) {
                parseNonNegativeLong(v)?.let { return it }
            }
            if (lk in MINUTES_PARAM_KEYS) {
                parseNonNegativeLong(v)?.let { return it * 60L }
            }
            if (lk in RESTART_PARAM_TOKENS) {
                parseNonNegativeLong(v)?.let { return it }
            }
        }
        return null
    }

    private fun parseNonNegativeLong(raw: String): Long? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        trimmed.toLongOrNull()?.let { return it.coerceAtLeast(0L) }
        trimmed.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }?.let { return it.toLong() }
        return null
    }

    internal fun extractTextSeconds(message: String): Long? {
        if (message.isBlank()) return null

        HMS_REGEX.find(message)?.let { match ->
            val h = match.groupValues[1].toLongOrNull() ?: return@let
            val m = match.groupValues[2].toLongOrNull() ?: return@let
            val s = match.groupValues[3].toLongOrNull() ?: return@let
            return h * 3600L + m * 60L + s
        }

        MS_REGEX.find(message)?.let { match ->
            val m = match.groupValues[1].toLongOrNull() ?: return@let
            val s = match.groupValues[2].toLongOrNull() ?: return@let
            return m * 60L + s
        }

        val hours = HOURS_REGEX.find(message)?.groupValues?.get(1)?.toLongOrNull()
        val minutes = MINUTES_REGEX.find(message)?.groupValues?.get(1)?.toLongOrNull()
        val seconds = SECONDS_REGEX.find(message)?.groupValues?.get(1)?.toLongOrNull()

        if (hours == null && minutes == null && seconds == null) return null
        return (hours ?: 0L) * 3600L + (minutes ?: 0L) * 60L + (seconds ?: 0L)
    }

    private fun extractRegionName(
        message: String,
        params: List<Pair<String, String>>,
        currentRegionName: String?,
    ): String {
        for ((k, v) in params) {
            if (k.lowercase(Locale.ROOT) in REGION_NAME_PARAM_KEYS && v.isNotBlank()) {
                return v
            }
        }
        val fromSession = currentRegionName?.trim().orEmpty()
        if (fromSession.isNotEmpty()) return fromSession

        REGION_PREFIX_REGEX.find(message)?.groupValues?.get(1)?.trim()?.let { candidate ->
            if (candidate.isNotEmpty() && candidate.lowercase(Locale.ROOT) !in GENERIC_PREFIXES) {
                return candidate
            }
        }
        return ""
    }
}
