package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.PendingOffer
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
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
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
import java.util.concurrent.LinkedBlockingQueue

/**
 * Protocol and session tests for ad-hoc multi-resident conference chat sessions:
 * binary bucket packing, IM_SESSION_CONFERENCE_START, UDP & EventQueue invitations,
 * accept/decline/leave, roster updates, force-close, unread counts, and MuteFlags.TEXT_CHAT.
 */
class ConferenceSessionTest {

    private class ConferenceTestSim : AutoCloseable {
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 150 }
        val agent: UUID = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val imsReceived = CopyOnWriteArrayList<Incoming.InstantMessage>()

        val imsSignal = TestSignal()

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
                                    .str1("Conference Region")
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
                            imsSignal.signal()
                        }
                    }
                }
            }
        }.apply {
            isDaemon = true
            start()
        }

        fun send(msg: Outgoing) {
            val dest = client ?: return
            val encoded = PacketCodec.encode(++seq, if (msg.reliable) PacketFlags.RELIABLE else 0, msg.id, msg.body)
            val _ = runCatching { socket.send(DatagramPacket(encoded, encoded.size, dest)) }
        }

        fun injectIm(
            fromId: UUID,
            fromName: String,
            dialog: Int,
            sessionId: UUID,
            message: String,
            binaryBucket: ByteArray = ByteArray(0),
            fromGroup: Boolean = false,
            timestampSec: Long = 1_765_000_000L,
            offline: Int = 0,
        ) {
            val body = WireWriter()
                .uuid(fromId)
                .uuid(UUID(0, 0))
                .bool(fromGroup)
                .uuid(agent)
                .u32(0)
                .uuid(UUID(0, 0))
                .vec3(0f, 0f, 0f)
                .u8(offline)
                .u8(dialog)
                .uuid(sessionId)
                .u32(timestampSec)
                .str1(fromName)
                .str2(message)
                .bin2(binaryBucket)
                .u32(0)
                .toByteArray()
            send(Outgoing(Msg.ImprovedInstantMessage, body, true))
        }

        override fun close() {
            running = false
            val _ = runCatching { socket.close() }
        }
    }

    private class FakeCapHttp : Http {
        val eqEvents = LinkedBlockingQueue<Map<String, Any?>>()
        val chatSessionPosts = CopyOnWriteArrayList<Map<String, Any?>>()
        val postsSignal = TestSignal()
        private var eqId = 0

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
        ): HttpResponse = when {
            url.endsWith("/seed") -> HttpResponse(
                200,
                Llsd.toXml(
                    mapOf(
                        "EventQueueGet" to "http://caps.test/eq",
                        "ChatSessionRequest" to "http://caps.test/chat-session",
                    ),
                ).toByteArray(),
            )

            url.endsWith("/eq") -> {
                val batch = mutableListOf<Map<String, Any?>>()
                val first = eqEvents.poll()
                if (first != null) {
                    batch += first
                    eqEvents.drainTo(batch)
                    HttpResponse(
                        200,
                        Llsd.toXml(mapOf("id" to ++eqId, "events" to batch)).toByteArray(),
                    )
                } else {
                    delay(40)
                    HttpResponse(502, ByteArray(0))
                }
            }

            url.endsWith("/chat-session") -> {
                val parsed = Llsd.parseXml(body).asLlsdMap()
                if (parsed != null) {
                    chatSessionPosts += parsed
                    postsSignal.signal()
                }
                HttpResponse(200, Llsd.toXml(mapOf("success" to true)).toByteArray())
            }

            else -> HttpResponse(404, ByteArray(0))
        }
    }

    private fun login(sim: ConferenceTestSim, seedCap: String = "") = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 778,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = seedCap,
        firstName = "Tester",
        lastName = "Resident",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = null,
        inventorySkeleton = emptyList(),
        mfaHash = null,
        raw = emptyMap(),
    )

    @Test
    fun conferenceBucketPacksUniqueNonNullUuidsAndParsesTitle() {
        val u1 = UUID.fromString("aaaaaaaa-1111-2222-3333-444444444444")
        val u2 = UUID.fromString("bbbbbbbb-5555-6666-7777-888888888888")

        val bucket = Messages.conferenceBucket(listOf(Messages.NULL_UUID, u1, u2, u1))
        assertEquals(32, bucket.size)
        val expected = WireWriter().uuid(u1).uuid(u2).toByteArray()
        assertArrayEquals(expected, bucket)

        assertEquals(0, Messages.conferenceBucket(listOf(Messages.NULL_UUID)).size)

        assertEquals(
            "Build Team",
            Messages.parseConferenceInviteTitle("Build Team\u0000".toByteArray(Charsets.UTF_8), "Alice"),
        )
        assertEquals(
            "Alice's Conference",
            Messages.parseConferenceInviteTitle(ByteArray(0), "Alice"),
        )
    }

    @Test
    fun startConferenceSessionSendsDialog14WithPackedInviteesAndSupportsSendAndLeave() = runBlocking {
        ConferenceTestSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(FakeCapHttp(), scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(login(sim))
                val _ = session.region.awaitStateValue(what = "region") { it }

                val alice = UUID.fromString("aaaaaaaa-0000-4000-8000-000000000001")
                val bob = UUID.fromString("bbbbbbbb-0000-4000-8000-000000000002")

                // Fewer than 2 distinct non-self, non-null invitees must be rejected.
                assertNull(session.startConferenceSession(listOf(alice)))
                assertNull(session.startConferenceSession(listOf(alice, alice, sim.agent, Messages.NULL_UUID)))
                assertTrue(sim.imsReceived.isEmpty())

                val confId = session.startConferenceSession(
                    participantIds = listOf(alice, bob, alice),
                    title = "Grid Builders",
                )
                assertNotNull(confId)
                confId!!

                val startIm = sim.imsSignal.awaitValue(what = "SESSION_CONFERENCE_START") {
                    sim.imsReceived.firstOrNull {
                        it.dialog == ImDialog.SESSION_CONFERENCE_START && it.sessionId == confId
                    }
                }
                assertArrayEquals(Messages.conferenceBucket(listOf(alice, bob)), startIm.binaryBucket)
                assertTrue(confId in session.conferenceSessions.value)
                assertEquals("Grid Builders", session.conferenceSessions.value[confId]?.title)
                assertEquals(setOf(sim.agent, alice, bob), session.conferenceSessions.value[confId]?.participantIds)
                assertTrue(session.groupChat.value.isEmpty())

                session.sendConferenceChat(confId, "Hello conference")
                val sendIm = sim.imsSignal.awaitValue(what = "SESSION_SEND") {
                    sim.imsReceived.firstOrNull {
                        it.dialog == ImDialog.SESSION_SEND && it.sessionId == confId && it.message == "Hello conference"
                    }
                }
                assertEquals(confId, sendIm.sessionId)
                assertEquals(1, session.conferenceChat.value[confId]?.size)

                session.leaveConferenceSession(confId)
                val leaveIm = sim.imsSignal.awaitValue(what = "SESSION_LEAVE") {
                    sim.imsReceived.firstOrNull {
                        it.dialog == ImDialog.SESSION_LEAVE && it.sessionId == confId
                    }
                }
                assertEquals(confId, leaveIm.sessionId)
                assertFalse(confId in session.conferenceSessions.value)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun eventQueueConferenceInviteAcceptRosterUpdatesMessagesAndForceClose(): Unit = runBlocking {
        ConferenceTestSim().use { sim ->
            val http = FakeCapHttp()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(login(sim, seedCap = "http://caps.test/seed"))
                val _ = session.capabilities.awaitStateValue(what = "ChatSessionRequest cap") { it["ChatSessionRequest"] }

                val confId = UUID.fromString("cccccccc-0000-4000-8000-000000000010")
                val hostId = UUID.fromString("dddddddd-0000-4000-8000-000000000011")
                val guestId = UUID.fromString("eeeeeeee-0000-4000-8000-000000000012")

                // Non-group ChatterBoxInvitation must create a PendingOffer.ConferenceInvitation, never a group entry.
                http.eqEvents.add(
                    mapOf(
                        "message" to "ChatterBoxInvitation",
                        "body" to mapOf(
                            "session_id" to confId,
                            "from_id" to hostId,
                            "from_name" to "Host Resident",
                            "session_name" to "Design Sync",
                            "instantmessage" to mapOf(
                                "message_params" to mapOf(
                                    "from_id" to hostId,
                                    "from_name" to "Host Resident",
                                    "from_group" to false,
                                    "message" to "Join our sync!",
                                ),
                            ),
                        ),
                    ),
                )

                val invite = session.offers.awaitStateValue(what = "ConferenceInvitation") { offers ->
                    offers.filterIsInstance<PendingOffer.ConferenceInvitation>()
                        .firstOrNull { it.sessionId == confId }
                }
                assertEquals("Design Sync", invite.sessionName)
                assertEquals("Host Resident", invite.fromName)
                assertTrue(session.groups.value.isEmpty())
                assertTrue(session.groupChat.value.isEmpty())

                // Accept invitation -> posts ChatSessionRequest("accept invitation") and activates conference.
                session.acceptConferenceInvitation(invite)
                val post = http.postsSignal.awaitValue(what = "accept invitation POST") {
                    http.chatSessionPosts.firstOrNull { it["method"] == "accept invitation" }
                }
                assertEquals(confId, post["session-id"])
                assertTrue(confId in session.conferenceSessions.value)
                assertTrue(session.offers.value.none { it is PendingOffer.ConferenceInvitation && it.sessionId == confId })

                // ChatterBoxSessionAgentListUpdates adds and removes participants.
                http.eqEvents.add(
                    mapOf(
                        "message" to "ChatterBoxSessionAgentListUpdates",
                        "body" to mapOf(
                            "session_id" to confId,
                            "agent_updates" to mapOf(
                                guestId.toString() to mapOf("transition" to "ENTER"),
                            ),
                        ),
                    ),
                )
                val _ = session.conferenceSessions.awaitState(what = "guest entered conference") {
                    it[confId]?.participantIds?.contains(guestId) == true
                }

                // Incoming SESSION_SEND routes to conferenceChat + updates conference unread counts, NOT groupChat.
                sim.injectIm(
                    fromId = hostId,
                    fromName = "Host Resident",
                    dialog = ImDialog.SESSION_SEND,
                    sessionId = confId,
                    message = "Welcome everyone!",
                )
                val _ = session.conferenceChat.awaitStateValue(what = "conference message") {
                    it[confId]?.firstOrNull { m -> m.text == "Welcome everyone!" }
                }
                assertTrue(session.groupChat.value.isEmpty())
                val _ = session.chatUnreadState.awaitState(what = "conference unread count 1") {
                    it.conferenceCounts[confId] == 1
                }
                assertEquals(1, session.chatUnreadState.value.conferenceCounts[confId])
                assertEquals(1, session.chatUnreadState.value.messagesTotal)

                session.markConferenceRead(confId)
                assertEquals(0, session.chatUnreadState.value.conferenceCounts[confId] ?: 0)
                assertEquals(0, session.chatUnreadState.value.messagesTotal)

                // Participant leaves via roster update.
                http.eqEvents.add(
                    mapOf(
                        "message" to "ChatterBoxSessionAgentListUpdates",
                        "body" to mapOf(
                            "session_id" to confId,
                            "agent_updates" to mapOf(
                                guestId.toString() to mapOf("transition" to "LEAVE"),
                            ),
                        ),
                    ),
                )
                val _ = session.conferenceSessions.awaitState(what = "guest left conference") {
                    val participants = it[confId]?.participantIds ?: return@awaitState false
                    guestId !in participants
                }

                // ChatterBoxForceClose removes the active conference session.
                http.eqEvents.add(
                    mapOf(
                        "message" to "ChatterBoxForceClose",
                        "body" to mapOf(
                            "session_id" to confId,
                            "reason" to "Session ended",
                        ),
                    ),
                )
                val _ = session.conferenceSessions.awaitState(what = "conference closed") {
                    confId !in it
                }
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun udpSessionInviteDeclineAndMuteTextChatEnforcement() = runBlocking {
        ConferenceTestSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(FakeCapHttp(), scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(login(sim))
                val _ = session.region.awaitStateValue(what = "region") { it }

                val mutedResident = UUID.fromString("12121212-0000-4000-8000-000000000001")
                val friendlyResident = UUID.fromString("34343434-0000-4000-8000-000000000002")
                val mutedConfId = UUID.fromString("56565656-0000-4000-8000-000000000003")
                val openConfId = UUID.fromString("78787878-0000-4000-8000-000000000004")

                session.muteEntity(mutedResident, "Muted Resident", isObject = false)

                // Muted sender's UDP conference invite must be dropped.
                sim.injectIm(
                    fromId = mutedResident,
                    fromName = "Muted Resident",
                    dialog = ImDialog.SESSION_INVITE,
                    sessionId = mutedConfId,
                    message = "Muted invite",
                    binaryBucket = "Muted Conf\u0000".toByteArray(Charsets.UTF_8),
                )

                // Unmuted sender's UDP conference invite must appear as PendingOffer.ConferenceInvitation.
                sim.injectIm(
                    fromId = friendlyResident,
                    fromName = "Friendly Resident",
                    dialog = ImDialog.SESSION_INVITE,
                    sessionId = openConfId,
                    message = "Come chat!",
                    binaryBucket = "Builders Conf\u0000".toByteArray(Charsets.UTF_8),
                )

                val offer = session.offers.awaitStateValue(what = "open conference invite") { offers ->
                    offers.filterIsInstance<PendingOffer.ConferenceInvitation>()
                        .firstOrNull { it.sessionId == openConfId }
                }
                assertEquals("Builders Conf", offer.sessionName)
                assertTrue(
                    session.offers.value.none {
                        it is PendingOffer.ConferenceInvitation && it.sessionId == mutedConfId
                    },
                )
                assertTrue(session.groupChat.value.isEmpty())

                session.declineConferenceInvitation(offer)
                assertTrue(session.offers.value.none { it is PendingOffer.ConferenceInvitation })
                assertFalse(openConfId in session.conferenceSessions.value)

                // Muted participant messages inside an active conference must be blocked.
                val activeConfId = session.startConferenceSession(listOf(friendlyResident, mutedResident))!!
                sim.injectIm(
                    fromId = mutedResident,
                    fromName = "Muted Resident",
                    dialog = ImDialog.SESSION_SEND,
                    sessionId = activeConfId,
                    message = "Should be muted",
                )
                sim.injectIm(
                    fromId = friendlyResident,
                    fromName = "Friendly Resident",
                    dialog = ImDialog.SESSION_SEND,
                    sessionId = activeConfId,
                    message = "Visible message",
                )
                val _ = session.conferenceChat.awaitStateValue(what = "visible conference message") {
                    it[activeConfId]?.firstOrNull { m -> m.text == "Visible message" }
                }
                val messages = session.conferenceChat.value[activeConfId].orEmpty()
                assertTrue(messages.none { it.text == "Should be muted" })
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }
}
