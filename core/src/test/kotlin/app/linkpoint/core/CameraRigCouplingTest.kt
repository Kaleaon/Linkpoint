package app.linkpoint.core

import app.linkpoint.core.scene.AvatarMotionPose
import app.linkpoint.core.scene.AvatarRig
import app.linkpoint.core.scene.CameraBookmark
import app.linkpoint.core.scene.CameraBookmarkCodec
import app.linkpoint.core.scene.CameraFocusTarget
import app.linkpoint.core.scene.CameraLookPreferences
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.CameraSnapAngle
import app.linkpoint.core.scene.CameraSnapPreset
import app.linkpoint.core.scene.FollowCamParams
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.Vec4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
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

        // Dragging camera horizontally turns camera yaw and dispatches a passive heading update without synthetic turn flags.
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
        assertEquals(0, turnStep.effectiveTurn)
        assertTrue(turnStep.headingChangedFromCamera)

        // Once the drag ends, one clean settle tick is dispatched so the simulator locks onto the new yaw.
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
        assertFalse(settleStep.headingChangedFromCamera)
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
        assertFalse(idleStep.headingChangedFromCamera)
    }

    @Test
    fun followAndMouselookCameraDragsUpdateAvatarYawWithoutSynthesizingTurnFlags() {
        for (mode in listOf(CameraMode.ORBIT, CameraMode.MOUSELOOK)) {
            val rig = CameraRig()
            if (mode == CameraMode.MOUSELOOK) {
                rig.toggleMouselook(avatarYaw = 0f)
            } else {
                rig.enterMovementFollow(avatarYaw = 0f)
            }
            assertEquals(mode, rig.mode)
            assertTrue(rig.mode.couplesAvatarHeading)

            rig.handleTouchDrag(deltaXPx = -80f, deltaYPx = 0f)
            val leftDrag = CameraRig.resolveMovementStep(
                mode = rig.mode,
                cameraYaw = rig.yaw,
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
            assertTrue("Passive drag in $mode must dispatch avatarYaw", leftDrag.shouldDispatch)
            assertEquals(rig.yaw, leftDrag.avatarYaw, 1e-4f)
            assertEquals("Passive drag in $mode must not synthesize effectiveTurn", 0, leftDrag.effectiveTurn)
            assertTrue("Passive drag in $mode must flag headingChangedFromCamera", leftDrag.headingChangedFromCamera)

            // Explicit turn input in the same mode must still pass through effectiveTurn.
            val explicitStep = CameraRig.resolveMovementStep(
                mode = rig.mode,
                cameraYaw = rig.yaw,
                lockedYawOffset = rig.lockedYawOffset,
                currentAvatarYaw = leftDrag.avatarYaw,
                lastDispatchedAvatarYaw = leftDrag.avatarYaw,
                hasMovementInput = true,
                explicitTurn = -1,
                stateChanged = true,
                moveRefreshDue = false,
                autoPilotIdle = true,
                cameraTurnPulseActive = false,
            )
            assertTrue(explicitStep.shouldDispatch)
            assertEquals(-1, explicitStep.effectiveTurn)
            assertFalse(explicitStep.headingChangedFromCamera)
        }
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
        assertEquals(CameraRig.UNCONSTRAINED_MAX_DISTANCE, clamped.distanceMeters, 1e-4f)
        assertFalse(clamped.decouplesAvatar)
        // Applying a wide-distance custom angle with constraints enabled still clamps to MAX_DISTANCE.
        rig.snapToCustomAngle(clamped, newAvatarYaw)
        assertEquals(CameraRig.MAX_DISTANCE, rig.distance, 1e-4f)
    }

    @Test
    fun copyFromPreservesPoseModeOffsetsAndStereoAcrossEngineSwap() {
        val source = CameraRig().apply {
            mode = CameraMode.FOCUS
            yaw = 1.35f
            pitch = 0.42f
            distance = 11.5f
            fovDegrees = 52f
            focusTarget = CameraFocusTarget(
                fallbackPosition = Vec3(120f, 130f, 28f),
                localId = 42L,
                fullId = UUID.fromString("11111111-2222-3333-4444-555555555555"),
                displayName = "Maya Chen",
            )
            freeOffset = Vec3(1.5f, -2.0f, 0.75f)
            lockedYawOffset = 0.25f
            stereo = app.linkpoint.core.scene.StereoConfig(enabled = true, ipdMeters = 0.068f)
        }

        val target = CameraRig()
        target.copyFrom(source)

        assertEquals(source.mode, target.mode)
        assertEquals(source.mode, target.modeFlow.value)
        assertEquals(source.yaw, target.yaw, 1e-5f)
        assertEquals(source.pitch, target.pitch, 1e-5f)
        assertEquals(source.distance, target.distance, 1e-5f)
        assertEquals(source.fovDegrees, target.fovDegrees, 1e-5f)
        assertEquals(source.focusTarget, target.focusTarget)
        assertEquals(source.focusTarget, target.focusTargetFlow.value)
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
    fun rlvaDistanceLimitsReconcileModeOnLiveActivationAndPrecedence() {
        val rig = CameraRig()
        rig.applySitCamera(eyeOffset = Vec3(0f, -2f, 1f), atOffset = Vec3(0f, 2f, 0f), forceMouselook = false)
        rig.pan(deltaRight = 1.5f, deltaUp = 0.8f)
        assertEquals(CameraMode.FREE_PAN, rig.mode)

        // Activating @camdistmax:0 forces immediate entry into MOUSELOOK, clears pan/focus, and preserves sit offsets.
        rig.applyDistanceLimits(minMeters = null, maxMeters = 0f)
        assertTrue(rig.isMouselookForced())
        assertTrue(rig.isMouselookAllowed())
        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        assertEquals(0f, rig.distance, 1e-5f)
        assertEquals(Vec3.ZERO, rig.freeOffset)
        assertEquals(null, rig.focusTarget)
        assertEquals(Vec3(0f, -2f, 1f), rig.sitEyeOffset)
        assertEquals(Vec3(0f, 2f, 0f), rig.sitAtOffset)

        // When both @camdistmax:0 and @camdistmin:2 are active, forced mouselook takes precedence without oscillation.
        repeat(3) {
            rig.applyDistanceLimits(minMeters = 2.0f, maxMeters = 0f)
            assertTrue(rig.isMouselookForced())
            assertTrue(rig.isMouselookAllowed())
            assertEquals(CameraMode.MOUSELOOK, rig.mode)
            assertEquals(0f, rig.distance, 1e-5f)
        }

        // Clearing @camdistmax while keeping @camdistmin > MIN_DISTANCE forces immediate exit from MOUSELOOK to ORBIT.
        rig.applyDistanceLimits(minMeters = 2.5f, maxMeters = null)
        assertFalse(rig.isMouselookForced())
        assertFalse(rig.isMouselookAllowed())
        assertEquals(CameraMode.ORBIT, rig.mode)
        assertEquals(2.5f, rig.distance, 1e-5f)
        assertEquals(0f, rig.lockedYawOffset, 1e-5f)

        // Boundary checks for MOUSELOOK_LOCK_MAX_DISTANCE (0.05f) and MIN_DISTANCE (1.2f).
        rig.applyDistanceLimits(minMeters = null, maxMeters = CameraRig.MOUSELOOK_LOCK_MAX_DISTANCE)
        assertTrue(rig.isMouselookForced())
        assertEquals(CameraMode.MOUSELOOK, rig.mode)

        rig.applyDistanceLimits(minMeters = CameraRig.MIN_DISTANCE, maxMeters = 0.06f)
        assertFalse(rig.isMouselookForced())
        assertTrue(rig.isMouselookAllowed())
        assertEquals(CameraMode.MOUSELOOK, rig.mode)

        rig.applyDistanceLimits(minMeters = CameraRig.MIN_DISTANCE + 0.01f, maxMeters = null)
        assertFalse(rig.isMouselookAllowed())
        assertEquals(CameraMode.ORBIT, rig.mode)
    }

    @Test
    fun rlvaForcedMouselookBlocksAllModeTransitionsAndPreservesResetAnchors() {
        val rig = CameraRig()
        rig.applyDistanceLimits(minMeters = null, maxMeters = 0f)
        assertEquals(CameraMode.MOUSELOOK, rig.mode)

        // All mode-switching controls must keep forced MOUSELOOK.
        rig.toggleMouselook(avatarYaw = 0.4f)
        assertEquals(CameraMode.MOUSELOOK, rig.mode)

        rig.cycleMode(avatarYaw = 0.4f)
        assertEquals(CameraMode.MOUSELOOK, rig.mode)

        rig.enterMovementFollow(avatarYaw = 0.4f)
        assertEquals(CameraMode.MOUSELOOK, rig.mode)

        rig.enterCameraOnlyOrbit()
        assertEquals(CameraMode.MOUSELOOK, rig.mode)

        rig.enterCameraOnlyPan()
        assertEquals(CameraMode.MOUSELOOK, rig.mode)

        rig.pan(deltaRight = 2f, deltaUp = 1f)
        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        assertEquals(Vec3.ZERO, rig.freeOffset)

        rig.focusOn(target = Vec3(10f, 20f, 30f), focusDistance = 5f)
        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        assertEquals(null, rig.focusTarget)
        assertEquals(0f, rig.distance, 1e-5f)

        rig.snapToPreset(CameraSnapPreset.OVERHEAD, avatarYaw = 0.5f)
        assertEquals(CameraMode.MOUSELOOK, rig.mode)

        rig.snapToCustomAngle(
            CameraSnapAngle(yawOffsetRad = 0.8f, pitchRad = 0.4f, distanceMeters = 6f, decouplesAvatar = true),
            avatarYaw = 0.5f,
        )
        assertEquals(CameraMode.MOUSELOOK, rig.mode)

        rig.applySitCamera(eyeOffset = Vec3(0f, -3f, 1f), atOffset = Vec3(0f, 2f, 0f), forceMouselook = false)
        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        assertEquals(Vec3(0f, -3f, 1f), rig.sitEyeOffset)
        assertEquals(Vec3(0f, 2f, 0f), rig.sitAtOffset)

        rig.applyBookmark(
            CameraBookmark(
                id = "orbit",
                name = "Orbit",
                yaw = 1.2f,
                pitch = 0.35f,
                distance = 8f,
                fovDegrees = 75f,
                mode = CameraMode.FOCUS,
                focusTarget = Vec3(5f, 5f, 5f),
                rollDegrees = 15f,
            ),
        )
        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        assertEquals(null, rig.focusTarget)
        assertEquals(0f, rig.distance, 1e-5f)
        assertEquals(75f, rig.fovDegrees, 1e-5f)
        assertEquals(15f, rig.rollDegrees, 1e-5f)

        // Direct mode mutation (e.g. PhototoolsDrawer) also cannot escape forced MOUSELOOK.
        rig.mode = CameraMode.ORBIT
        assertEquals(CameraMode.MOUSELOOK, rig.mode)

        // resetToDefault under forced mouselook keeps MOUSELOOK while resetting roll, FOV, yaw, and gyro anchors.
        rig.beginGyroViewfinder()
        rig.resetToDefault(avatarYaw = 0.75f)
        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        assertEquals(0f, rig.rollDegrees, 1e-5f)
        assertEquals(60f, rig.fovDegrees, 1e-5f)
        assertEquals(0.75f, rig.yaw, 1e-5f)
        assertEquals(0f, rig.distance, 1e-5f)
        // Zero-delta gyro update proves the viewfinder anchor was recentered onto the reset pose.
        rig.applyGyroViewfinderDelta(deltaYawRad = 0f, deltaPitchRad = 0f, deltaRollDeg = 0f, applyRoll = true)
        assertEquals(0.75f, rig.yaw, 1e-5f)
        assertEquals(0f, rig.rollDegrees, 1e-5f)
    }

    @Test
    fun rlvaMinDistanceBlocksEnteringMouselookAcrossAllTransitions() {
        val rig = CameraRig()
        rig.applyDistanceLimits(minMeters = 3.0f, maxMeters = null)
        assertEquals(CameraMode.ORBIT, rig.mode)

        // toggleMouselook cannot enter MOUSELOOK.
        rig.toggleMouselook(avatarYaw = 1.0f)
        assertEquals(CameraMode.ORBIT, rig.mode)

        // cycleMode skips MOUSELOOK: ORBIT -> FOCUS -> FREE_PAN -> ORBIT.
        rig.cycleMode()
        assertEquals(CameraMode.FOCUS, rig.mode)
        rig.cycleMode()
        assertEquals(CameraMode.FREE_PAN, rig.mode)
        rig.cycleMode()
        assertEquals(CameraMode.ORBIT, rig.mode)

        // Sit camera forceMouselook cannot enter MOUSELOOK.
        rig.applySitCamera(eyeOffset = Vec3.ZERO, atOffset = Vec3.ZERO, forceMouselook = true)
        assertEquals(CameraMode.ORBIT, rig.mode)

        // Mouselook bookmark falls back to ORBIT with clamped distance.
        rig.applyBookmark(
            CameraBookmark(
                id = "ml-blocked",
                name = "Mouselook",
                yaw = 0.6f,
                pitch = -0.3f,
                distance = 1.5f,
                mode = CameraMode.MOUSELOOK,
            ),
        )
        assertEquals(CameraMode.ORBIT, rig.mode)
        assertEquals(3.0f, rig.distance, 1e-5f)
        assertEquals(0.3f, rig.pitch, 1e-5f)

        // Direct mode mutation and zoom-in cannot enter MOUSELOOK.
        rig.mode = CameraMode.MOUSELOOK
        assertEquals(CameraMode.ORBIT, rig.mode)
        rig.zoom(-10f)
        assertEquals(CameraMode.ORBIT, rig.mode)
        assertEquals(3.0f, rig.distance, 1e-5f)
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

        // Initial camera drag edge starts the passive heading update immediately without synthetic turn flags.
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
        assertEquals(0, startStep.effectiveTurn)
        assertTrue(startStep.headingChangedFromCamera)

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

        // Once the 96ms refresh is due, dispatch occurs with the latest yaw and without synthetic turn flags.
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
        assertEquals(0, midDragDue.effectiveTurn)
        assertTrue(midDragDue.headingChangedFromCamera)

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
    fun modePresetCustomAngleAndBookmarkTransitionsSuspendSitCameraAndResetRestoresIt() {
        val avatarPos = Vec3(128f, 128f, 25f)
        val avatarEyeHeight = 1.62f
        val eyeOffset = Vec3(0f, 10f, 4f)
        val atOffset = Vec3(0f, 2f, 1f)
        val seatOrigin = Vec3(140f, 132f, 26f)
        val seatRot = Quat.aroundZ((PI / 2.0).toFloat())

        fun seatedRig(): CameraRig = CameraRig().apply {
            applySitCamera(eyeOffset, atOffset, forceMouselook = false)
            updateSitFrame(seatOrigin, seatRot)
            assertFalse(this.scriptedCameraSuspended)
            assertNotNull(this.sitEyeOffset)
            assertNotNull(this.sitAtOffset)
            assertNotNull(this.sitFrameOrigin)
            assertNotNull(this.sitFrameRotation)
        }

        val expectedSitPose = seatedRig().resolveMono(avatarPos, avatarEyeHeight)

        fun assertSitCleared(rig: CameraRig, label: String) {
            assertNull("$label must clear sitEyeOffset", rig.sitEyeOffset)
            assertNull("$label must clear sitAtOffset", rig.sitAtOffset)
            assertNull("$label must clear sitFrameOrigin", rig.sitFrameOrigin)
            assertNull("$label must clear sitFrameRotation", rig.sitFrameRotation)
        }

        fun assertSitSuspended(rig: CameraRig, label: String) {
            assertTrue("$label must suspend scripted camera", rig.scriptedCameraSuspended)
            assertEquals("$label must preserve sitEyeOffset", eyeOffset, rig.sitEyeOffset)
            assertEquals("$label must preserve sitAtOffset", atOffset, rig.sitAtOffset)
            assertEquals("$label must preserve sitFrameOrigin", seatOrigin, rig.sitFrameOrigin)
            assertEquals("$label must preserve sitFrameRotation", seatRot, rig.sitFrameRotation)
        }

        fun assertResetRestoresSitPose(rig: CameraRig, label: String) {
            rig.resetToDefault(avatarYaw = 0f)
            assertFalse("$label resetToDefault must clear scriptedCameraSuspended", rig.scriptedCameraSuspended)
            assertEquals(CameraMode.ORBIT, rig.mode)
            val restored = rig.resolveMono(avatarPos, avatarEyeHeight)
            assertEquals("$label restored sit eye.x", expectedSitPose.eye.x, restored.eye.x, 1e-4f)
            assertEquals("$label restored sit eye.y", expectedSitPose.eye.y, restored.eye.y, 1e-4f)
            assertEquals("$label restored sit eye.z", expectedSitPose.eye.z, restored.eye.z, 1e-4f)
            assertEquals("$label restored sit center.x", expectedSitPose.center.x, restored.center.x, 1e-4f)
            assertEquals("$label restored sit center.y", expectedSitPose.center.y, restored.center.y, 1e-4f)
            assertEquals("$label restored sit center.z", expectedSitPose.center.z, restored.center.z, 1e-4f)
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

        // Manual orbit, zoom, pan, and gyro viewfinder delta suspend sit camera and restore on reset
        val orbitRig = seatedRig()
        orbitRig.orbit(deltaYaw = 0.4f, deltaPitch = 0.1f)
        assertSitSuspended(orbitRig, "orbit")
        assertMatchesFreshOrbitPose(orbitRig, "orbit")
        assertResetRestoresSitPose(orbitRig, "orbit")

        val zoomRig = seatedRig()
        zoomRig.zoom(deltaMeters = 1.5f)
        assertSitSuspended(zoomRig, "zoom")
        assertMatchesFreshOrbitPose(zoomRig, "zoom")
        assertResetRestoresSitPose(zoomRig, "zoom")

        val panRig = seatedRig()
        panRig.pan(deltaRight = 1.0f, deltaUp = 0.5f)
        assertSitSuspended(panRig, "pan")
        assertMatchesFreshOrbitPose(panRig, "pan")
        assertResetRestoresSitPose(panRig, "pan")

        val gyroRig = seatedRig()
        gyroRig.beginGyroViewfinder()
        gyroRig.applyGyroViewfinderDelta(deltaYawRad = 0.2f, deltaPitchRad = 0.1f)
        assertSitSuspended(gyroRig, "applyGyroViewfinderDelta")
        assertMatchesFreshOrbitPose(gyroRig, "applyGyroViewfinderDelta")
        assertResetRestoresSitPose(gyroRig, "applyGyroViewfinderDelta")

        // enterMovementFollow
        val followRig = seatedRig()
        followRig.enterMovementFollow(avatarYaw = 0.5f)
        assertEquals(CameraMode.ORBIT, followRig.mode)
        assertSitSuspended(followRig, "enterMovementFollow")
        assertMatchesFreshOrbitPose(followRig, "enterMovementFollow")
        assertResetRestoresSitPose(followRig, "enterMovementFollow")

        // toggleMouselook enter and exit suspend sit camera without erasing offsets; reset restores sit pose
        val mouselookRig = seatedRig()
        mouselookRig.toggleMouselook(avatarYaw = 0.4f)
        assertEquals(CameraMode.MOUSELOOK, mouselookRig.mode)
        assertSitSuspended(mouselookRig, "toggleMouselook(enter)")
        mouselookRig.toggleMouselook(avatarYaw = 0.4f)
        assertEquals(CameraMode.ORBIT, mouselookRig.mode)
        assertSitSuspended(mouselookRig, "toggleMouselook(exit)")
        assertMatchesFreshOrbitPose(mouselookRig, "toggleMouselook(exit)")
        assertResetRestoresSitPose(mouselookRig, "toggleMouselook")

        // Direct toggleMouselook exit when sit offsets were present while in MOUSELOOK
        val directExitRig = seatedRig().apply { mode = CameraMode.MOUSELOOK }
        directExitRig.toggleMouselook()
        assertEquals(CameraMode.ORBIT, directExitRig.mode)
        assertSitSuspended(directExitRig, "toggleMouselook(direct exit)")
        assertMatchesFreshOrbitPose(directExitRig, "toggleMouselook(direct exit)")
        assertResetRestoresSitPose(directExitRig, "toggleMouselook(direct exit)")

        // Forced-mouselook sit with non-zero offsets enters MOUSELOOK, preserves offsets, exits to manual ORBIT, and restores on reset
        val forcedMlSitRig = CameraRig().apply {
            applySitCamera(eyeOffset, atOffset, forceMouselook = true)
            updateSitFrame(seatOrigin, seatRot)
        }
        assertEquals(CameraMode.MOUSELOOK, forcedMlSitRig.mode)
        assertEquals(eyeOffset, forcedMlSitRig.sitEyeOffset)
        assertEquals(atOffset, forcedMlSitRig.sitAtOffset)
        forcedMlSitRig.toggleMouselook(avatarYaw = 0.4f)
        assertEquals(CameraMode.ORBIT, forcedMlSitRig.mode)
        assertSitSuspended(forcedMlSitRig, "forceMouselook->toggleMouselook(exit)")
        assertMatchesFreshOrbitPose(forcedMlSitRig, "forceMouselook->toggleMouselook(exit)")
        assertResetRestoresSitPose(forcedMlSitRig, "forceMouselook->resetToDefault")

        // Direct resetToDefault from forced-mouselook sit also restores sit pose
        val forcedMlResetRig = CameraRig().apply {
            applySitCamera(eyeOffset, atOffset, forceMouselook = true)
            updateSitFrame(seatOrigin, seatRot)
        }
        assertEquals(CameraMode.MOUSELOOK, forcedMlResetRig.mode)
        assertResetRestoresSitPose(forcedMlResetRig, "forceMouselook->direct resetToDefault")

        // cycleMode suspends sit camera immediately and stays suspended when cycling back to ORBIT
        val cycleRig = seatedRig()
        cycleRig.cycleMode(avatarYaw = 0.3f)
        assertEquals(CameraMode.FOCUS, cycleRig.mode)
        assertSitSuspended(cycleRig, "cycleMode(ORBIT->FOCUS)")
        cycleRig.cycleMode(avatarYaw = 0.3f)
        assertEquals(CameraMode.FREE_PAN, cycleRig.mode)
        cycleRig.cycleMode(avatarYaw = 0.3f)
        assertEquals(CameraMode.MOUSELOOK, cycleRig.mode)
        cycleRig.cycleMode(avatarYaw = 0.3f)
        assertEquals(CameraMode.ORBIT, cycleRig.mode)
        assertSitSuspended(cycleRig, "cycleMode(MOUSELOOK->ORBIT)")
        assertMatchesFreshOrbitPose(cycleRig, "cycleMode(MOUSELOOK->ORBIT)")
        assertResetRestoresSitPose(cycleRig, "cycleMode")

        // snapToPreset for coupled (BEHIND, SHOULDER) and decoupled (FRONT) presets
        for (preset in listOf(CameraSnapPreset.BEHIND, CameraSnapPreset.SHOULDER, CameraSnapPreset.FRONT)) {
            val presetRig = seatedRig()
            presetRig.snapToPreset(preset, avatarYaw = 0.8f)
            assertSitSuspended(presetRig, "snapToPreset(${preset.name})")
            assertMatchesFreshOrbitPose(presetRig, "snapToPreset(${preset.name})")
            assertResetRestoresSitPose(presetRig, "snapToPreset(${preset.name})")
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
            assertSitSuspended(customRig, "snapToCustomAngle($label)")
            assertMatchesFreshOrbitPose(customRig, "snapToCustomAngle($label)")
            assertResetRestoresSitPose(customRig, "snapToCustomAngle($label)")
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
        assertSitSuspended(bookmarkRig, "applyBookmark")
        assertMatchesFreshOrbitPose(bookmarkRig, "applyBookmark")
        assertResetRestoresSitPose(bookmarkRig, "applyBookmark")

        // focusOn, enterCameraOnlyOrbit, enterCameraOnlyPan suspend sit override before any later return to ORBIT
        val focusRig = seatedRig()
        focusRig.focusOn(Vec3(132f, 129f, 26f), focusDistance = 5.0f)
        assertEquals(CameraMode.FOCUS, focusRig.mode)
        assertSitSuspended(focusRig, "focusOn")
        focusRig.mode = CameraMode.ORBIT
        assertMatchesFreshOrbitPose(focusRig, "focusOn->ORBIT")
        assertResetRestoresSitPose(focusRig, "focusOn")

        val orbitOnlyRig = seatedRig()
        orbitOnlyRig.enterCameraOnlyOrbit()
        assertEquals(CameraMode.FOCUS, orbitOnlyRig.mode)
        assertSitSuspended(orbitOnlyRig, "enterCameraOnlyOrbit")
        orbitOnlyRig.mode = CameraMode.ORBIT
        assertMatchesFreshOrbitPose(orbitOnlyRig, "enterCameraOnlyOrbit->ORBIT")
        assertResetRestoresSitPose(orbitOnlyRig, "enterCameraOnlyOrbit")

        val panOnlyRig = seatedRig()
        panOnlyRig.enterCameraOnlyPan()
        assertEquals(CameraMode.FREE_PAN, panOnlyRig.mode)
        assertSitSuspended(panOnlyRig, "enterCameraOnlyPan")
        panOnlyRig.mode = CameraMode.ORBIT
        assertMatchesFreshOrbitPose(panOnlyRig, "enterCameraOnlyPan->ORBIT")
        assertResetRestoresSitPose(panOnlyRig, "enterCameraOnlyPan")

        // Fresh applySitCamera clears suspension, and clearSitCamera permanently removes sit offsets
        val freshSitRig = seatedRig()
        freshSitRig.orbit(deltaYaw = 0.3f, deltaPitch = 0f)
        assertTrue(freshSitRig.scriptedCameraSuspended)
        freshSitRig.applySitCamera(eyeOffset, atOffset, forceMouselook = false)
        assertFalse(freshSitRig.scriptedCameraSuspended)
        freshSitRig.clearSitCamera()
        assertSitCleared(freshSitRig, "clearSitCamera")
        freshSitRig.resetToDefault(avatarYaw = 0f)
        assertMatchesFreshOrbitPose(freshSitRig, "clearSitCamera->resetToDefault")
    }

    @Test
    fun modeFlowAndFocusTargetFlowReactImmediatelyAndClearOnModeChangeAndReset() {
        val rig = CameraRig()
        assertEquals(CameraMode.ORBIT, rig.modeFlow.value)
        assertNull(rig.focusTargetFlow.value)

        // Two-finger pan immediately updates modeFlow to FREE_PAN
        rig.handleTwoFingerPan(deltaXPx = 24f, deltaYPx = -12f)
        assertEquals(CameraMode.FREE_PAN, rig.modeFlow.value)
        assertTrue(rig.modeFlow.value.isDecoupled)
        assertNull(rig.focusTargetFlow.value)

        // Focusing a named entity updates both modeFlow and focusTargetFlow
        val targetId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
        val focus = CameraFocusTarget(
            fallbackPosition = Vec3(100f, 110f, 25f),
            localId = 77L,
            fullId = targetId,
            displayName = "Maya Chen",
        )
        rig.focusOn(focus)
        assertEquals(CameraMode.FOCUS, rig.modeFlow.value)
        assertEquals(focus, rig.focusTargetFlow.value)

        // Switching to FREE_PAN via two-finger pan clears focusTarget
        rig.handleTwoFingerPan(deltaXPx = 20f, deltaYPx = 0f)
        assertEquals(CameraMode.FREE_PAN, rig.modeFlow.value)
        assertNull(rig.focusTarget)
        assertNull(rig.focusTargetFlow.value)

        // Reset returns to ORBIT and clears focusTarget
        rig.focusOn(focus)
        rig.resetToDefault(avatarYaw = 0.5f)
        assertEquals(CameraMode.ORBIT, rig.modeFlow.value)
        assertFalse(rig.modeFlow.value.isDecoupled)
        assertNull(rig.focusTarget)
        assertNull(rig.focusTargetFlow.value)

        // enterMovementFollow also clears focusTarget
        rig.focusOn(focus)
        rig.enterMovementFollow(avatarYaw = 1.0f)
        assertEquals(CameraMode.ORBIT, rig.modeFlow.value)
        assertNull(rig.focusTarget)
        assertNull(rig.focusTargetFlow.value)
    }

    @Test
    fun liveFocusTargetTracksMovingEntityByLocalIdAndFullIdAndHoldsLastPositionOnDespawn() {
        var fakeNowNanos = 1_000_000_000L
        val scene = SceneStore(clockNanos = { fakeNowNanos })
        val avatarId = UUID.fromString("12345678-1234-1234-1234-1234567890ab")
        val initialPos = Vec3(120f, 128f, 24f)
        scene.putForTest(
            SimObject(
                localId = 501L,
                fullId = avatarId,
                pcode = PCode.AVATAR,
                position = initialPos,
                rotation = Quat.IDENTITY,
                scale = Vec3(0.5f, 0.5f, 1.8f),
                velocity = Vec3(2f, 0f, 0f),
                motionTimestampNanos = fakeNowNanos,
            ),
        )

        val rig = CameraRig()
        rig.focusOn(
            CameraFocusTarget(
                fallbackPosition = initialPos,
                localId = 501L,
                fullId = avatarId,
                displayName = "Maya Chen",
            ),
        )

        // Advance time by 0.5s; interpolatedWorldTransform should advance X from 120 to ~121
        fakeNowNanos += 500_000_000L
        val trackedPos = rig.updateFocusTargetPosition(scene, fakeNowNanos)
        assertNotNull(trackedPos)
        assertTrue("Expected X to advance past 120.5m, got ${trackedPos!!.x}", trackedPos.x > 120.5f)

        val pose = rig.resolveMono(Vec3(100f, 100f, 24f))
        assertEquals(trackedPos.x, pose.center.x, 1e-3f)
        assertEquals(trackedPos.y, pose.center.y, 1e-3f)
        assertEquals(trackedPos.z, pose.center.z, 1e-3f)

        // Despawn entity: camera holds last resolved coordinate without snapping or crashing
        scene.clear()
        val heldPos = rig.updateFocusTargetPosition(scene, fakeNowNanos + 500_000_000L)
        assertEquals(trackedPos, heldPos)
        val heldPose = rig.resolveMono(Vec3(100f, 100f, 24f))
        assertEquals(trackedPos.x, heldPose.center.x, 1e-3f)

        // FullId-only lookup also resolves live entity position
        val vehicleId = UUID.fromString("99999999-8888-7777-6666-555555555555")
        scene.putForTest(
            SimObject(
                localId = 602L,
                fullId = vehicleId,
                pcode = PCode.PRIM,
                position = Vec3(140f, 150f, 25f),
                rotation = Quat.IDENTITY,
                scale = Vec3(2f, 4f, 1.5f),
            ),
        )
        rig.focusOn(
            CameraFocusTarget(
                fallbackPosition = Vec3(135f, 150f, 25f),
                localId = null,
                fullId = vehicleId,
                displayName = "Speeder",
            ),
        )
        val resolvedVehicle = rig.updateFocusTargetPosition(scene, fakeNowNanos)
        assertEquals(Vec3(140f, 150f, 25f), resolvedVehicle)
    }

    @Test
    fun liveFocusTargetRetainsFallbackPositionWhenWorldTransformUnresolved() {
        val fakeNowNanos = 2_000_000_000L
        val scene = SceneStore(clockNanos = { fakeNowNanos })
        val childId = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val fallbackWorldPos = Vec3(128f, 128f, 25f)

        // Child prim whose parentId is missing from SceneStore; its position is parent-local.
        scene.putForTest(
            SimObject(
                localId = 801L,
                fullId = childId,
                pcode = PCode.PRIM,
                position = Vec3(0.5f, -0.25f, 0.1f),
                rotation = Quat.IDENTITY,
                scale = Vec3(1f, 1f, 1f),
                parentId = 9999L,
            ),
        )

        val rig = CameraRig()
        rig.focusOn(
            CameraFocusTarget(
                fallbackPosition = fallbackWorldPos,
                localId = 801L,
                fullId = childId,
                displayName = "Child Prim",
            ),
        )

        val resolved = rig.updateFocusTargetPosition(scene, fakeNowNanos)
        assertEquals(fallbackWorldPos, resolved)
        assertEquals(fallbackWorldPos, rig.focusTarget?.fallbackPosition)
    }

    @Test
    fun liveFocusTargetRejectsRecycledLocalIdWithMismatchedFullId() {
        val fakeNowNanos = 3_000_000_000L
        val scene = SceneStore(clockNanos = { fakeNowNanos })
        val trackedId = UUID.fromString("aaaaaaaa-1111-2222-3333-444444444444")
        val recycledOtherId = UUID.fromString("bbbbbbbb-1111-2222-3333-444444444444")

        // Simulator recycled localId 501 for a different object; original tracked entity now has localId 777.
        scene.putForTest(
            SimObject(
                localId = 501L,
                fullId = recycledOtherId,
                pcode = PCode.PRIM,
                position = Vec3(10f, 10f, 10f),
                rotation = Quat.IDENTITY,
                scale = Vec3(1f, 1f, 1f),
            ),
        )
        scene.putForTest(
            SimObject(
                localId = 777L,
                fullId = trackedId,
                pcode = PCode.AVATAR,
                position = Vec3(160f, 170f, 30f),
                rotation = Quat.IDENTITY,
                scale = Vec3(0.5f, 0.5f, 1.8f),
            ),
        )

        val rig = CameraRig()
        rig.focusOn(
            CameraFocusTarget(
                fallbackPosition = Vec3(150f, 160f, 30f),
                localId = 501L,
                fullId = trackedId,
                displayName = "Tracked Avatar",
            ),
        )

        // Must reject mismatched localId=501 and fall back to fullId lookup at localId=777.
        val resolvedByFullId = rig.updateFocusTargetPosition(scene, fakeNowNanos)
        assertEquals(Vec3(160f, 170f, 30f), resolvedByFullId)

        // Once the tracked entity despawns, recycled localId=501 must still be rejected and last position retained.
        scene.clear()
        scene.putForTest(
            SimObject(
                localId = 501L,
                fullId = recycledOtherId,
                pcode = PCode.PRIM,
                position = Vec3(10f, 10f, 10f),
                rotation = Quat.IDENTITY,
                scale = Vec3(1f, 1f, 1f),
            ),
        )
        val retainedAfterDespawn = rig.updateFocusTargetPosition(scene, fakeNowNanos + 100_000_000L)
        assertEquals(Vec3(160f, 170f, 30f), retainedAfterDespawn)
    }

    @Test
    fun rlvaDistanceLimitsClampFreePanEyeToHeadAndAllowInBoundsPanning() {
        val avatarPos = Vec3(128f, 128f, 25f)
        val eyeHeight = 1.62f
        val head = Vec3(avatarPos.x, avatarPos.y, avatarPos.z + eyeHeight)

        // Large freeOffset under @camdistmax:5 clamps eye-to-head distance to 5m.
        val rig = CameraRig()
        rig.yaw = 0f
        rig.pitch = 0f
        rig.distance = 3f
        rig.mode = CameraMode.FREE_PAN
        rig.freeOffset = Vec3(35f, 12f, 4f)
        rig.applyDistanceLimits(minMeters = null, maxMeters = 5f)

        val maxClamped = rig.resolveMono(avatarPos, eyeHeight)
        val maxDist = (maxClamped.eye - head).length()
        assertEquals("FREE_PAN eye-to-head distance must clamp to maxDistanceLimit", 5f, maxDist, 1e-3f)
        assertTrue("View vector must stay non-degenerate", (maxClamped.center - maxClamped.eye).length() >= 1e-4f)

        // Small pan inside the allowed shell is preserved without clamping.
        rig.freeOffset = Vec3(0.5f, 0.5f, 0.2f)
        rig.distance = 2.5f
        val inBounds = rig.resolveMono(avatarPos, eyeHeight)
        val inBoundsDist = (inBounds.eye - head).length()
        assertTrue("In-bounds FREE_PAN must stay inside maxDistanceLimit (got $inBoundsDist)", inBoundsDist < 5f)
        assertEquals(head.x + 0.5f, inBounds.center.x, 1e-4f)
        assertEquals(head.y + 0.5f, inBounds.center.y, 1e-4f)

        // FREE_PAN placing eye closer than @camdistmin:4 pushes eye out to at least 4m from head.
        rig.applyDistanceLimits(minMeters = 4f, maxMeters = 10f)
        rig.distance = 4f
        rig.yaw = 0f
        rig.pitch = 0f
        // Anchor at head + (3.5, 0, 0) with eye 4m behind anchor -> eye is at head + (-0.5, 0, 0) (0.5m from head).
        rig.freeOffset = Vec3(3.5f, 0f, 0f)
        val minClamped = rig.resolveMono(avatarPos, eyeHeight)
        val minDist = (minClamped.eye - head).length()
        assertEquals("FREE_PAN eye-to-head distance must clamp to minDistanceLimit", 4f, minDist, 1e-3f)
        assertTrue("View vector must stay non-degenerate", (minClamped.center - minClamped.eye).length() >= 1e-4f)
    }

    @Test
    fun rlvaDistanceLimitsClampFocusModeOnDistantTargetAndPreserveNearbyFocus() {
        val avatarPos = Vec3(100f, 100f, 20f)
        val eyeHeight = 1.62f
        val head = Vec3(avatarPos.x, avatarPos.y, avatarPos.z + eyeHeight)
        val distantTarget = Vec3(head.x + 50f, head.y, head.z)

        // Focusing on an object 50m away under @camdistmax:5 keeps eye within 5m of head while looking at target.
        val rig = CameraRig()
        rig.yaw = 0f
        rig.pitch = 0f
        rig.applyDistanceLimits(minMeters = null, maxMeters = 5f)
        rig.focusOn(distantTarget, focusDistance = 4.5f)
        assertEquals(CameraMode.FOCUS, rig.mode)

        val maxClamped = rig.resolveMono(avatarPos, eyeHeight)
        val maxDist = (maxClamped.eye - head).length()
        assertEquals("FOCUS eye-to-head distance must clamp to maxDistanceLimit", 5f, maxDist, 1e-3f)
        assertEquals(distantTarget, maxClamped.center)
        assertTrue("Camera must still look toward distant target", (maxClamped.center - maxClamped.eye).x > 1f)

        // Focusing on a nearby object inside @camdistmax:10 works without distorting eye position.
        val nearbyTarget = Vec3(head.x + 2f, head.y, head.z)
        rig.applyDistanceLimits(minMeters = null, maxMeters = 10f)
        rig.focusOn(nearbyTarget, focusDistance = 3f)
        val nearbyPose = rig.resolveMono(avatarPos, eyeHeight)
        assertEquals(nearbyTarget, nearbyPose.center)
        assertEquals(1f, (nearbyPose.eye - head).length(), 1e-3f)

        // Under @camdistmin:4, focusing so eye lands near head pushes eye out to 4m from head.
        rig.applyDistanceLimits(minMeters = 4f, maxMeters = 12f)
        rig.yaw = 0f
        rig.pitch = 0f
        val closeTarget = Vec3(head.x + 4.5f, head.y, head.z)
        rig.focusOn(closeTarget, focusDistance = 4.5f)
        // Unclamped eye = closeTarget - (4.5, 0, 0) = head (0m from head); fallback dir pushes eye to -X at 4m.
        val minClamped = rig.resolveMono(avatarPos, eyeHeight)
        val minDist = (minClamped.eye - head).length()
        assertEquals("FOCUS eye-to-head distance must clamp to minDistanceLimit", 4f, minDist, 1e-3f)
        assertEquals(closeTarget, minClamped.center)
        assertTrue("View vector must stay non-degenerate", (minClamped.center - minClamped.eye).length() >= 1e-4f)
    }

    @Test
    fun rlvaDistanceLimitsClampScriptedSitCameraAndDisplacedFollowCamRelativeToHead() {
        val avatarPos = Vec3(128f, 128f, 25f)
        val eyeHeight = 1.62f
        val head = Vec3(avatarPos.x, avatarPos.y, avatarPos.z + eyeHeight)

        // 1. Scripted sit camera 20m away under @camdistmax:4 clamps eye to 4m from head.
        val sitRig = CameraRig()
        sitRig.applyDistanceLimits(minMeters = 2f, maxMeters = 4f)
        sitRig.applySitCamera(
            eyeOffset = Vec3(20f, 0f, 1.62f),
            atOffset = Vec3(0f, 0f, 1.62f),
            forceMouselook = false,
        )
        sitRig.updateSitFrame(origin = avatarPos, rotation = Quat.aroundZ((PI / 2.0).toFloat()))
        val sitMaxPose = sitRig.resolveMono(avatarPos, eyeHeight)
        assertEquals("Sit camera eye-to-head distance must clamp to maxDistanceLimit", 4f, (sitMaxPose.eye - head).length(), 1e-3f)
        assertTrue("Sit camera view vector must be non-degenerate", (sitMaxPose.center - sitMaxPose.eye).length() >= 1e-4f)

        // Scripted sit camera 0.5m from head under @camdistmin:3 pushes eye out to 3m from head.
        sitRig.applyDistanceLimits(minMeters = 3f, maxMeters = 10f)
        sitRig.applySitCamera(
            eyeOffset = Vec3(0.5f, 0f, 1.62f),
            atOffset = Vec3(5f, 0f, 1.62f),
            forceMouselook = false,
        )
        sitRig.updateSitFrame(origin = avatarPos, rotation = Quat.IDENTITY)
        val sitMinPose = sitRig.resolveMono(avatarPos, eyeHeight)
        assertEquals("Sit camera eye-to-head distance must clamp to minDistanceLimit", 3f, (sitMinPose.eye - head).length(), 1e-3f)
        assertTrue("Sit camera view vector must be non-degenerate", (sitMinPose.center - sitMinPose.eye).length() >= 1e-4f)

        // 2. FollowCam with displaced focus (30m away) under @camdistmax:5 clamps eye to 5m from head.
        val followRig = CameraRig()
        followRig.applyDistanceLimits(minMeters = 2f, maxMeters = 5f)
        followRig.applyFollowCam(
            FollowCamParams(
                sourceObjectId = UUID.randomUUID(),
                active = true,
                distance = 4f,
                pitchDegrees = 0f,
                focusOffset = Vec3(30f, 0f, 0f),
                positionLag = 0f,
                focusLag = 0f,
                positionThreshold = 0f,
                focusThreshold = 0f,
            ),
        )
        followRig.stepFollowCam(0.016f, avatarPos, eyeHeight, avatarHeadingRad = 0f)
        val followMaxPose = followRig.resolveMono(avatarPos, eyeHeight)
        assertEquals("FollowCam eye-to-head distance must clamp to maxDistanceLimit", 5f, (followMaxPose.eye - head).length(), 1e-3f)
        assertTrue("FollowCam view vector must be non-degenerate", (followMaxPose.center - followMaxPose.eye).length() >= 1e-4f)

        // FollowCam with locked explicit position inside @camdistmin:4 pushes eye out to 4m from head.
        val lockedFollowRig = CameraRig()
        lockedFollowRig.applyDistanceLimits(minMeters = 4f, maxMeters = 12f)
        lockedFollowRig.applyFollowCam(
            FollowCamParams(
                sourceObjectId = UUID.randomUUID(),
                active = true,
                explicitPosition = head + Vec3(0.5f, 0f, 0f),
                explicitPositionSeq = 1L,
                explicitFocus = head + Vec3(10f, 0f, 0f),
                explicitFocusSeq = 1L,
                positionLocked = true,
                focusLocked = true,
            ),
        )
        lockedFollowRig.stepFollowCam(0.016f, avatarPos, eyeHeight, avatarHeadingRad = 0f)
        val followMinPose = lockedFollowRig.resolveMono(avatarPos, eyeHeight)
        assertEquals("FollowCam eye-to-head distance must clamp to minDistanceLimit", 4f, (followMinPose.eye - head).length(), 1e-3f)
        assertTrue("FollowCam view vector must be non-degenerate", (followMinPose.center - followMinPose.eye).length() >= 1e-4f)
    }

    @Test
    fun panBoundsFreeOffsetUnderMaxDistanceLimitAndResolveMonoGuardsDegenerateViewsAndStereo() {
        val avatarPos = Vec3(128f, 128f, 25f)
        val eyeHeight = 1.62f
        val head = Vec3(avatarPos.x, avatarPos.y, avatarPos.z + eyeHeight)

        // Repeated pan() gestures under @camdistmax:5 cap freeOffset.length() to effectiveMaxDistance() + distance.
        val rig = CameraRig()
        rig.yaw = 0f
        rig.pitch = 0f
        rig.distance = 3f
        rig.applyDistanceLimits(minMeters = null, maxMeters = 5f)
        repeat(50) { rig.pan(deltaRight = 2f, deltaUp = 1f) }
        val expectedCap = rig.effectiveMaxDistance() + rig.distance
        assertTrue(
            "freeOffset length (${rig.freeOffset.length()}) must be capped at $expectedCap under maxDistanceLimit",
            rig.freeOffset.length() <= expectedCap + 1e-3f,
        )
        val pannedPose = rig.resolveMono(avatarPos, eyeHeight)
        assertTrue(
            "Resolved eye-to-head distance (${(pannedPose.eye - head).length()}) must respect maxDistanceLimit",
            (pannedPose.eye - head).length() <= 5f + 1e-3f,
        )

        // Unrestricted panning (maxDistanceLimit == null) allows arbitrary freeOffset growth.
        val unrestricted = CameraRig()
        unrestricted.distance = 3f
        repeat(50) { unrestricted.pan(deltaRight = 2f, deltaUp = 0f) }
        assertTrue("Unrestricted pan must remain unconstrained", unrestricted.freeOffset.length() > 50f)

        // Degenerate view guard: clamping eye directly onto focus target repairs center so eye != center.
        val degenerateRig = CameraRig()
        degenerateRig.yaw = 0f
        degenerateRig.pitch = 0f
        degenerateRig.applyDistanceLimits(minMeters = null, maxMeters = 5f)
        // Target is at head + (-5, 0, 0); with yaw=0, pitch=0, distance=5, unclamped eye is at head + (-10, 0, 0).
        // Clamping eye to 5m from head projects clampedEye onto head + (-5, 0, 0) == target (center).
        val targetOnClampSphere = Vec3(head.x - 5f, head.y, head.z)
        degenerateRig.focusOn(targetOnClampSphere, focusDistance = 5f)
        val repairedPose = degenerateRig.resolveMono(avatarPos, eyeHeight)
        assertEquals(5f, (repairedPose.eye - head).length(), 1e-3f)
        assertTrue(
            "resolveMono must repair degenerate eye == center after clamping",
            (repairedPose.center - repairedPose.eye).length() >= 0.5f,
        )
        assertTrue(repairedPose.eye.x.isFinite() && repairedPose.center.x.isFinite())

        // Stereo derivation flows through resolveMono cleanly without NaN or zero-length view vectors.
        val (leftEye, rightEye) = degenerateRig.resolveStereoEyes(avatarPos, eyeHeight)
        assertTrue(leftEye.eye.x.isFinite() && leftEye.center.x.isFinite())
        assertTrue(rightEye.eye.x.isFinite() && rightEye.center.x.isFinite())
        assertTrue((leftEye.center - leftEye.eye).length() > 0.5f)
        assertTrue((rightEye.center - rightEye.eye).length() > 0.5f)

        // MOUSELOOK is never clamped by clampPoseToHeadDistanceLimits (eye stays fixed at head + stereo.headOffset).
        val mlRig = CameraRig()
        mlRig.stereo = app.linkpoint.core.scene.StereoConfig(enabled = true, headOffset = Vec3(0.2f, 0f, 0.1f))
        mlRig.applyDistanceLimits(minMeters = null, maxMeters = 0f)
        assertEquals(CameraMode.MOUSELOOK, mlRig.mode)
        val mlPose = mlRig.resolveMono(avatarPos, eyeHeight)
        assertEquals(head.x + 0.2f, mlPose.eye.x, 1e-4f)
        assertEquals(head.y, mlPose.eye.y, 1e-4f)
        assertEquals(head.z + 0.1f, mlPose.eye.z, 1e-4f)
    }

    @Test
    fun disableCameraConstraintsExpandsZoomAndBookmarksTo496mAndReclampsOnDisable() {
        val rig = CameraRig()
        val avatarPos = Vec3(128f, 128f, 25f)

        // Default mode clamps zoom to 64m.
        assertFalse(rig.disableCameraConstraints)
        assertEquals(CameraRig.MAX_DISTANCE, rig.effectiveMaxDistance(), 1e-4f)
        rig.zoom(600f)
        assertEquals(CameraRig.MAX_DISTANCE, rig.distance, 1e-4f)

        // Enabling unconstrained mode allows zooming up to 496m.
        rig.setDisableCameraConstraints(true)
        assertTrue(rig.disableCameraConstraints)
        assertEquals(CameraRig.UNCONSTRAINED_MAX_DISTANCE, rig.effectiveMaxDistance(), 1e-4f)
        rig.zoom(600f)
        assertEquals(CameraRig.UNCONSTRAINED_MAX_DISTANCE, rig.distance, 1e-4f)

        // Custom snap angle capture/parse/restore preserves wide distances up to 496m.
        rig.yaw = 0.75f
        rig.pitch = 0.35f
        val wideAngle = rig.captureCustomAngle(avatarYaw = 0.25f)
        assertEquals(CameraRig.UNCONSTRAINED_MAX_DISTANCE, wideAngle.distanceMeters, 1e-4f)
        val parsedAngle = CameraSnapAngle.parse(wideAngle.serialize())
        assertNotNull(parsedAngle)
        assertEquals(CameraRig.UNCONSTRAINED_MAX_DISTANCE, parsedAngle!!.distanceMeters, 1e-4f)
        rig.distance = 10f
        rig.snapToCustomAngle(parsedAngle, avatarYaw = 0.25f)
        assertEquals(CameraRig.UNCONSTRAINED_MAX_DISTANCE, rig.distance, 1e-4f)

        // Bookmark codec & applyBookmark preserve wide distances up to 496m when unconstrained.
        val wideBookmark = CameraBookmark(
            id = "wide-shot",
            name = "Wide Shot",
            yaw = 1.1f,
            pitch = 0.4f,
            distance = 320f,
            mode = CameraMode.FOCUS,
        )
        val decoded = CameraBookmarkCodec.decode(CameraBookmarkCodec.encode(listOf(wideBookmark)))
        assertEquals(1, decoded.size)
        assertEquals(320f, decoded[0].distance, 1e-4f)
        rig.applyBookmark(decoded[0])
        assertEquals(320f, rig.distance, 1e-4f)

        // Disabling unconstrained mode immediately pulls distance back to 64m without corrupting look vectors.
        val yawBefore = rig.yaw
        val pitchBefore = rig.pitch
        rig.setDisableCameraConstraints(false)
        assertFalse(rig.disableCameraConstraints)
        assertEquals(CameraRig.MAX_DISTANCE, rig.distance, 1e-4f)
        assertEquals(yawBefore, rig.yaw, 1e-5f)
        assertEquals(pitchBefore, rig.pitch, 1e-5f)
        val clampedPose = rig.resolveMono(avatarPos)
        assertTrue(clampedPose.eye.x.isFinite() && clampedPose.center.x.isFinite())
        assertTrue((clampedPose.center - clampedPose.eye).length() > 1f)
    }

    @Test
    fun disableCameraConstraintsBypassesConstraintPlaneInMonoAndStereoAndCopiesAcrossRigs() {
        val avatarPos = Vec3(128f, 128f, 25f)
        val rig = CameraRig()
        rig.yaw = 0f
        rig.pitch = 0f
        rig.distance = 10f
        // Plane x >= 125 (nx=1, ny=0, nz=0, d=-125); unconstrained eye is at x = 118.
        rig.applyCameraConstraint(Vec4(1f, 0f, 0f, -125f))

        // With constraints active, both mono and stereo eyes are clamped to x >= 125.
        val constrainedMono = rig.resolveMono(avatarPos)
        assertEquals(125f, constrainedMono.eye.x, 1e-4f)
        val (constrainedLeft, constrainedRight) = rig.resolveStereoEyes(avatarPos)
        assertTrue(constrainedLeft.eye.x >= 125f - 1e-4f)
        assertTrue(constrainedRight.eye.x >= 125f - 1e-4f)

        // With disableCameraConstraints enabled, mono and stereo bypass the simulator constraint plane.
        rig.setDisableCameraConstraints(true)
        val unconstrainedMono = rig.resolveMono(avatarPos)
        assertEquals(118f, unconstrainedMono.eye.x, 1e-4f)
        val (unconstrainedLeft, unconstrainedRight) = rig.resolveStereoEyes(avatarPos)
        assertEquals(118f, unconstrainedLeft.eye.x, 1e-3f)
        assertEquals(118f, unconstrainedRight.eye.x, 1e-3f)

        // copyFrom preserves disableCameraConstraints across engine swap.
        val copied = CameraRig()
        assertFalse(copied.disableCameraConstraints)
        copied.copyFrom(rig)
        assertTrue(copied.disableCameraConstraints)
        assertEquals(118f, copied.resolveMono(avatarPos).eye.x, 1e-4f)
    }

    @Test
    fun disableCameraConstraintsStillEnforcesActiveRlvaDistanceLimits() {
        val avatarPos = Vec3(128f, 128f, 25f)
        val eyeHeight = 1.62f
        val head = Vec3(avatarPos.x, avatarPos.y, avatarPos.z + eyeHeight)
        val rig = CameraRig()
        rig.setDisableCameraConstraints(true)
        rig.zoom(200f)
        assertEquals(207.5f, rig.distance, 1e-4f)

        // Active RLVa @camdistmax:12 overrides unconstrained mode immediately and blocks further zoom/bookmarks.
        rig.applyDistanceLimits(minMeters = null, maxMeters = 12f)
        assertEquals(12f, rig.effectiveMaxDistance(), 1e-4f)
        assertEquals(12f, rig.distance, 1e-4f)
        rig.zoom(300f)
        assertEquals(12f, rig.distance, 1e-4f)
        rig.applyBookmark(CameraBookmark(id = "far", name = "Far", yaw = 0f, pitch = 0.2f, distance = 250f))
        assertEquals(12f, rig.distance, 1e-4f)
        val clampedPose = rig.resolveMono(avatarPos, eyeHeight)
        assertTrue((clampedPose.eye - head).length() <= 12f + 1e-3f)

        // Active RLVa @camdistmax:0 still forces mouselook even when disableCameraConstraints is true.
        rig.applyDistanceLimits(minMeters = null, maxMeters = 0f)
        assertTrue(rig.isMouselookForced())
        assertEquals(CameraMode.MOUSELOOK, rig.mode)

        // Active RLVa @camdistmin:10 without maxDistanceLimit still enforces 10m floor while allowing 496m ceiling.
        rig.applyDistanceLimits(minMeters = 10f, maxMeters = null)
        assertEquals(CameraMode.ORBIT, rig.mode)
        assertEquals(10f, rig.effectiveMinDistance(), 1e-4f)
        assertEquals(CameraRig.UNCONSTRAINED_MAX_DISTANCE, rig.effectiveMaxDistance(), 1e-4f)
        rig.zoom(500f)
        assertEquals(CameraRig.UNCONSTRAINED_MAX_DISTANCE, rig.distance, 1e-4f)
        val farPose = rig.resolveMono(avatarPos, eyeHeight)
        assertEquals(CameraRig.UNCONSTRAINED_MAX_DISTANCE, (farPose.eye - head).length(), 1e-2f)
    }

    @Test
    fun selectModeTransitionsCleanlyAcrossAllModesAndRestoresOrbitDistanceFromMouselook() {
        val rig = CameraRig()
        val avatarYaw = 0.9f

        // Start in FOCUS with an explicit target and non-zero offsets.
        rig.focusOn(Vec3(140f, 132f, 27f), focusDistance = 2.0f)
        rig.freeOffset = Vec3(3f, -2f, 1f)
        assertEquals(CameraMode.FOCUS, rig.mode)
        assertNotNull(rig.focusTarget)

        // Transition to MOUSELOOK: clears focusTarget, freeOffset, lockedYawOffset, aligns yaw.
        rig.selectMode(CameraMode.MOUSELOOK, avatarYaw = avatarYaw)
        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        assertEquals(CameraMode.MOUSELOOK, rig.modeFlow.value)
        assertNull(rig.focusTarget)
        assertEquals(Vec3.ZERO, rig.freeOffset)
        assertEquals(0f, rig.lockedYawOffset, 1e-5f)
        assertEquals(avatarYaw, rig.yaw, 1e-4f)

        // Re-selecting MOUSELOOK is idempotent: stays in MOUSELOOK and preserves user aim yaw.
        rig.yaw = 1.4f
        rig.selectMode(CameraMode.MOUSELOOK, avatarYaw = avatarYaw)
        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        assertEquals(1.4f, rig.yaw, 1e-4f)

        // Exiting MOUSELOOK to ORBIT restores safe orbit distance >= 4.5f and aligns yaw.
        rig.distance = 1.2f
        rig.selectMode(CameraMode.ORBIT, avatarYaw = avatarYaw)
        assertEquals(CameraMode.ORBIT, rig.mode)
        assertEquals(CameraMode.ORBIT, rig.modeFlow.value)
        assertEquals(avatarYaw, rig.yaw, 1e-4f)
        assertEquals(0f, rig.lockedYawOffset, 1e-5f)
        assertTrue("Leaving MOUSELOOK must restore orbit distance >= 4.5m", rig.distance >= 4.5f)

        // Exiting MOUSELOOK to FREE_PAN also restores safe orbit distance and clears offsets.
        rig.selectMode(CameraMode.MOUSELOOK, avatarYaw = avatarYaw)
        rig.distance = 0.8f
        rig.selectMode(CameraMode.FREE_PAN, avatarYaw = avatarYaw)
        assertEquals(CameraMode.FREE_PAN, rig.mode)
        assertEquals(CameraMode.FREE_PAN, rig.modeFlow.value)
        assertEquals(Vec3.ZERO, rig.freeOffset)
        assertTrue("Leaving MOUSELOOK to FREE_PAN must restore distance >= 4.5m", rig.distance >= 4.5f)

        // Re-selecting FREE_PAN preserves active pan offset (idempotent).
        rig.freeOffset = Vec3(2f, 1f, 0f)
        rig.selectMode(CameraMode.FREE_PAN, avatarYaw = avatarYaw)
        assertEquals(CameraMode.FREE_PAN, rig.mode)
        assertEquals(Vec3(2f, 1f, 0f), rig.freeOffset)

        // Transitioning to FOCUS clears freeOffset and lockedYawOffset.
        rig.selectMode(CameraMode.FOCUS, avatarYaw = avatarYaw)
        assertEquals(CameraMode.FOCUS, rig.mode)
        assertEquals(CameraMode.FOCUS, rig.modeFlow.value)
        assertNull(rig.focusTarget)
        assertEquals(Vec3.ZERO, rig.freeOffset)
        assertEquals(0f, rig.lockedYawOffset, 1e-5f)
    }

    @Test
    fun selectModeMouselookAfterSnapPresetAndGyroDeltaHasZeroSteeringDrift() {
        val avatarYaw = 0.65f
        val rig = CameraRig()

        // Apply SHOULDER snap preset (leaves lockedYawOffset = 0.24f) and handheld gyro delta.
        rig.snapToPreset(CameraSnapPreset.SHOULDER, avatarYaw = avatarYaw)
        assertEquals(CameraSnapPreset.SHOULDER.yawOffsetRad, rig.lockedYawOffset, 1e-5f)

        rig.beginGyroViewfinder()
        rig.applyGyroViewfinderDelta(deltaYawRad = 0.35f, deltaPitchRad = 0.12f, deltaRollDeg = 5f, applyRoll = true)

        // Enter Mouselook via unified selectMode.
        rig.selectMode(CameraMode.MOUSELOOK, avatarYaw = avatarYaw)
        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        assertEquals(0f, rig.lockedYawOffset, 1e-5f)
        assertEquals(Vec3.ZERO, rig.freeOffset)
        assertEquals(avatarYaw, rig.yaw, 1e-4f)

        // Zero-delta gyro tick must preserve the re-anchored yaw without snapping back to pre-mouselook angle.
        rig.applyGyroViewfinderDelta(deltaYawRad = 0f, deltaPitchRad = 0f, deltaRollDeg = 0f, applyRoll = true)
        assertEquals(avatarYaw, rig.yaw, 1e-4f)

        // Steering in Mouselook matches crosshair yaw with zero heading drift.
        val step = CameraRig.resolveMovementStep(
            mode = rig.mode,
            cameraYaw = rig.yaw,
            lockedYawOffset = rig.lockedYawOffset,
            currentAvatarYaw = avatarYaw,
            lastDispatchedAvatarYaw = avatarYaw,
            hasMovementInput = true,
            explicitTurn = 0,
            stateChanged = true,
            moveRefreshDue = true,
            autoPilotIdle = true,
            cameraTurnPulseActive = false,
        )
        assertEquals(rig.yaw, step.avatarYaw, 1e-4f)
    }

    @Test
    fun selectModeOrbitSuspendsActiveFollowCamAndSitCameraUntilReset() {
        val avatarPos = Vec3(128f, 128f, 25f)
        val eyeHeight = 1.62f

        // 1. Active FollowCam
        val followRig = CameraRig()
        followRig.applyFollowCam(
            FollowCamParams(
                sourceObjectId = UUID.randomUUID(),
                active = true,
                explicitPosition = Vec3(145f, 128f, 28f),
                explicitPositionSeq = 1L,
                explicitFocus = Vec3(128f, 128f, 26f),
                explicitFocusSeq = 1L,
                positionLocked = true,
                focusLocked = true,
            ),
        )
        followRig.stepFollowCam(0.016f, avatarPos, eyeHeight, avatarHeadingRad = 0f)
        assertEquals(145f, followRig.resolveMono(avatarPos, eyeHeight).eye.x, 1e-2f)

        followRig.selectMode(CameraMode.ORBIT, avatarYaw = 0f)
        assertEquals(CameraMode.ORBIT, followRig.mode)
        assertTrue(
            "Manual Follow must suspend scripted FollowCam instead of snapping back",
            followRig.resolveMono(avatarPos, eyeHeight).eye.x < avatarPos.x,
        )

        // Explicit reset restores FollowCam.
        followRig.resetToDefault(avatarYaw = 0f)
        followRig.stepFollowCam(0.016f, avatarPos, eyeHeight, avatarHeadingRad = 0f)
        assertEquals(145f, followRig.resolveMono(avatarPos, eyeHeight).eye.x, 1e-2f)

        // 2. Active sit camera
        val sitRig = CameraRig()
        sitRig.applySitCamera(
            eyeOffset = Vec3(10f, 0f, 1.62f),
            atOffset = Vec3(0f, 0f, 1.62f),
            forceMouselook = false,
        )
        sitRig.updateSitFrame(origin = avatarPos, rotation = Quat.IDENTITY)
        assertEquals(138f, sitRig.resolveMono(avatarPos, eyeHeight).eye.x, 1e-2f)

        sitRig.selectMode(CameraMode.ORBIT, avatarYaw = 0f)
        assertEquals(CameraMode.ORBIT, sitRig.mode)
        assertTrue(
            "Manual Follow must suspend scripted sit camera",
            sitRig.resolveMono(avatarPos, eyeHeight).eye.x < avatarPos.x,
        )
    }

    @Test
    fun selectModeEnforcesRlvaRestrictionsAndKeepsModeFlowSynchronized() {
        val rig = CameraRig()

        // @camunlock=n blocks FOCUS and FREE_PAN.
        rig.applyDistanceLimits(minMeters = null, maxMeters = null, allowCameraUnlock = false)
        rig.selectMode(CameraMode.FOCUS, avatarYaw = 0.3f)
        assertEquals(CameraMode.ORBIT, rig.mode)
        assertEquals(CameraMode.ORBIT, rig.modeFlow.value)

        rig.selectMode(CameraMode.FREE_PAN, avatarYaw = 0.3f)
        assertEquals(CameraMode.ORBIT, rig.mode)
        assertEquals(CameraMode.ORBIT, rig.modeFlow.value)

        // @camdistmin > MIN_DISTANCE blocks MOUSELOOK.
        rig.applyDistanceLimits(minMeters = 3f, maxMeters = null, allowCameraUnlock = true)
        rig.selectMode(CameraMode.MOUSELOOK, avatarYaw = 0.3f)
        assertEquals(CameraMode.ORBIT, rig.mode)
        assertEquals(CameraMode.ORBIT, rig.modeFlow.value)

        // @camdistmax = 0 forces MOUSELOOK and rejects leaving it.
        rig.applyDistanceLimits(minMeters = null, maxMeters = 0f, allowCameraUnlock = true)
        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        assertEquals(CameraMode.MOUSELOOK, rig.modeFlow.value)

        rig.selectMode(CameraMode.ORBIT, avatarYaw = 0.3f)
        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        assertEquals(CameraMode.MOUSELOOK, rig.modeFlow.value)

        rig.selectMode(CameraMode.FOCUS, avatarYaw = 0.3f)
        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        assertEquals(CameraMode.MOUSELOOK, rig.modeFlow.value)
    }

    @Test
    fun handleTouchDragAppliesLookPreferencesAcrossOrbitFocusMouselookAndLeavesFreePanUninverted() {
        for (targetMode in listOf(CameraMode.ORBIT, CameraMode.FOCUS, CameraMode.MOUSELOOK)) {
            val baseRig = CameraRig().apply {
                mode = targetMode
                yaw = 0f
                pitch = 0.2f
            }
            val scaledRig = CameraRig().apply {
                mode = targetMode
                yaw = 0f
                pitch = 0.2f
                lookPreferences = CameraLookPreferences(sensitivity = 2.0f, invertX = false, invertY = false)
            }
            val invertedRig = CameraRig().apply {
                mode = targetMode
                yaw = 0f
                pitch = 0.2f
                lookPreferences = CameraLookPreferences(sensitivity = 1.5f, invertX = true, invertY = true)
            }

            baseRig.handleTouchDrag(deltaXPx = 40f, deltaYPx = 25f)
            scaledRig.handleTouchDrag(deltaXPx = 40f, deltaYPx = 25f)
            invertedRig.handleTouchDrag(deltaXPx = 40f, deltaYPx = 25f)

            val baseYawDelta = baseRig.yaw
            val basePitchDelta = baseRig.pitch - 0.2f
            assertTrue("Expected non-zero yaw delta in $targetMode", abs(baseYawDelta) > 1e-4f)
            assertTrue("Expected non-zero pitch delta in $targetMode", abs(basePitchDelta) > 1e-4f)

            assertEquals("Sensitivity 2x should double yaw delta in $targetMode", baseYawDelta * 2.0f, scaledRig.yaw, 1e-4f)
            assertEquals("Sensitivity 2x should double pitch delta in $targetMode", basePitchDelta * 2.0f, scaledRig.pitch - 0.2f, 1e-4f)

            assertEquals("invertX + 1.5x should invert and scale yaw in $targetMode", -baseYawDelta * 1.5f, invertedRig.yaw, 1e-4f)
            assertEquals("invertY + 1.5x should invert and scale pitch in $targetMode", -basePitchDelta * 1.5f, invertedRig.pitch - 0.2f, 1e-4f)
        }

        // FREE_PAN must remain uninverted and unscaled by lookPreferences.
        val normalFreePan = CameraRig().apply {
            mode = CameraMode.FREE_PAN
            yaw = 0f
            pitch = 0.2f
            distance = 6f
        }
        val invertedFreePan = CameraRig().apply {
            mode = CameraMode.FREE_PAN
            yaw = 0f
            pitch = 0.2f
            distance = 6f
            lookPreferences = CameraLookPreferences(sensitivity = 2.5f, invertX = true, invertY = true)
        }
        normalFreePan.handleTouchDrag(deltaXPx = 50f, deltaYPx = -30f)
        invertedFreePan.handleTouchDrag(deltaXPx = 50f, deltaYPx = -30f)
        assertEquals(normalFreePan.freeOffset.x, invertedFreePan.freeOffset.x, 1e-5f)
        assertEquals(normalFreePan.freeOffset.y, invertedFreePan.freeOffset.y, 1e-5f)
        assertEquals(normalFreePan.freeOffset.z, invertedFreePan.freeOffset.z, 1e-5f)

        // Two-finger pan must also remain uninverted and unscaled by lookPreferences.
        val normalTwoFinger = CameraRig().apply { distance = 6f }
        val invertedTwoFinger = CameraRig().apply {
            distance = 6f
            lookPreferences = CameraLookPreferences(sensitivity = 2.5f, invertX = true, invertY = true)
        }
        normalTwoFinger.handleTwoFingerPan(deltaXPx = 50f, deltaYPx = -30f)
        invertedTwoFinger.handleTwoFingerPan(deltaXPx = 50f, deltaYPx = -30f)
        assertEquals(normalTwoFinger.freeOffset.x, invertedTwoFinger.freeOffset.x, 1e-5f)
        assertEquals(normalTwoFinger.freeOffset.y, invertedTwoFinger.freeOffset.y, 1e-5f)
        assertEquals(normalTwoFinger.freeOffset.z, invertedTwoFinger.freeOffset.z, 1e-5f)
    }

    @Test
    fun handleTouchDragClampsNonFiniteAndNonPositiveSensitivity() {
        val defaultRig = CameraRig().apply {
            yaw = 0f
            pitch = 0.2f
        }
        defaultRig.handleTouchDrag(deltaXPx = 40f, deltaYPx = 20f)

        for (badSensitivity in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            val rig = CameraRig().apply {
                yaw = 0f
                pitch = 0.2f
                lookPreferences = CameraLookPreferences(sensitivity = badSensitivity)
            }
            rig.handleTouchDrag(deltaXPx = 40f, deltaYPx = 20f)
            assertEquals("Non-finite sensitivity ($badSensitivity) must fall back to 1.0x", defaultRig.yaw, rig.yaw, 1e-5f)
            assertEquals("Non-finite sensitivity ($badSensitivity) must fall back to 1.0x", defaultRig.pitch, rig.pitch, 1e-5f)
        }

        for (nonPositive in listOf(0f, -1.5f)) {
            val rig = CameraRig().apply {
                yaw = 0f
                pitch = 0.2f
                lookPreferences = CameraLookPreferences(sensitivity = nonPositive)
            }
            rig.handleTouchDrag(deltaXPx = 40f, deltaYPx = 20f)
            assertEquals(
                "Non-positive sensitivity ($nonPositive) must clamp to MIN_SENSITIVITY",
                defaultRig.yaw * CameraLookPreferences.MIN_SENSITIVITY,
                rig.yaw,
                1e-5f,
            )
            assertEquals(
                "Non-positive sensitivity ($nonPositive) must clamp to MIN_SENSITIVITY",
                0.2f + (defaultRig.pitch - 0.2f) * CameraLookPreferences.MIN_SENSITIVITY,
                rig.pitch,
                1e-5f,
            )
        }

        // Non-finite drag deltas must be ignored safely.
        val nanDeltaRig = CameraRig().apply {
            yaw = 0.3f
            pitch = 0.2f
        }
        nanDeltaRig.handleTouchDrag(Float.NaN, 10f)
        nanDeltaRig.handleTouchDrag(10f, Float.POSITIVE_INFINITY)
        assertEquals(0.3f, nanDeltaRig.yaw, 1e-5f)
        assertEquals(0.2f, nanDeltaRig.pitch, 1e-5f)
    }
}
