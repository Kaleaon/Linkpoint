package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.AutoPilotState
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2

class SessionYawSyncTest {

    private val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }

    private fun buildLogin(sim: FakeSim): LoginResult = LoginResult(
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
        buddies = emptyList(),
        inventoryRootId = null,
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun agentMovementCompletePacket(
        agentId: UUID,
        pos: Vec3 = Vec3(128f, 128f, 30f),
        lookAt: Vec3,
    ): Outgoing {
        val body = WireWriter()
            .uuid(agentId)
            .uuid(UUID.randomUUID())
            .vec3(pos.x, pos.y, pos.z)
            .vec3(lookAt.x, lookAt.y, lookAt.z)
            .u64((1000L * 256L shl 32) or (1001L * 256L))
            .u32(0)
            .u16(0)
            .toByteArray()
        return Outgoing(Msg.AgentMovementComplete, body, reliable = true)
    }

    private fun teleportLocalPacket(
        agentId: UUID,
        pos: Vec3 = Vec3(140f, 140f, 30f),
        lookAt: Vec3,
    ): Outgoing {
        val body = WireWriter()
            .uuid(agentId)
            .u32(0)
            .vec3(pos.x, pos.y, pos.z)
            .vec3(lookAt.x, lookAt.y, lookAt.z)
            .u32(0)
            .toByteArray()
        return Outgoing(Msg.TeleportLocal, body, reliable = true)
    }

    @Test
    fun `enterSimulator AgentMovementComplete and TeleportLocal emit parsed lookAt yaw on forcedYawEvents`() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(http = noHttp, scope = scope)
            try {
                session.connect(buildLogin(sim))
                assertEquals(ConnectionState.CONNECTED, session.state.value)

                // 1. enterSimulator with North initialLookAt emits +PI/2 before AgentMovementComplete.
                val enterEvents = CopyOnWriteArrayList<Float>()
                val enterCollector = launch(start = CoroutineStart.UNDISPATCHED) {
                    session.forcedYawEvents.collect { enterEvents.add(it) }
                }
                session.enterSimulator(
                    ip = "127.0.0.1",
                    port = sim.socket.localPort,
                    seedCapability = "",
                    initialPosition = floatArrayOf(128f, 128f, 30f),
                    initialLookAt = floatArrayOf(0f, 1f, 0f), // North (+PI/2)
                    startCapabilities = false,
                )
                enterCollector.cancel()
                assertTrue("enterSimulator must emit initialLookAt yaw", enterEvents.isNotEmpty())
                assertEquals((PI / 2.0).toFloat(), enterEvents.first(), 1e-4f)

                // 2. Incoming.AgentMovementComplete with South lookAt emits -PI/2.
                val amcYawDeferred = async(start = CoroutineStart.UNDISPATCHED) {
                    withTimeout(5_000L) { session.forcedYawEvents.first() }
                }
                sim.inject(agentMovementCompletePacket(sim.agent, lookAt = Vec3(0f, -1f, 0f)))
                val amcYaw = amcYawDeferred.await()
                assertEquals((-PI / 2.0).toFloat(), amcYaw, 1e-4f)
                assertEquals((-PI / 2.0).toFloat(), session.bodyYawRadians, 1e-4f)

                // 3. Incoming.TeleportLocal with West lookAt emits +/-PI.
                val tpYawDeferred = async(start = CoroutineStart.UNDISPATCHED) {
                    withTimeout(5_000L) { session.forcedYawEvents.first() }
                }
                sim.inject(teleportLocalPacket(sim.agent, lookAt = Vec3(-1f, 0f, 0f)))
                val tpYaw = tpYawDeferred.await()
                assertEquals(0f, abs(CameraRig.wrapAngle(tpYaw - PI.toFloat())), 1e-4f)
                assertEquals(0f, abs(CameraRig.wrapAngle(session.bodyYawRadians - PI.toFloat())), 1e-4f)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun `stepAutoPilot throttles tiny yaw changes and stopAutoPilot emits final heading preventing coupled snap-back`() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(http = noHttp, scope = scope)
            try {
                session.connect(buildLogin(sim))
                assertEquals(ConnectionState.CONNECTED, session.state.value)

                val emittedYaws = CopyOnWriteArrayList<Float>()
                val collector = launch(start = CoroutineStart.UNDISPATCHED) {
                    session.forcedYawEvents.collect { emittedYaws.add(it) }
                }

                // Start walking straight North from (128, 128) toward (128, 148).
                session.setAgentPositionForTest(Vec3(128f, 128f, 30f))
                assertTrue(session.startAutoPilotTo(128f, 148f, z = null, label = "North Spot"))
                yield()
                assertTrue(session.autoPilot.value is AutoPilotState.WalkingTo)
                assertEquals(1, emittedYaws.size)
                assertEquals((PI / 2.0).toFloat(), emittedYaws[0], 1e-4f)

                // Step along virtually the same heading (< 0.01 rad delta): must not emit duplicate events.
                session.setAgentPositionForTest(Vec3(128.05f, 134f, 30f))
                session.stepAutoPilot()
                yield()
                assertEquals("Tiny heading delta must be throttled", 1, emittedYaws.size)

                // Shift position so target bearing changes by > 0.01 rad (toward Northwest).
                session.setAgentPositionForTest(Vec3(134f, 142f, 30f))
                session.stepAutoPilot()
                yield()
                val expectedNwYaw = atan2(148.0 - 142.0, 128.0 - 134.0).toFloat()
                assertEquals("Heading change > 0.01 rad must emit", 2, emittedYaws.size)
                assertEquals(expectedNwYaw, emittedYaws[1], 1e-4f)

                // Stop AutoPilot: must emit final heading on forcedYawEvents.
                session.stopAutoPilot()
                yield()
                assertEquals(AutoPilotState.Idle, session.autoPilot.value)
                assertEquals("stopAutoPilot must emit final heading", 3, emittedYaws.size)
                val finalYaw = emittedYaws.last()
                assertEquals(expectedNwYaw, finalYaw, 1e-4f)
                assertEquals(expectedNwYaw, session.bodyYawRadians, 1e-4f)

                collector.cancel()

                // Applying the emitted final heading to CameraRig prevents coupled snap-back on the next tick.
                for (mode in listOf(CameraMode.ORBIT, CameraMode.MOUSELOOK)) {
                    for (offset in listOf(0f, 0.35f)) {
                        val rig = CameraRig()
                        rig.mode = mode
                        rig.yaw = 0f // stale pre-AutoPilot East heading
                        rig.lockedYawOffset = offset

                        rig.applyForcedAvatarYaw(CameraRig.wrapAngle(finalYaw))

                        val step = CameraRig.resolveMovementStep(
                            mode = rig.mode,
                            cameraYaw = rig.yaw,
                            lockedYawOffset = rig.lockedYawOffset,
                            currentAvatarYaw = finalYaw,
                            lastDispatchedAvatarYaw = finalYaw,
                            hasMovementInput = false,
                            explicitTurn = 0,
                            stateChanged = false,
                            moveRefreshDue = true,
                            autoPilotIdle = true,
                            cameraTurnPulseActive = false,
                        )
                        assertFalse("Mode $mode offset $offset must not dispatch snap-back after stopAutoPilot", step.shouldDispatch)
                        assertEquals(finalYaw, step.avatarYaw, 1e-4f)
                    }
                }

                // Decoupled modes must leave camera yaw untouched while keeping avatar heading synchronized.
                for (mode in listOf(CameraMode.FOCUS, CameraMode.FREE_PAN)) {
                    val rig = CameraRig()
                    rig.mode = mode
                    rig.yaw = -1.1f

                    rig.applyForcedAvatarYaw(CameraRig.wrapAngle(finalYaw))

                    assertEquals("Decoupled mode $mode must preserve camera yaw", -1.1f, rig.yaw, 1e-5f)
                    val step = CameraRig.resolveMovementStep(
                        mode = rig.mode,
                        cameraYaw = rig.yaw,
                        lockedYawOffset = rig.lockedYawOffset,
                        currentAvatarYaw = finalYaw,
                        lastDispatchedAvatarYaw = finalYaw,
                        hasMovementInput = false,
                        explicitTurn = 0,
                        stateChanged = false,
                        moveRefreshDue = true,
                        autoPilotIdle = true,
                        cameraTurnPulseActive = false,
                    )
                    assertFalse(step.shouldDispatch)
                    assertEquals(finalYaw, step.avatarYaw, 1e-4f)
                }
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }
}
