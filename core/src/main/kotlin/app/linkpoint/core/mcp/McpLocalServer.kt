package app.linkpoint.core.mcp

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import javax.net.ssl.SSLSocket
import kotlin.io.encoding.Base64

/** Running endpoint info displayed in the MCP Agent Control Center. */
data class McpServerEndpoint(
    val bindAddress: String,
    val advertisedHost: String,
    val port: Int,
    val scope: McpAccessScope = McpAccessScope.LOOPBACK,
    val publicEndpointUrl: String? = null,
    val tlsEnabled: Boolean = false,
    val tlsCertSha256Fingerprint: String? = null,
) {
    val mcpUrl: String
        get() = when {
            scope == McpAccessScope.REMOTE_PUBLIC && !publicEndpointUrl.isNullOrBlank() -> publicEndpointUrl
            tlsEnabled -> "https://$advertisedHost:$port/mcp"
            else -> "http://$advertisedHost:$port/mcp"
        }
}

/**
 * Pure-JVM embedded **MCP Streamable HTTP (`2025-03-26`) JSON-RPC 2.0** server.
 *
 * Security invariants:
 * - Binds strictly to `127.0.0.1` in loopback / tunnel (`REMOTE_PUBLIC`) / WSS relay modes; never binds wildcard `0.0.0.0`
 * - In `LAN` mode, binds strictly to the resolved private Wi-Fi IPv4 address over TLS (ephemeral self-signed cert + SHA-256 fingerprint)
 * - Plaintext HTTP is permitted only on loopback addresses
 * - Constant-time Bearer token authentication (`MessageDigest.isEqual`)
 * - Per-source-IP brute-force auth rate limiter (`429 Too Many Requests` after repeated failures)
 * - Strict `Host` & `Origin` header validation (no wildcard CORS, blocks DNS rebinding)
 * - Bounded request size (`64 KB`) and bounded thread pool (`8` workers)
 */
class McpLocalServer(
    private val policy: McpPolicyController,
    private val bridge: McpSessionBridge,
    bearerToken: String,
    private val advertisedHost: String = DEFAULT_LOOPBACK_HOST,
    private val bindAddress: String = DEFAULT_LOOPBACK_HOST,
    private val port: Int = DEFAULT_PORT,
    private val accessScope: McpAccessScope = McpAccessScope.LOOPBACK,
    private val allowedPublicHosts: Set<String> = emptySet(),
    private val publicEndpointUrl: String? = null,
    private val requireTls: Boolean = false,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : Closeable {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val tokenBytes: ByteArray = bearerToken.toByteArray(Charsets.UTF_8)
    private val authFailures = ConcurrentHashMap<String, AuthFailureBucket>()

    @Volatile private var running = false

    @Volatile var lastActivityAtMs: Long = clock()
        private set

    @Volatile private var activeTlsIdentity: McpTlsServerIdentity? = null
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var workerPool: ExecutorService? = null

    private data class AuthFailureBucket(
        val failures: Int,
        val blockedUntilMs: Long,
    )

    val endpoint: McpServerEndpoint
        get() = McpServerEndpoint(
            bindAddress = bindAddress,
            advertisedHost = advertisedHost,
            port = serverSocket?.localPort ?: port,
            scope = accessScope,
            publicEndpointUrl = publicEndpointUrl,
            tlsEnabled = activeTlsIdentity != null,
            tlsCertSha256Fingerprint = activeTlsIdentity?.sha256Fingerprint,
        )

    fun start(): McpLocalServer {
        if (running) return this
        require(tokenBytes.size >= 16) { "Bearer token must be at least 16 bytes." }
        val addr = validateAndResolveBindAddress(bindAddress, advertisedHost, accessScope)
        val useTls = requireTls || !addr.isLoopbackAddress
        val tlsIdentity = if (useTls) McpSelfSignedTls.create(addr) else null
        val ss: ServerSocket = if (tlsIdentity != null) {
            tlsIdentity.createServerSocket(port, 32, addr)
        } else {
            ServerSocket(port, 32, addr)
        }
        activeTlsIdentity = tlsIdentity
        serverSocket = ss
        lastActivityAtMs = clock()
        running = true
        val pool = Executors.newFixedThreadPool(MAX_WORKERS) { r ->
            Thread(r, "linkpoint-mcp-worker").apply { isDaemon = true }
        }
        workerPool = pool
        val t = Thread({ acceptLoop(ss, pool) }, "linkpoint-mcp-accept").apply {
            isDaemon = true
            start()
        }
        acceptThread = t
        return this
    }

    override fun close() {
        running = false
        val _ = runCatching { serverSocket?.close() }
        serverSocket = null
        activeTlsIdentity = null
        val _ = runCatching { workerPool?.shutdownNow() }
        workerPool = null
        acceptThread = null
    }

    private fun acceptLoop(ss: ServerSocket, workers: ExecutorService) {
        while (running && !ss.isClosed) {
            try {
                val client = ss.accept()
                workers.execute { handleConnection(client) }
            } catch (_: SocketException) {
                break
            } catch (_: Exception) {
                if (!running) break
            }
        }
    }

    private fun handleConnection(client: Socket) {
        val remoteIp = client.inetAddress?.hostAddress ?: "unknown"
        try {
            client.use { sock ->
                sock.soTimeout = SOCKET_TIMEOUT_MS
                if (sock is SSLSocket) {
                    // Rejects plaintext HTTP clients immediately during the TLS handshake.
                    sock.startHandshake()
                }
                val input = BufferedInputStream(sock.getInputStream())
                val req = readHttpRequest(input) ?: return
                val out = sock.getOutputStream()

                // 1. Anti-DNS-rebinding Host & Origin validation
                val hostHeader = req.headers["host"]
                if (!isAllowedHostHeader(hostHeader, advertisedHost, bindAddress, accessScope, allowedPublicHosts)) {
                    writeHttpResponse(out, 403, "Forbidden", """{"error":"Invalid Host header"}""")
                    return
                }
                val originHeader = req.headers["origin"]
                if (originHeader != null && !isAllowedOriginHeader(originHeader, advertisedHost, allowedPublicHosts)) {
                    writeHttpResponse(out, 403, "Forbidden", """{"error":"Cross-origin access is not permitted"}""")
                    return
                }

                // 2. Per-IP brute-force auth lockout check
                if (isRateLimited(remoteIp)) {
                    writeHttpResponse(
                        out = out,
                        code = 429,
                        reason = "Too Many Requests",
                        body = """{"error":"Too many failed authentication attempts. Retry after cooldown."}""",
                        extraHeaders = mapOf("Retry-After" to (AUTH_LOCKOUT_MS / 1000L).toString()),
                    )
                    return
                }

                // 3. Constant-time Bearer token authentication
                val authHeader = req.headers["authorization"]
                if (!verifyBearerToken(authHeader)) {
                    recordAuthFailure(remoteIp)
                    writeHttpResponse(out, 401, "Unauthorized", """{"error":"Missing or invalid Bearer token"}""")
                    return
                }
                authFailures.remove(remoteIp)

                // 4. Route Streamable HTTP endpoint + authenticated health endpoint
                val path = req.path.substringBefore('?')
                if (path == "/health" && req.method == "GET") {
                    val healthJson = buildJsonObject {
                        put("status", "ok")
                        put("server", McpCatalog.SERVER_NAME)
                        put("version", McpCatalog.SERVER_VERSION)
                        put("protocolVersion", McpCatalog.PROTOCOL_VERSION)
                        put("scope", accessScope.name)
                        put("tlsEnabled", activeTlsIdentity != null)
                        put("killSwitchEngaged", policy.killSwitchEngaged.value)
                    }.toString()
                    writeHttpResponse(out, 200, "OK", healthJson)
                    return
                }

                if (path != "/mcp") {
                    writeHttpResponse(out, 404, "Not Found", """{"error":"Use POST /mcp for MCP JSON-RPC 2.0 requests"}""")
                    return
                }
                if (req.method != "POST") {
                    writeHttpResponse(out, 405, "Method Not Allowed", """{"error":"Use POST /mcp with JSON-RPC 2.0 payload"}""")
                    return
                }
                if (req.bodyTooLarge) {
                    writeHttpResponse(out, 413, "Payload Too Large", """{"error":"Request payload exceeds 64 KB limit"}""")
                    return
                }

                val clientLabel = req.headers["x-mcp-client"]?.trim()?.take(48)?.takeIf { it.isNotEmpty() }
                    ?: req.headers["user-agent"]?.trim()?.take(48)?.takeIf { it.isNotEmpty() }
                    ?: "External MCP Client"

                val responseJson = processJsonRpc(req.body.toString(Charsets.UTF_8), clientLabel)
                if (responseJson == null) {
                    // JSON-RPC Notification: HTTP 202 Accepted with empty body per MCP Streamable HTTP spec.
                    writeHttpResponse(out, 202, "Accepted", "")
                } else {
                    writeHttpResponse(out, 200, "OK", responseJson)
                }
            }
        } catch (_: IOException) {
            // Includes TLS handshake rejection (e.g., plaintext client connecting to TLS socket) and client disconnects.
        }
    }

    private fun isRateLimited(remoteIp: String): Boolean {
        val bucket = authFailures[remoteIp] ?: return false
        val now = clock()
        if (bucket.blockedUntilMs > now) return true
        if (bucket.blockedUntilMs in 1..now) {
            authFailures.remove(remoteIp)
        }
        return false
    }

    private fun recordAuthFailure(remoteIp: String) {
        val now = clock()
        authFailures.compute(remoteIp) { _, prev ->
            val count = (prev?.failures ?: 0) + 1
            val blockedUntil = if (count >= MAX_AUTH_FAILURES) now + AUTH_LOCKOUT_MS else 0L
            AuthFailureBucket(failures = count, blockedUntilMs = blockedUntil)
        }
    }

    internal fun verifyBearerToken(authHeader: String?): Boolean {
        if (authHeader.isNullOrBlank() || !authHeader.startsWith("Bearer ", ignoreCase = false)) return false
        return verifyRawToken(authHeader.substring(7).trim())
    }

    /**
     * Constant-time check verifying whether [candidate] matches this server's local MCP Bearer token.
     * Used by relay transport clients to guarantee the local MCP secret is never reused for relay
     * WebSocket registration headers.
     */
    fun matchesBearerToken(candidate: String?): Boolean = verifyRawToken(candidate)

    internal fun verifyRawToken(rawToken: String?): Boolean {
        if (rawToken.isNullOrBlank()) return false
        val provided = rawToken.trim().toByteArray(Charsets.UTF_8)
        if (provided.size != tokenBytes.size) return false
        return MessageDigest.isEqual(tokenBytes, provided)
    }

    /** Process one JSON-RPC 2.0 request string and return the JSON response string (or null for notifications). */
    fun processJsonRpc(rawBody: String, clientName: String): String? {
        lastActivityAtMs = clock()
        val root = try {
            json.parseToJsonElement(rawBody).jsonObject
        } catch (_: Exception) {
            return errorResponse(JsonNull, -32700, "Parse error: invalid JSON")
        }

        val id: JsonElement? = root["id"]
        val method = root["method"]?.jsonPrimitive?.contentOrNull
        if (method.isNullOrBlank()) {
            return errorResponse(id ?: JsonNull, -32600, "Invalid Request: missing method")
        }
        val params = (root["params"] as? JsonObject) ?: JsonObject(emptyMap())

        // Notifications omit `id` and expect no JSON-RPC response body.
        if (id == null || method.startsWith("notifications/")) {
            return null
        }

        val result: JsonObject = when (method) {
            "initialize" -> handleInitialize()
            "ping" -> buildJsonObject {}
            "tools/list" -> handleToolsList()
            "tools/call" -> handleToolsCall(params, clientName)
            "resources/list" -> handleResourcesList()
            "resources/read" -> handleResourcesRead(params, clientName)
            "prompts/list" -> handlePromptsList()
            "prompts/get" -> handlePromptsGet(params)
            else -> return errorResponse(id, -32601, "Method not found: $method")
        }

        return buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("result", result)
        }.toString()
    }

    private fun handleInitialize(): JsonObject = buildJsonObject {
        put("protocolVersion", McpCatalog.PROTOCOL_VERSION)
        put(
            "capabilities",
            buildJsonObject {
                put("tools", buildJsonObject { put("listChanged", false) })
                put(
                    "resources",
                    buildJsonObject {
                        put("subscribe", false)
                        put("listChanged", false)
                    },
                )
                put("prompts", buildJsonObject { put("listChanged", false) })
            },
        )
        put(
            "serverInfo",
            buildJsonObject {
                put("name", McpCatalog.SERVER_NAME)
                put("version", McpCatalog.SERVER_VERSION)
            },
        )
        put(
            "instructions",
            "Linkpoint Android MCP server (${accessScope.label}). Supports full app control, diagnostics, and automated QA testing. Guarded tools obey user policy, RLVa locks, and the Emergency Kill Switch.",
        )
    }

    private fun handleToolsList(): JsonObject = buildJsonObject {
        put(
            "tools",
            buildJsonArray {
                for (tool in McpCatalog.TOOLS) {
                    val perm = policy.permissionFor(tool.name)
                    add(
                        buildJsonObject {
                            put("name", tool.name)
                            put("description", "[${perm.label}] ${tool.description}")
                            put("inputSchema", tool.inputSchema)
                        },
                    )
                }
            },
        )
    }

    private fun handleToolsCall(params: JsonObject, clientName: String): JsonObject {
        val toolName = params["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val args = (params["arguments"] as? JsonObject) ?: JsonObject(emptyMap())
        val exec = runBlocking {
            policy.authorizeAndExecuteTool(
                clientName = clientName,
                toolName = toolName,
                arguments = args,
                bridge = bridge,
            )
        }
        return buildJsonObject {
            put("isError", exec.isError)
            put(
                "content",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("type", "text")
                            put("text", exec.text)
                        },
                    )
                    if (!exec.imageBase64.isNullOrBlank()) {
                        add(
                            buildJsonObject {
                                put("type", "image")
                                put("data", exec.imageBase64)
                                put("mimeType", exec.imageMimeType ?: "image/jpeg")
                            },
                        )
                    }
                },
            )
        }
    }

    private fun handleResourcesList(): JsonObject = buildJsonObject {
        put(
            "resources",
            buildJsonArray {
                for (r in McpCatalog.RESOURCES) {
                    add(
                        buildJsonObject {
                            put("uri", r.uri)
                            put("name", r.name)
                            put("description", r.description)
                            put("mimeType", r.mimeType)
                        },
                    )
                }
            },
        )
    }

    private fun handleResourcesRead(params: JsonObject, clientName: String): JsonObject {
        val uri = params["uri"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val exec = runBlocking { policy.authorizeAndReadResource(clientName, uri, bridge) }
        return buildJsonObject {
            put(
                "contents",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("uri", uri)
                            put("mimeType", if (exec.isError) "text/plain" else "application/json")
                            put("text", exec.text)
                        },
                    )
                },
            )
        }
    }

    private fun handlePromptsList(): JsonObject = buildJsonObject {
        put(
            "prompts",
            buildJsonArray {
                for (p in McpCatalog.PROMPTS) {
                    add(
                        buildJsonObject {
                            put("name", p.name)
                            put("description", p.description)
                        },
                    )
                }
            },
        )
    }

    private fun handlePromptsGet(params: JsonObject): JsonObject {
        val name = params["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val prompt = McpCatalog.PROMPTS.firstOrNull { it.name == name }
        return buildJsonObject {
            put("description", prompt?.description ?: "Unknown prompt")
            put(
                "messages",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", "user")
                            put(
                                "content",
                                buildJsonObject {
                                    put("type", "text")
                                    put("text", prompt?.templateText ?: "Prompt '$name' was not found.")
                                },
                            )
                        },
                    )
                },
            )
        }
    }

    private fun errorResponse(id: JsonElement, code: Int, message: String): String = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put(
            "error",
            buildJsonObject {
                put("code", code)
                put("message", message)
            },
        )
    }.toString()

    private data class RawHttpRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: ByteArray,
        val bodyTooLarge: Boolean,
    )

    private fun readHttpRequest(input: BufferedInputStream): RawHttpRequest? {
        val requestLine = readLineCrLf(input) ?: return null
        val parts = requestLine.split(' ')
        if (parts.size < 2) return null
        val method = parts[0].uppercase(Locale.US)
        val path = parts[1]

        val headers = LinkedHashMap<String, String>()
        var headerCount = 0
        while (headerCount < 64) {
            val line = readLineCrLf(input) ?: break
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) {
                val key = line.substring(0, colon).trim().lowercase(Locale.US)
                val value = line.substring(colon + 1).trim()
                headers[key] = value
            }
            headerCount++
        }

        val contentLength = headers["content-length"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        if (contentLength > MAX_BODY_BYTES) {
            return RawHttpRequest(method, path, headers, ByteArray(0), bodyTooLarge = true)
        }
        val body = ByteArray(contentLength)
        var read = 0
        while (read < contentLength) {
            val n = input.read(body, read, contentLength - read)
            if (n < 0) break
            read += n
        }
        return RawHttpRequest(method, path, headers, body.copyOf(read), bodyTooLarge = false)
    }

    private fun readLineCrLf(input: BufferedInputStream): String? {
        val out = ByteArrayOutputStream(128)
        var b = input.read()
        if (b < 0) return null
        var count = 0
        while (b >= 0 && count < 4096) {
            if (b == '\n'.code) break
            if (b != '\r'.code) out.write(b)
            count++
            b = input.read()
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun writeHttpResponse(
        out: OutputStream,
        code: Int,
        reason: String,
        body: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 $code $reason\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("Cache-Control: no-store\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            for ((k, v) in extraHeaders) {
                append("$k: $v\r\n")
            }
            append("Connection: close\r\n")
            append("\r\n")
        }
        out.write(header.toByteArray(Charsets.UTF_8))
        if (bytes.isNotEmpty()) out.write(bytes)
        out.flush()
    }

    companion object {
        const val DEFAULT_LOOPBACK_HOST = "127.0.0.1"
        const val DEFAULT_PORT = 8765
        const val MAX_BODY_BYTES = 64 * 1024
        const val MAX_AUTH_FAILURES = 5
        const val AUTH_LOCKOUT_MS = 60_000L
        private const val MAX_WORKERS = 8
        private const val SOCKET_TIMEOUT_MS = 55_000

        /** Cryptographically strong 256-bit URL-safe Bearer token. */
        fun generateBearerToken(): String {
            val bytes = ByteArray(32)
            SecureRandom().nextBytes(bytes)
            return Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode(bytes)
        }

        internal fun validateAndResolveBindAddress(
            bindAddress: String,
            advertisedHost: String,
            scope: McpAccessScope,
        ): InetAddress {
            val trimmedBind = bindAddress.trim()
            require(trimmedBind.isNotEmpty()) { "MCP bindAddress must not be blank." }
            val addr = InetAddress.getByName(trimmedBind)
            require(!addr.isAnyLocalAddress) {
                "Wildcard bind address ($trimmedBind) is prohibited for MCP server."
            }
            when (scope) {
                McpAccessScope.LOOPBACK,
                McpAccessScope.REMOTE_PUBLIC,
                McpAccessScope.INTERNET_RELAY,
                -> require(addr.isLoopbackAddress) {
                    "MCP scope ${scope.name} must bind strictly to a loopback address (127.0.0.1), not $trimmedBind."
                }

                McpAccessScope.LAN -> {
                    require(addr is Inet4Address && McpRelayProtocol.isPrivateLanIpv4(addr.hostAddress ?: "")) {
                        "MCP LAN scope must bind strictly to a private RFC-1918 Wi-Fi IPv4 address, not $trimmedBind."
                    }
                    require(advertisedHost.trim() == addr.hostAddress) {
                        "MCP LAN advertisedHost ($advertisedHost) must match the bound Wi-Fi IPv4 address (${addr.hostAddress})."
                    }
                }
            }
            return addr
        }

        internal fun isAllowedHostHeader(
            hostHeader: String?,
            advertisedHost: String,
            bindAddress: String,
            scope: McpAccessScope = McpAccessScope.LOOPBACK,
            allowedPublicHosts: Set<String> = emptySet(),
        ): Boolean {
            if (hostHeader.isNullOrBlank()) return false
            val hostOnly = stripPort(hostHeader.trim().lowercase(Locale.US))
            val allowed = buildSet {
                add("127.0.0.1")
                add("localhost")
                add("::1")
                add(advertisedHost.lowercase(Locale.US))
                val lowerBind = bindAddress.lowercase(Locale.US)
                if (lowerBind != "0.0.0.0" && lowerBind != "::") add(lowerBind)
                if (scope == McpAccessScope.REMOTE_PUBLIC) {
                    allowedPublicHosts.forEach { add(it.lowercase(Locale.US)) }
                }
            }
            return hostOnly in allowed
        }

        internal fun isAllowedOriginHeader(
            originHeader: String,
            advertisedHost: String,
            allowedPublicHosts: Set<String> = emptySet(),
        ): Boolean {
            val cleaned = originHeader.trim().lowercase(Locale.US)
            if (cleaned == "null") return false
            val afterScheme = when {
                cleaned.startsWith("http://") -> cleaned.removePrefix("http://")
                cleaned.startsWith("https://") -> cleaned.removePrefix("https://")
                else -> return false
            }
            val authority = afterScheme.substringBefore('/')
            val host = stripPort(authority)
            return host == "127.0.0.1" ||
                host == "localhost" ||
                host == "::1" ||
                host == advertisedHost.lowercase(Locale.US) ||
                allowedPublicHosts.any { it.equals(host, ignoreCase = true) }
        }

        private fun stripPort(authority: String): String {
            if (authority.startsWith("[")) {
                return authority.substringAfter('[').substringBefore(']')
            }
            return authority.substringBefore(':')
        }
    }
}
