package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.AutoPilotState
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.TeleportPresentationMode
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.tools.RlvaEffect
import app.linkpoint.core.tools.RlvaEngine
import app.linkpoint.core.tools.RlvaStandOrigin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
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
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class RlvaStandTeleportTest {

    private data class DecodedTeleportRequest(
        val regionHandle: Long,
        val x: Float,
        val y: Float,
        val z: Float,
    )

    private class StandTpFakeSim(
        val regionX: Int = 256000,
        val regionY: Int = 256000,
        val agent: UUID = UUID.randomUUID(),
    ) : AutoCloseable {
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 200 }
        val regionHandle: Long = (regionX.toLong() shl 32) or (regionY.toLong() and 0xFFFFFFFFL)
        val teleportRequests = CopyOnWriteArrayList<DecodedTeleportRequest>()
        val agentSitCount = AtomicInteger(0)
        val activitySignal = TestSignal()

        @Volatile var running = true

        @Volatile var sitResponseAutoPilot = false
        private var seq = 0
        private var client: java.net.SocketAddress? = null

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
                val p = PacketCodec.decode(buf, dp.length)
                if (p.reliable) send(Messages.packetAck(listOf(p.sequence)))
                when (p.messageId) {
                    Msg.CompleteAgentMovement -> {
                        send(
                            Outgoing(
                                Msg.AgentMovementComplete,
                                WireWriter()
                                    .uuid(agent).uuid(UUID.randomUUID())
                                    .vec3(128f, 128f, 25f).vec3(1f, 0f, 0f)
                                    .u64(regionHandle)
                                    .u32(0).u16(0)
                                    .toByteArray(),
                                true,
                            ),
                            zero = true,
                        )
                    }

                    Msg.AgentRequestSit -> {
                        val r = WireReader(p.body)
                        val _ = r.uuid() // agentId
                        val _ = r.uuid() // sessionId
                        val targetId = r.uuid()
                        send(
                            Outgoing(
                                Msg.AvatarSitResponse,
                                WireWriter()
                                    .uuid(targetId)
                                    .bool(sitResponseAutoPilot)
                                    .vec3(0f, 0f, 0.5f)
                                    .quat(0f, 0f, 0f)
                                    .vec3(0f, 0f, 0f)
                                    .vec3(0f, 0f, 0f)
                                    .bool(false)
                                    .toByteArray(),
                                true,
                            ),
                            zero = true,
                        )
                    }

                    Msg.AgentSit -> {
                        val _ = agentSitCount.incrementAndGet()
                        activitySignal.signal()
                    }

                    Msg.TeleportLocationRequest -> {
                        val r = WireReader(p.body)
                        val _ = r.uuid()
                        val _ = r.uuid()
                        val handle = r.u64()
                        val pos = r.vec3()
                        teleportRequests += DecodedTeleportRequest(handle, pos[0], pos[1], pos[2])
                        activitySignal.signal()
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

        fun sendOwnerSay(sourceId: UUID, fromName: String, message: String) {
            val body = WireWriter()
                .str1(fromName)
                .uuid(sourceId)
                .uuid(agent)
                .u8(2) // CHAT_SOURCE_OBJECT
                .u8(8) // CHAT_TYPE_OWNER
                .u8(1) // audible fully
                .vec3(128f, 128f, 25f)
                .str2(message)
                .toByteArray()
            send(Outgoing(Msg.ChatFromSimulator, body, true))
        }

        fun sendTeleportLocal(x: Float, y: Float, z: Float) {
            val body = WireWriter()
                .uuid(agent)
                .u32(0) // locationId
                .vec3(x, y, z)
                .vec3(1f, 0f, 0f)
                .u32(0) // teleportFlags
                .toByteArray()
            send(Outgoing(Msg.TeleportLocal, body, true))
        }

        fun sendCrossedRegion(destIp: String, destPort: Int, destHandle: Long, x: Float, y: Float, z: Float) {
            val ipParts = destIp.split('.').map { it.toInt() }
            val body = WireWriter()
                .uuid(agent)
                .uuid(UUID.randomUUID())
                .u8(ipParts[0]).u8(ipParts[1]).u8(ipParts[2]).u8(ipParts[3])
                .u8((destPort shr 8) and 0xFF).u8(destPort and 0xFF)
                .u64(destHandle)
                .str2("")
                .vec3(x, y, z)
                .vec3(1f, 0f, 0f)
                .toByteArray()
            send(Outgoing(Msg.CrossedRegion, body, true))
        }

        private fun send(m: Outgoing, zero: Boolean = false) {
            val c = client ?: return
            val s = ++seq
            val flags = if (m.reliable) PacketFlags.RELIABLE else 0
            val bytes = if (zero) PacketCodec.encodeZeroCoded(s, flags, m.id, m.body) else PacketCodec.encode(s, flags, m.id, m.body)
            socket.send(DatagramPacket(bytes, bytes.size, c))
        }

        override fun close() {
            running = false
            socket.close()
        }
    }

    private fun noopHttp(): Http = object : Http {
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

    private fun buildLogin(sim: StandTpFakeSim): LoginResult = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 42,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "",
        firstName = "StandTp",
        lastName = "Tester",
        regionX = sim.regionX,
        regionY = sim.regionY,
        message = "",
        buddies = emptyList(),
        inventoryRootId = UUID.randomUUID().toString(),
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun placeSelfStanding(session: ViewerSession, agentId: UUID, pos: Vec3) {
        session.scene.putForTest(
            SimObject(
                localId = 40L,
                fullId = agentId,
                pcode = PCode.AVATAR,
                position = pos,
                rotation = Quat.IDENTITY,
                parentId = 0L,
            ),
        )
        session.followOwnAvatar()
    }

    private fun placeSeatAndParentSelf(
        session: ViewerSession,
        agentId: UUID,
        seatLocalId: Long,
        seatFullId: UUID,
        seatPos: Vec3,
    ) {
        session.scene.putForTest(
            SimObject(
                localId = seatLocalId,
                fullId = seatFullId,
                position = seatPos,
                rotation = Quat.IDENTITY,
            ),
        )
        session.scene.putForTest(
            SimObject(
                localId = 40L,
                fullId = agentId,
                pcode = PCode.AVATAR,
                position = Vec3(0f, 0f, 0.5f),
                rotation = Quat.IDENTITY,
                parentId = seatLocalId,
            ),
        )
        session.followOwnAvatar()
    }

    // ---- Pure RlvaEngine unit tests ----

    @Test
    fun `requiresStandTeleport returns true only when enabled and standtp is restricted`() {
        val engine = RlvaEngine(enabled = false)
        val objA = UUID.randomUUID()
        val objB = UUID.randomUUID()

        assertFalse(engine.requiresStandTeleport())
        val _ = engine.processCommand(objA, "Chair", "@standtp=n")
        assertFalse("Disabled RlvaEngine must ignore @standtp=n", engine.requiresStandTeleport())

        engine.enabled = true
        assertFalse(engine.requiresStandTeleport())

        val _ = engine.processCommand(objA, "Chair", "@standtp=n")
        assertTrue(engine.requiresStandTeleport())

        // Second object also holds @standtp=n; clearing first keeps restriction active.
        val _ = engine.processCommand(objB, "Collar", "@standtp=n")
        val _ = engine.processCommand(objA, "Chair", "@standtp=y")
        assertTrue(engine.requiresStandTeleport())

        // Clearing second object removes restriction.
        val _ = engine.processCommand(objB, "Collar", "@clear")
        assertFalse(engine.requiresStandTeleport())

        // Disabling RLVa forces requiresStandTeleport() to false.
        val _ = engine.processCommand(objA, "Chair", "@standtp=n")
        assertTrue(engine.requiresStandTeleport())
        engine.enabled = false
        assertFalse(engine.requiresStandTeleport())
    }

    @Test
    fun `recordStandOrigin preserves initial origin on seat chaining and rejects invalid inputs`() {
        val engine = RlvaEngine(enabled = true)
        val handleA = ((1000L * 256L) shl 32) or ((1000L * 256L) and 0xFFFFFFFFL)
        val handleB = ((1001L * 256L) shl 32) or ((1002L * 256L) and 0xFFFFFFFFL)

        // Invalid inputs are ignored.
        engine.recordStandOrigin(0L, 10f, 20f, 30f)
        engine.recordStandOrigin(handleA, Float.NaN, 20f, 30f)
        engine.recordStandOrigin(handleA, 10f, Float.POSITIVE_INFINITY, 30f)
        assertNull(engine.currentStandOrigin())

        // First valid origin is recorded.
        engine.recordStandOrigin(handleA, 12f, 34f, 56f)
        assertEquals(RlvaStandOrigin(handleA, 12f, 34f, 56f), engine.currentStandOrigin())

        // Second record while active (seat-to-seat chaining) does not overwrite the initial spot.
        engine.recordStandOrigin(handleB, 99f, 88f, 77f)
        assertEquals(RlvaStandOrigin(handleA, 12f, 34f, 56f), engine.currentStandOrigin())
    }

    @Test
    fun `consumeStandTeleportEffect atomically clears origin and respects standtp and clearAll`() {
        val engine = RlvaEngine(enabled = true)
        val obj = UUID.randomUUID()
        val handle = ((1000L * 256L) shl 32) or ((1000L * 256L) and 0xFFFFFFFFL)

        // Consuming without @standtp=n returns null AND clears the stored origin.
        engine.recordStandOrigin(handle, 40f, 50f, 22f)
        assertNull(engine.consumeStandTeleportEffect())
        assertNull(engine.currentStandOrigin())

        // Consuming with @standtp=n returns ForceTeleport once, then null on second call.
        val _ = engine.processCommand(obj, "Cage", "@standtp=n")
        engine.recordStandOrigin(handle, 40f, 50f, 22f)
        val effect = engine.consumeStandTeleportEffect()
        assertEquals(RlvaEffect.ForceTeleport(handle, 40f, 50f, 22f), effect)
        assertNull(engine.currentStandOrigin())
        assertNull("Second consume must return null", engine.consumeStandTeleportEffect())

        // clearAll clears both restrictions and stored origin.
        engine.recordStandOrigin(handle, 10f, 20f, 30f)
        engine.clearAll()
        assertFalse(engine.requiresStandTeleport())
        assertNull(engine.currentStandOrigin())
        assertNull(engine.consumeStandTeleportEffect())
    }

    // ---- ViewerSession lifecycle tests ----

    @Test
    fun `manual standUp under standtp teleports back bypassing tploc and tplm without duplicate on reconcile`() = runBlocking {
        StandTpFakeSim(regionX = 256000, regionY = 256000).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(
                http = noopHttp(),
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim))
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                session.setRlvaEnabled(true)

                val preSitPos = Vec3(42f, 84f, 26.5f)
                placeSelfStanding(session, sim.agent, preSitPos)

                val controllerId = UUID.randomUUID()
                sim.sendOwnerSay(controllerId, "Collar", "@standtp=n,tploc=n,tplm=n")
                val _ = session.rlvaRestrictions.awaitState(what = "standtp active") {
                    session.rlva.requiresStandTeleport() && !session.rlva.canTeleportLocation() && !session.rlva.canTeleportLandmark()
                }

                val seatId = UUID(0x1001, 1L)
                assertTrue(session.sitOn(seatId))
                sim.activitySignal.awaitCondition(timeoutMs = 5_000L, what = "AgentSit sent") {
                    sim.agentSitCount.get() == 1
                }
                placeSeatAndParentSelf(session, sim.agent, 101L, seatId, Vec3(180f, 190f, 40f))
                assertTrue(session.isSeated.value)

                // Manual stand triggers a single TeleportLocationRequest for preSitPos.
                assertTrue(session.standUp())
                val tp = sim.activitySignal.awaitValue(timeoutMs = 5_000L, what = "standtp return TeleportLocationRequest") {
                    sim.teleportRequests.firstOrNull()
                }
                assertEquals(sim.regionHandle, tp.regionHandle)
                assertEquals(preSitPos.x, tp.x, 1e-3f)
                assertEquals(preSitPos.y, tp.y, 1e-3f)
                assertEquals(preSitPos.z, tp.z, 1e-3f)

                // Subsequent simulator unparent reconciliation in followOwnAvatar must NOT fire a second teleport.
                placeSelfStanding(session, sim.agent, Vec3(180f, 190f, 40f))
                delay(150)
                assertEquals("Manual stand + followOwnAvatar reconcile must fire only one teleport", 1, sim.teleportRequests.size)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun `unsit force and post-sit standtp both teleport back to pre-sit origin`() = runBlocking {
        StandTpFakeSim(regionX = 256000, regionY = 256000).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(
                http = noopHttp(),
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim))
                session.setRlvaEnabled(true)

                val preSitPos = Vec3(33f, 66f, 24f)
                placeSelfStanding(session, sim.agent, preSitPos)

                // Sit BEFORE @standtp=n is applied.
                val cageId = UUID(0x2002, 1L)
                assertTrue(session.sitOn(cageId))
                sim.activitySignal.awaitCondition(timeoutMs = 5_000L, what = "AgentSit sent") {
                    sim.agentSitCount.get() == 1
                }
                placeSeatAndParentSelf(session, sim.agent, 201L, cageId, Vec3(210f, 220f, 55f))
                assertTrue(session.isSeated.value)

                // Script applies @standtp=n AFTER sitting, then issues @unsit=force.
                sim.sendOwnerSay(cageId, "Cage", "@standtp=n")
                val _ = session.rlvaRestrictions.awaitState(what = "post-sit standtp active") {
                    session.rlva.requiresStandTeleport()
                }
                sim.sendOwnerSay(cageId, "Cage", "@unsit=force")

                val tp = sim.activitySignal.awaitValue(timeoutMs = 5_000L, what = "forced unsit return teleport") {
                    sim.teleportRequests.firstOrNull()
                }
                assertEquals(sim.regionHandle, tp.regionHandle)
                assertEquals(preSitPos.x, tp.x, 1e-3f)
                assertEquals(preSitPos.y, tp.y, 1e-3f)
                assertEquals(preSitPos.z, tp.z, 1e-3f)

                placeSelfStanding(session, sim.agent, Vec3(210f, 220f, 55f))
                delay(150)
                assertEquals(1, sim.teleportRequests.size)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun `simulator-initiated sit without confirmSit and simulator unsit trigger exactly one return teleport`() = runBlocking {
        StandTpFakeSim(regionX = 256000, regionY = 256000).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(
                http = noopHttp(),
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim))
                session.setRlvaEnabled(true)

                val preSitPos = Vec3(71f, 92f, 29f)
                placeSelfStanding(session, sim.agent, preSitPos)

                val controllerId = UUID.randomUUID()
                sim.sendOwnerSay(controllerId, "Relay", "@standtp=n")
                val _ = session.rlvaRestrictions.awaitState(what = "standtp active") {
                    session.rlva.requiresStandTeleport()
                }

                // Simulator parents avatar directly without confirmSit.
                placeSeatAndParentSelf(session, sim.agent, 301L, UUID(0x3003, 1L), Vec3(150f, 160f, 35f))
                assertTrue(session.isSeated.value)

                // Simulator unparents avatar (e.g. llUnSit or seat derez).
                placeSelfStanding(session, sim.agent, Vec3(150f, 160f, 35f))

                val tp = sim.activitySignal.awaitValue(timeoutMs = 5_000L, what = "simulator unsit return teleport") {
                    sim.teleportRequests.firstOrNull()
                }
                assertEquals(sim.regionHandle, tp.regionHandle)
                assertEquals(preSitPos.x, tp.x, 1e-3f)
                assertEquals(preSitPos.y, tp.y, 1e-3f)
                assertEquals(preSitPos.z, tp.z, 1e-3f)

                // Repeated followOwnAvatar ticks do not re-fire.
                session.followOwnAvatar()
                delay(150)
                assertEquals(1, sim.teleportRequests.size)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun `seat chaining from Object A to Object B preserves Object A pre-sit origin`() = runBlocking {
        StandTpFakeSim(regionX = 256000, regionY = 256000).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(
                http = noopHttp(),
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim))
                session.setRlvaEnabled(true)

                val originalSpot = Vec3(15f, 25f, 21f)
                placeSelfStanding(session, sim.agent, originalSpot)

                val controllerId = UUID.randomUUID()
                sim.sendOwnerSay(controllerId, "Relay", "@standtp=n")
                val _ = session.rlvaRestrictions.awaitState(what = "standtp active") {
                    session.rlva.requiresStandTeleport()
                }

                // Sit on Object A.
                val seatA = UUID(0x4001, 1L)
                assertTrue(session.sitOn(seatA))
                sim.activitySignal.awaitCondition(timeoutMs = 5_000L, what = "AgentSit A") {
                    sim.agentSitCount.get() == 1
                }
                placeSeatAndParentSelf(session, sim.agent, 401L, seatA, Vec3(100f, 100f, 30f))

                // Sit directly on Object B without standing in between.
                val seatB = UUID(0x4002, 2L)
                assertTrue(session.sitOn(seatB))
                sim.activitySignal.awaitCondition(timeoutMs = 5_000L, what = "AgentSit B") {
                    sim.agentSitCount.get() == 2
                }
                placeSeatAndParentSelf(session, sim.agent, 402L, seatB, Vec3(200f, 200f, 45f))

                // Standing from Object B must return to originalSpot (before Object A).
                assertTrue(session.standUp())
                val tp = sim.activitySignal.awaitValue(timeoutMs = 5_000L, what = "chained standtp teleport") {
                    sim.teleportRequests.firstOrNull()
                }
                assertEquals(sim.regionHandle, tp.regionHandle)
                assertEquals(originalSpot.x, tp.x, 1e-3f)
                assertEquals(originalSpot.y, tp.y, 1e-3f)
                assertEquals(originalSpot.z, tp.z, 1e-3f)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun `crossing region border while seated preserves pre-sit regionHandle and uses remote teleport path`() = runBlocking {
        StandTpFakeSim(regionX = 256000, regionY = 256000).use { originSim ->
            StandTpFakeSim(regionX = 256256, regionY = 256000, agent = originSim.agent).use { neighborSim ->
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val settleDelayCalls = AtomicInteger(0)
                val session = createTestViewerSession(
                    http = noopHttp(),
                    scope = scope,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                    settleDelay = { settleDelayCalls.incrementAndGet() },
                )
                try {
                    session.connect(buildLogin(originSim))
                    session.setRlvaEnabled(true)

                    val preSitPos = Vec3(250f, 128f, 23f)
                    placeSelfStanding(session, originSim.agent, preSitPos)

                    val controllerId = UUID.randomUUID()
                    originSim.sendOwnerSay(controllerId, "Vehicle", "@standtp=n")
                    val _ = session.rlvaRestrictions.awaitState(what = "standtp active") {
                        session.rlva.requiresStandTeleport()
                    }

                    // Sit on vehicle in origin region.
                    val vehicleId = UUID(0x5001, 1L)
                    assertTrue(session.sitOn(vehicleId))
                    originSim.activitySignal.awaitCondition(timeoutMs = 5_000L, what = "AgentSit vehicle") {
                        originSim.agentSitCount.get() == 1
                    }
                    placeSeatAndParentSelf(session, originSim.agent, 501L, vehicleId, Vec3(254f, 128f, 23f))
                    assertTrue(session.isSeated.value)

                    // Cross into neighbor region while seated.
                    originSim.sendCrossedRegion("127.0.0.1", neighborSim.socket.localPort, neighborSim.regionHandle, 2f, 128f, 23f)
                    val _ = session.region.awaitState(what = "entered neighbor region") {
                        it?.handle == neighborSim.regionHandle
                    }
                    assertTrue("Seated state must survive region crossing", session.isSeated.value)

                    // Neighbor sim streams avatar still parented to vehicle.
                    placeSeatAndParentSelf(session, originSim.agent, 502L, vehicleId, Vec3(10f, 128f, 23f))
                    assertEquals(
                        "Cross-region stand origin must still point to originSim",
                        RlvaStandOrigin(originSim.regionHandle, preSitPos.x, preSitPos.y, preSitPos.z),
                        session.rlva.currentStandOrigin(),
                    )

                    // Stand up in neighbor region -> remote teleport back to originSim.
                    assertTrue(session.standUp())
                    val remoteTp = neighborSim.activitySignal.awaitValue(timeoutMs = 5_000L, what = "cross-region standtp teleport") {
                        neighborSim.teleportRequests.firstOrNull { it.regionHandle == originSim.regionHandle }
                    }
                    assertEquals(originSim.regionHandle, remoteTp.regionHandle)
                    assertEquals(preSitPos.x, remoteTp.x, 1e-3f)
                    assertEquals(preSitPos.y, remoteTp.y, 1e-3f)
                    assertEquals(preSitPos.z, remoteTp.z, 1e-3f)
                    val tpSession = session.teleportSession.value
                    assertNotNull("Cross-region standtp must start a remote teleport session", tpSession)
                    assertEquals(TeleportPresentationMode.BANNER_REMOTE, tpSession?.presentationMode)
                    assertTrue("Cross-region standtp must run settleChildren()", settleDelayCalls.get() > 0)
                } finally {
                    session.logout()
                    scope.cancel()
                }
            }
        }
    }

    @Test
    fun `standing without standtp or after clear produces no teleport and ground sit does not record origin`() = runBlocking {
        StandTpFakeSim(regionX = 256000, regionY = 256000).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(
                http = noopHttp(),
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim))
                session.setRlvaEnabled(true)

                val preSitPos = Vec3(50f, 60f, 25f)
                placeSelfStanding(session, sim.agent, preSitPos)

                // 1. Ground sit must not record a stand origin.
                assertTrue(session.sitOnGround())
                assertNull("Ground sit must not record standtp origin", session.rlva.currentStandOrigin())
                assertTrue(session.standUp())

                // 2. Object sit with @standtp=n cleared before standing produces no teleport.
                val controllerId = UUID.randomUUID()
                sim.sendOwnerSay(controllerId, "Chair", "@standtp=n")
                val _ = session.rlvaRestrictions.awaitState(what = "standtp active") {
                    session.rlva.requiresStandTeleport()
                }
                val seatId = UUID(0x6001, 1L)
                assertTrue(session.sitOn(seatId))
                sim.activitySignal.awaitCondition(timeoutMs = 5_000L, what = "AgentSit sent") {
                    sim.agentSitCount.get() == 1
                }
                placeSeatAndParentSelf(session, sim.agent, 601L, seatId, Vec3(140f, 140f, 30f))

                sim.sendOwnerSay(controllerId, "Chair", "@standtp=y")
                val _ = session.rlvaRestrictions.awaitState(what = "standtp cleared") {
                    !session.rlva.requiresStandTeleport()
                }
                assertTrue(session.standUp())
                placeSelfStanding(session, sim.agent, Vec3(140f, 140f, 30f))
                delay(150)
                assertTrue("No teleport when @standtp=n was cleared", sim.teleportRequests.isEmpty())
                assertNull(session.rlva.currentStandOrigin())

                // 3. sitOnGround() while object-seated with @standtp=n triggers return teleport and cancels pendingGroundSitAfterStand.
                placeSelfStanding(session, sim.agent, preSitPos)
                sim.sendOwnerSay(controllerId, "Chair", "@standtp=n")
                val _ = session.rlvaRestrictions.awaitState(what = "standtp re-enabled") {
                    session.rlva.requiresStandTeleport()
                }
                assertTrue(session.sitOn(seatId))
                sim.activitySignal.awaitCondition(timeoutMs = 5_000L, what = "AgentSit 2 sent") {
                    sim.agentSitCount.get() == 2
                }
                placeSeatAndParentSelf(session, sim.agent, 601L, seatId, Vec3(140f, 140f, 30f))

                assertTrue(session.sitOnGround())
                val tp = sim.activitySignal.awaitValue(timeoutMs = 5_000L, what = "sitOnGround standtp return teleport") {
                    sim.teleportRequests.firstOrNull()
                }
                assertEquals(preSitPos.x, tp.x, 1e-3f)
                assertEquals(preSitPos.y, tp.y, 1e-3f)
                assertEquals(preSitPos.z, tp.z, 1e-3f)

                // Reconciling unparent must NOT transition into a ground sit because standtp cancelled pendingGroundSitAfterStand.
                placeSelfStanding(session, sim.agent, Vec3(140f, 140f, 30f))
                assertFalse("pendingGroundSitAfterStand must be cancelled when standtp fires", session.isGroundSitting.value)
                assertEquals(0L, session.sitOnGroundLatchUntilMs)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun `unrelated TeleportLocal and disconnect clear stale pre-sit origin`() = runBlocking {
        StandTpFakeSim(regionX = 256000, regionY = 256000).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(
                http = noopHttp(),
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim))
                session.setRlvaEnabled(true)

                val preSitPos = Vec3(20f, 30f, 25f)
                placeSelfStanding(session, sim.agent, preSitPos)

                val seatId = UUID(0x7001, 1L)
                assertTrue(session.sitOn(seatId))
                sim.activitySignal.awaitCondition(timeoutMs = 5_000L, what = "AgentSit sent") {
                    sim.agentSitCount.get() == 1
                }
                placeSeatAndParentSelf(session, sim.agent, 701L, seatId, Vec3(140f, 140f, 30f))
                assertNotNull(session.rlva.currentStandOrigin())

                // Unrelated local teleport clears the stored pre-sit origin.
                sim.sendTeleportLocal(90f, 95f, 30f)
                val _ = session.agentPosition.awaitState(what = "TeleportLocal applied") {
                    it != null && kotlin.math.abs(it.x - 90f) < 0.5f && kotlin.math.abs(it.y - 95f) < 0.5f
                }
                assertNull("Unrelated TeleportLocal must clear stale pre-sit origin", session.rlva.currentStandOrigin())

                // Re-sit and verify logout/disconnect also clears the stored origin.
                placeSelfStanding(session, sim.agent, Vec3(90f, 95f, 30f))
                assertTrue(session.sitOn(seatId))
                sim.activitySignal.awaitCondition(timeoutMs = 5_000L, what = "AgentSit 2 sent") {
                    sim.agentSitCount.get() == 2
                }
                assertNotNull(session.rlva.currentStandOrigin())

                session.logout()
                assertNull("Disconnect must clear stale pre-sit origin", session.rlva.currentStandOrigin())
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `autoPilot sit response under standtp aborts walk-to-sit on user sit switch`() = runBlocking {
        StandTpFakeSim(regionX = 256000, regionY = 256000).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(
                http = noopHttp(),
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim))
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                session.setRlvaEnabled(true)

                val controllerId = UUID.randomUUID()
                sim.sendOwnerSay(controllerId, "Collar", "@standtp=n")
                val _ = session.rlvaRestrictions.awaitState(what = "standtp active") {
                    session.rlva.requiresStandTeleport()
                }

                val preSitPos = Vec3(30f, 40f, 25f)
                placeSelfStanding(session, sim.agent, preSitPos)

                val seatA = UUID(0x8001, 1L)
                val seatB = UUID(0x8002, 2L)
                session.scene.putForTest(
                    SimObject(
                        localId = 802L,
                        fullId = seatB,
                        position = Vec3(175f, 185f, 30f),
                        rotation = Quat.IDENTITY,
                    ),
                )

                sim.sitResponseAutoPilot = false
                assertTrue(session.sitOn(seatA))
                sim.activitySignal.awaitCondition(timeoutMs = 5_000L, what = "AgentSit on seatA") {
                    sim.agentSitCount.get() == 1
                }
                placeSeatAndParentSelf(session, sim.agent, 801L, seatA, Vec3(120f, 130f, 30f))
                assertTrue(session.isSeated.value)

                sim.sitResponseAutoPilot = true
                assertTrue(session.sitOn(seatB))
                val tp = sim.activitySignal.awaitValue(timeoutMs = 5_000L, what = "user sitOn autoPilot standtp teleport") {
                    sim.teleportRequests.firstOrNull()
                }
                assertEquals(sim.regionHandle, tp.regionHandle)
                assertEquals(preSitPos.x, tp.x, 1e-3f)
                assertEquals(preSitPos.y, tp.y, 1e-3f)
                assertEquals(preSitPos.z, tp.z, 1e-3f)
                assertEquals(
                    "Auto-pilot walk must not start after @standtp=n fires on user sit switch",
                    AutoPilotState.Idle,
                    session.autoPilot.value,
                )
                delay(150)
                assertEquals(1, sim.agentSitCount.get())
                assertEquals(1, sim.teleportRequests.size)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun `autoPilot sit response under standtp aborts walk-to-sit on force sit`() = runBlocking {
        StandTpFakeSim(regionX = 256000, regionY = 256000).use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(
                http = noopHttp(),
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(buildLogin(sim))
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                session.setRlvaEnabled(true)

                val controllerId = UUID.randomUUID()
                sim.sendOwnerSay(controllerId, "Collar", "@standtp=n")
                val _ = session.rlvaRestrictions.awaitState(what = "standtp active") {
                    session.rlva.requiresStandTeleport()
                }

                val preSitPos = Vec3(55f, 65f, 27f)
                placeSelfStanding(session, sim.agent, preSitPos)

                val seatA = UUID(0x8003, 1L)
                val seatB = UUID(0x8004, 2L)
                session.scene.putForTest(
                    SimObject(
                        localId = 804L,
                        fullId = seatB,
                        position = Vec3(175f, 185f, 30f),
                        rotation = Quat.IDENTITY,
                    ),
                )

                sim.sitResponseAutoPilot = false
                assertTrue(session.sitOn(seatA))
                sim.activitySignal.awaitCondition(timeoutMs = 5_000L, what = "AgentSit on seatA") {
                    sim.agentSitCount.get() == 1
                }
                placeSeatAndParentSelf(session, sim.agent, 803L, seatA, Vec3(120f, 130f, 30f))
                assertTrue(session.isSeated.value)

                sim.sendOwnerSay(controllerId, "Collar", "@unsit=n")
                val _ = session.rlvaRestrictions.awaitState(what = "unsit active") {
                    !session.rlva.canUnsit()
                }

                sim.sitResponseAutoPilot = true
                sim.sendOwnerSay(controllerId, "Collar", "@sit:$seatB=force")
                val tp = sim.activitySignal.awaitValue(timeoutMs = 5_000L, what = "force sit autoPilot standtp teleport") {
                    sim.teleportRequests.firstOrNull()
                }
                assertEquals(sim.regionHandle, tp.regionHandle)
                assertEquals(preSitPos.x, tp.x, 1e-3f)
                assertEquals(preSitPos.y, tp.y, 1e-3f)
                assertEquals(preSitPos.z, tp.z, 1e-3f)
                assertEquals(
                    "Auto-pilot walk must not start after @standtp=n fires on @sit:<uuid>=force",
                    AutoPilotState.Idle,
                    session.autoPilot.value,
                )
                delay(150)
                assertEquals(1, sim.agentSitCount.get())
                assertEquals(1, sim.teleportRequests.size)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }
}
