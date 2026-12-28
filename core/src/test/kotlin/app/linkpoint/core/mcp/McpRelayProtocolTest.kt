package app.linkpoint.core.mcp

import app.linkpoint.core.awaitStateValue
import app.linkpoint.core.net.EndpointPolicy
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class McpRelayProtocolTest {

    private class RecordingBridge : McpSessionBridge {
        val executedTools = CopyOnWriteArrayList<Pair<String, JsonObject>>()

        override suspend fun executeTool(toolName: String, arguments: JsonObject): McpExecutionResult {
            executedTools += toolName to arguments
            return McpExecutionResult(text = """{"ok":true,"tool":"$toolName"}""")
        }

        override suspend fun readResource(uri: String): McpExecutionResult = McpExecutionResult(text = """{"uri":"$uri"}""")

        override fun onKillSwitchTriggered() = Unit
    }

    @Test
    fun `rejects raw unenveloped JSON-RPC frames on authenticated relay socket`() {
        val policy = McpPolicyController()
        val bridge = RecordingBridge()
        val token = McpLocalServer.generateBearerToken()

        McpLocalServer(policy = policy, bridge = bridge, bearerToken = token, port = 0).use { server ->
            val rawFrameWithoutToken =
                """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"get_app_state","arguments":{}}}"""
            val rejectedDefault = McpRelayProtocol.handleIncomingRelayFrame(
                rawText = rawFrameWithoutToken,
                server = server,
            )
            assertTrue(rejectedDefault is McpRelayFrameOutcome.Rejected)
            val rejectedExplicit = McpRelayProtocol.handleIncomingRelayFrame(
                rawText = rawFrameWithoutToken,
                server = server,
                allowUnenvelopedOnAuthenticatedSocket = false,
            )
            assertTrue(rejectedExplicit is McpRelayFrameOutcome.Rejected)
            val errJson = Json.parseToJsonElement(
                (rejectedExplicit as McpRelayFrameOutcome.Rejected).errorResponseText!!,
            ).jsonObject
            assertEquals(-32001, errJson["error"]?.jsonObject?.get("code")?.jsonPrimitive?.content?.toInt())

            // Even if bearerToken is mixed into a raw unenveloped JSON-RPC frame, reject when envelopes are enforced
            val rawFrameWithToken =
                """{"jsonrpc":"2.0","id":2,"bearerToken":"$token","method":"tools/call","params":{"name":"get_app_state","arguments":{}}}"""
            val rejectedUnenvelopedWithToken = McpRelayProtocol.handleIncomingRelayFrame(
                rawText = rawFrameWithToken,
                server = server,
                allowUnenvelopedOnAuthenticatedSocket = false,
            )
            assertTrue(rejectedUnenvelopedWithToken is McpRelayFrameOutcome.Rejected)
            assertEquals(0, bridge.executedTools.size)
        }
    }

    @Test
    fun `accepts authenticated envelope frames and rejects missing or wrong envelope bearerToken`() {
        val policy = McpPolicyController()
        val bridge = RecordingBridge()
        val token = McpLocalServer.generateBearerToken()

        McpLocalServer(policy = policy, bridge = bridge, bearerToken = token, port = 0).use { server ->
            val missingTokenEnvelope =
                """{"correlationId":"c0","payload":{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"get_app_state","arguments":{}}}}"""
            assertTrue(
                McpRelayProtocol.handleIncomingRelayFrame(
                    rawText = missingTokenEnvelope,
                    server = server,
                    allowUnenvelopedOnAuthenticatedSocket = false,
                ) is McpRelayFrameOutcome.Rejected,
            )

            val wrongTokenEnvelope =
                """{"bearerToken":"wrong-token-0123456789","correlationId":"c1","payload":{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"get_app_state","arguments":{}}}}"""
            assertTrue(
                McpRelayProtocol.handleIncomingRelayFrame(
                    rawText = wrongTokenEnvelope,
                    server = server,
                    allowUnenvelopedOnAuthenticatedSocket = false,
                ) is McpRelayFrameOutcome.Rejected,
            )
            assertEquals(0, bridge.executedTools.size)

            val validEnvelope =
                """{"bearerToken":"$token","clientName":"CloudAgent","correlationId":"c2","payload":{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"get_app_state","arguments":{}}}}"""
            val accepted = McpRelayProtocol.handleIncomingRelayFrame(
                rawText = validEnvelope,
                server = server,
                allowUnenvelopedOnAuthenticatedSocket = false,
            )
            assertTrue(accepted is McpRelayFrameOutcome.ReplyText)
            val reply = Json.parseToJsonElement((accepted as McpRelayFrameOutcome.ReplyText).text).jsonObject
            assertEquals("mcp_response", reply["type"]?.jsonPrimitive?.content)
            assertEquals("c2", reply["correlationId"]?.jsonPrimitive?.content)
            assertEquals(1, bridge.executedTools.size)
            assertEquals("get_app_state", bridge.executedTools.first().first)
        }
    }

    @Test
    fun `marks relay-supplied clientName as untrusted in approval prompts and audit logs`() {
        val policy = McpPolicyController(approvalTimeoutMs = 5_000L)
        val bridge = RecordingBridge()
        val token = McpLocalServer.generateBearerToken()

        McpLocalServer(policy = policy, bridge = bridge, bearerToken = token, port = 0).use { server ->
            val exec = Executors.newSingleThreadExecutor()
            try {
                val spoofedEnvelope =
                    """{"bearerToken":"$token","clientName":"Trusted Local\nSystem","correlationId":"c3","payload":{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"send_local_chat","arguments":{"message":"hi"}}}}"""
                val future = exec.submit<McpRelayFrameOutcome> {
                    McpRelayProtocol.handleIncomingRelayFrame(
                        rawText = spoofedEnvelope,
                        server = server,
                        allowUnenvelopedOnAuthenticatedSocket = false,
                    )
                }

                val pending = runBlocking {
                    policy.pendingApprovals.awaitStateValue(timeoutMs = 3_000L, what = "pending approval prompt") {
                        it.firstOrNull()
                    }
                }
                assertTrue(
                    "Relay-supplied clientName must be marked untrusted, got: ${pending.clientName}",
                    McpRelayProtocol.isUntrustedRelayClientName(pending.clientName),
                )
                assertFalse("Control characters must be stripped", pending.clientName.contains('\n'))
                assertEquals("Relay (untrusted: Trusted Local System)", pending.clientName)

                policy.resolveApproval(pending.id, McpApprovalChoice.DENY)
                val outcome = future.get(3, TimeUnit.SECONDS)
                assertTrue(outcome is McpRelayFrameOutcome.ReplyText)

                val audit = policy.auditLog.value.firstOrNull { it.action == "send_local_chat" }
                assertNotNull(audit)
                assertEquals("Relay (untrusted: Trusted Local System)", audit!!.clientName)
            } finally {
                exec.shutdownNow()
            }
        }
    }

    @Test
    fun `marks default relay clientName as untrusted when clientName is omitted`() {
        val formatted = McpRelayProtocol.formatRelayClientName(null, "Internet WSS Relay")
        assertEquals("Internet WSS Relay (untrusted)", formatted)
        assertTrue(McpRelayProtocol.isUntrustedRelayClientName(formatted))
    }

    @Test
    fun `validateRelayUrl rejects non-public and metadata targets under default PUBLIC_ONLY policy`() {
        val nonPublicTargets = listOf(
            "wss://127.0.0.1:8443/relay",
            "ws://127.0.0.1:8443/relay",
            "wss://localhost:8443/relay",
            "ws://localhost:8443/relay",
            "wss://[::1]:8443/relay",
            "wss://10.0.2.2/relay",
            "wss://10.0.0.1/relay",
            "wss://172.16.0.1/relay",
            "wss://192.168.1.1/relay",
            "wss://100.64.0.1/relay",
            "wss://169.254.169.254/relay",
            "wss://metadata.google.internal/relay",
            "wss://[::ffff:169.254.169.254]/relay",
            "wss://[fe80::1]/relay",
            "wss://[fd00::1]/relay",
        )
        for (url in nonPublicTargets) {
            val validation = McpRelayProtocol.validateRelayUrl(url)
            assertTrue("Expected Invalid under PUBLIC_ONLY for $url, got $validation", validation is McpUrlValidation.Invalid)
        }

        val publicValid = McpRelayProtocol.validateRelayUrl("wss://relay.example.com/relay")
        assertTrue("Expected Valid for public wss:// relay, got $publicValid", publicValid is McpUrlValidation.Valid)
    }

    @Test
    fun `validateRelayUrl permits loopback ws and wss only under ALLOW_LOCAL while keeping metadata hosts blocked`() {
        val localWs = McpRelayProtocol.validateRelayUrl("ws://127.0.0.1:8443/relay", EndpointPolicy.ALLOW_LOCAL)
        assertTrue("Expected loopback ws:// valid under ALLOW_LOCAL, got $localWs", localWs is McpUrlValidation.Valid)

        val localWss = McpRelayProtocol.validateRelayUrl("wss://127.0.0.1:8443/relay", EndpointPolicy.ALLOW_LOCAL)
        assertTrue("Expected loopback wss:// valid under ALLOW_LOCAL, got $localWss", localWss is McpUrlValidation.Valid)

        val nonLoopbackWs = McpRelayProtocol.validateRelayUrl("ws://192.168.1.1/relay", EndpointPolicy.ALLOW_LOCAL)
        assertTrue("Expected non-loopback ws:// rejected even under ALLOW_LOCAL", nonLoopbackWs is McpUrlValidation.Invalid)

        val publicWs = McpRelayProtocol.validateRelayUrl("ws://relay.example.com/relay", EndpointPolicy.ALLOW_LOCAL)
        assertTrue("Expected public cleartext ws:// rejected even under ALLOW_LOCAL", publicWs is McpUrlValidation.Invalid)

        val metadataHost = McpRelayProtocol.validateRelayUrl("wss://metadata.google.internal/relay", EndpointPolicy.ALLOW_LOCAL)
        assertTrue("Expected cloud metadata host blocked even under ALLOW_LOCAL", metadataHost is McpUrlValidation.Invalid)

        val metadataIp = McpRelayProtocol.validateRelayUrl("wss://169.254.169.254/relay", EndpointPolicy.ALLOW_LOCAL)
        assertTrue("Expected link-local metadata IP blocked even under ALLOW_LOCAL", metadataIp is McpUrlValidation.Invalid)
    }

    @Test
    fun `url validation failures carry a typed reason kind with the English seam intact`() {
        fun kindOf(validation: McpUrlValidation): McpUrlValidationReason? {
            assertTrue("Expected Invalid, got $validation", validation is McpUrlValidation.Invalid)
            return (validation as McpUrlValidation.Invalid).kind
        }
        assertEquals(McpUrlValidationReason.RELAY_EMPTY, kindOf(McpRelayProtocol.validateRelayUrl("")))
        assertEquals(McpUrlValidationReason.RELAY_SCHEME, kindOf(McpRelayProtocol.validateRelayUrl("https://relay.example.com")))
        assertEquals(
            McpUrlValidationReason.RELAY_CREDENTIALS,
            kindOf(McpRelayProtocol.validateRelayUrl("wss://user:pass@relay.example.com")),
        )
        assertEquals(
            McpUrlValidationReason.RELAY_PLAIN_WS,
            kindOf(McpRelayProtocol.validateRelayUrl("ws://relay.example.com/mcp")),
        )
        assertEquals(
            McpUrlValidationReason.BLOCKED_METADATA_HOST,
            kindOf(McpRelayProtocol.validateRelayUrl("wss://169.254.169.254/relay")),
        )
        val blocked = McpRelayProtocol.validateRelayUrl("wss://127.0.0.1:8443/relay")
        assertEquals(McpUrlValidationReason.BLOCKED_NON_PUBLIC_HOST, kindOf(blocked))
        assertTrue((blocked as McpUrlValidation.Invalid).detail!!.contains("127.0.0.1"))
        assertEquals(McpUrlValidationReason.PUBLIC_EMPTY, kindOf(McpRelayProtocol.validatePublicEndpointUrl("")))
        assertEquals(
            McpUrlValidationReason.PUBLIC_SCHEME,
            kindOf(McpRelayProtocol.validatePublicEndpointUrl("ftp://mcp.example.com")),
        )
        assertEquals(
            McpUrlValidationReason.PUBLIC_PLAIN_HTTP,
            kindOf(McpRelayProtocol.validatePublicEndpointUrl("http://mcp.example.com")),
        )
        assertEquals(
            "Enter a wss:// WebSocket relay URL.",
            (McpRelayProtocol.validateRelayUrl("") as McpUrlValidation.Invalid).reason,
        )
    }
}
