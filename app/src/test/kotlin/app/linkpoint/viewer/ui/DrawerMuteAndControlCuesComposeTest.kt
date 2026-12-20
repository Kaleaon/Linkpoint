package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.DisconnectNotice
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.audio.AudioSettings
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.LocalUiAudioFeedback
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.UiInteractionSound
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class DrawerMuteAndControlCuesComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun closingQuickPrefsPhototoolsAndPlacesEmitsOnlyDrawerCloseAndZeroButtonTap() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val captured = mutableListOf<UiInteractionSound>()
        var showQuickPrefs by mutableStateOf(false)
        var showPhototools by mutableStateOf(false)
        var showPlaces by mutableStateOf(false)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    if (showQuickPrefs) {
                        QuickPrefsDrawer(
                            host = host,
                            onClose = {
                                showQuickPrefs = false
                                captured += UiInteractionSound.DRAWER_CLOSE
                            },
                        )
                    }
                    if (showPhototools) {
                        PhototoolsDrawer(
                            host = host,
                            cameraRig = null,
                            onClose = {
                                showPhototools = false
                                captured += UiInteractionSound.DRAWER_CLOSE
                            },
                        )
                    }
                    if (showPlaces) {
                        PlacesDrawer(
                            host = host,
                            onDismiss = { showPlaces = false },
                        )
                    }
                }
            }
        }

        // QuickPrefsDrawer close button emits only host DRAWER_CLOSE (zero BUTTON_TAP).
        showQuickPrefs = true
        composeRule.waitForIdle()
        captured.clear()
        val _ = composeRule.onNodeWithContentDescription("Close Quick-Prefs").performClick()
        composeRule.waitForIdle()
        assertFalse(showQuickPrefs)
        assertEquals(listOf(UiInteractionSound.DRAWER_CLOSE), captured)
        assertEquals(0, captured.count { it == UiInteractionSound.BUTTON_TAP })

        // PhototoolsDrawer close button emits only host DRAWER_CLOSE (zero BUTTON_TAP).
        showPhototools = true
        composeRule.waitForIdle()
        captured.clear()
        val _ = composeRule.onNodeWithContentDescription("Close Phototools Studio").performClick()
        composeRule.waitForIdle()
        assertFalse(showPhototools)
        assertEquals(listOf(UiInteractionSound.DRAWER_CLOSE), captured)
        assertEquals(0, captured.count { it == UiInteractionSound.BUTTON_TAP })

        // PlacesDrawer close button emits only AccessibleModalOverlayHost DRAWER_CLOSE (zero BUTTON_TAP).
        captured.clear()
        showPlaces = true
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)
        captured.clear()
        val _ = composeRule.onNodeWithContentDescription("Close Places").performClick()
        composeRule.waitForIdle()
        assertFalse(showPlaces)
        assertEquals(listOf(UiInteractionSound.DRAWER_CLOSE), captured)
        assertEquals(0, captured.count { it == UiInteractionSound.BUTTON_TAP })
    }

    @Test
    fun themedSwitchRowInvertAudioCueFlipsToggleCueDirection() {
        val captured = mutableListOf<UiInteractionSound>()
        var normalChecked by mutableStateOf(false)
        var invertedChecked by mutableStateOf(false)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    Column {
                        ThemedSwitchRow(
                            title = "Normal Switch",
                            checked = normalChecked,
                            onCheckedChange = { normalChecked = it },
                            modifier = Modifier.testTag("normal_switch"),
                        )
                        ThemedSwitchRow(
                            title = "Inverted Switch",
                            checked = invertedChecked,
                            onCheckedChange = { invertedChecked = it },
                            invertAudioCue = true,
                            modifier = Modifier.testTag("inverted_switch"),
                        )
                    }
                }
            }
        }

        val _ = composeRule.onNodeWithTag("normal_switch").performClick()
        val _ = composeRule.onNodeWithTag("normal_switch").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.TOGGLE_ON, UiInteractionSound.TOGGLE_OFF), captured)

        captured.clear()
        val _ = composeRule.onNodeWithTag("inverted_switch").performClick()
        val _ = composeRule.onNodeWithTag("inverted_switch").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.TOGGLE_OFF, UiInteractionSound.TOGGLE_ON), captured)
    }

    @Test
    fun quickPrefsMasterMuteEmitsFallingOnMuteAndRisingOnUnmuteAndTogglesInteractionCues() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.setAudio {
            AudioSettings(
                masterMuted = false,
                uiSoundsOn = true,
                uiInteractionSoundsOn = true,
            )
        }
        val captured = mutableListOf<UiInteractionSound>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    QuickPrefsDrawer(
                        host = host,
                        onClose = {},
                    )
                }
            }
        }

        // Mute -> TOGGLE_OFF, Unmute -> TOGGLE_ON.
        val _ = composeRule.onNodeWithTag("quick_prefs_audio_master_mute").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(host.audioSettings.value.masterMuted)
        assertEquals(listOf(UiInteractionSound.TOGGLE_OFF), captured)

        val _ = composeRule.onNodeWithTag("quick_prefs_audio_master_mute").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertFalse(host.audioSettings.value.masterMuted)
        assertEquals(listOf(UiInteractionSound.TOGGLE_OFF, UiInteractionSound.TOGGLE_ON), captured)

        // New uiInteractionSoundsOn switch toggles audioCfg.uiInteractionSoundsOn.
        captured.clear()
        val _ = composeRule.onNodeWithTag("quick_prefs_audio_ui_interaction")
            .performScrollTo()
            .assertIsEnabled()
            .assertIsOn()
            .performClick()
        composeRule.waitForIdle()
        assertFalse(host.audioSettings.value.uiInteractionSoundsOn)
        assertEquals(listOf(UiInteractionSound.TOGGLE_OFF), captured)

        val _ = composeRule.onNodeWithTag("quick_prefs_audio_ui_interaction")
            .performScrollTo()
            .assertIsOff()
            .performClick()
        composeRule.waitForIdle()
        assertTrue(host.audioSettings.value.uiInteractionSoundsOn)
        assertEquals(listOf(UiInteractionSound.TOGGLE_OFF, UiInteractionSound.TOGGLE_ON), captured)

        // Disabling uiSoundsOn makes effectiveUiOn false and disables the interaction cues switch.
        val _ = composeRule.onNodeWithTag("quick_prefs_audio_ui_chimes").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertFalse(host.audioSettings.value.effectiveUiOn)
        val _ = composeRule.onNodeWithTag("quick_prefs_audio_ui_interaction")
            .performScrollTo()
            .assertIsNotEnabled()
    }

    @Test
    fun soundScreenMasterMuteEmitsFallingOnMuteAndRisingOnUnmute() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.setAudio { AudioSettings(masterMuted = false) }
        val captured = mutableListOf<UiInteractionSound>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    SoundScreen(host = host)
                }
            }
        }

        val _ = composeRule.onNodeWithTag("sound_master_mute").performClick()
        composeRule.waitForIdle()
        assertTrue(host.audioSettings.value.masterMuted)
        assertEquals(listOf(UiInteractionSound.TOGGLE_OFF), captured)

        val _ = composeRule.onNodeWithTag("sound_master_mute").performClick()
        composeRule.waitForIdle()
        assertFalse(host.audioSettings.value.masterMuted)
        assertEquals(listOf(UiInteractionSound.TOGGLE_OFF, UiInteractionSound.TOGGLE_ON), captured)
    }

    @Test
    @Config(qualifiers = "w600dp-h800dp")
    fun notificationBellAndDrawerControlsEmitExpectedSemanticCues() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.session.setDoNotDisturb(false)
        val captured = mutableListOf<UiInteractionSound>()
        var bellClicks = 0
        var floatingBellClicks = 0
        var settingsClicks = 0
        var showDrawer by mutableStateOf(false)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    if (!showDrawer) {
                        Column {
                            NotificationBellButton(
                                host = host,
                                onClick = { bellClicks++ },
                                tonalFloating = false,
                                testTagName = "test_bell_standard",
                            )
                            NotificationBellButton(
                                host = host,
                                onClick = { floatingBellClicks++ },
                                tonalFloating = true,
                                testTagName = "test_bell_floating",
                            )
                        }
                    } else {
                        NotificationCenterDrawer(
                            host = host,
                            onDismiss = { showDrawer = false },
                            onOpenNotificationSettings = { settingsClicks++ },
                        )
                    }
                }
            }
        }

        composeRule.waitForIdle()

        // NotificationBellButton (both standard and tonalFloating variants) emit BUTTON_TAP.
        val _ = composeRule.onNodeWithTag("test_bell_standard").performClick()
        val _ = composeRule.onNodeWithTag("test_bell_floating").performClick()
        composeRule.waitForIdle()
        assertEquals(1, bellClicks)
        assertEquals(1, floatingBellClicks)
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP, UiInteractionSound.BUTTON_TAP), captured)

        // Open NotificationCenterDrawer and clear initial DRAWER_OPEN cue.
        showDrawer = true
        composeRule.waitForIdle()
        captured.clear()

        // notification_drawer_settings emits BUTTON_TAP.
        captured.clear()
        val _ = composeRule.onNodeWithTag("notification_drawer_settings")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(1, settingsClicks)
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP), captured)

        // notification_dnd_row emits TOGGLE_ON then TOGGLE_OFF.
        captured.clear()
        val _ = composeRule.onNodeWithTag("notification_dnd_row")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertTrue(host.session.doNotDisturb.value)
        assertEquals(listOf(UiInteractionSound.TOGGLE_ON), captured)

        val _ = composeRule.onNodeWithTag("notification_dnd_row")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertFalse(host.session.doNotDisturb.value)
        assertEquals(listOf(UiInteractionSound.TOGGLE_ON, UiInteractionSound.TOGGLE_OFF), captured)

        // Ensure ALL filter is active, then verify re-tapping active tab emits nothing
        // and switching tabs emits SELECTION_TICK.
        val _ = composeRule.onNodeWithTag("notification_filter_all")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        captured.clear()

        val _ = composeRule.onNodeWithTag("notification_filter_all")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(emptyList<UiInteractionSound>(), captured)

        val _ = composeRule.onNodeWithTag("notification_filter_actionable")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.SELECTION_TICK), captured)

        val _ = composeRule.onNodeWithTag("notification_filter_actionable")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.SELECTION_TICK), captured)

        val _ = composeRule.onNodeWithTag("notification_filter_alerts")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.SELECTION_TICK, UiInteractionSound.SELECTION_TICK), captured)
    }

    @Test
    fun postDisconnectTabButtonEmitsTabSwitchOnlyWhenChangingTab() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val captured = mutableListOf<UiInteractionSound>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    PostDisconnectChatSheet(
                        host = host,
                        notice = DisconnectNotice(reason = "Lost connection", regionName = "TestRegion"),
                        reconnectLabel = "Reconnect",
                        canReconnect = true,
                        onDismiss = {},
                        onReconnect = {},
                    )
                }
            }
        }

        composeRule.waitForIdle()
        // Ignore initial sheet open audio if any.
        captured.clear()

        // Tapping already-selected Local tab emits nothing.
        val _ = composeRule.onNodeWithTag("post_disconnect_chat_tab_local")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(emptyList<UiInteractionSound>(), captured)

        // Switching to IM tab emits TAB_SWITCH.
        val _ = composeRule.onNodeWithTag("post_disconnect_chat_tab_im")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.TAB_SWITCH), captured)

        // Re-tapping IM tab emits nothing.
        val _ = composeRule.onNodeWithTag("post_disconnect_chat_tab_im")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.TAB_SWITCH), captured)

        // Switching to Groups tab emits TAB_SWITCH.
        val _ = composeRule.onNodeWithTag("post_disconnect_chat_tab_groups")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.TAB_SWITCH, UiInteractionSound.TAB_SWITCH), captured)
    }

    @Test
    fun worldZenToggleEmitsToggleOnAndToggleOff() {
        val captured = mutableListOf<UiInteractionSound>()
        var zenMode by mutableStateOf(false)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    WorldZenToggleButton(
                        zenMode = zenMode,
                        onToggleZen = { zenMode = !zenMode },
                        modifier = Modifier.testTag("world_zen_toggle"),
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag("world_zen_toggle").performClick()
        composeRule.waitForIdle()
        assertTrue(zenMode)
        assertEquals(listOf(UiInteractionSound.TOGGLE_ON), captured)

        val _ = composeRule.onNodeWithTag("world_zen_toggle").performClick()
        composeRule.waitForIdle()
        assertFalse(zenMode)
        assertEquals(listOf(UiInteractionSound.TOGGLE_ON, UiInteractionSound.TOGGLE_OFF), captured)
    }
}
