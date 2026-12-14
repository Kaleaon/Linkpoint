package app.linkpoint.viewer.ui

import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.MiniMapNavigation
import app.linkpoint.core.scene.MiniMapZoom
import app.linkpoint.core.scene.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI

class WorldMovementAndMinimapStateTest {

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun decoupledTurningIntegratesFullTurnSpeedAcross16msTicks() {
        val worldInput = readAppSource("src/main/kotlin/app/linkpoint/viewer/input/WorldInput.kt")
        assertTrue(worldInput.contains("val turnSpeedRadPerSec: Float = 2.1f"))
        val turnSpeed = 2.1f
        val accumulator = DecoupledYawAccumulator(0f)
        var sessionBodyYaw = 0f
        var lastDispatchedYaw = 0f
        var moveRefreshAccumMs = 0L
        var lastTurn = 0
        var dispatchCount = 0

        // Simulate 7 x 16ms ticks: tick 1 dispatches on stateChanged (resetting moveRefreshAccumMs to 0),
        // ticks 2..6 accumulate yaw without dispatching, and tick 7 (6 * 16ms = 96ms later) dispatches.
        for (tick in 1..7) {
            val dt = 0.016f
            val decoupledYaw = accumulator.step(
                sessionBodyYaw = sessionBodyYaw,
                coupled = false,
                activeTurnRate = 1f,
                turnSpeedRadPerSec = turnSpeed,
                dt = dt,
                decoupledTurnActive = true,
            )
            moveRefreshAccumMs += 16L
            val stateChanged = 1 != lastTurn
            val step = CameraRig.resolveMovementStep(
                mode = CameraMode.FOCUS,
                cameraYaw = 0f,
                lockedYawOffset = 0f,
                currentAvatarYaw = decoupledYaw,
                lastDispatchedAvatarYaw = lastDispatchedYaw,
                hasMovementInput = true,
                explicitTurn = 1,
                stateChanged = stateChanged,
                moveRefreshDue = moveRefreshAccumMs >= 96L,
                autoPilotIdle = true,
                cameraTurnPulseActive = false,
            )
            if (step.shouldDispatch) {
                dispatchCount++
                moveRefreshAccumMs = 0L
                lastTurn = 1
                lastDispatchedYaw = step.avatarYaw
                sessionBodyYaw = step.avatarYaw
                accumulator.onDispatched(step.avatarYaw)
            }
        }

        // Tick 1 dispatches on stateChanged, tick 7 dispatches on 96ms refresh (total 2 dispatches, not 7).
        // Accumulated yaw equals full 7 * 0.016s * turnSpeedRadPerSec (~0.2352 rad), not 1/6th.
        val expectedYaw = 7 * 0.016f * turnSpeed
        assertEquals(2, dispatchCount)
        assertEquals(expectedYaw, accumulator.yaw, 1e-4f)
        assertEquals(expectedYaw, sessionBodyYaw, 1e-4f)
    }

    @Test
    fun decoupledYawResyncsWhenIdleOrOnExternalHeadingChange() {
        val accumulator = DecoupledYawAccumulator(0.2f)
        accumulator.step(
            sessionBodyYaw = 0.2f,
            coupled = false,
            activeTurnRate = 1f,
            turnSpeedRadPerSec = 2.1f,
            dt = 0.016f,
            decoupledTurnActive = true,
        )
        assertTrue(accumulator.yaw > 0.23f)

        // External heading update (e.g. autopilot or teleport) resyncs immediately.
        val resynced = accumulator.step(
            sessionBodyYaw = 1.5f,
            coupled = false,
            activeTurnRate = 1f,
            turnSpeedRadPerSec = 2.1f,
            dt = 0.016f,
            decoupledTurnActive = true,
        )
        assertEquals(1.5f, resynced, 1e-5f)

        // When no decoupled turn is active and no unflushed delta exists, tracks session heading.
        val idleSynced = accumulator.step(
            sessionBodyYaw = -0.8f,
            coupled = false,
            activeTurnRate = 0f,
            turnSpeedRadPerSec = 2.1f,
            dt = 0.016f,
            decoupledTurnActive = false,
        )
        assertEquals(-0.8f, idleSynced, 1e-5f)
    }

    @Test
    fun pulseTurnStepAccumulatesDecoupledDeltaWhilePreservingForwardMovement() {
        val accumulator = DecoupledYawAccumulator(0.5f)
        val pulsedYaw = accumulator.applyPulse(deltaYaw = 0.28f, sessionBodyYaw = 0.5f)
        assertEquals(0.78f, pulsedYaw, 1e-5f)

        // Next movement loop tick sees active forward=1 + stepTurn=1 -> dispatches updated yaw without zeroing forward.
        val steppedYaw = accumulator.step(
            sessionBodyYaw = 0.5f,
            coupled = false,
            activeTurnRate = 0f,
            turnSpeedRadPerSec = 2.1f,
            dt = 0.016f,
            decoupledTurnActive = true,
        )
        assertEquals(0.78f, steppedYaw, 1e-5f)

        val step = CameraRig.resolveMovementStep(
            mode = CameraMode.FOCUS,
            cameraYaw = 0f,
            lockedYawOffset = 0f,
            currentAvatarYaw = steppedYaw,
            lastDispatchedAvatarYaw = 0.5f,
            hasMovementInput = true,
            explicitTurn = 1,
            stateChanged = true,
            moveRefreshDue = false,
            autoPilotIdle = true,
            cameraTurnPulseActive = false,
        )
        assertTrue(step.shouldDispatch)
        assertEquals(0.78f, step.avatarYaw, 1e-5f)
        assertEquals(1, step.effectiveTurn)

        // Guardrail: WorldScreen.pulseTurnStep must not call host.session.setMovement with zeroed movement.
        val worldScreen = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")
        val fnStart = worldScreen.indexOf("fun pulseTurnStep(")
        val fnEnd = worldScreen.indexOf("fun pulseVerticalStep(", fnStart)
        assertTrue(fnStart > 0 && fnEnd > fnStart)
        val pulseTurnBody = worldScreen.substring(fnStart, fnEnd)
        assertTrue("pulseTurnStep must apply decoupled delta via decoupledYawState", pulseTurnBody.contains("decoupledYawState.applyPulse("))
        assertFalse("pulseTurnStep must not zero movement via host.session.setMovement", pulseTurnBody.contains("host.session.setMovement("))
    }

    @Test
    fun analogTurnThresholdMatchesActiveTurnRate() {
        assertEquals(0.01f, ANALOG_TURN_THRESHOLD, 1e-6f)
        assertEquals(1, analogTurnDirection(0.05f))
        assertEquals(-1, analogTurnDirection(-0.05f))
        assertEquals(1, analogTurnDirection(0.02f))
        assertEquals(-1, analogTurnDirection(-0.02f))
        assertEquals(0, analogTurnDirection(0.005f))
        assertEquals(0, analogTurnDirection(-0.005f))
        assertEquals(0, analogTurnDirection(0f))
    }

    @Test
    fun viewerHostObservesAutoPilotToClearWaypointAndPreservesNullableZ() {
        val viewerHost = readAppSource("src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt")
        assertTrue(
            "ViewerHost must collect session.autoPilot to clear activeWaypoint on Idle",
            viewerHost.contains("session.autoPilot.collect"),
        )
        assertTrue(
            "ViewerHost must clear activeWaypoint when AutoPilotState.Idle",
            viewerHost.contains("ap is AutoPilotState.Idle && miniMapState.value.activeWaypoint != null"),
        )
        val startFn = viewerHost.indexOf("fun startWalkToWaypoint(")
        val stopFn = viewerHost.indexOf("fun stopWalkToWaypoint(", startFn)
        assertTrue(startFn > 0 && stopFn > startFn)
        val startBody = viewerHost.substring(startFn, stopFn)
        assertTrue(
            "startWalkToWaypoint must forward nullable z directly to startAutoPilotTo",
            startBody.contains("session.startAutoPilotTo(cx, cy, z, label = label)"),
        )

        val worldScreen = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")
        assertTrue(
            "WorldScreen minimap onTapWalk must pass z = null",
            worldScreen.contains("host.startWalkToWaypoint(x, y, z = null, label = \"Mini-Map\")"),
        )
    }

    @Test
    fun minimapOverlayStabilizesPointerInputWithUnitKeyAndUpdatedState() {
        val overlay = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldMinimapOverlay.kt")
        assertTrue("pointerInput must be keyed on Unit so motion/rotation never cancels gestures", overlay.contains(".pointerInput(Unit)"))
        assertTrue(overlay.contains("rememberUpdatedState(selfPos)"))
        assertTrue(overlay.contains("rememberUpdatedState(cameraYawRad)"))
        assertTrue(overlay.contains("rememberUpdatedState(state.zoom)"))
        assertTrue(overlay.contains("rememberUpdatedState(state.rotateWithCamera)"))
        assertTrue(overlay.contains("rememberUpdatedState(onTapWalk)"))
        assertTrue(overlay.contains("rememberUpdatedState(onLongPressTeleport)"))

        // Verify coordinate projection stays accurate as selfPos and cameraYawRad evolve continuously.
        val pos1 = Vec3(100f, 100f, 25f)
        val pos2 = Vec3(112f, 108f, 25f)
        val (rx1, ry1) = MiniMapNavigation.normalizedTapToRegionCoord(
            u = 0.75f,
            v = 0.5f,
            centerX = pos1.x,
            centerY = pos1.y,
            zoom = MiniMapZoom.STANDARD_128M,
            rotateWithCamera = false,
            cameraYawRad = 0f,
        )
        val (rx2, ry2) = MiniMapNavigation.normalizedTapToRegionCoord(
            u = 0.75f,
            v = 0.5f,
            centerX = pos2.x,
            centerY = pos2.y,
            zoom = MiniMapZoom.STANDARD_128M,
            rotateWithCamera = true,
            cameraYawRad = (PI / 2.0).toFloat(),
        )
        assertEquals(132f, rx1, 0.01f)
        assertEquals(100f, ry1, 0.01f)
        assertEquals(144f, rx2, 0.01f)
        assertEquals(108f, ry2, 0.01f)
    }

    @Test
    fun worldScreenGatesMovementLoopOnLifecycleResumeAndHaltsInputsOnPause() {
        val worldScreen = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")

        assertTrue(
            "WorldScreen must track isLifecycleResumed from Lifecycle.State.RESUMED",
            worldScreen.contains("var isLifecycleResumed by remember(owner)") &&
                worldScreen.contains("owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)"),
        )
        assertTrue(
            "WorldScreen must derive isWorldResumed from isActive && isLifecycleResumed",
            worldScreen.contains("val isWorldResumed = isActive && isLifecycleResumed"),
        )
        assertTrue(
            "syncActiveState must update isLifecycleResumed and keep shouldWarmInBackground unchanged",
            worldScreen.contains("isLifecycleResumed = resumed") &&
                worldScreen.contains("val shouldWarmInBackground = !isActive && resumed && keepWorldInBackground && !batterySaver"),
        )

        val haltFnStart = worldScreen.indexOf("fun haltWorldInputs()")
        val ownerLine = worldScreen.indexOf("val owner = LocalLifecycleOwner.current", haltFnStart)
        assertTrue("haltWorldInputs helper must be defined before lifecycle observer", haltFnStart > 0 && ownerLine > haltFnStart)
        val haltBody = worldScreen.substring(haltFnStart, ownerLine)
        for (expected in listOf(
            "fwdStepJob?.cancel()",
            "strafeStepJob?.cancel()",
            "turnStepJob?.cancel()",
            "upStepJob?.cancel()",
            "stepFwd = 0",
            "stepStrafe = 0",
            "stepTurn = 0",
            "stepUp = 0",
            "touchFirePressed = false",
            "touchJoystickState = TouchJoystickState.NEUTRAL",
            "host.worldInput.clearHeld()",
            "host.session.haltMovement()",
        )) {
            assertTrue("haltWorldInputs must contain '$expected'", haltBody.contains(expected))
        }

        val disposableEnd = worldScreen.indexOf("var wornHuds by remember", ownerLine)
        assertTrue(disposableEnd > ownerLine)
        val lifecycleBlock = worldScreen.substring(ownerLine, disposableEnd)
        assertTrue("syncActiveState/onDispose must invoke haltWorldInputs()", lifecycleBlock.contains("haltWorldInputs()"))

        assertTrue(
            "60 Hz movement loop must be keyed on (isWorldResumed, renderer)",
            worldScreen.contains("LaunchedEffect(isWorldResumed, renderer)"),
        )
        assertFalse(
            "60 Hz movement loop must not be keyed only on (isActive, renderer)",
            worldScreen.contains("LaunchedEffect(isActive, renderer)"),
        )
        assertTrue(
            "movementPulses and actions collectors must be keyed on (host.worldInput, isWorldResumed, renderer)",
            worldScreen.contains("LaunchedEffect(host.worldInput, isWorldResumed, renderer)"),
        )
        assertFalse(
            "movementPulses and actions collectors must not be keyed on (host.worldInput, isActive, renderer)",
            worldScreen.contains("LaunchedEffect(host.worldInput, isActive, renderer)"),
        )
    }
}
