package app.linkpoint.viewer

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.media.RingtoneManager
import android.os.Bundle
import androidx.core.app.RemoteInput
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.data.SettingsBackupCodec
import app.linkpoint.viewer.data.SettingsBackupParseResult
import app.linkpoint.viewer.data.SettingsCategory
import app.linkpoint.viewer.notifications.ChatDirectReply
import app.linkpoint.viewer.notifications.ChatDirectReplyReceiver
import app.linkpoint.viewer.notifications.DirectReplyRequest
import app.linkpoint.viewer.notifications.DirectReplyTarget
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class NotificationChannelRotationRobolectricTest {

    @Test
    fun rotateChannelPreservesOsCustomizationsAcrossRevisionsAndDeletesOldChannel() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val nm = app.getSystemService(NotificationManager::class.java)!!
        val poster = AndroidBackgroundNotificationPoster(context = app)

        // Create a fresh v10 channel with customized user OS settings
        val customPattern = longArrayOf(0L, 150L, 100L, 300L)
        val v10 = NotificationChannel(
            BackgroundNotificationChannel.PRIVATE_IM.versionedChannelId(10),
            "Private IMs",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            enableVibration(true)
            vibrationPattern = customPattern
            lightColor = Color.MAGENTA
            enableLights(true)
            lockscreenVisibility = Notification.VISIBILITY_SECRET
            setShowBadge(false)
            setBypassDnd(true)
            setAllowBubbles(false)
        }
        nm.createNotificationChannel(v10)
        assertArrayEquals(customPattern, nm.getNotificationChannel("private_im_v10")?.vibrationPattern)

        poster.rotateChannel(
            channel = BackgroundNotificationChannel.PRIVATE_IM,
            previousRevision = 10,
            newRevision = 11,
            toneUri = "content://media/internal/audio/media/999",
        )

        assertNull("Prior v10 channel should be deleted after rotation", nm.getNotificationChannel("private_im_v10"))
        val v11 = nm.getNotificationChannel("private_im_v11")
        assertNotNull("New v11 channel must exist", v11)
        assertEquals(NotificationManager.IMPORTANCE_LOW, v11!!.importance)
        assertArrayEquals(customPattern, v11.vibrationPattern)
        assertTrue("Enabled vibration flag must be preserved", v11.shouldVibrate())
        assertEquals(Color.MAGENTA, v11.lightColor)
        assertTrue(v11.shouldShowLights())
        assertEquals(Notification.VISIBILITY_SECRET, v11.lockscreenVisibility)
        assertFalse(v11.canShowBadge())
        assertTrue(v11.canBypassDnd())
        assertFalse(v11.canBubble())

        // Also verify disabled vibration is preserved when shouldVibrate() == false
        // and unplayable/null tone URIs fall back to the system default notification sound
        v11.enableVibration(false)
        nm.createNotificationChannel(v11)
        poster.rotateChannel(
            channel = BackgroundNotificationChannel.PRIVATE_IM,
            previousRevision = 11,
            newRevision = 12,
            toneUri = "content://nonexistent.provider/missing_tone",
        )
        assertNull(nm.getNotificationChannel("private_im_v11"))
        val v12 = nm.getNotificationChannel("private_im_v12")
        assertNotNull(v12)
        assertFalse("Disabled vibration flag must remain false after rotation", v12!!.shouldVibrate())
        assertEquals(
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
            v12.sound,
        )
    }

    @Test
    fun setNotificationToneNoOpsForUnchangedCustomOrSystemDefaultUri() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val nm = app.getSystemService(NotificationManager::class.java)!!
        host.backgroundNotifications.ensureChannelsRegistered()

        val initialRevision = host.notificationChannelRevisions.value[BackgroundNotificationChannel.PRIVATE_IM] ?: 1
        assertEquals(1, initialRevision)
        assertNotNull(nm.getNotificationChannel("private_im_v1"))

        val systemDefaultUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)?.toString()

        // Confirming system default or null/blank while already on default must not rotate
        host.setNotificationTone(BackgroundNotificationChannel.PRIVATE_IM, null)
        host.setNotificationTone(BackgroundNotificationChannel.PRIVATE_IM, "   ")
        host.setNotificationTone(BackgroundNotificationChannel.PRIVATE_IM, systemDefaultUri)

        assertEquals(1, host.notificationChannelRevisions.value[BackgroundNotificationChannel.PRIVATE_IM])
        assertEquals(1, host.prefs.notificationChannelRevision(BackgroundNotificationChannel.PRIVATE_IM.channelId))
        assertNotNull(nm.getNotificationChannel("private_im_v1"))
        assertNull(nm.getNotificationChannel("private_im_v2"))

        // Selecting a custom tone rotates v1 -> v2
        val customTone = "content://media/internal/audio/media/55"
        host.setNotificationTone(BackgroundNotificationChannel.PRIVATE_IM, customTone)
        assertEquals(2, host.notificationChannelRevisions.value[BackgroundNotificationChannel.PRIVATE_IM])
        assertEquals(customTone, host.notificationToneUris.value[BackgroundNotificationChannel.PRIVATE_IM])
        assertNull(nm.getNotificationChannel("private_im_v1"))
        assertNotNull(nm.getNotificationChannel("private_im_v2"))

        // Confirming the exact same custom tone must not rotate again
        host.setNotificationTone(BackgroundNotificationChannel.PRIVATE_IM, "  $customTone  ")
        assertEquals(2, host.notificationChannelRevisions.value[BackgroundNotificationChannel.PRIVATE_IM])
        assertNotNull(nm.getNotificationChannel("private_im_v2"))
        assertNull(nm.getNotificationChannel("private_im_v3"))

        // Switching back to system default rotates v2 -> v3 and stores null
        host.setNotificationTone(BackgroundNotificationChannel.PRIVATE_IM, systemDefaultUri)
        assertEquals(3, host.notificationChannelRevisions.value[BackgroundNotificationChannel.PRIVATE_IM])
        assertNull(host.notificationToneUris.value[BackgroundNotificationChannel.PRIVATE_IM])
        assertNull(nm.getNotificationChannel("private_im_v2"))
        assertNotNull(nm.getNotificationChannel("private_im_v3"))
    }

    @Test
    fun directReplySentAndDisconnectedPostToLiveActiveChannelAndNeverRecreateV1() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val nm = app.getSystemService(NotificationManager::class.java)!!
        val shadowNm = Shadows.shadowOf(nm)
        // Simulate channels having already been rotated away from v1
        nm.deleteNotificationChannel("private_im_v1")
        nm.deleteNotificationChannel("group_chat_v1")

        val poster = AndroidBackgroundNotificationPoster(
            context = app,
            channelConfigProvider = { channel ->
                when (channel) {
                    BackgroundNotificationChannel.PRIVATE_IM -> BackgroundNotificationChannelConfig(revision = 2)
                    BackgroundNotificationChannel.GROUP_CHAT -> BackgroundNotificationChannelConfig(revision = 2)
                    else -> BackgroundNotificationChannelConfig(revision = 1)
                }
            },
        )

        val peerId = UUID.randomUUID()
        val staleImRequest = DirectReplyRequest(
            target = DirectReplyTarget.PrivateIm(peerId = peerId, sessionId = peerId, peerName = "Alice"),
            replyText = "On my way!",
            notificationId = 2150,
            channelId = "private_im_v1",
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
        )
        poster.postDirectReplySent(staleImRequest, senderName = "You", timestampMs = 10_000L)

        val imNotif = shadowNm.getNotification(2150)
        assertNotNull(imNotif)
        assertEquals("private_im_v2", imNotif.channelId)
        assertNull("Stale private_im_v1 must never be recreated", nm.getNotificationChannel("private_im_v1"))
        assertNotNull(nm.getNotificationChannel("private_im_v2"))

        val groupId = UUID.randomUUID()
        val staleGroupRequest = DirectReplyRequest(
            target = DirectReplyTarget.GroupChat(groupId = groupId, groupName = "Builders"),
            replyText = "Hello group!",
            notificationId = 2151,
            channelId = "group_chat_v1",
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
        )
        poster.postDirectReplyDisconnected(staleGroupRequest)

        val groupNotif = shadowNm.getNotification(2151)
        assertNotNull(groupNotif)
        assertEquals("group_chat_v2", groupNotif.channelId)
        assertNull("Stale group_chat_v1 must never be recreated", nm.getNotificationChannel("group_chat_v1"))
        assertNotNull(nm.getNotificationChannel("group_chat_v2"))
    }

    @Test
    fun settingsBackupImportResetAndUndoSyncNotificationTonesAndRotateOnlyChangedChannels() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val nm = app.getSystemService(NotificationManager::class.java)!!
        host.backgroundNotifications.ensureChannelsRegistered()

        // Customize OS importance on PRIVATE_IM v1 and set a custom tone -> v2
        val v1 = nm.getNotificationChannel("private_im_v1")!!
        v1.importance = NotificationManager.IMPORTANCE_LOW
        v1.setBypassDnd(true)
        nm.createNotificationChannel(v1)

        val customTone = "content://media/internal/audio/media/88"
        host.setNotificationTone(BackgroundNotificationChannel.PRIVATE_IM, customTone)
        assertEquals(2, host.notificationChannelRevisions.value[BackgroundNotificationChannel.PRIVATE_IM])
        assertEquals(1, host.notificationChannelRevisions.value[BackgroundNotificationChannel.GROUP_CHAT])

        // Export SOCIAL_AO backup
        val exportedJson = host.exportSettingsBackupJson(setOf(SettingsCategory.SOCIAL_AO))
        assertTrue(exportedJson.contains("notify_tone_private_im"))
        assertFalse(exportedJson.contains("notify_channel_rev_"))

        // Reset SOCIAL_AO -> only PRIVATE_IM changed (custom -> null), GROUP_CHAT stays rev 1
        val rollback = host.resetSettingsCategories(setOf(SettingsCategory.SOCIAL_AO))
        assertNull(host.notificationToneUris.value[BackgroundNotificationChannel.PRIVATE_IM])
        assertEquals(3, host.notificationChannelRevisions.value[BackgroundNotificationChannel.PRIVATE_IM])
        assertEquals(1, host.notificationChannelRevisions.value[BackgroundNotificationChannel.GROUP_CHAT])
        val v3 = nm.getNotificationChannel("private_im_v3")
        assertNotNull(v3)
        assertEquals(NotificationManager.IMPORTANCE_LOW, v3!!.importance)
        assertTrue(v3.canBypassDnd())

        // Undo reset -> PRIVATE_IM restored (null -> customTone), rotates v3 -> v4; GROUP_CHAT still rev 1
        host.restoreSettingsRollback(rollback)
        assertEquals(customTone, host.notificationToneUris.value[BackgroundNotificationChannel.PRIVATE_IM])
        assertEquals(4, host.notificationChannelRevisions.value[BackgroundNotificationChannel.PRIVATE_IM])
        assertEquals(1, host.notificationChannelRevisions.value[BackgroundNotificationChannel.GROUP_CHAT])
        val v4 = nm.getNotificationChannel("private_im_v4")
        assertNotNull(v4)
        assertEquals(NotificationManager.IMPORTANCE_LOW, v4!!.importance)
        assertTrue(v4.canBypassDnd())

        // Re-importing the exact same backup performs zero additional rotations
        val decoded = (SettingsBackupCodec.decode(exportedJson) as SettingsBackupParseResult.Success).document
        val _ = host.importSettingsBackup(decoded, setOf(SettingsCategory.SOCIAL_AO))
        assertEquals(4, host.notificationChannelRevisions.value[BackgroundNotificationChannel.PRIVATE_IM])
        assertEquals(1, host.notificationChannelRevisions.value[BackgroundNotificationChannel.GROUP_CHAT])
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ChatDirectReplyReceiverFallbackRobolectricTest {

    @Test
    fun receiverWithoutLinkpointAppHostReadsPersistedRevisionsFromPrefsAndNeverCreatesV1() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val nm = app.getSystemService(NotificationManager::class.java)!!
        val shadowNm = Shadows.shadowOf(nm)

        // Seed Prefs as if PRIVATE_IM was rotated to v3 in an earlier process
        val prefs = Prefs(app)
        prefs.setNotificationChannelRevision(BackgroundNotificationChannel.PRIVATE_IM.channelId, 3)
        prefs.setNotificationToneUri(
            BackgroundNotificationChannel.PRIVATE_IM.channelId,
            "content://media/internal/audio/media/123",
        )

        val peerId = UUID.randomUUID()
        val intent = ChatDirectReply.createReplyIntent(
            context = app,
            target = DirectReplyTarget.PrivateIm(peerId = peerId, sessionId = peerId, peerName = "Bob"),
            notificationId = 2199,
            channelId = "private_im_v1",
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
        )
        val remoteInput = RemoteInput.Builder(ChatDirectReply.KEY_TEXT_REPLY).build()
        val results = Bundle().apply {
            putCharSequence(ChatDirectReply.KEY_TEXT_REPLY, "Still here!")
        }
        RemoteInput.addResultsToIntent(arrayOf(remoteInput), intent, results)

        // Application is plain android.app.Application (not LinkpointApp), so host is unavailable
        ChatDirectReplyReceiver().onReceive(app as Context, intent)

        val posted = shadowNm.getNotification(2199)
        assertNotNull("Disconnected fallback notification should be posted", posted)
        assertEquals("private_im_v3", posted.channelId)
        assertNull("Fallback poster must never register stale private_im_v1", nm.getNotificationChannel("private_im_v1"))
        assertNotNull("Fallback poster must register active private_im_v3", nm.getNotificationChannel("private_im_v3"))
    }
}
