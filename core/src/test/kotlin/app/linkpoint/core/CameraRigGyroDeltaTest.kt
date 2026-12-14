package app.linkpoint.core

import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

class CameraRigGyroDeltaTest {

    @Test
    fun applyGyroDeltaUpdatesMonoPoseAndClampsPitchInMouselook() {
        val rig = CameraRig()
        rig.mode = CameraMode.MOUSELOOK
        rig.yaw = 0f
        rig.pitch = 0f

        rig.applyGyroDelta(deltaYaw = 0.5f, deltaPitch = 0.3f)
        assertEquals(0.5f, rig.yaw, 1e-5f)
        assertEquals(0.3f, rig.pitch, 1e-5f)

        val pose = rig.resolveMono(Vec3(128f, 128f, 25f))
        assertTrue("Positive mouselook pitch must look upward", pose.center.z > pose.eye.z)

        // Clamp upper and lower mouselook bounds (-1.42..1.42)
        rig.applyGyroDelta(deltaYaw = 0f, deltaPitch = 5.0f)
        assertEquals(1.42f, rig.pitch, 1e-5f)

        rig.applyGyroDelta(deltaYaw = 0f, deltaPitch = -5.0f)
        assertEquals(-1.42f, rig.pitch, 1e-5f)
    }

    @Test
    fun applyGyroDeltaClampsPitchInOrbitAndFocusModes() {
        for (mode in listOf(CameraMode.ORBIT, CameraMode.FOCUS)) {
            val rig = CameraRig()
            rig.mode = mode
            rig.pitch = 0.2f

            // Positive deltaPitch (tilting phone upward) lowers orbit pitch toward -0.45f so camera looks up
            rig.applyGyroDelta(deltaYaw = 0.25f, deltaPitch = 2.0f)
            assertEquals("Lower pitch bound in $mode", -0.45f, rig.pitch, 1e-5f)

            // Negative deltaPitch (tilting phone downward) raises orbit pitch toward +1.42f
            rig.applyGyroDelta(deltaYaw = -0.25f, deltaPitch = -3.0f)
            assertEquals("Upper pitch bound in $mode", 1.42f, rig.pitch, 1e-5f)
        }
    }

    @Test
    fun applyGyroDeltaWrapsYawAndIgnoresNonFiniteOrZeroDeltas() {
        val rig = CameraRig()
        rig.yaw = PI.toFloat() - 0.1f
        rig.pitch = 0.2f

        rig.applyGyroDelta(deltaYaw = 0.3f, deltaPitch = 0f)
        assertTrue("Wrapped yaw should stay within [-PI, PI]", rig.yaw in -PI.toFloat()..PI.toFloat())

        val yawBefore = rig.yaw
        val pitchBefore = rig.pitch
        rig.applyGyroDelta(Float.NaN, 0.2f)
        rig.applyGyroDelta(0.2f, Float.POSITIVE_INFINITY)
        rig.applyGyroDelta(0f, 0f)
        assertEquals(yawBefore, rig.yaw, 1e-6f)
        assertEquals(pitchBefore, rig.pitch, 1e-6f)
    }

    @Test
    fun applyGyroDeltaPreservesRlvaDistanceLimitsAndCombinesWithTouchDrag() {
        val rig = CameraRig()
        rig.mode = CameraMode.ORBIT
        rig.distance = 12f
        rig.applyDistanceLimits(minMeters = 2.0f, maxMeters = 5.0f)
        assertEquals(5.0f, rig.distance, 1e-5f)

        // Simulate out-of-range distance before gyro delta to verify applyGyroDelta enforces clampDistance()
        rig.distance = 9.0f
        rig.applyGyroDelta(deltaYaw = 0.4f, deltaPitch = 0.1f)
        assertEquals("RLVa maxDistanceLimit must remain enforced", 5.0f, rig.distance, 1e-5f)

        rig.distance = 0.5f
        rig.applyGyroDelta(deltaYaw = -0.1f, deltaPitch = 0.05f)
        assertEquals("RLVa minDistanceLimit must remain enforced", 2.0f, rig.distance, 1e-5f)

        // Touch drag continues cleanly from the gyro-updated yaw without snapping back
        val yawAfterGyro = rig.yaw
        rig.handleTouchDrag(deltaXPx = -100f, deltaYPx = 0f)
        assertTrue("Touch drag must add to current gyro yaw", rig.yaw > yawAfterGyro + 0.5f)
        val yawAfterTouch = rig.yaw
        rig.applyGyroDelta(deltaYaw = 0.1f, deltaPitch = 0f)
        assertEquals("Subsequent gyro delta continues from touch-updated yaw", yawAfterTouch + 0.1f, rig.yaw, 1e-4f)
    }

    @Test
    fun applyGyroDeltaIgnoredWhileGyroViewfinderActiveIncludingLockedFraming() {
        val rig = CameraRig()
        rig.mode = CameraMode.ORBIT
        rig.yaw = 0.25f
        rig.pitch = 0.2f
        rig.lockedYawOffset = 0.1f

        rig.beginGyroViewfinder()
        rig.applyGyroViewfinderDelta(deltaYawRad = 0.4f, deltaPitchRad = 0.15f, deltaRollDeg = 5f, applyRoll = true)
        val framedYaw = rig.yaw
        val framedPitch = rig.pitch
        val framedRoll = rig.rollDegrees
        val framedLockedOffset = rig.lockedYawOffset

        // Queued handheld gyro deltas must be ignored while gyroViewfinderActive is true (unlocked or locked framing)
        rig.applyGyroDelta(deltaYaw = 0.6f, deltaPitch = -0.3f)
        assertEquals(framedYaw, rig.yaw, 1e-6f)
        assertEquals(framedPitch, rig.pitch, 1e-6f)
        assertEquals(framedRoll, rig.rollDegrees, 1e-6f)
        assertEquals(framedLockedOffset, rig.lockedYawOffset, 1e-6f)

        // Ending the viewfinder resumes handheld gyro deltas cleanly
        rig.endGyroViewfinder()
        rig.applyGyroDelta(deltaYaw = 0.2f, deltaPitch = 0.1f)
        assertEquals(CameraRig.wrapAngle(framedYaw + 0.2f), rig.yaw, 1e-5f)
        assertEquals(framedPitch - 0.1f, rig.pitch, 1e-5f)
    }

    @Test
    fun applyGyroDeltaPreservesScriptedSitCameraAndTouchDragStillClearsIt() {
        val rig = CameraRig()
        val eyeOffset = Vec3(0f, -3.5f, 1.4f)
        val atOffset = Vec3(0f, 1.0f, 0.9f)
        val seatOrigin = Vec3(128f, 128f, 26f)
        val seatRot = Quat.IDENTITY
        rig.applySitCamera(eyeOffset = eyeOffset, atOffset = atOffset, forceMouselook = false)
        rig.updateSitFrame(seatOrigin, seatRot)
        val yawBefore = rig.yaw
        val pitchBefore = rig.pitch
        val lockedOffsetBefore = rig.lockedYawOffset

        // Handheld tremor / gyro deltas must not clear or alter a scripted sit camera
        rig.applyGyroDelta(deltaYaw = 0.35f, deltaPitch = 0.2f)
        assertEquals(eyeOffset, rig.sitEyeOffset)
        assertEquals(atOffset, rig.sitAtOffset)
        assertEquals(seatOrigin, rig.sitFrameOrigin)
        assertEquals(seatRot, rig.sitFrameRotation)
        assertEquals(yawBefore, rig.yaw, 1e-6f)
        assertEquals(pitchBefore, rig.pitch, 1e-6f)
        assertEquals(lockedOffsetBefore, rig.lockedYawOffset, 1e-6f)

        // Also holds if only one of sitEyeOffset or sitAtOffset is set
        rig.sitAtOffset = null
        rig.applyGyroDelta(deltaYaw = 0.25f, deltaPitch = -0.1f)
        assertEquals(eyeOffset, rig.sitEyeOffset)
        assertEquals(yawBefore, rig.yaw, 1e-6f)

        rig.sitEyeOffset = null
        rig.sitAtOffset = atOffset
        rig.applyGyroDelta(deltaYaw = -0.25f, deltaPitch = 0.1f)
        assertEquals(atOffset, rig.sitAtOffset)
        assertEquals(yawBefore, rig.yaw, 1e-6f)

        // Explicit touch drag / orbit must still clear the scripted sit camera
        rig.applySitCamera(eyeOffset = eyeOffset, atOffset = atOffset, forceMouselook = false)
        rig.handleTouchDrag(deltaXPx = -50f, deltaYPx = 0f)
        assertNull(rig.sitEyeOffset)
        assertNull(rig.sitAtOffset)
    }

    @Test
    fun applyGyroDeltaDecouplesAvatarHeadingInCoupledModesWithZeroEffectiveTurn() {
        for (mode in listOf(CameraMode.ORBIT, CameraMode.MOUSELOOK)) {
            val rig = CameraRig()
            rig.mode = mode
            val initialAvatarYaw = 0.4f
            rig.yaw = initialAvatarYaw
            rig.lockedYawOffset = 0f

            // Apply handheld gyro yaw deltas exceeding the 0.03f rad idle threshold, including wrap-around across PI
            rig.applyGyroDelta(deltaYaw = 0.25f, deltaPitch = 0.08f)
            rig.applyGyroDelta(deltaYaw = 2.9f, deltaPitch = -0.05f)

            val step = CameraRig.resolveMovementStep(
                mode = rig.mode,
                cameraYaw = rig.yaw,
                lockedYawOffset = rig.lockedYawOffset,
                currentAvatarYaw = initialAvatarYaw,
                lastDispatchedAvatarYaw = initialAvatarYaw,
                hasMovementInput = false,
                explicitTurn = 0,
                stateChanged = false,
                moveRefreshDue = true,
                autoPilotIdle = true,
                cameraTurnPulseActive = false,
            )
            assertEquals("Handheld gyro in $mode must emit effectiveTurn == 0", 0, step.effectiveTurn)
            assertFalse("Handheld gyro in $mode must not dispatch turn updates", step.shouldDispatch)
            assertEquals(
                "Target avatar yaw must remain invariant in $mode",
                initialAvatarYaw,
                step.avatarYaw,
                1e-4f,
            )
            assertEquals(
                "avatarHeadingForMovement must remain invariant in $mode",
                initialAvatarYaw,
                rig.avatarHeadingForMovement(initialAvatarYaw),
                1e-4f,
            )

            // Explicit touch orbit in coupled mode must still steer the avatar
            rig.orbit(deltaYaw = 0.25f, deltaPitch = 0f)
            val touchStep = CameraRig.resolveMovementStep(
                mode = rig.mode,
                cameraYaw = rig.yaw,
                lockedYawOffset = rig.lockedYawOffset,
                currentAvatarYaw = initialAvatarYaw,
                lastDispatchedAvatarYaw = initialAvatarYaw,
                hasMovementInput = false,
                explicitTurn = 0,
                stateChanged = false,
                moveRefreshDue = true,
                autoPilotIdle = true,
                cameraTurnPulseActive = false,
            )
            assertEquals("Explicit touch orbit in $mode must steer the avatar", 1, touchStep.effectiveTurn)
            assertTrue("Explicit touch orbit in $mode must dispatch turn updates", touchStep.shouldDispatch)
        }
    }
}
