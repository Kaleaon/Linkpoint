package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.login.LoginRetryClassifier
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
}
