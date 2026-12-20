package app.linkpoint.viewer.chat

import app.linkpoint.core.MemoryTrimTier
import app.linkpoint.core.chat.ChatAiCapabilityStatus
import app.linkpoint.core.chat.ChatDigestMessage
import app.linkpoint.core.chat.ChatDigestRequest
import app.linkpoint.core.chat.ChatDigestResult
import app.linkpoint.core.chat.ChatIntelligenceEngine
import app.linkpoint.core.chat.ExtractiveChatDigestEngine
import app.linkpoint.core.chat.SecondLifeSmartReplyRanker
import app.linkpoint.core.chat.UnreadSliceCapture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * UI-observable state for a thread's collapsible catch-up digest card.
 */
sealed class ChatDigestUiState {
    data class Loading(
        val unreadCount: Int,
    ) : ChatDigestUiState()

    data class Ready(
        val digest: ChatDigestResult,
        val unreadCount: Int,
        val expanded: Boolean = true,
    ) : ChatDigestUiState()
}

/**
 * Coordinates on-device catch-up digests and contextual smart replies across IM, Group Chat,
 * Post-Disconnect Chat, and Background Notifications.
 *
 * - Runs all summarization and smart-reply inference off the main UI thread.
 * - Cancels in-flight jobs on thread switch or [resetSessionState] epoch change.
 * - Honors global toggles, per-thread opt-out, muted peers, and governance policy.
 */
class ChatIntelligenceController(
    private val engine: ChatIntelligenceEngine,
    private val scope: CoroutineScope,
    private val digestEnabledProvider: () -> Boolean,
    private val smartReplyEnabledProvider: () -> Boolean,
    private val unreadThresholdProvider: () -> Int = { UnreadSliceCapture.DEFAULT_UNREAD_THRESHOLD },
    private val optedOutThreadsProvider: () -> Set<String> = { emptySet() },
    private val selfDisplayNameProvider: () -> String? = { null },
    private val governance: ChatAiModelGovernance? = null,
    maxTrackedThreads: Int = DEFAULT_MAX_TRACKED_THREADS,
) {
    init {
        require(maxTrackedThreads > 0) { "maxTrackedThreads must be positive" }
    }

    @Volatile
    private var maxTrackedThreadsLimit: Int = maxTrackedThreads

    val currentMaxTrackedThreads: Int
        get() = maxTrackedThreadsLimit

    private val _digestStates = MutableStateFlow<Map<String, ChatDigestUiState>>(emptyMap())
    val digestStates: StateFlow<Map<String, ChatDigestUiState>> = _digestStates.asStateFlow()

    private val _smartReplies = MutableStateFlow<Map<String, List<String>>>(emptyMap())
    val smartReplies: StateFlow<Map<String, List<String>>> = _smartReplies.asStateFlow()

    private val _capabilityStatus = MutableStateFlow(ChatAiCapabilityStatus.UNAVAILABLE)
    val capabilityStatus: StateFlow<ChatAiCapabilityStatus> = _capabilityStatus.asStateFlow()

    private val _sessionEpoch = MutableStateFlow(0L)
    val sessionEpoch: StateFlow<Long> = _sessionEpoch.asStateFlow()

    private val stateLock = Any()
    private val digestJobs = HashMap<String, Job>()
    private val smartReplyJobs = HashMap<String, Job>()
    private val smartReplySignatures = HashMap<String, String>()

    fun refreshCapabilityStatus() {
        val capturedEpoch = synchronized(stateLock) { _sessionEpoch.value }
        val _ = scope.launch {
            try {
                val status = engine.checkSummarizerCapability()
                synchronized(stateLock) {
                    if (_sessionEpoch.value == capturedEpoch) {
                        _capabilityStatus.value = status
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                synchronized(stateLock) {
                    if (_sessionEpoch.value == capturedEpoch) {
                        _capabilityStatus.value = ChatAiCapabilityStatus.UNAVAILABLE
                    }
                }
            }
        }
    }

    /**
     * Captures the unread slice of [messages] BEFORE `markImSessionRead` / `markGroupChatRead`
     * clears the unread counter, and launches on-device catch-up digest generation when the
     * unread count meets or exceeds the configured threshold.
     *
     * Returns `true` when an unread burst was captured and digest generation started.
     */
    fun captureAndSummarizeUnread(
        threadKey: String,
        threadTitle: String,
        messages: List<ChatDigestMessage>,
        unreadCount: Int,
    ): Boolean {
        if (!digestEnabledProvider()) return false
        val isOptedOut = threadKey in optedOutThreadsProvider()
        val snapshot = UnreadSliceCapture.captureUnreadSlice(
            threadKey = threadKey,
            messages = messages,
            unreadCount = unreadCount,
            threshold = unreadThresholdProvider(),
            isOptedOut = isOptedOut,
        ) ?: return false

        launchDigest(
            threadKey = threadKey,
            threadTitle = threadTitle,
            messages = snapshot.messages,
            unreadCount = snapshot.unreadCount,
            defaultExpanded = true,
        )
        return true
    }

    /**
     * Generates an on-device catch-up digest for a retained post-disconnect thread when it has
     * at least [minMessages] messages (default 5).
     */
    fun summarizeRetainedThread(
        threadKey: String,
        threadTitle: String,
        messages: List<ChatDigestMessage>,
        minMessages: Int = DEFAULT_RETAINED_THREAD_MIN_MESSAGES,
    ) {
        if (!digestEnabledProvider()) return
        if (threadKey in optedOutThreadsProvider()) return
        val nonSystem = messages.filter { !it.isSystem && it.text.isNotBlank() }
        if (nonSystem.size < minMessages) return

        val existing = _digestStates.value[threadKey]
        if (existing is ChatDigestUiState.Ready && existing.digest.messageCount == nonSystem.size) {
            return
        }

        launchDigest(
            threadKey = threadKey,
            threadTitle = threadTitle,
            messages = nonSystem.takeLast(UnreadSliceCapture.MAX_CAPTURED_MESSAGES),
            unreadCount = nonSystem.size,
            defaultExpanded = false,
        )
    }

    private fun launchDigest(
        threadKey: String,
        threadTitle: String,
        messages: List<ChatDigestMessage>,
        unreadCount: Int,
        defaultExpanded: Boolean,
    ) {
        val selfName = selfDisplayNameProvider()
        val allowDownload = governance?.canDownloadModel() == true
        synchronized(stateLock) {
            val capturedEpoch = _sessionEpoch.value
            digestJobs[threadKey]?.cancel()
            putBoundedDigestStateLocked(threadKey, ChatDigestUiState.Loading(unreadCount))
            val job = scope.launch {
                val currentJob = coroutineContext[Job]
                try {
                    val result = engine.summarize(
                        request = ChatDigestRequest(
                            threadKey = threadKey,
                            threadTitle = threadTitle,
                            messages = messages,
                            selfDisplayName = selfName,
                        ),
                        allowTier1Download = allowDownload,
                    )
                    synchronized(stateLock) {
                        if (_sessionEpoch.value == capturedEpoch) {
                            if (result.bullets.isNotEmpty()) {
                                putBoundedDigestStateLocked(
                                    threadKey,
                                    ChatDigestUiState.Ready(
                                        digest = result,
                                        unreadCount = unreadCount,
                                        expanded = defaultExpanded,
                                    ),
                                )
                            } else {
                                _digestStates.value = _digestStates.value - threadKey
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    val fallback = ExtractiveChatDigestEngine.summarize(
                        ChatDigestRequest(
                            threadKey = threadKey,
                            threadTitle = threadTitle,
                            messages = messages,
                            selfDisplayName = selfName,
                        ),
                    )
                    synchronized(stateLock) {
                        if (_sessionEpoch.value == capturedEpoch) {
                            if (fallback.bullets.isNotEmpty()) {
                                putBoundedDigestStateLocked(
                                    threadKey,
                                    ChatDigestUiState.Ready(
                                        digest = fallback,
                                        unreadCount = unreadCount,
                                        expanded = defaultExpanded,
                                    ),
                                )
                            } else {
                                _digestStates.value = _digestStates.value - threadKey
                            }
                        }
                    }
                } finally {
                    synchronized(stateLock) {
                        if (_sessionEpoch.value == capturedEpoch && digestJobs[threadKey] === currentJob) {
                            val _ = digestJobs.remove(threadKey)
                        }
                    }
                }
            }
            if (job.isActive) {
                digestJobs[threadKey] = job
            }
        }
    }

    fun toggleDigestExpanded(threadKey: String) {
        synchronized(stateLock) {
            val current = _digestStates.value[threadKey] as? ChatDigestUiState.Ready ?: return
            _digestStates.value = _digestStates.value + (threadKey to current.copy(expanded = !current.expanded))
        }
    }

    fun dismissDigest(threadKey: String) {
        val toCancel = synchronized(stateLock) {
            _digestStates.value = _digestStates.value - threadKey
            digestJobs.remove(threadKey)
        }
        toCancel?.cancel()
    }

    /**
     * Cancels any in-flight smart-reply and digest jobs for [threadKey] when the user switches
     * away from a thread or opts out of AI assistance on that thread.
     */
    fun cancelThreadJobs(threadKey: String, clearState: Boolean = false) {
        val jobs = synchronized(stateLock) {
            val list = ArrayList<Job>(2)
            digestJobs.remove(threadKey)?.let { list.add(it) }
            smartReplyJobs.remove(threadKey)?.let { list.add(it) }
            if (clearState) {
                _digestStates.value = _digestStates.value - threadKey
                _smartReplies.value = _smartReplies.value - threadKey
                val _ = smartReplySignatures.remove(threadKey)
            } else {
                if (_digestStates.value[threadKey] is ChatDigestUiState.Loading) {
                    _digestStates.value = _digestStates.value - threadKey
                }
                if (_smartReplies.value[threadKey].isNullOrEmpty()) {
                    val _ = smartReplySignatures.remove(threadKey)
                }
            }
            list
        }
        for (job in jobs) {
            job.cancel()
        }
    }

    /**
     * Requests up to 3 contextual smart-reply chips for [threadKey].
     * Suppresses chips on muted peers, opted-out threads, disabled setting, system-only turns,
     * or when the latest non-system message is outgoing.
     */
    fun requestSmartReplies(
        threadKey: String,
        recentMessages: List<ChatDigestMessage>,
        isPeerMuted: Boolean = false,
    ) {
        val isOptedOut = threadKey in optedOutThreadsProvider()
        if (!smartReplyEnabledProvider() || isPeerMuted || isOptedOut) {
            clearSmartRepliesForThread(threadKey)
            return
        }
        val nonSystem = recentMessages.filter { !it.isSystem && it.text.isNotBlank() }
        val latest = nonSystem.lastOrNull()
        if (latest == null || latest.isOutgoing) {
            clearSmartRepliesForThread(threadKey)
            return
        }

        val signature = "${latest.id}:${latest.timestampMs}:${latest.text.hashCode()}"
        val selfName = selfDisplayNameProvider()
        synchronized(stateLock) {
            if (smartReplySignatures[threadKey] == signature && _smartReplies.value[threadKey]?.isNotEmpty() == true) {
                return
            }
            smartReplySignatures[threadKey] = signature
            val capturedEpoch = _sessionEpoch.value
            smartReplyJobs[threadKey]?.cancel()
            val job = scope.launch {
                val currentJob = coroutineContext[Job]
                try {
                    val result = engine.suggestReplies(
                        recentMessages = nonSystem.takeLast(10),
                        selfDisplayName = selfName,
                        maxSuggestions = ChatIntelligenceEngine.DEFAULT_MAX_SUGGESTIONS,
                    )
                    synchronized(stateLock) {
                        if (_sessionEpoch.value == capturedEpoch) {
                            putBoundedSmartRepliesLocked(threadKey, result.suggestions)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    val fallback = SecondLifeSmartReplyRanker.rank(
                        recentMessages = nonSystem.takeLast(10),
                        mlKitSuggestions = emptyList(),
                        selfDisplayName = selfName,
                        isPeerMuted = false,
                        isOptedOut = false,
                    )
                    synchronized(stateLock) {
                        if (_sessionEpoch.value == capturedEpoch) {
                            putBoundedSmartRepliesLocked(threadKey, fallback)
                        }
                    }
                } finally {
                    synchronized(stateLock) {
                        if (_sessionEpoch.value == capturedEpoch && smartReplyJobs[threadKey] === currentJob) {
                            val _ = smartReplyJobs.remove(threadKey)
                        }
                    }
                }
            }
            if (job.isActive) {
                smartReplyJobs[threadKey] = job
            }
        }
    }

    /**
     * Synchronously computes up to 3 contextual smart-reply choices for notification `RemoteInput`
     * actions without blocking the notification posting path.
     */
    fun buildNotificationSmartReplies(
        threadKey: String,
        recentMessages: List<ChatDigestMessage>,
        isPeerMuted: Boolean = false,
    ): List<String> {
        if (!smartReplyEnabledProvider() || isPeerMuted || threadKey in optedOutThreadsProvider()) {
            return emptyList()
        }
        return SecondLifeSmartReplyRanker.rank(
            recentMessages = recentMessages,
            mlKitSuggestions = emptyList(),
            selfDisplayName = selfDisplayNameProvider(),
            maxSuggestions = ChatIntelligenceEngine.DEFAULT_MAX_SUGGESTIONS,
            isPeerMuted = isPeerMuted,
            isOptedOut = false,
        )
    }

    fun updateMaxTrackedThreads(newMaxTrackedThreads: Int) {
        require(newMaxTrackedThreads > 0) { "maxTrackedThreads must be positive" }
        val jobsToCancel = synchronized(stateLock) {
            maxTrackedThreadsLimit = newMaxTrackedThreads
            val evictedJobs = ArrayList<Job>()
            if (_digestStates.value.size > newMaxTrackedThreads) {
                val currentDigests = LinkedHashMap(_digestStates.value)
                while (currentDigests.size > newMaxTrackedThreads) {
                    val oldest = currentDigests.keys.firstOrNull() ?: break
                    val _ = currentDigests.remove(oldest)
                    digestJobs.remove(oldest)?.let { evictedJobs.add(it) }
                }
                _digestStates.value = currentDigests
            }
            if (_smartReplies.value.size > newMaxTrackedThreads) {
                val currentReplies = LinkedHashMap(_smartReplies.value)
                while (currentReplies.size > newMaxTrackedThreads) {
                    val oldest = currentReplies.keys.firstOrNull() ?: break
                    val _ = currentReplies.remove(oldest)
                    val _ = smartReplySignatures.remove(oldest)
                    smartReplyJobs.remove(oldest)?.let { evictedJobs.add(it) }
                }
                _smartReplies.value = currentReplies
            }
            evictedJobs
        }
        for (job in jobsToCancel) {
            job.cancel()
        }
    }

    /**
     * Releases any open native ML Kit clients and resets cached capability when runtime
     * device-tier reclassification disables native ML Kit execution.
     */
    fun onNativeMlKitDisabled() {
        synchronized(stateLock) {
            _capabilityStatus.value = ChatAiCapabilityStatus.UNAVAILABLE
        }
        governance?.updateCachedCapability(ChatAiCapabilityStatus.UNAVAILABLE)
        engine.close()
    }

    fun trimMemory(tier: MemoryTrimTier) {
        if (tier.isAggressive) {
            synchronized(stateLock) {
                _smartReplies.value = emptyMap()
                smartReplySignatures.clear()
            }
        }
        if (tier != MemoryTrimTier.MODERATE) {
            engine.trimMemory(tier.isAggressive)
        }
    }

    fun resetSessionState() {
        val jobsToCancel = synchronized(stateLock) {
            val allJobs = ArrayList<Job>(digestJobs.size + smartReplyJobs.size)
            allJobs.addAll(digestJobs.values)
            allJobs.addAll(smartReplyJobs.values)
            digestJobs.clear()
            smartReplyJobs.clear()
            smartReplySignatures.clear()
            _digestStates.value = emptyMap()
            _smartReplies.value = emptyMap()
            _sessionEpoch.value += 1L
            allJobs
        }
        for (job in jobsToCancel) {
            job.cancel()
        }
        engine.clearCache()
    }

    private fun clearSmartRepliesForThread(threadKey: String) {
        val toCancel = synchronized(stateLock) {
            _smartReplies.value = _smartReplies.value - threadKey
            val _ = smartReplySignatures.remove(threadKey)
            smartReplyJobs.remove(threadKey)
        }
        toCancel?.cancel()
    }

    private fun putBoundedDigestStateLocked(threadKey: String, state: ChatDigestUiState) {
        val current = LinkedHashMap(_digestStates.value)
        val _ = current.remove(threadKey)
        current[threadKey] = state
        while (current.size > maxTrackedThreadsLimit) {
            val oldest = current.keys.firstOrNull() ?: break
            val _ = current.remove(oldest)
        }
        _digestStates.value = current
    }

    private fun putBoundedSmartRepliesLocked(threadKey: String, suggestions: List<String>) {
        if (suggestions.isEmpty()) {
            _smartReplies.value = _smartReplies.value - threadKey
            return
        }
        val current = LinkedHashMap(_smartReplies.value)
        val _ = current.remove(threadKey)
        current[threadKey] = suggestions
        while (current.size > maxTrackedThreadsLimit) {
            val oldest = current.keys.firstOrNull() ?: break
            val _ = current.remove(oldest)
            val _ = smartReplySignatures.remove(oldest)
        }
        _smartReplies.value = current
    }

    companion object {
        const val DEFAULT_MAX_TRACKED_THREADS: Int = 24
        const val DEFAULT_RETAINED_THREAD_MIN_MESSAGES: Int = 5

        fun imThreadKey(peerId: String): String = "im_$peerId"

        fun groupThreadKey(groupId: String): String = "group_$groupId"

        fun conferenceThreadKey(sessionId: String): String = "conference_$sessionId"

        fun localThreadKey(): String = "local"
    }
}
