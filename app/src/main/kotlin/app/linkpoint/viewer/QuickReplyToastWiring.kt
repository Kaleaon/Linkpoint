package app.linkpoint.viewer

import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ConferenceChatEntry
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.GroupChatEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Live-arrival wiring for foreground quick-reply toasts: observes the
 * same session chat flows [BackgroundNotificationManager] observes,
 * with the same first-emission baseline and empty-list reset, so
 * history replay and reconnect catch-up never pop a toast. Each fresh
 * entry is shaped by [QuickReplyToastArrivalMapper] and offered to
 * [controller] with a [QuickReplyToastContext] sampled at arrival
 * from the host providers, mirroring the background path's
 * suppression inputs: Do Not Disturb, per-kind notification toggles,
 * muted senders, silenced groups, the conversation already open on
 * screen, and conversations open in a bubble.
 *
 * The background path only posts while the app is backgrounded; this
 * path only shows while it is foregrounded (the policy enforces
 * that), so one message never alerts twice. While the Privacy Shield
 * is active arrivals are dropped outright rather than shown redacted:
 * a quick-reply card whose text cannot be read cannot be answered.
 *
 * Disconnecting clears every visible toast: a reply target from a
 * dead session must not stay answerable.
 *
 * Resident names on the card follow the RLVa `@shownames` gate sampled
 * per arrival via [canShowNames]; the mapper collapses hidden names
 * to the localized fallbacks while identity stays untouched.
 */
class QuickReplyToastWiring(
    private val scope: CoroutineScope,
    private val controller: QuickReplyToastController,
    private val chat: StateFlow<List<ChatEntry>>,
    private val groupChat: StateFlow<Map<UUID, List<GroupChatEntry>>>,
    private val conferenceChat: StateFlow<Map<UUID, List<ConferenceChatEntry>>>,
    private val connectionState: StateFlow<ConnectionState>,
    private val fallbacksProvider: () -> QuickReplyToastFallbacks,
    private val selfIdProvider: () -> UUID?,
    private val appInForeground: () -> Boolean,
    private val doNotDisturb: () -> Boolean,
    private val notificationsEnabled: (QuickReplyToastKind) -> Boolean,
    private val mutedIds: () -> Set<UUID>,
    private val isGroupMuted: (UUID) -> Boolean,
    private val openConversationKey: () -> String?,
    private val openBubbleConversationKeys: () -> Set<String>,
    private val isPrivacyShieldActive: () -> Boolean,
    private val canShowNames: () -> Boolean,
    private val groupNameProvider: (UUID) -> String,
    private val conferenceTitleProvider: (UUID) -> String,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val draftStore: ChatDraftStore? = null,
) {
    private var started = false

    fun start() {
        synchronized(this) {
            if (started) return
            started = true
        }
        observeChat()
        observeGroupChat()
        observeConferenceChat()
        draftStore?.let { store ->
            scope.launch {
                store.drafts.collect { drafts ->
                    controller.syncDrafts(drafts)
                }
            }
        }
        scope.launch {
            connectionState.collect { state ->
                if (state == ConnectionState.DISCONNECTED) {
                    controller.clear()
                }
            }
        }
    }

    /**
     * Offers one mapped arrival to the controller with a context
     * sampled now. Returns null when the Privacy Shield drops the
     * arrival before the policy ever sees it.
     */
    internal fun onArrival(arrival: QuickReplyToastArrival): QuickReplyToastOfferResult? {
        if (isPrivacyShieldActive()) return null
        val nowMs = clock()
        val muted = mutedIds()
        val mutedKeys = muted.mapTo(mutableSetOf()) { "im:$it" }
        val senderId = arrival.candidate.senderId
            ?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        if (senderId != null && senderId in muted) {
            mutedKeys += arrival.candidate.conversationKey
        }
        if (arrival.candidate.kind == QuickReplyToastKind.GROUP_IM &&
            arrival.replyTargetId?.let(isGroupMuted) == true
        ) {
            mutedKeys += arrival.candidate.conversationKey
        }
        return controller.offer(
            candidate = arrival.candidate,
            title = arrival.title,
            text = arrival.text,
            replyTargetId = arrival.replyTargetId,
            replyPeerName = arrival.replyPeerName,
            context = QuickReplyToastContext(
                nowMs = nowMs,
                appInForeground = appInForeground(),
                doNotDisturb = doNotDisturb(),
                notificationsEnabled = notificationsEnabled(arrival.candidate.kind),
                openConversationKey = openConversationKey(),
                openBubbleConversationKeys = openBubbleConversationKeys(),
                mutedConversationKeys = mutedKeys,
            ),
        )
    }

    private fun observeChat() {
        scope.launch {
            var lastChatId = -1L
            var firstEmission = true
            chat.collect { entries ->
                if (firstEmission) {
                    firstEmission = false
                    entries.filterNot { it.isHistorical }
                        .maxOfOrNull { it.id }?.let { lastChatId = it }
                    return@collect
                }
                if (entries.isEmpty()) {
                    lastChatId = -1L
                    return@collect
                }
                val live = entries.filterNot { it.isHistorical }
                val fresh = live.filter { it.id > lastChatId }
                live.maxOfOrNull { it.id }?.let { lastChatId = maxOf(lastChatId, it) }
                val nowMs = clock()
                for (entry in fresh) {
                    QuickReplyToastArrivalMapper.fromChatEntry(
                        entry,
                        fallbacksProvider(),
                        selfIdProvider(),
                        canShowNames(),
                        nowMs,
                    )?.let(::onArrival)
                }
            }
        }
    }

    private fun observeGroupChat() {
        scope.launch {
            val lastIdsByGroup = HashMap<UUID, Long>()
            var firstEmission = true
            groupChat.collect { byGroup ->
                if (firstEmission) {
                    firstEmission = false
                    for ((gid, list) in byGroup) {
                        list.filterNot { it.isHistorical }
                            .maxOfOrNull { it.id }?.let { lastIdsByGroup[gid] = it }
                    }
                    return@collect
                }
                if (byGroup.isEmpty()) {
                    lastIdsByGroup.clear()
                    return@collect
                }
                lastIdsByGroup.keys.retainAll(byGroup.keys)
                val nowMs = clock()
                for ((gid, list) in byGroup) {
                    val live = list.filterNot { it.isHistorical }
                    if (live.isEmpty()) {
                        lastIdsByGroup.remove(gid)
                        continue
                    }
                    val lastId = lastIdsByGroup[gid] ?: -1L
                    val fresh = live.filter { it.id > lastId }
                    lastIdsByGroup[gid] = maxOf(lastId, live.maxOf { it.id })
                    for (entry in fresh) {
                        QuickReplyToastArrivalMapper.fromGroupChatEntry(
                            entry,
                            groupNameProvider(gid),
                            fallbacksProvider(),
                            selfIdProvider(),
                            canShowNames(),
                            nowMs,
                        )?.let(::onArrival)
                    }
                }
            }
        }
    }

    private fun observeConferenceChat() {
        scope.launch {
            val lastIdsByConference = HashMap<UUID, Long>()
            var firstEmission = true
            conferenceChat.collect { byConference ->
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
                lastIdsByConference.keys.retainAll(byConference.keys)
                val nowMs = clock()
                for ((sid, list) in byConference) {
                    if (list.isEmpty()) {
                        lastIdsByConference.remove(sid)
                        continue
                    }
                    val lastId = lastIdsByConference[sid] ?: -1L
                    val fresh = list.filter { it.id > lastId }
                    lastIdsByConference[sid] = maxOf(lastId, list.maxOf { it.id })
                    for (entry in fresh) {
                        QuickReplyToastArrivalMapper.fromConferenceChatEntry(
                            entry,
                            conferenceTitleProvider(sid),
                            fallbacksProvider(),
                            selfIdProvider(),
                            canShowNames(),
                            nowMs,
                        )?.let(::onArrival)
                    }
                }
            }
        }
    }
}
