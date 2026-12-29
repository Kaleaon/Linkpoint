package app.linkpoint.viewer

import app.linkpoint.core.chat.ChatInputHistoryBuffer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

/** Identifies an independent chat composer draft buffer. */
sealed interface ChatDraftKey {
    data object Local : ChatDraftKey
    data class Im(val peerId: UUID) : ChatDraftKey
    data class Conference(val sessionId: UUID) : ChatDraftKey
    data class Group(val groupId: UUID) : ChatDraftKey
}

/**
 * In-memory per-thread draft store owned by [ViewerHost].
 *
 * Preserves unsent composer text independently across Local chat, IM peers, ad-hoc conferences,
 * and group chats across tab switches, thread switches, configuration changes, and same-account
 * reconnects. Drafts are never persisted to disk and are bounded to [maxEntries] keys (evicting
 * the least-recently-updated entry first).
 */
class ChatDraftStore(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    init {
        require(maxEntries > 0) { "maxEntries must be positive, was $maxEntries" }
    }

    private val accountLock = Any()
    private var boundAccountKey: String? = null

    private val _drafts = MutableStateFlow<Map<ChatDraftKey, String>>(emptyMap())
    val drafts: StateFlow<Map<ChatDraftKey, String>> = _drafts.asStateFlow()

    fun draftFor(key: ChatDraftKey): String = _drafts.value[key].orEmpty()

    fun setDraft(key: ChatDraftKey, text: String) {
        if (text.isBlank()) {
            clear(key)
            return
        }
        _drafts.update { current ->
            if (current[key] == text) return@update current
            val updated = LinkedHashMap<ChatDraftKey, String>(current.size + 1)
            for ((existingKey, existingValue) in current) {
                if (existingKey != key) {
                    updated[existingKey] = existingValue
                }
            }
            updated[key] = text
            while (updated.size > maxEntries) {
                val oldestKey = updated.keys.firstOrNull() ?: break
                val _ = updated.remove(oldestKey)
            }
            updated
        }
    }

    fun clear(key: ChatDraftKey) {
        _drafts.update { current ->
            if (key !in current) current else current - key
        }
    }

    fun clearAll() {
        synchronized(accountLock) {
            boundAccountKey = null
            _drafts.value = emptyMap()
        }
    }

    /**
     * Binds the store to the connected resident account key.
     *
     * Same-account reconnects preserve existing drafts; connecting under a different account
     * clears all previously stored drafts.
     */
    fun bindAccount(accountKey: String) {
        val normalized = accountKey.trim()
        if (normalized.isEmpty()) return
        synchronized(accountLock) {
            val previous = boundAccountKey
            if (previous != null && previous != normalized) {
                _drafts.value = emptyMap()
            }
            boundAccountKey = normalized
        }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 64
    }
}

/**
 * In-memory per-thread sent-message history store owned by [ViewerHost].
 *
 * Stores bounded per-thread sent-line ring buffers keyed by [ChatDraftKey] across Local chat,
 * IM peers, ad-hoc conferences, and group chats. Same-account reconnects preserve history;
 * switching accounts or logging out clears all stored buffers.
 */
class ChatSentHistoryStore(
    private val maxThreads: Int = DEFAULT_MAX_THREADS,
    private val maxLinesPerThread: Int = ChatInputHistoryBuffer.DEFAULT_MAX_ENTRIES,
) {
    init {
        require(maxThreads > 0) { "maxThreads must be positive, was $maxThreads" }
        require(maxLinesPerThread > 0) { "maxLinesPerThread must be positive, was $maxLinesPerThread" }
    }

    private val accountLock = Any()
    private var boundAccountKey: String? = null

    private val _history = MutableStateFlow<Map<ChatDraftKey, List<String>>>(emptyMap())
    val history: StateFlow<Map<ChatDraftKey, List<String>>> = _history.asStateFlow()

    fun historyFor(key: ChatDraftKey): List<String> = _history.value[key].orEmpty()

    fun record(key: ChatDraftKey, line: String) {
        if (line.isBlank()) return
        _history.update { current ->
            val existing = current[key].orEmpty()
            val updatedLines = ChatInputHistoryBuffer.appendLine(
                existing = existing,
                line = line,
                maxEntries = maxLinesPerThread,
            )
            if (updatedLines === existing && key in current) return@update current
            val updated = LinkedHashMap<ChatDraftKey, List<String>>(current.size + 1)
            for ((existingKey, existingValue) in current) {
                if (existingKey != key) {
                    updated[existingKey] = existingValue
                }
            }
            updated[key] = updatedLines
            while (updated.size > maxThreads) {
                val oldestKey = updated.keys.firstOrNull() ?: break
                val _ = updated.remove(oldestKey)
            }
            updated
        }
    }

    fun clear(key: ChatDraftKey) {
        _history.update { current ->
            if (key !in current) current else current - key
        }
    }

    fun clearAll() {
        synchronized(accountLock) {
            boundAccountKey = null
            _history.value = emptyMap()
        }
    }

    /**
     * Binds the store to the connected resident account key.
     *
     * Same-account reconnects preserve sent history; connecting under a different account
     * clears all previously stored buffers.
     */
    fun bindAccount(accountKey: String) {
        val normalized = accountKey.trim()
        if (normalized.isEmpty()) return
        synchronized(accountLock) {
            val previous = boundAccountKey
            if (previous != null && previous != normalized) {
                _history.value = emptyMap()
            }
            boundAccountKey = normalized
        }
    }

    companion object {
        const val DEFAULT_MAX_THREADS: Int = ChatDraftStore.DEFAULT_MAX_ENTRIES
    }
}
