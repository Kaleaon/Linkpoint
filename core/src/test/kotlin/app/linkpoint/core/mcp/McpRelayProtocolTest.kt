package app.linkpoint.core.mcp

import app.linkpoint.core.awaitStateValue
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
}
