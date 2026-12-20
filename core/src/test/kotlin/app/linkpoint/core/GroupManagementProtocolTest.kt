package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.GroupMember
import app.linkpoint.core.model.GroupPowers
import app.linkpoint.core.model.GroupRoleData
import app.linkpoint.core.model.GroupTitle
import app.linkpoint.core.model.InventoryItem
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketAddress
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Unit and wire tests for group management packets (`SetGroupAcceptNotices`,
 * `GroupTitlesRequest`/`Reply`/`Update`, `GroupMembersRequest`/`Reply`,
 * `GroupRoleDataRequest`/`Reply`, `InviteGroupRequest`, `EjectGroupMemberRequest`/`Reply`),
 * outgoing `ImDialog.GROUP_NOTICE`, multi-packet roster assembly, and `GroupPowers` gating.
 */
class GroupManagementProtocolTest {
    private class ManagementTestSim : AutoCloseable {
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 150 }
        val agent: UUID = UUID.fromString("aaaaaaaa-1111-2222-3333-444444444444")

        data class AcceptNoticesCall(
            val groupId: UUID,
            val acceptNotices: Boolean,
            val listInProfile: Boolean,
        )

        data class TitleUpdateCall(
            val groupId: UUID,
            val roleId: UUID,
        )

        data class InviteCall(
            val groupId: UUID,
            val invites: List<Pair<UUID, UUID>>,
        )

        data class EjectCall(
            val groupId: UUID,
            val ejectees: List<UUID>,
        )

        val acceptNoticesCalls = CopyOnWriteArrayList<AcceptNoticesCall>()
        val titleUpdateCalls = CopyOnWriteArrayList<TitleUpdateCall>()
        val inviteCalls = CopyOnWriteArrayList<InviteCall>()
        val ejectCalls = CopyOnWriteArrayList<EjectCall>()
        val imsReceived = CopyOnWriteArrayList<Incoming.InstantMessage>()
        val lastMemberRequestId = java.util.concurrent.ConcurrentHashMap<UUID, UUID>()
        val lastRoleRequestId = java.util.concurrent.ConcurrentHashMap<UUID, UUID>()
        val lastTitleRequestId = java.util.concurrent.ConcurrentHashMap<UUID, UUID>()
        val activitySignal = TestSignal()

        var onTitlesRequest: ((UUID, UUID) -> Unit)? = null
        var onMembersRequest: ((UUID, UUID) -> Unit)? = null
        var onRolesRequest: ((UUID, UUID) -> Unit)? = null
        var ejectReplySuccess: Boolean = true

        @Volatile private var running = true

        @Volatile private var client: SocketAddress? = null
        private var seq = 0

        private val thread =
            Thread {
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
                                        .str1("Group Mgmt Region")
                                        .uuid(UUID.randomUUID())
                                        .bool(false)
                                        .f32(20f)
                                        .toByteArray(),
                                    true,
                                ),
                            )
                        }

                        Msg.SetGroupAcceptNotices -> {
                            val r = WireReader(pkt.body)
                            r.uuid()
                            r.uuid()
                            acceptNoticesCalls += AcceptNoticesCall(r.uuid(), r.bool(), r.bool())
                        }

                        Msg.GroupTitlesRequest -> {
                            val r = WireReader(pkt.body)
                            r.uuid()
                            r.uuid()
                            val gid = r.uuid()
                            val reqId = r.uuid()
                            lastTitleRequestId[gid] = reqId
                            onTitlesRequest?.invoke(gid, reqId)
                        }

                        Msg.GroupTitleUpdate -> {
                            val r = WireReader(pkt.body)
                            r.uuid()
                            r.uuid()
                            titleUpdateCalls += TitleUpdateCall(r.uuid(), r.uuid())
                        }

                        Msg.GroupMembersRequest -> {
                            val r = WireReader(pkt.body)
                            r.uuid()
                            r.uuid()
                            val gid = r.uuid()
                            val reqId = r.uuid()
                            lastMemberRequestId[gid] = reqId
                            onMembersRequest?.invoke(gid, reqId)
                        }

                        Msg.GroupRoleDataRequest -> {
                            val r = WireReader(pkt.body)
                            r.uuid()
                            r.uuid()
                            val gid = r.uuid()
                            val reqId = r.uuid()
                            lastRoleRequestId[gid] = reqId
                            onRolesRequest?.invoke(gid, reqId)
                        }

                        Msg.InviteGroupRequest -> {
                            val r = WireReader(pkt.body)
                            r.uuid()
                            r.uuid()
                            val gid = r.uuid()
                            val count = r.u8()
                            val pairs = List(count) { r.uuid() to r.uuid() }
                            inviteCalls += InviteCall(gid, pairs)
                        }

                        Msg.EjectGroupMemberRequest -> {
                            val r = WireReader(pkt.body)
                            r.uuid()
                            r.uuid()
                            val gid = r.uuid()
                            val count = r.u8()
                            val ejectees = List(count) { r.uuid() }
                            ejectCalls += EjectCall(gid, ejectees)
                            send(
                                Outgoing(
                                    Msg.EjectGroupMemberReply,
                                    WireWriter()
                                        .uuid(agent)
                                        .uuid(gid)
                                        .bool(ejectReplySuccess)
                                        .toByteArray(),
                                    true,
                                ),
                            )
                        }

                        Msg.LeaveGroupRequest -> {
                            val r = WireReader(pkt.body)
                            r.uuid()
                            r.uuid()
                            val gid = r.uuid()
                            send(
                                Outgoing(
                                    Msg.LeaveGroupReply,
                                    WireWriter()
                                        .uuid(agent)
                                        .uuid(gid)
                                        .bool(true)
                                        .toByteArray(),
                                    true,
                                ),
                            )
                        }

                        Msg.ImprovedInstantMessage -> {
                            val parsed = Messages.parse(Msg.ImprovedInstantMessage, pkt.body)
                            if (parsed is Incoming.InstantMessage) imsReceived += parsed
                        }

                        Msg.LogoutRequest -> {
                            send(
                                Outgoing(
                                    Msg.LogoutReply,
                                    WireWriter()
                                        .uuid(agent)
                                        .uuid(UUID.randomUUID())
                                        .u8(1)
                                        .uuid(UUID(0, 0))
                                        .toByteArray(),
                                    true,
                                ),
                            )
                        }
                    }
                    activitySignal.signal()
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

    private fun login(sim: ManagementTestSim) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 888,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "",
        firstName = "Officer",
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

    private val dummyHttp =
        object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ) = HttpResponse(404, ByteArray(0))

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
    fun groupPowersBitmaskGatingMatchesOfficialRolesConstants() {
        val officerMask = GroupPowers.NOTICES_SEND or GroupPowers.MEMBER_INVITE or GroupPowers.MEMBER_EJECT
        assertTrue(GroupPowers.hasPower(officerMask, GroupPowers.NOTICES_SEND))
        assertTrue(GroupPowers.hasPower(officerMask, GroupPowers.MEMBER_INVITE))
        assertTrue(GroupPowers.hasPower(officerMask, GroupPowers.MEMBER_EJECT))
        assertFalse(GroupPowers.hasPower(officerMask, GroupPowers.ROLE_CREATE))
        assertFalse(GroupPowers.hasPower(GroupPowers.NONE, GroupPowers.NOTICES_SEND))
        assertFalse(GroupPowers.hasPower(GroupPowers.ALL_POWERS, GroupPowers.NONE))
        assertTrue(GroupPowers.hasPower(GroupPowers.ALL_POWERS, GroupPowers.NOTICES_SEND))
    }

    @Test
    fun groupProfileAndAgentGroupDataPreservePowersAndVisibility() {
        val agentId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        val founderId = UUID.randomUUID()
        val insigniaId = UUID.randomUUID()
        val ownerRoleId = UUID.randomUUID()
        val powers = GroupPowers.NOTICES_SEND or GroupPowers.MEMBER_INVITE

        // AgentGroupDataUpdate
        val agentGroupBody =
            WireWriter()
                .uuid(agentId)
                .u8(1)
                .uuid(groupId)
                .u64(powers)
                .bool(true)
                .uuid(insigniaId)
                .s32(512)
                .str1("Builders Brewery")
                .toByteArray()
        val agentData = Messages.parse(Msg.AgentGroupDataUpdate, agentGroupBody) as Incoming.AgentGroupData
        assertEquals(1, agentData.groups.size)
        assertEquals(powers, agentData.groups[0].groupPowers)
        assertTrue(agentData.groups[0].hasPower(GroupPowers.NOTICES_SEND))
        assertTrue(agentData.groups[0].hasPower(GroupPowers.MEMBER_INVITE))
        assertFalse(agentData.groups[0].hasPower(GroupPowers.MEMBER_EJECT))

        // GroupProfileReply
        val profileBody =
            WireWriter()
                .uuid(agentId)
                .uuid(groupId)
                .str1("Builders Brewery")
                .str2("Build together")
                .bool(false) // ShowInList = false
                .str1("Officer")
                .u64(powers) // PowersMask
                .uuid(insigniaId)
                .uuid(founderId)
                .s32(0)
                .bool(true)
                .s32(0)
                .s32(142)
                .s32(4)
                .bool(true)
                .bool(false)
                .uuid(ownerRoleId)
                .toByteArray()
        val profileReply = Messages.parse(Msg.GroupProfileReply, profileBody) as Incoming.GroupProfileReply
        assertFalse(profileReply.profile.showInList)
        assertEquals(powers, profileReply.profile.powersMask)
        assertEquals(ownerRoleId, profileReply.profile.ownerRole)
        assertEquals(142, profileReply.profile.memberCount)
        assertEquals(4, profileReply.profile.roleCount)
    }

    @Test
    fun groupManagementUdpCodecsRoundTrip() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        val reqId = UUID.randomUUID()
        val roleId = UUID.randomUUID()
        val memberId = UUID.randomUUID()

        // SetGroupAcceptNotices
        val acceptMsg =
            Messages.setGroupAcceptNotices(
                agentId,
                sessionId,
                groupId,
                acceptNotices = false,
                listInProfile = true,
            )
        assertEquals(Msg.SetGroupAcceptNotices, acceptMsg.id)
        val rAccept = WireReader(acceptMsg.body)
        assertEquals(agentId, rAccept.uuid())
        assertEquals(sessionId, rAccept.uuid())
        assertEquals(groupId, rAccept.uuid())
        assertFalse(rAccept.bool())
        assertTrue(rAccept.bool())

        // GroupTitlesRequest + GroupTitlesReply + GroupTitleUpdate
        val titlesReq = Messages.groupTitlesRequest(agentId, sessionId, groupId, reqId)
        assertEquals(Msg.GroupTitlesRequest, titlesReq.id)
        val rTitlesReq = WireReader(titlesReq.body)
        assertEquals(agentId, rTitlesReq.uuid())
        assertEquals(sessionId, rTitlesReq.uuid())
        assertEquals(groupId, rTitlesReq.uuid())
        assertEquals(reqId, rTitlesReq.uuid())

        val titlesReplyBody =
            WireWriter()
                .uuid(agentId)
                .uuid(groupId)
                .uuid(reqId)
                .u8(2)
                .str1("Everyone")
                .uuid(Messages.NULL_UUID)
                .bool(false)
                .str1("Officer")
                .uuid(roleId)
                .bool(true)
                .toByteArray()
        val titlesReply = Messages.parse(Msg.GroupTitlesReply, titlesReplyBody) as Incoming.GroupTitlesReply
        assertEquals(groupId, titlesReply.groupId)
        assertEquals(reqId, titlesReply.requestId)
        assertEquals(2, titlesReply.titles.size)
        assertEquals("Officer", titlesReply.titles[1].title)
        assertTrue(titlesReply.titles[1].selected)

        val titleUpdate = Messages.groupTitleUpdate(agentId, sessionId, groupId, roleId)
        assertEquals(Msg.GroupTitleUpdate, titleUpdate.id)
        val rTitleUp = WireReader(titleUpdate.body)
        assertEquals(agentId, rTitleUp.uuid())
        assertEquals(sessionId, rTitleUp.uuid())
        assertEquals(groupId, rTitleUp.uuid())
        assertEquals(roleId, rTitleUp.uuid())

        // GroupMembersRequest + GroupMembersReply
        val membersReq = Messages.groupMembersRequest(agentId, sessionId, groupId, reqId)
        assertEquals(Msg.GroupMembersRequest, membersReq.id)
        val membersReplyBody =
            WireWriter()
                .uuid(agentId)
                .uuid(groupId)
                .uuid(reqId)
                .s32(2)
                .u8(1)
                .uuid(memberId)
                .s32(128)
                .str1("Online")
                .u64(GroupPowers.MEMBER_EJECT)
                .str1("Officer")
                .bool(false)
                .toByteArray()
        val membersReply = Messages.parse(Msg.GroupMembersReply, membersReplyBody) as Incoming.GroupMembersReply
        assertEquals(2, membersReply.totalMemberCount)
        assertEquals(1, membersReply.members.size)
        assertEquals("Online", membersReply.members[0].onlineStatus)
        assertEquals(GroupPowers.MEMBER_EJECT, membersReply.members[0].agentPowers)

        // GroupRoleDataRequest + GroupRoleDataReply
        val rolesReq = Messages.groupRoleDataRequest(agentId, sessionId, groupId, reqId)
        assertEquals(Msg.GroupRoleDataRequest, rolesReq.id)
        val rolesReplyBody =
            WireWriter()
                .uuid(agentId)
                .uuid(groupId)
                .uuid(reqId)
                .s32(1)
                .u8(1)
                .uuid(roleId)
                .str1("Officers")
                .str1("Officer")
                .str1("Group moderators")
                .u64(GroupPowers.ALL_POWERS)
                .u32(3)
                .toByteArray()
        val rolesReply = Messages.parse(Msg.GroupRoleDataReply, rolesReplyBody) as Incoming.GroupRoleDataReply
        assertEquals(1, rolesReply.roles.size)
        assertEquals("Officers", rolesReply.roles[0].name)
        assertEquals(3, rolesReply.roles[0].memberCount)

        // InviteGroupRequest
        val inviteMsg = Messages.inviteGroupRequest(agentId, sessionId, groupId, listOf(memberId to roleId))
        assertEquals(Msg.InviteGroupRequest, inviteMsg.id)
        val rInvite = WireReader(inviteMsg.body)
        assertEquals(agentId, rInvite.uuid())
        assertEquals(sessionId, rInvite.uuid())
        assertEquals(groupId, rInvite.uuid())
        assertEquals(1, rInvite.u8())
        assertEquals(memberId, rInvite.uuid())
        assertEquals(roleId, rInvite.uuid())

        // EjectGroupMemberRequest + EjectGroupMemberReply
        val ejectReq = Messages.ejectGroupMemberRequest(agentId, sessionId, groupId, listOf(memberId))
        assertEquals(Msg.EjectGroupMemberRequest, ejectReq.id)
        val rEject = WireReader(ejectReq.body)
        assertEquals(agentId, rEject.uuid())
        assertEquals(sessionId, rEject.uuid())
        assertEquals(groupId, rEject.uuid())
        assertEquals(1, rEject.u8())
        assertEquals(memberId, rEject.uuid())

        val ejectReplyBody =
            WireWriter()
                .uuid(agentId)
                .uuid(groupId)
                .bool(true)
                .toByteArray()
        val ejectReply = Messages.parse(Msg.EjectGroupMemberReply, ejectReplyBody) as Incoming.EjectGroupMemberReply
        assertEquals(groupId, ejectReply.groupId)
        assertTrue(ejectReply.success)
    }

    @Test
    fun viewerSessionEndToEndGroupManagementMultiPacketRosterAndCleanup() = runBlocking {
        val sim = ManagementTestSim()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = ViewerSession(dummyHttp, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val groupId = UUID.randomUUID()
        val ownerId = UUID.randomUUID()
        val member1 = UUID.randomUUID()
        val member2 = UUID.randomUUID()
        val inviteeId = UUID.randomUUID()
        val officerRoleId = UUID.randomUUID()

        try {
            session.connect(login(sim))
            val _ = session.region.awaitStateValue(what = "region") { it }

            // Push AgentGroupDataUpdate with officer powers
            val powers = GroupPowers.NOTICES_SEND or GroupPowers.MEMBER_INVITE or GroupPowers.MEMBER_EJECT
            sim.send(
                Outgoing(
                    Msg.AgentGroupDataUpdate,
                    WireWriter()
                        .uuid(sim.agent)
                        .u8(1)
                        .uuid(groupId)
                        .u64(powers)
                        .bool(true)
                        .uuid(UUID.randomUUID())
                        .s32(0)
                        .str1("Builders Brewery")
                        .toByteArray(),
                    true,
                ),
            )
            val _ = session.groups.awaitStateValue(what = "group $groupId") { groups -> groups.firstOrNull { it.id == groupId } }

            // 1. Toggle notice reception and profile visibility
            session.setGroupAcceptNotices(groupId, acceptNotices = false, listInProfile = false)
            val acceptCall = sim.activitySignal.awaitValue(what = "SetGroupAcceptNotices") { sim.acceptNoticesCalls.firstOrNull() }
            assertEquals(groupId, acceptCall.groupId)
            assertFalse(acceptCall.acceptNotices)
            assertFalse(acceptCall.listInProfile)
            val updatedGroup = session.groups.value.first { it.id == groupId }
            assertFalse(updatedGroup.acceptNotices)
            assertFalse(updatedGroup.listInProfile)

            // 2. Request & switch role title
            sim.onTitlesRequest = { gid, reqId ->
                sim.send(
                    Outgoing(
                        Msg.GroupTitlesReply,
                        WireWriter()
                            .uuid(sim.agent)
                            .uuid(gid)
                            .uuid(reqId)
                            .u8(2)
                            .str1("Everyone")
                            .uuid(Messages.NULL_UUID)
                            .bool(true)
                            .str1("Officer")
                            .uuid(officerRoleId)
                            .bool(false)
                            .toByteArray(),
                        true,
                    ),
                )
            }
            session.requestGroupTitles(groupId)
            val titles =
                session.groupTitles.awaitStateValue(what = "group titles") { map ->
                    map[groupId]?.takeIf { it.size == 2 }
                }
            assertTrue(titles.first { it.roleId == Messages.NULL_UUID }.selected)

            session.updateGroupTitle(groupId, officerRoleId)
            val titleCall = sim.activitySignal.awaitValue(what = "GroupTitleUpdate") { sim.titleUpdateCalls.firstOrNull() }
            assertEquals(officerRoleId, titleCall.roleId)
            assertTrue(
                session.groupTitles.value[groupId]!!
                    .first { it.roleId == officerRoleId }
                    .selected,
            )

            // 3. Post group notice with attachment (LLSD XML bucket) and without attachment (empty bucket)
            val landmark =
                InventoryItem(
                    id = UUID.randomUUID(),
                    parentId = UUID.randomUUID(),
                    name = "Brewery Sandbox",
                    assetType = 3,
                    invType = 3,
                    assetId = UUID.randomUUID(),
                    description = "Main build deck",
                )
            session.sendGroupNotice(groupId, "Build Night", "Join us at 6 PM SLT!", landmark)
            val sentNotice =
                sim.activitySignal.awaitValue(what = "GROUP_NOTICE IM") {
                    sim.imsReceived.firstOrNull { it.dialog == ImDialog.GROUP_NOTICE }
                }
            assertEquals(groupId, sentNotice.toAgentId)
            assertEquals("Build Night|Join us at 6 PM SLT!", sentNotice.message)
            assertTrue("Outbound LLSD bucket must stay well below 1024-byte wire limit", sentNotice.binaryBucket.size < 1024)
            val sentBucketMap = Llsd.parseXml(sentNotice.binaryBucket).asLlsdMap()
            assertNotNull("Outbound attachment bucket must parse as LLSD XML map", sentBucketMap)
            assertEquals(landmark.id, sentBucketMap!!["item_id"])
            assertEquals(sim.agent, sentBucketMap["owner_id"])

            // Explicit non-null ownerId on attachment is preserved verbatim in LLSD XML
            val explicitOwnerId = UUID.randomUUID()
            val notecard =
                InventoryItem(
                    id = UUID.randomUUID(),
                    parentId = UUID.randomUUID(),
                    name = "Event Rules",
                    assetType = 7,
                    invType = 7,
                    assetId = UUID.randomUUID(),
                    description = "Rules notecard",
                    ownerId = explicitOwnerId,
                )
            session.sendGroupNotice(groupId, "Rules Update", "Please read the attached notecard.", notecard)
            val sentExplicitOwnerNotice =
                sim.activitySignal.awaitValue(what = "explicit owner GROUP_NOTICE IM") {
                    sim.imsReceived.filter { it.dialog == ImDialog.GROUP_NOTICE }.getOrNull(1)
                }
            val explicitOwnerMap = Llsd.parseXml(sentExplicitOwnerNotice.binaryBucket).asLlsdMap()
            assertNotNull(explicitOwnerMap)
            assertEquals(notecard.id, explicitOwnerMap!!["item_id"])
            assertEquals(explicitOwnerId, explicitOwnerMap["owner_id"])

            // Plain-text group notice without attachment emits an empty binaryBucket
            session.sendGroupNotice(groupId, "Text Only", "No attachment this time.")
            val sentPlainNotice =
                sim.activitySignal.awaitValue(what = "plain GROUP_NOTICE IM") {
                    sim.imsReceived.filter { it.dialog == ImDialog.GROUP_NOTICE }.getOrNull(2)
                }
            assertEquals(groupId, sentPlainNotice.toAgentId)
            assertEquals("Text Only|No attachment this time.", sentPlainNotice.message)
            assertTrue("Plain-text group notice must emit an empty binaryBucket", sentPlainNotice.binaryBucket.isEmpty())

            // Ineligible attachments (links, no-copy, no-transfer) are rejected before sending
            val noticesBeforeRejected = sim.imsReceived.count { it.dialog == ImDialog.GROUP_NOTICE }
            val linkItem = landmark.copy(id = UUID.randomUUID(), assetType = 24)
            val noCopyItem = landmark.copy(id = UUID.randomUUID(), ownerMask = InventoryItem.PERM_TRANSFER)
            val noTransferItem = landmark.copy(id = UUID.randomUUID(), ownerMask = InventoryItem.PERM_COPY)
            val _ = assertThrows(IllegalArgumentException::class.java) {
                session.sendGroupNotice(groupId, "Bad Link", "Should fail", linkItem)
            }
            val _ = assertThrows(IllegalArgumentException::class.java) {
                session.sendGroupNotice(groupId, "No Copy", "Should fail", noCopyItem)
            }
            val _ = assertThrows(IllegalArgumentException::class.java) {
                session.sendGroupNotice(groupId, "No Transfer", "Should fail", noTransferItem)
            }
            assertEquals(noticesBeforeRejected, sim.imsReceived.count { it.dialog == ImDialog.GROUP_NOTICE })

            // 4. Multi-packet GroupMembersReply assembly by RequestID (plus stale RequestID ignored)
            sim.onMembersRequest = { gid, reqId ->
                // Send a stale packet with a different RequestID first (must be ignored)
                sim.send(
                    Outgoing(
                        Msg.GroupMembersReply,
                        WireWriter()
                            .uuid(sim.agent)
                            .uuid(gid)
                            .uuid(UUID.randomUUID())
                            .s32(99)
                            .u8(1)
                            .uuid(UUID.randomUUID())
                            .s32(0)
                            .str1("Online")
                            .u64(0L)
                            .str1("Stale")
                            .bool(false)
                            .toByteArray(),
                        true,
                    ),
                )
                // Chunk 1 of 2 (2 of 3 members)
                sim.send(
                    Outgoing(
                        Msg.GroupMembersReply,
                        WireWriter()
                            .uuid(sim.agent)
                            .uuid(gid)
                            .uuid(reqId)
                            .s32(3)
                            .u8(2)
                            .uuid(ownerId)
                            .s32(0)
                            .str1("Online")
                            .u64(GroupPowers.ALL_POWERS)
                            .str1("Owner")
                            .bool(true)
                            .uuid(member1)
                            .s32(0)
                            .str1("Online")
                            .u64(powers)
                            .str1("Officer")
                            .bool(false)
                            .toByteArray(),
                        true,
                    ),
                )
                // Chunk 2 of 2 (3rd member)
                sim.send(
                    Outgoing(
                        Msg.GroupMembersReply,
                        WireWriter()
                            .uuid(sim.agent)
                            .uuid(gid)
                            .uuid(reqId)
                            .s32(3)
                            .u8(1)
                            .uuid(member2)
                            .s32(0)
                            .str1("04/01/2026")
                            .u64(0L)
                            .str1("Everyone")
                            .bool(false)
                            .toByteArray(),
                        true,
                    ),
                )
            }
            session.requestGroupMembers(groupId)
            val roster =
                session.groupMembers.awaitStateValue(what = "complete group roster") { map ->
                    map[groupId]?.takeIf { it.complete && it.members.size == 3 }
                }
            assertEquals(3, roster.totalCount)
            assertEquals(listOf(ownerId, member1, member2), roster.members.map { it.agentId })

            // 5. GroupRoleDataRequest / Reply
            sim.onRolesRequest = { gid, reqId ->
                sim.send(
                    Outgoing(
                        Msg.GroupRoleDataReply,
                        WireWriter()
                            .uuid(sim.agent)
                            .uuid(gid)
                            .uuid(reqId)
                            .s32(2)
                            .u8(2)
                            .uuid(
                                Messages.NULL_UUID,
                            ).str1("Everyone")
                            .str1("Member")
                            .str1("All members")
                            .u64(0L)
                            .u32(142)
                            .uuid(officerRoleId)
                            .str1("Officers")
                            .str1("Officer")
                            .str1("Staff")
                            .u64(powers)
                            .u32(4)
                            .toByteArray(),
                        true,
                    ),
                )
            }
            session.requestGroupRoles(groupId)
            val roles =
                session.groupRoles.awaitStateValue(what = "group roles") { map ->
                    map[groupId]?.takeIf { it.size == 2 }
                }
            assertEquals("Officers", roles[1].name)

            // 6. Invite member
            session.inviteGroupMember(groupId, inviteeId, officerRoleId)
            val inviteCall = sim.activitySignal.awaitValue(what = "InviteGroupRequest") { sim.inviteCalls.firstOrNull() }
            assertEquals(groupId, inviteCall.groupId)
            assertEquals(listOf(inviteeId to officerRoleId), inviteCall.invites)

            // 7. Eject member
            val ejected = session.ejectGroupMember(groupId, member2)
            assertTrue(ejected)
            assertEquals(1, sim.ejectCalls.size)
            assertEquals(listOf(member2), sim.ejectCalls[0].ejectees)
            val afterEject = session.groupMembers.value[groupId]!!
            assertEquals(2, afterEject.members.size)
            assertFalse(afterEject.members.any { it.agentId == member2 })

            // 8. LeaveGroupReply clears cached roster, roles, and titles
            session.leaveGroup(groupId)
            val _ = session.groups.awaitState(what = "group $groupId removed") { groups -> groups.none { it.id == groupId } }
            assertNull(session.groupMembers.value[groupId])
            assertNull(session.groupRoles.value[groupId])
            assertNull(session.groupTitles.value[groupId])
        } finally {
            val _ = runCatching { session.logout() }
            scope.cancel()
            sim.close()
        }
    }

    @Test
    fun `encodeOutboundGroupNoticeBucket encodes LLSD XML or empty bytes and disconnected sendGroupNotice throws`() {
        val emptyBucket = Messages.encodeOutboundGroupNoticeBucket()
        assertTrue(emptyBucket.isEmpty())

        val itemId = UUID.randomUUID()
        val ownerId = UUID.randomUUID()
        val bucket = Messages.encodeOutboundGroupNoticeBucket(itemId = itemId, ownerId = ownerId)
        assertTrue(bucket.isNotEmpty())
        assertTrue("Encoded LLSD XML bucket must stay well below 1024 bytes", bucket.size < 1024)
        val parsed = Llsd.parseXml(bucket).asLlsdMap()
        assertNotNull(parsed)
        assertEquals(itemId, parsed!!["item_id"])
        assertEquals(ownerId, parsed["owner_id"])

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val dummyHttp =
                object : Http {
                    override suspend fun post(
                        url: String,
                        body: ByteArray,
                        contentType: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ) = HttpResponse(200, ByteArray(0))

                    override suspend fun get(
                        url: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ) = HttpResponse(200, ByteArray(0))
                }
            val disconnectedSession = ViewerSession(dummyHttp, scope)
            val err =
                assertThrows(IllegalStateException::class.java) {
                    disconnectedSession.sendGroupNotice(UUID.randomUUID(), "Offline", "Should fail")
                }
            assertTrue(err.message.orEmpty().contains("Not connected", ignoreCase = true))
        } finally {
            scope.cancel()
        }
    }
}
