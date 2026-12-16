package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.GroupPowers
import app.linkpoint.core.model.ParcelFlags
import app.linkpoint.core.model.ParcelInfo
import app.linkpoint.core.model.ParcelSaleValidationResult
import app.linkpoint.core.model.ParcelSaleValidator
import app.linkpoint.core.model.ParcelUpdateFlags
import app.linkpoint.core.model.canReleaseParcel
import app.linkpoint.core.model.canSetParcelSale
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class ParcelSaleAndReleaseTest {
    private val selfId = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val otherId = UUID.fromString("22222222-2222-2222-2222-222222222222")
    private val groupId = UUID.fromString("33333333-3333-3333-3333-333333333333")
    private val buyerId = UUID.fromString("44444444-4444-4444-4444-444444444444")

    private fun sampleParcel(
        localId: Int = 12,
        ownerId: UUID? = selfId,
        ownerIsGroup: Boolean = false,
        flags: Long = ParcelFlags.ALLOW_FLY,
        salePrice: Int = 0,
        authBuyerId: UUID? = null,
    ) = ParcelInfo(
        localId = localId,
        name = "Sunset Cove",
        description = "Waterfront lot",
        areaSqm = 1024,
        ownerId = ownerId,
        maxPrims = 351,
        totalPrims = 142,
        musicUrl = "https://stream.example/sunset",
        mediaUrl = "https://media.example/sunset",
        parcelFlags = flags,
        groupId = if (ownerIsGroup) ownerId else null,
        salePrice = salePrice,
        authBuyerId = authBuyerId,
        ownerIsGroup = ownerIsGroup,
    )

    @Test
    fun parcelReleaseSerializesLow212WithAgentSessionAndLocalId() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val msg = Messages.parcelRelease(agentId, sessionId, localId = 42)

        assertEquals(Msg.ParcelRelease, msg.id)
        assertEquals(212, Msg.ParcelRelease and 0xFFFF)
        assertTrue(msg.reliable)

        val reader = WireReader(msg.body)
        assertEquals(agentId, reader.uuid())
        assertEquals(sessionId, reader.uuid())
        assertEquals(42, reader.s32())
        assertEquals(0, reader.remaining)
    }

    @Test
    fun groupPowersAndParcelUpdateFlagsMatchProtocolBitmasks() {
        assertEquals(1L shl 13, GroupPowers.GP_LAND_RELEASE)
        assertEquals(1L shl 14, GroupPowers.GP_LAND_SET_SALE_INFO)
        assertEquals(
            ParcelUpdateFlags.PARCEL_FLAGS or ParcelUpdateFlags.SALE_PRICE or ParcelUpdateFlags.AUTH_BUYER_ID,
            ParcelUpdateFlags.SALE,
        )
    }

    @Test
    fun canSetParcelSaleAndCanReleaseParcelEnforceOwnershipAndGroupPowers() {
        val ownedParcel = sampleParcel(ownerId = selfId)
        val otherParcel = sampleParcel(ownerId = otherId)
        val unownedParcel = sampleParcel(ownerId = Messages.NULL_UUID)
        val nullOwnerParcel = sampleParcel(ownerId = null)
        val groupParcel = sampleParcel(ownerId = groupId, ownerIsGroup = true)

        val memberNoPower = GroupInfo(id = groupId, name = "Builders", acceptNotices = true, powers = 0L)
        val officerSaleOnly = GroupInfo(
            id = groupId,
            name = "Builders",
            acceptNotices = true,
            powers = GroupPowers.GP_LAND_SET_SALE_INFO,
        )
        val officerReleaseOnly = GroupInfo(
            id = groupId,
            name = "Builders",
            acceptNotices = true,
            powers = GroupPowers.GP_LAND_RELEASE,
        )
        val unrelatedOfficer = GroupInfo(
            id = UUID.randomUUID(),
            name = "Other Group",
            acceptNotices = true,
            powers = GroupPowers.GP_LAND_SET_SALE_INFO or GroupPowers.GP_LAND_RELEASE,
        )

        // Direct ownership
        assertTrue(canSetParcelSale(ownedParcel, selfId, emptyList()))
        assertTrue(canReleaseParcel(ownedParcel, selfId, emptyList()))

        // Non-owner, unowned, null owner, null self
        assertFalse(canSetParcelSale(otherParcel, selfId, emptyList()))
        assertFalse(canReleaseParcel(otherParcel, selfId, emptyList()))
        assertFalse(canSetParcelSale(unownedParcel, selfId, emptyList()))
        assertFalse(canReleaseParcel(unownedParcel, selfId, emptyList()))
        assertFalse(canSetParcelSale(nullOwnerParcel, selfId, emptyList()))
        assertFalse(canReleaseParcel(nullOwnerParcel, selfId, emptyList()))
        assertFalse(canSetParcelSale(ownedParcel, null, emptyList()))
        assertFalse(canReleaseParcel(ownedParcel, null, emptyList()))

        // Group-owned parcel powers
        assertFalse(canSetParcelSale(groupParcel, selfId, listOf(memberNoPower)))
        assertFalse(canReleaseParcel(groupParcel, selfId, listOf(memberNoPower)))
        assertFalse(canSetParcelSale(groupParcel, selfId, listOf(unrelatedOfficer)))
        assertFalse(canReleaseParcel(groupParcel, selfId, listOf(unrelatedOfficer)))

        assertTrue(canSetParcelSale(groupParcel, selfId, listOf(officerSaleOnly)))
        assertFalse(canReleaseParcel(groupParcel, selfId, listOf(officerSaleOnly)))

        assertFalse(canSetParcelSale(groupParcel, selfId, listOf(officerReleaseOnly)))
        assertTrue(canReleaseParcel(groupParcel, selfId, listOf(officerReleaseOnly)))

        // Godlike override
        assertTrue(canSetParcelSale(otherParcel, selfId, emptyList(), isGodlike = true))
        assertTrue(canReleaseParcel(otherParcel, selfId, emptyList(), isGodlike = true))
    }

    @Test
    fun parcelSaleValidatorValidatesPriceBuyerAndFreePublicWarning() {
        val ownedParcel = sampleParcel(ownerId = selfId)
        val otherParcel = sampleParcel(ownerId = otherId)

        assertEquals(2500, ParcelSaleValidator.parseSalePrice("2,500"))
        assertEquals(0, ParcelSaleValidator.parseSalePrice("0"))
        assertNull(ParcelSaleValidator.parseSalePrice("-50"))
        assertNull(ParcelSaleValidator.parseSalePrice("abc"))
        assertNull(ParcelSaleValidator.parseSalePrice(""))

        assertTrue(ParcelSaleValidator.isFreeSaleToAnyone(0, null))
        assertTrue(ParcelSaleValidator.isFreeSaleToAnyone(0, Messages.NULL_UUID))
        assertFalse(ParcelSaleValidator.isFreeSaleToAnyone(0, buyerId))
        assertFalse(ParcelSaleValidator.isFreeSaleToAnyone(100, null))

        assertEquals(
            ParcelSaleValidationResult.NotAuthorized,
            ParcelSaleValidator.validateSale(
                parcel = otherParcel,
                selfId = selfId,
                groups = emptyList(),
                forSale = true,
                salePrice = 1000,
            ),
        )
        assertEquals(
            ParcelSaleValidationResult.InvalidPrice,
            ParcelSaleValidator.validateSale(
                parcel = ownedParcel,
                selfId = selfId,
                groups = emptyList(),
                forSale = true,
                salePrice = -1,
            ),
        )
        assertEquals(
            ParcelSaleValidationResult.MissingAuthorizedBuyer,
            ParcelSaleValidator.validateSale(
                parcel = ownedParcel,
                selfId = selfId,
                groups = emptyList(),
                forSale = true,
                salePrice = 1000,
                specificBuyer = true,
                authBuyerId = null,
            ),
        )
        assertEquals(
            ParcelSaleValidationResult.Valid(salePrice = 0, authBuyerId = null, isFreePublicSale = true),
            ParcelSaleValidator.validateSale(
                parcel = ownedParcel,
                selfId = selfId,
                groups = emptyList(),
                forSale = true,
                salePrice = 0,
                specificBuyer = false,
            ),
        )
        assertEquals(
            ParcelSaleValidationResult.Valid(salePrice = 2500, authBuyerId = buyerId, isFreePublicSale = false),
            ParcelSaleValidator.validateSale(
                parcel = ownedParcel,
                selfId = selfId,
                groups = emptyList(),
                forSale = true,
                salePrice = 2500,
                specificBuyer = true,
                authBuyerId = buyerId,
            ),
        )
    }

    @Test
    fun disconnectedSessionRejectsSetParcelForSaleAndAbandonCurrentParcel() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = ViewerSession(UrlConnectionHttp(), scope)
            assertFalse(session.canSetParcelSale())
            assertFalse(session.canReleaseParcel())
            assertFalse(session.setParcelForSale(forSale = true, salePrice = 1000))
            assertFalse(session.abandonCurrentParcel())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun viewerSessionSetParcelForSaleAndAbandonCurrentParcelTransmitScopedWirePackets() = runBlocking {
        FakeSim().use { sim ->
            val eqQueue = ScriptedEventQueue()
            eqQueue.enqueue(
                mapOf(
                    "message" to "ParcelProperties",
                    "body" to mapOf(
                        "ParcelData" to listOf(
                            mapOf(
                                "LocalID" to 42,
                                "Name" to "Sunset Cove",
                                "Desc" to "Waterfront lot",
                                "Area" to 1024,
                                "OwnerID" to sim.agent,
                                "OwnerIsGroup" to false,
                                "ParcelFlags" to ParcelFlags.ALLOW_FLY.toInt(),
                                "SalePrice" to 0,
                                "MusicURL" to "https://stream.example/sunset",
                                "MediaURL" to "https://media.example/sunset",
                            ),
                        ),
                    ),
                ),
            )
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
                    "http://cap.test/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("EventQueueGet" to "http://cap.test/eq")).toByteArray(),
                    )

                    "http://cap.test/eq" -> eqQueue.pollResponse()

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val sessionId = UUID.randomUUID()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = ViewerSession(http = http, scope = scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            session.connect(
                LoginResult(
                    agentId = sim.agent.toString(),
                    sessionId = sessionId.toString(),
                    secureSessionId = "",
                    circuitCode = 101,
                    simIp = "127.0.0.1",
                    simPort = sim.socket.localPort,
                    seedCapability = "http://cap.test/seed",
                    firstName = "Land",
                    lastName = "Owner",
                    regionX = 256000,
                    regionY = 256256,
                    message = "",
                    buddies = emptyList(),
                    inventoryRootId = null,
                    mfaHash = null,
                    raw = emptyMap(),
                ),
            )

            val loaded = session.parcel.awaitStateValue(what = "parcel 42") { it?.takeIf { p -> p.localId == 42 } }
            assertEquals("Sunset Cove", loaded.name)
            assertTrue(session.canSetParcelSale())
            assertTrue(session.canReleaseParcel())

            // Negative price rejected locally without sending packet
            assertFalse(session.setParcelForSale(forSale = true, salePrice = -100, authBuyerId = null))
            delay(80)
            assertFalse(sim.received.contains(Msg.ParcelPropertiesUpdate))

            // List parcel for sale to a specific resident
            assertTrue(session.setParcelForSale(forSale = true, salePrice = 2500, authBuyerId = buyerId))
            val listBody = sim.awaitPacket(Msg.ParcelPropertiesUpdate)
            val lr = WireReader(listBody)
            assertEquals(sim.agent, lr.uuid())
            assertEquals(sessionId, lr.uuid())
            assertEquals(42, lr.s32())
            assertEquals(ParcelUpdateFlags.SALE, lr.u32())
            assertEquals(ParcelFlags.ALLOW_FLY or ParcelFlags.FOR_SALE, lr.u32())
            assertEquals(2500, lr.s32())
            assertEquals("Sunset Cove", lr.str1())
            assertEquals("Waterfront lot", lr.str1())
            assertEquals("https://stream.example/sunset", lr.str1())
            assertEquals("https://media.example/sunset", lr.str1())
            lr.uuid() // MediaID
            lr.u8() // MediaAutoScale
            lr.uuid() // GroupID
            lr.s32() // PassPrice
            lr.f32() // PassHours
            lr.u8() // Category
            assertEquals(buyerId, lr.uuid()) // AuthBuyerID

            // Cancel parcel sale -> clears FOR_SALE, resets price to 0 and authBuyerId to NULL_UUID
            sim.packets.clear()
            assertTrue(session.setParcelForSale(forSale = false, salePrice = 2500, authBuyerId = buyerId))
            val cancelBody = sim.awaitPacket(Msg.ParcelPropertiesUpdate)
            val cr = WireReader(cancelBody)
            assertEquals(sim.agent, cr.uuid())
            assertEquals(sessionId, cr.uuid())
            assertEquals(42, cr.s32())
            assertEquals(ParcelUpdateFlags.SALE, cr.u32())
            assertEquals(ParcelFlags.ALLOW_FLY, cr.u32())
            assertEquals(0, cr.s32())
            cr.str1() // name
            cr.str1() // desc
            cr.str1() // music
            cr.str1() // media
            cr.uuid() // MediaID
            cr.u8() // MediaAutoScale
            cr.uuid() // GroupID
            cr.s32() // PassPrice
            cr.f32() // PassHours
            cr.u8() // Category
            assertEquals(Messages.NULL_UUID, cr.uuid()) // AuthBuyerID reset

            // Abandon parcel -> transmits ParcelRelease (Low 212)
            assertTrue(session.abandonCurrentParcel())
            val releaseBody = sim.awaitPacket(Msg.ParcelRelease)
            val rr = WireReader(releaseBody)
            assertEquals(sim.agent, rr.uuid())
            assertEquals(sessionId, rr.uuid())
            assertEquals(42, rr.s32())
            assertEquals(0, rr.remaining)

            // Inject group-owned parcel with GP_LAND_SET_SALE_INFO only (cannot release, can sell)
            val groupOwnerId = UUID.randomUUID()
            sim.inject(
                Outgoing(
                    Msg.AgentGroupDataUpdate,
                    WireWriter()
                        .uuid(sim.agent)
                        .u8(1)
                        .uuid(groupOwnerId)
                        .u64(GroupPowers.GP_LAND_SET_SALE_INFO)
                        .bool(true)
                        .uuid(Messages.NULL_UUID)
                        .s32(0)
                        .str1("Land Officers")
                        .toByteArray(),
                    true,
                ),
            )
            val _ = session.groups.awaitState(what = "group officer") { it.any { g -> g.id == groupOwnerId } }
            eqQueue.enqueue(
                mapOf(
                    "message" to "ParcelProperties",
                    "body" to mapOf(
                        "ParcelData" to listOf(
                            mapOf(
                                "LocalID" to 43,
                                "Name" to "Group Plaza",
                                "Desc" to "Group parcel",
                                "Area" to 2048,
                                "OwnerID" to groupOwnerId,
                                "OwnerIsGroup" to true,
                                "ParcelFlags" to 0,
                                "SalePrice" to 0,
                            ),
                        ),
                    ),
                ),
            )
            val _ = session.parcel.awaitStateValue(what = "parcel 43") { it?.takeIf { p -> p.localId == 43 } }
            assertTrue(session.canSetParcelSale())
            assertFalse(session.canReleaseParcel())
            assertFalse(session.abandonCurrentParcel())

            session.logout()
            eqQueue.close()
            scope.cancel()
        }
    }
}
