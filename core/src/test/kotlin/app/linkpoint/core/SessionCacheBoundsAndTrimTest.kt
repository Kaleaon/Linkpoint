package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.GroupMember
import app.linkpoint.core.model.GroupPowers
import app.linkpoint.core.model.GroupRoleData
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.Received
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketAddress
import java.util.UUID

/**
 * Behavioral tests verifying tier-scaled LRU bounds, [ViewerSession.trimNavigationCaches],
 * and [ViewerSession.applyDeviceTier] across live group chat rosters, group land/accounting,
 * static group rosters/admin, and all six auxiliary session maps.
 */
class SessionCacheBoundsAndTrimTest {

    private class MinimalSessionSim : AutoCloseable {
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 150 }
        val agent: UUID = UUID.fromString("11111111-2222-3333-4444-555555555555")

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
                                    .u8(11)
                                    .str1("Cache Region")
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

    private class FakeSessionHttp(
        private val allowedExperiences: List<UUID> = emptyList(),
    ) : Http {
        val eqEvents = ScriptedEventQueue()

        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = when {
            url.endsWith("/agent-experiences") -> {
                val payload = mapOf("allowed" to allowedExperiences, "blocked" to emptyList<UUID>())
                HttpResponse(200, Llsd.toXml(payload).toByteArray())
            }

            url.contains("/experience-info") -> {
                val requested = url.substringAfter("?", "")
                    .split("&")
                    .mapNotNull { param ->
                        if (param.startsWith("experience_id=")) {
                            runCatching { UUID.fromString(param.removePrefix("experience_id=")) }.getOrNull()
                        } else {
                            null
                        }
                    }
                val summaries = requested.map { id ->
                    mapOf(
                        "public_id" to id,
                        "name" to "Exp $id",
                        "description" to "Test experience",
                    )
                }
                HttpResponse(200, Llsd.toXml(mapOf("experience_keys" to summaries)).toByteArray())
            }

            else -> HttpResponse(404, ByteArray(0))
        }

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = when {
            url.endsWith("/seed") -> {
                val caps = mapOf(
                    "EventQueueGet" to "http://caps.test/eq",
                    "ChatSessionRequest" to "http://caps.test/chat-session",
                    "AgentExperiences" to "http://caps.test/agent-experiences",
                    "UpdateAgentExperiences" to "http://caps.test/update-agent-experiences",
                    "GetExperienceInfo" to "http://caps.test/experience-info",
                )
                HttpResponse(200, Llsd.toXml(caps).toByteArray())
            }

            url.endsWith("/eq") -> eqEvents.pollResponse()

            url.endsWith("/chat-session") -> HttpResponse(200, Llsd.toXml(mapOf("success" to true)).toByteArray())

            else -> HttpResponse(404, ByteArray(0))
        }
    }

    private fun login(sim: MinimalSessionSim) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 881,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "http://caps.test/seed",
        firstName = "Cache",
        lastName = "Tester",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = null,
        inventorySkeleton = emptyList(),
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun rx(msgId: Int, body: ByteArray): Received = Received(msgId, body)

    private fun encodeAvatarGroupsReply(agentId: UUID, avatarId: UUID, groupId: UUID, name: String): Received = rx(
        Msg.AvatarGroupsReply,
        WireWriter()
            .uuid(agentId)
            .uuid(avatarId)
            .u8(1)
            .u64(0L)
            .bool(true)
            .str1("Member")
            .uuid(groupId)
            .str1(name)
            .uuid(Messages.NULL_UUID)
            .toByteArray(),
    )

    private fun encodeGroupProfileReply(agentId: UUID, groupId: UUID, name: String): Received = rx(
        Msg.GroupProfileReply,
        WireWriter()
            .uuid(agentId)
            .uuid(groupId)
            .str1(name)
            .str2("Charter for $name")
            .bool(true)
            .str1("Member")
            .u64(GroupPowers.GP_ACCOUNTING_ACCOUNTABLE)
            .uuid(Messages.NULL_UUID)
            .uuid(agentId)
            .s32(10)
            .bool(false)
            .s32(100)
            .s32(10)
            .s32(2)
            .bool(true)
            .bool(false)
            .uuid(Messages.NULL_UUID)
            .toByteArray(),
    )

    private fun encodeGroupTitlesReply(agentId: UUID, groupId: UUID, title: String): Received = rx(
        Msg.GroupTitlesReply,
        WireWriter()
            .uuid(agentId)
            .uuid(groupId)
            .uuid(UUID.randomUUID())
            .u8(1)
            .str1(title)
            .uuid(UUID.randomUUID())
            .bool(true)
            .toByteArray(),
    )

    private fun encodeGroupNoticesListReply(agentId: UUID, groupId: UUID, subject: String): Received = rx(
        Msg.GroupNoticesListReply,
        WireWriter()
            .uuid(agentId)
            .uuid(groupId)
            .u8(1)
            .uuid(UUID.randomUUID())
            .u32(1_700_000_000L)
            .str2("Sender")
            .str2(subject)
            .bool(false)
            .u8(0)
            .toByteArray(),
    )

    private fun encodeScriptRunningReply(objectId: UUID, itemId: UUID, running: Boolean = true): Received = rx(
        Msg.ScriptRunningReply,
        WireWriter()
            .uuid(objectId)
            .uuid(itemId)
            .bool(running)
            .bool(true)
            .toByteArray(),
    )

    private fun encodeGroupRoleMembersReply(agentId: UUID, groupId: UUID, roleId: UUID, memberId: UUID): Received = rx(
        Msg.GroupRoleMembersReply,
        WireWriter()
            .uuid(agentId)
            .uuid(groupId)
            .uuid(UUID.randomUUID())
            .u32(1L)
            .u8(1)
            .uuid(roleId)
            .uuid(memberId)
            .toByteArray(),
    )

    private fun encodePlacesReply(agentId: UUID, groupId: UUID, transactionId: UUID): Received = rx(
        Msg.PlacesReply,
        WireWriter()
            .uuid(agentId)
            .uuid(groupId)
            .uuid(transactionId)
            .u8(1)
            .uuid(groupId)
            .str1("Parcel $groupId")
            .str1("Desc")
            .s32(512)
            .s32(512)
            .u8(0)
            .f32(0f)
            .f32(0f)
            .f32(0f)
            .str1("Cache Region")
            .uuid(Messages.NULL_UUID)
            .f32(0f)
            .s32(0)
            .toByteArray(),
    )

    private fun encodeGroupAccountSummaryReply(agentId: UUID, groupId: UUID, requestId: UUID): Received = rx(
        Msg.GroupAccountSummaryReply,
        WireWriter()
            .uuid(agentId)
            .uuid(groupId)
            .uuid(requestId)
            .s32(7)
            .s32(0)
            .str1("2026-12-08")
            .s32(500) // balance
            .s32(100) // totalCredits
            .s32(50) // totalDebits
            .s32(0) // objectTaxCurrent
            .s32(0) // lightTaxCurrent
            .s32(0) // landTaxCurrent
            .s32(0) // groupTaxCurrent
            .s32(0) // parcelDirFeeCurrent
            .s32(0) // objectTaxEstimate
            .s32(0) // lightTaxEstimate
            .s32(0) // landTaxEstimate
            .s32(0) // groupTaxEstimate
            .s32(0) // parcelDirFeeEstimate
            .s32(1) // nonExemptMembers
            .str1("2026-12-01") // lastTaxDate
            .str1("2026-12-15") // taxDate
            .toByteArray(),
    )

    @Test
    fun trimNavigationCachesEvictsLiveRostersLandAccountingAndSixAuxiliaryMapsAcrossAllTiers() = runBlocking {
        val experienceIds = List(40) { UUID(0xE000L, it.toLong() + 1L) }
        MinimalSessionSim().use { sim ->
            val http = FakeSessionHttp(allowedExperiences = experienceIds)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(
                http = http,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                deviceTier = DeviceTier.STANDARD,
            )
            try {
                session.connect(login(sim))
                val standard = DeviceTierDefaults.STANDARD

                // Populate active group session + active group id + idle groups across all caches.
                val activeSessionGroup = UUID(0xA000L, 1L)
                val idleSessionGroups = List(standard.groupSessionRosterGroupsCap - 1) { UUID(0xA000L, it.toLong() + 2L) }
                for (gid in listOf(activeSessionGroup) + idleSessionGroups) {
                    session.startGroupSession(gid)
                    http.eqEvents.add(
                        mapOf(
                            "message" to "ChatterBoxSessionAgentListUpdates",
                            "body" to mapOf(
                                "session_id" to gid,
                                "agent_updates" to mapOf(
                                    UUID(0xB000L, gid.leastSignificantBits).toString() to mapOf(
                                        "transition" to "ENTER",
                                        "name" to "Participant",
                                    ),
                                ),
                            ),
                        ),
                    )
                }
                val _ = session.groupSessionRosters.awaitState(what = "all live group rosters populated") {
                    it.size == standard.groupSessionRosterGroupsCap
                }
                // Remove idleSessionGroups from activeGroupSessions via leaveGroupSession would clear their rosters;
                // instead verify activeSessionGroup protection under MODERATE & NORMAL and full clear under AGGRESSIVE.
                // Seed group profiles, titles, notices, land/accounting (activeSessionGroup + idle groups).
                val allGroups = List(standard.groupProfilesCacheCap) { i ->
                    if (i == 0) activeSessionGroup else UUID(0xC000L, i.toLong())
                }
                for ((idx, gid) in allGroups.withIndex()) {
                    session.dispatchMessageForTest(encodeGroupProfileReply(sim.agent, gid, "Group $idx"))
                    session.dispatchMessageForTest(encodeGroupTitlesReply(sim.agent, gid, "Title $idx"))
                    if (idx < standard.groupNoticeSummariesCacheCap) {
                        session.dispatchMessageForTest(encodeGroupNoticesListReply(sim.agent, gid, "Notice $idx"))
                    }
                }
                for (gid in allGroups.take(standard.groupLandAccountingCacheGroupsCap)) {
                    val tx = session.requestGroupParcels(gid)
                    session.dispatchMessageForTest(encodePlacesReply(sim.agent, gid, tx))
                    val req = session.requestGroupAccountSummary(gid)!!
                    session.dispatchMessageForTest(encodeGroupAccountSummaryReply(sim.agent, gid, req))
                }
                for (i in 1..standard.avatarGroupsCacheCap) {
                    session.dispatchMessageForTest(
                        encodeAvatarGroupsReply(sim.agent, UUID(0xD000L, i.toLong()), activeSessionGroup, "Group 0"),
                    )
                }
                for (i in 1..standard.scriptRunningStatesCacheCap) {
                    session.dispatchMessageForTest(
                        encodeScriptRunningReply(UUID(0xF000L, i.toLong()), UUID(0xF100L, i.toLong())),
                    )
                }
                val _ = session.capabilities.awaitState(what = "experience capabilities loaded") {
                    "AgentExperiences" in it && "GetExperienceInfo" in it
                }
                val _ = session.refreshAgentExperiences()

                assertEquals(standard.groupSessionRosterGroupsCap, session.groupSessionRosters.value.size)
                assertEquals(standard.groupLandAccountingCacheGroupsCap, session.groupParcels.value.size)
                assertEquals(standard.groupLandAccountingCacheGroupsCap, session.groupAccounting.value.size)
                assertEquals(standard.avatarGroupsCacheCap, session.avatarGroups.value.size)
                assertEquals(experienceIds.size, session.agentExperiences.value.summaries.size)
                assertEquals(standard.groupProfilesCacheCap, session.groupProfiles.value.size)
                assertEquals(standard.groupTitlesCacheCap, session.groupTitles.value.size)
                assertEquals(standard.groupNoticeSummariesCacheCap, session.groupNoticeSummaries.value.size)
                assertEquals(standard.scriptRunningStatesCacheCap, session.scriptRunningStates.value.size)

                // 1. MODERATE halves capacities while keeping protected activeSessionGroup.
                session.trimNavigationCaches(MemoryTrimTier.MODERATE)
                assertTrue(activeSessionGroup in session.groupSessionRosters.value)
                assertTrue(activeSessionGroup in session.groupParcels.value)
                assertTrue(activeSessionGroup in session.groupAccounting.value)
                assertTrue(activeSessionGroup in session.groupProfiles.value)
                assertTrue(activeSessionGroup in session.groupTitles.value)
                assertTrue(activeSessionGroup in session.groupNoticeSummaries.value)
                assertEquals(standard.avatarGroupsCacheCap / 2, session.avatarGroups.value.size)
                assertEquals(standard.experienceSummaryCacheCap / 2, session.agentExperiences.value.summaries.size)
                assertEquals(standard.groupProfilesCacheCap / 2, session.groupProfiles.value.size)
                assertEquals(standard.groupTitlesCacheCap / 2, session.groupTitles.value.size)
                assertEquals(standard.groupNoticeSummariesCacheCap / 2, session.groupNoticeSummaries.value.size)
                assertEquals(standard.scriptRunningStatesCacheCap / 2, session.scriptRunningStates.value.size)

                // 2. NORMAL evicts unprotected idle entries while preserving activeSessionGroup.
                session.trimNavigationCaches(MemoryTrimTier.NORMAL)
                assertTrue(activeSessionGroup in session.groupSessionRosters.value)
                assertEquals(setOf(activeSessionGroup), session.groupParcels.value.keys)
                assertEquals(setOf(activeSessionGroup), session.groupAccounting.value.keys)
                assertEquals(setOf(activeSessionGroup), session.groupProfiles.value.keys)
                assertEquals(setOf(activeSessionGroup), session.groupTitles.value.keys)
                assertEquals(setOf(activeSessionGroup), session.groupNoticeSummaries.value.keys)
                assertTrue(session.avatarGroups.value.isEmpty())
                assertTrue(session.agentExperiences.value.summaries.isEmpty())
                assertTrue(session.scriptRunningStates.value.isEmpty())

                // 3. AGGRESSIVE clears all non-in-flight entries including activeSessionGroup.
                session.trimNavigationCaches(MemoryTrimTier.AGGRESSIVE)
                assertTrue(session.groupSessionRosters.value.isEmpty())
                assertTrue(session.groupParcels.value.isEmpty())
                assertTrue(session.groupAccounting.value.isEmpty())
                assertTrue(session.groupProfiles.value.isEmpty())
                assertTrue(session.groupTitles.value.isEmpty())
                assertTrue(session.groupNoticeSummaries.value.isEmpty())
                assertTrue(session.avatarGroups.value.isEmpty())
                assertTrue(session.agentExperiences.value.summaries.isEmpty())
                assertTrue(session.scriptRunningStates.value.isEmpty())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun applyDeviceTierShrinksAllSessionCachesAndPropagatesLimitsToGroupControllers() = runBlocking {
        val standard = DeviceTierDefaults.STANDARD
        val constrained = DeviceTierDefaults.CONSTRAINED
        val experienceIds = List(standard.experienceSummaryCacheCap) { UUID(0xE200L, it.toLong() + 1L) }

        MinimalSessionSim().use { sim ->
            val http = FakeSessionHttp(allowedExperiences = experienceIds)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(
                http = http,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                deviceTier = DeviceTier.STANDARD,
            )
            try {
                session.connect(login(sim))

                // Populate live group rosters up to STANDARD group cap (8) and > CONSTRAINED participant cap (250).
                val liveGroups = List(standard.groupSessionRosterGroupsCap) { UUID(0x1100L, it.toLong() + 1L) }
                for (gid in liveGroups) {
                    session.startGroupSession(gid)
                    http.eqEvents.add(
                        mapOf(
                            "message" to "ChatterBoxSessionAgentListUpdates",
                            "body" to mapOf(
                                "session_id" to gid,
                                "agent_updates" to mapOf(
                                    UUID(0x1200L, gid.leastSignificantBits).toString() to mapOf(
                                        "transition" to "ENTER",
                                        "name" to "Member",
                                    ),
                                ),
                            ),
                        ),
                    )
                }
                val bigLiveGroup = liveGroups.last()
                val manyParticipants = LinkedHashMap<String, Any>(constrained.groupSessionRosterMaxParticipantsPerGroup + 25)
                for (i in 1..(constrained.groupSessionRosterMaxParticipantsPerGroup + 25)) {
                    manyParticipants[UUID(0x1300L, i.toLong()).toString()] = mapOf(
                        "transition" to "ENTER",
                        "name" to "Resident $i",
                    )
                }
                http.eqEvents.add(
                    mapOf(
                        "message" to "ChatterBoxSessionAgentListUpdates",
                        "body" to mapOf(
                            "session_id" to bigLiveGroup,
                            "agent_updates" to manyParticipants,
                        ),
                    ),
                )
                val _ = session.groupSessionRosters.awaitState(what = "big live roster populated under STANDARD") {
                    it.size == standard.groupSessionRosterGroupsCap &&
                        (it[bigLiveGroup]?.size ?: 0) > constrained.groupSessionRosterMaxParticipantsPerGroup
                }

                // Populate groupProfiles, groupTitles, groupNoticeSummaries, land/accounting, static rosters, and groupAdmin.
                val groups = List(standard.groupProfilesCacheCap) { UUID(0x2100L, it.toLong() + 1L) }
                for ((idx, gid) in groups.withIndex()) {
                    session.dispatchMessageForTest(encodeGroupProfileReply(sim.agent, gid, "G$idx"))
                    session.dispatchMessageForTest(encodeGroupTitlesReply(sim.agent, gid, "T$idx"))
                    if (idx < standard.groupNoticeSummariesCacheCap) {
                        session.dispatchMessageForTest(encodeGroupNoticesListReply(sim.agent, gid, "N$idx"))
                    }
                    if (idx < standard.groupLandAccountingCacheGroupsCap) {
                        val tx = session.requestGroupParcels(gid)
                        session.dispatchMessageForTest(encodePlacesReply(sim.agent, gid, tx))
                        val req = session.requestGroupAccountSummary(gid)!!
                        session.dispatchMessageForTest(encodeGroupAccountSummaryReply(sim.agent, gid, req))
                    }
                    if (idx < standard.groupRosterCacheGroupsCap) {
                        session.handleGroupMembersReply(
                            Incoming.GroupMembersReply(
                                groupId = gid,
                                requestId = UUID.randomUUID(),
                                totalMemberCount = 1,
                                members = listOf(GroupMember(UUID(0x3100L, idx.toLong()), 0, "Online", 0L, "Member", false)),
                            ),
                        )
                        session.handleGroupRoleDataReply(
                            Incoming.GroupRoleDataReply(
                                groupId = gid,
                                requestId = UUID.randomUUID(),
                                totalRoleCount = 1,
                                roles = listOf(GroupRoleData(UUID(0x3200L, idx.toLong()), "Role", "Role", "", 0L, 1)),
                            ),
                        )
                        session.dispatchMessageForTest(
                            encodeGroupRoleMembersReply(sim.agent, gid, UUID(0x3200L, idx.toLong()), UUID(0x3100L, idx.toLong())),
                        )
                    }
                }
                for (i in 1..standard.avatarGroupsCacheCap) {
                    session.dispatchMessageForTest(
                        encodeAvatarGroupsReply(sim.agent, UUID(0x4100L, i.toLong()), groups.first(), "G0"),
                    )
                }
                for (i in 1..standard.scriptRunningStatesCacheCap) {
                    session.dispatchMessageForTest(
                        encodeScriptRunningReply(UUID(0x5100L, i.toLong()), UUID(0x5200L, i.toLong())),
                    )
                }
                val _ = session.capabilities.awaitState(what = "experience capabilities loaded") {
                    "AgentExperiences" in it && "GetExperienceInfo" in it
                }
                val _ = session.refreshAgentExperiences()

                // Downgrade to CONSTRAINED in place.
                session.applyDeviceTier(DeviceTier.CONSTRAINED)

                assertEquals(constrained.groupSessionRosterGroupsCap, session.currentGroupSessionRosterGroupsCap)
                assertEquals(
                    constrained.groupSessionRosterMaxParticipantsPerGroup,
                    session.currentGroupSessionRosterMaxParticipantsPerGroup,
                )
                assertEquals(constrained.groupLandAccountingCacheGroupsCap, session.currentGroupLandAccountingCacheCap)
                assertEquals(constrained.groupRosterCacheGroupsCap, session.currentGroupRosterCacheCap)
                assertEquals(constrained.groupRosterCacheGroupsCap, session.currentGroupRolesCacheCap)
                assertEquals(constrained.groupRosterCacheGroupsCap, session.currentGroupAdminCacheCap)
                assertEquals(constrained.avatarGroupsCacheCap, session.currentAvatarGroupsCacheCap)
                assertEquals(constrained.experienceSummaryCacheCap, session.currentExperienceSummaryCacheCap)
                assertEquals(constrained.groupProfilesCacheCap, session.currentGroupProfilesCacheCap)
                assertEquals(constrained.groupTitlesCacheCap, session.currentGroupTitlesCacheCap)
                assertEquals(constrained.groupNoticeSummariesCacheCap, session.currentGroupNoticeSummariesCacheCap)
                assertEquals(constrained.scriptRunningStatesCacheCap, session.currentScriptRunningStatesCacheCap)

                // Verify live snapshots were shrunk in place to CONSTRAINED caps.
                assertEquals(constrained.groupSessionRosterGroupsCap, session.groupSessionRosters.value.size)
                assertFalse("Oldest live group roster must be evicted", liveGroups.first() in session.groupSessionRosters.value)
                assertEquals(
                    constrained.groupSessionRosterMaxParticipantsPerGroup,
                    session.groupSessionRosters.value[bigLiveGroup]?.size,
                )
                assertEquals(constrained.groupLandAccountingCacheGroupsCap, session.groupParcels.value.size)
                assertEquals(constrained.groupLandAccountingCacheGroupsCap, session.groupAccounting.value.size)
                assertEquals(constrained.groupRosterCacheGroupsCap, session.groupMembers.value.size)
                assertEquals(constrained.groupRosterCacheGroupsCap, session.groupRoles.value.size)
                assertEquals(constrained.groupRosterCacheGroupsCap, session.groupRoleMembers.value.size)
                assertEquals(constrained.avatarGroupsCacheCap, session.avatarGroups.value.size)
                assertEquals(constrained.experienceSummaryCacheCap, session.agentExperiences.value.summaries.size)
                assertEquals(constrained.groupProfilesCacheCap, session.groupProfiles.value.size)
                assertEquals(constrained.groupTitlesCacheCap, session.groupTitles.value.size)
                assertEquals(constrained.groupNoticeSummariesCacheCap, session.groupNoticeSummaries.value.size)
                assertEquals(constrained.scriptRunningStatesCacheCap, session.scriptRunningStates.value.size)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }
}
