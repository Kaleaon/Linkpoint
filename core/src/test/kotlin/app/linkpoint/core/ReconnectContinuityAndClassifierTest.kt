package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.login.LoginRetryClassifier
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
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
import app.linkpoint.core.net.ReconnectAttemptResult
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.tools.PresenceStatus
import app.linkpoint.core.voice.IceServerConfig
import app.linkpoint.core.voice.IncomingVoiceCall
import app.linkpoint.core.voice.VoiceChannelInfo
import app.linkpoint.core.voice.VoiceDataChannel
import app.linkpoint.core.voice.VoiceDataChannelListener
import app.linkpoint.core.voice.VoiceEngine
import app.linkpoint.core.voice.VoicePeerConnection
import app.linkpoint.core.voice.VoicePeerListener
import app.linkpoint.core.voice.VoiceSessionState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketAddress
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pure-JVM tests for [LoginRetryClassifier] and [ViewerSession] reconnect continuity:
 * - Typed login failure classification (`ABORT` vs `RETRY`).
 * - [ReconnectSessionSnapshot] capture on transient disconnect and same-account/same-grid restore.
 * - Group chat history, unread count, and bounded group session rejoin (with `ChatSessionRequest`
 *   capability and UDP `IM_SESSION_GROUP_START` fallback).
 * - `AWAY_ANIM_ID` and `BUSY_ANIM_ID` replay at the end of `ViewerSession.connect()`.
 * - Snapshot discard on explicit logout, simulator kick, and account/grid switch.
 */
class ReconnectContinuityAndClassifierTest {

    private class ReconnectTestSim(
        val agent: UUID = UUID.fromString("11111111-2222-3333-4444-555555555555"),
    ) : AutoCloseable {
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 150 }
        val imsReceived = CopyOnWriteArrayList<Incoming.InstantMessage>()
        val animationsReceived = CopyOnWriteArrayList<Pair<UUID, Boolean>>()
        val agentUpdatesReceived = AtomicInteger(0)
        val signal = TestSignal()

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
                                    .str1("Continuity Region")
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
                            signal.signal()
                        }
                    }

                    Msg.AgentAnimation -> {
                        val r = WireReader(pkt.body)
                        val _ = r.uuid() // AgentID
                        val _ = r.uuid() // SessionID
                        val count = r.u8()
                        repeat(count) {
                            val animId = r.uuid()
                            val start = r.bool()
                            animationsReceived += (animId to start)
                        }
                        signal.signal()
                    }

                    Msg.AgentUpdate -> {
                        agentUpdatesReceived.incrementAndGet()
                        signal.signal()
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

        fun sendGroupChat(groupId: UUID, fromId: UUID, fromName: String, text: String) {
            val body = WireWriter()
                .uuid(fromId)
                .uuid(UUID(0, 0))
                .bool(true) // FromGroup
                .uuid(agent)
                .u32(0)
                .uuid(UUID(0, 0))
                .vec3(128f, 128f, 30f)
                .u8(0) // Offline
                .u8(ImDialog.SESSION_SEND)
                .uuid(groupId)
                .u32(1_765_000_000L)
                .str1(fromName)
                .str2(text)
                .bin2(ByteArray(0))
                .u32(0)
                .toByteArray()
            send(Outgoing(Msg.ImprovedInstantMessage, body, true))
        }

        fun sendLocalChat(fromId: UUID, fromName: String, text: String) {
            val body = WireWriter()
                .str1(fromName)
                .uuid(fromId)
                .uuid(fromId)
                .u8(1) // SourceType: Agent
                .u8(1) // ChatType: Say
                .u8(1) // Audible: Fully
                .vec3(128f, 128f, 30f)
                .str2(text)
                .toByteArray()
            send(Outgoing(Msg.ChatFromSimulator, body, true))
        }

        fun sendPrivateIm(fromId: UUID, fromName: String, text: String, sessionId: UUID = fromId) {
            val body = WireWriter()
                .uuid(fromId)
                .uuid(UUID(0, 0))
                .bool(false) // FromGroup
                .uuid(agent)
                .u32(0)
                .uuid(UUID(0, 0))
                .vec3(128f, 128f, 30f)
                .u8(0) // Offline
                .u8(ImDialog.MESSAGE_FROM_AGENT)
                .uuid(sessionId)
                .u32(1_765_000_000L)
                .str1(fromName)
                .str2(text)
                .bin2(ByteArray(0))
                .u32(0)
                .toByteArray()
            send(Outgoing(Msg.ImprovedInstantMessage, body, true))
        }

        fun sendConferenceMessage(confSessionId: UUID, fromId: UUID, fromName: String, text: String) {
            val body = WireWriter()
                .uuid(fromId)
                .uuid(UUID(0, 0))
                .bool(false) // FromGroup
                .uuid(agent)
                .u32(0)
                .uuid(UUID(0, 0))
                .vec3(128f, 128f, 30f)
                .u8(0) // Offline
                .u8(ImDialog.SESSION_SEND)
                .uuid(confSessionId)
                .u32(1_765_000_000L)
                .str1(fromName)
                .str2(text)
                .bin2(ByteArray(0))
                .u32(0)
                .toByteArray()
            send(Outgoing(Msg.ImprovedInstantMessage, body, true))
        }

        fun sendGroupNotice(
            noticeId: UUID,
            groupId: UUID,
            fromId: UUID,
            fromName: String,
            subject: String,
            bodyText: String,
        ) {
            val body = WireWriter()
                .uuid(fromId)
                .uuid(UUID(0, 0))
                .bool(true) // FromGroup
                .uuid(agent)
                .u32(0)
                .uuid(UUID(0, 0))
                .vec3(128f, 128f, 30f)
                .u8(0) // Offline
                .u8(ImDialog.GROUP_NOTICE)
                .uuid(noticeId)
                .u32(1_765_000_000L)
                .str1(fromName)
                .str2("$subject|$bodyText")
                .bin2(Messages.encodeGroupNoticeBucket(groupId = groupId))
                .u32(0)
                .toByteArray()
            send(Outgoing(Msg.ImprovedInstantMessage, body, true))
        }

        fun sendKick(reason: String) {
            val body = WireWriter()
                .u32(0)
                .u16(0)
                .uuid(agent)
                .uuid(UUID.randomUUID())
                .str2(reason)
                .toByteArray()
            send(Outgoing(Msg.KickUser, body, true))
        }

        override fun close() {
            running = false
            socket.close()
            thread.join(1_000)
        }
    }

    private class FakeCapsHttp(
        private val seedUrl: String,
        private val chatSessionUrl: String?,
        private val seedGate: CompletableDeferred<Unit>? = null,
    ) : Http {
        val chatSessionRequests = CopyOnWriteArrayList<Pair<String, UUID>>()
        val signal = TestSignal()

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
                signal.signal()
                return HttpResponse(200, Llsd.toXml(mapOf("ok" to true)).toByteArray())
            }
            return HttpResponse(404, ByteArray(0))
        }
    }

    private fun loginResult(
        agent: UUID,
        port: Int,
        seedCapability: String = "",
    ): LoginResult = LoginResult(
        agentId = agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = UUID.randomUUID().toString(),
        circuitCode = 42,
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
    fun loginRetryClassifierMapsPermanentCodesToAbortAndTransientCodesToRetry() {
        val permanentCodes = listOf(
            "bad_credentials",
            "terms",
            "update_required",
            "critical_message",
            "account_disabled",
            "mfa_required",
            "mfa_failed",
            "  BAD_CREDENTIALS ",
            "Critical_Message",
        )
        for (code in permanentCodes) {
            assertEquals(
                "Expected ABORT for permanent login code '$code'",
                ReconnectAttemptResult.ABORT,
                LoginRetryClassifier.classify(code),
            )
            assertTrue(LoginRetryClassifier.isPermanentFailure(code))
        }

        val retryableCodes = listOf(
            "already_logged_in",
            "ALREADY_LOGGED_IN",
            "network_error",
            "timeout",
            "",
            "   ",
            null,
        )
        for (code in retryableCodes) {
            assertEquals(
                "Expected RETRY for retryable code '$code'",
                ReconnectAttemptResult.RETRY,
                LoginRetryClassifier.classify(code),
            )
            assertFalse(LoginRetryClassifier.isPermanentFailure(code))
        }
    }

    @Test
    fun transientDisconnectAndSameAccountReconnectRestoresGroupsHistoryUnreadAndAwayBusyAnimations() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val sim = ReconnectTestSim()
        val seedUrl = "http://127.0.0.1/caps/seed"
        val chatCapUrl = "http://127.0.0.1/caps/chat-session"
        val http = FakeCapsHttp(seedUrl = seedUrl, chatSessionUrl = chatCapUrl)
        val session = ViewerSession(
            http = http,
            scope = scope,
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        try {
            val g1 = UUID.randomUUID()
            val g2 = UUID.randomUUID()
            val peer = UUID.randomUUID()

            session.connect(loginResult(sim.agent, sim.socket.localPort, seedCapability = seedUrl), grid = Grid.AGNI)
            val _ = session.capabilities.awaitState(what = "initial caps load") {
                it.containsKey("ChatSessionRequest")
            }

            session.setPresence(PresenceStatus.AWAY)
            session.startGroupSession(g1)
            session.startGroupSession(g2)
            http.signal.awaitCondition(what = "initial group starts") {
                http.chatSessionRequests.count { it.first == "start session" } >= 2
            }

            sim.sendGroupChat(g1, peer, "Alice", "Hello group 1")
            sim.sendGroupChat(g2, peer, "Bob", "Hello group 2")
            val _ = session.groupChat.awaitState(what = "group chat messages received") {
                it[g1]?.size == 1 && it[g2]?.size == 1
            }
            session.markGroupChatRead(g1)
            assertEquals(null, session.unreadGroupCounts.value[g1])
            assertEquals(1, session.unreadGroupCounts.value[g2])

            // Trigger a transient disconnect with reconnect intent preserved.
            session.triggerTransientDisconnectForTesting()
            assertEquals(ConnectionState.DISCONNECTED, session.state.value)
            assertNull("Transient disconnect must clear live selfId", session.selfId)
            assertNull("Transient disconnect must clear live selfName", session.selfName)
            assertEquals(
                "Transient disconnect must reset live presence status to ONLINE",
                PresenceStatus.ONLINE,
                session.presenceConfig.value.status,
            )

            val captured = session.currentReconnectSnapshotForTesting()
            assertNotNull("Expected reconnect snapshot after transient disconnect", captured)
            assertEquals(sim.agent, captured!!.agentId)
            assertEquals(Grid.AGNI.key, captured.gridKey)
            assertEquals(listOf(g1, g2), captured.groupSessionOrder)
            assertEquals(PresenceStatus.AWAY, captured.presenceStatus)
            assertEquals(mapOf(g2 to 1), captured.unreadGroupCounts)

            // Reconnect on same account + same grid.
            http.chatSessionRequests.clear()
            sim.animationsReceived.clear()
            val updatesBefore = sim.agentUpdatesReceived.get()

            session.connect(loginResult(sim.agent, sim.socket.localPort, seedCapability = seedUrl), grid = Grid.AGNI)

            // Group chat history, unread counts, and presence status restored immediately.
            assertEquals(PresenceStatus.AWAY, session.presenceConfig.value.status)
            assertEquals(listOf("Hello group 1"), session.groupChat.value[g1]?.map { it.text })
            assertEquals(listOf("Hello group 2"), session.groupChat.value[g2]?.map { it.text })
            assertEquals(null, session.unreadGroupCounts.value[g1])
            assertEquals(1, session.unreadGroupCounts.value[g2])

            // Group sessions rejoined via ChatSessionRequest capability.
            http.signal.awaitCondition(what = "group rejoin via ChatSessionRequest") {
                http.chatSessionRequests.filter { it.first == "start session" }.map { it.second }.toSet() == setOf(g1, g2)
            }
            assertEquals(setOf(g1, g2), session.activeGroupSessions.value)

            // Away animation + AgentUpdate replayed on reconnect.
            sim.signal.awaitCondition(what = "AWAY_ANIM_ID replayed") {
                sim.animationsReceived.any { it == (PresenceStatus.AWAY_ANIM_ID to true) } &&
                    sim.agentUpdatesReceived.get() > updatesBefore
            }

            // Also verify BUSY_ANIM_ID replay on a subsequent transient reconnect without ChatSessionRequest (UDP fallback).
            session.setPresence(PresenceStatus.BUSY)
            sim.signal.awaitCondition(what = "BUSY_ANIM_ID received before transient disconnect") {
                sim.animationsReceived.any { it == (PresenceStatus.BUSY_ANIM_ID to true) }
            }
            session.triggerTransientDisconnectForTesting()
            assertEquals(ConnectionState.DISCONNECTED, session.state.value)
            assertEquals(PresenceStatus.ONLINE, session.presenceConfig.value.status)

            sim.imsReceived.clear()
            sim.animationsReceived.clear()
            session.connect(loginResult(sim.agent, sim.socket.localPort, seedCapability = ""), grid = Grid.AGNI)
            assertEquals(PresenceStatus.BUSY, session.presenceConfig.value.status)

            sim.signal.awaitCondition(what = "UDP group start fallback and BUSY_ANIM_ID replay") {
                val udpGroupStarts = sim.imsReceived
                    .filter { it.dialog == ImDialog.SESSION_GROUP_START }
                    .map { it.sessionId }
                udpGroupStarts.containsAll(listOf(g1, g2)) &&
                    sim.animationsReceived.any { it == (PresenceStatus.BUSY_ANIM_ID to true) }
            }
            assertEquals(setOf(g1, g2), session.activeGroupSessions.value)
        } finally {
            session.logout()
            sim.close()
            scope.cancel()
        }
    }

    @Test
    fun logoutKickAndAccountOrGridSwitchDiscardReconnectSnapshotWithoutLeaking() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val simA = ReconnectTestSim(agent = UUID.fromString("11111111-2222-3333-4444-555555555555"))
        val simB = ReconnectTestSim(agent = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"))
        val simAditi = ReconnectTestSim(agent = simB.agent)
        val http = FakeCapsHttp(seedUrl = "http://127.0.0.1/caps/seed", chatSessionUrl = null)
        val session = ViewerSession(
            http = http,
            scope = scope,
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        try {
            val g1 = UUID.randomUUID()
            val peer = UUID.randomUUID()

            // 1. Explicit logout discards snapshot.
            session.connect(loginResult(simA.agent, simA.socket.localPort, seedCapability = ""), grid = Grid.AGNI)
            session.startGroupSession(g1)
            simA.sendGroupChat(g1, peer, "Alice", "Secret before logout")
            val _ = session.groupChat.awaitState(what = "msg before logout") { it[g1]?.size == 1 }
            session.logout()
            assertNull("Explicit logout must discard reconnect snapshot", session.currentReconnectSnapshotForTesting())

            // 2. Simulator KickUser discards snapshot.
            session.connect(loginResult(simA.agent, simA.socket.localPort, seedCapability = ""), grid = Grid.AGNI)
            session.startGroupSession(g1)
            simA.sendGroupChat(g1, peer, "Alice", "Secret before kick")
            val _ = session.groupChat.awaitState(what = "msg before kick") { it[g1]?.size == 1 }
            simA.sendKick("Kicked by admin")
            val _ = session.state.awaitState(what = "kick disconnect") { it == ConnectionState.DISCONNECTED }
            assertNull("KickUser must discard reconnect snapshot", session.currentReconnectSnapshotForTesting())

            // 3. Transient disconnect followed by different agentId discards snapshot without leaking.
            session.connect(loginResult(simA.agent, simA.socket.localPort, seedCapability = ""), grid = Grid.AGNI)
            session.setPresence(PresenceStatus.AWAY)
            session.startGroupSession(g1)
            simA.sendGroupChat(g1, peer, "Alice", "Account A private group chat")
            val _ = session.groupChat.awaitState(what = "msg for account A") { it[g1]?.size == 1 }
            session.triggerTransientDisconnectForTesting()
            assertEquals(ConnectionState.DISCONNECTED, session.state.value)
            assertNotNull(session.currentReconnectSnapshotForTesting())

            simB.imsReceived.clear()
            simB.animationsReceived.clear()
            session.connect(loginResult(simB.agent, simB.socket.localPort, seedCapability = ""), grid = Grid.AGNI)
            assertEquals("Account B must start ONLINE", PresenceStatus.ONLINE, session.presenceConfig.value.status)
            assertFalse(
                "Account B must not replay Account A AWAY animation",
                simB.animationsReceived.any { it.first == PresenceStatus.AWAY_ANIM_ID },
            )
            assertTrue("Account B must not receive Account A group chat", session.groupChat.value.isEmpty())
            assertTrue("Account B must not receive Account A unread counts", session.unreadGroupCounts.value.isEmpty())
            assertTrue("Account B must not auto-rejoin Account A groups", session.activeGroupSessions.value.isEmpty())
            assertNull(session.currentReconnectSnapshotForTesting())

            // 4. Transient disconnect followed by different gridKey discards snapshot without leaking.
            session.setPresence(PresenceStatus.BUSY)
            simB.signal.awaitCondition(what = "Agni BUSY animation received before disconnect") {
                simB.animationsReceived.any { it == (PresenceStatus.BUSY_ANIM_ID to true) }
            }
            session.startGroupSession(g1)
            simB.sendGroupChat(g1, peer, "Bob", "Agni group chat")
            val _ = session.groupChat.awaitState(what = "msg on Agni") { it[g1]?.size == 1 }
            session.triggerTransientDisconnectForTesting()
            assertEquals(ConnectionState.DISCONNECTED, session.state.value)
            assertNotNull(session.currentReconnectSnapshotForTesting())

            simAditi.animationsReceived.clear()
            session.connect(loginResult(simAditi.agent, simAditi.socket.localPort, seedCapability = ""), grid = Grid.ADITI)
            assertEquals("Aditi must start ONLINE", PresenceStatus.ONLINE, session.presenceConfig.value.status)
            assertFalse(
                "Aditi must not replay Agni BUSY animation",
                simAditi.animationsReceived.any { it.first == PresenceStatus.BUSY_ANIM_ID },
            )
            assertTrue("Aditi must not receive Agni group chat", session.groupChat.value.isEmpty())
            assertTrue("Aditi must not receive Agni unread counts", session.unreadGroupCounts.value.isEmpty())
            assertTrue("Aditi must not auto-rejoin Agni groups", session.activeGroupSessions.value.isEmpty())
            assertNull(session.currentReconnectSnapshotForTesting())
        } finally {
            session.logout()
            simA.close()
            simB.close()
            simAditi.close()
            scope.cancel()
        }
    }

    @Test
    fun groupStartedBeforeCapabilitiesResolveUpgradesToChatSessionRequestWhenCapsSettle() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val sim = ReconnectTestSim()
        val seedUrl = "http://127.0.0.1/caps/seed"
        val chatCapUrl = "http://127.0.0.1/caps/chat-session"
        val seedGate = CompletableDeferred<Unit>()
        val http = FakeCapsHttp(seedUrl = seedUrl, chatSessionUrl = chatCapUrl, seedGate = seedGate)
        val session = ViewerSession(
            http = http,
            scope = scope,
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        try {
            val g1 = UUID.randomUUID()
            assertFalse(session.capabilitiesSettled.value)

            session.connect(loginResult(sim.agent, sim.socket.localPort, seedCapability = seedUrl), grid = Grid.AGNI)
            assertEquals(ConnectionState.CONNECTED, session.state.value)
            assertFalse("Capabilities must not be settled before seed resolves", session.capabilitiesSettled.value)

            // Start group session before capabilities resolve -> falls back to UDP SESSION_GROUP_START.
            session.startGroupSession(g1)
            sim.signal.awaitCondition(what = "initial UDP group start") {
                sim.imsReceived.any { it.dialog == ImDialog.SESSION_GROUP_START && it.sessionId == g1 }
            }
            assertTrue("ChatSessionRequest must not be called before caps resolve", http.chatSessionRequests.isEmpty())

            // Release seed fetch -> publishActiveCapabilities + replayPendingGroupSessions must upgrade g1.
            seedGate.complete(Unit)
            val _ = session.capabilitiesSettled.awaitState(what = "capabilities settled") { it }
            http.signal.awaitCondition(what = "ChatSessionRequest upgrade") {
                http.chatSessionRequests.any { it.first == "start session" && it.second == g1 }
            }
            assertEquals(1, http.chatSessionRequests.count { it.first == "start session" && it.second == g1 })

            // Subsequent teardown resets capabilitiesSettled back to false.
            session.triggerTransientDisconnectForTesting()
            assertFalse("Teardown must reset capabilitiesSettled to false", session.capabilitiesSettled.value)
        } finally {
            session.logout()
            sim.close()
            scope.cancel()
        }
    }

    @Test
    fun blankSeedAndOpenSimWithoutChatSessionRequestStillSettleCapabilities() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val sim = ReconnectTestSim()
        val seedUrl = "http://127.0.0.1/caps/opensim-seed"
        val http = FakeCapsHttp(seedUrl = seedUrl, chatSessionUrl = null)
        val session = ViewerSession(
            http = http,
            scope = scope,
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        try {
            // 1. Blank seed settles immediately.
            session.connect(loginResult(sim.agent, sim.socket.localPort, seedCapability = ""), grid = Grid.OSGRID)
            assertTrue("Blank seed must settle capabilities immediately", session.capabilitiesSettled.value)

            session.logout()
            assertFalse("Logout teardown must reset capabilitiesSettled", session.capabilitiesSettled.value)

            // 2. OpenSim seed returning no ChatSessionRequest still settles capabilities.
            session.connect(loginResult(sim.agent, sim.socket.localPort, seedCapability = seedUrl), grid = Grid.OSGRID)
            val _ = session.capabilitiesSettled.awaitState(what = "OpenSim capabilities settled") { it }
            assertTrue(session.capabilitiesSettled.value)
        } finally {
            session.logout()
            sim.close()
            scope.cancel()
        }
    }

    @Test
    fun groupSessionReadinessTracksInFlightChatSessionRequestAndClearsOnDisconnect() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val sim = ReconnectTestSim()
        val seedUrl = "http://127.0.0.1/caps/seed"
        val chatCapUrl = "http://127.0.0.1/caps/chat-session"
        val groupGate = java.util.concurrent.atomic.AtomicReference(CompletableDeferred<Unit>())
        val http = object : Http {
            val requests = CopyOnWriteArrayList<Pair<String, UUID>>()
            val signal = TestSignal()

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
                    return HttpResponse(200, Llsd.toXml(mapOf("ChatSessionRequest" to chatCapUrl)).toByteArray())
                }
                if (url == chatCapUrl) {
                    val parsed = Llsd.parseXml(body).asLlsdMap().orEmpty()
                    val method = parsed["method"]?.toString().orEmpty()
                    val sid = parsed["session-id"] as? UUID ?: UUID(0, 0)
                    requests += (method to sid)
                    signal.signal()
                    groupGate.get().await()
                    return HttpResponse(200, Llsd.toXml(mapOf("ok" to true)).toByteArray())
                }
                return HttpResponse(404, ByteArray(0))
            }
        }
        val session = ViewerSession(
            http = http,
            scope = scope,
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        try {
            val groupId = UUID.randomUUID()
            session.connect(loginResult(sim.agent, sim.socket.localPort, seedCapability = seedUrl), grid = Grid.AGNI)
            val _ = session.capabilitiesSettled.awaitState(what = "capabilities settled") { it }

            assertFalse(session.isGroupSessionReady(groupId))
            session.startGroupSession(groupId)
            http.signal.awaitCondition(what = "ChatSessionRequest in flight") {
                http.requests.any { it.first == "start session" && it.second == groupId }
            }
            assertFalse(
                "Group session must not be marked ready while ChatSessionRequest is in flight",
                session.isGroupSessionReady(groupId),
            )

            // Release HTTP response -> group transitions to ready.
            val _ = groupGate.get().complete(Unit)
            val _ = session.readyGroupSessions.awaitState(what = "group session ready") { groupId in it }
            assertTrue(session.isGroupSessionReady(groupId))

            // Disconnect clears readiness so stale state cannot leak to the next circuit.
            session.triggerTransientDisconnectForTesting()
            assertFalse("Teardown must clear per-group readiness", session.isGroupSessionReady(groupId))
            assertTrue(session.readyGroupSessions.value.isEmpty())

            // Reconnect with a fresh gated ChatSessionRequest and verify stale readiness from
            // the prior circuit is not restored while the replayed request is still in flight.
            groupGate.set(CompletableDeferred())
            session.connect(loginResult(sim.agent, sim.socket.localPort, seedCapability = seedUrl), grid = Grid.AGNI)
            val _ = session.capabilitiesSettled.awaitState(what = "second capabilities settled") { it }
            assertFalse(session.isGroupSessionReady(groupId))
        } finally {
            session.logout()
            sim.close()
            scope.cancel()
        }
    }

    @Test
    fun transientDisconnectAndSameAccountReconnectRestoresImsConferencesNoticesUnreadAndHydrationDeduplication() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val sim = ReconnectTestSim()
        val http = FakeCapsHttp(seedUrl = "http://127.0.0.1/caps/seed", chatSessionUrl = null)
        val session = ViewerSession(
            http = http,
            scope = scope,
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        try {
            val peerA = UUID.randomUUID()
            val peerB = UUID.randomUUID()
            val peerC = UUID.randomUUID()
            val group1 = UUID.randomUUID()
            val group2 = UUID.randomUUID()
            val notice1Id = UUID.randomUUID()
            val notice2Id = UUID.randomUUID()

            session.connect(loginResult(sim.agent, sim.socket.localPort, seedCapability = ""), grid = Grid.AGNI)

            // Local chat must NOT be preserved in reconnect snapshot.
            sim.sendLocalChat(peerA, "Alice", "Local chatter should not replay")
            // 1:1 IMs: peerA marked read, peerB left unread.
            sim.sendPrivateIm(peerA, "Alice", "Read IM before disconnect")
            sim.sendPrivateIm(peerB, "Bob", "Unread IM before disconnect")
            val _ = session.chat.awaitState(what = "local chat and 1:1 IMs received") { entries ->
                entries.any { it.kind == ChatKind.LOCAL && it.text == "Local chatter should not replay" } &&
                    entries.count { it.kind == ChatKind.IM } == 2
            }
            val imEntryPeerA = session.chat.value.first { it.kind == ChatKind.IM && it.sessionId == peerA }
            val imEntryPeerB = session.chat.value.first { it.kind == ChatKind.IM && it.sessionId == peerB }
            session.markImSessionRead(peerA)
            assertEquals(mapOf(peerB to 1), session.unreadImCounts.value)

            // Active conferences: conf1 left unread, conf2 marked read.
            val conf1 = requireNotNull(
                session.startConferenceSession(
                    participantIds = listOf(peerA, peerB),
                    title = "Build Crew",
                ),
            )
            val conf2 = requireNotNull(
                session.startConferenceSession(
                    participantIds = listOf(peerB, peerC),
                    title = "Scripting Lounge",
                ),
            )
            sim.sendConferenceMessage(conf1, peerA, "Alice", "Conference 1 unread ping")
            sim.sendConferenceMessage(conf2, peerC, "Carol", "Conference 2 read ping")
            val _ = session.conferenceChat.awaitState(what = "conference messages received") { byConf ->
                byConf[conf1]?.size == 1 && byConf[conf2]?.size == 1
            }
            session.markConferenceRead(conf2)
            assertEquals(mapOf(conf1 to 1), session.unreadConferenceCounts.value)

            // Group notices: group1 marked read, group2 left unread.
            sim.sendGroupNotice(notice1Id, group1, peerA, "Alice", "Notice 1", "Body 1")
            sim.sendGroupNotice(notice2Id, group2, peerB, "Bob", "Notice 2", "Body 2")
            val _ = session.groupNotices.awaitState(what = "group notices received") { it.size == 2 }
            val _ = session.unreadGroupNoticeCounts.awaitState(what = "group notice unread counts updated") {
                it[group1] == 1 && it[group2] == 1
            }
            val _ = session.unreadNoticeCount.awaitState(what = "total unread notice count updated") { it == 2 }
            session.markGroupNoticesRead(group1)
            assertEquals(1, session.unreadNoticeCount.value)
            assertEquals(mapOf(group2 to 1), session.unreadGroupNoticeCounts.value)

            // Trigger involuntary transient disconnect.
            session.triggerTransientDisconnectForTesting()
            assertEquals(ConnectionState.DISCONNECTED, session.state.value)
            assertTrue(session.chat.value.isEmpty())
            assertTrue(session.conferenceSessions.value.isEmpty())
            assertTrue(session.conferenceChat.value.isEmpty())
            assertTrue(session.groupNotices.value.isEmpty())
            assertEquals(0, session.unreadNoticeCount.value)
            assertEquals(ReconnectRestoreWatermark.EMPTY, session.reconnectRestoreWatermark.value)

            val captured = session.currentReconnectSnapshotForTesting()
            assertNotNull("Expected reconnect snapshot after transient disconnect", captured)
            assertEquals(
                listOf("Read IM before disconnect", "Unread IM before disconnect"),
                captured!!.imChat.map { it.text },
            )
            assertTrue("Local chat must be excluded from imChat", captured.imChat.all { it.kind == ChatKind.IM })
            assertEquals(imEntryPeerA.id, captured.imReadCursorIds[peerA])
            assertEquals(setOf(conf1, conf2), captured.conferenceSessions.keys)
            assertEquals(listOf("Conference 1 unread ping"), captured.conferenceChat[conf1]?.map { it.text })
            assertEquals(listOf("Conference 2 read ping"), captured.conferenceChat[conf2]?.map { it.text })
            assertEquals(setOf(notice1Id, notice2Id), captured.groupNotices.map { it.id }.toSet())
            assertEquals(1, captured.unreadNoticeCount)
            assertEquals(mapOf(group2 to 1), captured.unreadGroupNoticeCounts)

            // Reconnect on same account + same grid.
            session.connect(loginResult(sim.agent, sim.socket.localPort, seedCapability = ""), grid = Grid.AGNI)

            // Verify restored IMs (without local chat), conferences, notices, and unread totals.
            assertTrue(
                "Local chat must not replay after reconnect",
                session.chat.value.none { it.kind == ChatKind.LOCAL },
            )
            assertEquals(
                listOf("Read IM before disconnect", "Unread IM before disconnect"),
                session.chat.value.map { it.text },
            )
            assertEquals(mapOf(peerB to 1), session.unreadImCounts.value)
            assertEquals(setOf(conf1, conf2), session.conferenceSessions.value.keys)
            assertEquals(listOf("Conference 1 unread ping"), session.conferenceChat.value[conf1]?.map { it.text })
            assertEquals(listOf("Conference 2 read ping"), session.conferenceChat.value[conf2]?.map { it.text })
            assertEquals(mapOf(conf1 to 1), session.unreadConferenceCounts.value)
            assertEquals(2, session.chatUnreadState.value.messagesTotal)
            assertEquals(setOf(notice1Id, notice2Id), session.groupNotices.value.map { it.id }.toSet())
            assertEquals(1, session.unreadNoticeCount.value)
            assertEquals(mapOf(group2 to 1), session.unreadGroupNoticeCounts.value)

            // Verify notification watermark reflects restored entries.
            val watermark = session.reconnectRestoreWatermark.value
            assertEquals(maxOf(imEntryPeerA.id, imEntryPeerB.id), watermark.maxChatId)
            assertTrue(watermark.maxConferenceChatIds.containsKey(conf1))
            assertTrue(watermark.maxConferenceChatIds.containsKey(conf2))
            assertEquals(setOf(notice1Id, notice2Id), watermark.restoredNoticeIds)

            // Hydrating local chat logs after reconnect must deduplicate against restored live IMs
            // without resetting imReadCursorIds or unread counts.
            val duplicateHistorical = ChatEntry(
                id = -10L,
                kind = ChatKind.IM,
                fromId = peerB,
                fromName = "Bob",
                text = "Unread IM before disconnect",
                sessionId = peerB,
                outgoing = false,
                timestampMs = imEntryPeerB.timestampMs,
                isHistorical = true,
            )
            val olderHistorical = ChatEntry(
                id = -11L,
                kind = ChatKind.IM,
                fromId = peerB,
                fromName = "Bob",
                text = "Earlier persisted IM",
                sessionId = peerB,
                outgoing = false,
                timestampMs = imEntryPeerB.timestampMs - 60_000L,
                isHistorical = true,
            )
            session.hydrateChatHistory(listOf(olderHistorical, duplicateHistorical))
            val peerBTexts = session.chat.value
                .filter { it.kind == ChatKind.IM && it.sessionId == peerB }
                .map { it.text }
            assertEquals(listOf("Earlier persisted IM", "Unread IM before disconnect"), peerBTexts)
            session.refreshChatUnreadState()
            assertEquals(mapOf(peerB to 1), session.unreadImCounts.value)

            // Explicit logout clears reconnect restore watermark.
            session.logout()
            assertEquals(ReconnectRestoreWatermark.EMPTY, session.reconnectRestoreWatermark.value)
        } finally {
            session.logout()
            sim.close()
            scope.cancel()
        }
    }

    @Test
    fun accountAndGridSwitchDiscardImConferenceAndNoticeSnapshotWithoutLeaking() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val simA = ReconnectTestSim(agent = UUID.fromString("11111111-2222-3333-4444-555555555555"))
        val simB = ReconnectTestSim(agent = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"))
        val simAditi = ReconnectTestSim(agent = simB.agent)
        val http = FakeCapsHttp(seedUrl = "http://127.0.0.1/caps/seed", chatSessionUrl = null)
        val session = ViewerSession(
            http = http,
            scope = scope,
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        try {
            val peer = UUID.randomUUID()
            val peer2 = UUID.randomUUID()
            val groupId = UUID.randomUUID()

            // Account A on Agni -> transient disconnect -> Account B on Agni.
            session.connect(loginResult(simA.agent, simA.socket.localPort, seedCapability = ""), grid = Grid.AGNI)
            simA.sendPrivateIm(peer, "Alice", "Account A secret IM")
            val confA = requireNotNull(session.startConferenceSession(listOf(peer, peer2), title = "Account A Conf"))
            simA.sendConferenceMessage(confA, peer, "Alice", "Account A conf msg")
            simA.sendGroupNotice(UUID.randomUUID(), groupId, peer, "Alice", "Account A Notice", "Secret")
            val _ = session.chat.awaitState(what = "Account A IM") { it.any { e -> e.kind == ChatKind.IM } }
            val _ = session.conferenceChat.awaitState(what = "Account A conf") { it[confA]?.size == 1 }
            val _ = session.groupNotices.awaitState(what = "Account A notice") { it.size == 1 }
            session.triggerTransientDisconnectForTesting()

            session.connect(loginResult(simB.agent, simB.socket.localPort, seedCapability = ""), grid = Grid.AGNI)
            assertTrue("Account B must not receive Account A IMs", session.chat.value.isEmpty())
            assertTrue("Account B must not receive Account A conferences", session.conferenceSessions.value.isEmpty())
            assertTrue("Account B must not receive Account A conference chat", session.conferenceChat.value.isEmpty())
            assertTrue("Account B must not receive Account A group notices", session.groupNotices.value.isEmpty())
            assertEquals(0, session.unreadNoticeCount.value)
            assertTrue(session.unreadGroupNoticeCounts.value.isEmpty())
            assertEquals(0, session.chatUnreadState.value.messagesTotal)
            assertEquals(ReconnectRestoreWatermark.EMPTY, session.reconnectRestoreWatermark.value)

            // Account B on Agni -> transient disconnect -> Account B on Aditi.
            simB.sendPrivateIm(peer, "Bob", "Agni secret IM")
            val confB = requireNotNull(session.startConferenceSession(listOf(peer, peer2), title = "Agni Conf"))
            simB.sendConferenceMessage(confB, peer, "Bob", "Agni conf msg")
            simB.sendGroupNotice(UUID.randomUUID(), groupId, peer, "Bob", "Agni Notice", "Secret")
            val _ = session.chat.awaitState(what = "Agni IM") { it.any { e -> e.kind == ChatKind.IM } }
            val _ = session.conferenceChat.awaitState(what = "Agni conf") { it[confB]?.size == 1 }
            val _ = session.groupNotices.awaitState(what = "Agni notice") { it.size == 1 }
            session.triggerTransientDisconnectForTesting()

            session.connect(loginResult(simAditi.agent, simAditi.socket.localPort, seedCapability = ""), grid = Grid.ADITI)
            assertTrue("Aditi must not receive Agni IMs", session.chat.value.isEmpty())
            assertTrue("Aditi must not receive Agni conferences", session.conferenceSessions.value.isEmpty())
            assertTrue("Aditi must not receive Agni conference chat", session.conferenceChat.value.isEmpty())
            assertTrue("Aditi must not receive Agni group notices", session.groupNotices.value.isEmpty())
            assertEquals(0, session.unreadNoticeCount.value)
            assertTrue(session.unreadGroupNoticeCounts.value.isEmpty())
            assertEquals(0, session.chatUnreadState.value.messagesTotal)
            assertEquals(ReconnectRestoreWatermark.EMPTY, session.reconnectRestoreWatermark.value)
        } finally {
            session.logout()
            simA.close()
            simB.close()
            simAditi.close()
            scope.cancel()
        }
    }

    @Test
    fun retainedReconnectAgentIdSurvivesTransientDisconnectAndClearsOnSnapshotClearOrLogout() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val sim = ReconnectTestSim()
        val http = FakeCapsHttp(seedUrl = "", chatSessionUrl = null)
        val session = ViewerSession(
            http = http,
            scope = scope,
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        try {
            assertNull("Fresh session must have no selfId", session.selfId)
            assertNull("Fresh session must have no retainedReconnectAgentId", session.retainedReconnectAgentId)

            session.connect(loginResult(sim.agent, sim.socket.localPort), grid = Grid.AGNI)
            assertEquals(sim.agent, session.selfId)
            assertNull(session.retainedReconnectAgentId)

            session.triggerTransientDisconnectForTesting()
            assertNull("Transient teardown must clear selfId", session.selfId)
            assertEquals(
                "Transient teardown must retain agent ID for reconnect continuity",
                sim.agent,
                session.retainedReconnectAgentId,
            )

            session.clearReconnectSnapshot()
            assertNull(
                "clearReconnectSnapshot must clear retainedReconnectAgentId",
                session.retainedReconnectAgentId,
            )

            session.connect(loginResult(sim.agent, sim.socket.localPort), grid = Grid.AGNI)
            assertEquals(sim.agent, session.selfId)

            session.logout()
            assertNull("Explicit logout must clear selfId", session.selfId)
            assertNull("Explicit logout must clear retainedReconnectAgentId", session.retainedReconnectAgentId)
        } finally {
            session.logout()
            sim.close()
            scope.cancel()
        }
    }

    private class FakeVoiceEngine : VoiceEngine {
        val createdPeers = AtomicInteger(0)

        override fun createPeerConnection(iceServers: List<IceServerConfig>): VoicePeerConnection {
            createdPeers.incrementAndGet()
            return object : VoicePeerConnection {
                override var listener: VoicePeerListener? = null
                private val channel = object : VoiceDataChannel {
                    override var listener: VoiceDataChannelListener? = null
                    override var isOpen: Boolean = false
                    override fun send(text: String): Boolean = isOpen
                    override fun close() {
                        isOpen = false
                    }
                }

                override fun createDataChannel(label: String): VoiceDataChannel = channel
                override fun addMicrophoneTrack(): Boolean = true
                override suspend fun createOffer(iceRestart: Boolean): String = "v=0\r\no=- 1 1 IN IP4 127.0.0.1\r\ns=-\r\nt=0 0\r\n"
                override suspend fun setLocalDescription(sdp: String) = Unit
                override fun updateIceServers(iceServers: List<IceServerConfig>) = Unit
                override suspend fun setRemoteDescription(sdp: String) {
                    listener?.onIceConnectionConnected()
                    channel.isOpen = true
                    channel.listener?.onOpen()
                }
                override fun setMicrophoneEnabled(enabled: Boolean) = Unit
                override fun close() = Unit
            }
        }
    }

    private class FakeVoiceCapsHttp(
        private val seedUrl: String,
    ) : Http {
        val provisionRequests = AtomicInteger(0)
        private val provisionUrl = "http://127.0.0.1/caps/provision-voice"
        private val parcelVoiceUrl = "http://127.0.0.1/caps/parcel-voice"
        private val signalingUrl = "http://127.0.0.1/caps/voice-signaling"
        private val chatSessionUrl = "http://127.0.0.1/caps/chat-session"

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
        ): HttpResponse = when (url) {
            seedUrl -> HttpResponse(
                200,
                Llsd.toXml(
                    mapOf(
                        "ProvisionVoiceAccountRequest" to provisionUrl,
                        "ParcelVoiceInfoRequest" to parcelVoiceUrl,
                        "VoiceSignalingRequest" to signalingUrl,
                        "ChatSessionRequest" to chatSessionUrl,
                    ),
                ).toByteArray(),
            )

            chatSessionUrl -> HttpResponse(200, Llsd.toXml(mapOf("ok" to true)).toByteArray())

            parcelVoiceUrl -> HttpResponse(
                200,
                Llsd.toXml(
                    mapOf(
                        "parcel_local_id" to 7,
                        "region_name" to "Continuity Region",
                        "voice_credentials" to mapOf(
                            "channel_uri" to "sip:spatial-channel",
                            "channel_credentials" to "spatial-cred",
                            "voice_server_type" to "webrtc",
                        ),
                    ),
                ).toByteArray(),
            )

            provisionUrl -> {
                val text = body.decodeToString()
                if ("logout" in text) {
                    HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())
                } else {
                    provisionRequests.incrementAndGet()
                    HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "viewer_session" to "vs-continuity",
                                "jsep" to mapOf(
                                    "type" to "answer",
                                    "sdp" to "v=0\r\no=- 2 2 IN IP4 127.0.0.1\r\ns=-\r\nt=0 0\r\n",
                                ),
                                "ice_servers" to listOf(mapOf("urls" to listOf("stun:voice.example:3478"))),
                            ),
                        ).toByteArray(),
                    )
                }
            }

            signalingUrl -> HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())

            else -> HttpResponse(404, ByteArray(0))
        }
    }

    @Test
    fun clearVoiceContinuityClearsVoiceStateAndPreventsSameGridAutoRejoin() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val sim = ReconnectTestSim()
        val seedUrl = "http://127.0.0.1/caps/voice-seed"
        val http = FakeVoiceCapsHttp(seedUrl = seedUrl)
        val engine = FakeVoiceEngine()
        val session = ViewerSession(
            http = http,
            scope = scope,
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        session.voice.engine = engine
        try {
            // Calling clearVoiceContinuity() when voice is already IDLE must be a safe no-op.
            assertEquals(VoiceSessionState.IDLE, session.voice.state.value)
            assertFalse(session.voice.voiceContinuityActive.value)
            session.clearVoiceContinuity()
            assertEquals(VoiceSessionState.IDLE, session.voice.state.value)
            assertFalse(session.voice.voiceContinuityActive.value)
            assertNull(session.activeVoiceChannelLabel.value)
            assertNull(session.activeMultiagentCall.value)

            session.connect(loginResult(sim.agent, sim.socket.localPort, seedCapability = seedUrl), grid = Grid.AGNI)
            val _ = session.capabilitiesSettled.awaitState(what = "voice caps settled") { it }

            val callId = UUID.randomUUID()
            val joined = session.acceptVoiceCall(
                IncomingVoiceCall(
                    sessionId = callId,
                    fromAgentId = UUID.randomUUID(),
                    fromName = "Alice",
                    label = "Alice Voice Call",
                    isGroupCall = false,
                    channelInfo = VoiceChannelInfo(
                        channel = "sip:multiagent-call",
                        credentials = "call-cred",
                    ),
                ),
            )
            assertTrue("Expected multiagent voice call join to succeed", joined)
            val _ = session.voice.state.awaitState(what = "voice connected") { it == VoiceSessionState.CONNECTED }
            assertTrue(session.voice.voiceContinuityActive.value)
            assertEquals("Alice Voice Call", session.activeVoiceChannelLabel.value)
            assertNotNull(session.activeMultiagentCall.value)
            val provisionsBeforeDisconnect = http.provisionRequests.get()

            // Transient disconnect preserves voice continuity and active call labels for auto-reconnect.
            session.triggerTransientDisconnectForTesting()
            assertEquals(ConnectionState.DISCONNECTED, session.state.value)
            assertTrue("Transient disconnect must preserve voiceContinuityActive", session.voice.voiceContinuityActive.value)
            assertEquals("Alice Voice Call", session.activeVoiceChannelLabel.value)
            assertNotNull(session.activeMultiagentCall.value)

            // Preserving reconnect state during a retry timeout cleanup must keep voice continuity intact.
            session.cancelConnection(preserveReconnectState = true)
            assertTrue("cancelConnection(preserveReconnectState = true) must preserve voiceContinuityActive", session.voice.voiceContinuityActive.value)

            // Terminal cleanup clears voice continuity, rejoin intent, and active call labels.
            session.clearVoiceContinuity()
            assertFalse("clearVoiceContinuity must clear voiceContinuityActive", session.voice.voiceContinuityActive.value)
            assertNull("clearVoiceContinuity must clear activeVoiceChannelLabel", session.activeVoiceChannelLabel.value)
            assertNull("clearVoiceContinuity must clear activeMultiagentCall", session.activeMultiagentCall.value)

            // Manual login on the same grid must NOT auto-rejoin the abandoned voice call.
            session.connect(loginResult(sim.agent, sim.socket.localPort, seedCapability = seedUrl), grid = Grid.AGNI)
            val _ = session.capabilitiesSettled.awaitState(what = "second login caps settled") { it }
            assertEquals(VoiceSessionState.IDLE, session.voice.state.value)
            assertFalse("Same-grid login after clearVoiceContinuity must not re-enable voiceContinuityActive", session.voice.voiceContinuityActive.value)
            assertNull(session.activeVoiceChannelLabel.value)
            assertNull(session.activeMultiagentCall.value)
            assertEquals(
                "Same-grid login after clearVoiceContinuity must not provision voice auto-rejoin",
                provisionsBeforeDisconnect,
                http.provisionRequests.get(),
            )
        } finally {
            session.logout()
            sim.close()
            scope.cancel()
        }
    }

    @Test
    fun kickUserTeardownClearsVoiceContinuityAndPreventsSameGridAutoRejoin() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val sim = ReconnectTestSim()
        val seedUrl = "http://127.0.0.1/caps/kick-voice-seed"
        val http = FakeVoiceCapsHttp(seedUrl = seedUrl)
        val engine = FakeVoiceEngine()
        val session = ViewerSession(
            http = http,
            scope = scope,
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        session.voice.engine = engine
        try {
            session.connect(loginResult(sim.agent, sim.socket.localPort, seedCapability = seedUrl), grid = Grid.AGNI)
            val _ = session.capabilitiesSettled.awaitState(what = "voice caps settled before kick") { it }

            val callId = UUID.randomUUID()
            val joined = session.acceptVoiceCall(
                IncomingVoiceCall(
                    sessionId = callId,
                    fromAgentId = UUID.randomUUID(),
                    fromName = "Bob",
                    label = "Bob Voice Call",
                    isGroupCall = false,
                    channelInfo = VoiceChannelInfo(
                        channel = "sip:kick-call",
                        credentials = "kick-cred",
                    ),
                ),
            )
            assertTrue("Expected multiagent voice call join to succeed before kick", joined)
            val _ = session.voice.state.awaitState(what = "voice connected before kick") { it == VoiceSessionState.CONNECTED }
            assertTrue(session.voice.voiceContinuityActive.value)
            assertEquals("Bob Voice Call", session.activeVoiceChannelLabel.value)
            assertNotNull(session.activeMultiagentCall.value)
            val provisionsBeforeKick = http.provisionRequests.get()

            // Simulator KickUser must tear down with preserveVoiceIntent = false.
            sim.sendKick("Kicked by admin")
            val _ = session.state.awaitState(what = "kick disconnect") { it == ConnectionState.DISCONNECTED }
            assertFalse("KickUser teardown must clear voiceContinuityActive", session.voice.voiceContinuityActive.value)
            assertNull("KickUser teardown must clear activeVoiceChannelLabel", session.activeVoiceChannelLabel.value)
            assertNull("KickUser teardown must clear activeMultiagentCall", session.activeMultiagentCall.value)
            assertNull("KickUser teardown must discard reconnect snapshot", session.currentReconnectSnapshotForTesting())

            // Subsequent manual login on the same grid must not auto-rejoin the pre-kick voice call.
            session.connect(loginResult(sim.agent, sim.socket.localPort, seedCapability = seedUrl), grid = Grid.AGNI)
            val _ = session.capabilitiesSettled.awaitState(what = "post-kick caps settled") { it }
            assertEquals(VoiceSessionState.IDLE, session.voice.state.value)
            assertFalse("Same-grid login after kick must not re-enable voiceContinuityActive", session.voice.voiceContinuityActive.value)
            assertNull(session.activeVoiceChannelLabel.value)
            assertNull(session.activeMultiagentCall.value)
            assertEquals(
                "Same-grid login after kick must not provision voice auto-rejoin",
                provisionsBeforeKick,
                http.provisionRequests.get(),
            )
        } finally {
            session.logout()
            sim.close()
            scope.cancel()
        }
    }
}
