package app.linkpoint.viewer.ui

import android.view.KeyEvent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import app.linkpoint.core.worlds.MoveInput
import app.linkpoint.viewer.R
import app.linkpoint.viewer.input.InputConfig
import app.linkpoint.viewer.input.KeyChord
import app.linkpoint.viewer.input.WorldAction
import app.linkpoint.viewer.input.WorldInputController
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PlanetScreenAccessibilityTest {

    private fun resolvePlanetScreenSource(): File {
        val direct = File("src/main/kotlin/app/linkpoint/viewer/ui/PlanetScreen.kt")
        if (direct.exists()) return direct
        return File("app/src/main/kotlin/app/linkpoint/viewer/ui/PlanetScreen.kt")
    }

    @Test
    fun allEightMovementPadsExposeDescriptiveTextLabelsInsteadOfRawGlyphs() {
        val pads = PlanetScreenAccessibility.MOVEMENT_PADS
        assertEquals(8, pads.size)
        assertEquals(
            listOf(
                "Turn left",
                "Turn right",
                "Look up",
                "Look down",
                "Strafe left",
                "Strafe right",
                "Move forward",
                "Move backward",
            ),
            pads.map { it.contentDescription },
        )
        assertEquals(8, pads.map { it.tag }.toSet().size)
        for (pad in pads) {
            assertTrue("Pad ${pad.tag} description must not be blank", pad.contentDescription.isNotBlank())
            assertTrue(
                "Pad ${pad.tag} description must differ from raw glyph '${pad.glyph}'",
                pad.contentDescription != pad.glyph,
            )
        }
    }

    @Test
    fun viewportContentDescriptionIdentifiesPlanetSurface() {
        assertEquals(
            "3D planet viewport: My World",
            PlanetScreenAccessibility.viewportContentDescription("My World"),
        )
        assertEquals(
            "3D planet viewport",
            PlanetScreenAccessibility.viewportContentDescription("   "),
        )
        assertEquals(
            R.string.planet_viewport_content_description_named,
            PlanetScreenAccessibility.viewportContentDescriptionRes("My World"),
        )
        assertEquals(
            R.string.planet_viewport_content_description,
            PlanetScreenAccessibility.viewportContentDescriptionRes("   "),
        )
    }

    @Test
    fun flyToggleSemanticsExposeSwitchRoleToggleableStateAndSpokenStateDescription() {
        val offConfig = SemanticsConfiguration().apply(
            PlanetScreenAccessibility.buildFlyToggleSemantics(flying = false),
        )
        assertEquals(Role.Switch, offConfig[SemanticsProperties.Role])
        assertEquals(listOf("Fly"), offConfig[SemanticsProperties.ContentDescription])
        assertEquals("Flying off", offConfig[SemanticsProperties.StateDescription])
        assertEquals(ToggleableState.Off, offConfig[SemanticsProperties.ToggleableState])

        val onConfig = SemanticsConfiguration().apply(
            PlanetScreenAccessibility.buildFlyToggleSemantics(flying = true),
        )
        assertEquals(Role.Switch, onConfig[SemanticsProperties.Role])
        assertEquals(listOf("Fly"), onConfig[SemanticsProperties.ContentDescription])
        assertEquals("Flying on", onConfig[SemanticsProperties.StateDescription])
        assertEquals(ToggleableState.On, onConfig[SemanticsProperties.ToggleableState])
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun worldInputRoutesSpacebarJumpAndAscendADTurnShiftADStrafeAndFlyToggle() = runTest {
        val worldInput = WorldInputController(InputConfig.DEFAULT)
        worldInput.worldActive = true
        worldInput.viewportFocused = true
        val controller = PlanetInputController()
        var flyState = false

        val axesJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            combine(worldInput.axes, worldInput.config) { axes, config -> axes to config }
                .collect { (axes, config) ->
                    controller.updateHardwareInput(axes, config)
                }
        }
        val actionsJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            worldInput.actions.collect { action ->
                if (action == WorldAction.TOGGLE_FLY) {
                    flyState = !flyState
                    controller.setFly(flyState)
                }
            }
        }
        val pulsesJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            worldInput.movementPulses.collect { action ->
                if ((action == WorldAction.JUMP_FLY_UP || action == WorldAction.PRIMARY_FIRE) && !flyState) {
                    controller.triggerJump()
                }
            }
        }

        // W / S and Up / Down move forward and backward
        assertTrue(worldInput.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true))
        assertEquals(1.0, controller.consumeForTick().forward, 1e-6)
        assertTrue(worldInput.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = false))
        assertEquals(0.0, controller.consumeForTick().forward, 1e-6)

        assertTrue(worldInput.dispatchKeyDirect(KeyEvent.KEYCODE_S, down = true))
        assertEquals(-1.0, controller.consumeForTick().forward, 1e-6)
        assertTrue(worldInput.dispatchKeyDirect(KeyEvent.KEYCODE_S, down = false))
        assertEquals(0.0, controller.consumeForTick().forward, 1e-6)

        // Plain A / D turn left and right (not strafe)
        val expectedTurnRate = InputConfig.DEFAULT.turnSpeedRadPerSec.toDouble()
        assertTrue(worldInput.dispatchKeyDirect(KeyEvent.KEYCODE_A, down = true))
        val turnLeft = controller.consumeForTick()
        assertEquals(expectedTurnRate, turnLeft.yawRate, 1e-6)
        assertEquals(0.0, turnLeft.strafe, 1e-6)
        assertTrue(worldInput.dispatchKeyDirect(KeyEvent.KEYCODE_A, down = false))

        assertTrue(worldInput.dispatchKeyDirect(KeyEvent.KEYCODE_D, down = true))
        val turnRight = controller.consumeForTick()
        assertEquals(-expectedTurnRate, turnRight.yawRate, 1e-6)
        assertEquals(0.0, turnRight.strafe, 1e-6)
        assertTrue(worldInput.dispatchKeyDirect(KeyEvent.KEYCODE_D, down = false))

        // Shift+A / Shift+D strafe left and right
        assertTrue(worldInput.dispatchKeyDirect(KeyEvent.KEYCODE_A, down = true, shift = true))
        val strafeLeft = controller.consumeForTick()
        assertEquals(-1.0, strafeLeft.strafe, 1e-6)
        assertEquals(0.0, strafeLeft.yawRate, 1e-6)
        assertTrue(worldInput.dispatchKeyDirect(KeyEvent.KEYCODE_A, down = false, shift = true))

        assertTrue(worldInput.dispatchKeyDirect(KeyEvent.KEYCODE_D, down = true, shift = true))
        val strafeRight = controller.consumeForTick()
        assertEquals(1.0, strafeRight.strafe, 1e-6)
        assertEquals(0.0, strafeRight.yawRate, 1e-6)
        assertTrue(worldInput.dispatchKeyDirect(KeyEvent.KEYCODE_D, down = false, shift = true))

        // Fast Spacebar tap (down + up before next tick) latches a one-shot jump via PRIMARY_FIRE pulse
        assertTrue(worldInput.dispatchKeyDirect(KeyEvent.KEYCODE_SPACE, down = true))
        assertTrue(worldInput.dispatchKeyDirect(KeyEvent.KEYCODE_SPACE, down = false))
        assertTrue("Fast Spacebar tap must set jump=true on next tick", controller.consumeForTick().jump)
        assertFalse("One-shot Spacebar jump latch must clear on following tick", controller.consumeForTick().jump)

        // F toggles fly; holding Spacebar while flying keeps jump/ascend active until released
        assertTrue(worldInput.dispatchKeyDirect(KeyEvent.KEYCODE_F, down = true))
        assertTrue(worldInput.dispatchKeyDirect(KeyEvent.KEYCODE_F, down = false))
        assertTrue(flyState)
        assertTrue(worldInput.dispatchKeyDirect(KeyEvent.KEYCODE_SPACE, down = true))
        assertTrue(controller.consumeForTick().let { it.fly && it.jump })
        assertTrue(controller.consumeForTick().let { it.fly && it.jump })
        assertTrue(worldInput.dispatchKeyDirect(KeyEvent.KEYCODE_SPACE, down = false))
        assertFalse(controller.consumeForTick().jump)

        // Custom InputConfig key bindings are preserved
        worldInput.updateConfig(
            InputConfig.DEFAULT.withKeyBinding(WorldAction.PRIMARY_FIRE, KeyChord(KeyEvent.KEYCODE_J)),
        )
        assertTrue(worldInput.dispatchKeyDirect(KeyEvent.KEYCODE_J, down = true))
        assertTrue("Custom PRIMARY_FIRE binding must ascend while flying", controller.consumeForTick().jump)
        assertTrue(worldInput.dispatchKeyDirect(KeyEvent.KEYCODE_J, down = false))
        assertFalse(controller.consumeForTick().jump)

        axesJob.cancel()
        actionsJob.cancel()
        pulsesJob.cancel()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun worldInputBlocksMovementAndFlyToggleWhenViewportNotFocused() = runTest {
        val worldInput = WorldInputController(InputConfig.DEFAULT)
        worldInput.worldActive = true
        worldInput.viewportFocused = false
        val controller = PlanetInputController()
        var flyToggles = 0

        val axesJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            combine(worldInput.axes, worldInput.config) { axes, config -> axes to config }
                .collect { (axes, config) ->
                    controller.updateHardwareInput(axes, config)
                }
        }
        val actionsJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            worldInput.actions.collect { action ->
                if (action == WorldAction.TOGGLE_FLY) {
                    flyToggles++
                }
            }
        }
        val pulsesJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            worldInput.movementPulses.collect { action ->
                if (action == WorldAction.JUMP_FLY_UP || action == WorldAction.PRIMARY_FIRE) {
                    controller.triggerJump()
                }
            }
        }

        val blockedKeys = listOf(
            KeyEvent.KEYCODE_W,
            KeyEvent.KEYCODE_A,
            KeyEvent.KEYCODE_S,
            KeyEvent.KEYCODE_D,
            KeyEvent.KEYCODE_F,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_SPACE,
        )
        for (keyCode in blockedKeys) {
            assertFalse(
                "Expected keyCode=$keyCode to be declined while HUD control holds focus",
                worldInput.dispatchKeyDirect(keyCode, down = true),
            )
            assertFalse(worldInput.dispatchKeyDirect(keyCode, down = false))
        }
        assertEquals(MoveInput.NONE, controller.consumeForTick())
        assertEquals(0, flyToggles)

        axesJob.cancel()
        actionsJob.cancel()
        pulsesJob.cancel()
    }

    @Test
    fun releaseHeldAxesClearsAllDirectionalAxesWhilePreservingFlyMode() {
        val held = MoveInput(
            strafe = 1.0,
            forward = -1.0,
            yawRate = PlanetScreenAccessibility.TURN_YAW_RATE_RAD_PER_SEC,
            pitchRate = -PlanetScreenAccessibility.LOOK_PITCH_RATE_RAD_PER_SEC,
            jump = true,
            fly = true,
            descend = true,
        )
        val released = PlanetScreenAccessibility.releaseHeldAxes(held)
        assertEquals(
            MoveInput(
                strafe = 0.0,
                forward = 0.0,
                yawRate = 0.0,
                pitchRate = 0.0,
                jump = false,
                fly = true,
                descend = false,
            ),
            released,
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun planetInputControllerMergesWorldInputAndClearsHeldAxesOnBlur() = runTest {
        val worldInput = WorldInputController(InputConfig.DEFAULT)
        worldInput.worldActive = true
        worldInput.viewportFocused = true
        val controller = PlanetInputController()
        var flyState = false

        val axesJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            combine(worldInput.axes, worldInput.config) { axes, config -> axes to config }
                .collect { (axes, config) ->
                    controller.updateHardwareInput(axes, config)
                }
        }
        val actionsJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            worldInput.actions.collect { action ->
                if (action == WorldAction.TOGGLE_FLY) {
                    flyState = !flyState
                    controller.setFly(flyState)
                }
            }
        }

        assertTrue(worldInput.dispatchKeyDirect(KeyEvent.KEYCODE_F, down = true))
        assertTrue(worldInput.dispatchKeyDirect(KeyEvent.KEYCODE_F, down = false))
        assertTrue(flyState)
        assertTrue(worldInput.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true))
        assertTrue(worldInput.dispatchKeyDirect(KeyEvent.KEYCODE_DPAD_LEFT, down = true))
        assertTrue(worldInput.dispatchKeyDirect(KeyEvent.KEYCODE_SPACE, down = true))

        val active = controller.consumeForTick()
        assertTrue(active.fly)
        assertEquals(1.0, active.forward, 1e-6)
        assertEquals(InputConfig.DEFAULT.turnSpeedRadPerSec.toDouble(), active.yawRate, 1e-6)
        assertTrue(active.jump)

        worldInput.clearHeld()
        controller.releaseHeldAxes()
        val released = controller.consumeForTick()
        assertTrue("Fly mode must be preserved when releasing held axes on blur", released.fly)
        assertEquals(0.0, released.forward, 1e-6)
        assertEquals(0.0, released.yawRate, 1e-6)
        assertFalse(released.jump)

        axesJob.cancel()
        actionsJob.cancel()
    }

    @Test
    fun planetScreenSourceUsesAccessibleHoldAndButtonControlsWithoutRawGesturesOrFixedSizes() {
        val source = resolvePlanetScreenSource().readText()
        assertFalse(
            "PlanetScreen.kt must not contain raw detectTapGestures calls",
            "detectTapGestures" in source,
        )
        assertFalse(
            "PlanetScreen.kt must not lock buttons to fixed .size(...) dimensions",
            Regex("""\.size\s*\(""").containsMatchIn(source),
        )
        assertTrue("PlanetScreen.kt must use ThemedHoldActionButton", "ThemedHoldActionButton(" in source)
        assertTrue("PlanetScreen.kt must use ThemedButton", "ThemedButton(" in source)
        assertTrue("PlanetScreen.kt must use defaultMinSize for scalable controls", ".defaultMinSize(" in source)
        assertTrue("PlanetScreen.kt must wire SurfaceView contentDescription", "sv.contentDescription =" in source)
        assertTrue(
            "PlanetScreen.kt must expose Fly toggleable Role.Switch semantics",
            "toggleableState = ToggleableState(fly)" in source,
        )
        assertTrue("PlanetScreen.kt must expose Role.Switch", "Role.Switch" in source)
    }
}
