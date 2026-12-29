package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.mock.ObjectPackets
import app.linkpoint.core.mock.ObjectSpec
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.AgentControl
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Vec3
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
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class AgentUpdateCoordinatorTest {
    private data class DecodedAgentUpdate(
        val agentId: UUID,
        val sessionId: UUID,
        val bodyRot: Quat,
        val headRot: Quat,
        val state: Int,
        val cameraCenter: Vec3,
        val atAxis: Vec3,
        val leftAxis: Vec3,
        val upAxis: Vec3,
        val farMeters: Float,
        val controlFlags: Long,
        val flags: Int,
    )

    private fun decodeAgentUpdate(body: ByteArray): DecodedAgentUpdate {
        val r = WireReader(body)
        val agentId = r.uuid()
        val sessionId = r.uuid()
        val bq = r.vec3()
        val hq = r.vec3()
        val state = r.u8()
        val center = r.vec3()
        val at = r.vec3()
        val left = r.vec3()
        val up = r.vec3()
        val far = r.f32()
        val ctrl = r.u32()
        val flags = r.u8()
        return DecodedAgentUpdate(
            agentId = agentId,
            sessionId = sessionId,
            bodyRot = Quat.fromPacked(bq[0], bq[1], bq[2]),
            headRot = Quat.fromPacked(hq[0], hq[1], hq[2]),
            state = state,
            cameraCenter = Vec3(center[0], center[1], center[2]),
            atAxis = Vec3(at[0], at[1], at[2]),
            leftAxis = Vec3(left[0], left[1], left[2]),
            upAxis = Vec3(up[0], up[1], up[2]),
            farMeters = far,
            controlFlags = ctrl,
            flags = flags,
        )
    }

    private fun assertVec3Equals(
        expected: Vec3,
        actual: Vec3,
        eps: Float = 1e-3f,
    ) {
        assertEquals("x mismatch: expected=$expected actual=$actual", expected.x, actual.x, eps)
        assertEquals("y mismatch: expected=$expected actual=$actual", expected.y, actual.y, eps)
        assertEquals("z mismatch: expected=$expected actual=$actual", expected.z, actual.z, eps)
    }

    private fun assertOrthonormal(
        snap: AgentCameraSnapshot,
        eps: Float = 1e-4f,
    ) {
        assertEquals(1f, snap.atAxis.length(), eps)
        assertEquals(1f, snap.leftAxis.length(), eps)
        assertEquals(1f, snap.upAxis.length(), eps)
        assertEquals(0f, snap.atAxis.dot(snap.leftAxis), eps)
        assertEquals(0f, snap.atAxis.dot(snap.upAxis), eps)
        assertEquals(0f, snap.leftAxis.dot(snap.upAxis), eps)
        assertVec3Equals(snap.upAxis, snap.atAxis.cross(snap.leftAxis), eps)
        assertTrue("headRotation.w must be >= 0 for packed wire format", snap.headRotation.w >= 0f)
        assertVec3Equals(snap.atAxis, snap.headRotation.rotate(Vec3(1f, 0f, 0f)), eps)
        assertVec3Equals(snap.leftAxis, snap.headRotation.rotate(Vec3(0f, 1f, 0f)), eps)
        assertVec3Equals(snap.upAxis, snap.headRotation.rotate(Vec3(0f, 0f, 1f)), eps)
    }

    // ---- Messages.agentUpdate unit tests --------------------------------------------------------

    @Test
    fun messagesAgentUpdateEncodesPitchAwareHeadRotationAxesAndCustomFar() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val snap =
            AgentUpdateCoordinator.buildSnapshot(
                eye = Vec3(100f, 110f, 35f),
                target = Vec3(101f, 110f, 36f), // +45 deg pitch up facing East
                farMeters = 256f,
            )
        val bodyYaw = (PI / 4.0).toFloat()
        val packet =
            Messages.agentUpdate(
                agentId = agentId,
                sessionId = sessionId,
                cameraX = snap.center.x,
                cameraY = snap.center.y,
                cameraZ = snap.center.z,
                farMeters = snap.farMeters,
                controlFlags = AgentControl.MOUSELOOK,
                bodyYaw = bodyYaw,
                headRotation = snap.headRotation,
                atAxis = snap.atAxis,
                leftAxis = snap.leftAxis,
                upAxis = snap.upAxis,
            )
        val decoded = decodeAgentUpdate(packet.body)
        assertEquals(agentId, decoded.agentId)
        assertEquals(sessionId, decoded.sessionId)
        // Body rotation remains yaw-only around Z
        assertEquals(0f, decoded.bodyRot.x, 1e-5f)
        assertEquals(0f, decoded.bodyRot.y, 1e-5f)
        assertEquals(sin(bodyYaw / 2f), decoded.bodyRot.z, 1e-4f)
        // Head rotation carries non-zero pitch (y component for East pitch)
        assertTrue("headRotation must encode non-zero pitch: ${decoded.headRot}", abs(decoded.headRot.y) > 0.3f)
        assertVec3Equals(snap.atAxis, decoded.headRot.rotate(Vec3(1f, 0f, 0f)), 1e-3f)
        assertVec3Equals(Vec3(100f, 110f, 35f), decoded.cameraCenter, 1e-4f)
        assertVec3Equals(snap.atAxis, decoded.atAxis, 1e-4f)
        assertVec3Equals(snap.leftAxis, decoded.leftAxis, 1e-4f)
        assertVec3Equals(snap.upAxis, decoded.upAxis, 1e-4f)
        assertEquals(256f, decoded.farMeters, 1e-4f)
        assertEquals(AgentControl.MOUSELOOK, decoded.controlFlags)
    }

    @Test
    fun messagesAgentUpdateCanonicalizesNegativeWHeadQuaternion() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val snap =
            AgentUpdateCoordinator.buildSnapshot(
                eye = Vec3(50f, 50f, 25f),
                target = Vec3(50f, 51f, 26f),
            )
        // Negating all 4 components represents the same rotation with w < 0
        val negQ = Quat(-snap.headRotation.x, -snap.headRotation.y, -snap.headRotation.z, -snap.headRotation.w)
        val packet =
            Messages.agentUpdate(
                agentId = agentId,
                sessionId = sessionId,
                headRotation = negQ,
            )
        val decoded = decodeAgentUpdate(packet.body)
        assertVec3Equals(snap.atAxis, decoded.headRot.rotate(Vec3(1f, 0f, 0f)), 1e-3f)
    }

    @Test
    fun messagesAgentUpdatePreservesDefaultsWhenOptionalParamsOmitted() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val yaw = (PI / 2.0).toFloat()
        val packet =
            Messages.agentUpdate(
                agentId = agentId,
                sessionId = sessionId,
                cameraX = 128f,
                cameraY = 64f,
                cameraZ = 22f,
                controlFlags = AgentControl.AT_POS,
                bodyYaw = yaw,
            )
        val decoded = decodeAgentUpdate(packet.body)
        assertEquals(0f, decoded.bodyRot.x, 1e-5f)
        assertEquals(0f, decoded.bodyRot.y, 1e-5f)
        assertEquals(sin(yaw / 2f), decoded.bodyRot.z, 1e-4f)
        assertEquals(decoded.bodyRot.z, decoded.headRot.z, 1e-4f)
        assertEquals(0f, decoded.headRot.x, 1e-5f)
        assertEquals(0f, decoded.headRot.y, 1e-5f)
        assertVec3Equals(Vec3(128f, 64f, 22f), decoded.cameraCenter, 1e-4f)
        assertVec3Equals(Vec3(0f, 1f, 0f), decoded.atAxis, 1e-4f)
        assertVec3Equals(Vec3(-1f, 0f, 0f), decoded.leftAxis, 1e-4f)
        assertVec3Equals(Vec3(0f, 0f, 1f), decoded.upAxis, 1e-4f)
        assertEquals(128f, decoded.farMeters, 1e-4f)
    }

    // ---- AgentUpdateCoordinator unit tests ------------------------------------------------------

    @Test
    fun coordinatorDerivesOrthonormalBasisAcrossPitchesAndEdgeCases() {
        // Level North
        assertOrthonormal(AgentUpdateCoordinator.buildSnapshot(Vec3(0f, 0f, 10f), Vec3(0f, 5f, 10f)))
        // Pitched up South-West
        assertOrthonormal(AgentUpdateCoordinator.buildSnapshot(Vec3(10f, 20f, 30f), Vec3(8f, 17f, 35f)))
        // Pitched down
        assertOrthonormal(AgentUpdateCoordinator.buildSnapshot(Vec3(10f, 20f, 30f), Vec3(12f, 21f, 20f)))
        // Gimbal lock: looking straight up
        assertOrthonormal(AgentUpdateCoordinator.buildSnapshot(Vec3(10f, 20f, 30f), Vec3(10f, 20f, 40f)))
        // Gimbal lock: looking straight down
        assertOrthonormal(AgentUpdateCoordinator.buildSnapshot(Vec3(10f, 20f, 30f), Vec3(10f, 20f, 20f)))
        // Degenerate eye == target falls back cleanly
        assertOrthonormal(AgentUpdateCoordinator.buildSnapshot(Vec3(10f, 20f, 30f), Vec3(10f, 20f, 30f)))
    }

    @Test
    fun coordinatorDeduplicatesRedundantPosesAndRateLimitsRapidCallbacks() {
        val now = AtomicLong(1_000L)
        val coord = AgentUpdateCoordinator(clock = { now.get() }, minUpdateIntervalMs = 100L)

        // First pose emits
        assertTrue(coord.updateCameraPose(Vec3(100f, 100f, 25f), Vec3(101f, 100f, 25f)))
        // Identical pose at a later time is deduplicated
        now.addAndGet(500L)
        assertFalse(coord.updateCameraPose(Vec3(100f, 100f, 25f), Vec3(101f, 100f, 25f)))
        // Sub-epsilon jitter is deduplicated
        assertFalse(coord.updateCameraPose(Vec3(100.01f, 100.01f, 25f), Vec3(101.01f, 100.01f, 25f)))
        // Significant change emits
        assertTrue(coord.updateCameraPose(Vec3(105f, 100f, 25f), Vec3(106f, 100f, 26f)))
        // Another significant change 16ms later (60 FPS) is throttled, but latestSnapshot is still updated
        now.addAndGet(16L)
        assertFalse(coord.updateCameraPose(Vec3(110f, 100f, 25f), Vec3(111f, 100f, 26f)))
        assertVec3Equals(Vec3(110f, 100f, 25f), coord.currentSnapshot!!.center, 1e-4f)
        // Once minUpdateIntervalMs elapses, emission resumes
        now.addAndGet(100L)
        assertTrue(coord.updateCameraPose(Vec3(112f, 100f, 25f), Vec3(113f, 100f, 26f)))
    }

    @Test
    fun coordinatorFallsBackToRegionPositionAndPreservesDrawDistance() {
        val coord = AgentUpdateCoordinator()
        val yawWest = PI.toFloat()

        // No camera pose yet: falls back to region position + bodyYaw + default 128m far
        val fallback1 = coord.resolveSnapshot(Vec3(42f, 84f, 30f), yawWest)
        assertVec3Equals(Vec3(42f, 84f, 30f), fallback1.center, 1e-4f)
        assertVec3Equals(Vec3(cos(yawWest), sin(yawWest), 0f), fallback1.atAxis, 1e-4f)
        assertEquals(128f, fallback1.farMeters, 1e-4f)

        // Updating draw distance before any camera pose updates fallback farMeters
        assertTrue(coord.updateDrawDistance(320f))
        assertFalse(coord.updateDrawDistance(320.1f)) // deduplicated within farEpsilon
        val fallback2 = coord.resolveSnapshot(Vec3(42f, 84f, 30f), yawWest)
        assertEquals(320f, fallback2.farMeters, 1e-4f)

        // After a camera pose arrives, resolveSnapshot uses it with configured draw distance
        assertTrue(coord.updateCameraPose(Vec3(10f, 20f, 30f), Vec3(10f, 21f, 31f)))
        val active = coord.resolveSnapshot(Vec3(42f, 84f, 30f), yawWest)
        assertVec3Equals(Vec3(10f, 20f, 30f), active.center, 1e-4f)
        assertEquals(320f, active.farMeters, 1e-4f)

        // Clearing camera pose reverts to fallback while keeping drawDistanceMeters
        coord.clearCameraPose()
        assertNull(coord.currentSnapshot)
        val fallback3 = coord.resolveSnapshot(Vec3(55f, 66f, 22f), 0f)
        assertVec3Equals(Vec3(55f, 66f, 22f), fallback3.center, 1e-4f)
        assertEquals(320f, fallback3.farMeters, 1e-4f)
    }

    @Test
    fun lookAtToYawHandlesDirectionsAndZeroVectors() {
        assertEquals(0f, AgentUpdateCoordinator.lookAtToYaw(floatArrayOf(1f, 0f, 0f))!!, 1e-4f)
        assertEquals((PI / 2.0).toFloat(), AgentUpdateCoordinator.lookAtToYaw(floatArrayOf(0f, 1f, 0f))!!, 1e-4f)
        assertEquals((-PI / 2.0).toFloat(), AgentUpdateCoordinator.lookAtToYaw(floatArrayOf(0f, -1f, 0f))!!, 1e-4f)
        assertNull(AgentUpdateCoordinator.lookAtToYaw(floatArrayOf(0f, 0f, 0f)))
        assertNull(AgentUpdateCoordinator.lookAtToYaw(floatArrayOf(0f, 0f, 1f)))
        assertNull(AgentUpdateCoordinator.lookAtToYaw(floatArrayOf(Float.NaN, 1f, 0f)))
        assertNull(AgentUpdateCoordinator.lookAtToYaw(null))
    }

    private fun regionHandle(
        originX: Long,
        originY: Long,
    ): Long = (originX shl 32) or (originY and 0xFFFFFFFFL)

    private fun regionHandleBytes(handle: Long): ByteArray = ByteArray(8) { idx -> ((handle ushr ((7 - idx) * 8)) and 0xFFL).toByte() }

    @Test
    fun translateCameraForRegionHandlesCardinalDiagonalVarregionLargeGridAndFallbacks() {
        val base =
            AgentUpdateCoordinator.buildSnapshot(
                eye = Vec3(250.125f, 128.25f, 30.5f),
                target = Vec3(251.125f, 128.25f, 31.5f),
                farMeters = 256f,
            )
        val rootX = 1000L * 256L
        val rootY = 1001L * 256L
        val rootHandle = regionHandle(rootX, rootY)

        fun assertPreservesOrientationAndFar(translated: AgentCameraSnapshot) {
            assertEquals(base.atAxis, translated.atAxis)
            assertEquals(base.leftAxis, translated.leftAxis)
            assertEquals(base.upAxis, translated.upAxis)
            assertEquals(base.headRotation, translated.headRotation)
            assertEquals(base.farMeters, translated.farMeters, 0f)
        }

        // East neighbor (+256m X) -> camera shifts by -256f
        val east = AgentUpdateCoordinator.translateCameraForRegion(base, rootHandle, regionHandle(rootX + 256L, rootY))
        assertVec3Equals(Vec3(-5.875f, 128.25f, 30.5f), east.center, 0f)
        assertPreservesOrientationAndFar(east)

        // West neighbor (-256m X) -> camera shifts by +256f
        val west = AgentUpdateCoordinator.translateCameraForRegion(base, rootHandle, regionHandle(rootX - 256L, rootY))
        assertVec3Equals(Vec3(506.125f, 128.25f, 30.5f), west.center, 0f)
        assertPreservesOrientationAndFar(west)

        // North neighbor (+256m Y) -> camera shifts by -256f
        val north = AgentUpdateCoordinator.translateCameraForRegion(base, rootHandle, regionHandle(rootX, rootY + 256L))
        assertVec3Equals(Vec3(250.125f, -127.75f, 30.5f), north.center, 0f)
        assertPreservesOrientationAndFar(north)

        // South neighbor (-256m Y) -> camera shifts by +256f
        val south = AgentUpdateCoordinator.translateCameraForRegion(base, rootHandle, regionHandle(rootX, rootY - 256L))
        assertVec3Equals(Vec3(250.125f, 384.25f, 30.5f), south.center, 0f)
        assertPreservesOrientationAndFar(south)

        // Diagonal NE neighbor (+256m X, +256m Y) -> camera shifts by (-256f, -256f)
        val diagNe = AgentUpdateCoordinator.translateCameraForRegion(base, rootHandle, regionHandle(rootX + 256L, rootY + 256L))
        assertVec3Equals(Vec3(-5.875f, -127.75f, 30.5f), diagNe.center, 0f)
        assertPreservesOrientationAndFar(diagNe)

        // Diagonal SW neighbor (-256m X, -256m Y) -> camera shifts by (+256f, +256f)
        val diagSw = AgentUpdateCoordinator.translateCameraForRegion(base, rootHandle, regionHandle(rootX - 256L, rootY - 256L))
        assertVec3Equals(Vec3(506.125f, 384.25f, 30.5f), diagSw.center, 0f)
        assertPreservesOrientationAndFar(diagSw)

        // 512m OpenSim varregion neighbor (+512m X, -512m Y) -> camera shifts by (-512f, +512f)
        val varregion = AgentUpdateCoordinator.translateCameraForRegion(base, rootHandle, regionHandle(rootX + 512L, rootY - 512L))
        assertVec3Equals(Vec3(-261.875f, 640.25f, 30.5f), varregion.center, 0f)
        assertPreservesOrientationAndFar(varregion)

        // Large grid coordinates (> 256,000m, even > 2^24) retain exact sub-meter precision via 64-bit integer delta
        val hugeRootX = 100_000L * 256L // 25,600,000 m (> 2^24 where Float ULP is 2.0m)
        val hugeRootY = 200_000L * 256L // 51,200,000 m (> 2^25 where Float ULP is 4.0m)
        val hugeTranslated =
            AgentUpdateCoordinator.translateCameraForRegion(
                base,
                regionHandle(hugeRootX, hugeRootY),
                regionHandle(hugeRootX + 256L, hugeRootY - 256L),
            )
        assertVec3Equals(Vec3(-5.875f, 384.25f, 30.5f), hugeTranslated.center, 0f)
        assertPreservesOrientationAndFar(hugeTranslated)

        // Same handle returns snapshot unchanged
        assertEquals(base, AgentUpdateCoordinator.translateCameraForRegion(base, rootHandle, rootHandle))

        // Zero root or target handle returns snapshot unchanged
        assertEquals(base, AgentUpdateCoordinator.translateCameraForRegion(base, 0L, rootHandle))
        assertEquals(base, AgentUpdateCoordinator.translateCameraForRegion(base, rootHandle, 0L))
        assertEquals(base, AgentUpdateCoordinator.translateCameraForRegion(base, 0L, 0L))
    }

    // ---- Session integration tests --------------------------------------------------------------

    private class ScriptedCaps {
        val queues = ScriptedEventQueues()

        fun queue(sim: String) = queues.queue(sim)

        fun seed(sim: String) = "http://caps.test/$sim/seed"

        fun eq(sim: String) = "http://caps.test/$sim/eq"

        fun http() = FakeHttp { url, _ ->
            val sim = url.removePrefix("http://caps.test/").substringBefore('/')
            when {
                url.endsWith("/seed") -> {
                    HttpResponse(200, Llsd.toXml(mapOf("EventQueueGet" to eq(sim))).toByteArray())
                }

                url.endsWith("/eq") -> {
                    queue(sim).pollResponse()
                }

                else -> {
                    HttpResponse(404, ByteArray(0))
                }
            }
        }
    }

    private fun loginResult(
        sim: FakeSim,
        seed: String = "",
    ) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 77,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = seed,
        firstName = "Test",
        lastName = "Resident",
        regionX = sim.gridX * 256,
        regionY = sim.gridY * 256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = null,
        mfaHash = null,
        raw = emptyMap(),
    )

    @Test
    fun seatedAvatarOnMovingVehicleUpdatesWorldPositionImmediatelyOnObjectUpdates() = runBlocking {
        FakeSim("VehicleSim").use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s = ViewerSession(FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(loginResult(sim))

            // Rez a vehicle at (100, 100, 25) rotated +90 deg around Z, and seat our avatar at local offset (2, 0, 1).
            // Expected world position: (100, 100, 25) + rotZ(90deg)*(2, 0, 1) = (100, 102, 26).
            val rot90 = Quat.aroundZ((PI / 2.0).toFloat())
            val vehicle1 = ObjectSpec(localId = 500L, position = Vec3(100f, 100f, 25f), rotation = rot90)
            val seatedMe =
                ObjectSpec(
                    localId = 501L,
                    fullId = sim.agent,
                    parent = 500L,
                    pcode = PCode.AVATAR,
                    position = Vec3(2f, 0f, 1f),
                )
            sim.inject(Outgoing(Msg.ObjectUpdate, ObjectPackets.full(vehicle1), false))
            sim.inject(Outgoing(Msg.ObjectUpdate, ObjectPackets.full(seatedMe), false))

            val pos1 =
                s.agentPosition.awaitStateValue(timeoutMs = 1_500, what = "seated world pos (100, 102)") {
                    it?.takeIf { p -> abs(p.x - 100f) < 0.05f && abs(p.y - 102f) < 0.05f }
                }
            assertTrue("avatar should be marked seated", s.isSeated.value)
            assertVec3Equals(Vec3(100f, 102f, 26f), pos1, 0.05f)

            // Move the parent vehicle to (180, 140, 30) with identity rotation -> avatar world pos = (182, 140, 31).
            // Must trigger immediately in onMessage (< 400ms), without waiting for the 1s agentUpdateLoop heartbeat.
            val t0 = System.currentTimeMillis()
            val vehicle2 = ObjectSpec(localId = 500L, position = Vec3(180f, 140f, 30f), rotation = Quat.IDENTITY)
            sim.inject(Outgoing(Msg.ObjectUpdate, ObjectPackets.full(vehicle2), false))

            val pos2 =
                s.agentPosition.awaitStateValue(timeoutMs = 800, what = "moved vehicle world pos (182, 140)") {
                    it?.takeIf { p -> abs(p.x - 182f) < 0.05f && abs(p.y - 140f) < 0.05f }
                }
            val elapsed = System.currentTimeMillis() - t0
            assertVec3Equals(Vec3(182f, 140f, 31f), pos2, 0.05f)
            assertTrue("expected immediate update on object packet, took ${elapsed}ms", elapsed < 800)

            s.logout()
            scope.cancel()
        }
    }

    @Test
    fun arrivalMessagesApplyLookAtHeadingAndPositionBeforeSendingAgentUpdate() = runBlocking {
        FakeSim("ArrivalSim").use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s = ViewerSession(FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(loginResult(sim))

            // 1. AgentMovementComplete with lookAt = North (0, 1, 0)
            sim.agentUpdates.clear()
            val northYaw = (PI / 2.0).toFloat()
            sim.inject(
                Outgoing(
                    Msg.AgentMovementComplete,
                    WireWriter()
                        .uuid(sim.agent)
                        .uuid(UUID.randomUUID())
                        .vec3(60f, 70f, 28f)
                        .vec3(0f, 1f, 0f)
                        .u64((1000L * 256 shl 32) or (1001L * 256))
                        .u32(0)
                        .u16(0)
                        .toByteArray(),
                    true,
                ),
            )
            val afterMoveComplete =
                sim.awaitState(what = "north AgentUpdate") {
                    sim.agentUpdates.map(::decodeAgentUpdate).lastOrNull {
                        abs(it.cameraCenter.x - 60f) < 0.05f && abs(it.atAxis.y - 1f) < 0.05f
                    }
                }
            val _ = s.agentPosition.awaitState(what = "AgentMovementComplete position") { pos ->
                pos != null && pos.x == 60f && pos.y == 70f
            }
            assertEquals(northYaw, s.bodyYawRadians, 1e-3f)
            assertEquals(sin(northYaw / 2f), afterMoveComplete.bodyRot.z, 1e-3f)

            // 2. TeleportLocal with lookAt = South (0, -1, 0)
            sim.agentUpdates.clear()
            val southYaw = (-PI / 2.0).toFloat()
            sim.inject(
                Outgoing(
                    Msg.TeleportLocal,
                    WireWriter()
                        .uuid(sim.agent)
                        .u32(0)
                        .vec3(210f, 45f, 35f)
                        .vec3(0f, -1f, 0f)
                        .u32(0)
                        .toByteArray(),
                    true,
                ),
            )
            val afterLocalTp =
                sim.awaitState(what = "south AgentUpdate") {
                    sim.agentUpdates.map(::decodeAgentUpdate).lastOrNull {
                        abs(it.cameraCenter.x - 210f) < 0.05f && abs(it.atAxis.y + 1f) < 0.05f
                    }
                }
            val _ = s.agentPosition.awaitState(what = "TeleportLocal position") { pos ->
                pos != null && pos.x == 210f && pos.y == 45f
            }
            assertEquals(southYaw, s.bodyYawRadians, 1e-3f)
            assertEquals(sin(southYaw / 2f), afterLocalTp.bodyRot.z, 1e-3f)

            s.logout()
            scope.cancel()
        }
    }

    @Test
    fun eventQueueAndUdpCrossedRegionApplyInfoPositionAndLookAtHeading() = runBlocking {
        FakeSim("West", 1000, 1001).use { west ->
            FakeSim("East", 1001, 1001).use { east ->
                FakeSim("North", 1001, 1002).use { north ->
                    val caps = ScriptedCaps()
                    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                    val s = ViewerSession(caps.http(), scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                    s.connect(loginResult(west, caps.seed("west")))
                    val _ = s.region.awaitStateValue(what = "West region") { it?.takeIf { r -> r.name == "West" } }

                    // EventQueue CrossedRegion with Position & LookAt inside Info (canonical SL/OpenSim schema)
                    val loopback = byteArrayOf(127, 0, 0, 1)
                    caps.queue("west").add(
                        mapOf(
                            "message" to "CrossedRegion",
                            "body" to
                                mapOf(
                                    "RegionData" to
                                        listOf(
                                            mapOf(
                                                "SimIP" to loopback,
                                                "SimPort" to east.socket.localPort,
                                                "SeedCapability" to caps.seed("east"),
                                                // Stale/legacy values in RegionData must be overridden by Info
                                                "Position" to listOf(1.0, 1.0, 1.0),
                                                "LookAt" to listOf(1.0, 0.0, 0.0),
                                            ),
                                        ),
                                    "Info" to
                                        listOf(
                                            mapOf(
                                                "Position" to listOf(4.0, 130.0, 26.0),
                                                "LookAt" to listOf(0.0, 1.0, 0.0), // North (+pi/2)
                                            ),
                                        ),
                                ),
                        ),
                    )
                    val _ = s.region.awaitStateValue(what = "East region") { it?.takeIf { r -> r.name == "East" } }
                    val firstEastUpdate =
                        east.awaitState(what = "first East AgentUpdate") {
                            east.agentUpdates.map(::decodeAgentUpdate).firstOrNull {
                                abs(it.cameraCenter.x - 4f) < 0.1f && abs(it.cameraCenter.y - 130f) < 0.1f
                            }
                        }
                    assertEquals(sin((PI / 4.0).toFloat()), firstEastUpdate.bodyRot.z, 1e-3f)
                    assertVec3Equals(Vec3(0f, 1f, 0f), firstEastUpdate.atAxis, 1e-3f)

                    // UDP CrossedRegion with position (50, 2, 29) and lookAt South (0, -1, 0)
                    val ipBytes = byteArrayOf(127, 0, 0, 1)
                    val portBytes =
                        byteArrayOf(
                            ((north.socket.localPort ushr 8) and 0xFF).toByte(),
                            (north.socket.localPort and 0xFF).toByte(),
                        )
                    val udpCrossBody =
                        WireWriter()
                            .uuid(west.agent)
                            .uuid(UUID.randomUUID()) // AgentData
                            .bytes(ipBytes)
                            .bytes(portBytes)
                            .u64((1001L * 256 shl 32) or (1002L * 256))
                            .str2(caps.seed("north")) // RegionData
                            .vec3(50f, 2f, 29f) // Info.Position
                            .vec3(0f, -1f, 0f) // Info.LookAt (South = -pi/2)
                            .toByteArray()
                    east.inject(Outgoing(Msg.CrossedRegion, udpCrossBody, true))

                    val _ = s.region.awaitStateValue(what = "North region") { it?.takeIf { r -> r.name == "North" } }
                    val firstNorthUpdate =
                        north.awaitState(what = "first North AgentUpdate") {
                            north.agentUpdates.map(::decodeAgentUpdate).firstOrNull {
                                abs(it.cameraCenter.x - 50f) < 0.1f && abs(it.cameraCenter.y - 2f) < 0.1f
                            }
                        }
                    assertEquals(sin((-PI / 4.0).toFloat()), firstNorthUpdate.bodyRot.z, 1e-3f)
                    assertVec3Equals(Vec3(0f, -1f, 0f), firstNorthUpdate.atAxis, 1e-3f)

                    s.logout()
                    scope.cancel()
                }
            }
        }
    }

    @Test
    fun childCircuitsReceiveActiveCameraPoseAndDrawDistanceWithZeroControlFlags() = runBlocking {
        FakeSim("RootSim", 1000, 1001).use { root ->
            FakeSim("ChildSim", 1001, 1001).use { child ->
                val caps = ScriptedCaps()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val s = ViewerSession(caps.http(), scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                s.connect(loginResult(root, caps.seed("root")))
                val _ = s.region.awaitStateValue(what = "RootSim region") { it?.takeIf { r -> r.name == "RootSim" } }

                // Configure active camera pose (pitched up) and custom draw distance
                s.updateDrawDistance(256f)
                s.updateCameraPose(eye = Vec3(120f, 130f, 35f), center = Vec3(121f, 130f, 36f))

                // Announce child neighbour via EnableSimulator
                val loopback = byteArrayOf(127, 0, 0, 1)
                caps.queue("root").add(
                    mapOf(
                        "message" to "EnableSimulator",
                        "body" to
                            mapOf(
                                "SimulatorInfo" to
                                    listOf(
                                        mapOf(
                                            "Handle" to ByteArray(8),
                                            "IP" to loopback,
                                            "Port" to child.socket.localPort,
                                        ),
                                    ),
                            ),
                    ),
                )
                val _ = child.awaitPacket(Msg.UseCircuitCode)

                // 1. Trigger movement on root: root gets AT_POS, child gets active camera pose,
                // 256m far clip, and zero control flags.
                child.agentUpdates.clear()
                s.setMovement(forward = 1, strafe = 0, mouselook = true)
                val childMoveUpdate =
                    child.awaitState(what = "child move AgentUpdate") {
                        child.agentUpdates.map(::decodeAgentUpdate).lastOrNull {
                            abs(it.cameraCenter.x - 120f) < 0.1f && abs(it.farMeters - 256f) < 0.5f
                        }
                    }
                assertEquals(0L, childMoveUpdate.controlFlags)
                assertTrue(
                    "child AgentUpdate must include pitch-aware headRotation",
                    abs(childMoveUpdate.headRot.y) > 0.3f,
                )

                val rootMoveUpdate =
                    root.awaitState(what = "root move AgentUpdate") {
                        root.agentUpdates.map(::decodeAgentUpdate).lastOrNull {
                            (it.controlFlags and AgentControl.AT_POS) != 0L && abs(it.farMeters - 256f) < 0.5f
                        }
                    }
                assertVec3Equals(Vec3(120f, 130f, 35f), rootMoveUpdate.cameraCenter, 0.1f)
                assertTrue((rootMoveUpdate.controlFlags and AgentControl.MOUSELOOK) != 0L)

                // 2. Child completes RegionHandshake -> immediately receives AgentUpdate with
                // active camera pose and zero control flags.
                child.agentUpdates.clear()
                val handshakeBody =
                    WireWriter()
                        .u32(0)
                        .u8(13)
                        .str1("ChildSim")
                        .uuid(UUID.randomUUID())
                        .bool(false)
                        .f32(20f)
                        .f32(1f)
                        .uuid(UUID.randomUUID())
                        .also { w ->
                            repeat(4) { w.uuid(UUID(0, 0)) }
                            repeat(4) { w.uuid(UUID(9, it.toLong())) }
                            repeat(4) { w.f32(10f + it) }
                            repeat(4) { w.f32(40f) }
                        }.toByteArray()
                child.inject(Outgoing(Msg.RegionHandshake, handshakeBody, true))
                val childHandshakeUpdate =
                    child.awaitState(what = "child handshake AgentUpdate") {
                        child.agentUpdates.map(::decodeAgentUpdate).lastOrNull {
                            abs(it.cameraCenter.x - 120f) < 0.1f && abs(it.farMeters - 256f) < 0.5f
                        }
                    }
                assertEquals(0L, childHandshakeUpdate.controlFlags)
                assertEquals(256f, childHandshakeUpdate.farMeters, 0.5f)

                // 3. Transport rebind -> child receives AgentUpdate with active camera pose,
                // 256m far clip, and zero control flags.
                child.agentUpdates.clear()
                assertTrue(s.rebindActiveTransport())
                val childRebindUpdate =
                    child.awaitState(what = "child rebind AgentUpdate") {
                        child.agentUpdates.map(::decodeAgentUpdate).lastOrNull {
                            abs(it.cameraCenter.x - 120f) < 0.1f && abs(it.farMeters - 256f) < 0.5f
                        }
                    }
                assertEquals(0L, childRebindUpdate.controlFlags)
                assertTrue(abs(childRebindUpdate.headRot.y) > 0.3f)
                assertEquals(ConnectionState.CONNECTED, s.state.value)

                s.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun eastNeighborReceivesTranslatedCameraCoordinatesAcrossAllFourAgentUpdatePaths() = runBlocking {
        FakeSim("RootSim", 1000, 1001).use { root ->
            FakeSim("EastSim", 1001, 1001).use { east ->
                val caps = ScriptedCaps()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val s = ViewerSession(caps.http(), scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                s.connect(loginResult(root, caps.seed("root")))
                val _ = s.region.awaitStateValue(what = "RootSim region") { it?.takeIf { r -> r.name == "RootSim" } }

                val eastHandle = regionHandle(1001L * 256L, 1001L * 256L)

                // First enable child without a handle, then announce the same child with its real handle
                // to verify enableChild populates a null handle in place without opening a duplicate circuit.
                s.enableChild("127.0.0.1", east.socket.localPort, handle = null)
                val _ = east.awaitPacket(Msg.UseCircuitCode)
                assertEquals(1, east.circuitCodeCount)

                val loopback = byteArrayOf(127, 0, 0, 1)
                caps.queue("root").add(
                    mapOf(
                        "message" to "EnableSimulator",
                        "body" to
                            mapOf(
                                "SimulatorInfo" to
                                    listOf(
                                        mapOf(
                                            "Handle" to regionHandleBytes(eastHandle),
                                            "IP" to loopback,
                                            "Port" to east.socket.localPort,
                                        ),
                                    ),
                            ),
                    ),
                )

                // Move camera to (250, 128, 30) near the eastern border of RootSim;
                // EastSim (+256m X) must receive CameraCenter = (-6, 128, 30).
                val expectedNeighborCenter = Vec3(-6f, 128f, 30f)

                // 1. sendAgentUpdate (camera / movement update)
                east.agentUpdates.clear()
                s.updateCameraPose(eye = Vec3(250f, 128f, 30f), center = Vec3(251f, 128f, 30f))
                val eastSendUpdate =
                    east.awaitState(what = "translated sendAgentUpdate on east child") {
                        east.agentUpdates.map(::decodeAgentUpdate).lastOrNull {
                            abs(it.cameraCenter.x - expectedNeighborCenter.x) < 0.05f &&
                                abs(it.cameraCenter.y - expectedNeighborCenter.y) < 0.05f &&
                                abs(it.cameraCenter.z - expectedNeighborCenter.z) < 0.05f
                        }
                    }
                assertEquals(0L, eastSendUpdate.controlFlags)
                assertEquals(1, east.circuitCodeCount)

                // Also verify root receives untranslated (250, 128, 30) with movement flags intact.
                root.agentUpdates.clear()
                east.agentUpdates.clear()
                s.setMovement(forward = 1, strafe = 0)
                val rootMoveUpdate =
                    root.awaitState(what = "untranslated root AgentUpdate") {
                        root.agentUpdates.map(::decodeAgentUpdate).lastOrNull {
                            (it.controlFlags and AgentControl.AT_POS) != 0L && abs(it.cameraCenter.x - 250f) < 0.05f
                        }
                    }
                assertVec3Equals(Vec3(250f, 128f, 30f), rootMoveUpdate.cameraCenter, 0.05f)
                val eastMoveUpdate =
                    east.awaitState(what = "translated child move AgentUpdate") {
                        east.agentUpdates.map(::decodeAgentUpdate).lastOrNull {
                            abs(it.cameraCenter.x - expectedNeighborCenter.x) < 0.05f
                        }
                    }
                assertVec3Equals(expectedNeighborCenter, eastMoveUpdate.cameraCenter, 0.05f)
                assertEquals(0L, eastMoveUpdate.controlFlags)

                // 2. Child RegionHandshake initialization
                east.agentUpdates.clear()
                val handshakeBody =
                    WireWriter()
                        .u32(0)
                        .u8(13)
                        .str1("EastSim")
                        .uuid(UUID.randomUUID())
                        .bool(false)
                        .f32(20f)
                        .f32(1f)
                        .uuid(UUID.randomUUID())
                        .also { w ->
                            repeat(4) { w.uuid(UUID(0, 0)) }
                            repeat(4) { w.uuid(UUID(9, it.toLong())) }
                            repeat(4) { w.f32(10f + it) }
                            repeat(4) { w.f32(40f) }
                        }.toByteArray()
                east.inject(Outgoing(Msg.RegionHandshake, handshakeBody, true))
                val eastHandshakeUpdate =
                    east.awaitState(what = "translated child RegionHandshake AgentUpdate") {
                        east.agentUpdates.map(::decodeAgentUpdate).lastOrNull {
                            abs(it.cameraCenter.x - expectedNeighborCenter.x) < 0.05f &&
                                abs(it.cameraCenter.y - expectedNeighborCenter.y) < 0.05f &&
                                abs(it.cameraCenter.z - expectedNeighborCenter.z) < 0.05f
                        }
                    }
                assertEquals(0L, eastHandshakeUpdate.controlFlags)

                // 3. Socket rebind recovery
                east.agentUpdates.clear()
                assertTrue(s.rebindActiveTransport())
                val eastRebindUpdate =
                    east.awaitState(what = "translated child rebind AgentUpdate") {
                        east.agentUpdates.map(::decodeAgentUpdate).lastOrNull {
                            abs(it.cameraCenter.x - expectedNeighborCenter.x) < 0.05f &&
                                abs(it.cameraCenter.y - expectedNeighborCenter.y) < 0.05f &&
                                abs(it.cameraCenter.z - expectedNeighborCenter.z) < 0.05f
                        }
                    }
                assertEquals(0L, eastRebindUpdate.controlFlags)

                // 4. Region entry broadcast in enterSimulator
                east.agentUpdates.clear()
                s.enterSimulator(
                    ip = "127.0.0.1",
                    port = root.socket.localPort,
                    seedCapability = caps.seed("root"),
                    initialPosition = floatArrayOf(250f, 128f, 30f),
                    startCapabilities = false,
                )
                val eastEnterUpdate =
                    east.awaitState(what = "translated enterSimulator initialChildUpdate") {
                        east.agentUpdates.map(::decodeAgentUpdate).firstOrNull {
                            abs(it.cameraCenter.z - 30f) < 0.05f
                        }
                    }
                assertVec3Equals(expectedNeighborCenter, eastEnterUpdate.cameraCenter, 0.05f)
                assertEquals(0L, eastEnterUpdate.controlFlags)

                s.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun regionCrossingTranslatesInitialChildUpdateUsingPromotedHandleBeforeAgentMovementComplete() = runBlocking {
        FakeSim("WestSim", 1000, 1001).use { west ->
            FakeSim("MiddleSim", 1001, 1001).use { middle ->
                FakeSim("EastSim", 1002, 1001).use { east ->
                    val caps = ScriptedCaps()
                    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                    val s = ViewerSession(caps.http(), scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                    s.connect(loginResult(west, caps.seed("west")))
                    val _ = s.region.awaitStateValue(what = "WestSim region") { it?.takeIf { r -> r.name == "WestSim" } }

                    val middleHandle = regionHandle(1001L * 256L, 1001L * 256L)
                    val eastHandle = regionHandle(1002L * 256L, 1001L * 256L)
                    s.enableChild("127.0.0.1", middle.socket.localPort, handle = middleHandle)
                    s.enableChild("127.0.0.1", east.socket.localPort, handle = eastHandle)
                    val _ = middle.awaitPacket(Msg.UseCircuitCode)
                    val _ = east.awaitPacket(Msg.UseCircuitCode)

                    // Cross from WestSim into promoted MiddleSim at (250, 128, 30).
                    // Before MiddleSim's AgentMovementComplete updates _region (which is still WestSim),
                    // enterSimulator must translate initialChildUpdate for EastSim using MiddleSim's
                    // promoted.handle (-256m -> x = -6f), NOT WestSim's stale _region.handle (-512m -> x = -262f).
                    east.agentUpdates.clear()
                    s.enterSimulator(
                        ip = "127.0.0.1",
                        port = middle.socket.localPort,
                        seedCapability = caps.seed("middle"),
                        initialPosition = floatArrayOf(250f, 128f, 30f),
                        startCapabilities = false,
                    )
                    val _ = s.region.awaitStateValue(what = "MiddleSim region") { it?.takeIf { r -> r.handle == middleHandle } }

                    val initialCrossUpdate =
                        east.awaitState(what = "initialChildUpdate translated by promoted.handle") {
                            east.agentUpdates.map(::decodeAgentUpdate).firstOrNull {
                                abs(it.cameraCenter.y - 128f) < 0.05f && abs(it.cameraCenter.z - 30f) < 0.05f
                            }
                        }
                    assertVec3Equals(Vec3(-6f, 128f, 30f), initialCrossUpdate.cameraCenter, 0.05f)
                    assertEquals(0L, initialCrossUpdate.controlFlags)

                    s.logout()
                    scope.cancel()
                }
            }
        }
    }
}
