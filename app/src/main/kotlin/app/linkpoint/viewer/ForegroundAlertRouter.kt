package app.linkpoint.viewer

import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ConferenceChatEntry
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.GroupNotice
import app.linkpoint.core.model.NotificationRecord
import app.linkpoint.core.model.PaymentNotice
import app.linkpoint.core.model.PaymentStatus
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.model.ScriptDialog
import app.linkpoint.core.model.ScriptPermissionPrompt
import app.linkpoint.viewer.audio.UiSoundEffect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure-Kotlin centralized foreground sound router owned by [ViewerHost].
 *
 * Observes live session flows after initial state replay (seeding seen IDs on the first emission
 * without playing historical chimes) and routes every foreground event through
 * [AlertEventClassifier] to [playSound], which enforces [app.linkpoint.viewer.audio.UiSoundPolicy].
 */
class ForegroundAlertRouter(
    private val scope: CoroutineScope,
    private val chat: StateFlow<List<ChatEntry>>,
    private val groupChat: StateFlow<Map<UUID, List<GroupChatEntry>>>,
    private val conferenceChat: StateFlow<Map<UUID, List<ConferenceChatEntry>>>,
    private val offers: StateFlow<List<PendingOffer>>,
    private val dialogs: StateFlow<List<ScriptDialog>>,
    private val scriptPermissions: StateFlow<List<ScriptPermissionPrompt>>,
    private val paymentNotices: StateFlow<List<PaymentNotice>>,
    private val groupNotices: StateFlow<List<GroupNotice>>,
    private val playSound: (
        effect: UiSoundEffect,
        senderId: UUID?,
        respectDoNotDisturb: Boolean,
        channel: AlertBackgroundChannel?,
    ) -> Unit,
) {
    private val started = AtomicBoolean(false)

    /** Starts collecting all foreground alert flows idempotently. */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        observeChat()
        observeGroupChat()
        observeConferenceChat()
        observeOffers()
        observeDialogs()
        observeScriptPermissions()
        observePaymentNotices()
        observeGroupNotices()
    }

    /**
     * Sound callback invoked by [NotificationPresentationCoordinator] when a live notification is
     * presented on screen. Plays [UiSoundEffect.ALERT] for `SIMULATOR_ALERT` and `WEB_LINK` while
     * skipping `GROUP_NOTICE` so live group notices emit a single `GROUP_NOTICE` chime from
     * [observeGroupNotices].
     */
    fun onNotificationPresented(record: NotificationRecord) {
        dispatch(AlertEventClassifier.classifyPresentedNotification(record))
    }

    private fun dispatch(classification: AlertClassification?) {
        if (classification == null) return
        val channel = classification.backgroundChannel.takeIf {
            classification.soundEffect != UiSoundEffect.PAYMENT
        }
        playSound(
            classification.soundEffect,
            classification.senderId,
            classification.respectDoNotDisturb,
            channel,
        )
    }

    private fun observeChat() {
        val _ = scope.launch {
            var lastSoundedChatId = Long.MIN_VALUE
            var firstEmission = true
            chat.collect { entries ->
                if (firstEmission) {
                    firstEmission = false
                    lastSoundedChatId =
                        entries.filterNot { it.isHistorical }.maxOfOrNull { it.id } ?: Long.MIN_VALUE
                    return@collect
                }
                if (entries.isEmpty()) {
                    lastSoundedChatId = Long.MIN_VALUE
                    return@collect
                }
                for (entry in entries) {
                    if (entry.isHistorical) continue
                    if (entry.id <= lastSoundedChatId) continue
                    lastSoundedChatId = entry.id
                    dispatch(AlertEventClassifier.classifyChat(entry))
                }
            }
        }
    }

    private fun observeGroupChat() {
        val _ = scope.launch {
            val lastSoundedGroupIds = HashMap<UUID, Long>()
            var firstEmission = true
            groupChat.collect { byGroup ->
                if (firstEmission) {
                    firstEmission = false
                    for ((gid, list) in byGroup) {
                        list.filterNot { it.isHistorical }.maxOfOrNull { it.id }?.let { maxId ->
                            lastSoundedGroupIds[gid] = maxId
                        }
                    }
                    return@collect
                }
                if (byGroup.isEmpty()) {
                    lastSoundedGroupIds.clear()
                    return@collect
                }
                val _ = lastSoundedGroupIds.keys.retainAll(byGroup.keys)
                for ((gid, list) in byGroup) {
                    var lastId = lastSoundedGroupIds[gid] ?: Long.MIN_VALUE
                    for (entry in list) {
                        if (entry.isHistorical) continue
                        if (entry.id <= lastId) continue
                        lastId = entry.id
                        dispatch(AlertEventClassifier.classifyGroupChat(entry))
                    }
                    if (lastId != Long.MIN_VALUE) {
                        lastSoundedGroupIds[gid] = lastId
                    }
                }
            }
        }
    }

    private fun observeConferenceChat() {
        val _ = scope.launch {
            val lastSoundedConferenceIds = HashMap<UUID, Long>()
            var firstEmission = true
            conferenceChat.collect { byConference ->
                if (firstEmission) {
                    firstEmission = false
                    for ((sid, list) in byConference) {
                        list.maxOfOrNull { it.id }?.let { maxId ->
                            lastSoundedConferenceIds[sid] = maxId
                        }
                    }
                    return@collect
                }
                if (byConference.isEmpty()) {
                    lastSoundedConferenceIds.clear()
                    return@collect
                }
                val _ = lastSoundedConferenceIds.keys.retainAll(byConference.keys)
                for ((sid, list) in byConference) {
                    if (list.isEmpty()) {
                        val _ = lastSoundedConferenceIds.remove(sid)
                        continue
                    }
                    var lastId = lastSoundedConferenceIds[sid] ?: Long.MIN_VALUE
                    for (entry in list) {
                        if (entry.id <= lastId) continue
                        lastId = entry.id
                        dispatch(AlertEventClassifier.classifyConferenceChat(entry))
                    }
                    if (lastId != Long.MIN_VALUE) {
                        lastSoundedConferenceIds[sid] = lastId
                    }
                }
            }
        }
    }

    private fun observeOffers() {
        val _ = scope.launch {
            var activeOfferIds = emptySet<UUID>()
            var firstEmission = true
            offers.collect { currentOffers ->
                val currentIds = currentOffers.mapTo(HashSet()) { it.id }
                if (firstEmission) {
                    firstEmission = false
                    activeOfferIds = currentIds
                    return@collect
                }
                if (currentOffers.isEmpty()) {
                    activeOfferIds = emptySet()
                    return@collect
                }
                for (offer in currentOffers) {
                    if (offer.id !in activeOfferIds) {
                        dispatch(AlertEventClassifier.classifyOffer(offer))
                    }
                }
                activeOfferIds = currentIds
            }
        }
    }

    private fun observeDialogs() {
        val _ = scope.launch {
            var activeDialogKeys = emptySet<String>()
            var firstEmission = true
            dialogs.collect { currentDialogs ->
                val currentKeys = currentDialogs.mapTo(HashSet()) { dialogKey(it) }
                if (firstEmission) {
                    firstEmission = false
                    activeDialogKeys = currentKeys
                    return@collect
                }
                if (currentDialogs.isEmpty()) {
                    activeDialogKeys = emptySet()
                    return@collect
                }
                for (dialog in currentDialogs) {
                    if (dialogKey(dialog) !in activeDialogKeys) {
                        dispatch(AlertEventClassifier.classifyDialog(dialog))
                    }
                }
                activeDialogKeys = currentKeys
            }
        }
    }

    private fun observeScriptPermissions() {
        val _ = scope.launch {
            var activePermissionKeys = emptySet<String>()
            var firstEmission = true
            scriptPermissions.collect { prompts ->
                val currentKeys = prompts.mapTo(HashSet()) { permissionKey(it) }
                if (firstEmission) {
                    firstEmission = false
                    activePermissionKeys = currentKeys
                    return@collect
                }
                if (prompts.isEmpty()) {
                    activePermissionKeys = emptySet()
                    return@collect
                }
                for (prompt in prompts) {
                    if (permissionKey(prompt) !in activePermissionKeys) {
                        dispatch(AlertEventClassifier.classifyScriptPermission(prompt))
                    }
                }
                activePermissionKeys = currentKeys
            }
        }
    }

    private fun observePaymentNotices() {
        val _ = scope.launch {
            val seenReceivedIds = HashSet<Long>()
            val seenConfirmedIds = HashSet<Long>()
            var firstEmission = true
            paymentNotices.collect { notices ->
                if (firstEmission) {
                    firstEmission = false
                    for (notice in notices) {
                        when (notice.status) {
                            PaymentStatus.RECEIVED -> {
                                val _ = seenReceivedIds.add(notice.id)
                            }

                            PaymentStatus.CONFIRMED -> {
                                val _ = seenConfirmedIds.add(notice.id)
                            }

                            PaymentStatus.SENT,
                            PaymentStatus.FAILED,
                            -> Unit
                        }
                    }
                    return@collect
                }
                if (notices.isEmpty()) {
                    seenReceivedIds.clear()
                    seenConfirmedIds.clear()
                    return@collect
                }
                for (notice in notices) {
                    val isNew = when (notice.status) {
                        PaymentStatus.RECEIVED -> seenReceivedIds.add(notice.id)
                        PaymentStatus.CONFIRMED -> seenConfirmedIds.add(notice.id)
                        PaymentStatus.SENT, PaymentStatus.FAILED -> false
                    }
                    if (isNew) {
                        dispatch(AlertEventClassifier.classifyPaymentNotice(notice))
                    }
                }
            }
        }
    }

    private fun observeGroupNotices() {
        val _ = scope.launch {
            val seenNoticeIds = HashSet<UUID>()
            var firstEmission = true
            groupNotices.collect { notices ->
                if (firstEmission) {
                    firstEmission = false
                    for (notice in notices) {
                        val _ = seenNoticeIds.add(notice.id)
                    }
                    return@collect
                }
                if (notices.isEmpty()) {
                    seenNoticeIds.clear()
                    return@collect
                }
                for (notice in notices) {
                    if (seenNoticeIds.add(notice.id)) {
                        dispatch(AlertEventClassifier.classifyGroupNotice(notice))
                    }
                }
            }
        }
    }

    companion object {
        internal fun dialogKey(dialog: ScriptDialog): String = "dlg:${dialog.objectId}:${dialog.channel}:${dialog.receivedAt}"

        internal fun permissionKey(prompt: ScriptPermissionPrompt): String = "perm:${prompt.taskId}:${prompt.itemId}:${prompt.questions}:${prompt.receivedAt}"
    }
}
