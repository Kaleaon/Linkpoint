package app.linkpoint.viewer.input

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class WorldInputTest {

    @Test
    fun standardSlKeyboardDefaultsArePresent() {
        val cfg = InputConfig.DEFAULT
        assertTrue(cfg.keyBindings[WorldAction.MOVE_FORWARD]?.contains(KeyChord(KeyEvent.KEYCODE_W)) == true)
        assertTrue(cfg.keyBindings[WorldAction.MOVE_BACKWARD]?.contains(KeyChord(KeyEvent.KEYCODE_S)) == true)
        assertTrue(cfg.keyBindings[WorldAction.TURN_LEFT]?.contains(KeyChord(KeyEvent.KEYCODE_A)) == true)
        assertTrue(cfg.keyBindings[WorldAction.STRAFE_LEFT]?.contains(KeyChord(KeyEvent.KEYCODE_A, shift = true)) == true)
        assertTrue(cfg.keyBindings[WorldAction.TOGGLE_FLY]?.contains(KeyChord(KeyEvent.KEYCODE_F)) == true)
        assertTrue(cfg.keyBindings[WorldAction.TOGGLE_MOUSELOOK]?.contains(KeyChord(KeyEvent.KEYCODE_M)) == true)
        assertTrue(cfg.keyBindings[WorldAction.RESET_CAMERA]?.contains(KeyChord(KeyEvent.KEYCODE_ESCAPE)) == true)
    }

    @Test
    fun shiftAMatchesStrafeWhilePlainAMatchesTurn() {
        val controller = WorldInputController(InputConfig.DEFAULT)
        controller.worldActive = true

        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_A, down = true, shift = true))
        assertTrue("Shift+A should strafe left", controller.axes.value.moveStrafe > 0.5f)
        assertEquals(0f, controller.axes.value.turnYaw, 1e-4f)

        controller.dispatchKeyDirect(KeyEvent.KEYCODE_A, down = false, shift = true)
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_A, down = true, shift = false))
        assertTrue("Plain A should turn left", controller.axes.value.turnYaw > 0.5f)
        assertEquals(0f, controller.axes.value.moveStrafe, 1e-4f)
    }

    @Test
    fun textInputFocusSuppresses3dBindings() {
        val controller = WorldInputController(InputConfig.DEFAULT)
        controller.worldActive = true
        controller.textInputFocused = true

        assertFalse(controller.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true))
        assertEquals(0f, controller.axes.value.moveForward, 1e-4f)

        controller.textInputFocused = false
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true))
        assertTrue(controller.axes.value.moveForward > 0.5f)
    }

    @Test
    fun conflictDetectionAndSerializeParseRoundTrip() {
        val base = InputConfig.DEFAULT
        val conflict = base.findKeyConflict(WorldAction.TOGGLE_FLY, KeyChord(KeyEvent.KEYCODE_W))
        assertEquals(WorldAction.MOVE_FORWARD, conflict)

        val rebound = base.withKeyBinding(
            action = WorldAction.TOGGLE_FLY,
            chord = KeyChord(KeyEvent.KEYCODE_G, ctrl = true),
            slot = 0,
        ).copy(
            stickDeadzone = 0.22f,
            lookSensitivity = 1.45f,
            invertLookY = true,
        )
        assertNull(rebound.findKeyConflict(WorldAction.TOGGLE_FLY, KeyChord(KeyEvent.KEYCODE_G, ctrl = true)))

        val raw = rebound.serialize()
        val parsed = InputConfig.parse(raw)
        assertEquals(0.22f, parsed.stickDeadzone, 1e-4f)
        assertEquals(1.45f, parsed.lookSensitivity, 1e-4f)
        assertTrue(parsed.invertLookY)
        assertNotNull(parsed.keyBindings[WorldAction.TOGGLE_FLY]?.find { it == KeyChord(KeyEvent.KEYCODE_G, ctrl = true) })
    }

    @Test
    fun analogStickDeadzoneAndQuadraticShaping() {
        assertEquals(0f, InputConfig.shapeAxis(0.10f, deadzone = 0.15f), 1e-4f)
        assertEquals(0f, InputConfig.shapeAxis(-0.14f, deadzone = 0.15f), 1e-4f)
        val mid = InputConfig.shapeAxis(0.575f, deadzone = 0.15f)
        assertEquals(0.25f, mid, 0.02f)
        assertEquals(-1.0f, InputConfig.shapeAxis(-1.0f, deadzone = 0.15f), 1e-4f)
    }

    @Test
    fun radialStickShapingHonorsDeadzoneBoundariesAndCurves() {
        val dz = 0.15f
        // Inside circular deadzone (including diagonal vector whose magnitude is ~0.1414 <= 0.15)
        assertEquals(0f to 0f, InputConfig.shapeStick(0f, 0f, dz, quadratic = false))
        assertEquals(0f to 0f, InputConfig.shapeStick(0.14f, 0f, dz, quadratic = false))
        assertEquals(0f to 0f, InputConfig.shapeStick(0.15f, 0f, dz, quadratic = false))
        assertEquals(0f to 0f, InputConfig.shapeStick(0.10f, -0.10f, dz, quadratic = false))

        // Just outside deadzone on cardinal axis engages immediately above 0.01f with linear rescaling
        val (justOutX, justOutY) = InputConfig.shapeStick(0.16f, 0f, dz, quadratic = false)
        assertTrue("Linear radial response just past deadzone should exceed 0.01f, was $justOutX", justOutX > 0.01f)
        assertEquals(0f, justOutY, 1e-6f)

        // Midpoint [0.15, 1.0] -> 0.575 yields 0.5 linear and 0.25 quadratic
        val (linMidX, linMidY) = InputConfig.shapeStick(0.575f, 0f, dz, quadratic = false)
        assertEquals(0.5f, linMidX, 1e-4f)
        assertEquals(0f, linMidY, 1e-6f)

        val (quadMidX, quadMidY) = InputConfig.shapeStick(0.575f, 0f, dz, quadratic = true)
        assertEquals(0.25f, quadMidX, 1e-4f)
        assertEquals(0f, quadMidY, 1e-6f)

        // Full cardinal deflection reaches unit magnitude in both modes
        val (fullLinX, fullLinY) = InputConfig.shapeStick(0f, -1f, dz, quadratic = false)
        assertEquals(0f, fullLinX, 1e-6f)
        assertEquals(-1f, fullLinY, 1e-4f)

        val (fullQuadX, fullQuadY) = InputConfig.shapeStick(-1f, 0f, dz, quadratic = true)
        assertEquals(-1f, fullQuadX, 1e-4f)
        assertEquals(0f, fullQuadY, 1e-6f)
    }

    @Test
    fun radialStickShapingPreservesDiagonalsAndClampsSquareGate() {
        val dz = 0.15f
        // Diagonal (0.12, 0.12) has magnitude ~0.1697 > 0.15 even though each axis is < 0.15:
        // axial deadzone would zero it out, whereas radial deadzone preserves the 45-degree vector.
        val (diagX, diagY) = InputConfig.shapeStick(0.12f, 0.12f, dz, quadratic = false)
        assertTrue("Diagonal past circular deadzone must not snap to zero", diagX > 0f && diagY > 0f)
        assertEquals("45-degree diagonal direction must be preserved", diagX, diagY, 1e-5f)
        val expectedMag = (hypot(0.12f, 0.12f) - dz) / (1f - dz)
        assertEquals(expectedMag, hypot(diagX, diagY), 1e-4f)

        // Square-gate full diagonal (1f, 1f) must clamp to unit magnitude while preserving direction.
        val (sqX, sqY) = InputConfig.shapeStick(1f, -1f, dz, quadratic = false)
        assertEquals(1f, hypot(sqX, sqY), 1e-4f)
        assertEquals(sqX, -sqY, 1e-5f)

        val (sqQuadX, sqQuadY) = InputConfig.shapeStick(1f, 1f, dz, quadratic = true)
        assertEquals(1f, hypot(sqQuadX, sqQuadY), 1e-4f)
        assertEquals(sqQuadX, sqQuadY, 1e-5f)
    }

    @Test
    fun rightStickResolverSelectsBipolarPairOverUnipolarTriggers() {
        val bipolar = StickAxisRange(min = -1f, max = 1f, flat = 0.05f)
        val unipolarTrigger = StickAxisRange(min = 0f, max = 1f, flat = 0f)

        // Standard gamepad: Z/RZ are bipolar -> select Z/RZ.
        val standard = resolveRightStickAxes { axis ->
            when (axis) {
                MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ -> bipolar
                MotionEvent.AXIS_RX, MotionEvent.AXIS_RY -> unipolarTrigger
                else -> null
            }
        }
        assertNotNull(standard)
        assertEquals(MotionEvent.AXIS_Z, standard!!.xAxis)
        assertEquals(MotionEvent.AXIS_RZ, standard.yAxis)

        // Controller with unipolar triggers on Z/RZ and bipolar right stick on RX/RY -> select RX/RY.
        val altStick = resolveRightStickAxes { axis ->
            when (axis) {
                MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ -> unipolarTrigger
                MotionEvent.AXIS_RX, MotionEvent.AXIS_RY -> bipolar
                else -> null
            }
        }
        assertNotNull(altStick)
        assertEquals(MotionEvent.AXIS_RX, altStick!!.xAxis)
        assertEquals(MotionEvent.AXIS_RY, altStick.yAxis)

        // Device with only unipolar triggers and no bipolar right-stick pair -> return null (emit 0f).
        val triggersOnly = resolveRightStickAxes { axis ->
            when (axis) {
                MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ -> unipolarTrigger
                else -> null
            }
        }
        assertNull("Unipolar triggers must not be selected as right-stick look axes", triggersOnly)

        // Null device (synthetic/virtual MotionEvent) -> fall back directly to AXIS_Z/AXIS_RZ.
        val synthetic = resolveRightStickAxes(null)
        assertNotNull(synthetic)
        assertEquals(MotionEvent.AXIS_Z, synthetic!!.xAxis)
        assertEquals(MotionEvent.AXIS_RZ, synthetic.yAxis)
        assertNull(synthetic.xRange)
        assertNull(synthetic.yRange)
    }

    @Test
    fun effectiveStickDeadzoneHonorsHardwareFlatZones() {
        val lowFlat = StickAxisRange(min = -1f, max = 1f, flat = 0.04f)
        val highFlatX = StickAxisRange(min = -1f, max = 1f, flat = 0.22f)
        val highFlatY = StickAxisRange(min = -1f, max = 1f, flat = 0.28f)

        assertEquals(0.15f, effectiveStickDeadzone(0.15f, lowFlat, lowFlat), 1e-6f)
        assertEquals(0.22f, effectiveStickDeadzone(0.15f, highFlatX, lowFlat), 1e-6f)
        assertEquals(0.28f, effectiveStickDeadzone(0.15f, highFlatX, highFlatY), 1e-6f)
        assertEquals(0.15f, effectiveStickDeadzone(0.15f, null, null), 1e-6f)

        // Hardware drift inside the flat zone is suppressed even when configured deadzone is lower.
        val effectiveDz = effectiveStickDeadzone(0.08f, highFlatX, lowFlat)
        assertEquals(0f to 0f, InputConfig.shapeStick(0.18f, 0.05f, effectiveDz, quadratic = false))
    }

    @Test
    fun composeUiFocusAndOverlayOpenPassThroughNavigationKeys() {
        val cfgWithTab = InputConfig.DEFAULT.withKeyBinding(
            action = WorldAction.OPEN_QUICK_MENU,
            chord = KeyChord(KeyEvent.KEYCODE_TAB),
            slot = 0,
        )
        val controller = WorldInputController(cfgWithTab)
        controller.worldActive = true
        controller.viewportFocused = false // Compose HUD chip / button holds focus

        val passthroughKeys = listOf(
            KeyEvent.KEYCODE_TAB,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_SPACE,
            KeyEvent.KEYCODE_ESCAPE,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
        )
        for (code in passthroughKeys) {
            assertFalse("Key $code must pass through when Compose UI holds focus", controller.dispatchKeyDirect(code, down = true))
        }
        assertFalse("Shift+Tab must pass through when Compose UI holds focus", controller.dispatchKeyDirect(KeyEvent.KEYCODE_TAB, down = true, shift = true))

        // Restore viewport focus, then open an overlay drawer/sheet/modal: keys must still pass through.
        controller.viewportFocused = true
        controller.overlayOpen = true
        for (code in passthroughKeys) {
            assertFalse("Key $code must pass through when an overlay is open", controller.dispatchKeyDirect(code, down = true))
        }
        assertFalse("Shift+Tab must pass through when an overlay is open", controller.dispatchKeyDirect(KeyEvent.KEYCODE_TAB, down = true, shift = true))

        // Closing the overlay while viewport holds focus re-enables 3D bindings, while Shift+Tab still traverses.
        controller.overlayOpen = false
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_UP, down = true))
        assertTrue(controller.axes.value.moveForward > 0.5f)
        assertFalse(controller.dispatchKeyDirect(KeyEvent.KEYCODE_TAB, down = true, shift = true))
    }

    @Test
    fun losingViewportFocusOrOpeningOverlayClearsHeldMovementAxes() {
        val controller = WorldInputController(InputConfig.DEFAULT)
        controller.worldActive = true
        controller.viewportFocused = true

        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true))
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_E, down = true))
        assertTrue(controller.axes.value.moveForward > 0.5f)
        assertTrue(controller.axes.value.moveUp > 0.5f)

        // Losing 3D viewport focus immediately clears held movement axes.
        controller.viewportFocused = false
        assertEquals(0f, controller.axes.value.moveForward, 1e-4f)
        assertEquals(0f, controller.axes.value.moveUp, 1e-4f)

        // Re-focus viewport, hold movement, then open an overlay: axes must also clear immediately.
        controller.viewportFocused = true
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_D, down = true))
        assertTrue(controller.axes.value.turnYaw < -0.5f)

        controller.overlayOpen = true
        assertEquals(0f, controller.axes.value.turnYaw, 1e-4f)
    }

    @Test
    fun keyRebindCaptureExemptsEscapeBackAndTabWithoutOverwritingBinding() {
        val controller = WorldInputController(InputConfig.DEFAULT)
        var captured: CapturedInput? = null
        var canceledCount = 0

        controller.captureListener = { captured = it }
        controller.captureCancelListener = { canceledCount++ }

        // Tab and Shift+Tab must return false and NOT capture so focus can move between "Clear Binding" and "Cancel".
        assertFalse(controller.dispatchKeyDirect(KeyEvent.KEYCODE_TAB, down = true))
        assertFalse(controller.dispatchKeyDirect(KeyEvent.KEYCODE_TAB, down = false))
        assertFalse(controller.dispatchKeyDirect(KeyEvent.KEYCODE_TAB, down = true, shift = true))
        assertNull(captured)
        assertEquals(0, canceledCount)

        // When a dialog button holds focus, Enter/Space activate that button instead of capturing.
        controller.captureDialogButtonFocused = true
        assertFalse(controller.dispatchKeyDirect(KeyEvent.KEYCODE_ENTER, down = true))
        assertFalse(controller.dispatchKeyDirect(KeyEvent.KEYCODE_SPACE, down = true))
        assertNull(captured)
        controller.captureDialogButtonFocused = false

        // Escape cancels key-capture immediately without overwriting the binding.
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_ESCAPE, down = true))
        assertNull(captured)
        assertEquals(1, canceledCount)

        // Back also cancels key-capture without overwriting the binding.
        controller.captureListener = { captured = it }
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BACK, down = true))
        assertNull(captured)
        assertEquals(2, canceledCount)

        // Normal key chord captures cleanly when rebind dialog is listening.
        controller.captureListener = { captured = it }
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_G, down = true, ctrl = true))
        assertEquals(CapturedInput.Keyboard(KeyChord(KeyEvent.KEYCODE_G, ctrl = true)), captured)

        // Keyboard arrow chords still capture when captureGamepadOnly is false (CaptureTarget.KeyboardSlot).
        captured = null
        controller.captureGamepadOnly = false
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_UP, down = true, shift = true))
        assertEquals(CapturedInput.Keyboard(KeyChord(KeyEvent.KEYCODE_DPAD_UP, shift = true)), captured)
    }

    @Test
    fun gamepadOnlyCapturePassesKeyboardNavigationAndCapturesPhysicalController() {
        val controller = WorldInputController(InputConfig.DEFAULT)
        var captured: CapturedInput? = null
        var canceledCount = 0

        controller.captureListener = { captured = it }
        controller.captureCancelListener = { canceledCount++ }
        controller.captureGamepadOnly = true

        // Keyboard D-pad arrows, Tab, Shift+Tab, Enter, Numpad Enter, DPAD_CENTER, and Space
        // must pass through to Compose (return false) so picker chips are navigable and activatable.
        val passThroughKeys = listOf(
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_TAB,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_SPACE,
        )
        for (keyCode in passThroughKeys) {
            assertFalse("Expected keyCode=$keyCode down to pass through", controller.dispatchKeyDirect(keyCode, down = true))
            assertFalse("Expected keyCode=$keyCode up to pass through", controller.dispatchKeyDirect(keyCode, down = false))
        }
        assertFalse(controller.dispatchKeyDirect(KeyEvent.KEYCODE_TAB, down = true, shift = true))
        assertNull(captured)
        assertEquals(0, canceledCount)

        // Escape and Back still cancel gamepad-only capture without overwriting the binding.
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_ESCAPE, down = true))
        assertNull(captured)
        assertEquals(1, canceledCount)

        controller.captureListener = { captured = it }
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BACK, down = true))
        assertNull(captured)
        assertEquals(2, canceledCount)

        // Physical gamepad buttons still capture cleanly.
        controller.captureListener = { captured = it }
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_A, down = true, isGamepad = true))
        assertEquals(CapturedInput.Gamepad(KeyEvent.KEYCODE_BUTTON_A), captured)

        // Virtual HAT presses from a physical controller still capture cleanly.
        captured = null
        assertTrue(controller.dispatchMotionDirect(hatY = -1f))
        assertEquals(CapturedInput.Gamepad(KeyEvent.KEYCODE_DPAD_UP), captured)
    }

    @Test
    fun captureDialogButtonFocusedPassesAllActivationKeysWhileCapturingGamepadButtons() {
        val controller = WorldInputController(InputConfig.DEFAULT)
        var captured: CapturedInput? = null

        controller.captureListener = { captured = it }
        controller.captureDialogButtonFocused = true

        val activationKeys = listOf(
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_SPACE,
        )
        for (keyCode in activationKeys) {
            assertFalse(
                "Expected key down for $keyCode to pass through when a capture dialog control is focused",
                controller.dispatchKeyDirect(keyCode, down = true),
            )
            assertFalse(
                "Expected key up for $keyCode to pass through when a capture dialog control is focused",
                controller.dispatchKeyDirect(keyCode, down = false),
            )
            assertNull("Expected activation key $keyCode not to trigger capture", captured)
        }

        // Physical gamepad button presses must still capture while a picker chip holds keyboard focus.
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_A, down = true, isGamepad = true))
        assertEquals(CapturedInput.Gamepad(KeyEvent.KEYCODE_BUTTON_A), captured)
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_A, down = false, isGamepad = true))

        captured = null
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_CENTER, down = true, isGamepad = true))
        assertEquals(CapturedInput.Gamepad(KeyEvent.KEYCODE_DPAD_CENTER), captured)
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_CENTER, down = false, isGamepad = true))
    }

    @Test
    fun rapidNavKeyTapsEmitMovementPulsesAndReturnAxesToZero() {
        val controller = WorldInputController(InputConfig.DEFAULT)
        controller.worldActive = true
        controller.viewportFocused = true

        val pulses = ArrayList<WorldAction>()
        val job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined).launch {
            controller.movementPulses.collect { pulses += it }
        }
        try {
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_UP, down = true))
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_UP, down = false))
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_LEFT, down = true))
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_LEFT, down = false))
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_RIGHT, down = true, shift = true))
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_RIGHT, down = false, shift = true))

            assertEquals(
                listOf(WorldAction.MOVE_FORWARD, WorldAction.TURN_LEFT, WorldAction.STRAFE_RIGHT),
                pulses,
            )
            assertEquals(0f, controller.axes.value.moveForward, 1e-4f)
            assertEquals(0f, controller.axes.value.turnYaw, 1e-4f)
            assertEquals(0f, controller.axes.value.moveStrafe, 1e-4f)
        } finally {
            job.cancel()
        }
    }

    @Test
    fun releasingModifierBeforeNavKeyDoesNotLeaveMovementStuck() {
        val controller = WorldInputController(InputConfig.DEFAULT)
        controller.worldActive = true
        controller.viewportFocused = true

        // Hold Shift+DPAD_LEFT (STRAFE_LEFT), release Shift first, then release DPAD_LEFT (matches TURN_LEFT)
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_LEFT, down = true, shift = true))
        assertTrue(controller.axes.value.moveStrafe > 0.5f)
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_LEFT, down = false, shift = false))
        assertEquals("STRAFE_LEFT must not remain stuck when Shift is released before DPAD_LEFT", 0f, controller.axes.value.moveStrafe, 1e-4f)

        // Hold W (MOVE_FORWARD), press Ctrl before releasing W (Ctrl+W is unbound)
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true))
        assertTrue(controller.axes.value.moveForward > 0.5f)
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = false, ctrl = true))
        assertEquals("MOVE_FORWARD must release even if an extra modifier is held on ACTION_UP", 0f, controller.axes.value.moveForward, 1e-4f)
    }

    @Test
    fun motionGatingSuppressesAnalogInputWhileTextInputFocusedAndIgnoresNeutralPackets() {
        val controller = WorldInputController(InputConfig.DEFAULT)
        controller.worldActive = true

        // Neutral idle packets must return false and not mark hardware active or update lastHardwareMs.
        assertFalse(controller.dispatchMotionDirect())
        assertEquals(0L, controller.lastHardwareEventMs)
        assertFalse(controller.axes.value.hardwareActive)

        // Small drift inside deadzone must also be treated as neutral.
        assertFalse(controller.dispatchMotionDirect(rawLeftX = 0.08f, rawRightTrigger = 0.10f))
        assertEquals(0L, controller.lastHardwareEventMs)
        assertFalse(controller.axes.value.hardwareActive)

        // While typing in chat, analog sticks, triggers, and HAT axes must return false and leave axes unchanged.
        controller.textInputFocused = true
        assertFalse(
            controller.dispatchMotionDirect(
                rawLeftX = 0.9f,
                rawLeftY = -0.9f,
                rawRightX = 0.8f,
                rawRightTrigger = 1.0f,
                hatX = -1.0f,
            ),
        )
        assertEquals(0f, controller.axes.value.moveForward, 1e-4f)
        assertEquals(0f, controller.axes.value.moveStrafe, 1e-4f)
        assertEquals(0f, controller.axes.value.lookYaw, 1e-4f)
        assertEquals(0f, controller.axes.value.zoomDelta, 1e-4f)
        assertEquals(0L, controller.lastHardwareEventMs)

        // Dismissing text input re-enables analog motion; transitioning back to neutral returns true once,
        // and subsequent neutral idle packets return false without refreshing lastHardwareMs.
        controller.textInputFocused = false
        assertTrue(controller.dispatchMotionDirect(rawLeftY = -1.0f))
        assertTrue(controller.axes.value.moveForward > 0.9f)
        assertTrue(controller.axes.value.hardwareActive)

        assertTrue("Transition back to neutral must be consumed to zero axes", controller.dispatchMotionDirect())
        assertEquals(0f, controller.axes.value.moveForward, 1e-4f)
        val afterNeutralMs = controller.lastHardwareEventMs
        assertTrue(afterNeutralMs > 0L)

        assertFalse("Subsequent neutral idle packet must not be consumed", controller.dispatchMotionDirect())
        assertEquals(afterNeutralMs, controller.lastHardwareEventMs)
    }

    @Test
    fun updateConfigDeviceRemovalAndWindowFocusLossZeroAllAnalogAndHeldState() {
        val controller = WorldInputController(InputConfig.DEFAULT)
        controller.worldActive = true
        controller.viewportFocused = true

        // 1. updateConfig resets sticks, triggers, HAT virtual flags, and heldActions.
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true))
        assertTrue(controller.dispatchMotionDirect(rawLeftX = 1.0f, rawRightY = -1.0f, rawRightTrigger = 1.0f, hatX = -1.0f))
        assertTrue(controller.axes.value.moveForward > 0.5f)
        assertTrue(controller.axes.value.moveStrafe < -0.5f)
        assertTrue(controller.axes.value.zoomDelta > 0.5f)
        assertTrue(controller.axes.value.turnYaw > 0.5f)

        controller.updateConfig(InputConfig.DEFAULT.copy(lookSensitivity = 1.2f))
        assertEquals(0f, controller.axes.value.moveForward, 1e-4f)
        assertEquals(0f, controller.axes.value.moveStrafe, 1e-4f)
        assertEquals(0f, controller.axes.value.lookPitch, 1e-4f)
        assertEquals(0f, controller.axes.value.zoomDelta, 1e-4f)
        assertEquals(0f, controller.axes.value.turnYaw, 1e-4f)

        // 2. MainActivity onInputDeviceRemoved clears all held and analog state.
        assertTrue(controller.dispatchMotionDirect(rawLeftY = -1.0f, rawLeftTrigger = 1.0f, hatY = -1.0f))
        assertTrue(controller.axes.value.moveForward > 0.5f)
        assertTrue(controller.axes.value.zoomDelta < -0.5f)
        app.linkpoint.viewer.handleInputDeviceRemoved(controller)
        assertEquals(0f, controller.axes.value.moveForward, 1e-4f)
        assertEquals(0f, controller.axes.value.zoomDelta, 1e-4f)

        // 3. MainActivity onWindowFocusChanged(false) clears all held and analog state.
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_E, down = true))
        assertTrue(controller.dispatchMotionDirect(rawRightX = 1.0f, rawRightTrigger = 1.0f, hatX = 1.0f))
        assertTrue(controller.axes.value.moveUp > 0.5f)
        assertTrue(controller.axes.value.lookYaw > 0.5f)
        assertTrue(controller.axes.value.zoomDelta > 0.5f)
        assertTrue(controller.axes.value.turnYaw < -0.5f)
        app.linkpoint.viewer.handleWindowFocusChanged(hasFocus = false, worldInput = controller)
        assertEquals(0f, controller.axes.value.moveUp, 1e-4f)
        assertEquals(0f, controller.axes.value.lookYaw, 1e-4f)
        assertEquals(0f, controller.axes.value.zoomDelta, 1e-4f)
        assertEquals(0f, controller.axes.value.turnYaw, 1e-4f)
    }

    @Test
    fun unboundTriggersIncludingClearPadProduceZeroZoomDelta() {
        val clearedPadConfig = InputConfig.DEFAULT.copy(
            gamepadBindings = WorldAction.entries.associateWith { 0 },
        )
        val controller = WorldInputController(clearedPadConfig)
        controller.worldActive = true

        assertTrue(controller.dispatchMotionDirect(rawLeftTrigger = 1.0f, rawRightTrigger = 0.0f))
        assertEquals("Unbound L2 must not zoom out", 0f, controller.axes.value.zoomDelta, 1e-4f)

        assertTrue(controller.dispatchMotionDirect(rawLeftTrigger = 0.0f, rawRightTrigger = 1.0f))
        assertEquals("Unbound R2 must not zoom in", 0f, controller.axes.value.zoomDelta, 1e-4f)

        // Rebinding only L2 to ZOOM_OUT still leaves R2 unbound.
        controller.updateConfig(clearedPadConfig.withGamepadBinding(WorldAction.ZOOM_OUT, KeyEvent.KEYCODE_BUTTON_L2))
        assertTrue(controller.dispatchMotionDirect(rawLeftTrigger = 0.0f, rawRightTrigger = 1.0f))
        assertEquals(0f, controller.axes.value.zoomDelta, 1e-4f)
        assertTrue(controller.dispatchMotionDirect(rawLeftTrigger = 1.0f, rawRightTrigger = 0.0f))
        assertTrue("Bound L2 should zoom out", controller.axes.value.zoomDelta < -0.5f)
    }

    @Test
    fun interleavedDigitalAndAnalogTriggerOrHatEventsEmitOnceWithoutPhantomRepeats() {
        // Bind R2 to discrete TOGGLE_FLY and L2 to discrete SIT_OR_STAND to count exact emissions.
        val cfg = InputConfig.DEFAULT
            .withGamepadButtonMapped(KeyEvent.KEYCODE_BUTTON_R2, WorldAction.TOGGLE_FLY)
            .withGamepadButtonMapped(KeyEvent.KEYCODE_BUTTON_L2, WorldAction.SIT_OR_STAND)
        val controller = WorldInputController(cfg)
        controller.worldActive = true

        val emittedActions = ArrayList<WorldAction>()
        val emittedPulses = ArrayList<WorldAction>()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        val job1 = scope.launch { controller.actions.collect { emittedActions += it } }
        val job2 = scope.launch { controller.movementPulses.collect { emittedPulses += it } }
        try {
            // Case 1: Analog R2 arrives before digital R2 press, then digital R2 lifts while analog still lingers above 0.55.
            assertTrue(controller.dispatchMotionDirect(rawRightTrigger = 0.75f))
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_R2, down = true, isGamepad = true))
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_R2, down = false, isGamepad = true))
            assertTrue(controller.dispatchMotionDirect(rawRightTrigger = 0.65f)) // Lingering analog value after digital up
            assertTrue(controller.dispatchMotionDirect(rawRightTrigger = 0.0f))
            assertEquals(listOf(WorldAction.TOGGLE_FLY), emittedActions)

            // Case 2: Digital L2 press arrives before analog L2, then digital lifts while analog lingers.
            emittedActions.clear()
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_L2, down = true, isGamepad = true))
            assertTrue(controller.dispatchMotionDirect(rawLeftTrigger = 0.90f))
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_L2, down = false, isGamepad = true))
            assertTrue(controller.dispatchMotionDirect(rawLeftTrigger = 0.70f))
            assertTrue(controller.dispatchMotionDirect(rawLeftTrigger = 0.0f))
            assertEquals(listOf(WorldAction.SIT_OR_STAND), emittedActions)

            // Case 3: Interleaved HAT axis and digital DPAD_LEFT emits one pulse and releases cleanly.
            assertTrue(controller.dispatchMotionDirect(hatX = -1.0f))
            assertTrue(controller.axes.value.turnYaw > 0.5f)
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_LEFT, down = true, isGamepad = true))
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_LEFT, down = false, isGamepad = true))
            assertEquals(0f, controller.axes.value.turnYaw, 1e-4f)
            // Lingering HAT packet after digital release must not phantom-press TURN_LEFT again.
            controller.dispatchMotionDirect(hatX = -1.0f)
            assertEquals(0f, controller.axes.value.turnYaw, 1e-4f)
            controller.dispatchMotionDirect(hatX = 0.0f)
            assertEquals(listOf(WorldAction.TURN_LEFT), emittedPulses)
        } finally {
            job1.cancel()
            job2.cancel()
        }
    }

    @Test
    fun releasingShiftFirstClearsStrafeLeftImmediatelyAndPreventsSimultaneousTurn() {
        val controller = WorldInputController(InputConfig.DEFAULT)
        controller.worldActive = true
        controller.viewportFocused = true

        // Hold Shift+A -> STRAFE_LEFT active.
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_A, down = true, shift = true))
        assertTrue(controller.axes.value.moveStrafe > 0.5f)
        assertEquals(0f, controller.axes.value.turnYaw, 1e-4f)

        // Release Shift before A -> STRAFE_LEFT must clear immediately.
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_SHIFT_LEFT, down = false, shift = false))
        assertEquals(0f, controller.axes.value.moveStrafe, 1e-4f)
        assertEquals(0f, controller.axes.value.turnYaw, 1e-4f)

        // Subsequent plain A must activate only TURN_LEFT, never simultaneous STRAFE_LEFT + TURN_LEFT.
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_A, down = true, shift = false))
        assertEquals(0f, controller.axes.value.moveStrafe, 1e-4f)
        assertTrue(controller.axes.value.turnYaw > 0.5f)
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_A, down = false, shift = false))
        assertEquals(0f, controller.axes.value.turnYaw, 1e-4f)

        // Also verify Ctrl and Alt modifier chords release immediately when the modifier lifts first.
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_EQUALS, down = true, ctrl = true))
        assertTrue(controller.axes.value.zoomDelta > 0.5f)
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_CTRL_LEFT, down = false, ctrl = false))
        assertEquals(0f, controller.axes.value.zoomDelta, 1e-4f)

        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_UP, down = true, alt = true))
        assertTrue(controller.axes.value.lookPitch > 0.5f)
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_ALT_LEFT, down = false, alt = false))
        assertEquals(0f, controller.axes.value.lookPitch, 1e-4f)
    }

    @Test
    fun virtualAccessibilityNodeIdsAreDistinctForHudPrimsAndSceneObjects() {
        val hudId1 = app.linkpoint.viewer.world.WorldSurfaceView.hudVirtualId(101L)
        val hudId2 = app.linkpoint.viewer.world.WorldSurfaceView.hudVirtualId(102L)
        val sceneId1 = app.linkpoint.viewer.world.WorldSurfaceView.sceneVirtualId(101L)

        assertTrue(hudId1 > 0)
        assertTrue(sceneId1 > 0)
        assertFalse(hudId1 == hudId2)
        assertFalse("HUD and 3D scene virtual IDs for the same numeric localId must not collide", hudId1 == sceneId1)
    }

    @Test
    fun primaryFireAndReleaseControlsDefaultsAndDispatchWork() {
        val cfg = InputConfig.DEFAULT
        assertTrue("PRIMARY_FIRE must be holdable", WorldAction.PRIMARY_FIRE.isHold)
        assertFalse("RELEASE_CONTROLS must be discrete", WorldAction.RELEASE_CONTROLS.isHold)
        assertTrue(cfg.keyBindings[WorldAction.PRIMARY_FIRE]?.contains(KeyChord(KeyEvent.KEYCODE_SPACE)) == true)
        assertTrue(cfg.keyBindings[WorldAction.RELEASE_CONTROLS]?.contains(KeyChord(KeyEvent.KEYCODE_ESCAPE, shift = true)) == true)

        val controller = WorldInputController(cfg)
        controller.worldActive = true
        controller.viewportFocused = true

        val firedActions = ArrayList<WorldAction>()
        val job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined).launch {
            controller.actions.collect { firedActions += it }
        }
        try {
            // Holding Space sets primaryFire axis true; releasing clears it.
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_SPACE, down = true))
            assertTrue(controller.axes.value.primaryFire)
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_SPACE, down = false))
            assertFalse(controller.axes.value.primaryFire)

            // Shift+Esc emits discrete RELEASE_CONTROLS action.
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_ESCAPE, down = true, shift = true))
            assertEquals(listOf(WorldAction.RELEASE_CONTROLS), firedActions)
        } finally {
            job.cancel()
        }
    }

    @Test
    fun v2InputConfigPayloadParsesBackwardCompatiblyWithNewScriptControlActions() {
        val legacyV2Payload = """
            v=2
            deadzone=0.18
            sensitivity=1.25
            turnSpeed=2.3
            invertY=false
            invertX=false
            kb=true
            pad=true
            leftStickMode=SL_STRAFE
            k.MOVE_FORWARD=51:0:0:0
            g.JUMP_FLY_UP=96
        """.trimIndent()

        val parsed = InputConfig.parse(legacyV2Payload)
        assertEquals(0.18f, parsed.stickDeadzone, 1e-4f)
        assertEquals(1.25f, parsed.lookSensitivity, 1e-4f)
        assertTrue(parsed.keyBindings[WorldAction.PRIMARY_FIRE]?.contains(KeyChord(KeyEvent.KEYCODE_SPACE)) == true)
        assertTrue(parsed.keyBindings[WorldAction.RELEASE_CONTROLS]?.contains(KeyChord(KeyEvent.KEYCODE_ESCAPE, shift = true)) == true)

        // Round-trip serialization preserves customized PRIMARY_FIRE and RELEASE_CONTROLS bindings.
        val customized = parsed
            .withKeyBinding(WorldAction.PRIMARY_FIRE, KeyChord(KeyEvent.KEYCODE_J))
            .withKeyBinding(WorldAction.RELEASE_CONTROLS, KeyChord(KeyEvent.KEYCODE_K, ctrl = true))
            .withGamepadBinding(WorldAction.PRIMARY_FIRE, KeyEvent.KEYCODE_BUTTON_R2)
        val reparsed = InputConfig.parse(customized.serialize())
        assertTrue(reparsed.keyBindings[WorldAction.PRIMARY_FIRE]?.contains(KeyChord(KeyEvent.KEYCODE_J)) == true)
        assertTrue(reparsed.keyBindings[WorldAction.RELEASE_CONTROLS]?.contains(KeyChord(KeyEvent.KEYCODE_K, ctrl = true)) == true)
        assertEquals(KeyEvent.KEYCODE_BUTTON_R2, reparsed.gamepadBindings[WorldAction.PRIMARY_FIRE])
    }

    @Test
    fun repeatedKeyPressesEmitMultipleAxesButOnlyOneHardwareActiveTransition() {
        val controller = WorldInputController(InputConfig.DEFAULT)
        controller.worldActive = true
        controller.viewportFocused = true

        val axesEmissions = ArrayList<InputAxesState>()
        val hardwareActiveEmissions = ArrayList<Boolean>()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        val axesJob = scope.launch { controller.axes.collect { axesEmissions += it } }
        val hwJob = scope.launch { controller.hardwareActive.collect { hardwareActiveEmissions += it } }
        try {
            assertEquals(listOf(false), hardwareActiveEmissions)
            assertEquals(1, axesEmissions.size)

            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true))
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_D, down = true))
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = false))
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_A, down = true))
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_D, down = false))
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_A, down = false))

            assertTrue("Expected multiple axes emissions across key transitions, got ${axesEmissions.size}", axesEmissions.size >= 7)
            assertEquals(
                "hardwareActive must emit only initial false and a single transition to true",
                listOf(false, true),
                hardwareActiveEmissions,
            )
            assertEquals(controller.axes.value.hardwareActive, controller.hardwareActive.value)
        } finally {
            axesJob.cancel()
            hwJob.cancel()
        }
    }

    @Test
    fun analogStickBurstOf100MotionEventsEmits100AxesUpdatesButOnlyOneHardwareActiveTransition() {
        val controller = WorldInputController(InputConfig.DEFAULT)
        controller.worldActive = true

        val axesEmissions = ArrayList<InputAxesState>()
        val hardwareActiveEmissions = ArrayList<Boolean>()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        val axesJob = scope.launch { controller.axes.collect { axesEmissions += it } }
        val hwJob = scope.launch { controller.hardwareActive.collect { hardwareActiveEmissions += it } }
        try {
            // Simulate a 100-event burst of continuous analog gamepad stick motion (~1.6s at 60Hz)
            for (i in 1..100) {
                val frac = i / 100f
                controller.applyAnalogAxes(
                    lx = frac * 0.5f,
                    ly = -frac,
                    rx = frac * 0.25f,
                    ry = -frac * 0.25f,
                )
            }

            // Initial state + 100 distinct analog axis updates = 101 axes emissions
            assertEquals(101, axesEmissions.size)
            // Initial false + single transition to true = 2 emissions (0 redundant emissions across 99 subsequent events)
            assertEquals(listOf(false, true), hardwareActiveEmissions)
            assertTrue(controller.hardwareActive.value)
            assertEquals(controller.axes.value.hardwareActive, controller.hardwareActive.value)

            // clearHeld() and updateConfig() keep hardwareActive synchronized with InputAxesState.hardwareActive
            controller.clearHeld()
            assertEquals(controller.axes.value.hardwareActive, controller.hardwareActive.value)
            controller.updateConfig(InputConfig.DEFAULT.copy(stickDeadzone = 0.20f))
            assertEquals(controller.axes.value.hardwareActive, controller.hardwareActive.value)
            assertEquals(
                "clearHeld and updateConfig within the 10s window must not spuriously re-emit hardwareActive",
                listOf(false, true),
                hardwareActiveEmissions,
            )
        } finally {
            axesJob.cancel()
            hwJob.cancel()
        }
    }

    @Test
    fun worldScreenScopesHardwareActiveCollectionOutsideRootComposable() {
        val candidates = listOf(
            java.io.File("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt"),
            java.io.File("app/src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt"),
        )
        val worldScreenFile = candidates.firstOrNull { it.isFile }
            ?: error("Could not locate WorldScreen.kt from ${java.io.File(".").absolutePath}")
        val src = worldScreenFile.readText()

        assertFalse(
            "WorldScreen root must not collect host.worldInput.axes.collectAsState()",
            src.contains("host.worldInput.axes.collectAsState()"),
        )
        assertTrue(
            "WorldScreen movement loop must continue reading host.worldInput.axes.value directly outside composition",
            src.contains("host.worldInput.axes.value"),
        )
        assertTrue(
            "WorldScreen must pass host.worldInput.hardwareActive to scoped child composables",
            src.contains("hardwareActiveFlow = host.worldInput.hardwareActive"),
        )
        assertTrue(
            "WorldScreen must scope hardwareActive collection inside WorldCenterReticle",
            src.contains("private fun BoxScope.WorldCenterReticle("),
        )
        assertTrue(
            "WorldScreen must scope hardwareActive collection inside WorldMovementPadContainer",
            src.contains("private fun WorldMovementPadContainer("),
        )
    }

    @Test
    fun toggleMasterMuteDefaultsToAltMAndWorksGloballyWithoutDoubleTriggering() {
        val cfg = InputConfig.DEFAULT
        assertTrue(
            "TOGGLE_MASTER_MUTE must default to Alt+M",
            cfg.keyBindings[WorldAction.TOGGLE_MASTER_MUTE]?.contains(KeyChord(KeyEvent.KEYCODE_M, alt = true)) == true,
        )

        // Round-trip serialization preserves TOGGLE_MASTER_MUTE binding
        val parsed = InputConfig.parse(cfg.serialize())
        assertTrue(
            parsed.keyBindings[WorldAction.TOGGLE_MASTER_MUTE]?.contains(KeyChord(KeyEvent.KEYCODE_M, alt = true)) == true,
        )

        val controller = WorldInputController(cfg)

        // Off WorldScreen (e.g. LoginScreen / Chat tab / overlay open): onKeyEvent returns false, global fallback fires once on ACTION_DOWN.
        controller.worldActive = false
        assertFalse(controller.dispatchKeyDirect(KeyEvent.KEYCODE_M, down = true, alt = true))
        var globalToggles = 0
        assertTrue(
            controller.dispatchGlobalActionDirect(
                keyCode = KeyEvent.KEYCODE_M,
                down = true,
                alt = true,
                targetAction = WorldAction.TOGGLE_MASTER_MUTE,
                onTriggered = { globalToggles++ },
            ),
        )
        assertEquals(1, globalToggles)

        // Key repeat and ACTION_UP consume the chord without toggling again
        assertTrue(
            controller.dispatchGlobalActionDirect(
                keyCode = KeyEvent.KEYCODE_M,
                down = true,
                repeatCount = 1,
                alt = true,
                targetAction = WorldAction.TOGGLE_MASTER_MUTE,
                onTriggered = { globalToggles++ },
            ),
        )
        assertTrue(
            controller.dispatchGlobalActionDirect(
                keyCode = KeyEvent.KEYCODE_M,
                down = false,
                alt = true,
                targetAction = WorldAction.TOGGLE_MASTER_MUTE,
                onTriggered = { globalToggles++ },
            ),
        )
        assertEquals(1, globalToggles)

        // Plain M is TOGGLE_MOUSELOOK, not TOGGLE_MASTER_MUTE
        assertFalse(
            controller.dispatchGlobalActionDirect(
                keyCode = KeyEvent.KEYCODE_M,
                down = true,
                alt = false,
                targetAction = WorldAction.TOGGLE_MASTER_MUTE,
                onTriggered = { globalToggles++ },
            ),
        )
        assertEquals(1, globalToggles)

        // On WorldScreen with viewport focused, dispatchKeyDirect consumes Alt+M and emits TOGGLE_MASTER_MUTE
        controller.worldActive = true
        controller.viewportFocused = true
        val emitted = ArrayList<WorldAction>()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        val job = scope.launch { controller.actions.collect { emitted += it } }
        try {
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_M, down = true, alt = true))
            assertEquals(listOf(WorldAction.TOGGLE_MASTER_MUTE), emitted)
        } finally {
            job.cancel()
        }
    }

    @Test
    fun zoomDeltaWithoutRightTriggerSuppressesRightTriggerWhilePreservingLeftTriggerAndKeyboardZoom() {
        val controller = WorldInputController(InputConfig.DEFAULT)
        controller.worldActive = true
        controller.viewportFocused = true

        // 1. Partial analog R2 pull (above deadzone, below 0.55f fire threshold):
        // zoomDelta zooms in, rightTriggerPressed stays false, zoomDeltaWithoutRightTrigger stays 0.
        assertTrue(controller.dispatchMotionDirect(rawRightTrigger = 0.35f))
        assertTrue(controller.axes.value.zoomDelta > 0.05f)
        assertFalse(controller.axes.value.rightTriggerPressed)
        assertEquals(0f, controller.axes.value.zoomDeltaWithoutRightTrigger, 1e-4f)

        // 2. Full analog R2 hold: zoomDelta zooms in, rightTriggerPressed is true,
        // zoomDeltaWithoutRightTrigger stays 0.
        assertTrue(controller.dispatchMotionDirect(rawRightTrigger = 1.0f))
        assertTrue(controller.axes.value.zoomDelta > 0.5f)
        assertTrue(controller.axes.value.rightTriggerPressed)
        assertEquals(0f, controller.axes.value.zoomDeltaWithoutRightTrigger, 1e-4f)

        // 3. L2 analog zoom-out while R2 is still held: zoomDeltaWithoutRightTrigger still zooms out.
        assertTrue(controller.dispatchMotionDirect(rawLeftTrigger = 1.0f, rawRightTrigger = 1.0f))
        assertEquals(-1f, controller.axes.value.zoomDeltaWithoutRightTrigger, 1e-4f)

        // Release both triggers.
        assertTrue(controller.dispatchMotionDirect(rawLeftTrigger = 0.0f, rawRightTrigger = 0.0f))
        assertEquals(0f, controller.axes.value.zoomDelta, 1e-4f)
        assertEquals(0f, controller.axes.value.zoomDeltaWithoutRightTrigger, 1e-4f)

        // 4. Digital R2 press (KEYCODE_BUTTON_R2 without analog axis):
        // zoomDelta is +1, rightTriggerPressed is true, zoomDeltaWithoutRightTrigger stays 0.
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_R2, down = true, isGamepad = true))
        assertEquals(1f, controller.axes.value.zoomDelta, 1e-4f)
        assertTrue(controller.axes.value.rightTriggerPressed)
        assertEquals(0f, controller.axes.value.zoomDeltaWithoutRightTrigger, 1e-4f)

        // 5. Keyboard ZOOM_IN (Ctrl + '=') works even while digital R2 is held.
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_EQUALS, down = true, ctrl = true))
        assertEquals(1f, controller.axes.value.zoomDeltaWithoutRightTrigger, 1e-4f)
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_EQUALS, down = false, ctrl = true))
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_R2, down = false, isGamepad = true))
        assertEquals(0f, controller.axes.value.zoomDeltaWithoutRightTrigger, 1e-4f)

        // 6. Keyboard ZOOM_OUT (Ctrl + '-') works independently.
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_MINUS, down = true, ctrl = true))
        assertEquals(-1f, controller.axes.value.zoomDelta, 1e-4f)
        assertEquals(-1f, controller.axes.value.zoomDeltaWithoutRightTrigger, 1e-4f)
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_MINUS, down = false, ctrl = true))
        assertEquals(0f, controller.axes.value.zoomDeltaWithoutRightTrigger, 1e-4f)

        // 7. Standalone L2 digital press still zooms out.
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_L2, down = true, isGamepad = true))
        assertEquals(-1f, controller.axes.value.zoomDeltaWithoutRightTrigger, 1e-4f)
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_L2, down = false, isGamepad = true))
        assertEquals(0f, controller.axes.value.zoomDeltaWithoutRightTrigger, 1e-4f)

        // 8. Rebinding ZOOM_IN to a non-R2 gamepad button preserves zoomDeltaWithoutRightTrigger.
        controller.updateConfig(
            InputConfig.DEFAULT.withGamepadBinding(WorldAction.ZOOM_IN, KeyEvent.KEYCODE_BUTTON_R1),
        )
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_R1, down = true, isGamepad = true))
        assertEquals(1f, controller.axes.value.zoomDelta, 1e-4f)
        assertEquals(1f, controller.axes.value.zoomDeltaWithoutRightTrigger, 1e-4f)
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_R1, down = false, isGamepad = true))
        assertEquals(0f, controller.axes.value.zoomDeltaWithoutRightTrigger, 1e-4f)
    }

    @Test
    fun rightTriggerPressedIsGatedOnDefaultR2ZoomBindingForAnalogAndDigitalInput() {
        val controller = WorldInputController(InputConfig.DEFAULT)
        controller.worldActive = true
        controller.viewportFocused = true

        // 1. Default ZOOM_IN binding on R2: analog pull >= 0.55f and digital press set rightTriggerPressed.
        assertTrue(controller.dispatchMotionDirect(rawRightTrigger = 0.35f))
        assertFalse(controller.axes.value.rightTriggerPressed)
        assertFalse(controller.axes.value.primaryFire)

        assertTrue(controller.dispatchMotionDirect(rawRightTrigger = 1.0f))
        assertTrue(controller.axes.value.rightTriggerPressed)
        assertFalse(controller.axes.value.primaryFire)
        assertTrue(controller.axes.value.zoomDelta > 0.5f)

        assertTrue(controller.dispatchMotionDirect(rawRightTrigger = 0.0f))
        assertFalse(controller.axes.value.rightTriggerPressed)
        assertFalse(controller.axes.value.primaryFire)

        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_R2, down = true, isGamepad = true))
        assertTrue(controller.axes.value.rightTriggerPressed)
        assertFalse(controller.axes.value.primaryFire)
        assertEquals(1f, controller.axes.value.zoomDelta, 1e-4f)

        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_R2, down = false, isGamepad = true))
        assertFalse(controller.axes.value.rightTriggerPressed)
        assertFalse(controller.axes.value.primaryFire)

        // 2. Unbound R2: neither analog pull nor digital press sets rightTriggerPressed or primaryFire.
        controller.updateConfig(
            InputConfig.DEFAULT.withGamepadButtonMapped(KeyEvent.KEYCODE_BUTTON_R2, null),
        )
        assertTrue(controller.dispatchMotionDirect(rawRightTrigger = 1.0f))
        assertFalse(controller.axes.value.rightTriggerPressed)
        assertFalse(controller.axes.value.primaryFire)
        assertEquals(0f, controller.axes.value.zoomDelta, 1e-4f)

        assertTrue(controller.dispatchMotionDirect(rawRightTrigger = 0.0f))
        assertFalse(controller.axes.value.rightTriggerPressed)

        assertFalse(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_R2, down = true, isGamepad = true))
        assertFalse(controller.axes.value.rightTriggerPressed)
        assertFalse(controller.axes.value.primaryFire)
        assertEquals(0f, controller.axes.value.zoomDelta, 1e-4f)

        assertFalse(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_R2, down = false, isGamepad = true))
        assertFalse(controller.axes.value.rightTriggerPressed)

        // 3. Rebound R2 (e.g. JUMP_FLY_UP): triggers the rebound action without setting rightTriggerPressed or primaryFire.
        controller.updateConfig(
            InputConfig.DEFAULT.withGamepadButtonMapped(KeyEvent.KEYCODE_BUTTON_R2, WorldAction.JUMP_FLY_UP),
        )
        assertTrue(controller.dispatchMotionDirect(rawRightTrigger = 1.0f))
        assertFalse(controller.axes.value.rightTriggerPressed)
        assertFalse(controller.axes.value.primaryFire)
        assertEquals(1f, controller.axes.value.moveUp, 1e-4f)
        assertEquals(0f, controller.axes.value.zoomDelta, 1e-4f)

        assertTrue(controller.dispatchMotionDirect(rawRightTrigger = 0.0f))
        assertFalse(controller.axes.value.rightTriggerPressed)
        assertEquals(0f, controller.axes.value.moveUp, 1e-4f)

        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_R2, down = true, isGamepad = true))
        assertFalse(controller.axes.value.rightTriggerPressed)
        assertFalse(controller.axes.value.primaryFire)
        assertEquals(1f, controller.axes.value.moveUp, 1e-4f)
        assertEquals(0f, controller.axes.value.zoomDelta, 1e-4f)

        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_R2, down = false, isGamepad = true))
        assertFalse(controller.axes.value.rightTriggerPressed)
        assertEquals(0f, controller.axes.value.moveUp, 1e-4f)

        // 4. Explicit PRIMARY_FIRE bound to R2: analog and digital inputs drive primaryFire directly while rightTriggerPressed stays false.
        controller.updateConfig(
            InputConfig.DEFAULT.withGamepadButtonMapped(KeyEvent.KEYCODE_BUTTON_R2, WorldAction.PRIMARY_FIRE),
        )
        assertTrue(controller.dispatchMotionDirect(rawRightTrigger = 1.0f))
        assertTrue(controller.axes.value.primaryFire)
        assertFalse(controller.axes.value.rightTriggerPressed)
        assertEquals(0f, controller.axes.value.zoomDelta, 1e-4f)

        assertTrue(controller.dispatchMotionDirect(rawRightTrigger = 0.0f))
        assertFalse(controller.axes.value.primaryFire)
        assertFalse(controller.axes.value.rightTriggerPressed)

        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_R2, down = true, isGamepad = true))
        assertTrue(controller.axes.value.primaryFire)
        assertFalse(controller.axes.value.rightTriggerPressed)
        assertEquals(0f, controller.axes.value.zoomDelta, 1e-4f)

        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_R2, down = false, isGamepad = true))
        assertFalse(controller.axes.value.primaryFire)
        assertFalse(controller.axes.value.rightTriggerPressed)

        // 5. Live rebinding while R2 is held clears held trigger state immediately.
        controller.updateConfig(InputConfig.DEFAULT)
        assertTrue(controller.dispatchMotionDirect(rawRightTrigger = 1.0f))
        assertTrue(controller.axes.value.rightTriggerPressed)

        controller.updateConfig(
            InputConfig.DEFAULT.withGamepadButtonMapped(KeyEvent.KEYCODE_BUTTON_R2, null),
        )
        assertFalse(controller.axes.value.rightTriggerPressed)
        assertFalse(controller.axes.value.primaryFire)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun hardwareActiveExpiresAfterTenSecondsOfKeyboardAndAnalogInactivity() = runTest {
        val baseClockMs = 1_000L
        val controller = WorldInputController(
            initialConfig = InputConfig.DEFAULT,
            clockMs = { baseClockMs + testScheduler.currentTime },
            expiryScope = backgroundScope,
            connectedGamepadsProvider = { emptyList() },
        )
        controller.worldActive = true
        controller.viewportFocused = true

        val hardwareActiveEmissions = ArrayList<Boolean>()
        val collectJob = backgroundScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) {
            controller.hardwareActive.collect { hardwareActiveEmissions += it }
        }
        try {
            assertFalse(controller.hardwareActive.value)
            assertFalse(controller.axes.value.hardwareActive)

            // 1. Hold keyboard input activates hardwareActive and expires at 10s.
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true))
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = false))
            assertTrue(controller.hardwareActive.value)
            assertTrue(controller.axes.value.hardwareActive)

            advanceTimeBy(WorldInputController.HARDWARE_ACTIVE_TIMEOUT_MS - 1L)
            runCurrent()
            assertTrue("hardwareActive must remain true before 10s elapsed", controller.hardwareActive.value)
            assertTrue(controller.axes.value.hardwareActive)

            advanceTimeBy(1L)
            runCurrent()
            assertFalse("hardwareActive must expire at 10s of keyboard inactivity", controller.hardwareActive.value)
            assertFalse(controller.axes.value.hardwareActive)

            // 2. Continuous analog burst extends the single coalesced expiry window to 10s after the last event.
            for (step in 1..10) {
                controller.applyAnalogAxes(lx = step * 0.05f, ly = -0.5f)
                if (step < 10) {
                    advanceTimeBy(100L)
                    runCurrent()
                }
            }
            assertTrue(controller.hardwareActive.value)
            assertTrue(controller.axes.value.hardwareActive)

            // 10s after the first analog event (only 9.1s after the last) must still be active.
            advanceTimeBy(WorldInputController.HARDWARE_ACTIVE_TIMEOUT_MS - 900L)
            runCurrent()
            assertTrue("Coalesced timer must not expire before 10s after the final analog event", controller.hardwareActive.value)

            // Remaining 899ms -> still active; final 1ms -> expires.
            advanceTimeBy(899L)
            runCurrent()
            assertTrue(controller.hardwareActive.value)
            advanceTimeBy(1L)
            runCurrent()
            assertFalse("hardwareActive must expire 10s after the last analog event", controller.hardwareActive.value)
            assertFalse(controller.axes.value.hardwareActive)

            // 3. Discrete (non-hold) keyboard action also activates and expires after 10s.
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_F, down = true))
            assertTrue(controller.hardwareActive.value)
            assertTrue(controller.axes.value.hardwareActive)

            advanceTimeBy(WorldInputController.HARDWARE_ACTIVE_TIMEOUT_MS)
            runCurrent()
            assertFalse(controller.hardwareActive.value)
            assertFalse(controller.axes.value.hardwareActive)

            assertEquals(listOf(false, true, false, true, false, true, false), hardwareActiveEmissions)
        } finally {
            collectJob.cancel()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun gamepadConnectActivatesHardwareImmediatelyAndDisconnectResetsImmediately() = runTest {
        var connected = emptyList<String>()
        val baseClockMs = 1_000L
        val controller = WorldInputController(
            initialConfig = InputConfig.DEFAULT,
            clockMs = { baseClockMs + testScheduler.currentTime },
            expiryScope = backgroundScope,
            connectedGamepadsProvider = { connected },
        )
        controller.worldActive = true

        controller.refreshConnectedGamepads()
        assertFalse(controller.hardwareActive.value)
        assertFalse(controller.axes.value.hardwareActive)

        // Connecting a gamepad immediately activates hardwareActive.
        connected = listOf("Xbox Wireless Controller")
        controller.refreshConnectedGamepads()
        assertEquals(listOf("Xbox Wireless Controller"), controller.connectedGamepads.value)
        assertTrue(controller.hardwareActive.value)
        assertTrue(controller.axes.value.hardwareActive)

        // Analog input while connected keeps hardwareActive true even past 10s because the pad is still connected.
        assertTrue(controller.dispatchMotionDirect(rawLeftY = -1.0f))
        assertTrue(controller.axes.value.moveForward > 0.5f)
        advanceTimeBy(WorldInputController.HARDWARE_ACTIVE_TIMEOUT_MS + 5_000L)
        runCurrent()
        assertTrue(controller.hardwareActive.value)
        assertTrue(controller.axes.value.hardwareActive)

        // Fresh analog input followed immediately by unplugging the gamepad resets hardwareActive right away.
        assertTrue(controller.dispatchMotionDirect(rawLeftY = -0.8f))
        connected = emptyList()
        app.linkpoint.viewer.handleInputDeviceRemoved(controller)
        assertTrue(controller.connectedGamepads.value.isEmpty())
        assertEquals(0f, controller.axes.value.moveForward, 1e-4f)
        assertFalse("Unplugging the last gamepad must clear hardwareActive immediately", controller.hardwareActive.value)
        assertFalse(controller.axes.value.hardwareActive)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun unrelatedGamepadRemovalPreservesRecentKeyboardActivityUntilTimeout() = runTest {
        var connected = listOf("DualSense Wireless Controller")
        val baseClockMs = 1_000L
        val controller = WorldInputController(
            initialConfig = InputConfig.DEFAULT,
            clockMs = { baseClockMs + testScheduler.currentTime },
            expiryScope = backgroundScope,
            connectedGamepadsProvider = { connected },
        )
        controller.worldActive = true
        controller.viewportFocused = true
        controller.refreshConnectedGamepads()

        // Active gamepad input and recent keyboard input.
        assertTrue(controller.dispatchMotionDirect(rawLeftY = -0.9f))
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true))
        assertTrue(controller.hardwareActive.value)

        // Advance 3s, then remove the gamepad: held state clears, but recent keyboard activity stays active.
        advanceTimeBy(3_000L)
        runCurrent()
        connected = emptyList()
        app.linkpoint.viewer.handleInputDeviceRemoved(controller)
        assertEquals(0f, controller.axes.value.moveForward, 1e-4f)
        assertTrue("Recent keyboard activity must survive unrelated gamepad removal", controller.hardwareActive.value)
        assertTrue(controller.axes.value.hardwareActive)

        // Remaining 7s window for the keyboard press still expires on schedule.
        advanceTimeBy(WorldInputController.HARDWARE_ACTIVE_TIMEOUT_MS - 3_000L - 1L)
        runCurrent()
        assertTrue(controller.hardwareActive.value)

        advanceTimeBy(1L)
        runCurrent()
        assertFalse(controller.hardwareActive.value)
        assertFalse(controller.axes.value.hardwareActive)
    }

    @Test
    fun fakeClockNearZeroDoesNotReportHardwareActiveBeforeFirstEvent() {
        val controller = WorldInputController(
            initialConfig = InputConfig.DEFAULT,
            clockMs = { 500L },
            connectedGamepadsProvider = { emptyList() },
        )
        controller.clearHeld()
        controller.refreshConnectedGamepads()
        controller.refreshHardwareActive()

        assertFalse(controller.hardwareActive.value)
        assertFalse(controller.axes.value.hardwareActive)
    }

    @Test
    fun shiftFallbackSupportsDiagonalStrafingAndVerticalMovement() {
        val controller = WorldInputController(InputConfig.DEFAULT)
        controller.worldActive = true
        controller.viewportFocused = true

        // Diagonal forward-left strafe: Shift+A followed by Shift+W.
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_A, down = true, shift = true))
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true, shift = true))
        assertEquals(1f, controller.axes.value.moveStrafe, 1e-4f)
        assertEquals(1f, controller.axes.value.moveForward, 1e-4f)
        assertEquals(0f, controller.axes.value.turnYaw, 1e-4f)

        // Release W while still holding Shift+A -> forward clears, strafe continues.
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = false, shift = true))
        assertEquals(0f, controller.axes.value.moveForward, 1e-4f)
        assertEquals(1f, controller.axes.value.moveStrafe, 1e-4f)

        // Vertical flight/jump/crouch while strafing: E / PgUp and C / PgDn.
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_E, down = true, shift = true))
        assertEquals(1f, controller.axes.value.moveUp, 1e-4f)
        assertEquals(1f, controller.axes.value.moveStrafe, 1e-4f)
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_E, down = false, shift = true))
        assertEquals(0f, controller.axes.value.moveUp, 1e-4f)

        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_PAGE_UP, down = true, shift = true))
        assertEquals(1f, controller.axes.value.moveUp, 1e-4f)
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_PAGE_UP, down = false, shift = true))
        assertEquals(0f, controller.axes.value.moveUp, 1e-4f)

        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_C, down = true, shift = true))
        assertEquals(-1f, controller.axes.value.moveUp, 1e-4f)
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_C, down = false, shift = true))
        assertEquals(0f, controller.axes.value.moveUp, 1e-4f)

        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_PAGE_DOWN, down = true, shift = true))
        assertEquals(-1f, controller.axes.value.moveUp, 1e-4f)
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_PAGE_DOWN, down = false, shift = true))
        assertEquals(0f, controller.axes.value.moveUp, 1e-4f)

        // Release Shift+A, then test backward-right strafe with Shift+D + Shift+S and arrow keys.
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_A, down = false, shift = true))
        assertEquals(0f, controller.axes.value.moveStrafe, 1e-4f)

        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_D, down = true, shift = true))
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_S, down = true, shift = true))
        assertEquals(-1f, controller.axes.value.moveStrafe, 1e-4f)
        assertEquals(-1f, controller.axes.value.moveForward, 1e-4f)
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_S, down = false, shift = true))
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_D, down = false, shift = true))

        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_LEFT, down = true, shift = true))
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_UP, down = true, shift = true))
        assertEquals(1f, controller.axes.value.moveStrafe, 1e-4f)
        assertEquals(1f, controller.axes.value.moveForward, 1e-4f)
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_UP, down = false, shift = true))
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_DOWN, down = true, shift = true))
        assertEquals(-1f, controller.axes.value.moveForward, 1e-4f)
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_DOWN, down = false, shift = true))
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_LEFT, down = false, shift = true))
        assertEquals(0f, controller.axes.value.moveStrafe, 1e-4f)
        assertEquals(0f, controller.axes.value.moveForward, 1e-4f)
    }

    @Test
    fun releasingShiftDuringDiagonalStrafeClearsStrafeWhileKeepingForwardActive() {
        val controller = WorldInputController(InputConfig.DEFAULT)
        controller.worldActive = true
        controller.viewportFocused = true

        // Hold Shift+A (STRAFE_LEFT) and Shift+W (fallback MOVE_FORWARD).
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_A, down = true, shift = true))
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true, shift = true))
        assertEquals(1f, controller.axes.value.moveStrafe, 1e-4f)
        assertEquals(1f, controller.axes.value.moveForward, 1e-4f)

        // Lifting Shift clears STRAFE_LEFT (which requires Shift) but keeps MOVE_FORWARD active.
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_SHIFT_LEFT, down = false, shift = false))
        assertEquals(0f, controller.axes.value.moveStrafe, 1e-4f)
        assertEquals(1f, controller.axes.value.moveForward, 1e-4f)

        // Releasing W afterwards clears MOVE_FORWARD cleanly.
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = false, shift = false))
        assertEquals(0f, controller.axes.value.moveForward, 1e-4f)
    }

    @Test
    fun shiftFallbackPreservesExactModifiersNonHoldActionsAndGlobalStrictMatching() {
        val controller = WorldInputController(InputConfig.DEFAULT)
        controller.worldActive = true
        controller.viewportFocused = true

        val emittedActions = ArrayList<WorldAction>()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        val job = scope.launch { controller.actions.collect { emittedActions += it } }
        try {
            // Exact Shift bindings still take precedence: Shift+A -> STRAFE_LEFT, Shift+D -> STRAFE_RIGHT,
            // Shift+Esc -> RELEASE_CONTROLS, Shift+Tab -> focus traversal (returns false).
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_A, down = true, shift = true))
            assertEquals(1f, controller.axes.value.moveStrafe, 1e-4f)
            assertEquals(0f, controller.axes.value.turnYaw, 1e-4f)
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_A, down = false, shift = true))

            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_D, down = true, shift = true))
            assertEquals(-1f, controller.axes.value.moveStrafe, 1e-4f)
            assertEquals(0f, controller.axes.value.turnYaw, 1e-4f)
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_D, down = false, shift = true))

            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_ESCAPE, down = true, shift = true))
            assertEquals(listOf(WorldAction.RELEASE_CONTROLS), emittedActions)
            assertFalse(controller.dispatchKeyDirect(KeyEvent.KEYCODE_TAB, down = true, shift = true))

            // Non-holdable movement (Shift+F -> TOGGLE_FLY) and non-movement holdable (Shift+Space -> PRIMARY_FIRE)
            // must not fall back.
            emittedActions.clear()
            assertFalse(controller.dispatchKeyDirect(KeyEvent.KEYCODE_F, down = true, shift = true))
            assertTrue(emittedActions.isEmpty())
            assertFalse(controller.dispatchKeyDirect(KeyEvent.KEYCODE_SPACE, down = true, shift = true))
            assertFalse(controller.axes.value.primaryFire)

            // Ctrl or Alt combinations must never fall back to movement:
            // Shift+Ctrl+S -> SIT_OR_STAND, Shift+Alt+S -> SIT_ON_GROUND, Shift+Ctrl+W / Shift+Alt+W -> unbound.
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_S, down = true, shift = true, ctrl = true))
            assertEquals(0f, controller.axes.value.moveForward, 1e-4f)
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_S, down = true, shift = true, alt = true))
            assertEquals(0f, controller.axes.value.moveForward, 1e-4f)
            assertEquals(listOf(WorldAction.SIT_OR_STAND, WorldAction.SIT_ON_GROUND), emittedActions)

            assertFalse(controller.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true, shift = true, ctrl = true))
            assertFalse(controller.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true, shift = true, alt = true))
            assertEquals(0f, controller.axes.value.moveForward, 1e-4f)

            // Even if SIT_OR_STAND and SIT_ON_GROUND are cleared, Shift+Ctrl+S and Shift+Alt+S must not fall back.
            val withoutSitBindings = InputConfig.DEFAULT
                .withKeyBinding(WorldAction.SIT_OR_STAND, chord = null, slot = 0)
                .withKeyBinding(WorldAction.SIT_ON_GROUND, chord = null, slot = 0)
            controller.updateConfig(withoutSitBindings)
            assertFalse(controller.dispatchKeyDirect(KeyEvent.KEYCODE_S, down = true, shift = true, ctrl = true))
            assertFalse(controller.dispatchKeyDirect(KeyEvent.KEYCODE_S, down = true, shift = true, alt = true))
            assertEquals(0f, controller.axes.value.moveForward, 1e-4f)

            // dispatchGlobalActionDirect keeps strict exact matching (no Shift fallback).
            var triggered = 0
            assertFalse(
                controller.dispatchGlobalActionDirect(
                    keyCode = KeyEvent.KEYCODE_W,
                    down = true,
                    shift = true,
                    targetAction = WorldAction.MOVE_FORWARD,
                    onTriggered = { triggered++ },
                ),
            )
            assertEquals(0, triggered)
        } finally {
            job.cancel()
        }
    }

    @Test
    fun dockedPanelAllowsHardwareLocomotionWhileFocusAndModalOverlayStillGateInput() {
        val controller = WorldInputController(InputConfig.DEFAULT)
        controller.worldActive = true
        controller.overlayOpen = false // Docked viewport tool or Camera Controls open (non-modal)
        controller.viewportFocused = true
        controller.textInputFocused = false

        val emittedActions = ArrayList<WorldAction>()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        val job = scope.launch { controller.actions.collect { emittedActions += it } }
        try {
            // 1. Physical keyboard locomotion, turning, jump/fly, crouch, and sit stay active while docked panel is open.
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true))
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_D, down = true))
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_E, down = true))
            assertTrue(controller.axes.value.moveForward > 0.5f)
            assertTrue(controller.axes.value.turnYaw < -0.5f)
            assertTrue(controller.axes.value.moveUp > 0.5f)

            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_E, down = false))
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_C, down = true))
            assertTrue(controller.axes.value.moveUp < -0.5f)
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_C, down = false))

            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_F, down = true))
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_S, down = true, shift = true, ctrl = true))
            assertEquals(listOf(WorldAction.TOGGLE_FLY, WorldAction.SIT_OR_STAND), emittedActions)

            // Gamepad left stick & buttons also remain active while docked panel is open.
            assertTrue(controller.dispatchMotionDirect(rawLeftY = -1f))
            assertTrue(controller.axes.value.moveForward > 0.5f)
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_A, down = true, isGamepad = true))
            assertTrue(controller.axes.value.moveUp > 0.5f)
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_A, down = false, isGamepad = true))

            // 2. Moving keyboard focus into a docked panel sets viewportFocused = false, clears held axes,
            //    and passes Tab, Shift+Tab, Enter, Space, Escape, and D-pad keys through to Compose.
            controller.viewportFocused = false
            assertEquals(0f, controller.axes.value.moveForward, 1e-4f)
            assertEquals(0f, controller.axes.value.turnYaw, 1e-4f)
            val navKeys = listOf(
                KeyEvent.KEYCODE_TAB,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_SPACE,
                KeyEvent.KEYCODE_ESCAPE,
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT,
            )
            for (code in navKeys) {
                assertFalse("Key $code must pass through to focused docked panel", controller.dispatchKeyDirect(code, down = true))
            }
            assertFalse("Shift+Tab must pass through to focused docked panel", controller.dispatchKeyDirect(KeyEvent.KEYCODE_TAB, down = true, shift = true))

            // 3. Focusing a text field inside a docked panel suppresses both keyboard and gamepad world bindings.
            controller.textInputFocused = true
            assertFalse(controller.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true))
            assertFalse(controller.dispatchMotionDirect(rawLeftY = -1f))
            assertFalse(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_A, down = true, isGamepad = true))
            assertEquals(0f, controller.axes.value.moveForward, 1e-4f)

            // 4. Tapping the 3D viewport while the docked panel stays open restores viewportFocused and keyboard movement.
            controller.textInputFocused = false
            controller.viewportFocused = true
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true))
            assertTrue(controller.axes.value.moveForward > 0.5f)

            // 5. Opening a MODAL_SHEET tool or blocking dialog sets overlayOpen = true, clears held axes,
            //    and blocks both keyboard and gamepad world bindings.
            controller.overlayOpen = true
            assertEquals(0f, controller.axes.value.moveForward, 1e-4f)
            assertFalse(controller.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true))
            assertFalse(controller.dispatchMotionDirect(rawLeftY = -1f))
            assertFalse(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_A, down = true, isGamepad = true))
            assertEquals(0f, controller.axes.value.moveForward, 1e-4f)
        } finally {
            job.cancel()
        }
    }

    @Test
    fun overlappingDualKeyboardKeysStayHeldUntilLastKeyReleasesAndEmitSinglePulse() {
        val controller = WorldInputController(InputConfig.DEFAULT)
        controller.worldActive = true
        controller.viewportFocused = true

        val pulses = ArrayList<WorldAction>()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        val job = scope.launch { controller.movementPulses.collect { pulses += it } }
        try {
            // Press W then Up (both bound to MOVE_FORWARD): emits a single pulse on 0 -> 1 transition.
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true))
            assertEquals(1f, controller.axes.value.moveForward, 1e-4f)
            assertEquals(listOf(WorldAction.MOVE_FORWARD), pulses)

            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_UP, down = true))
            assertEquals(1f, controller.axes.value.moveForward, 1e-4f)
            assertEquals(listOf(WorldAction.MOVE_FORWARD), pulses)

            // Releasing W keeps MOVE_FORWARD active because Up is still held.
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = false))
            assertEquals(1f, controller.axes.value.moveForward, 1e-4f)

            // Releasing Up drops MOVE_FORWARD to 0.
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_UP, down = false))
            assertEquals(0f, controller.axes.value.moveForward, 1e-4f)

            // Pressing Up again transitions 0 -> 1 and emits a fresh pulse.
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_UP, down = true))
            assertEquals(1f, controller.axes.value.moveForward, 1e-4f)
            assertEquals(listOf(WorldAction.MOVE_FORWARD, WorldAction.MOVE_FORWARD), pulses)
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_UP, down = false))
            assertEquals(0f, controller.axes.value.moveForward, 1e-4f)
        } finally {
            job.cancel()
        }
    }

    @Test
    fun overlappingShiftFallbackAndModifierReleasePreservesRemainingHoldSources() {
        val controller = WorldInputController(InputConfig.DEFAULT)
        controller.worldActive = true
        controller.viewportFocused = true

        // Hold both Shift+A and Shift+Left (STRAFE_LEFT) plus Shift+W and Shift+Up (fallback MOVE_FORWARD).
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_A, down = true, shift = true))
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_LEFT, down = true, shift = true))
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true, shift = true))
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_UP, down = true, shift = true))
        assertEquals(1f, controller.axes.value.moveStrafe, 1e-4f)
        assertEquals(1f, controller.axes.value.moveForward, 1e-4f)

        // Release A with shift=false (modifier mismatch): removes only Shift+A, leaving Shift+Left active.
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_A, down = false, shift = false))
        assertEquals(1f, controller.axes.value.moveStrafe, 1e-4f)
        assertEquals(1f, controller.axes.value.moveForward, 1e-4f)

        // Lifting Shift clears Shift+Left (STRAFE_LEFT) while keeping both W and Up (MOVE_FORWARD) active.
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_SHIFT_LEFT, down = false, shift = false))
        assertEquals(0f, controller.axes.value.moveStrafe, 1e-4f)
        assertEquals(1f, controller.axes.value.moveForward, 1e-4f)

        // Releasing W leaves Up still holding MOVE_FORWARD until Up releases.
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = false, shift = false))
        assertEquals(1f, controller.axes.value.moveForward, 1e-4f)
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_UP, down = false, shift = false))
        assertEquals(0f, controller.axes.value.moveForward, 1e-4f)
    }

    @Test
    fun overlappingKeyboardAndGamepadHoldsPreserveActionAndZoomSeparation() {
        val controller = WorldInputController(InputConfig.DEFAULT)
        controller.worldActive = true
        controller.viewportFocused = true

        val pulses = ArrayList<WorldAction>()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        val job = scope.launch { controller.movementPulses.collect { pulses += it } }
        try {
            // Hold keyboard E and gamepad Button A (both JUMP_FLY_UP).
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_E, down = true))
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_A, down = true, isGamepad = true))
            assertEquals(1f, controller.axes.value.moveUp, 1e-4f)
            assertEquals(listOf(WorldAction.JUMP_FLY_UP), pulses)

            // Releasing keyboard E keeps JUMP_FLY_UP active while gamepad A stays held.
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_E, down = false))
            assertEquals(1f, controller.axes.value.moveUp, 1e-4f)

            // Releasing gamepad A clears JUMP_FLY_UP.
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_A, down = false, isGamepad = true))
            assertEquals(0f, controller.axes.value.moveUp, 1e-4f)

            // Hold digital R2 and keyboard Ctrl+= (both ZOOM_IN).
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_R2, down = true, isGamepad = true))
            assertEquals(1f, controller.axes.value.zoomDelta, 1e-4f)
            assertEquals(0f, controller.axes.value.zoomDeltaWithoutRightTrigger, 1e-4f)
            assertTrue(controller.axes.value.rightTriggerPressed)

            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_EQUALS, down = true, ctrl = true))
            assertEquals(1f, controller.axes.value.zoomDelta, 1e-4f)
            assertEquals(1f, controller.axes.value.zoomDeltaWithoutRightTrigger, 1e-4f)
            assertTrue(controller.axes.value.rightTriggerPressed)

            // Releasing Ctrl+= drops zoomDeltaWithoutRightTrigger back to 0 while digital R2 keeps zoomDelta at +1.
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_EQUALS, down = false, ctrl = true))
            assertEquals(1f, controller.axes.value.zoomDelta, 1e-4f)
            assertEquals(0f, controller.axes.value.zoomDeltaWithoutRightTrigger, 1e-4f)
            assertTrue(controller.axes.value.rightTriggerPressed)

            // Re-pressing Ctrl+= then lifting Ctrl removes only the keyboard chord, preserving gamepad R2.
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_EQUALS, down = true, ctrl = true))
            assertEquals(1f, controller.axes.value.zoomDeltaWithoutRightTrigger, 1e-4f)
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_CTRL_LEFT, down = false, ctrl = false))
            assertEquals(1f, controller.axes.value.zoomDelta, 1e-4f)
            assertEquals(0f, controller.axes.value.zoomDeltaWithoutRightTrigger, 1e-4f)
            assertTrue(controller.axes.value.rightTriggerPressed)

            // Releasing R2 clears ZOOM_IN completely.
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_R2, down = false, isGamepad = true))
            assertEquals(0f, controller.axes.value.zoomDelta, 1e-4f)
            assertEquals(0f, controller.axes.value.zoomDeltaWithoutRightTrigger, 1e-4f)
            assertFalse(controller.axes.value.rightTriggerPressed)
        } finally {
            job.cancel()
        }
    }

    @Test
    fun overlappingVirtualTriggerHandoffAndClearHeldResetAllSources() {
        val controller = WorldInputController(InputConfig.DEFAULT)
        controller.worldActive = true
        controller.viewportFocused = true

        // 1. Virtual analog R2 trigger overlapping with keyboard Ctrl+=.
        assertTrue(controller.dispatchMotionDirect(rawRightTrigger = 1.0f))
        assertEquals(1f, controller.axes.value.zoomDelta, 1e-4f)
        assertEquals(0f, controller.axes.value.zoomDeltaWithoutRightTrigger, 1e-4f)
        assertTrue(controller.axes.value.rightTriggerPressed)

        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_EQUALS, down = true, ctrl = true))
        assertEquals(1f, controller.axes.value.zoomDelta, 1e-4f)
        assertEquals(1f, controller.axes.value.zoomDeltaWithoutRightTrigger, 1e-4f)

        // Releasing analog R2 keeps keyboard ZOOM_IN active.
        assertTrue(controller.dispatchMotionDirect(rawRightTrigger = 0.0f))
        assertEquals(1f, controller.axes.value.zoomDelta, 1e-4f)
        assertEquals(1f, controller.axes.value.zoomDeltaWithoutRightTrigger, 1e-4f)
        assertFalse(controller.axes.value.rightTriggerPressed)

        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_EQUALS, down = false, ctrl = true))
        assertEquals(0f, controller.axes.value.zoomDelta, 1e-4f)
        assertEquals(0f, controller.axes.value.zoomDeltaWithoutRightTrigger, 1e-4f)

        // 2. Virtual HAT-to-digital handoff overlapping with keyboard W.
        val pulses = ArrayList<WorldAction>()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        val job = scope.launch { controller.movementPulses.collect { pulses += it } }
        try {
            assertTrue(controller.dispatchMotionDirect(hatY = -1.0f))
            assertEquals(1f, controller.axes.value.moveForward, 1e-4f)
            assertEquals(listOf(WorldAction.MOVE_FORWARD), pulses)

            // Overlapping keyboard W and hardware digital DPAD_UP handoff must not emit duplicate pulses.
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true))
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_UP, down = true, isGamepad = true))
            assertEquals(1f, controller.axes.value.moveForward, 1e-4f)
            assertEquals(listOf(WorldAction.MOVE_FORWARD), pulses)

            // Releasing W keeps MOVE_FORWARD held by the adopted digital DPAD_UP source.
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = false))
            assertEquals(1f, controller.axes.value.moveForward, 1e-4f)

            // Releasing digital DPAD_UP clears MOVE_FORWARD cleanly.
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_UP, down = false, isGamepad = true))
            assertEquals(0f, controller.axes.value.moveForward, 1e-4f)

            // 3. clearHeld resets all overlapping keyboard and gamepad sources across multiple actions.
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true))
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_UP, down = true))
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_UP, down = true, isGamepad = true))
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_E, down = true))
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_A, down = true, isGamepad = true))
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_EQUALS, down = true, ctrl = true))
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_R2, down = true, isGamepad = true))
            assertEquals(1f, controller.axes.value.moveForward, 1e-4f)
            assertEquals(1f, controller.axes.value.moveUp, 1e-4f)
            assertEquals(1f, controller.axes.value.zoomDelta, 1e-4f)
            assertEquals(1f, controller.axes.value.zoomDeltaWithoutRightTrigger, 1e-4f)

            pulses.clear()
            controller.clearHeld()
            assertEquals(0f, controller.axes.value.moveForward, 1e-4f)
            assertEquals(0f, controller.axes.value.moveUp, 1e-4f)
            assertEquals(0f, controller.axes.value.zoomDelta, 1e-4f)
            assertEquals(0f, controller.axes.value.zoomDeltaWithoutRightTrigger, 1e-4f)
            assertFalse(controller.axes.value.rightTriggerPressed)

            // After clearHeld, a fresh press transitions 0 -> 1 and emits a new pulse.
            assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true))
            assertEquals(1f, controller.axes.value.moveForward, 1e-4f)
            assertEquals(listOf(WorldAction.MOVE_FORWARD), pulses)
        } finally {
            job.cancel()
        }
    }

    @Test
    fun isGamepadKeyEventClassifiesGamepadDpadByDeviceSourcesWithoutBreakingKeyboardOrRemotes() {
        val controller = WorldInputController(InputConfig.DEFAULT)
        val dpadKeys = listOf(
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER,
        )

        // 1. Gamepad-capable devices emitting SOURCE_DPAD (or SOURCE_KEYBOARD) for D-pad keys classify as gamepad.
        val gamepadDeviceSources = InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_DPAD
        val joystickDeviceSources = InputDevice.SOURCE_JOYSTICK or InputDevice.SOURCE_DPAD
        for (keyCode in dpadKeys) {
            assertTrue(
                "Gamepad SOURCE_DPAD event for keyCode=$keyCode must classify as gamepad",
                controller.isGamepadKeyEvent(keyCode, InputDevice.SOURCE_DPAD, gamepadDeviceSources),
            )
            assertTrue(
                "Joystick SOURCE_DPAD event for keyCode=$keyCode must classify as gamepad",
                controller.isGamepadKeyEvent(keyCode, InputDevice.SOURCE_DPAD, joystickDeviceSources),
            )
            assertTrue(
                "Gamepad-capable device emitting D-pad keyCode=$keyCode with SOURCE_KEYBOARD must classify as gamepad",
                controller.isGamepadKeyEvent(keyCode, InputDevice.SOURCE_KEYBOARD, gamepadDeviceSources),
            )
        }
        assertTrue(
            "SOURCE_DPAD event from a gamepad-capable device must classify as gamepad",
            controller.isGamepadKeyEvent(KeyEvent.KEYCODE_UNKNOWN, InputDevice.SOURCE_DPAD, gamepadDeviceSources),
        )

        // 2. Physical keyboard arrow keys stay on the keyboard path.
        for (keyCode in dpadKeys) {
            assertFalse(
                "Physical keyboard arrow keyCode=$keyCode must stay on keyboard path",
                controller.isGamepadKeyEvent(keyCode, InputDevice.SOURCE_KEYBOARD, InputDevice.SOURCE_KEYBOARD),
            )
        }

        // 3. Standalone D-pad remotes and Switch Access (no SOURCE_GAMEPAD/SOURCE_JOYSTICK) stay on keyboard path.
        val remoteSources = InputDevice.SOURCE_DPAD or InputDevice.SOURCE_KEYBOARD
        for (keyCode in dpadKeys) {
            assertFalse(
                "Standalone D-pad remote keyCode=$keyCode must stay on keyboard path",
                controller.isGamepadKeyEvent(keyCode, InputDevice.SOURCE_DPAD, InputDevice.SOURCE_DPAD),
            )
            assertFalse(
                "Remote with SOURCE_DPAD|SOURCE_KEYBOARD keyCode=$keyCode must stay on keyboard path",
                controller.isGamepadKeyEvent(keyCode, InputDevice.SOURCE_DPAD, remoteSources),
            )
        }

        // 4. Hybrid keyboard-gamepad devices: D-pad & gamepad buttons -> gamepad; normal keyboard keys -> keyboard.
        val hybridSources = InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_KEYBOARD or InputDevice.SOURCE_DPAD
        val normalKeyboardKeys = listOf(
            KeyEvent.KEYCODE_W,
            KeyEvent.KEYCODE_A,
            KeyEvent.KEYCODE_ESCAPE,
            KeyEvent.KEYCODE_BACK,
            KeyEvent.KEYCODE_TAB,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_SPACE,
            KeyEvent.KEYCODE_M,
        )
        for (keyCode in normalKeyboardKeys) {
            assertFalse(
                "Hybrid device normal keyboard keyCode=$keyCode must stay on keyboard path",
                controller.isGamepadKeyEvent(keyCode, InputDevice.SOURCE_KEYBOARD, hybridSources),
            )
        }
        assertTrue(
            "Hybrid device D-pad key must classify as gamepad",
            controller.isGamepadKeyEvent(KeyEvent.KEYCODE_DPAD_LEFT, InputDevice.SOURCE_DPAD, hybridSources),
        )
        assertTrue(
            "Hybrid device gamepad button must classify as gamepad",
            controller.isGamepadKeyEvent(KeyEvent.KEYCODE_BUTTON_A, InputDevice.SOURCE_KEYBOARD, hybridSources),
        )

        // 5. Null device sources (deviceSources = 0 on synthetic KeyEvents) fall back to eventSource and button codes.
        assertFalse(
            "Synthetic SOURCE_DPAD event with null device must stay on keyboard path",
            controller.isGamepadKeyEvent(KeyEvent.KEYCODE_DPAD_UP, InputDevice.SOURCE_DPAD, 0),
        )
        assertTrue(
            "Synthetic SOURCE_GAMEPAD event with null device must classify as gamepad",
            controller.isGamepadKeyEvent(KeyEvent.KEYCODE_DPAD_UP, InputDevice.SOURCE_GAMEPAD, 0),
        )
        assertTrue(
            "Synthetic SOURCE_JOYSTICK event with null device must classify as gamepad",
            controller.isGamepadKeyEvent(KeyEvent.KEYCODE_DPAD_DOWN, InputDevice.SOURCE_JOYSTICK, 0),
        )
        assertTrue(
            "Synthetic gamepad button code with null device and source=0 must classify as gamepad",
            controller.isGamepadKeyEvent(KeyEvent.KEYCODE_BUTTON_A, 0, 0),
        )
        assertFalse(
            "Synthetic keyboard key with null device and source=0 must stay on keyboard path",
            controller.isGamepadKeyEvent(KeyEvent.KEYCODE_W, 0, 0),
        )
    }

    @Test
    fun gamepadDpadClassifiedViaDeviceSourcesRoutesToGamepadPresetAndDeduplicatesHat() {
        val orbitPresetConfig = InputConfig.DEFAULT.withGamepadPreset(GamepadPreset.SL_CAMERA_ORBIT).copy(
            keyboardEnabled = false,
            gamepadEnabled = true,
        )
        val controller = WorldInputController(orbitPresetConfig)
        controller.worldActive = true
        controller.viewportFocused = false // Keyboard input is unfocused and disabled; gamepad must still work.
        controller.visualMapperActive = true

        val isGamepad = controller.isGamepadKeyEvent(
            keyCode = KeyEvent.KEYCODE_DPAD_LEFT,
            eventSource = InputDevice.SOURCE_DPAD,
            deviceSources = InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_DPAD,
        )
        assertTrue(isGamepad)

        // Pressing controller D-pad left activates ORBIT_LEFT (negative lookYaw), updates live state, and suppresses HAT duplicates.
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_LEFT, down = true, isGamepad = isGamepad))
        assertTrue("SL_CAMERA_ORBIT D-pad left should orbit camera left", controller.axes.value.lookYaw < -0.5f)
        assertTrue(KeyEvent.KEYCODE_DPAD_LEFT in controller.gamepadLive.value.pressedButtons)

        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_LEFT, down = false, isGamepad = isGamepad))
        assertEquals(0f, controller.axes.value.lookYaw, 1e-4f)
        assertFalse(KeyEvent.KEYCODE_DPAD_LEFT in controller.gamepadLive.value.pressedButtons)

        // Lingering HAT packet after digital D-pad release must be suppressed by digitalPadButtonsSeen.
        val _ = controller.dispatchMotionDirect(hatX = -1.0f)
        assertEquals(0f, controller.axes.value.lookYaw, 1e-4f)
    }

    @Test
    fun activeGamepadIdForHapticsTracksModalityRecencyAndRestoration() {
        var nowMs = 10_000L
        val connectedNames = listOf("Xbox Wireless Controller")
        val connectedIds = listOf(7)
        val controller = WorldInputController(
            initialConfig = InputConfig.DEFAULT,
            clockMs = { nowMs },
            connectedGamepadsProvider = { connectedNames },
            connectedGamepadIdsProvider = { connectedIds },
        )
        controller.worldActive = true
        controller.viewportFocused = true
        controller.refreshConnectedGamepads()

        assertEquals(InputModality.TOUCH, controller.activeInputModality.value)
        assertNull(controller.activeGamepadIdForHaptics())

        // Physical gamepad motion activates gamepad modality and haptic routing.
        assertTrue(controller.dispatchMotionDirect(rawLeftY = -0.8f, gamepadDeviceId = 7))
        assertEquals(InputModality.GAMEPAD, controller.activeInputModality.value)
        assertEquals(7, controller.activeGamepadDeviceId.value)
        assertEquals(7, controller.activeGamepadIdForHaptics())

        // Hardware keyboard input immediately switches modality away from gamepad while preserving connected diagnostics.
        nowMs += 500L
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true))
        assertEquals(InputModality.KEYBOARD, controller.activeInputModality.value)
        assertNull(controller.activeGamepadIdForHaptics())
        assertEquals(7, controller.activeGamepadDeviceId.value)
        assertEquals(connectedNames, controller.connectedGamepads.value)
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = false))

        // Subsequent physical gamepad key input restores haptic routing without reconnecting.
        nowMs += 500L
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_A, down = true, isGamepad = true, gamepadDeviceId = 7))
        assertEquals(InputModality.GAMEPAD, controller.activeInputModality.value)
        assertEquals(7, controller.activeGamepadIdForHaptics())
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_A, down = false, isGamepad = true, gamepadDeviceId = 7))

        // Non-touchscreen motion sources must not clear gamepad modality.
        controller.onTouchInteraction(InputDevice.SOURCE_JOYSTICK)
        controller.onTouchInteraction(InputDevice.SOURCE_GAMEPAD)
        controller.onTouchInteraction(InputDevice.SOURCE_MOUSE)
        controller.onTouchInteraction(InputDevice.SOURCE_UNKNOWN)
        assertEquals(InputModality.GAMEPAD, controller.activeInputModality.value)
        assertEquals(7, controller.activeGamepadIdForHaptics())

        // Touchscreen interaction immediately switches modality to TOUCH and clears haptic routing.
        nowMs += 500L
        controller.onTouchInteraction()
        assertEquals(InputModality.TOUCH, controller.activeInputModality.value)
        assertNull(controller.activeGamepadIdForHaptics())

        // Idle stick noise inside the deadzone must not hijack modality back to gamepad.
        nowMs += 500L
        assertTrue(controller.dispatchMotionDirect(rawLeftY = 0f, gamepadDeviceId = 7)) // release previous -0.8f stick
        controller.onTouchInteraction()
        assertEquals(InputModality.TOUCH, controller.activeInputModality.value)
        assertFalse(controller.dispatchMotionDirect(rawLeftX = 0.04f, rawLeftY = 0.04f, gamepadDeviceId = 7))
        assertEquals(InputModality.TOUCH, controller.activeInputModality.value)
        assertNull(controller.activeGamepadIdForHaptics())

        // Active gamepad stick deflection restores haptic routing.
        nowMs += 500L
        assertTrue(controller.dispatchMotionDirect(rawLeftY = -0.9f, gamepadDeviceId = 7))
        assertEquals(InputModality.GAMEPAD, controller.activeInputModality.value)
        assertEquals(7, controller.activeGamepadIdForHaptics())

        // Idle timeout expiry clears haptic routing once clockMs reaches HARDWARE_ACTIVE_TIMEOUT_MS.
        nowMs += WorldInputController.HARDWARE_ACTIVE_TIMEOUT_MS - 1L
        assertEquals(7, controller.activeGamepadIdForHaptics())
        nowMs += 1L
        assertNull(controller.activeGamepadIdForHaptics())
        assertEquals(7, controller.activeGamepadDeviceId.value)
        assertEquals(connectedNames, controller.connectedGamepads.value)

        // Picking up the controller again after timeout immediately restores haptic routing.
        nowMs += 2_000L
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_A, down = true, isGamepad = true, gamepadDeviceId = 7))
        assertEquals(7, controller.activeGamepadIdForHaptics())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun textInputFocusedStateMirrorsSetterAndEmitsTransitions() = runTest {
        val controller = WorldInputController(InputConfig.DEFAULT)
        controller.worldActive = true
        assertFalse(controller.textInputFocused)
        assertFalse(controller.textInputFocusedState.value)

        val observed = ArrayList<Boolean>()
        val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            controller.textInputFocusedState.collect { observed += it }
        }

        // Hold a movement key so we also confirm focus gain still clears held axes.
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true))
        assertTrue(controller.axes.value.moveForward > 0.5f)

        controller.textInputFocused = true
        assertTrue(controller.textInputFocused)
        assertTrue(controller.textInputFocusedState.value)
        assertEquals(0f, controller.axes.value.moveForward, 1e-4f)

        controller.textInputFocused = false
        assertFalse(controller.textInputFocused)
        assertFalse(controller.textInputFocusedState.value)

        assertEquals(listOf(false, true, false), observed)
        collectJob.cancel()
    }

    @Test
    fun digitalOrbitBindingsApplyInvertLookXAndInvertLookY() {
        val baseConfig = InputConfig.DEFAULT.withGamepadPreset(GamepadPreset.SL_CAMERA_ORBIT).copy(
            lookSensitivity = 1.5f,
            invertLookX = false,
            invertLookY = false,
        )
        val controller = WorldInputController(baseConfig)
        controller.worldActive = true
        controller.viewportFocused = true

        // Baseline (uninverted) directions for D-pad digital orbit bindings.
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_LEFT, down = true, isGamepad = true))
        assertEquals(-1.5f, controller.axes.value.lookYaw, 1e-4f)
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_LEFT, down = false, isGamepad = true))

        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_RIGHT, down = true, isGamepad = true))
        assertEquals(1.5f, controller.axes.value.lookYaw, 1e-4f)
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_RIGHT, down = false, isGamepad = true))

        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_UP, down = true, isGamepad = true))
        assertEquals(1.5f, controller.axes.value.lookPitch, 1e-4f)
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_UP, down = false, isGamepad = true))

        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_DOWN, down = true, isGamepad = true))
        assertEquals(-1.5f, controller.axes.value.lookPitch, 1e-4f)
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_DOWN, down = false, isGamepad = true))

        // Enabling invertLookX and invertLookY flips both digital yaw and pitch axes.
        controller.updateConfig(baseConfig.copy(invertLookX = true, invertLookY = true))

        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_LEFT, down = true, isGamepad = true))
        assertEquals(1.5f, controller.axes.value.lookYaw, 1e-4f)
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_LEFT, down = false, isGamepad = true))

        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_RIGHT, down = true, isGamepad = true))
        assertEquals(-1.5f, controller.axes.value.lookYaw, 1e-4f)
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_RIGHT, down = false, isGamepad = true))

        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_UP, down = true, isGamepad = true))
        assertEquals(-1.5f, controller.axes.value.lookPitch, 1e-4f)
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_UP, down = false, isGamepad = true))

        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_DOWN, down = true, isGamepad = true))
        assertEquals(1.5f, controller.axes.value.lookPitch, 1e-4f)
        assertTrue(controller.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_DOWN, down = false, isGamepad = true))
    }

    @Test
    fun gestureHotkeyDispatchesOnceOnNonRepeatDownAndConsumesActionUp() {
        val controller = WorldInputController(InputConfig.DEFAULT)
        controller.worldActive = true
        controller.viewportFocused = true

        val gesture = app.linkpoint.core.tools.ActiveGesture(
            itemId = java.util.UUID.randomUUID(),
            assetId = java.util.UUID.randomUUID(),
            name = "Wave",
            loaded = true,
            key = app.linkpoint.core.tools.GestureEngine.KEY_F2,
            mask = app.linkpoint.core.tools.GestureEngine.MASK_CONTROL,
        )
        val triggered = ArrayList<app.linkpoint.core.tools.ActiveGesture>()

        // Non-repeat ACTION_DOWN fires once and consumes
        assertTrue(
            controller.dispatchGestureHotkeyDirect(
                keyCode = KeyEvent.KEYCODE_F2,
                action = KeyEvent.ACTION_DOWN,
                repeatCount = 0,
                ctrl = true,
                activeGestures = listOf(gesture),
                onTriggered = { triggered += it },
            ),
        )
        assertEquals(listOf(gesture), triggered)

        // Key repeat is consumed without re-triggering
        assertTrue(
            controller.dispatchGestureHotkeyDirect(
                keyCode = KeyEvent.KEYCODE_F2,
                action = KeyEvent.ACTION_DOWN,
                repeatCount = 2,
                ctrl = true,
                activeGestures = listOf(gesture),
                onTriggered = { triggered += it },
            ),
        )
        assertEquals(1, triggered.size)

        // Matching ACTION_UP is consumed cleanly even if Ctrl was lifted first
        assertTrue(
            controller.dispatchGestureHotkeyDirect(
                keyCode = KeyEvent.KEYCODE_F2,
                action = KeyEvent.ACTION_UP,
                repeatCount = 0,
                ctrl = false,
                activeGestures = listOf(gesture),
                onTriggered = { triggered += it },
            ),
        )
        assertEquals(1, triggered.size)

        // Unbound key is not consumed
        assertFalse(
            controller.dispatchGestureHotkeyDirect(
                keyCode = KeyEvent.KEYCODE_F3,
                action = KeyEvent.ACTION_DOWN,
                repeatCount = 0,
                ctrl = true,
                activeGestures = listOf(gesture),
                onTriggered = { triggered += it },
            ),
        )
    }

    @Test
    fun gestureHotkeyRespectsWorldActionPriorityAndInputGating() {
        val customConfig = InputConfig.DEFAULT.withKeyBinding(
            WorldAction.TOGGLE_FLY,
            KeyChord(KeyEvent.KEYCODE_F2, ctrl = true),
        )
        val controller = WorldInputController(customConfig)
        controller.worldActive = true
        controller.viewportFocused = true

        val gestureF2 = app.linkpoint.core.tools.ActiveGesture(
            itemId = java.util.UUID.randomUUID(),
            assetId = java.util.UUID.randomUUID(),
            name = "Wave",
            loaded = true,
            key = app.linkpoint.core.tools.GestureEngine.KEY_F2,
            mask = app.linkpoint.core.tools.GestureEngine.MASK_CONTROL,
        )
        val gestureF5 = app.linkpoint.core.tools.ActiveGesture(
            itemId = java.util.UUID.randomUUID(),
            assetId = java.util.UUID.randomUUID(),
            name = "Cheer",
            loaded = true,
            key = app.linkpoint.core.tools.GestureEngine.KEY_F5,
            mask = app.linkpoint.core.tools.GestureEngine.MASK_SHIFT,
        )
        val gestures = listOf(gestureF2, gestureF5)
        var triggerCount = 0

        // WorldAction binding takes priority over gesture hotkey
        assertFalse(
            controller.dispatchGestureHotkeyDirect(
                keyCode = KeyEvent.KEYCODE_F2,
                action = KeyEvent.ACTION_DOWN,
                ctrl = true,
                activeGestures = gestures,
                onTriggered = { triggerCount++ },
            ),
        )
        assertEquals(0, triggerCount)

        // Blocked when textInputFocused
        controller.textInputFocused = true
        assertFalse(
            controller.dispatchGestureHotkeyDirect(
                keyCode = KeyEvent.KEYCODE_F5,
                action = KeyEvent.ACTION_DOWN,
                shift = true,
                activeGestures = gestures,
                onTriggered = { triggerCount++ },
            ),
        )
        controller.textInputFocused = false

        // Blocked when overlayOpen
        controller.overlayOpen = true
        assertFalse(
            controller.dispatchGestureHotkeyDirect(
                keyCode = KeyEvent.KEYCODE_F5,
                action = KeyEvent.ACTION_DOWN,
                shift = true,
                activeGestures = gestures,
                onTriggered = { triggerCount++ },
            ),
        )
        controller.overlayOpen = false

        // Blocked when captureListener != null
        controller.captureListener = {}
        assertFalse(
            controller.dispatchGestureHotkeyDirect(
                keyCode = KeyEvent.KEYCODE_F5,
                action = KeyEvent.ACTION_DOWN,
                shift = true,
                activeGestures = gestures,
                onTriggered = { triggerCount++ },
            ),
        )
        controller.captureListener = null

        // Blocked when viewport unfocused or world inactive or keyboard disabled
        controller.viewportFocused = false
        assertFalse(
            controller.dispatchGestureHotkeyDirect(
                keyCode = KeyEvent.KEYCODE_F5,
                action = KeyEvent.ACTION_DOWN,
                shift = true,
                activeGestures = gestures,
                onTriggered = { triggerCount++ },
            ),
        )
        controller.viewportFocused = true

        controller.worldActive = false
        assertFalse(
            controller.dispatchGestureHotkeyDirect(
                keyCode = KeyEvent.KEYCODE_F5,
                action = KeyEvent.ACTION_DOWN,
                shift = true,
                activeGestures = gestures,
                onTriggered = { triggerCount++ },
            ),
        )
        controller.worldActive = true

        controller.updateConfig(customConfig.copy(keyboardEnabled = false))
        assertFalse(
            controller.dispatchGestureHotkeyDirect(
                keyCode = KeyEvent.KEYCODE_F5,
                action = KeyEvent.ACTION_DOWN,
                shift = true,
                activeGestures = gestures,
                onTriggered = { triggerCount++ },
            ),
        )
        assertEquals(0, triggerCount)

        // Succeeds once all gates are clear
        controller.updateConfig(customConfig.copy(keyboardEnabled = true))
        assertTrue(
            controller.dispatchGestureHotkeyDirect(
                keyCode = KeyEvent.KEYCODE_F5,
                action = KeyEvent.ACTION_DOWN,
                shift = true,
                activeGestures = gestures,
                onTriggered = { triggerCount++ },
            ),
        )
        assertEquals(1, triggerCount)
    }
}
