package app.linkpoint.core

import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.ParcelGroupPowers
import app.linkpoint.core.model.ParcelInfo
import app.linkpoint.core.model.canManageParcel
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class ParcelPermissionsAndSyncTest {
    private val selfId = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val otherId = UUID.fromString("22222222-2222-2222-2222-222222222222")
    private val groupId = UUID.fromString("33333333-3333-3333-3333-333333333333")
    private val zeroId = UUID(0L, 0L)

    private fun sampleParcel(
        localId: Int,
        name: String,
        ownerId: UUID?,
        groupId: UUID? = null,
    ) = ParcelInfo(
        localId = localId,
        name = name,
        description = "",
        areaSqm = 512,
        ownerId = ownerId,
        maxPrims = 117,
        totalPrims = 10,
        musicUrl = "",
        mediaUrl = "",
        groupId = groupId,
    )

    @Test
    fun canManageParcelAllowsOwnerAndDeniesVisitor() {
        val ownedParcel = sampleParcel(localId = 1, name = "My Land", ownerId = selfId)
        val visitorParcel = sampleParcel(localId = 2, name = "Someone Else's Land", ownerId = otherId)
        val publicParcel = sampleParcel(localId = 3, name = "Public Land", ownerId = zeroId)
        val nullOwnerParcel = sampleParcel(localId = 4, name = "Unowned", ownerId = null)

        assertTrue(canManageParcel(ownedParcel, selfId, emptyList()))
        assertFalse(canManageParcel(visitorParcel, selfId, emptyList()))
        assertFalse(canManageParcel(publicParcel, selfId, emptyList()))
        assertFalse(canManageParcel(nullOwnerParcel, selfId, emptyList()))
        assertFalse(canManageParcel(ownedParcel, null, emptyList()))
    }

    @Test
    fun canManageParcelChecksGroupPowersForGroupDeededLand() {
        val groupParcel =
            sampleParcel(
                localId = 5,
                name = "Group HQ",
                ownerId = groupId,
                groupId = groupId,
            )

        val memberWithoutPowers = GroupInfo(id = groupId, name = "Builders", acceptNotices = true, powers = 0L)
        val officerWithChangeIdentity =
            GroupInfo(
                id = groupId,
                name = "Builders",
                acceptNotices = true,
                powers = ParcelGroupPowers.LAND_CHANGE_IDENTITY,
            )
        val officerWithReturnObjects =
            GroupInfo(
                id = groupId,
                name = "Builders",
                acceptNotices = true,
                powers = ParcelGroupPowers.LAND_RETURN_GROUP_OWNED,
            )
        val unrelatedGroupOfficer =
            GroupInfo(
                id = UUID.randomUUID(),
                name = "Other Group",
                acceptNotices = true,
                powers = ParcelGroupPowers.MANAGE_PARCEL_MASK,
            )

        assertFalse(canManageParcel(groupParcel, selfId, emptyList()))
        assertFalse(canManageParcel(groupParcel, selfId, listOf(memberWithoutPowers)))
        assertFalse(canManageParcel(groupParcel, selfId, listOf(unrelatedGroupOfficer)))
        assertTrue(canManageParcel(groupParcel, selfId, listOf(officerWithChangeIdentity)))
        assertTrue(canManageParcel(groupParcel, selfId, listOf(officerWithReturnObjects)))
    }

    @Test
    fun parcelGroupPowerBitsMatchOfficialRolesConstants() {
        // Official roles_constants.h GP_LAND_* bit positions; raw wire
        // bits, not the constants under test, so a shift cannot self-pass.
        assertEquals(1L shl 18, ParcelGroupPowers.LAND_CHANGE_IDENTITY)
        assertEquals(1L shl 19, ParcelGroupPowers.LAND_SET_LANDING_POINT)
        assertEquals(1L shl 20, ParcelGroupPowers.LAND_CHANGE_MEDIA)
        assertEquals(1L shl 21, ParcelGroupPowers.LAND_EDIT)
        assertEquals(1L shl 22, ParcelGroupPowers.LAND_OPTIONS)
        assertEquals(1L shl 23, ParcelGroupPowers.LAND_ALLOW_EDIT_LAND)
        assertEquals(1L shl 24, ParcelGroupPowers.LAND_ALLOW_FLY)
        assertEquals(1L shl 25, ParcelGroupPowers.LAND_ALLOW_CREATE)
        assertEquals(1L shl 26, ParcelGroupPowers.LAND_ALLOW_LANDMARK)
        assertEquals(1L shl 28, ParcelGroupPowers.LAND_ALLOW_SET_HOME)
        assertEquals(1L shl 29, ParcelGroupPowers.LAND_MANAGE_ALLOWED)
        assertEquals(1L shl 30, ParcelGroupPowers.LAND_MANAGE_BANNED)
        assertEquals(1L shl 31, ParcelGroupPowers.LAND_MANAGE_PASSES)
        assertEquals(1L shl 32, ParcelGroupPowers.LAND_ADMIN)
        assertEquals(1L shl 33, ParcelGroupPowers.LAND_RETURN_GROUP_SET)
        assertEquals(1L shl 34, ParcelGroupPowers.LAND_RETURN_NON_GROUP)
        assertEquals(1L shl 37, ParcelGroupPowers.SESSION_MODERATOR)
        assertEquals(1L shl 48, ParcelGroupPowers.LAND_RETURN_GROUP_OWNED)
        // The old shifted bits (15-17 divide/find/sale-info territory)
        // must not read as parcel-management power.
        val groupParcel =
            sampleParcel(localId = 7, name = "Group HQ", ownerId = groupId, groupId = groupId)
        for (bit in listOf(15, 16, 17, 27)) {
            val member =
                GroupInfo(id = groupId, name = "Builders", acceptNotices = true, powers = 1L shl bit)
            assertFalse("bit $bit", canManageParcel(groupParcel, selfId, listOf(member)))
        }
        val bannedManager =
            GroupInfo(id = groupId, name = "Builders", acceptNotices = true, powers = 1L shl 30)
        assertTrue(canManageParcel(groupParcel, selfId, listOf(bannedManager)))
    }

    @Test
    fun canManageParcelAllowsEstateOwnerAndGodlikeSessions() {
        val visitorParcel = sampleParcel(localId = 6, name = "Tenant Parcel", ownerId = otherId)

        assertTrue(canManageParcel(visitorParcel, selfId, emptyList(), estateOwnerId = selfId))
        assertFalse(canManageParcel(visitorParcel, selfId, emptyList(), estateOwnerId = otherId))
        assertTrue(canManageParcel(visitorParcel, selfId, emptyList(), isGodlike = true))
    }

    @Test
    fun agentGroupDataUpdateDecodesGroupPowers() {
        val expectedPowers = ParcelGroupPowers.LAND_CHANGE_IDENTITY or ParcelGroupPowers.LAND_RETURN_GROUP_OWNED
        val body =
            WireWriter()
                .apply {
                    uuid(selfId)
                    u8(1)
                    uuid(groupId)
                    u64(expectedPowers)
                    bool(true)
                    uuid(zeroId)
                    s32(42)
                    str1("Parcel Officers")
                }.toByteArray()

        val decoded = Messages.parse(Msg.AgentGroupDataUpdate, body) as Incoming.AgentGroupData
        assertEquals(selfId, decoded.agentId)
        assertEquals(1, decoded.groups.size)
        assertEquals(groupId, decoded.groups[0].id)
        assertEquals("Parcel Officers", decoded.groups[0].name)
        assertEquals(expectedPowers, decoded.groups[0].powers)
    }

    @Test
    fun viewerSessionRejectsUnauthorizedParcelMutationsAndKeepsStateClean() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = ViewerSession(UrlConnectionHttp(), scope)
            assertEquals(0L, session.parcelPropertiesRevision.value)
            assertFalse(session.canManageParcel())
            assertFalse(session.updateParcelProperties("Hacked", "Desc", "", "", 0L))
            assertFalse(session.updateParcelAccessList(false, emptyList()))
            assertFalse(session.returnParcelObjects(8L))
            assertFalse(session.returnParcelObjects(4L))
            assertEquals(null, session.parcel.value)
            assertEquals(0L, session.parcelPropertiesRevision.value)
        } finally {
            scope.cancel()
        }
    }
}
