package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.BackgroundNotificationChannel
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.calendar.CalendarEventDraft
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.PaletteFamily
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
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class EventReminderAudioPolicyRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun soundScreenNotificationPanelRendersEventRemindersControlsAndPersistsToggleAndToneState() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val prefs = Prefs(app)
        app.host.setNotifyEventReminders(true)
        app.host.setNotificationTone(BackgroundNotificationChannel.EVENT_REMINDERS, null)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    NotificationAlertsAndTonesPanel(host = app.host)
                }
            }
        }

        val _ = composeRule.onNodeWithTag("sound_notif_event_reminders_switch").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("sound_notif_event_reminders_choose_tone").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("sound_notif_event_reminders_preview").performScrollTo().assertIsEnabled()
        val _ = composeRule.onNodeWithTag("sound_notif_event_reminders_os_settings").performScrollTo().assertIsDisplayed()

        // Toggling off persists to host state and Prefs and disables tone actions.
        val _ = composeRule.onNodeWithTag("sound_notif_event_reminders_switch").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertFalse(app.host.notifyEventReminders.value)
        assertFalse(prefs.notifyEventReminders)
        val _ = composeRule.onNodeWithTag("sound_notif_event_reminders_preview").performScrollTo().assertIsNotEnabled()

        // Re-enabling and choosing Silent disables only the preview button.
        val _ = composeRule.onNodeWithTag("sound_notif_event_reminders_switch").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(app.host.notifyEventReminders.value)
        app.host.setNotificationTone(BackgroundNotificationChannel.EVENT_REMINDERS, Prefs.NOTIFICATION_TONE_SILENT)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("sound_notif_event_reminders_choose_tone").performScrollTo().assertIsEnabled()
        val _ = composeRule.onNodeWithTag("sound_notif_event_reminders_preview").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun notificationsSettingsPanelReportsActiveAndTotalCountsAcrossAllNineChannels() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val nm = app.getSystemService(android.app.NotificationManager::class.java)
        org.robolectric.Shadows.shadowOf(nm).setNotificationsEnabled(true)
        // Enable all 12 notification categories (9 BackgroundNotificationChannel + voice/update)
        app.host.setNotifyPrivateIm(true)
        app.host.setNotifyGroupChat(true)
        app.host.setNotifyLocalChat(true)
        app.host.setNotifyInventoryOffers(true)
        app.host.setNotifyWorldAlerts(true)
        app.host.setNotifyRadarAlerts(true)
        app.host.setKeywordAlertsEnabled(true)
        app.host.setNotifyMcpApprovals(true)
        app.host.setNotifyEventReminders(true)
        app.host.setNotifyIncomingVoiceCalls(true)
        app.host.setNotifyMissedVoiceCalls(true)
        app.host.setNotifyAppUpdates(true)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    NotificationsSettingsPanel(
                        host = app.host,
                        presetGroup = PaletteFamily.entries.first(),
                    )
                }
            }
        }

        val total = BackgroundNotificationChannel.entries.size + 3
        assertEquals(12, total)
        val _ = composeRule.onNodeWithText("12 of 12 channels active", substring = true).assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Event Reminders", substring = true).assertIsDisplayed()
        val _ = composeRule.onNodeWithText("MCP Approvals", substring = true).assertIsDisplayed()

        // Disabling Event Reminders and MCP Approvals drops active count from 12 to 10 of 12.
        app.host.setNotifyEventReminders(false)
        app.host.setNotifyMcpApprovals(false)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithText("10 of 12 channels active", substring = true).assertIsDisplayed()
    }

    @Test
    fun eventReminderPickerDialogEmitsDrawerOpenAndCloseWithoutDuplicateCloseTap() {
        val captured = mutableListOf<UiInteractionSound>()
        var showDialog by mutableStateOf(false)
        val nowMs = System.currentTimeMillis()
        val draft = CalendarEventDraft(
            id = "event_audio_1",
            title = "Live Acoustic Set",
            description = "Evening concert",
            regionName = "Acoustic Cove",
            localX = 128,
            localY = 128,
            localZ = 25,
            startTimeUtcMs = nowMs + 60L * 60_000L,
            endTimeUtcMs = nowMs + 120L * 60_000L,
            slurl = "secondlife://Acoustic%20Cove/128/128/25",
            webSlurl = "https://maps.secondlife.com/secondlife/Acoustic%20Cove/128/128/25",
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    if (showDialog) {
                        EventReminderPickerDialog(
                            draft = draft,
                            existingReminder = null,
                            onSelectLeadTime = { showDialog = false },
                            onCancelReminder = { showDialog = false },
                            onDismiss = { showDialog = false },
                            hasNotificationPermission = true,
                        )
                    }
                }
            }
        }

        composeRule.waitForIdle()
        assertEquals(emptyList<UiInteractionSound>(), captured)

        // Opening the dialog emits DRAWER_OPEN once.
        showDialog = true
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("event_reminder_picker_dialog").assertIsDisplayed()
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN), captured)

        // Dismissing via ThemedToolPanel close button emits only DRAWER_CLOSE (no duplicate BUTTON_TAP).
        val _ = composeRule.onNodeWithTag("tool_panel_close").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertFalse(showDialog)
        assertEquals(listOf(UiInteractionSound.DRAWER_OPEN, UiInteractionSound.DRAWER_CLOSE), captured)
    }
}
