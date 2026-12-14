package app.linkpoint.viewer

import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConferenceChatEntry
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.GroupNotice
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationRecord
import app.linkpoint.core.model.PaymentDirection
import app.linkpoint.core.model.PaymentNotice
import app.linkpoint.core.model.PaymentStatus
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.model.ScriptDialog
import app.linkpoint.core.model.ScriptPermissionPrompt
import app.linkpoint.viewer.audio.UiSoundCategory
import app.linkpoint.viewer.audio.UiSoundEffect
import java.util.UUID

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
}

/**
 * Unified classification of an incoming world/chat/notification event into its foreground
 * [UiSoundEffect] (and derived [UiSoundCategory]), background notification channel, optional
 * mute-filter [senderId], and Do Not Disturb policy.
 */
data class AlertClassification(
    val soundEffect: UiSoundEffect,
    val backgroundChannel: AlertBackgroundChannel,
    val senderId: UUID? = null,
    val respectDoNotDisturb: Boolean = true,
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
        )

        ChatKind.LOCAL -> AlertClassification(
            soundEffect = UiSoundEffect.CHAT_MESSAGE,
            backgroundChannel = AlertBackgroundChannel.LOCAL_CHAT,
        )

        ChatKind.SYSTEM -> null
    }

    fun classifyChat(entry: ChatEntry): AlertClassification? {
        if (entry.outgoing || entry.isHistorical) return null
        return classifyChatKind(entry.kind)?.copy(senderId = entry.fromId)
    }

    fun classifyGroupChat(entry: GroupChatEntry): AlertClassification? {
        if (entry.outgoing || entry.isHistorical) return null
        return AlertClassification(
            soundEffect = UiSoundEffect.IM_RECEIVED,
            backgroundChannel = AlertBackgroundChannel.GROUP_CHAT,
            senderId = entry.fromId,
        )
    }

    fun classifyConferenceChat(entry: ConferenceChatEntry): AlertClassification? {
        if (entry.outgoing) return null
        return AlertClassification(
            soundEffect = UiSoundEffect.IM_RECEIVED,
            backgroundChannel = AlertBackgroundChannel.PRIVATE_IM,
            senderId = entry.fromId,
        )
    }

    fun classifyGroupNotice(notice: GroupNotice): AlertClassification = AlertClassification(
        soundEffect = UiSoundEffect.GROUP_NOTICE,
        backgroundChannel = AlertBackgroundChannel.GROUP_CHAT,
        senderId = notice.groupId,
    )

    fun classifyOffer(offer: PendingOffer): AlertClassification = when (offer) {
        is PendingOffer.InventoryOffer -> AlertClassification(
            soundEffect = UiSoundEffect.OFFER_RECEIVED,
            backgroundChannel = AlertBackgroundChannel.INVENTORY_OFFERS,
            senderId = offer.fromAgentId,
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
        )
    }

    fun classifyDialog(dialog: ScriptDialog): AlertClassification = AlertClassification(
        soundEffect = UiSoundEffect.ALERT,
        backgroundChannel = AlertBackgroundChannel.WORLD_ALERTS,
        senderId = dialog.objectId,
    )

    fun classifyScriptPermission(prompt: ScriptPermissionPrompt): AlertClassification = AlertClassification(
        soundEffect = UiSoundEffect.ALERT,
        backgroundChannel = AlertBackgroundChannel.WORLD_ALERTS,
        senderId = prompt.taskId,
    )

    fun classifyPaymentNotice(notice: PaymentNotice): AlertClassification? = when (notice.status) {
        PaymentStatus.RECEIVED -> AlertClassification(
            soundEffect = UiSoundEffect.PAYMENT,
            backgroundChannel = AlertBackgroundChannel.INVENTORY_OFFERS,
            senderId = if (notice.direction == PaymentDirection.INCOMING) notice.targetId else null,
            respectDoNotDisturb = true,
        )

        PaymentStatus.CONFIRMED -> AlertClassification(
            soundEffect = UiSoundEffect.PAYMENT,
            backgroundChannel = AlertBackgroundChannel.INVENTORY_OFFERS,
            senderId = null,
            respectDoNotDisturb = false,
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
        )

        NotificationKind.GROUP_NOTICE,
        NotificationKind.OFFER,
        NotificationKind.SCRIPT_DIALOG,
        NotificationKind.SCRIPT_PERMISSION,
        NotificationKind.MISSED_VOICE_CALL,
        -> null
    }

    private fun parseUuidOrNull(raw: String?): UUID? = raw?.trim()?.takeIf { it.isNotEmpty() }?.let { runCatching { UUID.fromString(it) }.getOrNull() }
}
