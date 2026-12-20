package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.GroupPowers
import app.linkpoint.core.model.GroupSessionParticipant
import app.linkpoint.core.model.isLocalGroupModerator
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

/**
 * Protocol and session tests for live group chat roster tracking (`ChatterBoxSessionAgentListUpdates`),
 * moderator eligibility (`GroupPowers.SESSION_MODERATE` and live `is_moderator`), lifecycle cleanup,
 * and inline moderator mute/unmute requests (`ChatSessionRequest` `"mute update"`).
 */
class GroupChatRosterModerationTest {

    private class GroupRosterTestSim : AutoCloseable {
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 150 }
        val agent: UUID = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val requestedNameIds = CopyOnWriteArrayList<UUID>()
        val nameRequestSignal = TestSignal()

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
                                    .str1("Moderation Region")
                                    .uuid(UUID.randomUUID())
                                    .bool(false)
                                    .f32(20f)
                                    .toByteArray(),
                                true,
                            ),
                        )
                    }

                    Msg.UUIDNameRequest -> {
                        // Parse raw variable UUID blocks: 1 byte count followed by N * 16-byte UUIDs
                        if (pkt.body.isNotEmpty()) {
                            val count = pkt.body[0].toInt() and 0xFF
                            var off = 1
                            repeat(count) {
                                if (off + 16 <= pkt.body.size) {
                                    var msb = 0L
                                    var lsb = 0L
                                    for (i in 0 until 8) msb = (msb shl 8) or (pkt.body[off + i].toLong() and 0xFFL)
                                    for (i in 8 until 16) lsb = (lsb shl 8) or (pkt.body[off + i].toLong() and 0xFFL)
                                    val _ = requestedNameIds.add(UUID(msb, lsb))
                                    off += 16
                                }
                            }
                            nameRequestSignal.signal()
                        }
                    }

                    Msg.LogoutRequest -> {
                        send(
                            Outgoing(
                                Msg.LogoutReply,
                                WireWriter().uuid(agent).uuid(agent).u8(1).uuid(UUID(0, 0)).toByteArray(),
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

        fun send(msg: Outgoing) {
            val dest = client ?: return
            val encoded = PacketCodec.encode(++seq, if (msg.reliable) PacketFlags.RELIABLE else 0, msg.id, msg.body)
            val _ = runCatching { socket.send(DatagramPacket(encoded, encoded.size, dest)) }
        }

        override fun close() {
            running = false
            val _ = runCatching { socket.close() }
        }
    }

    private class FakeModerationHttp(
        private val advertiseChatSessionCap: Boolean = true,
    ) : Http {
        val eqEvents = ScriptedEventQueue()
        val chatSessionPosts = CopyOnWriteArrayList<Map<String, Any?>>()
        val postsSignal = TestSignal()

        @Volatile var muteUpdateResponse: HttpResponse =
            HttpResponse(200, Llsd.toXml(mapOf("success" to true)).toByteArray())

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
            url.endsWith("/seed") -> {
                val caps = linkedMapOf<String, Any>(
                    "EventQueueGet" to "http://caps.test/eq",
                )
                if (advertiseChatSessionCap) {
                    caps["ChatSessionRequest"] = "http://caps.test/chat-session"
                }
                HttpResponse(200, Llsd.toXml(caps).toByteArray())
            }

            url.endsWith("/eq") -> eqEvents.pollResponse()

            url.endsWith("/chat-session") -> {
                val parsed = Llsd.parseXml(body).asLlsdMap()
                if (parsed != null) {
                    val _ = chatSessionPosts.add(parsed)
                    postsSignal.signal()
                }
                if (parsed?.get("method") == "mute update") {
                    muteUpdateResponse
                } else {
                    HttpResponse(200, Llsd.toXml(mapOf("success" to true)).toByteArray())
                }
            }

            else -> HttpResponse(404, ByteArray(0))
        }
    }

    private fun login(sim: GroupRosterTestSim, seedCap: String = "http://caps.test/seed") = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 779,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = seedCap,
        firstName = "Avery",
        lastName = "Vance",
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
    fun groupPowersSessionModerateBitAndModeratorEligibilityHelper() {
        assertEquals(1L shl 37, GroupPowers.SESSION_MODERATE)
        val groupId = UUID.randomUUID()
        val selfId = UUID.randomUUID()
        val otherId = UUID.randomUUID()

        val groupWithoutPower = GroupInfo(id = groupId, name = "Builders Guild", acceptNotices = true, powers = 0L)
        val groupWithPower = GroupInfo(
            id = groupId,
            name = "Builders Guild",
            acceptNotices = true,
            powers = GroupPowers.SESSION_MODERATE,
        )

        assertFalse(
            isLocalGroupModerator(
                groupId = groupId,
                selfId = selfId,
                groups = listOf(groupWithoutPower),
                liveRoster = mapOf(
                    selfId to GroupSessionParticipant(selfId, "Avery Vance", isModerator = false),
                    otherId to GroupSessionParticipant(otherId, "Kira Solis", isModerator = true),
                ),
            ),
        )

        // Eligible via live session isModerator flag
        assertTrue(
            isLocalGroupModerator(
                groupId = groupId,
                selfId = selfId,
                groups = listOf(groupWithoutPower),
                liveRoster = mapOf(
                    selfId to GroupSessionParticipant(selfId, "Avery Vance", isModerator = true),
                ),
            ),
        )

        // Eligible via GroupPowers.SESSION_MODERATE even before live roster arrives
        assertTrue(
            isLocalGroupModerator(
                groupId = groupId,
                selfId = selfId,
                groups = listOf(groupWithPower),
                liveRoster = emptyMap(),
            ),
        )
    }

    @Test
    fun groupRosterTracksEnterLeaveModeratorMutesAndUnknownNamesWithoutTouchingConferences() = runBlocking {
        GroupRosterTestSim().use { sim ->
            val http = FakeModerationHttp()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(scope = scope, http = http)
            try {
                session.connect(login(sim))
                val groupId = UUID.randomUUID()
                val modId = UUID.randomUUID()
                val silentId = UUID.randomUUID()

                session.startGroupSession(groupId)
                val _ = http.postsSignal.awaitValue(what = "start session POST") {
                    http.chatSessionPosts.firstOrNull { it["method"] == "start session" && it["session-id"] == groupId }
                }

                // Simulator pushes initial ENTER list with moderator flag, mutes, and an unknown-name silent member
                http.eqEvents.add(
                    mapOf(
                        "message" to "ChatterBoxSessionAgentListUpdates",
                        "body" to mapOf(
                            "session_id" to groupId,
                            "agent_updates" to mapOf(
                                sim.agent.toString() to mapOf(
                                    "transition" to "ENTER",
                                    "info" to mapOf(
                                        "is_moderator" to true,
                                        "mutes" to mapOf("text" to false, "voice" to false),
                                    ),
                                ),
                                modId.toString() to mapOf(
                                    "transition" to "ENTER",
                                    "name" to "Kira Solis",
                                    "info" to mapOf(
                                        "is_moderator" to true,
                                        "mutes" to mapOf("text" to false, "voice" to true),
                                    ),
                                ),
                                silentId.toString() to mapOf(
                                    "transition" to "ENTER",
                                    "info" to mapOf(
                                        "is_moderator" to false,
                                        "mutes" to mapOf("text" to true, "voice" to false),
                                    ),
                                ),
                            ),
                        ),
                    ),
                )

                val roster = session.groupSessionRosters.awaitStateValue(what = "group roster populated") {
                    it[groupId]?.takeIf { members -> members.size == 3 }
                }
                assertTrue("Conference sessions must remain unaffected", session.conferenceSessions.value.isEmpty())
                assertTrue("Local user should be recognized as moderator", session.isLocalGroupModerator(groupId))

                val kira = roster[modId]
                assertNotNull(kira)
                assertEquals("Kira Solis", kira?.name)
                assertTrue(kira?.isModerator == true)
                assertFalse(kira?.isTextMuted == true)
                assertTrue(kira?.isVoiceMuted == true)

                val silent = roster[silentId]
                assertNotNull(silent)
                assertEquals("—", silent?.name)
                assertFalse(silent?.isModerator == true)
                assertTrue(silent?.isTextMuted == true)
                assertFalse(silent?.isVoiceMuted == true)

                // Unknown participant triggers requestNames
                val _ = sim.nameRequestSignal.awaitValue(what = "UUIDNameRequest for silent member") {
                    silentId.takeIf { it in sim.requestedNameIds }
                }

                // Partial mute update without transition preserves existing moderator flag & name
                http.eqEvents.add(
                    mapOf(
                        "message" to "ChatterBoxSessionAgentListUpdates",
                        "body" to mapOf(
                            "session_id" to groupId,
                            "agent_updates" to mapOf(
                                modId.toString() to mapOf(
                                    "info" to mapOf(
                                        "mutes" to mapOf("text" to true, "voice" to false),
                                    ),
                                ),
                            ),
                        ),
                    ),
                )
                val updatedKira = session.groupSessionRosters.awaitStateValue(what = "Kira mute flags updated") {
                    it[groupId]?.get(modId)?.takeIf { p -> p.isTextMuted && !p.isVoiceMuted }
                }
                assertEquals("Kira Solis", updatedKira.name)
                assertTrue(updatedKira.isModerator)

                // LEAVE removes the participant
                http.eqEvents.add(
                    mapOf(
                        "message" to "ChatterBoxSessionAgentListUpdates",
                        "body" to mapOf(
                            "session_id" to groupId,
                            "agent_updates" to mapOf(
                                silentId.toString() to mapOf("transition" to "LEAVE"),
                            ),
                        ),
                    ),
                )
                val _ = session.groupSessionRosters.awaitState(what = "silent member left") {
                    val members = it[groupId] ?: return@awaitState false
                    silentId !in members && members.size == 2
                }
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun groupRosterClearsOnLeaveForceCloseEvictionAndLogout() = runBlocking {
        GroupRosterTestSim().use { sim ->
            val http = FakeModerationHttp()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(scope = scope, http = http)
            try {
                session.connect(login(sim))
                val leaveGroup = UUID.randomUUID()
                val forceCloseGroup = UUID.randomUUID()
                val memberId = UUID.randomUUID()

                session.startGroupSession(leaveGroup)
                session.startGroupSession(forceCloseGroup)

                http.eqEvents.add(
                    mapOf(
                        "message" to "ChatterBoxSessionAgentListUpdates",
                        "body" to mapOf(
                            "session_id" to leaveGroup,
                            "agent_updates" to mapOf(memberId.toString() to mapOf("transition" to "ENTER", "name" to "Devon Park")),
                        ),
                    ),
                )
                http.eqEvents.add(
                    mapOf(
                        "message" to "ChatterBoxSessionAgentListUpdates",
                        "body" to mapOf(
                            "session_id" to forceCloseGroup,
                            "agent_updates" to mapOf(memberId.toString() to mapOf("transition" to "ENTER", "name" to "Devon Park")),
                        ),
                    ),
                )
                val _ = session.groupSessionRosters.awaitState(what = "both group rosters populated") {
                    leaveGroup in it && forceCloseGroup in it
                }

                // 1. leaveGroupSession clears roster
                session.leaveGroupSession(leaveGroup)
                assertNull(session.groupSessionRosters.value[leaveGroup])

                // 2. ChatterBoxForceClose clears roster
                http.eqEvents.add(
                    mapOf(
                        "message" to "ChatterBoxForceClose",
                        "body" to mapOf("session_id" to forceCloseGroup, "reason" to "Closed by simulator"),
                    ),
                )
                val _ = session.groupSessionRosters.awaitState(what = "force-closed group cleared") {
                    forceCloseGroup !in it
                }

                // 3. MAX_ACTIVE_GROUP_SESSIONS eviction clears oldest group's roster
                val oldestGroup = UUID.randomUUID()
                session.startGroupSession(oldestGroup)
                http.eqEvents.add(
                    mapOf(
                        "message" to "ChatterBoxSessionAgentListUpdates",
                        "body" to mapOf(
                            "session_id" to oldestGroup,
                            "agent_updates" to mapOf(memberId.toString() to mapOf("transition" to "ENTER", "name" to "Oldest Member")),
                        ),
                    ),
                )
                val _ = session.groupSessionRosters.awaitState(what = "oldest group roster populated") {
                    oldestGroup in it
                }
                repeat(MAX_ACTIVE_GROUP_SESSIONS) {
                    session.startGroupSession(UUID.randomUUID())
                }
                assertNull("Evicted group roster must be cleared", session.groupSessionRosters.value[oldestGroup])

                // 4. Logout clears all remaining group rosters
                val latestGroup = session.activeGroupSessions.value.first()
                http.eqEvents.add(
                    mapOf(
                        "message" to "ChatterBoxSessionAgentListUpdates",
                        "body" to mapOf(
                            "session_id" to latestGroup,
                            "agent_updates" to mapOf(memberId.toString() to mapOf("transition" to "ENTER", "name" to "Stay Member")),
                        ),
                    ),
                )
                val _ = session.groupSessionRosters.awaitState(what = "latest group roster populated") {
                    latestGroup in it
                }
                session.logout()
                assertTrue("Logout must clear all group rosters", session.groupSessionRosters.value.isEmpty())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun setGroupParticipantMutePostsLlsdMuteUpdateAndHandlesRejectionsAndSelfMute() = runBlocking {
        GroupRosterTestSim().use { sim ->
            val http = FakeModerationHttp()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(scope = scope, http = http)
            try {
                session.connect(login(sim))
                val groupId = UUID.randomUUID()
                val targetId = UUID.randomUUID()
                session.startGroupSession(groupId)
                val _ = http.postsSignal.awaitValue(what = "start session POST") {
                    http.chatSessionPosts.firstOrNull { it["method"] == "start session" && it["session-id"] == groupId }
                }

                // Self-mute is always rejected locally without sending a network request
                val selfResult = session.setGroupParticipantMute(
                    groupId = groupId,
                    targetAgentId = sim.agent,
                    muteText = true,
                    muteVoice = false,
                )
                assertFalse(selfResult.ok)
                assertNotNull(selfResult.errorMessage)
                assertTrue(http.chatSessionPosts.none { it["method"] == "mute update" })

                // Valid mute update posts LLSD map params with agent_id and mute_info
                val muteResult = session.setGroupParticipantMute(
                    groupId = groupId,
                    targetAgentId = targetId,
                    muteText = true,
                    muteVoice = false,
                )
                assertTrue(muteResult.ok)
                val post = http.chatSessionPosts.lastOrNull { it["method"] == "mute update" }
                assertNotNull("Expected mute update POST", post)
                assertEquals(groupId, post?.get("session-id"))
                val params = post?.get("params").asLlsdMap()
                assertNotNull("params must be an LLSD map", params)
                assertEquals(targetId, params?.get("agent_id"))
                val muteInfo = params?.get("mute_info").asLlsdMap()
                assertEquals(true, muteInfo?.get("text"))
                assertEquals(false, muteInfo?.get("voice"))

                // Local roster reflects confirmed mute state
                val participant = session.groupSessionRosters.value[groupId]?.get(targetId)
                assertNotNull(participant)
                assertTrue(participant?.isTextMuted == true)
                assertFalse(participant?.isVoiceMuted == true)

                // Simulator rejection returns failure and preserves prior state
                http.muteUpdateResponse = HttpResponse(403, ByteArray(0))
                val rejected = session.setGroupParticipantMute(
                    groupId = groupId,
                    targetAgentId = targetId,
                    muteText = false,
                    muteVoice = true,
                )
                assertFalse(rejected.ok)
                assertNotNull(rejected.errorMessage)
                val unchanged = session.groupSessionRosters.value[groupId]?.get(targetId)
                assertTrue(unchanged?.isTextMuted == true)
                assertFalse(unchanged?.isVoiceMuted == true)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun setGroupParticipantMuteFailsCleanlyWhenChatSessionRequestCapabilityIsUnavailable() = runBlocking {
        GroupRosterTestSim().use { sim ->
            val http = FakeModerationHttp(advertiseChatSessionCap = false)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(scope = scope, http = http)
            try {
                session.connect(login(sim))
                val result = session.setGroupParticipantMute(
                    groupId = UUID.randomUUID(),
                    targetAgentId = UUID.randomUUID(),
                    muteText = true,
                    muteVoice = false,
                )
                assertFalse(result.ok)
                assertNotNull(result.errorMessage)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun liveGroupRosterIgnoresInactiveGroupsEnforcesCapsAndBoundsNameLookups() = runBlocking {
        GroupRosterTestSim().use { sim ->
            val http = FakeModerationHttp()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(
                http = http,
                scope = scope,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                deviceTier = DeviceTier.CONSTRAINED,
            )
            try {
                session.connect(login(sim))
                val constrained = DeviceTierDefaults.CONSTRAINED

                // 1. Group present in _groups (via AgentGroupDataUpdate) but NOT started as an active session is ignored.
                val inactiveGroupId = UUID.randomUUID()
                val inactiveMemberId = UUID.randomUUID()
                sim.send(
                    Outgoing(
                        Msg.AgentGroupDataUpdate,
                        WireWriter()
                            .uuid(sim.agent)
                            .u8(1)
                            .uuid(inactiveGroupId)
                            .s32(0)
                            .uuid(Messages.NULL_UUID)
                            .u64(0L)
                            .bool(true)
                            .str1("Inactive Group")
                            .toByteArray(),
                        true,
                    ),
                )
                val _ = session.groups.awaitState(what = "inactive group loaded in _groups") { groups ->
                    groups.any { it.id == inactiveGroupId }
                }
                http.eqEvents.add(
                    mapOf(
                        "message" to "ChatterBoxSessionAgentListUpdates",
                        "body" to mapOf(
                            "session_id" to inactiveGroupId,
                            "agent_updates" to mapOf(
                                inactiveMemberId.toString() to mapOf("transition" to "ENTER", "name" to "Ignored Member"),
                            ),
                        ),
                    ),
                )

                // 2. Start more active group sessions than CONSTRAINED groupSessionRosterGroupsCap (4) and verify LRU eviction.
                val startedGroups = List(constrained.groupSessionRosterGroupsCap + 2) { UUID.randomUUID() }
                for ((idx, gid) in startedGroups.withIndex()) {
                    session.startGroupSession(gid)
                    val memberId = UUID(0x7000L, idx.toLong() + 1L)
                    http.eqEvents.add(
                        mapOf(
                            "message" to "ChatterBoxSessionAgentListUpdates",
                            "body" to mapOf(
                                "session_id" to gid,
                                "agent_updates" to mapOf(
                                    memberId.toString() to mapOf("transition" to "ENTER", "name" to "Member $idx"),
                                ),
                            ),
                        ),
                    )
                }
                val lastGroup = startedGroups.last()
                val _ = session.groupSessionRosters.awaitState(what = "last started group roster populated") {
                    lastGroup in it
                }
                assertNull(
                    "Inactive group in _groups without an active session must not populate _groupSessionRosters",
                    session.groupSessionRosters.value[inactiveGroupId],
                )
                assertEquals(
                    "Live group rosters must be bounded by CONSTRAINED groupSessionRosterGroupsCap",
                    constrained.groupSessionRosterGroupsCap,
                    session.groupSessionRosters.value.size,
                )
                assertNull("Oldest group roster should be evicted by LRU", session.groupSessionRosters.value[startedGroups.first()])

                // 3. Push more participants than CONSTRAINED groupSessionRosterMaxParticipantsPerGroup (250) with unknown names.
                val baselineRequestedNames = sim.requestedNameIds.size
                val overflowCount = constrained.groupSessionRosterMaxParticipantsPerGroup + 40
                val bulkUpdates = LinkedHashMap<String, Any>(overflowCount + 1)
                bulkUpdates[sim.agent.toString()] = mapOf(
                    "transition" to "ENTER",
                    "name" to "Avery Vance",
                    "info" to mapOf("is_moderator" to true),
                )
                for (i in 1..overflowCount) {
                    val aid = UUID(0x8800L, i.toLong())
                    bulkUpdates[aid.toString()] = mapOf("transition" to "ENTER")
                }
                http.eqEvents.add(
                    mapOf(
                        "message" to "ChatterBoxSessionAgentListUpdates",
                        "body" to mapOf(
                            "session_id" to lastGroup,
                            "agent_updates" to bulkUpdates,
                        ),
                    ),
                )

                val cappedRoster = session.groupSessionRosters.awaitStateValue(what = "bulk roster capped") { rosters ->
                    rosters[lastGroup]?.takeIf { it.size == constrained.groupSessionRosterMaxParticipantsPerGroup }
                }
                assertEquals(constrained.groupSessionRosterMaxParticipantsPerGroup, cappedRoster.size)
                assertTrue("Self participant should be preserved during participant cap trim", sim.agent in cappedRoster)

                val requestedInBatch = sim.nameRequestSignal.awaitValue(what = "capped UUIDNameRequest batch") {
                    val delta = sim.requestedNameIds.size - baselineRequestedNames
                    if (delta > 0) delta else null
                }
                assertTrue(
                    "Unknown name lookups ($requestedInBatch) must not exceed groupRosterInitialNameLookupCap (${constrained.groupRosterInitialNameLookupCap})",
                    requestedInBatch <= constrained.groupRosterInitialNameLookupCap,
                )
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }
}
