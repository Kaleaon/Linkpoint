package app.linkpoint.viewer

import app.linkpoint.core.ViewerSession
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Verifies MCP bridge flight command propagation into [ViewerSession.isFlying] and confirms that
 * `WorldScreen` and `QuickPrefsDrawer` drive all flight controls exclusively from
 * `host.session.isFlying` / `host.session.setFlying` with no composable-local `fly` state.
 */
class FlightStateUiAndMcpTest {

    private class MinimalLoopbackSim : AutoCloseable {
        val agent: UUID = UUID.randomUUID()
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 50 }
        private val seq = AtomicInteger(0)
        private val running = AtomicBoolean(true)
        private val thread = Thread({
            val buf = ByteArray(4096)
            while (running.get()) {
                val dp = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(dp)
                } catch (_: Exception) {
                    continue
                }
                val from = dp.socketAddress as InetSocketAddress
                val pkt = PacketCodec.decode(dp.data, dp.length)
                when (pkt.messageId) {
                    Msg.CompleteAgentMovement -> {
                        val body = WireWriter()
                            .uuid(agent)
                            .uuid(UUID(0, 0))
                            .u64(0L)
                            .u32(0)
                            .vec3(128f, 128f, 25f)
                            .vec3(1f, 0f, 0f)
                            .toByteArray()
                        send(from, Outgoing(Msg.AgentMovementComplete, body, reliable = true))
                    }

                    Msg.LogoutRequest -> {
                        val body = WireWriter()
                            .uuid(agent)
                            .uuid(UUID(0, 0))
                            .u8(0)
                            .toByteArray()
                        send(from, Outgoing(Msg.LogoutReply, body, reliable = true))
                    }
                }
            }
        }, "flight-mcp-sim").apply {
            isDaemon = true
            start()
        }

        private fun send(to: InetSocketAddress, msg: Outgoing) {
            val flags = if (msg.reliable) PacketFlags.RELIABLE else 0
            val bytes = PacketCodec.encode(seq.incrementAndGet(), flags, msg.id, msg.body)
            socket.send(DatagramPacket(bytes, bytes.size, to))
        }

        override fun close() {
            running.set(false)
            socket.close()
            thread.join(500)
        }
    }

    private fun appSourceFile(relativePath: String): File {
        val candidates = listOf(
            File("src/main/kotlin/$relativePath"),
            File("app/src/main/kotlin/$relativePath"),
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
    }

    @Test
    fun mcpMovementCommandsPropagateFlightStateToViewerSession() = runBlocking {
        MinimalLoopbackSim().use { sim ->
            val noHttp = object : Http {
                override suspend fun get(
                    url: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ) = HttpResponse(404, ByteArray(0))

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ) = HttpResponse(404, ByteArray(0))
            }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noHttp, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(
                    LoginResult(
                        agentId = sim.agent.toString(),
                        sessionId = UUID.randomUUID().toString(),
                        secureSessionId = "",
                        circuitCode = 11,
                        simIp = "127.0.0.1",
                        simPort = sim.socket.localPort,
                        seedCapability = "",
                        firstName = "Mcp",
                        lastName = "Flyer",
                        regionX = 256000,
                        regionY = 256256,
                        message = "",
                        buddies = emptyList(),
                        inventoryRootId = null,
                        mfaHash = null,
                        raw = emptyMap(),
                    ),
                )
                assertTrue(session.state.value == ConnectionState.CONNECTED)
                assertFalse(session.isFlying.value)

                val flyOn = McpSessionBridgeImpl.applyMcpMovement(
                    session = session,
                    arguments = buildJsonObject { put("action", "fly_on") },
                )
                assertFalse(flyOn.isError)
                assertTrue("MCP fly_on must set ViewerSession.isFlying", session.isFlying.value)
                assertTrue(session.locomotion.value.isFlying)

                val forwardWhileFlying = McpSessionBridgeImpl.applyMcpMovement(
                    session = session,
                    arguments = buildJsonObject { put("action", "forward") },
                )
                assertFalse(forwardWhileFlying.isError)
                assertTrue("MCP forward without explicit fly arg must preserve session.isFlying", session.isFlying.value)

                val flyOff = McpSessionBridgeImpl.applyMcpMovement(
                    session = session,
                    arguments = buildJsonObject { put("action", "fly_off") },
                )
                assertFalse(flyOff.isError)
                assertFalse("MCP fly_off must clear ViewerSession.isFlying", session.isFlying.value)
                assertFalse(session.locomotion.value.isFlying)

                val ascend = McpSessionBridgeImpl.applyMcpMovement(
                    session = session,
                    arguments = buildJsonObject { put("action", "up") },
                )
                assertFalse(ascend.isError)
                assertTrue("MCP up/ascend must enable ViewerSession.isFlying", session.isFlying.value)

                val stop = McpSessionBridgeImpl.applyMcpMovement(
                    session = session,
                    arguments = buildJsonObject { put("action", "stop") },
                )
                assertFalse(stop.isError)
                assertFalse("MCP stop must clear ViewerSession.isFlying", session.isFlying.value)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun worldScreenAndQuickPrefsDrawerDriveFlightExclusivelyFromViewerSession() {
        val worldSrc = appSourceFile("app/linkpoint/viewer/ui/WorldScreen.kt").readText()
        val quickPrefsSrc = appSourceFile("app/linkpoint/viewer/ui/QuickPrefsDrawer.kt").readText()

        assertFalse(
            "WorldScreen must not keep a composable-local fly boolean",
            Regex("""var\s+fly\s+by\s+remember""").containsMatchIn(worldSrc),
        )
        assertTrue(
            "WorldScreen must collect host.session.isFlying",
            worldSrc.contains("host.session.isFlying.collectAsState()"),
        )
        assertTrue(
            "WorldScreen must invoke host.session.setFlying on flight toggles",
            worldSrc.contains("host.session.setFlying("),
        )
        assertTrue(
            "WorldScreen pause/inactive/dispose paths must call host.session.haltMovement()",
            worldSrc.contains("host.session.haltMovement()"),
        )
        assertFalse(
            "WorldScreen must not call host.session.setMovement(0, 0) on pause/inactive/dispose",
            worldSrc.contains("host.session.setMovement(0, 0)"),
        )

        assertFalse(
            "QuickPrefsDrawer must not duplicate flight mode toggle (owned by World HUD Fly pill)",
            quickPrefsSrc.contains("quick_prefs_fly_toggle"),
        )
    }
}
