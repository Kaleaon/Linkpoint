package app.linkpoint.viewer.notifications

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import app.linkpoint.core.ChatSessionScope
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.Messages
import app.linkpoint.viewer.AndroidBackgroundNotificationPoster
import app.linkpoint.viewer.BackgroundNotificationChannel
import app.linkpoint.viewer.BackgroundNotificationChannelConfig
import app.linkpoint.viewer.BackgroundNotificationManager
import app.linkpoint.viewer.LinkpointApp
import app.linkpoint.viewer.LocalizedContextProvider
import app.linkpoint.viewer.NotificationDeepLink
import app.linkpoint.viewer.NotificationDestination
import app.linkpoint.viewer.R
import app.linkpoint.viewer.data.Prefs
import java.util.UUID

/** Typed conversation destination for an inline direct-reply notification action. */
sealed interface DirectReplyTarget {
    val conversationTitle: String

    fun resolveConversationTitle(
        residentFallback: String = "Resident",
        groupFallback: String = "Group",
    ): String = when (this) {
        is PrivateIm -> peerName.ifBlank { residentFallback }
        is GroupChat -> groupName.ifBlank { groupFallback }
    }

    fun resolveConversationTitle(context: Context): String {
        val localized = LocalizedContextProvider.wrap(context)
        return resolveConversationTitle(
            residentFallback = localized.getString(R.string.notif_fallback_resident),
            groupFallback = localized.getString(R.string.notif_fallback_group),
        )
    }

    data class PrivateIm(
        val peerId: UUID?,
        val sessionId: UUID?,
        val peerName: String,
    ) : DirectReplyTarget {
        override val conversationTitle: String
            get() = resolveConversationTitle()
    }

    data class GroupChat(
        val groupId: UUID,
        val groupName: String,
    ) : DirectReplyTarget {
        override val conversationTitle: String
            get() = resolveConversationTitle()
    }

    fun toDeepLink(reconnect: Boolean = false): NotificationDeepLink = when (this) {
        is PrivateIm -> NotificationDeepLink(
            destination = NotificationDestination.PRIVATE_IM,
            targetId = peerId ?: sessionId,
            displayName = conversationTitle,
            reconnect = reconnect,
        )

        is GroupChat -> NotificationDeepLink(
            destination = NotificationDestination.GROUP_CHAT,
            targetId = groupId,
            displayName = conversationTitle,
            reconnect = reconnect,
        )
    }

    fun toConversationKey(): String? = when (this) {
        is PrivateIm -> {
            val targetId = peerId ?: sessionId ?: return null
            BackgroundNotificationManager.privateImKey(targetId)
        }

        is GroupChat -> BackgroundNotificationManager.groupChatKey(groupId)
    }

    fun toNotificationChannel(): BackgroundNotificationChannel = when (this) {
        is PrivateIm -> BackgroundNotificationChannel.PRIVATE_IM
        is GroupChat -> BackgroundNotificationChannel.GROUP_CHAT
    }
}

/** Pure-Kotlin session scope (normalized grid key + account UUID) for direct-reply verification. */
typealias DirectReplySessionScope = ChatSessionScope

/**
 * Parsed inline direct-reply request extracted from a notification broadcast [Intent].
 *
 * [channelId] is informational metadata captured when the notification was posted; posting a
 * direct-reply update or disconnect alert always resolves the live active versioned channel ID
 * from [target].
 */
data class DirectReplyRequest(
    val target: DirectReplyTarget,
    val replyText: String,
    val notificationId: Int,
    val channelId: String,
    val groupKey: String,
    val gridKey: String? = null,
    val accountId: UUID? = null,
) {
    val sessionScope: DirectReplySessionScope?
        get() = DirectReplySessionScope.ofOrNull(gridKey, accountId)
}

/** Outcome of dispatching a [DirectReplyRequest]. */
sealed interface DirectReplyOutcome {
    data class Sent(val request: DirectReplyRequest) : DirectReplyOutcome
    data class Queued(val request: DirectReplyRequest, val clientId: String = "") : DirectReplyOutcome
    data class Disconnected(val request: DirectReplyRequest) : DirectReplyOutcome
    data class StaleSession(val request: DirectReplyRequest) : DirectReplyOutcome
    data object Ignored : DirectReplyOutcome
}

/**
 * Contract and builders for Android `RemoteInput` inline direct-reply actions on 1-on-1 IM and
 * group chat notifications.
 */
object ChatDirectReply {
    const val KEY_TEXT_REPLY = "key_direct_reply_text"
    const val ACTION_DIRECT_REPLY = "app.linkpoint.viewer.action.CHAT_DIRECT_REPLY"

    const val EXTRA_TARGET_TYPE = "linkpoint_direct_reply_target_type"
    const val EXTRA_PEER_ID = "linkpoint_direct_reply_peer_id"
    const val EXTRA_SESSION_ID = "linkpoint_direct_reply_session_id"
    const val EXTRA_GROUP_ID = "linkpoint_direct_reply_group_id"
    const val EXTRA_CONVERSATION_TITLE = "linkpoint_direct_reply_title"
    const val EXTRA_NOTIFICATION_ID = "linkpoint_direct_reply_notification_id"
    const val EXTRA_CHANNEL_ID = "linkpoint_direct_reply_channel_id"
    const val EXTRA_GROUP_KEY = "linkpoint_direct_reply_group_key"
    const val EXTRA_GRID_KEY = "linkpoint_direct_reply_grid_key"
    const val EXTRA_ACCOUNT_ID = "linkpoint_direct_reply_account_id"

    const val TYPE_PRIVATE_IM = "private_im"
    const val TYPE_GROUP_CHAT = "group_chat"

    private const val REQUEST_CODE_OFFSET = 200_000
    private const val REQUEST_CODE_SPAN = 100_000

    /**
     * Returns the required `PendingIntent` flags for a `RemoteInput` action at [sdkInt]:
     * `FLAG_UPDATE_CURRENT | FLAG_MUTABLE` on API 31+ (Android 12+) so the system can attach
     * inline reply results, and `FLAG_UPDATE_CURRENT` on API 26–30.
     */
    fun pendingIntentFlags(sdkInt: Int = Build.VERSION.SDK_INT): Int = if (sdkInt >= Build.VERSION_CODES.S) {
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
    } else {
        PendingIntent.FLAG_UPDATE_CURRENT
    }

    /** Deterministic positive request code distinct from conversation notification IDs. */
    fun requestCodeFor(target: DirectReplyTarget, notificationId: Int): Int {
        val key = when (target) {
            is DirectReplyTarget.PrivateIm -> "reply:im:${target.sessionId ?: target.peerId}:$notificationId"
            is DirectReplyTarget.GroupChat -> "reply:group:${target.groupId}:$notificationId"
        }
        return REQUEST_CODE_OFFSET + ((key.hashCode() and 0x7FFFFFFF) % REQUEST_CODE_SPAN)
    }

    /** Pure key-value extras map for JVM unit tests and explicit broadcast intent construction. */
    fun toExtrasMap(
        target: DirectReplyTarget,
        notificationId: Int,
        channelId: String,
        groupKey: String,
        gridKey: String? = null,
        accountId: UUID? = null,
    ): Map<String, Any> = buildMap {
        put(EXTRA_NOTIFICATION_ID, notificationId)
        put(EXTRA_CHANNEL_ID, channelId)
        put(EXTRA_GROUP_KEY, groupKey)
        DirectReplySessionScope.normalizeGridKey(gridKey)?.let { put(EXTRA_GRID_KEY, it) }
        accountId?.let { put(EXTRA_ACCOUNT_ID, it.toString()) }
        when (target) {
            is DirectReplyTarget.PrivateIm -> {
                put(EXTRA_TARGET_TYPE, TYPE_PRIVATE_IM)
                target.peerId?.let { put(EXTRA_PEER_ID, it.toString()) }
                target.sessionId?.let { put(EXTRA_SESSION_ID, it.toString()) }
                if (target.peerName.isNotBlank()) put(EXTRA_CONVERSATION_TITLE, target.peerName)
            }

            is DirectReplyTarget.GroupChat -> {
                put(EXTRA_TARGET_TYPE, TYPE_GROUP_CHAT)
                put(EXTRA_GROUP_ID, target.groupId.toString())
                if (target.groupName.isNotBlank()) put(EXTRA_CONVERSATION_TITLE, target.groupName)
            }
        }
    }

    /** Pure parser from raw intent extras + extracted reply text into a [DirectReplyRequest]. */
    fun parseExtras(
        targetType: String?,
        peerId: String?,
        sessionId: String?,
        groupId: String?,
        conversationTitle: String?,
        notificationId: Int,
        channelId: String?,
        groupKey: String?,
        rawReplyText: CharSequence?,
        gridKey: String? = null,
        accountId: String? = null,
    ): DirectReplyRequest? {
        val replyText = sanitizeReplyText(rawReplyText) ?: return null
        val target = when (targetType) {
            TYPE_PRIVATE_IM -> {
                val parsedPeer = parseUuidOrNull(peerId)
                val parsedSession = parseUuidOrNull(sessionId)
                if (parsedPeer == null && parsedSession == null) return null
                DirectReplyTarget.PrivateIm(
                    peerId = parsedPeer,
                    sessionId = parsedSession,
                    peerName = conversationTitle.orEmpty().trim(),
                )
            }

            TYPE_GROUP_CHAT -> {
                val parsedGroup = parseUuidOrNull(groupId) ?: return null
                DirectReplyTarget.GroupChat(
                    groupId = parsedGroup,
                    groupName = conversationTitle.orEmpty().trim(),
                )
            }

            else -> return null
        }
        val resolvedChannel = channelId?.trim().orEmpty()
        val resolvedGroupKey = groupKey?.takeIf { it.isNotBlank() }
            ?: BackgroundNotificationManager.GROUP_KEY_MESSAGES
        val resolvedNotifId = if (notificationId > 0) {
            notificationId
        } else {
            val convoKey = target.toConversationKey() ?: return null
            2_100 + ((convoKey.hashCode() and 0x7FFFFFFF) % 100_000)
        }
        return DirectReplyRequest(
            target = target,
            replyText = replyText,
            notificationId = resolvedNotifId,
            channelId = resolvedChannel,
            groupKey = resolvedGroupKey,
            gridKey = DirectReplySessionScope.normalizeGridKey(gridKey),
            accountId = parseUuidOrNull(accountId),
        )
    }

    /** Extracts and trims inline reply text from a `RemoteInput` results [Bundle]. */
    fun extractReplyText(remoteInputResults: Bundle?): String? = sanitizeReplyText(remoteInputResults?.getCharSequence(KEY_TEXT_REPLY))

    /** Extracts and trims inline reply text from an incoming broadcast [Intent]. */
    fun extractReplyText(intent: Intent?): String? {
        if (intent == null) return null
        return extractReplyText(RemoteInput.getResultsFromIntent(intent))
    }

    /** Parses an incoming direct-reply broadcast [Intent] into a [DirectReplyRequest]. */
    fun parseIntent(intent: Intent?): DirectReplyRequest? {
        if (intent == null || intent.action != ACTION_DIRECT_REPLY) return null
        return parseExtras(
            targetType = intent.getStringExtra(EXTRA_TARGET_TYPE),
            peerId = intent.getStringExtra(EXTRA_PEER_ID),
            sessionId = intent.getStringExtra(EXTRA_SESSION_ID),
            groupId = intent.getStringExtra(EXTRA_GROUP_ID),
            conversationTitle = intent.getStringExtra(EXTRA_CONVERSATION_TITLE),
            notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, -1),
            channelId = intent.getStringExtra(EXTRA_CHANNEL_ID),
            groupKey = intent.getStringExtra(EXTRA_GROUP_KEY),
            rawReplyText = extractReplyText(intent),
            gridKey = intent.getStringExtra(EXTRA_GRID_KEY),
            accountId = intent.getStringExtra(EXTRA_ACCOUNT_ID),
        )
    }

    /** Builds an explicit component [Intent] targeting [ChatDirectReplyReceiver] so the broadcast stays private. */
    fun createReplyIntent(
        context: Context,
        target: DirectReplyTarget,
        notificationId: Int,
        channelId: String,
        groupKey: String,
        gridKey: String? = null,
        accountId: UUID? = null,
    ): Intent {
        val intent = Intent(context, ChatDirectReplyReceiver::class.java).apply {
            action = ACTION_DIRECT_REPLY
        }
        for ((key, value) in toExtrasMap(target, notificationId, channelId, groupKey, gridKey, accountId)) {
            when (value) {
                is String -> intent.putExtra(key, value)
                is Int -> intent.putExtra(key, value)
            }
        }
        return intent
    }

    /** Builds the mutable (API 31+) broadcast [PendingIntent] required by Android `RemoteInput`. */
    fun createReplyPendingIntent(
        context: Context,
        target: DirectReplyTarget,
        notificationId: Int,
        channelId: String,
        groupKey: String,
        gridKey: String? = null,
        accountId: UUID? = null,
    ): PendingIntent? {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        return PendingIntent.getBroadcast(
            context,
            requestCodeFor(target, notificationId),
            createReplyIntent(context, target, notificationId, channelId, groupKey, gridKey, accountId),
            flags,
        )
    }

    /** Builds a `NotificationCompat.Action` with `RemoteInput`, `SEMANTIC_ACTION_REPLY`, and `showsUserInterface = false`. */
    fun buildReplyAction(
        context: Context,
        target: DirectReplyTarget,
        notificationId: Int,
        channelId: String,
        groupKey: String,
        gridKey: String? = null,
        accountId: UUID? = null,
    ): NotificationCompat.Action? {
        val pendingIntent = createReplyPendingIntent(
            context = context,
            target = target,
            notificationId = notificationId,
            channelId = channelId,
            groupKey = groupKey,
            gridKey = gridKey,
            accountId = accountId,
        ) ?: return null
        val localized = LocalizedContextProvider.wrap(context)
        val replyLabel = localized.getString(R.string.notif_action_reply)
        val remoteInput = RemoteInput.Builder(KEY_TEXT_REPLY)
            .setLabel(replyLabel)
            .build()
        return NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_send,
            replyLabel,
            pendingIntent,
        )
            .addRemoteInput(remoteInput)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .setShowsUserInterface(false)
            .setAllowGeneratedReplies(true)
            .build()
    }

    fun sanitizeReplyText(raw: CharSequence?): String? = raw?.toString()?.trim()?.takeIf { it.isNotEmpty() }

    private fun parseUuidOrNull(raw: String?): UUID? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return runCatching { UUID.fromString(trimmed) }.getOrNull()
    }
}

/**
 * Pure-Kotlin dispatcher for [DirectReplyRequest]s, enabling deterministic JVM unit testing of
 * 1-on-1 IM routing, group chat routing, notification updates, and disconnected-session fallback.
 */
class ChatDirectReplyDispatcher(
    private val isConnected: () -> Boolean,
    private val resolvePeerIdForSession: (UUID) -> UUID?,
    private val sendPrivateIm: (peerId: UUID, text: String, peerName: String?) -> Unit,
    private val sendGroupChat: (groupId: UUID, text: String) -> Unit,
    private val onReplySent: (DirectReplyRequest) -> Unit,
    private val onReplyDisconnected: (DirectReplyRequest) -> Unit,
    private val markImRead: (peerId: UUID, sessionId: UUID?) -> Unit = { _, _ -> },
    private val markGroupRead: (groupId: UUID) -> Unit = {},
    private val canQueueWhileReconnecting: () -> Boolean = { false },
    private val enqueuePrivateIm: (peerId: UUID, text: String, peerName: String?, sessionId: UUID?) -> String? = { _, _, _, _ -> null },
    private val enqueueGroupChat: (groupId: UUID, text: String, groupName: String?) -> String? = { _, _, _ -> null },
    private val onReplyQueued: (DirectReplyRequest, String) -> Unit = { _, _ -> },
    private val activeSessionScope: (() -> DirectReplySessionScope?)? = null,
    private val onReplyStaleSession: ((DirectReplyRequest) -> Unit)? = null,
) {
    fun dispatch(request: DirectReplyRequest?): DirectReplyOutcome {
        if (request == null) return DirectReplyOutcome.Ignored
        val connected = isConnected()
        if (!connected && !canQueueWhileReconnecting()) {
            onReplyDisconnected(request)
            return DirectReplyOutcome.Disconnected(request)
        }
        if (!matchesActiveSessionScope(request)) {
            val staleHandler = onReplyStaleSession ?: onReplyDisconnected
            staleHandler(request)
            return DirectReplyOutcome.StaleSession(request)
        }
        if (!connected) {
            return tryQueueOrDisconnect(request)
        }
        val dispatched = try {
            when (val target = request.target) {
                is DirectReplyTarget.PrivateIm -> {
                    val resolvedPeerId = target.peerId
                        ?: target.sessionId?.let(resolvePeerIdForSession)
                        ?: return DirectReplyOutcome.Ignored
                    sendPrivateIm(resolvedPeerId, request.replyText, target.peerName.ifBlank { null })
                    markImRead(resolvedPeerId, target.sessionId)
                    true
                }

                is DirectReplyTarget.GroupChat -> {
                    sendGroupChat(target.groupId, request.replyText)
                    markGroupRead(target.groupId)
                    true
                }
            }
        } catch (_: IllegalStateException) {
            false
        }
        if (!dispatched) {
            return tryQueueOrDisconnect(request)
        }
        onReplySent(request)
        return DirectReplyOutcome.Sent(request)
    }

    private fun matchesActiveSessionScope(request: DirectReplyRequest): Boolean {
        val scopeProvider = activeSessionScope ?: return true
        val requestScope = request.sessionScope ?: return false
        val liveScope = scopeProvider() ?: return false
        return requestScope.matches(liveScope)
    }

    private fun tryQueueOrDisconnect(request: DirectReplyRequest): DirectReplyOutcome {
        if (canQueueWhileReconnecting()) {
            if (!matchesActiveSessionScope(request)) {
                val staleHandler = onReplyStaleSession ?: onReplyDisconnected
                staleHandler(request)
                return DirectReplyOutcome.StaleSession(request)
            }
            var resolvedRequest = request
            val queuedId = when (val target = request.target) {
                is DirectReplyTarget.PrivateIm -> {
                    val resolvedPeerId = target.peerId
                        ?: target.sessionId?.let(resolvePeerIdForSession)
                        ?: return DirectReplyOutcome.Ignored
                    if (target.peerId == null) {
                        resolvedRequest = request.copy(target = target.copy(peerId = resolvedPeerId))
                    }
                    val id = enqueuePrivateIm(
                        resolvedPeerId,
                        request.replyText,
                        target.peerName.ifBlank { null },
                        target.sessionId,
                    )
                    if (id != null) {
                        markImRead(resolvedPeerId, target.sessionId)
                    }
                    id
                }

                is DirectReplyTarget.GroupChat -> {
                    val id = enqueueGroupChat(
                        target.groupId,
                        request.replyText,
                        target.groupName.ifBlank { null },
                    )
                    if (id != null) {
                        markGroupRead(target.groupId)
                    }
                    id
                }
            }
            if (queuedId != null) {
                onReplyQueued(resolvedRequest, queuedId)
                return DirectReplyOutcome.Queued(resolvedRequest, queuedId)
            }
            onReplyDisconnected(resolvedRequest)
            return DirectReplyOutcome.Disconnected(resolvedRequest)
        }
        onReplyDisconnected(request)
        return DirectReplyOutcome.Disconnected(request)
    }
}

/**
 * Non-exported broadcast receiver handling Android `RemoteInput` direct replies from 1-on-1 IM
 * and group chat notifications without reopening the 3D viewer.
 */
class ChatDirectReplyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val request = ChatDirectReply.parseIntent(intent) ?: return
        val appContext = context.applicationContext ?: context
        val localizedContext = LocalizedContextProvider.wrap(appContext)
        val app = appContext as? LinkpointApp
        val host = app?.let { runCatching { it.host }.getOrNull() }
        val prefs = host?.prefs ?: Prefs(appContext)
        val poster = AndroidBackgroundNotificationPoster(
            context = localizedContext,
            channelConfigProvider = { channel ->
                BackgroundNotificationChannelConfig(
                    revision = prefs.notificationChannelRevision(channel.channelId),
                    toneUri = prefs.notificationToneUri(channel.channelId),
                )
            },
            isChatBubblesEnabled = { host?.notifyChatBubbles?.value ?: prefs.notifyChatBubbles },
            sessionScopeProvider = { host?.activeDirectReplySessionScope() },
        )
        val nowMs = System.currentTimeMillis()
        val selfName = localizedContext.getString(R.string.notif_direct_reply_you)

        val dispatcher = ChatDirectReplyDispatcher(
            isConnected = { host?.session?.state?.value == ConnectionState.CONNECTED },
            resolvePeerIdForSession = { sessionId ->
                val chat = host?.session?.chat?.value.orEmpty()
                chat.lastOrNull { it.kind == ChatKind.IM && it.sessionId == sessionId && !it.outgoing }?.fromId
                    ?: chat.lastOrNull { it.kind == ChatKind.IM && it.sessionId == sessionId }?.fromId
            },
            sendPrivateIm = { peerId, text, peerName ->
                host?.session?.sendInstantMessage(peerId, text, peerName = peerName)
            },
            sendGroupChat = { groupId, text ->
                host?.session?.sendGroupChat(groupId, text)
            },
            markImRead = { peerId, sessionId ->
                val session = host?.session ?: return@ChatDirectReplyDispatcher
                val computedSessionId = session.selfId?.let { Messages.imSessionId(it, peerId) }
                val primarySessionId = sessionId ?: computedSessionId ?: peerId
                session.markImSessionRead(primarySessionId)
                if (computedSessionId != null && computedSessionId != primarySessionId) {
                    session.markImSessionRead(computedSessionId)
                }
            },
            markGroupRead = { groupId ->
                host?.session?.markGroupChatRead(groupId)
            },
            onReplySent = { req ->
                val handledByManager = host?.backgroundNotifications?.onDirectReplySent(
                    request = req,
                    senderName = selfName,
                    timestampMs = nowMs,
                ) == true
                if (!handledByManager) {
                    poster.postDirectReplySent(
                        request = req,
                        senderName = selfName,
                        timestampMs = nowMs,
                    )
                }
            },
            onReplyDisconnected = { req ->
                if (host != null) {
                    host.backgroundNotifications.onDirectReplyDisconnected(req)
                } else {
                    poster.postDirectReplyDisconnected(req)
                }
            },
            canQueueWhileReconnecting = { host?.canQueueOutboundChat() == true },
            enqueuePrivateIm = { peerId, text, peerName, sessionId ->
                host?.enqueuePrivateIm(
                    peerId = peerId,
                    text = text,
                    peerName = peerName,
                    sessionId = sessionId,
                )?.clientId
            },
            enqueueGroupChat = { groupId, text, groupName ->
                host?.enqueueGroupChat(
                    groupId = groupId,
                    text = text,
                    groupName = groupName,
                )?.clientId
            },
            onReplyQueued = { req, queuedId ->
                if (host != null) {
                    host.backgroundNotifications.onDirectReplyQueued(
                        request = req,
                        senderName = selfName,
                        timestampMs = nowMs,
                        clientId = queuedId,
                    )
                } else {
                    poster.postDirectReplyQueued(
                        request = req,
                        senderName = selfName,
                        timestampMs = nowMs,
                    )
                }
            },
            activeSessionScope = { host?.activeDirectReplySessionScope() },
            onReplyStaleSession = { req ->
                if (host != null) {
                    host.backgroundNotifications.onDirectReplyStaleSession(req)
                } else {
                    poster.postDirectReplyStaleSession(req)
                }
            },
        )
        val _ = dispatcher.dispatch(request)
    }
}
