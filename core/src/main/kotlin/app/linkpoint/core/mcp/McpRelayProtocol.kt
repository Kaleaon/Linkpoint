package app.linkpoint.core.mcp

import app.linkpoint.core.net.EndpointBlockedException
import app.linkpoint.core.net.EndpointPolicy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.net.URI
import java.security.MessageDigest
import java.util.Locale

/**
 * Typed reason for a rejected MCP URL so Android consumers can localize it;
 * the core has no Context. [McpUrlValidation.Invalid.reason] keeps the exact
 * historical English as the test/log/exception seam.
 */
enum class McpUrlValidationReason {
    RELAY_EMPTY,
    RELAY_MALFORMED,
    RELAY_SCHEME,
    RELAY_CREDENTIALS,
    RELAY_HOST_MISSING,
    RELAY_PLAIN_WS,
    PUBLIC_EMPTY,
    PUBLIC_MALFORMED,
    PUBLIC_SCHEME,
    PUBLIC_CREDENTIALS,
    PUBLIC_HOST_MISSING,
    PUBLIC_PLAIN_HTTP,
    BLOCKED_METADATA_HOST,
    BLOCKED_NON_PUBLIC_HOST,
}

/** Validation outcome for remote public endpoints and outbound WSS relay URLs. */
sealed interface McpUrlValidation {
    data class Valid(
        val normalizedUrl: String,
        val host: String,
        val port: Int,
        val isTls: Boolean,
    ) : McpUrlValidation

    data class Invalid(
        val reason: String,
        val kind: McpUrlValidationReason? = null,
        /** Extra diagnostic detail (e.g. the endpoint-policy message), if any. */
        val detail: String? = null,
    ) : McpUrlValidation
}

/** Result of processing one incoming WebSocket frame from an internet MCP relay. */
sealed interface McpRelayFrameOutcome {
    data class ReplyText(val text: String) : McpRelayFrameOutcome
    data class Rejected(val reason: String, val errorResponseText: String? = null) : McpRelayFrameOutcome
    data object NoReply : McpRelayFrameOutcome
}

/**
 * Pure-JVM internet relay & remote URL security validator + JSON-RPC envelope router.
 *
 * Security invariants:
 * - Enforces `wss://` and [EndpointPolicy] host validation for outbound internet relays (allows `ws://` only for strict loopback when [EndpointPolicy.allowsLocal] is true).
 * - Enforces `https://` for public tunnel/reverse-proxy endpoints (allows `http://` only for loopback / private LAN).
 * - Blocks embedded userinfo (`user:pass@`), non-standard schemes, and cloud instance metadata SSRF IPs.
 * - Verifies Bearer tokens inside envelope messages using constant-time [MessageDigest.isEqual].
 */
object McpRelayProtocol {
    private val json = Json { ignoreUnknownKeys = true }

    private val BLOCKED_METADATA_HOSTS = setOf(
        "169.254.169.254",
        "metadata.google.internal",
        "metadata.goog",
        "100.100.100.200",
        "fd00:ec2::254",
    )

    @JvmOverloads
    fun validateRelayUrl(
        rawUrl: String,
        endpointPolicy: EndpointPolicy = EndpointPolicy.PUBLIC_ONLY,
    ): McpUrlValidation {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            return McpUrlValidation.Invalid("Enter a wss:// WebSocket relay URL.", McpUrlValidationReason.RELAY_EMPTY)
        }
        val uri = runCatching { URI(trimmed) }.getOrElse {
            return McpUrlValidation.Invalid("Malformed relay URL.", McpUrlValidationReason.RELAY_MALFORMED)
        }
        val scheme = uri.scheme?.lowercase(Locale.US).orEmpty()
        if (scheme != "wss" && scheme != "ws") {
            return McpUrlValidation.Invalid("Relay URL must start with wss:// (or ws:// on localhost for testing).", McpUrlValidationReason.RELAY_SCHEME)
        }
        if (!uri.rawUserInfo.isNullOrEmpty()) {
            return McpUrlValidation.Invalid("Relay URL must not embed credentials.", McpUrlValidationReason.RELAY_CREDENTIALS)
        }
        val host = uri.host?.lowercase(Locale.US)?.trim('[', ']').orEmpty()
        if (host.isEmpty()) {
            return McpUrlValidation.Invalid("Relay URL is missing a valid hostname.", McpUrlValidationReason.RELAY_HOST_MISSING)
        }
        if (host in BLOCKED_METADATA_HOSTS || isLinkLocalIpv4(host)) {
            return McpUrlValidation.Invalid(
                "Blocked link-local or cloud metadata host.",
                McpUrlValidationReason.BLOCKED_METADATA_HOST,
            )
        }
        try {
            endpointPolicy.validateHostLiteral(host)
        } catch (e: EndpointBlockedException) {
            return McpUrlValidation.Invalid(
                e.message ?: "Blocked non-public relay host.",
                McpUrlValidationReason.BLOCKED_NON_PUBLIC_HOST,
                detail = e.message,
            )
        }
        val isLoopback = EndpointPolicy.isLoopbackHost(host)
        if (scheme == "ws" && !(endpointPolicy.allowsLocal && isLoopback)) {
            return McpUrlValidation.Invalid("Plain ws:// is allowed only on loopback; use encrypted wss:// for internet relays.", McpUrlValidationReason.RELAY_PLAIN_WS)
        }
        val effectivePort = when {
            uri.port > 0 -> uri.port
            scheme == "wss" -> 443
            else -> 80
        }
        return McpUrlValidation.Valid(
            normalizedUrl = trimmed,
            host = host,
            port = effectivePort,
            isTls = scheme == "wss",
        )
    }

    fun validatePublicEndpointUrl(rawUrl: String): McpUrlValidation {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            return McpUrlValidation.Invalid("Enter your public https:// tunnel or reverse-proxy URL (ending with /mcp or domain).", McpUrlValidationReason.PUBLIC_EMPTY)
        }
        val uri = runCatching { URI(trimmed) }.getOrElse {
            return McpUrlValidation.Invalid("Malformed public endpoint URL.", McpUrlValidationReason.PUBLIC_MALFORMED)
        }
        val scheme = uri.scheme?.lowercase(Locale.US).orEmpty()
        if (scheme != "https" && scheme != "http") {
            return McpUrlValidation.Invalid("Public URL must start with https:// (or http:// on local LAN).", McpUrlValidationReason.PUBLIC_SCHEME)
        }
        if (!uri.rawUserInfo.isNullOrEmpty()) {
            return McpUrlValidation.Invalid("Public URL must not embed credentials.", McpUrlValidationReason.PUBLIC_CREDENTIALS)
        }
        val host = uri.host?.lowercase(Locale.US)?.trim('[', ']').orEmpty()
        if (host.isEmpty()) {
            return McpUrlValidation.Invalid("Public URL is missing a hostname.", McpUrlValidationReason.PUBLIC_HOST_MISSING)
        }
        if (host in BLOCKED_METADATA_HOSTS || isLinkLocalIpv4(host)) {
            return McpUrlValidation.Invalid(
                "Blocked link-local or cloud metadata host.",
                McpUrlValidationReason.BLOCKED_METADATA_HOST,
            )
        }
        val isLocal = host == "127.0.0.1" || host == "localhost" || host == "::1" || isPrivateLanIpv4(host)
        if (scheme == "http" && !isLocal) {
            return McpUrlValidation.Invalid("Use https:// for public internet access to protect Bearer tokens in transit.", McpUrlValidationReason.PUBLIC_PLAIN_HTTP)
        }
        val path = uri.rawPath.orEmpty()
        val normalized = when {
            path.isEmpty() || path == "/" -> trimmed.trimEnd('/') + "/mcp"
            else -> trimmed
        }
        val effectivePort = when {
            uri.port > 0 -> uri.port
            scheme == "https" -> 443
            else -> 80
        }
        return McpUrlValidation.Valid(
            normalizedUrl = normalized,
            host = host,
            port = effectivePort,
            isTls = scheme == "https",
        )
    }

    /**
     * Dispatch one incoming WebSocket text frame to [server].
     *
     * Supports:
     * 1. Keepalive: `{"type":"ping"}` -> `{"type":"pong"}`
     * 2. Authenticated relay envelope:
     *    `{"bearerToken":"...","clientName":"...","correlationId":"...","payload":{...jsonrpc...}}`
     *    `bearerToken` is verified in constant time against [server], and any relay-supplied
     *    `clientName` is sanitized and marked untrusted before reaching approval prompts or audit logs.
     * 3. Direct JSON-RPC 2.0 frame (`{"jsonrpc":"2.0",...}`) is rejected whenever
     *    [allowUnenvelopedOnAuthenticatedSocket] is false (the required setting for relay sockets).
     */
    fun handleIncomingRelayFrame(
        rawText: String,
        server: McpLocalServer,
        allowUnenvelopedOnAuthenticatedSocket: Boolean = false,
        defaultClientName: String = "Internet Relay Client",
    ): McpRelayFrameOutcome {
        val root = try {
            json.parseToJsonElement(rawText).jsonObject
        } catch (_: Exception) {
            return McpRelayFrameOutcome.Rejected(
                reason = "Malformed JSON frame",
                errorResponseText = """{"jsonrpc":"2.0","id":null,"error":{"code":-32700,"message":"Parse error: invalid JSON"}}""",
            )
        }

        val frameType = (root["type"] as? JsonPrimitive)?.contentOrNull
        if (frameType == "ping") {
            return McpRelayFrameOutcome.ReplyText("""{"type":"pong"}""")
        }
        if (frameType == "pong" || frameType == "relay_ack") {
            return McpRelayFrameOutcome.NoReply
        }

        val payloadObj = root["payload"] as? JsonObject
        val tokenInFrame = (root["bearerToken"] as? JsonPrimitive)?.contentOrNull
        val rawClaimedClientName = (root["clientName"] as? JsonPrimitive)?.contentOrNull
        if (payloadObj != null) {
            if (!server.verifyRawToken(tokenInFrame)) {
                return McpRelayFrameOutcome.Rejected(
                    reason = "Invalid or missing bearerToken in relay envelope",
                    errorResponseText = buildEnvelopeError(
                        correlationId = root["correlationId"],
                        rpcId = payloadObj["id"],
                        code = -32001,
                        message = "Unauthorized: missing or invalid bearerToken",
                    ),
                )
            }
            val clientName = formatRelayClientName(rawClaimedClientName, defaultClientName)
            val responseJson = server.processJsonRpc(payloadObj.toString(), clientName)
                ?: return McpRelayFrameOutcome.NoReply
            val corr = root["correlationId"]
            return if (corr != null) {
                val parsedResp = json.parseToJsonElement(responseJson).jsonObject
                McpRelayFrameOutcome.ReplyText(
                    buildJsonObject {
                        put("type", "mcp_response")
                        put("correlationId", corr)
                        put("payload", parsedResp)
                    }.toString(),
                )
            } else {
                McpRelayFrameOutcome.ReplyText(responseJson)
            }
        }

        // Unenveloped JSON-RPC frames are strictly rejected unless explicitly opted in.
        if (!allowUnenvelopedOnAuthenticatedSocket) {
            return McpRelayFrameOutcome.Rejected(
                reason = "Unenveloped relay frame rejected",
                errorResponseText = buildEnvelopeError(
                    correlationId = root["correlationId"],
                    rpcId = root["id"],
                    code = -32001,
                    message = "Unauthorized: relay envelope with bearerToken required",
                ),
            )
        }
        if (tokenInFrame != null && !server.verifyRawToken(tokenInFrame)) {
            return McpRelayFrameOutcome.Rejected(
                reason = "Invalid bearerToken on frame",
                errorResponseText = """{"jsonrpc":"2.0","id":null,"error":{"code":-32001,"message":"Unauthorized: invalid bearerToken"}}""",
            )
        }

        val clientName = formatRelayClientName(rawClaimedClientName, defaultClientName)
        val rpcBody = buildJsonObject {
            for ((k, v) in root) {
                if (k != "bearerToken" && k != "clientName") put(k, v)
            }
        }.toString()
        val responseJson = server.processJsonRpc(rpcBody, clientName)
            ?: return McpRelayFrameOutcome.NoReply
        return McpRelayFrameOutcome.ReplyText(responseJson)
    }

    /**
     * Sanitize a relay-supplied `clientName` and tag it explicitly as untrusted so a compromised
     * relay or remote caller cannot spoof trusted local client names in approval prompts.
     */
    fun formatRelayClientName(
        claimedName: String?,
        defaultClientName: String = "Internet Relay Client",
    ): String {
        val sanitizedClaim = claimedName
            ?.replace(Regex("[\\p{Cntrl}]+"), " ")
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            ?.take(32)
            ?.takeIf { it.isNotEmpty() }
        if (sanitizedClaim != null) {
            return "$UNTRUSTED_RELAY_PREFIX$sanitizedClaim)"
        }
        val safeDefault = defaultClientName
            .replace(Regex("[\\p{Cntrl}]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(32)
            .ifEmpty { "Internet Relay Client" }
        return if (isUntrustedRelayClientName(safeDefault)) {
            safeDefault
        } else {
            "$safeDefault (untrusted)"
        }
    }

    /** Returns true if [clientName] represents an unverified/untrusted relay-supplied identity. */
    fun isUntrustedRelayClientName(clientName: String): Boolean = clientName.startsWith(UNTRUSTED_RELAY_PREFIX) || clientName.contains("(untrusted)", ignoreCase = true)

    private const val UNTRUSTED_RELAY_PREFIX = "Relay (untrusted: "

    private fun buildEnvelopeError(
        correlationId: JsonElement?,
        rpcId: JsonElement?,
        code: Int,
        message: String,
    ): String {
        val rpcErr = buildJsonObject {
            put("jsonrpc", "2.0")
            if (rpcId != null) put("id", rpcId) else put("id", kotlinx.serialization.json.JsonNull)
            put(
                "error",
                buildJsonObject {
                    put("code", code)
                    put("message", message)
                },
            )
        }
        return if (correlationId != null) {
            buildJsonObject {
                put("type", "mcp_response")
                put("correlationId", correlationId)
                put("payload", rpcErr)
            }.toString()
        } else {
            rpcErr.toString()
        }
    }

    private fun isLinkLocalIpv4(host: String): Boolean {
        val octets = host.split('.').mapNotNull { it.toIntOrNull() }
        return octets.size == 4 && octets[0] == 169 && octets[1] == 254
    }

    internal fun isPrivateLanIpv4(host: String): Boolean {
        val octets = host.split('.').mapNotNull { it.toIntOrNull() }
        if (octets.size != 4 || octets.any { it !in 0..255 }) return false
        return octets[0] == 10 ||
            (octets[0] == 172 && octets[1] in 16..31) ||
            (octets[0] == 192 && octets[1] == 168)
    }
}
