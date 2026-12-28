package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.GroupPowers
import app.linkpoint.core.model.ParcelBoundaryOpResult
import app.linkpoint.core.model.ParcelFlags
import app.linkpoint.core.model.ParcelInfo
import app.linkpoint.core.model.ParcelOverlayFlags
import app.linkpoint.core.model.ParcelOverlayGrid
import app.linkpoint.core.model.ParcelSelectionBounds
import app.linkpoint.core.model.canDivideOrJoinParcel
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Incoming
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

class ParcelDivideJoinAndOverlayTest {
    private val selfId = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val otherId = UUID.fromString("22222222-2222-2222-2222-222222222222")
    private val groupId = UUID.fromString("33333333-3333-3333-3333-333333333333")
    private val estateOwnerId = UUID.fromString("55555555-5555-5555-5555-555555555555")

    private fun sampleParcel(
        localId: Int = 12,
        ownerId: UUID? = selfId,
        ownerIsGroup: Boolean = false,
    ) = ParcelInfo(
        localId = localId,
        name = "Meadow Lot",
        description = "Subdividable lot",
        areaSqm = 1024,
        ownerId = ownerId,
        maxPrims = 351,
        totalPrims = 10,
        musicUrl = "",
        mediaUrl = "",
        parcelFlags = ParcelFlags.ALLOW_FLY,
        groupId = if (ownerIsGroup) ownerId else null,
        ownerIsGroup = ownerIsGroup,
        isGroupOwned = ownerIsGroup,
    )

    @Test
    fun parcelDivideSerializesLow211WithExact4mSnappedPayload() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val msg = Messages.parcelDivide(
            agentId = agentId,
            sessionId = sessionId,
            west = 17.2f,
            south = 31.1f,
            east = 62.9f,
            north = 97.4f,
        )

        assertEquals(Msg.ParcelDivide, msg.id)
        assertEquals(211, Msg.ParcelDivide and 0xFFFF)
        assertTrue(msg.reliable)
        assertEquals(48, msg.body.size)

        val reader = WireReader(msg.body)
        assertEquals(agentId, reader.uuid())
        assertEquals(sessionId, reader.uuid())
        assertEquals(16f, reader.f32(), 0f)
        assertEquals(32f, reader.f32(), 0f)
        assertEquals(64f, reader.f32(), 0f)
        assertEquals(96f, reader.f32(), 0f)
        assertEquals(0, reader.remaining)
    }

    @Test
    fun parcelJoinSerializesLow210WithExact4mSnappedPayload() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val msg = Messages.parcelJoin(
            agentId = agentId,
            sessionId = sessionId,
            west = 0f,
            south = 12f,
            east = 128f,
            north = 256f,
        )

        assertEquals(Msg.ParcelJoin, msg.id)
        assertEquals(210, Msg.ParcelJoin and 0xFFFF)
        assertTrue(msg.reliable)
        assertEquals(48, msg.body.size)

        val reader = WireReader(msg.body)
        assertEquals(agentId, reader.uuid())
        assertEquals(sessionId, reader.uuid())
        assertEquals(0f, reader.f32(), 0f)
        assertEquals(12f, reader.f32(), 0f)
        assertEquals(128f, reader.f32(), 0f)
        assertEquals(256f, reader.f32(), 0f)
        assertEquals(0, reader.remaining)
    }

    @Test
    fun parcelPropertiesRequestSerializesMedium11WithExactPayload() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val msg = Messages.parcelPropertiesRequest(
            agentId = agentId,
            sessionId = sessionId,
            sequenceId = 7,
            west = 8f,
            south = 16f,
            east = 40f,
            north = 48f,
            snapSelection = true,
        )

        assertEquals(Msg.ParcelPropertiesRequest, msg.id)
        assertEquals(11, Msg.ParcelPropertiesRequest and 0xFF)
        assertTrue(msg.reliable)
        assertEquals(53, msg.body.size)

        val reader = WireReader(msg.body)
        assertEquals(agentId, reader.uuid())
        assertEquals(sessionId, reader.uuid())
        assertEquals(7, reader.s32())
        assertEquals(8f, reader.f32(), 0f)
        assertEquals(16f, reader.f32(), 0f)
        assertEquals(40f, reader.f32(), 0f)
        assertEquals(48f, reader.f32(), 0f)
        assertTrue(reader.bool())
        assertEquals(0, reader.remaining)
    }

    @Test
    fun parcelOverlayDecodesAndAssemblesFourQuadrantsInto64x64Grid() {
        assertEquals(24, Msg.ParcelOverlay)
        var grid = ParcelOverlayGrid.EMPTY
        assertFalse(grid.isComplete)
        assertFalse(grid.hasAnyData)

        for (seq in 0 until 4) {
            val quadrant = ByteArray(ParcelOverlayGrid.QUADRANT_SIZE)
            // Place a distinct marker at local (col = seq * 10 + 2, row = 3)
            val localRow = 3
            val col = seq * 10 + 2
            val marker = (ParcelOverlayFlags.OWNERSHIP_SELF or ParcelOverlayFlags.WEST_LINE or ParcelOverlayFlags.SOUTH_LINE).toByte()
            quadrant[localRow * 64 + col] = marker

            val body = WireWriter().s32(seq).bin2(quadrant).toByteArray()
            val decoded = Messages.parse(Msg.ParcelOverlay, body) as Incoming.ParcelOverlay
            assertEquals(seq, decoded.sequenceId)
            assertEquals(ParcelOverlayGrid.QUADRANT_SIZE, decoded.data.size)

            grid = grid.withQuadrant(decoded.sequenceId, decoded.data)
        }

        assertTrue(grid.isComplete)
        assertTrue(grid.hasAnyData)
        assertEquals(4L, grid.revision)

        for (seq in 0 until 4) {
            val globalRow = seq * 16 + 3
            val col = seq * 10 + 2
            assertEquals(ParcelOverlayFlags.OWNERSHIP_SELF, grid.ownershipAt(col, globalRow))
            assertTrue(grid.hasWestBorder(col, globalRow))
            assertTrue(grid.hasSouthBorder(col, globalRow))
        }

        // Out-of-range sequence IDs and empty data are ignored
        val unchanged = grid.withQuadrant(4, ByteArray(1024)).withQuadrant(-1, ByteArray(1024)).withQuadrant(0, ByteArray(0))
        assertEquals(grid.revision, unchanged.revision)
    }

    @Test
    fun parcelSelectionBoundsNormalizesSnapsAndRejectsInvalidRanges() {
        val valid = ParcelSelectionBounds.normalizeOrNull(16f, 32f, 48f, 64f)
        assertEquals(ParcelSelectionBounds(16f, 32f, 48f, 64f), valid)
        assertEquals(1024, valid!!.areaSqm)
        assertTrue(valid.isValid())

        // Out of range
        assertNull(ParcelSelectionBounds.normalizeOrNull(-4f, 0f, 16f, 16f))
        assertNull(ParcelSelectionBounds.normalizeOrNull(0f, -1f, 16f, 16f))
        assertNull(ParcelSelectionBounds.normalizeOrNull(0f, 0f, 260f, 16f))
        assertNull(ParcelSelectionBounds.normalizeOrNull(0f, 0f, 16f, 260f))
        assertNull(ParcelSelectionBounds.normalizeOrNull(Float.NaN, 0f, 16f, 16f))

        // Inverted or zero-area
        assertNull(ParcelSelectionBounds.normalizeOrNull(32f, 16f, 16f, 48f))
        assertNull(ParcelSelectionBounds.normalizeOrNull(16f, 48f, 32f, 16f))
        assertNull(ParcelSelectionBounds.normalizeOrNull(16f, 16f, 16f, 32f))
        assertNull(ParcelSelectionBounds.normalizeOrNull(16f, 16f, 32f, 16f))

        // Drag points always snap to at least one 4m x 4m cell
        val singleCell = ParcelSelectionBounds.fromDragPoints(13.1f, 21.4f, 13.8f, 21.9f)
        assertEquals(ParcelSelectionBounds(12f, 20f, 16f, 24f), singleCell)
        assertEquals(16, singleCell.areaSqm)
    }

    @Test
    fun canDivideOrJoinParcelEnforcesOwnershipEstateAndGroupPower() {
        assertEquals(1L shl 15, GroupPowers.GP_LAND_DIVIDE_JOIN)

        val ownedParcel = sampleParcel(ownerId = selfId)
        val otherParcel = sampleParcel(ownerId = otherId)
        val unownedParcel = sampleParcel(ownerId = Messages.NULL_UUID)
        val groupParcel = sampleParcel(ownerId = groupId, ownerIsGroup = true)

        val memberNoPower = GroupInfo(id = groupId, name = "Builders", acceptNotices = true, powers = 0L)
        val officerDivideJoin = GroupInfo(
            id = groupId,
            name = "Builders",
            acceptNotices = true,
            powers = GroupPowers.GP_LAND_DIVIDE_JOIN,
        )
        val officerReleaseOnly = GroupInfo(
            id = groupId,
            name = "Builders",
            acceptNotices = true,
            powers = GroupPowers.GP_LAND_RELEASE,
        )

        assertTrue(canDivideOrJoinParcel(ownedParcel, selfId, emptyList()))
        assertFalse(canDivideOrJoinParcel(otherParcel, selfId, emptyList()))
        assertFalse(canDivideOrJoinParcel(unownedParcel, selfId, emptyList()))
        assertFalse(canDivideOrJoinParcel(ownedParcel, null, emptyList()))

        // Estate owner override
        assertTrue(canDivideOrJoinParcel(otherParcel, estateOwnerId, emptyList(), estateOwnerId = estateOwnerId))

        // Group powers
        assertFalse(canDivideOrJoinParcel(groupParcel, selfId, listOf(memberNoPower)))
        assertFalse(canDivideOrJoinParcel(groupParcel, selfId, listOf(officerReleaseOnly)))
        assertTrue(canDivideOrJoinParcel(groupParcel, selfId, listOf(officerDivideJoin)))

        // Godlike override
        assertTrue(canDivideOrJoinParcel(otherParcel, selfId, emptyList(), isGodlike = true))
    }

    @Test
    fun disconnectedSessionRejectsDivideJoinAndPropertiesRequest() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = createTestViewerSession(UrlConnectionHttp(), scope)
            assertFalse(session.canDivideOrJoinParcel())
            assertEquals(ParcelBoundaryOpResult.Disconnected, session.divideParcel(0f, 0f, 16f, 16f))
            assertEquals(ParcelBoundaryOpResult.Disconnected, session.joinParcel(0f, 0f, 16f, 16f))
            assertFalse(session.requestParcelProperties(0f, 0f, 16f, 16f))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun viewerSessionValidatesAndTransmitsDivideJoinOverlayAndResetsOnDisconnect() = runBlocking {
        FakeSim().use { sim ->
            val eqQueue = ScriptedEventQueue()
            eqQueue.enqueue(
                mapOf(
                    "message" to "ParcelProperties",
                    "body" to mapOf(
                        "ParcelData" to listOf(
                            mapOf(
                                "LocalID" to 42,
                                "Name" to "Meadow Lot",
                                "Desc" to "Owned lot",
                                "Area" to 1024,
                                "OwnerID" to sim.agent,
                                "OwnerIsGroup" to false,
                                "ParcelFlags" to ParcelFlags.ALLOW_FLY.toInt(),
                                "SalePrice" to 0,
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
            val session = createTestViewerSession(http = http, scope = scope)
            session.connect(
                LoginResult(
                    agentId = sim.agent.toString(),
                    sessionId = sessionId.toString(),
                    secureSessionId = "",
                    circuitCode = 102,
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

            val _ = session.parcel.awaitStateValue(what = "parcel 42") { it?.takeIf { p -> p.localId == 42 } }
            assertTrue(session.canDivideOrJoinParcel())

            // Inject all 4 ParcelOverlay quadrants over UDP
            for (seq in 0 until 4) {
                val data = ByteArray(ParcelOverlayGrid.QUADRANT_SIZE) {
                    if (it == 0) (ParcelOverlayFlags.OWNERSHIP_SELF or ParcelOverlayFlags.WEST_LINE).toByte() else 0
                }
                sim.inject(Outgoing(Msg.ParcelOverlay, WireWriter().s32(seq).bin2(data).toByteArray(), false))
            }
            val overlay = session.parcelOverlay.awaitStateValue(what = "complete overlay") {
                it.takeIf { grid -> grid.isComplete }
            }
            assertEquals(ParcelOverlayFlags.OWNERSHIP_SELF, overlay.ownershipAt(0, 0))
            assertTrue(overlay.hasWestBorder(0, 48))

            // Out-of-range and inverted bounds rejected locally without sending UDP
            assertEquals(ParcelBoundaryOpResult.InvalidBounds, session.divideParcel(-4f, 0f, 16f, 16f))
            assertEquals(ParcelBoundaryOpResult.InvalidBounds, session.divideParcel(32f, 0f, 16f, 16f))
            assertEquals(ParcelBoundaryOpResult.InvalidBounds, session.joinParcel(0f, 64f, 16f, 32f))
            assertEquals(ParcelBoundaryOpResult.InvalidBounds, session.joinParcel(0f, 0f, 264f, 16f))
            delay(80)
            assertFalse(sim.received.contains(Msg.ParcelDivide))
            assertFalse(sim.received.contains(Msg.ParcelJoin))

            // Valid subdivide transmits ParcelDivide (Low 211) + ParcelPropertiesRequest (Medium 11)
            val divResult = session.divideParcel(16f, 32f, 48f, 64f)
            assertEquals(ParcelBoundaryOpResult.Sent(ParcelSelectionBounds(16f, 32f, 48f, 64f)), divResult)
            val divBody = sim.awaitPacket(Msg.ParcelDivide)
            val dr = WireReader(divBody)
            assertEquals(sim.agent, dr.uuid())
            assertEquals(sessionId, dr.uuid())
            assertEquals(16f, dr.f32(), 0f)
            assertEquals(32f, dr.f32(), 0f)
            assertEquals(48f, dr.f32(), 0f)
            assertEquals(64f, dr.f32(), 0f)
            assertEquals(0, dr.remaining)

            val propReqBody = sim.awaitPacket(Msg.ParcelPropertiesRequest)
            val pr = WireReader(propReqBody)
            assertEquals(sim.agent, pr.uuid())
            assertEquals(sessionId, pr.uuid())
            assertTrue(pr.s32() >= 1)
            assertEquals(16f, pr.f32(), 0f)
            assertEquals(32f, pr.f32(), 0f)
            assertEquals(48f, pr.f32(), 0f)
            assertEquals(64f, pr.f32(), 0f)
            assertFalse(pr.bool())
            assertEquals(0, pr.remaining)

            // Valid join transmits ParcelJoin (Low 210)
            sim.packets.clear()
            val joinResult = session.joinParcel(0f, 0f, 64f, 64f)
            assertEquals(ParcelBoundaryOpResult.Sent(ParcelSelectionBounds(0f, 0f, 64f, 64f)), joinResult)
            val joinBody = sim.awaitPacket(Msg.ParcelJoin)
            val jr = WireReader(joinBody)
            assertEquals(sim.agent, jr.uuid())
            assertEquals(sessionId, jr.uuid())
            assertEquals(0f, jr.f32(), 0f)
            assertEquals(0f, jr.f32(), 0f)
            assertEquals(64f, jr.f32(), 0f)
            assertEquals(64f, jr.f32(), 0f)
            assertEquals(0, jr.remaining)

            // Switch to parcel owned by someone else -> rejected locally
            sim.packets.clear()
            eqQueue.enqueue(
                mapOf(
                    "message" to "ParcelProperties",
                    "body" to mapOf(
                        "ParcelData" to listOf(
                            mapOf(
                                "LocalID" to 99,
                                "Name" to "Neighbor Lot",
                                "Desc" to "Not ours",
                                "Area" to 512,
                                "OwnerID" to otherId,
                                "OwnerIsGroup" to false,
                                "ParcelFlags" to 0,
                                "SalePrice" to 0,
                            ),
                        ),
                    ),
                ),
            )
            val _ = session.parcel.awaitStateValue(what = "parcel 99") { it?.takeIf { p -> p.localId == 99 } }
            assertFalse(session.canDivideOrJoinParcel())
            assertEquals(ParcelBoundaryOpResult.NotAuthorized, session.divideParcel(0f, 0f, 16f, 16f))
            assertEquals(ParcelBoundaryOpResult.NotAuthorized, session.joinParcel(0f, 0f, 16f, 16f))
            delay(80)
            assertTrue(sim.packets.none { it.first == Msg.ParcelDivide })
            assertTrue(sim.packets.none { it.first == Msg.ParcelJoin })

            // Disconnect resets overlay grid
            session.logout()
            val resetOverlay = session.parcelOverlay.awaitStateValue(what = "reset overlay") {
                it.takeIf { grid -> !grid.hasAnyData }
            }
            assertFalse(resetOverlay.isComplete)

            eqQueue.close()
            scope.cancel()
        }
    }
}
