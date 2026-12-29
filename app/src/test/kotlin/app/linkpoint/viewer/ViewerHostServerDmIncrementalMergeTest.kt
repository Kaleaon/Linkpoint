package app.linkpoint.viewer

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.awaitFirst
import app.linkpoint.core.awaitState
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.ServerDmHistoryClient
import app.linkpoint.core.net.ServerDmMessage
import app.linkpoint.core.net.WireWriter
import app.linkpoint.viewer.data.ChatHistoryHydrator
import app.linkpoint.viewer.data.ChatLogRecord
import app.linkpoint.viewer.data.ChatLogStore
import app.linkpoint.viewer.data.Prefs
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketAddress
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Behavioral tests verifying that [ViewerHost] hydrates local logs and group chats once on
 * [ConnectionState.CONNECTED] without per-page full re-hydration, lets [app.linkpoint.core.ViewerSession]
 * merge incoming 26.5 server DM pages incrementally, produces the exact same transcript as full
 * hydration, and restores local IMs in a single pass when [ViewerHost.setServerDmHistorySyncEnabled]
 * is toggled off while connected.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class ViewerHostServerDmIncrementalMergeTest {

    private class LocalUdpSim(
        val agent: UUID = UUID.fromString("11111111-2222-3333-4444-555555555555"),
    ) : AutoCloseable {
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 100 }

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
                                    .str1("Test Region")
                                    .uuid(UUID.randomUUID())
                                    .bool(false)
                                    .f32(20f)
                                    .toByteArray(),
                                true,
                            ),
                        )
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

        private fun send(out: Outgoing) {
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

    private fun loginResult(agent: UUID, port: Int, seedCapability: String): LoginResult = LoginResult(
        agentId = agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = UUID.randomUUID().toString(),
        circuitCode = 88,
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

    private fun timeUuid(seq: Int): String = String.format("%08x-0000-11f1-8000-000000000001", seq)

    @Test
    fun `20 initial server DM pages hydrate group chats once, avoid duplicate chat overwrites, match full hydration, and restore local IMs on toggle-off`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences("server_dm_incremental_merge_test", Context.MODE_PRIVATE)
        val _ = sp.edit().clear().commit()
        val prefs = Prefs(sp).apply {
            gridKey = Grid.AGNI.key
            rememberedName = "Test Resident"
            chatLogsEnabled = true
            serverDmHistorySyncEnabled = true
        }

        val selfId = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val groupId = UUID.fromString("77777777-6666-5555-4444-333333333333")
        val peerCount = 20
        val msgsPerPeer = 3
        val peers = (1..peerCount).map { idx ->
            UUID(0x2000L, idx.toLong())
        }

        val baseTs = 1_760_000_000_000L
        val serverDmsByPeer = LinkedHashMap<UUID, List<ServerDmMessage>>()
        val pagesByConvId = LinkedHashMap<String, ByteArray>()
        val conversationSummaries = ArrayList<Map<String, Any>>(peerCount)

        var msgSeq = 1
        for ((peerIdx, peerId) in peers.withIndex()) {
            val convId = ServerDmHistoryClient.directConversationId(selfId, peerId)
            val peerName = "Peer ${peerIdx + 1}"
            val peerMsgs = ArrayList<ServerDmMessage>(msgsPerPeer)
            val llsdRows = ArrayList<Map<String, Any>>(msgsPerPeer)
            for (m in 0 until msgsPerPeer) {
                val idStr = timeUuid(msgSeq++)
                val ts = baseTs + ((peerIdx * 10L + m) * 60_000L)
                val iso = Instant.ofEpochMilli(ts).toString()
                val text = if (m == 0) "Shared msg peer ${peerIdx + 1}" else "Server msg $m from $peerName"
                val fromId = if (m == 0) selfId else peerId
                val fromName = if (m == 0) "Test Resident" else peerName
                peerMsgs.add(
                    ServerDmMessage(
                        conversationId = convId,
                        msgId = idStr,
                        fromId = fromId,
                        fromName = fromName,
                        message = text,
                        dialog = 0,
                        createdAtIso = iso,
                        timestampMs = ts,
                        key = ServerDmHistoryClient.parseTimeUuid(idStr)!!,
                    ),
                )
                llsdRows.add(
                    mapOf(
                        "conversation_id" to convId,
                        "msg_id" to idStr,
                        "from_id" to fromId.toString(),
                        "from_name" to fromName,
                        "message" to text,
                        "dialog" to 0,
                        "created_at" to iso,
                    ),
                )
            }
            serverDmsByPeer[peerId] = peerMsgs
            conversationSummaries.add(
                mapOf(
                    "conversation_type" to "direct",
                    "conversation_id" to convId,
                    "other_participant_id" to peerId.toString(),
                    "last_msg_id" to peerMsgs.last().msgId,
                ),
            )
            val pagePayload = mapOf(
                "conversation_id" to convId,
                "limit" to ServerDmHistoryClient.DEFAULT_PAGE_LIMIT,
                "messages" to llsdRows.reversed(), // Server returns newest-first descending UUIDv1 order.
            )
            pagesByConvId[convId] = Llsd.toXml(pagePayload).toByteArray(Charsets.UTF_8)
        }

        val seedUrl = "https://198.51.100.20/caps/seed"
        val convsUrl = "https://198.51.100.20/caps/persistent-convs"
        val historyUrl = "https://198.51.100.20/caps/persistent-history"
        val conversationsXml = Llsd.toXml(conversationSummaries).toByteArray(Charsets.UTF_8)

        val requestedUrls = java.util.concurrent.CopyOnWriteArrayList<String>()
        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                requestedUrls.add("GET $url")
                return when (url) {
                    convsUrl -> HttpResponse(200, conversationsXml)
                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                requestedUrls.add("POST $url")
                return when (url) {
                    seedUrl -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                Caps.CAP_PERSISTENT_CHAT_CONVERSATIONS to convsUrl,
                                Caps.CAP_PERSISTENT_CHAT_HISTORY to historyUrl,
                            ),
                        ).toByteArray(Charsets.UTF_8),
                    )

                    historyUrl -> {
                        val req = Llsd.parseXml(body).asLlsdMap().orEmpty()
                        val convId = req["conversation_id"]?.toString().orEmpty()
                        val pageBytes = pagesByConvId[convId]
                        if (pageBytes != null) {
                            HttpResponse(200, pageBytes)
                        } else {
                            HttpResponse(404, ByteArray(0))
                        }
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }
        }

        val host = ViewerHost(
            app = app,
            prefs = prefs,
            httpOverride = http,
            initialEndpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        val sim = LocalUdpSim(agent = selfId)
        val accountKey = prefs.canonicalAccountScope(Grid.AGNI.key, "Test Resident")
        host.chatLogStore.clear(accountKey, null)

        // Seed local ChatLogStore with local chat, overlapping + local-only IMs for peer 0, and a group chat.
        val firstPeer = peers.first()
        val firstImSession = Messages.imSessionId(selfId, firstPeer)
        val firstPeerServerTs = serverDmsByPeer[firstPeer]!!.first().timestampMs
        host.chatLogStore.append(
            accountKey,
            ChatLogRecord(
                timestampMs = baseTs - 300_000L,
                channelKey = ChatLogStore.CHANNEL_LOCAL,
                channelLabel = "Local Chat",
                senderName = "Bystander",
                message = "Local sandbox greeting",
                outgoing = false,
            ),
        )
        host.chatLogStore.append(
            accountKey,
            ChatLogRecord(
                timestampMs = baseTs - 200_000L,
                channelKey = "im_$firstImSession",
                channelLabel = "IM · Peer 1",
                senderName = "Peer 1",
                message = "Local-only older IM",
                outgoing = false,
            ),
        )
        // Overlaps with firstPeer's server msg 0 (with 10s device clock skew).
        host.chatLogStore.append(
            accountKey,
            ChatLogRecord(
                timestampMs = firstPeerServerTs + 10_000L,
                channelKey = "im_$firstImSession",
                channelLabel = "IM · Peer 1",
                senderName = "Test Resident",
                message = "Shared msg peer 1",
                outgoing = true,
            ),
        )
        host.chatLogStore.append(
            accountKey,
            ChatLogRecord(
                timestampMs = baseTs - 100_000L,
                channelKey = "group_$groupId",
                channelLabel = "Group · Builders",
                senderName = "Peer 1",
                message = "Group log entry",
                outgoing = false,
            ),
        )

        val groupChatEmissions = AtomicInteger(0)
        val chatEmissions = AtomicInteger(0)
        val groupCollector = host.scope.launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            var first = true
            host.session.groupChat.collect { value ->
                if (first) {
                    first = false
                } else if (value.isNotEmpty()) {
                    val _ = groupChatEmissions.incrementAndGet()
                }
            }
        }
        val chatCollector = host.scope.launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            var first = true
            host.session.chat.collect { value ->
                if (first) {
                    first = false
                } else if (value.isNotEmpty()) {
                    val _ = chatEmissions.incrementAndGet()
                }
            }
        }

        try {
            host.session.connect(loginResult(selfId, sim.socket.localPort, seedUrl), grid = Grid.AGNI)
            assertEquals(ConnectionState.CONNECTED, host.session.state.value)
            host.networkMonitor.setOnlineStatus(true)

            val expectedTotalHistorical = 1 + 1 + (peerCount * msgsPerPeer) // 1 local + 1 local-only IM + 60 server DMs
            val onlineGuard = launch(Dispatchers.Default) {
                host.networkMonitor.isOnline.collect { online ->
                    if (!online) host.networkMonitor.setOnlineStatus(true)
                }
            }
            try {
                val _ = withTimeoutOrNull(5_000L) {
                    val _ = combine(
                        host.session.serverDmHistory,
                        host.session.chat,
                        host.session.groupChat,
                        host.session.chatHistoryHydrationInvocationsFlow,
                        host.session.groupChatHistoryHydrationInvocationsFlow,
                    ) { dmHistory, chatEntries, groupChats, chatHydrations, groupHydrations ->
                        dmHistory.size >= peerCount &&
                            chatEntries.count { it.isHistorical } >= expectedTotalHistorical &&
                            !groupChats[groupId].isNullOrEmpty() &&
                            chatHydrations >= 1 &&
                            groupHydrations >= 1
                    }.first { it }
                }
            } finally {
                onlineGuard.cancel()
            }
            assertEquals(
                "Timed out waiting for hydration: accountKey=${host.activeAccountKey()} expectedAccountKey=$accountKey " +
                    "capsSettled=${host.session.capabilitiesSettled.value} " +
                    "urls=$requestedUrls " +
                    "serverDmPeers=${host.session.serverDmHistory.value.size} " +
                    "histChat=${host.session.chat.value.count { it.isHistorical }} " +
                    "groupKeys=${host.session.groupChat.value.keys}",
                peerCount,
                host.session.serverDmHistory.value.size,
            )
            assertEquals(expectedTotalHistorical, host.session.chat.value.count { it.isHistorical })
            assertFalse(host.session.groupChat.value[groupId].isNullOrEmpty())
            // Brief settle to ensure no trailing re-hydration emissions occur.
            delay(100L)

            // Regression guard: real invocation counters verify group chat and local chat hydrate ONCE on connect,
            // not once per server DM page (StateFlow emission counts alone could mask equal-value/conflated calls).
            assertEquals(
                "hydrateGroupChatHistory must be invoked only once on connect",
                1,
                host.session.groupChatHistoryHydrationInvocations,
            )
            assertEquals(
                "hydrateChatHistory must be invoked only once on connect",
                1,
                host.session.chatHistoryHydrationInvocations,
            )
            assertEquals("Group chat must be hydrated only once on connect", 1, groupChatEmissions.get())
            // Regression guard: _chat must not suffer duplicate per-page overwrites (at most 1 local + 20 pages = 21).
            assertTrue(
                "Expected <= ${peerCount + 1} _chat emissions, got ${chatEmissions.get()}",
                chatEmissions.get() <= peerCount + 1,
            )

            // Final historical transcript must match full ChatHistoryHydrator output.
            val expectedFull = ChatHistoryHydrator.hydrate(
                recordsByChannel = host.chatLogStore.loadRecentByChannel(accountKey),
                selfId = selfId,
                knownNames = host.session.knownNames.value,
                friends = host.session.friends.value,
                serverDmByPeer = serverDmsByPeer,
                liveEntries = host.session.chat.value.filterNot { it.isHistorical },
            )
            val actualHistorical = host.session.chat.value.filter { it.isHistorical }
            assertEquals(expectedFull.chatEntries.size, actualHistorical.size)
            assertEquals(
                expectedFull.chatEntries.map { Triple(it.kind, it.text, it.serverMessageId) },
                actualHistorical.map { Triple(it.kind, it.text, it.serverMessageId) },
            )

            // Toggle server DM sync off while connected: server DMs clear and local IMs (including the
            // previously replaced "Shared msg peer 1" local log entry) are restored in a single pass.
            host.setServerDmHistorySyncEnabled(false)
            val _ = combine(
                host.session.chat,
                host.session.chatHistoryHydrationInvocationsFlow,
            ) { entries, chatHydrations ->
                chatHydrations >= 2 &&
                    entries.none { it.serverMessageId != null } &&
                    entries.any { it.kind == ChatKind.IM && it.text == "Shared msg peer 1" && it.serverMessageId == null }
            }.awaitFirst(timeoutMs = 5_000L, what = "server DM toggle-off") { it }
            val afterToggleOff = host.session.chat.value.filter { it.isHistorical }
            assertFalse(afterToggleOff.any { it.serverMessageId != null })
            assertEquals(
                listOf("Local sandbox greeting", "Local-only older IM", "Shared msg peer 1"),
                afterToggleOff.map { it.text },
            )
            // Group chat must still be intact and not needlessly re-hydrated on toggle-off.
            assertEquals(
                "hydrateChatHistory must run exactly once more on toggle-off",
                2,
                host.session.chatHistoryHydrationInvocations,
            )
            assertEquals(
                "hydrateGroupChatHistory must not be re-invoked on toggle-off",
                1,
                host.session.groupChatHistoryHydrationInvocations,
            )
            assertEquals(1, groupChatEmissions.get())
            assertEquals(listOf("Group log entry"), host.session.groupChat.value[groupId]?.map { it.text })
        } finally {
            groupCollector.cancel()
            chatCollector.cancel()
            host.session.logout()
            host.chatLogStore.clear(accountKey, null)
            host.scope.cancel()
            sim.close()
        }
    }

    @Test
    fun `repeated identical IM within 120s preserves earlier historical entry across local hydration and toggle-off`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences("server_dm_repeated_im_test", Context.MODE_PRIVATE)
        val _ = sp.edit().clear().commit()
        val prefs = Prefs(sp).apply {
            gridKey = Grid.AGNI.key
            rememberedName = "Test Resident"
            chatLogsEnabled = true
            serverDmHistorySyncEnabled = true
        }

        val selfId = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val peerId = UUID(0x3000L, 1L)
        val imSession = Messages.imSessionId(selfId, peerId)
        val seedUrl = "https://198.51.100.21/caps/seed"
        val http = object : Http {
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
                seedUrl -> HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray(Charsets.UTF_8))
                else -> HttpResponse(404, ByteArray(0))
            }
        }

        val host = ViewerHost(
            app = app,
            prefs = prefs,
            httpOverride = http,
            initialEndpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        val sim = LocalUdpSim(agent = selfId)
        val accountKey = prefs.canonicalAccountScope(Grid.AGNI.key, "Test Resident")
        host.chatLogStore.clear(accountKey, null)

        // Seed an earlier historical outgoing IM "ok" within 120s of now.
        val earlierTs = System.currentTimeMillis() - 30_000L
        host.chatLogStore.append(
            accountKey,
            ChatLogRecord(
                timestampMs = earlierTs,
                channelKey = "im_$imSession",
                channelLabel = "IM · Peer 1",
                senderName = "Test Resident",
                message = "ok",
                outgoing = true,
            ),
        )

        try {
            host.session.connect(loginResult(selfId, sim.socket.localPort, seedUrl), grid = Grid.AGNI)
            assertEquals(ConnectionState.CONNECTED, host.session.state.value)

            val _ = host.session.chatHistoryHydrationInvocationsFlow.awaitState(
                timeoutMs = 5_000L,
                what = "initial chat history hydration",
            ) { it >= 1 }

            // Send a second identical live IM "ok" within the 120s window and wait for ChatLogStore to persist it.
            val appendsBeforeLiveIm = host.chatLogStore.appendCount.value
            host.session.sendInstantMessage(peerId, "ok", peerName = "Peer 1")
            val _ = host.chatLogStore.appendCount.awaitState(
                timeoutMs = 5_000L,
                what = "live IM persisted to ChatLogStore",
            ) { it > appendsBeforeLiveIm }

            // Toggle server DM sync off mid-session, triggering launchLocalChatHistoryHydration while the live IM is present.
            host.setServerDmHistorySyncEnabled(false)
            val _ = host.session.chatHistoryHydrationInvocationsFlow.awaitState(
                timeoutMs = 5_000L,
                what = "toggle-off chat history hydration",
            ) { it >= 2 }

            val imEntries = host.session.chat.value.filter { it.kind == ChatKind.IM && it.sessionId == imSession && it.text == "ok" }
            val storedRecords = host.chatLogStore.loadRecentByChannel(accountKey)["im_$imSession"].orEmpty()
            assertEquals(
                "Single live-deduplication pass must keep the earlier historical IM alongside the live IM; " +
                    "storedRecords=$storedRecords chat=${host.session.chat.value}",
                1,
                imEntries.count { it.isHistorical },
            )
            assertEquals(1, imEntries.count { !it.isHistorical })
        } finally {
            host.session.logout()
            host.chatLogStore.clear(accountKey, null)
            host.scope.cancel()
            sim.close()
        }
    }

    @Test
    fun `early toggle-off before initial hydration completes still hydrates group chat once`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences("server_dm_early_toggle_off_test", Context.MODE_PRIVATE)
        val _ = sp.edit().clear().commit()
        val prefs = Prefs(sp).apply {
            gridKey = Grid.AGNI.key
            rememberedName = "Test Resident"
            chatLogsEnabled = true
            serverDmHistorySyncEnabled = true
        }

        val selfId = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val groupId = UUID.fromString("88888888-6666-5555-4444-333333333333")
        val seedUrl = "https://198.51.100.22/caps/seed"
        val http = object : Http {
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
                seedUrl -> HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray(Charsets.UTF_8))
                else -> HttpResponse(404, ByteArray(0))
            }
        }

        val host = ViewerHost(
            app = app,
            prefs = prefs,
            httpOverride = http,
            initialEndpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        val sim = LocalUdpSim(agent = selfId)
        val accountKey = prefs.canonicalAccountScope(Grid.AGNI.key, "Test Resident")
        host.chatLogStore.clear(accountKey, null)
        host.chatLogStore.append(
            accountKey,
            ChatLogRecord(
                timestampMs = 1_760_000_000_000L,
                channelKey = "group_$groupId",
                channelLabel = "Group · EarlyToggle",
                senderName = "Peer 1",
                message = "Historical group message",
                outgoing = false,
            ),
        )

        try {
            host.session.connect(loginResult(selfId, sim.socket.localPort, seedUrl), grid = Grid.AGNI)
            assertEquals(ConnectionState.CONNECTED, host.session.state.value)
            // Toggle off immediately after connect while initial chatHydrationJob may still be in flight.
            host.setServerDmHistorySyncEnabled(false)

            val _ = combine(
                host.session.groupChatHistoryHydrationInvocationsFlow,
                host.session.groupChat,
            ) { groupHydrations, groupChats ->
                groupHydrations >= 1 && !groupChats[groupId].isNullOrEmpty()
            }.awaitFirst(timeoutMs = 5_000L, what = "early toggle-off group chat hydration") { it }
            assertEquals(listOf("Historical group message"), host.session.groupChat.value[groupId]?.map { it.text })
            assertEquals(1, host.session.groupChatHistoryHydrationInvocations)
        } finally {
            host.session.logout()
            host.chatLogStore.clear(accountKey, null)
            host.scope.cancel()
            sim.close()
        }
    }
}
