package app.linkpoint.core.chat

import java.util.UUID

/**
 * Expiry bookkeeping for inbound 1-to-1 IM typing indicators.
 *
 * A peer is shown as typing from `ImDialog.TYPING_START` until the
 * matching stop or a delivered message. Neither is guaranteed: a peer
 * that crashes, disconnects, or whose stop packet is lost would stay
 * "typing" for the rest of the session. Each start therefore carries
 * a deadline; a repeated start refreshes it, and [expireDue] drops
 * every peer whose deadline has passed. Thread-safe: packet handling
 * and the expiry timer touch it from different threads.
 */
internal class TypingPeerTracker(
    private val timeoutMs: Long = TYPING_PEER_TIMEOUT_MS,
) {
    private val deadlines = mutableMapOf<UUID, Long>()

    /** Records a typing start at [nowMs]; returns the peer's expiry deadline. */
    @Synchronized
    fun noteStart(peer: UUID, nowMs: Long): Long {
        val deadline = nowMs + timeoutMs
        deadlines[peer] = deadline
        return deadline
    }

    /** Forgets [peer] (typing stop or a delivered message). */
    @Synchronized
    fun noteStop(peer: UUID) {
        deadlines.remove(peer)
    }

    /** Removes and returns every peer whose deadline is at or before [nowMs]. */
    @Synchronized
    fun expireDue(nowMs: Long): Set<UUID> {
        val due = deadlines.filterValues { it <= nowMs }.keys.toSet()
        due.forEach { deadlines.remove(it) }
        return due
    }

    @Synchronized
    fun clear() {
        deadlines.clear()
    }

    companion object {
        /**
         * How long a typing start stays believed without a refresh.
         * Comfortably past the idle stop honest clients send, short
         * enough that a lost stop does not stick for the session.
         */
        const val TYPING_PEER_TIMEOUT_MS: Long = 20_000L
    }
}
