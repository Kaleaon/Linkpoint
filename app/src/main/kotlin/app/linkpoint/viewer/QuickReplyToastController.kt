package app.linkpoint.viewer

import app.linkpoint.core.model.ConnectionState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/** Outcome of attempting to send a reply from a foreground quick-reply toast. */
sealed interface QuickReplySendResult {
    /** Reply was handed to the active session. */
    data object Sent : QuickReplySendResult

    /** Draft was blank after trimming; nothing was sent. */
    data object EmptyMessage : QuickReplySendResult
}

/** Typed failure reasons surfaced inline on [QuickReplyToastCard]. */
sealed interface QuickReplySendFailure : QuickReplySendResult {
    /** Session is not currently in [app.linkpoint.core.model.ConnectionState.CONNECTED]. */
    data object Offline : QuickReplySendFailure

    /** Active RLVa `@sendim` restriction blocks messaging this target. */
    data object RlvaRestricted : QuickReplySendFailure

    /** Toast has no resolvable peer, group, or conference target UUID. */
    data object MissingTarget : QuickReplySendFailure

    /** Underlying session send threw an exception. */
    data class TransportError(val detail: String? = null) : QuickReplySendFailure
}

/** One quick-reply toast currently on screen. */
data class QuickReplyToastItem(
    val coalesceKey: String,
    val kind: QuickReplyToastKind,
    val conversationKey: String,
    val title: String,
    val latestText: String,
    val senderId: String? = null,
    val messageCount: Int = 1,
    val firstShownAtMs: Long,
    val lastShownAtMs: Long,
    val expiresAtMs: Long,
    val replyFocused: Boolean = false,
    val draft: String = "",
    /** Who a quick reply goes to (peer, group, or conference session). */
    val replyTargetId: UUID? = null,
    /**
     * Raw peer name for the reply's history label; never rendered, so
     * an RLVa-gated [title] does not leak the fallback into history.
     */
    val replyPeerName: String? = null,
    /** Transient failure from the last send attempt; cleared on edit or retry. */
    val sendError: QuickReplySendFailure? = null,
) {
    /**
     * A toast the resident is actively answering never expires or gets
     * evicted from under them: focus in the reply field, or a typed
     * draft, both pause expiry until the reply is sent or cleared.
     */
    val expiryPaused: Boolean
        get() = replyFocused || draft.isNotBlank()

    /** Shared [ChatDraftStore] key for this toast's thread, or null when target is missing. */
    fun draftKey(): ChatDraftKey? {
        val targetId = replyTargetId ?: return null
        return when (kind) {
            QuickReplyToastKind.PRIVATE_IM -> ChatDraftKey.Im(targetId)
            QuickReplyToastKind.GROUP_IM -> ChatDraftKey.Group(targetId)
            QuickReplyToastKind.CONFERENCE_IM -> ChatDraftKey.Conference(targetId)
        }
    }
}

/** Outcome of [QuickReplyToastController.offer]. */
data class QuickReplyToastOfferResult(
    val decision: QuickReplyToastDecision,
    /** The toast now on screen for this conversation, if any. */
    val item: QuickReplyToastItem? = null,
    /** Toast evicted to make room under the visible cap, if any. */
    val evicted: QuickReplyToastItem? = null,
    /**
     * True when the policy said SHOW but every visible toast was being
     * answered, so the new toast was dropped rather than evicting a
     * draft. The message itself is unaffected; only the toast is lost.
     */
    val droppedForProtectedCap: Boolean = false,
)

/**
 * Resolves proactive send-unavailability for [item] before the resident taps Send.
 * Returns null when sending is currently permitted.
 */
internal fun resolveQuickReplyAvailabilityFailure(
    item: QuickReplyToastItem,
    connectionState: ConnectionState,
    rlvaEnabled: Boolean,
    canSendIm: (UUID) -> Boolean,
): QuickReplySendFailure? {
    val targetId = item.replyTargetId ?: return QuickReplySendFailure.MissingTarget
    if (connectionState != ConnectionState.CONNECTED) return QuickReplySendFailure.Offline
    if (rlvaEnabled && !canSendIm(targetId)) return QuickReplySendFailure.RlvaRestricted
    return null
}

/**
 * Evaluates and dispatches a quick reply for [item], returning a typed [QuickReplySendResult].
 * Pure enough to unit-test without an Android [ViewerHost] instance.
 */
internal fun evaluateQuickReplySend(
    item: QuickReplyToastItem,
    text: String,
    connectionState: ConnectionState,
    rlvaEnabled: Boolean,
    canSendIm: (UUID) -> Boolean,
    dispatch: (QuickReplyToastKind, UUID, String, String) -> Unit,
): QuickReplySendResult {
    val targetId = item.replyTargetId ?: return QuickReplySendFailure.MissingTarget
    val cleanText = text.trim()
    if (cleanText.isEmpty()) return QuickReplySendResult.EmptyMessage
    if (connectionState != ConnectionState.CONNECTED) return QuickReplySendFailure.Offline
    if (rlvaEnabled && !canSendIm(targetId)) return QuickReplySendFailure.RlvaRestricted
    return runCatching {
        dispatch(item.kind, targetId, cleanText, item.replyPeerName ?: item.title)
    }.fold(
        onSuccess = { QuickReplySendResult.Sent },
        onFailure = { QuickReplySendFailure.TransportError(it.message) },
    )
}

/**
 * Host state for foreground IM/group quick-reply toasts: the visible
 * list [QuickReplyToastPolicy] decides against, plus expiry, eviction,
 * coalescing, and reply-draft protection.
 *
 * The controller owns no timers. The host renders [items], calls
 * [pruneExpired] when [nextExpiryMs] comes due (or on any tick), and
 * feeds arrivals through [offer] with a context sampled at arrival;
 * the visible-set fields of that context are overridden from the
 * controller's own state so they can never disagree with what is on
 * screen. All entry points are synchronized; arrivals, dismissals,
 * and focus changes may come from different threads.
 */
class QuickReplyToastController(
    private val draftStore: ChatDraftStore? = null,
) {
    private val lock = Any()
    private val _items = MutableStateFlow<List<QuickReplyToastItem>>(emptyList())
    val items: StateFlow<List<QuickReplyToastItem>> = _items.asStateFlow()

    private val lastShownAtByCoalesceKey = HashMap<String, Long>()

    fun offer(
        candidate: QuickReplyToastCandidate,
        title: String,
        text: String,
        context: QuickReplyToastContext,
        replyTargetId: UUID? = null,
        replyPeerName: String? = null,
    ): QuickReplyToastOfferResult = synchronized(lock) {
        pruneExpiredLocked(context.nowMs)
        val current = _items.value
        val decision = QuickReplyToastPolicy.decide(
            candidate,
            context.copy(
                visibleCoalesceKeys = current.mapTo(mutableSetOf()) { it.coalesceKey },
                lastShownAtByCoalesceKey = HashMap(lastShownAtByCoalesceKey),
                visibleToastCount = current.size,
            ),
        )
        when (decision.action) {
            QuickReplyToastAction.SUPPRESS -> QuickReplyToastOfferResult(decision)

            QuickReplyToastAction.COALESCE_INTO_VISIBLE,
            QuickReplyToastAction.SHOW,
            -> presentLocked(candidate, title, text, context.nowMs, decision, replyTargetId, replyPeerName)
        }
    }

    private fun presentLocked(
        candidate: QuickReplyToastCandidate,
        title: String,
        text: String,
        nowMs: Long,
        decision: QuickReplyToastDecision,
        replyTargetId: UUID?,
        replyPeerName: String?,
    ): QuickReplyToastOfferResult {
        val current = _items.value.toMutableList()
        val existingIndex = current.indexOfFirst { it.coalesceKey == decision.coalesceKey }
        if (existingIndex >= 0) {
            // Same conversation already on screen (coalesced, or shown
            // again after the window): fold into that card instead of
            // stacking a duplicate, preserving any draft and focus.
            val existing = current.removeAt(existingIndex)
            val resolvedTargetId = replyTargetId ?: existing.replyTargetId
            val updatedBase = existing.copy(
                title = title.trim().ifBlank { existing.title },
                latestText = text.trim(),
                senderId = candidate.senderId ?: existing.senderId,
                messageCount = existing.messageCount + 1,
                lastShownAtMs = nowMs,
                expiresAtMs = maxOf(existing.expiresAtMs, decision.expiresAtMs),
                replyTargetId = resolvedTargetId,
                replyPeerName = replyPeerName ?: existing.replyPeerName,
            )
            val syncedDraft = resolveSharedDraftLocked(updatedBase)
            val updated = if (syncedDraft != updatedBase.draft) {
                updatedBase.copy(draft = syncedDraft)
            } else {
                updatedBase
            }
            current.add(updated)
            lastShownAtByCoalesceKey[decision.coalesceKey] = nowMs
            _items.value = current
            return QuickReplyToastOfferResult(decision, item = updated)
        }

        var evicted: QuickReplyToastItem? = null
        if (decision.evictOldestVisible || current.size >= QuickReplyToastPolicy.MAX_VISIBLE_TOASTS) {
            val evictIndex = current.indexOfFirst { !isExpiryPausedLocked(it) }
            if (evictIndex < 0) {
                return QuickReplyToastOfferResult(decision, droppedForProtectedCap = true)
            }
            evicted = current.removeAt(evictIndex)
        }
        val baseItem = QuickReplyToastItem(
            coalesceKey = decision.coalesceKey,
            kind = candidate.kind,
            conversationKey = candidate.conversationKey.trim(),
            title = title.trim(),
            latestText = text.trim(),
            senderId = candidate.senderId,
            firstShownAtMs = nowMs,
            lastShownAtMs = nowMs,
            expiresAtMs = decision.expiresAtMs,
            replyTargetId = replyTargetId,
            replyPeerName = replyPeerName,
        )
        val initialDraft = baseItem.draftKey()?.let { draftStore?.draftFor(it) }.orEmpty()
        val item = if (initialDraft.isNotEmpty()) baseItem.copy(draft = initialDraft) else baseItem
        current.add(item)
        lastShownAtByCoalesceKey[decision.coalesceKey] = nowMs
        _items.value = current
        return QuickReplyToastOfferResult(decision, item = item, evicted = evicted)
    }

    /** Removes one toast (manual dismiss or reply sent) without clearing [draftStore]. */
    fun dismiss(coalesceKey: String): Boolean = synchronized(lock) {
        val current = _items.value
        val updated = current.filterNot { it.coalesceKey == coalesceKey }
        if (updated.size == current.size) {
            false
        } else {
            _items.value = updated
            true
        }
    }

    /** Drops every toast (logout, disconnect, account switch). */
    fun clear() {
        synchronized(lock) {
            _items.value = emptyList()
            lastShownAtByCoalesceKey.clear()
        }
    }

    fun setReplyFocused(
        coalesceKey: String,
        focused: Boolean,
        nowMs: Long,
    ) {
        synchronized(lock) {
            _items.value = _items.value.map { item ->
                if (item.coalesceKey != coalesceKey) {
                    item
                } else if (focused) {
                    item.copy(replyFocused = true)
                } else {
                    // Leaving the reply field with nothing typed gets a
                    // short grace instead of expiring mid-glance; a
                    // typed draft keeps expiry paused on its own.
                    val hasDraft = item.draft.isNotBlank() ||
                        !item.draftKey()?.let { draftStore?.draftFor(it) }.isNullOrBlank()
                    item.copy(
                        replyFocused = false,
                        expiresAtMs = if (!hasDraft) {
                            maxOf(item.expiresAtMs, nowMs + UNFOCUS_GRACE_MS)
                        } else {
                            item.expiresAtMs
                        },
                    )
                }
            }
        }
    }

    /**
     * Updates the draft for [coalesceKey], writing through to [draftStore] when bound
     * and clearing any prior transient [QuickReplyToastItem.sendError].
     */
    fun setDraft(
        coalesceKey: String,
        draft: String,
    ) {
        synchronized(lock) {
            var targetDraftKey: ChatDraftKey? = null
            _items.value = _items.value.map { item ->
                if (item.coalesceKey == coalesceKey) {
                    targetDraftKey = item.draftKey()
                    item.copy(draft = draft, sendError = null)
                } else {
                    item
                }
            }
            targetDraftKey?.let { key ->
                draftStore?.setDraft(key, draft)
            }
        }
    }

    /** Clears the shared [draftStore] entry and local draft for [coalesceKey] after a successful send. */
    fun clearDraft(coalesceKey: String) {
        synchronized(lock) {
            var targetDraftKey: ChatDraftKey? = null
            _items.value = _items.value.map { item ->
                if (item.coalesceKey == coalesceKey) {
                    targetDraftKey = item.draftKey()
                    item.copy(draft = "", sendError = null)
                } else {
                    item
                }
            }
            targetDraftKey?.let { key ->
                draftStore?.clear(key)
            }
        }
    }

    /** Records or clears the transient send failure for [coalesceKey]. */
    fun setSendError(
        coalesceKey: String,
        error: QuickReplySendFailure?,
    ) {
        synchronized(lock) {
            _items.value = _items.value.map { item ->
                if (item.coalesceKey == coalesceKey) item.copy(sendError = error) else item
            }
        }
    }

    /**
     * Synchronizes visible toast drafts with external [ChatDraftStore] emissions so
     * [QuickReplyToastItem.draft] and [QuickReplyToastItem.expiryPaused] stay accurate.
     */
    fun syncDrafts(drafts: Map<ChatDraftKey, String>) {
        synchronized(lock) {
            val current = _items.value
            if (current.isEmpty()) return
            var changed = false
            val updated = current.map { item ->
                val key = item.draftKey() ?: return@map item
                val storeDraft = drafts[key].orEmpty()
                if (storeDraft == item.draft || (storeDraft.isEmpty() && item.draft.isBlank())) {
                    item
                } else {
                    changed = true
                    item.copy(draft = storeDraft)
                }
            }
            if (changed) {
                _items.value = updated
            }
        }
    }

    /** Removes toasts whose expiry has passed and are not being answered. */
    fun pruneExpired(nowMs: Long): List<QuickReplyToastItem> = synchronized(lock) {
        pruneExpiredLocked(nowMs)
    }

    private fun pruneExpiredLocked(nowMs: Long): List<QuickReplyToastItem> {
        val current = _items.value
        val (expired, kept) = current.partition { !isExpiryPausedLocked(it) && it.expiresAtMs <= nowMs }
        if (expired.isNotEmpty()) {
            _items.value = kept
        }
        val visibleKeys = kept.mapTo(mutableSetOf()) { it.coalesceKey }
        val iter = lastShownAtByCoalesceKey.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (entry.key !in visibleKeys &&
                nowMs - entry.value >= QuickReplyToastPolicy.COALESCE_WINDOW_MS
            ) {
                iter.remove()
            }
        }
        return expired
    }

    /** When the next unprotected toast expires, or null if none will. */
    fun nextExpiryMs(): Long? = synchronized(lock) {
        _items.value.filterNot { isExpiryPausedLocked(it) }.minOfOrNull { it.expiresAtMs }
    }

    private fun isExpiryPausedLocked(item: QuickReplyToastItem): Boolean {
        if (item.expiryPaused) return true
        val key = item.draftKey() ?: return false
        return !draftStore?.draftFor(key).isNullOrBlank()
    }

    private fun resolveSharedDraftLocked(item: QuickReplyToastItem): String {
        val key = item.draftKey() ?: return item.draft
        val storeDraft = draftStore?.draftFor(key) ?: return item.draft
        return if (storeDraft.isEmpty() && item.draft.isBlank()) item.draft else storeDraft
    }

    companion object {
        /** Grace after leaving an empty reply field before expiry bites. */
        const val UNFOCUS_GRACE_MS = 3_000L
    }
}
