package app.linkpoint.core

import app.linkpoint.core.mcp.McpAccessScope
import app.linkpoint.core.mcp.McpApprovalChoice
import app.linkpoint.core.mcp.McpAuditDecision
import app.linkpoint.core.mcp.McpCatalog
import app.linkpoint.core.mcp.McpExecutionResult
import app.linkpoint.core.mcp.McpLocalServer
import app.linkpoint.core.mcp.McpPolicyController
import app.linkpoint.core.mcp.McpRelayProtocol
import app.linkpoint.core.mcp.McpSessionBridge
import app.linkpoint.core.mcp.McpToolPermission
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.BufferedInputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Collections
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

class McpServerAndPolicyTest {
    private class FakeBridge : McpSessionBridge {
        val executedTools = CopyOnWriteArrayList<Pair<String, JsonObject>>()
        val killCount = AtomicInteger(0)

        override suspend fun executeTool(
            toolName: String,
            arguments: JsonObject,
        ): McpExecutionResult {
            executedTools += toolName to arguments
            return McpExecutionResult(text = "{\"ok\":true,\"tool\":\"$toolName\"}")
        }

        override suspend fun readResource(uri: String): McpExecutionResult = McpExecutionResult(text = "{\"uri\":\"$uri\",\"status\":\"CONNECTED\"}")

        override fun onKillSwitchTriggered() {
            killCount.incrementAndGet()
        }
    }

    private data class RawHttpResponse(
        val statusCode: Int,
        val body: String,
    )

    /**
     * Raw HTTP/1.1 client over `java.net.Socket` so security headers (`Origin`, `Host`)
     * are transmitted verbatim on the wire without JDK `HttpURLConnection` header stripping.
     */
    private fun postMcpRaw(
        port: Int,
        body: String,
        token: String? = null,
        hostHeader: String = "127.0.0.1:$port",
        originHeader: String? = null,
    ): RawHttpResponse {
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        Socket("127.0.0.1", port).use { sock ->
            sock.soTimeout = 5000
            val req =
                buildString {
                    append("POST /mcp HTTP/1.1\r\n")
                    append("Host: ").append(hostHeader).append("\r\n")
                    append("Content-Type: application/json\r\n")
                    append("Content-Length: ").append(bodyBytes.size).append("\r\n")
                    if (token != null) {
                        append("Authorization: Bearer ").append(token).append("\r\n")
                    }
                    if (originHeader != null) {
                        append("Origin: ").append(originHeader).append("\r\n")
                    }
                    append("Connection: close\r\n\r\n")
                }
            sock.getOutputStream().write(req.toByteArray(Charsets.UTF_8))
            sock.getOutputStream().write(bodyBytes)
            sock.getOutputStream().flush()

            val raw = BufferedInputStream(sock.getInputStream()).readBytes().toString(Charsets.UTF_8)
            val splitIdx = raw.indexOf("\r\n\r\n")
            val head = if (splitIdx >= 0) raw.substring(0, splitIdx) else raw
            val responseBody = if (splitIdx >= 0) raw.substring(splitIdx + 4) else ""
            val statusLine = head.lineSequence().firstOrNull().orEmpty()
            val code = statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: 0
            return RawHttpResponse(code, responseBody)
        }
    }

    @Test
    fun `rejects missing or invalid bearer token with 401 and blocks DNS rebinding headers with 403`() {
        val policy = McpPolicyController()
        val bridge = FakeBridge()
        val token = McpLocalServer.generateBearerToken()

        McpLocalServer(policy = policy, bridge = bridge, bearerToken = token, port = 0).start().use { server ->
            val port = server.endpoint.port
            val initBody =
                """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"clientInfo":{"name":"TestClient"}}}"""

            // Missing auth -> 401
            val noAuth = postMcpRaw(port = port, body = initBody, token = null)
            assertEquals(401, noAuth.statusCode)

            // Wrong auth -> 401
            val badAuth = postMcpRaw(port = port, body = initBody, token = "wrong-token-0123456789abcdef")
            assertEquals(401, badAuth.statusCode)

            // Evil Origin header -> 403
            val evilOrigin =
                postMcpRaw(
                    port = port,
                    body = initBody,
                    token = token,
                    originHeader = "https://evil.example.com",
                )
            assertEquals(403, evilOrigin.statusCode)

            // Evil Host header -> 403
            val evilHost =
                postMcpRaw(
                    port = port,
                    body = initBody,
                    token = token,
                    hostHeader = "evil.example.com:$port",
                )
            assertEquals(403, evilHost.statusCode)

            // Valid loopback request -> 200 with protocol 2025-03-26
            val ok = postMcpRaw(port = port, body = initBody, token = token)
            assertEquals(200, ok.statusCode)
            val parsed = Json.parseToJsonElement(ok.body).jsonObject
            assertEquals(
                McpCatalog.PROTOCOL_VERSION,
                parsed["result"]
                    ?.jsonObject
                    ?.get("protocolVersion")
                    ?.jsonPrimitive
                    ?.content,
            )
        }
    }

    @Test
    fun `lists tools resources prompts and executes default-allow read-only tools`() {
        val policy = McpPolicyController()
        val bridge = FakeBridge()
        val token = McpLocalServer.generateBearerToken()

        McpLocalServer(policy = policy, bridge = bridge, bearerToken = token, port = 0).start().use { server ->
            val port = server.endpoint.port

            val toolsResp = postMcpRaw(port, """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""", token)
            assertEquals(200, toolsResp.statusCode)
            val tools =
                Json
                    .parseToJsonElement(toolsResp.body)
                    .jsonObject["result"]!!
                    .jsonObject["tools"]!!
                    .jsonArray
            assertEquals(McpCatalog.TOOLS.size, tools.size)

            val resResp = postMcpRaw(port, """{"jsonrpc":"2.0","id":2,"method":"resources/list"}""", token)
            assertEquals(200, resResp.statusCode)
            val resources =
                Json
                    .parseToJsonElement(
                        resResp.body,
                    ).jsonObject["result"]!!
                    .jsonObject["resources"]!!
                    .jsonArray
            assertEquals(McpCatalog.RESOURCES.size, resources.size)

            val readResp =
                postMcpRaw(
                    port,
                    """{"jsonrpc":"2.0","id":3,"method":"resources/read","params":{"uri":"linkpoint://session/status"}}""",
                    token,
                )
            assertEquals(200, readResp.statusCode)
            assertTrue(readResp.body.contains("CONNECTED"))

            val promptsResp = postMcpRaw(port, """{"jsonrpc":"2.0","id":4,"method":"prompts/list"}""", token)
            assertEquals(200, promptsResp.statusCode)
            assertTrue(promptsResp.body.contains("photo_director"))

            val callResp =
                postMcpRaw(
                    port,
                    """{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"get_avatar_status","arguments":{}}}""",
                    token,
                )
            assertEquals(200, callResp.statusCode)
            assertEquals(1, bridge.executedTools.size)
            assertEquals("get_avatar_status", bridge.executedTools.first().first)
            assertTrue(
                policy.auditLog.value.any {
                    it.action == "get_avatar_status" &&
                        it.decision == McpAuditDecision.ALLOWED
                },
            )
        }
    }

    @Test
    fun `enforces confirmation floor on world-build tools and live approval queue`() {
        val policy = McpPolicyController(approvalTimeoutMs = 5_000L)
        val bridge = FakeBridge()
        val token = McpLocalServer.generateBearerToken()

        // Default OFF for rez_prim; attempting to elevate to ALLOW clamps to ASK
        assertEquals(McpToolPermission.OFF, policy.permissionFor("rez_prim"))
        policy.setPermission("rez_prim", McpToolPermission.ALLOW)
        assertEquals(McpToolPermission.ASK, policy.permissionFor("rez_prim"))

        // Reset back to OFF and verify blocked call never touches bridge
        policy.setPermission("rez_prim", McpToolPermission.OFF)
        McpLocalServer(policy = policy, bridge = bridge, bearerToken = token, port = 0).start().use { server ->
            val port = server.endpoint.port
            val blocked =
                postMcpRaw(
                    port,
                    """{"jsonrpc":"2.0","id":10,"method":"tools/call","params":{"name":"rez_prim","arguments":{"shape":"box"}}}""",
                    token,
                )
            assertEquals(200, blocked.statusCode)
            val resultObj = Json.parseToJsonElement(blocked.body).jsonObject["result"]!!.jsonObject
            assertEquals(true, resultObj["isError"]?.jsonPrimitive?.booleanOrNull)
            assertEquals(0, bridge.executedTools.size)

            // Now test ASK tool (send_local_chat) with async human-in-the-loop Approve Once
            val exec = Executors.newSingleThreadExecutor()
            try {
                val future =
                    exec.submit<RawHttpResponse> {
                        postMcpRaw(
                            port,
                            """{"jsonrpc":"2.0","id":11,"method":"tools/call","params":{"name":"send_local_chat","arguments":{"message":"Hello world"}}}""",
                            token,
                        )
                    }

                // Wait for pending approval card
                val pending =
                    runBlocking {
                        withTimeout(3_000L) {
                            policy.pendingApprovals.first { it.isNotEmpty() }.first()
                        }
                    }
                policy.resolveApproval(pending.id, McpApprovalChoice.APPROVE_ONCE)

                val approvedResp = future.get(3, TimeUnit.SECONDS)
                assertEquals(200, approvedResp.statusCode)
                val approvedObj = Json.parseToJsonElement(approvedResp.body).jsonObject["result"]!!.jsonObject
                assertFalse(approvedObj["isError"]?.jsonPrimitive?.booleanOrNull == true)
                assertEquals(1, bridge.executedTools.size)
                assertEquals("send_local_chat", bridge.executedTools.first().first)
            } finally {
                exec.shutdownNow()
            }
        }
    }

    @Test
    fun `auto-denies timed-out approvals and emergency kill switch halts all actions until re-armed`() {
        // 1. Timeout fail-safe deny
        val shortPolicy = McpPolicyController(approvalTimeoutMs = 150L)
        val bridge = FakeBridge()
        val token = McpLocalServer.generateBearerToken()

        McpLocalServer(policy = shortPolicy, bridge = bridge, bearerToken = token, port = 0).start().use { server ->
            val resp =
                postMcpRaw(
                    server.endpoint.port,
                    """{"jsonrpc":"2.0","id":20,"method":"tools/call","params":{"name":"send_local_chat","arguments":{"message":"Timeout test"}}}""",
                    token,
                )
            assertEquals(200, resp.statusCode)
            val resultObj = Json.parseToJsonElement(resp.body).jsonObject["result"]!!.jsonObject
            assertEquals(true, resultObj["isError"]?.jsonPrimitive?.booleanOrNull)
            assertEquals(0, bridge.executedTools.size)
            assertTrue(shortPolicy.auditLog.value.any { it.decision == McpAuditDecision.TIMED_OUT })
        }

        // 2. Kill switch cancels pending request, triggers bridge hook, blocks further tools until reset
        val policy = McpPolicyController(approvalTimeoutMs = 5_000L)
        McpLocalServer(policy = policy, bridge = bridge, bearerToken = token, port = 0).start().use { server ->
            val port = server.endpoint.port
            val exec = Executors.newSingleThreadExecutor()
            try {
                val future =
                    exec.submit<RawHttpResponse> {
                        postMcpRaw(
                            port,
                            """{"jsonrpc":"2.0","id":21,"method":"tools/call","params":{"name":"walk_to_position","arguments":{"x":140,"y":130}}}""",
                            token,
                        )
                    }
                runBlocking {
                    withTimeout(3_000L) {
                        policy.pendingApprovals.first { it.isNotEmpty() }
                    }
                }
                assertTrue(policy.pendingApprovals.value.isNotEmpty())
                policy.triggerKillSwitch("UnitTest") { bridge.onKillSwitchTriggered() }

                val killedResp = future.get(3, TimeUnit.SECONDS)
                assertEquals(200, killedResp.statusCode)
                assertEquals(1, bridge.killCount.get())
                assertTrue(policy.killSwitchEngaged.value)
                assertEquals(0, bridge.executedTools.size)

                // Even read-only ALLOW tools are blocked while Kill Switch is engaged
                val blockedRead =
                    postMcpRaw(
                        port,
                        """{"jsonrpc":"2.0","id":22,"method":"tools/call","params":{"name":"get_avatar_status","arguments":{}}}""",
                        token,
                    )
                val blockedObj = Json.parseToJsonElement(blockedRead.body).jsonObject["result"]!!.jsonObject
                assertEquals(true, blockedObj["isError"]?.jsonPrimitive?.booleanOrNull)
                assertEquals(0, bridge.executedTools.size)

                // Re-arm -> read-only tools work again
                policy.resetKillSwitch()
                assertFalse(policy.killSwitchEngaged.value)
                val okAgain =
                    postMcpRaw(
                        port,
                        """{"jsonrpc":"2.0","id":23,"method":"tools/call","params":{"name":"get_avatar_status","arguments":{}}}""",
                        token,
                    )
                val okObj = Json.parseToJsonElement(okAgain.body).jsonObject["result"]!!.jsonObject
                assertFalse(okObj["isError"]?.jsonPrimitive?.booleanOrNull == true)
                assertEquals(1, bridge.executedTools.size)
            } finally {
                exec.shutdownNow()
            }
        }
    }

    @Test
    fun `remote public mode allows allowlisted tunnel host and rate-limits auth brute force`() {
        val policy = McpPolicyController()
        val bridge = FakeBridge()
        val token = McpLocalServer.generateBearerToken()
        var nowMs = 1_000_000L

        McpLocalServer(
            policy = policy,
            bridge = bridge,
            bearerToken = token,
            advertisedHost = "127.0.0.1",
            bindAddress = "127.0.0.1",
            port = 0,
            accessScope = app.linkpoint.core.mcp.McpAccessScope.REMOTE_PUBLIC,
            allowedPublicHosts = setOf("mcp.linkpoint.example"),
            publicEndpointUrl = "https://mcp.linkpoint.example/mcp",
            clock = { nowMs },
        ).start().use { server ->
            val port = server.endpoint.port
            assertEquals("https://mcp.linkpoint.example/mcp", server.endpoint.mcpUrl)

            // Allowlisted public Host header succeeds
            val allowedInit =
                postMcpRaw(
                    port = port,
                    body =
                    """{"jsonrpc":"2.0","id":30,"method":"initialize",""" +
                        """"params":{"clientInfo":{"name":"RemoteClient"}}}""",
                    token = token,
                    hostHeader = "mcp.linkpoint.example",
                    originHeader = "https://mcp.linkpoint.example",
                )
            assertEquals(200, allowedInit.statusCode)

            // Unlisted host still blocked with 403
            val blockedHost =
                postMcpRaw(
                    port = port,
                    body = """{"jsonrpc":"2.0","id":31,"method":"initialize"}""",
                    token = token,
                    hostHeader = "attacker.example",
                )
            assertEquals(403, blockedHost.statusCode)

            // 5 invalid Bearer attempts trigger 429 rate-limit even for valid token until cooldown expires
            repeat(5) {
                val fail =
                    postMcpRaw(
                        port,
                        """{"jsonrpc":"2.0","id":32,"method":"tools/list"}""",
                        "bad-token-0123456789abcdef",
                    )
                assertEquals(401, fail.statusCode)
            }
            val lockedOut = postMcpRaw(port, """{"jsonrpc":"2.0","id":33,"method":"tools/list"}""", token)
            assertEquals(429, lockedOut.statusCode)

            // Advance fake clock past 60s lockout -> valid token works again
            nowMs += 65_000L
            val unlocked = postMcpRaw(port, """{"jsonrpc":"2.0","id":34,"method":"tools/list"}""", token)
            assertEquals(200, unlocked.statusCode)
        }
    }

    @Test
    fun `validates relay and public URLs safely and routes authenticated WSS relay frames`() {
        val wsPublic =
            app.linkpoint.core.mcp.McpRelayProtocol
                .validateRelayUrl("ws://relay.example.com/mcp")
        assertTrue(wsPublic is app.linkpoint.core.mcp.McpUrlValidation.Invalid)

        val metaUrl =
            app.linkpoint.core.mcp.McpRelayProtocol.validatePublicEndpointUrl(
                "https://169.254.169.254/latest",
            )
        assertTrue(metaUrl is app.linkpoint.core.mcp.McpUrlValidation.Invalid)

        val userInfoUrl =
            app.linkpoint.core.mcp.McpRelayProtocol.validateRelayUrl(
                "wss://user:pass@relay.example.com/ws",
            )
        assertTrue(userInfoUrl is app.linkpoint.core.mcp.McpUrlValidation.Invalid)

        val normalizedPublic =
            app.linkpoint.core.mcp.McpRelayProtocol.validatePublicEndpointUrl(
                "https://my-phone.example.org",
            )
        assertTrue(normalizedPublic is app.linkpoint.core.mcp.McpUrlValidation.Valid)
        assertEquals(
            "https://my-phone.example.org/mcp",
            (normalizedPublic as app.linkpoint.core.mcp.McpUrlValidation.Valid).normalizedUrl,
        )

        val policy = McpPolicyController()
        val bridge = FakeBridge()
        val token = McpLocalServer.generateBearerToken()
        McpLocalServer(policy = policy, bridge = bridge, bearerToken = token, port = 0).start().use { server ->
            // Ping -> pong
            val pingOut =
                app.linkpoint.core.mcp.McpRelayProtocol.handleIncomingRelayFrame(
                    """{"type":"ping"}""",
                    server,
                )
            assertTrue(pingOut is app.linkpoint.core.mcp.McpRelayFrameOutcome.ReplyText)
            assertTrue((pingOut as app.linkpoint.core.mcp.McpRelayFrameOutcome.ReplyText).text.contains("pong"))

            // Invalid bearerToken in envelope -> Rejected & bridge untouched
            val badEnvelope =
                """{"bearerToken":"wrong-token","correlationId":"c1","payload":""" +
                    """{"jsonrpc":"2.0","id":1,"method":"tools/call",""" +
                    """"params":{"name":"get_app_state","arguments":{}}}}"""
            val rejected =
                app.linkpoint.core.mcp.McpRelayProtocol
                    .handleIncomingRelayFrame(badEnvelope, server)
            assertTrue(rejected is app.linkpoint.core.mcp.McpRelayFrameOutcome.Rejected)
            assertEquals(0, bridge.executedTools.size)

            // Valid bearerToken in envelope -> executes tool & wraps mcp_response with correlationId
            val goodEnvelope =
                """{"bearerToken":"$token","clientName":"CloudAgent","correlationId":"c2","payload":""" +
                    """{"jsonrpc":"2.0","id":2,"method":"tools/call",""" +
                    """"params":{"name":"get_app_state","arguments":{}}}}"""
            val accepted =
                app.linkpoint.core.mcp.McpRelayProtocol
                    .handleIncomingRelayFrame(goodEnvelope, server)
            assertTrue(accepted is app.linkpoint.core.mcp.McpRelayFrameOutcome.ReplyText)
            val replyJson =
                Json
                    .parseToJsonElement(
                        (accepted as app.linkpoint.core.mcp.McpRelayFrameOutcome.ReplyText).text,
                    ).jsonObject
            assertEquals("mcp_response", replyJson["type"]?.jsonPrimitive?.content)
            assertEquals("c2", replyJson["correlationId"]?.jsonPrimitive?.content)
            assertEquals(1, bridge.executedTools.size)
            assertEquals("get_app_state", bridge.executedTools.first().first)
        }
    }

    @Test
    fun `permission profiles apply full app test mode while clamping world build and redacting audit secrets`() {
        val policy = McpPolicyController()
        policy.applyPermissionProfile(app.linkpoint.core.mcp.McpPermissionProfile.FULL_APP_TEST)

        assertEquals(McpToolPermission.ALLOW, policy.permissionFor("navigate_app"))
        assertEquals(McpToolPermission.ALLOW, policy.permissionFor("manage_session"))
        assertEquals(McpToolPermission.ALLOW, policy.permissionFor("run_app_test_suite"))
        // World Building confirmation floor must remain clamped to ASK even in full test mode
        assertEquals(McpToolPermission.ASK, policy.permissionFor("rez_prim"))
        assertEquals(McpToolPermission.ASK, policy.permissionFor("rename_object"))

        // Verify password arguments are redacted in audit summaries
        runBlocking {
            val bridge = FakeBridge()
            policy.authorizeAndExecuteTool(
                clientName = "QA",
                toolName = "manage_session",
                arguments =
                kotlinx.serialization.json.buildJsonObject {
                    put("action", kotlinx.serialization.json.JsonPrimitive("login_credentials"))
                    put("password", kotlinx.serialization.json.JsonPrimitive("SuperSecretPassword123"))
                },
                bridge = bridge,
            )
            val entry = policy.auditLog.value.first { it.action == "manage_session" }
            assertFalse("Password leaked in audit log!", entry.summary.contains("SuperSecretPassword123"))
            assertTrue(entry.summary.contains("password=[REDACTED]"))
        }

        // Verify McpExecutionResult image attachment serializes as MCP image content block
        val imageBridge =
            object : McpSessionBridge {
                override suspend fun executeTool(
                    toolName: String,
                    arguments: JsonObject,
                ): McpExecutionResult = McpExecutionResult(
                    text = "{\"captured\":true}",
                    imageBase64 = "AQIDBA==",
                    imageMimeType = "image/jpeg",
                )

                override suspend fun readResource(uri: String) = McpExecutionResult(text = "{}")

                override fun onKillSwitchTriggered() = Unit
            }
        val token = McpLocalServer.generateBearerToken()
        McpLocalServer(policy = policy, bridge = imageBridge, bearerToken = token, port = 0).start().use { server ->
            val resp =
                postMcpRaw(
                    server.endpoint.port,
                    """{"jsonrpc":"2.0","id":40,"method":"tools/call","params":{"name":"capture_viewport_and_scene","arguments":{}}}""",
                    token,
                )
            assertEquals(200, resp.statusCode)
            val content =
                Json
                    .parseToJsonElement(resp.body)
                    .jsonObject["result"]!!
                    .jsonObject["content"]!!
                    .jsonArray
            assertEquals(2, content.size)
            assertEquals("text", content[0].jsonObject["type"]?.jsonPrimitive?.content)
            assertEquals("image", content[1].jsonObject["type"]?.jsonPrimitive?.content)
            assertEquals("AQIDBA==", content[1].jsonObject["data"]?.jsonPrimitive?.content)
            assertEquals("image/jpeg", content[1].jsonObject["mimeType"]?.jsonPrimitive?.content)
        }
    }

    private fun postMcpRawToHost(
        host: String,
        port: Int,
        body: String,
        token: String,
        hostHeader: String = "$host:$port",
    ): RawHttpResponse {
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        Socket(host, port).use { sock ->
            sock.soTimeout = 3000
            val req =
                buildString {
                    append("POST /mcp HTTP/1.1\r\n")
                    append("Host: ").append(hostHeader).append("\r\n")
                    append("Content-Type: application/json\r\n")
                    append("Content-Length: ").append(bodyBytes.size).append("\r\n")
                    append("Authorization: Bearer ").append(token).append("\r\n")
                    append("Connection: close\r\n\r\n")
                }
            sock.getOutputStream().write(req.toByteArray(Charsets.UTF_8))
            sock.getOutputStream().write(bodyBytes)
            sock.getOutputStream().flush()

            val raw = BufferedInputStream(sock.getInputStream()).readBytes().toString(Charsets.UTF_8)
            val splitIdx = raw.indexOf("\r\n\r\n")
            val head = if (splitIdx >= 0) raw.substring(0, splitIdx) else raw
            val responseBody = if (splitIdx >= 0) raw.substring(splitIdx + 4) else ""
            val statusLine = head.lineSequence().firstOrNull().orEmpty()
            val code = statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: 0
            return RawHttpResponse(code, responseBody)
        }
    }

    private fun postMcpTlsPinned(
        host: String,
        port: Int,
        body: String,
        token: String,
        expectedSha256Fingerprint: String,
        hostHeader: String = "$host:$port",
    ): Pair<RawHttpResponse, X509Certificate> {
        var capturedCert: X509Certificate? = null
        val pinningTm =
            object : X509TrustManager {
                override fun checkClientTrusted(
                    chain: Array<X509Certificate>?,
                    authType: String?,
                ) = Unit

                override fun checkServerTrusted(
                    chain: Array<X509Certificate>?,
                    authType: String?,
                ) {
                    val leaf = chain?.firstOrNull() ?: throw SecurityException("Missing server certificate")
                    val digest = MessageDigest.getInstance("SHA-256").digest(leaf.encoded)
                    val actualFp = digest.joinToString(":") { b -> "%02X".format(Locale.US, b.toInt() and 0xFF) }
                    if (actualFp != expectedSha256Fingerprint) {
                        throw SecurityException(
                            "Fingerprint mismatch: expected $expectedSha256Fingerprint, got $actualFp",
                        )
                    }
                    capturedCert = leaf
                }

                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
        val sslCtx =
            SSLContext.getInstance("TLS").apply {
                init(null, arrayOf(pinningTm), SecureRandom())
            }
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        (sslCtx.socketFactory.createSocket(host, port) as SSLSocket).use { sock ->
            sock.soTimeout = 5000
            sock.startHandshake()
            val req =
                buildString {
                    append("POST /mcp HTTP/1.1\r\n")
                    append("Host: ").append(hostHeader).append("\r\n")
                    append("Content-Type: application/json\r\n")
                    append("Content-Length: ").append(bodyBytes.size).append("\r\n")
                    append("Authorization: Bearer ").append(token).append("\r\n")
                    append("Connection: close\r\n\r\n")
                }
            sock.getOutputStream().write(req.toByteArray(Charsets.UTF_8))
            sock.getOutputStream().write(bodyBytes)
            sock.getOutputStream().flush()

            val raw = BufferedInputStream(sock.getInputStream()).readBytes().toString(Charsets.UTF_8)
            val splitIdx = raw.indexOf("\r\n\r\n")
            val head = if (splitIdx >= 0) raw.substring(0, splitIdx) else raw
            val responseBody = if (splitIdx >= 0) raw.substring(splitIdx + 4) else ""
            val statusLine = head.lineSequence().firstOrNull().orEmpty()
            val code = statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: 0
            return RawHttpResponse(code, responseBody) to checkNotNull(capturedCert)
        }
    }

    private fun findLivePrivateLanIpv4(): String? {
        val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
        return Collections
            .list(ifaces)
            .filter { it.isUp && !it.isLoopback && !it.isVirtual }
            .flatMap { Collections.list(it.inetAddresses) }
            .filterIsInstance<Inet4Address>()
            .mapNotNull { it.hostAddress }
            .firstOrNull { McpRelayProtocol.isPrivateLanIpv4(it) }
    }

    private fun assertRejectsStart(
        bindAddress: String,
        advertisedHost: String,
        scope: McpAccessScope,
    ) {
        val server =
            McpLocalServer(
                policy = McpPolicyController(),
                bridge = FakeBridge(),
                bearerToken = McpLocalServer.generateBearerToken(),
                advertisedHost = advertisedHost,
                bindAddress = bindAddress,
                port = 0,
                accessScope = scope,
            )
        try {
            server.start().close()
            fail(
                "Expected McpLocalServer.start() to reject bindAddress=$bindAddress advertisedHost=$advertisedHost scope=$scope",
            )
        } catch (_: IllegalArgumentException) {
            // Expected
        }
    }

    @Test
    fun `rejects wildcard 0_0_0_0 bind in REMOTE_PUBLIC and enforces scope-specific bind addresses`() {
        // Wildcard addresses are prohibited in every scope
        for (scope in McpAccessScope.entries) {
            assertRejectsStart("0.0.0.0", "127.0.0.1", scope)
            assertRejectsStart("::", "127.0.0.1", scope)
        }

        // REMOTE_PUBLIC, LOOPBACK, INTERNET_RELAY must bind strictly to loopback
        assertRejectsStart("192.168.1.50", "192.168.1.50", McpAccessScope.REMOTE_PUBLIC)
        assertRejectsStart("192.168.1.50", "192.168.1.50", McpAccessScope.LOOPBACK)
        assertRejectsStart("192.168.1.50", "192.168.1.50", McpAccessScope.INTERNET_RELAY)

        // LAN must bind strictly to a private RFC-1918 IPv4 matching advertisedHost
        assertRejectsStart("127.0.0.1", "127.0.0.1", McpAccessScope.LAN)
        assertRejectsStart("8.8.8.8", "8.8.8.8", McpAccessScope.LAN)
        assertRejectsStart("192.168.1.50", "127.0.0.1", McpAccessScope.LAN)
        assertRejectsStart("192.168.1.50", "192.168.1.51", McpAccessScope.LAN)

        // Host header check must not fall back to allowing arbitrary LAN IPs via 0.0.0.0
        assertFalse(
            McpLocalServer.isAllowedHostHeader(
                hostHeader = "192.168.1.99:8765",
                advertisedHost = "192.168.1.50",
                bindAddress = "0.0.0.0",
                scope = McpAccessScope.LAN,
            ),
        )
        assertTrue(
            McpLocalServer.isAllowedHostHeader(
                hostHeader = "192.168.1.50:8765",
                advertisedHost = "192.168.1.50",
                bindAddress = "192.168.1.50",
                scope = McpAccessScope.LAN,
            ),
        )
    }

    @Test
    fun `rejects plaintext HTTP connections when TLS is required and serves pinned TLS requests`() {
        val policy = McpPolicyController()
        val bridge = FakeBridge()
        val token = McpLocalServer.generateBearerToken()
        val initBody =
            """{"jsonrpc":"2.0","id":50,"method":"initialize","params":{"clientInfo":{"name":"TlsClient"}}}"""

        // 1. Always verify TLS plaintext rejection + pinned TLS handshake on loopback with requireTls=true
        McpLocalServer(
            policy = policy,
            bridge = bridge,
            bearerToken = token,
            port = 0,
            requireTls = true,
        ).start().use { server ->
            val ep = server.endpoint
            assertTrue("TLS must be enabled", ep.tlsEnabled)
            assertTrue("Endpoint URL must use https://", ep.mcpUrl.startsWith("https://127.0.0.1:"))
            val fp = ep.tlsCertSha256Fingerprint
            assertNotNull("TLS SHA-256 fingerprint must be exposed", fp)
            assertEquals(95, fp!!.length) // 32 hex pairs + 31 colons

            // Plaintext HTTP over raw TCP socket must be rejected (no HTTP 200)
            val plaintextStatus =
                runCatching {
                    postMcpRawToHost("127.0.0.1", ep.port, initBody, token).statusCode
                }.getOrDefault(0)
            assertEquals("Plaintext HTTP must be rejected on TLS socket", 0, plaintextStatus)

            // Pinned TLS request succeeds
            val (tlsResp, peerCert) = postMcpTlsPinned("127.0.0.1", ep.port, initBody, token, fp)
            assertEquals(200, tlsResp.statusCode)
            assertTrue(tlsResp.body.contains(McpCatalog.PROTOCOL_VERSION))
            val sanIps =
                peerCert.subjectAlternativeNames
                    ?.filter { it[0] == 7 }
                    ?.map { it[1].toString() }
                    .orEmpty()
            assertTrue("Certificate SAN must include 127.0.0.1, got $sanIps", "127.0.0.1" in sanIps)
        }

        // 2. When a live private RFC-1918 IPv4 interface exists, verify LAN mode binds strictly to it with mandatory TLS
        val lanIp = findLivePrivateLanIpv4()
        if (lanIp != null) {
            McpLocalServer(
                policy = policy,
                bridge = bridge,
                bearerToken = token,
                advertisedHost = lanIp,
                bindAddress = lanIp,
                port = 0,
                accessScope = McpAccessScope.LAN,
            ).start().use { server ->
                val ep = server.endpoint
                assertEquals(lanIp, ep.bindAddress)
                assertEquals(lanIp, ep.advertisedHost)
                assertTrue("Non-loopback LAN listener must enforce TLS automatically", ep.tlsEnabled)
                assertEquals("https://$lanIp:${ep.port}/mcp", ep.mcpUrl)
                val fp = checkNotNull(ep.tlsCertSha256Fingerprint)

                // Plaintext HTTP connection to the LAN IPv4 address must be rejected
                val plaintextStatus =
                    runCatching {
                        postMcpRawToHost(lanIp, ep.port, initBody, token).statusCode
                    }.getOrDefault(0)
                assertEquals("Non-loopback plaintext HTTP must be rejected", 0, plaintextStatus)

                // Pinned TLS connection to the LAN IPv4 address succeeds
                val (tlsResp, peerCert) = postMcpTlsPinned(lanIp, ep.port, initBody, token, fp)
                assertEquals(200, tlsResp.statusCode)
                assertTrue(tlsResp.body.contains(McpCatalog.PROTOCOL_VERSION))
                val sanIps =
                    peerCert.subjectAlternativeNames
                        ?.filter { it[0] == 7 }
                        ?.map { it[1].toString() }
                        .orEmpty()
                assertTrue("LAN certificate SAN must include $lanIp, got $sanIps", lanIp in sanIps)
            }
        }
    }

    @Test
    fun `extendApproval extends expiresAtMs 10 times, rejects 11th extension, and still fails closed with TIMED_OUT`() = runBlocking {
        var nowMs = 100_000L
        val policy = McpPolicyController(
            approvalTimeoutMs = 120L,
            clock = { nowMs },
            extensionIncrementMs = 45_000L,
            maxApprovalExtensions = McpPolicyController.MAX_APPROVAL_EXTENSIONS,
        )
        policy.setPermission("rez_prim", McpToolPermission.ASK)
        val bridge = FakeBridge()

        val exec = Executors.newSingleThreadExecutor()
        try {
            val fut = exec.submit<McpExecutionResult> {
                runBlocking {
                    policy.authorizeAndExecuteTool(
                        clientName = "AssistiveClient",
                        toolName = "rez_prim",
                        arguments = JsonObject(emptyMap()),
                        bridge = bridge,
                    )
                }
            }

            val initial = withTimeout(3_000L) {
                policy.pendingApprovals.first { it.isNotEmpty() }.first()
            }
            assertEquals(100_000L + 120L, initial.expiresAtMs)
            assertEquals(0, initial.extensionsUsed)
            assertTrue(initial.canExtend)

            // Extend 10 times (WCAG SCR1: at least 10 extensions)
            var expectedExpiresAt = initial.expiresAtMs
            for (i in 1..10) {
                assertTrue("Extension #$i should succeed", policy.extendApproval(initial.id))
                expectedExpiresAt += 45_000L
                val updated = policy.pendingApprovals.value.first { it.id == initial.id }
                assertEquals(expectedExpiresAt, updated.expiresAtMs)
                assertEquals(i, updated.extensionsUsed)
                assertEquals(i < 10, updated.canExtend)
            }

            // 11th extension must be rejected
            assertFalse("Extension #11 must be rejected after cap", policy.extendApproval(initial.id))
            assertEquals(expectedExpiresAt, policy.pendingApprovals.value.first { it.id == initial.id }.expiresAtMs)

            // Advance fake clock past final deadline so the dynamic deadline loop times out cleanly
            nowMs = expectedExpiresAt + 1L
            val result = fut.get(5, TimeUnit.SECONDS)
            assertTrue("Unattended extended approval must still fail closed", result.isError)
            assertTrue(
                "Audit log must record TIMED_OUT",
                policy.auditLog.value.any { it.action == "rez_prim" && it.decision == McpAuditDecision.TIMED_OUT },
            )
            assertTrue("Timed-out tool must never execute", bridge.executedTools.isEmpty())
            assertTrue("Pending approval queue must be cleared", policy.pendingApprovals.value.isEmpty())
        } finally {
            exec.shutdownNow()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `extendApproval keeps request alive past original deadline and allows late approval`() = runTest {
        val baseNowMs = 100_000L
        val policy = McpPolicyController(
            approvalTimeoutMs = 150L,
            clock = { baseNowMs + testScheduler.currentTime },
            extensionIncrementMs = 500L,
            maxApprovalExtensions = McpPolicyController.MAX_APPROVAL_EXTENSIONS,
        )
        policy.setPermission("rez_prim", McpToolPermission.ASK)
        val bridge = FakeBridge()

        val authDeferred = async {
            policy.authorizeAndExecuteTool(
                clientName = "AssistiveClient",
                toolName = "rez_prim",
                arguments = JsonObject(emptyMap()),
                bridge = bridge,
            )
        }

        runCurrent()
        val pending = policy.pendingApprovals.value.single()
        assertTrue(policy.extendApproval(pending.id))

        // Advance virtual time past the original 150ms deadline while still within the extended 650ms window.
        advanceTimeBy(250L)
        runCurrent()
        assertFalse("Request must still be pending past original deadline", authDeferred.isCompleted)
        assertTrue(policy.resolveApproval(pending.id, McpApprovalChoice.APPROVE_ONCE))

        val result = authDeferred.await()
        assertFalse("Late approval within extended deadline must succeed", result.isError)
        assertEquals(1, bridge.executedTools.size)
        assertTrue(
            policy.auditLog.value.any {
                it.action == "rez_prim" && it.decision == McpAuditDecision.APPROVED_ONCE
            },
        )
    }

    @Test
    fun `setApprovalTimeoutMs clamps to 45s-450s presets and applies to new requests`() = runBlocking {
        val fixedNow = 500_000L
        val policy = McpPolicyController(clock = { fixedNow })
        assertEquals(45_000L, policy.approvalTimeoutMs.value)
        assertEquals(listOf(45_000L, 90_000L, 180_000L, 450_000L), McpPolicyController.APPROVAL_TIMEOUT_PRESETS_MS)

        policy.setApprovalTimeoutMs(10_000L)
        assertEquals(45_000L, policy.approvalTimeoutMs.value)

        policy.setApprovalTimeoutMs(999_000L)
        assertEquals(450_000L, policy.approvalTimeoutMs.value)

        policy.setApprovalTimeoutMs(180_000L)
        assertEquals(180_000L, policy.approvalTimeoutMs.value)

        policy.setPermission("rez_prim", McpToolPermission.ASK)
        val bridge = FakeBridge()
        val exec = Executors.newSingleThreadExecutor()
        try {
            val fut = exec.submit<McpExecutionResult> {
                runBlocking {
                    policy.authorizeAndExecuteTool(
                        clientName = "PresetClient",
                        toolName = "rez_prim",
                        arguments = JsonObject(emptyMap()),
                        bridge = bridge,
                    )
                }
            }
            val pending = withTimeout(3_000L) {
                policy.pendingApprovals.first { it.isNotEmpty() }.first()
            }
            assertEquals(fixedNow + 180_000L, pending.expiresAtMs)
            assertTrue(policy.resolveApproval(pending.id, McpApprovalChoice.DENY))
            val res = fut.get(3, TimeUnit.SECONDS)
            assertTrue(res.isError)
        } finally {
            exec.shutdownNow()
        }
    }

    @Test
    fun `resetSessionState clears session approvals, pending prompts, and audit log while preserving persistent config`() = runBlocking {
        val policy = McpPolicyController(approvalTimeoutMs = 90_000L)
        policy.setPermission("send_local_chat", McpToolPermission.ASK)
        policy.setPermission("walk_to_position", McpToolPermission.ALLOW)
        policy.setApprovalTimeoutMs(180_000L)
        val bridge = FakeBridge()

        assertEquals(0L, policy.currentSessionEpoch())
        assertEquals(0L, policy.sessionEpoch.value)

        // 1. Approve send_local_chat for session on sandbox grid
        val exec = Executors.newSingleThreadExecutor()
        try {
            val firstCall = exec.submit<McpExecutionResult> {
                runBlocking {
                    policy.authorizeAndExecuteTool(
                        clientName = "SandboxAgent",
                        toolName = "send_local_chat",
                        arguments = kotlinx.serialization.json.buildJsonObject {
                            put("message", kotlinx.serialization.json.JsonPrimitive("Sandbox message"))
                        },
                        bridge = bridge,
                    )
                }
            }
            val firstPending = withTimeout(3_000L) {
                policy.pendingApprovals.first { it.isNotEmpty() }.first()
            }
            assertEquals(0L, firstPending.sessionEpoch)
            assertTrue(policy.resolveApproval(firstPending.id, McpApprovalChoice.APPROVE_FOR_SESSION))
            val firstResult = firstCall.get(3, TimeUnit.SECONDS)
            assertFalse(firstResult.isError)
            assertEquals(1, bridge.executedTools.size)
            assertTrue(policy.auditLog.value.isNotEmpty())

            // Subsequent call auto-allows within the same session
            val secondResult = policy.authorizeAndExecuteTool(
                clientName = "SandboxAgent",
                toolName = "send_local_chat",
                arguments = kotlinx.serialization.json.buildJsonObject {
                    put("message", kotlinx.serialization.json.JsonPrimitive("Second sandbox message"))
                },
                bridge = bridge,
            )
            assertFalse(secondResult.isError)
            assertEquals(2, bridge.executedTools.size)

            // Start a new pending approval on rez_prim before grid switch
            policy.setPermission("rez_prim", McpToolPermission.ASK)
            val pendingCall = exec.submit<McpExecutionResult> {
                runBlocking {
                    policy.authorizeAndExecuteTool(
                        clientName = "SandboxAgent",
                        toolName = "rez_prim",
                        arguments = kotlinx.serialization.json.buildJsonObject {
                            put("shape", kotlinx.serialization.json.JsonPrimitive("box"))
                        },
                        bridge = bridge,
                    )
                }
            }
            val pendingBeforeReset = withTimeout(3_000L) {
                policy.pendingApprovals.first { it.isNotEmpty() }.first()
            }
            assertEquals(0L, pendingBeforeReset.sessionEpoch)

            // 2. Switch grid -> resetSessionState(clearAuditLog = true)
            policy.resetSessionState(reason = "grid_switch", clearAuditLog = true)

            val cancelledResult = pendingCall.get(3, TimeUnit.SECONDS)
            assertTrue("Pending approval cancelled by session reset must fail closed", cancelledResult.isError)
            assertEquals(2, bridge.executedTools.size)
            assertEquals(1L, policy.currentSessionEpoch())
            assertEquals(1L, policy.sessionEpoch.value)
            assertTrue("Pending approvals must be empty after reset", policy.pendingApprovals.value.isEmpty())
            assertTrue("Audit log must be cleared when clearAuditLog=true", policy.auditLog.value.isEmpty())
            assertFalse(
                "Session reset must never record a KILLED audit event",
                policy.auditLog.value.any { it.decision == McpAuditDecision.KILLED },
            )

            // Stale resolution/extension attempts must return false
            assertFalse(policy.resolveApproval(pendingBeforeReset.id, McpApprovalChoice.APPROVE_ONCE))
            assertFalse(policy.extendApproval(pendingBeforeReset.id))

            // Persistent user configuration must remain intact
            assertEquals(McpToolPermission.ASK, policy.permissionFor("send_local_chat"))
            assertEquals(McpToolPermission.ALLOW, policy.permissionFor("walk_to_position"))
            assertEquals(180_000L, policy.approvalTimeoutMs.value)
            assertFalse(policy.killSwitchEngaged.value)

            // 3. Previously session-approved tool must prompt again on the new grid with epoch 1
            val mainGridCall = exec.submit<McpExecutionResult> {
                runBlocking {
                    policy.authorizeAndExecuteTool(
                        clientName = "MainGridAgent",
                        toolName = "send_local_chat",
                        arguments = kotlinx.serialization.json.buildJsonObject {
                            put("message", kotlinx.serialization.json.JsonPrimitive("Main grid message"))
                        },
                        bridge = bridge,
                    )
                }
            }
            val mainGridPending = withTimeout(3_000L) {
                policy.pendingApprovals.first { it.isNotEmpty() }.first()
            }
            assertEquals(1L, mainGridPending.sessionEpoch)
            // Stale epoch 0 must be rejected even against a live epoch 1 request
            assertFalse(
                policy.resolveApproval(
                    requestId = mainGridPending.id,
                    choice = McpApprovalChoice.APPROVE_ONCE,
                    expectedSessionEpoch = 0L,
                ),
            )
            assertFalse(
                policy.extendApproval(
                    requestId = mainGridPending.id,
                    expectedSessionEpoch = 0L,
                ),
            )
            // Matching epoch 1 succeeds
            assertTrue(
                policy.resolveApproval(
                    requestId = mainGridPending.id,
                    choice = McpApprovalChoice.DENY,
                    expectedSessionEpoch = 1L,
                ),
            )
            val deniedMainGrid = mainGridCall.get(3, TimeUnit.SECONDS)
            assertTrue(deniedMainGrid.isError)
            assertEquals(2, bridge.executedTools.size)

            // 4. resetSessionState with clearAuditLog = false preserves audit log and engaged Kill Switch
            val auditCountBeforeDisconnect = policy.auditLog.value.size
            assertTrue(auditCountBeforeDisconnect > 0)
            policy.triggerKillSwitch("UnitTest")
            assertTrue(policy.killSwitchEngaged.value)
            policy.resetSessionState(reason = "disconnect_reconnecting", clearAuditLog = false)
            assertEquals(2L, policy.currentSessionEpoch())
            assertTrue("Kill switch must remain engaged across session reset", policy.killSwitchEngaged.value)
            assertTrue(
                "Audit log must be preserved when clearAuditLog=false",
                policy.auditLog.value.size >= auditCountBeforeDisconnect,
            )
        } finally {
            exec.shutdownNow()
        }
    }

    @Test
    fun `in-flight authorizeAndExecuteTool never invokes bridge executeTool after epoch advances`() = runBlocking {
        val policy = McpPolicyController(approvalTimeoutMs = 5_000L)
        policy.setPermission("send_local_chat", McpToolPermission.ASK)
        val bridge = FakeBridge()
        val exec = Executors.newSingleThreadExecutor()
        try {
            val call = exec.submit<McpExecutionResult> {
                runBlocking {
                    policy.authorizeAndExecuteTool(
                        clientName = "RaceAgent",
                        toolName = "send_local_chat",
                        arguments = kotlinx.serialization.json.buildJsonObject {
                            put("message", kotlinx.serialization.json.JsonPrimitive("Should not execute"))
                        },
                        bridge = bridge,
                    )
                }
            }
            val pending = withTimeout(3_000L) {
                policy.pendingApprovals.first { it.isNotEmpty() }.first()
            }
            policy.resetSessionState(reason = "account_switch", clearAuditLog = true)
            assertFalse(policy.resolveApproval(pending.id, McpApprovalChoice.APPROVE_ONCE))
            val result = call.get(3, TimeUnit.SECONDS)
            assertTrue(result.isError)
            assertTrue(bridge.executedTools.isEmpty())
            assertTrue(policy.auditLog.value.isEmpty())
        } finally {
            exec.shutdownNow()
        }
    }
}
