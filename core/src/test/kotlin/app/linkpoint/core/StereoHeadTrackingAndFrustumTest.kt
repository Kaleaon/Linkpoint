package app.linkpoint.core

import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.FrustumCuller
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SpotProjector
import app.linkpoint.core.scene.StereoConfig
import app.linkpoint.core.scene.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

class StereoHeadTrackingAndFrustumTest {

    private fun degToRad(deg: Float): Float = (deg * PI / 180.0).toFloat()

    @Test
    fun resolveStereoEyes_localPitchIsIdenticalAtNorthEastSouthWestHeadings() {
        val avatarPos = Vec3(128f, 128f, 25f)
        val pitchRad = degToRad(30f)
        // Pitch up by +30° in camera-local frame (+X fwd, +Y left, +Z up) = +30° around -Y (right).
        val pitchUp = Quat.fromAxisAngle(Vec3(0f, -1f, 0f), pitchRad)
        val headings = listOf(
            0f, // East (+X)
            (PI / 2.0).toFloat(), // North (+Y)
            PI.toFloat(), // West (-X)
            (-PI / 2.0).toFloat(), // South (-Y)
        )

        for (heading in headings) {
            val rig = CameraRig().apply {
                mode = CameraMode.MOUSELOOK
                yaw = heading
                pitch = 0f
                stereo = StereoConfig(enabled = true, ipdMeters = 0.064f, headRotation = pitchUp)
            }
            val mono = rig.resolveMono(avatarPos)
            val baseFwd = (mono.center - mono.eye).normalized()
            val baseRight = baseFwd.cross(mono.up).normalized()
            val baseUp = baseRight.cross(baseFwd).normalized()

            val (leftEye, rightEye) = rig.resolveStereoEyes(avatarPos)
            val leftFwd = (leftEye.center - leftEye.eye).normalized()
            val rightFwd = (rightEye.center - rightEye.eye).normalized()

            assertEquals("heading=$heading left/right fwd match X", leftFwd.x, rightFwd.x, 1e-5f)
            assertEquals("heading=$heading left/right fwd match Y", leftFwd.y, rightFwd.y, 1e-5f)
            assertEquals("heading=$heading left/right fwd match Z", leftFwd.z, rightFwd.z, 1e-5f)

            // Projection onto camera-local basis must be identical regardless of compass heading.
            assertEquals("heading=$heading fwd·baseFwd", cos(pitchRad), leftFwd.dot(baseFwd), 1e-4f)
            assertEquals("heading=$heading fwd·baseUp", sin(pitchRad), leftFwd.dot(baseUp), 1e-4f)
            assertEquals("heading=$heading fwd·baseRight", 0f, leftFwd.dot(baseRight), 1e-4f)

            // Up vector pitches backward by the same angle.
            assertEquals("heading=$heading up·baseUp", cos(pitchRad), leftEye.up.dot(baseUp), 1e-4f)
            assertEquals("heading=$heading up·baseFwd", -sin(pitchRad), leftEye.up.dot(baseFwd), 1e-4f)
            assertEquals("heading=$heading up·baseRight", 0f, leftEye.up.dot(baseRight), 1e-4f)
        }
    }

    @Test
    fun resolveStereoEyes_headRollRotatesEyeUpAndTiltsEyeSeparation() {
        val avatarPos = Vec3(128f, 128f, 25f)
        val rollRad = degToRad(25f)
        // Clockwise head roll (+25° around camera-local +X forward): right ear tilts down.
        val rollQ = Quat.fromAxisAngle(Vec3(1f, 0f, 0f), rollRad)
        val rig = CameraRig().apply {
            mode = CameraMode.MOUSELOOK
            yaw = (PI / 2.0).toFloat() // Facing North (+Y)
            pitch = 0f
            stereo = StereoConfig(enabled = true, ipdMeters = 0.064f, headRotation = rollQ)
        }
        val mono = rig.resolveMono(avatarPos)
        val baseFwd = (mono.center - mono.eye).normalized()
        val baseRight = baseFwd.cross(mono.up).normalized()
        val baseUp = baseRight.cross(baseFwd).normalized()

        val (leftEye, rightEye) = rig.resolveStereoEyes(avatarPos)

        // Both eye up vectors rotate clockwise toward baseRight by rollRad.
        val expectedUp = (baseUp * cos(rollRad) + baseRight * sin(rollRad)).normalized()
        assertEquals(expectedUp.x, leftEye.up.x, 1e-4f)
        assertEquals(expectedUp.y, leftEye.up.y, 1e-4f)
        assertEquals(expectedUp.z, leftEye.up.z, 1e-4f)
        assertEquals(leftEye.up.x, rightEye.up.x, 1e-5f)
        assertEquals(leftEye.up.y, rightEye.up.y, 1e-5f)
        assertEquals(leftEye.up.z, rightEye.up.z, 1e-5f)

        // Vector from leftEye to rightEye has length ipdMeters and tilts by rollRad toward -baseUp.
        val eyeVec = rightEye.eye - leftEye.eye
        assertEquals(0.064f, eyeVec.length(), 1e-5f)
        val eyeDir = eyeVec.normalized()
        val expectedRight = (baseRight * cos(rollRad) - baseUp * sin(rollRad)).normalized()
        assertEquals(expectedRight.x, eyeDir.x, 1e-4f)
        assertEquals(expectedRight.y, eyeDir.y, 1e-4f)
        assertEquals(expectedRight.z, eyeDir.z, 1e-4f)
    }

    @Test
    fun resolveStereoEyes_pitchingThroughZenithAndNadirHasNoFlip() {
        val avatarPos = Vec3(128f, 128f, 25f)
        val rig = CameraRig().apply {
            mode = CameraMode.MOUSELOOK
            yaw = 0f // East (+X)
            pitch = 0f
        }

        // Sweep through zenith (+89°, +90°, +91°).
        val zenithAngles = listOf(89f, 90f, 91f)
        val zenithRights = mutableListOf<Vec3>()
        val zenithUps = mutableListOf<Vec3>()
        for (deg in zenithAngles) {
            rig.stereo = StereoConfig(
                enabled = true,
                ipdMeters = 0.064f,
                headRotation = Quat.fromAxisAngle(Vec3(0f, -1f, 0f), degToRad(deg)),
            )
            val (leftEye, rightEye) = rig.resolveStereoEyes(avatarPos)
            zenithRights += (rightEye.eye - leftEye.eye).normalized()
            zenithUps += leftEye.up.normalized()
        }
        for (i in 0 until zenithRights.lastIndex) {
            assertTrue(
                "Zenith right vector flipped between ${zenithAngles[i]}° and ${zenithAngles[i + 1]}°",
                zenithRights[i].dot(zenithRights[i + 1]) > 0.999f,
            )
            assertTrue(
                "Zenith up vector flipped between ${zenithAngles[i]}° and ${zenithAngles[i + 1]}°",
                zenithUps[i].dot(zenithUps[i + 1]) > 0.999f,
            )
        }

        // Sweep through nadir (-89°, -90°, -91°).
        val nadirAngles = listOf(-89f, -90f, -91f)
        val nadirRights = mutableListOf<Vec3>()
        val nadirUps = mutableListOf<Vec3>()
        for (deg in nadirAngles) {
            rig.stereo = StereoConfig(
                enabled = true,
                ipdMeters = 0.064f,
                headRotation = Quat.fromAxisAngle(Vec3(0f, -1f, 0f), degToRad(deg)),
            )
            val (leftEye, rightEye) = rig.resolveStereoEyes(avatarPos)
            nadirRights += (rightEye.eye - leftEye.eye).normalized()
            nadirUps += leftEye.up.normalized()
        }
        for (i in 0 until nadirRights.lastIndex) {
            assertTrue(
                "Nadir right vector flipped between ${nadirAngles[i]}° and ${nadirAngles[i + 1]}°",
                nadirRights[i].dot(nadirRights[i + 1]) > 0.999f,
            )
            assertTrue(
                "Nadir up vector flipped between ${nadirAngles[i]}° and ${nadirAngles[i + 1]}°",
                nadirUps[i].dot(nadirUps[i + 1]) > 0.999f,
            )
        }
    }

    @Test
    fun frustumCullerFromStereoEyes_enclosesHeadTrackedLeftAndRightEyesBeyondMonoFrustum() {
        val avatarPos = Vec3(128f, 128f, 25f)
        val rig = CameraRig().apply {
            mode = CameraMode.MOUSELOOK
            yaw = 0f // Mono faces East (+X)
            pitch = 0f
            fovDegrees = 60f
            // Head turned 90° left (toward North / +Y).
            stereo = StereoConfig(
                enabled = true,
                ipdMeters = 0.4f, // exaggerated IPD to also test left-only / right-only edge visibility
                headRotation = Quat.fromAxisAngle(Vec3(0f, 0f, 1f), degToRad(90f)),
            )
        }
        val monoPose = rig.resolveMono(avatarPos)
        val (leftEye, rightEye) = rig.resolveStereoEyes(avatarPos)
        val stereoAspect = 0.9f
        val near = 0.1f
        val far = 128f

        val monoCuller = FrustumCuller.fromCamera(monoPose, aspect = 1.8f, near = near, far = far)
        val leftCuller = FrustumCuller.fromCamera(leftEye, aspect = stereoAspect, near = near, far = far)
        val rightCuller = FrustumCuller.fromCamera(rightEye, aspect = stereoAspect, near = near, far = far)
        val stereoCuller = FrustumCuller.fromStereoEyes(leftEye, rightEye, stereoAspect = stereoAspect, near = near, far = far)

        // Object straight ahead of the head-tracked gaze (+Y North), outside the unrotated mono (+X East) frustum.
        val northTarget = monoPose.eye + Vec3(0f, 20f, 0f)
        assertFalse("Mono frustum should not see 90°-off-axis north target", monoCuller.intersectsSphere(northTarget, 0.5f))
        assertTrue("Stereo frustum must see head-tracked north target", stereoCuller.intersectsSphere(northTarget, 0.5f))

        // Object near the far-left edge visible only to leftEye, and another near far-right visible only to rightEye.
        // Facing North (+Y): left is -X, right is +X.
        // At depth d = 1.0m, halfH = tan(30°) * 0.9 ≈ 0.5196m.
        // leftEye is at x - 0.2 -> covers [-0.7196, +0.3196]; rightEye is at x + 0.2 -> covers [-0.3196, +0.7196].
        val leftOnlyPoint = monoPose.eye + Vec3(-0.6f, 1.0f, 0f)
        val rightOnlyPoint = monoPose.eye + Vec3(+0.6f, 1.0f, 0f)
        assertTrue("Left eye should see leftOnlyPoint", leftCuller.intersectsSphere(leftOnlyPoint, 0.01f))
        assertFalse("Right eye should not see leftOnlyPoint", rightCuller.intersectsSphere(leftOnlyPoint, 0.01f))
        assertTrue("Stereo enclosing frustum must include left-only point", stereoCuller.intersectsSphere(leftOnlyPoint, 0.01f))

        assertTrue("Right eye should see rightOnlyPoint", rightCuller.intersectsSphere(rightOnlyPoint, 0.01f))
        assertFalse("Left eye should not see rightOnlyPoint", leftCuller.intersectsSphere(rightOnlyPoint, 0.01f))
        assertTrue("Stereo enclosing frustum must include right-only point", stereoCuller.intersectsSphere(rightOnlyPoint, 0.01f))

        // Object directly behind the head-tracked gaze (-Y South) must still be culled.
        val behindHead = monoPose.eye + Vec3(0f, -15f, 0f)
        assertFalse("Stereo frustum should reject objects behind head-tracked gaze", stereoCuller.intersectsSphere(behindHead, 0.5f))
    }

    private fun testSpotProjector(
        origin: Vec3 = Vec3(0f, 0f, 2f),
        axis: Vec3 = Vec3(0f, 1f, 0f),
        right: Vec3 = Vec3(1f, 0f, 0f),
        up: Vec3 = Vec3(0f, 0f, 1f),
        fovDeg: Double = 60.0,
        aspect: Float = 1f,
        near: Float = 0.5f,
        far: Float = 20f,
        size: Float = 20f,
    ): SpotProjector = SpotProjector(
        localId = 77L,
        texture = UUID(1L, 2L),
        origin = origin,
        axis = axis,
        right = right,
        up = up,
        tanHalfFov = tan(Math.toRadians(fovDeg * 0.5)).toFloat(),
        aspect = aspect,
        near = near,
        far = far,
        range = far - near,
        focus = 0f,
        ambiance = 0f,
        projLod = 8f,
        colorR = 1f,
        colorG = 1f,
        colorB = 1f,
        falloff = 0.5f,
        size = size,
        center = origin + axis * near,
    )

    @Test
    fun frustumCullerFromSpotProjector_classifiesInsideOutsideNearFarAndConeExit() {
        val projector = testSpotProjector(
            origin = Vec3(0f, 0f, 2f),
            axis = Vec3(0f, 1f, 0f),
            right = Vec3(1f, 0f, 0f),
            up = Vec3(0f, 0f, 1f),
            fovDeg = 60.0, // tan(30°) ≈ 0.57735
            aspect = 1.5f,
            near = 1.0f,
            far = 20.0f,
            size = 20.0f,
        )
        val culler = FrustumCuller.fromSpotProjector(projector)

        // Points inside the cone (axis center and within horizontal/vertical half-extents).
        // At y = 10m: halfV ≈ 5.77m, halfH ≈ 8.66m.
        assertTrue("Center of cone must intersect", culler.intersectsSphere(0f, 10f, 2f, 0.25f))
        assertTrue("Point within horizontal aspect extent must intersect", culler.intersectsSphere(7.5f, 10f, 2f, 0.25f))
        assertTrue("Point within vertical extent must intersect", culler.intersectsSphere(0f, 10f, 7.0f, 0.25f))

        // Points outside laterally and vertically.
        assertFalse("Point well outside right plane must be culled", culler.intersectsSphere(12f, 10f, 2f, 0.5f))
        assertFalse("Point well outside left plane must be culled", culler.intersectsSphere(-12f, 10f, 2f, 0.5f))
        assertFalse("Point well above top plane must be culled", culler.intersectsSphere(0f, 10f, 11f, 0.5f))
        assertFalse("Point well below bottom plane must be culled", culler.intersectsSphere(0f, 10f, -7f, 0.5f))

        // Behind near plane (y < 1.0m, including behind apex at y < 0).
        assertFalse("Point between apex and near plane must be culled", culler.intersectsSphere(0f, 0.2f, 2f, 0.1f))
        assertFalse("Point behind projector apex must be culled", culler.intersectsSphere(0f, -5f, 2f, 0.5f))

        // Beyond far plane (y > 20.0m).
        assertFalse("Point beyond far plane must be culled", culler.intersectsSphere(0f, 22f, 2f, 0.5f))

        // Oversized far is clamped to near + size.
        val oversizedFarProjector = testSpotProjector(near = 1.0f, far = 100.0f, size = 10.0f)
        val clampedCuller = FrustumCuller.fromSpotProjector(oversizedFarProjector)
        assertTrue("Point within near + size must intersect", clampedCuller.intersectsSphere(0f, 10f, 2f, 0.25f))
        assertFalse("Point beyond near + size must be culled", clampedCuller.intersectsSphere(0f, 15f, 2f, 0.25f))

        // Exiting the cone: previous sphere intersects, new sphere is outside -> prev || new triggers shadow clear.
        val prevInCone = culler.intersectsSphere(5f, 10f, 2f, 0.5f)
        val nextOutsideCone = culler.intersectsSphere(15f, 10f, 2f, 0.5f)
        assertTrue("Previous position inside cone must intersect", prevInCone)
        assertFalse("Updated position outside cone must not intersect", nextOutsideCone)
        assertTrue("Cone exit must trigger redraw when checking prev || new", prevInCone || nextOutsideCone)

        // Motion wholly outside the cone must not trigger a redraw.
        val farPrev = culler.intersectsSphere(30f, 10f, 2f, 0.5f)
        val farNext = culler.intersectsSphere(31f, 10f, 2f, 0.5f)
        assertFalse("Out-of-cone motion must not intersect on prev or new", farPrev || farNext)
    }
}
