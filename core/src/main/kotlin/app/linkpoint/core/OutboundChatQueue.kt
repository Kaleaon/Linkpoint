package app.linkpoint.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.UUID

/** Normalized grid and account identity scoping queued chat and direct replies to a single session. */
data class ChatSessionScope(
    val gridKey: String,
    val accountId: UUID,
) {
    val normalizedGridKey: String
        get() = OutboundChatQueue.normalizeGridKey(gridKey).orEmpty()

    fun matches(other: ChatSessionScope?): Boolean {
        if (other == null) return false
        val leftGrid = OutboundChatQueue.normalizeGridKey(gridKey) ?: return false
        val rightGrid = OutboundChatQueue.normalizeGridKey(other.gridKey) ?: return false
        return leftGrid == rightGrid && accountId == other.accountId
    }

    companion object {
        fun normalizeGridKey(raw: String?): String? = OutboundChatQueue.normalizeGridKey(raw)

        fun ofOrNull(gridKey: String?, accountId: UUID?): ChatSessionScope? {
            val normalizedGrid = OutboundChatQueue.normalizeGridKey(gridKey) ?: return null
            val resolvedAccount = accountId ?: return null
            return ChatSessionScope(gridKey = normalizedGrid, accountId = resolvedAccount)
        }
    }
}

/** Typed destination for a queued outbound text chat or IM message. */
sealed interface OutboundChatTarget {
    data class PrivateIm(
        val peerId: UUID,
        val peerName: String? = null,
        val sessionId: UUID? = null,
    ) : OutboundChatTarget

    data class GroupChat(
        val groupId: UUID,
        val groupName: String? = null,
    ) : OutboundChatTarget

    data class ConferenceChat(
        val sessionId: UUID,
        val conferenceTitle: String? = null,
    ) : OutboundChatTarget

    data class LocalChat(
        val chatType: Int = 1,
        val channel: Int = 0,
        val regionName: String? = null,
    ) : OutboundChatTarget
}

/** Delivery lifecycle state for an entry in [OutboundChatQueue]. */
enum class QueuedChatStatus {
    PENDING,
    SENDING,
    FAILED,
}

/** Single in-memory outbound chat entry awaiting reconnect auto-flush. */
data class QueuedChatMessage(
    val clientId: String,
    val target: OutboundChatTarget,
    val text: String,
    val enqueuedAtMs: Long,
    val gridKey: String? = null,
    val accountId: UUID? = null,
    val status: QueuedChatStatus = QueuedChatStatus.PENDING,
    val failureReason: String? = null,
)

/** Summary returned by [OutboundChatQueue.flush] for diagnostics and unit testing. */
data class OutboundChatFlushReport(
    val sentIds: List<String> = emptyList(),
    val failedIds: List<String> = emptyList(),
    val expiredIds: List<String> = emptyList(),
    val discardedRegionMismatchIds: List<String> = emptyList(),
    val discardedScopeMismatchIds: List<String> = emptyList(),
    val deferredCount: Int = 0,
)

/**
 * Bounded, session-scoped, in-memory FIFO queue for outbound text chat and IM messages composed
 * while the viewer is reconnecting across transient network handoffs.
 *
 * Security & safety invariants:
 * - Never persists plaintext chat to disk.
 * - Restricted strictly to text chat and IMs ([OutboundChatTarget]); never queues payments or
 *   inventory mutations.
 * - Serializes [flush] calls so each queued entry is dispatched at most once in strict FIFO order.
 */
class OutboundChatQueue(
    val maxItems: Int = DEFAULT_MAX_ITEMS,
    val ttlMs: Long = DEFAULT_TTL_MS,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) {
    init {
        require(maxItems > 0) { "maxItems must be positive" }
        require(ttlMs > 0L) { "ttlMs must be positive" }
    }

    private val lock = Any()
    private val flushLock = Any()
    private val entries = ArrayList<QueuedChatMessage>()
    private val _pendingMessages = MutableStateFlow<List<QueuedChatMessage>>(emptyList())

    /** Live FIFO snapshot of queued messages for UI rendering. */
    val pendingMessages: StateFlow<List<QueuedChatMessage>> = _pendingMessages.asStateFlow()

    /**
     * Enqueues a trimmed, non-blank message tagged with optional [gridKey] and [accountId]
     * session scope. Prunes expired pending entries first and rejects (returns `null`) if [text]
     * is blank or the queue is already at [maxItems].
     */
    fun enqueue(
        target: OutboundChatTarget,
        text: String,
        gridKey: String? = null,
        accountId: UUID? = null,
    ): QueuedChatMessage? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        val normalizedGridKey = normalizeGridKey(gridKey)
        val now = clock()
        synchronized(lock) {
            pruneExpiredLocked(now)
            if (entries.size >= maxItems) return null
            val entry = QueuedChatMessage(
                clientId = idGenerator(),
                target = target,
                text = trimmed,
                enqueuedAtMs = now,
                gridKey = normalizedGridKey,
                accountId = accountId,
                status = QueuedChatStatus.PENDING,
            )
            entries.add(entry)
            publishLocked()
            return entry
        }
    }

    /**
     * Cancels a queued message by [clientId] before it starts sending (or dismisses a failed item).
     * Returns `true` if the item was removed, or `false` if not found or currently [QueuedChatStatus.SENDING].
     */
    fun cancel(clientId: String): Boolean = synchronized(lock) {
        val idx = entries.indexOfFirst { it.clientId == clientId }
        if (idx < 0) return false
        if (entries[idx].status == QueuedChatStatus.SENDING) return false
        entries.removeAt(idx)
        publishLocked()
        true
    }

    /** Removes all [QueuedChatStatus.PENDING] entries older than [ttlMs] and returns them. */
    fun pruneExpired(): List<QueuedChatMessage> = synchronized(lock) {
        val expired = pruneExpiredLocked(clock())
        if (expired.isNotEmpty()) {
            publishLocked()
        }
        expired
    }

    /** Clears all queued entries on explicit logout or full session teardown. */
    fun clear() {
        val _ = drainAll()
    }

    /**
     * Atomically removes and returns all queued entries in FIFO order so callers can report
     * undelivered items (such as notification direct replies) on terminal disconnect or failure.
     */
    fun drainAll(): List<QueuedChatMessage> = synchronized(lock) {
        if (entries.isEmpty()) return emptyList()
        val drained = entries.toList()
        entries.clear()
        publishLocked()
        drained
    }

    /**
     * Flushes all ready [QueuedChatStatus.PENDING] items in strict FIFO order without duplicate dispatch.
     *
     * - Expired items (age > [ttlMs]) are discarded and reported in [OutboundChatFlushReport.expiredIds].
     * - Items whose recorded [QueuedChatMessage.gridKey] or [QueuedChatMessage.accountId] does not
     *   match a known [currentGridKey] / [currentAccountId] are discarded and reported in
     *   [OutboundChatFlushReport.discardedScopeMismatchIds]. An unknown (null) current scope is
     *   not a mismatch: scoped items are deferred [QueuedChatStatus.PENDING], so a flush racing
     *   teardown/reconnect -- before the new session identity is known -- cannot destroy them.
     * - Queued [OutboundChatTarget.LocalChat] items carrying a non-blank `regionName` are deferred
     *   in [QueuedChatStatus.PENDING] (counted in [OutboundChatFlushReport.deferredCount]) when
     *   [currentRegionName] is `null` or blank, failing closed until the region handshake completes.
     * - Once a non-blank [currentRegionName] is available, queued [OutboundChatTarget.LocalChat]
     *   items whose recorded `regionName` does not match [currentRegionName] (case-insensitive) are
     *   discarded as stale and reported in [OutboundChatFlushReport.discardedRegionMismatchIds].
     * - Items for which [isItemReady] returns `false` remain [QueuedChatStatus.PENDING] in place
     *   and are counted in [OutboundChatFlushReport.deferredCount], allowing subsequent ready items
     *   to flush while preserving strict FIFO order within each chat target.
     * - If [isStillConnected] returns `false` or [dispatch] throws [IllegalStateException], the
     *   item is reverted to [QueuedChatStatus.PENDING] and flushing stops until the next reconnect.
     * - Other non-cancellation exceptions mark the item [QueuedChatStatus.FAILED] so subsequent
     *   FIFO items can still proceed.
     */
    fun flush(
        currentRegionName: String? = null,
        currentGridKey: String? = null,
        currentAccountId: UUID? = null,
        isStillConnected: () -> Boolean = { true },
        isItemReady: (QueuedChatMessage) -> Boolean = { true },
        dispatch: (QueuedChatMessage) -> Unit,
    ): OutboundChatFlushReport {
        val normalizedRegion = currentRegionName?.trim()?.takeIf { it.isNotEmpty() }
        val normalizedGridKey = normalizeGridKey(currentGridKey)
        val sentIds = mutableListOf<String>()
        val failedIds = mutableListOf<String>()
        val expiredIds = mutableListOf<String>()
        val discardedRegionIds = mutableListOf<String>()
        val discardedScopeIds = mutableListOf<String>()

        synchronized(flushLock) {
            while (true) {
                val nextItem: QueuedChatMessage? = synchronized(lock) {
                    val now = clock()
                    val expired = pruneExpiredLocked(now)
                    if (expired.isNotEmpty()) {
                        expiredIds += expired.map { it.clientId }
                        publishLocked()
                    }
                    var selected: QueuedChatMessage? = null
                    var index = 0
                    while (index < entries.size) {
                        val candidate = entries[index]
                        if (candidate.status != QueuedChatStatus.PENDING) {
                            index++
                            continue
                        }
                        if (isScopeMismatch(candidate, normalizedGridKey, currentAccountId)) {
                            entries.removeAt(index)
                            discardedScopeIds += candidate.clientId
                            publishLocked()
                            continue
                        }
                        if (isScopeUnknownFor(candidate, normalizedGridKey, currentAccountId)) {
                            index++
                            continue
                        }
                        if (isStaleLocalChatForRegion(candidate.target, normalizedRegion)) {
                            entries.removeAt(index)
                            discardedRegionIds += candidate.clientId
                            publishLocked()
                            continue
                        }
                        if (!isStillConnected()) {
                            break
                        }
                        if (isLocalChatAwaitingRegion(candidate.target, normalizedRegion)) {
                            index++
                            continue
                        }
                        if (!isItemReady(candidate)) {
                            index++
                            continue
                        }
                        val sending = candidate.copy(status = QueuedChatStatus.SENDING, failureReason = null)
                        entries[index] = sending
                        publishLocked()
                        selected = sending
                        break
                    }
                    selected
                }

                if (nextItem == null) {
                    break
                }

                try {
                    dispatch(nextItem)
                    synchronized(lock) {
                        entries.removeAll { it.clientId == nextItem.clientId }
                        publishLocked()
                    }
                    sentIds += nextItem.clientId
                } catch (cancelled: CancellationException) {
                    synchronized(lock) {
                        revertSendingToPendingLocked(nextItem.clientId)
                    }
                    throw cancelled
                } catch (_: IllegalStateException) {
                    // Connection dropped mid-flush; revert to PENDING and defer remaining items.
                    synchronized(lock) {
                        revertSendingToPendingLocked(nextItem.clientId)
                    }
                    break
                } catch (err: Exception) {
                    val reason = err.message?.takeIf { it.isNotBlank() } ?: err::class.simpleName
                    synchronized(lock) {
                        val idx = entries.indexOfFirst { it.clientId == nextItem.clientId }
                        if (idx >= 0) {
                            entries[idx] = entries[idx].copy(
                                status = QueuedChatStatus.FAILED,
                                failureReason = reason,
                            )
                            publishLocked()
                        }
                    }
                    failedIds += nextItem.clientId
                }
            }

            val remainingPending = synchronized(lock) {
                entries.count { it.status == QueuedChatStatus.PENDING }
            }
            return OutboundChatFlushReport(
                sentIds = sentIds,
                failedIds = failedIds,
                expiredIds = expiredIds,
                discardedRegionMismatchIds = discardedRegionIds,
                discardedScopeMismatchIds = discardedScopeIds,
                deferredCount = remainingPending,
            )
        }
    }

    private fun isScopeMismatch(
        entry: QueuedChatMessage,
        normalizedCurrentGridKey: String?,
        currentAccountId: UUID?,
    ): Boolean {
        // Only a known current scope can mismatch. An unscoped entry flushed
        // into a known scope is discarded (it cannot be proven to belong to
        // that session); a scoped entry with an unknown current scope is
        // deferred by [isScopeUnknownFor] instead of discarded here.
        if (normalizedCurrentGridKey != null && normalizeGridKey(entry.gridKey) != normalizedCurrentGridKey) {
            return true
        }
        if (currentAccountId != null && entry.accountId != currentAccountId) {
            return true
        }
        return false
    }

    private fun isScopeUnknownFor(
        entry: QueuedChatMessage,
        normalizedCurrentGridKey: String?,
        currentAccountId: UUID?,
    ): Boolean = (normalizeGridKey(entry.gridKey) != null && normalizedCurrentGridKey == null) ||
        (entry.accountId != null && currentAccountId == null)

    private fun isLocalChatAwaitingRegion(target: OutboundChatTarget, currentRegion: String?): Boolean {
        if (target !is OutboundChatTarget.LocalChat) return false
        return !target.regionName.isNullOrBlank() && currentRegion == null
    }

    private fun isStaleLocalChatForRegion(target: OutboundChatTarget, currentRegion: String?): Boolean {
        if (target !is OutboundChatTarget.LocalChat) return false
        val queuedRegion = target.regionName?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        if (currentRegion == null) return false
        return !queuedRegion.equals(currentRegion, ignoreCase = true)
    }

    private fun pruneExpiredLocked(nowMs: Long): List<QueuedChatMessage> {
        val expired = mutableListOf<QueuedChatMessage>()
        val iter = entries.iterator()
        while (iter.hasNext()) {
            val item = iter.next()
            if (item.status == QueuedChatStatus.PENDING && nowMs - item.enqueuedAtMs > ttlMs) {
                expired += item
                iter.remove()
            }
        }
        return expired
    }

    private fun revertSendingToPendingLocked(clientId: String) {
        val idx = entries.indexOfFirst { it.clientId == clientId }
        if (idx >= 0 && entries[idx].status == QueuedChatStatus.SENDING) {
            entries[idx] = entries[idx].copy(status = QueuedChatStatus.PENDING)
            publishLocked()
        }
    }

    private fun publishLocked() {
        _pendingMessages.value = entries.toList()
    }

    companion object {
        const val DEFAULT_MAX_ITEMS = 50
        const val DEFAULT_TTL_MS = 5 * 60_000L

        /** Normalizes a grid key for case- and whitespace-insensitive session comparison. */
        fun normalizeGridKey(raw: String?): String? = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
    }
}
