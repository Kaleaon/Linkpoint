package app.linkpoint.core

import app.linkpoint.core.group.GroupAdminController
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.LlsdDate
import app.linkpoint.core.llsd.asLlsdList
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.GroupInfoUpdate
import app.linkpoint.core.model.GroupPowers
import app.linkpoint.core.model.GroupRoleChange
import app.linkpoint.core.model.GroupRoleMemberPair
import app.linkpoint.core.model.GroupRoleUpdateAction
import app.linkpoint.core.model.GroupRoleUpdateType
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketAddress
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

class GroupAdminControllerTest {
    private val agentId = UUID.fromString("11111111-2222-3333-4444-555555555555")
    private val sessionId = UUID.fromString("66666666-7777-8888-9999-aaaaaaaaaaaa")
    private val groupId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
    private val ownerRoleId = UUID.fromString("99999999-8888-7777-6666-555555555555")

    @Test
    fun capsWantedIncludesGroupBanListAndPowersBitmasksAreDistinct() {
        assertTrue("Caps.WANTED should include GroupBanList", "GroupBanList" in Caps.WANTED)
        assertEquals(1L shl 11, GroupPowers.GROUP_CHANGE_IDENTITY)
        assertEquals(1L shl 12, GroupPowers.GP_LAND_DEED)
        // Official roles_constants.h: GP_GROUP_BAN_ACCESS = 0x1LL << 51.
        // Bit 47 is GP_MEMBER_VISIBLE_IN_DIR and must not grant ban access.
        assertEquals(1L shl 51, GroupPowers.GROUP_BAN_ACCESS)
        assertTrue(GroupPowers.hasPower(1L shl 51, GroupPowers.GROUP_BAN_ACCESS))
        assertFalse(GroupPowers.hasPower(1L shl 47, GroupPowers.GROUP_BAN_ACCESS))
        assertFalse(GroupPowers.hasPower(GroupPowers.NONE, GroupPowers.GROUP_BAN_ACCESS))
        assertTrue(GroupPowers.hasPower(GroupPowers.ALL_POWERS, GroupPowers.GROUP_BAN_ACCESS))
        assertFalse(GroupPowers.hasPower(GroupPowers.GROUP_CHANGE_IDENTITY, GroupPowers.GP_LAND_DEED))
        assertFalse(GroupPowers.hasPower(GroupPowers.GP_LAND_DEED, GroupPowers.GROUP_CHANGE_IDENTITY))
    }

    @Test
    fun createGroupRequestAndReplyCodecRoundTrip() {
        val insigniaId = UUID.randomUUID()
        val outgoing = Messages.createGroupRequest(
            agentId = agentId,
            sessionId = sessionId,
            name = "Linkpoint Testers",
            charter = "Testing group creation.",
            showInList = true,
            insigniaId = insigniaId,
            membershipFee = 25,
            openEnrollment = true,
            allowPublish = true,
            maturePublish = false,
        )
        assertEquals(Msg.CreateGroupRequest, outgoing.id)
        val r = WireReader(outgoing.body)
        assertEquals(agentId, r.uuid())
        assertEquals(sessionId, r.uuid())
        assertEquals("Linkpoint Testers", r.str1())
        assertEquals("Testing group creation.", r.str2())
        assertTrue(r.bool())
        assertEquals(insigniaId, r.uuid())
        assertEquals(25, r.s32())
        assertTrue(r.bool())
        assertTrue(r.bool())
        assertFalse(r.bool())

        val createdGroupId = UUID.randomUUID()
        val replyBody = WireWriter()
            .uuid(agentId)
            .uuid(createdGroupId)
            .bool(true)
            .str1("Group created")
            .toByteArray()
        val parsed = Messages.parse(Msg.CreateGroupReply, replyBody) as Incoming.CreateGroupReply
        assertEquals(createdGroupId, parsed.groupId)
        assertTrue(parsed.success)
        assertEquals("Group created", parsed.message)
    }

    @Test
    fun updateGroupInfoCodecEncodesAllFields() {
        val insigniaId = UUID.randomUUID()
        val outgoing = Messages.updateGroupInfo(
            agentId = agentId,
            sessionId = sessionId,
            groupId = groupId,
            charter = "Updated charter text",
            showInList = false,
            insigniaId = insigniaId,
            membershipFee = 50,
            openEnrollment = true,
            allowPublish = false,
            maturePublish = true,
        )
        assertEquals(Msg.UpdateGroupInfo, outgoing.id)
        val r = WireReader(outgoing.body)
        assertEquals(agentId, r.uuid())
        assertEquals(sessionId, r.uuid())
        assertEquals(groupId, r.uuid())
        assertEquals("Updated charter text", r.str2())
        assertFalse(r.bool())
        assertEquals(insigniaId, r.uuid())
        assertEquals(50, r.s32())
        assertTrue(r.bool())
        assertFalse(r.bool())
        assertTrue(r.bool())
    }

    @Test
    fun groupRoleChangesAndRoleUpdateCodecsEncodeExpectedWireOrder() {
        val roleId = UUID.randomUUID()
        val memberId = UUID.randomUUID()
        val roleChangesPkt = Messages.groupRoleChanges(
            agentId = agentId,
            sessionId = sessionId,
            groupId = groupId,
            changes = listOf(
                GroupRoleChange(roleId = roleId, memberId = memberId, add = true),
                GroupRoleChange(roleId = ownerRoleId, memberId = memberId, add = false),
            ),
        )
        assertEquals(Msg.GroupRoleChanges, roleChangesPkt.id)
        val rc = WireReader(roleChangesPkt.body)
        assertEquals(agentId, rc.uuid())
        assertEquals(sessionId, rc.uuid())
        assertEquals(groupId, rc.uuid())
        assertEquals(2, rc.u8())
        assertEquals(roleId, rc.uuid())
        assertEquals(memberId, rc.uuid())
        assertEquals(0L, rc.u32())
        assertEquals(ownerRoleId, rc.uuid())
        assertEquals(memberId, rc.uuid())
        assertEquals(1L, rc.u32())

        val powers = GroupPowers.MEMBER_EJECT or GroupPowers.NOTICES_SEND
        val roleUpdatePkt = Messages.groupRoleUpdate(
            agentId = agentId,
            sessionId = sessionId,
            groupId = groupId,
            actions = listOf(
                GroupRoleUpdateAction(
                    roleId = roleId,
                    name = "Moderator",
                    description = "Handles moderation",
                    title = "Group Mod",
                    powers = powers,
                    updateType = GroupRoleUpdateType.CREATE,
                ),
            ),
        )
        assertEquals(Msg.GroupRoleUpdate, roleUpdatePkt.id)
        val ru = WireReader(roleUpdatePkt.body)
        assertEquals(agentId, ru.uuid())
        assertEquals(sessionId, ru.uuid())
        assertEquals(groupId, ru.uuid())
        assertEquals(1, ru.u8())
        assertEquals(roleId, ru.uuid())
        assertEquals("Moderator", ru.str1())
        assertEquals("Handles moderation", ru.str1())
        assertEquals("Group Mod", ru.str1())
        assertEquals(powers, ru.u64())
        assertEquals(GroupRoleUpdateType.CREATE.code, ru.u8())
    }

    @Test
    fun groupRoleMembersRequestAndReplyCodecRoundTrip() {
        val reqId = UUID.randomUUID()
        val req = Messages.groupRoleMembersRequest(agentId, sessionId, groupId, reqId)
        assertEquals(Msg.GroupRoleMembersRequest, req.id)
        val rr = WireReader(req.body)
        assertEquals(agentId, rr.uuid())
        assertEquals(sessionId, rr.uuid())
        assertEquals(groupId, rr.uuid())
        assertEquals(reqId, rr.uuid())

        val roleA = UUID.randomUUID()
        val memberA = UUID.randomUUID()
        val replyBody = WireWriter()
            .uuid(agentId)
            .uuid(groupId)
            .uuid(reqId)
            .u32(1L)
            .u8(1)
            .uuid(roleA)
            .uuid(memberA)
            .toByteArray()
        val parsed = Messages.parse(Msg.GroupRoleMembersReply, replyBody) as Incoming.GroupRoleMembersReply
        assertEquals(groupId, parsed.groupId)
        assertEquals(reqId, parsed.requestId)
        assertEquals(1, parsed.totalPairs)
        assertEquals(listOf(GroupRoleMemberPair(roleA, memberA)), parsed.pairs)
    }

    @Test
    fun groupBanListLlsdEncodeAndDecodeHandlesDatesAndActions() {
        val bannedA = UUID.randomUUID()
        val bannedB = UUID.randomUUID()
        val xml = Llsd.toXml(
            mapOf(
                "group_id" to groupId,
                "ban_list" to mapOf(
                    bannedA.toString() to mapOf("ban_date" to LlsdDate("2026-06-01T12:00:00Z")),
                    bannedB.toString() to mapOf("ban_date" to LlsdDate("2026-06-05T18:30:00Z")),
                ),
            ),
        )
        val entries = GroupAdminController.parseGroupBanListResponse(xml.toByteArray(Charsets.UTF_8))
        assertEquals(2, entries.size)
        assertEquals(bannedB, entries[0].agentId)
        assertEquals("2026-06-05T18:30:00Z", entries[0].banDateIso)
        assertEquals(bannedA, entries[1].agentId)

        val banReqXml = GroupAdminController.encodeGroupBanRequest(GroupAdminController.BAN_ACTION_CREATE, listOf(bannedA))
        val parsedReq = Llsd.parseXml(banReqXml).asLlsdMap()!!
        assertEquals(1, parsedReq["ban_action"])
        assertEquals(listOf(bannedA), parsedReq["ban_ids"].asLlsdList())
    }

    @Test
    fun groupBanListGracefullyDegradesWhenCapMissingAndSupportsBanUnbanRefresh() = runBlocking {
        val bannedIds = LinkedHashSet<UUID>()
        var capUrl: String? = null
        val requestedNames = mutableListOf<UUID>()
        val removedFromMembers = mutableListOf<UUID>()

        val fakeHttp = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                val banMap = bannedIds.associate { id ->
                    id.toString() to mapOf("ban_date" to LlsdDate("2026-06-10T00:00:00Z"))
                }
                val xml = Llsd.toXml(mapOf("group_id" to groupId, "ban_list" to banMap))
                return HttpResponse(200, xml.toByteArray(Charsets.UTF_8))
            }

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                val payload = Llsd.parseXml(body).asLlsdMap()!!
                val action = payload["ban_action"] as Int
                val ids = payload["ban_ids"].asLlsdList().orEmpty().filterIsInstance<UUID>()
                if (action == GroupAdminController.BAN_ACTION_CREATE) {
                    val _ = bannedIds.addAll(ids)
                } else if (action == GroupAdminController.BAN_ACTION_DELETE) {
                    val _ = bannedIds.removeAll(ids.toSet())
                }
                return HttpResponse(200, Llsd.toXml(mapOf("group_id" to groupId)).toByteArray(Charsets.UTF_8))
            }
        }

        val controller = GroupAdminController(
            http = fakeHttp,
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            banListCapUrl = { capUrl },
            requireConnected = {},
            agentId = { agentId },
            sessionId = { sessionId },
            sendPacket = {},
            requestNames = { val _ = requestedNames.addAll(it) },
            requestGroupProfile = {},
            requestGroupRoles = {},
            requestAgentDataUpdate = {},
            onMembersBanned = { _, ids -> val _ = removedFromMembers.addAll(ids) },
            onSystemMessage = {},
            onErrorNotice = {},
        )

        // Missing capability degrades cleanly without throwing.
        assertFalse(controller.hasGroupBanListCap())
        val unavailable = controller.fetchGroupBanList(groupId)
        assertFalse(unavailable.capAvailable)
        assertNull(unavailable.error)
        assertTrue(unavailable.entries.isEmpty())

        // Enable cap and test ban/unban + self/owner protection.
        capUrl = "http://127.0.0.1:9000/cap/group_ban_list"
        assertTrue(controller.hasGroupBanListCap())
        val ownerId = UUID.randomUUID()
        val grieferId = UUID.randomUUID()

        assertFalse(controller.banGroupMembers(groupId, listOf(agentId, ownerId), protectedOwnerIds = setOf(ownerId)))
        assertTrue(controller.banGroupMembers(groupId, listOf(grieferId, agentId, ownerId), protectedOwnerIds = setOf(ownerId)))
        assertEquals(listOf(grieferId), removedFromMembers)
        assertEquals(listOf(grieferId), controller.groupBanLists.value[groupId]?.entries?.map { it.agentId })
        assertTrue(grieferId in requestedNames)

        assertTrue(controller.unbanGroupMembers(groupId, listOf(grieferId)))
        assertTrue(controller.groupBanLists.value[groupId]?.entries.orEmpty().isEmpty())
    }

    @Test
    fun controllerProtectsOwnerRoleAndDefaultRolesAndAssemblesRoleMembers() {
        val sentPackets = mutableListOf<Outgoing>()
        var roleRefreshCount = 0
        var profileRefreshCount = 0

        val controller = GroupAdminController(
            http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ) = HttpResponse(404, ByteArray(0))
            },
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            banListCapUrl = { null },
            requireConnected = {},
            agentId = { agentId },
            sessionId = { sessionId },
            sendPacket = { val _ = sentPackets.add(it) },
            requestNames = {},
            requestGroupProfile = { profileRefreshCount++ },
            requestGroupRoles = { roleRefreshCount++ },
            requestAgentDataUpdate = {},
            onMembersBanned = { _, _ -> },
            onSystemMessage = {},
            onErrorNotice = {},
        )

        // Cannot delete Everyone (NULL_UUID) or Owners role.
        assertFalse(controller.deleteGroupRole(groupId, Messages.NULL_UUID, ownerRoleId))
        assertFalse(controller.deleteGroupRole(groupId, ownerRoleId, ownerRoleId))

        // Create and delete a custom role.
        val modRoleId = controller.createGroupRole(
            groupId = groupId,
            name = "Moderator",
            title = "Mod",
            description = "Keeps peace",
            powers = GroupPowers.MEMBER_EJECT or GroupPowers.GROUP_BAN_ACCESS,
        )
        assertTrue(controller.deleteGroupRole(groupId, modRoleId, ownerRoleId))
        assertEquals(2, sentPackets.count { it.id == Msg.GroupRoleUpdate })
        assertEquals(2, roleRefreshCount)

        // Multi-packet role-members assembly.
        val memberA = UUID.randomUUID()
        val memberB = UUID.randomUUID()
        controller.requestGroupRoleMembers(groupId)
        val reqBody = sentPackets.last { it.id == Msg.GroupRoleMembersRequest }.body
        val rr = WireReader(reqBody)
        val _ = rr.uuid()
        val _ = rr.uuid()
        val _ = rr.uuid()
        val reqId = rr.uuid()

        controller.onGroupRoleMembersReply(
            Incoming.GroupRoleMembersReply(
                groupId = groupId,
                requestId = reqId,
                totalPairs = 2,
                pairs = listOf(GroupRoleMemberPair(modRoleId, memberA)),
            ),
        )
        controller.onGroupRoleMembersReply(
            Incoming.GroupRoleMembersReply(
                groupId = groupId,
                requestId = reqId,
                totalPairs = 2,
                pairs = listOf(GroupRoleMemberPair(ownerRoleId, memberB)),
            ),
        )
        val assembled = controller.groupRoleMembers.value[groupId].orEmpty()
        assertEquals(setOf(modRoleId), assembled[memberA])
        assertEquals(setOf(ownerRoleId), assembled[memberB])

        // Cannot remove Owners role from an owner or from self.
        assertFalse(
            controller.updateMemberRoles(
                groupId = groupId,
                memberId = memberB,
                addRoleIds = emptySet(),
                removeRoleIds = setOf(ownerRoleId),
                ownerRoleId = ownerRoleId,
                targetIsOwner = true,
            ),
        )
        assertFalse(
            controller.updateMemberRoles(
                groupId = groupId,
                memberId = agentId,
                addRoleIds = emptySet(),
                removeRoleIds = setOf(ownerRoleId),
                ownerRoleId = ownerRoleId,
                targetIsOwner = false,
            ),
        )

        // Can assign and remove custom role on non-owner.
        assertTrue(
            controller.updateMemberRoles(
                groupId = groupId,
                memberId = memberA,
                addRoleIds = setOf(modRoleId),
                removeRoleIds = emptySet(),
                ownerRoleId = ownerRoleId,
                targetIsOwner = false,
            ),
        )
        assertEquals(1, sentPackets.count { it.id == Msg.GroupRoleChanges })

        // Update group info refreshes profile.
        controller.updateGroupInfo(
            GroupInfoUpdate(
                groupId = groupId,
                charter = "New charter",
                showInList = true,
                membershipFee = 10,
                openEnrollment = true,
            ),
        )
        assertEquals(1, sentPackets.count { it.id == Msg.UpdateGroupInfo })
        assertEquals(1, profileRefreshCount)
    }

    @Test
    fun viewerSessionDelegatesCreateGroupAndReceivesCreateGroupReply() = runBlocking {
        val createdGroupId = UUID.randomUUID()
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 150 }
        var running = true
        var clientAddr: SocketAddress? = null
        var seq = 0
        val createdNames = CopyOnWriteArrayList<String>()

        fun sendUdp(msg: Outgoing) {
            val dest = clientAddr ?: return
            val encoded = PacketCodec.encode(++seq, if (msg.reliable) PacketFlags.RELIABLE else 0, msg.id, msg.body)
            val _ = runCatching { socket.send(DatagramPacket(encoded, encoded.size, dest)) }
        }

        val simThread = Thread {
            val buf = ByteArray(4096)
            while (running) {
                val dp = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(dp)
                } catch (_: Exception) {
                    continue
                }
                clientAddr = dp.socketAddress
                val pkt = PacketCodec.decode(buf, dp.length)
                if (pkt.reliable) sendUdp(Messages.packetAck(listOf(pkt.sequence)))
                when (pkt.messageId) {
                    Msg.CompleteAgentMovement -> {
                        sendUdp(
                            Outgoing(
                                Msg.AgentMovementComplete,
                                WireWriter()
                                    .uuid(agentId)
                                    .uuid(sessionId)
                                    .vec3(128f, 128f, 30f)
                                    .vec3(1f, 0f, 0f)
                                    .u64((1000L * 256 shl 32) or (1001L * 256))
                                    .u32(0)
                                    .u16(0)
                                    .toByteArray(),
                                true,
                            ),
                        )
                    }

                    Msg.CreateGroupRequest -> {
                        val r = WireReader(pkt.body)
                        val _ = r.uuid()
                        val _ = r.uuid()
                        val name = r.str1()
                        val _ = createdNames.add(name)
                        sendUdp(
                            Outgoing(
                                Msg.CreateGroupReply,
                                WireWriter()
                                    .uuid(agentId)
                                    .uuid(createdGroupId)
                                    .bool(true)
                                    .str1("Created $name")
                                    .toByteArray(),
                                true,
                            ),
                        )
                    }

                    Msg.LogoutRequest -> {
                        sendUdp(
                            Outgoing(
                                Msg.LogoutReply,
                                WireWriter().uuid(agentId).uuid(sessionId).u8(1).uuid(UUID(0, 0)).toByteArray(),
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

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dummyHttp = object : Http {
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
        val session = createTestViewerSession(http = dummyHttp, scope = scope)
        try {
            session.connect(
                LoginResult(
                    agentId = agentId.toString(),
                    sessionId = sessionId.toString(),
                    secureSessionId = "",
                    circuitCode = 42,
                    simIp = "127.0.0.1",
                    simPort = socket.localPort,
                    seedCapability = "",
                    firstName = "Founder",
                    lastName = "Resident",
                    regionX = 256000,
                    regionY = 256256,
                    message = "",
                    buddies = emptyList(),
                    inventoryRootId = null,
                    inventorySkeleton = emptyList(),
                    mfaHash = null,
                    raw = emptyMap(),
                ),
            )
            // session.state is a StateFlow: wake on the CONNECTED emission instead
            // of polling it. Same 2_000ms ceiling the 40x50ms loop had; the
            // harness diagnostic carries the last state on timeout.
            val _ = session.state.awaitState(
                timeoutMs = 2_000L,
                what = "viewer session CONNECTED for create-group delegation",
            ) { it == ConnectionState.CONNECTED }
            assertEquals(ConnectionState.CONNECTED, session.state.value)

            val result = session.createGroup(
                name = "Alpine Builders",
                charter = "Building alpine lodges",
                openEnrollment = true,
            )
            assertTrue(result.success)
            assertEquals(createdGroupId, result.groupId)
            assertEquals("Created Alpine Builders", result.message)
            assertEquals(listOf("Alpine Builders"), createdNames)
        } finally {
            running = false
            val _ = runCatching { session.logout() }
            scope.cancel()
            val _ = runCatching { socket.close() }
            simThread.join(1_000)
        }
    }

    @Test
    fun groupRoleMembersBoundsGroupsWithLruAndCapsMembersPerGroup() {
        val dummyHttp = object : Http {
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
        val controller = GroupAdminController(
            http = dummyHttp,
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            banListCapUrl = { null },
            requireConnected = {},
            agentId = { agentId },
            sessionId = { sessionId },
            sendPacket = {},
            requestNames = {},
            requestGroupProfile = {},
            requestGroupRoles = {},
            requestAgentDataUpdate = {},
            onMembersBanned = { _, _ -> },
            onSystemMessage = {},
            onErrorNotice = {},
            maxCachedGroups = 2,
            maxMembersPerGroup = 5,
        )

        val role1 = UUID.randomUUID()
        val g1 = UUID.randomUUID()
        val g2 = UUID.randomUUID()
        val g3 = UUID.randomUUID()

        // Feed 20 distinct members into g1 across two packets: cap is 5, but completion still triggers at 20 pairs.
        val g1Req = UUID.randomUUID()
        controller.onGroupRoleMembersReply(
            Incoming.GroupRoleMembersReply(
                groupId = g1,
                requestId = g1Req,
                totalPairs = 20,
                pairs = (1..10).map { GroupRoleMemberPair(roleId = role1, memberId = UUID(0x3000L, it.toLong())) },
            ),
        )
        assertNull("Intermediate packet should not complete before totalPairs", controller.groupRoleMembers.value[g1])

        controller.onGroupRoleMembersReply(
            Incoming.GroupRoleMembersReply(
                groupId = g1,
                requestId = g1Req,
                totalPairs = 20,
                pairs = (11..20).map { GroupRoleMemberPair(roleId = role1, memberId = UUID(0x3000L, it.toLong())) },
            ),
        )
        val g1Members = controller.groupRoleMembers.value[g1]!!
        assertEquals("Per-group member cap must bound retained role-member entries", 5, g1Members.size)

        // Populate g2 and g3 to trigger cross-group LRU eviction (maxCachedGroups = 2).
        for (gid in listOf(g2, g3)) {
            controller.onGroupRoleMembersReply(
                Incoming.GroupRoleMembersReply(
                    groupId = gid,
                    requestId = UUID.randomUUID(),
                    totalPairs = 1,
                    pairs = listOf(GroupRoleMemberPair(roleId = role1, memberId = UUID.randomUUID())),
                ),
            )
        }
        assertEquals(2, controller.groupRoleMembers.value.size)
        assertNull("Oldest group should be LRU-evicted", controller.groupRoleMembers.value[g1])
        assertTrue(controller.groupRoleMembers.value.containsKey(g2))
        assertTrue(controller.groupRoleMembers.value.containsKey(g3))
    }

    @Test
    fun trimCachesEvictsRoleMembersAcrossModerateNormalAndAggressiveTiers() {
        val dummyHttp = object : Http {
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
        val controller = GroupAdminController(
            http = dummyHttp,
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            banListCapUrl = { null },
            requireConnected = {},
            agentId = { agentId },
            sessionId = { sessionId },
            sendPacket = {},
            requestNames = {},
            requestGroupProfile = {},
            requestGroupRoles = {},
            requestAgentDataUpdate = {},
            onMembersBanned = { _, _ -> },
            onSystemMessage = {},
            onErrorNotice = {},
            maxCachedGroups = 4,
            maxMembersPerGroup = 100,
        )

        val role1 = UUID.randomUUID()
        val g1 = UUID.randomUUID()
        val g2 = UUID.randomUUID()
        val g3 = UUID.randomUUID()
        val g4 = UUID.randomUUID()
        for (gid in listOf(g1, g2, g3, g4)) {
            controller.onGroupRoleMembersReply(
                Incoming.GroupRoleMembersReply(
                    groupId = gid,
                    requestId = UUID.randomUUID(),
                    totalPairs = 1,
                    pairs = listOf(GroupRoleMemberPair(roleId = role1, memberId = UUID.randomUUID())),
                ),
            )
        }
        assertEquals(4, controller.groupRoleMembers.value.size)

        // MODERATE trims to half capacity (2), preserving protected g1.
        controller.trimCaches(MemoryTrimTier.MODERATE, protectedGroupIds = setOf(g1))
        assertEquals(2, controller.groupRoleMembers.value.size)
        assertTrue("Protected group g1 must survive MODERATE trim", controller.groupRoleMembers.value.containsKey(g1))

        // Add an in-flight group g5 and flush it progressively.
        val g5 = UUID.randomUUID()
        controller.onGroupRoleMembersReply(
            Incoming.GroupRoleMembersReply(
                groupId = g5,
                requestId = UUID.randomUUID(),
                totalPairs = 5,
                pairs = listOf(GroupRoleMemberPair(roleId = role1, memberId = UUID.randomUUID())),
            ),
        )
        controller.flushPendingRoleMembers()
        assertTrue(controller.groupRoleMembers.value.containsKey(g5))

        // NORMAL evicts unprotected idle groups, preserving protected g1 and in-flight g5.
        controller.trimCaches(MemoryTrimTier.NORMAL, protectedGroupIds = setOf(g1))
        assertEquals(setOf(g1, g5), controller.groupRoleMembers.value.keys)

        // AGGRESSIVE clears idle g1 while preserving in-flight g5.
        controller.trimCaches(MemoryTrimTier.AGGRESSIVE, protectedGroupIds = setOf(g1))
        assertEquals(setOf(g5), controller.groupRoleMembers.value.keys)
    }
}
