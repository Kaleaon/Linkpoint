package app.linkpoint.viewer

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.OutboundChatTarget
import app.linkpoint.core.QueuedChatStatus
import app.linkpoint.core.TestSignal
import app.linkpoint.core.awaitState
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.ImDialog
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.viewer.data.Prefs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketAddress
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Behavioral tests verifying that [ViewerHost] holds queued [OutboundChatTarget.GroupChat]
 * messages until [app.linkpoint.core.ViewerSession.capabilitiesSettled] becomes `true`, while
 * flushing [OutboundChatTarget.LocalChat] and [OutboundChatTarget.PrivateIm] immediately on
 * [ConnectionState.CONNECTED], and that blank-seed / OpenSim reconnects still settle and flush
 * via UDP fallback without stalling.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class GroupChatQueueSettlementTest {

    private class LocalUdpSim(
        val agent: UUID = UUID.fromString("11111111-2222-3333-4444-555555555555"),
        private val activitySignal: TestSignal = TestSignal(),
    ) : AutoCloseable {
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 100 }
        val imsReceived = CopyOnWriteArrayList<Incoming.InstantMessage>()
        val localChatsReceived = CopyOnWriteArrayList<String>()

        @Volatile private var running = true

        @Volatile private var client: SocketAddress? = null
        private var seq = 0

        private val thread = Thread {
            val buf = ByteArray(4096)
            while (running) {
                val dp = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(dp)
                } catch (_: java.net.SocketTimeoutException) {
                    continue
                } catch (_: Exception) {
                    return@Thread
                }
                client = dp.socketAddress
                val pkt = PacketCodec.decode(buf, dp.length)
                if (pkt.reliable) send(Messages.packetAck(listOf(pkt.sequence)))
                when (pkt.messageId) {
                    Msg.CompleteAgentMovement -> {
                        send(
                            Outgoing(
                                Msg.AgentMovementComplete,
                                WireWriter()
                                    .uuid(agent)
                                    .uuid(UUID.randomUUID())
                                    .vec3(128f, 128f, 30f)
                                    .vec3(1f, 0f, 0f)
                                    .u64((1000L * 256 shl 32) or (1001L * 256))
                                    .u32(0)
                                    .u16(0)
                                    .toByteArray(),
                                true,
                            ),
                        )
                        send(
                            Outgoing(
                                Msg.RegionHandshake,
                                WireWriter()
                                    .u32(0)
                                    .u8(13)
                                    .str1("Settlement Region")
                                    .uuid(UUID.randomUUID())
                                    .bool(false)
                                    .f32(20f)
                                    .toByteArray(),
                                true,
                            ),
                        )
                    }

                    Msg.ImprovedInstantMessage -> {
                        val parsed = Messages.parse(Msg.ImprovedInstantMessage, pkt.body)
                        if (parsed is Incoming.InstantMessage) {
                            imsReceived += parsed
                            activitySignal.signal()
                        }
                    }

                    Msg.ChatFromViewer -> {
                        val r = WireReader(pkt.body)
                        val _ = r.uuid() // AgentID
                        val _ = r.uuid() // SessionID
                        val message = r.str2()
                        localChatsReceived += message
                        activitySignal.signal()
                    }

                    Msg.LogoutRequest -> {
                        send(
                            Outgoing(
                                Msg.LogoutReply,
                                WireWriter().uuid(agent).uuid(UUID.randomUUID()).u8(1).uuid(UUID(0, 0)).toByteArray(),
                                true,
                            ),
                        )
                    }
                }
            }
        }.apply {
            isDaemon = true
            start()
        }

        fun send(out: Outgoing) {
            val dest = client ?: return
            val encoded = PacketCodec.encode(++seq, if (out.reliable) PacketFlags.RELIABLE else 0, out.id, out.body)
            val _ = runCatching { socket.send(DatagramPacket(encoded, encoded.size, dest)) }
        }

        override fun close() {
            running = false
            socket.close()
            thread.join(1_000)
        }
    }

    private class GatedCapsHttp(
        private val seedUrl: String,
        private val chatSessionUrl: String?,
        private val seedGate: CompletableDeferred<Unit>? = null,
        private val activitySignal: TestSignal = TestSignal(),
    ) : Http {
        val chatSessionRequests = CopyOnWriteArrayList<Pair<String, UUID>>()

        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = HttpResponse(404, ByteArray(0))

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse {
            if (url == seedUrl) {
                seedGate?.await()
                val caps = LinkedHashMap<String, Any>()
                if (chatSessionUrl != null) {
                    caps["ChatSessionRequest"] = chatSessionUrl
                }
                return HttpResponse(200, Llsd.toXml(caps).toByteArray())
            }
            if (chatSessionUrl != null && url == chatSessionUrl) {
                val parsed = Llsd.parseXml(body).asLlsdMap().orEmpty()
                val method = parsed["method"]?.toString().orEmpty()
                val sid = parsed["session-id"] as? UUID ?: UUID(0, 0)
                chatSessionRequests += (method to sid)
                activitySignal.signal()
                return HttpResponse(200, Llsd.toXml(mapOf("ok" to true)).toByteArray())
            }
            return HttpResponse(404, ByteArray(0))
        }
    }

    private fun loginResult(agent: UUID, port: Int, seedCapability: String): LoginResult = LoginResult(
        agentId = agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = UUID.randomUUID().toString(),
        circuitCode = 77,
        simIp = "127.0.0.1",
        simPort = port,
        seedCapability = seedCapability,
        firstName = "Test",
        lastName = "Resident",
        regionX = 1000,
        regionY = 1001,
        message = "",
        buddies = emptyList(),
        inventoryRootId = null,
        mfaHash = null,
        raw = emptyMap(),
    )

    @Test
    fun viewerHostHoldsGroupChatUntilCapabilitiesSettleWhileFlushingLocalAndPrivateImImmediately() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences("group_chat_queue_settlement_sl", Context.MODE_PRIVATE)
        val _ = sp.edit().clear().commit()
        val prefs = Prefs(sp)
        val seedUrl = "https://198.51.100.10/caps/seed"
        val chatCapUrl = "https://198.51.100.10/caps/chat-session"
        val seedGate = CompletableDeferred<Unit>()
        val activitySignal = TestSignal()
        val http = GatedCapsHttp(
            seedUrl = seedUrl,
            chatSessionUrl = chatCapUrl,
            seedGate = seedGate,
            activitySignal = activitySignal,
        )
        val host = ViewerHost(
            app = app,
            prefs = prefs,
            httpOverride = http,
            initialEndpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        val sim = LocalUdpSim(activitySignal = activitySignal)
        try {
            val groupId = UUID.randomUUID()
            val peerId = UUID.randomUUID()
            val gridKey = Grid.AGNI.key

            val queuedGroup = host.outboundChatQueue.enqueue(
                target = OutboundChatTarget.GroupChat(groupId = groupId, groupName = "Builders"),
                text = "Queued group hello",
                gridKey = gridKey,
                accountId = sim.agent,
            )
            val queuedLocal = host.outboundChatQueue.enqueue(
                target = OutboundChatTarget.LocalChat(regionName = "Settlement Region"),
                text = "Queued local hello",
                gridKey = gridKey,
                accountId = sim.agent,
            )
            val queuedIm = host.outboundChatQueue.enqueue(
                target = OutboundChatTarget.PrivateIm(peerId = peerId, peerName = "Alice"),
                text = "Queued IM hello",
                gridKey = gridKey,
                accountId = sim.agent,
            )
            assertNotNull(queuedGroup)
            assertNotNull(queuedLocal)
            assertNotNull(queuedIm)

            host.session.connect(loginResult(sim.agent, sim.socket.localPort, seedCapability = seedUrl), grid = Grid.AGNI)
            assertEquals(ConnectionState.CONNECTED, host.session.state.value)
            assertFalse(host.session.capabilitiesSettled.value)

            // LocalChat and PrivateIm flush immediately on CONNECTED while GroupChat stays PENDING.
            activitySignal.awaitCondition(timeoutMs = 5_000L, what = "local chat and private IM flush") {
                sim.localChatsReceived.contains("Queued local hello") &&
                    sim.imsReceived.any { it.dialog == ImDialog.MESSAGE_FROM_AGENT && it.message == "Queued IM hello" }
            }
            val remainingBeforeCaps = host.outboundChatQueue.pendingMessages.awaitState(
                timeoutMs = 5_000L,
                what = "local chat and private IM removed from pending queue",
            ) { it.size == 1 }
            assertEquals(listOf(queuedGroup!!.clientId), remainingBeforeCaps.map { it.clientId })
            assertEquals(QueuedChatStatus.PENDING, remainingBeforeCaps.single().status)
            assertFalse(
                "Group chat must not fall back to UDP SESSION_GROUP_START before caps settle",
                sim.imsReceived.any { it.dialog == ImDialog.SESSION_GROUP_START && it.sessionId == groupId },
            )
            assertFalse(
                "Group chat must not send SESSION_SEND before caps settle",
                sim.imsReceived.any { it.dialog == ImDialog.SESSION_SEND && it.sessionId == groupId },
            )

            // Unblock capability fetch -> capabilities settle and ViewerHost flushes GroupChat via ChatSessionRequest.
            host.networkMonitor.setOnlineStatus(true)
            val _ = seedGate.complete(Unit)
            val _ = host.session.capabilitiesSettled.awaitState(timeoutMs = 5_000L, what = "capabilities settled") { it }
            val _ = host.outboundChatQueue.pendingMessages.awaitState(timeoutMs = 5_000L, what = "outbound queue drained") { it.isEmpty() }
            activitySignal.awaitCondition(timeoutMs = 5_000L, what = "group chat capability and SESSION_SEND") {
                http.chatSessionRequests.any { it.first == "start session" && it.second == groupId } &&
                    sim.imsReceived.any {
                        it.dialog == ImDialog.SESSION_SEND &&
                            it.sessionId == groupId &&
                            it.message == "Queued group hello"
                    }
            }
            assertFalse(
                "Group chat should not have sent legacy UDP SESSION_GROUP_START when ChatSessionRequest succeeded",
                sim.imsReceived.any { it.dialog == ImDialog.SESSION_GROUP_START && it.sessionId == groupId },
            )
        } finally {
            host.session.logout()
            sim.close()
        }
    }

    @Test
    fun viewerHostFlushesQueuedGroupChatViaUdpFallbackOnBlankSeedWithoutStalling() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences("group_chat_queue_settlement_blank_seed", Context.MODE_PRIVATE)
        val _ = sp.edit().clear().commit()
        val prefs = Prefs(sp)
        val activitySignal = TestSignal()
        val http = GatedCapsHttp(
            seedUrl = "https://198.51.100.11/caps/seed",
            chatSessionUrl = null,
            activitySignal = activitySignal,
        )
        val host = ViewerHost(
            app = app,
            prefs = prefs,
            httpOverride = http,
            initialEndpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        val sim = LocalUdpSim(activitySignal = activitySignal)
        try {
            val groupId = UUID.randomUUID()
            val queuedGroup = host.outboundChatQueue.enqueue(
                target = OutboundChatTarget.GroupChat(groupId = groupId, groupName = "OpenSim Group"),
                text = "Blank-seed group hello",
                gridKey = Grid.AGNI.key,
                accountId = sim.agent,
            )
            assertNotNull(queuedGroup)

            host.session.connect(loginResult(sim.agent, sim.socket.localPort, seedCapability = ""), grid = Grid.AGNI)

            val _ = host.session.capabilitiesSettled.awaitState(timeoutMs = 5_000L, what = "blank-seed capabilities settled") { it }
            val _ = host.outboundChatQueue.pendingMessages.awaitState(timeoutMs = 5_000L, what = "blank-seed queue drained") { it.isEmpty() }
            activitySignal.awaitCondition(timeoutMs = 5_000L, what = "blank-seed UDP group chat flush") {
                sim.imsReceived.any { it.dialog == ImDialog.SESSION_GROUP_START && it.sessionId == groupId } &&
                    sim.imsReceived.any {
                        it.dialog == ImDialog.SESSION_SEND &&
                            it.sessionId == groupId &&
                            it.message == "Blank-seed group hello"
                    }
            }
            assertTrue(http.chatSessionRequests.isEmpty())
        } finally {
            host.session.logout()
            sim.close()
        }
    }
}
