package app.linkpoint.viewer.ui

import android.Manifest
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.voice.VoiceSessionState
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.audio.UiAudioPolicyCoordinator
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.LocalUiAudioFeedback
import app.linkpoint.viewer.ui.components.UiInteractionSound
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class ThemeStudioVoiceBarAndSwitchAudioCuesComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun themeStudioTabsPresetHeadersLayoutTilesAndCustomSectionEmitExpectedCues() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.resetCustomTheme()
        val initialLayout = LayoutPacks.DEFAULT.key
        host.setLayout(initialLayout)
        val captured = mutableListOf<UiInteractionSound>()

        composeRule.setContent {
            val paletteKey by host.palette.collectAsState()
            val layoutKey by host.layout.collectAsState()
            val customTheme by host.customTheme.collectAsState()
            LinkpointTheme(
                palette = Palettes.byKey(paletteKey),
                layout = LayoutPacks.byKey(layoutKey),
                customTheme = customTheme,
            ) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    AppearanceBottomSheet(host = host, onDismiss = {})
                }
            }
        }
        composeRule.waitForIdle()
        captured.clear()

        // Re-tapping already-selected Customize tab does not emit TAB_SWITCH.
        val _ = composeRule.onNodeWithTag("appearance_tab_customize")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(emptyList<UiInteractionSound>(), captured)

        // Switching to Palettes tab emits TAB_SWITCH.
        val _ = composeRule.onNodeWithTag("appearance_tab_palettes")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.TAB_SWITCH), captured)

        // Expanding and collapsing a preset group emits TOGGLE_ON then TOGGLE_OFF.
        val _ = composeRule.onNode(hasScrollToNodeAction())
            .performScrollToNode(hasTestTag("preset_group_toggle_terminal_neon"))
        composeRule.waitForIdle()
        captured.clear()
        val _ = composeRule.onNodeWithTag("preset_group_toggle_terminal_neon")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.TOGGLE_ON), captured)

        captured.clear()
        val _ = composeRule.onNodeWithTag("preset_group_toggle_terminal_neon")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.TOGGLE_OFF), captured)

        // Switching to Layouts tab emits TAB_SWITCH.
        captured.clear()
        val _ = composeRule.onNodeWithTag("appearance_tab_layouts")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.TAB_SWITCH), captured)

        // Re-tapping the currently selected LayoutPackTile emits SELECTION_TICK.
        val _ = composeRule.onNode(hasScrollToNodeAction())
            .performScrollToNode(hasTestTag("layout_pack_$initialLayout"))
        composeRule.waitForIdle()
        captured.clear()
        val _ = composeRule.onNodeWithTag("layout_pack_$initialLayout")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.SELECTION_TICK), captured)

        // Selecting a different LayoutPackTile emits NO SELECTION_TICK (ViewerHost.setLayout handles LAYOUT_SWITCH).
        val otherLayout = LayoutPacks.ALL.first { it.key != initialLayout }.key
        val _ = composeRule.onNode(hasScrollToNodeAction())
            .performScrollToNode(hasTestTag("layout_pack_$otherLayout"))
        composeRule.waitForIdle()
        captured.clear()
        val _ = composeRule.onNodeWithTag("layout_pack_$otherLayout")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(otherLayout, host.layout.value)
        assertFalse(captured.contains(UiInteractionSound.SELECTION_TICK))

        // Switch back to Customize tab to test TokenSwatchTile, footer button, quick swatches, and HSV sliders.
        captured.clear()
        val _ = composeRule.onNodeWithTag("appearance_tab_customize")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.TAB_SWITCH), captured)

        // Secondary footer button emits BUTTON_TAP.
        captured.clear()
        val _ = composeRule.onNodeWithTag("theme_studio_reset")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP), captured)

        // Tapping a TokenSwatchTile emits BUTTON_TAP and opens TokenColorPickerDialog.
        captured.clear()
        val _ = composeRule.onNodeWithTag("theme_token_pri")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertTrue(captured.contains(UiInteractionSound.BUTTON_TAP))

        // Tapping a QUICK_PICKER_SWATCHES tile emits SELECTION_TICK.
        captured.clear()
        val _ = composeRule.onNodeWithTag("color_picker_swatch_22ff88")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.SELECTION_TICK), captured)

        // Scrubbing Hue, Saturation, and Brightness sliders emits SLIDER_DETENT through ThemedLabeledSlider.
        captured.clear()
        val _ = composeRule.onNodeWithContentDescription("Hue")
            .performSemanticsAction(SemanticsActions.SetProgress) { setProgress ->
                val _ = setProgress(240f)
            }
        composeRule.waitForIdle()
        assertTrue(
            "Expected Hue slider scrubbing to emit SLIDER_DETENT",
            captured.contains(UiInteractionSound.SLIDER_DETENT),
        )

        captured.clear()
        val _ = composeRule.onNodeWithContentDescription("Saturation")
            .performSemanticsAction(SemanticsActions.SetProgress) { setProgress ->
                val _ = setProgress(0.2f)
            }
        composeRule.waitForIdle()
        assertTrue(
            "Expected Saturation slider scrubbing to emit SLIDER_DETENT",
            captured.contains(UiInteractionSound.SLIDER_DETENT),
        )

        captured.clear()
        val _ = composeRule.onNodeWithContentDescription("Brightness")
            .performSemanticsAction(SemanticsActions.SetProgress) { setProgress ->
                val _ = setProgress(0.3f)
            }
        composeRule.waitForIdle()
        assertTrue(
            "Expected Brightness slider scrubbing to emit SLIDER_DETENT",
            captured.contains(UiInteractionSound.SLIDER_DETENT),
        )
    }

    @Test
    fun chatVoiceBarButtonsEmitCuesWhenIdleAndPolicyCoordinatorSilencesDuringActiveVoice() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        host.setVoicePttEnabled(false)
        host.session.voice.setMicrophoneMuted(true)
        assertEquals(VoiceSessionState.IDLE, host.session.voice.state.value)

        val captured = mutableListOf<UiInteractionSound>()
        var controlsOpened = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    ChatVoiceBar(
                        host = host,
                        activeSubView = "local",
                        onOpenControls = { controlsOpened++ },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Channel button emits BUTTON_TAP.
        captured.clear()
        val _ = composeRule.onNodeWithTag("chat_voice_channel_button").performClick()
        composeRule.waitForIdle()
        assertEquals(1, controlsOpened)
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP), captured)

        // Mute button: unmuting emits TOGGLE_ON, muting emits TOGGLE_OFF.
        captured.clear()
        val _ = composeRule.onNodeWithTag("chat_voice_mute_button").performClick()
        composeRule.waitForIdle()
        assertFalse(host.session.voice.microphoneMuted.value)
        assertEquals(listOf(UiInteractionSound.TOGGLE_ON), captured)

        captured.clear()
        val _ = composeRule.onNodeWithTag("chat_voice_mute_button").performClick()
        composeRule.waitForIdle()
        assertTrue(host.session.voice.microphoneMuted.value)
        assertEquals(listOf(UiInteractionSound.TOGGLE_OFF), captured)

        // Mode button emits SELECTION_TICK.
        captured.clear()
        val _ = composeRule.onNodeWithTag("chat_voice_mode_button").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.SELECTION_TICK), captured)

        // Verify UiAudioPolicyCoordinator suppresses interaction cues whenever voice is active.
        val coordinator = UiAudioPolicyCoordinator(
            context = app,
            isAppInForeground = { true },
            isVoiceActive = { true },
        )
        assertFalse(coordinator.canPlayInteraction(volume = 1f, userInitiated = true))
        assertFalse(coordinator.canPlayInteraction(volume = 1f, userInitiated = false))
    }

    @Test
    fun placesDrawerAndControlsSettingsSwitchRowsEmitToggleAudioAndPreserveStateDescriptions() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.setShowFavoritesBar(false)
        val captured = mutableListOf<UiInteractionSound>()
        var showPlaces by mutableStateOf(true)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    if (showPlaces) {
                        PlacesDrawer(host = host, onDismiss = { showPlaces = false })
                    } else {
                        ControlsSettingsScreen(host = host)
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // PlacesDrawer: places_favorites_bar_switch emits TOGGLE_ON then TOGGLE_OFF.
        captured.clear()
        val _ = composeRule.onNodeWithTag("places_favorites_bar_switch")
            .assertIsOff()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.TOGGLE_ON), captured)

        val _ = composeRule.onNodeWithTag("places_favorites_bar_switch")
            .assertIsOn()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.TOGGLE_ON, UiInteractionSound.TOGGLE_OFF), captured)

        // Switch to ControlsSettingsScreen and verify keyboard + gamepad toggles emit audio & preserve stateDescription.
        showPlaces = false
        composeRule.waitForIdle()
        captured.clear()

        val initialKeyboard = host.worldInput.config.value.keyboardEnabled
        val keyboardNode = composeRule.onNodeWithTag("controls_keyboard_toggle")
        assertEquals(
            if (initialKeyboard) "On" else "Off",
            keyboardNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription),
        )
        val _ = keyboardNode.performClick()
        composeRule.waitForIdle()
        val expectedKeyboardCue = if (!initialKeyboard) {
            UiInteractionSound.TOGGLE_ON
        } else {
            UiInteractionSound.TOGGLE_OFF
        }
        assertEquals(listOf(expectedKeyboardCue), captured)
        assertEquals(
            if (!initialKeyboard) "On" else "Off",
            composeRule.onNodeWithTag("controls_keyboard_toggle")
                .fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription),
        )

        captured.clear()
        val initialGamepad = host.worldInput.config.value.gamepadEnabled
        val gamepadNode = composeRule.onNodeWithTag("controls_gamepad_toggle")
        assertEquals(
            if (initialGamepad) "On" else "Off",
            gamepadNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription),
        )
        val _ = gamepadNode.performClick()
        composeRule.waitForIdle()
        val expectedGamepadCue = if (!initialGamepad) {
            UiInteractionSound.TOGGLE_ON
        } else {
            UiInteractionSound.TOGGLE_OFF
        }
        assertEquals(listOf(expectedGamepadCue), captured)
    }
}
