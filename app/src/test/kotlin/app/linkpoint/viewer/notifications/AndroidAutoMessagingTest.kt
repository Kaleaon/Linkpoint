package app.linkpoint.viewer.notifications

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ChatSessionScope
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.viewer.AndroidBackgroundNotificationPoster
import app.linkpoint.viewer.BackgroundNotificationChannel
import app.linkpoint.viewer.BackgroundNotificationChannelConfig
import app.linkpoint.viewer.BackgroundNotificationManager
import app.linkpoint.viewer.BackgroundNotificationPoster
import app.linkpoint.viewer.BackgroundNotificationStrings
import app.linkpoint.viewer.NotificationDeepLink
import app.linkpoint.viewer.NotificationDestination
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.UnreadConversationSnapshot
import app.linkpoint.viewer.UnreadLine
import app.linkpoint.viewer.UnreadSummarySnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
class AndroidAutoMessagingTest {

    private lateinit var context: Context
    private lateinit var notificationManager: NotificationManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as android.app.Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notificationManager = context.getSystemService(NotificationManager::class.java)
    }

    private fun compatActionsOf(notification: android.app.Notification): List<NotificationCompat.Action> {
        val count = NotificationCompat.getActionCount(notification)
        return (0 until count).mapNotNull { NotificationCompat.getAction(notification, it) }
    }

    @Test
    fun markAsReadIntentAndActionAreExplicitImmutableAndNonUi() {
        val peerId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val accountId = UUID.randomUUID()
        val target = DirectReplyTarget.PrivateIm(peerId = peerId, sessionId = sessionId, peerName = "Alice")

        val intent = ChatDirectReply.createMarkAsReadIntent(
            context = context,
            target = target,
            notificationId = 2501,
            channelId = BackgroundNotificationChannel.PRIVATE_IM.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
            gridKey = "agni",
            accountId = accountId,
        )
        assertEquals(ChatDirectReply.ACTION_MARK_AS_READ, intent.action)
        assertEquals(ChatDirectReplyReceiver::class.java.name, intent.component?.className)

        val parsed = ChatDirectReply.parseMarkAsReadIntent(intent)
        assertNotNull(parsed)
        assertEquals(target, parsed!!.target)
        assertEquals(2501, parsed.notificationId)
        assertEquals(ChatSessionScope.ofOrNull("agni", accountId), parsed.sessionScope)

        assertEquals(
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ChatDirectReply.markAsReadPendingIntentFlags(),
        )
        assertNotEquals(
            ChatDirectReply.requestCodeFor(target, 2501),
            ChatDirectReply.markAsReadRequestCodeFor(target, 2501),
        )

        val action = ChatDirectReply.buildMarkAsReadAction(
            context = context,
            target = target,
            notificationId = 2501,
            channelId = BackgroundNotificationChannel.PRIVATE_IM.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
            gridKey = "agni",
            accountId = accountId,
        )
        assertNotNull(action)
        assertEquals(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ, action!!.semanticAction)
        assertFalse(action.showsUserInterface)
        assertNull(action.remoteInputs)
    }

    @Test
    fun dispatcherMarkAsReadVerifiesScopeAndClearsImAndGroupConversations() {
        val peerId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        val accountId = UUID.randomUUID()
        val activeScope = DirectReplySessionScope.ofOrNull("agni", accountId)!!

        val markedIm = mutableListOf<Pair<UUID, UUID?>>()
        val markedGroup = mutableListOf<UUID>()
        val cleared = mutableListOf<MarkAsReadRequest>()

        val dispatcher = ChatDirectReplyDispatcher(
            isConnected = { true },
            resolvePeerIdForSession = { null },
            sendPrivateIm = { _, _, _ -> },
            sendGroupChat = { _, _ -> },
            onReplySent = {},
            onReplyDisconnected = {},
            markImRead = { p, s -> markedIm += (p to s) },
            markGroupRead = { g -> markedGroup += g },
            activeSessionScope = { activeScope },
            onMarkedRead = { cleared += it },
        )

        val staleRequest = MarkAsReadRequest(
            target = DirectReplyTarget.PrivateIm(peerId = peerId, sessionId = sessionId, peerName = "Alice"),
            notificationId = 2600,
            channelId = BackgroundNotificationChannel.PRIVATE_IM.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
            gridKey = "aditi",
            accountId = accountId,
        )
        val staleOutcome = dispatcher.dispatchMarkAsRead(staleRequest)
        assertTrue(staleOutcome is MarkAsReadOutcome.StaleSession)
        assertTrue(markedIm.isEmpty())
        assertTrue(cleared.isEmpty())

        val imRequest = staleRequest.copy(gridKey = "agni")
        val imOutcome = dispatcher.dispatchMarkAsRead(imRequest)
        assertTrue(imOutcome is MarkAsReadOutcome.MarkedRead)
        assertEquals(listOf(peerId to sessionId), markedIm)
        assertEquals(listOf(imRequest), cleared)

        val groupRequest = MarkAsReadRequest(
            target = DirectReplyTarget.GroupChat(groupId = groupId, groupName = "Builders"),
            notificationId = 2601,
            channelId = BackgroundNotificationChannel.GROUP_CHAT.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
            gridKey = "agni",
            accountId = accountId,
        )
        val groupOutcome = dispatcher.dispatchMarkAsRead(groupRequest)
        assertTrue(groupOutcome is MarkAsReadOutcome.MarkedRead)
        assertEquals(listOf(groupId), markedGroup)
        assertEquals(2, cleared.size)
    }

    @Test
    fun dispatcherBlocksRepliesUnderPrivacyShieldOrRlvaSendImRestriction() {
        val peerId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val accountId = UUID.randomUUID()
        val scope = DirectReplySessionScope.ofOrNull("agni", accountId)!!
        val sent = mutableListOf<String>()
        val blocked = mutableListOf<DirectReplyRequest>()
        var shieldActive = true
        var allowSendIm = true

        val dispatcher = ChatDirectReplyDispatcher(
            isConnected = { true },
            resolvePeerIdForSession = { null },
            sendPrivateIm = { _, text, _ -> sent += text },
            sendGroupChat = { _, text -> sent += text },
            onReplySent = {},
            onReplyDisconnected = {},
            activeSessionScope = { scope },
            isPrivacyShieldActive = { shieldActive },
            canSendIm = { allowSendIm },
            onReplyBlocked = { blocked += it },
        )

        val request = DirectReplyRequest(
            target = DirectReplyTarget.PrivateIm(peerId = peerId, sessionId = sessionId, peerName = "Alice"),
            replyText = "On my way",
            notificationId = 2610,
            channelId = BackgroundNotificationChannel.PRIVATE_IM.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
            gridKey = "agni",
            accountId = accountId,
        )

        val shieldOutcome = dispatcher.dispatch(request)
        assertTrue(shieldOutcome is DirectReplyOutcome.Blocked)
        assertTrue(sent.isEmpty())
        assertEquals(1, blocked.size)

        shieldActive = false
        allowSendIm = false
        val rlvaOutcome = dispatcher.dispatch(request)
        assertTrue(rlvaOutcome is DirectReplyOutcome.Blocked)
        assertTrue(sent.isEmpty())
        assertEquals(2, blocked.size)

        allowSendIm = true
        val okOutcome = dispatcher.dispatch(request)
        assertTrue(okOutcome is DirectReplyOutcome.Sent)
        assertEquals(listOf("On my way"), sent)
    }

    @Test
    fun postedConversationNotificationIncludesReplyAndMarkAsReadAndSuppressesReplyWhenBlocked() {
        val peerId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        val accountId = UUID.randomUUID()
        val scope = ChatSessionScope.ofOrNull("agni", accountId)

        var shieldActive = false
        var allowSendIm = true

        val poster = AndroidBackgroundNotificationPoster(
            context = context,
            channelConfigProvider = { BackgroundNotificationChannelConfig() },
            isChatBubblesEnabled = { false },
            sdkIntProvider = { Build.VERSION_CODES.VANILLA_ICE_CREAM },
            sessionScopeProvider = { scope },
            isPrivacyShieldActive = { shieldActive },
            canSendIm = { allowSendIm },
        )

        val imSnapshot = UnreadConversationSnapshot(
            conversationKey = BackgroundNotificationManager.privateImKey(peerId),
            notificationId = 7100,
            baseChannel = BackgroundNotificationChannel.PRIVATE_IM,
            title = "Alice",
            deepLink = NotificationDeepLink(
                destination = NotificationDestination.PRIVATE_IM,
                targetId = peerId,
                displayName = "Alice",
            ),
            totalUnreadCount = 1,
            inboxLines = listOf("Meet at the dock?"),
            latestLine = "Meet at the dock?",
            latestTimestampMs = 10_000L,
            messages = listOf(UnreadLine(text = "Meet at the dock?", timestampMs = 10_000L, senderName = "Alice")),
            replyPeerId = peerId,
            replySessionId = sessionId,
        )

        // Normal mode: both SEMANTIC_ACTION_REPLY and SEMANTIC_ACTION_MARK_AS_READ are attached.
        poster.postConversation(imSnapshot)
        val normalPosted = shadowOf(notificationManager).getNotification(7100)
        assertNotNull(normalPosted)
        val normalActions = compatActionsOf(normalPosted)
        val replyAction = normalActions.firstOrNull { it.semanticAction == NotificationCompat.Action.SEMANTIC_ACTION_REPLY }
        val markReadAction = normalActions.firstOrNull { it.semanticAction == NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ }
        assertNotNull("Expected SEMANTIC_ACTION_REPLY on IM notification", replyAction)
        assertNotNull("Expected SEMANTIC_ACTION_MARK_AS_READ on IM notification", markReadAction)
        assertFalse(replyAction!!.showsUserInterface)
        assertFalse(markReadAction!!.showsUserInterface)

        // Group chat also attaches both actions when allowed.
        val groupSnapshot = UnreadConversationSnapshot(
            conversationKey = BackgroundNotificationManager.groupChatKey(groupId),
            notificationId = 7101,
            baseChannel = BackgroundNotificationChannel.GROUP_CHAT,
            title = "Builders",
            deepLink = NotificationDeepLink(
                destination = NotificationDestination.GROUP_CHAT,
                targetId = groupId,
                displayName = "Builders",
            ),
            totalUnreadCount = 1,
            inboxLines = listOf("Bob: Ready?"),
            latestLine = "Bob: Ready?",
            latestTimestampMs = 11_000L,
            messages = listOf(UnreadLine(text = "Ready?", timestampMs = 11_000L, senderName = "Bob")),
        )
        poster.postConversation(groupSnapshot)
        val groupPosted = shadowOf(notificationManager).getNotification(7101)
        assertNotNull(groupPosted)
        val groupActions = compatActionsOf(groupPosted)
        assertTrue(groupActions.any { it.semanticAction == NotificationCompat.Action.SEMANTIC_ACTION_REPLY })
        assertTrue(groupActions.any { it.semanticAction == NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ })

        // RLVa @sendim=n suppresses REPLY but retains MARK_AS_READ.
        allowSendIm = false
        poster.postConversation(imSnapshot.copy(notificationId = 7102))
        val rlvaPosted = shadowOf(notificationManager).getNotification(7102)
        assertNotNull(rlvaPosted)
        val rlvaActions = compatActionsOf(rlvaPosted)
        assertFalse(rlvaActions.any { it.semanticAction == NotificationCompat.Action.SEMANTIC_ACTION_REPLY })
        assertTrue(rlvaActions.any { it.semanticAction == NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ })

        // Privacy Shield redacts title/body/sender and suppresses REPLY while keeping MARK_AS_READ.
        allowSendIm = true
        shieldActive = true
        poster.postConversation(imSnapshot.copy(notificationId = 7103))
        val shieldPosted = shadowOf(notificationManager).getNotification(7103)
        assertNotNull(shieldPosted)
        val shieldActions = compatActionsOf(shieldPosted)
        assertFalse(shieldActions.any { it.semanticAction == NotificationCompat.Action.SEMANTIC_ACTION_REPLY })
        assertTrue(shieldActions.any { it.semanticAction == NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ })
        val shieldStyle = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(shieldPosted)
        assertNotNull(shieldStyle)
        val redactedSender = context.getString(R.string.privacy_shield_redacted_chat_sender)
        val redactedBody = context.getString(R.string.privacy_shield_redacted_chat_body)
        assertEquals(redactedSender, shieldStyle!!.conversationTitle?.toString())
        assertEquals(redactedBody, shieldStyle.messages.single().text.toString())
        assertFalse(shieldStyle.messages.single().text.toString().contains("dock"))
    }

    @Test
    fun managerRedactsUnderPrivacyShieldAnonymizesUnderRlvaAndClearsOnMarkAsRead() {
        val posted = mutableListOf<UnreadConversationSnapshot>()
        val cancelled = mutableListOf<Int>()
        val fakePoster = object : BackgroundNotificationPoster {
            override fun ensureChannelsRegistered() = Unit
            override fun postConversation(snapshot: UnreadConversationSnapshot, onlyAlertOnce: Boolean) {
                posted += snapshot
            }
            override fun postSummary(snapshot: UnreadSummarySnapshot) = Unit
            override fun cancel(notificationId: Int) {
                cancelled += notificationId
            }
        }

        var shieldActive = false
        var canShowNames = false
        var canSendIm = false

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val session = ViewerSession(UrlConnectionHttp(), scope)
        val manager = BackgroundNotificationManager(
            session = session,
            scope = scope,
            appInForeground = MutableStateFlow(false),
            notifyPrivateIm = MutableStateFlow(true),
            notifyGroupChat = MutableStateFlow(true),
            notifyLocalChat = MutableStateFlow(true),
            notifyWorldAlerts = MutableStateFlow(true),
            poster = fakePoster,
            clock = { 50_000L },
            stringsProvider = { BackgroundNotificationStrings() },
            isPrivacyShieldActive = { shieldActive },
            canShowNames = { canShowNames },
            canSendIm = { canSendIm },
        )

        val peerId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        manager.onIncomingChatEntry(
            ChatEntry(
                id = 1L,
                kind = ChatKind.IM,
                fromId = peerId,
                fromName = "Secret Resident",
                text = "Private details",
                sessionId = sessionId,
                timestampMs = 50_000L,
            ),
        )

        val rlvaSnapshot = posted.last()
        assertFalse(rlvaSnapshot.title.contains("Secret"))
        assertFalse(rlvaSnapshot.allowReply)
        assertEquals("Private details", rlvaSnapshot.messages.last().text)

        // Marking as read clears the tracked conversation and cancels its notification.
        manager.onDirectReplyMarkedRead(
            MarkAsReadRequest(
                target = DirectReplyTarget.PrivateIm(peerId = peerId, sessionId = sessionId, peerName = rlvaSnapshot.title),
                notificationId = rlvaSnapshot.notificationId,
                channelId = BackgroundNotificationChannel.PRIVATE_IM.channelId,
                groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
            ),
        )
        assertTrue(cancelled.contains(rlvaSnapshot.notificationId))

        // Privacy Shield redacts both sender name and message body.
        shieldActive = true
        canShowNames = true
        canSendIm = true
        val peer2 = UUID.randomUUID()
        manager.onIncomingChatEntry(
            ChatEntry(
                id = 2L,
                kind = ChatKind.IM,
                fromId = peer2,
                fromName = "Alice",
                text = "Top secret coordinates",
                sessionId = peer2,
                timestampMs = 51_000L,
            ),
        )
        val shieldSnapshot = posted.last()
        assertFalse(shieldSnapshot.title.contains("Alice"))
        assertFalse(shieldSnapshot.latestLine.contains("coordinates"))
        assertFalse(shieldSnapshot.allowReply)
    }
}
