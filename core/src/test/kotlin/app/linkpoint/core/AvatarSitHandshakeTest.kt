package app.linkpoint.core

import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.mock.MockGrid
import app.linkpoint.core.model.AutoPilotState
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.net.AgentControl
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.AvatarAnimations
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
                val benchObj = session.scene.awaitObject(1L)
                val (benchWorldPos, benchWorldRot) = session.scene.worldTransform(benchObj)!!
                val _ = session.agentPosition.awaitStateValue(what = "agent position initialized") { it }
                val localOffset = Vec3(0.25f, -0.5f, 0.55f)
                val expectedWorldTarget = benchWorldPos + benchWorldRot.rotate(localOffset)
                val benchId = UUID(0x1234, 1L)

                grid.sitResponseProvider = { id, _ ->
                    Incoming.AvatarSitResponse(
                        targetId = id,
                        autoPilot = true,
                        sitPosition = localOffset,
                        sitRotation = Quat.IDENTITY,
                        cameraEyeOffset = Vec3.ZERO,
                        cameraAtOffset = Vec3.ZERO,
                        forceMouselook = false,
                    )
                }

                // 1. AutoPilot sit starts walking without immediately sending AgentSit.
                assertTrue(session.sitOn(benchId))
                val walking = session.autoPilot.awaitStateValue(what = "walk-to-sit autopilot active") { state ->
                    (state as? AutoPilotState.WalkingTo)?.takeIf {
                        kotlin.math.abs(it.targetX - expectedWorldTarget.x) < 1e-3f
                    }
                }
                assertEquals(expectedWorldTarget.x, walking.targetX, 1e-3f)
                assertEquals(expectedWorldTarget.y, walking.targetY, 1e-3f)
                assertEquals(expectedWorldTarget.z, walking.targetZ!!, 1e-3f)
                delay(120)
                assertEquals("AgentSit must wait for autopilot arrival", 0, grid.agentSitCount.get())

                // 2. Manual movement cancels walk-to-sit without sending AgentSit.
                session.setMovement(forward = 1, strafe = 0)
                assertEquals(AutoPilotState.Idle, session.autoPilot.value)
                delay(120)
                assertEquals("Cancelled walk-to-sit must not send AgentSit", 0, grid.agentSitCount.get())
                session.setMovement(forward = 0, strafe = 0)

                // 3. Request again with the agent already within stop distance -> arrives and confirms AgentSit.
                val nearAgentPos = Vec3(expectedWorldTarget.x - 0.5f, expectedWorldTarget.y, expectedWorldTarget.z)
                moveOwnAvatarForTest(session, nearAgentPos)
                grid.sitResponseProvider = { id, _ ->
                    Incoming.AvatarSitResponse(
                        targetId = id,
                        autoPilot = true,
                        sitPosition = localOffset,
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
                val _ = session.scene.awaitSceneValue(what = "avatar unparented") {
                    val me = it.get(40L)
                    if (me != null && me.parentId == 0L) true else null
                }
                val _ = session.standUpLatchActive.awaitState(what = "stand-up latch cleared") { !it }
                assertEquals(1_000L, session.agentUpdateDelayMs())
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
    fun rlvaForceSitWithAutoPilotBypassesUnsitRestrictionWhileSeatedButManualSitStillFails() = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "RLVa Force AutoPilot", "pw", deviceId = "rlva-force-ap"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                val notices = session.notices.recordIn(scope)
                session.connect(login)
                val _ = session.scene.awaitObject(40L)
                val _ = session.agentPosition.awaitState(what = "agent position initialized") { it != null }

                val benchId = UUID(0x1234, 1L)
                val distantId = UUID(0x1234, 2L)
                val redirectedTargetId = distantId
                val requestedLinksetPrimId = UUID.randomUUID()
                val distantObj = session.scene.awaitObject(2L)
                val (distantWorldPos, distantWorldRot) = session.scene.worldTransform(distantObj)!!
                val localOffset = Vec3(0.25f, -0.25f, 0.55f)
                val expectedWorldTarget = distantWorldPos + distantWorldRot.rotate(localOffset)

                // Sit on initial bench and enforce @unsit=n.
                assertTrue(session.sitOn(benchId))
                grid.awaitCondition(what = "AgentSit sent for initial bench") { grid.agentSitCount.get() == 1 }
                val _ = session.isSeated.awaitState(what = "avatar seated on initial bench") { it }
                val _ = session.scene.awaitSceneValue(what = "own avatar parentId != 0") { scene ->
                    scene.get(40L)?.takeIf { it.parentId != 0L }
                }

                session.setRlvaEnabled(true)
                val collarId = UUID.randomUUID()
                val _ = session.rlva.processCommand(collarId, "Collar", "@unsit=n")
                assertFalse("@unsit=n must be active", session.rlva.canUnsit())

                // 1. Manual sitOn while seated under @unsit=n must still fail.
                assertFalse("Manual sitOn must remain blocked under @unsit=n", session.sitOn(distantId))
                val _ = notices.awaitStateValue(what = "manual sit blocked notice") { list ->
                    list.filterIsInstance<ViewerNotice.Error>().firstOrNull {
                        it.text == "Standing up is restricted by RLVa"
                    }
                }
                assertEquals("Manual sitOn must not stand up under @unsit=n", 0, grid.standUpCount.get())
                assertEquals(AutoPilotState.Idle, session.autoPilot.value)
                assertTrue(session.isSeated.value)

                // 2. RLVa ForceSit with autoPilot = true (even when simulator redirects targetId to another prim
                // in the linkset) must bypass @unsit=n, stand up, walk to target, and confirm AgentSit on arrival.
                grid.sitResponseProvider = { _, _ ->
                    Incoming.AvatarSitResponse(
                        targetId = redirectedTargetId,
                        autoPilot = true,
                        sitPosition = localOffset,
                        sitRotation = Quat.IDENTITY,
                        cameraEyeOffset = Vec3.ZERO,
                        cameraAtOffset = Vec3.ZERO,
                        forceMouselook = false,
                    )
                }
                grid.sendOwnerSay(collarId, "Collar", "@sit:$requestedLinksetPrimId=force")

                grid.awaitCondition(what = "ForceSit stands up before walking") { grid.standUpCount.get() >= 1 }
                val _ = session.scene.awaitSceneValue(what = "own avatar unparented for ForceSit walk") { scene ->
                    scene.get(40L)?.takeIf { it.parentId == 0L }
                }
                val walking = session.autoPilot.awaitStateValue(what = "ForceSit walk-to-sit autopilot active") {
                    (it as? AutoPilotState.WalkingTo)?.takeIf { state ->
                        kotlin.math.abs(state.targetX - expectedWorldTarget.x) < 1e-3f &&
                            kotlin.math.abs(state.targetY - expectedWorldTarget.y) < 1e-3f
                    }
                }
                assertEquals(expectedWorldTarget.x, walking.targetX, 1e-3f)
                assertEquals(expectedWorldTarget.y, walking.targetY, 1e-3f)
                assertEquals(expectedWorldTarget.z, walking.targetZ!!, 1e-3f)
                assertFalse("Avatar must stand while walking to ForceSit target", session.isSeated.value)

                // Arrive at target and verify AgentSit is confirmed.
                moveOwnAvatarForTest(session, expectedWorldTarget)
                session.stepAutoPilot()
                grid.awaitCondition(what = "AgentSit sent upon ForceSit autopilot arrival") { grid.agentSitCount.get() == 2 }
                val _ = session.isSeated.awaitState(what = "avatar seated at ForceSit target") { it }
                assertEquals(AutoPilotState.Idle, session.autoPilot.value)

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
        assertNull(rig.sitTargetId)
    }

    @Test
    fun cameraRigResolvesChildPrimSitTargetTransformInRotatedLinksetForMonoAndStereo() {
        val nowNanos = 1_000_000_000L
        val scene = SceneStore(clockNanos = { nowNanos })
        val rootId = UUID(10L, 1L)
        val childSeatId = UUID(10L, 2L)

        // Linkset root at (100, 50, 25) rotated +90 deg around Z (local +X -> world +Y, local +Y -> world -X).
        val rootPos = Vec3(100f, 50f, 25f)
        val rootRot = Quat.aroundZ((PI / 2.0).toFloat())
        scene.putForTest(
            SimObject(
                localId = 100L,
                fullId = rootId,
                pcode = PCode.PRIM,
                position = rootPos,
                rotation = rootRot,
                scale = Vec3(4f, 4f, 0.5f),
            ),
        )

        // Child seat offset (2, 0, 1) in root space and rotated another +90 deg around Z
        // -> world pos = (100, 50, 25) + rotZ(+90)(2, 0, 1) = (100, 52, 26)
        // -> world rot = rotZ(+180): local +X -> world -X, local -X -> world +X
        scene.putForTest(
            SimObject(
                localId = 101L,
                fullId = childSeatId,
                parentId = 100L,
                pcode = PCode.PRIM,
                position = Vec3(2f, 0f, 1f),
                rotation = Quat.aroundZ((PI / 2.0).toFloat()),
                scale = Vec3(1f, 1f, 0.5f),
            ),
        )

        val rig = CameraRig()
        val eyeOffset = Vec3(-3f, 0f, 1.5f)
        val atOffset = Vec3(1f, 0f, 0.5f)
        rig.applySitCamera(eyeOffset, atOffset, forceMouselook = false, targetId = childSeatId)
        assertEquals(childSeatId, rig.sitTargetId)

        val resolved = rig.updateSitFrame(scene, fallbackParentLocalId = 100L, nowNanos = nowNanos)
        assertNotNull(resolved)
        assertEquals(100f, resolved!!.first.x, 1e-4f)
        assertEquals(52f, resolved.first.y, 1e-4f)
        assertEquals(26f, resolved.first.z, 1e-4f)
        assertEquals(resolved.first, rig.sitFrameOrigin)
        assertEquals(resolved.second, rig.sitFrameRotation)

        val avatarPos = Vec3(100f, 52f, 26.5f)
        val mono = rig.resolveMono(avatarPos, avatarEyeHeight = 1.62f)
        // World eye = (100, 52, 26) + rotZ(+180)(-3, 0, 1.5) = (103, 52, 27.5)
        assertEquals(103f, mono.eye.x, 1e-4f)
        assertEquals(52f, mono.eye.y, 1e-4f)
        assertEquals(27.5f, mono.eye.z, 1e-4f)
        // World center = (100, 52, 26) + rotZ(+180)(1, 0, 0.5) = (99, 52, 26.5)
        assertEquals(99f, mono.center.x, 1e-4f)
        assertEquals(52f, mono.center.y, 1e-4f)
        assertEquals(26.5f, mono.center.z, 1e-4f)

        // Stereo eyes stay centered on the child-prim mono pose with matching forward vector.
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

        // copyFrom preserves sitTargetId across backend swaps.
        val copied = CameraRig()
        copied.copyFrom(rig)
        assertEquals(childSeatId, copied.sitTargetId)

        // clearSitCamera resets sitTargetId to null.
        rig.clearSitCamera()
        assertNull(rig.sitTargetId)
        assertNull(rig.sitFrameOrigin)
        assertNull(rig.sitFrameRotation)
    }

    @Test
    fun cameraRigTracksMovingLinksetChildPrimSitTargetAcrossFrames() {
        var fakeNowNanos = 5_000_000_000L
        val scene = SceneStore(clockNanos = { fakeNowNanos })
        val rootId = UUID(20L, 1L)
        val childSeatId = UUID(20L, 2L)

        // Moving linkset root translating +4 m/s along +X, with child seat offset +2m on +Y.
        scene.putForTest(
            SimObject(
                localId = 200L,
                fullId = rootId,
                pcode = PCode.PRIM,
                position = Vec3(120f, 80f, 30f),
                rotation = Quat.IDENTITY,
                scale = Vec3(3f, 5f, 1f),
                velocity = Vec3(4f, 0f, 0f),
                motionTimestampNanos = fakeNowNanos,
            ),
        )
        scene.putForTest(
            SimObject(
                localId = 201L,
                fullId = childSeatId,
                parentId = 200L,
                pcode = PCode.PRIM,
                position = Vec3(0f, 2f, 0.5f),
                rotation = Quat.IDENTITY,
                scale = Vec3(1f, 1f, 0.5f),
                motionTimestampNanos = fakeNowNanos,
            ),
        )

        val rig = CameraRig()
        val eyeOffset = Vec3(-2f, 0f, 1f)
        val atOffset = Vec3(2f, 0f, 0.5f)
        rig.applySitCamera(eyeOffset, atOffset, forceMouselook = false, targetId = childSeatId)

        val t0 = rig.updateSitFrame(scene, fallbackParentLocalId = 200L, nowNanos = fakeNowNanos)
        assertNotNull(t0)
        assertEquals(120f, t0!!.first.x, 1e-4f)
        assertEquals(82f, t0.first.y, 1e-4f)
        assertEquals(30.5f, t0.first.z, 1e-4f)

        // Advance 0.5 seconds: root moves +2m along +X, so child seat moves to (122, 82, 30.5).
        fakeNowNanos += 500_000_000L
        val t1 = rig.updateSitFrame(scene, fallbackParentLocalId = 200L, nowNanos = fakeNowNanos)
        assertNotNull(t1)
        assertEquals(122f, t1!!.first.x, 1e-3f)
        assertEquals(82f, t1.first.y, 1e-3f)
        assertEquals(30.5f, t1.first.z, 1e-3f)

        val pose = rig.resolveMono(Vec3(122f, 82f, 31f), avatarEyeHeight = 1.62f)
        assertEquals(120f, pose.eye.x, 1e-3f)
        assertEquals(82f, pose.eye.y, 1e-3f)
        assertEquals(31.5f, pose.eye.z, 1e-3f)
    }

    @Test
    fun cameraRigFallsBackToRootParentWhenSitTargetMissingZeroOrIncompleteParentChain() {
        val nowNanos = 2_000_000_000L
        val scene = SceneStore(clockNanos = { nowNanos })
        val rootId = UUID(30L, 1L)
        val childSeatId = UUID(30L, 2L)
        val orphanChildId = UUID(30L, 3L)

        val rootPos = Vec3(64f, 96f, 22f)
        val rootRot = Quat.aroundZ((PI / 2.0).toFloat())
        scene.putForTest(
            SimObject(
                localId = 300L,
                fullId = rootId,
                pcode = PCode.PRIM,
                position = rootPos,
                rotation = rootRot,
                scale = Vec3(4f, 4f, 1f),
            ),
        )

        val rig = CameraRig()
        rig.applySitCamera(Vec3(-2f, 0f, 1f), Vec3(1f, 0f, 0.5f), forceMouselook = false, targetId = childSeatId)

        // 1. Child prim has not streamed into SceneStore yet -> falls back to root prim (localId 300).
        val missingFallback = rig.updateSitFrame(scene, fallbackParentLocalId = 300L, nowNanos = nowNanos)
        assertNotNull(missingFallback)
        assertEquals(rootPos, missingFallback!!.first)
        assertEquals(rootPos, rig.sitFrameOrigin)

        // 2. Child prim arrives in SceneStore -> next frame locks onto the child prim transform.
        scene.putForTest(
            SimObject(
                localId = 301L,
                fullId = childSeatId,
                parentId = 300L,
                pcode = PCode.PRIM,
                position = Vec3(3f, 0f, 1f),
                rotation = Quat.IDENTITY,
                scale = Vec3(1f, 1f, 0.5f),
            ),
        )
        val lockedChild = rig.updateSitFrame(scene, fallbackParentLocalId = 300L, nowNanos = nowNanos)
        assertNotNull(lockedChild)
        // World pos = (64, 96, 22) + rotZ(+90)(3, 0, 1) = (64, 99, 23)
        assertEquals(64f, lockedChild!!.first.x, 1e-4f)
        assertEquals(99f, lockedChild.first.y, 1e-4f)
        assertEquals(23f, lockedChild.first.z, 1e-4f)

        // 3. Zero UUID targetId -> falls back to root prim.
        rig.applySitCamera(Vec3(-2f, 0f, 1f), Vec3(1f, 0f, 0.5f), forceMouselook = false, targetId = UUID(0L, 0L))
        val zeroFallback = rig.updateSitFrame(scene, fallbackParentLocalId = 300L, nowNanos = nowNanos)
        assertNotNull(zeroFallback)
        assertEquals(rootPos, zeroFallback!!.first)

        // 4. Child prim with incomplete parent chain (missing parentId 999) -> falls back to root prim.
        scene.putForTest(
            SimObject(
                localId = 302L,
                fullId = orphanChildId,
                parentId = 999L,
                pcode = PCode.PRIM,
                position = Vec3(5f, 5f, 5f),
                rotation = Quat.IDENTITY,
                scale = Vec3(1f, 1f, 1f),
            ),
        )
        rig.applySitCamera(Vec3(-2f, 0f, 1f), Vec3(1f, 0f, 0.5f), forceMouselook = false, targetId = orphanChildId)
        val orphanFallback = rig.updateSitFrame(scene, fallbackParentLocalId = 300L, nowNanos = nowNanos)
        assertNotNull(orphanFallback)
        assertEquals(rootPos, orphanFallback!!.first)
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

                val distantObj = session.scene.awaitObject(2L)
                val (distantWorldPos, distantWorldRot) = session.scene.worldTransform(distantObj)!!
                val localOffset = Vec3(0.5f, -0.25f, 0.55f)
                val expectedWorldTarget = distantWorldPos + distantWorldRot.rotate(localOffset)
                grid.sitResponseProvider = { id, _ ->
                    Incoming.AvatarSitResponse(
                        targetId = id,
                        autoPilot = true,
                        sitPosition = localOffset,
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
                val walking = session.autoPilot.awaitStateValue(what = "walk-to-sit autopilot active") {
                    (it as? AutoPilotState.WalkingTo)?.takeIf { state ->
                        kotlin.math.abs(state.targetX - expectedWorldTarget.x) < 1e-3f &&
                            kotlin.math.abs(state.targetY - expectedWorldTarget.y) < 1e-3f
                    }
                }
                assertEquals(expectedWorldTarget.x, walking.targetX, 1e-3f)
                assertEquals(expectedWorldTarget.y, walking.targetY, 1e-3f)
                assertEquals(expectedWorldTarget.z, walking.targetZ!!, 1e-3f)
                delay(120)
                assertEquals("AgentSit must wait until walk-to-sit arrival", 1, grid.agentSitCount.get())
                assertFalse("Avatar must remain standing while walking to distant seat", session.isSeated.value)

                // Arrive at target and confirm AgentSit.
                moveOwnAvatarForTest(session, expectedWorldTarget)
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

                val distantObj = session.scene.awaitObject(2L)
                val (distantWorldPos, distantWorldRot) = session.scene.worldTransform(distantObj)!!
                val localOffset = Vec3(0.2f, 0.3f, 0.55f)
                val expectedWorldTarget = distantWorldPos + distantWorldRot.rotate(localOffset)

                // 1. If RLVa @unsit=n activates before AvatarSitResponse(autoPilot = true) arrives,
                // onAvatarSitResponse must reject without standing up or starting Auto-Pilot.
                session.setRlvaEnabled(true)
                val collarId = UUID.randomUUID()
                grid.sitResponseProvider = { id, _ ->
                    session.rlva.processCommand(collarId, "Collar", "@unsit=n")
                    Incoming.AvatarSitResponse(
                        targetId = id,
                        autoPilot = true,
                        sitPosition = localOffset,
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
                        sitPosition = localOffset,
                        sitRotation = Quat.IDENTITY,
                        cameraEyeOffset = Vec3.ZERO,
                        cameraAtOffset = Vec3.ZERO,
                        forceMouselook = false,
                    )
                }
                assertTrue(session.sitOn(distantId))
                val walking = session.autoPilot.awaitStateValue(what = "walk-to-sit autopilot starts") {
                    it as? AutoPilotState.WalkingTo
                }
                assertEquals(expectedWorldTarget.x, walking.targetX, 1e-3f)
                assertEquals(expectedWorldTarget.y, walking.targetY, 1e-3f)
                assertEquals(expectedWorldTarget.z, walking.targetZ!!, 1e-3f)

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

    @Test
    fun groundSitToObjectSitPreservesCameraOffsetsAndForcedMouselookAcrossDelayedParenting() = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Ground Sit Cam", "pw", deviceId = "ground-sit-cam"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                val selfAgentId = UUID.fromString(login.agentId)
                val _ = session.scene.awaitObject(40L)

                // Start in an active ground-sit state.
                assertTrue(session.sitOnGround())
                val _ = session.scene.awaitSceneValue(what = "ground-sit animation in scene") { scene ->
                    val anims = scene.avatarAppearance(selfAgentId)?.animations.orEmpty()
                    if (AvatarAnimations.isGroundSitting(anims)) true else null
                }
                assertTrue(session.isSeated.value)
                assertTrue(session.isGroundSitting.value)

                // Sit on an object with custom camera offsets + forced mouselook while parenting is delayed.
                val benchId = UUID(0x1234, 1L)
                val eyeOffset = Vec3(-3.25f, 0.5f, 1.75f)
                val atOffset = Vec3(0.25f, -0.1f, 0.9f)
                grid.deferAgentSitParenting = true
                grid.sitResponseProvider = { id, _ ->
                    Incoming.AvatarSitResponse(
                        targetId = id,
                        autoPilot = false,
                        sitPosition = Vec3(0f, 0f, 0.55f),
                        sitRotation = Quat.IDENTITY,
                        cameraEyeOffset = eyeOffset,
                        cameraAtOffset = atOffset,
                        forceMouselook = true,
                    )
                }

                assertTrue(session.sitOn(benchId))
                grid.awaitCondition(what = "AgentSit sent from ground sit") { it.agentSitCount.get() == 1 }
                val _ = session.sitCamera.awaitState(what = "sitCamera applied on confirmSit") { it != null }

                // Re-deliver ground-sit animation while still unparented; followOwnAvatar must preserve sitCamera.
                grid.sendAvatarAnimations(listOf(AvatarAnimations.SIT_GROUND_IDS.first()))
                session.followOwnAvatar()
                val pendingCam = session.sitCamera.value
                assertNotNull("sitCamera must not be cleared by ground-sit animation before parenting", pendingCam)
                assertEquals(eyeOffset, pendingCam!!.cameraEyeOffset)
                assertEquals(atOffset, pendingCam.cameraAtOffset)
                assertTrue(pendingCam.forceMouselook)
                assertFalse(session.isGroundSitting.value)

                // Deliver delayed parenting update and verify CameraRig receives the preserved offsets and mouselook.
                grid.sendAvatarParentUpdate(1L)
                grid.groundSeated = false
                grid.sendAvatarAnimations(emptyList())
                val _ = session.scene.awaitSceneValue(what = "delayed parenting applied") { scene ->
                    scene.get(40L)?.takeIf { it.parentId == 1L }
                }
                session.followOwnAvatar()

                val confirmedCam = session.sitCamera.value
                assertNotNull("sitCamera must stay populated after delayed parenting completes", confirmedCam)
                assertEquals(eyeOffset, confirmedCam!!.cameraEyeOffset)
                assertEquals(atOffset, confirmedCam.cameraAtOffset)
                assertTrue(confirmedCam.forceMouselook)
                assertTrue(session.isSeated.value)
                assertFalse(session.isGroundSitting.value)

                val rig = CameraRig()
                rig.applySitCamera(confirmedCam.cameraEyeOffset, confirmedCam.cameraAtOffset, confirmedCam.forceMouselook)
                assertEquals(CameraMode.MOUSELOOK, rig.mode)
                rig.applySitCamera(confirmedCam.cameraEyeOffset, confirmedCam.cameraAtOffset, forceMouselook = false)
                val pose = rig.resolveMono(Vec3(100f, 100f, 25f))
                assertEquals(Vec3(96.75f, 100.5f, 26.75f), pose.eye)
                assertEquals(Vec3(100.25f, 99.9f, 25.9f), pose.center)

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun concurrentAutoPilotSitResponseWithinStopDistanceDoesNotDeadlockWithStandAndGroundSit() = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Sit Lock Race", "pw", deviceId = "sit-lock-race"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                val _ = session.scene.awaitObject(40L)
                val benchObj = session.scene.awaitObject(1L)
                val (benchWorldPos, benchWorldRot) = session.scene.worldTransform(benchObj)!!
                val _ = session.agentPosition.awaitStateValue(what = "agent position initialized") { it }
                val localOffset = Vec3(0f, 0f, 0.55f)
                val expectedWorldTarget = benchWorldPos + benchWorldRot.rotate(localOffset)
                val nearAgentPos = Vec3(expectedWorldTarget.x - 0.5f, expectedWorldTarget.y, expectedWorldTarget.z)
                moveOwnAvatarForTest(session, nearAgentPos)
                val benchId = UUID(0x1234, 1L)
                val responsesIssued = java.util.concurrent.atomic.AtomicInteger(0)

                grid.sitResponseProvider = { id, _ ->
                    responsesIssued.incrementAndGet()
                    Incoming.AvatarSitResponse(
                        targetId = id,
                        autoPilot = true,
                        sitPosition = localOffset,
                        sitRotation = Quat.IDENTITY,
                        cameraEyeOffset = Vec3.ZERO,
                        cameraAtOffset = Vec3.ZERO,
                        forceMouselook = false,
                    )
                }

                val startLatch = java.util.concurrent.CountDownLatch(1)
                val stop = java.util.concurrent.atomic.AtomicBoolean(false)
                val failure = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
                val contenderIterations = java.util.concurrent.atomic.AtomicInteger(0)

                val contender = kotlin.concurrent.thread(name = "sit-lock-contender") {
                    try {
                        startLatch.await()
                        while (!stop.get()) {
                            val _ = session.standUp()
                            val _ = session.sitOnGround()
                            contenderIterations.incrementAndGet()
                        }
                    } catch (t: Throwable) {
                        val _ = failure.compareAndSet(null, t)
                    }
                }

                val driver = kotlin.concurrent.thread(name = "sit-lock-driver") {
                    try {
                        startLatch.await()
                        repeat(150) {
                            val _ = session.sitOn(benchId)
                            Thread.yield()
                        }
                    } catch (t: Throwable) {
                        val _ = failure.compareAndSet(null, t)
                    }
                }

                try {
                    startLatch.countDown()
                    driver.join(10_000L)
                    assertFalse("Driver thread timed out (possible autoPilotLock/sitStateLock deadlock)", driver.isAlive)
                    grid.awaitCondition(timeoutMs = 5_000L, what = "autoPilot sit responses processed") {
                        responsesIssued.get() > 0 && contenderIterations.get() > 0
                    }
                } finally {
                    stop.set(true)
                    contender.join(10_000L)
                }

                assertFalse("Contender thread timed out (possible autoPilotLock/sitStateLock deadlock)", contender.isAlive)
                assertNull("Unexpected exception during concurrent sit/stand stress: ${failure.get()}", failure.get())

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun autoPilotSitTransformsNonZeroLocalOffsetOnRotatedTargetPrim() = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Sit Rotated", "pw", deviceId = "sit-rotated"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                val _ = session.scene.awaitObject(40L)
                val _ = session.agentPosition.awaitStateValue(what = "agent position initialized") { it }

                // Prim at (150, 140, 25) rotated +90 deg around Z: local +X -> world +Y, local +Y -> world -X.
                val targetId = UUID(0x1234, 9001L)
                val rotatedTarget = SimObject(
                    localId = 9001L,
                    fullId = targetId,
                    pcode = PCode.PRIM,
                    position = Vec3(150f, 140f, 25f),
                    rotation = Quat.aroundZ((PI / 2.0).toFloat()),
                    scale = Vec3(2f, 1f, 1f),
                )
                session.scene.putForTest(rotatedTarget)

                val localOffset = Vec3(1.5f, -0.5f, 0.55f)
                // rotZ(+90)(1.5, -0.5, 0.55) = (0.5, 1.5, 0.55) -> world (150.5, 141.5, 25.55)
                val expectedWorld = Vec3(150.5f, 141.5f, 25.55f)
                grid.sitResponseProvider = { id, _ ->
                    Incoming.AvatarSitResponse(
                        targetId = id,
                        autoPilot = true,
                        sitPosition = localOffset,
                        sitRotation = Quat.IDENTITY,
                        cameraEyeOffset = Vec3.ZERO,
                        cameraAtOffset = Vec3.ZERO,
                        forceMouselook = false,
                    )
                }

                assertTrue(session.sitOn(targetId))
                val walking = session.autoPilot.awaitStateValue(what = "rotated prim walk-to-sit autopilot active") {
                    it as? AutoPilotState.WalkingTo
                }
                assertEquals(expectedWorld.x, walking.targetX, 1e-3f)
                assertEquals(expectedWorld.y, walking.targetY, 1e-3f)
                assertEquals(expectedWorld.z, walking.targetZ!!, 1e-3f)
                delay(100)
                assertEquals("AgentSit must wait for autopilot arrival", 0, grid.agentSitCount.get())

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun autoPilotSitTransformsLocalOffsetOnLinkedChildPrim() = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Sit Child", "pw", deviceId = "sit-child"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                val _ = session.scene.awaitObject(40L)
                val _ = session.agentPosition.awaitStateValue(what = "agent position initialized") { it }

                // Root at (160, 150, 24) yawed +90 deg around Z.
                val rootPrim = SimObject(
                    localId = 9010L,
                    fullId = UUID(0x1234, 9010L),
                    pcode = PCode.PRIM,
                    position = Vec3(160f, 150f, 24f),
                    rotation = Quat.aroundZ((PI / 2.0).toFloat()),
                    scale = Vec3(2f, 2f, 1f),
                )
                // Child at local (2, 0, 1) yawed another +90 deg around Z -> world pos (160, 152, 25), world rot +180 deg.
                val childId = UUID(0x1234, 9011L)
                val childPrim = SimObject(
                    localId = 9011L,
                    fullId = childId,
                    parentId = rootPrim.localId,
                    pcode = PCode.PRIM,
                    position = Vec3(2f, 0f, 1f),
                    rotation = Quat.aroundZ((PI / 2.0).toFloat()),
                    scale = Vec3(1f, 1f, 1f),
                )
                session.scene.putForTest(rootPrim)
                session.scene.putForTest(childPrim)

                val localOffset = Vec3(1.0f, -0.5f, 0.55f)
                // rotZ(+180)(1.0, -0.5, 0.55) = (-1.0, 0.5, 0.55) -> world (159.0, 152.5, 25.55)
                val expectedWorld = Vec3(159.0f, 152.5f, 25.55f)
                grid.sitResponseProvider = { id, _ ->
                    Incoming.AvatarSitResponse(
                        targetId = id,
                        autoPilot = true,
                        sitPosition = localOffset,
                        sitRotation = Quat.IDENTITY,
                        cameraEyeOffset = Vec3.ZERO,
                        cameraAtOffset = Vec3.ZERO,
                        forceMouselook = false,
                    )
                }

                assertTrue(session.sitOn(childId))
                val walking = session.autoPilot.awaitStateValue(what = "child prim walk-to-sit autopilot active") {
                    it as? AutoPilotState.WalkingTo
                }
                assertEquals(expectedWorld.x, walking.targetX, 1e-3f)
                assertEquals(expectedWorld.y, walking.targetY, 1e-3f)
                assertEquals(expectedWorld.z, walking.targetZ!!, 1e-3f)
                delay(100)
                assertEquals("AgentSit must wait for autopilot arrival", 0, grid.agentSitCount.get())

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun autoPilotSitWithZeroLocalOffsetTargetsObjectWorldOrigin() = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Sit Zero", "pw", deviceId = "sit-zero"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                val _ = session.scene.awaitObject(40L)
                val _ = session.agentPosition.awaitStateValue(what = "agent position initialized") { it }

                val targetId = UUID(0x1234, 9020L)
                val target = SimObject(
                    localId = 9020L,
                    fullId = targetId,
                    pcode = PCode.PRIM,
                    position = Vec3(145f, 138f, 26f),
                    rotation = Quat.aroundZ((PI / 3.0).toFloat()),
                    scale = Vec3(1f, 1f, 1f),
                )
                session.scene.putForTest(target)

                grid.sitResponseProvider = { id, _ ->
                    Incoming.AvatarSitResponse(
                        targetId = id,
                        autoPilot = true,
                        sitPosition = Vec3.ZERO,
                        sitRotation = Quat.IDENTITY,
                        cameraEyeOffset = Vec3.ZERO,
                        cameraAtOffset = Vec3.ZERO,
                        forceMouselook = false,
                    )
                }

                assertTrue(session.sitOn(targetId))
                val walking = session.autoPilot.awaitStateValue(what = "zero-offset walk-to-sit autopilot active") {
                    it as? AutoPilotState.WalkingTo
                }
                assertEquals(145f, walking.targetX, 1e-3f)
                assertEquals(138f, walking.targetY, 1e-3f)
                assertEquals(26f, walking.targetZ!!, 1e-3f)
                delay(100)
                assertEquals("AgentSit must wait for autopilot arrival", 0, grid.agentSitCount.get())

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun autoPilotSitWithTargetAbsentFromSceneStoreFallsThroughToConfirmSit() = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Sit Missing", "pw", deviceId = "sit-missing"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                val _ = session.scene.awaitObject(40L)
                val _ = session.agentPosition.awaitStateValue(what = "agent position initialized") { it }

                val missingTargetId = UUID.randomUUID()
                assertNull(session.scene.findByFullId(missingTargetId))

                grid.sitResponseProvider = { id, _ ->
                    Incoming.AvatarSitResponse(
                        targetId = id,
                        autoPilot = true,
                        sitPosition = Vec3(0f, 0f, 0.55f),
                        sitRotation = Quat.IDENTITY,
                        cameraEyeOffset = Vec3.ZERO,
                        cameraAtOffset = Vec3.ZERO,
                        forceMouselook = false,
                    )
                }

                assertTrue(session.sitOn(missingTargetId))
                grid.awaitCondition(what = "AgentSit sent immediately when target is absent from SceneStore") {
                    it.agentSitCount.get() == 1
                }
                assertEquals(AutoPilotState.Idle, session.autoPilot.value)

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun passiveCameraHeadingUpdatesKeepPendingSitIntactWhileExplicitTurnCancelsIt() = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Sit Cam Drag", "pw", deviceId = "sit-cam-drag"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                val _ = session.scene.awaitObject(40L)
                val benchObj = session.scene.awaitObject(1L)
                val (benchWorldPos, benchWorldRot) = session.scene.worldTransform(benchObj)!!
                val _ = session.agentPosition.awaitStateValue(what = "agent position initialized") { it }
                val localOffset = Vec3(0.25f, -0.5f, 0.55f)
                val expectedWorldTarget = benchWorldPos + benchWorldRot.rotate(localOffset)
                val benchId = UUID(0x1234, 1L)

                grid.sitResponseProvider = { id, _ ->
                    Incoming.AvatarSitResponse(
                        targetId = id,
                        autoPilot = true,
                        sitPosition = localOffset,
                        sitRotation = Quat.IDENTITY,
                        cameraEyeOffset = Vec3.ZERO,
                        cameraAtOffset = Vec3.ZERO,
                        forceMouselook = false,
                    )
                }

                // 1. Start walk-to-sit Auto-Pilot and dispatch passive camera heading updates (Follow & Mouselook).
                assertTrue(session.sitOn(benchId))
                val _ = session.autoPilot.awaitStateValue(what = "walk-to-sit autopilot active") { state ->
                    state as? AutoPilotState.WalkingTo
                }

                session.setMovement(
                    forward = 0,
                    strafe = 0,
                    yaw = 0.85f,
                    turn = 0,
                    mouselook = false,
                    cameraHeadingOnly = true,
                )
                session.setMovement(
                    forward = 0,
                    strafe = 0,
                    yaw = 1.25f,
                    turn = 0,
                    mouselook = true,
                    cameraHeadingOnly = true,
                )
                assertTrue(
                    "Passive camera heading drags must not cancel walk-to-sit Auto-Pilot",
                    session.autoPilot.value is AutoPilotState.WalkingTo,
                )

                // Arrival still completes the pending object sit cleanly.
                moveOwnAvatarForTest(session, expectedWorldTarget)
                session.stepAutoPilot()
                grid.awaitCondition(what = "AgentSit sent after passive camera drags") { it.agentSitCount.get() == 1 }
                val _ = session.isSeated.awaitState(what = "avatar seated after passive camera drags") { it }

                // 2. Stand up, start a second walk-to-sit, and confirm explicit turn != 0 cancels it.
                assertTrue(session.standUp())
                val _ = session.isSeated.awaitState(what = "avatar standing") { !it }
                val _ = session.scene.awaitSceneValue(what = "avatar unparented") { scene ->
                    scene.get(40L)?.takeIf { it.parentId == 0L }
                }
                val farPos = Vec3(expectedWorldTarget.x - 10f, expectedWorldTarget.y, expectedWorldTarget.z)
                moveOwnAvatarForTest(session, farPos)

                assertTrue(session.sitOn(benchId))
                val _ = session.autoPilot.awaitStateValue(what = "second walk-to-sit autopilot active") { state ->
                    state as? AutoPilotState.WalkingTo
                }
                session.setMovement(forward = 0, strafe = 0, yaw = 0.3f, turn = 1, cameraHeadingOnly = false)
                assertEquals("Explicit turn must cancel walk-to-sit Auto-Pilot", AutoPilotState.Idle, session.autoPilot.value)
                session.setMovement(forward = 0, strafe = 0, yaw = 0.3f, turn = 0, cameraHeadingOnly = false)
                delay(120)
                assertEquals("Cancelled sit must not send AgentSit", 1, grid.agentSitCount.get())

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun seatedAndMouselookCameraHeadingUpdatesEmitZeroYawControlFlags() = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Vehicle Cam", "pw", deviceId = "vehicle-cam"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                val _ = session.scene.awaitObject(40L)

                val benchId = UUID(0x1234, 1L)
                assertTrue(session.sitOn(benchId))
                val _ = session.isSeated.awaitState(what = "avatar seated on vehicle") { it }

                val yawControlMask = AgentControl.YAW_POS or
                    AgentControl.YAW_NEG or
                    AgentControl.TURN_LEFT or
                    AgentControl.TURN_RIGHT

                // Clear earlier packets and drag camera in Follow mode while seated (flags == 0L, so MockGrid records no non-zero flags).
                grid.controlFlagsReceived.clear()
                session.setMovement(
                    forward = 0,
                    strafe = 0,
                    yaw = 0.9f,
                    turn = 0,
                    mouselook = false,
                    cameraHeadingOnly = true,
                )
                delay(150)
                assertEquals(0.9f, session.bodyYawRadians, 1e-4f)
                assertTrue(
                    "Seated Follow camera drag must emit zero yaw/turn flags",
                    grid.controlFlagsReceived.none { flags -> (flags and yawControlMask) != 0L },
                )

                // Drag camera in Mouselook mode while seated: MOUSELOOK is set, yaw/turn bits stay zero.
                grid.controlFlagsReceived.clear()
                session.setMovement(
                    forward = 0,
                    strafe = 0,
                    yaw = -0.6f,
                    turn = 0,
                    mouselook = true,
                    cameraHeadingOnly = true,
                )
                grid.awaitCondition(what = "Mouselook camera heading AgentUpdate received") {
                    it.controlFlagsReceived.any { flags -> (flags and AgentControl.MOUSELOOK) != 0L }
                }
                assertEquals(-0.6f, session.bodyYawRadians, 1e-4f)
                assertTrue(
                    "Seated Mouselook camera drag must emit zero yaw/turn flags",
                    grid.controlFlagsReceived.none { flags -> (flags and yawControlMask) != 0L },
                )

                // Explicit turn control while seated MUST still emit YAW_POS / YAW_NEG to steer the vehicle.
                grid.controlFlagsReceived.clear()
                session.setMovement(
                    forward = 0,
                    strafe = 0,
                    yaw = -0.2f,
                    turn = 1,
                    mouselook = false,
                    cameraHeadingOnly = false,
                )
                grid.awaitCondition(what = "Explicit turn YAW_POS received") {
                    it.controlFlagsReceived.any { flags -> (flags and AgentControl.YAW_POS) != 0L }
                }

                grid.controlFlagsReceived.clear()
                session.setMovement(
                    forward = 0,
                    strafe = 0,
                    yaw = -0.8f,
                    turn = -1,
                    mouselook = false,
                    cameraHeadingOnly = false,
                )
                grid.awaitCondition(what = "Explicit turn YAW_NEG received") {
                    it.controlFlagsReceived.any { flags -> (flags and AgentControl.YAW_NEG) != 0L }
                }

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun confirmSitClearsFlightDirectionalMovementAndSprintFlagsAndSendsAgentUpdate() = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Sit Move Clear", "pw", deviceId = "sit-move-clear"),
                )
                val session = createTestViewerSession(http, scope)
                session.connect(login)
                val _ = session.scene.awaitObject(40L)

                val directionalAndSprintMask =
                    AgentControl.AT_POS or
                        AgentControl.AT_NEG or
                        AgentControl.LEFT_POS or
                        AgentControl.LEFT_NEG or
                        AgentControl.UP_POS or
                        AgentControl.UP_NEG or
                        AgentControl.TURN_LEFT or
                        AgentControl.TURN_RIGHT or
                        AgentControl.YAW_POS or
                        AgentControl.YAW_NEG or
                        AgentControl.FAST_AT or
                        AgentControl.FAST_LEFT or
                        AgentControl.FAST_UP

                // Fly forward with strafe, climb, turn, sprint, and mouselook active before sitting on an object.
                session.setMovement(
                    forward = 1,
                    strafe = -1,
                    up = 1,
                    turn = -1,
                    fly = true,
                    fast = true,
                    mouselook = true,
                )
                assertTrue(session.isFlying.value)
                assertEquals(1, session.locomotion.value.forward)
                assertEquals(-1, session.locomotion.value.strafe)
                assertEquals(1, session.locomotion.value.up)
                assertEquals(-1, session.locomotion.value.turn)
                assertTrue(session.locomotion.value.isRunning)

                val benchId = UUID(0x1234, 1L)
                grid.sitResponseProvider = { id, _ ->
                    Incoming.AvatarSitResponse(
                        targetId = id,
                        autoPilot = false,
                        sitPosition = Vec3(0f, 0f, 0.55f),
                        sitRotation = Quat.IDENTITY,
                        cameraEyeOffset = Vec3.ZERO,
                        cameraAtOffset = Vec3.ZERO,
                        forceMouselook = false,
                    )
                }

                grid.controlFlagsReceived.clear()
                assertTrue("Object sit must remain allowed while flying", session.sitOn(benchId))
                grid.awaitCondition(what = "AgentSit sent and cleared AgentUpdate received") {
                    it.agentSitCount.get() >= 1 &&
                        it.controlFlagsReceived.any { flags ->
                            (flags and AgentControl.MOUSELOOK) != 0L &&
                                (flags and AgentControl.FLY) == 0L &&
                                (flags and directionalAndSprintMask) == 0L
                        }
                }
                val _ = session.isSeated.awaitState(what = "avatar seated on object") { it }

                val loco = session.locomotion.value
                assertFalse("confirmSit must clear flight", session.isFlying.value)
                assertFalse(loco.isFlying)
                assertEquals(0, loco.forward)
                assertEquals(0, loco.strafe)
                assertEquals(0, loco.up)
                assertEquals(0, loco.turn)
                assertFalse("confirmSit must clear locomotion isRunning", loco.isRunning)

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    /**
     * Moves both the own-avatar `SceneStore` entry (localId 40) and `ViewerSession._agentPosition`.
     * Updating only `_agentPosition` races with `agentUpdateLoop()` -> `followOwnAvatar()`, which
     * overwrites `_agentPosition` from `SceneStore` and can prevent `stepAutoPilot()` from
     * observing arrival under CPU contention.
     */
    private fun moveOwnAvatarForTest(session: ViewerSession, pos: Vec3) {
        val ownAvatar = checkNotNull(session.scene.get(40L)) { "Expected own avatar (localId=40) in scene" }
        session.scene.putForTest(ownAvatar.copy(position = pos))
        session.setAgentPositionForTest(pos)
    }
}
