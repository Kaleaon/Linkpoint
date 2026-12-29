package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Received
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.CameraFocusTarget
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.FollowCamParams
import app.linkpoint.core.scene.StereoConfig
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.Vec4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * Unit and session tests for `CameraConstraint` (`High 22`) state tracking, lifecycle resets,
 * and half-space eye clamping in [CameraRig].
 */
class CameraConstraintTest {

    private val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }

    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun login(sim: FakeSim) = LoginResult(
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

    private fun constraintPacket(x: Float, y: Float, z: Float, w: Float): Received = Received(
        Msg.CameraConstraint,
        WireWriter().vec4(x, y, z, w).toByteArray(),
    )

    private fun signedDistance(plane: Vec4, p: Vec3): Float {
        val len = plane.normalLength()
        return (plane.x * p.x + plane.y * p.y + plane.z * p.z + plane.w) / len
    }

    private fun assertPoseFinite(pose: CameraPose) {
        assertTrue(pose.eye.x.isFinite() && pose.eye.y.isFinite() && pose.eye.z.isFinite())
        assertTrue(pose.center.x.isFinite() && pose.center.y.isFinite() && pose.center.z.isFinite())
        assertTrue(pose.up.x.isFinite() && pose.up.y.isFinite() && pose.up.z.isFinite())
        assertTrue(pose.fovYDegrees.isFinite())
    }

    // ---- ViewerSession state & lifecycle --------------------------------------------------------

    @Test
    fun sessionDispatchUpdatesClearsOnZeroAndPreservesActivePlaneOnMalformedPayload() = runBlocking {
        val sc = scope()
        try {
            val session = createTestViewerSession(noHttp, sc)
            assertNull(session.cameraConstraintPlane.value)

            // Valid plane activates cameraConstraintPlane
            session.dispatchMessageForTest(constraintPacket(1f, 0f, 0f, -100f))
            assertEquals(Vec4(1f, 0f, 0f, -100f), session.cameraConstraintPlane.value)

            // Truncated and non-finite payloads fall back to Unhandled without clearing active plane
            session.dispatchMessageForTest(Received(Msg.CameraConstraint, ByteArray(12)))
            assertEquals(Vec4(1f, 0f, 0f, -100f), session.cameraConstraintPlane.value)

            session.dispatchMessageForTest(constraintPacket(Float.NaN, 0f, 0f, -100f))
            assertEquals(Vec4(1f, 0f, 0f, -100f), session.cameraConstraintPlane.value)

            // Zero-normal packet clears the active plane
            session.dispatchMessageForTest(constraintPacket(0f, 0f, 0f, 0f))
            assertNull(session.cameraConstraintPlane.value)

            // Tiny-normal packet (<= 1e-6f) also clears an active plane
            session.dispatchMessageForTest(constraintPacket(0f, 1f, 0f, -50f))
            assertNotNull(session.cameraConstraintPlane.value)
            session.dispatchMessageForTest(constraintPacket(1e-7f, 0f, 0f, -50f))
            assertNull(session.cameraConstraintPlane.value)
        } finally {
            sc.cancel()
        }
    }

    @Test
    fun sessionResetsCameraConstraintOnRegionHandoffAndDisconnect() = runBlocking {
        FakeSim().use { sim ->
            FakeSim(regionName = "Destville", gridX = 1002, gridY = 1003).use { destSim ->
                val sc = scope()
                try {
                    val session = createTestViewerSession(noHttp, sc)
                    val loginResult = login(sim)
                    session.connect(loginResult)
                    assertEquals(ConnectionState.CONNECTED, session.state.value)

                    // Set active plane and trigger region handoff to a distinct simulator via TeleportFinish
                    session.dispatchMessageForTest(constraintPacket(1f, 0f, 0f, -120f))
                    assertEquals(Vec4(1f, 0f, 0f, -120f), session.cameraConstraintPlane.value)

                    val region = session.region.value!!
                    val ipOctets = loginResult.simIp.split('.').map { it.toInt() }
                    val destPort = destSim.socket.localPort
                    val tpBody = WireWriter()
                        .uuid(UUID.fromString(loginResult.agentId))
                        .u32(0L)
                        .u8(ipOctets[0]).u8(ipOctets[1]).u8(ipOctets[2]).u8(ipOctets[3])
                        .u8((destPort ushr 8) and 0xFF).u8(destPort and 0xFF)
                        .u64((1002L * 256L shl 32) or (1003L * 256L))
                        .str2("")
                        .u8(region.access ?: 13)
                        .u32(0L)
                        .toByteArray()
                    session.dispatchMessageForTest(Received(Msg.TeleportFinish, tpBody))
                    val clearedOnHandoff = session.cameraConstraintPlane.awaitStateValue(
                        what = "cameraConstraintPlane cleared on region handoff",
                    ) { if (it == null) true else null }
                    assertTrue(clearedOnHandoff)
                    val arrivedAtDest = session.region.awaitStateValue(
                        what = "arrived at destination region",
                    ) { if (it?.name == "Destville") true else null }
                    assertTrue(arrivedAtDest)

                    // Re-apply plane and verify disconnect clears it
                    session.dispatchMessageForTest(constraintPacket(0f, -1f, 0f, 150f))
                    assertEquals(Vec4(0f, -1f, 0f, 150f), session.cameraConstraintPlane.value)
                    session.logout()
                    assertNull(session.cameraConstraintPlane.value)
                } finally {
                    sc.cancel()
                }
            }
        }
    }

    // ---- CameraRig half-space clamping ----------------------------------------------------------

    @Test
    fun cameraRigClampsAllCameraModesIncludingSitAndFollowCam() {
        val avatarPos = Vec3(100f, 100f, 20f)
        val eyeHeight = 1.62f
        // Plane x >= 100 (normal +X, d = -100)
        val planeX = Vec4(1f, 0f, 0f, -100f)

        // 1. ORBIT: default yaw = 0 places eye behind avatar at x < 100
        val orbitRig = CameraRig()
        orbitRig.yaw = 0f
        orbitRig.pitch = 0.2f
        orbitRig.distance = 6f
        val unconstrainedOrbit = orbitRig.resolveMono(avatarPos, eyeHeight)
        assertTrue(unconstrainedOrbit.eye.x < 96f)
        orbitRig.applyCameraConstraint(planeX)
        val clampedOrbit = orbitRig.resolveMono(avatarPos, eyeHeight)
        assertPoseFinite(clampedOrbit)
        assertEquals(100f, clampedOrbit.eye.x, 1e-4f)
        assertTrue(signedDistance(planeX, clampedOrbit.eye) >= -1e-4f)

        // 2. FOCUS: orbiting around a focus point where eye crosses x < 100
        val focusRig = CameraRig()
        focusRig.mode = CameraMode.FOCUS
        focusRig.focusTarget = CameraFocusTarget(fallbackPosition = Vec3(101f, 100f, 22f))
        focusRig.yaw = 0f
        focusRig.pitch = 0f
        focusRig.distance = 5f
        focusRig.applyCameraConstraint(planeX)
        val clampedFocus = focusRig.resolveMono(avatarPos, eyeHeight)
        assertPoseFinite(clampedFocus)
        assertEquals(100f, clampedFocus.eye.x, 1e-4f)
        assertTrue(signedDistance(planeX, clampedFocus.eye) >= -1e-4f)

        // 3. FREE_PAN: panned into forbidden half-space x < 100
        val freePanRig = CameraRig()
        freePanRig.mode = CameraMode.FREE_PAN
        freePanRig.freeOffset = Vec3(-10f, 0f, 0f)
        freePanRig.yaw = 0f
        freePanRig.pitch = 0f
        freePanRig.distance = 4f
        freePanRig.applyCameraConstraint(planeX)
        val clampedFreePan = freePanRig.resolveMono(avatarPos, eyeHeight)
        assertPoseFinite(clampedFreePan)
        assertEquals(100f, clampedFreePan.eye.x, 1e-4f)
        assertTrue(signedDistance(planeX, clampedFreePan.eye) >= -1e-4f)

        // 4. MOUSELOOK: avatar standing in forbidden half-space x = 95 -> clamped to x = 100
        val mouselookRig = CameraRig()
        mouselookRig.mode = CameraMode.MOUSELOOK
        mouselookRig.yaw = 0f
        mouselookRig.pitch = 0f
        mouselookRig.applyCameraConstraint(planeX)
        val clampedMouselook = mouselookRig.resolveMono(Vec3(95f, 100f, 20f), eyeHeight)
        assertPoseFinite(clampedMouselook)
        assertEquals(100f, clampedMouselook.eye.x, 1e-4f)
        assertTrue(signedDistance(planeX, clampedMouselook.eye) >= -1e-4f)

        // 5. Sit camera: sit eye offset puts eye at x = 94 -> clamped to x = 100
        val sitRig = CameraRig()
        sitRig.applySitCamera(eyeOffset = Vec3(-6f, 0f, 1f), atOffset = Vec3(2f, 0f, 1f), forceMouselook = false)
        sitRig.applyCameraConstraint(planeX)
        val clampedSit = sitRig.resolveMono(avatarPos, eyeHeight)
        assertPoseFinite(clampedSit)
        assertEquals(100f, clampedSit.eye.x, 1e-4f)
        assertTrue(signedDistance(planeX, clampedSit.eye) >= -1e-4f)

        // 6. FollowCam: scripted locked position at x = 90 -> clamped to x = 100
        val followRig = CameraRig()
        followRig.applyFollowCam(
            FollowCamParams(
                sourceObjectId = UUID.randomUUID(),
                active = true,
                explicitPosition = Vec3(90f, 100f, 25f),
                explicitPositionSeq = 1L,
                explicitFocus = Vec3(105f, 100f, 22f),
                explicitFocusSeq = 1L,
                positionLocked = true,
                focusLocked = true,
                positionLag = 0f,
                focusLag = 0f,
            ),
        )
        followRig.stepFollowCam(0.016f, avatarPos, eyeHeight, 0f)
        followRig.applyCameraConstraint(planeX)
        val clampedFollow = followRig.resolveMono(avatarPos, eyeHeight)
        assertPoseFinite(clampedFollow)
        assertEquals(100f, clampedFollow.eye.x, 1e-4f)
        assertTrue(signedDistance(planeX, clampedFollow.eye) >= -1e-4f)
    }

    @Test
    fun cameraRigNormalizesUnnormalizedPlaneVectorsAndClearsDegeneratePlanes() {
        val rig = CameraRig()
        // Plane 3x + 4y - 500 >= 0 has normalLength = 5 -> normalized (0.6, 0.8, 0, -100)
        val unnormalized = Vec4(3f, 4f, 0f, -500f)
        rig.applyCameraConstraint(unnormalized)
        val stored = rig.cameraConstraintPlane
        assertNotNull(stored)
        assertEquals(0.6f, stored!!.x, 1e-5f)
        assertEquals(0.8f, stored.y, 1e-5f)
        assertEquals(0f, stored.z, 1e-5f)
        assertEquals(-100f, stored.w, 1e-5f)

        rig.mode = CameraMode.MOUSELOOK
        // Eye at (0, 0, 21.62) has signed distance -100 -> projects to (60, 80, 21.62)
        val pose = rig.resolveMono(Vec3(0f, 0f, 20f), 1.62f)
        assertEquals(60f, pose.eye.x, 1e-4f)
        assertEquals(80f, pose.eye.y, 1e-4f)
        assertEquals(21.62f, pose.eye.z, 1e-4f)
        assertEquals(0f, signedDistance(unnormalized, pose.eye), 1e-4f)

        // Zero-normal and null clear the plane
        rig.applyCameraConstraint(Vec4.ZERO)
        assertNull(rig.cameraConstraintPlane)
        val unclamped = rig.resolveMono(Vec3(0f, 0f, 20f), 1.62f)
        assertEquals(0f, unclamped.eye.x, 1e-4f)
        assertEquals(0f, unclamped.eye.y, 1e-4f)
    }

    @Test
    fun cameraRigResolveStereoEyesClampsBothEyesOntoPermittedHalfSpace() {
        val rig = CameraRig()
        rig.mode = CameraMode.MOUSELOOK
        // Facing +Y so stereo right vector points along +X; mono eye at x = 100 sits right on plane x >= 100.
        rig.yaw = (Math.PI / 2.0).toFloat()
        rig.pitch = 0f
        rig.stereo = StereoConfig(ipdMeters = 0.08f)

        val plane = Vec4(1f, 0f, 0f, -100f)
        rig.applyCameraConstraint(plane)

        // Without clamping, leftEye would be at x = 99.96 (violating x >= 100).
        val (left, right) = rig.resolveStereoEyes(Vec3(100f, 100f, 20f), 1.62f)
        assertPoseFinite(left)
        assertPoseFinite(right)
        assertTrue(
            "Left eye must stay on permitted side of plane (x=${left.eye.x})",
            signedDistance(plane, left.eye) >= -1e-4f,
        )
        assertTrue(
            "Right eye must stay on permitted side of plane (x=${right.eye.x})",
            signedDistance(plane, right.eye) >= -1e-4f,
        )
        assertEquals(100f, left.eye.x, 1e-4f)
        assertEquals(100.04f, right.eye.x, 1e-4f)
    }

    @Test
    fun cameraRigCopyFromPreservesCameraConstraintPlane() {
        val source = CameraRig()
        source.applyCameraConstraint(Vec4(0f, 2f, 0f, -120f))

        val dest = CameraRig()
        assertNull(dest.cameraConstraintPlane)
        dest.copyFrom(source)
        assertEquals(Vec4(0f, 1f, 0f, -60f), dest.cameraConstraintPlane)
    }

    @Test
    fun cameraRigClampingEyeOntoFocusTargetPreservesUnitForwardAndFinitePose() {
        val rig = CameraRig()
        rig.mode = CameraMode.ORBIT
        rig.yaw = 0f // looking along +X
        rig.pitch = 0f
        rig.distance = 4f
        rig.rollDegrees = 15f

        val avatarPos = Vec3(100f, 100f, 20f)
        val eyeHeight = 1.62f
        // Unconstrained: eye = (96, 100, 21.62), center = (100, 100, 21.62), origFwd = (+1, 0, 0).
        // Plane x >= 100 projects eye directly onto center (100, 100, 21.62).
        rig.applyCameraConstraint(Vec4(1f, 0f, 0f, -100f))

        val pose = rig.resolveMono(avatarPos, eyeHeight)
        assertPoseFinite(pose)
        assertEquals(100f, pose.eye.x, 1e-4f)
        assertEquals(100f, pose.eye.y, 1e-4f)
        assertEquals(21.62f, pose.eye.z, 1e-4f)

        val fwd = pose.center - pose.eye
        assertEquals(1f, fwd.length(), 1e-4f)
        assertEquals(1f, fwd.x, 1e-4f)
        assertEquals(0f, fwd.y, 1e-4f)
        assertEquals(0f, fwd.z, 1e-4f)
    }
}
