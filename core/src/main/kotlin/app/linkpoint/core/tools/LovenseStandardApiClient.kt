package app.linkpoint.core.tools

import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.effectiveResponseCap
import app.linkpoint.core.net.readBoundedBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.net.URI
import java.net.UnknownHostException
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Security policy restricting Lovense Standard API local traffic to loopback and private LAN
 * endpoints, pinning local `*.lovense.club` DNS lookups to the encoded IPv4 address while
 * enforcing standard platform TLS validation.
 *
 * Grid HTTPS traffic continues to use standard platform TLS validation via [Http].
 */
object LovenseLocalTlsPolicy {
    private val IPV4_DASH_LOVENSE_REGEX =
        Regex("""^(\d{1,3})-(\d{1,3})-(\d{1,3})-(\d{1,3})\.lovense\.club$""", RegexOption.IGNORE_CASE)
    private val IPV4_LITERAL_REGEX =
        Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")

    /** True if the IPv4 octets represent loopback (127.0.0.0/8) or RFC1918 private LAN space. */
    fun isLoopbackOrPrivateIpv4(a: Int, b: Int, c: Int, d: Int): Boolean {
        if (a !in 0..255 || b !in 0..255 || c !in 0..255 || d !in 0..255) return false
        return a == 127 ||
            a == 10 ||
            (a == 172 && b in 16..31) ||
            (a == 192 && b == 168)
    }

    /**
     * Parses a loopback or RFC1918 private LAN `a-b-c-d.lovense.club` hostname into its encoded
     * IPv4 [InetAddress] without DNS resolution, or returns `null` if [host] is not a valid local
     * `*.lovense.club` host.
     */
    fun parseLocalLovenseClubAddress(host: String): InetAddress? {
        val clean = host.trim().lowercase()
        val match = IPV4_DASH_LOVENSE_REGEX.matchEntire(clean) ?: return null
        val a = match.groupValues[1].toIntOrNull() ?: return null
        val b = match.groupValues[2].toIntOrNull() ?: return null
        val c = match.groupValues[3].toIntOrNull() ?: return null
        val d = match.groupValues[4].toIntOrNull() ?: return null
        if (!isLoopbackOrPrivateIpv4(a, b, c, d)) return null
        return InetAddress.getByAddress(byteArrayOf(a.toByte(), b.toByte(), c.toByte(), d.toByte()))
    }

    /**
     * True iff [host] is a loopback or private LAN `.lovense.club` hostname
     * (e.g. `127-0-0-1.lovense.club` or `192-168-1-42.lovense.club`).
     */
    fun isLocalLovenseClubHost(host: String): Boolean = parseLocalLovenseClubAddress(host) != null

    /**
     * Resolves [host] via [hostResolver] and verifies that every returned address matches the
     * loopback or RFC1918 private IPv4 encoded in the `a-b-c-d.lovense.club` prefix.
     */
    fun resolveAndVerifyLocalLovenseClubHost(
        host: String,
        hostResolver: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
    ): InetAddress {
        val expected = parseLocalLovenseClubAddress(host)
            ?: throw IllegalArgumentException(
                "Local Lovense TLS path only accepts loopback or private LAN *.lovense.club hosts (got '$host')",
            )
        val resolved = hostResolver(host)
        if (resolved.isEmpty()) {
            throw UnknownHostException(host)
        }
        val expectedBytes = expected.address
        for (addr in resolved) {
            if (!addr.address.contentEquals(expectedBytes)) {
                throw IOException(
                    "DNS resolution for '$host' returned ${addr.hostAddress}, expected ${expected.hostAddress}",
                )
            }
        }
        return expected
    }

    /**
     * True iff [host] is allowed as a local Lovense companion endpoint:
     * loopback (`localhost`, `127.x.x.x`, `::1`), RFC1918 private IPv4, link-local/ULA IPv6,
     * or a loopback/private-LAN `*.lovense.club` hostname.
     */
    fun isAllowedLocalEndpointHost(host: String): Boolean {
        val clean = host.trim().removeSurrounding("[", "]").lowercase()
        if (clean.isEmpty()) return false
        if (clean == "localhost" || clean == "::1" || clean == "0:0:0:0:0:0:0:1") return true
        if (isLocalLovenseClubHost(clean)) return true
        val ipv4 = IPV4_LITERAL_REGEX.matchEntire(clean)
        if (ipv4 != null) {
            val a = ipv4.groupValues[1].toIntOrNull() ?: return false
            val b = ipv4.groupValues[2].toIntOrNull() ?: return false
            val c = ipv4.groupValues[3].toIntOrNull() ?: return false
            val d = ipv4.groupValues[4].toIntOrNull() ?: return false
            return isLoopbackOrPrivateIpv4(a, b, c, d)
        }
        // Only allow raw IPv6 loopback / site-local / unique-local literals without DNS resolution.
        if (':' in clean) {
            return runCatching {
                val addr = InetAddress.getByName(clean)
                addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress
            }.getOrDefault(false)
        }
        return false
    }

    /**
     * Convert a configured [host] into a local `.lovense.club` hostname when HTTPS is enabled.
     * For example `127.0.0.1` -> `127-0-0-1.lovense.club`, `localhost` -> `127-0-0-1.lovense.club`.
     */
    fun toLocalLovenseClubHost(host: String): String {
        val clean = host.trim().removeSurrounding("[", "]").lowercase()
        if (isLocalLovenseClubHost(clean)) return clean
        if (clean == "localhost" || clean == "::1") return "127-0-0-1.lovense.club"
        val ipv4 = IPV4_LITERAL_REGEX.matchEntire(clean)
        if (ipv4 != null) {
            val a = ipv4.groupValues[1].toIntOrNull() ?: return clean
            val b = ipv4.groupValues[2].toIntOrNull() ?: return clean
            val c = ipv4.groupValues[3].toIntOrNull() ?: return clean
            val d = ipv4.groupValues[4].toIntOrNull() ?: return clean
            if (isLoopbackOrPrivateIpv4(a, b, c, d)) {
                return "$a-$b-$c-$d.lovense.club"
            }
        }
        return clean
    }

    /** Build the `/command` endpoint URL for [config], rejecting non-local hosts. */
    fun buildCommandUrl(config: LovenseConfig): String {
        val rawHost = config.host.trim()
        require(isAllowedLocalEndpointHost(rawHost)) {
            "Lovense endpoint must be loopback or private LAN (got '$rawHost')"
        }
        return if (config.useHttps) {
            val tlsHost = toLocalLovenseClubHost(rawHost)
            require(isLocalLovenseClubHost(tlsHost)) {
                "Lovense HTTPS requires a loopback or private LAN .lovense.club host (got '$rawHost')"
            }
            val port = config.httpsPort.coerceIn(1, 65535)
            "https://$tlsHost:$port/command"
        } else {
            val port = config.httpPort.coerceIn(1, 65535)
            val formattedHost = if (':' in rawHost && !rawHost.startsWith("[")) "[$rawHost]" else rawHost
            "http://$formattedHost:$port/command"
        }
    }
}

/** Result of executing one Lovense Standard API `/command` request. */
data class LovenseApiResult(
    val ok: Boolean,
    val statusCode: Int,
    val responseCode: Int? = null,
    val message: String = "",
    val toys: List<LovenseToy> = emptyList(),
    val rawBody: String = "",
)

/**
 * Transport client for the Lovense Standard API `/command` endpoint.
 *
 * Uses [http] for local HTTP requests (and unit-test fakes), and a strictly scoped local-only
 * `HttpsURLConnection` path when [LovenseConfig.useHttps] targets a loopback/LAN `.lovense.club`
 * host. All requests enforce `timeoutMs <= MAX_COMMAND_TIMEOUT_MS` (1,500 ms).
 */
class LovenseStandardApiClient internal constructor(
    private val http: Http,
    private val localHttpsTransport: (suspend (url: String, body: ByteArray, headers: Map<String, String>, timeoutMs: Int) -> HttpResponse)? = null,
    private val hostResolver: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
    private val sslSocketFactoryProvider: () -> SSLSocketFactory = { SSLSocketFactory.getDefault() as SSLSocketFactory },
) {
    constructor(
        http: Http,
        localHttpsTransport: (suspend (url: String, body: ByteArray, headers: Map<String, String>, timeoutMs: Int) -> HttpResponse)? = null,
    ) : this(
        http = http,
        localHttpsTransport = localHttpsTransport,
        hostResolver = { InetAddress.getAllByName(it).toList() },
        sslSocketFactoryProvider = { SSLSocketFactory.getDefault() as SSLSocketFactory },
    )
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /** Execute a Standard API command against the local companion app. */
    suspend fun sendCommand(
        config: LovenseConfig,
        command: LovenseCommand,
    ): LovenseApiResult {
        val url = LovenseLocalTlsPolicy.buildCommandUrl(config)
        val timeoutMs = config.commandTimeoutMs.coerceIn(100, MAX_COMMAND_TIMEOUT_MS)
        val payloadJson = encodeCommandPayload(command).toString()
        val bodyBytes = payloadJson.toByteArray(Charsets.UTF_8)
        val headers = mapOf(
            "Accept" to "application/json",
            "X-platform" to "Linkpoint-Android",
        )
        val response = try {
            if (config.useHttps) {
                val host = URI(url).host.orEmpty()
                require(LovenseLocalTlsPolicy.isLocalLovenseClubHost(host)) {
                    "Refusing custom TLS for non-local host '$host'"
                }
                if (localHttpsTransport != null) {
                    localHttpsTransport.invoke(url, bodyBytes, headers, timeoutMs)
                } else {
                    postLocalLovenseClubHttps(url, bodyBytes, headers, timeoutMs)
                }
            } else {
                http.post(
                    url = url,
                    body = bodyBytes,
                    contentType = "application/json",
                    headers = headers,
                    timeoutMs = timeoutMs,
                    maxResponseBytes = MAX_RESPONSE_BYTES,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return LovenseApiResult(
                ok = false,
                statusCode = 0,
                message = e.message ?: "Lovense companion unreachable",
            )
        }
        return parseApiResponse(response, isGetToys = command is LovenseCommand.GetToys)
    }

    /** Encode [command] into the JSON body expected by Lovense Standard API `/command`. */
    fun encodeCommandPayload(command: LovenseCommand): JsonObject = buildJsonObject {
        when (command) {
            is LovenseCommand.GetToys -> {
                put("command", "GetToys")
            }

            is LovenseCommand.Function -> {
                put("command", "Function")
                put("action", command.action)
                put("timeSec", command.timeSec)
                command.loopRunningSec?.let { put("loopRunningSec", it) }
                command.loopPauseSec?.let { put("loopPauseSec", it) }
                command.stopPrevious?.let { put("stopPrevious", if (it) 1 else 0) }
                command.toyId?.takeIf { it.isNotBlank() }?.let { put("toy", it) }
                put("apiVer", 1)
            }

            is LovenseCommand.Preset -> {
                put("command", "Preset")
                put("name", command.name)
                put("timeSec", command.timeSec)
                command.toyId?.takeIf { it.isNotBlank() }?.let { put("toy", it) }
                put("apiVer", 1)
            }

            is LovenseCommand.Pattern -> {
                put("command", "Pattern")
                put("rule", command.rule)
                put("strength", command.strength)
                put("timeSec", command.timeSec)
                command.toyId?.takeIf { it.isNotBlank() }?.let { put("toy", it) }
                put("apiVer", 1)
            }

            is LovenseCommand.Stop -> {
                put("command", "Function")
                put("action", "Stop")
                put("timeSec", 0)
                command.toyId?.takeIf { it.isNotBlank() }?.let { put("toy", it) }
                put("apiVer", 1)
            }
        }
    }

    internal fun parseApiResponse(response: HttpResponse, isGetToys: Boolean): LovenseApiResult {
        val raw = response.text.trim()
        if (!response.ok) {
            return LovenseApiResult(
                ok = false,
                statusCode = response.status,
                message = "HTTP ${response.status}",
                rawBody = raw,
            )
        }
        if (raw.isEmpty()) {
            return LovenseApiResult(ok = true, statusCode = response.status, rawBody = raw)
        }
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
            ?: return LovenseApiResult(
                ok = true,
                statusCode = response.status,
                message = "OK",
                rawBody = raw,
            )
        val code = root["code"]?.jsonPrimitive?.intOrNull
        val type = root["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val ok = code == null || code == 200
        val toys = if (isGetToys) parseToysFromResponse(root) else emptyList()
        val msg = when {
            !ok -> root["message"]?.jsonPrimitive?.contentOrNull
                ?: root["type"]?.jsonPrimitive?.contentOrNull
                ?: "Lovense API error $code"

            type.isNotBlank() -> type

            else -> "OK"
        }
        return LovenseApiResult(
            ok = ok,
            statusCode = response.status,
            responseCode = code,
            message = msg,
            toys = toys,
            rawBody = raw,
        )
    }

    /**
     * Parse Lovense `GetToys` payloads across both Remote/Connect formats:
     * - `{"code":200,"data":{"toys":"{\"id1\":{...}}"}}` (stringified JSON map)
     * - `{"code":200,"data":{"toys":{"id1":{...}}}}` (nested JSON object)
     * - `{"code":200,"data":{"toys":[{...}]}}` (JSON array)
     */
    internal fun parseToysFromResponse(root: JsonObject): List<LovenseToy> {
        val dataObj = root["data"] as? JsonObject ?: root
        val toysElement: JsonElement = dataObj["toys"] ?: return emptyList()
        val resolved: JsonElement = when (toysElement) {
            is JsonPrimitive -> {
                val inner = toysElement.contentOrNull?.trim().orEmpty()
                if (inner.isEmpty()) return emptyList()
                runCatching { json.parseToJsonElement(inner) }.getOrNull() ?: return emptyList()
            }

            else -> toysElement
        }
        val out = ArrayList<LovenseToy>()
        when (resolved) {
            is JsonObject -> {
                for ((key, value) in resolved) {
                    val obj = value as? JsonObject ?: continue
                    out += parseSingleToy(key, obj)
                }
            }

            is JsonArray -> {
                for (elem in resolved) {
                    val obj = elem as? JsonObject ?: continue
                    val id = obj["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (id.isNotBlank()) out += parseSingleToy(id, obj)
                }
            }

            else -> Unit
        }
        return out.sortedBy { it.displayName.lowercase() }
    }

    private fun parseSingleToy(fallbackId: String, obj: JsonObject): LovenseToy {
        val id = obj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: fallbackId
        val name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val nickName = obj["nickName"]?.jsonPrimitive?.contentOrNull
            ?: obj["nickname"]?.jsonPrimitive?.contentOrNull
            ?: ""
        val status = obj["status"]?.jsonPrimitive?.let { prim ->
            prim.intOrNull ?: prim.booleanOrNull?.let { if (it) 1 else 0 }
        } ?: 1
        val battery = obj["battery"]?.jsonPrimitive?.intOrNull
            ?: obj["battery"]?.jsonPrimitive?.doubleOrNull?.toInt()
            ?: -1
        val version = obj["version"]?.jsonPrimitive?.contentOrNull
            ?: obj["fVersion"]?.jsonPrimitive?.contentOrNull
            ?: ""
        val shortFns = (obj["shortFunctionNames"] as? JsonArray)
            ?.mapNotNull { it.jsonPrimitive.contentOrNull }
            .orEmpty()
        val fullFns = (obj["fullFunctionNames"] as? JsonArray)
            ?.mapNotNull { it.jsonPrimitive.contentOrNull }
            .orEmpty()
        return LovenseToy(
            id = id,
            name = name.ifBlank { "Lovense Toy" },
            nickName = nickName,
            status = status,
            battery = battery,
            version = version,
            shortFunctionNames = shortFns,
            fullFunctionNames = fullFns,
        )
    }

    /**
     * Scoped HTTPS POST exclusively for loopback / private LAN `*.lovense.club` hosts.
     * Enforces platform TLS certificate and hostname validation, pins the socket connection to
     * the verified IPv4 encoded in the hostname, and caps response reads at [MAX_RESPONSE_BYTES].
     */
    private suspend fun postLocalLovenseClubHttps(
        url: String,
        body: ByteArray,
        headers: Map<String, String>,
        timeoutMs: Int,
    ): HttpResponse = withContext(Dispatchers.IO) {
        val parsed = URI(url).toURL()
        val host = parsed.host
        require(parsed.protocol.equals("https", ignoreCase = true) && LovenseLocalTlsPolicy.isLocalLovenseClubHost(host)) {
            "Local Lovense TLS path only accepts loopback or private LAN *.lovense.club hosts"
        }
        val pinnedAddress = LovenseLocalTlsPolicy.resolveAndVerifyLocalLovenseClubHost(host, hostResolver)
        val defaultPort = if (parsed.port != -1) parsed.port else 443
        val conn = (parsed.openConnection() as HttpsURLConnection)
        try {
            conn.sslSocketFactory = PinnedLovenseSslSocketFactory(
                delegate = sslSocketFactoryProvider(),
                pinnedAddress = pinnedAddress,
                sniHost = host,
                defaultPort = defaultPort,
                connectTimeoutMs = timeoutMs,
            )
            conn.requestMethod = "POST"
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.instanceFollowRedirects = false
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            for ((k, v) in headers) conn.setRequestProperty(k, v)
            conn.outputStream.use { it.write(body) }
            val status = conn.responseCode
            val maxBytes = effectiveResponseCap(status, MAX_RESPONSE_BYTES)
            val stream = if (status >= 400) conn.errorStream else conn.inputStream
            val responseBytes = stream?.use {
                readBoundedBytes(
                    stream = it,
                    declaredLength = conn.contentLengthLong,
                    maxBytes = maxBytes,
                )
            } ?: ByteArray(0)
            HttpResponse(status, responseBytes)
        } finally {
            val _ = runCatching { conn.disconnect() }
        }
    }

    private class PinnedLovenseSslSocketFactory(
        private val delegate: SSLSocketFactory,
        private val pinnedAddress: InetAddress,
        private val sniHost: String,
        private val defaultPort: Int,
        private val connectTimeoutMs: Int,
    ) : SSLSocketFactory() {
        override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites

        override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

        override fun createSocket(): Socket = PinnedAddressSocket(pinnedAddress, defaultPort)

        override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket {
            val remoteAddress = s.inetAddress
            if (remoteAddress == null || !remoteAddress.address.contentEquals(pinnedAddress.address)) {
                val _ = runCatching { s.close() }
                throw IOException(
                    "Refusing TLS handshake for '$sniHost' on unpinned address ${remoteAddress?.hostAddress}; expected ${pinnedAddress.hostAddress}",
                )
            }
            val sslSocket = delegate.createSocket(s, sniHost, port, autoClose) as SSLSocket
            configureTls(sslSocket)
            return sslSocket
        }

        override fun createSocket(host: String, port: Int): Socket = connectAndWrap(port = port, localAddress = null, localPort = 0)

        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket = connectAndWrap(port = port, localAddress = localHost, localPort = localPort)

        override fun createSocket(host: InetAddress, port: Int): Socket = connectAndWrap(port = port, localAddress = null, localPort = 0)

        override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket = connectAndWrap(port = port, localAddress = localAddress, localPort = localPort)

        private fun connectAndWrap(port: Int, localAddress: InetAddress?, localPort: Int): SSLSocket {
            val raw = Socket()
            try {
                if (localAddress != null) {
                    raw.bind(InetSocketAddress(localAddress, localPort))
                }
                raw.connect(InetSocketAddress(pinnedAddress, port), connectTimeoutMs)
                val sslSocket = delegate.createSocket(raw, sniHost, port, true) as SSLSocket
                configureTls(sslSocket)
                return sslSocket
            } catch (e: Exception) {
                val _ = runCatching { raw.close() }
                throw e
            }
        }

        private fun configureTls(sslSocket: SSLSocket) {
            val params = sslSocket.sslParameters
            params.endpointIdentificationAlgorithm = "HTTPS"
            params.serverNames = listOf(SNIHostName(sniHost))
            sslSocket.sslParameters = params
        }
    }

    private class PinnedAddressSocket(
        private val pinnedAddress: InetAddress,
        private val defaultPort: Int,
    ) : Socket() {
        override fun connect(endpoint: SocketAddress) {
            connect(endpoint, 0)
        }

        override fun connect(endpoint: SocketAddress, timeout: Int) {
            val port = (endpoint as? InetSocketAddress)?.port?.takeIf { it in 1..65535 } ?: defaultPort
            super.connect(InetSocketAddress(pinnedAddress, port), timeout)
        }
    }

    companion object {
        const val MAX_COMMAND_TIMEOUT_MS = 1_500
        const val MAX_RESPONSE_BYTES = 65_536
    }
}
