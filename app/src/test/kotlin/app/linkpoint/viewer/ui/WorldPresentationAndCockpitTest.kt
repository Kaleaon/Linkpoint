package app.linkpoint.viewer.ui

import android.view.KeyEvent
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import app.linkpoint.core.scene.CameraLookPreferences
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.data.JoystickHorizontalMode
import app.linkpoint.viewer.data.MovementControlStyle
import app.linkpoint.viewer.input.InputConfig
import app.linkpoint.viewer.input.WorldInputController
import app.linkpoint.viewer.world.ExternalPresentationDisplay
import app.linkpoint.viewer.world.ExternalPresentationPolicy
import app.linkpoint.viewer.world.ExternalPresentationState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class WorldPresentationAndCockpitTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `ExternalPresentationPolicy handles connect, theater toggle, surface ready, and hot-unplug auto-restore`() {
        val display = ExternalPresentationDisplay(
            displayId = 2,
            name = "USB-C Monitor",
            widthPx = 1920,
            heightPx = 1080,
            refreshRateHz = 60f,
        )
        var state = ExternalPresentationState()
        assertFalse(state.hasExternalDisplay)
        assertFalse(state.isPresentingExternally)

        // Enabling theater mode without any external display stays disabled.
        state = ExternalPresentationPolicy.setTheaterModeEnabled(state, enabled = true)
        assertFalse(state.isPresentingExternally)

        // Connecting external display exposes it in state.
        state = ExternalPresentationPolicy.onAvailableDisplaysChanged(state, listOf(display))
        assertTrue(state.hasExternalDisplay)
        assertFalse(state.isPresentingExternally)

        // Enabling Theater Mode activates the connected display.
        state = ExternalPresentationPolicy.setTheaterModeEnabled(state, enabled = true)
        assertTrue(state.isPresentingExternally)
        assertEquals(2, state.activeDisplayId)
        assertEquals("USB-C Monitor", state.activeDisplayName)
        assertEquals("1920×1080", state.activeResolutionLabel)
        assertFalse(state.externalSurfaceReady)

        // Surface ready updates dimensions.
        state = ExternalPresentationPolicy.onSurfaceReadyChanged(state, ready = true, widthPx = 2560, heightPx = 1440)
        assertTrue(state.externalSurfaceReady)
        assertEquals("2560×1440", state.activeResolutionLabel)

        // Hot-unplugging the active display disables Theater Mode cleanly.
        state = ExternalPresentationPolicy.onAvailableDisplaysChanged(state, emptyList())
        assertFalse(state.hasExternalDisplay)
        assertFalse(state.isPresentingExternally)
        assertNull(state.activeDisplayId)
        assertFalse(state.externalSurfaceReady)
    }

    @Test
    fun `WorldTouchCockpit renders controls, toggles HUD projection, switches tabs, and drives CameraRig`() {
        val cameraRig = CameraRig()
        val initialYaw = cameraRig.yaw
        val initialDistance = cameraRig.distance
        var state by mutableStateOf(
            ExternalPresentationState(
                availableDisplays = listOf(
                    ExternalPresentationDisplay(
                        displayId = 3,
                        name = "AR Glasses",
                        widthPx = 1920,
                        heightPx = 1080,
                        refreshRateHz = 60f,
                    ),
                ),
                theaterModeEnabled = true,
                activeDisplayId = 3,
                activeDisplayName = "AR Glasses",
                activeDisplayWidthPx = 1920,
                activeDisplayHeightPx = 1080,
                showWornHudsOnExternalDisplay = false,
                externalSurfaceReady = true,
            ),
        )
        var exitClicked = false
        var radarSelectedCount = 0

        composeRule.setContent {
            MaterialTheme {
                WorldTouchCockpit(
                    presentationState = state,
                    cameraRig = cameraRig,
                    bodyYawRadians = 0f,
                    onToggleShowWornHuds = { show ->
                        state = state.copy(showWornHudsOnExternalDisplay = show)
                    },
                    onExitTheaterMode = { exitClicked = true },
                    chatContent = { Text("Mock Chat Pane") },
                    radarContent = { Text("Mock Radar Pane") },
                    inventoryContent = { Text("Mock Inventory Pane") },
                    phototoolsContent = { Text("Mock Phototools Pane") },
                    onSelectRadarTab = { radarSelectedCount++ },
                )
            }
        }

        composeRule.onNodeWithTag("world_touch_cockpit").assertIsDisplayed()
        composeRule.onNodeWithText("AR Glasses • 1920×1080").assertIsDisplayed()

        // Toggle HUD projection on external display.
        assertFalse(state.showWornHudsOnExternalDisplay)
        composeRule.onNodeWithTag("world_touch_cockpit_hud_toggle").performClick()
        composeRule.waitForIdle()
        assertTrue(state.showWornHudsOnExternalDisplay)

        // Dragging on the trackpad orbits the camera rig.
        composeRule.onNodeWithTag("world_touch_cockpit_trackpad_surface").performTouchInput {
            swipe(
                start = Offset(centerX - 60f, centerY),
                end = Offset(centerX + 60f, centerY - 30f),
                durationMillis = 120L,
            )
        }
        composeRule.waitForIdle()
        assertNotEquals("Trackpad drag should orbit camera yaw", initialYaw, cameraRig.yaw, 0.0001f)

        // Zoom in button decreases camera distance.
        composeRule.onNodeWithTag("world_touch_cockpit_zoom_in").performClick()
        composeRule.waitForIdle()
        assertTrue("Zoom in should decrease camera distance", cameraRig.distance < initialDistance)

        // Switch across Chat, Radar, Inventory, and Phototools tabs.
        composeRule.onNodeWithTag("world_touch_cockpit_tab_chat").performClick()
        composeRule.onNodeWithText("Mock Chat Pane").assertIsDisplayed()

        composeRule.onNodeWithTag("world_touch_cockpit_tab_radar").performClick()
        composeRule.onNodeWithText("Mock Radar Pane").assertIsDisplayed()
        assertEquals(1, radarSelectedCount)

        composeRule.onNodeWithTag("world_touch_cockpit_tab_inventory").performClick()
        composeRule.onNodeWithText("Mock Inventory Pane").assertIsDisplayed()

        composeRule.onNodeWithTag("world_touch_cockpit_tab_phototools").performClick()
        composeRule.onNodeWithText("Mock Phototools Pane").assertIsDisplayed()

        // Exit Theater Mode callback fires.
        composeRule.onNodeWithTag("world_touch_cockpit_exit_button").performClick()
        composeRule.waitForIdle()
        assertTrue(exitClicked)
    }

    @Test
    fun `WorldTouchCockpit trackpad exposes TalkBack customActions that orbit, zoom, and reset CameraRig`() {
        val cameraRig = CameraRig()
        val state = ExternalPresentationState(
            availableDisplays = listOf(
                ExternalPresentationDisplay(
                    displayId = 3,
                    name = "AR Glasses",
                    widthPx = 1920,
                    heightPx = 1080,
                    refreshRateHz = 60f,
                ),
            ),
            theaterModeEnabled = true,
            activeDisplayId = 3,
            activeDisplayName = "AR Glasses",
            activeDisplayWidthPx = 1920,
            activeDisplayHeightPx = 1080,
            showWornHudsOnExternalDisplay = false,
            externalSurfaceReady = true,
        )

        composeRule.setContent {
            MaterialTheme {
                WorldTouchCockpit(
                    presentationState = state,
                    cameraRig = cameraRig,
                    bodyYawRadians = 0f,
                    onToggleShowWornHuds = {},
                    onExitTheaterMode = {},
                    chatContent = { Text("Mock Chat Pane") },
                    radarContent = { Text("Mock Radar Pane") },
                    inventoryContent = { Text("Mock Inventory Pane") },
                    phototoolsContent = { Text("Mock Phototools Pane") },
                )
            }
        }

        val trackpadConfig = composeRule
            .onNodeWithTag("world_touch_cockpit_trackpad_surface")
            .fetchSemanticsNode()
            .config
        assertTrue(
            "Trackpad should preserve contentDescription",
            trackpadConfig[SemanticsProperties.ContentDescription].firstOrNull().orEmpty().isNotBlank(),
        )
        val actions = trackpadConfig[SemanticsActions.CustomActions]
        assertEquals(
            listOf("Orbit Left", "Orbit Right", "Orbit Up", "Orbit Down", "Zoom In", "Zoom Out", "Reset"),
            actions.map { it.label },
        )
        val byLabel = actions.associateBy { it.label }

        val yawBeforeLeft = cameraRig.yaw
        assertTrue(byLabel.getValue("Orbit Left").action())
        assertTrue("Orbit Left should increase camera yaw", cameraRig.yaw > yawBeforeLeft)

        val yawBeforeRight = cameraRig.yaw
        assertTrue(byLabel.getValue("Orbit Right").action())
        assertTrue("Orbit Right should decrease camera yaw", cameraRig.yaw < yawBeforeRight)

        val pitchBeforeUp = cameraRig.pitch
        assertTrue(byLabel.getValue("Orbit Up").action())
        assertTrue("Orbit Up should decrease camera pitch in orbit mode", cameraRig.pitch < pitchBeforeUp)

        val pitchBeforeDown = cameraRig.pitch
        assertTrue(byLabel.getValue("Orbit Down").action())
        assertTrue("Orbit Down should increase camera pitch in orbit mode", cameraRig.pitch > pitchBeforeDown)

        val distanceBeforeZoomIn = cameraRig.distance
        assertTrue(byLabel.getValue("Zoom In").action())
        assertTrue("Zoom In should decrease camera distance", cameraRig.distance < distanceBeforeZoomIn)

        val distanceBeforeZoomOut = cameraRig.distance
        assertTrue(byLabel.getValue("Zoom Out").action())
        assertTrue("Zoom Out should increase camera distance", cameraRig.distance > distanceBeforeZoomOut)

        // Move camera away from default, then verify Reset custom action restores default state.
        assertTrue(byLabel.getValue("Orbit Left").action())
        assertTrue(byLabel.getValue("Zoom In").action())
        assertTrue(byLabel.getValue("Reset").action())
        assertEquals(0f, cameraRig.yaw, 0.0001f)
        assertEquals(CameraRig.DEFAULT_PITCH, cameraRig.pitch, 0.0001f)
        assertEquals(CameraRig.DEFAULT_DISTANCE, cameraRig.distance, 0.0001f)
    }

    @Test
    fun `WorldTouchCockpit orbit buttons meet 48dp target size and respect lookPreferences`() {
        val cameraRig = CameraRig()
        val state = ExternalPresentationState(
            availableDisplays = listOf(
                ExternalPresentationDisplay(
                    displayId = 3,
                    name = "AR Glasses",
                    widthPx = 1920,
                    heightPx = 1080,
                    refreshRateHz = 60f,
                ),
            ),
            theaterModeEnabled = true,
            activeDisplayId = 3,
            activeDisplayName = "AR Glasses",
            activeDisplayWidthPx = 1920,
            activeDisplayHeightPx = 1080,
            showWornHudsOnExternalDisplay = false,
            externalSurfaceReady = true,
        )

        composeRule.setContent {
            MaterialTheme {
                WorldTouchCockpit(
                    presentationState = state,
                    cameraRig = cameraRig,
                    bodyYawRadians = 0f,
                    onToggleShowWornHuds = {},
                    onExitTheaterMode = {},
                    chatContent = { Text("Mock Chat Pane") },
                    radarContent = { Text("Mock Radar Pane") },
                    inventoryContent = { Text("Mock Inventory Pane") },
                    phototoolsContent = { Text("Mock Phototools Pane") },
                )
            }
        }

        val orbitButtonTags = listOf(
            "world_touch_cockpit_orbit_left",
            "world_touch_cockpit_orbit_right",
            "world_touch_cockpit_orbit_up",
            "world_touch_cockpit_orbit_down",
        )
        for (tag in orbitButtonTags) {
            val node = composeRule.onNodeWithTag(tag)
            val _ = node.assertIsDisplayed()
            val _ = node.assertWidthIsAtLeast(48.dp)
            val _ = node.assertHeightIsAtLeast(48.dp)
        }

        val yawBeforeNormalLeft = cameraRig.yaw
        composeRule.onNodeWithTag("world_touch_cockpit_orbit_left").performClick()
        composeRule.waitForIdle()
        val normalLeftDelta = cameraRig.yaw - yawBeforeNormalLeft
        assertTrue("Orbit Left button should increase yaw when invertX=false", normalLeftDelta > 0f)

        val yawBeforeNormalRight = cameraRig.yaw
        composeRule.onNodeWithTag("world_touch_cockpit_orbit_right").performClick()
        composeRule.waitForIdle()
        val normalRightDelta = cameraRig.yaw - yawBeforeNormalRight
        assertTrue("Orbit Right button should decrease yaw when invertX=false", normalRightDelta < 0f)

        val pitchBeforeNormalUp = cameraRig.pitch
        composeRule.onNodeWithTag("world_touch_cockpit_orbit_up").performClick()
        composeRule.waitForIdle()
        val normalUpDelta = cameraRig.pitch - pitchBeforeNormalUp
        assertTrue("Orbit Up button should decrease pitch when invertY=false", normalUpDelta < 0f)

        val pitchBeforeNormalDown = cameraRig.pitch
        composeRule.onNodeWithTag("world_touch_cockpit_orbit_down").performClick()
        composeRule.waitForIdle()
        val normalDownDelta = cameraRig.pitch - pitchBeforeNormalDown
        assertTrue("Orbit Down button should increase pitch when invertY=false", normalDownDelta > 0f)

        // Flip invertX, invertY, and sensitivity on CameraRig and verify buttons and customActions honor all three.
        cameraRig.lookPreferences = CameraLookPreferences(sensitivity = 2.0f, invertX = true, invertY = true)

        val yawBeforeInvertedLeft = cameraRig.yaw
        composeRule.onNodeWithTag("world_touch_cockpit_orbit_left").performClick()
        composeRule.waitForIdle()
        val invertedLeftDelta = cameraRig.yaw - yawBeforeInvertedLeft
        assertEquals("Orbit Left should invert and scale yaw by 2x", -normalLeftDelta * 2.0f, invertedLeftDelta, 1e-4f)

        val yawBeforeInvertedRight = cameraRig.yaw
        composeRule.onNodeWithTag("world_touch_cockpit_orbit_right").performClick()
        composeRule.waitForIdle()
        val invertedRightDelta = cameraRig.yaw - yawBeforeInvertedRight
        assertEquals("Orbit Right should invert and scale yaw by 2x", -normalRightDelta * 2.0f, invertedRightDelta, 1e-4f)

        val pitchBeforeInvertedUp = cameraRig.pitch
        composeRule.onNodeWithTag("world_touch_cockpit_orbit_up").performClick()
        composeRule.waitForIdle()
        val invertedUpDelta = cameraRig.pitch - pitchBeforeInvertedUp
        assertEquals("Orbit Up should invert and scale pitch by 2x", -normalUpDelta * 2.0f, invertedUpDelta, 1e-4f)

        val pitchBeforeInvertedDown = cameraRig.pitch
        composeRule.onNodeWithTag("world_touch_cockpit_orbit_down").performClick()
        composeRule.waitForIdle()
        val invertedDownDelta = cameraRig.pitch - pitchBeforeInvertedDown
        assertEquals("Orbit Down should invert and scale pitch by 2x", -normalDownDelta * 2.0f, invertedDownDelta, 1e-4f)

        val invertedActions = composeRule
            .onNodeWithTag("world_touch_cockpit_trackpad_surface")
            .fetchSemanticsNode()
            .config[SemanticsActions.CustomActions]
            .associateBy { it.label }
        val yawBeforeActionLeft = cameraRig.yaw
        assertTrue(invertedActions.getValue("Orbit Left").action())
        assertTrue("Orbit Left customAction should decrease yaw when invertX=true", cameraRig.yaw < yawBeforeActionLeft)
        val pitchBeforeActionUp = cameraRig.pitch
        assertTrue(invertedActions.getValue("Orbit Up").action())
        assertTrue("Orbit Up customAction should increase pitch when invertY=true", cameraRig.pitch > pitchBeforeActionUp)
    }

    @Test
    fun `WorldTouchCockpit drive deck supports D-pad, vertical flight controls, Fly, Always Run, and Ground Sit`() {
        val cameraRig = CameraRig()
        var driveState by mutableStateOf(
            TouchCockpitDriveState(
                movementControlStyle = MovementControlStyle.DPAD,
                joystickHorizontalMode = JoystickHorizontalMode.TURN,
            ),
        )
        val forwardPulses = mutableListOf<Int>()
        val turnPulses = mutableListOf<Int>()
        val strafePulses = mutableListOf<Int>()
        val verticalPulses = mutableListOf<Int>()
        var flyToggles = 0
        var runToggles = 0
        var groundSits = 0

        val presentationState = ExternalPresentationState(
            availableDisplays = listOf(
                ExternalPresentationDisplay(
                    displayId = 3,
                    name = "AR Glasses",
                    widthPx = 1920,
                    heightPx = 1080,
                    refreshRateHz = 60f,
                ),
            ),
            theaterModeEnabled = true,
            activeDisplayId = 3,
            activeDisplayName = "AR Glasses",
            activeDisplayWidthPx = 1920,
            activeDisplayHeightPx = 1080,
            showWornHudsOnExternalDisplay = false,
            externalSurfaceReady = true,
        )

        val driveInteractions = TouchCockpitDriveInteractions()
        var leftPressed = false
        var rightPressed = false

        composeRule.setContent {
            val leftPressedState by driveInteractions.left.collectIsPressedAsState()
            val rightPressedState by driveInteractions.right.collectIsPressedAsState()
            leftPressed = leftPressedState
            rightPressed = rightPressedState
            MaterialTheme {
                WorldTouchCockpit(
                    presentationState = presentationState,
                    cameraRig = cameraRig,
                    bodyYawRadians = 0f,
                    onToggleShowWornHuds = {},
                    onExitTheaterMode = {},
                    chatContent = { Text("Mock Chat Pane") },
                    radarContent = { Text("Mock Radar Pane") },
                    inventoryContent = { Text("Mock Inventory Pane") },
                    phototoolsContent = { Text("Mock Phototools Pane") },
                    driveState = driveState,
                    driveInteractions = driveInteractions,
                    driveCallbacks = TouchCockpitDriveCallbacks(
                        onPulseForwardStep = { forwardPulses += it },
                        onPulseTurnStep = { turnPulses += it },
                        onPulseStrafeStep = { strafePulses += it },
                        onPulseVerticalStep = { verticalPulses += it },
                        onToggleFly = {
                            flyToggles++
                            driveState = driveState.copy(isFlying = !driveState.isFlying)
                        },
                        onToggleAlwaysRun = {
                            runToggles++
                            driveState = driveState.copy(alwaysRun = !driveState.alwaysRun)
                        },
                        onSitOnGround = { groundSits++ },
                        onToggleMovementStyle = {
                            val nextStyle = if (driveState.movementControlStyle == MovementControlStyle.JOYSTICK) {
                                MovementControlStyle.DPAD
                            } else {
                                MovementControlStyle.JOYSTICK
                            }
                            driveState = driveState.copy(movementControlStyle = nextStyle)
                        },
                        onToggleHorizontalMode = {
                            val nextMode = if (driveState.joystickHorizontalMode == JoystickHorizontalMode.TURN) {
                                JoystickHorizontalMode.STRAFE
                            } else {
                                JoystickHorizontalMode.TURN
                            }
                            driveState = driveState.copy(joystickHorizontalMode = nextMode)
                        },
                    ),
                )
            }
        }

        // Verify 48dp minimum touch targets on drive and posture controls.
        val requiredTargets = listOf(
            "world_touch_cockpit_movement_style_toggle",
            "world_touch_cockpit_horizontal_mode_toggle",
            "world_touch_cockpit_move_forward",
            "world_touch_cockpit_move_back",
            "world_touch_cockpit_move_left",
            "world_touch_cockpit_move_right",
            "world_touch_cockpit_move_up",
            "world_touch_cockpit_move_down",
            "world_touch_cockpit_fly_toggle",
            "world_touch_cockpit_always_run_toggle",
            "world_touch_cockpit_sit_ground",
        )
        for (tag in requiredTargets) {
            val node = composeRule.onNodeWithTag(tag)
            val _ = node.assertIsDisplayed()
            val _ = node.assertWidthIsAtLeast(48.dp)
            val _ = node.assertHeightIsAtLeast(48.dp)
        }

        // Directional walk and turn steps.
        val _ = composeRule.onNodeWithTag("world_touch_cockpit_move_forward").performClick()
        val _ = composeRule.onNodeWithTag("world_touch_cockpit_move_back").performClick()
        val _ = composeRule.onNodeWithTag("world_touch_cockpit_move_left").performClick()
        val _ = composeRule.onNodeWithTag("world_touch_cockpit_move_right").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(1, -1), forwardPulses)
        assertEquals(listOf(1, -1), turnPulses)

        // Toggle horizontal mode to Strafe and verify left/right taps and sustained holds strafe.
        val _ = composeRule.onNodeWithTag("world_touch_cockpit_horizontal_mode_toggle").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("world_touch_cockpit_move_left").performClick()
        val _ = composeRule.onNodeWithTag("world_touch_cockpit_move_right").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(1, -1), strafePulses)

        val dpadStrafeActive = resolveDpadStrafeActive(
            theaterCockpitActive = true,
            mode = driveState.camMode,
            preferredHorizontalMode = driveState.joystickHorizontalMode,
        )
        assertTrue(dpadStrafeActive)

        val _ = composeRule.onNodeWithTag("world_touch_cockpit_move_left").performTouchInput {
            down(center)
        }
        composeRule.waitForIdle()
        assertTrue(leftPressed)
        assertFalse(rightPressed)
        val heldLeft = resolveTouchHorizontalMovementForCameraMode(
            mode = driveState.camMode,
            stick = TouchJoystickState.NEUTRAL,
            uiTurn = if (leftPressed && !rightPressed) 1 else 0,
            stepStrafe = 0,
            stepTurn = 0,
            dpadStrafeActive = dpadStrafeActive,
        )
        assertEquals(1, heldLeft.strafe)
        assertEquals(0, heldLeft.turn)
        assertEquals(0f, heldLeft.activeTurnRate, 1e-5f)
        val _ = composeRule.onNodeWithTag("world_touch_cockpit_move_left").performTouchInput {
            up()
        }
        composeRule.waitForIdle()
        assertFalse(leftPressed)

        val _ = composeRule.onNodeWithTag("world_touch_cockpit_move_right").performTouchInput {
            down(center)
        }
        composeRule.waitForIdle()
        assertTrue(rightPressed)
        assertFalse(leftPressed)
        val heldRight = resolveTouchHorizontalMovementForCameraMode(
            mode = driveState.camMode,
            stick = TouchJoystickState.NEUTRAL,
            uiTurn = if (rightPressed && !leftPressed) -1 else 0,
            stepStrafe = 0,
            stepTurn = 0,
            dpadStrafeActive = dpadStrafeActive,
        )
        assertEquals(-1, heldRight.strafe)
        assertEquals(0, heldRight.turn)
        assertEquals(0f, heldRight.activeTurnRate, 1e-5f)
        val _ = composeRule.onNodeWithTag("world_touch_cockpit_move_right").performTouchInput {
            up()
        }
        composeRule.waitForIdle()
        assertFalse(rightPressed)

        // Jump on ground, toggle Always Run, Ground Sit, and toggle Fly -> Up/Down while flying.
        val _ = composeRule.onNodeWithTag("world_touch_cockpit_move_up").performClick()
        val _ = composeRule.onNodeWithTag("world_touch_cockpit_always_run_toggle").performClick()
        val _ = composeRule.onNodeWithTag("world_touch_cockpit_sit_ground").performClick()
        val _ = composeRule.onNodeWithTag("world_touch_cockpit_fly_toggle").performClick()
        composeRule.waitForIdle()
        assertEquals(1, runToggles)
        assertEquals(1, groundSits)
        assertEquals(1, flyToggles)
        assertTrue(driveState.isFlying)

        // While flying, Up and Down controls are displayed and pulse vertical movement.
        val _ = composeRule.onNodeWithText("Up").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Down").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("world_touch_cockpit_move_down").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(1, -1), verticalPulses)

        // Switching to Joystick renders the virtual joystick while keeping trackpad visible.
        val _ = composeRule.onNodeWithTag("world_touch_cockpit_movement_style_toggle").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("world_touch_cockpit_drive_deck").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("world_touch_cockpit_trackpad_surface").assertIsDisplayed()
    }

    @Test
    fun `WorldTouchCockpit enforces RLVa and parcel permissions on Fly, Always Run, Ground Sit, and Stand`() {
        val cameraRig = CameraRig()
        var driveState by mutableStateOf(
            TouchCockpitDriveState(
                isConnected = true,
                isSeated = false,
                isFlying = false,
                parcelAllowsFly = false,
                rlvaCanFly = true,
                rlvaCanAlwaysRun = false,
                rlvaCanSitGround = false,
                rlvaCanUnsit = false,
            ),
        )
        val presentationState = ExternalPresentationState(
            theaterModeEnabled = true,
            activeDisplayId = 3,
            activeDisplayName = "AR Glasses",
            externalSurfaceReady = true,
        )

        composeRule.setContent {
            MaterialTheme {
                WorldTouchCockpit(
                    presentationState = presentationState,
                    cameraRig = cameraRig,
                    bodyYawRadians = 0f,
                    onToggleShowWornHuds = {},
                    onExitTheaterMode = {},
                    chatContent = { Text("Mock Chat Pane") },
                    radarContent = { Text("Mock Radar Pane") },
                    inventoryContent = { Text("Mock Inventory Pane") },
                    phototoolsContent = { Text("Mock Phototools Pane") },
                    driveState = driveState,
                )
            }
        }

        // Parcel disallows fly, RLVa disallows always run and ground sit -> all three disabled.
        val _ = composeRule.onNodeWithTag("world_touch_cockpit_fly_toggle").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("world_touch_cockpit_always_run_toggle").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("world_touch_cockpit_sit_ground").assertIsNotEnabled()

        // If parcel allows fly but RLVa blocks fly, Fly remains disabled.
        driveState = driveState.copy(parcelAllowsFly = true, rlvaCanFly = false)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("world_touch_cockpit_fly_toggle").assertIsNotEnabled()

        // If avatar is already flying, Fly remains enabled so the user can land.
        driveState = driveState.copy(isFlying = true, parcelAllowsFly = false, rlvaCanFly = false)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("world_touch_cockpit_fly_toggle").assertIsEnabled()

        // When seated and RLVa blocks unsit, Stand is displayed but disabled; allowing unsit enables it.
        driveState = driveState.copy(isSeated = true, isFlying = false, rlvaCanUnsit = false)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("world_touch_cockpit_stand_button").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("world_touch_cockpit_stand_button").assertIsNotEnabled()

        driveState = driveState.copy(rlvaCanUnsit = true)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("world_touch_cockpit_stand_button").assertIsEnabled()
    }

    @Test
    fun `WorldTouchCockpit keeps Stand button visible and functional across all tabs while seated`() {
        val cameraRig = CameraRig()
        var standClicks = 0
        var driveState by mutableStateOf(TouchCockpitDriveState(isSeated = true))
        val presentationState = ExternalPresentationState(
            theaterModeEnabled = true,
            activeDisplayId = 3,
            activeDisplayName = "AR Glasses",
            externalSurfaceReady = true,
        )

        composeRule.setContent {
            MaterialTheme {
                WorldTouchCockpit(
                    presentationState = presentationState,
                    cameraRig = cameraRig,
                    bodyYawRadians = 0f,
                    onToggleShowWornHuds = {},
                    onExitTheaterMode = {},
                    chatContent = { Text("Mock Chat Pane") },
                    radarContent = { Text("Mock Radar Pane") },
                    inventoryContent = { Text("Mock Inventory Pane") },
                    phototoolsContent = { Text("Mock Phototools Pane") },
                    driveState = driveState,
                    driveCallbacks = TouchCockpitDriveCallbacks(
                        onStandUp = { standClicks++ },
                    ),
                )
            }
        }

        val tabs = listOf(
            "world_touch_cockpit_tab_trackpad",
            "world_touch_cockpit_tab_chat",
            "world_touch_cockpit_tab_radar",
            "world_touch_cockpit_tab_inventory",
            "world_touch_cockpit_tab_phototools",
        )
        for (tabTag in tabs) {
            val _ = composeRule.onNodeWithTag(tabTag).performClick()
            composeRule.waitForIdle()
            val standNode = composeRule.onNodeWithTag("world_touch_cockpit_stand_button")
            val _ = standNode.assertIsDisplayed()
            val _ = standNode.assertHeightIsAtLeast(48.dp)
            val _ = standNode.performClick()
            composeRule.waitForIdle()
        }
        assertEquals("Stand button should fire across all 5 cockpit tabs", tabs.size, standClicks)

        // When avatar stands up, Stand button disappears.
        driveState = driveState.copy(isSeated = false)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("world_touch_cockpit_stand_button").assertDoesNotExist()
    }

    @Test
    fun `resolveViewportHoldsFocus decouples Theater Mode focus by tab and suppresses gamepad on non-trackpad tabs`() {
        val input = WorldInputController(InputConfig.DEFAULT)
        input.worldActive = true

        // In Theater Mode on TRACKPAD, viewportFocused stays true when composeHudFocused=false even when WorldSurfaceView is View.GONE (surfaceHasViewFocus=false).
        val trackpadFocus = resolveViewportHoldsFocus(
            theaterCockpitActive = true,
            theaterCockpitTab = TouchCockpitTab.TRACKPAD,
            composeHudFocused = false,
            surfaceHasViewFocus = false,
            anyOverlayOpen = false,
            textInputFocused = false,
            imeVisible = false,
        )
        assertTrue("TRACKPAD tab in Theater Mode must hold viewport focus without WorldSurfaceView focus", trackpadFocus)
        input.viewportFocused = trackpadFocus
        input.overlayOpen = resolveWorldInputOverlaySuppressed(
            anyOverlayOpen = false,
            theaterCockpitActive = true,
            theaterCockpitTab = TouchCockpitTab.TRACKPAD,
        )
        assertFalse("TRACKPAD tab without modal overlay must not suppress WorldInput", input.overlayOpen)

        // Hardware keyboard locomotion bindings work while TRACKPAD is active and unfocused.
        assertTrue(input.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true))
        assertTrue("W key must drive forward axis in Theater Mode", input.axes.value.moveForward > 0.5f)

        // Shift+Tab must remain unconsumed for keyboard focus escape.
        assertFalse(
            "Shift+Tab must not be consumed by WorldInput in Theater Mode",
            input.dispatchKeyDirect(KeyEvent.KEYCODE_TAB, down = true, shift = true),
        )

        // Focusing a cockpit control on TRACKPAD drops viewport focus, clears held axes, and lets Space/Enter pass to Compose.
        val focusedCockpitTrackpadFocus = resolveViewportHoldsFocus(
            theaterCockpitActive = true,
            theaterCockpitTab = TouchCockpitTab.TRACKPAD,
            composeHudFocused = true,
            surfaceHasViewFocus = false,
            anyOverlayOpen = false,
            textInputFocused = false,
            imeVisible = false,
        )
        assertFalse("composeHudFocused=true must drop viewport focus on TRACKPAD", focusedCockpitTrackpadFocus)
        input.viewportFocused = focusedCockpitTrackpadFocus
        assertEquals("Losing viewport focus to cockpit must clear held forward axis", 0f, input.axes.value.moveForward, 0.0001f)
        assertFalse(
            "Space must pass through to focused cockpit button when composeHudFocused=true",
            input.onKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SPACE)),
        )
        assertFalse(
            "Enter must pass through to focused cockpit button when composeHudFocused=true",
            input.onKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)),
        )

        // Switching to CHAT, RADAR, INVENTORY, or PHOTOTOOLS drops viewportFocused, sets overlayOpen=true, and suppresses keyboard + gamepad.
        for (nonTrackpadTab in listOf(
            TouchCockpitTab.CHAT,
            TouchCockpitTab.RADAR,
            TouchCockpitTab.INVENTORY,
            TouchCockpitTab.PHOTOTOOLS,
        )) {
            input.overlayOpen = false
            input.viewportFocused = true
            assertTrue(input.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true))
            assertTrue(input.dispatchMotionDirect(rawLeftY = -1f))
            assertTrue(input.axes.value.moveForward > 0.5f)

            val focusOnTab = resolveViewportHoldsFocus(
                theaterCockpitActive = true,
                theaterCockpitTab = nonTrackpadTab,
                composeHudFocused = false,
                surfaceHasViewFocus = true,
                anyOverlayOpen = false,
                textInputFocused = false,
                imeVisible = false,
            )
            assertFalse("$nonTrackpadTab must not hold viewport focus", focusOnTab)
            val overlaySuppressed = resolveWorldInputOverlaySuppressed(
                anyOverlayOpen = false,
                theaterCockpitActive = true,
                theaterCockpitTab = nonTrackpadTab,
            )
            assertTrue("$nonTrackpadTab must suppress WorldInput via overlayOpen", overlaySuppressed)

            input.viewportFocused = focusOnTab
            input.overlayOpen = overlaySuppressed
            assertEquals("Switching to $nonTrackpadTab must clear held forward axis", 0f, input.axes.value.moveForward, 0.0001f)
            assertFalse("Hardware W key must be ignored on $nonTrackpadTab", input.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true))
            assertFalse(
                "Gamepad buttons must be ignored on $nonTrackpadTab",
                input.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_A, down = true, isGamepad = true),
            )
            assertFalse(
                "Gamepad sticks, triggers, and HAT axes must be ignored on $nonTrackpadTab",
                input.dispatchMotionDirect(
                    rawLeftX = 0.8f,
                    rawLeftY = -1f,
                    rawRightX = 0.6f,
                    rawRightTrigger = 1f,
                    hatX = 1f,
                ),
            )
            assertEquals("Gamepad motion on $nonTrackpadTab must not move avatar", 0f, input.axes.value.moveForward, 0.0001f)
        }

        // Switching back to TRACKPAD restores overlayOpen=anyOverlayOpen so gamepad locomotion resumes immediately.
        val restoredOverlay = resolveWorldInputOverlaySuppressed(
            anyOverlayOpen = false,
            theaterCockpitActive = true,
            theaterCockpitTab = TouchCockpitTab.TRACKPAD,
        )
        assertFalse("Returning to TRACKPAD without modal overlay must clear overlay suppression", restoredOverlay)
        input.overlayOpen = restoredOverlay
        assertTrue(
            "Gamepad buttons must resume immediately on TRACKPAD",
            input.dispatchKeyDirect(KeyEvent.KEYCODE_BUTTON_A, down = true, isGamepad = true),
        )
        assertTrue(
            "Gamepad stick locomotion must resume immediately on TRACKPAD",
            input.dispatchMotionDirect(rawLeftY = -1f),
        )
        assertTrue("Gamepad left stick must drive forward axis on TRACKPAD", input.axes.value.moveForward > 0.5f)
        assertTrue(
            "Modal overlay on TRACKPAD must still suppress WorldInput",
            resolveWorldInputOverlaySuppressed(
                anyOverlayOpen = true,
                theaterCockpitActive = true,
                theaterCockpitTab = TouchCockpitTab.TRACKPAD,
            ),
        )
        assertFalse(
            "Single-screen mode must keep overlay suppression scoped to anyOverlayOpen",
            resolveWorldInputOverlaySuppressed(
                anyOverlayOpen = false,
                theaterCockpitActive = false,
                theaterCockpitTab = TouchCockpitTab.CHAT,
            ),
        )

        // Text input focus or modal overlay on TRACKPAD also drops viewport focus.
        assertFalse(
            resolveViewportHoldsFocus(
                theaterCockpitActive = true,
                theaterCockpitTab = TouchCockpitTab.TRACKPAD,
                composeHudFocused = false,
                surfaceHasViewFocus = false,
                anyOverlayOpen = false,
                textInputFocused = true,
                imeVisible = false,
            ),
        )
        assertFalse(
            resolveViewportHoldsFocus(
                theaterCockpitActive = true,
                theaterCockpitTab = TouchCockpitTab.TRACKPAD,
                composeHudFocused = false,
                surfaceHasViewFocus = false,
                anyOverlayOpen = true,
                textInputFocused = false,
                imeVisible = false,
            ),
        )

        // Single-screen mode (theaterCockpitActive=false) preserves exact !composeHudFocused && surfaceHasViewFocus semantics.
        assertTrue(
            resolveViewportHoldsFocus(
                theaterCockpitActive = false,
                theaterCockpitTab = TouchCockpitTab.CHAT,
                composeHudFocused = false,
                surfaceHasViewFocus = true,
                anyOverlayOpen = false,
                textInputFocused = false,
                imeVisible = false,
            ),
        )
        assertFalse(
            resolveViewportHoldsFocus(
                theaterCockpitActive = false,
                theaterCockpitTab = TouchCockpitTab.TRACKPAD,
                composeHudFocused = false,
                surfaceHasViewFocus = false,
                anyOverlayOpen = false,
                textInputFocused = false,
                imeVisible = false,
            ),
        )
        assertFalse(
            resolveViewportHoldsFocus(
                theaterCockpitActive = false,
                theaterCockpitTab = TouchCockpitTab.TRACKPAD,
                composeHudFocused = true,
                surfaceHasViewFocus = true,
                anyOverlayOpen = false,
                textInputFocused = false,
                imeVisible = false,
            ),
        )
    }

    @Test
    fun `Theater Mode Escape focus clear and touch focus restoration gate on TRACKPAD and overlay state`() {
        assertTrue(
            shouldClearTheaterCockpitFocusOnEscape(
                theaterCockpitActive = true,
                theaterCockpitTab = TouchCockpitTab.TRACKPAD,
                composeHudFocused = true,
                anyOverlayOpen = false,
                textInputFocused = false,
                imeVisible = false,
            ),
        )
        assertFalse(
            shouldClearTheaterCockpitFocusOnEscape(
                theaterCockpitActive = true,
                theaterCockpitTab = TouchCockpitTab.TRACKPAD,
                composeHudFocused = false,
                anyOverlayOpen = false,
                textInputFocused = false,
                imeVisible = false,
            ),
        )
        assertFalse(
            shouldClearTheaterCockpitFocusOnEscape(
                theaterCockpitActive = true,
                theaterCockpitTab = TouchCockpitTab.TRACKPAD,
                composeHudFocused = true,
                anyOverlayOpen = true,
                textInputFocused = false,
                imeVisible = false,
            ),
        )
        assertFalse(
            shouldClearTheaterCockpitFocusOnEscape(
                theaterCockpitActive = true,
                theaterCockpitTab = TouchCockpitTab.CHAT,
                composeHudFocused = true,
                anyOverlayOpen = false,
                textInputFocused = false,
                imeVisible = false,
            ),
        )

        assertTrue(
            shouldRestoreViewportFocusAfterTheaterCockpitTouch(
                isTouchMode = true,
                theaterCockpitTab = TouchCockpitTab.TRACKPAD,
                anyOverlayOpen = false,
                textInputFocused = false,
            ),
        )
        assertFalse(
            shouldRestoreViewportFocusAfterTheaterCockpitTouch(
                isTouchMode = false,
                theaterCockpitTab = TouchCockpitTab.TRACKPAD,
                anyOverlayOpen = false,
                textInputFocused = false,
            ),
        )
        assertFalse(
            shouldRestoreViewportFocusAfterTheaterCockpitTouch(
                isTouchMode = true,
                theaterCockpitTab = TouchCockpitTab.CHAT,
                anyOverlayOpen = false,
                textInputFocused = false,
            ),
        )
        assertFalse(
            shouldRestoreViewportFocusAfterTheaterCockpitTouch(
                isTouchMode = true,
                theaterCockpitTab = TouchCockpitTab.TRACKPAD,
                anyOverlayOpen = true,
                textInputFocused = false,
            ),
        )
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `WorldTouchCockpit focus tracking unlocks button Space-Enter, trackpad orbit-zoom, and Escape restore`() {
        val cameraRig = CameraRig()
        val input = WorldInputController(InputConfig.DEFAULT)
        input.worldActive = true
        var selectedTab by mutableStateOf(TouchCockpitTab.TRACKPAD)
        var composeHudFocused by mutableStateOf(false)
        val presentationState = ExternalPresentationState(
            theaterModeEnabled = true,
            activeDisplayId = 3,
            activeDisplayName = "AR Glasses",
            externalSurfaceReady = true,
        )

        composeRule.setContent {
            val focusManager = LocalFocusManager.current
            val viewportHoldsFocus = resolveViewportHoldsFocus(
                theaterCockpitActive = true,
                theaterCockpitTab = selectedTab,
                composeHudFocused = composeHudFocused,
                surfaceHasViewFocus = false,
                anyOverlayOpen = false,
                textInputFocused = false,
                imeVisible = false,
            )
            LaunchedEffect(viewportHoldsFocus) {
                input.viewportFocused = viewportHoldsFocus
            }
            MaterialTheme {
                WorldTouchCockpit(
                    presentationState = presentationState,
                    cameraRig = cameraRig,
                    bodyYawRadians = 0f,
                    onToggleShowWornHuds = {},
                    onExitTheaterMode = {},
                    chatContent = { Text("Mock Chat Pane") },
                    radarContent = { Text("Mock Radar Pane") },
                    inventoryContent = { Text("Mock Inventory Pane") },
                    phototoolsContent = { Text("Mock Phototools Pane") },
                    selectedTab = selectedTab,
                    onSelectTab = { selectedTab = it },
                    worldKeyboardFocusActive = viewportHoldsFocus,
                    modifier = Modifier.theaterCockpitFocusAndEscape(
                        onFocusChanged = { composeHudFocused = it },
                        canClearFocusOnEscape = {
                            shouldClearTheaterCockpitFocusOnEscape(
                                theaterCockpitActive = true,
                                theaterCockpitTab = selectedTab,
                                composeHudFocused = composeHudFocused,
                                anyOverlayOpen = false,
                                textInputFocused = false,
                                imeVisible = false,
                            )
                        },
                        onClearFocusOnEscape = {
                            focusManager.clearFocus()
                            composeHudFocused = false
                        },
                    ),
                )
            }
        }

        composeRule.waitForIdle()
        assertFalse("Cockpit should start unfocused", composeHudFocused)
        assertTrue("Viewport should start focused for hardware WASD", input.viewportFocused)

        // Focusing a cockpit button drops viewportFocused so Space/Enter pass through WorldInput and activate the button.
        val orbitLeftButton = composeRule.onNodeWithTag("world_touch_cockpit_orbit_left")
        val _ = orbitLeftButton.requestFocus()
        composeRule.waitForIdle()
        assertTrue("Focusing cockpit button must set composeHudFocused=true", composeHudFocused)
        assertFalse("Focusing cockpit button must drop WorldInput.viewportFocused", input.viewportFocused)
        assertFalse(
            "WorldInput.onKeyEvent must pass Space to Compose on focused cockpit button",
            input.onKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SPACE)),
        )
        assertFalse(
            "WorldInput.onKeyEvent must pass Enter to Compose on focused cockpit button",
            input.onKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)),
        )

        val yawBeforeButtonSpace = cameraRig.yaw
        val _ = orbitLeftButton.performKeyInput { pressKey(Key.Spacebar) }
        composeRule.waitForIdle()
        assertTrue("Pressing Space on focused Orbit Left button must activate it", cameraRig.yaw > yawBeforeButtonSpace)

        val yawBeforeButtonEnter = cameraRig.yaw
        val _ = orbitLeftButton.performKeyInput { pressKey(Key.Enter) }
        composeRule.waitForIdle()
        assertTrue("Pressing Enter on focused Orbit Left button must activate it", cameraRig.yaw > yawBeforeButtonEnter)

        // Focusing CameraTrackpadPane sets worldKeyboardFocusActive=false so arrow keys orbit and +/- zoom.
        val trackpad = composeRule.onNodeWithTag("world_touch_cockpit_trackpad_surface")
        val _ = trackpad.requestFocus()
        composeRule.waitForIdle()
        assertTrue("Focusing CameraTrackpadPane must keep composeHudFocused=true", composeHudFocused)
        assertFalse("Focusing CameraTrackpadPane must drop WorldInput.viewportFocused", input.viewportFocused)

        val yawBeforeTrackpadOrbit = cameraRig.yaw
        val _ = trackpad.performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()
        assertTrue("Arrow key on focused CameraTrackpadPane must orbit camera", cameraRig.yaw < yawBeforeTrackpadOrbit)

        val distanceBeforeZoom = cameraRig.distance
        val _ = trackpad.performKeyInput { pressKey(Key.Equals) }
        composeRule.waitForIdle()
        assertTrue("Plus/Equals key on focused CameraTrackpadPane must zoom camera in", cameraRig.distance < distanceBeforeZoom)

        val distanceBeforeZoomOut = cameraRig.distance
        val _ = trackpad.performKeyInput { pressKey(Key.Minus) }
        composeRule.waitForIdle()
        assertTrue("Minus key on focused CameraTrackpadPane must zoom camera out", cameraRig.distance > distanceBeforeZoomOut)

        // Pressing Escape clears Compose focus and restores hardware WASD movement.
        val _ = trackpad.performKeyInput { pressKey(Key.Escape) }
        composeRule.waitForIdle()
        assertFalse("Escape must clear composeHudFocused on TRACKPAD", composeHudFocused)
        assertTrue("Escape must restore WorldInput.viewportFocused on TRACKPAD", input.viewportFocused)
        assertTrue("Hardware W key must resume after Escape", input.dispatchKeyDirect(KeyEvent.KEYCODE_W, down = true))
        assertTrue("Hardware W key must drive forward axis after Escape", input.axes.value.moveForward > 0.5f)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `CameraTrackpadPane yields arrow keys when worldKeyboardFocusActive is true while keeping buttons and TalkBack actions`() {
        val cameraRig = CameraRig()
        var worldKeyboardFocusActive by mutableStateOf(true)
        val presentationState = ExternalPresentationState(
            theaterModeEnabled = true,
            activeDisplayId = 3,
            activeDisplayName = "AR Glasses",
            externalSurfaceReady = true,
        )

        composeRule.setContent {
            MaterialTheme {
                WorldTouchCockpit(
                    presentationState = presentationState,
                    cameraRig = cameraRig,
                    bodyYawRadians = 0f,
                    onToggleShowWornHuds = {},
                    onExitTheaterMode = {},
                    chatContent = { Text("Mock Chat Pane") },
                    radarContent = { Text("Mock Radar Pane") },
                    inventoryContent = { Text("Mock Inventory Pane") },
                    phototoolsContent = { Text("Mock Phototools Pane") },
                    worldKeyboardFocusActive = worldKeyboardFocusActive,
                )
            }
        }

        val trackpad = composeRule.onNodeWithTag("world_touch_cockpit_trackpad_surface")
        val _ = trackpad.requestFocus()
        composeRule.waitForIdle()

        // When worldKeyboardFocusActive=true, arrow keys are yielded to WorldInput instead of orbiting camera.
        val yawBeforeYieldedKey = cameraRig.yaw
        val _ = trackpad.performKeyInput { pressKey(Key.DirectionLeft) }
        composeRule.waitForIdle()
        assertEquals(
            "Arrow key should yield to WorldInput when worldKeyboardFocusActive=true",
            yawBeforeYieldedKey,
            cameraRig.yaw,
            0.0001f,
        )

        // On-screen orbit button and TalkBack custom actions still orbit the camera.
        val _ = composeRule.onNodeWithTag("world_touch_cockpit_orbit_left").performClick()
        composeRule.waitForIdle()
        assertTrue("On-screen Orbit Left button must still orbit camera", cameraRig.yaw > yawBeforeYieldedKey)

        // When worldKeyboardFocusActive=false, trackpad arrow keys orbit the camera directly.
        worldKeyboardFocusActive = false
        composeRule.waitForIdle()
        val _ = trackpad.requestFocus()
        composeRule.waitForIdle()
        val yawBeforeTrackpadKey = cameraRig.yaw
        val _ = trackpad.performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()
        assertTrue(
            "Trackpad arrow key should orbit camera when worldKeyboardFocusActive=false",
            cameraRig.yaw < yawBeforeTrackpadKey,
        )
    }
}
