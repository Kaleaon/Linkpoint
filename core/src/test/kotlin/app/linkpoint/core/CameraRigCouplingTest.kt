package app.linkpoint.core

import app.linkpoint.core.scene.AvatarMotionPose
import app.linkpoint.core.scene.AvatarRig
import app.linkpoint.core.scene.CameraBookmark
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.CameraSnapAngle
import app.linkpoint.core.scene.CameraSnapPreset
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

class CameraRigCouplingTest {

    @Test
    fun movementModeIsLockedBehindAvatarHeadAndTurnsAvatarOnCameraDrag() {
        val rig = CameraRig()
        val avatarPos = Vec3(128f, 128f, 25f)
        val initialAvatarYaw = 0f

        rig.enterMovementFollow(initialAvatarYaw)
        assertEquals(CameraMode.ORBIT, rig.mode)
        assertTrue(rig.mode.couplesAvatarHeading)
        assertEquals(0f, rig.lockedYawOffset, 1e-5f)

        // Directly behind the avatar's head along -X when yaw == 0 (facing +X).
        val poseBehind = rig.resolveMono(avatarPos)
        assertTrue(poseBehind.eye.x < avatarPos.x)
        assertEquals(avatarPos.y, poseBehind.eye.y, 1e-4f)
        assertEquals(avatarPos.x, poseBehind.center.x, 1e-4f)
        assertEquals(avatarPos.y, poseBehind.center.y, 1e-4f)

        // Dragging camera horizontally turns camera yaw and produces a coupled avatar turn step.
        rig.handleTouchDrag(deltaXPx = -60f, deltaYPx = 0f)
        assertTrue(rig.yaw > 0.2f)

        val turnStep = CameraRig.resolveMovementStep(
            mode = rig.mode,
            cameraYaw = rig.yaw,
            lockedYawOffset = rig.lockedYawOffset,
            currentAvatarYaw = initialAvatarYaw,
            lastDispatchedAvatarYaw = initialAvatarYaw,
            hasMovementInput = false,
            explicitTurn = 0,
            stateChanged = false,
            moveRefreshDue = false,
            autoPilotIdle = true,
            cameraTurnPulseActive = false,
        )
        assertTrue(turnStep.shouldDispatch)
        assertEquals(rig.yaw, turnStep.avatarYaw, 1e-4f)
        assertEquals(1, turnStep.effectiveTurn)

        // Once the drag ends, one clean turn=0 settle tick is dispatched so the simulator locks onto the new yaw.
        val settleStep = CameraRig.resolveMovementStep(
            mode = rig.mode,
            cameraYaw = rig.yaw,
            lockedYawOffset = rig.lockedYawOffset,
            currentAvatarYaw = turnStep.avatarYaw,
            lastDispatchedAvatarYaw = turnStep.avatarYaw,
            hasMovementInput = false,
            explicitTurn = 0,
            stateChanged = false,
            moveRefreshDue = false,
            autoPilotIdle = true,
            cameraTurnPulseActive = true,
        )
        assertTrue(settleStep.shouldDispatch)
        assertEquals(0, settleStep.effectiveTurn)
        assertEquals(rig.yaw, settleStep.avatarYaw, 1e-4f)

        // After settling, idle ticks do not spam updates.
        val idleStep = CameraRig.resolveMovementStep(
            mode = rig.mode,
            cameraYaw = rig.yaw,
            lockedYawOffset = rig.lockedYawOffset,
            currentAvatarYaw = turnStep.avatarYaw,
            lastDispatchedAvatarYaw = turnStep.avatarYaw,
            hasMovementInput = false,
            explicitTurn = 0,
            stateChanged = false,
            moveRefreshDue = false,
            autoPilotIdle = true,
            cameraTurnPulseActive = false,
        )
        assertFalse(idleStep.shouldDispatch)
        assertEquals(0, idleStep.effectiveTurn)
    }

    @Test
    fun cameraOnlyPanAndOrbitNeverMoveOrTurnAvatar() {
        val rig = CameraRig()
        val avatarYaw = 0.75f
        rig.enterMovementFollow(avatarYaw)

        // Switch to Camera Pan mode and drag aggressively.
        rig.enterCameraOnlyPan()
        assertEquals(CameraMode.FREE_PAN, rig.mode)
        assertFalse(rig.mode.couplesAvatarHeading)
        val yawBeforePan = rig.yaw
        rig.handleTouchDrag(deltaXPx = 120f, deltaYPx = -80f)
        assertEquals(yawBeforePan, rig.yaw, 1e-5f)
        assertTrue(abs(rig.freeOffset.x) > 1e-3f || abs(rig.freeOffset.y) > 1e-3f)
        assertTrue(abs(rig.freeOffset.z) > 1e-3f)

        val panStep = CameraRig.resolveMovementStep(
            mode = rig.mode,
            cameraYaw = rig.yaw,
            lockedYawOffset = rig.lockedYawOffset,
            currentAvatarYaw = avatarYaw,
            lastDispatchedAvatarYaw = avatarYaw,
            hasMovementInput = false,
            explicitTurn = 0,
            stateChanged = false,
            moveRefreshDue = false,
            autoPilotIdle = true,
            cameraTurnPulseActive = false,
        )
        assertFalse(panStep.shouldDispatch)
        assertEquals(0, panStep.effectiveTurn)
        assertEquals(avatarYaw, panStep.avatarYaw, 1e-5f)

        // Switch to Free Orbit mode and orbit camera 90° around the avatar.
        rig.enterCameraOnlyOrbit()
        assertEquals(CameraMode.FOCUS, rig.mode)
        assertFalse(rig.mode.couplesAvatarHeading)
        rig.handleTouchDrag(deltaXPx = -200f, deltaYPx = 40f)
        assertTrue(abs(CameraRig.wrapAngle(rig.yaw - avatarYaw)) > 0.5f)

        val orbitStep = CameraRig.resolveMovementStep(
            mode = rig.mode,
            cameraYaw = rig.yaw,
            lockedYawOffset = rig.lockedYawOffset,
            currentAvatarYaw = avatarYaw,
            lastDispatchedAvatarYaw = avatarYaw,
            hasMovementInput = false,
            explicitTurn = 0,
            stateChanged = false,
            moveRefreshDue = false,
            autoPilotIdle = true,
            cameraTurnPulseActive = false,
        )
        assertFalse(orbitStep.shouldDispatch)
        assertEquals(0, orbitStep.effectiveTurn)
        assertEquals(avatarYaw, orbitStep.avatarYaw, 1e-5f)
        assertEquals(avatarYaw, rig.avatarHeadingForMovement(avatarYaw), 1e-5f)
    }

    @Test
    fun snapPresetsAreDeterministicRelativeToAvatarYawAndRespectDecoupling() {
        val rig = CameraRig()
        val avatarYaw = 1.0f

        // FRONT snaps to face the avatar without turning the avatar, and repeating FRONT does NOT drift.
        rig.snapToPreset(CameraSnapPreset.FRONT, avatarYaw)
        val frontYaw1 = rig.yaw
        assertEquals(CameraMode.FOCUS, rig.mode)
        assertEquals(CameraRig.wrapAngle(avatarYaw + PI.toFloat()), frontYaw1, 1e-4f)
        rig.snapToPreset(CameraSnapPreset.FRONT, avatarYaw)
        assertEquals(frontYaw1, rig.yaw, 1e-5f)
        assertEquals(avatarYaw, rig.avatarHeadingForMovement(avatarYaw), 1e-5f)

        // LEFT & RIGHT snap to 90° side views in decoupled camera-only mode.
        rig.snapToPreset(CameraSnapPreset.LEFT, avatarYaw)
        assertEquals(CameraMode.FOCUS, rig.mode)
        assertEquals(CameraRig.wrapAngle(avatarYaw + (PI / 2.0).toFloat()), rig.yaw, 1e-4f)

        rig.snapToPreset(CameraSnapPreset.RIGHT, avatarYaw)
        assertEquals(CameraMode.FOCUS, rig.mode)
        assertEquals(CameraRig.wrapAngle(avatarYaw - (PI / 2.0).toFloat()), rig.yaw, 1e-4f)

        // SHOULDER stays coupled to avatar heading while preserving its subtle yaw offset.
        rig.snapToPreset(CameraSnapPreset.SHOULDER, avatarYaw)
        assertEquals(CameraMode.ORBIT, rig.mode)
        assertEquals(avatarYaw, rig.avatarHeadingForMovement(avatarYaw), 1e-4f)

        // BEHIND & Reset restore default locked-behind-head movement camera.
        rig.snapToPreset(CameraSnapPreset.OVERHEAD, avatarYaw)
        assertEquals(CameraMode.ORBIT, rig.mode)
        assertEquals(12.0f, rig.distance, 1e-4f)

        rig.resetToDefault(avatarYaw)
        assertEquals(CameraMode.ORBIT, rig.mode)
        assertEquals(avatarYaw, rig.yaw, 1e-4f)
        assertEquals(0f, rig.lockedYawOffset, 1e-5f)
        assertEquals(CameraRig.DEFAULT_PITCH, rig.pitch, 1e-4f)
        assertEquals(CameraRig.DEFAULT_DISTANCE, rig.distance, 1e-4f)
        assertEquals(Vec3.ZERO, rig.freeOffset)
    }

    @Test
    fun customCameraSnapAngleRoundTripsAndRejectsMalformedData() {
        val rig = CameraRig()
        val avatarYaw = -0.6f
        rig.enterCameraOnlyOrbit()
        rig.yaw = CameraRig.wrapAngle(avatarYaw + 1.25f)
        rig.pitch = 0.55f
        rig.distance = 9.25f

        val captured = rig.captureCustomAngle(avatarYaw)
        val encoded = captured.serialize()
        val parsed = CameraSnapAngle.parse(encoded)
        assertNotNull(parsed)
        assertEquals(captured.yawOffsetRad, parsed!!.yawOffsetRad, 1e-4f)
        assertEquals(captured.pitchRad, parsed.pitchRad, 1e-4f)
        assertEquals(captured.distanceMeters, parsed.distanceMeters, 1e-4f)
        assertEquals(captured.decouplesAvatar, parsed.decouplesAvatar)

        // Applying the saved custom angle at a new avatar yaw preserves the exact relative offset.
        val newAvatarYaw = 2.0f
        rig.resetToDefault(newAvatarYaw)
        rig.snapToCustomAngle(parsed, newAvatarYaw)
        assertEquals(CameraMode.FOCUS, rig.mode)
        assertEquals(CameraRig.wrapAngle(newAvatarYaw + 1.25f), rig.yaw, 1e-4f)
        assertEquals(0.55f, rig.pitch, 1e-4f)
        assertEquals(9.25f, rig.distance, 1e-4f)

        // Malformed or out-of-range serialized values are safely rejected or clamped.
        assertNull(CameraSnapAngle.parse(""))
        assertNull(CameraSnapAngle.parse("bad|data"))
        assertNull(CameraSnapAngle.parse("NaN|0.2|5.0|1"))
        assertNull(CameraSnapAngle.parse("0.2|0.2|5.0|maybe"))
        val clamped = CameraSnapAngle.parse("0.0|9.0|500.0|0")
        assertNotNull(clamped)
        assertEquals(1.42f, clamped!!.pitchRad, 1e-4f)
        assertEquals(CameraRig.MAX_DISTANCE, clamped.distanceMeters, 1e-4f)
        assertFalse(clamped.decouplesAvatar)
    }

    @Test
    fun copyFromPreservesPoseModeOffsetsAndStereoAcrossEngineSwap() {
        val source = CameraRig().apply {
            mode = CameraMode.FREE_PAN
            yaw = 1.35f
            pitch = 0.42f
            distance = 11.5f
            fovDegrees = 52f
            focusTarget = app.linkpoint.core.scene.Vec3(120f, 130f, 28f)
            freeOffset = app.linkpoint.core.scene.Vec3(1.5f, -2.0f, 0.75f)
            lockedYawOffset = 0.25f
            stereo = app.linkpoint.core.scene.StereoConfig(enabled = true, ipdMeters = 0.068f)
        }

        val target = CameraRig()
        target.copyFrom(source)

        assertEquals(source.mode, target.mode)
        assertEquals(source.yaw, target.yaw, 1e-5f)
        assertEquals(source.pitch, target.pitch, 1e-5f)
        assertEquals(source.distance, target.distance, 1e-5f)
        assertEquals(source.fovDegrees, target.fovDegrees, 1e-5f)
        assertEquals(source.focusTarget, target.focusTarget)
        assertEquals(source.freeOffset, target.freeOffset)
        assertEquals(source.lockedYawOffset, target.lockedYawOffset, 1e-5f)
        assertEquals(source.stereo, target.stereo)
        assertEquals(source.yaw, target.yawFlow.value, 1e-5f)
    }

    @Test
    fun yawFlowEmitsOnStationaryOrbitAndCameraMutations() {
        val rig = CameraRig()
        assertEquals(0f, rig.yawFlow.value, 1e-5f)

        // Direct assignment updates yawFlow immediately.
        rig.yaw = 0.5f
        assertEquals(0.5f, rig.yawFlow.value, 1e-5f)

        // Stationary camera orbit via touch drag updates yawFlow and changes minimap tap projection.
        val tapBefore = app.linkpoint.core.scene.MiniMapNavigation.normalizedTapToRegionCoord(
            u = 0.5f,
            v = 0.25f,
            centerX = 128f,
            centerY = 128f,
            zoom = app.linkpoint.core.scene.MiniMapZoom.STANDARD_128M,
            rotateWithCamera = true,
            cameraYawRad = rig.yawFlow.value,
        )
        rig.handleTouchDrag(deltaXPx = -120f, deltaYPx = 0f)
        assertEquals(rig.yaw, rig.yawFlow.value, 1e-5f)
        assertTrue("Stationary orbit drag must update yawFlow", abs(rig.yawFlow.value - 0.5f) > 0.2f)

        val tapAfter = app.linkpoint.core.scene.MiniMapNavigation.normalizedTapToRegionCoord(
            u = 0.5f,
            v = 0.25f,
            centerX = 128f,
            centerY = 128f,
            zoom = app.linkpoint.core.scene.MiniMapZoom.STANDARD_128M,
            rotateWithCamera = true,
            cameraYawRad = rig.yawFlow.value,
        )
        assertTrue(
            "Minimap tap world coordinates must rotate with yawFlow",
            abs(tapAfter.first - tapBefore.first) > 1f || abs(tapAfter.second - tapBefore.second) > 1f,
        )

        // Snap preset and reset also keep yawFlow synchronized.
        rig.snapToPreset(CameraSnapPreset.LEFT, avatarYaw = 0f)
        assertEquals(rig.yaw, rig.yawFlow.value, 1e-5f)

        rig.resetToDefault(avatarYaw = 1.1f)
        assertEquals(1.1f, rig.yawFlow.value, 1e-5f)
    }

    @Test
    fun mouselookZoomOutAccumulatesAt60HzAndRespectsRlvaLock() {
        val rig = CameraRig()
        rig.toggleMouselook(avatarYaw = 0.5f)
        assertEquals(CameraMode.MOUSELOOK, rig.mode)

        // Single 60 Hz zoom-out tick (12 m/s * 0.016 s = 0.192 m) is below 0.2 m threshold.
        rig.zoom(0.192f)
        assertEquals(CameraMode.MOUSELOOK, rig.mode)

        // Second 60 Hz zoom-out tick pushes accumulated zoom past 0.2 m and exits to ORBIT.
        rig.zoom(0.192f)
        assertEquals(CameraMode.ORBIT, rig.mode)
        assertEquals(2.5f, rig.distance, 1e-4f)
        assertEquals(0f, rig.lockedYawOffset, 1e-5f)

        // Zoom-in resets the accumulator so a subsequent single small zoom-out does not exit immediately.
        rig.toggleMouselook()
        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        rig.zoom(0.15f)
        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        rig.zoom(-0.05f)
        rig.zoom(0.15f)
        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        rig.zoom(0.10f)
        assertEquals(CameraMode.ORBIT, rig.mode)

        // copyFrom and applyBookmark reset any partial zoom-out accumulator.
        rig.toggleMouselook()
        rig.zoom(0.18f)
        val clone = CameraRig()
        clone.copyFrom(rig)
        clone.zoom(0.10f)
        assertEquals(CameraMode.MOUSELOOK, clone.mode)

        clone.applyBookmark(
            CameraBookmark(
                id = "ml",
                name = "ML",
                yaw = 0f,
                pitch = 0f,
                distance = 2.0f,
                mode = CameraMode.MOUSELOOK,
            ),
        )
        clone.zoom(0.15f)
        assertEquals(CameraMode.MOUSELOOK, clone.mode)

        // RLVa @camdistmax = 0.0f keeps Mouselook locked regardless of repeated zoom-out ticks.
        val locked = CameraRig()
        locked.toggleMouselook()
        locked.applyDistanceLimits(minMeters = null, maxMeters = 0.0f)
        repeat(10) { locked.zoom(0.192f) }
        assertEquals(CameraMode.MOUSELOOK, locked.mode)
    }

    @Test
    fun mouselookVerticalLookAndTouchDragAimUpwardAndConvertPitchCleanly() {
        val rig = CameraRig()
        val avatarPos = Vec3(128f, 128f, 25f)
        rig.yaw = 0f
        rig.pitch = 0.32f

        // Entering Mouselook negates orbit pitch so the camera keeps looking slightly downward.
        rig.toggleMouselook()
        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        assertEquals(-0.32f, rig.pitch, 1e-4f)

        // Positive deltaPitch (right stick up / ORBIT_UP) aims lookDir.z upward.
        rig.pitch = 0f
        rig.orbit(deltaYaw = 0f, deltaPitch = 0.4f)
        val lookUpPose = rig.resolveMono(avatarPos, avatarEyeHeight = 0.835f)
        val lookUpDir = lookUpPose.center - lookUpPose.eye
        assertTrue("Positive pitch in Mouselook must aim upward, got z=${lookUpDir.z}", lookUpDir.z > 0.35f)

        // Upward touch drag (deltaYPx < 0 on Android) aims Mouselook upward.
        rig.pitch = 0f
        rig.handleTouchDrag(deltaXPx = 0f, deltaYPx = -60f)
        val touchUpPose = rig.resolveMono(avatarPos, avatarEyeHeight = 0.835f)
        val touchUpDir = touchUpPose.center - touchUpPose.eye
        assertTrue("Upward touch drag in Mouselook must aim upward, got z=${touchUpDir.z}", touchUpDir.z > 0.2f)

        // Exiting Mouselook converts and clamps pitch cleanly into ORBIT bounds [-0.45, 1.42].
        rig.pitch = 0.9f
        rig.toggleMouselook()
        assertEquals(CameraMode.ORBIT, rig.mode)
        assertEquals(-0.45f, rig.pitch, 1e-4f)

        // Existing ORBIT touch drag convention is preserved.
        rig.pitch = 0.32f
        rig.handleTouchDrag(deltaXPx = 0f, deltaYPx = 50f)
        assertTrue("ORBIT touch drag down still increases orbit elevation pitch", rig.pitch > 0.32f)
    }

    @Test
    fun orbitAndTouchDragTiltUpwardConsistentlyAcrossAllModes() {
        val avatarPos = Vec3(128f, 128f, 25f)
        for (targetMode in CameraMode.entries) {
            val rig = CameraRig()
            rig.mode = targetMode
            rig.pitch = 0f
            val beforePose = rig.resolveMono(avatarPos)
            val beforeZ = (beforePose.center - beforePose.eye).z

            rig.orbit(deltaYaw = 0f, deltaPitch = 0.2f)
            val afterPose = rig.resolveMono(avatarPos)
            val afterZ = (afterPose.center - afterPose.eye).z
            assertTrue(
                "orbit(0, +0.2) must increase look.z in $targetMode (before=$beforeZ, after=$afterZ)",
                afterZ > beforeZ,
            )
        }

        for (targetMode in listOf(CameraMode.ORBIT, CameraMode.FOCUS, CameraMode.MOUSELOOK)) {
            val rig = CameraRig()
            rig.mode = targetMode
            rig.pitch = 0f
            val beforePose = rig.resolveMono(avatarPos)
            val beforeZ = (beforePose.center - beforePose.eye).z

            rig.handleTouchDrag(deltaXPx = 0f, deltaYPx = -60f)
            val afterPose = rig.resolveMono(avatarPos)
            val afterZ = (afterPose.center - afterPose.eye).z
            assertTrue(
                "handleTouchDrag(0, -60) must increase look.z in $targetMode (before=$beforeZ, after=$afterZ)",
                afterZ > beforeZ,
            )
        }
    }

    @Test
    fun modeTransitionsAndPersistencePreserveLookDirectionAndRawBookmarks() {
        val avatarPos = Vec3(128f, 128f, 25f)

        // Direct mode mutation (as in PhototoolsDrawer) negates and clamps pitch across MOUSELOOK boundary.
        val rig = CameraRig()
        rig.mode = CameraMode.ORBIT
        rig.pitch = 0.32f
        val orbitLookZ = (rig.resolveMono(avatarPos).center - rig.resolveMono(avatarPos).eye).z
        assertTrue(orbitLookZ < 0f)

        rig.mode = CameraMode.MOUSELOOK
        assertEquals(-0.32f, rig.pitch, 1e-4f)
        val mouselookLookZ = (rig.resolveMono(avatarPos).center - rig.resolveMono(avatarPos).eye).z
        assertTrue(mouselookLookZ < 0f)

        rig.mode = CameraMode.ORBIT
        assertEquals(0.32f, rig.pitch, 1e-4f)

        // Clamping when crossing the MOUSELOOK boundary in both directions.
        rig.pitch = 1.4f
        rig.mode = CameraMode.MOUSELOOK
        assertEquals(-1.2f, rig.pitch, 1e-4f)
        rig.pitch = 0.9f
        rig.mode = CameraMode.ORBIT
        assertEquals(-0.45f, rig.pitch, 1e-4f)

        // All mode transition helpers convert pitch cleanly without double-negating.
        rig.mode = CameraMode.ORBIT
        rig.pitch = 0.32f
        rig.distance = CameraRig.MIN_DISTANCE
        rig.zoom(-0.5f)
        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        assertEquals(-0.32f, rig.pitch, 1e-4f)
        rig.zoom(0.5f)
        assertEquals(CameraMode.ORBIT, rig.mode)
        assertEquals(0.32f, rig.pitch, 1e-4f)

        rig.mode = CameraMode.MOUSELOOK
        rig.pitch = -0.32f
        rig.pan(deltaRight = 0.5f, deltaUp = 0f)
        assertEquals(CameraMode.FREE_PAN, rig.mode)
        assertEquals(0.32f, rig.pitch, 1e-4f)

        rig.mode = CameraMode.MOUSELOOK
        rig.pitch = -0.32f
        rig.focusOn(Vec3(130f, 130f, 26f))
        assertEquals(CameraMode.FOCUS, rig.mode)
        assertEquals(0.32f, rig.pitch, 1e-4f)

        rig.mode = CameraMode.MOUSELOOK
        rig.pitch = -0.32f
        rig.enterMovementFollow(0.4f)
        assertEquals(CameraMode.ORBIT, rig.mode)
        assertEquals(0.32f, rig.pitch, 1e-4f)

        rig.mode = CameraMode.MOUSELOOK
        rig.pitch = -0.32f
        rig.enterCameraOnlyOrbit()
        assertEquals(CameraMode.FOCUS, rig.mode)
        assertEquals(0.32f, rig.pitch, 1e-4f)

        rig.mode = CameraMode.MOUSELOOK
        rig.pitch = -0.32f
        rig.enterCameraOnlyPan()
        assertEquals(CameraMode.FREE_PAN, rig.mode)
        assertEquals(0.32f, rig.pitch, 1e-4f)

        rig.cycleMode()
        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        assertEquals(-0.32f, rig.pitch, 1e-4f)
        rig.cycleMode()
        assertEquals(CameraMode.ORBIT, rig.mode)
        assertEquals(0.32f, rig.pitch, 1e-4f)

        // copyFrom and applyBookmark restore raw mode and pitch without flipping sign.
        val mouselookSrc = CameraRig().apply {
            mode = CameraMode.MOUSELOOK
            pitch = -0.32f
        }
        val orbitDst = CameraRig().apply {
            mode = CameraMode.ORBIT
            pitch = 0.5f
        }
        orbitDst.copyFrom(mouselookSrc)
        assertEquals(CameraMode.MOUSELOOK, orbitDst.mode)
        assertEquals(-0.32f, orbitDst.pitch, 1e-5f)

        val orbitSrc = CameraRig().apply {
            mode = CameraMode.ORBIT
            pitch = 0.44f
        }
        orbitDst.copyFrom(orbitSrc)
        assertEquals(CameraMode.ORBIT, orbitDst.mode)
        assertEquals(0.44f, orbitDst.pitch, 1e-5f)

        orbitDst.applyBookmark(
            CameraBookmark(id = "ml", name = "ML", yaw = 0.2f, pitch = -0.38f, distance = 2f, mode = CameraMode.MOUSELOOK),
        )
        assertEquals(CameraMode.MOUSELOOK, orbitDst.mode)
        assertEquals(-0.38f, orbitDst.pitch, 1e-5f)

        orbitDst.applyBookmark(
            CameraBookmark(id = "orb", name = "ORB", yaw = 0.2f, pitch = 0.38f, distance = 5f, mode = CameraMode.ORBIT),
        )
        assertEquals(CameraMode.ORBIT, orbitDst.mode)
        assertEquals(0.38f, orbitDst.pitch, 1e-5f)

        // captureCustomAngle in MOUSELOOK negates pitch so snapToCustomAngle restores the same look direction in ORBIT.
        val mlRig = CameraRig()
        mlRig.mode = CameraMode.MOUSELOOK
        mlRig.yaw = 0.5f
        mlRig.pitch = -0.35f
        val captured = mlRig.captureCustomAngle(avatarYaw = 0.5f)
        assertEquals(0.35f, captured.pitchRad, 1e-4f)
        assertFalse(captured.decouplesAvatar)

        val restored = CameraRig()
        restored.snapToCustomAngle(captured, avatarYaw = 0.5f)
        assertEquals(CameraMode.ORBIT, restored.mode)
        assertEquals(0.35f, restored.pitch, 1e-4f)
        val restoredPose = restored.resolveMono(avatarPos)
        assertTrue((restoredPose.center - restoredPose.eye).z < 0f)
    }

    @Test
    fun toggleMouselookSyncsYawToAvatarHeadingWhenProvided() {
        val rig = CameraRig()
        rig.yaw = 0.1f

        val targetYaw = 4.0f // outside (-PI, PI]
        rig.toggleMouselook(avatarYaw = targetYaw)
        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        assertEquals(CameraRig.wrapAngle(targetYaw), rig.yaw, 1e-5f)

        // Toggling back out leaves yaw intact and returns to ORBIT.
        rig.toggleMouselook(avatarYaw = 0.0f)
        assertEquals(CameraMode.ORBIT, rig.mode)
    }

    @Test
    fun avatarRigEyeOffsetZMatchesStandingSkeletonAndAppliesScaledPostureDrops() {
        val standing = AvatarRig.eyeOffsetZ(AvatarRig.REST_HEIGHT, hoverZ = 0f, motion = AvatarMotionPose.STAND)
        assertEquals(0.835f, standing, 1e-4f)

        // Must match the actual posed skeleton mEyeLeft Z within 1 cm.
        val pose = AvatarRig.computePose(AvatarRig.REST_HEIGHT, hoverZ = 0f, motion = AvatarMotionPose.STAND)
        assertEquals(pose.jointPosition("mEyeLeft").z, standing, 0.01f)

        // Static posture drops at rest scale (1.90 m).
        assertEquals(0.835f - 0.30f, AvatarRig.eyeOffsetZ(1.90f, 0f, AvatarMotionPose.SIT), 1e-4f)
        assertEquals(0.835f - 0.32f, AvatarRig.eyeOffsetZ(1.90f, 0f, AvatarMotionPose.CROUCH), 1e-4f)
        assertEquals(0.835f - 0.58f, AvatarRig.eyeOffsetZ(1.90f, 0f, AvatarMotionPose.SIT_GROUND), 1e-4f)

        // Scaled avatar (2.28 m = 1.2x rest height) + hoverZ (+0.15 m).
        val scale = 1.2f
        val tallH = AvatarRig.REST_HEIGHT * scale
        val expectedTallStand = (-0.5f * tallH + AvatarRig.SOLE_TO_PELVIS * scale + 0.15f) + AvatarRig.PELVIS_TO_EYE * scale
        assertEquals(expectedTallStand, AvatarRig.eyeOffsetZ(tallH, hoverZ = 0.15f, motion = AvatarMotionPose.STAND), 1e-4f)
        assertEquals(expectedTallStand - 0.30f * scale, AvatarRig.eyeOffsetZ(tallH, hoverZ = 0.15f, motion = AvatarMotionPose.SIT), 1e-4f)
        assertEquals(expectedTallStand - 0.32f * scale, AvatarRig.eyeOffsetZ(tallH, hoverZ = 0.15f, motion = AvatarMotionPose.CROUCH), 1e-4f)
        assertEquals(expectedTallStand - 0.58f * scale, AvatarRig.eyeOffsetZ(tallH, hoverZ = 0.15f, motion = AvatarMotionPose.SIT_GROUND), 1e-4f)

        // Non-finite inputs fall back cleanly to rest height and zero hover.
        assertEquals(0.835f, AvatarRig.eyeOffsetZ(Float.NaN, Float.POSITIVE_INFINITY, AvatarMotionPose.STAND), 1e-4f)
    }

    @Test
    fun coupledContinuousTurnsRespectMoveRefreshDueAndSettleImmediately() {
        val rig = CameraRig()
        rig.enterMovementFollow(0f)
        rig.handleTouchDrag(deltaXPx = -60f, deltaYPx = 0f)
        val firstYaw = rig.yaw

        // Initial camera drag edge starts the turn pulse immediately.
        val startStep = CameraRig.resolveMovementStep(
            mode = rig.mode,
            cameraYaw = firstYaw,
            lockedYawOffset = rig.lockedYawOffset,
            currentAvatarYaw = 0f,
            lastDispatchedAvatarYaw = 0f,
            hasMovementInput = false,
            explicitTurn = 0,
            stateChanged = false,
            moveRefreshDue = false,
            autoPilotIdle = true,
            cameraTurnPulseActive = false,
        )
        assertTrue(startStep.shouldDispatch)
        assertEquals(1, startStep.effectiveTurn)

        // Subsequent 16ms frames during a continuous camera drag must wait for moveRefreshDue (96ms cadence).
        rig.handleTouchDrag(deltaXPx = -60f, deltaYPx = 0f)
        val midDragThrottled = CameraRig.resolveMovementStep(
            mode = rig.mode,
            cameraYaw = rig.yaw,
            lockedYawOffset = rig.lockedYawOffset,
            currentAvatarYaw = firstYaw,
            lastDispatchedAvatarYaw = firstYaw,
            hasMovementInput = false,
            explicitTurn = 0,
            stateChanged = false,
            moveRefreshDue = false,
            autoPilotIdle = true,
            cameraTurnPulseActive = true,
        )
        assertFalse("Continuous coupled camera drag must not flood at 60 Hz", midDragThrottled.shouldDispatch)

        // Once the 96ms refresh is due, dispatch occurs with the latest yaw.
        val midDragDue = CameraRig.resolveMovementStep(
            mode = rig.mode,
            cameraYaw = rig.yaw,
            lockedYawOffset = rig.lockedYawOffset,
            currentAvatarYaw = firstYaw,
            lastDispatchedAvatarYaw = firstYaw,
            hasMovementInput = false,
            explicitTurn = 0,
            stateChanged = false,
            moveRefreshDue = true,
            autoPilotIdle = true,
            cameraTurnPulseActive = true,
        )
        assertTrue(midDragDue.shouldDispatch)
        assertEquals(rig.yaw, midDragDue.avatarYaw, 1e-4f)
        assertEquals(1, midDragDue.effectiveTurn)

        // Held explicit turn in coupled mode (hasMovementInput=true, stateChanged=false) also respects moveRefreshDue.
        rig.orbit(deltaYaw = 0.2f, deltaPitch = 0f)
        val heldTurnThrottled = CameraRig.resolveMovementStep(
            mode = CameraMode.ORBIT,
            cameraYaw = rig.yaw,
            lockedYawOffset = rig.lockedYawOffset,
            currentAvatarYaw = midDragDue.avatarYaw,
            lastDispatchedAvatarYaw = midDragDue.avatarYaw,
            hasMovementInput = true,
            explicitTurn = 1,
            stateChanged = false,
            moveRefreshDue = false,
            autoPilotIdle = true,
            cameraTurnPulseActive = false,
        )
        assertFalse("Held coupled turn must gate on moveRefreshDue", heldTurnThrottled.shouldDispatch)

        val heldTurnDue = CameraRig.resolveMovementStep(
            mode = CameraMode.ORBIT,
            cameraYaw = rig.yaw,
            lockedYawOffset = rig.lockedYawOffset,
            currentAvatarYaw = midDragDue.avatarYaw,
            lastDispatchedAvatarYaw = midDragDue.avatarYaw,
            hasMovementInput = true,
            explicitTurn = 1,
            stateChanged = false,
            moveRefreshDue = true,
            autoPilotIdle = true,
            cameraTurnPulseActive = false,
        )
        assertTrue(heldTurnDue.shouldDispatch)
        assertEquals(rig.yaw, heldTurnDue.avatarYaw, 1e-4f)
        assertEquals(1, heldTurnDue.effectiveTurn)
    }

    @Test
    fun decoupledExplicitTurnsDispatchOnCadenceWhileCameraOnlyDragsNeverTurnAvatar() {
        val rig = CameraRig()
        rig.enterCameraOnlyOrbit()
        assertEquals(CameraMode.FOCUS, rig.mode)
        rig.handleTouchDrag(deltaXPx = -180f, deltaYPx = 0f)

        // Camera-only drag in FOCUS mode must never dispatch even when moveRefreshDue is true.
        val cameraOnlyStep = CameraRig.resolveMovementStep(
            mode = rig.mode,
            cameraYaw = rig.yaw,
            lockedYawOffset = rig.lockedYawOffset,
            currentAvatarYaw = 0.5f,
            lastDispatchedAvatarYaw = 0.5f,
            hasMovementInput = false,
            explicitTurn = 0,
            stateChanged = false,
            moveRefreshDue = true,
            autoPilotIdle = true,
            cameraTurnPulseActive = false,
        )
        assertFalse(cameraOnlyStep.shouldDispatch)
        assertEquals(0, cameraOnlyStep.effectiveTurn)
        assertEquals(0.5f, cameraOnlyStep.avatarYaw, 1e-5f)

        // Explicit turn start in decoupled mode dispatches immediately on stateChanged.
        val decoupledStart = CameraRig.resolveMovementStep(
            mode = rig.mode,
            cameraYaw = rig.yaw,
            lockedYawOffset = rig.lockedYawOffset,
            currentAvatarYaw = 0.54f,
            lastDispatchedAvatarYaw = 0.5f,
            hasMovementInput = true,
            explicitTurn = 1,
            stateChanged = true,
            moveRefreshDue = false,
            autoPilotIdle = true,
            cameraTurnPulseActive = false,
        )
        assertTrue(decoupledStart.shouldDispatch)
        assertEquals(0.54f, decoupledStart.avatarYaw, 1e-5f)
        assertEquals(1, decoupledStart.effectiveTurn)

        // Intermediate 16ms tick waits for moveRefreshDue, then dispatches accumulated yaw on cadence.
        val decoupledMid = CameraRig.resolveMovementStep(
            mode = rig.mode,
            cameraYaw = rig.yaw,
            lockedYawOffset = rig.lockedYawOffset,
            currentAvatarYaw = 0.65f,
            lastDispatchedAvatarYaw = 0.54f,
            hasMovementInput = true,
            explicitTurn = 1,
            stateChanged = false,
            moveRefreshDue = false,
            autoPilotIdle = true,
            cameraTurnPulseActive = false,
        )
        assertFalse(decoupledMid.shouldDispatch)

        val decoupledDue = CameraRig.resolveMovementStep(
            mode = rig.mode,
            cameraYaw = rig.yaw,
            lockedYawOffset = rig.lockedYawOffset,
            currentAvatarYaw = 0.74f,
            lastDispatchedAvatarYaw = 0.54f,
            hasMovementInput = true,
            explicitTurn = 1,
            stateChanged = false,
            moveRefreshDue = true,
            autoPilotIdle = true,
            cameraTurnPulseActive = false,
        )
        assertTrue(decoupledDue.shouldDispatch)
        assertEquals(0.74f, decoupledDue.avatarYaw, 1e-5f)
        assertEquals(1, decoupledDue.effectiveTurn)
    }

    @Test
    fun handleTwoFingerPanEntersFreePanWithPixelScalingAndIgnoresMouselook() {
        val rig = CameraRig().apply {
            mode = CameraMode.ORBIT
            distance = 10f
            yaw = 0f
        }

        // Zero delta is a no-op and preserves ORBIT.
        rig.handleTwoFingerPan(deltaXPx = 0f, deltaYPx = 0f)
        assertEquals(CameraMode.ORBIT, rig.mode)
        assertEquals(Vec3.ZERO, rig.freeOffset)

        // Non-zero delta scales identically to handleTouchDrag in FREE_PAN and enters FREE_PAN.
        val expectedPanScale = (10f * 0.0022f).coerceIn(0.006f, 0.09f)
        rig.handleTwoFingerPan(deltaXPx = 50f, deltaYPx = 25f)
        assertEquals(CameraMode.FREE_PAN, rig.mode)
        assertEquals(0f, rig.yaw, 1e-5f)
        assertEquals(0f, rig.freeOffset.x, 1e-5f)
        assertEquals(50f * expectedPanScale, rig.freeOffset.y, 1e-5f)
        assertEquals(25f * expectedPanScale, rig.freeOffset.z, 1e-5f)

        // In MOUSELOOK, handleTwoFingerPan is ignored so first-person view never switches to FREE_PAN.
        rig.toggleMouselook()
        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        rig.handleTwoFingerPan(deltaXPx = 120f, deltaYPx = -80f)
        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        assertEquals(Vec3.ZERO, rig.freeOffset)
    }

    @Test
    fun modePresetCustomAngleAndBookmarkTransitionsClearSitCamera() {
        val avatarPos = Vec3(128f, 128f, 25f)
        val avatarEyeHeight = 1.62f
        val eyeOffset = Vec3(0f, 10f, 4f)
        val atOffset = Vec3(0f, 2f, 1f)
        val seatOrigin = Vec3(140f, 132f, 26f)
        val seatRot = Quat.aroundZ((PI / 2.0).toFloat())

        fun seatedRig(): CameraRig = CameraRig().apply {
            applySitCamera(eyeOffset, atOffset, forceMouselook = false)
            updateSitFrame(seatOrigin, seatRot)
            assertNotNull(this.sitEyeOffset)
            assertNotNull(this.sitAtOffset)
            assertNotNull(this.sitFrameOrigin)
            assertNotNull(this.sitFrameRotation)
        }

        fun assertSitCleared(rig: CameraRig, label: String) {
            assertNull("$label must clear sitEyeOffset", rig.sitEyeOffset)
            assertNull("$label must clear sitAtOffset", rig.sitAtOffset)
            assertNull("$label must clear sitFrameOrigin", rig.sitFrameOrigin)
            assertNull("$label must clear sitFrameRotation", rig.sitFrameRotation)
        }

        fun assertMatchesFreshOrbitPose(rig: CameraRig, label: String) {
            val expected = CameraRig().apply {
                mode = rig.mode
                yaw = rig.yaw
                pitch = rig.pitch
                distance = rig.distance
                fovDegrees = rig.fovDegrees
                rollDegrees = rig.rollDegrees
                focusTarget = rig.focusTarget
                freeOffset = rig.freeOffset
            }.resolveMono(avatarPos, avatarEyeHeight)
            val actual = rig.resolveMono(avatarPos, avatarEyeHeight)
            assertEquals("$label eye.x", expected.eye.x, actual.eye.x, 1e-4f)
            assertEquals("$label eye.y", expected.eye.y, actual.eye.y, 1e-4f)
            assertEquals("$label eye.z", expected.eye.z, actual.eye.z, 1e-4f)
            assertEquals("$label center.x", expected.center.x, actual.center.x, 1e-4f)
            assertEquals("$label center.y", expected.center.y, actual.center.y, 1e-4f)
            assertEquals("$label center.z", expected.center.z, actual.center.z, 1e-4f)
        }

        // enterMovementFollow
        val followRig = seatedRig()
        followRig.enterMovementFollow(avatarYaw = 0.5f)
        assertEquals(CameraMode.ORBIT, followRig.mode)
        assertSitCleared(followRig, "enterMovementFollow")
        assertMatchesFreshOrbitPose(followRig, "enterMovementFollow")

        // toggleMouselook enter and exit
        val mouselookRig = seatedRig()
        mouselookRig.toggleMouselook(avatarYaw = 0.4f)
        assertEquals(CameraMode.MOUSELOOK, mouselookRig.mode)
        assertSitCleared(mouselookRig, "toggleMouselook(enter)")
        mouselookRig.toggleMouselook(avatarYaw = 0.4f)
        assertEquals(CameraMode.ORBIT, mouselookRig.mode)
        assertSitCleared(mouselookRig, "toggleMouselook(exit)")
        assertMatchesFreshOrbitPose(mouselookRig, "toggleMouselook(exit)")

        // Direct toggleMouselook exit when sit offsets were present while in MOUSELOOK
        val directExitRig = seatedRig().apply { mode = CameraMode.MOUSELOOK }
        directExitRig.toggleMouselook()
        assertEquals(CameraMode.ORBIT, directExitRig.mode)
        assertSitCleared(directExitRig, "toggleMouselook(direct exit)")
        assertMatchesFreshOrbitPose(directExitRig, "toggleMouselook(direct exit)")

        // cycleMode clears sit camera immediately and stays clear when cycling back to ORBIT
        val cycleRig = seatedRig()
        cycleRig.cycleMode(avatarYaw = 0.3f)
        assertEquals(CameraMode.FOCUS, cycleRig.mode)
        assertSitCleared(cycleRig, "cycleMode(ORBIT->FOCUS)")
        cycleRig.cycleMode(avatarYaw = 0.3f)
        assertEquals(CameraMode.FREE_PAN, cycleRig.mode)
        cycleRig.cycleMode(avatarYaw = 0.3f)
        assertEquals(CameraMode.MOUSELOOK, cycleRig.mode)
        cycleRig.cycleMode(avatarYaw = 0.3f)
        assertEquals(CameraMode.ORBIT, cycleRig.mode)
        assertSitCleared(cycleRig, "cycleMode(MOUSELOOK->ORBIT)")
        assertMatchesFreshOrbitPose(cycleRig, "cycleMode(MOUSELOOK->ORBIT)")

        // snapToPreset for coupled (BEHIND, SHOULDER) and decoupled (FRONT) presets
        for (preset in listOf(CameraSnapPreset.BEHIND, CameraSnapPreset.SHOULDER, CameraSnapPreset.FRONT)) {
            val presetRig = seatedRig()
            presetRig.snapToPreset(preset, avatarYaw = 0.8f)
            assertSitCleared(presetRig, "snapToPreset(${preset.name})")
            assertMatchesFreshOrbitPose(presetRig, "snapToPreset(${preset.name})")
        }

        // snapToCustomAngle for coupled and decoupled custom angles
        val coupledAngle = CameraSnapAngle(
            yawOffsetRad = 0.2f,
            pitchRad = 0.35f,
            distanceMeters = 6.0f,
            decouplesAvatar = false,
        )
        val decoupledAngle = CameraSnapAngle(
            yawOffsetRad = 1.1f,
            pitchRad = 0.25f,
            distanceMeters = 8.0f,
            decouplesAvatar = true,
        )
        for ((label, angle) in listOf("coupled" to coupledAngle, "decoupled" to decoupledAngle)) {
            val customRig = seatedRig()
            customRig.snapToCustomAngle(angle, avatarYaw = 0.6f)
            assertSitCleared(customRig, "snapToCustomAngle($label)")
            assertMatchesFreshOrbitPose(customRig, "snapToCustomAngle($label)")
        }

        // applyBookmark (ORBIT bookmark must resolve orbitPoseAround, not sit camera)
        val bookmarkRig = seatedRig()
        bookmarkRig.applyBookmark(
            CameraBookmark(
                id = "orb-seat",
                name = "Orbit Seat",
                yaw = 0.9f,
                pitch = 0.4f,
                distance = 5.5f,
                mode = CameraMode.ORBIT,
            ),
        )
        assertEquals(CameraMode.ORBIT, bookmarkRig.mode)
        assertSitCleared(bookmarkRig, "applyBookmark")
        assertMatchesFreshOrbitPose(bookmarkRig, "applyBookmark")

        // focusOn, enterCameraOnlyOrbit, enterCameraOnlyPan release sit override before any later return to ORBIT
        val focusRig = seatedRig()
        focusRig.focusOn(Vec3(132f, 129f, 26f), focusDistance = 5.0f)
        assertEquals(CameraMode.FOCUS, focusRig.mode)
        assertSitCleared(focusRig, "focusOn")
        focusRig.mode = CameraMode.ORBIT
        assertMatchesFreshOrbitPose(focusRig, "focusOn->ORBIT")

        val orbitOnlyRig = seatedRig()
        orbitOnlyRig.enterCameraOnlyOrbit()
        assertEquals(CameraMode.FOCUS, orbitOnlyRig.mode)
        assertSitCleared(orbitOnlyRig, "enterCameraOnlyOrbit")
        orbitOnlyRig.mode = CameraMode.ORBIT
        assertMatchesFreshOrbitPose(orbitOnlyRig, "enterCameraOnlyOrbit->ORBIT")

        val panOnlyRig = seatedRig()
        panOnlyRig.enterCameraOnlyPan()
        assertEquals(CameraMode.FREE_PAN, panOnlyRig.mode)
        assertSitCleared(panOnlyRig, "enterCameraOnlyPan")
        panOnlyRig.mode = CameraMode.ORBIT
        assertMatchesFreshOrbitPose(panOnlyRig, "enterCameraOnlyPan->ORBIT")
    }
}
