package app.linkpoint.viewer

import app.linkpoint.core.mcp.McpExecutionResult
import app.linkpoint.core.mcp.McpLocalServer
import app.linkpoint.core.mcp.McpPolicyController
import app.linkpoint.core.mcp.McpSessionBridge
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class McpOkHttpRelayClientTest {

    private class RecordingBridge : McpSessionBridge {
        val executedTools = CopyOnWriteArrayList<Pair<String, JsonObject>>()

        override suspend fun executeTool(toolName: String, arguments: JsonObject): McpExecutionResult {
            executedTools += toolName to arguments
            return McpExecutionResult(text = """{"ok":true,"tool":"$toolName"}""")
        }

        override suspend fun readResource(uri: String): McpExecutionResult =
            McpExecutionResult(text = """{"uri":"$uri"}""")

        override fun onKillSwitchTriggered() = Unit
    }

    private class FakeWebSocket(private val req: Request) : WebSocket {
        val sentMessages = CopyOnWriteArrayList<String>()
        @Volatile var lastMessageLatch: CountDownLatch? = null
        @Volatile var closed = false

        override fun request(): Request = req
        override fun queueSize(): Long = 0L
        override fun send(text: String): Boolean {
            sentMessages += text
            lastMessageLatch?.countDown()
            return true
        }
        override fun send(bytes: ByteString): Boolean = true
        override fun close(code: Int, reason: String?): Boolean {
            closed = true
            return true
        }
        override fun cancel() {
            closed = true
        }
    }

    private class RecordingWebSocketFactory : WebSocket.Factory {
        @Volatile var capturedRequest: Request? = null
        @Volatile var capturedListener: WebSocketListener? = null
        @Volatile var activeSocket: FakeWebSocket? = null

        override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
            capturedRequest = request
            capturedListener = listener
            return FakeWebSocket(request).also { activeSocket = it }
        }
    }

    @Test
    fun `never places mcpBearerToken in WebSocket handshake headers`() {
        val policy = McpPolicyController()
        val bridge = RecordingBridge()
        val mcpBearerToken = McpLocalServer.generateBearerToken()
        val relayRegistrationToken = McpLocalServer.generateBearerToken()
        val factory = RecordingWebSocketFactory()

        McpLocalServer(policy = policy, bridge = bridge, bearerToken = mcpBearerToken, port = 0).use { server ->
            McpOkHttpRelayClient(
                rawRelayUrl = "wss://relay.example.com/mcp-relay",
                relayRegistrationToken = relayRegistrationToken,
                mcpServer = server,
                onStateChanged = {},
                webSocketFactory = factory,
            ).use { relayClient ->
                relayClient.start()

                val request = factory.capturedRequest
                assertNotNull("Expected WebSocket handshake request", request)
                assertEquals("Bearer $relayRegistrationToken", request!!.header("Authorization"))

                // Assert mcpBearerToken does not appear in any handshake header name or value
                for (i in 0 until request.headers.size) {
                    assertFalse(
                        "mcpBearerToken must never appear in handshake header ${request.headers.name(i)}",
                        request.headers.value(i).contains(mcpBearerToken),
                    )
                }
            }
        }
    }

    @Test
    fun `rejects starting relay client when relayRegistrationToken matches mcpBearerToken`() {
        val policy = McpPolicyController()
        val bridge = RecordingBridge()
        val sharedToken = McpLocalServer.generateBearerToken()
        val factory = RecordingWebSocketFactory()
        val states = CopyOnWriteArrayList<McpRelayConnectionState>()

        McpLocalServer(policy = policy, bridge = bridge, bearerToken = sharedToken, port = 0).use { server ->
            McpOkHttpRelayClient(
                rawRelayUrl = "wss://relay.example.com/mcp-relay",
                relayRegistrationToken = sharedToken,
                mcpServer = server,
                onStateChanged = { states += it },
                webSocketFactory = factory,
            ).use { relayClient ->
                assertThrows(IllegalArgumentException::class.java) {
                    relayClient.start()
                }
                assertNull("WebSocket must not be opened when relay token equals mcpBearerToken", factory.capturedRequest)
                assertTrue(states.any { !it.active && !it.connected })
            }
        }
    }

    @Test
    fun `rejects raw unenveloped JSON-RPC frames over relay socket and accepts valid enveloped frames`() {
        val policy = McpPolicyController()
        val bridge = RecordingBridge()
        val mcpBearerToken = McpLocalServer.generateBearerToken()
        val relayRegistrationToken = McpLocalServer.generateBearerToken()
        val factory = RecordingWebSocketFactory()

        McpLocalServer(policy = policy, bridge = bridge, bearerToken = mcpBearerToken, port = 0).use { server ->
            McpOkHttpRelayClient(
                rawRelayUrl = "wss://relay.example.com/mcp-relay",
                relayRegistrationToken = relayRegistrationToken,
                mcpServer = server,
                onStateChanged = {},
                webSocketFactory = factory,
            ).use { relayClient ->
                relayClient.start()

                val socket = factory.activeSocket!!
                val listener = factory.capturedListener!!

                // 1. Raw unenveloped JSON-RPC frame must be rejected and never execute tools
                val rejectLatch = CountDownLatch(1)
                socket.lastMessageLatch = rejectLatch
                listener.onMessage(
                    socket,
                    """{"jsonrpc":"2.0","id":10,"method":"tools/call","params":{"name":"get_app_state","arguments":{}}}""",
                )
                assertTrue("Expected rejection reply on WebSocket", rejectLatch.await(3, TimeUnit.SECONDS))
                val rejectJson = Json.parseToJsonElement(socket.sentMessages.last()).jsonObject
                assertEquals(-32001, rejectJson["error"]?.jsonObject?.get("code")?.jsonPrimitive?.content?.toInt())
                assertEquals(0, bridge.executedTools.size)

                // 2. Valid enveloped frame with mcpBearerToken must execute and reply with correlationId
                val okLatch = CountDownLatch(1)
                socket.lastMessageLatch = okLatch
                listener.onMessage(
                    socket,
                    """{"bearerToken":"$mcpBearerToken","clientName":"RemoteAgent","correlationId":"req-1","payload":{"jsonrpc":"2.0","id":11,"method":"tools/call","params":{"name":"get_app_state","arguments":{}}}}""",
                )
                assertTrue("Expected mcp_response reply on WebSocket", okLatch.await(3, TimeUnit.SECONDS))
                val replyJson = Json.parseToJsonElement(socket.sentMessages.last()).jsonObject
                assertEquals("mcp_response", replyJson["type"]?.jsonPrimitive?.content)
                assertEquals("req-1", replyJson["correlationId"]?.jsonPrimitive?.content)
                assertEquals(1, bridge.executedTools.size)
                assertEquals("get_app_state", bridge.executedTools.first().first)
            }
        }
    }
}
