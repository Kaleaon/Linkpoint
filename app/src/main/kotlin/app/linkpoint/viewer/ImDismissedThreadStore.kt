package app.linkpoint.viewer

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

/**
 * In-memory session-scoped store of dismissed 1-to-1 IM threads owned by [ViewerHost].
 *
 * Maps each dismissed peer's [UUID] to the latest message timestamp observed when the thread
 * was closed. Same-account reconnects preserve dismissed state; switching accounts or logging
 * out clears it. Never deletes persisted [app.linkpoint.viewer.data.ChatLogStore] history.
 */
class ImDismissedThreadStore {
    private val accountLock = Any()
    private var boundAccountKey: String? = null

    private val _dismissedAtMs = MutableStateFlow<Map<UUID, Long>>(emptyMap())
    val dismissedAtMs: StateFlow<Map<UUID, Long>> = _dismissedAtMs.asStateFlow()

    fun dismiss(peerId: UUID, timestampMs: Long) {
        _dismissedAtMs.update { current ->
            val existing = current[peerId]
            val targetTimestamp = if (existing != null) maxOf(existing, timestampMs) else timestampMs
            if (existing == targetTimestamp) current else current + (peerId to targetTimestamp)
        }
    }

    fun reopen(peerId: UUID) {
        _dismissedAtMs.update { current ->
            if (peerId !in current) current else current - peerId
        }
    }

    fun clearAll() {
        synchronized(accountLock) {
            boundAccountKey = null
            _dismissedAtMs.value = emptyMap()
        }
    }

    /**
     * Binds the store to the connected resident account key.
     *
     * Same-account reconnects preserve existing dismissed threads; connecting under a different
     * account clears all previously dismissed threads.
     */
    fun bindAccount(accountKey: String) {
        val normalized = accountKey.trim()
        if (normalized.isEmpty()) return
        synchronized(accountLock) {
            val previous = boundAccountKey
            if (previous != null && previous != normalized) {
                _dismissedAtMs.value = emptyMap()
            }
            boundAccountKey = normalized
        }
    }
}
