package app.linkpoint.core

import app.linkpoint.core.model.ParcelFlags
import app.linkpoint.core.model.ParcelLandingType
import app.linkpoint.core.model.ParcelUpdateFlags
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class ParcelObjectsAndScopedUpdateTest {
    private val agentId = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val sessionId = UUID.fromString("22222222-2222-2222-2222-222222222222")
    private val ownerA = UUID.fromString("33333333-3333-3333-3333-333333333333")
    private val groupB = UUID.fromString("44444444-4444-4444-4444-444444444444")

    @Test
    fun parcelObjectOwnersReplyDecodesWithDataExtendedTimestamps() {
        val body =
            WireWriter()
                .apply {
                    u8(2)
                    uuid(ownerA)
                    bool(false)
                    s32(27)
                    bool(true)
                    uuid(groupB)
                    bool(true)
                    s32(14)
                    bool(false)
                    // DataExtended block
                    u8(2)
                    u32(1_700_000_100L)
                    u32(1_700_000_200L)
                }.toByteArray()

        val decoded = Messages.parse(Msg.ParcelObjectOwnersReply, body) as Incoming.ParcelObjectOwnersReply
        assertEquals(2, decoded.owners.size)

        assertEquals(ownerA, decoded.owners[0].ownerId)
        assertFalse(decoded.owners[0].isGroupOwned)
        assertEquals(27, decoded.owners[0].count)
        assertTrue(decoded.owners[0].onlineStatus)
        assertEquals(1_700_000_100L, decoded.owners[0].timestamp)

        assertEquals(groupB, decoded.owners[1].ownerId)
        assertTrue(decoded.owners[1].isGroupOwned)
        assertEquals(14, decoded.owners[1].count)
        assertFalse(decoded.owners[1].onlineStatus)
        assertEquals(1_700_000_200L, decoded.owners[1].timestamp)
    }

    @Test
    fun parcelObjectOwnersReplyToleratesMissingDataExtendedBlockOnOpenSim() {
        val body =
            WireWriter()
                .apply {
                    u8(1)
                    uuid(ownerA)
                    bool(false)
                    s32(9)
                    bool(false)
                }.toByteArray()

        val decoded = Messages.parse(Msg.ParcelObjectOwnersReply, body) as Incoming.ParcelObjectOwnersReply
        assertEquals(1, decoded.owners.size)
        assertEquals(ownerA, decoded.owners[0].ownerId)
        assertEquals(9, decoded.owners[0].count)
        assertEquals(0L, decoded.owners[0].timestamp)
    }

    @Test
    fun parcelObjectOwnersRequestAndSetOtherCleanTimeEncodeExpectedWirePayloads() {
        val ownersReq = Messages.parcelObjectOwnersRequest(agentId, sessionId, localId = 42)
        assertEquals(Msg.ParcelObjectOwnersRequest, ownersReq.id)
        assertTrue(ownersReq.reliable)
        assertTrue(ownersReq.zeroCoded)
        val reqReader = WireReader(ownersReq.body)
        assertEquals(agentId, reqReader.uuid())
        assertEquals(sessionId, reqReader.uuid())
        assertEquals(42, reqReader.s32())
        assertEquals(0, reqReader.remaining)

        val cleanTimeMsg = Messages.parcelSetOtherCleanTime(agentId, sessionId, localId = 42, otherCleanTime = 15)
        assertEquals(Msg.ParcelSetOtherCleanTime, cleanTimeMsg.id)
        assertTrue(cleanTimeMsg.reliable)
        assertTrue(cleanTimeMsg.zeroCoded)
        val cleanReader = WireReader(cleanTimeMsg.body)
        assertEquals(agentId, cleanReader.uuid())
        assertEquals(sessionId, cleanReader.uuid())
        assertEquals(42, cleanReader.s32())
        assertEquals(15, cleanReader.s32())
        assertEquals(0, cleanReader.remaining)

        val clampedMsg = Messages.parcelSetOtherCleanTime(agentId, sessionId, localId = 42, otherCleanTime = -5)
        val clampedReader = WireReader(clampedMsg.body)
        clampedReader.uuid()
        clampedReader.uuid()
        clampedReader.s32()
        assertEquals(0, clampedReader.s32())
    }

    @Test
    fun parcelPropertiesUpdatePreservesLandingCoordinatesAndScopedUpdateFlags() {
        val landingPos = Vec3(128.5f, 96.25f, 24.75f)
        val landingLook = Vec3(0.5f, 0.866f, 0f)
        val msg =
            Messages.parcelPropertiesUpdate(
                agentId = agentId,
                sessionId = sessionId,
                localId = 7,
                updateFlags = ParcelUpdateFlags.GENERAL,
                parcelFlags = ParcelFlags.ALLOW_FLY,
                salePrice = 250,
                name = "Gallery",
                description = "Art showcase",
                musicUrl = "https://stream.example/radio",
                mediaUrl = "https://media.example/video",
                landingType = ParcelLandingType.LANDING_POINT.code,
                userLocation = landingPos,
                userLookAt = landingLook,
            )

        assertEquals(Msg.ParcelPropertiesUpdate, msg.id)
        val r = WireReader(msg.body)
        assertEquals(agentId, r.uuid())
        assertEquals(sessionId, r.uuid())
        assertEquals(7, r.s32())
        assertEquals(ParcelUpdateFlags.GENERAL, r.u32())
        assertEquals(ParcelFlags.ALLOW_FLY, r.u32())
        assertEquals(250, r.s32())
        assertEquals("Gallery", r.str1())
        assertEquals("Art showcase", r.str1())
        assertEquals("https://stream.example/radio", r.str1())
        assertEquals("https://media.example/video", r.str1())
        r.uuid() // MediaID
        r.u8() // MediaAutoScale
        r.uuid() // GroupID
        r.s32() // PassPrice
        r.f32() // PassHours
        r.u8() // Category
        r.uuid() // AuthBuyerID
        r.uuid() // SnapshotID
        val encodedLoc = r.vec3()
        val encodedLook = r.vec3()
        val encodedLandingType = r.u8()
        assertEquals(landingPos.x, encodedLoc[0], 0.0001f)
        assertEquals(landingPos.y, encodedLoc[1], 0.0001f)
        assertEquals(landingPos.z, encodedLoc[2], 0.0001f)
        assertEquals(landingLook.x, encodedLook[0], 0.0001f)
        assertEquals(landingLook.y, encodedLook[1], 0.0001f)
        assertEquals(landingLook.z, encodedLook[2], 0.0001f)
        assertEquals(ParcelLandingType.LANDING_POINT.code, encodedLandingType)
    }

    @Test
    fun parcelUpdateFlagsAreScopedPerSectionAndLandingTypesMapCleanly() {
        // General updates never touch landing fields or permission flags.
        assertEquals(0L, ParcelUpdateFlags.GENERAL and ParcelUpdateFlags.LANDING)
        assertEquals(0L, ParcelUpdateFlags.GENERAL and ParcelUpdateFlags.PARCEL_FLAGS)

        // Permission flag updates never touch landing fields or General text fields.
        assertEquals(0L, ParcelUpdateFlags.OPTIONS_FLAGS and ParcelUpdateFlags.LANDING)
        assertEquals(0L, ParcelUpdateFlags.OPTIONS_FLAGS and ParcelUpdateFlags.GENERAL)

        // Landing updates cover UserLocation, UserLookAt, and LandingType only.
        assertEquals(
            ParcelUpdateFlags.USER_LOCATION or ParcelUpdateFlags.USER_LOOK_AT or ParcelUpdateFlags.LANDING_TYPE,
            ParcelUpdateFlags.LANDING,
        )
        assertEquals(0L, ParcelUpdateFlags.LANDING and ParcelUpdateFlags.GENERAL)

        // Access updates cover ParcelFlags, PassPrice, and PassHours only.
        assertEquals(
            ParcelUpdateFlags.PARCEL_FLAGS or ParcelUpdateFlags.PASS_PRICE or ParcelUpdateFlags.PASS_HOURS,
            ParcelUpdateFlags.ACCESS,
        )
        assertEquals(0L, ParcelUpdateFlags.ACCESS and ParcelUpdateFlags.GENERAL)
        assertEquals(0L, ParcelUpdateFlags.ACCESS and ParcelUpdateFlags.LANDING)
        assertEquals(0L, ParcelUpdateFlags.ACCESS and ParcelUpdateFlags.SALE_PRICE)

        assertEquals(ParcelLandingType.NONE, ParcelLandingType.fromCode(0))
        assertEquals(ParcelLandingType.LANDING_POINT, ParcelLandingType.fromCode(1))
        assertEquals(ParcelLandingType.DIRECT, ParcelLandingType.fromCode(2))
        assertEquals(ParcelLandingType.NONE, ParcelLandingType.fromCode(99))
    }

    @Test
    fun parcelUpdateFlagsPassIsScopedToPassFieldsOnly() {
        assertEquals(
            ParcelUpdateFlags.PARCEL_FLAGS or ParcelUpdateFlags.PASS_PRICE or ParcelUpdateFlags.PASS_HOURS,
            ParcelUpdateFlags.PASS,
        )
        assertEquals(0L, ParcelUpdateFlags.PASS and ParcelUpdateFlags.GENERAL)
        assertEquals(0L, ParcelUpdateFlags.PASS and ParcelUpdateFlags.LANDING)
        assertEquals(0L, ParcelUpdateFlags.PASS and ParcelUpdateFlags.SALE_PRICE)
        assertEquals(0L, ParcelUpdateFlags.PASS and ParcelUpdateFlags.AUTH_BUYER_ID)
    }

    @Test
    fun parcelPropertiesUpdateEncodesScopedAccessFlagsAndTimedPassFields() {
        val accessFlags =
            ParcelFlags.USE_ACCESS_GROUP or
                ParcelFlags.USE_PASS_LIST or
                ParcelFlags.ALLOW_TERRAFORM or
                ParcelFlags.ALLOW_GROUP_OBJECT_ENTRY or
                ParcelFlags.SHOW_DIRECTORY
        val msg =
            Messages.parcelPropertiesUpdate(
                agentId = agentId,
                sessionId = sessionId,
                localId = 19,
                updateFlags = ParcelUpdateFlags.ACCESS,
                parcelFlags = accessFlags,
                salePrice = 0,
                name = "Venue",
                description = "Members and pass holders",
                musicUrl = "",
                mediaUrl = "",
                groupId = groupB,
                passPrice = 75,
                passHours = 2.5f,
            )

        assertEquals(Msg.ParcelPropertiesUpdate, msg.id)
        val r = WireReader(msg.body)
        assertEquals(agentId, r.uuid())
        assertEquals(sessionId, r.uuid())
        assertEquals(19, r.s32())
        assertEquals(ParcelUpdateFlags.ACCESS, r.u32())
        assertEquals(accessFlags, r.u32())
        assertEquals(0, r.s32()) // SalePrice
        assertEquals("Venue", r.str1())
        assertEquals("Members and pass holders", r.str1())
        assertEquals("", r.str1()) // MusicURL
        assertEquals("", r.str1()) // MediaURL
        r.uuid() // MediaID
        r.u8() // MediaAutoScale
        assertEquals(groupB, r.uuid()) // GroupID
        assertEquals(75, r.s32()) // PassPrice
        assertEquals(2.5f, r.f32(), 0.0001f) // PassHours
    }

    @Test
    fun parcelPropertiesUpdateEncodesScopedPassSellingFields() {
        val msg =
            Messages.parcelPropertiesUpdate(
                agentId = agentId,
                sessionId = sessionId,
                localId = 19,
                updateFlags = ParcelUpdateFlags.PASS,
                parcelFlags = ParcelFlags.ALLOW_FLY or ParcelFlags.USE_PASS_LIST,
                salePrice = 0,
                name = "Pass Parcel",
                description = "Timed access",
                musicUrl = "",
                mediaUrl = "",
                passPrice = 75,
                passHours = 2.5f,
            )

        assertEquals(Msg.ParcelPropertiesUpdate, msg.id)
        val r = WireReader(msg.body)
        assertEquals(agentId, r.uuid())
        assertEquals(sessionId, r.uuid())
        assertEquals(19, r.s32())
        assertEquals(ParcelUpdateFlags.PASS, r.u32())
        assertEquals(ParcelFlags.ALLOW_FLY or ParcelFlags.USE_PASS_LIST, r.u32())
        assertEquals(0, r.s32()) // SalePrice
        assertEquals("Pass Parcel", r.str1())
        assertEquals("Timed access", r.str1())
        assertEquals("", r.str1())
        assertEquals("", r.str1())
        r.uuid() // MediaID
        r.u8() // MediaAutoScale
        r.uuid() // GroupID
        assertEquals(75, r.s32()) // PassPrice
        assertEquals(2.5f, r.f32(), 0.0001f) // PassHours
    }

    @Test
    fun parcelReturnObjectsEncodesSelectedOwnerListWithRtList() {
        val msg = Messages.parcelReturnObjects(agentId, sessionId, localId = 12, returnType = 16L, ownerIds = listOf(ownerA, groupB))
        assertEquals(Msg.ParcelReturnObjects, msg.id)
        val r = WireReader(msg.body)
        assertEquals(agentId, r.uuid())
        assertEquals(sessionId, r.uuid())
        assertEquals(12, r.s32())
        assertEquals(16L, r.u32())
        assertEquals(2, r.u8())
        assertEquals(ownerA, r.uuid())
        assertEquals(groupB, r.uuid())
        assertEquals(0, r.u8()) // TaskIDs
    }

    @Test
    fun viewerSessionRejectsUnauthorizedAutoReturnAndSelectiveObjectReturn() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = ViewerSession(UrlConnectionHttp(), scope)
            assertFalse(session.setParcelAutoReturn(15))
            assertFalse(session.returnParcelObjects(16L, listOf(ownerA)))
            assertTrue(session.parcelObjectOwners.value.isEmpty())
        } finally {
            scope.cancel()
        }
    }
}
