package app.linkpoint.viewer.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Contract tests verifying that Notifications and Connection & Background settings are split
 * into top-level [SettingsScreen] panels, removed from [GraphicsSettingsPanel], and reachable
 * via the [NotificationCenterDrawer] header settings shortcut.
 */
class NotificationsAndConnectionSettingsTest {

    private fun readAppSource(relPath: String): String = listOf(File(relPath), File("app", relPath)).first { it.exists() }.readText()

    @Test
    fun notificationsAndConnectionPanelsPreserveAllTagsAndUseThemedComponents() {
        val src = readAppSource(
            "src/main/kotlin/app/linkpoint/viewer/ui/NotificationsAndConnectionSettingsSection.kt",
        )
        val requiredTags = listOf(
            "settings_keyword_alerts_panel",
            "settings_keyword_alerts_enabled_toggle",
            "settings_keyword_alerts_input",
            "settings_keyword_alerts_avatar_name_toggle",
            "settings_keyword_alerts_whole_words_toggle",
            "settings_keyword_scope_local",
            "settings_keyword_scope_private_im",
            "settings_keyword_scope_group",
            "settings_keyword_alerts_preview_bubble",
            "settings_notifications_panel",
            "settings_open_sound_notifications_button",
            "settings_connection_panel",
            "settings_auto_reconnect_toggle",
            "settings_notify_incoming_voice_calls_toggle",
            "settings_notify_incoming_voice_calls_channel_button",
            "settings_notify_chat_bubbles_toggle",
            "settings_radar_alert_chat_range_toggle",
            "settings_radar_alert_draw_distance_toggle",
            "settings_radar_alert_region_toggle",
            "settings_radar_alert_local_chat_toggle",
            "settings_radar_alert_toast_toggle",
            "settings_radar_alert_sound_toggle",
            "settings_radar_alert_background_toggle",
            "settings_keep_wifi_on_toggle",
            "settings_battery_optimization_row",
        )
        for (tag in requiredTags) {
            assertTrue("Expected testTag '$tag' in NotificationsAndConnectionSettingsSection.kt", src.contains(tag))
        }
        assertTrue(src.contains("TOTAL_NOTIFICATION_CHANNELS = 7"))
        assertTrue(src.contains("VoiceCallNotifications.ensureChannels"))
        assertTrue(src.contains("VoiceCallNotifications.buildIncomingChannelSettingsIntent"))
        assertTrue(src.contains("SOUND_NOTIFICATIONS_PANEL_KEY"))
        assertTrue(src.contains("ThemedToolPanel"))
        assertTrue(src.contains("ThemedSwitchRow"))
        assertTrue(src.contains("ThemedButton"))
        assertTrue(src.contains("SettingsSectionRole.NOTIFICATIONS"))
        assertTrue(src.contains("SettingsSectionRole.CONNECTIVITY"))
        assertFalse("Must not hardcode Color(0x literals", src.contains("Color(0x"))

        val voiceUiSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/VoiceUi.kt")
        assertTrue(voiceUiSrc.contains("voice_incoming_silence_button"))
        assertTrue(voiceUiSrc.contains("social_voice_call_silence"))
        assertTrue(voiceUiSrc.contains("isRinging"))
        assertTrue(voiceUiSrc.contains("onSilence"))
    }

    @Test
    fun soundScreenExposesUnifiedFiveChannelNotificationAlertsAndTonesPanel() {
        val soundSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/SoundScreen.kt")
        assertTrue(soundSrc.contains("SOUND_NOTIFICATIONS_PANEL_KEY"))
        assertTrue(soundSrc.contains("NotificationAlertsAndTonesPanel"))
        assertTrue(soundSrc.contains("RingtoneManager.ACTION_RINGTONE_PICKER"))
        assertTrue(soundSrc.contains("BackgroundNotificationManager.buildChannelSettingsIntent"))
        assertTrue(soundSrc.contains("BackgroundNotificationChannel.PRIVATE_IM"))
        assertTrue(soundSrc.contains("BackgroundNotificationChannel.GROUP_CHAT"))
        assertTrue(soundSrc.contains("BackgroundNotificationChannel.INVENTORY_OFFERS"))
        assertTrue(soundSrc.contains("BackgroundNotificationChannel.WORLD_ALERTS"))
        assertTrue(soundSrc.contains("BackgroundNotificationChannel.LOCAL_CHAT"))
        assertTrue(soundSrc.contains("BackgroundNotificationChannel.RADAR_ALERTS"))
        assertTrue(soundSrc.contains("BackgroundNotificationChannel.KEYWORD_ALERTS"))
        assertTrue(soundSrc.contains("sound_notif_\${spec.channel.channelId}_switch"))
        assertTrue(soundSrc.contains("sound_notif_\${spec.channel.channelId}_choose_tone"))
        assertTrue(soundSrc.contains("sound_notif_\${spec.channel.channelId}_preview"))
        assertTrue(soundSrc.contains("sound_notif_\${spec.channel.channelId}_os_settings"))
        assertTrue(soundSrc.contains("putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)"))
        assertTrue(soundSrc.contains("R.string.sound_notif_tone_silent"))
        assertTrue(soundSrc.contains("enabled = spec.enabled && !isSilent"))
        assertFalse("Must not hardcode Color(0x literals", soundSrc.contains("Color(0x"))
    }

    @Test
    fun mapPickedNotificationToneUriMapsSilentDefaultAndCustomSelections() {
        val defaultUri = "content://settings/system/notification_sound"
        org.junit.Assert.assertEquals(
            app.linkpoint.viewer.data.Prefs.NOTIFICATION_TONE_SILENT,
            mapPickedNotificationToneUri(pickedUriString = null, defaultUriString = defaultUri),
        )
        org.junit.Assert.assertEquals(
            app.linkpoint.viewer.data.Prefs.NOTIFICATION_TONE_SILENT,
            mapPickedNotificationToneUri(pickedUriString = "   ", defaultUriString = defaultUri),
        )
        org.junit.Assert.assertNull(
            mapPickedNotificationToneUri(pickedUriString = defaultUri, defaultUriString = defaultUri),
        )
        org.junit.Assert.assertEquals(
            "content://media/internal/audio/media/55",
            mapPickedNotificationToneUri(
                pickedUriString = " content://media/internal/audio/media/55 ",
                defaultUriString = defaultUri,
            ),
        )
    }

    @Test
    fun graphicsSettingsPanelContainsZeroNotificationOrConnectivityControls() {
        val graphicsSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/GraphicsSettingsSection.kt")
        val forbiddenTokens = listOf(
            "settings_auto_reconnect_toggle",
            "settings_notify_private_im_toggle",
            "settings_notify_group_chat_toggle",
            "settings_notify_local_chat_toggle",
            "settings_notify_world_alerts_toggle",
            "settings_keep_wifi_on_toggle",
            "settings_battery_optimization_row",
            "NotificationCategorySettingRow",
            "ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS",
        )
        for (token in forbiddenTokens) {
            assertFalse(
                "GraphicsSettingsSection.kt must not contain '$token'",
                graphicsSrc.contains(token),
            )
        }
        assertTrue(
            "GraphicsSettingsSection.kt must keep Keep 3D World Ready in Background",
            graphicsSrc.contains("settings_keep_world_background_toggle"),
        )
    }

    @Test
    fun notificationCenterDrawerAndNavigationWireShortcutToNotificationsPanel() {
        val drawerSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/NotificationCenterUi.kt")
        assertTrue(drawerSrc.contains("onOpenNotificationSettings"))
        assertTrue(drawerSrc.contains("notification_drawer_settings"))
        assertTrue(drawerSrc.contains("Icons.Filled.Settings"))

        val rootSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt")
        assertTrue(rootSrc.contains("onOpenNotificationSettings = {"))
        assertTrue(rootSrc.contains("host.closeNotificationDrawer()"))
        assertTrue(rootSrc.contains("host.openSettingsTargetKey.value = SETTINGS_NOTIFICATIONS_PANEL_KEY"))
        assertTrue(rootSrc.contains("host.openSettingsRequested.value = true"))

        val moreSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/SettingsScreen.kt")
        assertTrue(moreSrc.contains("item(key = SETTINGS_NOTIFICATIONS_PANEL_KEY)"))
        assertTrue(moreSrc.contains("NotificationsSettingsPanel("))
        assertTrue(moreSrc.contains("item(key = SETTINGS_CONNECTION_PANEL_KEY)"))
        assertTrue(moreSrc.contains("ConnectionSettingsPanel("))
        assertTrue(moreSrc.contains("rememberLazyListState()"))
        assertTrue(moreSrc.contains("host.openSettingsTargetKey.collectAsState()"))
        assertTrue(moreSrc.contains("animateScrollToItem"))
    }
}
