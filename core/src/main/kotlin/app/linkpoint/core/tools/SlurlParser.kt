package app.linkpoint.core.tools

import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import java.io.ByteArrayOutputStream
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Parsed destination from a Second Life / OpenSim SLurl (`secondlife://`, `sl://`, `hop://`,
 * `https://maps.secondlife.com/secondlife/`), a `uri:Region&x&y&z` login start location, or a
 * `Region/x/y/z` / plain region string.
 */
data class SlurlDestination(
    val region: String,
    val x: Int = SlurlParser.DEFAULT_X,
    val y: Int = SlurlParser.DEFAULT_Y,
    val z: Int = SlurlParser.DEFAULT_Z,
    val gridHost: String? = null,
) {
    /** Login `start` parameter format validated through [LoginClient.normalizeStart]. */
    fun toStartLocationUri(): String = LoginClient.normalizeStart("uri:$region&$x&$y&$z")

    fun toDisplayLabel(): String = "$region ($x, $y, $z)"

    fun toCoordinatePath(): String = "$region/$x/$y/$z"
}

/** Supported verbs for `secondlife:///app/agent/<uuid>/<verb>` URIs. */
enum class ViewerAgentVerb {
    ABOUT,
    INSPECT,
    IM,
}

/** Supported verbs for `secondlife:///app/group/<uuid>/<verb>` URIs. */
enum class ViewerGroupVerb {
    ABOUT,
    INSPECT,
    CHAT,
}

/**
 * Unified parsed action for viewer URIs (`secondlife://`, `sl://`, `hop://`, web map SLURLs)
 * and external `http(s)://` web links, modeled after Official Viewer `llurldispatcher.cpp` and
 * Firestorm `llurlentry.cpp`.
 */
sealed class ViewerUriAction {
    data class Teleport(
        val destination: SlurlDestination,
    ) : ViewerUriAction()

    data class WorldMap(
        val destination: SlurlDestination,
    ) : ViewerUriAction()

    data class Agent(
        val agentId: UUID,
        val verb: ViewerAgentVerb,
        val gridHost: String? = null,
    ) : ViewerUriAction()

    data class Group(
        val groupId: UUID,
        val verb: ViewerGroupVerb,
        val gridHost: String? = null,
    ) : ViewerUriAction()

    data class Parcel(
        val parcelId: UUID,
        val gridHost: String? = null,
    ) : ViewerUriAction()

    data class Chat(
        val channel: Int,
        val message: String,
        val gridHost: String? = null,
    ) : ViewerUriAction()

    data class WebUrl(
        val url: String,
        val host: String,
    ) : ViewerUriAction()
}

/** A validated URI span detected inside a chat message or group notice. */
data class DetectedInlineLink(
    val start: Int,
    val end: Int,
    val rawUri: String,
    val action: ViewerUriAction,
)

/**
 * Pure-Kotlin SLurl and coordinate string parser modeled after Official Viewer `llslurl.cpp`.
 */
object SlurlParser {
    const val DEFAULT_X = 128
    const val DEFAULT_Y = 128
    const val DEFAULT_Z = 30
    const val MIN_XY = 0
    const val MAX_XY = 255
    const val MIN_Z = 0
    const val MAX_Z = 4095

    private val NULL_UUID = UUID(0L, 0L)
    private val REGION_NAME_REGEX = Regex("""[\w .'-]{1,64}""")
    private val HOST_AUTHORITY_REGEX = Regex("""(\[[0-9a-fA-F:]+\]|[A-Za-z0-9.-]+)(:\d{1,5})?""")
    private val STRICT_UUID_REGEX =
        Regex("""^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$""")
    private val INLINE_URI_CANDIDATE_REGEX =
        Regex("""(?i)\b(?:secondlife|sl|hop|https?)://[^\s<>"]+""")
    private val WEB_SLURL_HOSTS =
        setOf(
            "maps.secondlife.com",
            "slurl.com",
            "www.slurl.com",
        )

    /**
     * Parses any supported viewer URI (`secondlife://`, `sl://`, `hop://`, web map SLURLs) or
     * `http(s)://` web URL into a typed [ViewerUriAction].
     */
    fun parseAction(rawUrl: String): ViewerUriAction? {
        val url = rawUrl.trim()
        if (url.isEmpty() || url.any { it.isWhitespace() || it.isISOControl() }) return null

        return when {
            url.startsWith("secondlife://", ignoreCase = true) -> {
                parseViewerSchemeAction(url.substring("secondlife://".length))
            }

            url.startsWith("sl://", ignoreCase = true) -> {
                parseViewerSchemeAction(url.substring("sl://".length))
            }

            url.startsWith("hop://", ignoreCase = true) -> {
                parseHopSchemeAction(url.substring("hop://".length))
            }

            url.startsWith("https://", ignoreCase = true) -> {
                parseWebSchemeAction(url, url.substring("https://".length))
            }

            url.startsWith("http://", ignoreCase = true) -> {
                parseWebSchemeAction(url, url.substring("http://".length))
            }

            else -> {
                null
            }
        }
    }

    /**
     * Scans [text] for inline viewer URIs and `http(s)://` links, trimming trailing sentence
     * punctuation while preserving balanced parentheses inside URLs.
     */
    fun extractInlineLinks(text: String): List<DetectedInlineLink> {
        if (text.isEmpty() || !text.contains("://")) return emptyList()
        val results = mutableListOf<DetectedInlineLink>()
        for (match in INLINE_URI_CANDIDATE_REGEX.findAll(text)) {
            val start = match.range.first
            var end = match.range.last + 1
            var candidate = text.substring(start, end)
            candidate = trimTrailingPunctuation(candidate)
            end = start + candidate.length
            if (candidate.isEmpty()) continue
            val action = parseAction(candidate) ?: continue
            results +=
                DetectedInlineLink(
                    start = start,
                    end = end,
                    rawUri = candidate,
                    action = action,
                )
        }
        return results
    }

    /**
     * Strictly parses explicit SLurl link schemes (`secondlife://`, `sl://`, `hop://`,
     * `http(s)://maps.secondlife.com/secondlife/`, `http(s)://(www.)slurl.com/secondlife/`).
     * Rejects plain region names so external `ACTION_VIEW` intents and WebView link interceptors
     * only trigger on genuine SLurl links.
     */
    fun parseUrl(rawUrl: String): SlurlDestination? =
        when (val action = parseAction(rawUrl)) {
            is ViewerUriAction.Teleport -> action.destination
            is ViewerUriAction.WorldMap -> action.destination
            else -> null
        }

    /**
     * Parses any SLurl link supported by [parseUrl], `uri:Region&x&y&z` login start URIs,
     * `Region/x/y/z` coordinate strings, and plain region names.
     */
    fun parse(rawInput: String): SlurlDestination? {
        val input = rawInput.trim()
        if (input.isEmpty()) return null

        parseUrl(input)?.let { return it }

        if (input.startsWith("uri:", ignoreCase = true)) {
            return parseStartUri(input.substring(4))
        }

        // Reject any other URI schemes (e.g. https://example.com, javascript:, mailto:)
        // rather than misinterpreting them as region names.
        if (input.contains(':')) return null

        val clean = stripQueryAndFragment(input).trim().trim('/')
        if (clean.isEmpty()) return null
        return parseRegionSegments(clean.split('/'), gridHost = null)
    }

    /** Maps a known SLurl/hop grid authority to a built-in [app.linkpoint.core.login.Grid] key, if recognized. */
    fun matchKnownGridKey(gridHost: String?): String? {
        val host = normalizeAuthorityHost(gridHost) ?: return null
        return when {
            host == "osgrid.org" || host.endsWith(".osgrid.org") -> "osgrid"
            host == "kitely.com" || host.endsWith(".kitely.com") -> "kitely"
            host.contains("aditi.lindenlab.com") -> "aditi"
            host.contains("agni.lindenlab.com") || host.endsWith(".secondlife.com") -> "agni"
            else -> null
        }
    }

    /**
     * Resolves a SLurl/hop grid authority against built-in grids first, then against saved
     * [customGrids] by comparing normalized login URL hosts.
     */
    fun resolveGridKey(
        gridHost: String?,
        customGrids: Iterable<Grid> = emptyList(),
    ): String? {
        val targetHost = normalizeAuthorityHost(gridHost) ?: return null
        matchKnownGridKey(targetHost)?.let { return it }

        // Exact normalized host match against custom grid loginUrl or gridInfoUrl first.
        for (grid in customGrids) {
            val loginHost = extractUrlHost(grid.loginUrl)
            val infoHost = extractUrlHost(grid.gridInfoUrl)
            if (targetHost == loginHost || targetHost == infoHost) {
                return grid.key
            }
        }

        // Secondary match for OpenSim grids where login URL uses `login.<domain>` while hop uses `<domain>` or `grid.<domain>`.
        for (grid in customGrids) {
            val loginHost = extractUrlHost(grid.loginUrl) ?: continue
            val loginBase = stripCommonGridSubdomain(loginHost)
            val targetBase = stripCommonGridSubdomain(targetHost)
            if (loginBase != null && loginBase == targetBase) {
                return grid.key
            }
        }
        return null
    }

    private fun parseViewerSchemeAction(body: String): ViewerUriAction? {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return null

        // Handle secondlife:///app/... and secondlife://app/...
        val normalizedApp = trimmed.trimStart('/')
        if (normalizedApp.startsWith("app/", ignoreCase = true)) {
            return parseAppSubpath(normalizedApp.substring("app/".length), gridHost = null)
        }

        val clean = stripQueryAndFragment(normalizedApp).trimEnd('/')
        if (clean.isEmpty()) return null
        val segments = clean.split('/')

        // Support grid-qualified viewer SLurls like secondlife://util.aditi.lindenlab.com/secondlife/Region/x/y/z
        if (segments.size >= 3 &&
            segments[1].equals("secondlife", ignoreCase = true) &&
            HOST_AUTHORITY_REGEX.matches(segments[0]) &&
            segments[0].contains('.')
        ) {
            val dest = parseRegionSegments(segments.drop(2), gridHost = segments[0]) ?: return null
            return ViewerUriAction.Teleport(dest)
        }

        val dest = parseRegionSegments(segments, gridHost = null) ?: return null
        return ViewerUriAction.Teleport(dest)
    }

    private fun parseHopSchemeAction(body: String): ViewerUriAction? {
        val slash = body.indexOf('/')
        if (slash <= 0 || slash + 1 >= body.length) return null
        val host = body.substring(0, slash).trim()
        if (!HOST_AUTHORITY_REGEX.matches(host)) return null

        val remainder = body.substring(slash + 1).trimStart('/')
        if (remainder.isEmpty()) return null

        if (remainder.startsWith("app/", ignoreCase = true)) {
            return parseAppSubpath(remainder.substring("app/".length), gridHost = host)
        }

        val clean = stripQueryAndFragment(remainder).trim('/')
        if (clean.isEmpty()) return null
        val dest = parseRegionSegments(clean.split('/'), gridHost = host) ?: return null
        return ViewerUriAction.Teleport(dest)
    }

    private fun parseAppSubpath(
        afterAppRaw: String,
        gridHost: String?,
    ): ViewerUriAction? {
        val afterApp = afterAppRaw.trimStart('/')
        if (afterApp.isEmpty()) return null

        return when {
            afterApp.startsWith("teleport/", ignoreCase = true) -> {
                val clean = stripQueryAndFragment(afterApp.substring("teleport/".length)).trim('/')
                if (clean.isEmpty()) return null
                parseRegionSegments(clean.split('/'), gridHost = gridHost)?.let { ViewerUriAction.Teleport(it) }
            }

            afterApp.startsWith("worldmap/", ignoreCase = true) -> {
                val clean = stripQueryAndFragment(afterApp.substring("worldmap/".length)).trim('/')
                if (clean.isEmpty()) return null
                parseRegionSegments(clean.split('/'), gridHost = gridHost)?.let { ViewerUriAction.WorldMap(it) }
            }

            afterApp.startsWith("agent/", ignoreCase = true) -> {
                val clean = stripQueryAndFragment(afterApp.substring("agent/".length)).trim('/')
                val parts = clean.split('/')
                if (parts.size != 2) return null
                val uuid = parseStrictUuid(parts[0]) ?: return null
                val verb =
                    when (parts[1].lowercase()) {
                        "about" -> ViewerAgentVerb.ABOUT
                        "inspect" -> ViewerAgentVerb.INSPECT
                        "im" -> ViewerAgentVerb.IM
                        else -> return null
                    }
                ViewerUriAction.Agent(agentId = uuid, verb = verb, gridHost = gridHost)
            }

            afterApp.startsWith("group/", ignoreCase = true) -> {
                val clean = stripQueryAndFragment(afterApp.substring("group/".length)).trim('/')
                val parts = clean.split('/')
                if (parts.size != 2) return null
                val uuid = parseStrictUuid(parts[0]) ?: return null
                val verb =
                    when (parts[1].lowercase()) {
                        "about" -> ViewerGroupVerb.ABOUT
                        "inspect" -> ViewerGroupVerb.INSPECT
                        "chat" -> ViewerGroupVerb.CHAT
                        else -> return null
                    }
                ViewerUriAction.Group(groupId = uuid, verb = verb, gridHost = gridHost)
            }

            afterApp.startsWith("parcel/", ignoreCase = true) -> {
                val clean = stripQueryAndFragment(afterApp.substring("parcel/".length)).trim('/')
                val parts = clean.split('/')
                if (parts.size != 2 || !parts[1].equals("about", ignoreCase = true)) return null
                val uuid = parseStrictUuid(parts[0]) ?: return null
                ViewerUriAction.Parcel(parcelId = uuid, gridHost = gridHost)
            }

            afterApp.startsWith("chat/", ignoreCase = true) -> {
                val remainder = afterApp.substring("chat/".length)
                val slash = remainder.indexOf('/')
                if (slash <= 0 || slash + 1 >= remainder.length) return null
                val channel = remainder.substring(0, slash).trim().toIntOrNull() ?: return null
                val rawMessage = stripQueryAndFragment(remainder.substring(slash + 1))
                val decoded = decodePercentUtf8(rawMessage)?.trim() ?: return null
                if (decoded.isEmpty()) return null
                ViewerUriAction.Chat(channel = channel, message = decoded, gridHost = gridHost)
            }

            else -> {
                null
            }
        }
    }

    private fun parseWebSchemeAction(
        fullUrl: String,
        body: String,
    ): ViewerUriAction? {
        // Prefer web map SLURL teleport interpretation for known SLURL map hosts.
        parseWebMapScheme(stripQueryAndFragment(body))?.let { return ViewerUriAction.Teleport(it) }

        val parsed = runCatching { URI(fullUrl) }.getOrNull() ?: return null
        val scheme = parsed.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        val host =
            parsed.host
                ?.trim()
                ?.lowercase()
                ?.takeIf { it.isNotEmpty() } ?: return null
        if (!HOST_AUTHORITY_REGEX.matches(host)) return null
        return ViewerUriAction.WebUrl(url = fullUrl, host = host)
    }

    private fun parseWebMapScheme(body: String): SlurlDestination? {
        val slash = body.indexOf('/')
        if (slash <= 0 || slash + 1 >= body.length) return null
        val host = body.substring(0, slash).substringBefore(':').lowercase()
        if (host !in WEB_SLURL_HOSTS) return null

        val path = body.substring(slash + 1).trim('/')
        val prefix = "secondlife/"
        if (!path.startsWith(prefix, ignoreCase = true)) return null
        val remainder = path.substring(prefix.length).trim('/')
        if (remainder.isEmpty()) return null
        return parseRegionSegments(remainder.split('/'), gridHost = null)
    }

    private fun parseStartUri(body: String): SlurlDestination? {
        val trimmed = stripQueryAndFragment(body).trim()
        if (trimmed.isEmpty()) return null
        val parts = trimmed.split('&')
        if (parts.size != 1 && parts.size != 4) return null
        return parseRegionSegments(parts, gridHost = null)
    }

    private fun parseRegionSegments(
        segments: List<String>,
        gridHost: String?,
    ): SlurlDestination? {
        if (segments.isEmpty() || segments.size > 4) return null
        if (segments.any { it.isEmpty() }) return null

        val decodedRegion = decodePercentUtf8(segments[0])?.trim() ?: return null
        if (!REGION_NAME_REGEX.matches(decodedRegion)) return null

        val x =
            if (segments.size >= 2) {
                parseCoordinate(segments[1])?.coerceIn(MIN_XY, MAX_XY) ?: return null
            } else {
                DEFAULT_X
            }
        val y =
            if (segments.size >= 3) {
                parseCoordinate(segments[2])?.coerceIn(MIN_XY, MAX_XY) ?: return null
            } else {
                DEFAULT_Y
            }
        val z =
            if (segments.size >= 4) {
                parseCoordinate(segments[3])?.coerceIn(MIN_Z, MAX_Z) ?: return null
            } else {
                DEFAULT_Z
            }

        return SlurlDestination(
            region = decodedRegion,
            x = x,
            y = y,
            z = z,
            gridHost = gridHost,
        )
    }

    private fun parseStrictUuid(token: String): UUID? {
        val clean = token.trim()
        if (!STRICT_UUID_REGEX.matches(clean)) return null
        val uuid = runCatching { UUID.fromString(clean) }.getOrNull() ?: return null
        return uuid.takeUnless { it == NULL_UUID }
    }

    private fun normalizeAuthorityHost(rawHost: String?): String? {
        val trimmed = rawHost?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        return if (trimmed.startsWith('[')) {
            val endBracket = trimmed.indexOf(']')
            if (endBracket > 1) trimmed.substring(1, endBracket) else null
        } else {
            trimmed.substringBefore(':').takeIf { it.isNotEmpty() }
        }
    }

    private fun extractUrlHost(url: String): String? {
        val clean = url.trim()
        if (clean.isEmpty()) return null
        val host = runCatching { URI(clean).host }.getOrNull() ?: return null
        return normalizeAuthorityHost(host)
    }

    private fun stripCommonGridSubdomain(host: String): String? {
        val stripped =
            when {
                host.startsWith("login.") -> host.removePrefix("login.")
                host.startsWith("grid.") -> host.removePrefix("grid.")
                else -> host
            }
        // Require at least a domain + TLD so we never collapse single-label hosts.
        return stripped.takeIf { it.contains('.') }
    }

    private fun trimTrailingPunctuation(raw: String): String {
        var value = raw
        while (value.isNotEmpty()) {
            val last = value.last()
            val shouldTrim =
                when (last) {
                    '.', ',', ';', ':', '!', '?', '\'', '"', '`' -> true
                    ')' -> value.count { it == ')' } > value.count { it == '(' }
                    ']' -> value.count { it == ']' } > value.count { it == '[' }
                    '}' -> value.count { it == '}' } > value.count { it == '{' }
                    else -> false
                }
            if (!shouldTrim) break
            value = value.dropLast(1)
        }
        return value
    }

    private fun parseCoordinate(token: String): Int? {
        val s = token.trim()
        if (s.isEmpty()) return null
        s.toIntOrNull()?.let { return it }
        val dbl = s.toDoubleOrNull() ?: return null
        if (!dbl.isFinite()) return null
        return dbl.roundToInt()
    }

    private fun stripQueryAndFragment(value: String): String = value.substringBefore('?').substringBefore('#')

    private fun decodePercentUtf8(value: String): String? {
        if (!value.contains('%')) return value
        val out = ByteArrayOutputStream(value.length)
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            if (ch == '%') {
                if (i + 2 >= value.length) return null
                val hi = Character.digit(value[i + 1], 16)
                val lo = Character.digit(value[i + 2], 16)
                if (hi < 0 || lo < 0) return null
                out.write((hi shl 4) or lo)
                i += 3
            } else {
                val bytes = ch.toString().toByteArray(Charsets.UTF_8)
                out.write(bytes, 0, bytes.size)
                i += 1
            }
        }
        val decoder =
            Charsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
        return runCatching { decoder.decode(ByteBuffer.wrap(out.toByteArray())).toString() }.getOrNull()
    }
}
