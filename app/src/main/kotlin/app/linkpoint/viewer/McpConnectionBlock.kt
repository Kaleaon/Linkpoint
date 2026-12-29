package app.linkpoint.viewer

/**
 * One plain copy-paste block that connects any MCP agent to Linkpoint
 * (Joe, Dec 18, 2026: "Make the connection a copy paste bit. Nothing
 * complicated" and "Do the same for linkpoint and any agent ability").
 *
 * The MCP Control Center already had separate copy buttons for the URL,
 * the Bearer token, the relay token, the TLS fingerprint, and a client
 * JSON snippet. That is five pieces an agent (or Joe, on a keypad) has
 * to assemble correctly. This builds the single block Joe asked for:
 * paste the whole thing to any agent and it has the transport, the
 * endpoint, the credentials, and how to speak to the server.
 *
 * Honesty rules, pinned by McpConnectionBlockTest:
 * - A placeholder endpoint (the example.com / <wifi-ip> stand-ins the
 *   screen shows before Joe configures a scope) yields a NOT READY
 *   block that says what to fix first, instead of a confident-looking
 *   block that can never connect.
 * - A stopped server or a missing token is likewise NOT READY, with
 *   the reason named; the configured values still ride along so the
 *   same paste works once Joe starts the server.
 * - Tokens are only ever the MCP Bearer / relay registration tokens
 *   the screen already exposes for copying. No account credentials,
 *   session keys, or grid passwords ever enter this block.
 */
object McpConnectionBlock {

    /** Transport wording for the Internet WSS relay scope. */
    const val TRANSPORT_RELAY: String = "Internet WSS relay (websocket)"

    /** Transport wording for the direct Streamable HTTP scopes. */
    const val TRANSPORT_HTTP: String = "Streamable HTTP (MCP 2025-03-26)"

    private val PLACEHOLDER_MARKERS = listOf(
        "example.com",
        "<wifi-ip>",
        "your-relay",
        "your-tunnel",
    )

    /**
     * True when [endpointUrl] is one of the screen's stand-in values
     * rather than an address an agent could actually reach.
     */
    fun isPlaceholderEndpoint(endpointUrl: String): Boolean {
        val url = endpointUrl.trim().lowercase()
        return url.isBlank() || PLACEHOLDER_MARKERS.any { it in url }
    }

    /**
     * True when [endpointUrl] can only be reached from this device or
     * the home Wi-Fi (loopback / private LAN / .local), never from
     * the internet. Joe, Dec 18, 2026: phone-only, reachable from
     * anywhere, no PC - so a LAN-only block is NOT READY, with the
     * relay named as the fix, instead of looking connectable.
     */
    fun isLocalOnlyEndpoint(endpointUrl: String): Boolean {
        val host = endpointUrl.trim().lowercase()
            .substringAfter("://", "")
            .substringBefore("/")
            .substringBefore(":")
            .removeSurrounding("[", "]")
        if (host.isBlank()) return false
        if (host == "localhost" || host.endsWith(".local")) return true
        val parts = host.split(".").mapNotNull { it.toIntOrNull() }
        if (parts.size != 4) return false
        return parts[0] == 127 || parts[0] == 10 ||
            (parts[0] == 192 && parts[1] == 168) ||
            (parts[0] == 172 && parts[1] in 16..31) ||
            (parts[0] == 169 && parts[1] == 254)
    }

    /**
     * The internet address an agent dials for a stored app relay URL:
     * same relay room, client role. The phone dials out to the relay
     * (role=app), so no inbound port, PC, or bridge is involved.
     */
    fun clientRelayEndpoint(appRelayUrl: String): String {
        val url = appRelayUrl.trim()
        return when {
            "role=app" in url -> url.replace("role=app", "role=client")
            "role=client" in url -> url
            "?" in url -> "$url&role=client"
            else -> "$url?role=client"
        }
    }

    /**
     * Builds the paste-ready block. [relayToken] is included only for
     * the relay transport; [tlsFingerprintSha256] only when present.
     */
    fun build(
        transport: String,
        endpointUrl: String,
        bearerToken: String,
        relayToken: String? = null,
        tlsFingerprintSha256: String? = null,
        serverRunning: Boolean,
        extraProblem: String? = null,
    ): String {
        val endpoint = endpointUrl.trim()
        val token = bearerToken.trim()
        val relay = relayToken?.trim().orEmpty()
        val fingerprint = tlsFingerprintSha256?.trim().orEmpty()
        val isRelay = transport == TRANSPORT_RELAY

        val problems = buildList {
            if (isPlaceholderEndpoint(endpoint)) {
                add(
                    "the endpoint below is still a placeholder - in Linkpoint, " +
                        "pick an access scope and set a real URL first",
                )
            }
            if (token.isBlank()) {
                add("no Bearer token is loaded yet - reopen the MCP Control Center")
            }
            if (!serverRunning) {
                add("the MCP server is not started yet - start it in the MCP Control Center")
            }
            if (isLocalOnlyEndpoint(endpoint)) {
                add(
                    "this endpoint is only reachable on this phone or home Wi-Fi, " +
                        "not over the internet - select the Internet WSS Relay " +
                        "scope (phone dials out to the relay, no PC needed) or a " +
                        "public https tunnel",
                )
            }
            if (!extraProblem.isNullOrBlank()) {
                add(extraProblem)
            }
        }

        return buildString {
            if (isRelay) {
                // Shared FlipPipe/TeleFlip/Linkpoint block shape
                // (MCP-RELAY-BLOCK-SPEC.md, Dec 18, 2026): internet
                // relay address + per-enable client token, phone-only.
                appendLine("MCP connection \u2014 Linkpoint")
                appendLine("Relay: ${endpoint.substringBefore("?")}")
                if (token.isNotBlank()) {
                    appendLine("Token: $token")
                }
                appendLine(
                    "Protocol: MCP JSON-RPC 2.0 over WebSocket. Connect with " +
                        "?role=client and Authorization: Bearer <Token>. Valid " +
                        "only while MCP controls are switched on in Linkpoint " +
                        "on Joe's phone; switching off revokes it.",
                )
                if (problems.isEmpty()) {
                    appendLine("Status: READY")
                } else {
                    appendLine("Status: NOT READY YET - " + problems.joinToString("; "))
                }
                appendLine(
                    "Send initialize first, then tools/list. Per-tool " +
                        "permissions and approval prompts on the phone still " +
                        "apply; the Emergency Kill Switch stops everything. " +
                        "Treat the token like a password: do not share or log it.",
                )
                return@buildString
            }
            appendLine("Linkpoint MCP connection - paste this whole block to any agent")
            if (problems.isEmpty()) {
                appendLine("Status: READY")
            } else {
                appendLine("Status: NOT READY YET - " + problems.joinToString("; "))
            }
            appendLine("Transport: Streamable HTTP MCP")
            appendLine("Endpoint: $endpoint")
            if (token.isNotBlank()) {
                appendLine("Authorization: Bearer $token")
            }
            if (fingerprint.isNotBlank()) {
                appendLine("TLS certificate SHA-256: $fingerprint")
            }
            appendLine(
                "How to connect: POST JSON-RPC 2.0 to the endpoint with the " +
                    "Authorization header above. Send an MCP initialize " +
                    "request first (protocol 2025-03-26), then tools/list.",
            )
            appendLine(
                "The Bearer token is fresh every time MCP is switched on; " +
                    "switching MCP off revokes this block.",
            )
            appendLine(
                "Rules: this only works while MCP is enabled in Linkpoint. Tool " +
                    "permissions and approval prompts on the phone may apply; " +
                    "the Emergency Kill Switch stops everything. Treat the " +
                    "token like a password: do not share or log it.",
            )
        }.trimEnd()
    }
}
