package app.linkpoint.viewer

import app.linkpoint.core.mcp.McpPendingApproval
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConferenceChatEntry
import app.linkpoint.core.model.ExperiencePermissionPrompt
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.GroupNotice
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationRecord
import app.linkpoint.core.model.PaymentDirection
import app.linkpoint.core.model.PaymentNotice
import app.linkpoint.core.model.PaymentStatus
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.model.RadarPresenceEvent
import app.linkpoint.core.model.ScriptDialog
import app.linkpoint.core.model.ScriptPermissionPrompt
import app.linkpoint.core.model.ScriptTeleportRequestEvent
import app.linkpoint.viewer.audio.UiSoundCategory
import app.linkpoint.viewer.audio.UiSoundCooldownBucket
import app.linkpoint.viewer.audio.UiSoundEffect
import java.util.UUID

/**
 * Priority tier for classified incoming alerts, separating routine traffic from high-priority
 * direct messages, alerts, keyword matches, and financial permission prompts.
 */
enum class AlertPriority {
    LOW,
    NORMAL,
    HIGH,
    CRITICAL,
}

/**
 * Pure-Kotlin background notification channel classification shared between foreground audio
 * routing and [BackgroundNotificationManager] so both stay in sync without Android framework
 * dependencies.
 */
enum class AlertBackgroundChannel {
    PRIVATE_IM,
    GROUP_CHAT,
    LOCAL_CHAT,
    INVENTORY_OFFERS,
    WORLD_ALERTS,
    RADAR_ALERTS,
    KEYWORD_ALERTS,
    MCP_APPROVALS,
}

/**
 * Unified classification of an incoming world/chat/notification event into its foreground
 * [UiSoundEffect] (and derived [UiSoundCategory]), background notification channel, optional
 * mute-filter [senderId], Do Not Disturb policy, [AlertPriority], and isolated [cooldownBucket].
 */
data class AlertClassification(
    val soundEffect: UiSoundEffect,
    val backgroundChannel: AlertBackgroundChannel,
    val senderId: UUID? = null,
    val respectDoNotDisturb: Boolean = true,
    val priority: AlertPriority = AlertPriority.NORMAL,
    val cooldownBucket: UiSoundCooldownBucket = UiSoundCooldownBucket.defaultFor(soundEffect),
) {
    val soundCategory: UiSoundCategory get() = soundEffect.category
}

/**
 * Pure-Kotlin single source of truth classifying incoming chat, conference, group notice, offer,
 * script dialog, script permission, payment, and presented notification events for both
 * [ForegroundAlertRouter] and [BackgroundNotificationManager].
 */
object AlertEventClassifier {

    fun classifyChatKind(kind: ChatKind): AlertClassification? = when (kind) {
        ChatKind.IM,
        ChatKind.OBJECT_IM,
        -> AlertClassification(
            soundEffect = UiSoundEffect.IM_RECEIVED,
            backgroundChannel = AlertBackgroundChannel.PRIVATE_IM,
            priority = AlertPriority.HIGH,
            cooldownBucket = UiSoundCooldownBucket.PRIVATE_IM,
        )

        ChatKind.LOCAL -> AlertClassification(
            soundEffect = UiSoundEffect.CHAT_MESSAGE,
            backgroundChannel = AlertBackgroundChannel.LOCAL_CHAT,
            priority = AlertPriority.LOW,
            cooldownBucket = UiSoundCooldownBucket.LOCAL_CHAT,
        )

        ChatKind.SYSTEM -> null
    }

    fun classifyChat(
        entry: ChatEntry,
        keywordMatcher: KeywordAlertMatcher? = null,
    ): AlertClassification? {
        if (entry.outgoing || entry.isHistorical) return null
        val scope = when (entry.kind) {
            ChatKind.LOCAL -> KeywordAlertScope.LOCAL_CHAT
            ChatKind.IM, ChatKind.OBJECT_IM -> KeywordAlertScope.PRIVATE_IM
            ChatKind.SYSTEM -> return null
        }
        if (keywordMatcher != null && keywordMatcher.matches(entry.text, scope)) {
            return AlertClassification(
                soundEffect = UiSoundEffect.KEYWORD_ALERT,
                backgroundChannel = AlertBackgroundChannel.KEYWORD_ALERTS,
                senderId = entry.fromId,
                priority = AlertPriority.CRITICAL,
                cooldownBucket = UiSoundCooldownBucket.KEYWORD_ALERT,
            )
        }
        return classifyChatKind(entry.kind)?.copy(senderId = entry.fromId)
    }

    fun classifyGroupChat(
        entry: GroupChatEntry,
        keywordMatcher: KeywordAlertMatcher? = null,
    ): AlertClassification? {
        if (entry.outgoing || entry.isHistorical) return null
        if (keywordMatcher != null && keywordMatcher.matches(entry.text, KeywordAlertScope.GROUP_CHAT)) {
            return AlertClassification(
                soundEffect = UiSoundEffect.KEYWORD_ALERT,
                backgroundChannel = AlertBackgroundChannel.KEYWORD_ALERTS,
                senderId = entry.fromId,
                priority = AlertPriority.CRITICAL,
                cooldownBucket = UiSoundCooldownBucket.KEYWORD_ALERT,
            )
        }
        return AlertClassification(
            soundEffect = UiSoundEffect.IM_RECEIVED,
            backgroundChannel = AlertBackgroundChannel.GROUP_CHAT,
            senderId = entry.fromId,
            priority = AlertPriority.NORMAL,
            cooldownBucket = UiSoundCooldownBucket.IM_AND_GROUPS,
        )
    }

    fun classifyConferenceChat(
        entry: ConferenceChatEntry,
        keywordMatcher: KeywordAlertMatcher? = null,
    ): AlertClassification? {
        if (entry.outgoing) return null
        if (keywordMatcher != null && keywordMatcher.matches(entry.text, KeywordAlertScope.PRIVATE_IM)) {
            return AlertClassification(
                soundEffect = UiSoundEffect.KEYWORD_ALERT,
                backgroundChannel = AlertBackgroundChannel.KEYWORD_ALERTS,
                senderId = entry.fromId,
                priority = AlertPriority.CRITICAL,
                cooldownBucket = UiSoundCooldownBucket.KEYWORD_ALERT,
            )
        }
        return AlertClassification(
            soundEffect = UiSoundEffect.IM_RECEIVED,
            backgroundChannel = AlertBackgroundChannel.PRIVATE_IM,
            senderId = entry.fromId,
            priority = AlertPriority.HIGH,
            cooldownBucket = UiSoundCooldownBucket.PRIVATE_IM,
        )
    }

    fun classifyGroupNotice(notice: GroupNotice): AlertClassification = AlertClassification(
        soundEffect = UiSoundEffect.GROUP_NOTICE,
        backgroundChannel = AlertBackgroundChannel.GROUP_CHAT,
        senderId = notice.groupId,
        priority = AlertPriority.NORMAL,
        cooldownBucket = UiSoundCooldownBucket.IM_AND_GROUPS,
    )

    fun classifyOffer(offer: PendingOffer): AlertClassification = when (offer) {
        is PendingOffer.InventoryOffer -> AlertClassification(
            soundEffect = UiSoundEffect.OFFER_RECEIVED,
            backgroundChannel = AlertBackgroundChannel.INVENTORY_OFFERS,
            senderId = offer.fromAgentId,
            priority = AlertPriority.NORMAL,
            cooldownBucket = UiSoundCooldownBucket.INVENTORY_AND_COMMERCE,
        )

        is PendingOffer.Lure,
        is PendingOffer.TeleportRequest,
        is PendingOffer.Friend,
        is PendingOffer.GroupInvitation,
        is PendingOffer.ConferenceInvitation,
        -> AlertClassification(
            soundEffect = UiSoundEffect.ALERT,
            backgroundChannel = AlertBackgroundChannel.WORLD_ALERTS,
            senderId = offer.fromAgentId,
            priority = AlertPriority.HIGH,
            cooldownBucket = UiSoundCooldownBucket.ALERT,
        )
    }

    fun classifyDialog(dialog: ScriptDialog): AlertClassification = AlertClassification(
        soundEffect = UiSoundEffect.ALERT,
        backgroundChannel = AlertBackgroundChannel.WORLD_ALERTS,
        senderId = dialog.objectId,
        priority = AlertPriority.HIGH,
        cooldownBucket = UiSoundCooldownBucket.ALERT,
    )

    fun classifyScriptPermission(prompt: ScriptPermissionPrompt): AlertClassification = AlertClassification(
        soundEffect = UiSoundEffect.ALERT,
        backgroundChannel = AlertBackgroundChannel.WORLD_ALERTS,
        senderId = prompt.taskId,
        priority = if (prompt.isDebitRequest) AlertPriority.CRITICAL else AlertPriority.HIGH,
        cooldownBucket = if (prompt.isDebitRequest) {
            UiSoundCooldownBucket.DEBIT_ALERT
        } else {
            UiSoundCooldownBucket.ALERT
        },
    )

    fun classifyExperiencePermission(prompt: ExperiencePermissionPrompt): AlertClassification = AlertClassification(
        soundEffect = UiSoundEffect.ALERT,
        backgroundChannel = AlertBackgroundChannel.WORLD_ALERTS,
        senderId = prompt.objectId ?: prompt.ownerId,
        priority = AlertPriority.HIGH,
        cooldownBucket = UiSoundCooldownBucket.ALERT,
    )

    fun classifyScriptTeleportRequest(request: ScriptTeleportRequestEvent): AlertClassification = AlertClassification(
        soundEffect = UiSoundEffect.ALERT,
        backgroundChannel = AlertBackgroundChannel.WORLD_ALERTS,
        senderId = null,
        respectDoNotDisturb = true,
        priority = AlertPriority.HIGH,
        cooldownBucket = UiSoundCooldownBucket.ALERT,
    )

    fun classifyRadarPresence(event: RadarPresenceEvent): AlertClassification = AlertClassification(
        soundEffect = UiSoundEffect.ALERT,
        backgroundChannel = AlertBackgroundChannel.RADAR_ALERTS,
        senderId = event.avatarId,
        respectDoNotDisturb = true,
        cooldownBucket = UiSoundCooldownBucket.RADAR_ALERT,
    )

    fun classifyMcpApproval(approval: McpPendingApproval): AlertClassification = AlertClassification(
        soundEffect = UiSoundEffect.ALERT,
        backgroundChannel = AlertBackgroundChannel.MCP_APPROVALS,
        senderId = null,
        respectDoNotDisturb = true,
        priority = AlertPriority.HIGH,
        cooldownBucket = UiSoundCooldownBucket.MCP_APPROVAL,
    )

    fun classifyPaymentNotice(notice: PaymentNotice): AlertClassification? = when (notice.status) {
        PaymentStatus.RECEIVED -> AlertClassification(
            soundEffect = UiSoundEffect.PAYMENT,
            backgroundChannel = AlertBackgroundChannel.INVENTORY_OFFERS,
            senderId = if (notice.direction == PaymentDirection.INCOMING) notice.targetId else null,
            respectDoNotDisturb = true,
            priority = AlertPriority.NORMAL,
            cooldownBucket = UiSoundCooldownBucket.INVENTORY_AND_COMMERCE,
        )

        PaymentStatus.CONFIRMED -> AlertClassification(
            soundEffect = UiSoundEffect.PAYMENT,
            backgroundChannel = AlertBackgroundChannel.INVENTORY_OFFERS,
            senderId = null,
            respectDoNotDisturb = false,
            priority = AlertPriority.NORMAL,
            cooldownBucket = UiSoundCooldownBucket.INVENTORY_AND_COMMERCE,
        )

        PaymentStatus.SENT,
        PaymentStatus.FAILED,
        -> null
    }

    /**
     * Classifies a [NotificationRecord] presented by [NotificationPresentationCoordinator].
     *
     * `GROUP_NOTICE` returns `null` here because live group notice audio is owned exclusively by
     * [ForegroundAlertRouter]'s `groupNotices` stream, avoiding duplicate chimes.
     */
    fun classifyPresentedNotification(record: NotificationRecord): AlertClassification? = when (record.kind) {
        NotificationKind.SIMULATOR_ALERT,
        NotificationKind.WEB_LINK,
        -> AlertClassification(
            soundEffect = UiSoundEffect.ALERT,
            backgroundChannel = AlertBackgroundChannel.WORLD_ALERTS,
            senderId = parseUuidOrNull(record.senderId),
            priority = AlertPriority.HIGH,
            cooldownBucket = UiSoundCooldownBucket.ALERT,
        )

        NotificationKind.GROUP_NOTICE,
        NotificationKind.FRIEND_PRESENCE,
        NotificationKind.OFFER,
        NotificationKind.SCRIPT_DIALOG,
        NotificationKind.SCRIPT_PERMISSION,
        NotificationKind.EXPERIENCE_PERMISSION,
        NotificationKind.MISSED_VOICE_CALL,
        -> null
    }

    private fun parseUuidOrNull(raw: String?): UUID? = raw?.trim()?.takeIf { it.isNotEmpty() }?.let { runCatching { UUID.fromString(it) }.getOrNull() }
}
