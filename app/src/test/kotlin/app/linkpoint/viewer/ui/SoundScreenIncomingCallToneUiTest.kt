package app.linkpoint.viewer.ui

import android.app.Application
import android.content.Context
import android.media.RingtoneManager
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class SoundScreenIncomingCallToneUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun createHost(prefsName: String): ViewerHost {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val _ = sp.edit().clear().commit()
        return ViewerHost(app, Prefs(sp))
    }

    @Test
    fun incomingVoiceCallRowLaunchesRingtonePickerUpdatesToneLabelAndTargetsActiveChannelSettings() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val host = createHost("sound_incoming_call_tone_ui_test")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("ink")) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    NotificationAlertsAndTonesPanel(host = host)
                }
            }
        }

        val chooseToneNode = composeRule.onNodeWithTag("sound_notif_voice_incoming_call_choose_tone")
        val previewNode = composeRule.onNodeWithTag("sound_notif_voice_incoming_call_preview")
        val osSettingsNode = composeRule.onNodeWithTag("sound_notif_voice_incoming_call_os_settings")
        val switchNode = composeRule.onNodeWithTag("sound_notif_voice_incoming_call_switch")

        val _ = switchNode.performScrollTo()
        val _ = switchNode.assertIsDisplayed()
        val _ = switchNode.assertTextContains("System Default", substring = true)
        val _ = chooseToneNode.performScrollTo()
        val _ = chooseToneNode.assertIsDisplayed()
        val _ = previewNode.assertIsEnabled()

        // Clicking Choose Tone launches ACTION_RINGTONE_PICKER configured for TYPE_RINGTONE.
        val _ = chooseToneNode.performClick()
        composeRule.waitForIdle()
        val pickerIntent = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull("Expected ringtone picker intent", pickerIntent)
        assertEquals(RingtoneManager.ACTION_RINGTONE_PICKER, pickerIntent.action)
        assertEquals(
            RingtoneManager.TYPE_RINGTONE,
            pickerIntent.getIntExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, -1),
        )

        // Switching the incoming call ringtone to Silent updates the label and disables preview.
        composeRule.runOnUiThread {
            host.setIncomingVoiceCallRingtone(Prefs.NOTIFICATION_TONE_SILENT)
        }
        runBlocking { host.awaitPendingToneRotations() }
        composeRule.waitForIdle()
        val _ = switchNode.assertTextContains("Silent", substring = true)
        val _ = previewNode.assertIsNotEnabled()

        // Clicking OS Channel Settings targets the rotated active channel revision (v3).
        val _ = osSettingsNode.performScrollTo()
        val _ = osSettingsNode.performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            Shadows.shadowOf(app).peekNextStartedActivity() != null
        }
        val channelSettingsIntent = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull("Expected OS channel settings intent", channelSettingsIntent)
        assertEquals(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, channelSettingsIntent.action)
        assertEquals("voice_incoming_call_v3", channelSettingsIntent.getStringExtra(Settings.EXTRA_CHANNEL_ID))
    }

    @Test
    fun missedVoiceCallRowLaunchesNotificationPickerUpdatesToneLabelAndTargetsActiveChannelSettings() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val host = createHost("sound_missed_call_tone_ui_test")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("ink")) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    NotificationAlertsAndTonesPanel(host = host)
                }
            }
        }

        val chooseToneNode = composeRule.onNodeWithTag("sound_notif_voice_missed_call_choose_tone")
        val previewNode = composeRule.onNodeWithTag("sound_notif_voice_missed_call_preview")
        val osSettingsNode = composeRule.onNodeWithTag("sound_notif_voice_missed_call_os_settings")
        val switchNode = composeRule.onNodeWithTag("sound_notif_voice_missed_call_switch")

        val _ = switchNode.performScrollTo()
        val _ = switchNode.assertIsDisplayed()
        val _ = switchNode.assertTextContains("System Default", substring = true)
        val _ = chooseToneNode.performScrollTo()
        val _ = chooseToneNode.assertIsDisplayed()
        val _ = previewNode.assertIsEnabled()

        // Clicking Choose Tone launches ACTION_RINGTONE_PICKER configured for TYPE_NOTIFICATION.
        val _ = chooseToneNode.performClick()
        composeRule.waitForIdle()
        val pickerIntent = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull("Expected notification tone picker intent", pickerIntent)
        assertEquals(RingtoneManager.ACTION_RINGTONE_PICKER, pickerIntent.action)
        assertEquals(
            RingtoneManager.TYPE_NOTIFICATION,
            pickerIntent.getIntExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, -1),
        )

        // Switching the missed call tone to Silent updates the label and disables preview.
        composeRule.runOnUiThread {
            host.setMissedVoiceCallTone(Prefs.NOTIFICATION_TONE_SILENT)
        }
        runBlocking { host.awaitPendingToneRotations() }
        composeRule.waitForIdle()
        val _ = switchNode.assertTextContains("Silent", substring = true)
        val _ = previewNode.assertIsNotEnabled()

        // Clicking OS Channel Settings targets the rotated active channel revision (v2).
        val _ = osSettingsNode.performScrollTo()
        val _ = osSettingsNode.performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            Shadows.shadowOf(app).peekNextStartedActivity() != null
        }
        val channelSettingsIntent = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull("Expected OS channel settings intent", channelSettingsIntent)
        assertEquals(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, channelSettingsIntent.action)
        assertEquals("voice_missed_call_v2", channelSettingsIntent.getStringExtra(Settings.EXTRA_CHANNEL_ID))
    }

    @Test
    fun appUpdatesRowLaunchesNotificationPickerUpdatesToneLabelAndTargetsActiveChannelSettings() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val host = createHost("sound_app_updates_tone_ui_test")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("ink")) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    NotificationAlertsAndTonesPanel(host = host)
                }
            }
        }

        val chooseToneNode = composeRule.onNodeWithTag("sound_notif_app_updates_choose_tone")
        val previewNode = composeRule.onNodeWithTag("sound_notif_app_updates_preview")
        val osSettingsNode = composeRule.onNodeWithTag("sound_notif_app_updates_os_settings")
        val switchNode = composeRule.onNodeWithTag("sound_notif_app_updates_switch")

        val _ = switchNode.performScrollTo()
        val _ = switchNode.assertIsDisplayed()
        val _ = switchNode.assertTextContains("System Default", substring = true)
        val _ = chooseToneNode.performScrollTo()
        val _ = chooseToneNode.assertIsDisplayed()
        val _ = previewNode.assertIsEnabled()

        // Clicking Choose Tone launches ACTION_RINGTONE_PICKER configured for TYPE_NOTIFICATION.
        val _ = chooseToneNode.performClick()
        composeRule.waitForIdle()
        val pickerIntent = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull("Expected notification tone picker intent", pickerIntent)
        assertEquals(RingtoneManager.ACTION_RINGTONE_PICKER, pickerIntent.action)
        assertEquals(
            RingtoneManager.TYPE_NOTIFICATION,
            pickerIntent.getIntExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, -1),
        )

        // Switching the app updates tone to Silent updates the label and disables preview.
        composeRule.runOnUiThread {
            host.setAppUpdatesTone(Prefs.NOTIFICATION_TONE_SILENT)
        }
        runBlocking { host.awaitPendingToneRotations() }
        composeRule.waitForIdle()
        val _ = switchNode.assertTextContains("Silent", substring = true)
        val _ = previewNode.assertIsNotEnabled()

        // Clicking OS Channel Settings targets the rotated active channel revision (v2).
        val _ = osSettingsNode.performScrollTo()
        val _ = osSettingsNode.performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            Shadows.shadowOf(app).peekNextStartedActivity() != null
        }
        val channelSettingsIntent = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull("Expected OS channel settings intent", channelSettingsIntent)
        assertEquals(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, channelSettingsIntent.action)
        assertEquals("app_updates_v2", channelSettingsIntent.getStringExtra(Settings.EXTRA_CHANNEL_ID))
    }
}
