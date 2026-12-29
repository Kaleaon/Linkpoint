package app.linkpoint.viewer.xr

import android.view.Surface
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs

class HandheldGyroViewfinderControllerTest {

    private fun degToRad(deg: Float): Float = (deg * PI / 180.0).toFloat()

    @Test
    fun extractCameraDeltaMapsPureYawPitchAndDutchRoll() {
        // Pure +30° pan left around display +Y.
        val yawQ = Quat.fromAxisAngle(Vec3(0f, 1f, 0f), degToRad(30f))
        val yawDelta = HandheldGyroViewfinderController.extractCameraDelta(yawQ, sensitivity = 1f, includeDutchRoll = true)
        assertEquals(degToRad(30f), yawDelta.deltaYawRad, 1e-3f)
        assertEquals(0f, yawDelta.deltaPitchRad, 1e-3f)
        assertEquals(0f, yawDelta.deltaRollDeg, 1e-2f)

        // Pure +20° tilt upward around display +X.
        val pitchQ = Quat.fromAxisAngle(Vec3(1f, 0f, 0f), degToRad(20f))
        val pitchDelta = HandheldGyroViewfinderController.extractCameraDelta(pitchQ, sensitivity = 1f, includeDutchRoll = true)
        assertEquals(0f, pitchDelta.deltaYawRad, 1e-3f)
        assertEquals(degToRad(20f), pitchDelta.deltaPitchRad, 1e-3f)
        assertEquals(0f, pitchDelta.deltaRollDeg, 1e-2f)

        // Pure -15° rotation around display +Z (clockwise roll) -> +15° Dutch-angle roll.
        val rollQ = Quat.fromAxisAngle(Vec3(0f, 0f, 1f), degToRad(-15f))
        val rollEnabled = HandheldGyroViewfinderController.extractCameraDelta(rollQ, sensitivity = 1f, includeDutchRoll = true)
        assertEquals(0f, rollEnabled.deltaYawRad, 1e-3f)
        assertEquals(0f, rollEnabled.deltaPitchRad, 1e-3f)
        assertEquals(15f, rollEnabled.deltaRollDeg, 1e-2f)

        // When Dutch roll is disabled, roll delta stays zero.
        val rollDisabled = HandheldGyroViewfinderController.extractCameraDelta(rollQ, sensitivity = 1f, includeDutchRoll = false)
        assertEquals(0f, rollDisabled.deltaRollDeg, 1e-5f)
    }

    @Test
    fun displayRotationAxisRemappingHandlesAllFourSurfaceRotations() {
        // A +25° rotation around device +X (portrait pitch axis).
        val devXRot = Quat.fromAxisAngle(Vec3(1f, 0f, 0f), degToRad(25f))

        // ROTATION_0 (portrait): device +X == display +X -> +25° pitch.
        val r0 = HandheldGyroViewfinderController.extractCameraDelta(
            HandheldGyroViewfinderController.remapDeltaToDisplayFrame(devXRot, Surface.ROTATION_0),
        )
        assertEquals(0f, r0.deltaYawRad, 1e-3f)
        assertEquals(degToRad(25f), r0.deltaPitchRad, 1e-3f)

        // ROTATION_90 (landscape CCW): device +X == display +Y -> +25° yaw.
        val r90 = HandheldGyroViewfinderController.extractCameraDelta(
            HandheldGyroViewfinderController.remapDeltaToDisplayFrame(devXRot, Surface.ROTATION_90),
        )
        assertEquals(degToRad(25f), r90.deltaYawRad, 1e-3f)
        assertEquals(0f, r90.deltaPitchRad, 1e-3f)

        // ROTATION_180 (upside-down portrait): device +X == display -X -> -25° pitch.
        val r180 = HandheldGyroViewfinderController.extractCameraDelta(
            HandheldGyroViewfinderController.remapDeltaToDisplayFrame(devXRot, Surface.ROTATION_180),
        )
        assertEquals(0f, r180.deltaYawRad, 1e-3f)
        assertEquals(degToRad(-25f), r180.deltaPitchRad, 1e-3f)

        // ROTATION_270 (landscape CW): device +X == display -Y -> -25° yaw.
        val r270 = HandheldGyroViewfinderController.extractCameraDelta(
            HandheldGyroViewfinderController.remapDeltaToDisplayFrame(devXRot, Surface.ROTATION_270),
        )
        assertEquals(degToRad(-25f), r270.deltaYawRad, 1e-3f)
        assertEquals(0f, r270.deltaPitchRad, 1e-3f)
    }

    @Test
    fun slerpLowPassFilterAttenuatesTremorAndConvergesSmoothly() {
        val controller = HandheldGyroViewfinderController(
            hasSensor = true,
            displayRotationProvider = { Surface.ROTATION_0 },
            smoothingAlpha = 0.25f,
        )
        controller.setEnabled(true)
        controller.syncTracking(true)

        // Baseline identity sample.
        val baseline = controller.processRawQuaternion(Quat.IDENTITY)
        assertNotNull(baseline)
        assertEquals(0f, baseline!!.deltaYawRad, 1e-5f)

        // Sudden 40° tremor spike should be heavily attenuated on the first frame (~25% of target).
        val targetAngle = degToRad(40f)
        val spike = Quat.fromAxisAngle(Vec3(0f, 1f, 0f), targetAngle)
        val firstStep = controller.processRawQuaternion(spike)!!
        assertTrue(
            "SLERP filter must attenuate first-frame jump: got ${firstStep.deltaYawRad}, target $targetAngle",
            firstStep.deltaYawRad > 0f && firstStep.deltaYawRad < targetAngle * 0.4f,
        )

        // Sustained hold converges smoothly toward the target angle.
        var latest = firstStep
        repeat(24) {
            latest = controller.processRawQuaternion(spike)!!
        }
        assertEquals(targetAngle, latest.deltaYawRad, degToRad(0.5f))
    }

    @Test
    fun recenterZeroesCurrentPoseAndResetsFilterState() {
        val rig = CameraRig().apply {
            selectMode(CameraMode.ORBIT)
            yaw = 1.0f
            pitch = 0.2f
            beginGyroViewfinder()
        }
        val controller = HandheldGyroViewfinderController(
            hasSensor = true,
            displayRotationProvider = { Surface.ROTATION_0 },
            smoothingAlpha = 1.0f,
        )
        controller.onCameraDelta = { delta, applyRoll ->
            rig.applyGyroViewfinderDelta(delta.deltaYawRad, delta.deltaPitchRad, delta.deltaRollDeg, applyRoll)
        }
        controller.setEnabled(true)
        controller.syncTracking(true)

        // Establish baseline and pan 30° left.
        controller.processRawQuaternion(Quat.IDENTITY)
        val panned = Quat.fromAxisAngle(Vec3(0f, 1f, 0f), degToRad(30f))
        controller.processRawQuaternion(panned)
        assertEquals(1.0f + degToRad(30f), rig.yaw, 1e-3f)

        // Recenter zeroes delta immediately and makes `panned` the new zero orientation.
        controller.recenter()
        assertEquals(0f, controller.state.value.deltaYawDeg, 1e-4f)
        assertEquals(0f, controller.state.value.deltaPitchDeg, 1e-4f)
        assertEquals(Quat.IDENTITY, controller.smoothedDelta)
        assertEquals(1.0f, rig.yaw, 1e-3f)

        // Feeding the same `panned` quaternion again produces zero delta.
        val afterRecenter = controller.processRawQuaternion(panned)!!
        assertEquals(0f, afterRecenter.deltaYawRad, 1e-4f)
        assertEquals(0f, afterRecenter.deltaPitchRad, 1e-4f)
    }

    @Test
    fun sensitivityClampsAndScalesOutput() {
        val controller = HandheldGyroViewfinderController(
            hasSensor = true,
            displayRotationProvider = { Surface.ROTATION_0 },
            smoothingAlpha = 1.0f,
        )
        controller.setEnabled(true)
        controller.syncTracking(true)

        controller.setSensitivity(0.1f)
        assertEquals(HandheldGyroViewfinderController.MIN_SENSITIVITY, controller.state.value.sensitivity, 1e-5f)

        controller.setSensitivity(5.0f)
        assertEquals(HandheldGyroViewfinderController.MAX_SENSITIVITY, controller.state.value.sensitivity, 1e-5f)

        controller.setSensitivity(1.5f)
        controller.processRawQuaternion(Quat.IDENTITY)
        val delta = controller.processRawQuaternion(Quat.fromAxisAngle(Vec3(0f, 1f, 0f), degToRad(10f)))!!
        assertEquals(degToRad(15f), delta.deltaYawRad, 1e-3f)
    }

    @Test
    fun lockFramingFreezesCameraAndLifecyclePausesSensorRegistration() {
        var registerCount = 0
        var unregisterCount = 0
        val controller = HandheldGyroViewfinderController(
            hasSensor = true,
            displayRotationProvider = { Surface.ROTATION_0 },
            onStartSensor = {
                registerCount++
                true
            },
            onStopSensor = { unregisterCount++ },
            smoothingAlpha = 1.0f,
        )

        // Drawer closed / paused -> never registers.
        controller.setEnabled(true)
        controller.syncTracking(canTrack = false)
        assertEquals(0, registerCount)
        assertFalse(controller.isSensorRegistered)

        // Drawer open + resumed -> registers.
        controller.syncTracking(canTrack = true)
        assertEquals(1, registerCount)
        assertTrue(controller.isSensorRegistered)

        // Lock Framing -> unregisters sensor and ignores incoming quaternions.
        controller.setLocked(true)
        assertEquals(1, unregisterCount)
        assertFalse(controller.isSensorRegistered)
        assertNull(controller.processRawQuaternion(Quat.fromAxisAngle(Vec3(0f, 1f, 0f), degToRad(20f))))

        // Unlock -> resumes tracking when drawer is open.
        controller.setLocked(false)
        controller.syncTracking(canTrack = true)
        assertEquals(2, registerCount)
        assertTrue(controller.isSensorRegistered)

        // Drawer closes / activity pauses -> unregisters sensor to save battery.
        controller.syncTracking(canTrack = false)
        assertEquals(2, unregisterCount)
        assertFalse(controller.isSensorRegistered)
    }

    @Test
    fun unavailableSensorDisablesGyroGracefully() {
        val controller = HandheldGyroViewfinderController(hasSensor = false)
        assertFalse(controller.hasSensor)
        assertFalse(controller.state.value.hasSensor)

        controller.setEnabled(true)
        controller.syncTracking(canTrack = true)
        assertFalse(controller.state.value.enabled)
        assertFalse(controller.state.value.trackingActive)
        assertFalse(controller.isSensorRegistered)
        assertNull(controller.processRawQuaternion(Quat.IDENTITY))
        assertTrue(abs(controller.state.value.deltaYawDeg) < 1e-6f)
    }
}
