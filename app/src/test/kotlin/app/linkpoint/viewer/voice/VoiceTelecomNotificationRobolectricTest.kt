package app.linkpoint.viewer.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ViewerService
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class VoiceTelecomNotificationRobolectricTest {

    @Test
    fun `active voice call notification uses CallStyle forOngoingCall`() {
        val context = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val notification = ViewerService.createSessionNotification(
            context = context,
            statusText = null,
            voiceActive = true,
            mediaActive = false,
            nowPlaying = null,
            voiceConnecting = false,
            voiceMuted = false,
            voiceSpeakerOn = false,
            voiceCallLabel = "Alice Resident",
            hasRecordAudioPermission = true,
            sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
            canPostPromoted = false,
        )

        assertEquals(NotificationCompat.CATEGORY_CALL, notification.category)
        val template = notification.extras.getString(Notification.EXTRA_TEMPLATE)
        assertNotNull("Expected CallStyle template on ongoing call notification", template)
        assertTrue(
            "Expected CallStyle template, got $template",
            template.orEmpty().contains("CallStyle"),
        )
        val actions = notification.actions.orEmpty()
        assertTrue("Expected mute, speaker, and hang-up actions", actions.size >= 2)
    }

    @Test
    fun `rotateIncomingCallChannel keeps vibration disabled when prior channel has vibration off and non-null pattern`() {
        val context = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val nm = context.getSystemService(NotificationManager::class.java)
        assertNotNull(nm)
        val priorId = VoiceCallNotifications.incomingCallChannelId(revision = 1)
        val prior = NotificationChannel(priorId, "Incoming voice calls", NotificationManager.IMPORTANCE_HIGH).apply {
            vibrationPattern = longArrayOf(0L, 250L, 250L, 250L)
            enableVibration(false)
        }
        nm.createNotificationChannel(prior)
        val registeredPrior = nm.getNotificationChannel(priorId)
        assertNotNull(registeredPrior)
        assertFalse("Precondition: prior channel must have vibration disabled", registeredPrior.shouldVibrate())
        assertNotNull("Precondition: prior channel must have non-null vibrationPattern", registeredPrior.vibrationPattern)

        val nextId = VoiceCallNotifications.rotateIncomingCallChannel(
            context = context,
            previousRevision = 1,
            newRevision = 2,
            toneUri = null,
        )
        val rotated = nm.getNotificationChannel(nextId)
        assertNotNull(rotated)
        assertFalse("Rotating incoming call channel must keep vibration disabled", rotated.shouldVibrate())
    }

    @Test
    fun `rotateIncomingCallChannel preserves custom vibration pattern when prior channel has vibration enabled`() {
        val context = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val nm = context.getSystemService(NotificationManager::class.java)
        assertNotNull(nm)
        val expectedPattern = longArrayOf(0L, 150L, 100L, 150L)
        val priorId = VoiceCallNotifications.incomingCallChannelId(revision = 10)
        val prior = NotificationChannel(priorId, "Incoming voice calls", NotificationManager.IMPORTANCE_HIGH).apply {
            vibrationPattern = expectedPattern
            enableVibration(true)
        }
        nm.createNotificationChannel(prior)

        val nextId = VoiceCallNotifications.rotateIncomingCallChannel(
            context = context,
            previousRevision = 10,
            newRevision = 11,
            toneUri = null,
        )
        val rotated = nm.getNotificationChannel(nextId)
        assertNotNull(rotated)
        assertTrue("Rotating incoming call channel must keep vibration enabled", rotated.shouldVibrate())
        assertArrayEquals(expectedPattern, rotated.vibrationPattern)
    }
}
