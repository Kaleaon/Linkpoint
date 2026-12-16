package app.linkpoint.core

import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

        // Explicit touch drag / orbit suspends the scripted sit camera without wiping sit offsets
        rig.applySitCamera(eyeOffset = eyeOffset, atOffset = atOffset, forceMouselook = false)
        rig.handleTouchDrag(deltaXPx = -50f, deltaYPx = 0f)
        assertTrue(rig.scriptedCameraSuspended)
        assertEquals(eyeOffset, rig.sitEyeOffset)
        assertEquals(atOffset, rig.sitAtOffset)

        // While suspended, handheld gyro deltas and recenter apply normally
        val yawAfterTouch = rig.yaw
        rig.applyGyroDelta(deltaYaw = 0.2f, deltaPitch = 0f)
        assertEquals(CameraRig.wrapAngle(yawAfterTouch + 0.2f), rig.yaw, 1e-5f)
        rig.recenterGyro(avatarYaw = 0.5f)
        assertEquals(0.5f, rig.yaw, 1e-5f)

        // Reset restores the sit camera so handheld gyro is ignored again
        rig.resetToDefault(avatarYaw = 0f)
        assertFalse(rig.scriptedCameraSuspended)
        val yawAfterReset = rig.yaw
        rig.applyGyroDelta(deltaYaw = 0.35f, deltaPitch = 0.2f)
        assertEquals(yawAfterReset, rig.yaw, 1e-6f)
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

            // Passive touch orbit in coupled mode updates avatarYaw without synthesizing explicit turn flags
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
            assertEquals("Passive touch orbit in $mode must emit effectiveTurn == 0", 0, touchStep.effectiveTurn)
            assertTrue("Passive touch orbit in $mode must flag headingChangedFromCamera", touchStep.headingChangedFromCamera)
            assertTrue("Passive touch orbit in $mode must dispatch heading updates", touchStep.shouldDispatch)
            assertEquals(
                "Passive touch orbit in $mode must update avatarYaw",
                CameraRig.wrapAngle(initialAvatarYaw + 0.25f),
                touchStep.avatarYaw,
                1e-4f,
            )
        }
    }

    @Test
    fun recenterGyroResetsDriftAcrossAllModesPreservingModeDistanceFovAndZeroAvatarTurn() {
        val avatarYaw = 0.85f
        for (mode in listOf(CameraMode.ORBIT, CameraMode.MOUSELOOK, CameraMode.FOCUS, CameraMode.FREE_PAN)) {
            val rig = CameraRig()
            rig.mode = mode
            rig.distance = 11.5f
            rig.fovDegrees = 72f
            rig.yaw = avatarYaw
            rig.pitch = if (mode == CameraMode.MOUSELOOK) 0f else CameraRig.DEFAULT_PITCH
            rig.lockedYawOffset = 0f

            // Accumulate handheld gyro drift
            rig.applyGyroDelta(deltaYaw = 0.75f, deltaPitch = 0.45f)
            if (!mode.couplesAvatarHeading) {
                rig.lockedYawOffset = 0.3f
            }

            rig.recenterGyro(avatarYaw)

            assertEquals("Mode must be preserved for $mode", mode, rig.mode)
            assertEquals("Distance must be preserved for $mode", 11.5f, rig.distance, 1e-5f)
            assertEquals("FOV must be preserved for $mode", 72f, rig.fovDegrees, 1e-5f)
            assertEquals("Yaw must snap to wrapped avatarYaw for $mode", CameraRig.wrapAngle(avatarYaw), rig.yaw, 1e-5f)
            assertEquals("lockedYawOffset must reset to 0f for $mode", 0f, rig.lockedYawOffset, 1e-6f)
            val expectedPitch = if (mode == CameraMode.MOUSELOOK) 0f else CameraRig.DEFAULT_PITCH
            assertEquals("Pitch must reset to mode default for $mode", expectedPitch, rig.pitch, 1e-5f)

            if (mode.couplesAvatarHeading) {
                val step = CameraRig.resolveMovementStep(
                    mode = rig.mode,
                    cameraYaw = rig.yaw,
                    lockedYawOffset = rig.lockedYawOffset,
                    currentAvatarYaw = avatarYaw,
                    lastDispatchedAvatarYaw = avatarYaw,
                    hasMovementInput = false,
                    explicitTurn = 0,
                    stateChanged = false,
                    moveRefreshDue = true,
                    autoPilotIdle = true,
                    cameraTurnPulseActive = false,
                )
                assertEquals("recenterGyro in $mode must emit effectiveTurn == 0", 0, step.effectiveTurn)
                assertFalse("recenterGyro in $mode must not dispatch turn updates", step.shouldDispatch)
                assertEquals(
                    "avatarHeadingForMovement must match avatarYaw after recenterGyro in $mode",
                    avatarYaw,
                    rig.avatarHeadingForMovement(avatarYaw),
                    1e-4f,
                )
            }
        }
    }

    @Test
    fun recenterGyroEnforcesRlvaDistanceLimits() {
        val rig = CameraRig()
        rig.mode = CameraMode.ORBIT
        rig.applyDistanceLimits(minMeters = 2.0f, maxMeters = 5.0f)

        rig.distance = 9.0f
        rig.recenterGyro(avatarYaw = 1.2f)
        assertEquals("RLVa maxDistanceLimit must be enforced on recenterGyro", 5.0f, rig.distance, 1e-5f)
        assertEquals(1.2f, rig.yaw, 1e-5f)

        rig.distance = 0.5f
        rig.recenterGyro(avatarYaw = -0.7f)
        assertEquals("RLVa minDistanceLimit must be enforced on recenterGyro", 2.0f, rig.distance, 1e-5f)
        assertEquals(-0.7f, rig.yaw, 1e-5f)
    }

    @Test
    fun recenterGyroIgnoredWhileGyroViewfinderOrSitCameraActive() {
        // Phototools Gyro Viewfinder guard
        val viewfinderRig = CameraRig()
        viewfinderRig.mode = CameraMode.ORBIT
        viewfinderRig.yaw = 0.25f
        viewfinderRig.pitch = 0.2f
        viewfinderRig.lockedYawOffset = 0.1f
        viewfinderRig.beginGyroViewfinder()
        viewfinderRig.applyGyroViewfinderDelta(deltaYawRad = 0.4f, deltaPitchRad = 0.15f, deltaRollDeg = 5f, applyRoll = true)
        val framedYaw = viewfinderRig.yaw
        val framedPitch = viewfinderRig.pitch
        val framedRoll = viewfinderRig.rollDegrees
        val framedLockedOffset = viewfinderRig.lockedYawOffset

        viewfinderRig.recenterGyro(avatarYaw = -1.5f)
        assertEquals(framedYaw, viewfinderRig.yaw, 1e-6f)
        assertEquals(framedPitch, viewfinderRig.pitch, 1e-6f)
        assertEquals(framedRoll, viewfinderRig.rollDegrees, 1e-6f)
        assertEquals(framedLockedOffset, viewfinderRig.lockedYawOffset, 1e-6f)

        viewfinderRig.endGyroViewfinder()
        viewfinderRig.recenterGyro(avatarYaw = -1.5f)
        assertEquals(-1.5f, viewfinderRig.yaw, 1e-5f)
        assertEquals(CameraRig.DEFAULT_PITCH, viewfinderRig.pitch, 1e-5f)
        assertEquals(0f, viewfinderRig.lockedYawOffset, 1e-6f)

        // Scripted sit camera guard (both offsets, sitEyeOffset only, sitAtOffset only)
        val sitRig = CameraRig()
        val eyeOffset = Vec3(0f, -3.5f, 1.4f)
        val atOffset = Vec3(0f, 1.0f, 0.9f)
        sitRig.applySitCamera(eyeOffset = eyeOffset, atOffset = atOffset, forceMouselook = false)
        sitRig.yaw = 0.9f
        sitRig.pitch = 0.5f
        sitRig.lockedYawOffset = 0.2f

        sitRig.recenterGyro(avatarYaw = 0f)
        assertEquals(eyeOffset, sitRig.sitEyeOffset)
        assertEquals(atOffset, sitRig.sitAtOffset)
        assertEquals(0.9f, sitRig.yaw, 1e-6f)
        assertEquals(0.5f, sitRig.pitch, 1e-6f)
        assertEquals(0.2f, sitRig.lockedYawOffset, 1e-6f)

        sitRig.sitAtOffset = null
        sitRig.recenterGyro(avatarYaw = 0f)
        assertEquals(eyeOffset, sitRig.sitEyeOffset)
        assertEquals(0.9f, sitRig.yaw, 1e-6f)

        sitRig.sitEyeOffset = null
        sitRig.sitAtOffset = atOffset
        sitRig.recenterGyro(avatarYaw = 0f)
        assertEquals(atOffset, sitRig.sitAtOffset)
        assertEquals(0.9f, sitRig.yaw, 1e-6f)
    }

    @Test
    fun recenterGyroWrapsAnglesAndFallsBackToZeroForNonFiniteAvatarYaw() {
        val rig = CameraRig()
        rig.mode = CameraMode.ORBIT
        rig.yaw = 1.1f
        rig.pitch = 0.8f
        rig.lockedYawOffset = 0.4f

        rig.recenterGyro(avatarYaw = (PI * 1.5).toFloat())
        assertEquals(CameraRig.wrapAngle((PI * 1.5).toFloat()), rig.yaw, 1e-5f)
        assertEquals(0f, rig.lockedYawOffset, 1e-6f)
        assertEquals(CameraRig.DEFAULT_PITCH, rig.pitch, 1e-5f)

        for (nonFinite in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            rig.yaw = 0.75f
            rig.pitch = 0.9f
            rig.lockedYawOffset = 0.35f
            rig.recenterGyro(avatarYaw = nonFinite)
            assertEquals("Non-finite avatarYaw=$nonFinite must fall back to 0f", 0f, rig.yaw, 1e-6f)
            assertEquals(0f, rig.lockedYawOffset, 1e-6f)
            assertEquals(CameraRig.DEFAULT_PITCH, rig.pitch, 1e-5f)
        }
    }
}
