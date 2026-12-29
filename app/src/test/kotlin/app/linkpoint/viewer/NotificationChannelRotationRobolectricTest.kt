package app.linkpoint.viewer

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Bundle
import android.provider.Settings
import androidx.core.app.RemoteInput
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.voice.IncomingVoiceCall
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.data.SettingsBackupCodec
import app.linkpoint.viewer.data.SettingsBackupParseResult
import app.linkpoint.viewer.data.SettingsCategory
import app.linkpoint.viewer.notifications.ChatDirectReply
import app.linkpoint.viewer.notifications.ChatDirectReplyReceiver
import app.linkpoint.viewer.notifications.DirectReplyRequest
import app.linkpoint.viewer.notifications.DirectReplyTarget
import app.linkpoint.viewer.update.UpdateNotifications
import app.linkpoint.viewer.voice.VoiceCallNotifications
import kotlinx.coroutines.runBlocking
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
        val poster = AndroidBackgroundNotificationPoster(
            context = app,
            channelConfigProvider = { BackgroundNotificationChannelConfig() },
        )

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
        runBlocking { host.awaitPendingToneRotations() }

        assertEquals(1, host.notificationChannelRevisions.value[BackgroundNotificationChannel.PRIVATE_IM])
        assertEquals(1, host.prefs.notificationChannelRevision(BackgroundNotificationChannel.PRIVATE_IM.channelId))
        assertNotNull(nm.getNotificationChannel("private_im_v1"))
        assertNull(nm.getNotificationChannel("private_im_v2"))

        // Selecting a custom tone rotates v1 -> v2
        val customTone = "content://media/internal/audio/media/55"
        host.setNotificationTone(BackgroundNotificationChannel.PRIVATE_IM, customTone)
        assertEquals(customTone, host.notificationToneUris.value[BackgroundNotificationChannel.PRIVATE_IM])
        runBlocking { host.awaitPendingToneRotations() }
        assertEquals(2, host.notificationChannelRevisions.value[BackgroundNotificationChannel.PRIVATE_IM])
        assertEquals(customTone, host.notificationToneUris.value[BackgroundNotificationChannel.PRIVATE_IM])
        assertNull(nm.getNotificationChannel("private_im_v1"))
        assertNotNull(nm.getNotificationChannel("private_im_v2"))

        // Confirming the exact same custom tone must not rotate again
        host.setNotificationTone(BackgroundNotificationChannel.PRIVATE_IM, "  $customTone  ")
        runBlocking { host.awaitPendingToneRotations() }
        assertEquals(2, host.notificationChannelRevisions.value[BackgroundNotificationChannel.PRIVATE_IM])
        assertNotNull(nm.getNotificationChannel("private_im_v2"))
        assertNull(nm.getNotificationChannel("private_im_v3"))

        // Switching back to system default rotates v2 -> v3 and stores null
        host.setNotificationTone(BackgroundNotificationChannel.PRIVATE_IM, systemDefaultUri)
        runBlocking { host.awaitPendingToneRotations() }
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
        runBlocking { host.awaitPendingToneRotations() }
        assertEquals(2, host.notificationChannelRevisions.value[BackgroundNotificationChannel.PRIVATE_IM])
        assertEquals(1, host.notificationChannelRevisions.value[BackgroundNotificationChannel.GROUP_CHAT])

        // Export SOCIAL_AO backup
        val exportedJson = host.exportSettingsBackupJson(setOf(SettingsCategory.SOCIAL_AO))
        assertTrue(exportedJson.contains("notify_tone_private_im"))
        assertFalse(exportedJson.contains("notify_channel_rev_"))

        // Reset SOCIAL_AO -> only PRIVATE_IM changed (custom -> null), GROUP_CHAT stays rev 1
        val rollback = host.resetSettingsCategories(setOf(SettingsCategory.SOCIAL_AO))
        assertNull(host.notificationToneUris.value[BackgroundNotificationChannel.PRIVATE_IM])
        runBlocking { host.awaitPendingToneRotations() }
        assertEquals(3, host.notificationChannelRevisions.value[BackgroundNotificationChannel.PRIVATE_IM])
        assertEquals(1, host.notificationChannelRevisions.value[BackgroundNotificationChannel.GROUP_CHAT])
        val v3 = nm.getNotificationChannel("private_im_v3")
        assertNotNull(v3)
        assertEquals(NotificationManager.IMPORTANCE_LOW, v3!!.importance)
        assertTrue(v3.canBypassDnd())

        // Undo reset -> PRIVATE_IM restored (null -> customTone), rotates v3 -> v4; GROUP_CHAT still rev 1
        host.restoreSettingsRollback(rollback)
        assertEquals(customTone, host.notificationToneUris.value[BackgroundNotificationChannel.PRIVATE_IM])
        runBlocking { host.awaitPendingToneRotations() }
        assertEquals(4, host.notificationChannelRevisions.value[BackgroundNotificationChannel.PRIVATE_IM])
        assertEquals(1, host.notificationChannelRevisions.value[BackgroundNotificationChannel.GROUP_CHAT])
        val v4 = nm.getNotificationChannel("private_im_v4")
        assertNotNull(v4)
        assertEquals(NotificationManager.IMPORTANCE_LOW, v4!!.importance)
        assertTrue(v4.canBypassDnd())

        // Re-importing the exact same backup performs zero additional rotations
        val decoded = (SettingsBackupCodec.decode(exportedJson) as SettingsBackupParseResult.Success).document
        val _ = host.importSettingsBackup(decoded, setOf(SettingsCategory.SOCIAL_AO))
        runBlocking { host.awaitPendingToneRotations() }
        assertEquals(4, host.notificationChannelRevisions.value[BackgroundNotificationChannel.PRIVATE_IM])
        assertEquals(1, host.notificationChannelRevisions.value[BackgroundNotificationChannel.GROUP_CHAT])
    }

    @Test
    fun setNotificationToneRotatesChannelWhenOsChannelSoundWasOverridden() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val nm = app.getSystemService(NotificationManager::class.java)!!
        host.backgroundNotifications.ensureChannelsRegistered()

        val defaultUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        assertEquals(1, host.notificationChannelRevisions.value[BackgroundNotificationChannel.PRIVATE_IM])
        val v1 = nm.getNotificationChannel("private_im_v1")
        assertNotNull(v1)
        assertEquals(defaultUri, v1!!.sound)

        // Simulate user overriding the OS channel sound to Silent in Android Settings while
        // app prefs still record system default (null).
        v1.setSound(null, null)
        nm.createNotificationChannel(v1)
        assertNull(nm.getNotificationChannel("private_im_v1")?.sound)

        // Re-selecting system default must detect the OS override and rotate v1 -> v2.
        host.setNotificationTone(BackgroundNotificationChannel.PRIVATE_IM, null)
        runBlocking { host.awaitPendingToneRotations() }
        assertEquals(2, host.notificationChannelRevisions.value[BackgroundNotificationChannel.PRIVATE_IM])
        assertNull(nm.getNotificationChannel("private_im_v1"))
        val v2 = nm.getNotificationChannel("private_im_v2")
        assertNotNull(v2)
        assertEquals(defaultUri, v2!!.sound)

        // Switch to Silent -> rotates v2 -> v3 with null OS channel sound.
        host.setNotificationTone(BackgroundNotificationChannel.PRIVATE_IM, Prefs.NOTIFICATION_TONE_SILENT)
        runBlocking { host.awaitPendingToneRotations() }
        assertEquals(3, host.notificationChannelRevisions.value[BackgroundNotificationChannel.PRIVATE_IM])
        val v3 = nm.getNotificationChannel("private_im_v3")
        assertNotNull(v3)
        assertNull(v3!!.sound)

        // Simulate user overriding the Silent OS channel back to an audible sound in Android Settings.
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        v3.setSound(defaultUri, attrs)
        nm.createNotificationChannel(v3)
        assertEquals(defaultUri, nm.getNotificationChannel("private_im_v3")?.sound)

        // Re-selecting Silent must detect the OS override and rotate v3 -> v4 with null sound.
        host.setNotificationTone(BackgroundNotificationChannel.PRIVATE_IM, Prefs.NOTIFICATION_TONE_SILENT)
        runBlocking { host.awaitPendingToneRotations() }
        assertEquals(4, host.notificationChannelRevisions.value[BackgroundNotificationChannel.PRIVATE_IM])
        assertNull(nm.getNotificationChannel("private_im_v3"))
        val v4 = nm.getNotificationChannel("private_im_v4")
        assertNotNull(v4)
        assertNull(v4!!.sound)
    }

    @Test
    fun keywordAlertsChannelEnablesBubblesPreservesRotationAndPostsInlineReplyAndBubblesForImAndGroup() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val nm = app.getSystemService(NotificationManager::class.java)!!
        val shadowNm = Shadows.shadowOf(nm)
        val poster = AndroidBackgroundNotificationPoster(
            context = app,
            channelConfigProvider = { BackgroundNotificationChannelConfig() },
        )

        poster.ensureChannelsRegistered()

        val keywordV1 = nm.getNotificationChannel("keyword_alerts_v1")
        assertNotNull("keyword_alerts_v1 must be registered", keywordV1)
        assertTrue("Fresh keyword_alerts_v1 channel must allow bubbles", keywordV1!!.canBubble())

        // Rotating KEYWORD_ALERTS preserves user's disabled bubble preference.
        keywordV1.setAllowBubbles(false)
        nm.createNotificationChannel(keywordV1)
        poster.rotateChannel(
            channel = BackgroundNotificationChannel.KEYWORD_ALERTS,
            previousRevision = 1,
            newRevision = 2,
            toneUri = null,
        )
        val keywordV2 = nm.getNotificationChannel("keyword_alerts_v2")
        assertNotNull(keywordV2)
        assertFalse("Rotating KEYWORD_ALERTS must preserve priorChannel.canBubble()", keywordV2!!.canBubble())

        // Post keyword-escalated private IM, group chat, and local chat notifications.
        val peerId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        poster.postConversation(
            UnreadConversationSnapshot(
                conversationKey = BackgroundNotificationManager.privateImKey(peerId),
                notificationId = 2201,
                baseChannel = BackgroundNotificationChannel.PRIVATE_IM,
                deliveryChannel = BackgroundNotificationChannel.KEYWORD_ALERTS,
                title = "Alice",
                deepLink = NotificationDeepLink(NotificationDestination.PRIVATE_IM, peerId, "Alice"),
                totalUnreadCount = 1,
                inboxLines = listOf("Urgent ping!"),
                latestLine = "Urgent ping!",
                latestTimestampMs = 1_000L,
                replyPeerId = peerId,
                replySessionId = peerId,
            ),
        )
        poster.postConversation(
            UnreadConversationSnapshot(
                conversationKey = BackgroundNotificationManager.groupChatKey(groupId),
                notificationId = 2202,
                baseChannel = BackgroundNotificationChannel.GROUP_CHAT,
                deliveryChannel = BackgroundNotificationChannel.KEYWORD_ALERTS,
                title = "Builders",
                deepLink = NotificationDeepLink(NotificationDestination.GROUP_CHAT, groupId, "Builders"),
                totalUnreadCount = 1,
                inboxLines = listOf("Alice: Auction now!"),
                latestLine = "Alice: Auction now!",
                latestTimestampMs = 2_000L,
            ),
        )
        poster.postConversation(
            UnreadConversationSnapshot(
                conversationKey = NotificationIdAllocator.KEY_LOCAL_CHAT,
                notificationId = NotificationIdAllocator.LOCAL_CHAT_NOTIFICATION_ID,
                baseChannel = BackgroundNotificationChannel.LOCAL_CHAT,
                deliveryChannel = BackgroundNotificationChannel.KEYWORD_ALERTS,
                title = "Local Chat",
                deepLink = NotificationDeepLink(NotificationDestination.LOCAL_CHAT, peerId, "Local Chat"),
                totalUnreadCount = 1,
                inboxLines = listOf("Alice: Auction in local!"),
                latestLine = "Alice: Auction in local!",
                latestTimestampMs = 3_000L,
            ),
        )

        val imNotif = shadowNm.getNotification(2201)
        assertNotNull(imNotif)
        assertEquals("conv_im_$peerId", imNotif.shortcutId)
        assertNotNull("Escalated private IM must attach BubbleMetadata", imNotif.bubbleMetadata)
        assertTrue(
            "Escalated private IM must attach inline RemoteInput reply action",
            imNotif.actions?.any { action -> action.remoteInputs?.any { it.resultKey == ChatDirectReply.KEY_TEXT_REPLY } == true } == true,
        )

        val groupNotif = shadowNm.getNotification(2202)
        assertNotNull(groupNotif)
        assertEquals("conv_group_$groupId", groupNotif.shortcutId)
        assertNotNull("Escalated group chat must attach BubbleMetadata", groupNotif.bubbleMetadata)
        assertTrue(
            "Escalated group chat must attach inline RemoteInput reply action",
            groupNotif.actions?.any { action -> action.remoteInputs?.any { it.resultKey == ChatDirectReply.KEY_TEXT_REPLY } == true } == true,
        )

        val localNotif = shadowNm.getNotification(NotificationIdAllocator.LOCAL_CHAT_NOTIFICATION_ID)
        assertNotNull(localNotif)
        assertNull("Local chat keyword alert must not attach a conversation shortcut", localNotif.shortcutId)
        assertNull("Local chat keyword alert must not attach BubbleMetadata", localNotif.bubbleMetadata)
        assertTrue(
            "Local chat keyword alert must not attach inline reply action",
            localNotif.actions.isNullOrEmpty(),
        )
    }

    @Test
    fun incomingVoiceCallRingtoneRotatesVersionedChannelsPreservesRingtoneUsageAndTargetsActiveRevision() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val nm = app.getSystemService(NotificationManager::class.java)!!

        // Initial default revision is 2 (voice_incoming_call_v2) with default ringtone URI.
        assertEquals(VoiceCallNotifications.DEFAULT_INCOMING_CALL_CHANNEL_REVISION, host.incomingVoiceCallChannelRevision.value)
        assertEquals(2, host.prefs.incomingVoiceCallChannelRevision)
        VoiceCallNotifications.ensureChannels(
            context = app,
            nm = nm,
            incomingRevision = host.incomingVoiceCallChannelRevision.value,
            incomingToneUri = host.incomingVoiceCallRingtoneUri.value,
        )
        val v2 = nm.getNotificationChannel("voice_incoming_call_v2")
        assertNotNull(v2)
        assertEquals(AudioAttributes.USAGE_NOTIFICATION_RINGTONE, v2!!.audioAttributes?.usage)
        assertEquals(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE), v2.sound)

        // Setting a custom ringtone rotates v2 -> v3 and deletes v2.
        val customRingtone = "content://media/internal/audio/media/321"
        host.setIncomingVoiceCallRingtone(customRingtone)
        assertEquals(customRingtone, host.incomingVoiceCallRingtoneUri.value)
        runBlocking { host.awaitPendingToneRotations() }
        assertEquals(3, host.incomingVoiceCallChannelRevision.value)
        assertEquals(customRingtone, host.incomingVoiceCallRingtoneUri.value)
        assertNull(nm.getNotificationChannel("voice_incoming_call_v2"))
        val v3 = nm.getNotificationChannel("voice_incoming_call_v3")
        assertNotNull(v3)
        assertEquals(AudioAttributes.USAGE_NOTIFICATION_RINGTONE, v3!!.audioAttributes?.usage)

        // Channel settings intent targets the active revision (v3).
        val settingsIntent = VoiceCallNotifications.buildIncomingChannelSettingsIntent(
            packageName = app.packageName,
            revision = host.incomingVoiceCallChannelRevision.value,
        )
        assertEquals(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, settingsIntent.action)
        assertEquals("voice_incoming_call_v3", settingsIntent.getStringExtra(Settings.EXTRA_CHANNEL_ID))

        // Setting Silent rotates v3 -> v4 with null sound.
        host.setIncomingVoiceCallRingtone(Prefs.NOTIFICATION_TONE_SILENT)
        runBlocking { host.awaitPendingToneRotations() }
        assertEquals(4, host.incomingVoiceCallChannelRevision.value)
        assertEquals(Prefs.NOTIFICATION_TONE_SILENT, host.incomingVoiceCallRingtoneUri.value)
        assertNull(nm.getNotificationChannel("voice_incoming_call_v3"))
        val v4 = nm.getNotificationChannel("voice_incoming_call_v4")
        assertNotNull(v4)
        assertNull(v4!!.sound)

        // Backup exports notify_tone_voice_incoming_call under SOCIAL_AO and excludes notify_channel_rev_*.
        val exportedJson = host.exportSettingsBackupJson(setOf(SettingsCategory.SOCIAL_AO))
        assertTrue(exportedJson.contains("notify_tone_voice_incoming_call"))
        assertFalse(exportedJson.contains("notify_channel_rev_"))

        // Reset restores default ringtone (null) and rotates v4 -> v5; undo restores Silent and rotates v5 -> v6.
        val rollback = host.resetSettingsCategories(setOf(SettingsCategory.SOCIAL_AO))
        assertNull(host.incomingVoiceCallRingtoneUri.value)
        runBlocking { host.awaitPendingToneRotations() }
        assertEquals(5, host.incomingVoiceCallChannelRevision.value)
        val v5 = nm.getNotificationChannel("voice_incoming_call_v5")
        assertNotNull(v5)
        assertEquals(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE), v5!!.sound)

        host.restoreSettingsRollback(rollback)
        assertEquals(Prefs.NOTIFICATION_TONE_SILENT, host.incomingVoiceCallRingtoneUri.value)
        runBlocking { host.awaitPendingToneRotations() }
        assertEquals(6, host.incomingVoiceCallChannelRevision.value)
        val v6 = nm.getNotificationChannel("voice_incoming_call_v6")
        assertNotNull(v6)
        assertNull(v6!!.sound)
    }

    @Test
    fun appUpdatesChannelRotatesVersionedChannelsPreservesOsCustomizationsAndSyncsBackup() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val nm = app.getSystemService(NotificationManager::class.java)!!

        // Seed legacy unversioned app_updates channel to confirm cleanup on ensureChannel.
        nm.createNotificationChannel(
            NotificationChannel(
                UpdateNotifications.CHANNEL_ID,
                "App Updates",
                NotificationManager.IMPORTANCE_HIGH,
            ),
        )
        assertNotNull(nm.getNotificationChannel("app_updates"))

        assertEquals(UpdateNotifications.DEFAULT_CHANNEL_REVISION, host.appUpdatesChannelRevision.value)
        UpdateNotifications.ensureChannel(
            context = app,
            revision = host.appUpdatesChannelRevision.value,
            toneUri = host.appUpdatesToneUri.value,
        )
        assertNull("Legacy app_updates channel should be retired", nm.getNotificationChannel("app_updates"))
        val v1 = nm.getNotificationChannel("app_updates_v1")
        assertNotNull(v1)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, v1!!.importance)
        assertEquals(AudioAttributes.USAGE_NOTIFICATION, v1.audioAttributes?.usage)
        assertEquals(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION), v1.sound)

        // Customize OS channel attributes before rotation.
        val customPattern = longArrayOf(0L, 140L, 90L, 280L)
        v1.importance = NotificationManager.IMPORTANCE_LOW
        v1.enableVibration(true)
        v1.vibrationPattern = customPattern
        v1.setBypassDnd(true)
        v1.setShowBadge(false)
        nm.createNotificationChannel(v1)

        val customTone = "content://media/internal/audio/media/412"
        host.setAppUpdatesTone(customTone)
        runBlocking { host.awaitPendingToneRotations() }
        assertEquals(2, host.appUpdatesChannelRevision.value)
        assertEquals(customTone, host.appUpdatesToneUri.value)
        assertNull(nm.getNotificationChannel("app_updates_v1"))
        val v2 = nm.getNotificationChannel("app_updates_v2")
        assertNotNull(v2)
        assertEquals(NotificationManager.IMPORTANCE_LOW, v2!!.importance)
        assertTrue(v2.shouldVibrate())
        assertArrayEquals(customPattern, v2.vibrationPattern)
        assertTrue(v2.canBypassDnd())
        assertFalse(v2.canShowBadge())
        assertEquals(AudioAttributes.USAGE_NOTIFICATION, v2.audioAttributes?.usage)

        val settingsIntent = UpdateNotifications.buildChannelSettingsIntent(
            packageName = app.packageName,
            revision = host.appUpdatesChannelRevision.value,
        )
        assertEquals(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, settingsIntent.action)
        assertEquals("app_updates_v2", settingsIntent.getStringExtra(Settings.EXTRA_CHANNEL_ID))

        // Silent tone rotates v2 -> v3 with null sound.
        host.setAppUpdatesTone(Prefs.NOTIFICATION_TONE_SILENT)
        runBlocking { host.awaitPendingToneRotations() }
        assertEquals(3, host.appUpdatesChannelRevision.value)
        assertEquals(Prefs.NOTIFICATION_TONE_SILENT, host.appUpdatesToneUri.value)
        assertNull(nm.getNotificationChannel("app_updates_v2"))
        val v3 = nm.getNotificationChannel("app_updates_v3")
        assertNotNull(v3)
        assertNull(v3!!.sound)

        // Toggle + tone export under SOCIAL_AO; reset and undo rotate cleanly.
        host.setNotifyAppUpdates(false)
        val exportedJson = host.exportSettingsBackupJson(setOf(SettingsCategory.SOCIAL_AO))
        assertTrue(exportedJson.contains("notify_app_updates"))
        assertTrue(exportedJson.contains("notify_tone_app_updates"))
        assertFalse(exportedJson.contains("notify_channel_rev_"))

        val rollback = host.resetSettingsCategories(setOf(SettingsCategory.SOCIAL_AO))
        assertTrue(host.notifyAppUpdates.value)
        assertNull(host.appUpdatesToneUri.value)
        runBlocking { host.awaitPendingToneRotations() }
        assertEquals(4, host.appUpdatesChannelRevision.value)
        assertEquals(
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
            nm.getNotificationChannel("app_updates_v4")?.sound,
        )

        host.restoreSettingsRollback(rollback)
        assertFalse(host.notifyAppUpdates.value)
        assertEquals(Prefs.NOTIFICATION_TONE_SILENT, host.appUpdatesToneUri.value)
        runBlocking { host.awaitPendingToneRotations() }
        assertEquals(5, host.appUpdatesChannelRevision.value)
        assertNull(nm.getNotificationChannel("app_updates_v5")?.sound)
    }

    @Test
    fun missedVoiceCallChannelRotatesVersionedChannelsPreservesOsCustomizationsAndPostsToActiveRevision() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val nm = app.getSystemService(NotificationManager::class.java)!!
        val shadowNm = Shadows.shadowOf(nm)
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

        // Seed legacy unversioned voice_missed_call channel to confirm cleanup.
        nm.createNotificationChannel(
            NotificationChannel(
                VoiceCallNotifications.CHANNEL_MISSED_CALL,
                "Missed Voice Calls",
                NotificationManager.IMPORTANCE_DEFAULT,
            ),
        )
        assertNotNull(nm.getNotificationChannel("voice_missed_call"))

        assertEquals(VoiceCallNotifications.DEFAULT_MISSED_CALL_CHANNEL_REVISION, host.missedVoiceCallChannelRevision.value)
        VoiceCallNotifications.ensureChannels(
            context = app,
            nm = nm,
            missedRevision = host.missedVoiceCallChannelRevision.value,
            missedToneUri = host.missedVoiceCallToneUri.value,
        )
        assertNull("Legacy voice_missed_call channel should be retired", nm.getNotificationChannel("voice_missed_call"))
        val v1 = nm.getNotificationChannel("voice_missed_call_v1")
        assertNotNull(v1)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, v1!!.importance)
        assertEquals(AudioAttributes.USAGE_NOTIFICATION, v1.audioAttributes?.usage)
        assertEquals(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION), v1.sound)

        // Customize OS attributes before rotation.
        v1.importance = NotificationManager.IMPORTANCE_LOW
        v1.enableLights(true)
        v1.lightColor = Color.CYAN
        v1.setBypassDnd(true)
        nm.createNotificationChannel(v1)

        val customTone = "content://media/internal/audio/media/519"
        host.setMissedVoiceCallTone(customTone)
        runBlocking { host.awaitPendingToneRotations() }
        assertEquals(2, host.missedVoiceCallChannelRevision.value)
        assertEquals(customTone, host.missedVoiceCallToneUri.value)
        assertNull(nm.getNotificationChannel("voice_missed_call_v1"))
        val v2 = nm.getNotificationChannel("voice_missed_call_v2")
        assertNotNull(v2)
        assertEquals(NotificationManager.IMPORTANCE_LOW, v2!!.importance)
        assertTrue(v2.shouldShowLights())
        assertEquals(Color.CYAN, v2.lightColor)
        assertTrue(v2.canBypassDnd())
        assertEquals(AudioAttributes.USAGE_NOTIFICATION, v2.audioAttributes?.usage)

        val settingsIntent = VoiceCallNotifications.buildMissedChannelSettingsIntent(
            packageName = app.packageName,
            revision = host.missedVoiceCallChannelRevision.value,
        )
        assertEquals(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, settingsIntent.action)
        assertEquals("voice_missed_call_v2", settingsIntent.getStringExtra(Settings.EXTRA_CHANNEL_ID))

        // showMissedCall(app, call) with default args posts to the active rotated channel revision.
        val call = IncomingVoiceCall(
            callId = "missed-1",
            sessionId = UUID.randomUUID(),
            callerId = UUID.randomUUID(),
            callerName = "Bob",
        )
        assertTrue(VoiceCallNotifications.showMissedCall(app, call))
        val posted = shadowNm.getNotification(VoiceCallNotifications.missedCallNotificationId(call.sessionId.toString()))
        assertNotNull(posted)
        assertEquals("voice_missed_call_v2", posted.channelId)

        // Silent tone + backup/reset/undo sync.
        host.setMissedVoiceCallTone(Prefs.NOTIFICATION_TONE_SILENT)
        runBlocking { host.awaitPendingToneRotations() }
        assertEquals(3, host.missedVoiceCallChannelRevision.value)
        assertNull(nm.getNotificationChannel("voice_missed_call_v3")?.sound)

        host.setNotifyMissedVoiceCalls(false)
        val exportedJson = host.exportSettingsBackupJson(setOf(SettingsCategory.SOCIAL_AO))
        assertTrue(exportedJson.contains("notify_missed_voice_calls"))
        assertTrue(exportedJson.contains("notify_tone_voice_missed_call"))
        assertFalse(exportedJson.contains("notify_channel_rev_"))

        val rollback = host.resetSettingsCategories(setOf(SettingsCategory.SOCIAL_AO))
        assertTrue(host.notifyMissedVoiceCalls.value)
        assertNull(host.missedVoiceCallToneUri.value)
        runBlocking { host.awaitPendingToneRotations() }
        assertEquals(4, host.missedVoiceCallChannelRevision.value)
        assertEquals(
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
            nm.getNotificationChannel("voice_missed_call_v4")?.sound,
        )

        host.restoreSettingsRollback(rollback)
        assertFalse(host.notifyMissedVoiceCalls.value)
        assertEquals(Prefs.NOTIFICATION_TONE_SILENT, host.missedVoiceCallToneUri.value)
        runBlocking { host.awaitPendingToneRotations() }
        assertEquals(5, host.missedVoiceCallChannelRevision.value)
        assertNull(nm.getNotificationChannel("voice_missed_call_v5")?.sound)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RadarImportanceMigrationRobolectricTest {

    @Test
    fun legacyRadarAlertsLowImportanceMigratesOncePreservesSettingsAndRespectsLaterOverrides() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val nm = app.getSystemService(NotificationManager::class.java)!!
        val prefs = Prefs(app)

        // Simulate a legacy install upgrading to the new app version:
        // radar_alerts_v1 exists at IMPORTANCE_LOW with custom vibration and DND, and migration flag is unset.
        val customPattern = longArrayOf(0L, 120L, 80L, 240L)
        val legacyRadarV1 = NotificationChannel(
            BackgroundNotificationChannel.RADAR_ALERTS.versionedChannelId(1),
            "Radar Presence",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            enableVibration(true)
            vibrationPattern = customPattern
            setBypassDnd(true)
            setShowBadge(false)
        }
        nm.createNotificationChannel(legacyRadarV1)
        assertTrue(nm.getNotificationChannel("radar_alerts_v1")!!.shouldVibrate())
        assertFalse(prefs.notifyRadarImportanceMigrated)

        // First startup / channel registration migrates radar_alerts_v1 -> radar_alerts_v2 at IMPORTANCE_DEFAULT.
        val host = ViewerHost(app, prefs)
        host.backgroundNotifications.ensureChannelsRegistered()

        assertTrue(host.prefs.notifyRadarImportanceMigrated)
        assertEquals(2, host.notificationChannelRevisions.value[BackgroundNotificationChannel.RADAR_ALERTS])
        assertEquals(2, host.prefs.notificationChannelRevision(BackgroundNotificationChannel.RADAR_ALERTS.channelId))
        assertNull("Legacy radar_alerts_v1 must be deleted after migration", nm.getNotificationChannel("radar_alerts_v1"))

        val migratedV2 = nm.getNotificationChannel("radar_alerts_v2")
        assertNotNull("Migrated radar_alerts_v2 channel must exist", migratedV2)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, migratedV2!!.importance)
        assertTrue("Vibration setting must be preserved across migration", migratedV2.shouldVibrate())
        assertArrayEquals(customPattern, migratedV2.vibrationPattern)
        assertTrue("Bypass DND setting must be preserved across migration", migratedV2.canBypassDnd())
        assertFalse("Badge setting must remain false", migratedV2.canShowBadge())

        // Re-running channel registration must be idempotent and not rotate again.
        host.backgroundNotifications.ensureChannelsRegistered()
        assertEquals(2, host.notificationChannelRevisions.value[BackgroundNotificationChannel.RADAR_ALERTS])
        assertNull(nm.getNotificationChannel("radar_alerts_v3"))

        // User explicitly lowers radar_alerts_v2 importance to IMPORTANCE_LOW in Android OS Settings.
        migratedV2.importance = NotificationManager.IMPORTANCE_LOW
        nm.createNotificationChannel(migratedV2)
        assertEquals(NotificationManager.IMPORTANCE_LOW, nm.getNotificationChannel("radar_alerts_v2")?.importance)

        // Later tone rotation must respect the user's OS importance override (IMPORTANCE_LOW).
        host.setNotificationTone(
            BackgroundNotificationChannel.RADAR_ALERTS,
            "content://media/internal/audio/media/42",
        )
        runBlocking { host.awaitPendingToneRotations() }
        assertEquals(3, host.notificationChannelRevisions.value[BackgroundNotificationChannel.RADAR_ALERTS])
        assertNull(nm.getNotificationChannel("radar_alerts_v2"))
        val rotatedV3 = nm.getNotificationChannel("radar_alerts_v3")
        assertNotNull(rotatedV3)
        assertEquals(NotificationManager.IMPORTANCE_LOW, rotatedV3!!.importance)
        assertTrue(rotatedV3.shouldVibrate())
        assertTrue(rotatedV3.canBypassDnd())
    }

    @Test
    fun legacyRadarAlertsMigrationPreservesSilentToneWhenConfigured() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val nm = app.getSystemService(NotificationManager::class.java)!!
        val prefs = Prefs(app)
        prefs.setNotificationToneUri(BackgroundNotificationChannel.RADAR_ALERTS.channelId, Prefs.NOTIFICATION_TONE_SILENT)

        val legacyRadarV1 = NotificationChannel(
            BackgroundNotificationChannel.RADAR_ALERTS.versionedChannelId(1),
            "Radar Presence",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            setSound(null, null)
            setShowBadge(false)
        }
        nm.createNotificationChannel(legacyRadarV1)

        val host = ViewerHost(app, prefs)
        host.backgroundNotifications.ensureChannelsRegistered()

        assertTrue(prefs.notifyRadarImportanceMigrated)
        assertEquals(2, host.notificationChannelRevisions.value[BackgroundNotificationChannel.RADAR_ALERTS])
        assertNull(nm.getNotificationChannel("radar_alerts_v1"))
        val migratedV2 = nm.getNotificationChannel("radar_alerts_v2")
        assertNotNull(migratedV2)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, migratedV2!!.importance)
        assertNull("Explicitly silent RADAR_ALERTS tone must keep null sound after migration", migratedV2.sound)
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
