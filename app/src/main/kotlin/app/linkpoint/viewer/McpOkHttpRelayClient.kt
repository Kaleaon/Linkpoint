package app.linkpoint.viewer

import android.util.Log
import app.linkpoint.core.mcp.McpLocalServer
import app.linkpoint.core.mcp.McpRelayFrameOutcome
import app.linkpoint.core.mcp.McpRelayProtocol
import app.linkpoint.core.mcp.McpUrlValidation
import app.linkpoint.core.net.EndpointBlockedException
import app.linkpoint.core.net.EndpointPolicy
import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.Closeable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory

/**
 * Typed relay status so consumers can localize it; the relay client has no
 * Context. [englishText] preserves the historical English [McpRelayConnectionState.statusText]
 * seam for tests/logs. [Detail] carries an already-formatted, pre-localized
 * message (the off-scope label) shown as-is.
 */
sealed interface McpRelayStatus {
    fun englishText(): String

    data object Off : McpRelayStatus {
        override fun englishText(): String = "Off"
    }

    data object Connecting : McpRelayStatus {
        override fun englishText(): String = "Connecting to internet relay\u2026"
    }

    data object Connected : McpRelayStatus {
        override fun englishText(): String = "Connected via encrypted WSS relay"
    }

    data object Disconnected : McpRelayStatus {
        override fun englishText(): String = "Disconnected"
    }

    data class ClosedRetry(val code: Int, val delaySec: Long) : McpRelayStatus {
        override fun englishText(): String = "Relay closed ($code) \u00b7 retry in ${delaySec}s"
    }

    data class ReconnectingRetry(val detail: String, val delaySec: Long) : McpRelayStatus {
        override fun englishText(): String = "Reconnecting ($detail)\u2026 \u00b7 retry in ${delaySec}s"
    }

    data object TokenTooShort : McpRelayStatus {
        override fun englishText(): String = "Relay registration token must be at least 16 characters."
    }

    data object TokenMatchesBearer : McpRelayStatus {
        override fun englishText(): String =
            "Relay registration token must be separate from the local MCP Bearer token."
    }

    data class Validation(val invalid: McpUrlValidation.Invalid) : McpRelayStatus {
        override fun englishText(): String = invalid.reason
    }

    data class Detail(val text: String) : McpRelayStatus {
        override fun englishText(): String = text
    }
}

/** Live connection state for Linkpoint's outbound Internet WSS MCP Relay client. */
data class McpRelayConnectionState(
    val active: Boolean = false,
    val connected: Boolean = false,
    val relayUrl: String = "",
    val statusText: String = "Off",
    val status: McpRelayStatus = McpRelayStatus.Off,
)

/**
 * Outbound authenticated `wss://` WebSocket client bridging remote MCP JSON-RPC 2.0 requests
 * from the internet through Linkpoint's [McpLocalServer] without needing router port-forwarding.
 *
 * Security invariants:
 * - Validates relay URL via [McpRelayProtocol.validateRelayUrl] with [endpointPolicy]
 *   (requires `wss://` and globally routable hosts under [EndpointPolicy.PUBLIC_ONLY])
 * - Disables automatic HTTP/SSL redirects and enforces [endpointPolicy] via DNS pinning
 *   and connected peer-IP validation in [defaultClient]
 * - Authenticates WebSocket handshake with a dedicated [relayRegistrationToken] (never `mcpBearerToken`)
 *   without ever logging credentials
 * - Relay authenticates the per-enable client token at upgrade (hash registered via header)
 * - Dispatches incoming frames off the OkHttp callback thread onto a bounded worker pool
 *   so interactive approval waits never stall keepalive pings
 */
class McpOkHttpRelayClient(
    private val rawRelayUrl: String,
    private val relayRegistrationToken: String,
    private val mcpServer: McpLocalServer,
    private val clientToken: String? = null,
    private val onStateChanged: (McpRelayConnectionState) -> Unit,
    private val endpointPolicy: EndpointPolicy = EndpointPolicy.PUBLIC_ONLY,
    private val webSocketFactory: WebSocket.Factory = defaultClient(endpointPolicy),
) : Closeable {
    private val closed = AtomicBoolean(false)
    private val reconnectAttempt = AtomicInteger(0)
    private val workerPool: ExecutorService = Executors.newFixedThreadPool(4) { r ->
        Thread(r, "linkpoint-mcp-relay-worker").apply { isDaemon = true }
    }
    private val reconnectScheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "linkpoint-mcp-relay-retry").apply { isDaemon = true }
    }

    @Volatile private var activeSocket: WebSocket? = null

    @Volatile private var validatedUrl: String = ""

    fun start() {
        val trimmedRelayToken = relayRegistrationToken.trim()
        if (trimmedRelayToken.length < 16) {
            val reason = McpRelayStatus.TokenTooShort.englishText()
            onStateChanged(
                McpRelayConnectionState(
                    active = false,
                    connected = false,
                    relayUrl = rawRelayUrl,
                    statusText = reason,
                    status = McpRelayStatus.TokenTooShort,
                ),
            )
            throw IllegalArgumentException(reason)
        }
        if (mcpServer.matchesBearerToken(trimmedRelayToken)) {
            val reason = McpRelayStatus.TokenMatchesBearer.englishText()
            onStateChanged(
                McpRelayConnectionState(
                    active = false,
                    connected = false,
                    relayUrl = rawRelayUrl,
                    statusText = reason,
                    status = McpRelayStatus.TokenMatchesBearer,
                ),
            )
            throw IllegalArgumentException(reason)
        }
        when (val validation = McpRelayProtocol.validateRelayUrl(rawRelayUrl, endpointPolicy)) {
            is McpUrlValidation.Invalid -> {
                onStateChanged(
                    McpRelayConnectionState(
                        active = false,
                        connected = false,
                        relayUrl = rawRelayUrl,
                        statusText = validation.reason,
                        status = McpRelayStatus.Validation(validation),
                    ),
                )
                throw IllegalArgumentException(validation.reason)
            }

            is McpUrlValidation.Valid -> {
                validatedUrl = validation.normalizedUrl
                dial()
            }
        }
    }

    internal fun buildHandshakeRequest(url: String): Request {
        val trimmedRelayToken = relayRegistrationToken.trim()
        require(trimmedRelayToken.length >= 16) { "Relay registration token must be at least 16 characters." }
        require(!mcpServer.matchesBearerToken(trimmedRelayToken)) {
            "Relay registration token must be separate from the local MCP Bearer token."
        }
        val builder = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $trimmedRelayToken")
            .header("X-Linkpoint-Mcp-Protocol", app.linkpoint.core.mcp.McpCatalog.PROTOCOL_VERSION)
        // Shared relay spec: register the per-enable client token's
        // hash so an agent pasting Joe's block can authenticate to
        // the relay with that token. Only the hash leaves the phone.
        val trimmedClientToken = clientToken?.trim().orEmpty()
        if (trimmedClientToken.length >= 16) {
            val hash = java.security.MessageDigest.getInstance("SHA-256")
                .digest(trimmedClientToken.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
            builder.header("X-MCP-Client-Token-Hash", hash)
        }
        return builder.build()
    }

    private fun dial() {
        if (closed.get()) return
        onStateChanged(
            McpRelayConnectionState(
                active = true,
                connected = false,
                relayUrl = validatedUrl,
                statusText = McpRelayStatus.Connecting.englishText(),
                status = McpRelayStatus.Connecting,
            ),
        )
        val request = buildHandshakeRequest(validatedUrl)
        activeSocket = webSocketFactory.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (closed.get()) {
                        webSocket.close(1000, "Service stopped")
                        return
                    }
                    reconnectAttempt.set(0)
                    onStateChanged(
                        McpRelayConnectionState(
                            active = true,
                            connected = true,
                            relayUrl = validatedUrl,
                            statusText = McpRelayStatus.Connected.englishText(),
                            status = McpRelayStatus.Connected,
                        ),
                    )
                    // Send hello frame without credentials (registration verified at upgrade; requests verified per-envelope)
                    webSocket.send(
                        """{"type":"linkpoint_ready","protocolVersion":"${app.linkpoint.core.mcp.McpCatalog.PROTOCOL_VERSION}"}""",
                    )
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (closed.get()) return
                    workerPool.execute {
                        val outcome = McpRelayProtocol.handleIncomingRelayFrame(
                            rawText = text,
                            server = mcpServer,
                            // Relay already authenticated the per-enable client
                            // token at upgrade; direct JSON-RPC frames per the
                            // shared block spec. Envelopes still accepted.
                            // Without a registered client token there is no
                            // authenticated client, so raw frames stay rejected
                            // and only bearer envelopes are honoured.
                            allowUnenvelopedOnAuthenticatedSocket =
                            (clientToken?.trim()?.length ?: 0) >= 16,
                            defaultClientName = "Internet WSS Relay",
                        )
                        when (outcome) {
                            is McpRelayFrameOutcome.ReplyText -> webSocket.send(outcome.text)

                            is McpRelayFrameOutcome.Rejected -> {
                                outcome.errorResponseText?.let { webSocket.send(it) }
                            }

                            McpRelayFrameOutcome.NoReply -> Unit
                        }
                    }
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                    if (!closed.get()) {
                        scheduleReconnect { delaySec -> McpRelayStatus.ClosedRetry(code, delaySec) }
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (closed.get()) return
                    val codeMsg = response?.code?.let { "HTTP $it" } ?: (t::class.simpleName ?: "Network error")
                    val _ = runCatching { Log.w(TAG, "MCP relay connection interrupted: $codeMsg") }
                    scheduleReconnect { delaySec -> McpRelayStatus.ReconnectingRetry(codeMsg, delaySec) }
                }
            },
        )
    }

    private fun scheduleReconnect(statusForDelay: (Long) -> McpRelayStatus) {
        if (closed.get()) return
        val attempt = reconnectAttempt.incrementAndGet().coerceAtMost(5)
        val delaySec = (1L shl (attempt - 1)).coerceIn(2L, 30L)
        val status = statusForDelay(delaySec)
        onStateChanged(
            McpRelayConnectionState(
                active = true,
                connected = false,
                relayUrl = validatedUrl,
                statusText = status.englishText(),
                status = status,
            ),
        )
        val _ = runCatching {
            reconnectScheduler.schedule({
                if (!closed.get()) dial()
            }, delaySec, TimeUnit.SECONDS)
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        // Toggle-off revocation: tell the relay to drop the pinned
        // hashes and any connected agent before disconnecting.
        val _ = runCatching { activeSocket?.send("{\"type\":\"mcp_revoke\"}") }
        val _ = runCatching { activeSocket?.close(1000, "Stopped") }
        activeSocket = null
        val _ = runCatching { reconnectScheduler.shutdownNow() }
        val _ = runCatching { workerPool.shutdownNow() }
        onStateChanged(
            McpRelayConnectionState(
                active = false,
                connected = false,
                relayUrl = validatedUrl,
                statusText = McpRelayStatus.Disconnected.englishText(),
                status = McpRelayStatus.Disconnected,
            ),
        )
    }

    companion object {
        private const val TAG = "McpOkHttpRelay"

        internal fun defaultClient(endpointPolicy: EndpointPolicy = EndpointPolicy.PUBLIC_ONLY): OkHttpClient {
            val policyDns = object : Dns {
                override fun lookup(hostname: String): List<InetAddress> = endpointPolicy.resolveAndValidate(hostname)
            }
            val peerIpInterceptor = Interceptor { chain ->
                val peerAddress = chain.connection()?.route()?.socketAddress?.address
                    ?: throw EndpointBlockedException("Missing peer socket address for ${chain.request().url.host}")
                endpointPolicy.validateAddress(peerAddress, chain.request().url.host)
                chain.proceed(chain.request())
            }
            val policySocketFactory = object : SocketFactory() {
                override fun createSocket(): Socket = PolicyValidatingSocket(endpointPolicy)

                override fun createSocket(host: String, port: Int): Socket {
                    val address = endpointPolicy.resolveAndValidate(host).first()
                    return PolicyValidatingSocket(endpointPolicy).apply {
                        connect(InetSocketAddress(address, port))
                    }
                }

                override fun createSocket(host: String, port: Int, localHost: InetAddress?, localPort: Int): Socket {
                    val address = endpointPolicy.resolveAndValidate(host).first()
                    return PolicyValidatingSocket(endpointPolicy).apply {
                        bind(InetSocketAddress(localHost, localPort))
                        connect(InetSocketAddress(address, port))
                    }
                }

                override fun createSocket(host: InetAddress, port: Int): Socket {
                    endpointPolicy.validateAddress(host)
                    return PolicyValidatingSocket(endpointPolicy).apply {
                        connect(InetSocketAddress(host, port))
                    }
                }

                override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress?, localPort: Int): Socket {
                    endpointPolicy.validateAddress(address)
                    return PolicyValidatingSocket(endpointPolicy).apply {
                        bind(InetSocketAddress(localAddress, localPort))
                        connect(InetSocketAddress(address, port))
                    }
                }
            }
            return OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .dns(policyDns)
                .socketFactory(policySocketFactory)
                .addNetworkInterceptor(peerIpInterceptor)
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .pingInterval(25, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build()
        }
    }

    private class PolicyValidatingSocket(
        private val endpointPolicy: EndpointPolicy,
    ) : Socket() {
        override fun connect(endpoint: SocketAddress?) {
            validateEndpoint(endpoint)
            super.connect(endpoint)
        }

        override fun connect(endpoint: SocketAddress?, timeout: Int) {
            validateEndpoint(endpoint)
            super.connect(endpoint, timeout)
        }

        private fun validateEndpoint(endpoint: SocketAddress?) {
            val inetAddress = (endpoint as? InetSocketAddress)?.address
                ?: throw EndpointBlockedException("Missing peer socket address for $endpoint")
            endpointPolicy.validateAddress(inetAddress, inetAddress.hostAddress.orEmpty())
        }
    }
}
