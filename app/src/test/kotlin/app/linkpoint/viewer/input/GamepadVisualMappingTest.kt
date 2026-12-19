package app.linkpoint.viewer.input

import android.view.KeyEvent
import app.linkpoint.viewer.ui.ControllerMappingLabels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class GamepadVisualMappingTest {

    @Test
    fun standardSecondLifeGamepadDefaultsMatchJumpCameraAndMovementControls() {
        val cfg = InputConfig.DEFAULT
        assertEquals(GamepadPreset.SL_STANDARD, cfg.matchingGamepadPreset())

        // Jumping / Flying / Actions
        assertEquals(KeyEvent.KEYCODE_BUTTON_A, cfg.gamepadBindings[WorldAction.JUMP_FLY_UP])
        assertEquals(KeyEvent.KEYCODE_BUTTON_B, cfg.gamepadBindings[WorldAction.CROUCH_FLY_DOWN])
        assertEquals(KeyEvent.KEYCODE_BUTTON_X, cfg.gamepadBindings[WorldAction.INTERACT_RETICLE])
        assertEquals(KeyEvent.KEYCODE_BUTTON_Y, cfg.gamepadBindings[WorldAction.TOGGLE_FLY])
        assertEquals(KeyEvent.KEYCODE_BUTTON_L1, cfg.gamepadBindings[WorldAction.SIT_OR_STAND])
        assertEquals(KeyEvent.KEYCODE_BUTTON_L1, GamepadPreset.SL_STANDARD.bindings[WorldAction.SIT_OR_STAND])
        assertTrue(
            "L1 catalog hint should reference Sit / Stand",
            GamepadButtonCatalog.byKeyCode(KeyEvent.KEYCODE_BUTTON_L1)?.secondLifeHint?.contains("Sit", ignoreCase = true) == true,
        )

        // Camera rotation / zoom / mouselook / reset
        assertEquals(KeyEvent.KEYCODE_BUTTON_R1, cfg.gamepadBindings[WorldAction.TOGGLE_MOUSELOOK])
        assertEquals(KeyEvent.KEYCODE_BUTTON_L2, cfg.gamepadBindings[WorldAction.ZOOM_OUT])
        assertEquals(KeyEvent.KEYCODE_BUTTON_R2, cfg.gamepadBindings[WorldAction.ZOOM_IN])
        assertEquals(KeyEvent.KEYCODE_BUTTON_THUMBR, cfg.gamepadBindings[WorldAction.RESET_CAMERA])

        // Movement D-pad
        assertEquals(KeyEvent.KEYCODE_DPAD_UP, cfg.gamepadBindings[WorldAction.MOVE_FORWARD])
        assertEquals(KeyEvent.KEYCODE_DPAD_DOWN, cfg.gamepadBindings[WorldAction.MOVE_BACKWARD])
        assertEquals(KeyEvent.KEYCODE_DPAD_LEFT, cfg.gamepadBindings[WorldAction.TURN_LEFT])
        assertEquals(KeyEvent.KEYCODE_DPAD_RIGHT, cfg.gamepadBindings[WorldAction.TURN_RIGHT])
    }

    @Test
    fun visualButtonRebindReassignsAndUnbindsCleanly() {
        val initial = InputConfig.DEFAULT
        assertEquals(WorldAction.JUMP_FLY_UP, initial.actionForGamepadButton(KeyEvent.KEYCODE_BUTTON_A))
        assertEquals(WorldAction.TOGGLE_FLY, initial.actionForGamepadButton(KeyEvent.KEYCODE_BUTTON_Y))

        // Rebind physical Pad Y to Jump / Fly Up: clears previous owner of Y and moves Jump to Y
        val rebound = initial.withGamepadButtonMapped(KeyEvent.KEYCODE_BUTTON_Y, WorldAction.JUMP_FLY_UP)
        assertEquals(WorldAction.JUMP_FLY_UP, rebound.actionForGamepadButton(KeyEvent.KEYCODE_BUTTON_Y))
        assertNull("Previous owner Toggle Fly should no longer hold Pad Y", rebound.gamepadBindings[WorldAction.TOGGLE_FLY]?.takeIf { it != 0 })
        assertNull("Custom config should not match any built-in preset", rebound.matchingGamepadPreset())

        // Unbind Pad Y explicitly
        val cleared = rebound.withGamepadButtonMapped(KeyEvent.KEYCODE_BUTTON_Y, null)
        assertNull(cleared.actionForGamepadButton(KeyEvent.KEYCODE_BUTTON_Y))
        assertEquals(0, cleared.gamepadBindings[WorldAction.JUMP_FLY_UP])
    }

    @Test
    fun gamepadPresetsAndLeftStickModeRoundTripThroughSerialization() {
        val flycam = InputConfig.DEFAULT.withGamepadPreset(GamepadPreset.SL_CAMERA_ORBIT)
        assertEquals(GamepadPreset.SL_CAMERA_ORBIT, flycam.matchingGamepadPreset())
        assertEquals(LeftStickMode.SL_TURN, flycam.leftStickMode)
        assertEquals(KeyEvent.KEYCODE_DPAD_LEFT, flycam.gamepadBindings[WorldAction.ORBIT_LEFT])
        assertEquals(KeyEvent.KEYCODE_DPAD_RIGHT, flycam.gamepadBindings[WorldAction.ORBIT_RIGHT])

        val parsed = InputConfig.parse(flycam.serialize())
        assertEquals(LeftStickMode.SL_TURN, parsed.leftStickMode)
        assertEquals(GamepadPreset.SL_CAMERA_ORBIT, parsed.matchingGamepadPreset())
        assertEquals(KeyEvent.KEYCODE_DPAD_UP, parsed.gamepadBindings[WorldAction.ORBIT_UP])
        assertEquals(KeyEvent.KEYCODE_BUTTON_L1, parsed.gamepadBindings[WorldAction.SIT_OR_STAND])
    }

    @Test
    fun catalogCoversAllSixteenPhysicalControlsWithLabels() {
        val codes = GamepadButtonCatalog.ALL_BUTTONS.map { it.keyCode }
        assertEquals(16, codes.size)
        assertEquals(16, codes.distinct().size)

        for (spec in GamepadButtonCatalog.ALL_BUTTONS) {
            assertTrue(spec.shortGlyph.isNotBlank())
            assertTrue(spec.fullName.isNotBlank())
            assertTrue(spec.secondLifeHint.isNotBlank())
            assertNotNull(GamepadButtonCatalog.byKeyCode(spec.keyCode))
        }

        for (action in WorldAction.entries) {
            assertTrue(ControllerMappingLabels.shortActionLabel(action).isNotBlank())
        }
        assertEquals("Unbound", ControllerMappingLabels.shortActionLabel(null))
    }

    @Test
    fun visualMapperTelemetryTracksGamepadPressesInSettingsWithoutWorldActive() {
        val controller = WorldInputController(InputConfig.DEFAULT)
        controller.worldActive = false
        controller.visualMapperActive = true

        // Pressing physical A button updates live diagram highlights without consuming UI navigation
        assertFalse(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_A, down = true, isGamepad = true))
        assertTrue(KeyEvent.KEYCODE_BUTTON_A in controller.gamepadLive.value.pressedButtons)
        assertEquals(KeyEvent.KEYCODE_BUTTON_A, controller.gamepadLive.value.lastButtonCode)

        assertFalse(controller.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_A, down = false, isGamepad = true))
        assertFalse(KeyEvent.KEYCODE_BUTTON_A in controller.gamepadLive.value.pressedButtons)

        controller.visualMapperActive = false
        assertTrue(controller.gamepadLive.value.pressedButtons.isEmpty())
        assertNull(controller.gamepadLive.value.lastButtonCode)
    }

    @Test
    fun controllerMappingDiagramUsesAccessibleControlsAndNoRawMaterialControls() {
        val direct = File("src/main/kotlin/app/linkpoint/viewer/ui/ControllerMappingDiagram.kt")
        val file = if (direct.exists()) direct else File("app/src/main/kotlin/app/linkpoint/viewer/ui/ControllerMappingDiagram.kt")
        assertTrue(file.exists())
        val source = file.readText()
        val rawWidgetPattern = Regex("""(?<![A-Za-z0-9_])(Switch|Checkbox|RadioButton|Slider)\s*\(""")
        assertNull(rawWidgetPattern.find(source))
        assertFalse("Must not hardcode hex colors", source.contains("Color(0x"))
    }
}
