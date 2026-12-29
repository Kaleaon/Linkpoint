package app.linkpoint.viewer.notifications

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.AndroidBackgroundNotificationPoster
import app.linkpoint.viewer.BackgroundNotificationChannel
import app.linkpoint.viewer.BackgroundNotificationChannelConfig
import app.linkpoint.viewer.BackgroundNotificationManager
import app.linkpoint.viewer.NotificationDeepLink
import app.linkpoint.viewer.NotificationDestination
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.UnreadConversationSnapshot
import app.linkpoint.viewer.UnreadLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class ChatDirectReplyQueuedNotificationRobolectricTest {

    private lateinit var context: Context
    private lateinit var notificationManager: NotificationManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as android.app.Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notificationManager = context.getSystemService(NotificationManager::class.java)
    }

    @Test
    fun postDirectReplyQueuedPreservesThreadHistoryAndAttachesShortcutAndBubbleMetadata() {
        val peerId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val notificationId = 6100
        val poster = AndroidBackgroundNotificationPoster(
            context = context,
            channelConfigProvider = { BackgroundNotificationChannelConfig() },
            isChatBubblesEnabled = { true },
            sdkIntProvider = { Build.VERSION_CODES.VANILLA_ICE_CREAM },
        )

        val request = DirectReplyRequest(
            target = DirectReplyTarget.PrivateIm(peerId = peerId, sessionId = sessionId, peerName = "Alice"),
            replyText = "On 5G in a moment!",
            notificationId = notificationId,
            channelId = BackgroundNotificationChannel.PRIVATE_IM.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
        )
        val snapshot = UnreadConversationSnapshot(
            conversationKey = BackgroundNotificationManager.privateImKey(peerId),
            notificationId = notificationId,
            baseChannel = BackgroundNotificationChannel.PRIVATE_IM,
            title = "Alice",
            deepLink = NotificationDeepLink(
                destination = NotificationDestination.PRIVATE_IM,
                targetId = peerId,
                displayName = "Alice",
            ),
            totalUnreadCount = 0,
            inboxLines = listOf("Hey, still around?", "You: On 5G in a moment!"),
            latestLine = "You: On 5G in a moment!",
            latestTimestampMs = 2_000L,
            messages = listOf(
                UnreadLine(text = "Hey, still around?", timestampMs = 1_000L, senderName = "Alice", outgoing = false),
                UnreadLine(
                    text = "On 5G in a moment!",
                    timestampMs = 2_000L,
                    senderName = "You",
                    outgoing = true,
                    queued = true,
                    queuedClientId = "client-1",
                ),
            ),
            replyPeerId = peerId,
            replySessionId = sessionId,
        )

        poster.postDirectReplyQueued(
            request = request,
            senderName = "You",
            timestampMs = 2_000L,
            snapshot = snapshot,
        )

        val posted = shadowOf(notificationManager).getNotification(notificationId)
        assertNotNull("Expected queued notification to be posted", posted)
        assertEquals("conv_im_$peerId", posted.shortcutId)
        assertNotNull("Expected BubbleMetadata to be attached when chat bubbles are enabled", posted.bubbleMetadata)

        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(posted)
        assertNotNull("Expected MessagingStyle on queued reply notification", style)
        assertEquals(2, style!!.messages.size)
        assertEquals("Hey, still around?", style.messages[0].text.toString())
        val queuedStatus = context.getString(R.string.notif_direct_reply_queued_status)
        val expectedQueuedText = context.getString(
            R.string.notif_direct_reply_queued_message,
            "On 5G in a moment!",
            queuedStatus,
        )
        assertEquals(expectedQueuedText, style.messages[1].text.toString())

        // After flush marks the reply sent, postConversation preserves thread history and clears queued status.
        val sentSnapshot = snapshot.copy(
            messages = listOf(
                snapshot.messages[0],
                snapshot.messages[1].copy(queued = false, queuedClientId = null, timestampMs = 3_000L),
            ),
            latestTimestampMs = 3_000L,
        )
        poster.postConversation(sentSnapshot, onlyAlertOnce = true)

        val refreshed = shadowOf(notificationManager).getNotification(notificationId)
        assertNotNull(refreshed)
        assertEquals("conv_im_$peerId", refreshed.shortcutId)
        assertNotNull(refreshed.bubbleMetadata)
        val refreshedStyle = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(refreshed)
        assertNotNull(refreshedStyle)
        assertEquals(2, refreshedStyle!!.messages.size)
        assertEquals("Hey, still around?", refreshedStyle.messages[0].text.toString())
        assertEquals("On 5G in a moment!", refreshedStyle.messages[1].text.toString())
    }

    @Test
    fun postDirectReplyQueuedWithoutSnapshotStillAttachesShortcutAndBubbleMetadata() {
        val groupId = UUID.randomUUID()
        val notificationId = 6101
        val poster = AndroidBackgroundNotificationPoster(
            context = context,
            channelConfigProvider = { BackgroundNotificationChannelConfig() },
            isChatBubblesEnabled = { true },
            sdkIntProvider = { Build.VERSION_CODES.VANILLA_ICE_CREAM },
        )
        val request = DirectReplyRequest(
            target = DirectReplyTarget.GroupChat(groupId = groupId, groupName = "Builders"),
            replyText = "Reconnecting now",
            notificationId = notificationId,
            channelId = BackgroundNotificationChannel.GROUP_CHAT.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
        )

        poster.postDirectReplyQueued(
            request = request,
            senderName = "You",
            timestampMs = 4_000L,
            snapshot = null,
        )

        val posted = shadowOf(notificationManager).getNotification(notificationId)
        assertNotNull(posted)
        assertEquals("conv_group_$groupId", posted.shortcutId)
        assertNotNull(posted.bubbleMetadata)
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(posted)
        assertNotNull(style)
        assertTrue(style!!.isGroupConversation)
        assertEquals(1, style.messages.size)

        // When bubbles are disabled, bubbleMetadata and shortcutId are omitted.
        val noBubblePoster = AndroidBackgroundNotificationPoster(
            context = context,
            channelConfigProvider = { BackgroundNotificationChannelConfig() },
            isChatBubblesEnabled = { false },
            sdkIntProvider = { Build.VERSION_CODES.VANILLA_ICE_CREAM },
        )
        noBubblePoster.postDirectReplyQueued(
            request = request.copy(notificationId = 6102),
            senderName = "You",
            timestampMs = 4_000L,
            snapshot = null,
        )
        val noBubblePosted = shadowOf(notificationManager).getNotification(6102)
        assertNotNull(noBubblePosted)
        assertNull(noBubblePosted.bubbleMetadata)
        assertNull(noBubblePosted.shortcutId)
    }
}
