package app.linkpoint.core.tools

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/** Transport mode for an MCP client pairing payload. */
enum class McpTransport(
    val wireValue: String,
) {
    STREAMABLE_HTTP("streamable-http"),
    WEBSOCKET_RELAY("websocket-relay"),
    ;

    companion object {
        fun fromWireValue(raw: String?): McpTransport? = entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) }
    }
}

/**
 * Typed payload encoded into or decoded from a Linkpoint QR code.
 *
 * Pure-JVM model shared between `:core` unit tests and `:app` UI sheets/scanners.
 */
sealed interface PairingPayload {
    /** Whether displaying this payload exposes secrets and requires `FLAG_SECURE`. */
    val containsSecrets: Boolean

    /** A validated Second Life / OpenSim SLurl (`secondlife://`, `sl://`, `hop://`, or map SLurl). */
    data class Slurl(
        val rawUrl: String,
        val action: ViewerUriAction,
        val destination: SlurlDestination? = null,
    ) : PairingPayload {
        override val containsSecrets: Boolean = false
    }

    /**
     * A LAN Local Region pairing invite (`linkpoint://pair/local-region?...`).
     *
     * Always validated against RFC 1918 private LAN IPv4 ranges; loopback (`127.0.0.1`) and
     * public hosts are rejected.
     */
    data class LocalRegion(
        val loginUrl: String,
        val inviteCode: String,
        val label: String? = null,
    ) : PairingPayload {
        override val containsSecrets: Boolean = true
    }

    /**
     * An MCP client pairing configuration (`linkpoint://pair/mcp?...`).
     *
     * Defaults to endpoint URL and optional TLS SHA-256 fingerprint only; bearer and relay
     * tokens are omitted unless the user explicitly opts in.
     */
    data class McpClient(
        val endpointUrl: String,
        val transport: McpTransport = McpTransport.STREAMABLE_HTTP,
        val tlsFingerprintSha256: String? = null,
        val bearerToken: String? = null,
        val relayToken: String? = null,
    ) : PairingPayload {
        override val containsSecrets: Boolean
            get() = !bearerToken.isNullOrBlank() || !relayToken.isNullOrBlank()
    }

    /**
     * A QuickRoutine trigger payload (`linkpoint://routine/<routineId>`).
     *
     * Contains only a validated routine identifier and never carries credentials or secrets.
     */
    data class RoutineTrigger(
        val routineId: String,
    ) : PairingPayload {
        override val containsSecrets: Boolean = false
    }
}

/**
 * Pure-Kotlin encoder and parser for Linkpoint QR/NFC payloads:
 * - SLURLs (delegating to [SlurlParser.parseAction])
 * - LAN Local Region invites (`linkpoint://pair/local-region`)
 * - MCP client pairing configs (`linkpoint://pair/mcp`)
 * - QuickRoutine NFC triggers (`linkpoint://routine/<routineId>`)
 */
object PairingPayloadCodec {
    private const val SCHEME_LINKPOINT = "linkpoint"
    private const val HOST_PAIR = "pair"
    private const val HOST_ROUTINE = "routine"
    private const val PATH_LOCAL_REGION = "/local-region"
    private const val PATH_MCP = "/mcp"

    private val INVITE_CODE_REGEX = Regex("""^[A-Za-z0-9_-]{4,64}$""")
    private val TLS_FINGERPRINT_REGEX = Regex("""^[0-9A-Fa-f:]{16,128}$""")
    private val ROUTINE_ID_REGEX = Regex("""^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$""")

    /**
     * Encodes a canonical SLurl (`secondlife://...` or `hop://<gridHost>/...`) for QR display.
     * Returns `null` if [regionName] is blank or fails [SlurlParser.parseAction] validation.
     */
    fun encodeSlurl(
        regionName: String,
        x: Int = SlurlParser.DEFAULT_X,
        y: Int = SlurlParser.DEFAULT_Y,
        z: Int = SlurlParser.DEFAULT_Z,
        gridHost: String? = null,
    ): String? {
        val cleanRegion = regionName.trim()
        if (cleanRegion.isEmpty()) return null
        val cx = x.coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY)
        val cy = y.coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY)
        val cz = z.coerceIn(SlurlParser.MIN_Z, SlurlParser.MAX_Z)
        val encodedRegion = cleanRegion.replace(" ", "%20")
        val host = gridHost?.trim()?.takeIf { it.isNotEmpty() }
        val candidate =
            if (host != null) {
                "hop://$host/$encodedRegion/$cx/$cy/$cz"
            } else {
                "secondlife://$encodedRegion/$cx/$cy/$cz"
            }
        return candidate.takeIf { parseSlurl(it) != null }
    }

    /**
     * Encodes a LAN Local Region invite into `linkpoint://pair/local-region?...`.
     *
     * Returns `null` if [loginUrl] is not a valid HTTP(S) URL targeting an RFC 1918 private LAN
     * IPv4 address (e.g., loopback `127.0.0.1` is rejected) or if [inviteCode] is invalid.
     */
    fun encodeLocalRegion(
        loginUrl: String,
        inviteCode: String,
        label: String? = null,
    ): String? {
        val validatedUrl = validatePrivateLanLoginUrl(loginUrl) ?: return null
        val validatedCode = validateInviteCode(inviteCode) ?: return null
        val params =
            buildList {
                add("loginUrl" to validatedUrl)
                add("inviteCode" to validatedCode)
                label?.trim()?.takeIf { it.isNotEmpty() && !containsControlChars(it) }?.let {
                    add("label" to it)
                }
            }
        return buildLinkpointPairUri(PATH_LOCAL_REGION, params)
    }

    /**
     * Encodes an MCP client pairing payload into `linkpoint://pair/mcp?...`.
     *
     * By default [includeSecrets] is `false`, ensuring [bearerToken] and [relayToken] are never
     * serialized into the QR payload unless the caller explicitly opts in.
     */
    fun encodeMcp(
        endpointUrl: String,
        transport: McpTransport = McpTransport.STREAMABLE_HTTP,
        tlsFingerprintSha256: String? = null,
        bearerToken: String? = null,
        relayToken: String? = null,
        includeSecrets: Boolean = false,
    ): String? {
        val validatedUrl = validateMcpEndpointUrl(endpointUrl, transport) ?: return null
        val cleanTls = tlsFingerprintSha256?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanTls != null && !TLS_FINGERPRINT_REGEX.matches(cleanTls)) return null

        val params =
            buildList {
                add("url" to validatedUrl)
                add("transport" to transport.wireValue)
                if (cleanTls != null) {
                    add("tls" to cleanTls)
                }
                if (includeSecrets) {
                    bearerToken?.trim()?.takeIf { it.isNotEmpty() && !containsControlChars(it) }?.let {
                        add("token" to it)
                    }
                    relayToken?.trim()?.takeIf { it.isNotEmpty() && !containsControlChars(it) }?.let {
                        add("relayToken" to it)
                    }
                }
            }
        return buildLinkpointPairUri(PATH_MCP, params)
    }

    /**
     * Encodes a QuickRoutine trigger URI (`linkpoint://routine/<routineId>`) for NFC tags.
     *
     * Returns `null` if [routineId] fails strict identifier validation.
     */
    fun encodeRoutineTrigger(routineId: String): String? {
        val validated = validateRoutineId(routineId) ?: return null
        return "$SCHEME_LINKPOINT://$HOST_ROUTINE/$validated"
    }

    /**
     * Validates a QuickRoutine identifier used in `linkpoint://routine/<routineId>` URIs.
     */
    fun isValidRoutineId(routineId: String): Boolean = validateRoutineId(routineId) != null

    /**
     * Parses any supported QR/NFC payload string into a typed [PairingPayload], or returns `null` if
     * the payload is malformed, unsupported, or fails security validation (such as non-LAN Local
     * Region hosts or invalid routine IDs).
     */
    fun parse(raw: String): PairingPayload? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || containsControlChars(trimmed)) return null

        if (trimmed.startsWith("$SCHEME_LINKPOINT://", ignoreCase = true)) {
            return parseLinkpointUri(trimmed)
        }
        return parseSlurl(trimmed)
    }

    /**
     * Returns `true` iff [host] is an RFC 1918 private LAN IPv4 address:
     * - `10.0.0.0/8`
     * - `172.16.0.0/12`
     * - `192.168.0.0/16`
     *
     * Rejects loopback (`127.0.0.1`), link-local (`169.254.x.x`), public IPs, and hostnames.
     */
    fun isPrivateLanHost(host: String): Boolean {
        val clean = host.trim()
        val parts = clean.split('.')
        if (parts.size != 4) return false
        val octets =
            parts.map { part ->
                if (part.isEmpty() || part.length > 3 || !part.all(Char::isDigit)) return false
                if (part.length > 1 && part.startsWith('0')) return false
                val value = part.toIntOrNull() ?: return false
                if (value !in 0..255) return false
                value
            }
        return octets[0] == 10 ||
            (octets[0] == 172 && octets[1] in 16..31) ||
            (octets[0] == 192 && octets[1] == 168)
    }

    private fun parseSlurl(raw: String): PairingPayload.Slurl? {
        val action = SlurlParser.parseAction(raw) ?: return null
        if (action is ViewerUriAction.WebUrl) return null
        val destination =
            when (action) {
                is ViewerUriAction.Teleport -> action.destination
                is ViewerUriAction.WorldMap -> action.destination
                else -> null
            }
        return PairingPayload.Slurl(
            rawUrl = raw,
            action = action,
            destination = destination,
        )
    }

    private fun parseLinkpointUri(raw: String): PairingPayload? {
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        if (!uri.scheme.equals(SCHEME_LINKPOINT, ignoreCase = true)) return null
        if (uri.userInfo != null || uri.port != -1 || uri.rawFragment != null) return null

        val host = uri.host?.lowercase() ?: return null
        return when (host) {
            HOST_PAIR -> {
                val params = parseQueryParams(uri.rawQuery ?: return null) ?: return null
                when (uri.path?.lowercase()) {
                    PATH_LOCAL_REGION -> parseLocalRegionParams(params)
                    PATH_MCP -> parseMcpParams(params)
                    else -> null
                }
            }

            HOST_ROUTINE -> parseRoutineTriggerUri(uri)

            else -> null
        }
    }

    private fun parseRoutineTriggerUri(uri: URI): PairingPayload.RoutineTrigger? {
        if (uri.rawQuery != null || uri.rawFragment != null) return null
        val rawPath = uri.rawPath ?: return null
        if (!rawPath.startsWith("/")) return null
        val idSegment = rawPath.removePrefix("/")
        if (idSegment.contains('/') || idSegment.contains('%')) return null
        val validatedId = validateRoutineId(idSegment) ?: return null
        return PairingPayload.RoutineTrigger(routineId = validatedId)
    }

    private fun parseLocalRegionParams(params: Map<String, String>): PairingPayload.LocalRegion? {
        val loginUrl = validatePrivateLanLoginUrl(params["loginUrl"] ?: return null) ?: return null
        val inviteCode = validateInviteCode(params["inviteCode"] ?: return null) ?: return null
        val label = params["label"]?.trim()?.takeIf { it.isNotEmpty() && !containsControlChars(it) }
        return PairingPayload.LocalRegion(
            loginUrl = loginUrl,
            inviteCode = inviteCode,
            label = label,
        )
    }

    private fun parseMcpParams(params: Map<String, String>): PairingPayload.McpClient? {
        val transport =
            params["transport"]?.let { McpTransport.fromWireValue(it) ?: return null }
                ?: McpTransport.STREAMABLE_HTTP
        val endpointUrl = validateMcpEndpointUrl(params["url"] ?: return null, transport) ?: return null
        val tls = params["tls"]?.trim()?.takeIf { it.isNotEmpty() }
        if (tls != null && !TLS_FINGERPRINT_REGEX.matches(tls)) return null
        val bearerToken = params["token"]?.trim()?.takeIf { it.isNotEmpty() && !containsControlChars(it) }
        val relayToken = params["relayToken"]?.trim()?.takeIf { it.isNotEmpty() && !containsControlChars(it) }
        return PairingPayload.McpClient(
            endpointUrl = endpointUrl,
            transport = transport,
            tlsFingerprintSha256 = tls,
            bearerToken = bearerToken,
            relayToken = relayToken,
        )
    }

    private fun validatePrivateLanLoginUrl(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty() || containsControlChars(trimmed) || trimmed.any(Char::isWhitespace)) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (uri.userInfo != null) return null
        val host = uri.host?.trim() ?: return null
        if (!isPrivateLanHost(host)) return null
        val port = uri.port
        if (port != -1 && port !in 1..65535) return null
        return trimmed
    }

    private fun validateMcpEndpointUrl(
        rawUrl: String,
        transport: McpTransport,
    ): String? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty() || containsControlChars(trimmed) || trimmed.any(Char::isWhitespace)) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        val allowedSchemes =
            when (transport) {
                McpTransport.STREAMABLE_HTTP -> setOf("http", "https")
                McpTransport.WEBSOCKET_RELAY -> setOf("wss", "https")
            }
        if (scheme !in allowedSchemes) return null
        val host = uri.host?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (host.any(Char::isWhitespace)) return null
        val port = uri.port
        if (port != -1 && port !in 1..65535) return null
        return trimmed
    }

    private fun validateInviteCode(rawCode: String): String? {
        val trimmed = rawCode.trim()
        return trimmed.takeIf { INVITE_CODE_REGEX.matches(it) }
    }

    private fun validateRoutineId(rawId: String): String? {
        val trimmed = rawId.trim()
        return trimmed.takeIf { ROUTINE_ID_REGEX.matches(it) }
    }

    private fun buildLinkpointPairUri(
        path: String,
        params: List<Pair<String, String>>,
    ): String {
        val query =
            params.joinToString("&") { (key, value) ->
                "${encodeQueryComponent(key)}=${encodeQueryComponent(value)}"
            }
        return "$SCHEME_LINKPOINT://$HOST_PAIR$path?$query"
    }

    private fun parseQueryParams(rawQuery: String): Map<String, String>? {
        if (rawQuery.isBlank()) return null
        val out = LinkedHashMap<String, String>()
        for (pair in rawQuery.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            if (eq <= 0) return null
            val key = decodeQueryComponent(pair.substring(0, eq)) ?: return null
            val value = decodeQueryComponent(pair.substring(eq + 1)) ?: return null
            out[key] = value
        }
        return out.takeIf { it.isNotEmpty() }
    }

    private fun encodeQueryComponent(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")

    private fun decodeQueryComponent(value: String): String? = runCatching { URLDecoder.decode(value, StandardCharsets.UTF_8.name()) }.getOrNull()

    private fun containsControlChars(value: String): Boolean = value.any { it.isISOControl() }
}
