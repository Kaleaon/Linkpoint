package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.AutoPilotState
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.ParcelFlags
import app.linkpoint.core.net.AgentControl
import app.linkpoint.core.net.BasicNetworkMonitor
import app.linkpoint.core.net.ErrorRecoveryManager
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

class AutoPilotStepTest {

    private val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }

    private suspend fun connectSession(
        sim: FakeSim,
        foregroundIdleUpdateIntervalMs: Long = 1_000L,
    ): Pair<ViewerSession, CoroutineScope> {
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val s = createTestViewerSession(
            noHttp,
            sc,
            foregroundIdleUpdateIntervalMs = foregroundIdleUpdateIntervalMs,
        )
        s.connect(
            LoginResult(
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
            ),
        )
        val _ = s.region.awaitStateValue(what = "region handle") { it?.takeIf { r -> r.handle != 0L } }
        return s to sc
    }

    private suspend fun connectSessionWithEventQueue(sim: FakeSim): Triple<ViewerSession, CoroutineScope, ScriptedEventQueue> {
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val eq = ScriptedEventQueue()
        val http = FakeHttp { url, _ ->
            when {
                url.endsWith("/seed") -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("EventQueueGet" to "http://caps.test/eq")).toByteArray(),
                )

                url.endsWith("/eq") -> eq.pollResponse()

                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val s = createTestViewerSession(http, sc)
        s.connect(
            LoginResult(
                agentId = sim.agent.toString(),
                sessionId = UUID.randomUUID().toString(),
                secureSessionId = "",
                circuitCode = 99,
                simIp = "127.0.0.1",
                simPort = sim.socket.localPort,
                seedCapability = "http://caps.test/seed",
                firstName = "Test",
                lastName = "Resident",
                regionX = 256000,
                regionY = 256256,
                message = "",
                buddies = emptyList(),
                inventoryRootId = null,
                mfaHash = null,
                raw = emptyMap(),
            ),
        )
        val _ = s.region.awaitStateValue(what = "region handle") { it?.takeIf { r -> r.handle != 0L } }
        return Triple(s, sc, eq)
    }

    private fun parcelPropertiesEvent(localId: Int, name: String, parcelFlags: Long): Map<String, Any> = mapOf(
        "message" to "ParcelProperties",
        "body" to mapOf(
            "ParcelData" to listOf(
                mapOf(
                    "LocalID" to localId,
                    "Name" to name,
                    "ParcelFlags" to parcelFlags,
                ),
            ),
        ),
    )

    private fun avatarAnimationPacket(avatarId: UUID, vararg animIds: UUID): Outgoing {
        val w = WireWriter()
        w.uuid(avatarId)
        w.u8(animIds.size)
        animIds.forEachIndexed { idx, id ->
            w.uuid(id)
            w.s32(idx + 1)
        }
        w.u8(0)
        w.u8(0)
        return Outgoing(Msg.AvatarAnimation, w.toByteArray(), reliable = true)
    }

    @Test
    fun threeDAutopilotDoesNotStallIn35To40mDeadband() = runBlocking {
        FakeSim().use { sim ->
            val (s, sc) = connectSession(sim)
            try {
                // Start directly under a 3D target 3.75m higher (previously stalled in 3.5m..4.0m gap).
                s.setAgentPositionForTest(Vec3(128f, 128f, 30f))
                assertTrue(s.startAutoPilotTo(128f, 128f, 33.75f, label = "Ledge"))
                assertTrue(s.autoPilot.value is AutoPilotState.WalkingTo)
                assertTrue("3.75m dz must engage flight", s.locomotion.value.isFlying)
                assertEquals("3.75m dz must apply upward thrust", 1, s.locomotion.value.up)

                // Once within arrival Z tolerance (3.4m), autopilot arrives cleanly and hovers without dropping flight.
                s.setAgentPositionForTest(Vec3(128f, 128f, 30.35f))
                s.stepAutoPilot()
                assertEquals(AutoPilotState.Idle, s.autoPilot.value)
                assertTrue(s.locomotion.value.isFlying)
                assertEquals(0, s.locomotion.value.up)

                // Symmetric downward check: 3.75m below engages flight with downward thrust.
                s.setFlying(false)
                s.setAgentPositionForTest(Vec3(128f, 128f, 40f))
                assertTrue(s.startAutoPilotTo(128f, 128f, 36.25f, label = "Lower Ledge"))
                assertTrue(s.locomotion.value.isFlying)
                assertEquals(-1, s.locomotion.value.up)
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun threeDDescentMaintainsFlightHysteresisWithoutMidAirDrop() = runBlocking {
        FakeSim().use { sim ->
            val (s, sc) = connectSession(sim)
            try {
                s.setAgentPositionForTest(Vec3(100f, 128f, 50f))
                assertTrue(s.startAutoPilotTo(128f, 128f, 40f, label = "Sky Deck"))
                assertTrue(s.locomotion.value.isFlying)
                assertEquals(-1, s.locomotion.value.up)
                assertEquals(1, s.locomotion.value.forward)

                // Descending through 3.8m, 3.0m, and 1.0m while still horizontally away must stay flying.
                for (z in listOf(43.8f, 43.0f, 41.0f)) {
                    s.setAgentPositionForTest(Vec3(118f, 128f, z))
                    s.stepAutoPilot()
                    assertTrue(s.autoPilot.value is AutoPilotState.WalkingTo)
                    assertTrue("Must not drop flight mid-air at z=$z", s.locomotion.value.isFlying)
                    assertEquals(1, s.locomotion.value.forward)
                }

                // Arrival halts directional movement while preserving hover flight.
                s.setAgentPositionForTest(Vec3(127.5f, 128f, 41.0f))
                s.stepAutoPilot()
                assertEquals(AutoPilotState.Idle, s.autoPilot.value)
                assertTrue(s.locomotion.value.isFlying)
                assertEquals(0, s.locomotion.value.forward)
                assertEquals(0, s.locomotion.value.up)
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun twoDMinimapWalkIgnoresTerrainSlopeHeightDifference() = runBlocking {
        FakeSim().use { sim ->
            val (s, sc) = connectSession(sim)
            try {
                s.setAgentPositionForTest(Vec3(100f, 100f, 22f))
                assertTrue(s.startAutoPilotTo(120f, 100f, z = null, label = "Mini-Map"))
                val active = s.autoPilot.value as AutoPilotState.WalkingTo
                assertNull("2D minimap walk must keep targetZ null", active.targetZ)
                assertFalse("2D minimap walk must not engage flight", s.locomotion.value.isFlying)

                // Avatar walks up a 14m hill to (119.5, 100, 36) -> arrives based on horizontal distance only.
                s.setAgentPositionForTest(Vec3(119.5f, 100f, 36f))
                s.stepAutoPilot()
                assertEquals(AutoPilotState.Idle, s.autoPilot.value)
                assertFalse(s.locomotion.value.isFlying)
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun coarseFollowDescendsBelowCurrentAltitude() = runBlocking {
        FakeSim().use { sim ->
            val (s, sc) = connectSession(sim)
            try {
                val targetId = UUID.randomUUID()
                // CoarseLocationUpdate z byte is multiplied by 4m: 6*4=24m for target, while self is at 48m.
                sim.inject(
                    Outgoing(
                        Msg.CoarseLocationUpdate,
                        WireWriter().u8(2).u8(128).u8(128).u8(12).u8(140).u8(128).u8(6)
                            .u16(0).u16(0xFFFF).u8(2).uuid(sim.agent).uuid(targetId).toByteArray(),
                        false,
                    ),
                )
                val _ = s.nearby.awaitStateValue(what = "target avatar in nearby") { list -> list.firstOrNull { it.id == targetId } }

                s.setAgentPositionForTest(Vec3(128f, 128f, 48f))
                assertTrue(s.startFollowAvatar(targetId, "Lower Friend"))
                assertTrue(s.autoPilot.value is AutoPilotState.Following)
                assertTrue("Coarse follow must fly to descend toward lower target", s.locomotion.value.isFlying)
                assertEquals("Coarse follow must descend (up = -1)", -1, s.locomotion.value.up)
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun autoPilotReturnsToIdleOnManualOverrideTeleportAndTeardown() = runBlocking {
        FakeSim().use { sim ->
            val (s, sc) = connectSession(sim)
            try {
                s.setAgentPositionForTest(Vec3(100f, 100f, 25f))

                // 1. Manual movement override clears autopilot.
                assertTrue(s.startAutoPilotTo(160f, 160f, z = null, label = "Mini-Map"))
                assertTrue(s.autoPilot.value is AutoPilotState.WalkingTo)
                s.setMovement(forward = 1, strafe = 0, fromAutoPilot = false)
                assertEquals(AutoPilotState.Idle, s.autoPilot.value)

                // 2. Local teleport clears autopilot.
                assertTrue(s.startAutoPilotTo(160f, 160f, z = null, label = "Mini-Map"))
                assertTrue(s.autoPilot.value is AutoPilotState.WalkingTo)
                assertTrue(s.teleportLocal(140f, 140f, 25f))
                assertEquals(AutoPilotState.Idle, s.autoPilot.value)

                // 3. Disconnect teardown clears autopilot.
                assertTrue(s.startAutoPilotTo(160f, 160f, z = null, label = "Mini-Map"))
                assertTrue(s.autoPilot.value is AutoPilotState.WalkingTo)
                s.logout()
                assertEquals(AutoPilotState.Idle, s.autoPilot.value)
            } finally {
                if (s.state.value != ConnectionState.DISCONNECTED) {
                    s.logout()
                }
                sc.cancel()
            }
        }
    }

    @Test
    fun concurrentStepAutoPilotDoesNotResurrectCancelledAutoPilot() = runBlocking {
        FakeSim().use { sim ->
            val (s, sc) = connectSession(sim)
            val stop = java.util.concurrent.atomic.AtomicBoolean(false)
            val stepper = kotlin.concurrent.thread(name = "autopilot-step-race") {
                while (!stop.get()) {
                    s.stepAutoPilot()
                }
            }
            try {
                s.setAgentPositionForTest(Vec3(100f, 100f, 25f))
                repeat(2_000) {
                    assertTrue(s.startAutoPilotTo(160f, 160f, z = null, label = "Mini-Map", announce = false))
                    s.setMovement(forward = 1, strafe = 0, fromAutoPilot = false)
                    assertEquals(AutoPilotState.Idle, s.autoPilot.value)

                    assertTrue(s.startAutoPilotTo(160f, 160f, z = null, label = "Mini-Map", announce = false))
                    assertTrue(s.teleportLocal(140f, 140f, 25f, recordHistory = false))
                    assertEquals(AutoPilotState.Idle, s.autoPilot.value)
                }
            } finally {
                stop.set(true)
                stepper.join(5_000L)
                if (s.state.value != ConnectionState.DISCONNECTED) {
                    s.logout()
                }
                sc.cancel()
            }
        }
    }

    @Test
    fun seatedTargetAvatarResolvesWorldPositionForDistanceAutoPilotAndTeleportAndFallsBackToCoarse() = runBlocking {
        FakeSim().use { sim ->
            val (s, sc) = connectSession(sim)
            try {
                val targetId = UUID.randomUUID()
                val seatLocalId = 700L
                val avatarLocalId = 701L

                // Seat prim at (180, 90, 25), target avatar seated at local offset (0, 0, 0.5).
                s.scene.putForTest(
                    SimObject(
                        localId = seatLocalId,
                        fullId = UUID(7, seatLocalId),
                        parentId = 0L,
                        pcode = PCode.PRIM,
                        position = Vec3(180f, 90f, 25f),
                        rotation = Quat.IDENTITY,
                    ),
                )
                s.scene.putForTest(
                    SimObject(
                        localId = avatarLocalId,
                        fullId = targetId,
                        parentId = seatLocalId,
                        pcode = PCode.AVATAR,
                        position = Vec3(0f, 0f, 0.5f),
                        rotation = Quat.IDENTITY,
                    ),
                )

                // 1. resolveAvatarWorldPosition returns (180, 90, 25.5), not raw local (0, 0, 0.5).
                val resolved = s.resolveAvatarWorldPosition(targetId)
                assertEquals(Vec3(180f, 90f, 25.5f), resolved)

                // 2. computeDistanceToAvatar from (170, 90, 25.5) is exactly 10.0m, not ~192m to origin.
                s.setAgentPositionForTest(Vec3(170f, 90f, 25.5f))
                val dist = s.computeDistanceToAvatar(targetId)
                assertEquals(10.0f, dist!!, 1e-3f)

                // 3. stepAutoPilot (Following) steers east (+X, yaw ~ 0 rad) toward (180, 90, 25.5) instead of origin.
                assertTrue(s.startFollowAvatar(targetId, "Seated Friend"))
                val following = s.autoPilot.value as AutoPilotState.Following
                assertEquals(10.0f, following.distanceMeters, 1e-2f)
                assertEquals(1, s.locomotion.value.forward)
                assertEquals(0f, s.bodyYawRadians, 0.05f)

                // Moving near (178.5, 90, 25.5) puts us within stopDistance (2.5m) -> stops walking forward.
                s.setAgentPositionForTest(Vec3(178.5f, 90f, 25.5f))
                s.stepAutoPilot()
                assertEquals(0, s.locomotion.value.forward)

                // 4. teleportToAvatar targets ~(178.5, 90, 25.5) (1.5m personal-space offset from (180, 90, 25.5)).
                s.setAgentPositionForTest(Vec3(170f, 90f, 25.5f))
                assertTrue(s.teleportToAvatar(targetId))
                val tpMsg = s.chat.value.lastOrNull { it.text.contains("Teleporting to") }?.text
                assertTrue("Expected teleport near (178, 90, 25), got: $tpMsg", tpMsg?.contains("(178, 90, 25)") == true)

                // 5. Missing parent prim falls back to _nearby coarse coordinates instead of raw local (0, 0, 0.5).
                val orphanTargetId = UUID.randomUUID()
                s.scene.putForTest(
                    SimObject(
                        localId = 702L,
                        fullId = orphanTargetId,
                        parentId = 9999L, // missing parent
                        pcode = PCode.AVATAR,
                        position = Vec3(0f, 0f, 0.5f),
                        rotation = Quat.IDENTITY,
                    ),
                )
                sim.inject(
                    Outgoing(
                        Msg.CoarseLocationUpdate,
                        WireWriter().u8(2).u8(170).u8(90).u8(6).u8(210).u8(120).u8(10)
                            .u16(0).u16(0xFFFF).u8(2).uuid(sim.agent).uuid(orphanTargetId).toByteArray(),
                        false,
                    ),
                )
                val _ = s.nearby.awaitStateValue(what = "orphan target in nearby") { list -> list.firstOrNull { it.id == orphanTargetId } }
                val fallbackPos = s.resolveAvatarWorldPosition(orphanTargetId)
                assertEquals(Vec3(210f, 120f, 40f), fallbackPos)
            } finally {
                if (s.state.value != ConnectionState.DISCONNECTED) {
                    s.logout()
                }
                sc.cancel()
            }
        }
    }

    @Test
    fun startAutoPilotToAndTeleportLocalReturnFalseWhenDisconnectedOrReconnecting() = runBlocking {
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val sim = FakeSim("AutoPilotReconnectSim")
        val monitor = BasicNetworkMonitor(initialOnline = true)
        val recovery = ErrorRecoveryManager(monitor, sc)
        val s = createTestViewerSession(
            http = noHttp,
            scope = sc,
            silenceTimeoutMs = 250L,
            watchdogIntervalMs = 50L,
            networkMonitor = monitor,
            errorRecoveryManager = recovery,
            reconnectProbeMs = 2_000L,
        )
        try {
            // 1. Disconnected before login: must return false without throwing.
            assertEquals(ConnectionState.DISCONNECTED, s.state.value)
            assertFalse(
                "startAutoPilotTo() must return false when disconnected",
                s.startAutoPilotTo(160f, 160f, z = null, label = "Mini-Map"),
            )
            assertEquals(AutoPilotState.Idle, s.autoPilot.value)
            assertFalse(
                "teleportLocal() must return false when disconnected",
                s.teleportLocal(140f, 140f, 25f),
            )

            // 2. Connect, then drop simulator so session enters RECONNECTING.
            s.connect(
                LoginResult(
                    agentId = sim.agent.toString(),
                    sessionId = UUID.randomUUID().toString(),
                    secureSessionId = "",
                    circuitCode = 102,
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
                ),
            )
            val _ = s.region.awaitStateValue(what = "region handle") { it?.takeIf { r -> r.handle != 0L } }
            sim.close()

            val _ = s.state.awaitState(timeoutMs = 5_000L, what = "RECONNECTING state") { it == ConnectionState.RECONNECTING }
            assertFalse(
                "startAutoPilotTo() must return false when reconnecting",
                s.startAutoPilotTo(160f, 160f, z = null, label = "Mini-Map"),
            )
            assertEquals(AutoPilotState.Idle, s.autoPilot.value)
            assertFalse(
                "teleportLocal() must return false when reconnecting",
                s.teleportLocal(140f, 140f, 25f),
            )

            s.logout()
            assertEquals(ConnectionState.DISCONNECTED, s.state.value)
        } finally {
            try {
                sim.close()
            } catch (_: Exception) {
            }
            if (s.state.value != ConnectionState.DISCONNECTED) {
                s.logout()
            }
            sc.cancel()
        }
    }

    @Test
    fun stepAutoPilotDoesNotFlyOrStallOnHigherAltitudeUnderRlvaFlyRestriction() = runBlocking {
        FakeSim().use { sim ->
            val (s, sc) = connectSession(sim)
            try {
                s.setRlvaEnabled(true)
                sim.inject(
                    Outgoing(
                        Msg.ChatFromSimulator,
                        WireWriter()
                            .str1("RLVa Collar")
                            .uuid(UUID.randomUUID())
                            .uuid(sim.agent)
                            .u8(2).u8(8).u8(1)
                            .vec3(128f, 128f, 30f)
                            .str2("@fly=n")
                            .toByteArray(),
                        reliable = true,
                    ),
                )
                val _ = s.rlvaRestrictions.awaitState(what = "RLVa @fly=n restriction") { !s.rlva.canFly() }

                // 1. WalkingTo a target 15m higher must walk horizontally without flying or vertical thrust.
                s.setAgentPositionForTest(Vec3(128f, 128f, 30f))
                val beforeWalkUpdates = sim.agentUpdates.size
                assertTrue(s.startAutoPilotTo(140f, 128f, 45f, label = "High Platform"))
                assertTrue(s.autoPilot.value is AutoPilotState.WalkingTo)
                assertFalse("Auto-Pilot must not enable flight under @fly=n", s.isFlying.value)
                assertFalse("Auto-Pilot locomotion must not be flying under @fly=n", s.locomotion.value.isFlying)
                assertEquals("Auto-Pilot must keep up == 0 when flight is restricted", 0, s.locomotion.value.up)
                assertEquals("Auto-Pilot must still walk forward horizontally", 1, s.locomotion.value.forward)

                val walkFlags = sim.awaitState(what = "walk AgentUpdate") {
                    if (sim.agentUpdates.size > beforeWalkUpdates) {
                        ByteBuffer.wrap(sim.agentUpdates.last()).order(ByteOrder.LITTLE_ENDIAN).getInt(109).toLong() and 0xFFFFFFFFL
                    } else {
                        null
                    }
                }
                assertEquals("AgentControl.FLY must remain unset during Auto-Pilot under @fly=n", 0L, walkFlags and AgentControl.FLY)

                // Reaching horizontal stop distance completes WalkingTo cleanly instead of stalling on unreachable Z.
                s.setAgentPositionForTest(Vec3(139.5f, 128f, 30f))
                s.stepAutoPilot()
                assertEquals(
                    "WalkingTo must complete upon horizontal arrival when @fly=n blocks vertical climb",
                    AutoPilotState.Idle,
                    s.autoPilot.value,
                )
                assertFalse(s.isFlying.value)
                assertEquals(0, s.locomotion.value.up)

                // 2. Following an avatar 15m higher walks horizontally and pauses at horizontal stop distance without flying.
                val targetId = UUID.randomUUID()
                s.scene.putForTest(
                    SimObject(
                        localId = 801L,
                        fullId = targetId,
                        parentId = 0L,
                        pcode = PCode.AVATAR,
                        position = Vec3(140f, 128f, 45f),
                        rotation = Quat.IDENTITY,
                    ),
                )
                s.setAgentPositionForTest(Vec3(128f, 128f, 30f))
                assertTrue(s.startFollowAvatar(targetId, "Sky Friend"))
                assertTrue(s.autoPilot.value is AutoPilotState.Following)
                assertFalse(s.isFlying.value)
                assertFalse(s.locomotion.value.isFlying)
                assertEquals(1, s.locomotion.value.forward)
                assertEquals(0, s.locomotion.value.up)

                s.setAgentPositionForTest(Vec3(138.5f, 128f, 30f))
                s.stepAutoPilot()
                assertTrue(s.autoPilot.value is AutoPilotState.Following)
                assertFalse(s.isFlying.value)
                assertFalse(s.locomotion.value.isFlying)
                assertEquals("Following must pause forward motion at horizontal stop distance under @fly=n", 0, s.locomotion.value.forward)
                assertEquals(0, s.locomotion.value.up)
            } finally {
                if (s.state.value != ConnectionState.DISCONNECTED) {
                    s.logout()
                }
                sc.cancel()
            }
        }
    }

    @Test
    fun stepAutoPilotDoesNotFlyOrStallOnNoFlyParcelForWalkFollowAndWalkToSit() = runBlocking {
        FakeSim().use { sim ->
            val (s, sc, eq) = connectSessionWithEventQueue(sim)
            try {
                assertTrue(s.parcelAllowsFly.value)
                eq.enqueue(parcelPropertiesEvent(localId = 11, name = "No-Fly Courtyard", parcelFlags = 0L))
                val _ = s.parcelAllowsFly.awaitState(what = "parcelAllowsFly false") { !it }
                assertFalse(s.parcelAllowsFly.value)

                // 1. 3D WalkingTo target 15m higher (> 3.5m tolerance) walks horizontally without flying.
                s.setAgentPositionForTest(Vec3(128f, 128f, 30f))
                val beforeWalkUpdates = sim.agentUpdates.size
                assertTrue(s.startAutoPilotTo(140f, 128f, 45f, label = "Upper Balcony"))
                assertTrue(s.autoPilot.value is AutoPilotState.WalkingTo)
                assertFalse("Auto-Pilot must not enable flight on no-fly parcel", s.isFlying.value)
                assertFalse("Auto-Pilot locomotion must stay grounded on no-fly parcel", s.locomotion.value.isFlying)
                assertEquals("Auto-Pilot must keep up == 0 on no-fly parcel", 0, s.locomotion.value.up)
                assertEquals("Auto-Pilot must still walk forward horizontally", 1, s.locomotion.value.forward)

                val walkFlags = sim.awaitState(what = "no-fly walk AgentUpdate") {
                    if (sim.agentUpdates.size > beforeWalkUpdates) {
                        ByteBuffer.wrap(sim.agentUpdates.last()).order(ByteOrder.LITTLE_ENDIAN).getInt(109).toLong() and 0xFFFFFFFFL
                    } else {
                        null
                    }
                }
                assertEquals("AgentControl.FLY must remain unset on no-fly parcel", 0L, walkFlags and AgentControl.FLY)

                // Reaching horizontal stop distance completes WalkingTo cleanly despite |dz| > 3.5m.
                s.setAgentPositionForTest(Vec3(139.5f, 128f, 30f))
                s.stepAutoPilot()
                assertEquals(
                    "WalkingTo must complete on horizontal arrival on no-fly parcel",
                    AutoPilotState.Idle,
                    s.autoPilot.value,
                )
                assertFalse(s.isFlying.value)
                assertEquals(0, s.locomotion.value.up)

                // 2. 3D Following an avatar 15m higher walks horizontally and pauses at horizontal stop distance.
                val targetId = UUID.randomUUID()
                s.scene.putForTest(
                    SimObject(
                        localId = 810L,
                        fullId = targetId,
                        parentId = 0L,
                        pcode = PCode.AVATAR,
                        position = Vec3(140f, 128f, 45f),
                        rotation = Quat.IDENTITY,
                    ),
                )
                s.setAgentPositionForTest(Vec3(128f, 128f, 30f))
                assertTrue(s.startFollowAvatar(targetId, "Balcony Friend"))
                assertTrue(s.autoPilot.value is AutoPilotState.Following)
                assertFalse(s.isFlying.value)
                assertFalse(s.locomotion.value.isFlying)
                assertEquals(1, s.locomotion.value.forward)
                assertEquals(0, s.locomotion.value.up)

                s.setAgentPositionForTest(Vec3(138.5f, 128f, 30f))
                s.stepAutoPilot()
                assertTrue(s.autoPilot.value is AutoPilotState.Following)
                assertFalse(s.isFlying.value)
                assertFalse(s.locomotion.value.isFlying)
                assertEquals("Following must pause forward motion at horizontal stop distance on no-fly parcel", 0, s.locomotion.value.forward)
                assertEquals(0, s.locomotion.value.up)
                s.stopAutoPilot()

                // 3. Walk-to-sit on a prim 15m higher walks horizontally without flying and confirms AgentSit on horizontal arrival.
                val chairId = UUID.randomUUID()
                s.scene.putForTest(
                    SimObject(
                        localId = 811L,
                        fullId = chairId,
                        parentId = 0L,
                        pcode = PCode.PRIM,
                        position = Vec3(140f, 128f, 45f),
                        rotation = Quat.IDENTITY,
                    ),
                )
                s.setAgentPositionForTest(Vec3(128f, 128f, 30f))
                val beforeSitCount = sim.received.count { it == Msg.AgentSit }
                assertTrue(s.sitOn(chairId))
                sim.inject(
                    Outgoing(
                        Msg.AvatarSitResponse,
                        WireWriter()
                            .uuid(chairId)
                            .bool(true)
                            .vec3(0f, 0f, 0f)
                            .quat(0f, 0f, 0f)
                            .vec3(0f, 0f, 0f)
                            .vec3(0f, 0f, 0f)
                            .bool(false)
                            .toByteArray(),
                        reliable = true,
                    ),
                )
                val _ = s.autoPilot.awaitStateValue(what = "walk-to-sit autopilot active") { it as? AutoPilotState.WalkingTo }
                assertFalse("Walk-to-sit must not enable flight on no-fly parcel", s.isFlying.value)
                assertFalse("Walk-to-sit locomotion must stay grounded on no-fly parcel", s.locomotion.value.isFlying)
                assertEquals(0, s.locomotion.value.up)
                assertEquals(1, s.locomotion.value.forward)
                assertEquals("AgentSit must not fire before horizontal arrival", beforeSitCount, sim.received.count { it == Msg.AgentSit })

                // Move within walk-to-sit horizontal stop distance (1.5m) while still 15m below chair.
                s.setAgentPositionForTest(Vec3(139.0f, 128f, 30f))
                s.stepAutoPilot()
                assertEquals("Walk-to-sit must complete on horizontal arrival on no-fly parcel", AutoPilotState.Idle, s.autoPilot.value)
                assertFalse(s.isFlying.value)
                assertEquals(0, s.locomotion.value.up)
                val _ = sim.awaitState(what = "AgentSit sent after horizontal arrival") { f ->
                    if (f.received.count { it == Msg.AgentSit } > beforeSitCount) true else null
                }
            } finally {
                eq.close()
                if (s.state.value != ConnectionState.DISCONNECTED) {
                    s.logout()
                }
                sc.cancel()
            }
        }
    }

    @Test
    fun airborneAutoPilotPreservesFlightCrossingIntoNoFlyParcelAndFallsBackWhenForceLanded() = runBlocking {
        FakeSim().use { sim ->
            val (s, sc, eq) = connectSessionWithEventQueue(sim)
            try {
                // Start on a fly-allowed parcel and launch 3D Auto-Pilot so avatar becomes airborne.
                assertTrue(s.parcelAllowsFly.value)
                s.setAgentPositionForTest(Vec3(100f, 128f, 50f))
                assertTrue(s.startAutoPilotTo(140f, 128f, 60f, label = "Sky Bridge"))
                assertTrue(s.isFlying.value)
                assertTrue(s.locomotion.value.isFlying)
                assertEquals(1, s.locomotion.value.up)

                // Simulator confirms airborne state (clears pendingFlyState grace window).
                val hoverUuid = UUID.fromString("4ae8016b-31b9-03bb-c401-b1ea941db41d")
                sim.inject(avatarAnimationPacket(sim.agent, hoverUuid))
                val _ = s.isFlying.awaitState(what = "confirmed flying") { it }

                // Cross into a no-fly parcel while already airborne: Auto-Pilot must NOT drop flight mid-air.
                eq.enqueue(parcelPropertiesEvent(localId = 12, name = "No-Fly Estate", parcelFlags = 0L))
                val _ = s.parcelAllowsFly.awaitState(what = "parcelAllowsFly false after crossing") { !it }
                s.setAgentPositionForTest(Vec3(115f, 128f, 54f))
                s.stepAutoPilot()
                assertTrue(s.autoPilot.value is AutoPilotState.WalkingTo)
                assertTrue("Already-airborne Auto-Pilot must not drop flight mid-air on no-fly parcel", s.isFlying.value)
                assertTrue(s.locomotion.value.isFlying)
                assertEquals(1, s.locomotion.value.up)
                assertEquals(1, s.locomotion.value.forward)

                // Simulator force-lands the avatar via grounded STAND animation -> next stepAutoPilot falls back cleanly.
                val standUuid = UUID.fromString("2408fe9e-df1d-1d7d-f4ff-1384fa7b350f")
                sim.inject(avatarAnimationPacket(sim.agent, standUuid))
                val _ = s.isFlying.awaitState(what = "simulator force-landed avatar") { !it }
                assertFalse(s.locomotion.value.isFlying)

                s.setAgentPositionForTest(Vec3(125f, 128f, 30f))
                s.stepAutoPilot()
                assertTrue(s.autoPilot.value is AutoPilotState.WalkingTo)
                assertFalse("After simulator force-land on no-fly parcel, Auto-Pilot must not re-engage flight", s.isFlying.value)
                assertFalse(s.locomotion.value.isFlying)
                assertEquals(0, s.locomotion.value.up)
                assertEquals(1, s.locomotion.value.forward)

                // Reaching horizontal stop distance completes cleanly despite 30m vertical gap.
                s.setAgentPositionForTest(Vec3(139.5f, 128f, 30f))
                s.stepAutoPilot()
                assertEquals(
                    "Auto-Pilot must complete on horizontal arrival after force-land on no-fly parcel",
                    AutoPilotState.Idle,
                    s.autoPilot.value,
                )
                assertFalse(s.isFlying.value)
                assertEquals(0, s.locomotion.value.up)

                // Sanity check: re-entering a fly-allowed parcel restores normal 3D flight initiation.
                eq.enqueue(parcelPropertiesEvent(localId = 13, name = "Fly Plaza", parcelFlags = ParcelFlags.ALLOW_FLY))
                val _ = s.parcelAllowsFly.awaitState(what = "parcelAllowsFly restored") { it }
                s.setAgentPositionForTest(Vec3(128f, 128f, 30f))
                assertTrue(s.startAutoPilotTo(128f, 128f, 45f, label = "High Deck"))
                assertTrue("Auto-Pilot must resume flying on fly-allowed parcel", s.isFlying.value)
                assertEquals(1, s.locomotion.value.up)
            } finally {
                eq.close()
                if (s.state.value != ConnectionState.DISCONNECTED) {
                    s.logout()
                }
                sc.cancel()
            }
        }
    }

    @Test
    fun startAutoPilotToImmediatelyWakesAgentUpdateLoopFromIdle() = runBlocking {
        FakeSim().use { sim ->
            val (s, sc) = connectSession(sim, foregroundIdleUpdateIntervalMs = 30_000L)
            try {
                s.setAgentPositionForTest(Vec3(100f, 100f, 25f))
                val wakesBefore = s.agentUpdateLoopWakeCount.value

                assertTrue(s.startAutoPilotTo(160f, 160f, z = null, label = "Plaza"))
                assertTrue(s.autoPilot.value is AutoPilotState.WalkingTo)

                val _ = s.agentUpdateLoopWakeCount.awaitState(
                    what = "agentUpdateLoop wake on startAutoPilotTo",
                    timeoutMs = 2_000L,
                ) { it > wakesBefore }
                assertEquals(100L, s.agentUpdateDelayMs())
            } finally {
                if (s.state.value != ConnectionState.DISCONNECTED) {
                    s.logout()
                }
                sc.cancel()
            }
        }
    }

    @Test
    fun startFollowAvatarImmediatelyWakesAgentUpdateLoopFromIdle() = runBlocking {
        FakeSim().use { sim ->
            val (s, sc) = connectSession(sim, foregroundIdleUpdateIntervalMs = 30_000L)
            try {
                val targetId = UUID.randomUUID()
                sim.inject(
                    Outgoing(
                        Msg.CoarseLocationUpdate,
                        WireWriter().u8(2).u8(128).u8(128).u8(7).u8(148).u8(128).u8(7)
                            .u16(0).u16(0xFFFF).u8(2).uuid(sim.agent).uuid(targetId).toByteArray(),
                        false,
                    ),
                )
                val _ = s.nearby.awaitStateValue(what = "follow target in nearby") { list ->
                    list.firstOrNull { it.id == targetId }
                }

                s.setAgentPositionForTest(Vec3(128f, 128f, 28f))
                val wakesBefore = s.agentUpdateLoopWakeCount.value

                assertTrue(s.startFollowAvatar(targetId, "Friend"))
                assertTrue(s.autoPilot.value is AutoPilotState.Following)

                val _ = s.agentUpdateLoopWakeCount.awaitState(
                    what = "agentUpdateLoop wake on startFollowAvatar",
                    timeoutMs = 2_000L,
                ) { it > wakesBefore }
                assertEquals(100L, s.agentUpdateDelayMs())
            } finally {
                if (s.state.value != ConnectionState.DISCONNECTED) {
                    s.logout()
                }
                sc.cancel()
            }
        }
    }

    @Test
    fun activeSetMovementImmediatelyWakesAgentUpdateLoopFromIdle() = runBlocking {
        FakeSim().use { sim ->
            val (s, sc) = connectSession(sim, foregroundIdleUpdateIntervalMs = 30_000L)
            try {
                val wakesBefore = s.agentUpdateLoopWakeCount.value

                s.setMovement(forward = 1, strafe = 0)

                val _ = s.agentUpdateLoopWakeCount.awaitState(
                    what = "agentUpdateLoop wake on active setMovement",
                    timeoutMs = 2_000L,
                ) { it > wakesBefore }
                assertEquals(100L, s.agentUpdateDelayMs())
            } finally {
                if (s.state.value != ConnectionState.DISCONNECTED) {
                    s.logout()
                }
                sc.cancel()
            }
        }
    }

    @Test
    fun passiveSetMovementAndAlreadyArrivedAutoPilotDoNotWakeAgentUpdateLoopEarly() = runBlocking {
        FakeSim().use { sim ->
            val (s, sc) = connectSession(sim, foregroundIdleUpdateIntervalMs = 30_000L)
            try {
                s.setAgentPositionForTest(Vec3(128f, 128f, 25f))
                val wakesBefore = s.agentUpdateLoopWakeCount.value

                // Passive-only flags (FLY, MOUSELOOK, cameraHeadingOnly) must not wake the idle loop.
                s.setMovement(forward = 0, strafe = 0, fly = true, mouselook = true)
                s.setMovement(forward = 0, strafe = 0, yaw = 0.5f, mouselook = true, cameraHeadingOnly = true)

                // Already-arrived target finishes immediately during stepAutoPilot() and resets to Idle.
                assertTrue(s.startAutoPilotTo(128.5f, 128f, z = null, label = "Here", stopDistanceMeters = 2.0f))
                assertEquals(AutoPilotState.Idle, s.autoPilot.value)

                val earlyWake = withTimeoutOrNull(250L) {
                    s.agentUpdateLoopWakeCount.first { it > wakesBefore }
                }
                assertNull("Passive flags and already-arrived Auto-Pilot must not wake idle loop early", earlyWake)
                assertEquals(30_000L, s.agentUpdateDelayMs())
            } finally {
                if (s.state.value != ConnectionState.DISCONNECTED) {
                    s.logout()
                }
                sc.cancel()
            }
        }
    }

    @Test
    fun pausedSessionDoesNotWakeAgentUpdateLoopOnLocomotionStart() = runBlocking {
        FakeSim().use { sim ->
            val fakeMono = FakeMonotonicClock(1_000L)
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val s = createTestViewerSession(
                http = noHttp,
                scope = sc,
                monotonicClock = fakeMono::get,
                backgroundPauseDelayMs = 10_000L,
                backgroundPauseDelay = fakeMono::awaitDelay,
                foregroundIdleUpdateIntervalMs = 30_000L,
                backgroundIdleUpdateIntervalMs = 30_000L,
            )
            try {
                s.connect(
                    LoginResult(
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
                    ),
                )
                val _ = s.region.awaitStateValue(what = "region handle") { it?.takeIf { r -> r.handle != 0L } }

                s.setForeground(false)
                fakeMono.awaitWaiter()
                fakeMono.advanceBy(10_000L)
                val _ = s.agentPaused.awaitState(what = "agentPaused true") { it }

                s.setAgentPositionForTest(Vec3(100f, 100f, 25f))
                val wakesBefore = s.agentUpdateLoopWakeCount.value

                s.setMovement(forward = 1, strafe = 0)
                assertTrue(s.startAutoPilotTo(160f, 160f, z = null, label = "Paused Target"))

                val earlyWake = withTimeoutOrNull(250L) {
                    s.agentUpdateLoopWakeCount.first { it > wakesBefore }
                }
                assertNull("Paused session must not wake agentUpdateLoop on locomotion start", earlyWake)
            } finally {
                if (s.state.value != ConnectionState.DISCONNECTED) {
                    s.logout()
                }
                sc.cancel()
            }
        }
    }
}
