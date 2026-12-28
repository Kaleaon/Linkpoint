package app.linkpoint.viewer.ui

import app.linkpoint.core.model.ScriptControlState
import app.linkpoint.core.net.AgentControl
import app.linkpoint.viewer.input.InputAxesState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Behavioral and contract tests for contextual Script Control HUD (`Release Keys` chip and
 * hold-capable `Fire` button) in `WorldScreen.kt`.
 */
class ScriptControlHudTest {

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun releaseKeysChipAppearsOnlyWhenControlsAreCaptured() {
        assertFalse(shouldShowReleaseKeysChip(ScriptControlState.NONE))

        val vehicleControls = ScriptControlState(
            capturedMask = AgentControl.AT_POS or AgentControl.YAW_POS,
            passOnMask = 0L,
        )
        assertTrue(shouldShowReleaseKeysChip(vehicleControls))

        val passOnControls = ScriptControlState(
            capturedMask = AgentControl.ML_LBUTTON_DOWN,
            passOnMask = AgentControl.ML_LBUTTON_DOWN,
        )
        assertTrue(shouldShowReleaseKeysChip(passOnControls))
    }

    @Test
    fun fireButtonAppearsOnlyInMouselookOrButtonCaptureStates() {
        // Hidden during normal exploration with no button capture.
        assertFalse(shouldShowFireButton(isMouselook = false, scriptControls = ScriptControlState.NONE))

        // Hidden when only directional controls (e.g. vehicle steering) are captured outside Mouselook.
        val steeringOnly = ScriptControlState(capturedMask = AgentControl.AT_POS or AgentControl.YAW_POS)
        assertFalse(shouldShowFireButton(isMouselook = false, scriptControls = steeringOnly))

        // Shown in Mouselook even before button capture arrives.
        assertTrue(shouldShowFireButton(isMouselook = true, scriptControls = ScriptControlState.NONE))

        // Shown outside Mouselook when LBUTTON or ML_LBUTTON is captured.
        val lbuttonCapture = ScriptControlState(capturedMask = AgentControl.LBUTTON_DOWN)
        val mlButtonCapture = ScriptControlState(capturedMask = AgentControl.ML_LBUTTON_DOWN)
        assertTrue(shouldShowFireButton(isMouselook = false, scriptControls = lbuttonCapture))
        assertTrue(shouldShowFireButton(isMouselook = false, scriptControls = mlButtonCapture))
    }

    @Test
    fun verticalButtonsAppearWhenStandingOrSeatedWithVerticalCapture() {
        assertEquals(AgentControl.UP_POS or AgentControl.UP_NEG, ScriptControlState.VERTICAL_CAPTURE_MASK)

        val steeringOnly = ScriptControlState(capturedMask = AgentControl.AT_POS or AgentControl.YAW_POS)
        val upOnly = ScriptControlState(capturedMask = AgentControl.UP_POS)
        val downOnly = ScriptControlState(capturedMask = AgentControl.UP_NEG)
        val bothVertical = ScriptControlState(capturedMask = AgentControl.UP_POS or AgentControl.UP_NEG)

        assertFalse(ScriptControlState.NONE.hasVerticalCapture)
        assertFalse(steeringOnly.hasVerticalCapture)
        assertTrue(upOnly.hasVerticalCapture)
        assertTrue(downOnly.hasVerticalCapture)
        assertTrue(bothVertical.hasVerticalCapture)

        // Standing always shows vertical buttons (Jump/Crouch or Up/Down).
        assertTrue(shouldShowVerticalButtons(isSeated = false, scriptControls = ScriptControlState.NONE))
        assertTrue(shouldShowVerticalButtons(isSeated = false, scriptControls = steeringOnly))

        // Non-scripted seats and seats capturing only non-vertical controls keep vertical buttons hidden.
        assertFalse(shouldShowVerticalButtons(isSeated = true, scriptControls = ScriptControlState.NONE))
        assertFalse(shouldShowVerticalButtons(isSeated = true, scriptControls = steeringOnly))

        // Seated scripted vehicles capturing UP_POS, UP_NEG, or both show vertical buttons.
        assertTrue(shouldShowVerticalButtons(isSeated = true, scriptControls = upOnly))
        assertTrue(shouldShowVerticalButtons(isSeated = true, scriptControls = downOnly))
        assertTrue(shouldShowVerticalButtons(isSeated = true, scriptControls = bothVertical))
    }

    @Test
    fun verticalLabelsUseUpDownWhenFlyingOrSeatedWithVerticalCapture() {
        val steeringOnly = ScriptControlState(capturedMask = AgentControl.AT_POS or AgentControl.YAW_POS)
        val upOnly = ScriptControlState(capturedMask = AgentControl.UP_POS)
        val downOnly = ScriptControlState(capturedMask = AgentControl.UP_NEG)
        val bothVertical = ScriptControlState(capturedMask = AgentControl.UP_POS or AgentControl.UP_NEG)

        // Standing on ground uses Jump/Crouch labels.
        assertFalse(shouldUseFlightVerticalLabels(isFlying = false, isSeated = false, scriptControls = ScriptControlState.NONE))
        assertFalse(shouldUseFlightVerticalLabels(isFlying = false, isSeated = false, scriptControls = bothVertical))

        // Flying always uses Up/Down labels.
        assertTrue(shouldUseFlightVerticalLabels(isFlying = true, isSeated = false, scriptControls = ScriptControlState.NONE))
        assertTrue(shouldUseFlightVerticalLabels(isFlying = true, isSeated = true, scriptControls = ScriptControlState.NONE))

        // Seated without vertical capture does not use flight labels.
        assertFalse(shouldUseFlightVerticalLabels(isFlying = false, isSeated = true, scriptControls = ScriptControlState.NONE))
        assertFalse(shouldUseFlightVerticalLabels(isFlying = false, isSeated = true, scriptControls = steeringOnly))

        // Seated with any vertical capture uses Up/Down labels.
        assertTrue(shouldUseFlightVerticalLabels(isFlying = false, isSeated = true, scriptControls = upOnly))
        assertTrue(shouldUseFlightVerticalLabels(isFlying = false, isSeated = true, scriptControls = downOnly))
        assertTrue(shouldUseFlightVerticalLabels(isFlying = false, isSeated = true, scriptControls = bothVertical))
    }

    @Test
    fun primaryFireResolutionCombinesTouchKeyboardAndContextualGamepadTrigger() {
        val none = ScriptControlState.NONE
        val buttonCapture = ScriptControlState(capturedMask = AgentControl.ML_LBUTTON_DOWN)

        assertFalse(resolvePrimaryFireActive(false, false, false, false, none))
        assertTrue(resolvePrimaryFireActive(true, false, false, false, none))
        assertTrue(resolvePrimaryFireActive(false, true, false, false, none))

        // Gamepad right trigger does not fire during normal exploration (preserves Zoom In).
        assertFalse(resolvePrimaryFireActive(false, false, true, false, none))
        // Gamepad right trigger fires in Mouselook or when a script captures fire buttons.
        assertTrue(resolvePrimaryFireActive(false, false, true, true, none))
        assertTrue(resolvePrimaryFireActive(false, false, true, false, buttonCapture))
    }

    @Test
    fun activeZoomRateSuppressesRightTriggerOnlyWhenRightTriggerActsAsPrimaryFire() {
        val none = ScriptControlState.NONE
        val steeringOnly = ScriptControlState(capturedMask = AgentControl.AT_POS or AgentControl.YAW_POS)
        val lbuttonCapture = ScriptControlState(capturedMask = AgentControl.LBUTTON_DOWN)
        val mlButtonCapture = ScriptControlState(capturedMask = AgentControl.ML_LBUTTON_DOWN)

        val r2OnlyAxes = InputAxesState(
            zoomDelta = 0.85f,
            zoomDeltaWithoutRightTrigger = 0f,
            rightTriggerPressed = true,
        )
        val r2AndL2Axes = InputAxesState(
            zoomDelta = 0.1f,
            zoomDeltaWithoutRightTrigger = -0.75f,
            rightTriggerPressed = true,
        )
        val keyboardZoomAxes = InputAxesState(
            zoomDelta = 1f,
            zoomDeltaWithoutRightTrigger = 1f,
        )

        // Normal third-person exploration and steering-only capture preserve R2 zoom-in.
        assertEquals(0.85f, resolveActiveZoomRate(r2OnlyAxes, uiZoom = 0f, isMouselook = false, scriptControls = none), 1e-4f)
        assertEquals(
            0.85f,
            resolveActiveZoomRate(r2OnlyAxes, uiZoom = 0f, isMouselook = false, scriptControls = steeringOnly),
            1e-4f,
        )

        // Mouselook and script button capture suppress R2 zoom-in and fall back to HUD uiZoom.
        assertEquals(0f, resolveActiveZoomRate(r2OnlyAxes, uiZoom = 0f, isMouselook = true, scriptControls = none), 1e-4f)
        assertEquals(
            0f,
            resolveActiveZoomRate(r2OnlyAxes, uiZoom = 0f, isMouselook = false, scriptControls = lbuttonCapture),
            1e-4f,
        )
        assertEquals(
            0f,
            resolveActiveZoomRate(r2OnlyAxes, uiZoom = 0f, isMouselook = false, scriptControls = mlButtonCapture),
            1e-4f,
        )
        assertEquals(
            -1f,
            resolveActiveZoomRate(r2OnlyAxes, uiZoom = -1f, isMouselook = false, scriptControls = lbuttonCapture),
            1e-4f,
        )

        // L2 zoom-out and keyboard zoom remain active in Mouselook and script button capture.
        assertEquals(
            -0.75f,
            resolveActiveZoomRate(r2AndL2Axes, uiZoom = 0f, isMouselook = true, scriptControls = none),
            1e-4f,
        )
        assertEquals(
            1f,
            resolveActiveZoomRate(keyboardZoomAxes, uiZoom = 0f, isMouselook = false, scriptControls = lbuttonCapture),
            1e-4f,
        )
    }

    @Test
    fun worldScreenWiresReleaseKeysChipAndContextualFireButtonWithAccessibilityAndStringResources() {
        val world = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")

        assertTrue(
            "Release Keys chip must be gated by shouldShowReleaseKeysChip(scriptControls)",
            world.contains("if (shouldShowReleaseKeysChip(scriptControls))"),
        )
        assertTrue(
            "Release Keys chip must call host.session.releaseScriptControls() and expose testTag",
            world.contains("host.session.releaseScriptControls()") &&
                world.contains("testTag(\"world_release_keys_chip\")") &&
                world.contains("stringResource(R.string.world_release_keys_chip)") &&
                world.contains("stringResource(R.string.world_release_keys_cd)"),
        )
        assertTrue(
            "Hardware RELEASE_CONTROLS action must route to releaseScriptControls()",
            world.contains("WorldAction.RELEASE_CONTROLS ->") &&
                world.substringAfter("WorldAction.RELEASE_CONTROLS ->")
                    .substringBefore("WorldAction.SIT_OR_STAND ->")
                    .contains("host.session.releaseScriptControls()"),
        )
        assertTrue(
            "Fire button must be gated by shouldShowFireButton and expose testTag and stringResource",
            world.contains("if (shouldShowFireButton(camMode == CameraMode.MOUSELOOK, scriptControls))") &&
                world.contains("testTag(\"world_fire_button\")") &&
                world.contains("stringResource(R.string.world_fire_button)") &&
                world.contains("stringResource(R.string.world_fire_button_cd)"),
        )
        assertTrue(
            "ContextualFireButton must place modifier: Modifier = Modifier as its first optional parameter",
            world.contains("internal fun ContextualFireButton(\n    pressed: Boolean,\n    onPressedChanged: (Boolean) -> Unit,\n    modifier: Modifier = Modifier,\n)"),
        )
        assertTrue(
            "Movement loop must pass primaryFire into host.session.setMovement",
            world.contains("primaryFire = primaryFireActive"),
        )
        assertTrue(
            "Movement loop must resolve zoom rate through resolveActiveZoomRate",
            world.contains("val activeZoomRate = resolveActiveZoomRate("),
        )
        val fireButtonBody = world.substringAfter("internal fun ContextualFireButton(")
            .substringBefore("internal fun resolveSitTargetId(")
        assertTrue(
            "ContextualFireButton must delegate to ThemedHoldActionButton",
            fireButtonBody.contains("ThemedHoldActionButton("),
        )
        val accessibleControls = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/components/AccessibleControls.kt")
        val holdButtonBody = accessibleControls.substringAfter("fun ThemedHoldActionButton(")
        assertTrue(
            "ThemedHoldActionButton must consume pointer down and tracked pointer events for down.id",
            holdButtonBody.contains("val down = awaitFirstDown(requireUnconsumed = false)") &&
                holdButtonBody.contains("down.consume()") &&
                holdButtonBody.contains("val event = awaitPointerEvent()") &&
                holdButtonBody.contains("event.changes.firstOrNull { it.id == down.id }") &&
                holdButtonBody.contains("change.consume()"),
        )
    }

    @Test
    fun localTurnGatingBlocksOnlyCapturedNonPassOnDirections() {
        val none = ScriptControlState.NONE
        val blockLeftOnly = ScriptControlState(capturedMask = AgentControl.YAW_POS, passOnMask = 0L)
        val blockRightOnly = ScriptControlState(capturedMask = AgentControl.YAW_NEG, passOnMask = 0L)
        val blockBoth = ScriptControlState(capturedMask = AgentControl.YAW_POS or AgentControl.YAW_NEG, passOnMask = 0L)
        val passOnBoth = ScriptControlState(
            capturedMask = AgentControl.YAW_POS or AgentControl.YAW_NEG,
            passOnMask = AgentControl.YAW_POS or AgentControl.YAW_NEG,
        )
        val blockLeftPassRight = ScriptControlState(
            capturedMask = AgentControl.YAW_POS or AgentControl.YAW_NEG,
            passOnMask = AgentControl.YAW_NEG,
        )

        // Unblocked by default and for zero turn.
        assertFalse(isLocalTurnBlocked(0, blockBoth))
        assertFalse(isLocalTurnBlocked(1, none))
        assertFalse(isLocalTurnBlocked(-1, none))
        assertEquals(0.75f, resolveLocalTurnRate(0.75f, none), 1e-4f)
        assertEquals(-0.75f, resolveLocalTurnRate(-0.75f, none), 1e-4f)
        assertEquals(0f, resolveLocalTurnRate(0f, blockBoth), 1e-4f)

        // Blocking YAW_POS only suppresses left (> 0) turns, leaving right (< 0) intact.
        assertTrue(isLocalTurnBlocked(1, blockLeftOnly))
        assertFalse(isLocalTurnBlocked(-1, blockLeftOnly))
        assertEquals(0f, resolveLocalTurnRate(0.8f, blockLeftOnly), 1e-4f)
        assertEquals(-0.8f, resolveLocalTurnRate(-0.8f, blockLeftOnly), 1e-4f)

        // Blocking YAW_NEG only suppresses right (< 0) turns, leaving left (> 0) intact.
        assertFalse(isLocalTurnBlocked(1, blockRightOnly))
        assertTrue(isLocalTurnBlocked(-1, blockRightOnly))
        assertEquals(0.6f, resolveLocalTurnRate(0.6f, blockRightOnly), 1e-4f)
        assertEquals(0f, resolveLocalTurnRate(-0.6f, blockRightOnly), 1e-4f)

        // Blocking both suppresses both directions.
        assertTrue(isLocalTurnBlocked(1, blockBoth))
        assertTrue(isLocalTurnBlocked(-1, blockBoth))
        assertEquals(0f, resolveLocalTurnRate(1f, blockBoth), 1e-4f)
        assertEquals(0f, resolveLocalTurnRate(-1f, blockBoth), 1e-4f)

        // PassToAgent = true leaves local turns unblocked.
        assertFalse(isLocalTurnBlocked(1, passOnBoth))
        assertFalse(isLocalTurnBlocked(-1, passOnBoth))
        assertEquals(0.9f, resolveLocalTurnRate(0.9f, passOnBoth), 1e-4f)
        assertEquals(-0.9f, resolveLocalTurnRate(-0.9f, passOnBoth), 1e-4f)

        // Mixed capture: left blocked, right pass-on.
        assertTrue(isLocalTurnBlocked(1, blockLeftPassRight))
        assertFalse(isLocalTurnBlocked(-1, blockLeftPassRight))
        assertEquals(0f, resolveLocalTurnRate(0.5f, blockLeftPassRight), 1e-4f)
        assertEquals(-0.5f, resolveLocalTurnRate(-0.5f, blockLeftPassRight), 1e-4f)
    }

    @Test
    fun decoupledYawResyncsWhenStepTurnIsBlockedByScriptControls() {
        val blockLeft = ScriptControlState(capturedMask = AgentControl.YAW_POS, passOnMask = 0L)
        val accumulator = DecoupledYawAccumulator(initialYaw = 0.25f)

        val localTurnRate = resolveLocalTurnRate(activeTurnRate = 1f, scriptControls = blockLeft)
        val stepTurn = 1
        val decoupledTurnActive = kotlin.math.abs(localTurnRate) > ANALOG_TURN_THRESHOLD ||
            (stepTurn != 0 && !isLocalTurnBlocked(stepTurn, blockLeft))
        assertFalse(decoupledTurnActive)

        val yaw = accumulator.step(
            sessionBodyYaw = 0.25f,
            coupled = false,
            activeTurnRate = localTurnRate,
            turnSpeedRadPerSec = 2f,
            dt = 0.016f,
            decoupledTurnActive = decoupledTurnActive,
        )
        assertEquals(0.25f, yaw, 1e-4f)
    }

    @Test
    fun worldScreenGatesLocalTurningOnScriptControlBlocks() {
        val world = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")

        val pulseTurnBody = world.substringAfter("fun pulseTurnStep(")
            .substringBefore("fun pulseVerticalStep(")
        assertTrue(
            "pulseTurnStep must guard local orbit/decoupled yaw with isLocalTurnBlocked while preserving stepTurn",
            pulseTurnBody.contains("if (orbitStepRad != 0f && !isLocalTurnBlocked(dir, host.session.scriptControls.value))") &&
                pulseTurnBody.contains("stepTurn = dir"),
        )

        val continuousTurnBody = world.substringAfter("val activeTurnRate = when {")
            .substringBefore("val activeZoomRate = resolveActiveZoomRate(")
        assertTrue(
            "Continuous turn loop must resolve localTurnRate via resolveLocalTurnRate before cameraRig.applyLocomotionTurn and decoupledYawState.step",
            continuousTurnBody.contains("val currentScriptControls = host.session.scriptControls.value") &&
                continuousTurnBody.contains("val localTurnRate = resolveLocalTurnRate(activeTurnRate, currentScriptControls)") &&
                continuousTurnBody.contains("if (abs(localTurnRate) > ANALOG_TURN_THRESHOLD && activeCamMode.couplesAvatarHeading)") &&
                continuousTurnBody.contains("renderer.cameraRig.applyLocomotionTurn(deltaYaw = localTurnRate * cfg.turnSpeedRadPerSec * dt)") &&
                continuousTurnBody.contains("activeTurnRate = localTurnRate,") &&
                continuousTurnBody.contains("!isLocalTurnBlocked(touchHorizontal.stepTurn, currentScriptControls)"),
        )
    }
}
