package app.linkpoint.core

import app.linkpoint.core.login.Buddy
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.FriendRights
import app.linkpoint.core.model.TrackedFriendLocation
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.tools.MapTiles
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
import java.util.UUID

class FindAgentFriendMapTrackingTest {
    private val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }

    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun login(sim: FakeSim, buddies: List<Buddy> = emptyList()) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 99,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "",
        firstName = "Test",
        lastName = "Resident",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = buddies,
        inventoryRootId = null,
        mfaHash = null,
        raw = emptyMap(),
    )

    @Test
    fun findAgentRequestWireEncodingMatchesMessageTemplate() {
        val hunter = UUID.randomUUID()
        val prey = UUID.randomUUID()

        val outgoing = Messages.findAgent(hunter, prey)
        assertEquals((0xFFFF0000L or 256L).toInt(), Msg.FindAgent)
        assertEquals(Msg.FindAgent, outgoing.id)
        assertTrue(outgoing.reliable)
        assertFalse(outgoing.zeroCoded)

        val reader = WireReader(outgoing.body)
        assertEquals(hunter, reader.uuid())
        assertEquals(prey, reader.uuid())
        assertEquals(0L, reader.u32()) // SpaceIP
        assertEquals(1, reader.u8()) // LocationBlock count
        assertEquals(0.0, reader.f64(), 0.0)
        assertEquals(0.0, reader.f64(), 0.0)
        assertEquals(0, reader.remaining)

        val encoded = PacketCodec.encode(1, PacketFlags.RELIABLE, outgoing.id, outgoing.body)
        val decoded = PacketCodec.decode(encoded)
        assertEquals(Msg.FindAgent, decoded.messageId)
        val parsed = Messages.parse(decoded.messageId, decoded.body) as Incoming.FindAgent
        assertEquals(hunter, parsed.hunterId)
        assertEquals(prey, parsed.preyId)
        assertEquals(0.0, parsed.globalX, 0.0)
        assertEquals(0.0, parsed.globalY, 0.0)
    }

    @Test
    fun findAgentReplyDecodesCoordinatesAndHandlesZeroOrEmptyBlocks() {
        val hunter = UUID.randomUUID()
        val prey = UUID.randomUUID()

        val locatedBody = WireWriter()
            .uuid(hunter)
            .uuid(prey)
            .u32(0x7F000001L)
            .u8(1)
            .f64(256_128.5)
            .f64(512_064.25)
            .toByteArray()
        val located = Messages.parse(Msg.FindAgent, locatedBody) as Incoming.FindAgent
        assertEquals(hunter, located.hunterId)
        assertEquals(prey, located.preyId)
        assertEquals(256_128.5, located.globalX, 0.0001)
        assertEquals(512_064.25, located.globalY, 0.0001)

        val emptyBlockBody = WireWriter()
            .uuid(hunter)
            .uuid(prey)
            .u32(0L)
            .u8(0)
            .toByteArray()
        val emptyParsed = Messages.parse(Msg.FindAgent, emptyBlockBody) as Incoming.FindAgent
        assertEquals(0.0, emptyParsed.globalX, 0.0)
        assertEquals(0.0, emptyParsed.globalY, 0.0)
    }

    @Test
    fun globalToRegionConversionAndZeroCoordinateOfflineHandling() {
        val friendId = UUID.randomUUID()

        val located = TrackedFriendLocation.fromFindAgentReply(
            friendId = friendId,
            friendName = "Ada Resident",
            globalX = 256_128.0,
            globalY = 512_064.5,
            updatedAtMs = 1234L,
        )
        assertEquals(TrackedFriendLocation.Status.LOCATED, located.status)
        assertEquals(1000, located.gridX)
        assertEquals(2000, located.gridY)
        assertEquals(128f, located.localX, 0.01f)
        assertEquals(64.5f, located.localY, 0.01f)
        assertEquals(MapTiles.regionHandle(1000, 2000), located.regionHandle)

        val edgeClamped = TrackedFriendLocation.fromFindAgentReply(
            friendId = friendId,
            friendName = "Ada Resident",
            globalX = 256_000.0,
            globalY = 256_255.9,
        )
        assertEquals(TrackedFriendLocation.Status.LOCATED, edgeClamped.status)
        assertEquals(1000, edgeClamped.gridX)
        assertEquals(1000, edgeClamped.gridY)
        assertEquals(1f, edgeClamped.localX, 0.01f)
        assertEquals(254f, edgeClamped.localY, 0.01f)

        val offlineZero = TrackedFriendLocation.fromFindAgentReply(
            friendId = friendId,
            friendName = "Ada Resident",
            globalX = 0.0,
            globalY = 0.0,
        )
        assertEquals(TrackedFriendLocation.Status.UNAVAILABLE, offlineZero.status)
        assertEquals(0, offlineZero.gridX)
        assertEquals(0, offlineZero.gridY)
        assertEquals(0L, offlineZero.regionHandle)

        val invalidNan = TrackedFriendLocation.fromFindAgentReply(
            friendId = friendId,
            friendName = "Ada Resident",
            globalX = Double.NaN,
            globalY = 256_128.0,
        )
        assertEquals(TrackedFriendLocation.Status.UNAVAILABLE, invalidNan.status)

        val negative = TrackedFriendLocation.fromFindAgentReply(
            friendId = friendId,
            friendName = "Ada Resident",
            globalX = -10.0,
            globalY = 256_128.0,
        )
        assertEquals(TrackedFriendLocation.Status.UNAVAILABLE, negative.status)
    }

    @Test
    fun sessionFindFriendOnMapSendsPacketAndHandlesLocatedAndZeroReplies() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val friendId = sim.friend
            val session = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            session.connect(
                login(
                    sim,
                    buddies = listOf(Buddy(friendId.toString(), FriendRights.ONLINE, FriendRights.ONLINE or FriendRights.MAP)),
                ),
            )

            // Wait for friend name resolution from FakeSim
            val _ = session.friends.awaitStateValue(what = "friend entry") { friends ->
                friends.firstOrNull { it.id == friendId }
            }

            session.findFriendOnMap(friendId)
            val searching = session.trackedFriendLocation.value
            assertNotNull(searching)
            assertEquals(friendId, searching!!.friendId)
            assertEquals(TrackedFriendLocation.Status.SEARCHING, searching.status)

            val sentBody = sim.awaitPacket(Msg.FindAgent)
            val sentParsed = Messages.parse(Msg.FindAgent, sentBody) as Incoming.FindAgent
            assertEquals(sim.agent, sentParsed.hunterId)
            assertEquals(friendId, sentParsed.preyId)

            // Simulator replies with friend's global coordinates in region (1002, 1003) at (90, 140)
            sim.inject(
                Outgoing(
                    Msg.FindAgent,
                    WireWriter()
                        .uuid(sim.agent)
                        .uuid(friendId)
                        .u32(0L)
                        .u8(1)
                        .f64(1002.0 * 256.0 + 90.0)
                        .f64(1003.0 * 256.0 + 140.0)
                        .toByteArray(),
                    reliable = true,
                ),
            )

            val located = session.trackedFriendLocation.awaitStateValue(what = "located friend") {
                it?.takeIf { loc -> loc.status == TrackedFriendLocation.Status.LOCATED }
            }
            assertEquals(friendId, located.friendId)
            assertEquals(1002, located.gridX)
            assertEquals(1003, located.gridY)
            assertEquals(90f, located.localX, 0.01f)
            assertEquals(140f, located.localY, 0.01f)
            assertEquals(MapTiles.regionHandle(1002, 1003), located.regionHandle)

            // Simulator replies with (0.0, 0.0) after friend goes offline or revokes map rights
            sim.inject(
                Outgoing(
                    Msg.FindAgent,
                    WireWriter()
                        .uuid(sim.agent)
                        .uuid(friendId)
                        .u32(0L)
                        .u8(1)
                        .f64(0.0)
                        .f64(0.0)
                        .toByteArray(),
                    reliable = true,
                ),
            )

            val unavailable = session.trackedFriendLocation.awaitStateValue(what = "unavailable friend") {
                it?.takeIf { loc -> loc.status == TrackedFriendLocation.Status.UNAVAILABLE }
            }
            assertEquals(friendId, unavailable.friendId)
            assertEquals(0L, unavailable.regionHandle)

            session.clearTrackedFriendLocation()
            assertNull(session.trackedFriendLocation.value)

            session.logout()
            sc.cancel()
        }
    }
}
