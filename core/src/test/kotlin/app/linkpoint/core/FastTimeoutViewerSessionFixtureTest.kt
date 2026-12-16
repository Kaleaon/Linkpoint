package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

class FastTimeoutViewerSessionFixtureTest {

    private fun noopHttp(): Http = object : Http {
        override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ) = HttpResponse(404, ByteArray(0))
    }

    @Test
    fun productionDefaultsRemainUnchangedAndFixtureAppliesFastTimeoutsWithOverrides() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val prod = ViewerSession(noopHttp(), scope)
            assertEquals(3_000L, prod.udpLinkReplyTimeoutMs)
            assertEquals(15_000L, prod.udpFolderFetchTimeoutMs)
            assertEquals(1_000L, prod.rlvaCofSyncTimeoutMs)
            assertEquals(1_500L, prod.udpInventoryCreateTimeoutMs)
            assertEquals(1_500L, prod.udpInventoryUpdateTimeoutMs)
            assertEquals(5_000L, prod.logoutTimeoutMs)

            val fast = fastTestViewerSession(noopHttp(), scope)
            assertEquals(FAST_UDP_LINK_REPLY_TIMEOUT_MS, fast.udpLinkReplyTimeoutMs)
            assertEquals(FAST_UDP_FOLDER_FETCH_TIMEOUT_MS, fast.udpFolderFetchTimeoutMs)
            assertEquals(FAST_RLVA_COF_SYNC_TIMEOUT_MS, fast.rlvaCofSyncTimeoutMs)
            assertEquals(FAST_UDP_INVENTORY_CREATE_TIMEOUT_MS, fast.udpInventoryCreateTimeoutMs)
            assertEquals(FAST_UDP_INVENTORY_UPDATE_TIMEOUT_MS, fast.udpInventoryUpdateTimeoutMs)
            assertEquals(FAST_LOGOUT_TIMEOUT_MS, fast.logoutTimeoutMs)

            val overridden = fastTestViewerSession(noopHttp(), scope) {
                logoutTimeoutMs = 120L
            }
            assertEquals(FAST_UDP_FOLDER_FETCH_TIMEOUT_MS, overridden.udpFolderFetchTimeoutMs)
            assertEquals(120L, overridden.logoutTimeoutMs)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun logoutRespectsConfiguredLogoutTimeoutMsWhenSimOmitsLogoutReply(): Unit = runBlocking {
        val agentId = UUID.randomUUID()
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 100 }
        val running = AtomicBoolean(true)
        val simThread = Thread {
            val buf = ByteArray(4096)
            var seq = 0
            while (running.get()) {
                val dp = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(dp)
                } catch (_: java.net.SocketTimeoutException) {
                    continue
                } catch (_: Exception) {
                    return@Thread
                }
                val pkt = PacketCodec.decode(buf, dp.length)
                fun reply(msg: Outgoing) {
                    val encoded = PacketCodec.encode(++seq, if (msg.reliable) PacketFlags.RELIABLE else 0, msg.id, msg.body)
                    val _ = runCatching { socket.send(DatagramPacket(encoded, encoded.size, dp.socketAddress)) }
                }
                if (pkt.reliable) reply(Messages.packetAck(listOf(pkt.sequence)))
                if (pkt.messageId == Msg.CompleteAgentMovement) {
                    reply(
                        Outgoing(
                            Msg.AgentMovementComplete,
                            WireWriter()
                                .uuid(agentId).uuid(UUID.randomUUID())
                                .vec3(128f, 128f, 25f).vec3(1f, 0f, 0f)
                                .u64((1000L * 256L shl 32) or (1000L * 256L))
                                .u32(0).u16(0)
                                .toByteArray(),
                            true,
                        ),
                    )
                }
            }
        }.apply {
            isDaemon = true
            start()
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = fastTestViewerSession(noopHttp(), scope)
        try {
            session.connect(
                LoginResult(
                    agentId = agentId.toString(),
                    sessionId = UUID.randomUUID().toString(),
                    secureSessionId = "",
                    circuitCode = 42,
                    simIp = "127.0.0.1",
                    simPort = socket.localPort,
                    seedCapability = "",
                    firstName = "Fast",
                    lastName = "Logout",
                    regionX = 256000,
                    regionY = 256000,
                    message = "",
                    buddies = emptyList(),
                    inventoryRootId = null,
                    inventorySkeleton = emptyList(),
                    mfaHash = null,
                    raw = emptyMap(),
                ),
            )
            val startMs = System.currentTimeMillis()
            session.logout()
            val elapsedMs = System.currentTimeMillis() - startMs
            assertEquals(ConnectionState.DISCONNECTED, session.state.value)
            assertTrue("Expected fast logout timeout well under 2000ms, took ${elapsedMs}ms", elapsedMs < 2_000L)
        } finally {
            running.set(false)
            socket.close()
            simThread.join(1_000L)
            scope.cancel()
        }
    }
}
