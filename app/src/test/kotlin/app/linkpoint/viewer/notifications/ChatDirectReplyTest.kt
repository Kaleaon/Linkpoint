package app.linkpoint.viewer.notifications

import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.OutboundChatFlushReport
import app.linkpoint.core.OutboundChatQueue
import app.linkpoint.core.OutboundChatTarget
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConferenceChatEntry
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.viewer.AndroidBackgroundNotificationPoster
import app.linkpoint.viewer.BackgroundNotificationChannel
import app.linkpoint.viewer.BackgroundNotificationManager
import app.linkpoint.viewer.BackgroundNotificationPoster
import app.linkpoint.viewer.KeywordAlertConfig
import app.linkpoint.viewer.KeywordAlertMatcher
import app.linkpoint.viewer.NotificationDeepLink
import app.linkpoint.viewer.NotificationDestination
import app.linkpoint.viewer.NotificationIdAllocator
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.UnreadConversationSnapshot
import app.linkpoint.viewer.UnreadSummarySnapshot
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

private class DirectReplyRecordingPoster : BackgroundNotificationPoster {
    val postedConversations = LinkedHashMap<Int, UnreadConversationSnapshot>()
    val postedOnlyAlertOnce = mutableListOf<Pair<Int, Boolean>>()
    var latestSummary: UnreadSummarySnapshot? = null
    var summaryPostCount = 0
    val sentUpdates = mutableListOf<Triple<DirectReplyRequest, String, Long>>()
    val queuedUpdates = mutableListOf<Triple<DirectReplyRequest, String, Long>>()
    val queuedSnapshots = mutableListOf<UnreadConversationSnapshot?>()
    val disconnectedFailures = mutableListOf<DirectReplyRequest>()
    val staleSessionFailures = mutableListOf<DirectReplyRequest>()
    val cancelled = mutableListOf<Int>()

    override fun ensureChannelsRegistered() = Unit

    override fun postConversation(snapshot: UnreadConversationSnapshot, onlyAlertOnce: Boolean) {
        postedConversations[snapshot.notificationId] = snapshot
        postedOnlyAlertOnce += snapshot.notificationId to onlyAlertOnce
    }

    override fun postSummary(snapshot: UnreadSummarySnapshot) {
        latestSummary = snapshot
        summaryPostCount++
    }

    override fun cancel(notificationId: Int) {
        if (notificationId == NotificationIdAllocator.SUMMARY_NOTIFICATION_ID) {
            latestSummary = null
        } else {
            postedConversations.remove(notificationId)
        }
        cancelled += notificationId
    }

    override fun postDirectReplySent(request: DirectReplyRequest, senderName: String, timestampMs: Long) {
        sentUpdates += Triple(request, senderName, timestampMs)
    }

    override fun postDirectReplyQueued(
        request: DirectReplyRequest,
        senderName: String,
        timestampMs: Long,
        snapshot: UnreadConversationSnapshot?,
    ) {
        queuedUpdates += Triple(request, senderName, timestampMs)
        queuedSnapshots += snapshot
    }

    override fun postDirectReplyDisconnected(request: DirectReplyRequest) {
        disconnectedFailures += request
    }

    override fun postDirectReplyStaleSession(request: DirectReplyRequest) {
        staleSessionFailures += request
    }
}

class ChatDirectReplyTest {

    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        return File("app/$relativePath")
    }

    // --- 1. RemoteInput Extraction & Extras Round-Trip ---

    @Test
    fun remoteInputKeyAndTextSanitizationTrimAndRejectBlankReplies() {
        assertEquals("key_direct_reply_text", ChatDirectReply.KEY_TEXT_REPLY)
        assertEquals("Hello there!", ChatDirectReply.sanitizeReplyText("  Hello there! \n"))
        assertNull(ChatDirectReply.sanitizeReplyText(null))
        assertNull(ChatDirectReply.sanitizeReplyText(""))
        assertNull(ChatDirectReply.sanitizeReplyText("   \t\n  "))
        assertNull(ChatDirectReply.extractReplyText(null as android.os.Bundle?))
        assertNull(ChatDirectReply.extractReplyText(null as android.content.Intent?))
    }

    @Test
    fun pendingIntentFlagsRequireMutableOnApi31PlusAndUpdateCurrentOnAllApis() {
        val api31Flags = ChatDirectReply.pendingIntentFlags(Build.VERSION_CODES.S)
        assertTrue((api31Flags and PendingIntent.FLAG_MUTABLE) != 0)
        assertTrue((api31Flags and PendingIntent.FLAG_UPDATE_CURRENT) != 0)
        assertEquals(0, api31Flags and PendingIntent.FLAG_IMMUTABLE)

        val api30Flags = ChatDirectReply.pendingIntentFlags(Build.VERSION_CODES.R)
        assertTrue((api30Flags and PendingIntent.FLAG_UPDATE_CURRENT) != 0)
        assertEquals(0, api30Flags and PendingIntent.FLAG_MUTABLE)
    }

    @Test
    fun extrasRoundTripPrivateImAndGroupChatAndRejectInvalidTargets() {
        val peerId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val groupId = UUID.randomUUID()

        val imTarget = DirectReplyTarget.PrivateIm(peerId, sessionId, "Alice Resident")
        val imNotifId = 2100
        val imExtras = ChatDirectReply.toExtrasMap(
            target = imTarget,
            notificationId = imNotifId,
            channelId = BackgroundNotificationChannel.PRIVATE_IM.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
        )
        val parsedIm = ChatDirectReply.parseExtras(
            targetType = imExtras[ChatDirectReply.EXTRA_TARGET_TYPE] as? String,
            peerId = imExtras[ChatDirectReply.EXTRA_PEER_ID] as? String,
            sessionId = imExtras[ChatDirectReply.EXTRA_SESSION_ID] as? String,
            groupId = imExtras[ChatDirectReply.EXTRA_GROUP_ID] as? String,
            conversationTitle = imExtras[ChatDirectReply.EXTRA_CONVERSATION_TITLE] as? String,
            notificationId = imExtras[ChatDirectReply.EXTRA_NOTIFICATION_ID] as Int,
            channelId = imExtras[ChatDirectReply.EXTRA_CHANNEL_ID] as? String,
            groupKey = imExtras[ChatDirectReply.EXTRA_GROUP_KEY] as? String,
            rawReplyText = "  On my way! ",
        )
        assertNotNull(parsedIm)
        assertEquals(imTarget, parsedIm!!.target)
        assertEquals("On my way!", parsedIm.replyText)
        assertEquals(imNotifId, parsedIm.notificationId)
        assertEquals(BackgroundNotificationChannel.PRIVATE_IM.channelId, parsedIm.channelId)
        assertEquals(BackgroundNotificationManager.GROUP_KEY_MESSAGES, parsedIm.groupKey)

        val groupTarget = DirectReplyTarget.GroupChat(groupId, "Builders Brewery")
        val groupNotifId = 2101
        val groupExtras = ChatDirectReply.toExtrasMap(
            target = groupTarget,
            notificationId = groupNotifId,
            channelId = BackgroundNotificationChannel.GROUP_CHAT.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
        )
        val parsedGroup = ChatDirectReply.parseExtras(
            targetType = groupExtras[ChatDirectReply.EXTRA_TARGET_TYPE] as? String,
            peerId = groupExtras[ChatDirectReply.EXTRA_PEER_ID] as? String,
            sessionId = groupExtras[ChatDirectReply.EXTRA_SESSION_ID] as? String,
            groupId = groupExtras[ChatDirectReply.EXTRA_GROUP_ID] as? String,
            conversationTitle = groupExtras[ChatDirectReply.EXTRA_CONVERSATION_TITLE] as? String,
            notificationId = groupExtras[ChatDirectReply.EXTRA_NOTIFICATION_ID] as Int,
            channelId = groupExtras[ChatDirectReply.EXTRA_CHANNEL_ID] as? String,
            groupKey = groupExtras[ChatDirectReply.EXTRA_GROUP_KEY] as? String,
            rawReplyText = "See you in class!",
        )
        assertNotNull(parsedGroup)
        assertEquals(groupTarget, parsedGroup!!.target)
        assertEquals("See you in class!", parsedGroup.replyText)
        assertEquals(groupNotifId, parsedGroup.notificationId)

        // Blank reply or malformed UUIDs return null cleanly.
        assertNull(
            ChatDirectReply.parseExtras(
                targetType = ChatDirectReply.TYPE_PRIVATE_IM,
                peerId = peerId.toString(),
                sessionId = sessionId.toString(),
                groupId = null,
                conversationTitle = "Alice",
                notificationId = imNotifId,
                channelId = BackgroundNotificationChannel.PRIVATE_IM.channelId,
                groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
                rawReplyText = "   ",
            ),
        )
        assertNull(
            ChatDirectReply.parseExtras(
                targetType = ChatDirectReply.TYPE_GROUP_CHAT,
                peerId = null,
                sessionId = null,
                groupId = "not-a-uuid",
                conversationTitle = "Broken Group",
                notificationId = 5000,
                channelId = BackgroundNotificationChannel.GROUP_CHAT.channelId,
                groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
                rawReplyText = "Hello",
            ),
        )
        assertNull(
            ChatDirectReply.parseExtras(
                targetType = "unknown",
                peerId = peerId.toString(),
                sessionId = null,
                groupId = null,
                conversationTitle = "Alice",
                notificationId = 5000,
                channelId = null,
                groupKey = null,
                rawReplyText = "Hello",
            ),
        )

        // Request codes are distinct from notification IDs and between targets.
        val imReplyCode = ChatDirectReply.requestCodeFor(imTarget, imNotifId)
        val groupReplyCode = ChatDirectReply.requestCodeFor(groupTarget, groupNotifId)
        assertNotEquals(imReplyCode, groupReplyCode)
        assertNotEquals(imReplyCode, imNotifId)
        assertNotEquals(groupReplyCode, groupNotifId)

        // Reconnect deep-link round-trip preserves destination, targetId, and reconnect flag.
        val reconnectDeepLink = imTarget.toDeepLink(reconnect = true)
        val deepLinkExtras = reconnectDeepLink.toExtrasMap()
        val parsedDeepLink = NotificationDeepLink.parseFromExtras(
            destination = deepLinkExtras[NotificationDeepLink.EXTRA_DESTINATION],
            targetId = deepLinkExtras[NotificationDeepLink.EXTRA_TARGET_ID],
            displayName = deepLinkExtras[NotificationDeepLink.EXTRA_DISPLAY_NAME],
            showNotices = deepLinkExtras[NotificationDeepLink.EXTRA_SHOW_NOTICES],
            reconnect = deepLinkExtras[NotificationDeepLink.EXTRA_RECONNECT],
        )
        assertEquals(
            NotificationDeepLink(
                destination = NotificationDestination.PRIVATE_IM,
                targetId = peerId,
                displayName = "Alice Resident",
                reconnect = true,
            ),
            parsedDeepLink,
        )
    }

    // --- 2. Target Routing (1-on-1 IM vs Group Chat Session UUID) ---

    @Test
    fun dispatcherRoutesPrivateImWithDirectPeerIdAndSessionIdLookup() {
        val peerId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val sentIms = mutableListOf<Triple<UUID, String, String?>>()
        val sentGroups = mutableListOf<Pair<UUID, String>>()
        val sentCallbacks = mutableListOf<DirectReplyRequest>()
        val disconnectedCallbacks = mutableListOf<DirectReplyRequest>()

        val dispatcher = ChatDirectReplyDispatcher(
            isConnected = { true },
            resolvePeerIdForSession = { sid -> if (sid == sessionId) peerId else null },
            sendPrivateIm = { pid, text, name -> sentIms += Triple(pid, text, name) },
            sendGroupChat = { gid, text -> sentGroups += gid to text },
            onReplySent = { sentCallbacks += it },
            onReplyDisconnected = { disconnectedCallbacks += it },
        )

        // Direct peerId IM reply
        val directImRequest = DirectReplyRequest(
            target = DirectReplyTarget.PrivateIm(peerId = peerId, sessionId = sessionId, peerName = "Alice"),
            replyText = "Be right there",
            notificationId = 4100,
            channelId = BackgroundNotificationChannel.PRIVATE_IM.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
        )
        val directOutcome = dispatcher.dispatch(directImRequest)
        assertEquals(DirectReplyOutcome.Sent(directImRequest), directOutcome)
        assertEquals(listOf(Triple(peerId, "Be right there", "Alice")), sentIms)
        assertTrue(sentGroups.isEmpty())
        assertEquals(1, sentCallbacks.size)
        assertTrue(disconnectedCallbacks.isEmpty())

        // Session-UUID-only IM reply resolves peerId from active session history
        val sessionOnlyRequest = DirectReplyRequest(
            target = DirectReplyTarget.PrivateIm(peerId = null, sessionId = sessionId, peerName = "Alice"),
            replyText = "Resolved by session",
            notificationId = 4100,
            channelId = BackgroundNotificationChannel.PRIVATE_IM.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
        )
        val sessionOutcome = dispatcher.dispatch(sessionOnlyRequest)
        assertEquals(DirectReplyOutcome.Sent(sessionOnlyRequest), sessionOutcome)
        assertEquals(2, sentIms.size)
        assertEquals(Triple(peerId, "Resolved by session", "Alice"), sentIms[1])

        // Unknown session UUID with null peerId is ignored safely
        val unknownSessionRequest = DirectReplyRequest(
            target = DirectReplyTarget.PrivateIm(peerId = null, sessionId = UUID.randomUUID(), peerName = "Ghost"),
            replyText = "Hello?",
            notificationId = 4101,
            channelId = BackgroundNotificationChannel.PRIVATE_IM.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
        )
        assertEquals(DirectReplyOutcome.Ignored, dispatcher.dispatch(unknownSessionRequest))
        assertEquals(2, sentIms.size)
        assertTrue(disconnectedCallbacks.isEmpty())
    }

    @Test
    fun dispatcherRoutesGroupChatByGroupUuid() {
        val groupId = UUID.randomUUID()
        val sentIms = mutableListOf<Triple<UUID, String, String?>>()
        val sentGroups = mutableListOf<Pair<UUID, String>>()
        val sentCallbacks = mutableListOf<DirectReplyRequest>()

        val dispatcher = ChatDirectReplyDispatcher(
            isConnected = { true },
            resolvePeerIdForSession = { null },
            sendPrivateIm = { pid, text, name -> sentIms += Triple(pid, text, name) },
            sendGroupChat = { gid, text -> sentGroups += gid to text },
            onReplySent = { sentCallbacks += it },
            onReplyDisconnected = { throw AssertionError("Should not fire disconnected callback") },
        )

        val groupRequest = DirectReplyRequest(
            target = DirectReplyTarget.GroupChat(groupId = groupId, groupName = "Builders Brewery"),
            replyText = "Thanks for hosting!",
            notificationId = 4200,
            channelId = BackgroundNotificationChannel.GROUP_CHAT.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
        )
        val outcome = dispatcher.dispatch(groupRequest)
        assertEquals(DirectReplyOutcome.Sent(groupRequest), outcome)
        assertTrue(sentIms.isEmpty())
        assertEquals(listOf(groupId to "Thanks for hosting!"), sentGroups)
        assertEquals(listOf(groupRequest), sentCallbacks)
    }

    // --- 3. Disconnected Session Fallback Handling ---

    @Test
    fun dispatcherHandlesDisconnectedSessionAndRequireConnectedExceptions() {
        val peerId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        var connected = false
        var throwOnSend = false
        val sentIms = mutableListOf<String>()
        val sentGroups = mutableListOf<String>()
        val sentCallbacks = mutableListOf<DirectReplyRequest>()
        val disconnectedCallbacks = mutableListOf<DirectReplyRequest>()

        val dispatcher = ChatDirectReplyDispatcher(
            isConnected = { connected },
            resolvePeerIdForSession = { null },
            sendPrivateIm = { _, text, _ ->
                if (throwOnSend) throw IllegalStateException("Not connected")
                sentIms += text
            },
            sendGroupChat = { _, text ->
                if (throwOnSend) throw IllegalStateException("Not connected")
                sentGroups += text
            },
            onReplySent = { sentCallbacks += it },
            onReplyDisconnected = { disconnectedCallbacks += it },
        )

        val imRequest = DirectReplyRequest(
            target = DirectReplyTarget.PrivateIm(peerId = peerId, sessionId = null, peerName = "Alice"),
            replyText = "Are you still online?",
            notificationId = 4300,
            channelId = BackgroundNotificationChannel.PRIVATE_IM.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
        )
        assertEquals(DirectReplyOutcome.Disconnected(imRequest), dispatcher.dispatch(imRequest))
        assertTrue(sentIms.isEmpty())
        assertTrue(sentCallbacks.isEmpty())
        assertEquals(listOf(imRequest), disconnectedCallbacks)

        // Race condition: isConnected() returns true, then sendGroupChat throws IllegalStateException
        connected = true
        throwOnSend = true
        val groupRequest = DirectReplyRequest(
            target = DirectReplyTarget.GroupChat(groupId = groupId, groupName = "Linkpoint Testers"),
            replyText = "Testing reconnect fallback",
            notificationId = 4301,
            channelId = BackgroundNotificationChannel.GROUP_CHAT.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
        )
        assertEquals(DirectReplyOutcome.Disconnected(groupRequest), dispatcher.dispatch(groupRequest))
        assertTrue(sentGroups.isEmpty())
        assertTrue(sentCallbacks.isEmpty())
        assertEquals(listOf(imRequest, groupRequest), disconnectedCallbacks)
    }

    // --- 4. Notification Thread Update & Disconnected Failure Posting ---

    @Test
    fun managerAppendsDirectReplySilentlyClearsUnreadCountSyncsSummaryAndPostsDisconnectedFailure() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val session = ViewerSession(UrlConnectionHttp(), scope)
        val poster = DirectReplyRecordingPoster()
        val manager = BackgroundNotificationManager(
            session = session,
            scope = scope,
            appInForeground = MutableStateFlow(false),
            notifyPrivateIm = MutableStateFlow(true),
            notifyGroupChat = MutableStateFlow(true),
            notifyLocalChat = MutableStateFlow(false),
            notifyWorldAlerts = MutableStateFlow(true),
            poster = poster,
            clock = { 1000L },
        )

        val peerId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val otherPeerId = UUID.randomUUID()

        manager.onIncomingChatEntry(
            entry = ChatEntry(1L, ChatKind.IM, peerId, "Alice", "Hey, are you free?", 1, sessionId, false, 1000L),
        )
        manager.onIncomingChatEntry(
            entry = ChatEntry(2L, ChatKind.IM, otherPeerId, "Bob", "Ping", 1, otherPeerId, false, 1500L),
        )
        val initialSnapshot = poster.postedConversations.values.first { it.title == "Alice" }
        assertEquals(1, initialSnapshot.totalUnreadCount)
        assertEquals(2, poster.latestSummary!!.totalUnreadCount)
        assertEquals(false, poster.postedOnlyAlertOnce.first { it.first == initialSnapshot.notificationId }.second)

        val replyRequest = DirectReplyRequest(
            target = DirectReplyTarget.PrivateIm(peerId, sessionId, "Alice"),
            replyText = "Yes, jumping in now!",
            notificationId = initialSnapshot.notificationId,
            channelId = BackgroundNotificationChannel.PRIVATE_IM.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
        )
        val handled = manager.onDirectReplySent(replyRequest, senderName = "You", timestampMs = 2000L)
        assertTrue(handled)
        val updatedSnapshot = poster.postedConversations[initialSnapshot.notificationId]
        assertNotNull(updatedSnapshot)
        // Replying clears unread count to 0, posts silently, and refreshes summary to reflect only Bob's unread IM.
        assertEquals(0, updatedSnapshot!!.totalUnreadCount)
        assertEquals(initialSnapshot.notificationId to true, poster.postedOnlyAlertOnce.last())
        assertEquals(2, updatedSnapshot.messages.size)
        assertFalse(updatedSnapshot.messages[0].outgoing)
        assertTrue(updatedSnapshot.messages[1].outgoing)
        assertEquals("Yes, jumping in now!", updatedSnapshot.messages[1].text)
        assertEquals("You: Yes, jumping in now!", updatedSnapshot.latestLine)
        assertEquals(1, poster.latestSummary!!.totalUnreadCount)
        assertEquals(1, poster.latestSummary!!.conversationCount)

        // Replying to Bob as well leaves 0 total unread and cancels the grouped summary.
        val bobSnapshot = poster.postedConversations.values.first { it.title == "Bob" }
        val bobReply = DirectReplyRequest(
            target = DirectReplyTarget.PrivateIm(otherPeerId, otherPeerId, "Bob"),
            replyText = "Pong!",
            notificationId = bobSnapshot.notificationId,
            channelId = BackgroundNotificationChannel.PRIVATE_IM.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
        )
        assertTrue(manager.onDirectReplySent(bobReply, senderName = "You", timestampMs = 3000L))
        assertNull(poster.latestSummary)
        assertTrue(NotificationIdAllocator.SUMMARY_NOTIFICATION_ID in poster.cancelled)
        // Initial incoming IMs alert audibly; inline direct reply updates post silently.
        assertEquals(listOf(false, false, true, true), poster.postedOnlyAlertOnce.map { it.second })

        // Disconnected failure delegates to poster.postDirectReplyDisconnected
        manager.onDirectReplyDisconnected(replyRequest)
        assertEquals(listOf(replyRequest), poster.disconnectedFailures)
    }

    @Test
    fun dispatcherAdvancesReadCursorsOnSentReplyAndResolvesNullFromIdFromSession() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val session = ViewerSession(UrlConnectionHttp(), scope)
        val poster = DirectReplyRecordingPoster()
        val manager = BackgroundNotificationManager(
            session = session,
            scope = scope,
            appInForeground = MutableStateFlow(false),
            notifyPrivateIm = MutableStateFlow(true),
            notifyGroupChat = MutableStateFlow(true),
            notifyLocalChat = MutableStateFlow(false),
            notifyWorldAlerts = MutableStateFlow(true),
            poster = poster,
            clock = { 1000L },
        )

        val resolvedPeerId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val groupId = UUID.randomUUID()

        // Incoming private IM with null fromId and non-null sessionId
        manager.onIncomingChatEntry(
            entry = ChatEntry(1L, ChatKind.IM, null, "Alice", "Reply here", 1, sessionId, false, 1000L),
        )
        val snapshot = poster.postedConversations.values.single()
        val replyTarget = AndroidBackgroundNotificationPoster.resolveDirectReplyTarget(snapshot)
        assertEquals(DirectReplyTarget.PrivateIm(peerId = null, sessionId = sessionId, peerName = "Alice"), replyTarget)

        val sentIms = mutableListOf<UUID>()
        val markedImReads = mutableListOf<Pair<UUID, UUID?>>()
        val markedGroupReads = mutableListOf<UUID>()
        val dispatcher = ChatDirectReplyDispatcher(
            isConnected = { true },
            resolvePeerIdForSession = { sid -> if (sid == sessionId) resolvedPeerId else null },
            sendPrivateIm = { peerId, _, _ -> sentIms += peerId },
            sendGroupChat = { _, _ -> },
            onReplySent = { req ->
                val _ = manager.onDirectReplySent(req, senderName = "You", timestampMs = 2000L)
            },
            onReplyDisconnected = { throw AssertionError("Should not disconnect") },
            markImRead = { peerId, sid -> markedImReads += peerId to sid },
            markGroupRead = { gid -> markedGroupReads += gid },
        )

        val imRequest = DirectReplyRequest(
            target = replyTarget!!,
            replyText = "Got it!",
            notificationId = snapshot.notificationId,
            channelId = BackgroundNotificationChannel.PRIVATE_IM.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
        )
        assertEquals(DirectReplyOutcome.Sent(imRequest), dispatcher.dispatch(imRequest))
        assertEquals(listOf(resolvedPeerId), sentIms)
        assertEquals(listOf(resolvedPeerId to sessionId), markedImReads)
        assertTrue(markedGroupReads.isEmpty())

        val groupRequest = DirectReplyRequest(
            target = DirectReplyTarget.GroupChat(groupId = groupId, groupName = "Builders"),
            replyText = "Hello group!",
            notificationId = 2101,
            channelId = BackgroundNotificationChannel.GROUP_CHAT.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
        )
        assertEquals(DirectReplyOutcome.Sent(groupRequest), dispatcher.dispatch(groupRequest))
        assertEquals(listOf(groupId), markedGroupReads)
    }

    @Test
    fun keywordEscalatedPrivateImAndGroupResolveDirectReplyAndDispatchWhileNonReplyableAlertsReturnNull() {
        val matcher = KeywordAlertMatcher.compile(
            KeywordAlertConfig(
                enabled = true,
                rawKeywords = "urgent, auction",
                watchLocalChat = true,
                watchPrivateIm = true,
                watchGroupChat = true,
            ),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val session = ViewerSession(UrlConnectionHttp(), scope)
        val poster = DirectReplyRecordingPoster()
        val manager = BackgroundNotificationManager(
            session = session,
            scope = scope,
            appInForeground = MutableStateFlow(false),
            notifyPrivateIm = MutableStateFlow(true),
            notifyGroupChat = MutableStateFlow(true),
            notifyLocalChat = MutableStateFlow(true),
            notifyWorldAlerts = MutableStateFlow(true),
            poster = poster,
            clock = { 1_000L },
            keywordMatcherProvider = { matcher },
        )

        val peerId = UUID.randomUUID()
        val sessionOnlyId = UUID.randomUUID()
        val resolvedPeerId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        val objectId = UUID.randomUUID()
        val conferenceId = UUID.randomUUID()

        // 1. Private IM escalated to KEYWORD_ALERTS (with fromId)
        manager.onIncomingChatEntry(
            ChatEntry(1L, ChatKind.IM, peerId, "Alice", "Urgent ping!", 1, peerId, false, 1_000L),
        )
        val imSnapshot = poster.postedConversations.values.first { it.deepLink.targetId == peerId }
        assertEquals(BackgroundNotificationChannel.PRIVATE_IM, imSnapshot.baseChannel)
        assertEquals(BackgroundNotificationChannel.KEYWORD_ALERTS, imSnapshot.deliveryChannel)
        val imTarget = AndroidBackgroundNotificationPoster.resolveDirectReplyTarget(imSnapshot)
        assertEquals(
            DirectReplyTarget.PrivateIm(peerId = peerId, sessionId = peerId, peerName = "Alice"),
            imTarget,
        )

        // 2. Private IM escalated to KEYWORD_ALERTS (null fromId, non-null sessionId)
        manager.onIncomingChatEntry(
            ChatEntry(2L, ChatKind.IM, null, "Bob", "Urgent session IM!", 1, sessionOnlyId, false, 2_000L),
        )
        val sessionImSnapshot = poster.postedConversations.values.first { it.deepLink.targetId == sessionOnlyId }
        assertEquals(BackgroundNotificationChannel.PRIVATE_IM, sessionImSnapshot.baseChannel)
        assertEquals(BackgroundNotificationChannel.KEYWORD_ALERTS, sessionImSnapshot.deliveryChannel)
        val sessionImTarget = AndroidBackgroundNotificationPoster.resolveDirectReplyTarget(sessionImSnapshot)
        assertEquals(
            DirectReplyTarget.PrivateIm(peerId = null, sessionId = sessionOnlyId, peerName = "Bob"),
            sessionImTarget,
        )

        // 3. Group chat escalated to KEYWORD_ALERTS
        manager.onIncomingGroupMessage(
            groupId = groupId,
            groupName = "Builders",
            entry = GroupChatEntry(3L, groupId, peerId, "Alice", "Live auction now!", outgoing = false, timestampMs = 3_000L),
        )
        val groupSnapshot = poster.postedConversations.values.first { it.deepLink.targetId == groupId }
        assertEquals(BackgroundNotificationChannel.GROUP_CHAT, groupSnapshot.baseChannel)
        assertEquals(BackgroundNotificationChannel.KEYWORD_ALERTS, groupSnapshot.deliveryChannel)
        val groupTarget = AndroidBackgroundNotificationPoster.resolveDirectReplyTarget(groupSnapshot)
        assertEquals(
            DirectReplyTarget.GroupChat(groupId = groupId, groupName = "Builders"),
            groupTarget,
        )

        // 4. Non-replyable keyword alerts: LOCAL_CHAT and OBJECT_IM must return null;
        //    CONFERENCE_CHAT resolves to DirectReplyTarget.ConferenceChat.
        manager.onIncomingChatEntry(
            ChatEntry(4L, ChatKind.LOCAL, peerId, "Alice", "Auction in local!", 0, null, false, 4_000L),
        )
        val localSnapshot = poster.postedConversations[NotificationIdAllocator.LOCAL_CHAT_NOTIFICATION_ID]
        assertNotNull(localSnapshot)
        assertEquals(BackgroundNotificationChannel.LOCAL_CHAT, localSnapshot!!.baseChannel)
        assertEquals(BackgroundNotificationChannel.KEYWORD_ALERTS, localSnapshot.deliveryChannel)
        assertNull(AndroidBackgroundNotificationPoster.resolveDirectReplyTarget(localSnapshot))

        manager.onIncomingChatEntry(
            ChatEntry(5L, ChatKind.OBJECT_IM, objectId, "Vendor Bot", "Urgent object notice", 0, objectId, false, 5_000L),
        )
        val objectImSnapshot = poster.postedConversations.values.first { it.title == "Vendor Bot" }
        assertEquals(BackgroundNotificationChannel.PRIVATE_IM, objectImSnapshot.baseChannel)
        assertEquals(BackgroundNotificationChannel.KEYWORD_ALERTS, objectImSnapshot.deliveryChannel)
        assertNull(AndroidBackgroundNotificationPoster.resolveDirectReplyTarget(objectImSnapshot))

        val conferenceSnapshot = UnreadConversationSnapshot(
            conversationKey = BackgroundNotificationManager.conferenceChatKey(conferenceId),
            notificationId = 2299,
            baseChannel = BackgroundNotificationChannel.PRIVATE_IM,
            deliveryChannel = BackgroundNotificationChannel.KEYWORD_ALERTS,
            title = "Ad-hoc Conference",
            deepLink = NotificationDeepLink(NotificationDestination.CONFERENCE_CHAT, conferenceId, "Ad-hoc Conference"),
            totalUnreadCount = 1,
            inboxLines = listOf("Alice: Urgent conference!"),
            latestLine = "Alice: Urgent conference!",
            latestTimestampMs = 6_000L,
        )
        assertEquals(
            DirectReplyTarget.ConferenceChat(sessionId = conferenceId, conferenceTitle = "Ad-hoc Conference"),
            AndroidBackgroundNotificationPoster.resolveDirectReplyTarget(conferenceSnapshot),
        )
        // Verify ConferenceChatEntry deep link destination matches CONFERENCE_CHAT
        val confEntry = ConferenceChatEntry(6L, conferenceId, peerId, "Alice", "Urgent conference!", false, 6_000L)
        assertEquals(conferenceId, confEntry.sessionId)

        // 5. Dispatching direct replies from keyword-escalated snapshots sends replies and marks conversations read
        val sentIms = mutableListOf<Pair<UUID, String>>()
        val sentGroups = mutableListOf<Pair<UUID, String>>()
        val markedImReads = mutableListOf<Pair<UUID, UUID?>>()
        val markedGroupReads = mutableListOf<UUID>()
        val dispatcher = ChatDirectReplyDispatcher(
            isConnected = { true },
            resolvePeerIdForSession = { sid -> if (sid == sessionOnlyId) resolvedPeerId else null },
            sendPrivateIm = { targetPeerId, text, _ -> sentIms += targetPeerId to text },
            sendGroupChat = { targetGroupId, text -> sentGroups += targetGroupId to text },
            onReplySent = { req ->
                val _ = manager.onDirectReplySent(req, senderName = "You", timestampMs = 7_000L)
            },
            onReplyDisconnected = { throw AssertionError("Should not disconnect") },
            markImRead = { targetPeerId, sid -> markedImReads += targetPeerId to sid },
            markGroupRead = { targetGroupId -> markedGroupReads += targetGroupId },
        )

        val imRequest = DirectReplyRequest(
            target = imTarget!!,
            replyText = "On it!",
            notificationId = imSnapshot.notificationId,
            channelId = BackgroundNotificationChannel.KEYWORD_ALERTS.versionedChannelId(1),
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
        )
        assertEquals(DirectReplyOutcome.Sent(imRequest), dispatcher.dispatch(imRequest))

        val sessionImRequest = DirectReplyRequest(
            target = sessionImTarget!!,
            replyText = "Got your session IM!",
            notificationId = sessionImSnapshot.notificationId,
            channelId = BackgroundNotificationChannel.KEYWORD_ALERTS.versionedChannelId(1),
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
        )
        assertEquals(DirectReplyOutcome.Sent(sessionImRequest), dispatcher.dispatch(sessionImRequest))

        val groupRequest = DirectReplyRequest(
            target = groupTarget!!,
            replyText = "Heading to the auction!",
            notificationId = groupSnapshot.notificationId,
            channelId = BackgroundNotificationChannel.KEYWORD_ALERTS.versionedChannelId(1),
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
        )
        assertEquals(DirectReplyOutcome.Sent(groupRequest), dispatcher.dispatch(groupRequest))

        assertEquals(listOf(peerId to "On it!", resolvedPeerId to "Got your session IM!"), sentIms)
        assertEquals(listOf(groupId to "Heading to the auction!"), sentGroups)
        assertEquals(listOf(peerId to peerId, resolvedPeerId to sessionOnlyId), markedImReads)
        assertEquals(listOf(groupId), markedGroupReads)
    }

    // --- 5. Manifest & Component Wiring Contract ---

    @Test
    fun manifestAndNotificationBuildersWireNonExportedDirectReplyReceiverAndRemoteInput() {
        val manifest = resolveAppFile("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("""android:name=".notifications.ChatDirectReplyReceiver""""))
        assertTrue(
            Regex(
                """<receiver[^>]*android:name="\.notifications\.ChatDirectReplyReceiver"[^>]*android:exported="false"""",
                setOf(RegexOption.DOT_MATCHES_ALL),
            ).containsMatchIn(manifest),
        )

        val receiverSource =
            resolveAppFile("src/main/kotlin/app/linkpoint/viewer/notifications/ChatDirectReplyReceiver.kt").readText()
        assertTrue(receiverSource.contains("""const val KEY_TEXT_REPLY = "key_direct_reply_text""""))
        assertTrue(receiverSource.contains("RemoteInput.Builder(KEY_TEXT_REPLY)"))
        assertTrue(receiverSource.contains("NotificationCompat.Action.SEMANTIC_ACTION_REPLY"))
        assertTrue(receiverSource.contains(".setShowsUserInterface(false)"))
        assertTrue(receiverSource.contains("PendingIntent.FLAG_MUTABLE"))
        assertTrue(receiverSource.contains("Intent(context, ChatDirectReplyReceiver::class.java)"))
        assertTrue(receiverSource.contains("RemoteInput.getResultsFromIntent(intent)"))
        assertTrue(receiverSource.contains("markImSessionRead("))
        assertTrue(receiverSource.contains("markGroupChatRead("))

        val managerSource =
            resolveAppFile("src/main/kotlin/app/linkpoint/viewer/BackgroundNotificationManager.kt")
                .readText()
        assertTrue(managerSource.contains("ChatDirectReply.buildReplyAction"))
        assertTrue(managerSource.contains("NotificationCompat.MessagingStyle"))
        assertTrue(managerSource.contains("reconnect = true"))
        assertTrue(managerSource.contains("RECONNECT_REQUEST_CODE_OFFSET = 300_000"))
        assertTrue(managerSource.contains(".setOnlyAlertOnce(onlyAlertOnce)"))
    }

    // --- 6. Unified OutboundChatQueue Lifecycle: FIFO Flush, Cancel, Expiry, Terminal Drain & Logout ---

    @Test
    fun dispatcherQueuesRepliesDuringReconnectAndResolvesNullPeerIdBeforeQueuing() {
        val peerId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        var connected = false
        var canQueue = true
        var throwOnSend = false
        var seq = 0
        val queuedCallbacks = mutableListOf<Pair<DirectReplyRequest, String>>()
        val disconnectedCallbacks = mutableListOf<DirectReplyRequest>()

        val dispatcher = ChatDirectReplyDispatcher(
            isConnected = { connected },
            canQueueWhileReconnecting = { canQueue },
            resolvePeerIdForSession = { sid -> if (sid == sessionId) peerId else null },
            sendPrivateIm = { _, _, _ -> if (throwOnSend) throw IllegalStateException("Reconnecting") },
            sendGroupChat = { _, _ -> if (throwOnSend) throw IllegalStateException("Reconnecting") },
            enqueuePrivateIm = { _, _, _, _ -> "q-${++seq}" },
            enqueueGroupChat = { _, _, _ -> "q-${++seq}" },
            onReplySent = { throw AssertionError("Should not mark sent while reconnecting") },
            onReplyQueued = { req, id -> queuedCallbacks += req to id },
            onReplyDisconnected = { disconnectedCallbacks += it },
        )

        // Private IM with null peerId resolves peerId before queuing so reconnect does not lose recipient.
        val sessionOnlyIm = DirectReplyRequest(
            target = DirectReplyTarget.PrivateIm(peerId = null, sessionId = sessionId, peerName = "Alice"),
            replyText = "Hold on, reconnecting!",
            notificationId = 5100,
            channelId = BackgroundNotificationChannel.PRIVATE_IM.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
        )
        val expectedResolvedIm = sessionOnlyIm.copy(
            target = DirectReplyTarget.PrivateIm(peerId = peerId, sessionId = sessionId, peerName = "Alice"),
        )
        assertEquals(DirectReplyOutcome.Queued(expectedResolvedIm, "q-1"), dispatcher.dispatch(sessionOnlyIm))
        assertEquals(listOf(expectedResolvedIm to "q-1"), queuedCallbacks)
        assertTrue(disconnectedCallbacks.isEmpty())

        // Mid-send race: isConnected() was true, sendGroupChat throws IllegalStateException while reconnecting.
        connected = true
        throwOnSend = true
        val groupRequest = DirectReplyRequest(
            target = DirectReplyTarget.GroupChat(groupId = groupId, groupName = "Builders"),
            replyText = "Mid-send reconnect race",
            notificationId = 5101,
            channelId = BackgroundNotificationChannel.GROUP_CHAT.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
        )
        assertEquals(DirectReplyOutcome.Queued(groupRequest, "q-2"), dispatcher.dispatch(groupRequest))
        assertEquals(listOf(expectedResolvedIm to "q-1", groupRequest to "q-2"), queuedCallbacks)
        assertTrue(disconnectedCallbacks.isEmpty())

        // Once reconnect is no longer active, IllegalStateException falls back to Disconnected.
        canQueue = false
        assertEquals(DirectReplyOutcome.Disconnected(groupRequest), dispatcher.dispatch(groupRequest))
        assertEquals(listOf(groupRequest), disconnectedCallbacks)
    }

    @Test
    fun managerTracksQueuedRepliesByClientIdPreservesHistoryAndUpdatesFromQueuedToSentOnFlush() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val session = ViewerSession(UrlConnectionHttp(), scope)
        val poster = DirectReplyRecordingPoster()
        val sessionState = MutableStateFlow(ConnectionState.RECONNECTING)
        var nowMs = 10_000L

        val manager = BackgroundNotificationManager(
            session = session,
            scope = scope,
            appInForeground = MutableStateFlow(false),
            notifyPrivateIm = MutableStateFlow(true),
            notifyGroupChat = MutableStateFlow(true),
            notifyLocalChat = MutableStateFlow(false),
            notifyWorldAlerts = MutableStateFlow(true),
            poster = poster,
            clock = { nowMs },
            sessionStateFlow = sessionState,
        )
        manager.start()

        val queue = OutboundChatQueue(clock = { nowMs })
        val peerId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val groupId = UUID.randomUUID()

        manager.onIncomingChatEntry(
            ChatEntry(1L, ChatKind.IM, peerId, "Alice", "Are you there?", 1, sessionId, false, 9_000L),
        )
        val aliceSnapshot = poster.postedConversations.values.first { it.title == "Alice" }

        val imEntry = queue.enqueue(OutboundChatTarget.PrivateIm(peerId, "Alice", sessionId), "First reply")!!
        val imReply = DirectReplyRequest(
            target = DirectReplyTarget.PrivateIm(peerId = peerId, sessionId = sessionId, peerName = "Alice"),
            replyText = "First reply",
            notificationId = aliceSnapshot.notificationId,
            channelId = BackgroundNotificationChannel.PRIVATE_IM.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
        )
        manager.onDirectReplyQueued(imReply, senderName = "You", timestampMs = nowMs, clientId = imEntry.clientId)

        // Queued notification preserves prior unread message history and marks the outgoing line queued.
        val queuedSnapshot = poster.queuedSnapshots.last()
        assertNotNull(queuedSnapshot)
        assertEquals(2, queuedSnapshot!!.messages.size)
        assertEquals("Are you there?", queuedSnapshot.messages[0].text)
        assertFalse(queuedSnapshot.messages[0].queued)
        assertEquals("First reply", queuedSnapshot.messages[1].text)
        assertTrue(queuedSnapshot.messages[1].outgoing)
        assertTrue(queuedSnapshot.messages[1].queued)
        assertEquals(imEntry.clientId, queuedSnapshot.messages[1].queuedClientId)

        nowMs += 1_000L
        val groupEntry = queue.enqueue(OutboundChatTarget.GroupChat(groupId, "Builders"), "Second reply")!!
        val groupReply = DirectReplyRequest(
            target = DirectReplyTarget.GroupChat(groupId = groupId, groupName = "Builders"),
            replyText = "Second reply",
            notificationId = 5201,
            channelId = BackgroundNotificationChannel.GROUP_CHAT.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
        )
        manager.onDirectReplyQueued(groupReply, senderName = "You", timestampMs = nowMs, clientId = groupEntry.clientId)
        assertEquals(2, manager.trackedQueuedReplyCount())
        assertTrue(poster.disconnectedFailures.isEmpty())

        // Preserving tracked replies across foregrounding keeps them tracked until flush.
        manager.cancelAllBackgroundNotifications(clearPendingReplies = false)
        assertEquals(2, manager.trackedQueuedReplyCount())

        // Re-add Alice's incoming + queued state to verify in-place queued -> sent transition on flush.
        manager.onIncomingChatEntry(
            ChatEntry(2L, ChatKind.IM, peerId, "Alice", "Still there?", 1, sessionId, false, 10_500L),
        )
        val imEntry2 = queue.enqueue(OutboundChatTarget.PrivateIm(peerId, "Alice", sessionId), "Back online!")!!
        val imReply2 = imReply.copy(replyText = "Back online!")
        manager.onDirectReplyQueued(imReply2, senderName = "You", timestampMs = nowMs, clientId = imEntry2.clientId)

        // Transitioning to CONNECTED does NOT trigger a duplicate flush inside BackgroundNotificationManager;
        // ViewerHost flushes OutboundChatQueue once in FIFO order and passes the report to manager.
        nowMs += 2_000L
        sessionState.value = ConnectionState.CONNECTED
        assertEquals(3, manager.trackedQueuedReplyCount())

        val sentOrder = mutableListOf<String>()
        val report = queue.flush { queued ->
            sentOrder += "${queued.clientId}:${queued.text}"
        }
        manager.onOutboundChatFlushed(report, timestampMs = nowMs)

        assertEquals(0, manager.trackedQueuedReplyCount())
        assertEquals(
            listOf("${imEntry.clientId}:First reply", "${groupEntry.clientId}:Second reply", "${imEntry2.clientId}:Back online!"),
            sentOrder,
        )
        assertTrue(poster.disconnectedFailures.isEmpty())

        // The in-store Alice conversation updated the queued line to sent while preserving "Still there?"
        // and recording the earlier flushed reply for the same thread.
        val updatedAlice = poster.postedConversations.values.first { it.title == "Alice" }
        assertEquals(3, updatedAlice.messages.size)
        assertEquals("Still there?", updatedAlice.messages[0].text)
        assertTrue(updatedAlice.messages.any { it.text == "First reply" && !it.queued && it.queuedClientId == null })
        assertTrue(updatedAlice.messages.any { it.text == "Back online!" && !it.queued && it.queuedClientId == null })
        assertTrue(updatedAlice.messages.none { it.queued })
        // Group reply had no in-store conversation, so it posted a standalone sent update.
        assertTrue(poster.sentUpdates.any { it.first == groupReply })
    }

    @Test
    fun managerFailsTrackedRepliesOnFlushFailureExpiryScheduledPruneAndTerminalDrain() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val session = ViewerSession(UrlConnectionHttp(), scope)
        val poster = DirectReplyRecordingPoster()
        var nowMs = 1_000L

        val manager = BackgroundNotificationManager(
            session = session,
            scope = scope,
            appInForeground = MutableStateFlow(false),
            notifyPrivateIm = MutableStateFlow(true),
            notifyGroupChat = MutableStateFlow(true),
            notifyLocalChat = MutableStateFlow(false),
            notifyWorldAlerts = MutableStateFlow(true),
            poster = poster,
            clock = { nowMs },
        )
        manager.start()

        val peerId = UUID.randomUUID()
        val baseReply = DirectReplyRequest(
            target = DirectReplyTarget.PrivateIm(peerId, null, "Alice"),
            replyText = "Expired on flush",
            notificationId = 5300,
            channelId = BackgroundNotificationChannel.PRIVATE_IM.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
        )

        // 1. Flush report with failedIds and expiredIds posts disconnected alerts.
        val failedReply = baseReply.copy(replyText = "Failed on flush", notificationId = 5301)
        val staleScopeReply = baseReply.copy(replyText = "Wrong grid", notificationId = 5302)
        manager.onDirectReplyQueued(baseReply, senderName = "You", timestampMs = nowMs, clientId = "exp-1")
        manager.onDirectReplyQueued(failedReply, senderName = "You", timestampMs = nowMs, clientId = "fail-1")
        manager.onDirectReplyQueued(staleScopeReply, senderName = "You", timestampMs = nowMs, clientId = "scope-1")

        manager.onOutboundChatFlushed(
            OutboundChatFlushReport(
                failedIds = listOf("fail-1"),
                expiredIds = listOf("exp-1"),
                discardedScopeMismatchIds = listOf("scope-1"),
            ),
            timestampMs = nowMs + 5_000L,
        )
        assertEquals(0, manager.trackedQueuedReplyCount())
        assertEquals(listOf(failedReply, baseReply), poster.disconnectedFailures)
        assertEquals(listOf(staleScopeReply), poster.staleSessionFailures)

        // 2. Scheduled TTL pruning alerts the user without waiting for reconnect.
        val prunedReply = baseReply.copy(replyText = "Pruned by timer", notificationId = 5303)
        manager.onDirectReplyQueued(prunedReply, senderName = "You", timestampMs = nowMs, clientId = "prune-1")
        manager.onQueuedDirectRepliesExpired(listOf("prune-1"))
        assertEquals(0, manager.trackedQueuedReplyCount())
        assertEquals(listOf(failedReply, baseReply, prunedReply), poster.disconnectedFailures)

        // 3. Terminal disconnect / kick / MFA / exhaustion drain posts alerts AFTER cleanup.
        val drainedReply = baseReply.copy(replyText = "Terminal drain", notificationId = 5304)
        manager.onDirectReplyQueued(drainedReply, senderName = "You", timestampMs = nowMs, clientId = "drain-1")
        var cleanupRan = false
        var alertsBeforeCleanup = -1
        manager.failTrackedDirectRepliesAfter(listOf("drain-1")) {
            cleanupRan = true
            alertsBeforeCleanup = poster.disconnectedFailures.size
            manager.cancelAllBackgroundNotifications()
        }
        assertTrue(cleanupRan)
        assertEquals(3, alertsBeforeCleanup)
        assertEquals(4, poster.disconnectedFailures.size)
        assertEquals(drainedReply, poster.disconnectedFailures.last())
        assertEquals(0, manager.trackedQueuedReplyCount())
    }

    @Test
    fun managerCancelsTrackedReplyCleanlyWhenCancelledInChatScreen() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val session = ViewerSession(UrlConnectionHttp(), scope)
        val poster = DirectReplyRecordingPoster()

        val manager = BackgroundNotificationManager(
            session = session,
            scope = scope,
            appInForeground = MutableStateFlow(false),
            notifyPrivateIm = MutableStateFlow(true),
            notifyGroupChat = MutableStateFlow(true),
            notifyLocalChat = MutableStateFlow(false),
            notifyWorldAlerts = MutableStateFlow(true),
            poster = poster,
            clock = { 5_000L },
        )
        manager.start()

        val peerId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        manager.onIncomingChatEntry(
            ChatEntry(1L, ChatKind.IM, peerId, "Alice", "Hey!", 1, sessionId, false, 4_000L),
        )
        val reply = DirectReplyRequest(
            target = DirectReplyTarget.PrivateIm(peerId, sessionId, "Alice"),
            replyText = "Cancel me in ChatScreen",
            notificationId = 5400,
            channelId = BackgroundNotificationChannel.PRIVATE_IM.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
        )
        manager.onDirectReplyQueued(reply, senderName = "You", timestampMs = 5_000L, clientId = "cancel-1")
        assertEquals(1, manager.trackedQueuedReplyCount())

        // User taps cancel in ChatScreen -> removes pending tracking and queued line cleanly.
        manager.onQueuedDirectReplyCancelled("cancel-1")
        assertEquals(0, manager.trackedQueuedReplyCount())
        assertTrue(poster.disconnectedFailures.isEmpty())

        // Subsequent terminal drain must not produce a false failure alert for the cancelled item.
        manager.failTrackedDirectRepliesAfter(listOf("cancel-1")) {}
        assertTrue(poster.disconnectedFailures.isEmpty())
        val snapshot = poster.postedConversations.values.first { it.title == "Alice" }
        assertEquals(1, snapshot.messages.size)
        assertEquals("Hey!", snapshot.messages[0].text)
    }

    @Test
    fun managerClearsTrackedRepliesSilentlyOnExplicitLogout() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val session = ViewerSession(UrlConnectionHttp(), scope)
        val poster = DirectReplyRecordingPoster()
        val sessionState = MutableStateFlow(ConnectionState.RECONNECTING)

        val manager = BackgroundNotificationManager(
            session = session,
            scope = scope,
            appInForeground = MutableStateFlow(false),
            notifyPrivateIm = MutableStateFlow(true),
            notifyGroupChat = MutableStateFlow(true),
            notifyLocalChat = MutableStateFlow(false),
            notifyWorldAlerts = MutableStateFlow(true),
            poster = poster,
            clock = { 1_000L },
            sessionStateFlow = sessionState,
        )
        manager.start()

        val peerId = UUID.randomUUID()
        val logoutReply = DirectReplyRequest(
            target = DirectReplyTarget.PrivateIm(peerId, null, "Alice"),
            replyText = "Never alert after logout",
            notificationId = 5600,
            channelId = BackgroundNotificationChannel.PRIVATE_IM.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
        )
        manager.onDirectReplyQueued(logoutReply, senderName = "You", timestampMs = 1_000L, clientId = "logout-1")
        assertEquals(1, manager.trackedQueuedReplyCount())

        // Explicit logout cancels notifications and clears tracked replies silently (no error alerts).
        manager.cancelAllBackgroundNotifications(clearPendingReplies = true)
        assertEquals(0, manager.trackedQueuedReplyCount())
        assertTrue(poster.disconnectedFailures.isEmpty())

        // LOGGING_OUT state also clears any tracked reply silently without posting error alerts.
        manager.onDirectReplyQueued(logoutReply, senderName = "You", timestampMs = 1_000L, clientId = "logout-2")
        sessionState.value = ConnectionState.LOGGING_OUT
        assertEquals(0, manager.trackedQueuedReplyCount())
        assertTrue(poster.disconnectedFailures.isEmpty())
    }

    // --- 7. Reconnect Outbound Queueing for Notification Direct Replies ---

    @Test
    fun dispatcherQueuesPrivateImAndGroupRepliesWhileReconnectingAndPostsQueuedConfirmation() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val session = ViewerSession(UrlConnectionHttp(), scope)
        val poster = DirectReplyRecordingPoster()
        val manager = BackgroundNotificationManager(
            session = session,
            scope = scope,
            appInForeground = MutableStateFlow(false),
            notifyPrivateIm = MutableStateFlow(true),
            notifyGroupChat = MutableStateFlow(true),
            notifyLocalChat = MutableStateFlow(false),
            notifyWorldAlerts = MutableStateFlow(true),
            poster = poster,
            clock = { 5_000L },
        )
        val queue = app.linkpoint.core.OutboundChatQueue(maxItems = 2, clock = { 5_000L })

        val peerId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        val markedImReads = mutableListOf<Pair<UUID, UUID?>>()
        val markedGroupReads = mutableListOf<UUID>()
        val disconnected = mutableListOf<DirectReplyRequest>()

        manager.onIncomingChatEntry(
            entry = ChatEntry(1L, ChatKind.IM, peerId, "Alice", "Walking out of Wi-Fi?", 1, sessionId, false, 1000L),
        )
        val aliceNotifId = poster.postedConversations.values.first { it.title == "Alice" }.notificationId

        val dispatcher = ChatDirectReplyDispatcher(
            isConnected = { false },
            resolvePeerIdForSession = { sid -> if (sid == sessionId) peerId else null },
            sendPrivateIm = { _, _, _ -> throw AssertionError("Must not send directly while reconnecting") },
            sendGroupChat = { _, _ -> throw AssertionError("Must not send directly while reconnecting") },
            onReplySent = { throw AssertionError("Must not mark sent while reconnecting") },
            onReplyDisconnected = { disconnected += it },
            markImRead = { pid, sid -> markedImReads += pid to sid },
            markGroupRead = { gid -> markedGroupReads += gid },
            canQueueWhileReconnecting = { true },
            enqueuePrivateIm = { pid, text, name, sid ->
                queue.enqueue(app.linkpoint.core.OutboundChatTarget.PrivateIm(pid, name, sid), text)?.clientId
            },
            enqueueGroupChat = { gid, text, name ->
                queue.enqueue(app.linkpoint.core.OutboundChatTarget.GroupChat(gid, name), text)?.clientId
            },
            onReplyQueued = { req, queuedId ->
                manager.onDirectReplyQueued(req, senderName = "You", timestampMs = 5_000L, clientId = queuedId)
            },
        )

        val imRequest = DirectReplyRequest(
            target = DirectReplyTarget.PrivateIm(peerId = peerId, sessionId = sessionId, peerName = "Alice"),
            replyText = "On 5G in a sec!",
            notificationId = aliceNotifId,
            channelId = BackgroundNotificationChannel.PRIVATE_IM.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
        )
        val imOutcome = dispatcher.dispatch(imRequest)
        assertTrue(imOutcome is DirectReplyOutcome.Queued)
        assertEquals(listOf(peerId to sessionId), markedImReads)
        assertEquals(1, poster.queuedUpdates.size)
        assertEquals(imRequest, poster.queuedUpdates[0].first)
        assertNull(poster.latestSummary)

        val groupRequest = DirectReplyRequest(
            target = DirectReplyTarget.GroupChat(groupId = groupId, groupName = "Builders"),
            replyText = "Still here!",
            notificationId = 4500,
            channelId = BackgroundNotificationChannel.GROUP_CHAT.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
        )
        val groupOutcome = dispatcher.dispatch(groupRequest)
        assertTrue(groupOutcome is DirectReplyOutcome.Queued)
        assertEquals(listOf(groupId), markedGroupReads)
        assertEquals(2, queue.pendingMessages.value.size)

        // Third reply exceeds maxItems=2 -> falls back to Disconnected cleanly.
        val overflowRequest = DirectReplyRequest(
            target = DirectReplyTarget.GroupChat(groupId = groupId, groupName = "Builders"),
            replyText = "Overflow message",
            notificationId = 4501,
            channelId = BackgroundNotificationChannel.GROUP_CHAT.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
        )
        assertEquals(DirectReplyOutcome.Disconnected(overflowRequest), dispatcher.dispatch(overflowRequest))
        assertEquals(listOf(overflowRequest), disconnected)
    }

    @Test
    fun parseExtrasDoesNotFallBackToUnversionedChannelIdsAndTargetMapsToNotificationChannel() {
        val peerId = UUID.randomUUID()
        val groupId = UUID.randomUUID()

        val parsedIm = ChatDirectReply.parseExtras(
            targetType = ChatDirectReply.TYPE_PRIVATE_IM,
            peerId = peerId.toString(),
            sessionId = null,
            groupId = null,
            conversationTitle = "Alice",
            notificationId = 2100,
            channelId = null,
            groupKey = null,
            rawReplyText = "Hello",
        )
        assertNotNull(parsedIm)
        assertEquals("", parsedIm!!.channelId)
        assertEquals(BackgroundNotificationChannel.PRIVATE_IM, parsedIm.target.toNotificationChannel())

        val parsedGroup = ChatDirectReply.parseExtras(
            targetType = ChatDirectReply.TYPE_GROUP_CHAT,
            peerId = null,
            sessionId = null,
            groupId = groupId.toString(),
            conversationTitle = "Builders",
            notificationId = 2101,
            channelId = "   ",
            groupKey = null,
            rawReplyText = "Hey group",
        )
        assertNotNull(parsedGroup)
        assertEquals("", parsedGroup!!.channelId)
        assertEquals(BackgroundNotificationChannel.GROUP_CHAT, parsedGroup.target.toNotificationChannel())
    }

    // --- 7. Session-Scoped Direct Replies (Grid & Account Isolation) ---

    @Test
    fun extrasRoundTripPreservesNormalizedGridKeyAndAccountId() {
        val peerId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val accountId = UUID.randomUUID()
        val target = DirectReplyTarget.PrivateIm(peerId, sessionId, "Alice")

        val extras = ChatDirectReply.toExtrasMap(
            target = target,
            notificationId = 2200,
            channelId = BackgroundNotificationChannel.PRIVATE_IM.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
            gridKey = "  AGNI ",
            accountId = accountId,
        )
        assertEquals("agni", extras[ChatDirectReply.EXTRA_GRID_KEY])
        assertEquals(accountId.toString(), extras[ChatDirectReply.EXTRA_ACCOUNT_ID])

        val parsed = ChatDirectReply.parseExtras(
            targetType = extras[ChatDirectReply.EXTRA_TARGET_TYPE] as? String,
            peerId = extras[ChatDirectReply.EXTRA_PEER_ID] as? String,
            sessionId = extras[ChatDirectReply.EXTRA_SESSION_ID] as? String,
            groupId = extras[ChatDirectReply.EXTRA_GROUP_ID] as? String,
            conversationTitle = extras[ChatDirectReply.EXTRA_CONVERSATION_TITLE] as? String,
            notificationId = extras[ChatDirectReply.EXTRA_NOTIFICATION_ID] as Int,
            channelId = extras[ChatDirectReply.EXTRA_CHANNEL_ID] as? String,
            groupKey = extras[ChatDirectReply.EXTRA_GROUP_KEY] as? String,
            rawReplyText = "Hello!",
            gridKey = extras[ChatDirectReply.EXTRA_GRID_KEY] as? String,
            accountId = extras[ChatDirectReply.EXTRA_ACCOUNT_ID] as? String,
        )
        assertNotNull(parsed)
        assertEquals("agni", parsed!!.gridKey)
        assertEquals(accountId, parsed.accountId)
        assertEquals(DirectReplySessionScope("agni", accountId), parsed.sessionScope)
    }

    @Test
    fun dispatcherRejectsCrossGridCrossAccountAndUnscopedRepliesWithoutSendingOrQueueing() {
        val peerId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        val accountA = UUID.randomUUID()
        val accountB = UUID.randomUUID()

        var connected = true
        var canQueue = false
        var activeScope: DirectReplySessionScope? = DirectReplySessionScope("aditi", accountB)
        val sentIms = mutableListOf<String>()
        val sentGroups = mutableListOf<String>()
        val queuedIms = mutableListOf<String>()
        val queuedGroups = mutableListOf<String>()
        val markedRead = mutableListOf<UUID>()
        val staleCallbacks = mutableListOf<DirectReplyRequest>()

        val dispatcher = ChatDirectReplyDispatcher(
            isConnected = { connected },
            resolvePeerIdForSession = { peerId },
            sendPrivateIm = { _, text, _ -> sentIms += text },
            sendGroupChat = { _, text -> sentGroups += text },
            onReplySent = { throw AssertionError("Stale reply must never report Sent") },
            onReplyDisconnected = { throw AssertionError("Active stale reply should invoke stale callback") },
            markImRead = { pid, _ -> markedRead += pid },
            markGroupRead = { gid -> markedRead += gid },
            canQueueWhileReconnecting = { canQueue },
            enqueuePrivateIm = { _, text, _, _ ->
                queuedIms += text
                "queued-im"
            },
            enqueueGroupChat = { _, text, _ ->
                queuedGroups += text
                "queued-group"
            },
            onReplyQueued = { _, _ -> throw AssertionError("Stale reply must never report Queued") },
            activeSessionScope = { activeScope },
            onReplyStaleSession = { staleCallbacks += it },
        )

        // 1. Cross-grid reply while connected to Grid B
        val crossGridRequest = DirectReplyRequest(
            target = DirectReplyTarget.PrivateIm(peerId, peerId, "Alice"),
            replyText = "Still on Grid A?",
            notificationId = 4600,
            channelId = BackgroundNotificationChannel.PRIVATE_IM.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
            gridKey = "agni",
            accountId = accountB,
        )
        assertEquals(DirectReplyOutcome.StaleSession(crossGridRequest), dispatcher.dispatch(crossGridRequest))

        // 2. Cross-account reply on the same grid while connected
        val crossAccountRequest = DirectReplyRequest(
            target = DirectReplyTarget.GroupChat(groupId, "Builders"),
            replyText = "Wrong account",
            notificationId = 4601,
            channelId = BackgroundNotificationChannel.GROUP_CHAT.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
            gridKey = "aditi",
            accountId = accountA,
        )
        assertEquals(DirectReplyOutcome.StaleSession(crossAccountRequest), dispatcher.dispatch(crossAccountRequest))

        // 3. Legacy broadcast missing grid/account scope while connected
        val legacyUnscopedRequest = DirectReplyRequest(
            target = DirectReplyTarget.PrivateIm(peerId, peerId, "Alice"),
            replyText = "Legacy broadcast",
            notificationId = 4602,
            channelId = BackgroundNotificationChannel.PRIVATE_IM.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
        )
        assertEquals(DirectReplyOutcome.StaleSession(legacyUnscopedRequest), dispatcher.dispatch(legacyUnscopedRequest))

        // 4. Cross-grid reply while reconnecting on Grid B must NOT enqueue
        connected = false
        canQueue = true
        assertEquals(DirectReplyOutcome.StaleSession(crossGridRequest), dispatcher.dispatch(crossGridRequest))

        // 5. Unverifiable live scope while reconnecting must NOT enqueue
        activeScope = null
        val matchingGridRequest = DirectReplyRequest(
            target = DirectReplyTarget.GroupChat(groupId, "Builders"),
            replyText = "Cannot verify session",
            notificationId = 4603,
            channelId = BackgroundNotificationChannel.GROUP_CHAT.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
            gridKey = "aditi",
            accountId = accountB,
        )
        assertEquals(DirectReplyOutcome.StaleSession(matchingGridRequest), dispatcher.dispatch(matchingGridRequest))

        assertTrue(sentIms.isEmpty())
        assertTrue(sentGroups.isEmpty())
        assertTrue(queuedIms.isEmpty())
        assertTrue(queuedGroups.isEmpty())
        assertTrue(markedRead.isEmpty())
        assertEquals(5, staleCallbacks.size)
    }

    @Test
    fun dispatcherAllowsMatchingNormalizedScopeForSendAndReconnectQueueing() {
        val peerId = UUID.randomUUID()
        val accountId = UUID.randomUUID()
        var connected = true
        var canQueue = false
        val sentIms = mutableListOf<String>()
        val queuedIms = mutableListOf<String>()

        val dispatcher = ChatDirectReplyDispatcher(
            isConnected = { connected },
            resolvePeerIdForSession = { peerId },
            sendPrivateIm = { _, text, _ -> sentIms += text },
            sendGroupChat = { _, _ -> },
            onReplySent = {},
            onReplyDisconnected = { throw AssertionError("Matching scope should not disconnect") },
            canQueueWhileReconnecting = { canQueue },
            enqueuePrivateIm = { _, text, _, _ ->
                queuedIms += text
                "q-1"
            },
            onReplyQueued = { _, _ -> },
            activeSessionScope = { DirectReplySessionScope("  AGNI ", accountId) },
            onReplyStaleSession = { throw AssertionError("Matching scope must not trigger stale session") },
        )

        val request = DirectReplyRequest(
            target = DirectReplyTarget.PrivateIm(peerId, peerId, "Alice"),
            replyText = "Same grid reply",
            notificationId = 4700,
            channelId = BackgroundNotificationChannel.PRIVATE_IM.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
            gridKey = "agni",
            accountId = accountId,
        )
        assertEquals(DirectReplyOutcome.Sent(request), dispatcher.dispatch(request))
        assertEquals(listOf("Same grid reply"), sentIms)

        connected = false
        canQueue = true
        val queuedRequest = request.copy(replyText = "Queued while reconnecting")
        assertEquals(DirectReplyOutcome.Queued(queuedRequest, "q-1"), dispatcher.dispatch(queuedRequest))
        assertEquals(listOf("Queued while reconnecting"), queuedIms)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class ChatDirectReplyReconnectBehaviorTest {

    private fun createHost(name: String): ViewerHost {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences("direct_reply_reconnect_${name}_${UUID.randomUUID()}", Context.MODE_PRIVATE)
        val _ = sp.edit().clear().commit()
        return ViewerHost(app, Prefs(sp, DeviceTierDefaults.STANDARD))
    }

    @Suppress("UNCHECKED_CAST")
    private fun sessionStateFlow(host: ViewerHost): MutableStateFlow<ConnectionState> {
        val field = host.session.javaClass.getDeclaredField("_state").apply { isAccessible = true }
        return field.get(host.session) as MutableStateFlow<ConnectionState>
    }

    private fun setAgentId(host: ViewerHost, agentId: UUID?) {
        host.session.javaClass.getDeclaredField("agentIdBacking").apply {
            isAccessible = true
            set(host.session, agentId)
        }
    }

    @Test
    fun dispatcherQueuesMatchingDirectRepliesViaViewerHostDuringAutoReconnectAndRejectsAfterSnapshotClear() = runBlocking {
        val host = createHost("live_host_direct_reply")
        val agentId = UUID.randomUUID()
        val otherAgentId = UUID.randomUUID()
        val peerId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        val queuedCallbacks = mutableListOf<Pair<DirectReplyRequest, String>>()
        val staleCallbacks = mutableListOf<DirectReplyRequest>()
        try {
            host.prefs.gridKey = "agni"
            setAgentId(host, agentId)
            sessionStateFlow(host).value = ConnectionState.CONNECTED

            // Transient disconnect preserves reconnectSnapshot while clearing selfId.
            host.session.cancelConnection(preserveReconnectState = true)
            sessionStateFlow(host).value = ConnectionState.RECONNECTING
            assertNull(host.session.selfId)
            assertEquals(agentId, host.session.retainedReconnectAgentId)

            val dispatcher = ChatDirectReplyDispatcher(
                isConnected = { host.session.state.value == ConnectionState.CONNECTED },
                resolvePeerIdForSession = { peerId },
                sendPrivateIm = { _, _, _ -> throw AssertionError("Must not send directly while reconnecting") },
                sendGroupChat = { _, _ -> throw AssertionError("Must not send directly while reconnecting") },
                onReplySent = { throw AssertionError("Must not mark sent while reconnecting") },
                onReplyDisconnected = { throw AssertionError("Matching reconnect reply must queue, not disconnect") },
                canQueueWhileReconnecting = { host.canQueueOutboundChat() },
                enqueuePrivateIm = { pid, text, name, sid ->
                    host.enqueuePrivateIm(peerId = pid, text = text, peerName = name, sessionId = sid)?.clientId
                },
                enqueueGroupChat = { gid, text, name ->
                    host.enqueueGroupChat(groupId = gid, text = text, groupName = name)?.clientId
                },
                onReplyQueued = { req, queuedId -> queuedCallbacks += req to queuedId },
                activeSessionScope = { host.activeDirectReplySessionScope() },
                onReplyStaleSession = { staleCallbacks += it },
            )

            val imRequest = DirectReplyRequest(
                target = DirectReplyTarget.PrivateIm(peerId = peerId, sessionId = peerId, peerName = "Alice"),
                replyText = "On my way!",
                notificationId = 5100,
                channelId = BackgroundNotificationChannel.PRIVATE_IM.channelId,
                groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
                gridKey = "agni",
                accountId = agentId,
            )
            val imOutcome = dispatcher.dispatch(imRequest)
            assertTrue("Expected IM reply to queue during reconnect, got $imOutcome", imOutcome is DirectReplyOutcome.Queued)

            val groupRequest = DirectReplyRequest(
                target = DirectReplyTarget.GroupChat(groupId = groupId, groupName = "Builders"),
                replyText = "Be right back",
                notificationId = 5101,
                channelId = BackgroundNotificationChannel.GROUP_CHAT.channelId,
                groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
                gridKey = "agni",
                accountId = agentId,
            )
            val groupOutcome = dispatcher.dispatch(groupRequest)
            assertTrue("Expected group reply to queue during reconnect, got $groupOutcome", groupOutcome is DirectReplyOutcome.Queued)
            assertEquals(2, queuedCallbacks.size)
            assertEquals(2, host.outboundChatQueue.pendingMessages.value.size)
            assertTrue(staleCallbacks.isEmpty())

            // Mismatched account notification is still rejected as stale during reconnect.
            val wrongAccountRequest = imRequest.copy(accountId = otherAgentId, replyText = "Wrong account")
            assertEquals(DirectReplyOutcome.StaleSession(wrongAccountRequest), dispatcher.dispatch(wrongAccountRequest))

            // Once reconnect snapshot is cleared, previously matching replies are rejected as stale.
            host.session.clearReconnectSnapshot()
            val afterClearRequest = imRequest.copy(replyText = "After snapshot clear")
            assertEquals(DirectReplyOutcome.StaleSession(afterClearRequest), dispatcher.dispatch(afterClearRequest))
            assertEquals(2, staleCallbacks.size)
            assertEquals(2, host.outboundChatQueue.pendingMessages.value.size)
        } finally {
            host.scope.cancel()
        }
    }

    @Test
    fun conferenceDirectReplyExtrasRoundTripAndDispatcherSendQueueStaleAndEndedPaths() {
        val confId = UUID.randomUUID()
        val accountId = UUID.randomUUID()
        val otherAccountId = UUID.randomUUID()
        val confTarget = DirectReplyTarget.ConferenceChat(sessionId = confId, conferenceTitle = "Design Review")
        val notifId = 5200

        // 1. Extras round-trip and request code determinism
        val extras = ChatDirectReply.toExtrasMap(
            target = confTarget,
            notificationId = notifId,
            channelId = BackgroundNotificationChannel.PRIVATE_IM.channelId,
            groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
            gridKey = "agni",
            accountId = accountId,
        )
        val parsed = ChatDirectReply.parseExtras(
            targetType = extras[ChatDirectReply.EXTRA_TARGET_TYPE] as? String,
            peerId = extras[ChatDirectReply.EXTRA_PEER_ID] as? String,
            sessionId = extras[ChatDirectReply.EXTRA_SESSION_ID] as? String,
            groupId = extras[ChatDirectReply.EXTRA_GROUP_ID] as? String,
            conversationTitle = extras[ChatDirectReply.EXTRA_CONVERSATION_TITLE] as? String,
            notificationId = extras[ChatDirectReply.EXTRA_NOTIFICATION_ID] as Int,
            channelId = extras[ChatDirectReply.EXTRA_CHANNEL_ID] as? String,
            groupKey = extras[ChatDirectReply.EXTRA_GROUP_KEY] as? String,
            rawReplyText = "  Count me in! ",
            gridKey = extras[ChatDirectReply.EXTRA_GRID_KEY] as? String,
            accountId = extras[ChatDirectReply.EXTRA_ACCOUNT_ID] as? String,
        )
        assertNotNull(parsed)
        assertEquals(confTarget, parsed!!.target)
        assertEquals("Count me in!", parsed.replyText)
        assertEquals(notifId, parsed.notificationId)
        assertEquals(BackgroundNotificationManager.conferenceChatKey(confId), confTarget.toConversationKey())
        assertEquals(NotificationDestination.CONFERENCE_CHAT, confTarget.toDeepLink().destination)
        assertEquals(confId, confTarget.toDeepLink().targetId)
        assertNotEquals(
            ChatDirectReply.requestCodeFor(confTarget, notifId),
            ChatDirectReply.markAsReadRequestCodeFor(confTarget, notifId),
        )
        // Missing/invalid sessionId must return null
        assertNull(
            ChatDirectReply.parseExtras(
                targetType = ChatDirectReply.TYPE_CONFERENCE_CHAT,
                peerId = null,
                sessionId = "not-a-uuid",
                groupId = null,
                conversationTitle = "Design Review",
                notificationId = notifId,
                channelId = BackgroundNotificationChannel.PRIVATE_IM.channelId,
                groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
                rawReplyText = "Hello",
            ),
        )

        // 2. Dispatcher connected send + mark read
        var connected = true
        var conferenceActive = true
        var canQueue = false
        val sentConfs = mutableListOf<Pair<UUID, String>>()
        val markedConfReads = mutableListOf<UUID>()
        val queuedConfs = mutableListOf<Triple<UUID, String, String?>>()
        val sentCallbacks = mutableListOf<DirectReplyRequest>()
        val queuedCallbacks = mutableListOf<Pair<DirectReplyRequest, String>>()
        val disconnectedCallbacks = mutableListOf<DirectReplyRequest>()
        val staleCallbacks = mutableListOf<DirectReplyRequest>()
        val dispatcher = ChatDirectReplyDispatcher(
            isConnected = { connected },
            resolvePeerIdForSession = { null },
            sendPrivateIm = { _, _, _ -> throw AssertionError("Unexpected IM send") },
            sendGroupChat = { _, _ -> throw AssertionError("Unexpected group send") },
            sendConferenceChat = { sid, text -> sentConfs += sid to text },
            isConferenceSessionActive = { sid -> conferenceActive && sid == confId },
            markConferenceRead = { sid -> markedConfReads += sid },
            canQueueWhileReconnecting = { canQueue },
            enqueueConferenceChat = { sid, text, title ->
                queuedConfs += Triple(sid, text, title)
                "queued-conf-1"
            },
            onReplySent = { sentCallbacks += it },
            onReplyQueued = { req, id -> queuedCallbacks += req to id },
            onReplyDisconnected = { disconnectedCallbacks += it },
            activeSessionScope = { DirectReplySessionScope("agni", accountId) },
            onReplyStaleSession = { staleCallbacks += it },
        )

        val sentOutcome = dispatcher.dispatch(parsed)
        assertEquals(DirectReplyOutcome.Sent(parsed), sentOutcome)
        assertEquals(listOf(confId to "Count me in!"), sentConfs)
        assertEquals(listOf(confId), markedConfReads)
        assertEquals(1, sentCallbacks.size)

        // 3. Connected but conference session ended -> fails cleanly as Disconnected without sending
        conferenceActive = false
        val endedOutcome = dispatcher.dispatch(parsed)
        assertEquals(DirectReplyOutcome.Disconnected(parsed), endedOutcome)
        assertEquals(1, sentConfs.size)
        assertEquals(1, disconnectedCallbacks.size)

        // 4. Reconnecting -> enqueues conference reply and marks read
        connected = false
        canQueue = true
        val queuedOutcome = dispatcher.dispatch(parsed)
        assertEquals(DirectReplyOutcome.Queued(parsed, "queued-conf-1"), queuedOutcome)
        assertEquals(listOf(Triple(confId, "Count me in!", "Design Review")), queuedConfs)
        assertEquals(2, markedConfReads.size)
        assertEquals(1, queuedCallbacks.size)

        // 5. Stale session scope -> rejected as StaleSession
        val staleReq = parsed.copy(accountId = otherAccountId)
        val staleOutcome = dispatcher.dispatch(staleReq)
        assertEquals(DirectReplyOutcome.StaleSession(staleReq), staleOutcome)
        assertEquals(1, staleCallbacks.size)

        // 6. Mark-as-read broadcast parses and dispatches to markConferenceRead
        val parsedMarkRead = ChatDirectReply.parseMarkAsReadExtras(
            targetType = extras[ChatDirectReply.EXTRA_TARGET_TYPE] as? String,
            peerId = extras[ChatDirectReply.EXTRA_PEER_ID] as? String,
            sessionId = extras[ChatDirectReply.EXTRA_SESSION_ID] as? String,
            groupId = extras[ChatDirectReply.EXTRA_GROUP_ID] as? String,
            conversationTitle = extras[ChatDirectReply.EXTRA_CONVERSATION_TITLE] as? String,
            notificationId = extras[ChatDirectReply.EXTRA_NOTIFICATION_ID] as Int,
            channelId = extras[ChatDirectReply.EXTRA_CHANNEL_ID] as? String,
            groupKey = extras[ChatDirectReply.EXTRA_GROUP_KEY] as? String,
            gridKey = extras[ChatDirectReply.EXTRA_GRID_KEY] as? String,
            accountId = extras[ChatDirectReply.EXTRA_ACCOUNT_ID] as? String,
        )
        assertNotNull(parsedMarkRead)
        assertEquals(MarkAsReadOutcome.MarkedRead(parsedMarkRead!!), dispatcher.dispatchMarkAsRead(parsedMarkRead))
        assertEquals(3, markedConfReads.size)
    }
}
