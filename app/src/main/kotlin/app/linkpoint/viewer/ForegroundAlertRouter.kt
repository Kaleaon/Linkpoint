package app.linkpoint.viewer

import app.linkpoint.core.mcp.McpPendingApproval
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ConferenceChatEntry
import app.linkpoint.core.model.ExperiencePermissionPrompt
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.GroupNotice
import app.linkpoint.core.model.NotificationRecord
import app.linkpoint.core.model.PaymentNotice
import app.linkpoint.core.model.PaymentStatus
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.model.RadarPresenceEvent
import app.linkpoint.core.model.ScriptDialog
import app.linkpoint.core.model.ScriptPermissionPrompt
import app.linkpoint.core.model.ScriptTeleportRequestEvent
import app.linkpoint.viewer.audio.SpokenAlertEvent
import app.linkpoint.viewer.audio.UiSoundCooldownBucket
import app.linkpoint.viewer.audio.UiSoundEffect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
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
        cooldownBucket: UiSoundCooldownBucket,
    ) -> Unit,
    private val radarPresenceEvents: SharedFlow<RadarPresenceEvent> = MutableSharedFlow(),
    private val shouldPlayRadarPresenceSound: (RadarPresenceEvent) -> Boolean = { false },
    private val keywordMatcherProvider: () -> KeywordAlertMatcher? = { null },
    private val scriptTeleportRequests: SharedFlow<ScriptTeleportRequestEvent> = MutableSharedFlow(),
    private val isGroupMuted: (UUID) -> Boolean = { false },
    private val mcpPendingApprovals: StateFlow<List<McpPendingApproval>> = MutableStateFlow(emptyList()),
    private val isMcpApprovalsEnabled: () -> Boolean = { true },
    private val isInPictureInPictureMode: () -> Boolean = { false },
    private val isPrivacyShieldActive: () -> Boolean = { false },
    private val experiencePermissions: StateFlow<List<ExperiencePermissionPrompt>> = MutableStateFlow(emptyList()),
    private val onSpokenAlert: (SpokenAlertEvent) -> Unit = {},
    private val shouldSpeakRadarPresence: (RadarPresenceEvent) -> Boolean = shouldPlayRadarPresenceSound,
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
        observeExperiencePermissions()
        observePaymentNotices()
        observeGroupNotices()
        observeRadarPresence()
        observeMcpPendingApprovals()
        observeScriptTeleportRequests()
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
        if (PrivacyShieldPolicy.shouldSuppressAlertSound(classification.soundEffect, isPrivacyShieldActive())) {
            return
        }
        val channel = classification.backgroundChannel.takeIf {
            classification.soundEffect != UiSoundEffect.PAYMENT
        }
        playSound(
            classification.soundEffect,
            classification.senderId,
            classification.respectDoNotDisturb,
            channel,
            classification.cooldownBucket,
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
                    val classification = AlertEventClassifier.classifyChat(entry, keywordMatcher = keywordMatcherProvider())
                    dispatch(classification)
                    if (classification != null) {
                        onSpokenAlert(SpokenAlertEvent.Chat(entry = entry, classification = classification))
                    }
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
                        if (isGroupMuted(gid)) continue
                        val classification = AlertEventClassifier.classifyGroupChat(entry, keywordMatcher = keywordMatcherProvider())
                        dispatch(classification)
                        if (classification != null) {
                            onSpokenAlert(SpokenAlertEvent.GroupChat(entry = entry, classification = classification))
                        }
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
                        val classification = AlertEventClassifier.classifyConferenceChat(entry, keywordMatcher = keywordMatcherProvider())
                        dispatch(classification)
                        if (classification != null) {
                            onSpokenAlert(SpokenAlertEvent.ConferenceChat(entry = entry, classification = classification))
                        }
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
                        val classification = AlertEventClassifier.classifyDialog(dialog)
                        dispatch(classification)
                        onSpokenAlert(SpokenAlertEvent.ScriptDialogAlert(dialog = dialog, classification = classification))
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

    private fun observeExperiencePermissions() {
        val _ = scope.launch {
            var activeExperienceIds = emptySet<UUID>()
            var firstEmission = true
            experiencePermissions.collect { prompts ->
                val currentIds = prompts.mapTo(HashSet()) { it.experienceId }
                if (firstEmission) {
                    firstEmission = false
                    activeExperienceIds = currentIds
                    return@collect
                }
                if (prompts.isEmpty()) {
                    activeExperienceIds = emptySet()
                    return@collect
                }
                for (prompt in prompts) {
                    if (prompt.experienceId !in activeExperienceIds) {
                        dispatch(AlertEventClassifier.classifyExperiencePermission(prompt))
                    }
                }
                activeExperienceIds = currentIds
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
                        if (isGroupMuted(notice.groupId)) continue
                        dispatch(AlertEventClassifier.classifyGroupNotice(notice))
                    }
                }
            }
        }
    }

    private fun observeRadarPresence() {
        val _ = scope.launch {
            radarPresenceEvents.collect { event ->
                val playChime = shouldPlayRadarPresenceSound(event)
                val speak = shouldSpeakRadarPresence(event)
                if (playChime || speak) {
                    val classification = AlertEventClassifier.classifyRadarPresence(event)
                    if (playChime) {
                        dispatch(classification)
                    }
                    if (speak) {
                        onSpokenAlert(SpokenAlertEvent.RadarPresence(event = event, classification = classification))
                    }
                }
            }
        }
    }

    private fun observeMcpPendingApprovals() {
        val _ = scope.launch {
            var activeApprovalIds = emptySet<String>()
            var firstEmission = true
            mcpPendingApprovals.collect { approvals ->
                val currentIds = approvals.mapTo(HashSet()) { it.id }
                if (firstEmission) {
                    firstEmission = false
                    activeApprovalIds = currentIds
                    return@collect
                }
                if (approvals.isEmpty()) {
                    activeApprovalIds = emptySet()
                    return@collect
                }
                for (approval in approvals) {
                    if (approval.id !in activeApprovalIds && isMcpApprovalsEnabled() && !isInPictureInPictureMode()) {
                        dispatch(AlertEventClassifier.classifyMcpApproval(approval))
                    }
                }
                activeApprovalIds = currentIds
            }
        }
    }

    private fun observeScriptTeleportRequests() {
        val _ = scope.launch {
            scriptTeleportRequests.collect { request ->
                dispatch(AlertEventClassifier.classifyScriptTeleportRequest(request))
            }
        }
    }

    companion object {
        internal fun dialogKey(dialog: ScriptDialog): String = "dlg:${dialog.objectId}:${dialog.channel}:${dialog.receivedAt}"

        internal fun permissionKey(prompt: ScriptPermissionPrompt): String = "perm:${prompt.taskId}:${prompt.itemId}:${prompt.questions}:${prompt.receivedAt}"
    }
}
