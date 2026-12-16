package app.linkpoint.core.tools

import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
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
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Security policy restricting Lovense Standard API local traffic to loopback and private LAN
 * endpoints, and scoping relaxed TLS validation exclusively to local `*.lovense.club` hosts.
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
     * True iff [host] is a loopback or private LAN `.lovense.club` hostname
     * (e.g. `127-0-0-1.lovense.club` or `192-168-1-42.lovense.club`).
     */
    fun isLocalLovenseClubHost(host: String): Boolean {
        val clean = host.trim().lowercase()
        val match = IPV4_DASH_LOVENSE_REGEX.matchEntire(clean) ?: return false
        val a = match.groupValues[1].toIntOrNull() ?: return false
        val b = match.groupValues[2].toIntOrNull() ?: return false
        val c = match.groupValues[3].toIntOrNull() ?: return false
        val d = match.groupValues[4].toIntOrNull() ?: return false
        return isLoopbackOrPrivateIpv4(a, b, c, d)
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
class LovenseStandardApiClient(
    private val http: Http,
    private val localHttpsTransport: (suspend (url: String, body: ByteArray, headers: Map<String, String>, timeoutMs: Int) -> HttpResponse)? = null,
) {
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
     * Never used for grid or internet HTTPS requests.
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
        val conn = (parsed.openConnection() as HttpsURLConnection)
        try {
            conn.sslSocketFactory = localLovenseSslContext.socketFactory
            conn.hostnameVerifier = HostnameVerifier { hostname, _ ->
                LovenseLocalTlsPolicy.isLocalLovenseClubHost(hostname)
            }
            conn.requestMethod = "POST"
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.instanceFollowRedirects = false
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            for ((k, v) in headers) conn.setRequestProperty(k, v)
            conn.outputStream.use { it.write(body) }
            val status = conn.responseCode
            val stream = if (status >= 400) conn.errorStream else conn.inputStream
            val out = ByteArrayOutputStream()
            stream?.use { it.copyTo(out) }
            HttpResponse(status, out.toByteArray())
        } finally {
            val _ = runCatching { conn.disconnect() }
        }
    }

    companion object {
        const val MAX_COMMAND_TIMEOUT_MS = 1_500

        private val localLovenseSslContext: SSLContext by lazy {
            // Scoped strictly to loopback / private LAN *.lovense.club connections in
            // postLocalLovenseClubHttps() above; never installed globally.
            val trustManager = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            SSLContext.getInstance("TLS").apply {
                init(null, arrayOf<TrustManager>(trustManager), SecureRandom())
            }
        }
    }
}
