package app.linkpoint.core

import app.linkpoint.core.scene.CameraBookmark
import app.linkpoint.core.scene.CameraFocusTarget
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.CameraSnapAngle
import app.linkpoint.core.scene.CameraSnapPreset
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.tools.RlvaEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * Verifies RLVa `@camunlock=n` query semantics in [RlvaEngine] and enforcement across all
 * decoupling entry points, live reconciliation, mouselook precedence, and backend-swap copy in
 * [CameraRig].
 */
class RlvaCamUnlockTest {

    @Test
    fun rlvaEngineCanUnlockCameraLifecycleAndDisabledBypass() {
        val rlva = RlvaEngine(enabled = true)
        val objA = UUID.randomUUID()
        val objB = UUID.randomUUID()

        assertTrue(rlva.canUnlockCamera())

        // @camunlock=n restricts camera unlocking.
        val _ = rlva.processCommand(objA, "Collar", "@camunlock=n")
        assertFalse(rlva.canUnlockCamera())

        // @camunlock=y removes the restriction for objA.
        val _ = rlva.processCommand(objA, "Collar", "@camunlock=y")
        assertTrue(rlva.canUnlockCamera())

        // @camunlock=add restricts; @camunlock=rem removes.
        val _ = rlva.processCommand(objA, "Collar", "@camunlock=add")
        assertFalse(rlva.canUnlockCamera())
        val _ = rlva.processCommand(objA, "Collar", "@camunlock=rem")
        assertTrue(rlva.canUnlockCamera())

        // @clear clears restrictions for the issuing object.
        val _ = rlva.processCommand(objA, "Collar", "@camunlock=n")
        assertFalse(rlva.canUnlockCamera())
        val _ = rlva.processCommand(objA, "Collar", "@clear")
        assertTrue(rlva.canUnlockCamera())

        // Multiple objects: releasing one leaves the other active until released or cleared.
        val _ = rlva.processCommand(objA, "Collar", "@camunlock=n")
        val _ = rlva.processCommand(objB, "Blindfold", "@camunlock=add")
        assertFalse(rlva.canUnlockCamera())
        rlva.releaseObject(objA)
        assertFalse(rlva.canUnlockCamera())
        rlva.releaseObject(objB)
        assertTrue(rlva.canUnlockCamera())

        // clearAll immediately restores canUnlockCamera().
        val _ = rlva.processCommand(objA, "Collar", "@camunlock=n")
        assertFalse(rlva.canUnlockCamera())
        rlva.clearAll()
        assertTrue(rlva.canUnlockCamera())

        // Disabled RLVa engine always reports canUnlockCamera() == true even when restrictions exist.
        val _ = rlva.processCommand(objA, "Collar", "@camunlock=n")
        assertFalse(rlva.canUnlockCamera())
        rlva.enabled = false
        assertTrue(rlva.canUnlockCamera())
        rlva.enabled = true
        assertFalse(rlva.canUnlockCamera())
    }

    @Test
    fun cameraRigBlocksAllDecouplingEntryPointsWhenCameraUnlockDisallowed() {
        val rig = CameraRig()
        assertTrue(rig.cameraUnlockAllowed)
        rig.applyDistanceLimits(minMeters = null, maxMeters = null, allowCameraUnlock = false)
        assertFalse(rig.cameraUnlockAllowed)
        assertEquals(CameraMode.ORBIT, rig.mode)

        // Direct mode setter rejects FOCUS and FREE_PAN while staying coupled.
        rig.mode = CameraMode.FOCUS
        assertEquals(CameraMode.ORBIT, rig.mode)
        rig.mode = CameraMode.FREE_PAN
        assertEquals(CameraMode.ORBIT, rig.mode)

        // pan and two-finger pan cannot enter FREE_PAN or accumulate freeOffset.
        rig.pan(deltaRight = 2.5f, deltaUp = 1.0f)
        assertEquals(CameraMode.ORBIT, rig.mode)
        assertEquals(Vec3.ZERO, rig.freeOffset)
        rig.handleTwoFingerPan(deltaXPx = 120f, deltaYPx = -80f)
        assertEquals(CameraMode.ORBIT, rig.mode)
        assertEquals(Vec3.ZERO, rig.freeOffset)

        // focusOn (both Vec3 and CameraFocusTarget overloads) cannot enter FOCUS.
        rig.focusOn(Vec3(10f, 20f, 30f), focusDistance = 4f)
        assertEquals(CameraMode.ORBIT, rig.mode)
        assertNull(rig.focusTarget)
        rig.focusOn(CameraFocusTarget(fallbackPosition = Vec3(1f, 2f, 3f), localId = 42L), focusDistance = 5f)
        assertEquals(CameraMode.ORBIT, rig.mode)
        assertNull(rig.focusTarget)

        // enterCameraOnlyOrbit and enterCameraOnlyPan stay in ORBIT.
        rig.enterCameraOnlyOrbit()
        assertEquals(CameraMode.ORBIT, rig.mode)
        rig.enterCameraOnlyPan()
        assertEquals(CameraMode.ORBIT, rig.mode)

        // cycleMode skips FOCUS and FREE_PAN: ORBIT -> MOUSELOOK -> ORBIT when mouselook is allowed.
        rig.cycleMode(avatarYaw = 0.5f)
        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        rig.mode = CameraMode.FOCUS
        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        rig.mode = CameraMode.FREE_PAN
        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        rig.cycleMode(avatarYaw = 0.5f)
        assertEquals(CameraMode.ORBIT, rig.mode)

        // snapToPreset with decoupling presets stays in ORBIT with coupled lockedYawOffset.
        val avatarYaw = 0.4f
        for (preset in listOf(CameraSnapPreset.FRONT, CameraSnapPreset.LEFT, CameraSnapPreset.RIGHT)) {
            assertTrue(preset.decouplesAvatar)
            rig.snapToPreset(preset, avatarYaw = avatarYaw)
            assertEquals(CameraMode.ORBIT, rig.mode)
            assertEquals(preset.yawOffsetRad, rig.lockedYawOffset, 1e-5f)
            assertEquals(CameraRig.wrapAngle(avatarYaw), rig.avatarHeadingForMovement(avatarYaw), 1e-5f)
            assertNull(rig.focusTarget)
            assertEquals(Vec3.ZERO, rig.freeOffset)
        }

        // snapToCustomAngle with decouplesAvatar = true stays in ORBIT with coupled lockedYawOffset.
        val customAngle = CameraSnapAngle(
            yawOffsetRad = 1.1f,
            pitchRad = 0.25f,
            distanceMeters = 5.0f,
            decouplesAvatar = true,
        )
        rig.snapToCustomAngle(customAngle, avatarYaw = avatarYaw)
        assertEquals(CameraMode.ORBIT, rig.mode)
        assertEquals(1.1f, rig.lockedYawOffset, 1e-5f)
        assertEquals(CameraRig.wrapAngle(avatarYaw), rig.avatarHeadingForMovement(avatarYaw), 1e-5f)
        assertEquals(5.0f, rig.distance, 1e-5f)

        // applyBookmark coerces FOCUS and FREE_PAN to ORBIT, clears focusTarget/freeOffset, and preserves pitch sign.
        rig.applyBookmark(
            CameraBookmark(
                id = "focus-bm",
                name = "Focus Bookmark",
                yaw = 0.9f,
                pitch = 0.42f,
                distance = 6.0f,
                mode = CameraMode.FOCUS,
                focusTarget = Vec3(50f, 60f, 25f),
            ),
        )
        assertEquals(CameraMode.ORBIT, rig.mode)
        assertNull(rig.focusTarget)
        assertEquals(Vec3.ZERO, rig.freeOffset)
        assertEquals(0.42f, rig.pitch, 1e-5f)

        rig.applyBookmark(
            CameraBookmark(
                id = "pan-bm",
                name = "Pan Bookmark",
                yaw = -0.7f,
                pitch = 0.31f,
                distance = 5.5f,
                mode = CameraMode.FREE_PAN,
                freeOffset = Vec3(3f, -4f, 2f),
            ),
        )
        assertEquals(CameraMode.ORBIT, rig.mode)
        assertNull(rig.focusTarget)
        assertEquals(Vec3.ZERO, rig.freeOffset)
        assertEquals(0.31f, rig.pitch, 1e-5f)
    }

    @Test
    fun cycleModeStaysInOrbitWhenBothMouselookAndCameraUnlockAreDisallowed() {
        val rig = CameraRig()
        rig.applyDistanceLimits(minMeters = 3.0f, maxMeters = null, allowCameraUnlock = false)
        assertEquals(CameraMode.ORBIT, rig.mode)
        repeat(4) {
            rig.cycleMode(avatarYaw = 0.2f)
            assertEquals(CameraMode.ORBIT, rig.mode)
        }
    }

    @Test
    fun liveActivationSnapsFocusAndFreePanToOrbitAndRespectsForcedMouselook() {
        // 1. Live activation from FOCUS snaps to ORBIT and clears focusTarget & freeOffset.
        val focusRig = CameraRig()
        focusRig.focusOn(Vec3(20f, 30f, 40f), focusDistance = 6f)
        assertEquals(CameraMode.FOCUS, focusRig.mode)
        assertEquals(Vec3(20f, 30f, 40f), focusRig.focusTarget?.fallbackPosition)

        focusRig.applyDistanceLimits(minMeters = null, maxMeters = null, allowCameraUnlock = false)
        assertEquals(CameraMode.ORBIT, focusRig.mode)
        assertNull(focusRig.focusTarget)
        assertEquals(Vec3.ZERO, focusRig.freeOffset)
        assertEquals(0f, focusRig.lockedYawOffset, 1e-5f)

        // 2. Live activation from FREE_PAN snaps to ORBIT and clears freeOffset.
        val panRig = CameraRig()
        panRig.pan(deltaRight = 3f, deltaUp = 2f)
        assertEquals(CameraMode.FREE_PAN, panRig.mode)
        assertTrue(panRig.freeOffset != Vec3.ZERO)

        panRig.applyDistanceLimits(minMeters = null, maxMeters = null, allowCameraUnlock = false)
        assertEquals(CameraMode.ORBIT, panRig.mode)
        assertNull(panRig.focusTarget)
        assertEquals(Vec3.ZERO, panRig.freeOffset)

        // 3. Forced mouselook (@camdistmax:0) keeps higher precedence over @camunlock=n.
        val forcedRig = CameraRig()
        forcedRig.focusOn(Vec3(5f, 5f, 5f), focusDistance = 4f)
        forcedRig.applyDistanceLimits(minMeters = null, maxMeters = 0f, allowCameraUnlock = false)
        assertTrue(forcedRig.isMouselookForced())
        assertEquals(CameraMode.MOUSELOOK, forcedRig.mode)
        assertNull(forcedRig.focusTarget)
        assertEquals(Vec3.ZERO, forcedRig.freeOffset)

        // 4. Clearing @camunlock=n restores normal FOCUS and FREE_PAN behavior without restart.
        focusRig.applyDistanceLimits(minMeters = null, maxMeters = null, allowCameraUnlock = true)
        assertTrue(focusRig.cameraUnlockAllowed)
        focusRig.focusOn(Vec3(12f, 14f, 16f), focusDistance = 5f)
        assertEquals(CameraMode.FOCUS, focusRig.mode)
        assertEquals(Vec3(12f, 14f, 16f), focusRig.focusTarget?.fallbackPosition)
        focusRig.pan(deltaRight = 1.5f, deltaUp = 0.5f)
        assertEquals(CameraMode.FREE_PAN, focusRig.mode)
        assertTrue(focusRig.freeOffset != Vec3.ZERO)
    }

    @Test
    fun coupledOrbitZoomAndMouselookToggleContinueWorkingWhileCameraLocked() {
        val rig = CameraRig()
        rig.applyDistanceLimits(minMeters = null, maxMeters = 10f, allowCameraUnlock = false)
        assertEquals(CameraMode.ORBIT, rig.mode)

        // Coupled orbit rotation still updates yaw and pitch.
        val initialYaw = rig.yaw
        val initialPitch = rig.pitch
        rig.orbit(deltaYaw = 0.5f, deltaPitch = -0.2f)
        assertEquals(CameraMode.ORBIT, rig.mode)
        assertEquals(CameraRig.wrapAngle(initialYaw + 0.5f), rig.yaw, 1e-5f)
        assertEquals(initialPitch + 0.2f, rig.pitch, 1e-5f)

        // Zoom works within distance bounds.
        rig.distance = 4.0f
        rig.zoom(2.5f)
        assertEquals(6.5f, rig.distance, 1e-5f)
        rig.zoom(10.0f)
        assertEquals(10.0f, rig.distance, 1e-5f)

        // Allowed mouselook toggle still works.
        rig.toggleMouselook(avatarYaw = 0.3f)
        assertEquals(CameraMode.MOUSELOOK, rig.mode)
        rig.toggleMouselook(avatarYaw = 0.3f)
        assertEquals(CameraMode.ORBIT, rig.mode)
    }

    @Test
    fun copyFromPreservesCameraUnlockAllowed() {
        val source = CameraRig()
        source.applyDistanceLimits(minMeters = 2.0f, maxMeters = 8.0f, allowCameraUnlock = false)
        assertFalse(source.cameraUnlockAllowed)

        val dest = CameraRig()
        assertTrue(dest.cameraUnlockAllowed)
        dest.copyFrom(source)
        assertFalse(dest.cameraUnlockAllowed)
        assertEquals(2.0f, dest.minDistanceLimit)
        assertEquals(8.0f, dest.maxDistanceLimit)

        // Copied rig enforces the preserved lock immediately.
        dest.enterCameraOnlyOrbit()
        assertEquals(CameraMode.ORBIT, dest.mode)
    }
}
