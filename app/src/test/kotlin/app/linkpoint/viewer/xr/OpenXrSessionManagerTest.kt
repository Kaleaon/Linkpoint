package app.linkpoint.viewer.xr

import android.view.Surface
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI

class OpenXrSessionManagerTest {

    private fun degToRad(deg: Float): Float = (deg * PI / 180.0).toFloat()

    private fun createManager(displayRotation: Int): OpenXrSessionManager = OpenXrSessionManager(
        initialStatus = XrRuntimeStatus(
            openXrDetected = false,
            runtimeName = "Stereo + Hardware IMU",
            hasRotationSensor = true,
            trackingActive = false,
        ),
        hasRotationSensor = true,
        displayRotationProvider = { displayRotation },
    )

    @Test
    fun displayRotationRemappingHandlesAllFourSurfaceRotations() {
        // A +25° rotation around device +X (portrait pitch axis).
        val devXRot = Quat.fromAxisAngle(Vec3(1f, 0f, 0f), degToRad(25f))

        data class Case(val rotation: Int, val expectedYawDeg: Float, val expectedPitchDeg: Float)
        val cases = listOf(
            // ROTATION_0 (portrait): device +X == display +X -> +25° pitch.
            Case(Surface.ROTATION_0, expectedYawDeg = 0f, expectedPitchDeg = 25f),
            // ROTATION_90 (landscape CCW): device +X == display +Y -> +25° yaw.
            Case(Surface.ROTATION_90, expectedYawDeg = 25f, expectedPitchDeg = 0f),
            // ROTATION_180 (upside-down portrait): device +X == display -X -> -25° pitch.
            Case(Surface.ROTATION_180, expectedYawDeg = 0f, expectedPitchDeg = -25f),
            // ROTATION_270 (landscape CW): device +X == display -Y -> -25° yaw.
            Case(Surface.ROTATION_270, expectedYawDeg = -25f, expectedPitchDeg = 0f),
        )

        for (c in cases) {
            val manager = createManager(c.rotation)
            var lastPose: Quat? = null
            manager.onHeadPose = { lastPose = it }
            manager.startTracking()

            // First sample establishes baseline.
            manager.handleRawQuaternion(Quat.IDENTITY)
            assertEquals(0f, manager.status.value.headYawDeg, 1e-3f)
            assertEquals(0f, manager.status.value.headPitchDeg, 1e-3f)

            // Second sample applies device-local +25° around +X.
            manager.handleRawQuaternion(devXRot)
            val status = manager.status.value
            assertTrue("trackingActive should be true", status.trackingActive)
            assertEquals("rotation=${c.rotation} headYawDeg", c.expectedYawDeg, status.headYawDeg, 1e-2f)
            assertEquals("rotation=${c.rotation} headPitchDeg", c.expectedPitchDeg, status.headPitchDeg, 1e-2f)

            // Verify emitted camera-local quaternion matches HUD yaw/pitch.
            val pose = lastPose
            assertNotNull("onHeadPose must emit camera-local quaternion", pose)
            val (poseYaw, posePitch) = OpenXrSessionManager.extractHeadYawPitchDeg(pose!!)
            assertEquals("rotation=${c.rotation} poseYaw", c.expectedYawDeg, poseYaw, 1e-2f)
            assertEquals("rotation=${c.rotation} posePitch", c.expectedPitchDeg, posePitch, 1e-2f)
        }
    }

    @Test
    fun recenterZeroesCurrentPoseAndSetsNewBaseline() {
        val manager = createManager(Surface.ROTATION_90)
        var lastPose: Quat? = null
        manager.onHeadPose = { lastPose = it }
        manager.startTracking()

        // Establish baseline at identity, then rotate +30° around device +X (== +30° yaw in ROTATION_90).
        manager.handleRawQuaternion(Quat.IDENTITY)
        val turned = Quat.fromAxisAngle(Vec3(1f, 0f, 0f), degToRad(30f))
        manager.handleRawQuaternion(turned)
        assertEquals(30f, manager.status.value.headYawDeg, 1e-2f)

        // Recenter immediately zeroes emitted pose and HUD telemetry.
        manager.recenter()
        assertEquals(Quat.IDENTITY, lastPose)
        assertEquals(0f, manager.status.value.headYawDeg, 1e-4f)
        assertEquals(0f, manager.status.value.headPitchDeg, 1e-4f)

        // Feeding the same `turned` quaternion again remains zeroed.
        manager.handleRawQuaternion(turned)
        assertEquals(0f, manager.status.value.headYawDeg, 1e-2f)
        assertEquals(0f, manager.status.value.headPitchDeg, 1e-2f)

        // Rotating an additional +15° around device +X produces +15° yaw relative to the new baseline.
        val turnedFurther = (turned * Quat.fromAxisAngle(Vec3(1f, 0f, 0f), degToRad(15f))).normalized()
        manager.handleRawQuaternion(turnedFurther)
        assertEquals(15f, manager.status.value.headYawDeg, 1e-2f)
        assertEquals(0f, manager.status.value.headPitchDeg, 1e-2f)
    }

    @Test
    fun bothRenderersUseStereoFrustumCullerAndHeadTrackedForwardInStereoPreview() {
        val glesSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesWorldRenderer.kt")
        val filamentSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt")

        assertTrue(
            "GlesWorldRenderer must build frustumCuller with FrustumCuller.fromStereoEyes",
            glesSrc.contains("FrustumCuller.fromStereoEyes("),
        )
        assertTrue(
            "WorldRenderer must build frustumCuller with FrustumCuller.fromStereoEyes",
            filamentSrc.contains("FrustumCuller.fromStereoEyes("),
        )
        assertTrue(
            "GlesWorldRenderer must pass head-tracked stereo pose into BackgroundFramePrepWorker.cameraForwardFromPose",
            glesSrc.contains("lastStereoEyes?.first ?: lastCameraPose") &&
                glesSrc.contains("BackgroundFramePrepWorker.cameraForwardFromPose(cullingPose)"),
        )
        assertTrue(
            "WorldRenderer must pass head-tracked stereo pose into BackgroundFramePrepWorker.cameraForwardFromPose",
            filamentSrc.contains("lastStereoEyes?.first ?: lastCameraPose") &&
                filamentSrc.contains("BackgroundFramePrepWorker.cameraForwardFromPose(cullingPose)"),
        )
    }

    private fun readAppSource(relativePath: String): String {
        val candidates = listOf(File(relativePath), File("app", relativePath))
        return candidates.first { it.isFile }.readText()
    }
}
