package app.linkpoint.viewer

import android.os.Build
import app.linkpoint.core.voice.IncomingVoiceCall
import app.linkpoint.viewer.ui.evaluateOsNotificationsEnabled
import app.linkpoint.viewer.ui.shouldRequestRuntimeNotificationPermission
import app.linkpoint.viewer.voice.VoiceCallNotifications
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class NotificationPermissionAndMissedVoiceCallTest {

    private fun readAppSource(relPath: String): String = listOf(File(relPath), File("app", relPath)).first { it.exists() }.readText()

    @Test
    fun `shouldAutoRequestNotificationPermission prompts only once on Android 13+ when not granted`() {
        assertFalse(
            shouldAutoRequestNotificationPermission(
                sdkInt = Build.VERSION_CODES.S_V2,
                isGranted = false,
                alreadyRequested = false,
            ),
        )
        assertTrue(
            shouldAutoRequestNotificationPermission(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                isGranted = false,
                alreadyRequested = false,
            ),
        )
        assertFalse(
            shouldAutoRequestNotificationPermission(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                isGranted = false,
                alreadyRequested = true,
            ),
        )
        assertFalse(
            shouldAutoRequestNotificationPermission(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                isGranted = true,
                alreadyRequested = false,
            ),
        )
    }

    @Test
    fun `evaluateOsNotificationsEnabled checks both POST_NOTIFICATIONS on API 33+ and areNotificationsEnabled`() {
        assertTrue(
            evaluateOsNotificationsEnabled(
                sdkInt = Build.VERSION_CODES.S_V2,
                postNotificationsGranted = false,
                areNotificationsEnabled = true,
            ),
        )
        assertFalse(
            evaluateOsNotificationsEnabled(
                sdkInt = Build.VERSION_CODES.S_V2,
                postNotificationsGranted = true,
                areNotificationsEnabled = false,
            ),
        )
        assertTrue(
            evaluateOsNotificationsEnabled(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                postNotificationsGranted = true,
                areNotificationsEnabled = true,
            ),
        )
        assertFalse(
            evaluateOsNotificationsEnabled(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                postNotificationsGranted = false,
                areNotificationsEnabled = true,
            ),
        )
        assertFalse(
            evaluateOsNotificationsEnabled(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                postNotificationsGranted = true,
                areNotificationsEnabled = false,
            ),
        )
    }

    @Test
    fun `shouldRequestRuntimeNotificationPermission distinguishes eligible prompt vs system settings fallback`() {
        assertFalse(
            shouldRequestRuntimeNotificationPermission(
                sdkInt = Build.VERSION_CODES.S_V2,
                postNotificationsGranted = false,
                alreadyRequested = false,
                shouldShowRationale = false,
            ),
        )
        assertTrue(
            shouldRequestRuntimeNotificationPermission(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                postNotificationsGranted = false,
                alreadyRequested = false,
                shouldShowRationale = false,
            ),
        )
        assertTrue(
            shouldRequestRuntimeNotificationPermission(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                postNotificationsGranted = false,
                alreadyRequested = true,
                shouldShowRationale = true,
            ),
        )
        assertFalse(
            shouldRequestRuntimeNotificationPermission(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                postNotificationsGranted = false,
                alreadyRequested = true,
                shouldShowRationale = false,
            ),
        )
        assertFalse(
            shouldRequestRuntimeNotificationPermission(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                postNotificationsGranted = true,
                alreadyRequested = false,
                shouldShowRationale = false,
            ),
        )
    }

    @Test
    fun `DND guards suppress incoming and missed voice call Android notifications`() {
        val call = IncomingVoiceCall(
            callId = "call-1",
            sessionId = UUID.randomUUID(),
            callerId = UUID.randomUUID(),
            callerName = "Alice",
        )
        assertTrue(shouldShowIncomingVoiceCallNotification(call, doNotDisturb = false))
        assertFalse(shouldShowIncomingVoiceCallNotification(call, doNotDisturb = true))
        assertFalse(shouldShowIncomingVoiceCallNotification(null, doNotDisturb = false))
        assertFalse(shouldShowIncomingVoiceCallNotification(null, doNotDisturb = true))

        assertTrue(
            shouldPostMissedVoiceCallNotification(
                doNotDisturb = false,
                notifyIncomingVoiceCalls = true,
                appInForeground = false,
            ),
        )
        assertFalse(
            shouldPostMissedVoiceCallNotification(
                doNotDisturb = true,
                notifyIncomingVoiceCalls = true,
                appInForeground = false,
            ),
        )
        assertFalse(
            shouldPostMissedVoiceCallNotification(
                doNotDisturb = false,
                notifyIncomingVoiceCalls = false,
                appInForeground = false,
            ),
        )
        assertFalse(
            shouldPostMissedVoiceCallNotification(
                doNotDisturb = false,
                notifyIncomingVoiceCalls = true,
                appInForeground = true,
            ),
        )
        assertFalse(
            shouldPostMissedVoiceCallNotification(
                doNotDisturb = true,
                notifyIncomingVoiceCalls = false,
                appInForeground = true,
            ),
        )
    }

    @Test
    fun `VoiceCallNotifications parses Call Back intent extras and allocates stable missed-call IDs`() {
        val sessionId = UUID.randomUUID()
        val callerId = UUID.randomUUID()

        val p2p = VoiceCallNotifications.parseCallBackRequest(
            sessionIdRaw = sessionId.toString(),
            callerIdRaw = callerId.toString(),
            labelRaw = "Alice Resident",
            isGroupCall = false,
        )
        assertNotNull(p2p)
        assertEquals(sessionId, p2p!!.sessionId)
        assertEquals(callerId, p2p.callerId)
        assertEquals("Alice Resident", p2p.label)
        assertFalse(p2p.isGroupCall)

        val group = VoiceCallNotifications.parseCallBackRequest(
            sessionIdRaw = sessionId.toString(),
            callerIdRaw = null,
            labelRaw = "  ",
            isGroupCall = true,
        )
        assertNotNull(group)
        assertEquals(sessionId, group!!.sessionId)
        assertNull(group.callerId)
        assertEquals("Voice Call", group.label)
        assertTrue(group.isGroupCall)

        assertNull(
            VoiceCallNotifications.parseCallBackRequest(
                sessionIdRaw = "not-a-uuid",
                callerIdRaw = null,
                labelRaw = "Alice",
                isGroupCall = false,
            ),
        )

        val notifId = VoiceCallNotifications.missedCallNotificationId(sessionId.toString())
        assertTrue(notifId >= VoiceCallNotifications.NOTIFICATION_ID_MISSED_CALL_BASE)
        assertTrue(notifId < VoiceCallNotifications.NOTIFICATION_ID_MISSED_CALL_BASE + 1000)
        assertEquals(notifId, VoiceCallNotifications.missedCallNotificationId(sessionId.toString()))
    }

    @Test
    fun `source contracts wire permission status, DND voice guard, missed-call persistence, and Call Back`() {
        val mainActivity = readAppSource("src/main/kotlin/app/linkpoint/viewer/MainActivity.kt")
        assertTrue(mainActivity.contains("host.onNotificationPermissionResult(granted)"))
        assertTrue(mainActivity.contains("shouldAutoRequestNotificationPermission("))

        val voiceTrampoline = readAppSource("src/main/kotlin/app/linkpoint/viewer/VoiceCallAcceptActivity.kt")
        assertTrue(voiceTrampoline.contains("VoiceCallNotifications.ACTION_CALL_BACK_MISSED_CALL"))
        assertTrue(voiceTrampoline.contains("host.callBackMissedVoiceCall("))

        val settingsPanel = readAppSource(
            "src/main/kotlin/app/linkpoint/viewer/ui/NotificationsAndConnectionSettingsSection.kt",
        )
        assertTrue(settingsPanel.contains("Lifecycle.Event.ON_RESUME"))
        assertTrue(settingsPanel.contains("areNotificationsEnabled()"))
        assertTrue(settingsPanel.contains("settings_notifications_panel_subtitle_blocked"))
        assertTrue(settingsPanel.contains("settings_notifications_blocked_banner"))
        assertTrue(settingsPanel.contains("settings_notifications_enable_button"))
        assertTrue(settingsPanel.contains("Settings.ACTION_APP_NOTIFICATION_SETTINGS"))

        val viewerHost = readAppSource("src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt")
        assertTrue(viewerHost.contains("session.doNotDisturb"))
        assertTrue(viewerHost.contains("shouldShowIncomingVoiceCallNotification("))
        assertTrue(viewerHost.contains("session.voice.events.collect"))
        assertTrue(viewerHost.contains("IncomingCallTimedOut"))
        assertTrue(viewerHost.contains("session.recordMissedVoiceCall(call)"))
        assertTrue(viewerHost.contains("VoiceCallNotifications.showMissedCall(app, call)"))
        assertTrue(viewerHost.contains("session.startVoiceCall("))

        val notifCenter = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/NotificationCenterUi.kt")
        assertTrue(notifCenter.contains("NotificationKind.MISSED_VOICE_CALL"))
        assertTrue(notifCenter.contains("notif_missed_call_callback"))
        assertTrue(notifCenter.contains("host.callBackMissedVoiceCall("))

        val bgNotif = readAppSource("src/main/kotlin/app/linkpoint/viewer/BackgroundNotificationManager.kt")
        assertTrue(bgNotif.contains("it.kind != NotificationKind.MISSED_VOICE_CALL"))
    }
}
