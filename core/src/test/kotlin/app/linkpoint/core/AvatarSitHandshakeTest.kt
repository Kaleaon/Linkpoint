package app.linkpoint.core

import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.mock.MockGrid
import app.linkpoint.core.model.AutoPilotState
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PickHit
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WorldPicker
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
import java.util.UUID
import kotlin.math.PI
import kotlin.math.sqrt

class AvatarSitHandshakeTest {

    @Test
    fun avatarSitResponseDecodesAllFields() {
        val targetId = UUID.fromString("11223344-5566-7788-99aa-bbccddeeff00")
        val rot = Quat.aroundZ((PI / 2.0).toFloat())
        val body = WireWriter()
            .uuid(targetId)
            .bool(true)
            .vec3(12.5f, 34.25f, 21.75f)
            .quat(rot.x, rot.y, rot.z)
            .vec3(-2.0f, 0.5f, 1.25f)
            .vec3(0.1f, 0.2f, 0.75f)
            .bool(true)
            .toByteArray()

        // Verify High 21 wire ID and zero-coded packet round-trip.
        val encoded = PacketCodec.encodeZeroCoded(42, PacketFlags.RELIABLE, Msg.AvatarSitResponse, body)
        val packet = PacketCodec.decode(encoded)
        assertEquals(Msg.AvatarSitResponse, packet.messageId)
        assertEquals(21, packet.messageId)

        val decoded = Messages.parse(packet.messageId, packet.body) as Incoming.AvatarSitResponse
        assertEquals(targetId, decoded.targetId)
        assertTrue(decoded.autoPilot)
        assertEquals(Vec3(12.5f, 34.25f, 21.75f), decoded.sitPosition)
        assertEquals(rot.x, decoded.sitRotation.x, 1e-5f)
        assertEquals(rot.y, decoded.sitRotation.y, 1e-5f)
        assertEquals(rot.z, decoded.sitRotation.z, 1e-5f)
        val expectedW = sqrt((1f - rot.x * rot.x - rot.y * rot.y - rot.z * rot.z).coerceAtLeast(0f))
        assertEquals(expectedW, decoded.sitRotation.w, 1e-5f)
        assertEquals(Vec3(-2.0f, 0.5f, 1.25f), decoded.cameraEyeOffset)
        assertEquals(Vec3(0.1f, 0.2f, 0.75f), decoded.cameraAtOffset)
        assertTrue(decoded.forceMouselook)
    }

    @Test
    fun sitOnWaitsForAvatarSitResponseAndRejectsNullUuid() = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Sit Reject", "pw", deviceId = "sit-reject"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                val notices = session.notices.recordIn(scope)
                session.connect(login)
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                val _ = session.scene.awaitObject(40L)

                val benchId = UUID(0x1234, 1L)
                // First suppress AvatarSitResponse to verify AgentSit is NOT sent prematurely.
                grid.sitResponseProvider = { _, _ -> null }
                assertTrue(session.sitOn(benchId, Vec3(0.2f, -0.1f, 0.3f)))
                val _ = grid.awaitState(what = "AgentRequestSit received") {
                    it.sitRequestsReceived.firstOrNull { req -> req.first == benchId }
                }
                delay(150)
                assertEquals("AgentSit must not be sent before AvatarSitResponse", 0, grid.agentSitCount.get())
                assertFalse("isSeated must not flip optimistically before approval", session.isSeated.value)

                // Now respond with NULL_UUID rejection.
                grid.sitResponseProvider = { _, _ ->
                    Incoming.AvatarSitResponse(
                        targetId = Messages.NULL_UUID,
                        autoPilot = false,
                        sitPosition = Vec3.ZERO,
                        sitRotation = Quat.IDENTITY,
                        cameraEyeOffset = Vec3.ZERO,
                        cameraAtOffset = Vec3.ZERO,
                        forceMouselook = false,
                    )
                }
                assertTrue(session.sitOn(benchId))
                val _ = notices.awaitStateValue(what = "sit rejection error notice") { list ->
                    list.filterIsInstance<ViewerNotice.Error>().firstOrNull {
                        it.text.contains("Unable to sit", ignoreCase = true)
                    }
                }
                delay(100)
                assertEquals("AgentSit must not be sent on NULL_UUID rejection", 0, grid.agentSitCount.get())
                assertFalse(session.isSeated.value)
                assertNull(session.sitCamera.value)

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun sitOnApprovedAppliesCameraOffsetsAndCancelsAutoPilotAndBlocksRlvaSeatSwitch() = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Sit Approve", "pw", deviceId = "sit-approve"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                val _ = session.scene.awaitObject(40L)

                // Start normal autopilot walking before sitting.
                assertTrue(session.startAutoPilotTo(160f, 160f, 30f, label = "Far Hill"))
                assertTrue(session.autoPilot.value is AutoPilotState.WalkingTo)

                val benchId = UUID(0x1234, 1L)
                val otherId = UUID(0x1234, 2L)
                val eyeOffset = Vec3(-3.0f, 0.0f, 1.5f)
                val atOffset = Vec3(0.0f, 0.0f, 0.8f)
                grid.sitResponseProvider = { id, _ ->
                    Incoming.AvatarSitResponse(
                        targetId = id,
                        autoPilot = false,
                        sitPosition = Vec3(0f, 0f, 0.55f),
                        sitRotation = Quat.IDENTITY,
                        cameraEyeOffset = eyeOffset,
                        cameraAtOffset = atOffset,
                        forceMouselook = false,
                    )
                }

                val requestedOffset = Vec3(0.25f, -0.3f, 0.4f)
                assertTrue(session.sitOn(benchId, requestedOffset))
                assertEquals("sitOn must cancel active autopilot", AutoPilotState.Idle, session.autoPilot.value)

                grid.awaitCondition(what = "AgentSit sent") { it.agentSitCount.get() == 1 }
                val _ = session.isSeated.awaitState(what = "avatar parented and seated") { it }
                val recordedOffset = grid.sitRequestsReceived.last().second
                assertEquals(requestedOffset.x, recordedOffset.x, 1e-4f)
                assertEquals(requestedOffset.y, recordedOffset.y, 1e-4f)
                assertEquals(requestedOffset.z, recordedOffset.z, 1e-4f)

                val sitCam = session.sitCamera.value
                assertNotNull(sitCam)
                assertEquals(eyeOffset, sitCam!!.cameraEyeOffset)
                assertEquals(atOffset, sitCam.cameraAtOffset)
                assertFalse(sitCam.forceMouselook)

                // Verify CameraRig applies the sit camera offsets and forced mouselook.
                val rig = CameraRig()
                rig.applySitCamera(sitCam.cameraEyeOffset, sitCam.cameraAtOffset, sitCam.forceMouselook)
                val pose = rig.resolveMono(Vec3(100f, 100f, 25f))
                assertEquals(Vec3(97f, 100f, 26.5f), pose.eye)
                assertEquals(Vec3(100f, 100f, 25.8f), pose.center)
                rig.applySitCamera(Vec3.ZERO, Vec3.ZERO, forceMouselook = true)
                assertEquals(CameraMode.MOUSELOOK, rig.mode)

                // Enforce @unsit=n: both standUp() and seat-switching sitOn(otherId) must be rejected.
                session.setRlvaEnabled(true)
                val collarId = UUID.randomUUID()
                session.rlva.processCommand(collarId, "Collar", "@unsit=n")
                assertFalse("standUp must be blocked under @unsit=n", session.standUp())
                assertFalse("sitOn must block seat-switching while seated under @unsit=n", session.sitOn(otherId))
                assertEquals("No extra AgentRequestSit should be sent when seat-switch is blocked", 1, grid.sitRequestsReceived.size)

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun sitOnWithAutoPilotWalksBeforeConfirmingSitAndCancelsOnManualMovement() = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Sit Walk", "pw", deviceId = "sit-walk"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                val _ = session.scene.awaitObject(40L)
                val startPos = session.agentPosition.awaitStateValue(what = "agent position initialized") { it }
                val farTarget = Vec3(startPos.x + 12f, startPos.y, startPos.z)
                val benchId = UUID(0x1234, 1L)

                grid.sitResponseProvider = { id, _ ->
                    Incoming.AvatarSitResponse(
                        targetId = id,
                        autoPilot = true,
                        sitPosition = farTarget,
                        sitRotation = Quat.IDENTITY,
                        cameraEyeOffset = Vec3.ZERO,
                        cameraAtOffset = Vec3.ZERO,
                        forceMouselook = false,
                    )
                }

                // 1. AutoPilot sit starts walking without immediately sending AgentSit.
                assertTrue(session.sitOn(benchId))
                val _ = session.autoPilot.awaitStateValue(what = "walk-to-sit autopilot active") { state ->
                    (state as? AutoPilotState.WalkingTo)?.takeIf {
                        kotlin.math.abs(it.targetX - farTarget.x) < 0.1f
                    }
                }
                delay(120)
                assertEquals("AgentSit must wait for autopilot arrival", 0, grid.agentSitCount.get())

                // 2. Manual movement cancels walk-to-sit without sending AgentSit.
                session.setMovement(forward = 1, strafe = 0)
                assertEquals(AutoPilotState.Idle, session.autoPilot.value)
                delay(120)
                assertEquals("Cancelled walk-to-sit must not send AgentSit", 0, grid.agentSitCount.get())
                session.setMovement(forward = 0, strafe = 0)

                // 3. Request again with a target already within stop distance -> arrives and confirms AgentSit.
                val nearTarget = Vec3(startPos.x + 0.5f, startPos.y, startPos.z)
                grid.sitResponseProvider = { id, _ ->
                    Incoming.AvatarSitResponse(
                        targetId = id,
                        autoPilot = true,
                        sitPosition = nearTarget,
                        sitRotation = Quat.IDENTITY,
                        cameraEyeOffset = Vec3.ZERO,
                        cameraAtOffset = Vec3.ZERO,
                        forceMouselook = false,
                    )
                }
                assertTrue(session.sitOn(benchId))
                grid.awaitCondition(what = "AgentSit sent on walk-to-sit arrival") { it.agentSitCount.get() == 1 }
                val _ = session.isSeated.awaitState(what = "avatar seated on walk-to-sit arrival") { it }
                assertEquals(AutoPilotState.Idle, session.autoPilot.value)

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun standUpLatchDelays100msAndRetransmitsAcrossPacketLossUntilUnparented() = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Stand Retry", "pw", deviceId = "stand-retry"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                val _ = session.scene.awaitObject(40L)

                val benchId = UUID(0x1234, 1L)
                assertTrue(session.sitOn(benchId))
                val _ = session.isSeated.awaitState(what = "avatar seated") { it }

                // Idle seated state should use the 1000ms idle loop delay.
                assertEquals(1_000L, session.agentUpdateDelayMs())

                // Drop the first 2 STAND_UP packets to simulate UDP loss while idle.
                grid.dropInitialStandUpPackets = 2
                assertTrue(session.standUp())
                assertEquals("Stand-up latch must keep agentUpdateLoop at 100ms", 100L, session.agentUpdateDelayMs())

                grid.awaitCondition(what = "retransmitted STAND_UP succeeds after packet loss") {
                    it.standUpCount.get() >= 1 && it.standUpPacketsSeen.get() >= 3
                }
                val _ = session.scene.awaitSceneValue(what = "avatar unparented and loop returns to idle 1000ms") {
                    val me = it.get(40L)
                    if (me != null && me.parentId == 0L && session.agentUpdateDelayMs() == 1_000L) true else null
                }
                assertFalse(session.isSeated.value)

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun rlvaForceSitAndForceUnsitUseUnifiedController() = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "RLVa Force", "pw", deviceId = "rlva-force"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                val _ = session.scene.awaitObject(40L)

                session.setRlvaEnabled(true)
                assertTrue(session.startAutoPilotTo(160f, 160f, 30f, label = "Far Hill"))
                assertTrue(session.autoPilot.value is AutoPilotState.WalkingTo)

                val benchId = UUID(0x1234, 1L)
                val collarId = UUID.randomUUID()
                // Suppress AvatarSitResponse first to confirm ForceSit sends only AgentRequestSit and waits.
                grid.sitResponseProvider = { _, _ -> null }
                grid.sendOwnerSay(collarId, "Collar", "@sit:$benchId=force")

                val _ = grid.awaitState(what = "ForceSit sends AgentRequestSit") {
                    it.sitRequestsReceived.firstOrNull { req -> req.first == benchId }
                }
                assertEquals("ForceSit must cancel active autopilot", AutoPilotState.Idle, session.autoPilot.value)
                delay(120)
                assertEquals("ForceSit must not send AgentSit before AvatarSitResponse", 0, grid.agentSitCount.get())
                assertFalse(session.isSeated.value)

                // Now allow AvatarSitResponse and lock @unsit=n; ForceSit should succeed and seat avatar.
                grid.sitResponseProvider = null
                grid.sendOwnerSay(collarId, "Collar", "@sit:$benchId=force,unsit=n")
                grid.awaitCondition(what = "ForceSit completes handshake") { it.agentSitCount.get() == 1 }
                val _ = session.isSeated.awaitState(what = "ForceSit seats avatar") { it }
                assertFalse("User standUp must be blocked by @unsit=n", session.standUp())

                // Scripted ForceUnsit bypasses user @unsit=n and uses the 100ms stand-up latch across packet loss.
                grid.dropInitialStandUpPackets = 1
                grid.sendOwnerSay(collarId, "Collar", "@unsit=force")
                grid.awaitCondition(what = "ForceUnsit retransmits STAND_UP") { it.standUpCount.get() >= 1 }
                val _ = session.scene.awaitSceneValue(what = "ForceUnsit unparents avatar") {
                    it.get(40L)?.takeIf { me -> me.parentId == 0L }
                }
                assertFalse(session.isSeated.value)

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun localSitOffsetTransformsWorldHitIntoObjectLocalSpace() {
        val store = SceneStore()
        val obj = SimObject(
            localId = 10L,
            fullId = UUID(1L, 10L),
            pcode = PCode.PRIM,
            position = Vec3(100f, 50f, 25f),
            rotation = Quat.aroundZ((PI / 2.0).toFloat()), // +90 deg around Z: local +X -> world +Y
            scale = Vec3(2f, 2f, 1f),
        )
        store.putForTest(obj)

        // World hit 1m along +Y from object center -> in local space that is (+1, 0, 0) rotated back by -90 deg.
        val hit = PickHit(
            obj = obj,
            distance = 3f,
            worldPoint = Vec3(100f, 51f, 25.5f),
            localPoint = Vec3.ZERO,
            faceIndex = 0,
            uv = Vec3(0.5f, 0.5f, 0f),
            isAvatar = false,
            fullId = obj.fullId,
        )
        val offset = WorldPicker.localSitOffset(hit, store)
        assertEquals(1.0f, offset.x, 1e-4f)
        assertEquals(0.0f, offset.y, 1e-4f)
        assertEquals(0.5f, offset.z, 1e-4f)

        // Null hit falls back to Vec3.ZERO.
        assertEquals(Vec3.ZERO, WorldPicker.localSitOffset(null, store))
    }

    @Test
    fun cameraRigRotatesSitCameraOffsetsByLiveSeatWorldFrameForMonoAndStereo() {
        val rig = CameraRig()
        val eyeOffset = Vec3(-3.0f, 0.0f, 1.5f)
        val atOffset = Vec3(1.0f, 0.0f, 0.8f)
        rig.applySitCamera(eyeOffset, atOffset, forceMouselook = false)

        // Seat at (180, 90, 25) yawed +90 degrees around Z: local +X -> world +Y, local -X -> world -Y.
        val seatOrigin = Vec3(180f, 90f, 25f)
        val seatRot = Quat.aroundZ((PI / 2.0).toFloat())
        val avatarPos = Vec3(180f, 90f, 25.5f)
        rig.updateSitFrame(seatOrigin, seatRot)

        val mono = rig.resolveMono(avatarPos, avatarEyeHeight = 1.62f)
        // Expected eye = (180, 90, 25) + rotZ(+90)(-3, 0, 1.5) = (180, 87, 26.5)
        assertEquals(180f, mono.eye.x, 1e-4f)
        assertEquals(87f, mono.eye.y, 1e-4f)
        assertEquals(26.5f, mono.eye.z, 1e-4f)
        // Expected center = (180, 90, 25) + rotZ(+90)(1, 0, 0.8) = (180, 91, 25.8)
        assertEquals(180f, mono.center.x, 1e-4f)
        assertEquals(91f, mono.center.y, 1e-4f)
        assertEquals(25.8f, mono.center.z, 1e-4f)

        // Stereo eyes must be centered on the rotated mono sit pose and share its forward direction.
        val (left, right) = rig.resolveStereoEyes(avatarPos, avatarEyeHeight = 1.62f)
        val midEye = (left.eye + right.eye) * 0.5f
        assertEquals(mono.eye.x, midEye.x, 1e-4f)
        assertEquals(mono.eye.y, midEye.y, 1e-4f)
        assertEquals(mono.eye.z, midEye.z, 1e-4f)
        val monoFwd = (mono.center - mono.eye).normalized()
        val leftFwd = (left.center - left.eye).normalized()
        val rightFwd = (right.center - right.eye).normalized()
        assertEquals(monoFwd.x, leftFwd.x, 1e-4f)
        assertEquals(monoFwd.y, leftFwd.y, 1e-4f)
        assertEquals(monoFwd.z, leftFwd.z, 1e-4f)
        assertEquals(monoFwd.x, rightFwd.x, 1e-4f)
        assertEquals(monoFwd.y, rightFwd.y, 1e-4f)
        assertEquals(monoFwd.z, rightFwd.z, 1e-4f)

        // Clearing the sit frame falls back to avatarPos + identity rotation.
        rig.updateSitFrame(null, null)
        val fallback = rig.resolveMono(avatarPos, avatarEyeHeight = 1.62f)
        assertEquals(avatarPos + eyeOffset, fallback.eye)
        assertEquals(avatarPos + atOffset, fallback.center)

        // clearSitCamera clears offsets and frame state.
        rig.updateSitFrame(seatOrigin, seatRot)
        rig.clearSitCamera()
        assertNull(rig.sitEyeOffset)
        assertNull(rig.sitAtOffset)
        assertNull(rig.sitFrameOrigin)
        assertNull(rig.sitFrameRotation)
    }

    @Test
    fun unconfirmedStandUpLatchUsesMonotonicClockAndReturnsToIdleInForegroundAndBackground() = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val wallClock = java.util.concurrent.atomic.AtomicLong(1_700_000_000_000L)
            val monoClock = java.util.concurrent.atomic.AtomicLong(-5_000L)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Stand Mono", "pw", deviceId = "stand-mono"),
                )
                val session = ViewerSession(
                    http = http,
                    scope = scope,
                    clock = wallClock::get,
                    monotonicClock = monoClock::get,
                    backgroundPauseDelayMs = 100L,
                    foregroundIdleUpdateIntervalMs = 1_000L,
                    backgroundIdleUpdateIntervalMs = 2_000L,
                    endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                )
                session.connect(login)
                val _ = session.scene.awaitObject(40L)

                // Negative monotonic clock with inactive (0L) latch sentinels must stay at foreground idle (1000ms).
                assertEquals(1_000L, session.agentUpdateDelayMs())

                val benchId = UUID(0x1234, 1L)
                assertTrue(session.sitOn(benchId))
                val _ = session.isSeated.awaitState(what = "avatar seated") { it }
                assertEquals(1_000L, session.agentUpdateDelayMs())

                // Drop all STAND_UP packets so stand-up remains unconfirmed.
                grid.dropInitialStandUpPackets = Int.MAX_VALUE
                assertTrue(session.standUp())
                assertEquals("Stand-up latch must keep active 100ms cadence", 100L, session.agentUpdateDelayMs())

                // Wall-clock jumps (backward or within grace window) must not shorten or extend the 600ms monotonic latch.
                wallClock.addAndGet(-60_000L)
                monoClock.addAndGet(599L)
                assertEquals("Latch must remain active before 600ms monotonic elapsed", 100L, session.agentUpdateDelayMs())

                // Advancing monotonic clock to 600ms expires the latch even though avatar is still seated.
                monoClock.addAndGet(1L)
                assertEquals(
                    "Foreground idle 1000ms must resume after 600ms monotonic latch expires",
                    1_000L,
                    session.agentUpdateDelayMs(),
                )

                // Pause in background and confirm unconfirmed standUp returns to backgroundIdleUpdateIntervalMs (2000ms)
                // when the pending sit/stand timeout clears the latch in followOwnAvatar().
                session.setForeground(false)
                monoClock.addAndGet(100L)
                val _ = session.agentPaused.awaitState(what = "session enters background paused state") {
                    it && session.agentUpdateDelayMs() == 2_000L
                }

                assertTrue(session.standUp())
                assertEquals(100L, session.agentUpdateDelayMs())

                // Wall-clock jumps alone must not expire pendingSitUntilMs; advance monotonic clock past SIT_TRANSITION_GRACE_MS.
                wallClock.addAndGet(3_500L)
                monoClock.addAndGet(50L)
                assertEquals(100L, session.agentUpdateDelayMs())

                monoClock.addAndGet(3_000L)
                val _ = session.isSeated.awaitState(what = "background idle 2000ms restored after stand-up timeout") {
                    it && session.agentUpdateDelayMs() == 2_000L
                }
                assertTrue("Avatar remains seated after unconfirmed stand-up timeout", session.isSeated.value)

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun applySitCameraForceMouselookPreservesLookDirectionAndIsIdempotent() {
        val avatarPos = Vec3(100f, 100f, 25f)
        val rig = CameraRig()
        rig.mode = CameraMode.ORBIT
        rig.pitch = 0.32f

        val orbitPose = rig.resolveMono(avatarPos)
        assertTrue("ORBIT pitch 0.32f should look downward", (orbitPose.center - orbitPose.eye).z < 0f)

        rig.applySitCamera(Vec3.ZERO, Vec3.ZERO, forceMouselook = true)
        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        assertEquals(-0.32f, rig.pitch, 1e-4f)
        val mouselookPose = rig.resolveMono(avatarPos)
        assertTrue(
            "Forced mouselook from ORBIT must preserve downward look direction",
            (mouselookPose.center - mouselookPose.eye).z < 0f,
        )

        // Calling applySitCamera(forceMouselook = true) again when already in MOUSELOOK must not flip pitch again.
        rig.applySitCamera(Vec3.ZERO, Vec3.ZERO, forceMouselook = true)
        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        assertEquals(-0.32f, rig.pitch, 1e-4f)
    }

    @Test
    fun sitOnDistantObjectWhileSeatedStandsUpFirstThenWalksAndConfirmsSit() = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Seated Walk", "pw", deviceId = "seated-walk"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                val _ = session.scene.awaitObject(40L)
                val _ = session.agentPosition.awaitState(what = "agent position initialized") { it != null }

                val benchId = UUID(0x1234, 1L)
                val distantId = UUID(0x1234, 2L)
                assertTrue(session.sitOn(benchId))
                grid.awaitCondition(what = "AgentSit sent for initial bench") { grid.agentSitCount.get() == 1 }
                val _ = session.isSeated.awaitState(what = "avatar seated on initial bench") { it }
                val _ = session.scene.awaitSceneValue(what = "own avatar parentId != 0") { scene ->
                    scene.get(40L)?.takeIf { it.parentId != 0L }
                }

                val startPos = session.agentPosition.value!!
                val farTarget = Vec3(startPos.x + 12f, startPos.y, startPos.z)
                grid.sitResponseProvider = { id, _ ->
                    Incoming.AvatarSitResponse(
                        targetId = id,
                        autoPilot = true,
                        sitPosition = farTarget,
                        sitRotation = Quat.IDENTITY,
                        cameraEyeOffset = Vec3.ZERO,
                        cameraAtOffset = Vec3.ZERO,
                        forceMouselook = false,
                    )
                }

                assertTrue(session.sitOn(distantId))
                grid.awaitCondition(what = "stand-up sent") { grid.standUpCount.get() >= 1 }
                val _ = session.scene.awaitSceneValue(what = "own avatar parentId == 0") { scene ->
                    scene.get(40L)?.takeIf { it.parentId == 0L }
                }
                val _ = session.autoPilot.awaitStateValue(what = "walk-to-sit autopilot active") {
                    (it as? AutoPilotState.WalkingTo)?.takeIf { walking ->
                        kotlin.math.abs(walking.targetX - farTarget.x) < 0.1f
                    }
                }
                delay(120)
                assertEquals("AgentSit must wait until walk-to-sit arrival", 1, grid.agentSitCount.get())
                assertFalse("Avatar must remain standing while walking to distant seat", session.isSeated.value)

                // Arrive at target and confirm AgentSit.
                session.setAgentPositionForTest(farTarget)
                session.stepAutoPilot()
                grid.awaitCondition(what = "AgentSit sent upon arrival at distant seat") { grid.agentSitCount.get() == 2 }
                val _ = session.isSeated.awaitState(what = "seated at distant seat") { it }
                assertEquals(AutoPilotState.Idle, session.autoPilot.value)

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun seatedAutoPilotSitResponseRespectsRlvaUnsitAndStopsOnStandUpTimeout() = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val monoClock = java.util.concurrent.atomic.AtomicLong(30_000L)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Seated RLVa Walk", "pw", deviceId = "seated-rlva-walk"),
                )
                val session = ViewerSession(
                    http = http,
                    scope = scope,
                    monotonicClock = monoClock::get,
                    endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
                )
                val notices = session.notices.recordIn(scope)
                session.connect(login)
                val _ = session.scene.awaitObject(40L)
                val _ = session.agentPosition.awaitState(what = "agent position initialized") { it != null }

                val benchId = UUID(0x1234, 1L)
                val distantId = UUID(0x1234, 2L)
                assertTrue(session.sitOn(benchId))
                grid.awaitCondition(what = "AgentSit sent for bench") { grid.agentSitCount.get() == 1 }
                val _ = session.isSeated.awaitState(what = "avatar seated on bench") { it }
                val _ = session.scene.awaitSceneValue(what = "own avatar parentId != 0") { scene ->
                    scene.get(40L)?.takeIf { it.parentId != 0L }
                }

                val startPos = session.agentPosition.value!!
                val farTarget = Vec3(startPos.x + 12f, startPos.y, startPos.z)

                // 1. If RLVa @unsit=n activates before AvatarSitResponse(autoPilot = true) arrives,
                // onAvatarSitResponse must reject without standing up or starting Auto-Pilot.
                session.setRlvaEnabled(true)
                val collarId = UUID.randomUUID()
                grid.sitResponseProvider = { id, _ ->
                    session.rlva.processCommand(collarId, "Collar", "@unsit=n")
                    Incoming.AvatarSitResponse(
                        targetId = id,
                        autoPilot = true,
                        sitPosition = farTarget,
                        sitRotation = Quat.IDENTITY,
                        cameraEyeOffset = Vec3.ZERO,
                        cameraAtOffset = Vec3.ZERO,
                        forceMouselook = false,
                    )
                }
                assertTrue(session.sitOn(distantId))
                val _ = notices.awaitStateValue(what = "RLVa unsit error notice on autoPilot sit response") { list ->
                    list.filterIsInstance<ViewerNotice.Error>().firstOrNull {
                        it.text == "Standing up is restricted by RLVa"
                    }
                }
                delay(120)
                assertEquals("Must not stand up under @unsit=n", 0, grid.standUpCount.get())
                assertEquals("Must not start Auto-Pilot under @unsit=n", AutoPilotState.Idle, session.autoPilot.value)
                assertTrue(session.isSeated.value)

                // 2. Lift @unsit=n and drop all STAND_UP packets so stand-up times out past SIT_TRANSITION_GRACE_MS.
                // followOwnAvatar() must restore _isSeated = true and stop walk-to-sit Auto-Pilot cleanly.
                session.rlva.processCommand(collarId, "Collar", "@unsit=y")
                grid.dropInitialStandUpPackets = Int.MAX_VALUE
                grid.sitResponseProvider = { id, _ ->
                    Incoming.AvatarSitResponse(
                        targetId = id,
                        autoPilot = true,
                        sitPosition = farTarget,
                        sitRotation = Quat.IDENTITY,
                        cameraEyeOffset = Vec3.ZERO,
                        cameraAtOffset = Vec3.ZERO,
                        forceMouselook = false,
                    )
                }
                assertTrue(session.sitOn(distantId))
                val _ = session.autoPilot.awaitStateValue(what = "walk-to-sit autopilot starts") {
                    it as? AutoPilotState.WalkingTo
                }

                monoClock.addAndGet(3_500L)
                val _ = session.isSeated.awaitState(what = "stand-up timeout restores seated state") { it }
                val _ = session.autoPilot.awaitState(what = "stand-up timeout stops walk-to-sit autopilot") {
                    it == AutoPilotState.Idle
                }
                assertEquals("Timed-out walk-to-sit must not confirm AgentSit", 1, grid.agentSitCount.get())

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }
}
