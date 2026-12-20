package app.linkpoint.viewer

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.IconCompat
import androidx.core.net.toUri
import app.linkpoint.core.ChatSessionScope
import app.linkpoint.core.OutboundChatFlushReport
import app.linkpoint.core.ReconnectRestoreWatermark
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConferenceChatEntry
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.ExperiencePermissionPrompt
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.GroupNotice
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationRecord
import app.linkpoint.core.model.NotificationStatus
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.model.ScriptDialog
import app.linkpoint.core.model.ScriptPermissionPrompt
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.data.migrateRadarAlertChannelImportance
import app.linkpoint.viewer.notifications.ChatDirectReply
import app.linkpoint.viewer.notifications.DirectReplyRequest
import app.linkpoint.viewer.notifications.DirectReplyTarget
import app.linkpoint.viewer.notifications.MarkAsReadRequest
import app.linkpoint.viewer.ui.components.LocaleFormatters
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

/**
 * Dedicated Android notification channels for background Linkpoint events.
 *
 * Intentionally separate from [ViewerService]'s ongoing `"connection"` channel (ID `1`,
 * `IMPORTANCE_LOW`) so residents can tune private IMs, group chat, local chat, and world alerts
 * independently in Android system notification settings.
 */
enum class BackgroundNotificationChannel(
    val channelId: String,
    val displayName: String,
    val description: String,
    @param:StringRes val displayNameRes: Int,
    @param:StringRes val descriptionRes: Int,
    val importance: Int,
    val showBadge: Boolean = true,
) {
    PRIVATE_IM(
        channelId = "private_im",
        displayName = "Private IMs",
        description = "Direct instant messages and scripted object IMs while Linkpoint is in the background",
        displayNameRes = R.string.notif_channel_private_im_name,
        descriptionRes = R.string.notif_channel_private_im_desc,
        importance = NotificationManager.IMPORTANCE_HIGH,
    ),
    GROUP_CHAT(
        channelId = "group_chat",
        displayName = "Group Chat & Notices",
        description = "Incoming group chat messages and group notices while Linkpoint is in the background",
        displayNameRes = R.string.notif_channel_group_chat_name,
        descriptionRes = R.string.notif_channel_group_chat_desc,
        importance = NotificationManager.IMPORTANCE_DEFAULT,
    ),
    LOCAL_CHAT(
        channelId = "local_chat",
        displayName = "Local Chat",
        description = "Nearby local chat messages while Linkpoint is in the background",
        displayNameRes = R.string.notif_channel_local_chat_name,
        descriptionRes = R.string.notif_channel_local_chat_desc,
        importance = NotificationManager.IMPORTANCE_DEFAULT,
    ),
    INVENTORY_OFFERS(
        channelId = "inventory_offers",
        displayName = "Inventory Offers",
        description = "Incoming inventory items, objects, and landmark offers while Linkpoint is in the background",
        displayNameRes = R.string.notif_channel_inventory_offers_name,
        descriptionRes = R.string.notif_channel_inventory_offers_desc,
        importance = NotificationManager.IMPORTANCE_HIGH,
    ),
    WORLD_ALERTS(
        channelId = "world_alerts",
        displayName = "World Alerts",
        description = "Teleport lures, friend requests, group invites, script dialogs, and simulator alerts while Linkpoint is in the background",
        displayNameRes = R.string.notif_channel_world_alerts_name,
        descriptionRes = R.string.notif_channel_world_alerts_desc,
        importance = NotificationManager.IMPORTANCE_HIGH,
    ),
    RADAR_ALERTS(
        channelId = "radar_alerts",
        displayName = "Radar Presence",
        description = "Avatar arrivals and departures detected by Radar while Linkpoint is in the background",
        displayNameRes = R.string.notif_channel_radar_alerts_name,
        descriptionRes = R.string.notif_channel_radar_alerts_desc,
        importance = NotificationManager.IMPORTANCE_DEFAULT,
        showBadge = false,
    ),
    KEYWORD_ALERTS(
        channelId = "keyword_alerts",
        displayName = "Keyword Alerts",
        description = "High-priority alerts when custom keywords appear in watched chat channels while Linkpoint is in the background",
        displayNameRes = R.string.notif_channel_keyword_alerts_name,
        descriptionRes = R.string.notif_channel_keyword_alerts_desc,
        importance = NotificationManager.IMPORTANCE_HIGH,
    ),
    MCP_APPROVALS(
        channelId = "mcp_approvals",
        displayName = "MCP Approvals",
        description = "High-priority prompts to approve, deny, or extend pending MCP agent tool requests while Linkpoint is in the background or Picture-in-Picture",
        displayNameRes = R.string.notif_channel_mcp_approvals_name,
        descriptionRes = R.string.notif_channel_mcp_approvals_desc,
        importance = NotificationManager.IMPORTANCE_HIGH,
    ),
    EVENT_REMINDERS(
        channelId = "event_reminders",
        displayName = "Event Reminders",
        description = "Scheduled teleport reminders for upcoming Second Life events",
        displayNameRes = R.string.notif_channel_event_reminders_name,
        descriptionRes = R.string.notif_channel_event_reminders_desc,
        importance = NotificationManager.IMPORTANCE_HIGH,
    ),
    ;

    /** Versioned Android NotificationChannel ID (e.g. `private_im_v1`) supporting API 26+ sound rotation. */
    fun versionedChannelId(revision: Int): String = "${channelId}_v${revision.coerceAtLeast(1)}"
}

/** Per-category Android notification channel revision and custom tone URI configuration. */
data class BackgroundNotificationChannelConfig(
    val revision: Int = 1,
    val toneUri: String? = null,
) {
    val normalizedRevision: Int get() = revision.coerceAtLeast(1)
}

/**
 * Builds a [BackgroundNotificationChannelConfig] provider backed by persisted [Prefs] channel
 * revisions and tone URIs so cold-start and background callers stay in sync without initializing
 * [ViewerHost].
 */
internal fun backgroundNotificationChannelConfigProvider(
    prefs: Prefs,
): (BackgroundNotificationChannel) -> BackgroundNotificationChannelConfig = { channel ->
    BackgroundNotificationChannelConfig(
        revision = prefs.notificationChannelRevision(channel.channelId),
        toneUri = prefs.notificationToneUri(channel.channelId),
    )
}

/**
 * Localized string templates for [BackgroundNotificationManager] so pure JVM formatters remain
 * deterministic while Android resolves all fallback names and templates via [LocalizedContextProvider].
 */
data class BackgroundNotificationStrings(
    val fallbackResident: String = "Resident",
    val fallbackScriptedObject: String = "Scripted Object",
    val fallbackNearby: String = "Nearby",
    val localChatTitle: String = "Local Chat",
    val fallbackGroup: String = "Group",
    val fallbackMember: String = "Member",
    val fallbackConference: String = "Conference",
    val inventoryOffersTitle: String = "Inventory Offers",
    val worldAlertsTitle: String = "World Alerts",
    val radarAlertsTitle: String = "Radar Presence",
    val groupNoticeSubject: (subject: String) -> String = { subject -> "[Notice] $subject" },
    val groupNoticeEmpty: String = "[Group Notice]",
    val offerLureFallback: String = "Offered a teleport",
    val offerLure: (fromName: String, text: String) -> String = { from, text -> "Teleport lure from $from: $text" },
    val offerTeleportRequestFallback: String = "Requested a teleport",
    val offerTeleportRequest: (fromName: String, text: String) -> String = { from, text -> "Teleport request from $from: $text" },
    val offerFriend: (fromName: String) -> String = { from -> "Friend request from $from" },
    val offerInventoryItemFallback: String = "Item",
    val offerInventory: (assetType: String, fromName: String, text: String) -> String = { type, from, text -> "$type from $from: $text" },
    val offerGroupInvite: (groupName: String, fromName: String) -> String = { group, from -> "Group invite to $group from $from" },
    val offerConferenceInvite: (sessionName: String, fromName: String) -> String = { session, from -> "Conference invite to $session from $from" },
    val dialogMessageFallback: String = "Script menu awaiting response",
    val permissionFallback: String = "Script permission",
    val permissionDebit: (objectName: String, perms: String) -> String = { obj, perms -> "L\$ Debit warning ($obj): $perms" },
    val permissionRequest: (objectName: String, perms: String) -> String = { obj, perms -> "Permission request ($obj): $perms" },
    val worldAlertFallback: String = "World alert",
    val redactedNotificationTitle: String = PrivacyShieldPolicy.DEFAULT_REDACTED_NOTIFICATION_TITLE,
    val redactedNotificationBody: String = PrivacyShieldPolicy.DEFAULT_REDACTED_NOTIFICATION_BODY,
    val redactedChatSender: String = PrivacyShieldPolicy.DEFAULT_REDACTED_CHAT_SENDER,
    val redactedChatBody: String = PrivacyShieldPolicy.DEFAULT_REDACTED_CHAT_BODY,
) {
    companion object {
        fun fromContext(context: Context): BackgroundNotificationStrings {
            val localized = LocalizedContextProvider.wrap(context)
            return BackgroundNotificationStrings(
                fallbackResident = localized.getString(R.string.notif_fallback_resident),
                fallbackScriptedObject = localized.getString(R.string.notif_fallback_scripted_object),
                fallbackNearby = localized.getString(R.string.notif_fallback_nearby),
                localChatTitle = localized.getString(R.string.notif_channel_local_chat_name),
                fallbackGroup = localized.getString(R.string.notif_fallback_group),
                fallbackMember = localized.getString(R.string.notif_fallback_member),
                fallbackConference = localized.getString(R.string.notif_fallback_conference),
                inventoryOffersTitle = localized.getString(R.string.notif_channel_inventory_offers_name),
                worldAlertsTitle = localized.getString(R.string.notif_channel_world_alerts_name),
                radarAlertsTitle = localized.getString(R.string.notif_channel_radar_alerts_name),
                groupNoticeSubject = { subject ->
                    localized.getString(R.string.notif_group_notice_subject, LocaleFormatters.isolateBidi(subject))
                },
                groupNoticeEmpty = localized.getString(R.string.notif_group_notice_empty),
                offerLureFallback = localized.getString(R.string.notif_offer_lure_fallback),
                offerLure = { from, text ->
                    localized.getString(
                        R.string.notif_offer_lure,
                        LocaleFormatters.isolateBidi(from),
                        LocaleFormatters.isolateBidi(text),
                    )
                },
                offerTeleportRequestFallback = localized.getString(R.string.notif_offer_teleport_request_fallback),
                offerTeleportRequest = { from, text ->
                    localized.getString(
                        R.string.notif_offer_teleport_request,
                        LocaleFormatters.isolateBidi(from),
                        LocaleFormatters.isolateBidi(text),
                    )
                },
                offerFriend = { from ->
                    localized.getString(R.string.notif_offer_friend, LocaleFormatters.isolateBidi(from))
                },
                offerInventoryItemFallback = localized.getString(R.string.notif_offer_inventory_item_fallback),
                offerInventory = { type, from, text ->
                    localized.getString(
                        R.string.notif_offer_inventory,
                        type,
                        LocaleFormatters.isolateBidi(from),
                        LocaleFormatters.isolateBidi(text),
                    )
                },
                offerGroupInvite = { group, from ->
                    localized.getString(
                        R.string.notif_offer_group_invite,
                        LocaleFormatters.isolateBidi(group),
                        LocaleFormatters.isolateBidi(from),
                    )
                },
                offerConferenceInvite = { session, from ->
                    localized.getString(
                        R.string.notif_offer_conference_invite,
                        LocaleFormatters.isolateBidi(session),
                        LocaleFormatters.isolateBidi(from),
                    )
                },
                dialogMessageFallback = localized.getString(R.string.notif_dialog_message_fallback),
                permissionFallback = localized.getString(R.string.notif_permission_fallback),
                permissionDebit = { obj, perms ->
                    localized.getString(R.string.notif_permission_debit, LocaleFormatters.isolateBidi(obj), perms)
                },
                permissionRequest = { obj, perms ->
                    localized.getString(R.string.notif_permission_request, LocaleFormatters.isolateBidi(obj), perms)
                },
                worldAlertFallback = localized.getString(R.string.notif_world_alert_fallback),
                redactedNotificationTitle = localized.getString(R.string.privacy_shield_redacted_notification_title),
                redactedNotificationBody = localized.getString(R.string.privacy_shield_redacted_notification_body),
                redactedChatSender = localized.getString(R.string.privacy_shield_redacted_chat_sender),
                redactedChatBody = localized.getString(R.string.privacy_shield_redacted_chat_body),
            )
        }
    }
}

/** Deep-link target destinations encoded into background notification [PendingIntent]s. */
enum class NotificationDestination(val wireValue: String) {
    PRIVATE_IM("private_im"),
    CONFERENCE_CHAT("conference_chat"),
    GROUP_CHAT("group_chat"),
    LOCAL_CHAT("local_chat"),
    WORLD_ALERTS("world_alerts"),
    MCP_CONTROL_CENTER("mcp_control_center"),
    ;

    companion object {
        fun fromWireValue(raw: String?): NotificationDestination? = entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) }
    }
}

/**
 * Structured deep-link payload attached to every background notification [PendingIntent]
 * and parsed by [MainActivity] on launch or `onNewIntent`.
 */
data class NotificationDeepLink(
    val destination: NotificationDestination,
    val targetId: UUID? = null,
    val displayName: String? = null,
    val showNotices: Boolean = false,
    val reconnect: Boolean = false,
) {
    fun toExtrasMap(): Map<String, String> = buildMap {
        put(EXTRA_DESTINATION, destination.wireValue)
        targetId?.let { put(EXTRA_TARGET_ID, it.toString()) }
        displayName?.takeIf { it.isNotBlank() }?.let { put(EXTRA_DISPLAY_NAME, it) }
        if (showNotices) put(EXTRA_SHOW_NOTICES, "true")
        if (reconnect) put(EXTRA_RECONNECT, "true")
    }

    fun applyToIntent(intent: Intent): Intent = intent.apply {
        for ((k, v) in toExtrasMap()) {
            putExtra(k, v)
        }
    }

    companion object {
        const val EXTRA_DESTINATION = "app.linkpoint.extra.NOTIFICATION_DESTINATION"
        const val EXTRA_TARGET_ID = "app.linkpoint.extra.NOTIFICATION_TARGET_ID"
        const val EXTRA_DISPLAY_NAME = "app.linkpoint.extra.NOTIFICATION_DISPLAY_NAME"
        const val EXTRA_SHOW_NOTICES = "app.linkpoint.extra.NOTIFICATION_SHOW_NOTICES"
        const val EXTRA_RECONNECT = "app.linkpoint.extra.NOTIFICATION_RECONNECT"

        fun parseFromExtras(
            destination: String?,
            targetId: String?,
            displayName: String?,
            showNotices: String? = null,
            reconnect: String? = null,
        ): NotificationDeepLink? {
            val dest = NotificationDestination.fromWireValue(destination) ?: return null
            val parsedUuid = targetId?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
                runCatching { UUID.fromString(raw) }.getOrNull()
            }
            val cleanName = displayName?.trim()?.takeIf { it.isNotEmpty() }
            val parsedShowNotices = showNotices.equals("true", ignoreCase = true)
            return NotificationDeepLink(
                destination = dest,
                targetId = parsedUuid,
                displayName = cleanName,
                showNotices = parsedShowNotices,
                reconnect = reconnect.equals("true", ignoreCase = true),
            )
        }

        fun parseFromIntent(intent: Intent?): NotificationDeepLink? {
            if (intent == null) return null
            val rawShowNotices = intent.getStringExtra(EXTRA_SHOW_NOTICES)
                ?: if (intent.getBooleanExtra(EXTRA_SHOW_NOTICES, false)) "true" else null
            return parseFromExtras(
                destination = intent.getStringExtra(EXTRA_DESTINATION),
                targetId = intent.getStringExtra(EXTRA_TARGET_ID),
                displayName = intent.getStringExtra(EXTRA_DISPLAY_NAME),
                showNotices = rawShowNotices,
                reconnect = intent.getStringExtra(EXTRA_RECONNECT),
            )
        }

        fun clearFromIntent(intent: Intent?) {
            if (intent == null) return
            intent.removeExtra(EXTRA_DESTINATION)
            intent.removeExtra(EXTRA_TARGET_ID)
            intent.removeExtra(EXTRA_DISPLAY_NAME)
            intent.removeExtra(EXTRA_SHOW_NOTICES)
            intent.removeExtra(EXTRA_RECONNECT)
        }
    }
}

/**
 * Deterministic, collision-free notification ID allocator.
 *
 * Reserves fixed IDs for the group summary, local chat, and world alerts well above
 * [ViewerService]'s ongoing foreground notification ID (`1`), and assigns monotonically
 * increasing slot IDs per stable conversation key for private IMs and group chats.
 */
internal class NotificationIdAllocator {
    private val dynamicIds = LinkedHashMap<String, Int>()
    private var nextDynamicId = DYNAMIC_START_ID

    @Synchronized
    fun idFor(conversationKey: String): Int = when (conversationKey) {
        KEY_SUMMARY -> SUMMARY_NOTIFICATION_ID
        KEY_LOCAL_CHAT -> LOCAL_CHAT_NOTIFICATION_ID
        KEY_WORLD_ALERTS -> WORLD_ALERTS_NOTIFICATION_ID
        KEY_INVENTORY_OFFERS -> INVENTORY_OFFERS_NOTIFICATION_ID
        KEY_RADAR_ALERTS -> RADAR_ALERTS_NOTIFICATION_ID
        else -> dynamicIds.getOrPut(conversationKey) { nextDynamicId++ }
    }

    @Synchronized
    fun assignedIdFor(conversationKey: String): Int? = when (conversationKey) {
        KEY_SUMMARY -> SUMMARY_NOTIFICATION_ID
        KEY_LOCAL_CHAT -> LOCAL_CHAT_NOTIFICATION_ID
        KEY_WORLD_ALERTS -> WORLD_ALERTS_NOTIFICATION_ID
        KEY_INVENTORY_OFFERS -> INVENTORY_OFFERS_NOTIFICATION_ID
        KEY_RADAR_ALERTS -> RADAR_ALERTS_NOTIFICATION_ID
        else -> dynamicIds[conversationKey]
    }

    @Synchronized
    fun allAssignedIds(): Set<Int> = buildSet {
        add(SUMMARY_NOTIFICATION_ID)
        add(LOCAL_CHAT_NOTIFICATION_ID)
        add(WORLD_ALERTS_NOTIFICATION_ID)
        add(INVENTORY_OFFERS_NOTIFICATION_ID)
        add(RADAR_ALERTS_NOTIFICATION_ID)
        addAll(dynamicIds.values)
    }

    companion object {
        /** Ongoing [ViewerService] notification ID; never allocated or cancelled here. */
        const val FOREGROUND_SERVICE_NOTIFICATION_ID = 1
        const val SUMMARY_NOTIFICATION_ID = 2000
        const val LOCAL_CHAT_NOTIFICATION_ID = 2001
        const val WORLD_ALERTS_NOTIFICATION_ID = 2002
        const val INVENTORY_OFFERS_NOTIFICATION_ID = 2003
        const val RADAR_ALERTS_NOTIFICATION_ID = 2004
        const val MCP_APPROVAL_NOTIFICATION_ID = 2005
        const val DYNAMIC_START_ID = 2100

        const val KEY_SUMMARY = "__summary__"
        const val KEY_LOCAL_CHAT = "local_chat"
        const val KEY_WORLD_ALERTS = "world_alerts"
        const val KEY_INVENTORY_OFFERS = "inventory_offers"
        const val KEY_RADAR_ALERTS = "radar_alerts"
    }
}

/** Single unread entry retained in an [UnreadConversationSnapshot]. */
internal data class UnreadLine(
    val text: String,
    val timestampMs: Long,
    val entryKey: String? = null,
    val senderName: String? = null,
    val outgoing: Boolean = false,
    val queued: Boolean = false,
    val queuedClientId: String? = null,
)

/** Immutable snapshot of a conversation's unread state ready for `InboxStyle` or `MessagingStyle` rendering. */
internal data class UnreadConversationSnapshot(
    val conversationKey: String,
    val notificationId: Int,
    val baseChannel: BackgroundNotificationChannel,
    val deliveryChannel: BackgroundNotificationChannel = baseChannel,
    val title: String,
    val deepLink: NotificationDeepLink,
    val totalUnreadCount: Int,
    val inboxLines: List<String>,
    val latestLine: String,
    val latestTimestampMs: Long,
    val messages: List<UnreadLine> = emptyList(),
    val replyPeerId: UUID? = null,
    val replySessionId: UUID? = null,
    val suppressBubbleNotification: Boolean = false,
    val catchUpSummary: String? = null,
    val burstMessageCount: Int = messages.size,
    val allowReply: Boolean = true,
)

/** Immutable snapshot of the grouped summary card across all active background conversations. */
internal data class UnreadSummarySnapshot(
    val notificationId: Int,
    val channel: BackgroundNotificationChannel,
    val totalUnreadCount: Int,
    val conversationCount: Int,
    val inboxLines: List<String>,
    val deepLink: NotificationDeepLink,
)

/**
 * Pure-Kotlin in-memory unread aggregator modeled on Lumiya's `UnreadNotificationManager`.
 *
 * Appends incoming messages without overwriting earlier unread lines, retains up to
 * [MAX_INBOX_LINES] recent lines per card while tracking the exact [UnreadConversationSnapshot.totalUnreadCount],
 * and supports per-conversation clearing as well as individual world-alert resolution.
 */
internal class UnreadNotificationStore(
    private val allocator: NotificationIdAllocator = NotificationIdAllocator(),
) {
    private data class MutableConversation(
        val conversationKey: String,
        val notificationId: Int,
        val baseChannel: BackgroundNotificationChannel,
        var deliveryChannel: BackgroundNotificationChannel,
        var title: String,
        var deepLink: NotificationDeepLink,
        var totalUnreadCount: Int = 0,
        val lines: ArrayDeque<UnreadLine> = ArrayDeque(),
        val burstLines: ArrayDeque<UnreadLine> = ArrayDeque(),
        var replyPeerId: UUID? = null,
        var replySessionId: UUID? = null,
    )

    private val conversations = LinkedHashMap<String, MutableConversation>()

    @Synchronized
    fun appendMessage(
        conversationKey: String,
        baseChannel: BackgroundNotificationChannel,
        deliveryChannel: BackgroundNotificationChannel = baseChannel,
        title: String,
        lineText: String,
        timestampMs: Long,
        deepLink: NotificationDeepLink,
        entryKey: String? = null,
        senderName: String? = null,
        replyPeerId: UUID? = null,
        replySessionId: UUID? = null,
        countAsUnread: Boolean = true,
    ): UnreadConversationSnapshot? {
        val cleanLine = lineText.trim().take(MAX_LINE_LENGTH)
        if (cleanLine.isEmpty()) return null
        val cleanTitle = title.trim().ifEmpty { "Linkpoint" }

        val convo = conversations.getOrPut(conversationKey) {
            MutableConversation(
                conversationKey = conversationKey,
                notificationId = allocator.idFor(conversationKey),
                baseChannel = baseChannel,
                deliveryChannel = deliveryChannel,
                title = cleanTitle,
                deepLink = deepLink,
                replyPeerId = replyPeerId,
                replySessionId = replySessionId,
            )
        }

        if (entryKey != null && convo.lines.any { it.entryKey == entryKey }) {
            return null
        }

        convo.title = cleanTitle
        convo.deepLink = deepLink
        convo.deliveryChannel = deliveryChannel
        if (replyPeerId != null) convo.replyPeerId = replyPeerId
        if (replySessionId != null) convo.replySessionId = replySessionId
        if (countAsUnread) {
            convo.totalUnreadCount += 1
        } else {
            convo.totalUnreadCount = 0
        }
        val appendedLine = UnreadLine(
            text = cleanLine,
            timestampMs = timestampMs,
            entryKey = entryKey,
            senderName = senderName?.trim()?.takeIf { it.isNotEmpty() },
            outgoing = false,
        )
        convo.lines.addLast(appendedLine)
        while (convo.lines.size > MAX_INBOX_LINES) {
            convo.lines.removeFirst()
        }
        if (countAsUnread) {
            convo.burstLines.addLast(appendedLine)
            while (convo.burstLines.size > MAX_BURST_BUFFER_LINES) {
                convo.burstLines.removeFirst()
            }
        } else {
            convo.burstLines.clear()
        }
        return convo.toSnapshot()
    }

    /**
     * Appends an outgoing direct reply sent from the notification shade to an active conversation
     * and resets [MutableConversation.totalUnreadCount] to `0`, returning the updated snapshot so
     * the notification can be re-posted silently to clear Android's inline reply spinner.
     */
    @Synchronized
    fun recordOutgoingReply(
        conversationKey: String,
        senderName: String,
        text: String,
        timestampMs: Long,
        queued: Boolean = false,
        queuedClientId: String? = null,
    ): UnreadConversationSnapshot? {
        val convo = conversations[conversationKey] ?: return null
        val cleanText = text.trim().take(MAX_LINE_LENGTH)
        if (cleanText.isEmpty()) return null
        val cleanSender = senderName.trim().ifEmpty { "You" }
        convo.deliveryChannel = convo.baseChannel
        convo.totalUnreadCount = 0
        convo.burstLines.clear()
        convo.lines.addLast(
            UnreadLine(
                text = cleanText,
                timestampMs = timestampMs,
                senderName = cleanSender,
                outgoing = true,
                queued = queued,
                queuedClientId = if (queued) queuedClientId else null,
            ),
        )
        while (convo.lines.size > MAX_INBOX_LINES) {
            convo.lines.removeFirst()
        }
        return convo.toSnapshot()
    }

    /**
     * Marks a previously queued outgoing reply matching [clientId] as sent in place, preserving
     * surrounding conversation history. Returns the updated snapshot if the entry was found.
     */
    @Synchronized
    fun markQueuedOutgoingReplySent(
        conversationKey: String,
        clientId: String,
        timestampMs: Long,
    ): UnreadConversationSnapshot? {
        val convo = conversations[conversationKey] ?: return null
        val idx = convo.lines.indexOfFirst { it.queued && it.queuedClientId == clientId }
        if (idx < 0) return null
        val existing = convo.lines[idx]
        convo.lines[idx] = existing.copy(
            timestampMs = timestampMs,
            queued = false,
            queuedClientId = null,
        )
        return convo.toSnapshot()
    }

    /**
     * Removes a queued outgoing reply matching [clientId] from [conversationKey]. Returns
     * `notificationId to null` if the conversation became empty, `null to snapshot` if lines
     * remain, or `null to null` if no matching line was found.
     */
    @Synchronized
    fun removeQueuedOutgoingReply(
        conversationKey: String,
        clientId: String,
    ): Pair<Int?, UnreadConversationSnapshot?> {
        val convo = conversations[conversationKey] ?: return null to null
        val removed = convo.lines.removeAll { it.queued && it.queuedClientId == clientId }
        if (!removed) return null to null
        if (convo.lines.isEmpty()) {
            conversations.remove(conversationKey)
            return convo.notificationId to null
        }
        return null to convo.toSnapshot()
    }

    /**
     * Removes a single resolved entry (e.g. an accepted/declined offer or dismissed dialog) from
     * [conversationKey]. Returns the updated snapshot if unread entries remain, or `null` paired
     * with the notification ID to cancel when the conversation is now empty.
     */
    @Synchronized
    fun removeEntry(conversationKey: String, entryKey: String): Pair<Int?, UnreadConversationSnapshot?> {
        val convo = conversations[conversationKey] ?: return null to null
        val removed = convo.lines.removeAll { it.entryKey == entryKey }
        if (!removed) return null to null
        convo.totalUnreadCount = (convo.totalUnreadCount - 1).coerceAtLeast(convo.lines.size)
        if (convo.lines.isEmpty()) {
            conversations.remove(conversationKey)
            return convo.notificationId to null
        }
        return null to convo.toSnapshot()
    }

    @Synchronized
    fun markConversationRead(conversationKey: String): Boolean {
        val convo = conversations[conversationKey] ?: return false
        if (convo.totalUnreadCount == 0) return false
        convo.totalUnreadCount = 0
        return true
    }

    @Synchronized
    fun clearConversation(conversationKey: String): Int? = conversations.remove(conversationKey)?.notificationId

    @Synchronized
    fun clearAll(): Set<Int> {
        val ids = LinkedHashSet<Int>()
        val _ = ids.addAll(allocator.allAssignedIds())
        conversations.values.forEach {
            val _ = ids.add(it.notificationId)
        }
        conversations.clear()
        val _ = ids.remove(NotificationIdAllocator.FOREGROUND_SERVICE_NOTIFICATION_ID)
        return ids
    }

    @Synchronized
    fun clearAllExcept(
        preservedNotificationIds: Set<Int>,
        preservedConversationKeys: Set<String> = emptySet(),
    ): Set<Int> {
        val effectivePreservedIds = LinkedHashSet<Int>(preservedNotificationIds)
        for (key in preservedConversationKeys) {
            conversations[key]?.notificationId?.let {
                val _ = effectivePreservedIds.add(it)
            }
            allocator.assignedIdFor(key)?.let {
                val _ = effectivePreservedIds.add(it)
            }
        }
        val _ = effectivePreservedIds.remove(NotificationIdAllocator.FOREGROUND_SERVICE_NOTIFICATION_ID)
        val _ = effectivePreservedIds.remove(NotificationIdAllocator.SUMMARY_NOTIFICATION_ID)

        val cancelledIds = LinkedHashSet<Int>()
        val _ = cancelledIds.addAll(allocator.allAssignedIds())
        conversations.values.forEach {
            val _ = cancelledIds.add(it.notificationId)
        }

        val iterator = conversations.entries.iterator()
        while (iterator.hasNext()) {
            val (key, convo) = iterator.next()
            val keep = convo.notificationId in effectivePreservedIds || key in preservedConversationKeys
            if (!keep) {
                iterator.remove()
            }
        }

        val _ = cancelledIds.remove(NotificationIdAllocator.FOREGROUND_SERVICE_NOTIFICATION_ID)
        val _ = cancelledIds.remove(NotificationIdAllocator.SUMMARY_NOTIFICATION_ID)
        val _ = cancelledIds.removeAll(effectivePreservedIds)
        return cancelledIds
    }

    @Synchronized
    fun snapshotFor(conversationKey: String): UnreadConversationSnapshot? = conversations[conversationKey]?.toSnapshot()

    @Synchronized
    fun activeConversations(): List<UnreadConversationSnapshot> = conversations.values.map { it.toSnapshot() }

    @Synchronized
    fun summarySnapshot(): UnreadSummarySnapshot? {
        if (conversations.isEmpty()) return null
        val snapshots = conversations.values.map { it.toSnapshot() }
            .filter { it.totalUnreadCount > 0 }
            .sortedByDescending { it.latestTimestampMs }
        if (snapshots.isEmpty()) return null
        val totalCount = snapshots.sumOf { it.totalUnreadCount }
        val highestChannel = snapshots
            .map { it.deliveryChannel }
            .maxByOrNull { channelPriority(it) }
            ?: BackgroundNotificationChannel.PRIVATE_IM
        val summaryLines = snapshots.take(MAX_INBOX_LINES).map { convo ->
            if (convo.totalUnreadCount > 1) {
                "${convo.title} (${convo.totalUnreadCount}): ${convo.latestLine}"
            } else {
                "${convo.title}: ${convo.latestLine}"
            }
        }
        val primaryDeepLink = if (snapshots.size == 1) {
            snapshots.first().deepLink
        } else {
            val destination = when (highestChannel) {
                BackgroundNotificationChannel.KEYWORD_ALERTS ->
                    snapshots.firstOrNull { it.deliveryChannel == BackgroundNotificationChannel.KEYWORD_ALERTS }
                        ?.deepLink?.destination ?: NotificationDestination.LOCAL_CHAT

                BackgroundNotificationChannel.WORLD_ALERTS,
                BackgroundNotificationChannel.INVENTORY_OFFERS,
                BackgroundNotificationChannel.EVENT_REMINDERS,
                -> NotificationDestination.WORLD_ALERTS

                BackgroundNotificationChannel.PRIVATE_IM -> NotificationDestination.PRIVATE_IM

                BackgroundNotificationChannel.GROUP_CHAT -> NotificationDestination.GROUP_CHAT

                BackgroundNotificationChannel.LOCAL_CHAT,
                BackgroundNotificationChannel.RADAR_ALERTS,
                -> NotificationDestination.LOCAL_CHAT

                BackgroundNotificationChannel.MCP_APPROVALS -> NotificationDestination.MCP_CONTROL_CENTER
            }
            NotificationDeepLink(destination = destination, targetId = null)
        }
        return UnreadSummarySnapshot(
            notificationId = NotificationIdAllocator.SUMMARY_NOTIFICATION_ID,
            channel = highestChannel,
            totalUnreadCount = totalCount,
            conversationCount = snapshots.size,
            inboxLines = summaryLines,
            deepLink = primaryDeepLink,
        )
    }

    private fun MutableConversation.toSnapshot(): UnreadConversationSnapshot {
        val messageList = lines.toList()
        val inbox = messageList.map { line ->
            when {
                line.outgoing -> {
                    val sender = line.senderName?.takeIf { it.isNotBlank() } ?: "You"
                    "$sender: ${line.text}"
                }

                (
                    baseChannel == BackgroundNotificationChannel.GROUP_CHAT ||
                        deepLink.destination == NotificationDestination.CONFERENCE_CHAT
                    ) &&
                    !line.senderName.isNullOrBlank() -> {
                    "${line.senderName}: ${line.text}"
                }

                else -> line.text
            }
        }
        val last = messageList.last()
        val burstCount = burstLines.size.coerceAtLeast(messageList.size)
        val catchUpLine = if (totalUnreadCount > MAX_INBOX_LINES && burstLines.size > MAX_INBOX_LINES) {
            val digestMessages = burstLines.mapIndexed { idx, line ->
                app.linkpoint.core.chat.ChatDigestMessage(
                    id = idx.toLong(),
                    senderName = line.senderName?.takeIf { it.isNotBlank() } ?: title,
                    text = line.text,
                    timestampMs = line.timestampMs,
                    isOutgoing = line.outgoing,
                    isSystem = false,
                )
            }
            app.linkpoint.core.chat.ExtractiveChatDigestEngine.formatNotificationCatchUpLine(
                messages = digestMessages,
                totalUnreadCount = totalUnreadCount,
            ).takeIf { it.isNotBlank() }
        } else {
            null
        }
        return UnreadConversationSnapshot(
            conversationKey = conversationKey,
            notificationId = notificationId,
            baseChannel = baseChannel,
            deliveryChannel = deliveryChannel,
            title = title,
            deepLink = deepLink,
            totalUnreadCount = totalUnreadCount,
            inboxLines = inbox,
            latestLine = inbox.last(),
            latestTimestampMs = last.timestampMs,
            messages = messageList,
            replyPeerId = replyPeerId,
            replySessionId = replySessionId,
            catchUpSummary = catchUpLine,
            burstMessageCount = burstCount,
        )
    }

    private fun channelPriority(channel: BackgroundNotificationChannel): Int = when (channel) {
        BackgroundNotificationChannel.MCP_APPROVALS -> 8
        BackgroundNotificationChannel.EVENT_REMINDERS -> 7
        BackgroundNotificationChannel.KEYWORD_ALERTS -> 6
        BackgroundNotificationChannel.WORLD_ALERTS -> 5
        BackgroundNotificationChannel.INVENTORY_OFFERS -> 4
        BackgroundNotificationChannel.PRIVATE_IM -> 3
        BackgroundNotificationChannel.GROUP_CHAT -> 2
        BackgroundNotificationChannel.LOCAL_CHAT -> 1
        BackgroundNotificationChannel.RADAR_ALERTS -> 0
    }

    companion object {
        const val MAX_INBOX_LINES = 6
        const val MAX_BURST_BUFFER_LINES = 40
        const val MAX_LINE_LENGTH = 240
    }
}

/** Immutable specification for publishing an Android 11+ Conversation Shortcut and floating chat bubble. */
internal data class ConversationBubbleSpec(
    val shortcutId: String,
    val displayTitle: String,
    val isGroup: Boolean,
    val deepLink: NotificationDeepLink,
    val desiredHeightDp: Int = ConversationBubblePolicy.DEFAULT_DESIRED_HEIGHT_DP,
)

/**
 * Pure policy for Android Conversation Shortcut IDs and `BubbleMetadata` eligibility (API 30+),
 * separated for deterministic JVM unit testing of shortcut stability and API < 30 fallback.
 */
internal object ConversationBubblePolicy {
    const val MIN_BUBBLE_SDK_INT = Build.VERSION_CODES.R
    const val DEFAULT_DESIRED_HEIGHT_DP = 520
    const val CATEGORY_CONVERSATION = "android.shortcut.conversation"

    private const val BUBBLE_REQUEST_CODE_OFFSET = 300_000
    private const val BUBBLE_REQUEST_CODE_SPAN = 100_000

    fun shortcutIdFor(
        channel: BackgroundNotificationChannel,
        deepLink: NotificationDeepLink,
    ): String? {
        val targetId = deepLink.targetId ?: return null
        return when {
            (
                channel == BackgroundNotificationChannel.PRIVATE_IM ||
                    channel == BackgroundNotificationChannel.KEYWORD_ALERTS
                ) &&
                deepLink.destination == NotificationDestination.PRIVATE_IM -> "conv_im_$targetId"

            (
                channel == BackgroundNotificationChannel.GROUP_CHAT ||
                    channel == BackgroundNotificationChannel.KEYWORD_ALERTS
                ) &&
                deepLink.destination == NotificationDestination.GROUP_CHAT -> "conv_group_$targetId"

            (
                channel == BackgroundNotificationChannel.PRIVATE_IM ||
                    channel == BackgroundNotificationChannel.KEYWORD_ALERTS
                ) &&
                deepLink.destination == NotificationDestination.CONFERENCE_CHAT -> "conv_conf_$targetId"

            else -> null
        }
    }

    fun resolve(
        snapshot: UnreadConversationSnapshot,
        bubblesEnabled: Boolean,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): ConversationBubbleSpec? {
        if (sdkInt < MIN_BUBBLE_SDK_INT || !bubblesEnabled) return null
        val shortcutId = shortcutIdFor(snapshot.baseChannel, snapshot.deepLink) ?: return null
        return ConversationBubbleSpec(
            shortcutId = shortcutId,
            displayTitle = snapshot.title.trim().ifEmpty { "Linkpoint" },
            isGroup = snapshot.deepLink.destination == NotificationDestination.GROUP_CHAT ||
                snapshot.deepLink.destination == NotificationDestination.CONFERENCE_CHAT,
            deepLink = snapshot.deepLink,
            desiredHeightDp = DEFAULT_DESIRED_HEIGHT_DP,
        )
    }

    fun resolveForDirectReply(
        target: DirectReplyTarget,
        bubblesEnabled: Boolean,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): ConversationBubbleSpec? {
        if (sdkInt < MIN_BUBBLE_SDK_INT || !bubblesEnabled) return null
        val deepLink = target.toDeepLink()
        val channel = when (target) {
            is DirectReplyTarget.PrivateIm,
            is DirectReplyTarget.ConferenceChat,
            -> BackgroundNotificationChannel.PRIVATE_IM

            is DirectReplyTarget.GroupChat -> BackgroundNotificationChannel.GROUP_CHAT
        }
        val shortcutId = shortcutIdFor(channel, deepLink) ?: return null
        return ConversationBubbleSpec(
            shortcutId = shortcutId,
            displayTitle = target.conversationTitle.trim().ifEmpty { "Linkpoint" },
            isGroup = target is DirectReplyTarget.GroupChat || target is DirectReplyTarget.ConferenceChat,
            deepLink = deepLink,
            desiredHeightDp = DEFAULT_DESIRED_HEIGHT_DP,
        )
    }

    /**
     * Android 12+ (API 31+) requires `FLAG_MUTABLE` on `BubbleMetadata` `PendingIntent`s so
     * SystemUI can launch and update the floating bubble window.
     */
    fun bubblePendingIntentFlags(sdkInt: Int = Build.VERSION.SDK_INT): Int = if (sdkInt >= Build.VERSION_CODES.S) {
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
    } else {
        PendingIntent.FLAG_UPDATE_CURRENT
    }

    fun bubbleRequestCodeFor(shortcutId: String): Int = BUBBLE_REQUEST_CODE_OFFSET + ((shortcutId.hashCode() and 0x7FFFFFFF) % BUBBLE_REQUEST_CODE_SPAN)

    fun initialsFor(title: String): String {
        val words = title.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return "L"
        val first = words.first().firstOrNull { it.isLetterOrDigit() }
        val second = if (words.size > 1) words[1].firstOrNull { it.isLetterOrDigit() } else null
        return buildString {
            if (first != null) append(first.uppercaseChar())
            if (second != null) append(second.uppercaseChar())
        }.ifEmpty { "L" }
    }
}

/** Platform abstraction for registering channels and posting/cancelling notifications (testable on JVM). */
internal interface BackgroundNotificationPoster {
    fun ensureChannelsRegistered()
    fun ensureChannelsRegistered(contextOverride: Context) {
        ensureChannelsRegistered()
    }
    fun rotateChannel(
        channel: BackgroundNotificationChannel,
        previousRevision: Int,
        newRevision: Int,
        toneUri: String?,
    ) = Unit
    fun currentChannelSoundMatches(
        channel: BackgroundNotificationChannel,
        revision: Int,
        expectedToneUri: String?,
    ): Boolean = true
    fun postConversation(snapshot: UnreadConversationSnapshot, onlyAlertOnce: Boolean = false)
    fun postSummary(snapshot: UnreadSummarySnapshot)
    fun cancel(notificationId: Int)
    fun activeBubbleNotificationIds(): Set<Int> = emptySet()
    fun postDirectReplySent(request: DirectReplyRequest, senderName: String, timestampMs: Long) = Unit
    fun postDirectReplyQueued(
        request: DirectReplyRequest,
        senderName: String,
        timestampMs: Long,
        snapshot: UnreadConversationSnapshot? = null,
    ) = Unit
    fun postDirectReplyDisconnected(request: DirectReplyRequest) = Unit
    fun postDirectReplyStaleSession(request: DirectReplyRequest) = Unit
}

/** Android implementation using [NotificationManager], `MessagingStyle` for replyable chats, and `InboxStyle`. */
internal class AndroidBackgroundNotificationPoster(
    private val context: Context,
    private val channelConfigProvider: (BackgroundNotificationChannel) -> BackgroundNotificationChannelConfig,
    private val isChatBubblesEnabled: () -> Boolean = { true },
    private val sdkIntProvider: () -> Int = { Build.VERSION.SDK_INT },
    private val localeTagProvider: () -> String = { LocalizedContextProvider.activeLocaleTag(context) },
    private val deleteChannelOverride: ((String) -> Unit)? = null,
    private val createChannelOverride: ((BackgroundNotificationChannel) -> Unit)? = null,
    private val sessionScopeProvider: () -> ChatSessionScope? = { null },
    private val isRadarImportanceMigrated: () -> Boolean = { true },
    private val markRadarImportanceMigrated: () -> Unit = {},
    private val onChannelRevisionUpdated: (BackgroundNotificationChannel, Int) -> Unit = { channel, nextRevision ->
        val _ = runCatching { Prefs(context).setNotificationChannelRevision(channel.channelId, nextRevision) }
    },
    private val isPrivacyShieldActive: () -> Boolean = { false },
    private val canSendIm: (UUID?) -> Boolean = { true },
) : BackgroundNotificationPoster {

    private val channelLock = Any()

    @Volatile
    internal var registeredLocaleTag: String? = null
        private set

    private fun activeChannelId(channel: BackgroundNotificationChannel): String = channel.versionedChannelId(channelConfigProvider(channel).normalizedRevision)

    private fun notificationAudioAttributes(): AudioAttributes = Companion.notificationAudioAttributes()

    private fun resolveSoundUri(toneUri: String?): Uri? = Companion.resolveSoundUri(context, toneUri)

    private fun createVersionedChannel(
        nm: NotificationManager,
        localized: Context,
        channel: BackgroundNotificationChannel,
        versionedId: String,
        toneUri: String?,
        priorChannel: NotificationChannel? = null,
        importanceOverride: Int? = null,
    ) {
        val androidChannel = NotificationChannel(
            versionedId,
            localized.getString(channel.displayNameRes),
            importanceOverride ?: priorChannel?.importance ?: channel.importance,
        ).apply {
            description = localized.getString(channel.descriptionRes)
            if (priorChannel != null) {
                val shouldVibrate = priorChannel.shouldVibrate()
                enableVibration(shouldVibrate)
                val pattern = priorChannel.vibrationPattern
                if (shouldVibrate && pattern != null && pattern.isNotEmpty()) {
                    vibrationPattern = pattern.copyOf()
                }
                lightColor = priorChannel.lightColor
                enableLights(priorChannel.shouldShowLights())
                lockscreenVisibility = priorChannel.lockscreenVisibility
                setShowBadge(priorChannel.canShowBadge())
                setBypassDnd(priorChannel.canBypassDnd())
            } else {
                setShowBadge(channel.showBadge)
            }
            applyChannelSound(
                toneUri = toneUri,
                setSound = { soundUri, attrs -> setSound(soundUri, attrs) },
                resolveSound = ::resolveSoundUri,
                audioAttributes = ::notificationAudioAttributes,
            )
            if (priorChannel != null) {
                setAllowBubbles(priorChannel.canBubble())
            } else if (
                channel == BackgroundNotificationChannel.PRIVATE_IM ||
                channel == BackgroundNotificationChannel.GROUP_CHAT ||
                channel == BackgroundNotificationChannel.KEYWORD_ALERTS
            ) {
                setAllowBubbles(true)
            }
        }
        nm.createNotificationChannel(androidChannel)
    }

    override fun ensureChannelsRegistered() {
        ensureChannelsRegisteredWithContext(effectiveContext = context, useInjectedLocaleProvider = true)
    }

    override fun ensureChannelsRegistered(contextOverride: Context) {
        ensureChannelsRegisteredWithContext(effectiveContext = contextOverride, useInjectedLocaleProvider = false)
    }

    private fun ensureChannelsRegisteredWithContext(
        effectiveContext: Context,
        useInjectedLocaleProvider: Boolean,
    ) = synchronized(channelLock) {
        val currentLocaleTag = if (useInjectedLocaleProvider) {
            localeTagProvider()
        } else {
            LocalizedContextProvider.activeLocaleTag(effectiveContext)
        }
        if (registeredLocaleTag == currentLocaleTag) return@synchronized
        if (deleteChannelOverride != null && createChannelOverride != null) {
            registerChannelsAndDeleteLegacy(
                deleteChannel = deleteChannelOverride,
                createChannel = { ch, _, _ -> createChannelOverride(ch) },
                configProvider = channelConfigProvider,
            )
            registeredLocaleTag = currentLocaleTag
            return@synchronized
        }
        val localized = LocalizedContextProvider.wrap(effectiveContext)
        val nm = localized.getSystemService(NotificationManager::class.java) ?: return@synchronized
        val radarMigrated = migrateRadarAlertChannelImportance(
            isMigrated = isRadarImportanceMigrated,
            markMigrated = markRadarImportanceMigrated,
            currentRevision = { channelConfigProvider(BackgroundNotificationChannel.RADAR_ALERTS).normalizedRevision },
            currentChannelImportance = { revision ->
                val activeId = BackgroundNotificationChannel.RADAR_ALERTS.versionedChannelId(revision)
                runCatching { nm.getNotificationChannel(activeId)?.importance }.getOrNull()
            },
            onRotate = { previousRevision, nextRevision ->
                val cfg = channelConfigProvider(BackgroundNotificationChannel.RADAR_ALERTS)
                rotateChannelInternal(
                    nm = nm,
                    localized = localized,
                    channel = BackgroundNotificationChannel.RADAR_ALERTS,
                    previousRevision = previousRevision,
                    newRevision = nextRevision,
                    toneUri = cfg.toneUri,
                    importanceOverride = NotificationManager.IMPORTANCE_DEFAULT,
                )
                onChannelRevisionUpdated(BackgroundNotificationChannel.RADAR_ALERTS, nextRevision)
            },
        )
        registerChannelsAndDeleteLegacy(
            deleteChannel = { legacyId -> nm.deleteNotificationChannel(legacyId) },
            createChannel = { ch, versionedId, toneUri ->
                if (!(radarMigrated && ch == BackgroundNotificationChannel.RADAR_ALERTS)) {
                    val previousRevision = channelConfigProvider(ch).normalizedRevision
                    if (!currentChannelSoundMatchesWithContext(localized, ch, previousRevision, toneUri)) {
                        val nextRevision = previousRevision + 1
                        rotateChannelInternal(
                            nm = nm,
                            localized = localized,
                            channel = ch,
                            previousRevision = previousRevision,
                            newRevision = nextRevision,
                            toneUri = toneUri,
                        )
                        onChannelRevisionUpdated(ch, nextRevision)
                    } else {
                        createVersionedChannel(nm, localized, ch, versionedId, toneUri)
                    }
                }
            },
            configProvider = channelConfigProvider,
        )
        registeredLocaleTag = currentLocaleTag
    }

    private fun rotateChannelInternal(
        nm: NotificationManager,
        localized: Context,
        channel: BackgroundNotificationChannel,
        previousRevision: Int,
        newRevision: Int,
        toneUri: String?,
        importanceOverride: Int? = null,
    ) = synchronized(channelLock) {
        val priorId = channel.versionedChannelId(previousRevision)
        val priorChannel = runCatching { nm.getNotificationChannel(priorId) }.getOrNull()
        val _ = rotateVersionedChannel(
            channel = channel,
            previousRevision = previousRevision,
            nextRevision = newRevision,
            toneUri = toneUri,
            deleteChannel = { oldId -> nm.deleteNotificationChannel(oldId) },
            createChannel = { ch, versionedId, uri ->
                createVersionedChannel(
                    nm = nm,
                    localized = localized,
                    channel = ch,
                    versionedId = versionedId,
                    toneUri = uri,
                    priorChannel = priorChannel,
                    importanceOverride = importanceOverride,
                )
            },
        )
    }

    override fun rotateChannel(
        channel: BackgroundNotificationChannel,
        previousRevision: Int,
        newRevision: Int,
        toneUri: String?,
    ) {
        val localized = LocalizedContextProvider.wrap(context)
        val nm = localized.getSystemService(NotificationManager::class.java) ?: return
        rotateChannelInternal(
            nm = nm,
            localized = localized,
            channel = channel,
            previousRevision = previousRevision,
            newRevision = newRevision,
            toneUri = toneUri,
        )
    }

    override fun currentChannelSoundMatches(
        channel: BackgroundNotificationChannel,
        revision: Int,
        expectedToneUri: String?,
    ): Boolean = currentChannelSoundMatchesWithContext(context, channel, revision, expectedToneUri)

    private fun currentChannelSoundMatchesWithContext(
        targetContext: Context,
        channel: BackgroundNotificationChannel,
        revision: Int,
        expectedToneUri: String?,
    ): Boolean {
        val nm = targetContext.getSystemService(NotificationManager::class.java) ?: return true
        val channelId = channel.versionedChannelId(revision.coerceAtLeast(1))
        val existing = runCatching { nm.getNotificationChannel(channelId) }.getOrNull() ?: return true
        val expectedSound: Uri? = if (Prefs.isSilentNotificationTone(expectedToneUri)) {
            null
        } else {
            val expectedRawUri = Prefs.normalizeNotificationToneUri(expectedToneUri)?.let { raw ->
                runCatching { raw.toUri() }.getOrNull()
            }
            if (expectedRawUri != null && existing.sound == expectedRawUri) {
                return true
            }
            Companion.resolveSoundUri(targetContext, expectedToneUri)
        }
        return existing.sound == expectedSound
    }

    override fun postConversation(snapshot: UnreadConversationSnapshot, onlyAlertOnce: Boolean) {
        if (!canPostNotifications()) return
        ensureChannelsRegistered()
        val localized = LocalizedContextProvider.wrap(context)
        val nm = localized.getSystemService(NotificationManager::class.java) ?: return

        val privacyShieldActive = isPrivacyShieldActive()
        val effectiveSnapshot = if (privacyShieldActive) {
            redactSnapshotForPrivacyShield(localized, snapshot)
        } else {
            snapshot
        }
        val pendingIntent = buildContentIntent(effectiveSnapshot.notificationId, effectiveSnapshot.deepLink)
        val replyTarget = resolveDirectReplyTarget(effectiveSnapshot)

        val bubbleSpec = if (privacyShieldActive) {
            null
        } else {
            ConversationBubblePolicy.resolve(
                snapshot = effectiveSnapshot,
                bubblesEnabled = isChatBubblesEnabled(),
                sdkInt = sdkIntProvider(),
            )
        }
        val conversationIcon = bubbleSpec?.let { createConversationIcon(it.shortcutId, it.displayTitle) }
        val conversationPerson = if (bubbleSpec != null && conversationIcon != null) {
            Person.Builder()
                .setName(bubbleSpec.displayTitle)
                .setKey(bubbleSpec.shortcutId)
                .setIcon(conversationIcon)
                .setImportant(true)
                .build()
        } else {
            null
        }
        if (bubbleSpec != null && conversationPerson != null && conversationIcon != null) {
            pushConversationShortcut(bubbleSpec, conversationPerson, conversationIcon)
        }

        val prefs = Prefs(context)
        val aiThreadKey = when (replyTarget) {
            is DirectReplyTarget.PrivateIm -> {
                val keyId = replyTarget.peerId ?: replyTarget.sessionId
                keyId?.let { app.linkpoint.viewer.chat.ChatIntelligenceController.imThreadKey(it.toString()) }
            }

            is DirectReplyTarget.GroupChat -> {
                app.linkpoint.viewer.chat.ChatIntelligenceController.groupThreadKey(replyTarget.groupId.toString())
            }

            is DirectReplyTarget.ConferenceChat -> {
                app.linkpoint.viewer.chat.ChatIntelligenceController.conferenceThreadKey(replyTarget.sessionId.toString())
            }

            null -> when (effectiveSnapshot.deepLink.destination) {
                NotificationDestination.PRIVATE_IM -> {
                    val keyId = effectiveSnapshot.replyPeerId ?: effectiveSnapshot.deepLink.targetId ?: effectiveSnapshot.replySessionId
                    keyId?.let { app.linkpoint.viewer.chat.ChatIntelligenceController.imThreadKey(it.toString()) }
                }

                NotificationDestination.GROUP_CHAT -> {
                    effectiveSnapshot.deepLink.targetId?.let {
                        app.linkpoint.viewer.chat.ChatIntelligenceController.groupThreadKey(it.toString())
                    }
                }

                NotificationDestination.CONFERENCE_CHAT -> {
                    effectiveSnapshot.deepLink.targetId?.let {
                        app.linkpoint.viewer.chat.ChatIntelligenceController.conferenceThreadKey(it.toString())
                    }
                }

                NotificationDestination.LOCAL_CHAT -> {
                    app.linkpoint.viewer.chat.ChatIntelligenceController.localThreadKey()
                }

                else -> null
            }
        }
        val aiThreadOptedOut = aiThreadKey != null && aiThreadKey in prefs.chatAiOptOutThreadIds
        val effectiveCatchUpSummary = if (!privacyShieldActive && prefs.chatAiDigestEnabled && !aiThreadOptedOut) {
            effectiveSnapshot.catchUpSummary?.takeIf { it.isNotBlank() }
        } else {
            null
        }

        val style: NotificationCompat.Style = if (replyTarget != null) {
            buildMessagingStyle(
                localized = localized,
                snapshot = effectiveSnapshot,
                isGroup = replyTarget is DirectReplyTarget.GroupChat || replyTarget is DirectReplyTarget.ConferenceChat,
                conversationPerson = conversationPerson,
                catchUpSummary = effectiveCatchUpSummary,
            )
        } else {
            val inboxStyle = NotificationCompat.InboxStyle()
                .setBigContentTitle(
                    if (effectiveSnapshot.totalUnreadCount > 1) {
                        "${effectiveSnapshot.title} (${effectiveSnapshot.totalUnreadCount})"
                    } else {
                        effectiveSnapshot.title
                    },
                )
                .setSummaryText(summaryFooterFor(localized, effectiveSnapshot.baseChannel, effectiveSnapshot.totalUnreadCount))
            if (effectiveCatchUpSummary != null) {
                inboxStyle.addLine(effectiveCatchUpSummary)
            }
            for (line in effectiveSnapshot.inboxLines) {
                inboxStyle.addLine(line)
            }
            inboxStyle
        }

        val icon = when (effectiveSnapshot.baseChannel) {
            BackgroundNotificationChannel.WORLD_ALERTS,
            BackgroundNotificationChannel.INVENTORY_OFFERS,
            -> android.R.drawable.ic_dialog_info

            else -> android.R.drawable.stat_notify_chat
        }
        val category = when (effectiveSnapshot.baseChannel) {
            BackgroundNotificationChannel.WORLD_ALERTS,
            BackgroundNotificationChannel.INVENTORY_OFFERS,
            -> NotificationCompat.CATEGORY_EVENT

            else -> NotificationCompat.CATEGORY_MESSAGE
        }

        val activeChannelId = activeChannelId(effectiveSnapshot.deliveryChannel)
        val hasQueuedOutgoing = effectiveSnapshot.messages.any { it.queued }
        val latestMessage = effectiveSnapshot.messages.lastOrNull()
        val queuedStatus = if (hasQueuedOutgoing) {
            localized.getString(R.string.notif_direct_reply_queued_status)
        } else {
            null
        }
        val contentText = if (latestMessage != null && latestMessage.queued && queuedStatus != null) {
            localized.getString(R.string.notif_direct_reply_queued_message, latestMessage.text, queuedStatus)
        } else {
            effectiveSnapshot.latestLine
        }
        val builder = NotificationCompat.Builder(localized, activeChannelId)
            .setSmallIcon(icon)
            .setContentTitle(effectiveSnapshot.title)
            .setContentText(contentText)
            .setStyle(style)
            .setNumber(effectiveSnapshot.totalUnreadCount)
            .setWhen(effectiveSnapshot.latestTimestampMs)
            .setShowWhen(true)
            .setOnlyAlertOnce(onlyAlertOnce)
            .setCategory(category)
            .setGroup(BackgroundNotificationManager.GROUP_KEY_MESSAGES)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
        if (queuedStatus != null) {
            builder.setSubText(queuedStatus)
        }

        if (bubbleSpec != null && conversationIcon != null) {
            val bubbleIntent = buildBubblePendingIntent(bubbleSpec)
            val bubbleMetadataBuilder = NotificationCompat.BubbleMetadata.Builder(bubbleIntent, conversationIcon)
                .setDesiredHeight(bubbleSpec.desiredHeightDp)
            if (effectiveSnapshot.suppressBubbleNotification) {
                bubbleMetadataBuilder.setSuppressNotification(true)
            }
            builder
                .setShortcutId(bubbleSpec.shortcutId)
                .setBubbleMetadata(bubbleMetadataBuilder.build())
        }
        if (replyTarget != null) {
            val sessionScope = sessionScopeProvider()
            val replyAllowed = effectiveSnapshot.allowReply && !privacyShieldActive && canSendImForTarget(replyTarget)
            if (replyAllowed) {
                val smartReplyChoices = if (prefs.chatAiSmartReplyEnabled && !aiThreadOptedOut) {
                    val recent = effectiveSnapshot.messages.mapIndexed { idx, line ->
                        app.linkpoint.core.chat.ChatDigestMessage(
                            id = idx.toLong(),
                            senderName = line.senderName?.takeIf { it.isNotBlank() } ?: effectiveSnapshot.title,
                            text = line.text,
                            timestampMs = line.timestampMs,
                            isOutgoing = line.outgoing,
                            isSystem = false,
                        )
                    }
                    app.linkpoint.core.chat.SecondLifeSmartReplyRanker.rank(
                        recentMessages = recent,
                        mlKitSuggestions = emptyList(),
                    )
                } else {
                    emptyList()
                }
                ChatDirectReply.buildReplyAction(
                    context = localized,
                    target = replyTarget,
                    notificationId = effectiveSnapshot.notificationId,
                    channelId = activeChannelId,
                    groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
                    gridKey = sessionScope?.gridKey,
                    accountId = sessionScope?.accountId,
                    smartReplyChoices = smartReplyChoices,
                )?.let { builder.addAction(it) }
            }
            ChatDirectReply.buildMarkAsReadAction(
                context = localized,
                target = replyTarget,
                notificationId = effectiveSnapshot.notificationId,
                channelId = activeChannelId,
                groupKey = BackgroundNotificationManager.GROUP_KEY_MESSAGES,
                gridKey = sessionScope?.gridKey,
                accountId = sessionScope?.accountId,
            )?.let { builder.addAction(it) }
        }

        safeNotify(nm, effectiveSnapshot.notificationId, builder.build())
    }

    private fun canSendImForTarget(target: DirectReplyTarget): Boolean = when (target) {
        is DirectReplyTarget.PrivateIm -> canSendIm(target.peerId ?: target.sessionId)
        is DirectReplyTarget.GroupChat -> canSendIm(target.groupId)
        is DirectReplyTarget.ConferenceChat -> canSendIm(target.sessionId)
    }

    private fun redactSnapshotForPrivacyShield(
        localized: Context,
        snapshot: UnreadConversationSnapshot,
    ): UnreadConversationSnapshot {
        val isChat = snapshot.baseChannel == BackgroundNotificationChannel.PRIVATE_IM ||
            snapshot.baseChannel == BackgroundNotificationChannel.GROUP_CHAT ||
            snapshot.baseChannel == BackgroundNotificationChannel.LOCAL_CHAT
        val redactedTitle = if (isChat) {
            localized.getString(R.string.privacy_shield_redacted_chat_sender)
        } else {
            localized.getString(R.string.privacy_shield_redacted_notification_title)
        }
        val redactedBody = if (isChat) {
            localized.getString(R.string.privacy_shield_redacted_chat_body)
        } else {
            localized.getString(R.string.privacy_shield_redacted_notification_body)
        }
        return snapshot.copy(
            title = redactedTitle,
            deepLink = snapshot.deepLink.copy(displayName = redactedTitle),
            inboxLines = snapshot.inboxLines.map { redactedBody },
            latestLine = redactedBody,
            messages = snapshot.messages.map { msg ->
                msg.copy(
                    text = redactedBody,
                    senderName = if (msg.outgoing) msg.senderName else redactedTitle,
                )
            },
            catchUpSummary = null,
            allowReply = false,
        )
    }

    override fun postDirectReplySent(request: DirectReplyRequest, senderName: String, timestampMs: Long) {
        if (!canPostNotifications()) return
        ensureChannelsRegistered()
        val localized = LocalizedContextProvider.wrap(context)
        val nm = localized.getSystemService(NotificationManager::class.java) ?: return

        val pendingIntent = buildContentIntent(request.notificationId, request.target.toDeepLink())
        val selfPerson = Person.Builder()
            .setName(senderName.ifBlank { resolveSelfReplyLabel(localized) })
            .build()
        val isGroup = request.target is DirectReplyTarget.GroupChat || request.target is DirectReplyTarget.ConferenceChat
        val conversationTitle = request.target.resolveConversationTitle(localized)
        val style = NotificationCompat.MessagingStyle(selfPerson)
            .setConversationTitle(conversationTitle)
            .setGroupConversation(isGroup)
            .addMessage(request.replyText, timestampMs, selfPerson)

        val bubbleSpec = ConversationBubblePolicy.resolveForDirectReply(
            target = request.target,
            bubblesEnabled = isChatBubblesEnabled(),
            sdkInt = sdkIntProvider(),
        )
        val conversationIcon = bubbleSpec?.let { createConversationIcon(it.shortcutId, it.displayTitle) }
        if (bubbleSpec != null && conversationIcon != null) {
            val conversationPerson = Person.Builder()
                .setName(bubbleSpec.displayTitle)
                .setKey(bubbleSpec.shortcutId)
                .setIcon(conversationIcon)
                .setImportant(true)
                .build()
            pushConversationShortcut(bubbleSpec, conversationPerson, conversationIcon)
        }

        val targetChannelId = activeChannelId(request.target.toNotificationChannel())
        val builder = NotificationCompat.Builder(localized, targetChannelId)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(conversationTitle)
            .setContentText(request.replyText)
            .setStyle(style)
            .setWhen(timestampMs)
            .setShowWhen(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setGroup(request.groupKey)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)

        if (bubbleSpec != null && conversationIcon != null) {
            val bubbleIntent = buildBubblePendingIntent(bubbleSpec)
            builder
                .setShortcutId(bubbleSpec.shortcutId)
                .setBubbleMetadata(
                    NotificationCompat.BubbleMetadata.Builder(bubbleIntent, conversationIcon)
                        .setDesiredHeight(bubbleSpec.desiredHeightDp)
                        .build(),
                )
        }

        val sentScope = request.sessionScope ?: sessionScopeProvider()
        if (!isPrivacyShieldActive() && canSendImForTarget(request.target)) {
            ChatDirectReply.buildReplyAction(
                context = localized,
                target = request.target,
                notificationId = request.notificationId,
                channelId = targetChannelId,
                groupKey = request.groupKey,
                gridKey = sentScope?.gridKey,
                accountId = sentScope?.accountId,
            )?.let { builder.addAction(it) }
        }
        ChatDirectReply.buildMarkAsReadAction(
            context = localized,
            target = request.target,
            notificationId = request.notificationId,
            channelId = targetChannelId,
            groupKey = request.groupKey,
            gridKey = sentScope?.gridKey,
            accountId = sentScope?.accountId,
        )?.let { builder.addAction(it) }

        safeNotify(nm, request.notificationId, builder.build())
    }

    override fun postDirectReplyQueued(
        request: DirectReplyRequest,
        senderName: String,
        timestampMs: Long,
        snapshot: UnreadConversationSnapshot?,
    ) {
        if (!canPostNotifications()) return
        ensureChannelsRegistered()
        val localized = LocalizedContextProvider.wrap(context)
        val nm = localized.getSystemService(NotificationManager::class.java) ?: return

        val pendingIntent = buildContentIntent(
            request.notificationId,
            snapshot?.deepLink ?: request.target.toDeepLink(),
        )
        val selfPerson = Person.Builder()
            .setName(senderName.ifBlank { resolveSelfReplyLabel(localized) })
            .build()
        val isGroup = request.target is DirectReplyTarget.GroupChat || request.target is DirectReplyTarget.ConferenceChat
        val conversationTitle = snapshot?.title ?: request.target.resolveConversationTitle(localized)
        val queuedStatus = localized.getString(R.string.notif_direct_reply_queued_status)
        val queuedMessage = localized.getString(R.string.notif_direct_reply_queued_message, request.replyText, queuedStatus)

        val bubbleSpec = snapshot?.let {
            ConversationBubblePolicy.resolve(
                snapshot = it,
                bubblesEnabled = isChatBubblesEnabled(),
                sdkInt = sdkIntProvider(),
            )
        } ?: ConversationBubblePolicy.resolveForDirectReply(
            target = request.target,
            bubblesEnabled = isChatBubblesEnabled(),
            sdkInt = sdkIntProvider(),
        )
        val conversationIcon = bubbleSpec?.let { createConversationIcon(it.shortcutId, it.displayTitle) }
        val conversationPerson = if (bubbleSpec != null && conversationIcon != null) {
            Person.Builder()
                .setName(bubbleSpec.displayTitle)
                .setKey(bubbleSpec.shortcutId)
                .setIcon(conversationIcon)
                .setImportant(true)
                .build()
        } else {
            null
        }
        if (bubbleSpec != null && conversationPerson != null && conversationIcon != null) {
            pushConversationShortcut(bubbleSpec, conversationPerson, conversationIcon)
        }

        val style = if (snapshot != null && snapshot.messages.isNotEmpty()) {
            buildMessagingStyle(
                localized = localized,
                snapshot = snapshot,
                isGroup = isGroup,
                conversationPerson = conversationPerson,
            )
        } else {
            NotificationCompat.MessagingStyle(selfPerson)
                .setConversationTitle(conversationTitle)
                .setGroupConversation(isGroup)
                .addMessage(queuedMessage, timestampMs, selfPerson)
        }

        val targetChannelId = activeChannelId(snapshot?.baseChannel ?: request.target.toNotificationChannel())
        val builder = NotificationCompat.Builder(localized, targetChannelId)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(conversationTitle)
            .setContentText(queuedMessage)
            .setSubText(queuedStatus)
            .setStyle(style)
            .setWhen(timestampMs)
            .setShowWhen(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setGroup(request.groupKey)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)

        if (bubbleSpec != null && conversationIcon != null) {
            val bubbleIntent = buildBubblePendingIntent(bubbleSpec)
            builder
                .setShortcutId(bubbleSpec.shortcutId)
                .setBubbleMetadata(
                    NotificationCompat.BubbleMetadata.Builder(bubbleIntent, conversationIcon)
                        .setDesiredHeight(bubbleSpec.desiredHeightDp)
                        .build(),
                )
        }

        val queuedScope = request.sessionScope ?: sessionScopeProvider()
        if (!isPrivacyShieldActive() && canSendImForTarget(request.target)) {
            ChatDirectReply.buildReplyAction(
                context = localized,
                target = request.target,
                notificationId = request.notificationId,
                channelId = targetChannelId,
                groupKey = request.groupKey,
                gridKey = queuedScope?.gridKey,
                accountId = queuedScope?.accountId,
            )?.let { builder.addAction(it) }
        }
        ChatDirectReply.buildMarkAsReadAction(
            context = localized,
            target = request.target,
            notificationId = request.notificationId,
            channelId = targetChannelId,
            groupKey = request.groupKey,
            gridKey = queuedScope?.gridKey,
            accountId = queuedScope?.accountId,
        )?.let { builder.addAction(it) }

        safeNotify(nm, request.notificationId, builder.build())
    }

    override fun postDirectReplyDisconnected(request: DirectReplyRequest) {
        if (!canPostNotifications()) return
        ensureChannelsRegistered()
        val localized = LocalizedContextProvider.wrap(context)
        val nm = localized.getSystemService(NotificationManager::class.java) ?: return

        val reconnectIntent = buildContentIntent(
            requestCode = reconnectRequestCodeFor(request.notificationId),
            deepLink = request.target.toDeepLink(reconnect = true),
        )
        val failureText = localized.getString(R.string.notif_direct_reply_disconnected_text)
        val reconnectLabel = localized.getString(R.string.notif_direct_reply_disconnected_action)
        val targetChannelId = activeChannelId(request.target.toNotificationChannel())

        val notification = NotificationCompat.Builder(localized, targetChannelId)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle(request.target.resolveConversationTitle(localized))
            .setContentText(failureText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(failureText))
            .setWhen(System.currentTimeMillis())
            .setShowWhen(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setGroup(request.groupKey)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setContentIntent(reconnectIntent)
            .setAutoCancel(true)
            .addAction(
                android.R.drawable.ic_popup_sync,
                reconnectLabel,
                reconnectIntent,
            )
            .build()

        safeNotify(nm, request.notificationId, notification)
    }

    override fun postDirectReplyStaleSession(request: DirectReplyRequest) {
        if (!canPostNotifications()) return
        ensureChannelsRegistered()
        val localized = LocalizedContextProvider.wrap(context)
        val nm = localized.getSystemService(NotificationManager::class.java) ?: return

        val staleText = localized.getString(R.string.notif_direct_reply_session_changed_text)
        val targetChannelId = activeChannelId(request.target.toNotificationChannel())

        val notification = NotificationCompat.Builder(localized, targetChannelId)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle(request.target.resolveConversationTitle(localized))
            .setContentText(staleText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(staleText))
            .setWhen(System.currentTimeMillis())
            .setShowWhen(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setGroup(request.groupKey)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setAutoCancel(true)
            .build()

        safeNotify(nm, request.notificationId, notification)
    }

    private fun buildMessagingStyle(
        localized: Context,
        snapshot: UnreadConversationSnapshot,
        isGroup: Boolean,
        conversationPerson: Person? = null,
        catchUpSummary: String? = snapshot.catchUpSummary,
    ): NotificationCompat.MessagingStyle {
        val selfPerson = Person.Builder()
            .setName(resolveSelfReplyLabel(localized))
            .build()
        val style = NotificationCompat.MessagingStyle(selfPerson)
            .setConversationTitle(snapshot.title)
            .setGroupConversation(isGroup)
        if (!catchUpSummary.isNullOrBlank()) {
            val catchUpPerson = Person.Builder()
                .setName(localized.getString(R.string.notif_catch_up_sender_label))
                .build()
            val summaryTs = snapshot.messages.firstOrNull()?.timestampMs ?: snapshot.latestTimestampMs
            style.addMessage(catchUpSummary, summaryTs, catchUpPerson)
        }
        if (snapshot.messages.isNotEmpty()) {
            val queuedStatus = if (snapshot.messages.any { it.queued }) {
                localized.getString(R.string.notif_direct_reply_queued_status)
            } else {
                null
            }
            for (msg in snapshot.messages) {
                val person = if (msg.outgoing) {
                    selfPerson
                } else if (!isGroup && conversationPerson != null) {
                    conversationPerson
                } else {
                    Person.Builder()
                        .setName(msg.senderName?.takeIf { it.isNotBlank() } ?: snapshot.title)
                        .build()
                }
                val messageText = if (msg.queued && queuedStatus != null) {
                    localized.getString(R.string.notif_direct_reply_queued_message, msg.text, queuedStatus)
                } else {
                    msg.text
                }
                style.addMessage(messageText, msg.timestampMs, person)
            }
        } else {
            val sender = conversationPerson ?: Person.Builder().setName(snapshot.title).build()
            style.addMessage(snapshot.latestLine, snapshot.latestTimestampMs, sender)
        }
        return style
    }

    private fun pushConversationShortcut(
        spec: ConversationBubbleSpec,
        person: Person,
        icon: IconCompat,
    ) {
        val shortcutIntent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        spec.deepLink.applyToIntent(shortcutIntent)

        val shortcut = ShortcutInfoCompat.Builder(context, spec.shortcutId)
            .setShortLabel(spec.displayTitle)
            .setLongLabel(spec.displayTitle)
            .setLongLived(true)
            .setPerson(person)
            .setIcon(icon)
            .setIntent(shortcutIntent)
            .setCategories(setOf(ConversationBubblePolicy.CATEGORY_CONVERSATION))
            .build()
        val _ = runCatching { ShortcutManagerCompat.pushDynamicShortcut(context, shortcut) }
    }

    private fun buildBubblePendingIntent(spec: ConversationBubbleSpec): PendingIntent {
        val intent = Intent(context, BubbleChatActivity::class.java).apply {
            action = Intent.ACTION_VIEW
        }
        spec.deepLink.applyToIntent(intent)
        return PendingIntent.getActivity(
            context,
            ConversationBubblePolicy.bubbleRequestCodeFor(spec.shortcutId),
            intent,
            ConversationBubblePolicy.bubblePendingIntentFlags(sdkIntProvider()),
        )
    }

    private fun createConversationIcon(shortcutId: String, title: String): IconCompat = runCatching {
        val sizePx = 108
        val bitmap = createBitmap(sizePx, sizePx)
        val canvas = Canvas(bitmap)
        val palette = intArrayOf(
            0xFF2B6CB0.toInt(),
            0xFF2F855A.toInt(),
            0xFF6B46C1.toInt(),
            0xFFB7791F.toInt(),
            0xFFC53030.toInt(),
            0xFF2C7A7B.toInt(),
        )
        val bgColor = palette[(shortcutId.hashCode() and 0x7FFFFFFF) % palette.size]
        canvas.drawColor(bgColor)

        val initials = ConversationBubblePolicy.initialsFor(title)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            textSize = 42f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val textY = (sizePx / 2f) - ((textPaint.descent() + textPaint.ascent()) / 2f)
        canvas.drawText(initials, sizePx / 2f, textY, textPaint)
        IconCompat.createWithAdaptiveBitmap(bitmap)
    }.getOrElse {
        IconCompat.createWithResource(context, R.mipmap.ic_launcher)
    }

    private fun resolveSelfReplyLabel(localized: Context): String = localized.getString(R.string.notif_direct_reply_you)

    override fun postSummary(snapshot: UnreadSummarySnapshot) {
        if (!canPostNotifications()) return
        ensureChannelsRegistered()
        val localized = LocalizedContextProvider.wrap(context)
        val nm = localized.getSystemService(NotificationManager::class.java) ?: return

        val pendingIntent = buildContentIntent(snapshot.notificationId, snapshot.deepLink)
        val summaryTitle = localized.resources.getQuantityString(
            R.plurals.notif_unread_notifications_count,
            snapshot.totalUnreadCount,
            snapshot.totalUnreadCount,
        )
        val conversationSummary = localized.resources.getQuantityString(
            R.plurals.notif_conversations_count,
            snapshot.conversationCount,
            snapshot.conversationCount,
        )
        val style = NotificationCompat.InboxStyle()
            .setBigContentTitle(summaryTitle)
            .setSummaryText(conversationSummary)
        for (line in snapshot.inboxLines) {
            style.addLine(line)
        }

        val notification = NotificationCompat.Builder(localized, activeChannelId(snapshot.channel))
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(summaryTitle)
            .setContentText(snapshot.inboxLines.firstOrNull() ?: summaryTitle)
            .setStyle(style)
            .setNumber(snapshot.totalUnreadCount)
            .setGroup(BackgroundNotificationManager.GROUP_KEY_MESSAGES)
            .setGroupSummary(true)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()

        safeNotify(nm, snapshot.notificationId, notification)
    }

    override fun cancel(notificationId: Int) {
        if (notificationId == NotificationIdAllocator.FOREGROUND_SERVICE_NOTIFICATION_ID) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        try {
            nm.cancel(notificationId)
        } catch (_: Exception) {
            // Ignore notification cancellation failures on restricted OEM ROMs.
        }
    }

    override fun activeBubbleNotificationIds(): Set<Int> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || sdkIntProvider() < ConversationBubblePolicy.MIN_BUBBLE_SDK_INT) {
            return emptySet()
        }
        val nm = context.getSystemService(NotificationManager::class.java) ?: return emptySet()
        return try {
            nm.activeNotifications
                ?.asSequence()
                ?.filter { sbn ->
                    val flags = sbn.notification?.flags ?: 0
                    (flags and android.app.Notification.FLAG_BUBBLE) != 0 &&
                        sbn.id != NotificationIdAllocator.FOREGROUND_SERVICE_NOTIFICATION_ID
                }
                ?.map { it.id }
                ?.toSet()
                .orEmpty()
        } catch (_: Exception) {
            // Ignore getActiveNotifications() security or binder failures on restricted OEM ROMs.
            emptySet()
        }
    }

    private fun buildContentIntent(requestCode: Int, deepLink: NotificationDeepLink): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        deepLink.applyToIntent(intent)
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun canPostNotifications(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = context.checkSelfPermission(
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        return true
    }

    private fun safeNotify(nm: NotificationManager, id: Int, notification: android.app.Notification) {
        if (id == NotificationIdAllocator.FOREGROUND_SERVICE_NOTIFICATION_ID) return
        try {
            nm.notify(id, notification)
        } catch (_: SecurityException) {
            // Permission was revoked between check and notify; ignore cleanly.
        }
    }

    private fun summaryFooterFor(
        localized: Context,
        channel: BackgroundNotificationChannel,
        count: Int,
    ): String = when (channel) {
        BackgroundNotificationChannel.WORLD_ALERTS ->
            localized.resources.getQuantityString(R.plurals.notif_pending_alerts_count, count, count)

        BackgroundNotificationChannel.INVENTORY_OFFERS ->
            localized.resources.getQuantityString(R.plurals.notif_pending_offers_count, count, count)

        else ->
            localized.resources.getQuantityString(R.plurals.notif_unread_messages_count, count, count)
    }

    companion object {
        const val RECONNECT_REQUEST_CODE_OFFSET = 300_000

        internal fun notificationAudioAttributes(): AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        internal fun resolveSoundUri(context: Context, toneUri: String?): Uri? {
            val defaultUri = runCatching {
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            }.getOrNull()
            val parsed = toneUri?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
                runCatching { raw.toUri() }.getOrNull()
            } ?: return defaultUri
            val playable = runCatching { RingtoneManager.getRingtone(context, parsed) != null }.getOrDefault(false)
            return if (playable) parsed else defaultUri
        }

        /**
         * Applies a tri-state [toneUri] (`null` = Default, [Prefs.NOTIFICATION_TONE_SILENT] = Silent,
         * or custom URI) to a notification channel via [setSound].
         */
        internal fun applyChannelSound(
            toneUri: String?,
            setSound: (Uri?, AudioAttributes?) -> Unit,
            resolveSound: (String?) -> Uri?,
            audioAttributes: () -> AudioAttributes?,
        ) {
            if (Prefs.isSilentNotificationTone(toneUri)) {
                setSound(null, null)
            } else {
                setSound(resolveSound(toneUri), audioAttributes())
            }
        }

        internal fun reconnectRequestCodeFor(notificationId: Int): Int = RECONNECT_REQUEST_CODE_OFFSET + notificationId

        internal fun resolveDirectReplyTarget(snapshot: UnreadConversationSnapshot): DirectReplyTarget? = when {
            snapshot.baseChannel == BackgroundNotificationChannel.PRIVATE_IM &&
                snapshot.deepLink.destination == NotificationDestination.PRIVATE_IM &&
                (snapshot.replyPeerId != null || snapshot.replySessionId != null) -> DirectReplyTarget.PrivateIm(
                peerId = snapshot.replyPeerId,
                sessionId = snapshot.replySessionId,
                peerName = snapshot.title,
            )

            snapshot.baseChannel == BackgroundNotificationChannel.PRIVATE_IM &&
                snapshot.deepLink.destination == NotificationDestination.PRIVATE_IM &&
                snapshot.deepLink.targetId != null -> DirectReplyTarget.PrivateIm(
                peerId = snapshot.deepLink.targetId,
                sessionId = null,
                peerName = snapshot.title,
            )

            snapshot.baseChannel == BackgroundNotificationChannel.GROUP_CHAT &&
                snapshot.deepLink.destination == NotificationDestination.GROUP_CHAT &&
                snapshot.deepLink.targetId != null -> DirectReplyTarget.GroupChat(
                groupId = snapshot.deepLink.targetId,
                groupName = snapshot.title,
            )

            snapshot.baseChannel == BackgroundNotificationChannel.PRIVATE_IM &&
                snapshot.deepLink.destination == NotificationDestination.CONFERENCE_CHAT &&
                snapshot.deepLink.targetId != null -> DirectReplyTarget.ConferenceChat(
                sessionId = snapshot.deepLink.targetId,
                conferenceTitle = snapshot.title,
            )

            else -> null
        }
    }
}

/**
 * Coordinates Lumiya-style channel-separated background notifications, `InboxStyle` unread
 * aggregation, group summaries, deep-link intents, and automatic cancellation.
 */
class BackgroundNotificationManager internal constructor(
    private val session: ViewerSession,
    private val scope: CoroutineScope,
    private val appInForeground: StateFlow<Boolean>,
    private val notifyPrivateIm: StateFlow<Boolean>,
    private val notifyGroupChat: StateFlow<Boolean>,
    private val notifyLocalChat: StateFlow<Boolean>,
    private val notifyWorldAlerts: StateFlow<Boolean>,
    private val poster: BackgroundNotificationPoster,
    internal val store: UnreadNotificationStore = UnreadNotificationStore(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val groupChatFlow: StateFlow<Map<UUID, List<GroupChatEntry>>> = session.groupChat,
    private val groupNoticesFlow: StateFlow<List<GroupNotice>> = session.groupNotices,
    private val stringsProvider: () -> BackgroundNotificationStrings = { BackgroundNotificationStrings() },
    private val conferenceChatFlow: StateFlow<Map<UUID, List<ConferenceChatEntry>>> = session.conferenceChat,
    private val notifyInventoryOffers: StateFlow<Boolean> = MutableStateFlow(true),
    private val offersFlow: StateFlow<List<PendingOffer>> = session.offers,
    private val alertCooldownMs: Long = DEFAULT_ALERT_COOLDOWN_MS,
    private val notifyChatBubbles: StateFlow<Boolean> = MutableStateFlow(true),
    private val notifyRadarAlerts: StateFlow<Boolean> = MutableStateFlow(false),
    private val keywordMatcherProvider: () -> KeywordAlertMatcher? = { null },
    private val mutedIdsProvider: () -> Set<UUID> = { session.mutedIds.value },
    private val sessionStateFlow: StateFlow<ConnectionState> = session.state,
    private val scriptTeleportRequestsFlow: kotlinx.coroutines.flow.SharedFlow<app.linkpoint.core.model.ScriptTeleportRequestEvent> =
        session.scriptTeleportRequests,
    private val experiencePermissionsFlow: StateFlow<List<ExperiencePermissionPrompt>> =
        session.experiencePermissions,
    private val isGroupMuted: (UUID) -> Boolean = { false },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val isPrivacyShieldActive: () -> Boolean = { false },
    private val canShowNames: () -> Boolean = { true },
    private val canSendIm: (UUID?) -> Boolean = { true },
    private val canShowLocation: () -> Boolean = { true },
    private val chatFlow: StateFlow<List<ChatEntry>> = session.chat,
    private val reconnectRestoreWatermarkFlow: StateFlow<ReconnectRestoreWatermark> =
        session.reconnectRestoreWatermark,
) {
    constructor(
        context: Context,
        session: ViewerSession,
        scope: CoroutineScope,
        appInForeground: StateFlow<Boolean>,
        notifyPrivateIm: StateFlow<Boolean>,
        notifyGroupChat: StateFlow<Boolean>,
        notifyLocalChat: StateFlow<Boolean>,
        notifyInventoryOffers: StateFlow<Boolean>,
        notifyWorldAlerts: StateFlow<Boolean>,
        channelConfigProvider: (BackgroundNotificationChannel) -> BackgroundNotificationChannelConfig = {
            BackgroundNotificationChannelConfig()
        },
        notifyChatBubbles: StateFlow<Boolean> = MutableStateFlow(true),
        notifyRadarAlerts: StateFlow<Boolean> = MutableStateFlow(false),
        keywordMatcherProvider: () -> KeywordAlertMatcher? = { null },
        sessionScopeProvider: () -> ChatSessionScope? = { null },
        isRadarImportanceMigrated: () -> Boolean = { true },
        markRadarImportanceMigrated: () -> Unit = {},
        onChannelRevisionUpdated: (BackgroundNotificationChannel, Int) -> Unit = { _, _ -> },
        isGroupMuted: (UUID) -> Boolean = { false },
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        isPrivacyShieldActive: () -> Boolean = { false },
        canShowNames: () -> Boolean = { true },
        canSendIm: (UUID?) -> Boolean = { true },
        canShowLocation: () -> Boolean = { true },
    ) : this(
        session = session,
        scope = scope,
        appInForeground = appInForeground,
        notifyPrivateIm = notifyPrivateIm,
        notifyGroupChat = notifyGroupChat,
        notifyLocalChat = notifyLocalChat,
        notifyWorldAlerts = notifyWorldAlerts,
        poster = AndroidBackgroundNotificationPoster(
            context = context.applicationContext,
            channelConfigProvider = channelConfigProvider,
            isChatBubblesEnabled = { notifyChatBubbles.value },
            sessionScopeProvider = sessionScopeProvider,
            isRadarImportanceMigrated = isRadarImportanceMigrated,
            markRadarImportanceMigrated = markRadarImportanceMigrated,
            onChannelRevisionUpdated = onChannelRevisionUpdated,
            isPrivacyShieldActive = isPrivacyShieldActive,
            canSendIm = canSendIm,
        ),
        stringsProvider = { BackgroundNotificationStrings.fromContext(context.applicationContext) },
        notifyInventoryOffers = notifyInventoryOffers,
        notifyChatBubbles = notifyChatBubbles,
        notifyRadarAlerts = notifyRadarAlerts,
        keywordMatcherProvider = keywordMatcherProvider,
        isGroupMuted = isGroupMuted,
        ioDispatcher = ioDispatcher,
        isPrivacyShieldActive = isPrivacyShieldActive,
        canShowNames = canShowNames,
        canSendIm = canSendIm,
        canShowLocation = canShowLocation,
    )

    private data class TrackedQueuedDirectReply(
        val clientId: String,
        val request: DirectReplyRequest,
        val senderName: String,
        val enqueuedAtMs: Long,
    )

    private val seenWorldAlertKeys = LinkedHashSet<String>()
    private val lastAlertTimeByConversation = HashMap<String, Long>()
    private val openBubbleConversationsByToken = LinkedHashMap<Any, String>()
    private val trackedQueuedReplies = LinkedHashMap<String, TrackedQueuedDirectReply>()

    @Volatile
    private var started = false

    @Volatile
    private var initialChannelRegistrationJob: Job? = null

    internal suspend fun awaitInitialChannelRegistration() {
        initialChannelRegistrationJob?.join()
    }

    fun ensureChannelsRegistered() {
        poster.ensureChannelsRegistered()
    }

    fun ensureChannelsRegistered(contextOverride: Context) {
        poster.ensureChannelsRegistered(contextOverride)
    }

    /**
     * Rotates the Android `NotificationChannel` for [channel] from [previousRevision] to
     * [newRevision] with [toneUri] so API 26+ devices immediately adopt the new custom tone.
     */
    fun rotateChannelTone(
        channel: BackgroundNotificationChannel,
        previousRevision: Int,
        newRevision: Int,
        toneUri: String?,
    ) {
        poster.rotateChannel(
            channel = channel,
            previousRevision = previousRevision,
            newRevision = newRevision,
            toneUri = toneUri,
        )
    }

    /**
     * Returns `true` when the active Android `NotificationChannel` for [channel] at [revision]
     * already matches the expected sound for [expectedToneUri] (or when OS channel inspection
     * is unavailable).
     */
    fun currentChannelSoundMatches(
        channel: BackgroundNotificationChannel,
        revision: Int,
        expectedToneUri: String?,
    ): Boolean = poster.currentChannelSoundMatches(
        channel = channel,
        revision = revision,
        expectedToneUri = expectedToneUri,
    )

    internal fun isChatBubblesEnabled(): Boolean = notifyChatBubbles.value

    fun start() {
        if (started) return
        started = true
        initialChannelRegistrationJob = scope.launch(ioDispatcher) {
            poster.ensureChannelsRegistered()
        }
        observeChat()
        observeConferenceChat()
        observeGroupChat()
        observeGroupNotices()
        observeOffers()
        observeDialogs()
        observeScriptPermissions()
        observeExperiencePermissions()
        observeScriptTeleportRequests()
        observeNotifications()
        observeLogoutForTrackedReplies()
    }

    /**
     * Registers or updates the conversation key currently visible in a [BubbleChatActivity] window
     * using an instance-scoped [token] so multiple bubble windows never overwrite each other.
     */
    fun registerOpenBubbleConversation(token: Any, conversationKey: String) {
        synchronized(openBubbleConversationsByToken) {
            val _ = openBubbleConversationsByToken.put(token, conversationKey)
        }
        if (store.markConversationRead(conversationKey)) {
            syncSummary()
        }
    }

    /** Unregisters the active bubble conversation for [token] when its window stops or switches away. */
    fun unregisterOpenBubbleConversation(token: Any) {
        synchronized(openBubbleConversationsByToken) {
            val _ = openBubbleConversationsByToken.remove(token)
        }
    }

    /** Returns `true` when [conversationKey] is actively visible in at least one open bubble window. */
    fun isConversationOpenInBubble(conversationKey: String): Boolean = synchronized(openBubbleConversationsByToken) {
        openBubbleConversationsByToken.values.contains(conversationKey)
    }

    internal fun openBubbleConversationKeys(): Set<String> = synchronized(openBubbleConversationsByToken) {
        openBubbleConversationsByToken.values.toSet()
    }

    /** Called when [MainActivity.onStart] brings Linkpoint back to the foreground. */
    fun onAppForegrounded() {
        val activeBubbleIds = poster.activeBubbleNotificationIds()
        val openBubbleKeys = openBubbleConversationKeys()
        val cancelledIds = store.clearAllExcept(
            preservedNotificationIds = activeBubbleIds,
            preservedConversationKeys = openBubbleKeys,
        )
        for (id in cancelledIds) {
            if (id != NotificationIdAllocator.FOREGROUND_SERVICE_NOTIFICATION_ID) {
                poster.cancel(id)
            }
        }
        synchronized(seenWorldAlertKeys) {
            seenWorldAlertKeys.clear()
        }
        val remainingKeys = store.activeConversations().mapTo(HashSet()) { it.conversationKey }
        synchronized(lastAlertTimeByConversation) {
            val _ = lastAlertTimeByConversation.keys.retainAll(remainingKeys)
        }
        syncSummary()
    }

    /** Called on logout, disconnect, or account switch. Never cancels [ViewerService] ID `1`. */
    fun cancelAllBackgroundNotifications(clearPendingReplies: Boolean = true) {
        val ids = store.clearAll()
        for (id in ids) {
            if (id != NotificationIdAllocator.FOREGROUND_SERVICE_NOTIFICATION_ID) {
                poster.cancel(id)
            }
        }
        synchronized(seenWorldAlertKeys) {
            seenWorldAlertKeys.clear()
        }
        synchronized(lastAlertTimeByConversation) {
            lastAlertTimeByConversation.clear()
        }
        if (clearPendingReplies) {
            clearTrackedDirectReplies()
        }
    }

    fun clearPrivateIm(targetId: UUID) {
        clearConversation(privateImKey(targetId))
    }

    fun clearConferenceChat(sessionId: UUID) {
        clearConversation(conferenceChatKey(sessionId))
    }

    fun clearGroupChat(groupId: UUID) {
        clearConversation(groupChatKey(groupId))
    }

    fun clearLocalChat() {
        clearConversation(NotificationIdAllocator.KEY_LOCAL_CHAT)
    }

    fun clearWorldAlerts() {
        clearConversation(NotificationIdAllocator.KEY_WORLD_ALERTS)
    }

    fun clearInventoryOffers() {
        clearConversation(NotificationIdAllocator.KEY_INVENTORY_OFFERS)
    }

    fun clearRadarAlerts() {
        clearConversation(NotificationIdAllocator.KEY_RADAR_ALERTS)
    }

    internal fun clearConversation(conversationKey: String) {
        clearAlertCooldown(conversationKey)
        val removedId = store.clearConversation(conversationKey) ?: return
        poster.cancel(removedId)
        syncSummary()
    }

    /**
     * Clears the tracked conversation for a mark-as-read notification broadcast and cancels its
     * notification card, falling back to cancelling [MarkAsReadRequest.notificationId] if the
     * conversation was not tracked in the in-memory unread store.
     */
    fun onDirectReplyMarkedRead(request: MarkAsReadRequest) {
        val key = findConversationKey(request.target)
        val hadTracked = key != null && store.snapshotFor(key) != null
        if (key != null && hadTracked) {
            clearConversation(key)
        } else {
            poster.cancel(request.notificationId)
        }
    }

    /**
     * Records an outgoing inline direct reply in the tracked conversation (without inflating unread
     * counts) and re-posts the notification immediately to clear Android's inline reply spinner.
     * Returns `true` if a tracked conversation was updated, `false` otherwise.
     */
    fun onDirectReplySent(
        request: DirectReplyRequest,
        senderName: String,
        timestampMs: Long = clock(),
    ): Boolean {
        val key = findConversationKey(request.target) ?: return false
        val updated = store.recordOutgoingReply(
            conversationKey = key,
            senderName = senderName,
            text = request.replyText,
            timestampMs = timestampMs,
        ) ?: return false
        poster.postConversation(updated, onlyAlertOnce = true)
        syncSummary()
        return true
    }

    /** Clears all tracked queued direct replies silently without posting disconnected error alerts (e.g. on logout). */
    fun clearTrackedDirectReplies() {
        synchronized(trackedQueuedReplies) {
            trackedQueuedReplies.clear()
        }
    }

    /**
     * Atomically extracts tracked direct replies matching [clientIds] (drained from
     * `ViewerHost.outboundChatQueue`), executes [cleanup] (such as clearing all existing
     * background notifications), and then posts disconnected failure alerts for each extracted
     * reply so the alerts are not immediately cancelled by [cleanup].
     */
    fun failTrackedDirectRepliesAfter(
        clientIds: Collection<String>,
        cleanup: () -> Unit,
    ) {
        val failed = synchronized(trackedQueuedReplies) {
            val matched = mutableListOf<TrackedQueuedDirectReply>()
            for (id in clientIds) {
                trackedQueuedReplies.remove(id)?.let { matched += it }
            }
            matched
        }
        cleanup()
        for (entry in failed) {
            onDirectReplyDisconnected(entry.request)
        }
    }

    /**
     * Reconciles an [OutboundChatFlushReport] from `ViewerHost.flushOutboundChatQueueOnConnect`
     * against notification-originated queued replies:
     * - [OutboundChatFlushReport.sentIds]: updates the queued line to sent and refreshes the notification.
     * - [OutboundChatFlushReport.failedIds] / [OutboundChatFlushReport.expiredIds]: posts a disconnected failure alert.
     * - [OutboundChatFlushReport.discardedScopeMismatchIds]: posts a stale-session alert.
     */
    fun onOutboundChatFlushed(
        report: OutboundChatFlushReport,
        timestampMs: Long = clock(),
    ) {
        val sentEntries = removeTrackedReplies(report.sentIds)
        val failedEntries = removeTrackedReplies(report.failedIds) + removeTrackedReplies(report.expiredIds)
        val staleEntries = removeTrackedReplies(report.discardedScopeMismatchIds)
        val _ = removeTrackedReplies(report.discardedRegionMismatchIds)

        for (entry in sentEntries) {
            val key = findConversationKey(entry.request.target)
            val updated = key?.let { store.markQueuedOutgoingReplySent(it, entry.clientId, timestampMs) }
                ?: key?.let {
                    store.recordOutgoingReply(
                        conversationKey = it,
                        senderName = entry.senderName,
                        text = entry.request.replyText,
                        timestampMs = timestampMs,
                    )
                }
            if (updated != null) {
                poster.postConversation(updated, onlyAlertOnce = true)
                syncSummary()
            } else if (!appInForeground.value) {
                poster.postDirectReplySent(
                    request = entry.request,
                    senderName = entry.senderName,
                    timestampMs = timestampMs,
                )
            }
        }

        for (entry in failedEntries) {
            removeQueuedLineFromStore(entry.request.target, entry.clientId, repostIfRemaining = false)
            onDirectReplyDisconnected(entry.request)
        }

        for (entry in staleEntries) {
            removeQueuedLineFromStore(entry.request.target, entry.clientId, repostIfRemaining = false)
            onDirectReplyStaleSession(entry.request)
        }
    }

    /**
     * Called when a queued entry in `ViewerHost.outboundChatQueue` is cancelled by the user
     * (e.g. tapping cancel in `ChatScreen`). Removes pending notification tracking cleanly so no
     * false failure alert appears later.
     */
    fun onQueuedDirectReplyCancelled(clientId: String) {
        val removed = synchronized(trackedQueuedReplies) {
            trackedQueuedReplies.remove(clientId)
        } ?: return
        removeQueuedLineFromStore(removed.request.target, clientId, repostIfRemaining = true)
    }

    /**
     * Called when scheduled TTL pruning removes expired entries from `ViewerHost.outboundChatQueue`.
     * Posts a disconnected failure alert for each notification-originated reply that expired.
     */
    fun onQueuedDirectRepliesExpired(clientIds: Collection<String>) {
        val expired = removeTrackedReplies(clientIds)
        for (entry in expired) {
            removeQueuedLineFromStore(entry.request.target, entry.clientId, repostIfRemaining = false)
            onDirectReplyDisconnected(entry.request)
        }
    }

    internal fun trackedQueuedReplyCount(): Int = synchronized(trackedQueuedReplies) {
        trackedQueuedReplies.size
    }

    private fun removeTrackedReplies(clientIds: Collection<String>): List<TrackedQueuedDirectReply> {
        if (clientIds.isEmpty()) return emptyList()
        return synchronized(trackedQueuedReplies) {
            val matched = mutableListOf<TrackedQueuedDirectReply>()
            for (id in clientIds) {
                trackedQueuedReplies.remove(id)?.let { matched += it }
            }
            matched
        }
    }

    private fun removeQueuedLineFromStore(
        target: DirectReplyTarget,
        clientId: String,
        repostIfRemaining: Boolean,
    ) {
        val key = findConversationKey(target) ?: return
        val (cancelledId, remainingSnapshot) = store.removeQueuedOutgoingReply(key, clientId)
        if (cancelledId != null) {
            if (repostIfRemaining) {
                poster.cancel(cancelledId)
            }
            syncSummary()
        } else if (remainingSnapshot != null) {
            if (repostIfRemaining) {
                poster.postConversation(remainingSnapshot, onlyAlertOnce = true)
            }
            syncSummary()
        }
    }

    private fun findConversationKey(target: DirectReplyTarget): String? {
        val primary = target.toConversationKey()
        if (primary != null && store.snapshotFor(primary) != null) return primary
        if (target is DirectReplyTarget.PrivateIm && target.sessionId != null) {
            val sessionKey = privateImKey(target.sessionId)
            if (store.snapshotFor(sessionKey) != null) return sessionKey
        }
        return primary
    }

    /**
     * Registers a notification-originated entry queued in `ViewerHost.outboundChatQueue`, appends
     * it to the conversation snapshot with queued status (preserving prior unread history), and
     * re-posts the notification silently so Android clears the inline reply spinner.
     */
    fun onDirectReplyQueued(
        request: DirectReplyRequest,
        senderName: String,
        timestampMs: Long = clock(),
        clientId: String? = null,
    ) {
        if (clientId != null) {
            synchronized(trackedQueuedReplies) {
                trackedQueuedReplies[clientId] = TrackedQueuedDirectReply(
                    clientId = clientId,
                    request = request,
                    senderName = senderName,
                    enqueuedAtMs = timestampMs,
                )
            }
        }
        val key = findConversationKey(request.target)
        val updatedSnapshot = if (key != null) {
            val snapshot = store.recordOutgoingReply(
                conversationKey = key,
                senderName = senderName,
                text = request.replyText,
                timestampMs = timestampMs,
                queued = true,
                queuedClientId = clientId,
            )
            syncSummary()
            snapshot
        } else {
            null
        }
        poster.postDirectReplyQueued(
            request = request,
            senderName = senderName,
            timestampMs = timestampMs,
            snapshot = updatedSnapshot,
        )
    }

    /** Posts a concise failure notification with a tap-to-reconnect deep link when a reply cannot be sent. */
    fun onDirectReplyDisconnected(request: DirectReplyRequest) {
        poster.postDirectReplyDisconnected(request)
    }

    /** Posts a concise error notification when a reply targets a previous grid or account session. */
    fun onDirectReplyStaleSession(request: DirectReplyRequest) {
        poster.postDirectReplyStaleSession(request)
    }

    internal fun onIncomingChatEntry(entry: ChatEntry) {
        if (appInForeground.value || session.doNotDisturb.value) return
        val senderId = entry.fromId
        if (senderId != null && senderId in mutedIdsProvider()) return
        val classification = AlertEventClassifier.classifyChat(entry, keywordMatcher = keywordMatcherProvider()) ?: return
        val isKeywordMatch = classification.backgroundChannel == AlertBackgroundChannel.KEYWORD_ALERTS
        val deliveryChannel = classification.backgroundChannel.toNotificationChannel()
        val strings = stringsProvider()
        val privacyShieldActive = isPrivacyShieldActive()
        val showNames = canShowNames()
        val fromSelf = session.selfId != null && entry.fromId == session.selfId
        when (entry.kind) {
            ChatKind.IM -> {
                if (!isKeywordMatch && !notifyPrivateIm.value) return
                val targetId = entry.fromId ?: entry.sessionId
                val rawSenderName = entry.fromName.ifBlank {
                    targetId?.let { session.knownName(it) } ?: strings.fallbackResident
                }
                val visibleSenderName = when {
                    privacyShieldActive -> strings.redactedChatSender
                    showNames || fromSelf -> rawSenderName
                    else -> strings.fallbackResident
                }
                val visibleText = if (privacyShieldActive) strings.redactedChatBody else entry.text
                val convoKey = targetId?.let { privateImKey(it) } ?: "im:name:${rawSenderName.lowercase()}"
                val isOpenInBubble = isConversationOpenInBubble(convoKey)
                val snapshot = store.appendMessage(
                    conversationKey = convoKey,
                    baseChannel = BackgroundNotificationChannel.PRIVATE_IM,
                    deliveryChannel = deliveryChannel,
                    title = visibleSenderName,
                    lineText = visibleText,
                    timestampMs = entry.timestampMs.takeIf { it > 0L } ?: clock(),
                    deepLink = NotificationDeepLink(
                        destination = NotificationDestination.PRIVATE_IM,
                        targetId = targetId,
                        displayName = visibleSenderName,
                    ),
                    senderName = visibleSenderName,
                    replyPeerId = entry.fromId,
                    replySessionId = entry.sessionId,
                    countAsUnread = !isOpenInBubble,
                ) ?: return
                val replyAllowed = !privacyShieldActive && canSendIm(targetId)
                val postSnapshot = snapshot.copy(
                    suppressBubbleNotification = isOpenInBubble || snapshot.suppressBubbleNotification,
                    allowReply = replyAllowed,
                )
                postIncomingConversation(
                    snapshot = postSnapshot,
                    bypassCooldown = isKeywordMatch,
                    suppressForOpenBubble = isOpenInBubble,
                )
                syncSummary()
            }

            ChatKind.OBJECT_IM -> {
                if (!isKeywordMatch && !notifyPrivateIm.value) return
                val rawObjectName = entry.fromName.ifBlank { strings.fallbackScriptedObject }
                val visibleObjectName = if (privacyShieldActive) strings.redactedNotificationTitle else rawObjectName
                val visibleText = if (privacyShieldActive) strings.redactedNotificationBody else entry.text
                val targetId = entry.fromId ?: entry.sessionId
                val convoKey = targetId?.let { "obj_im:$it" } ?: "obj_im:name:${rawObjectName.lowercase()}"
                val snapshot = store.appendMessage(
                    conversationKey = convoKey,
                    baseChannel = BackgroundNotificationChannel.PRIVATE_IM,
                    deliveryChannel = deliveryChannel,
                    title = visibleObjectName,
                    lineText = visibleText,
                    timestampMs = entry.timestampMs.takeIf { it > 0L } ?: clock(),
                    deepLink = NotificationDeepLink(
                        destination = NotificationDestination.LOCAL_CHAT,
                        targetId = targetId,
                        displayName = visibleObjectName,
                    ),
                ) ?: return
                postIncomingConversation(snapshot.copy(allowReply = false), bypassCooldown = isKeywordMatch)
                syncSummary()
            }

            ChatKind.LOCAL -> {
                if (!isKeywordMatch && !notifyLocalChat.value) return
                val rawSenderName = entry.fromName.ifBlank { strings.fallbackNearby }
                val visibleSenderName = when {
                    privacyShieldActive -> strings.redactedChatSender
                    showNames || fromSelf -> rawSenderName
                    else -> strings.fallbackResident
                }
                val visibleTitle = if (privacyShieldActive) strings.redactedChatSender else strings.localChatTitle
                val visibleLine = if (privacyShieldActive) {
                    strings.redactedChatBody
                } else {
                    "$visibleSenderName: ${entry.text}"
                }
                val snapshot = store.appendMessage(
                    conversationKey = NotificationIdAllocator.KEY_LOCAL_CHAT,
                    baseChannel = BackgroundNotificationChannel.LOCAL_CHAT,
                    deliveryChannel = deliveryChannel,
                    title = visibleTitle,
                    lineText = visibleLine,
                    timestampMs = entry.timestampMs.takeIf { it > 0L } ?: clock(),
                    deepLink = NotificationDeepLink(
                        destination = NotificationDestination.LOCAL_CHAT,
                        displayName = visibleTitle,
                    ),
                ) ?: return
                postIncomingConversation(snapshot.copy(allowReply = false), bypassCooldown = isKeywordMatch)
                syncSummary()
            }

            ChatKind.SYSTEM -> Unit
        }
    }

    internal fun onIncomingConferenceMessage(sessionId: UUID, title: String, entry: ConferenceChatEntry) {
        if (appInForeground.value || session.doNotDisturb.value) return
        val senderId = entry.fromId
        if (senderId != null && senderId in mutedIdsProvider()) return
        val classification = AlertEventClassifier.classifyConferenceChat(entry, keywordMatcher = keywordMatcherProvider()) ?: return
        val isKeywordMatch = classification.backgroundChannel == AlertBackgroundChannel.KEYWORD_ALERTS
        if (!isKeywordMatch && !notifyPrivateIm.value) return
        val strings = stringsProvider()
        val privacyShieldActive = isPrivacyShieldActive()
        val showNames = canShowNames()
        val fromSelf = session.selfId != null && entry.fromId == session.selfId
        val cleanTitle = when {
            privacyShieldActive -> strings.redactedChatSender
            showNames -> title.ifBlank { strings.fallbackConference }
            else -> strings.fallbackConference
        }
        val sender = when {
            privacyShieldActive -> strings.redactedChatSender
            showNames || fromSelf -> entry.fromName.ifBlank { strings.fallbackResident }
            else -> strings.fallbackResident
        }
        val visibleText = if (privacyShieldActive) strings.redactedChatBody else entry.text
        val convoKey = conferenceChatKey(sessionId)
        val isOpenInBubble = isConversationOpenInBubble(convoKey)
        val snapshot = store.appendMessage(
            conversationKey = convoKey,
            baseChannel = BackgroundNotificationChannel.PRIVATE_IM,
            deliveryChannel = classification.backgroundChannel.toNotificationChannel(),
            title = cleanTitle,
            lineText = visibleText,
            timestampMs = entry.timestampMs.takeIf { it > 0L } ?: clock(),
            deepLink = NotificationDeepLink(
                destination = NotificationDestination.CONFERENCE_CHAT,
                targetId = sessionId,
                displayName = cleanTitle,
            ),
            senderName = sender,
            countAsUnread = !isOpenInBubble,
        ) ?: return
        val replyAllowed = !privacyShieldActive && canSendIm(sessionId)
        val postSnapshot = snapshot.copy(
            suppressBubbleNotification = isOpenInBubble || snapshot.suppressBubbleNotification,
            allowReply = replyAllowed,
        )
        postIncomingConversation(
            snapshot = postSnapshot,
            bypassCooldown = isKeywordMatch,
            suppressForOpenBubble = isOpenInBubble,
        )
        syncSummary()
    }

    internal fun onIncomingGroupMessage(groupId: UUID, groupName: String, entry: GroupChatEntry) {
        if (appInForeground.value || session.doNotDisturb.value) return
        if (isGroupMuted(groupId)) return
        val senderId = entry.fromId
        if (senderId != null && senderId in mutedIdsProvider()) return
        val classification = AlertEventClassifier.classifyGroupChat(entry, keywordMatcher = keywordMatcherProvider()) ?: return
        val isKeywordMatch = classification.backgroundChannel == AlertBackgroundChannel.KEYWORD_ALERTS
        if (!isKeywordMatch && !notifyGroupChat.value) return
        val strings = stringsProvider()
        val privacyShieldActive = isPrivacyShieldActive()
        val showNames = canShowNames()
        val fromSelf = session.selfId != null && entry.fromId == session.selfId
        val cleanGroup = if (privacyShieldActive) {
            strings.redactedChatSender
        } else {
            groupName.ifBlank { strings.fallbackGroup }
        }
        val sender = when {
            privacyShieldActive -> strings.redactedChatSender
            showNames || fromSelf -> entry.fromName.ifBlank { strings.fallbackMember }
            else -> strings.fallbackMember
        }
        val visibleText = if (privacyShieldActive) strings.redactedChatBody else entry.text
        val convoKey = groupChatKey(groupId)
        val isOpenInBubble = isConversationOpenInBubble(convoKey)
        val snapshot = store.appendMessage(
            conversationKey = convoKey,
            baseChannel = BackgroundNotificationChannel.GROUP_CHAT,
            deliveryChannel = classification.backgroundChannel.toNotificationChannel(),
            title = cleanGroup,
            lineText = visibleText,
            timestampMs = entry.timestampMs.takeIf { it > 0L } ?: clock(),
            deepLink = NotificationDeepLink(
                destination = NotificationDestination.GROUP_CHAT,
                targetId = groupId,
                displayName = cleanGroup,
            ),
            senderName = sender,
            countAsUnread = !isOpenInBubble,
        ) ?: return
        val replyAllowed = !privacyShieldActive && canSendIm(groupId)
        val postSnapshot = snapshot.copy(
            suppressBubbleNotification = isOpenInBubble || snapshot.suppressBubbleNotification,
            allowReply = replyAllowed,
        )
        postIncomingConversation(
            snapshot = postSnapshot,
            bypassCooldown = isKeywordMatch,
            suppressForOpenBubble = isOpenInBubble,
        )
        syncSummary()
    }

    fun onIncomingGroupNotice(notice: GroupNotice) {
        if (appInForeground.value || session.doNotDisturb.value || !notifyGroupChat.value) return
        if (isGroupMuted(notice.groupId)) return
        val classification = AlertEventClassifier.classifyGroupNotice(notice)
        val strings = stringsProvider()
        val privacyShieldActive = isPrivacyShieldActive()
        val showNames = canShowNames()
        val rawGroup = notice.groupName.trim().takeIf { it.isNotEmpty() && it != "—" }
            ?: session.groups.value.firstOrNull { it.id == notice.groupId }?.name?.trim()?.takeIf { it.isNotEmpty() }
            ?: strings.fallbackGroup
        val cleanGroup = if (privacyShieldActive) strings.redactedNotificationTitle else rawGroup
        val sender = when {
            privacyShieldActive -> strings.redactedNotificationTitle
            showNames -> notice.senderName.trim().ifBlank { rawGroup }
            else -> strings.fallbackMember
        }
        val noticeBody = if (privacyShieldActive) {
            strings.redactedNotificationBody
        } else {
            formatGroupNoticeLine(notice, strings)
        }
        val convoKey = groupChatKey(notice.groupId)
        val isOpenInBubble = isConversationOpenInBubble(convoKey)
        val snapshot = store.appendMessage(
            conversationKey = convoKey,
            baseChannel = BackgroundNotificationChannel.GROUP_CHAT,
            deliveryChannel = classification.backgroundChannel.toNotificationChannel(),
            title = cleanGroup,
            lineText = if (privacyShieldActive) noticeBody else "$sender: $noticeBody",
            timestampMs = notice.timestampMs.takeIf { it > 0L } ?: clock(),
            deepLink = NotificationDeepLink(
                destination = NotificationDestination.GROUP_CHAT,
                targetId = notice.groupId,
                displayName = cleanGroup,
                showNotices = true,
            ),
            entryKey = groupNoticeKey(notice),
            countAsUnread = !isOpenInBubble,
        ) ?: return
        val postSnapshot = snapshot.copy(
            suppressBubbleNotification = isOpenInBubble || snapshot.suppressBubbleNotification,
            allowReply = !privacyShieldActive && canSendIm(notice.groupId),
        )
        postIncomingConversation(postSnapshot, suppressForOpenBubble = isOpenInBubble)
        syncSummary()
    }

    internal fun onNewInventoryOffer(alertKey: String, summaryLine: String, timestampMs: Long = clock()) {
        val newlySeen = synchronized(seenWorldAlertKeys) { seenWorldAlertKeys.add(alertKey) }
        if (!newlySeen) return
        if (appInForeground.value || session.doNotDisturb.value || !notifyInventoryOffers.value) return
        val strings = stringsProvider()
        val privacyShieldActive = isPrivacyShieldActive()
        val title = if (privacyShieldActive) strings.redactedNotificationTitle else strings.inventoryOffersTitle
        val line = if (privacyShieldActive) strings.redactedNotificationBody else summaryLine
        val snapshot = store.appendMessage(
            conversationKey = NotificationIdAllocator.KEY_INVENTORY_OFFERS,
            baseChannel = BackgroundNotificationChannel.INVENTORY_OFFERS,
            title = title,
            lineText = line,
            timestampMs = timestampMs.takeIf { it > 0L } ?: clock(),
            deepLink = NotificationDeepLink(
                destination = NotificationDestination.WORLD_ALERTS,
                displayName = title,
            ),
            entryKey = alertKey,
        ) ?: return
        postIncomingConversation(snapshot)
        syncSummary()
    }

    internal fun onNewWorldAlert(alertKey: String, summaryLine: String, timestampMs: Long = clock()) {
        val newlySeen = synchronized(seenWorldAlertKeys) { seenWorldAlertKeys.add(alertKey) }
        if (!newlySeen) return
        if (appInForeground.value || session.doNotDisturb.value || !notifyWorldAlerts.value) return
        val strings = stringsProvider()
        val privacyShieldActive = isPrivacyShieldActive()
        val title = if (privacyShieldActive) strings.redactedNotificationTitle else strings.worldAlertsTitle
        val line = if (privacyShieldActive) strings.redactedNotificationBody else summaryLine
        val snapshot = store.appendMessage(
            conversationKey = NotificationIdAllocator.KEY_WORLD_ALERTS,
            baseChannel = BackgroundNotificationChannel.WORLD_ALERTS,
            title = title,
            lineText = line,
            timestampMs = timestampMs.takeIf { it > 0L } ?: clock(),
            deepLink = NotificationDeepLink(
                destination = NotificationDestination.WORLD_ALERTS,
                displayName = title,
            ),
            entryKey = alertKey,
        ) ?: return
        postIncomingConversation(snapshot)
        syncSummary()
    }

    internal fun onRadarPresenceAlert(alertKey: String, summaryLine: String, timestampMs: Long = clock()) {
        val newlySeen = synchronized(seenWorldAlertKeys) { seenWorldAlertKeys.add(alertKey) }
        if (!newlySeen) return
        if (appInForeground.value || session.doNotDisturb.value || !notifyRadarAlerts.value) return
        val strings = stringsProvider()
        val privacyShieldActive = isPrivacyShieldActive()
        val title = if (privacyShieldActive) strings.redactedNotificationTitle else strings.radarAlertsTitle
        val line = if (privacyShieldActive) strings.redactedNotificationBody else summaryLine
        val snapshot = store.appendMessage(
            conversationKey = NotificationIdAllocator.KEY_RADAR_ALERTS,
            baseChannel = BackgroundNotificationChannel.RADAR_ALERTS,
            title = title,
            lineText = line,
            timestampMs = timestampMs.takeIf { it > 0L } ?: clock(),
            deepLink = NotificationDeepLink(
                destination = NotificationDestination.LOCAL_CHAT,
                displayName = title,
            ),
            entryKey = alertKey,
        ) ?: return
        postIncomingConversation(snapshot)
        syncSummary()
    }

    internal fun onWorldAlertResolved(alertKey: String) {
        val _ = synchronized(seenWorldAlertKeys) {
            seenWorldAlertKeys.remove(alertKey)
        }
        val keysToCheck = listOf(
            NotificationIdAllocator.KEY_WORLD_ALERTS,
            NotificationIdAllocator.KEY_INVENTORY_OFFERS,
        )
        var changed = false
        for (conversationKey in keysToCheck) {
            val (cancelledId, updatedSnapshot) = store.removeEntry(
                conversationKey = conversationKey,
                entryKey = alertKey,
            )
            if (cancelledId != null) {
                clearAlertCooldown(conversationKey)
                poster.cancel(cancelledId)
                changed = true
            } else if (updatedSnapshot != null) {
                poster.postConversation(updatedSnapshot, onlyAlertOnce = true)
                changed = true
            }
        }
        if (changed) {
            syncSummary()
        }
    }

    private fun postIncomingConversation(
        snapshot: UnreadConversationSnapshot,
        bypassCooldown: Boolean = false,
        suppressForOpenBubble: Boolean = false,
    ) {
        val onlyAlertOnce = if (suppressForOpenBubble) {
            true
        } else {
            shouldSilenceBurst(
                conversationKey = snapshot.conversationKey,
                nowMs = clock(),
                bypassCooldown = bypassCooldown,
            )
        }
        poster.postConversation(snapshot, onlyAlertOnce = onlyAlertOnce)
    }

    private fun shouldSilenceBurst(
        conversationKey: String,
        nowMs: Long,
        bypassCooldown: Boolean = false,
    ): Boolean {
        if (alertCooldownMs <= 0L) return false
        return synchronized(lastAlertTimeByConversation) {
            if (bypassCooldown) {
                lastAlertTimeByConversation[conversationKey] = nowMs
                return@synchronized false
            }
            val lastAlertMs = lastAlertTimeByConversation[conversationKey]
            val withinCooldown = lastAlertMs != null && nowMs >= lastAlertMs && (nowMs - lastAlertMs) < alertCooldownMs
            if (!withinCooldown) {
                lastAlertTimeByConversation[conversationKey] = nowMs
            }
            withinCooldown
        }
    }

    private fun clearAlertCooldown(conversationKey: String) {
        synchronized(lastAlertTimeByConversation) {
            lastAlertTimeByConversation.remove(conversationKey)
            Unit
        }
    }

    private fun syncSummary() {
        val summary = store.summarySnapshot()
        if (summary == null) {
            poster.cancel(NotificationIdAllocator.SUMMARY_NOTIFICATION_ID)
        } else {
            poster.postSummary(summary)
        }
    }

    private fun observeChat() {
        scope.launch {
            var lastChatId = -1L
            var firstEmission = true
            chatFlow.collect { entries ->
                if (firstEmission) {
                    firstEmission = false
                    entries.filterNot { it.isHistorical }.maxOfOrNull { it.id }?.let { lastChatId = it }
                    return@collect
                }
                if (entries.isEmpty()) {
                    lastChatId = -1L
                    return@collect
                }
                val restoredMaxChatId = reconnectRestoreWatermarkFlow.value.maxChatId
                if (restoredMaxChatId > lastChatId) {
                    lastChatId = restoredMaxChatId
                }
                val live = entries.filterNot { it.isHistorical }
                val fresh = live.filter { it.id > lastChatId }
                live.maxOfOrNull { it.id }?.let { lastChatId = maxOf(lastChatId, it) }
                for (entry in fresh) {
                    onIncomingChatEntry(entry)
                }
            }
        }
    }

    private fun observeConferenceChat() {
        scope.launch {
            val lastIdsByConference = HashMap<UUID, Long>()
            var firstEmission = true
            conferenceChatFlow.collect { byConference ->
                if (firstEmission) {
                    firstEmission = false
                    for ((sid, list) in byConference) {
                        if (list.isNotEmpty()) {
                            lastIdsByConference[sid] = list.maxOf { it.id }
                        }
                    }
                    return@collect
                }
                if (byConference.isEmpty()) {
                    lastIdsByConference.clear()
                    return@collect
                }
                val restoredMaxIds = reconnectRestoreWatermarkFlow.value.maxConferenceChatIds
                lastIdsByConference.keys.retainAll(byConference.keys)
                for ((sid, list) in byConference) {
                    if (list.isEmpty()) {
                        lastIdsByConference.remove(sid)
                        continue
                    }
                    val lastId = maxOf(lastIdsByConference[sid] ?: -1L, restoredMaxIds[sid] ?: -1L)
                    val fresh = list.filter { it.id > lastId }
                    lastIdsByConference[sid] = maxOf(lastId, list.maxOf { it.id })
                    if (fresh.isEmpty()) continue
                    val title = session.conferenceSessions.value[sid]?.title ?: stringsProvider().fallbackConference
                    for (entry in fresh) {
                        onIncomingConferenceMessage(sid, title, entry)
                    }
                }
            }
        }
    }

    private fun observeGroupChat() {
        scope.launch {
            val lastIdsByGroup = HashMap<UUID, Long>()
            var firstEmission = true
            groupChatFlow.collect { byGroup ->
                if (firstEmission) {
                    firstEmission = false
                    for ((gid, list) in byGroup) {
                        list.filterNot { it.isHistorical }.maxOfOrNull { it.id }?.let {
                            lastIdsByGroup[gid] = it
                        }
                    }
                    return@collect
                }
                if (byGroup.isEmpty()) {
                    lastIdsByGroup.clear()
                    return@collect
                }
                val restoredMaxIds = reconnectRestoreWatermarkFlow.value.maxGroupChatIds
                lastIdsByGroup.keys.retainAll(byGroup.keys)
                for ((gid, list) in byGroup) {
                    val live = list.filterNot { it.isHistorical }
                    if (live.isEmpty()) {
                        lastIdsByGroup.remove(gid)
                        continue
                    }
                    val lastId = maxOf(lastIdsByGroup[gid] ?: -1L, restoredMaxIds[gid] ?: -1L)
                    val fresh = live.filter { it.id > lastId }
                    lastIdsByGroup[gid] = maxOf(lastId, live.maxOf { it.id })
                    if (fresh.isEmpty()) continue
                    val groupName = session.groups.value.firstOrNull { it.id == gid }?.name ?: stringsProvider().fallbackGroup
                    for (entry in fresh) {
                        onIncomingGroupMessage(gid, groupName, entry)
                    }
                }
            }
        }
    }

    private fun observeGroupNotices() {
        scope.launch {
            val seenNoticeIds = HashSet<UUID>()
            var firstEmission = true
            groupNoticesFlow.collect { notices ->
                if (notices.isEmpty()) {
                    seenNoticeIds.clear()
                    firstEmission = false
                    return@collect
                }
                if (firstEmission) {
                    firstEmission = false
                    for (notice in notices) seenNoticeIds.add(notice.id)
                    return@collect
                }
                val restoredNoticeIds = reconnectRestoreWatermarkFlow.value.restoredNoticeIds
                if (restoredNoticeIds.isNotEmpty()) {
                    val _ = seenNoticeIds.addAll(restoredNoticeIds)
                }
                for (notice in notices) {
                    if (!seenNoticeIds.add(notice.id)) continue
                    onIncomingGroupNotice(notice)
                }
            }
        }
    }

    private fun observeOffers() {
        scope.launch {
            var activeKeys = emptySet<String>()
            var firstEmission = true
            offersFlow.collect { offers ->
                val currentByKey = offers.associateBy { offerAlertKey(it) }
                if (firstEmission) {
                    firstEmission = false
                    activeKeys = currentByKey.keys
                    val _ = synchronized(seenWorldAlertKeys) { seenWorldAlertKeys.addAll(activeKeys) }
                    return@collect
                }
                val removed = activeKeys - currentByKey.keys
                for (key in removed) onWorldAlertResolved(key)
                val added = currentByKey.keys - activeKeys
                val strings = stringsProvider()
                for (key in added) {
                    val offer = currentByKey[key] ?: continue
                    val line = formatOfferLine(offer, strings, canShowNames = canShowNames())
                    when (AlertEventClassifier.classifyOffer(offer).backgroundChannel) {
                        AlertBackgroundChannel.INVENTORY_OFFERS -> onNewInventoryOffer(key, line)
                        else -> onNewWorldAlert(key, line)
                    }
                }
                activeKeys = currentByKey.keys
            }
        }
    }

    private fun observeDialogs() {
        scope.launch {
            var activeKeys = emptySet<String>()
            var firstEmission = true
            session.dialogs.collect { dialogs ->
                val currentByKey = dialogs.associateBy { dialogAlertKey(it) }
                if (firstEmission) {
                    firstEmission = false
                    activeKeys = currentByKey.keys
                    synchronized(seenWorldAlertKeys) { seenWorldAlertKeys.addAll(activeKeys) }
                    return@collect
                }
                val removed = activeKeys - currentByKey.keys
                for (key in removed) onWorldAlertResolved(key)
                val added = currentByKey.keys - activeKeys
                val strings = stringsProvider()
                for (key in added) {
                    val dialog = currentByKey[key] ?: continue
                    when (AlertEventClassifier.classifyDialog(dialog).backgroundChannel) {
                        AlertBackgroundChannel.INVENTORY_OFFERS -> onNewInventoryOffer(key, formatDialogLine(dialog, strings), dialog.receivedAt)
                        else -> onNewWorldAlert(key, formatDialogLine(dialog, strings), dialog.receivedAt)
                    }
                }
                activeKeys = currentByKey.keys
            }
        }
    }

    private fun observeScriptPermissions() {
        scope.launch {
            var activeKeys = emptySet<String>()
            var firstEmission = true
            session.scriptPermissions.collect { prompts ->
                val currentByKey = prompts.associateBy { permissionAlertKey(it) }
                if (firstEmission) {
                    firstEmission = false
                    activeKeys = currentByKey.keys
                    synchronized(seenWorldAlertKeys) { seenWorldAlertKeys.addAll(activeKeys) }
                    return@collect
                }
                val removed = activeKeys - currentByKey.keys
                for (key in removed) onWorldAlertResolved(key)
                val added = currentByKey.keys - activeKeys
                val strings = stringsProvider()
                for (key in added) {
                    val prompt = currentByKey[key] ?: continue
                    when (AlertEventClassifier.classifyScriptPermission(prompt).backgroundChannel) {
                        AlertBackgroundChannel.INVENTORY_OFFERS -> onNewInventoryOffer(key, formatPermissionLine(prompt, strings), prompt.receivedAt)
                        else -> onNewWorldAlert(key, formatPermissionLine(prompt, strings), prompt.receivedAt)
                    }
                }
                activeKeys = currentByKey.keys
            }
        }
    }

    private fun observeExperiencePermissions() {
        val _ = scope.launch {
            var activeKeys = emptySet<String>()
            var firstEmission = true
            experiencePermissionsFlow.collect { prompts ->
                val currentByKey = prompts.associateBy { experiencePermissionAlertKey(it) }
                if (firstEmission) {
                    firstEmission = false
                    activeKeys = currentByKey.keys
                    val _ = synchronized(seenWorldAlertKeys) { seenWorldAlertKeys.addAll(activeKeys) }
                    return@collect
                }
                val removed = activeKeys - currentByKey.keys
                for (key in removed) onWorldAlertResolved(key)
                val added = currentByKey.keys - activeKeys
                val strings = stringsProvider()
                for (key in added) {
                    val prompt = currentByKey[key] ?: continue
                    when (AlertEventClassifier.classifyExperiencePermission(prompt).backgroundChannel) {
                        AlertBackgroundChannel.INVENTORY_OFFERS ->
                            onNewInventoryOffer(key, formatExperiencePermissionLine(prompt, strings), prompt.receivedAt)

                        else ->
                            onNewWorldAlert(key, formatExperiencePermissionLine(prompt, strings), prompt.receivedAt)
                    }
                }
                activeKeys = currentByKey.keys
            }
        }
    }

    private fun observeScriptTeleportRequests() {
        scope.launch {
            var sequence = 0L
            scriptTeleportRequestsFlow.collect { request ->
                val key = "script_tp:${++sequence}:${request.objectName}:${request.simName}:${request.x}:${request.y}:${request.z}"
                val strings = stringsProvider()
                val line = formatScriptTeleportRequestLine(request, strings, canShowLocation = canShowLocation())
                when (AlertEventClassifier.classifyScriptTeleportRequest(request).backgroundChannel) {
                    AlertBackgroundChannel.INVENTORY_OFFERS -> onNewInventoryOffer(key, line, clock())
                    else -> onNewWorldAlert(key, line, clock())
                }
            }
        }
    }

    private fun observeNotifications() {
        scope.launch {
            var activeUnreadKeys = emptySet<String>()
            var firstEmission = true
            session.notifications.collect { records ->
                val unreadByKey = records
                    .filter {
                        it.status == NotificationStatus.UNREAD &&
                            it.kind != NotificationKind.MISSED_VOICE_CALL &&
                            it.kind != NotificationKind.GROUP_NOTICE &&
                            it.kind != NotificationKind.FRIEND_PRESENCE &&
                            it.kind != NotificationKind.OFFER
                    }
                    .associateBy { recordAlertKey(it) }
                if (firstEmission) {
                    firstEmission = false
                    activeUnreadKeys = unreadByKey.keys
                    synchronized(seenWorldAlertKeys) { seenWorldAlertKeys.addAll(activeUnreadKeys) }
                    return@collect
                }
                val resolved = activeUnreadKeys - unreadByKey.keys
                for (key in resolved) onWorldAlertResolved(key)
                val added = unreadByKey.keys - activeUnreadKeys
                val strings = stringsProvider()
                for (key in added) {
                    val record = unreadByKey[key] ?: continue
                    onNewWorldAlert(key, formatNotificationRecordLine(record, strings), record.timestampMs)
                }
                activeUnreadKeys = unreadByKey.keys
            }
        }
    }

    private fun observeLogoutForTrackedReplies() {
        scope.launch {
            sessionStateFlow.collect { state ->
                if (state == ConnectionState.LOGGING_OUT) {
                    clearTrackedDirectReplies()
                }
            }
        }
    }

    companion object {
        const val GROUP_KEY_MESSAGES = "linkpoint_messages"
        const val DEFAULT_ALERT_COOLDOWN_MS = 5_000L

        /** Legacy camelCase channel IDs from the retired parallel chat notification manager. */
        val RETIRED_LEGACY_CHANNEL_IDS: List<String> = listOf(
            "localChat",
            "groupChat",
            "privateIM",
        )

        /** Legacy unversioned snake_case channel IDs replaced by versioned `*_vN` channels. */
        val LEGACY_UNVERSIONED_CHANNEL_IDS: List<String> = listOf(
            "private_im",
            "group_chat",
            "local_chat",
            "inventory_offers",
            "world_alerts",
        )

        /** All retired legacy channel IDs deleted once on startup so Android Settings shows only 5 channels. */
        val LEGACY_CHANNEL_IDS: List<String> = RETIRED_LEGACY_CHANNEL_IDS + LEGACY_UNVERSIONED_CHANNEL_IDS

        fun privateImKey(targetId: UUID): String = "im:$targetId"
        fun conferenceChatKey(sessionId: UUID): String = "conference:$sessionId"
        fun groupChatKey(groupId: UUID): String = "group:$groupId"
        fun conversationKeyFor(deepLink: NotificationDeepLink?): String? {
            val targetId = deepLink?.targetId ?: return null
            return when (deepLink.destination) {
                NotificationDestination.PRIVATE_IM -> privateImKey(targetId)
                NotificationDestination.GROUP_CHAT -> groupChatKey(targetId)
                NotificationDestination.CONFERENCE_CHAT -> conferenceChatKey(targetId)
                else -> null
            }
        }
        internal fun groupNoticeKey(notice: GroupNotice): String = "notice:${notice.id}"

        internal fun formatGroupNoticeLine(
            notice: GroupNotice,
            strings: BackgroundNotificationStrings = BackgroundNotificationStrings(),
        ): String = buildString {
            val subject = notice.subject.trim()
            val body = notice.body.trim().replace('\n', ' ')
            if (subject.isNotEmpty()) append(strings.groupNoticeSubject(subject))
            if (body.isNotEmpty()) {
                if (isNotEmpty()) append(" — ")
                append(body)
            }
            if (isEmpty()) append(strings.groupNoticeEmpty)
        }

        internal fun offerAlertKey(offer: PendingOffer): String = "offer:${offer.id}"

        internal fun dialogAlertKey(dialog: ScriptDialog): String = "dlg:${dialog.objectId}:${dialog.channel}:${dialog.receivedAt}"

        internal fun permissionAlertKey(prompt: ScriptPermissionPrompt): String = "perm:${prompt.taskId}:${prompt.itemId}:${prompt.questions}"

        internal fun experiencePermissionAlertKey(prompt: ExperiencePermissionPrompt): String = "exp_perm:${prompt.experienceId}"

        internal fun recordAlertKey(record: NotificationRecord): String = when (record.kind) {
            NotificationKind.OFFER -> "offer:${record.referenceId ?: record.id}"

            NotificationKind.SCRIPT_DIALOG -> record.referenceId ?: "notif:${record.id}"

            NotificationKind.SCRIPT_PERMISSION,
            NotificationKind.EXPERIENCE_PERMISSION,
            -> record.referenceId ?: "notif:${record.id}"

            NotificationKind.GROUP_NOTICE -> "notice:${record.referenceId ?: record.id}"

            NotificationKind.SIMULATOR_ALERT,
            NotificationKind.WEB_LINK,
            -> "notif:${record.id}"

            NotificationKind.MISSED_VOICE_CALL -> "missed_call:${record.referenceId ?: record.id}"

            NotificationKind.FRIEND_PRESENCE -> "friend_presence:${record.senderId ?: record.id}"
        }

        internal fun formatOfferLine(
            offer: PendingOffer,
            strings: BackgroundNotificationStrings = BackgroundNotificationStrings(),
            canShowNames: Boolean = true,
        ): String {
            fun senderLabel(raw: String): String = if (canShowNames) {
                raw.ifBlank { strings.fallbackResident }
            } else {
                strings.fallbackResident
            }
            return when (offer) {
                is PendingOffer.Lure ->
                    strings.offerLure(
                        senderLabel(offer.fromName),
                        offer.text.ifBlank { strings.offerLureFallback },
                    )

                is PendingOffer.TeleportRequest ->
                    strings.offerTeleportRequest(
                        senderLabel(offer.fromName),
                        offer.text.ifBlank { strings.offerTeleportRequestFallback },
                    )

                is PendingOffer.Friend ->
                    strings.offerFriend(senderLabel(offer.fromName))

                is PendingOffer.InventoryOffer ->
                    strings.offerInventory(
                        offer.assetTypeLabel,
                        senderLabel(offer.fromName),
                        offer.text.ifBlank { strings.offerInventoryItemFallback },
                    )

                is PendingOffer.GroupInvitation ->
                    strings.offerGroupInvite(
                        offer.groupName.ifBlank { strings.fallbackGroup },
                        senderLabel(offer.fromName),
                    )

                is PendingOffer.ConferenceInvitation ->
                    strings.offerConferenceInvite(
                        offer.sessionName.ifBlank { strings.fallbackConference },
                        senderLabel(offer.fromName),
                    )
            }
        }

        internal fun formatDialogLine(
            dialog: ScriptDialog,
            strings: BackgroundNotificationStrings = BackgroundNotificationStrings(),
        ): String {
            val obj = dialog.objectName.ifBlank { strings.fallbackScriptedObject }
            val msg = dialog.message.trim().replace('\n', ' ').ifBlank { strings.dialogMessageFallback }
            return "$obj: $msg"
        }

        internal fun formatPermissionLine(
            prompt: ScriptPermissionPrompt,
            strings: BackgroundNotificationStrings = BackgroundNotificationStrings(),
        ): String {
            val obj = prompt.objectName.ifBlank { strings.fallbackScriptedObject }
            val perms = prompt.permissionLabels.joinToString(", ").ifBlank { strings.permissionFallback }
            return if (prompt.isDebitRequest) {
                strings.permissionDebit(obj, perms)
            } else {
                strings.permissionRequest(obj, perms)
            }
        }

        internal fun formatExperiencePermissionLine(
            prompt: ExperiencePermissionPrompt,
            strings: BackgroundNotificationStrings = BackgroundNotificationStrings(),
        ): String {
            val title = prompt.displayTitle.trim().ifBlank { strings.fallbackScriptedObject }
            val detail = prompt.displayDescription.trim().replace('\n', ' ').ifBlank { strings.permissionFallback }
            return strings.permissionRequest(title, detail)
        }

        internal fun formatNotificationRecordLine(
            record: NotificationRecord,
            strings: BackgroundNotificationStrings = BackgroundNotificationStrings(),
        ): String {
            val title = record.title.trim()
            val body = record.body.trim().replace('\n', ' ')
            return when {
                title.isNotEmpty() && body.isNotEmpty() -> "$title: $body"
                title.isNotEmpty() -> title
                body.isNotEmpty() -> body
                else -> strings.worldAlertFallback
            }
        }

        internal fun formatScriptTeleportRequestLine(
            request: app.linkpoint.core.model.ScriptTeleportRequestEvent,
            strings: BackgroundNotificationStrings = BackgroundNotificationStrings(),
            locale: Locale = Locale.getDefault(),
            canShowLocation: Boolean = true,
        ): String {
            val obj = request.objectName.trim().ifBlank { strings.fallbackScriptedObject }
            if (!canShowLocation) {
                return strings.offerTeleportRequest(obj, strings.offerTeleportRequestFallback)
            }
            val sim = request.simName.trim().ifBlank { "—" }
            return "${LocaleFormatters.isolateBidi(obj, locale)} ${LocaleFormatters.directionalArrow(locale)} ${LocaleFormatters.isolateBidi(sim, locale)} (${request.x}, ${request.y}, ${request.z})"
        }

        /** Builds an Android intent that opens system notification settings for [channel] at [revision]. */
        fun buildChannelSettingsIntent(
            packageName: String,
            channel: BackgroundNotificationChannel,
            revision: Int = 1,
        ): Intent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            putExtra(Settings.EXTRA_CHANNEL_ID, channel.versionedChannelId(revision))
        }
    }
}

/**
 * Registers the five canonical [BackgroundNotificationChannel] entries and deletes retired
 * legacy channel IDs (`localChat`, `groupChat`, `privateIM`) so Android system settings show
 * only the consolidated channels.
 */
internal fun registerBackgroundChannels(
    createChannel: (BackgroundNotificationChannel) -> Unit,
    deleteLegacyChannel: (String) -> Unit,
) {
    for (ch in BackgroundNotificationChannel.entries) {
        createChannel(ch)
    }
    for (legacyId in BackgroundNotificationManager.RETIRED_LEGACY_CHANNEL_IDS) {
        deleteLegacyChannel(legacyId)
    }
}

internal fun registerChannelsAndDeleteLegacy(
    deleteChannel: (String) -> Unit,
    createChannel: (BackgroundNotificationChannel, String, String?) -> Unit,
    configProvider: (BackgroundNotificationChannel) -> BackgroundNotificationChannelConfig = {
        BackgroundNotificationChannelConfig()
    },
) {
    for (legacyId in BackgroundNotificationManager.LEGACY_CHANNEL_IDS) {
        try {
            deleteChannel(legacyId)
        } catch (_: Exception) {
            // Ignore OEM NotificationManager failures when cleaning up orphaned legacy channels.
        }
    }
    for (ch in BackgroundNotificationChannel.entries) {
        val cfg = configProvider(ch)
        createChannel(ch, ch.versionedChannelId(cfg.normalizedRevision), cfg.toneUri)
    }
}

/**
 * Normalizes a persisted or picker-supplied notification tone URI into its canonical tri-state
 * representation: `null` for blank or the system default notification URI,
 * [Prefs.NOTIFICATION_TONE_SILENT] for silent, or a trimmed custom URI.
 */
internal fun normalizeNotificationToneUri(
    toneUri: String?,
    systemDefaultUri: String? = runCatching {
        RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)?.toString()
    }.getOrNull(),
): String? {
    val normalized = Prefs.normalizeNotificationToneUri(toneUri) ?: return null
    if (Prefs.isSilentNotificationTone(normalized)) return Prefs.NOTIFICATION_TONE_SILENT
    val normalizedDefault = systemDefaultUri?.trim()?.takeIf { it.isNotEmpty() }
    if (normalizedDefault != null && normalized == normalizedDefault) return null
    return normalized
}

/**
 * Rotates a category's Android `NotificationChannel` to [nextRevision] with [toneUri], creating
 * the new versioned channel before deleting the prior channel ID so no gap exists without a valid
 * channel on API 26+ devices. Returns the newly registered versioned channel ID.
 */
internal fun rotateVersionedChannel(
    channel: BackgroundNotificationChannel,
    previousRevision: Int,
    nextRevision: Int,
    toneUri: String?,
    deleteChannel: (String) -> Unit,
    createChannel: (BackgroundNotificationChannel, String, String?) -> Unit,
): String {
    val priorId = channel.versionedChannelId(previousRevision)
    val nextId = channel.versionedChannelId(nextRevision)
    createChannel(channel, nextId, toneUri)
    if (priorId != nextId) {
        try {
            deleteChannel(priorId)
        } catch (_: Exception) {
            // Ignore OEM NotificationManager failures when deleting prior channel revision.
        }
    }
    return nextId
}

internal fun AlertBackgroundChannel.toNotificationChannel(): BackgroundNotificationChannel = when (this) {
    AlertBackgroundChannel.PRIVATE_IM -> BackgroundNotificationChannel.PRIVATE_IM
    AlertBackgroundChannel.GROUP_CHAT -> BackgroundNotificationChannel.GROUP_CHAT
    AlertBackgroundChannel.LOCAL_CHAT -> BackgroundNotificationChannel.LOCAL_CHAT
    AlertBackgroundChannel.INVENTORY_OFFERS -> BackgroundNotificationChannel.INVENTORY_OFFERS
    AlertBackgroundChannel.WORLD_ALERTS -> BackgroundNotificationChannel.WORLD_ALERTS
    AlertBackgroundChannel.RADAR_ALERTS -> BackgroundNotificationChannel.RADAR_ALERTS
    AlertBackgroundChannel.KEYWORD_ALERTS -> BackgroundNotificationChannel.KEYWORD_ALERTS
    AlertBackgroundChannel.MCP_APPROVALS -> BackgroundNotificationChannel.MCP_APPROVALS
}
