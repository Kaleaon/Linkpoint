package app.linkpoint.viewer

import app.linkpoint.viewer.ui.GroupListSortMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

/** Identifies an independent chat conversation for persisted search and scroll state. */
sealed interface ChatConversationKey {
    data object Local : ChatConversationKey
    data class Im(val peerId: UUID) : ChatConversationKey
    data class Conference(val sessionId: UUID) : ChatConversationKey
    data class Group(val groupId: UUID) : ChatConversationKey
}

/** Active 1-to-1 IM thread selection within the Messages sub-tab. */
data class ActiveImThread(
    val peerId: UUID,
    val peerName: String,
)

/** Active group chat thread selection within the Groups sub-tab. */
data class ActiveGroupThread(
    val groupId: UUID,
    val groupName: String,
)

/** Persisted in-thread transcript search state for a single conversation. */
data class PersistedTranscriptSearchState(
    val isOpen: Boolean = false,
    val query: String = "",
    val activeMatchIndex: Int = -1,
) {
    val isDefault: Boolean
        get() = !isOpen && query.isEmpty() && activeMatchIndex == -1
}

/** Lightweight viewport scroll anchor for a single conversation transcript. */
data class ChatScrollAnchor(
    val firstVisibleItemIndex: Int = 0,
    val firstVisibleItemScrollOffset: Int = 0,
    val isAtBottom: Boolean = true,
)

/** Session-scoped snapshot of hoisted chat navigation, filter, search, and scroll state. */
data class ChatNavigationState(
    val activeImPeer: ActiveImThread? = null,
    val activeConferenceId: UUID? = null,
    val activeGroup: ActiveGroupThread? = null,
    val imInboxSearchQuery: String = "",
    val groupSearchQuery: String = "",
    val groupSortMode: GroupListSortMode = GroupListSortMode.RECENT_ACTIVITY,
    val transcriptSearchStates: Map<ChatConversationKey, PersistedTranscriptSearchState> = emptyMap(),
    val scrollAnchors: Map<ChatConversationKey, ChatScrollAnchor> = emptyMap(),
) {
    val hasOpenImOrConference: Boolean
        get() = activeImPeer != null || activeConferenceId != null
}

/**
 * In-memory session-scoped chat navigation, filter, transcript search, and scroll anchor store
 * owned by [ViewerHost].
 *
 * Preserves open IM, conference, and group threads, inbox/group search queries, group sort order,
 * per-conversation transcript search state, and lightweight scroll anchors across chat sub-tab
 * switches, top-level navigation switches, configuration changes, and same-account reconnects.
 * Never persisted to disk; cleared on account switches and user-initiated logouts.
 */
class ChatNavigationStateStore(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    init {
        require(maxEntries > 0) { "maxEntries must be positive, was $maxEntries" }
    }

    private val accountLock = Any()
    private var boundAccountKey: String? = null

    private val _state = MutableStateFlow(ChatNavigationState())
    val state: StateFlow<ChatNavigationState> = _state.asStateFlow()

    private val _resetEpoch = MutableStateFlow(0L)

    /** Monotonically increasing counter incremented whenever [clearAll] or an account switch resets state. */
    val resetEpoch: StateFlow<Long> = _resetEpoch.asStateFlow()

    fun openImPeer(peerId: UUID, peerName: String) {
        val nextPeer = ActiveImThread(peerId = peerId, peerName = peerName)
        _state.update { current ->
            if (current.activeImPeer == nextPeer && current.activeConferenceId == null) {
                current
            } else {
                current.copy(activeImPeer = nextPeer, activeConferenceId = null)
            }
        }
    }

    fun openConference(conferenceId: UUID) {
        _state.update { current ->
            if (current.activeConferenceId == conferenceId && current.activeImPeer == null) {
                current
            } else {
                current.copy(activeImPeer = null, activeConferenceId = conferenceId)
            }
        }
    }

    fun clearActiveImPeer() {
        _state.update { current ->
            if (current.activeImPeer == null) current else current.copy(activeImPeer = null)
        }
    }

    fun clearActiveImPeerIf(peerId: UUID) {
        _state.update { current ->
            if (current.activeImPeer?.peerId == peerId) {
                current.copy(activeImPeer = null)
            } else {
                current
            }
        }
    }

    fun clearActiveConference() {
        _state.update { current ->
            if (current.activeConferenceId == null) current else current.copy(activeConferenceId = null)
        }
    }

    fun clearActiveConferenceIf(conferenceId: UUID) {
        _state.update { current ->
            if (current.activeConferenceId == conferenceId) {
                current.copy(activeConferenceId = null)
            } else {
                current
            }
        }
    }

    fun clearActiveImOrConference() {
        _state.update { current ->
            if (current.activeImPeer == null && current.activeConferenceId == null) {
                current
            } else {
                current.copy(activeImPeer = null, activeConferenceId = null)
            }
        }
    }

    fun openGroup(groupId: UUID, groupName: String) {
        val nextGroup = ActiveGroupThread(groupId = groupId, groupName = groupName)
        _state.update { current ->
            if (current.activeGroup == nextGroup) current else current.copy(activeGroup = nextGroup)
        }
    }

    fun clearActiveGroup() {
        _state.update { current ->
            if (current.activeGroup == null) current else current.copy(activeGroup = null)
        }
    }

    fun clearActiveGroupIf(groupId: UUID) {
        _state.update { current ->
            if (current.activeGroup?.groupId == groupId) {
                current.copy(activeGroup = null)
            } else {
                current
            }
        }
    }

    fun setImInboxSearchQuery(query: String) {
        _state.update { current ->
            if (current.imInboxSearchQuery == query) current else current.copy(imInboxSearchQuery = query)
        }
    }

    fun setGroupSearchQuery(query: String) {
        _state.update { current ->
            if (current.groupSearchQuery == query) current else current.copy(groupSearchQuery = query)
        }
    }

    fun setGroupSortMode(mode: GroupListSortMode) {
        _state.update { current ->
            if (current.groupSortMode == mode) current else current.copy(groupSortMode = mode)
        }
    }

    fun transcriptSearchFor(key: ChatConversationKey): PersistedTranscriptSearchState = _state.value.transcriptSearchStates[key] ?: PersistedTranscriptSearchState()

    fun setTranscriptSearch(
        key: ChatConversationKey,
        isOpen: Boolean,
        query: String,
        activeMatchIndex: Int,
        expectedResetEpoch: Long? = null,
    ) {
        if (expectedResetEpoch != null && _resetEpoch.value != expectedResetEpoch) return
        val normalized = if (!isOpen) {
            PersistedTranscriptSearchState()
        } else {
            PersistedTranscriptSearchState(
                isOpen = true,
                query = query,
                activeMatchIndex = if (query.isBlank()) -1 else activeMatchIndex.coerceAtLeast(-1),
            )
        }
        _state.update { current ->
            if (expectedResetEpoch != null && _resetEpoch.value != expectedResetEpoch) return@update current
            if (normalized.isDefault) {
                if (key !in current.transcriptSearchStates) {
                    current
                } else {
                    current.copy(transcriptSearchStates = current.transcriptSearchStates - key)
                }
            } else {
                if (current.transcriptSearchStates[key] == normalized) return@update current
                current.copy(
                    transcriptSearchStates = putBoundedLru(
                        current = current.transcriptSearchStates,
                        key = key,
                        value = normalized,
                        maxEntries = maxEntries,
                    ),
                )
            }
        }
    }

    fun clearTranscriptSearch(key: ChatConversationKey) {
        _state.update { current ->
            if (key !in current.transcriptSearchStates) {
                current
            } else {
                current.copy(transcriptSearchStates = current.transcriptSearchStates - key)
            }
        }
    }

    fun scrollAnchorFor(key: ChatConversationKey): ChatScrollAnchor? = _state.value.scrollAnchors[key]

    fun setScrollAnchor(
        key: ChatConversationKey,
        firstVisibleItemIndex: Int,
        firstVisibleItemScrollOffset: Int,
        isAtBottom: Boolean = true,
        expectedResetEpoch: Long? = null,
    ) {
        if (expectedResetEpoch != null && _resetEpoch.value != expectedResetEpoch) return
        val anchor = ChatScrollAnchor(
            firstVisibleItemIndex = firstVisibleItemIndex.coerceAtLeast(0),
            firstVisibleItemScrollOffset = firstVisibleItemScrollOffset.coerceAtLeast(0),
            isAtBottom = isAtBottom,
        )
        _state.update { current ->
            if (expectedResetEpoch != null && _resetEpoch.value != expectedResetEpoch) return@update current
            if (current.scrollAnchors[key] == anchor) return@update current
            current.copy(
                scrollAnchors = putBoundedLru(
                    current = current.scrollAnchors,
                    key = key,
                    value = anchor,
                    maxEntries = maxEntries,
                ),
            )
        }
    }

    fun clearScrollAnchor(key: ChatConversationKey) {
        _state.update { current ->
            if (key !in current.scrollAnchors) {
                current
            } else {
                current.copy(scrollAnchors = current.scrollAnchors - key)
            }
        }
    }

    fun clearAll() {
        synchronized(accountLock) {
            boundAccountKey = null
            _resetEpoch.update { it + 1L }
            _state.value = ChatNavigationState()
        }
    }

    /**
     * Binds the store to the connected resident account key.
     *
     * Same-account reconnects preserve existing chat navigation state; connecting under a
     * different account clears all previously stored selections, filters, search queries, and
     * scroll anchors.
     */
    fun bindAccount(accountKey: String) {
        val normalized = accountKey.trim()
        if (normalized.isEmpty()) return
        synchronized(accountLock) {
            val previous = boundAccountKey
            if (previous != null && previous != normalized) {
                _resetEpoch.update { it + 1L }
                _state.value = ChatNavigationState()
            }
            boundAccountKey = normalized
        }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 64

        private fun <K, V> putBoundedLru(
            current: Map<K, V>,
            key: K,
            value: V,
            maxEntries: Int,
        ): Map<K, V> {
            val updated = LinkedHashMap<K, V>(current.size + 1)
            for ((existingKey, existingValue) in current) {
                if (existingKey != key) {
                    updated[existingKey] = existingValue
                }
            }
            updated[key] = value
            while (updated.size > maxEntries) {
                val oldestKey = updated.keys.firstOrNull() ?: break
                val _ = updated.remove(oldestKey)
            }
            return updated
        }
    }
}
