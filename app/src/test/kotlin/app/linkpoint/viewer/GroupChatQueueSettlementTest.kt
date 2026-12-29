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
import app.linkpoint.core.net.BasicNetworkMonitor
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
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Behavioral tests verifying that [ViewerHost] holds queued [OutboundChatTarget.GroupChat]
 * messages until [app.linkpoint.core.ViewerSession.capabilitiesSettled] becomes `true`, while
 * flushing [OutboundChatTarget.LocalChat] and [OutboundChatTarget.PrivateIm] immediately on
 * [ConnectionState.CONNECTED], and that blank-seed / OpenSim reconnects still settle and flush
 * via UDP fallback without stalling.
 *
 * Every host gets a test-owned `BasicNetworkMonitor(initialOnline = false)` via
 * `networkMonitorOverride`, so no Android connectivity observer is created and online
 * state changes only where a test drives them (Robolectric has no validated network;
 * the platform observer could otherwise flip the monitor offline mid-test and strand
 * the online-gated caps/EventQueue loops). Signal-source audit for [TestSignal]
 * predicates: sim IM/local-chat lists and the HTTP chat-session request list are
 * mutated immediately before `activitySignal.signal()` at their single mutation
 * sites, the EventQueue poll-entry flag likewise, and both fakes also signal on
 * any other packet/response so a predicate can never wait on an unsignalled path.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class GroupChatQueueSettlementTest {

    private class LocalUdpSim(
        val agent: UUID = UUID.fromString("11111111-2222-3333-4444-555555555555"),
        private val activitySignal: TestSignal = TestSignal(),
        private val autoSendRegionHandshake: Boolean = true,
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
                        if (autoSendRegionHandshake) {
                            sendRegionHandshake("Settlement Region")
                        }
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
                // Any packet is activity: re-evaluate TestSignal predicates even if
                // this packet type mutated no recorded list.
                activitySignal.signal()
            }
        }.apply {
            isDaemon = true
            start()
        }

        fun sendRegionHandshake(regionName: String) {
            send(
                Outgoing(
                    Msg.RegionHandshake,
                    WireWriter()
                        .u32(0)
                        .u8(13)
                        .str1(regionName)
                        .uuid(UUID.randomUUID())
                        .bool(false)
                        .f32(20f)
                        .toByteArray(),
                    true,
                ),
            )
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
        private val eventQueueUrl: String? = null,
        private val seedGate: CompletableDeferred<Unit>? = null,
        private val chatSessionResponder: (suspend (method: String, sessionId: UUID) -> HttpResponse)? = null,
        private val eventQueueResponder: (suspend () -> HttpResponse)? = null,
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
                if (eventQueueUrl != null) {
                    caps["EventQueueGet"] = eventQueueUrl
                }
                activitySignal.signal()
                return HttpResponse(200, Llsd.toXml(caps).toByteArray())
            }
            if (chatSessionUrl != null && url == chatSessionUrl) {
                val parsed = Llsd.parseXml(body).asLlsdMap().orEmpty()
                val method = parsed["method"]?.toString().orEmpty()
                val sid = parsed["session-id"] as? UUID ?: UUID(0, 0)
                chatSessionRequests += (method to sid)
                activitySignal.signal()
                return chatSessionResponder?.invoke(method, sid)
                    ?: HttpResponse(200, Llsd.toXml(mapOf("ok" to true)).toByteArray())
            }
            if (eventQueueUrl != null && url == eventQueueUrl) {
                val response = eventQueueResponder?.invoke() ?: HttpResponse(502, ByteArray(0))
                activitySignal.signal()
                return response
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
            networkMonitorOverride = BasicNetworkMonitor(initialOnline = false),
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
            networkMonitorOverride = BasicNetworkMonitor(initialOnline = false),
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

    @Test
    fun viewerHostHoldsGroupChatWhileChatSessionRequestIsInFlightAndFlushesFifoOnSuccess() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences("group_chat_queue_gated_http_fifo", Context.MODE_PRIVATE)
        val _ = sp.edit().clear().commit()
        val prefs = Prefs(sp)
        val seedUrl = "https://198.51.100.20/caps/seed"
        val chatCapUrl = "https://198.51.100.20/caps/chat-session"
        val groupId = UUID.randomUUID()
        val chatStartGate = CompletableDeferred<HttpResponse>()
        val activitySignal = TestSignal()
        val http = GatedCapsHttp(
            seedUrl = seedUrl,
            chatSessionUrl = chatCapUrl,
            chatSessionResponder = { _, sid ->
                if (sid == groupId) {
                    chatStartGate.await()
                } else {
                    HttpResponse(200, Llsd.toXml(mapOf("ok" to true)).toByteArray())
                }
            },
            activitySignal = activitySignal,
        )
        val host = ViewerHost(
            app = app,
            prefs = prefs,
            httpOverride = http,
            initialEndpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            networkMonitorOverride = BasicNetworkMonitor(initialOnline = false),
        )
        val sim = LocalUdpSim(activitySignal = activitySignal)
        try {
            val first = host.outboundChatQueue.enqueue(
                target = OutboundChatTarget.GroupChat(groupId = groupId, groupName = "Builders"),
                text = "First group reply",
                gridKey = Grid.AGNI.key,
                accountId = sim.agent,
            )
            val second = host.outboundChatQueue.enqueue(
                target = OutboundChatTarget.GroupChat(groupId = groupId, groupName = "Builders"),
                text = "Second group reply",
                gridKey = Grid.AGNI.key,
                accountId = sim.agent,
            )
            assertNotNull(first)
            assertNotNull(second)

            connectOnline(host, loginResult(sim.agent, sim.socket.localPort, seedCapability = seedUrl))

            val _ = host.session.capabilitiesSettled.awaitState(timeoutMs = 5_000L, what = "capabilities settled") { it }
            activitySignal.awaitCondition(timeoutMs = 5_000L, what = "ChatSessionRequest launched for queued group") {
                http.chatSessionRequests.any { it.first == "start session" && it.second == groupId }
            }

            // While ChatSessionRequest is in flight, both messages remain PENDING and no UDP SESSION_SEND is transmitted.
            assertFalse(host.session.isGroupSessionReady(groupId))
            val pendingWhileInFlight = host.outboundChatQueue.pendingMessages.value
            assertEquals(listOf(first!!.clientId, second!!.clientId), pendingWhileInFlight.map { it.clientId })
            assertTrue(pendingWhileInFlight.all { it.status == QueuedChatStatus.PENDING })
            assertFalse(
                "No UDP SESSION_SEND may be transmitted while ChatSessionRequest is in flight",
                sim.imsReceived.any { it.dialog == ImDialog.SESSION_SEND && it.sessionId == groupId },
            )
            assertFalse(
                "No UDP SESSION_GROUP_START may be transmitted while ChatSessionRequest is in flight",
                sim.imsReceived.any { it.dialog == ImDialog.SESSION_GROUP_START && it.sessionId == groupId },
            )

            // Complete ChatSessionRequest -> group becomes ready and messages flush in strict FIFO order.
            val _ = chatStartGate.complete(HttpResponse(200, Llsd.toXml(mapOf("ok" to true)).toByteArray()))
            val _ = host.outboundChatQueue.pendingMessages.awaitState(timeoutMs = 5_000L, what = "queue drained after start") { it.isEmpty() }
            activitySignal.awaitCondition(timeoutMs = 5_000L, what = "both FIFO SESSION_SEND packets received") {
                sim.imsReceived.count { it.dialog == ImDialog.SESSION_SEND && it.sessionId == groupId } == 2
            }
            val deliveredTexts = sim.imsReceived
                .filter { it.dialog == ImDialog.SESSION_SEND && it.sessionId == groupId }
                .map { it.message }
            assertEquals(listOf("First group reply", "Second group reply"), deliveredTexts)
            assertFalse(
                "Successful ChatSessionRequest must not send legacy UDP SESSION_GROUP_START",
                sim.imsReceived.any { it.dialog == ImDialog.SESSION_GROUP_START && it.sessionId == groupId },
            )
            assertEquals(1, http.chatSessionRequests.count { it.first == "start session" && it.second == groupId })
        } finally {
            host.session.logout()
            sim.close()
        }
    }

    @Test
    fun viewerHostFallsBackToUdpAndFlushesGroupChatWhenChatSessionRequestFails() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences("group_chat_queue_http_failure_udp_fallback", Context.MODE_PRIVATE)
        val _ = sp.edit().clear().commit()
        val prefs = Prefs(sp)
        val seedUrl = "https://198.51.100.21/caps/seed"
        val chatCapUrl = "https://198.51.100.21/caps/chat-session"
        val groupId = UUID.randomUUID()
        val failureGate = CompletableDeferred<HttpResponse>()
        val activitySignal = TestSignal()
        val http = GatedCapsHttp(
            seedUrl = seedUrl,
            chatSessionUrl = chatCapUrl,
            chatSessionResponder = { _, sid ->
                if (sid == groupId) {
                    failureGate.await()
                } else {
                    HttpResponse(200, Llsd.toXml(mapOf("ok" to true)).toByteArray())
                }
            },
            activitySignal = activitySignal,
        )
        val host = ViewerHost(
            app = app,
            prefs = prefs,
            httpOverride = http,
            initialEndpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            networkMonitorOverride = BasicNetworkMonitor(initialOnline = false),
        )
        val sim = LocalUdpSim(activitySignal = activitySignal)
        try {
            val first = host.outboundChatQueue.enqueue(
                target = OutboundChatTarget.GroupChat(groupId = groupId, groupName = "Fallback Group"),
                text = "Fallback first",
                gridKey = Grid.AGNI.key,
                accountId = sim.agent,
            )
            val second = host.outboundChatQueue.enqueue(
                target = OutboundChatTarget.GroupChat(groupId = groupId, groupName = "Fallback Group"),
                text = "Fallback second",
                gridKey = Grid.AGNI.key,
                accountId = sim.agent,
            )
            assertNotNull(first)
            assertNotNull(second)

            connectOnline(host, loginResult(sim.agent, sim.socket.localPort, seedCapability = seedUrl))

            val _ = host.session.capabilitiesSettled.awaitState(timeoutMs = 5_000L, what = "capabilities settled") { it }
            activitySignal.awaitCondition(timeoutMs = 5_000L, what = "ChatSessionRequest launched") {
                http.chatSessionRequests.any { it.first == "start session" && it.second == groupId }
            }
            assertEquals(2, host.outboundChatQueue.pendingMessages.value.size)
            assertFalse(sim.imsReceived.any { it.dialog == ImDialog.SESSION_SEND && it.sessionId == groupId })

            // Simulate HTTP 500 failure -> ViewerSession falls back to UDP SESSION_GROUP_START, marks ready, and flushes FIFO.
            val _ = failureGate.complete(HttpResponse(500, ByteArray(0)))
            val _ = host.outboundChatQueue.pendingMessages.awaitState(timeoutMs = 5_000L, what = "queue drained after UDP fallback") {
                it.isEmpty()
            }
            activitySignal.awaitCondition(timeoutMs = 5_000L, what = "UDP SESSION_GROUP_START and SESSION_SEND delivered") {
                sim.imsReceived.any { it.dialog == ImDialog.SESSION_GROUP_START && it.sessionId == groupId } &&
                    sim.imsReceived.count { it.dialog == ImDialog.SESSION_SEND && it.sessionId == groupId } == 2
            }
            val groupIms = sim.imsReceived.filter { it.sessionId == groupId }
            val startIndex = groupIms.indexOfFirst { it.dialog == ImDialog.SESSION_GROUP_START }
            val firstSendIndex = groupIms.indexOfFirst { it.dialog == ImDialog.SESSION_SEND && it.message == "Fallback first" }
            val secondSendIndex = groupIms.indexOfFirst { it.dialog == ImDialog.SESSION_SEND && it.message == "Fallback second" }
            assertTrue("SESSION_GROUP_START must precede SESSION_SEND", startIndex in 0 until firstSendIndex)
            assertTrue("FIFO order must be preserved on fallback", firstSendIndex in 0 until secondSendIndex)
            assertEquals(1, http.chatSessionRequests.count { it.first == "start session" && it.second == groupId })
        } finally {
            host.session.logout()
            sim.close()
        }
    }

    @Test
    fun viewerHostFlushesReadyGroupImmediatelyWhileAnotherGroupChatSessionRequestIsBlocked() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences("group_chat_queue_multi_group_isolation", Context.MODE_PRIVATE)
        val _ = sp.edit().clear().commit()
        val prefs = Prefs(sp)
        val seedUrl = "https://198.51.100.22/caps/seed"
        val chatCapUrl = "https://198.51.100.22/caps/chat-session"
        val groupA = UUID.randomUUID()
        val groupB = UUID.randomUUID()
        val groupAGate = CompletableDeferred<HttpResponse>()
        val activitySignal = TestSignal()
        val http = GatedCapsHttp(
            seedUrl = seedUrl,
            chatSessionUrl = chatCapUrl,
            chatSessionResponder = { _, sid ->
                if (sid == groupA) {
                    groupAGate.await()
                } else {
                    HttpResponse(200, Llsd.toXml(mapOf("ok" to true)).toByteArray())
                }
            },
            activitySignal = activitySignal,
        )
        val host = ViewerHost(
            app = app,
            prefs = prefs,
            httpOverride = http,
            initialEndpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            networkMonitorOverride = BasicNetworkMonitor(initialOnline = false),
        )
        val sim = LocalUdpSim(activitySignal = activitySignal)
        try {
            val queuedA = host.outboundChatQueue.enqueue(
                target = OutboundChatTarget.GroupChat(groupId = groupA, groupName = "Slow Group A"),
                text = "Slow group A message",
                gridKey = Grid.AGNI.key,
                accountId = sim.agent,
            )
            val queuedB1 = host.outboundChatQueue.enqueue(
                target = OutboundChatTarget.GroupChat(groupId = groupB, groupName = "Fast Group B"),
                text = "Fast group B first",
                gridKey = Grid.AGNI.key,
                accountId = sim.agent,
            )
            val queuedB2 = host.outboundChatQueue.enqueue(
                target = OutboundChatTarget.GroupChat(groupId = groupB, groupName = "Fast Group B"),
                text = "Fast group B second",
                gridKey = Grid.AGNI.key,
                accountId = sim.agent,
            )
            assertNotNull(queuedA)
            assertNotNull(queuedB1)
            assertNotNull(queuedB2)

            connectOnline(host, loginResult(sim.agent, sim.socket.localPort, seedCapability = seedUrl))

            // Group B flushes immediately in FIFO order while Group A stays PENDING.
            val remainingAfterB = host.outboundChatQueue.pendingMessages.awaitState(
                timeoutMs = 5_000L,
                what = "Group B flushed while Group A remains pending",
            ) { it.size == 1 }
            assertEquals(listOf(queuedA!!.clientId), remainingAfterB.map { it.clientId })
            assertEquals(QueuedChatStatus.PENDING, remainingAfterB.single().status)
            activitySignal.awaitCondition(timeoutMs = 5_000L, what = "Group B messages delivered over UDP") {
                sim.imsReceived.count { it.dialog == ImDialog.SESSION_SEND && it.sessionId == groupB } == 2
            }
            assertEquals(
                listOf("Fast group B first", "Fast group B second"),
                sim.imsReceived.filter { it.dialog == ImDialog.SESSION_SEND && it.sessionId == groupB }.map { it.message },
            )
            assertFalse(
                "Blocked Group A must not have transmitted SESSION_SEND yet",
                sim.imsReceived.any { it.dialog == ImDialog.SESSION_SEND && it.sessionId == groupA },
            )

            // Unblock Group A -> Group A now flushes.
            val _ = groupAGate.complete(HttpResponse(200, Llsd.toXml(mapOf("ok" to true)).toByteArray()))
            val _ = host.outboundChatQueue.pendingMessages.awaitState(timeoutMs = 5_000L, what = "Group A flushed") { it.isEmpty() }
            activitySignal.awaitCondition(timeoutMs = 5_000L, what = "Group A message delivered over UDP") {
                sim.imsReceived.any {
                    it.dialog == ImDialog.SESSION_SEND &&
                        it.sessionId == groupA &&
                        it.message == "Slow group A message"
                }
            }
        } finally {
            host.session.logout()
            sim.close()
        }
    }

    @Test
    fun viewerHostKeepsQueuedGroupChatPendingWhenDisconnectedWhileChatSessionRequestIsInFlight() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences("group_chat_queue_disconnect_in_flight", Context.MODE_PRIVATE)
        val _ = sp.edit().clear().commit()
        val prefs = Prefs(sp)
        val seedUrl = "https://198.51.100.23/caps/seed"
        val chatCapUrl = "https://198.51.100.23/caps/chat-session"
        val groupId = UUID.randomUUID()
        val firstAttemptGate = CompletableDeferred<HttpResponse>()
        val secondAttemptGate = CompletableDeferred<HttpResponse>()
        var attemptCount = 0
        val activitySignal = TestSignal()
        val http = GatedCapsHttp(
            seedUrl = seedUrl,
            chatSessionUrl = chatCapUrl,
            chatSessionResponder = { _, sid ->
                if (sid == groupId) {
                    val attempt = ++attemptCount
                    if (attempt == 1) firstAttemptGate.await() else secondAttemptGate.await()
                } else {
                    HttpResponse(200, Llsd.toXml(mapOf("ok" to true)).toByteArray())
                }
            },
            activitySignal = activitySignal,
        )
        val host = ViewerHost(
            app = app,
            prefs = prefs,
            httpOverride = http,
            initialEndpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            networkMonitorOverride = BasicNetworkMonitor(initialOnline = false),
        )
        val sim = LocalUdpSim(activitySignal = activitySignal)
        try {
            val queued = host.outboundChatQueue.enqueue(
                target = OutboundChatTarget.GroupChat(groupId = groupId, groupName = "Flaky Group"),
                text = "Survives disconnect",
                gridKey = Grid.AGNI.key,
                accountId = sim.agent,
            )
            assertNotNull(queued)

            fun queueDiagnostics(stage: String): String = "$stage (state=${host.session.state.value}, " +
                "observedConnected=${host.observedConnectedForTesting.value}, " +
                "autoReconnect=${host.autoReconnectState.value}, " +
                "imsReceived=${sim.imsReceived.size}, " +
                "chatSessionRequests=${http.chatSessionRequests.size})"

            host.configureAutoReconnectContextForTesting(Grid.AGNI, "Test Resident", "test-secret")
            // Ensure ViewerHost's session.state collector has observed CONNECTED (setting
            // wasConnected = true) before logout() fires; otherwise StateFlow conflation
            // can skip CONNECTED, leaving willAutoReconnect = false and draining the queue.
            // Online state is test-owned (networkMonitorOverride), so nothing else can
            // flip it offline underneath the reconnect flush.
            connectOnline(host, loginResult(sim.agent, sim.socket.localPort, seedCapability = seedUrl))
            val _ = host.session.capabilitiesSettled.awaitState(timeoutMs = 5_000L, what = "first capabilities settled") { it }
            activitySignal.awaitCondition(timeoutMs = 5_000L, what = "first ChatSessionRequest in flight") {
                http.chatSessionRequests.count { it.first == "start session" && it.second == groupId } == 1
            }

            // Disconnect while first ChatSessionRequest is still in flight; auto-reconnect preserves PENDING queue.
            host.session.logout()
            val _ = host.session.state.awaitState(timeoutMs = 5_000L, what = "session disconnected") {
                it == ConnectionState.DISCONNECTED
            }
            // Wait for ViewerHost's DISCONNECTED handler to finish and enter auto-reconnect so
            // no deferred disconnect cleanup can race with the pending-queue assertions below.
            val _ = host.autoReconnectState.awaitState(
                timeoutMs = 5_000L,
                what = "ViewerHost disconnect handler entered auto-reconnect",
            ) { it.isActive }
            // Pause auto-reconnect deterministically while offline (test-owned monitor):
            // its backoff cannot fire an attempt underneath the assertions below, and
            // connectOnline() below flips back online only after CONNECTED.
            host.networkMonitor.setOnlineStatus(false)
            // Late completion of the stale first-circuit request must NOT mark the group ready or flush.
            // Barrier on the completion actually being processed (stale-epoch discard
            // included) before the negative assertions, so they cannot pass trivially
            // merely because the completion coroutine has not run yet.
            val settledBeforeStaleCompletion = host.session.groupSessionStartSettledCount.value
            val _ = firstAttemptGate.complete(HttpResponse(200, Llsd.toXml(mapOf("ok" to true)).toByteArray()))
            val _ = host.session.groupSessionStartSettledCount.awaitState(
                timeoutMs = 5_000L,
                what = "stale first-circuit ChatSessionRequest completion processed",
            ) { it > settledBeforeStaleCompletion }
            assertFalse(queueDiagnostics("stale first-circuit request must not mark group ready"), host.session.isGroupSessionReady(groupId))
            assertEquals(
                queueDiagnostics("queued group chat must stay pending after disconnect"),
                listOf(queued!!.clientId),
                host.outboundChatQueue.pendingMessages.value.map { it.clientId },
            )
            assertEquals(
                queueDiagnostics("queued group chat status must stay PENDING after disconnect"),
                QueuedChatStatus.PENDING,
                host.outboundChatQueue.pendingMessages.value.single().status,
            )
            assertFalse(
                queueDiagnostics("stale first-circuit request must not transmit SESSION_SEND"),
                sim.imsReceived.any { it.dialog == ImDialog.SESSION_SEND && it.sessionId == groupId },
            )

            // Reconnect on a new circuit: group must require fresh startup before flushing.
            // Online state is test-owned and connectOnline() sets it after CONNECTED, so
            // no observer can flip it back offline and strand the caps/flush loops; the
            // budget returns to the 5s harness guard used by every other await here.
            // Diagnostics in the timeout label name the stranded input if this times out.
            connectOnline(host, loginResult(sim.agent, sim.socket.localPort, seedCapability = seedUrl))
            val _ = host.session.capabilitiesSettled.awaitState(timeoutMs = 5_000L, what = "second capabilities settled") { it }
            activitySignal.awaitCondition(
                timeoutMs = 5_000L,
                what = "second ChatSessionRequest in flight " +
                    "(" +
                    "online=${host.networkMonitor.isOnline.value}, " +
                    "state=${host.session.state.value}, " +
                    "settled=${host.session.capabilitiesSettled.value}, " +
                    "chatCap=${host.session.capabilities.value.containsKey("ChatSessionRequest")}, " +
                    "ready=${host.session.isGroupSessionReady(groupId)}, " +
                    "pending=${host.outboundChatQueue.pendingMessages.value.size})",
            ) {
                http.chatSessionRequests.count { it.first == "start session" && it.second == groupId } == 2
            }
            assertFalse(queueDiagnostics("group must not be ready while second request is in flight"), host.session.isGroupSessionReady(groupId))
            assertEquals(
                queueDiagnostics("queued group chat must stay pending while second request is in flight"),
                listOf(queued.clientId),
                host.outboundChatQueue.pendingMessages.value.map { it.clientId },
            )
            assertEquals(
                queueDiagnostics("queued group chat status must stay PENDING while second request is in flight"),
                QueuedChatStatus.PENDING,
                host.outboundChatQueue.pendingMessages.value.single().status,
            )
            assertFalse(
                queueDiagnostics("group must not transmit SESSION_SEND while second request is in flight"),
                sim.imsReceived.any { it.dialog == ImDialog.SESSION_SEND && it.sessionId == groupId },
            )

            // Second attempt completes -> queued reply flushes.
            val _ = secondAttemptGate.complete(HttpResponse(200, Llsd.toXml(mapOf("ok" to true)).toByteArray()))
            val _ = host.outboundChatQueue.pendingMessages.awaitState(timeoutMs = 5_000L, what = "queue drained on reconnect") {
                it.isEmpty()
            }
            activitySignal.awaitCondition(timeoutMs = 5_000L, what = "queued group message sent on reconnect") {
                sim.imsReceived.any {
                    it.dialog == ImDialog.SESSION_SEND &&
                        it.sessionId == groupId &&
                        it.message == "Survives disconnect"
                }
            }
        } finally {
            host.session.logout()
            sim.close()
        }
    }

    @Test
    fun viewerHostFlushesQueuedGroupChatWhenChatterBoxSessionStartReplyArrives() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences("group_chat_queue_chatterbox_reply", Context.MODE_PRIVATE)
        val _ = sp.edit().clear().commit()
        val prefs = Prefs(sp)
        val seedUrl = "https://198.51.100.24/caps/seed"
        val chatCapUrl = "https://198.51.100.24/caps/chat-session"
        val eqUrl = "https://198.51.100.24/caps/eq"
        val groupId = UUID.randomUUID()
        val httpBlock = CompletableDeferred<HttpResponse>()
        val eqGate = CompletableDeferred<Unit>()
        // Atomic: a caps restart can briefly overlap two EventQueue poll responders;
        // exactly one may claim delivery of the start reply.
        val eqDelivered = AtomicBoolean(false)
        val eqPollEntered = AtomicBoolean(false)
        val activitySignal = TestSignal()
        val http = GatedCapsHttp(
            seedUrl = seedUrl,
            chatSessionUrl = chatCapUrl,
            eventQueueUrl = eqUrl,
            chatSessionResponder = { _, sid ->
                if (sid == groupId) {
                    httpBlock.await()
                } else {
                    HttpResponse(200, Llsd.toXml(mapOf("ok" to true)).toByteArray())
                }
            },
            eventQueueResponder = {
                eqPollEntered.set(true)
                activitySignal.signal()
                eqGate.await()
                if (eqDelivered.compareAndSet(false, true)) {
                    val payload = Llsd.toXml(
                        mapOf(
                            "id" to 1,
                            "events" to listOf(
                                mapOf(
                                    "message" to "ChatterBoxSessionStartReply",
                                    "body" to mapOf(
                                        "session_id" to groupId,
                                        "session_name" to "EventQueue Group",
                                        "success" to true,
                                    ),
                                ),
                            ),
                        ),
                    )
                    HttpResponse(200, payload.toByteArray())
                } else {
                    HttpResponse(502, ByteArray(0))
                }
            },
            activitySignal = activitySignal,
        )
        val host = ViewerHost(
            app = app,
            prefs = prefs,
            httpOverride = http,
            initialEndpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            networkMonitorOverride = BasicNetworkMonitor(initialOnline = false),
        )
        val sim = LocalUdpSim(activitySignal = activitySignal)
        try {
            val queued = host.outboundChatQueue.enqueue(
                target = OutboundChatTarget.GroupChat(groupId = groupId, groupName = "EventQueue Group"),
                text = "Flushed by start reply",
                gridKey = Grid.AGNI.key,
                accountId = sim.agent,
            )
            assertNotNull(queued)

            connectOnline(host, loginResult(sim.agent, sim.socket.localPort, seedCapability = seedUrl))
            val _ = host.session.capabilitiesSettled.awaitState(timeoutMs = 5_000L, what = "capabilities settled") { it }
            activitySignal.awaitCondition(timeoutMs = 5_000L, what = "ChatSessionRequest in flight") {
                http.chatSessionRequests.any { it.first == "start session" && it.second == groupId }
            }
            assertFalse(host.session.isGroupSessionReady(groupId))
            assertEquals(1, host.outboundChatQueue.pendingMessages.value.size)

            // Synchronize on the EventQueue poll actually being in flight before
            // releasing the reply, mirroring the ChatSessionRequest await above:
            // capabilitiesSettled flips before the caps coroutine enters the
            // EventQueue loop, so completing eqGate before a poll is parked in the
            // responder would leave delivery at the mercy of caps-coroutine
            // scheduling inside the 5s drain window (Publish #613 timeout, queue
            // still PENDING). Online state is test-owned (networkMonitorOverride,
            // set by connectOnline), so the loop's online gate cannot flip shut.
            activitySignal.awaitCondition(
                timeoutMs = 5_000L,
                what = "EventQueue poll in flight (online=${host.networkMonitor.isOnline.value})",
            ) {
                eqPollEntered.get()
            }

            // Deliver ChatterBoxSessionStartReply while HTTP ChatSessionRequest is still blocked.
            val _ = eqGate.complete(Unit)
            val _ = host.outboundChatQueue.pendingMessages.awaitState(
                timeoutMs = 5_000L,
                what = "queue drained after start reply " +
                    "(eqPollEntered=${eqPollEntered.get()}, eqDelivered=${eqDelivered.get()}, " +
                    "online=${host.networkMonitor.isOnline.value}, " +
                    "ready=${host.session.isGroupSessionReady(groupId)})",
            ) {
                it.isEmpty()
            }
            activitySignal.awaitCondition(timeoutMs = 5_000L, what = "SESSION_SEND delivered after ChatterBoxSessionStartReply") {
                sim.imsReceived.any {
                    it.dialog == ImDialog.SESSION_SEND &&
                        it.sessionId == groupId &&
                        it.message == "Flushed by start reply"
                }
            }
            assertTrue(host.session.isGroupSessionReady(groupId))
        } finally {
            val _ = httpBlock.complete(HttpResponse(200, Llsd.toXml(mapOf("ok" to true)).toByteArray()))
            host.session.logout()
            sim.close()
        }
    }

    @Test
    fun viewerHostDefersLocalChatUntilRegionHandshakeAndFlushesInFifoOrderOnRegionMatch() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences("local_chat_region_handshake_match", Context.MODE_PRIVATE)
        val _ = sp.edit().clear().commit()
        val prefs = Prefs(sp)
        val activitySignal = TestSignal()
        val http = GatedCapsHttp(
            seedUrl = "https://198.51.100.12/caps/seed",
            chatSessionUrl = null,
            activitySignal = activitySignal,
        )
        val host = ViewerHost(
            app = app,
            prefs = prefs,
            httpOverride = http,
            initialEndpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            networkMonitorOverride = BasicNetworkMonitor(initialOnline = false),
        )
        val sim = LocalUdpSim(
            activitySignal = activitySignal,
            autoSendRegionHandshake = false,
        )
        try {
            val peerId = UUID.randomUUID()
            val gridKey = Grid.AGNI.key

            val queuedLocal1 = host.outboundChatQueue.enqueue(
                target = OutboundChatTarget.LocalChat(regionName = "Original Region"),
                text = "Local first",
                gridKey = gridKey,
                accountId = sim.agent,
            )
            val queuedIm = host.outboundChatQueue.enqueue(
                target = OutboundChatTarget.PrivateIm(peerId = peerId, peerName = "Alice"),
                text = "IM immediate",
                gridKey = gridKey,
                accountId = sim.agent,
            )
            val queuedLocal2 = host.outboundChatQueue.enqueue(
                target = OutboundChatTarget.LocalChat(regionName = "Original Region"),
                text = "Local second",
                gridKey = gridKey,
                accountId = sim.agent,
            )
            assertNotNull(queuedLocal1)
            assertNotNull(queuedIm)
            assertNotNull(queuedLocal2)

            host.session.connect(loginResult(sim.agent, sim.socket.localPort, seedCapability = ""), grid = Grid.AGNI)
            assertEquals(ConnectionState.CONNECTED, host.session.state.value)
            assertEquals(null, host.session.region.value?.name)

            // PrivateIm flushes immediately on CONNECTED while region-tagged LocalChat stays PENDING.
            activitySignal.awaitCondition(timeoutMs = 5_000L, what = "private IM flush before RegionHandshake") {
                sim.imsReceived.any { it.dialog == ImDialog.MESSAGE_FROM_AGENT && it.message == "IM immediate" }
            }
            val pendingBeforeHandshake = host.outboundChatQueue.pendingMessages.awaitState(
                timeoutMs = 5_000L,
                what = "local chat held pending before RegionHandshake",
            ) { it.size == 2 }
            assertEquals(
                listOf(queuedLocal1!!.clientId, queuedLocal2!!.clientId),
                pendingBeforeHandshake.map { it.clientId },
            )
            assertTrue(pendingBeforeHandshake.all { it.status == QueuedChatStatus.PENDING })
            assertTrue(
                "Local chat must not dispatch before RegionHandshake populates region name",
                sim.localChatsReceived.isEmpty(),
            )

            // Delivering a matching RegionHandshake flushes both deferred local chat entries in FIFO order.
            sim.sendRegionHandshake("Original Region")
            val _ = host.session.region.awaitState(timeoutMs = 5_000L, what = "region name populated") {
                it?.name == "Original Region"
            }
            val _ = host.outboundChatQueue.pendingMessages.awaitState(
                timeoutMs = 5_000L,
                what = "local chat queue drained after matching RegionHandshake",
            ) { it.isEmpty() }
            activitySignal.awaitCondition(timeoutMs = 5_000L, what = "deferred local chat FIFO delivery") {
                sim.localChatsReceived.size == 2
            }
            assertEquals(listOf("Local first", "Local second"), sim.localChatsReceived.toList())
        } finally {
            host.session.logout()
            sim.close()
        }
    }

    @Test
    fun viewerHostDiscardsDeferredLocalChatWhenDelayedRegionHandshakeReportsDifferentRegion() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences("local_chat_region_handshake_mismatch", Context.MODE_PRIVATE)
        val _ = sp.edit().clear().commit()
        val prefs = Prefs(sp)
        val activitySignal = TestSignal()
        val http = GatedCapsHttp(
            seedUrl = "https://198.51.100.13/caps/seed",
            chatSessionUrl = null,
            activitySignal = activitySignal,
        )
        val host = ViewerHost(
            app = app,
            prefs = prefs,
            httpOverride = http,
            initialEndpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            networkMonitorOverride = BasicNetworkMonitor(initialOnline = false),
        )
        val sim = LocalUdpSim(
            activitySignal = activitySignal,
            autoSendRegionHandshake = false,
        )
        try {
            val peerId = UUID.randomUUID()
            val gridKey = Grid.AGNI.key

            val queuedLocal = host.outboundChatQueue.enqueue(
                target = OutboundChatTarget.LocalChat(regionName = "Original Region"),
                text = "Do not leak to Safe Hub",
                gridKey = gridKey,
                accountId = sim.agent,
            )
            val queuedIm = host.outboundChatQueue.enqueue(
                target = OutboundChatTarget.PrivateIm(peerId = peerId, peerName = "Alice"),
                text = "IM still delivers on redirect",
                gridKey = gridKey,
                accountId = sim.agent,
            )
            assertNotNull(queuedLocal)
            assertNotNull(queuedIm)

            host.session.connect(loginResult(sim.agent, sim.socket.localPort, seedCapability = ""), grid = Grid.AGNI)
            assertEquals(ConnectionState.CONNECTED, host.session.state.value)
            assertEquals(null, host.session.region.value?.name)

            activitySignal.awaitCondition(timeoutMs = 5_000L, what = "private IM flush before mismatched RegionHandshake") {
                sim.imsReceived.any { it.dialog == ImDialog.MESSAGE_FROM_AGENT && it.message == "IM still delivers on redirect" }
            }
            val pendingBeforeHandshake = host.outboundChatQueue.pendingMessages.awaitState(
                timeoutMs = 5_000L,
                what = "local chat held pending before mismatched RegionHandshake",
            ) { it.size == 1 }
            assertEquals(listOf(queuedLocal!!.clientId), pendingBeforeHandshake.map { it.clientId })
            assertEquals(QueuedChatStatus.PENDING, pendingBeforeHandshake.single().status)
            assertTrue(sim.localChatsReceived.isEmpty())

            // Reconnect lands in a different region: queued local chat must be discarded without sending.
            sim.sendRegionHandshake("Safe Hub")
            val _ = host.session.region.awaitState(timeoutMs = 5_000L, what = "mismatched region name populated") {
                it?.name == "Safe Hub"
            }
            val _ = host.outboundChatQueue.pendingMessages.awaitState(
                timeoutMs = 5_000L,
                what = "mismatched local chat discarded from queue",
            ) { it.isEmpty() }
            assertTrue(
                "Deferred local chat must be discarded on region mismatch without sending ChatFromViewer",
                sim.localChatsReceived.isEmpty(),
            )
        } finally {
            host.session.logout()
            sim.close()
        }
    }

    private suspend fun connectOnline(
        host: ViewerHost,
        login: LoginResult,
        grid: Grid = Grid.AGNI,
    ) {
        host.session.connect(login, grid = grid)
        val _ = host.observedConnectedForTesting.awaitState(
            timeoutMs = 5_000L,
            what = "ViewerHost state collector observed CONNECTED",
        ) { it }
        // Test-owned monitor (networkMonitorOverride): this transition is the only
        // online flip, and it lands after CONNECTED is observed.
        host.networkMonitor.setOnlineStatus(true)
    }
}
