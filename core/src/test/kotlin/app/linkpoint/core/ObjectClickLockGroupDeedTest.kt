package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.GroupPowers
import app.linkpoint.core.model.ObjectInspectInfo
import app.linkpoint.core.model.ObjectPermissionsLogic
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.ClickAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class ObjectClickLockGroupDeedTest {

    @Test
    fun objectClickActionSerializesExpectedWirePayload() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()

        val out = Messages.objectClickAction(
            agentId = agentId,
            sessionId = sessionId,
            localIds = listOf(101L, 202L),
            clickAction = ClickAction.SIT,
        )

        assertEquals(Msg.ObjectClickAction, out.id)
        assertTrue(out.reliable)
        assertFalse("ObjectClickAction is Unencoded in message_template.msg", out.zeroCoded)

        val r = WireReader(out.body)
        assertEquals(agentId, r.uuid())
        assertEquals(sessionId, r.uuid())
        assertEquals(2, r.u8())
        assertEquals(101L, r.u32())
        assertEquals(ClickAction.SIT, r.u8())
        assertEquals(202L, r.u32())
        assertEquals(ClickAction.SIT, r.u8())
        assertEquals(0, r.remaining)
    }

    @Test
    fun objectClickActionRejectsEmptyOrOversizedLocalIds() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val _ = assertThrows(IllegalArgumentException::class.java) {
            val _ = Messages.objectClickAction(agentId, sessionId, emptyList(), ClickAction.TOUCH)
        }
        val _ = assertThrows(IllegalArgumentException::class.java) {
            val _ = Messages.objectClickAction(agentId, sessionId, (1L..256L).toList(), ClickAction.TOUCH)
        }
    }

    @Test
    fun objectGroupSerializesExpectedWirePayload() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val groupId = UUID.randomUUID()

        val out = Messages.objectGroup(
            agentId = agentId,
            sessionId = sessionId,
            groupId = groupId,
            localIds = listOf(42L, 99L),
        )

        assertEquals(Msg.ObjectGroup, out.id)
        assertTrue(out.reliable)
        assertTrue("ObjectGroup is Zerocoded in message_template.msg", out.zeroCoded)

        val r = WireReader(out.body)
        assertEquals(agentId, r.uuid())
        assertEquals(sessionId, r.uuid())
        assertEquals(groupId, r.uuid())
        assertEquals(2, r.u8())
        assertEquals(42L, r.u32())
        assertEquals(99L, r.u32())
        assertEquals(0, r.remaining)
    }

    @Test
    fun objectOwnerSerializesExpectedWirePayloadForGroupDeed() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val groupId = UUID.randomUUID()

        val out = Messages.objectOwner(
            agentId = agentId,
            sessionId = sessionId,
            ownerId = Messages.NULL_UUID,
            groupId = groupId,
            localIds = listOf(77L),
            override = false,
        )

        assertEquals(Msg.ObjectOwner, out.id)
        assertTrue(out.reliable)
        assertTrue("ObjectOwner is Zerocoded in message_template.msg", out.zeroCoded)

        val r = WireReader(out.body)
        assertEquals(agentId, r.uuid())
        assertEquals(sessionId, r.uuid())
        assertFalse(r.bool())
        assertEquals(Messages.NULL_UUID, r.uuid())
        assertEquals(groupId, r.uuid())
        assertEquals(1, r.u8())
        assertEquals(77L, r.u32())
        assertEquals(0, r.remaining)
    }

    @Test
    fun lockPermissionDerivationAndMaskComputationFollowSecondLifeRules() {
        assertFalse("Unknown ownerMask (0) must not be treated as locked", ObjectPermissionsLogic.isObjectLocked(0L))
        assertFalse("PERM_ALL has PERM_MOVE so it is unlocked", ObjectPermissionsLogic.isObjectLocked(ObjectPermissionsLogic.PERM_ALL))

        val lockedMask = ObjectPermissionsLogic.computeLockOwnerMask(
            ownerMask = ObjectPermissionsLogic.PERM_ALL,
            baseMask = ObjectPermissionsLogic.PERM_ALL,
            locked = true,
        )
        assertTrue(ObjectPermissionsLogic.isObjectLocked(lockedMask))
        assertEquals(0L, lockedMask and ObjectPermissionsLogic.PERM_MOVE)
        assertEquals(0L, lockedMask and ObjectPermissionsLogic.PERM_MODIFY)
        assertTrue((lockedMask and ObjectPermissionsLogic.PERM_COPY) != 0L)
        assertTrue((lockedMask and ObjectPermissionsLogic.PERM_TRANSFER) != 0L)

        // Unlocking restores both MOVE and MODIFY when baseMask allows MODIFY
        val unlockedFull = ObjectPermissionsLogic.computeLockOwnerMask(
            ownerMask = lockedMask,
            baseMask = ObjectPermissionsLogic.PERM_ALL,
            locked = false,
        )
        assertFalse(ObjectPermissionsLogic.isObjectLocked(unlockedFull))
        assertTrue((unlockedFull and ObjectPermissionsLogic.PERM_MOVE) != 0L)
        assertTrue((unlockedFull and ObjectPermissionsLogic.PERM_MODIFY) != 0L)

        // Unlocking a no-modify object restores MOVE without granting MODIFY
        val noModBase = ObjectPermissionsLogic.PERM_MOVE or ObjectPermissionsLogic.PERM_COPY or ObjectPermissionsLogic.PERM_TRANSFER
        val unlockedNoMod = ObjectPermissionsLogic.computeLockOwnerMask(
            ownerMask = ObjectPermissionsLogic.PERM_COPY or ObjectPermissionsLogic.PERM_TRANSFER,
            baseMask = noModBase,
            locked = false,
        )
        assertFalse(ObjectPermissionsLogic.isObjectLocked(unlockedNoMod))
        assertTrue((unlockedNoMod and ObjectPermissionsLogic.PERM_MOVE) != 0L)
        assertEquals(0L, unlockedNoMod and ObjectPermissionsLogic.PERM_MODIFY)
    }

    @Test
    fun deedEligibilityGuardsRequireGroupPowerShareAndTransfer() {
        val objectId = UUID.randomUUID()
        val ownerId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        assertEquals(1L shl 36, GroupPowers.GP_OBJECT_DEED)

        val officerGroup = GroupInfo(
            id = groupId,
            name = "Builders Guild",
            acceptNotices = true,
            powers = GroupPowers.GP_OBJECT_DEED,
        )
        val regularGroup = GroupInfo(
            id = groupId,
            name = "Builders Guild",
            acceptNotices = true,
            powers = GroupPowers.NONE,
        )
        assertTrue(officerGroup.canDeedObjectsToGroup)
        assertFalse(regularGroup.canDeedObjectsToGroup)

        // 1. No inspectInfo or no group assigned
        assertEquals(
            ObjectPermissionsLogic.DeedEligibility.NO_GROUP_ASSIGNED,
            ObjectPermissionsLogic.evaluateDeedEligibility(null, listOf(officerGroup)),
        )
        val noGroup = ObjectInspectInfo(objectId = objectId, ownerId = ownerId, groupId = null)
        assertEquals(
            ObjectPermissionsLogic.DeedEligibility.NO_GROUP_ASSIGNED,
            ObjectPermissionsLogic.evaluateDeedEligibility(noGroup, listOf(officerGroup)),
        )

        // 2. Already group-owned
        val alreadyGroupOwned = ObjectInspectInfo(
            objectId = objectId,
            ownerId = null,
            groupId = groupId,
            ownerMask = ObjectPermissionsLogic.PERM_ALL,
            groupMask = ObjectPermissionsLogic.GROUP_SHARE_MASK,
        )
        assertEquals(
            ObjectPermissionsLogic.DeedEligibility.ALREADY_GROUP_OWNED,
            ObjectPermissionsLogic.evaluateDeedEligibility(alreadyGroupOwned, listOf(officerGroup)),
        )

        // 3. Missing GP_OBJECT_DEED power
        val sharedTransferable = ObjectInspectInfo(
            objectId = objectId,
            ownerId = ownerId,
            groupId = groupId,
            ownerMask = ObjectPermissionsLogic.PERM_ALL,
            groupMask = ObjectPermissionsLogic.GROUP_SHARE_MASK,
        )
        assertEquals(
            ObjectPermissionsLogic.DeedEligibility.MISSING_GROUP_DEED_POWER,
            ObjectPermissionsLogic.evaluateDeedEligibility(sharedTransferable, listOf(regularGroup)),
        )

        // 4. Not shared with group
        val notShared = sharedTransferable.copy(groupMask = 0L)
        assertEquals(
            ObjectPermissionsLogic.DeedEligibility.NOT_SHARED_WITH_GROUP,
            ObjectPermissionsLogic.evaluateDeedEligibility(notShared, listOf(officerGroup)),
        )

        // 5. No transfer permission
        val noTransfer = sharedTransferable.copy(
            ownerMask = ObjectPermissionsLogic.PERM_MOVE or ObjectPermissionsLogic.PERM_MODIFY or ObjectPermissionsLogic.PERM_COPY,
        )
        assertEquals(
            ObjectPermissionsLogic.DeedEligibility.NO_TRANSFER_PERMISSION,
            ObjectPermissionsLogic.evaluateDeedEligibility(noTransfer, listOf(officerGroup)),
        )

        // 6. All guards satisfied -> eligible
        assertEquals(
            ObjectPermissionsLogic.DeedEligibility.ELIGIBLE,
            ObjectPermissionsLogic.evaluateDeedEligibility(sharedTransferable, listOf(officerGroup)),
        )
        assertTrue(ObjectPermissionsLogic.canDeedObjectToGroup(sharedTransferable, listOf(officerGroup)))
    }

    private fun loginResult(sim: FakeSim) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 99,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "",
        firstName = "Builder",
        lastName = "One",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = null,
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun buildObjectPropertiesPacket(
        objectId: UUID,
        ownerId: UUID,
        groupId: UUID,
        ownerMask: Long,
        groupMask: Long,
        name: String = "Chair",
    ): Outgoing {
        val w = WireWriter()
            .u8(1)
            .uuid(objectId)
            .uuid(ownerId) // CreatorID
            .uuid(ownerId) // OwnerID
            .uuid(groupId) // GroupID
            .u64(1L) // CreationDate
            .u32(ObjectPermissionsLogic.PERM_ALL) // BaseMask
            .u32(ownerMask) // OwnerMask
            .u32(groupMask) // GroupMask
            .u32(0L) // EveryoneMask
            .u32(ObjectPermissionsLogic.PERM_COPY or ObjectPermissionsLogic.PERM_TRANSFER) // NextOwnerMask
            .s32(0) // OwnershipCost
            .u8(0) // SaleType
            .s32(0) // SalePrice
            .u8(0).u8(0).u8(0) // AggregatePerms
            .u32(0L) // Category
            .s16(0) // InventorySerial
            .uuid(Messages.NULL_UUID) // ItemID
            .uuid(Messages.NULL_UUID) // FolderID
            .uuid(Messages.NULL_UUID) // FromTaskID
            .uuid(Messages.NULL_UUID) // LastOwnerID
            .str1(name)
            .str1("Test prim")
            .str1("")
            .str1("")
            .bin1(ByteArray(0))
        return Outgoing(Msg.ObjectProperties, w.toByteArray(), true)
    }

    @Test
    fun viewerSessionSendsClickActionLockGroupAndDeedAndUpdatesLocalState() = runBlocking {
        val objId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        val localId = 5L
        FakeSim().use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val http = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
            val session = createTestViewerSession(http, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim))
                val _ = session.scene.awaitObject(localId)
                session.scene.updateObjectLocal(localId) { it.copy(fullId = objId) }

                // Seed initial ObjectProperties owned by the agent
                sim.inject(
                    buildObjectPropertiesPacket(
                        objectId = objId,
                        ownerId = sim.agent,
                        groupId = Messages.NULL_UUID,
                        ownerMask = ObjectPermissionsLogic.PERM_ALL,
                        groupMask = 0L,
                    ),
                )
                val _ = session.objectProperties.awaitStateValue(what = "initial ObjectProperties") { it[objId] }

                // 1. Click Action -> Pay
                session.updateObjectClickAction(localId, ClickAction.PAY)
                assertEquals(ClickAction.PAY, session.scene.get(localId)?.clickAction)
                val clickPkt = sim.activityVersion.awaitStateValue(what = "ObjectClickAction packet") {
                    sim.packets.firstOrNull { it.first == Msg.ObjectClickAction }
                }
                val cr = WireReader(clickPkt.second)
                assertEquals(sim.agent, cr.uuid())
                val _ = cr.uuid() // sessionId
                assertEquals(1, cr.u8())
                assertEquals(localId, cr.u32())
                assertEquals(ClickAction.PAY, cr.u8())

                // 2. Lock object via FIELD_OWNER
                val lockedMask = ObjectPermissionsLogic.computeLockOwnerMask(
                    ownerMask = ObjectPermissionsLogic.PERM_ALL,
                    baseMask = ObjectPermissionsLogic.PERM_ALL,
                    locked = true,
                )
                session.setObjectPermissionMask(
                    localId = localId,
                    field = ObjectPermissionsLogic.FIELD_OWNER,
                    newMask = lockedMask,
                    previousMask = ObjectPermissionsLogic.PERM_ALL,
                )
                assertTrue(ObjectPermissionsLogic.isObjectLocked(session.objectProperties.value[objId]?.ownerMask ?: 0L))
                val permPkt = sim.activityVersion.awaitStateValue(what = "ObjectPermissions packet") {
                    sim.packets.firstOrNull { it.first == Msg.ObjectPermissions }
                }
                val pr = WireReader(permPkt.second)
                assertEquals(sim.agent, pr.uuid())
                val _ = pr.uuid() // sessionId
                assertFalse(pr.bool()) // Override
                assertEquals(1, pr.u8())
                assertEquals(localId, pr.u32())
                assertEquals(ObjectPermissionsLogic.FIELD_OWNER, pr.u8())
                assertEquals(0, pr.u8()) // Set = false (clear MOVE | MODIFY)
                assertEquals(ObjectPermissionsLogic.LOCK_MASK, pr.u32())

                // 3. Assign Group -> ObjectGroup
                session.setObjectGroup(localId, groupId)
                assertEquals(groupId, session.objectProperties.value[objId]?.groupId)
                val groupPkt = sim.activityVersion.awaitStateValue(what = "ObjectGroup packet") {
                    sim.packets.firstOrNull { it.first == Msg.ObjectGroup }
                }
                val gr = WireReader(groupPkt.second)
                assertEquals(sim.agent, gr.uuid())
                val _ = gr.uuid() // sessionId
                assertEquals(groupId, gr.uuid())
                assertEquals(1, gr.u8())
                assertEquals(localId, gr.u32())

                // 4. Deed to Group -> ObjectOwner (OwnerID = NULL_UUID, GroupID = groupId)
                session.deedObjectToGroup(localId, groupId)
                assertNull(session.objectProperties.value[objId]?.ownerId)
                assertEquals(groupId, session.objectProperties.value[objId]?.groupId)
                assertTrue(objId in session.groupOwnedObjects.value)
                val ownerPkt = sim.activityVersion.awaitStateValue(what = "ObjectOwner packet") {
                    sim.packets.firstOrNull { it.first == Msg.ObjectOwner }
                }
                val or = WireReader(ownerPkt.second)
                assertEquals(sim.agent, or.uuid())
                val _ = or.uuid() // sessionId
                assertFalse(or.bool()) // Override
                assertEquals(Messages.NULL_UUID, or.uuid())
                assertEquals(groupId, or.uuid())
                assertEquals(1, or.u8())
                assertEquals(localId, or.u32())

                // 5. Verify simulator ObjectProperties reply with OwnerID = NULL_UUID preserves group-owned state
                sim.inject(
                    buildObjectPropertiesPacket(
                        objectId = objId,
                        ownerId = Messages.NULL_UUID,
                        groupId = groupId,
                        ownerMask = ObjectPermissionsLogic.PERM_ALL,
                        groupMask = ObjectPermissionsLogic.GROUP_SHARE_MASK,
                    ),
                )
                val _ = session.objectProperties.awaitStateValue(what = "group-owned ObjectProperties") { map ->
                    map[objId]?.takeIf { it.ownerId == null && it.groupId == groupId && it.groupMask == ObjectPermissionsLogic.GROUP_SHARE_MASK }
                }
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }
}
