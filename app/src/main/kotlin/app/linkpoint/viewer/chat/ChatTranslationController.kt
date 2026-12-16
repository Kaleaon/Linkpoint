package app.linkpoint.viewer.chat

import app.linkpoint.core.cache.PurgeResult
import app.linkpoint.core.chat.ChatTranslationEngine
import app.linkpoint.core.chat.LanguagePackDownloadState
import app.linkpoint.core.chat.SupportedTranslationLanguages
import app.linkpoint.core.chat.TranslationExclusionPolicy
import app.linkpoint.core.chat.TranslationResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * UI-observable inline translation state for an individual chat message row.
 */
sealed class MessageTranslationState {
    data object Loading : MessageTranslationState()

    data class Translated(
        val translatedText: String,
        val sourceLanguage: String,
        val targetLanguage: String,
        val showingOriginal: Boolean = false,
    ) : MessageTranslationState()

    data class Error(
        val message: String,
    ) : MessageTranslationState()
}

/**
 * Prompt emitted when a required offline language pack is not yet downloaded and the user
 * should confirm downloading ~30 MB (especially when Wi-Fi-only is enabled on a metered connection).
 */
data class PendingModelDownloadPrompt(
    val sourceLanguage: String,
    val targetLanguage: String,
    val estimatedSizeMb: Int,
    val isMeteredConnection: Boolean,
    val wifiOnlyEnabled: Boolean,
    val messageId: Long?,
    val rawText: String?,
    val isLowStorage: Boolean = false,
)

/**
 * Coordinates on-demand message translations, per-conversation auto-translation, outgoing reply
 * previews, metered-network model download prompts, and offline language pack management.
 */
class ChatTranslationController(
    private val engine: ChatTranslationEngine,
    private val scope: CoroutineScope,
    private val targetLanguageProvider: () -> String,
    private val wifiOnlyProvider: () -> Boolean,
    private val isMeteredNetworkProvider: () -> Boolean,
    private val governance: TranslationModelGovernance? = null,
) {
    private val _messageStates = MutableStateFlow<Map<Long, MessageTranslationState>>(emptyMap())
    val messageStates: StateFlow<Map<Long, MessageTranslationState>> = _messageStates.asStateFlow()

    private val _conversationDetectedLanguages = MutableStateFlow<Map<String, String>>(emptyMap())
    val conversationDetectedLanguages: StateFlow<Map<String, String>> = _conversationDetectedLanguages.asStateFlow()

    private val _downloadedModels = MutableStateFlow<Set<String>>(emptySet())
    val downloadedModels: StateFlow<Set<String>> = _downloadedModels.asStateFlow()

    private val _packDownloadStates = MutableStateFlow<Map<String, LanguagePackDownloadState>>(emptyMap())
    val packDownloadStates: StateFlow<Map<String, LanguagePackDownloadState>> = _packDownloadStates.asStateFlow()

    private val _pendingDownloadPrompt = MutableStateFlow<PendingModelDownloadPrompt?>(null)
    val pendingDownloadPrompt: StateFlow<PendingModelDownloadPrompt?> = _pendingDownloadPrompt.asStateFlow()

    private val _sessionEpoch = MutableStateFlow(0L)
    val sessionEpoch: StateFlow<Long> = _sessionEpoch.asStateFlow()

    private val inFlightJobs = HashMap<Long, Job>()
    private val autoTranslatedIds = HashSet<Long>()
    private val stateLock = Any()

    private fun isSessionEpochCurrent(expectedEpoch: Long): Boolean = synchronized(stateLock) {
        _sessionEpoch.value == expectedEpoch
    }

    /**
     * Clears all transient per-session and per-grid translation state, cancels active translation
     * jobs, and empties the engine's in-memory cache while preserving downloaded offline language
     * packs.
     */
    fun resetSessionState() {
        val jobsToCancel = synchronized(stateLock) {
            _sessionEpoch.value += 1L
            val snapshot = inFlightJobs.values.toList()
            inFlightJobs.clear()
            autoTranslatedIds.clear()
            _messageStates.value = emptyMap()
            _conversationDetectedLanguages.value = emptyMap()
            _pendingDownloadPrompt.value = null
            snapshot
        }
        for (job in jobsToCancel) {
            job.cancel()
        }
        engine.clearCache()
    }

    /**
     * Translates a single message on demand (from `ChatMessageActionSheet` or retry).
     * If a required language pack is missing and Wi-Fi-only is enabled on a metered network,
     * surfaces [pendingDownloadPrompt] before downloading.
     */
    fun translateMessage(
        messageId: Long,
        rawText: String,
        conversationId: String? = null,
        isSystemMessage: Boolean = false,
        allowMeteredDownload: Boolean = false,
    ) {
        if (TranslationExclusionPolicy.shouldExclude(rawText, isSystemMessage = isSystemMessage)) {
            return
        }
        val existing = _messageStates.value[messageId]
        if (existing is MessageTranslationState.Translated && !allowMeteredDownload) {
            // If already translated and currently showing original, flip back to translation
            if (existing.showingOriginal) {
                toggleShowOriginal(messageId)
                return
            }
        }
        val targetLang = SupportedTranslationLanguages.normalizeCode(targetLanguageProvider()) ?: "en"
        synchronized(stateLock) {
            val capturedEpoch = _sessionEpoch.value
            inFlightJobs[messageId]?.cancel()
            _messageStates.update { it + (messageId to MessageTranslationState.Loading) }
            val job = scope.launch {
                val currentJob = coroutineContext[Job]
                try {
                    val wifiOnly = wifiOnlyProvider()
                    val metered = isMeteredNetworkProvider()
                    val lowStorage = governance?.hasSufficientFreeDisk() == false
                    val canAutoDownload = !lowStorage && (allowMeteredDownload || !wifiOnly || !metered)
                    val firstAttempt = engine.translate(
                        text = rawText,
                        targetLanguage = targetLang,
                        allowDownload = false,
                        requireWifi = wifiOnly && !allowMeteredDownload,
                    )
                    val resolved = when (firstAttempt) {
                        is TranslationResult.ModelDownloadRequired -> {
                            if (!canAutoDownload) {
                                synchronized(stateLock) {
                                    if (_sessionEpoch.value != capturedEpoch) return@launch
                                    _pendingDownloadPrompt.value = PendingModelDownloadPrompt(
                                        sourceLanguage = firstAttempt.sourceLanguage,
                                        targetLanguage = firstAttempt.targetLanguage,
                                        estimatedSizeMb = firstAttempt.estimatedSizeMb,
                                        isMeteredConnection = metered,
                                        wifiOnlyEnabled = wifiOnly,
                                        messageId = messageId,
                                        rawText = rawText,
                                        isLowStorage = lowStorage,
                                    )
                                    _messageStates.update { it - messageId }
                                }
                                return@launch
                            }
                            if (!isSessionEpochCurrent(capturedEpoch)) return@launch
                            evictExcessModelsBeforeDownload(
                                setOf(firstAttempt.sourceLanguage, firstAttempt.targetLanguage),
                            )
                            if (!isSessionEpochCurrent(capturedEpoch)) return@launch
                            engine.translate(
                                text = rawText,
                                targetLanguage = targetLang,
                                sourceLanguageHint = firstAttempt.sourceLanguage,
                                allowDownload = true,
                                requireWifi = wifiOnly && !allowMeteredDownload,
                            )
                        }

                        else -> firstAttempt
                    }
                    applyMessageResult(messageId, conversationId, resolved, capturedEpoch)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    synchronized(stateLock) {
                        if (_sessionEpoch.value == capturedEpoch) {
                            _messageStates.update {
                                it + (messageId to MessageTranslationState.Error(e.message ?: "Translation failed"))
                            }
                        }
                    }
                } finally {
                    synchronized(stateLock) {
                        if (_sessionEpoch.value == capturedEpoch && inFlightJobs[messageId] === currentJob) {
                            val _ = inFlightJobs.remove(messageId)
                        }
                    }
                }
            }
            if (job.isActive) {
                inFlightJobs[messageId] = job
            }
        }
    }

    /**
     * Automatically translates an incoming foreign-language message when auto-translate is enabled
     * for [conversationId]. Skips outgoing messages, system notices, excluded content, and messages
     * already in the target language.
     */
    fun autoTranslateIncoming(
        conversationId: String,
        messageId: Long,
        rawText: String,
        isOutgoing: Boolean,
        isSystemMessage: Boolean = false,
    ) {
        if (isOutgoing || TranslationExclusionPolicy.shouldExclude(rawText, isSystemMessage = isSystemMessage)) {
            return
        }
        val targetLang = SupportedTranslationLanguages.normalizeCode(targetLanguageProvider()) ?: "en"
        synchronized(stateLock) {
            if (messageId in autoTranslatedIds || _messageStates.value.containsKey(messageId)) {
                return
            }
            val _ = autoTranslatedIds.add(messageId)
            val capturedEpoch = _sessionEpoch.value
            val job = scope.launch {
                val currentJob = coroutineContext[Job]
                try {
                    val wifiOnly = wifiOnlyProvider()
                    val metered = isMeteredNetworkProvider()
                    val lowStorage = governance?.hasSufficientFreeDisk() == false
                    val canAutoDownload = !lowStorage && (!wifiOnly || !metered)
                    val firstAttempt = engine.translate(
                        text = rawText,
                        targetLanguage = targetLang,
                        allowDownload = false,
                        requireWifi = wifiOnly,
                    )
                    val result = when (firstAttempt) {
                        is TranslationResult.ModelDownloadRequired -> {
                            if (!canAutoDownload) {
                                firstAttempt
                            } else {
                                if (!isSessionEpochCurrent(capturedEpoch)) return@launch
                                evictExcessModelsBeforeDownload(
                                    setOf(firstAttempt.sourceLanguage, firstAttempt.targetLanguage),
                                )
                                if (!isSessionEpochCurrent(capturedEpoch)) return@launch
                                engine.translate(
                                    text = rawText,
                                    targetLanguage = targetLang,
                                    sourceLanguageHint = firstAttempt.sourceLanguage,
                                    allowDownload = true,
                                    requireWifi = wifiOnly,
                                )
                            }
                        }

                        else -> firstAttempt
                    }
                    var shouldRefreshModels = false
                    synchronized(stateLock) {
                        if (_sessionEpoch.value != capturedEpoch) return@launch
                        when (result) {
                            is TranslationResult.Translated -> {
                                governance?.recordUsage(result.sourceLanguage, result.targetLanguage)
                                _messageStates.update {
                                    it + (
                                        messageId to MessageTranslationState.Translated(
                                            translatedText = result.translatedText,
                                            sourceLanguage = result.sourceLanguage,
                                            targetLanguage = result.targetLanguage,
                                            showingOriginal = false,
                                        )
                                        )
                                }
                                _conversationDetectedLanguages.update { it + (conversationId to result.sourceLanguage) }
                                shouldRefreshModels = true
                            }

                            is TranslationResult.ModelDownloadRequired -> {
                                // Surface prompt once if none is currently pending
                                if (_pendingDownloadPrompt.value == null) {
                                    _pendingDownloadPrompt.value = PendingModelDownloadPrompt(
                                        sourceLanguage = result.sourceLanguage,
                                        targetLanguage = result.targetLanguage,
                                        estimatedSizeMb = result.estimatedSizeMb,
                                        isMeteredConnection = metered,
                                        wifiOnlyEnabled = wifiOnly,
                                        messageId = messageId,
                                        rawText = rawText,
                                        isLowStorage = lowStorage,
                                    )
                                }
                            }

                            is TranslationResult.Skipped -> Unit

                            is TranslationResult.Error -> {
                                // Keep auto-translate silent on transient errors unless explicitly requested
                            }
                        }
                    }
                    if (shouldRefreshModels) {
                        refreshDownloadedModelsAsync()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                } finally {
                    synchronized(stateLock) {
                        if (_sessionEpoch.value == capturedEpoch && inFlightJobs[messageId] === currentJob) {
                            val _ = inFlightJobs.remove(messageId)
                        }
                    }
                }
            }
            if (job.isActive) {
                inFlightJobs[messageId] = job
            }
        }
    }

    /** Toggles an already-translated message between translated text and original text. */
    fun toggleShowOriginal(messageId: Long) {
        _messageStates.update { current ->
            val existing = current[messageId] as? MessageTranslationState.Translated ?: return@update current
            current + (messageId to existing.copy(showingOriginal = !existing.showingOriginal))
        }
    }

    /** Clears inline translation state for [messageId] (e.g., when dismissing an error). */
    fun clearMessageState(messageId: Long) {
        synchronized(stateLock) {
            inFlightJobs.remove(messageId)?.cancel()
            val _ = autoTranslatedIds.remove(messageId)
        }
        _messageStates.update { it - messageId }
    }

    /**
     * Translates outgoing composer text into [replyTargetLanguage] for live preview or send.
     * Enforces slash-command, RLVa, gesture-trigger, and SLURL guardrails.
     */
    suspend fun translateOutgoing(
        text: String,
        replyTargetLanguage: String,
        isRlvaRestricted: Boolean = false,
        matchesGestureTrigger: Boolean = false,
    ): TranslationResult {
        if (
            TranslationExclusionPolicy.shouldExclude(
                text = text,
                isSystemMessage = false,
                isRlvaRestricted = isRlvaRestricted,
                matchesGestureTrigger = matchesGestureTrigger,
            )
        ) {
            return TranslationResult.Skipped(app.linkpoint.core.chat.TranslationSkipReason.EXCLUDED_CONTENT)
        }
        val capturedEpoch = synchronized(stateLock) { _sessionEpoch.value }
        val wifiOnly = wifiOnlyProvider()
        val metered = isMeteredNetworkProvider()
        val lowStorage = governance?.hasSufficientFreeDisk() == false
        val canAutoDownload = !lowStorage && (!wifiOnly || !metered)
        val firstAttempt = engine.translate(
            text = text,
            targetLanguage = replyTargetLanguage,
            allowDownload = false,
            requireWifi = wifiOnly,
        )
        val result = when (firstAttempt) {
            is TranslationResult.ModelDownloadRequired -> {
                if (!canAutoDownload) {
                    firstAttempt
                } else {
                    if (!isSessionEpochCurrent(capturedEpoch)) {
                        return TranslationResult.Skipped(app.linkpoint.core.chat.TranslationSkipReason.BLANK)
                    }
                    evictExcessModelsBeforeDownload(
                        setOf(firstAttempt.sourceLanguage, firstAttempt.targetLanguage),
                    )
                    if (!isSessionEpochCurrent(capturedEpoch)) {
                        return TranslationResult.Skipped(app.linkpoint.core.chat.TranslationSkipReason.BLANK)
                    }
                    engine.translate(
                        text = text,
                        targetLanguage = replyTargetLanguage,
                        sourceLanguageHint = firstAttempt.sourceLanguage,
                        allowDownload = true,
                        requireWifi = wifiOnly,
                    )
                }
            }

            else -> firstAttempt
        }
        synchronized(stateLock) {
            if (_sessionEpoch.value != capturedEpoch) {
                return TranslationResult.Skipped(app.linkpoint.core.chat.TranslationSkipReason.BLANK)
            }
            if (result is TranslationResult.Translated) {
                governance?.recordUsage(result.sourceLanguage, result.targetLanguage)
            }
            if (result is TranslationResult.ModelDownloadRequired && _pendingDownloadPrompt.value == null) {
                _pendingDownloadPrompt.value = PendingModelDownloadPrompt(
                    sourceLanguage = result.sourceLanguage,
                    targetLanguage = result.targetLanguage,
                    estimatedSizeMb = result.estimatedSizeMb,
                    isMeteredConnection = metered,
                    wifiOnlyEnabled = wifiOnly,
                    messageId = null,
                    rawText = null,
                    isLowStorage = lowStorage,
                )
            }
        }
        return result
    }

    /** Confirms a pending offline model download prompt (optionally allowing metered network). */
    fun confirmPendingModelDownload(allowMetered: Boolean = true) {
        val prompt = _pendingDownloadPrompt.value ?: return
        _pendingDownloadPrompt.value = null
        if (prompt.isLowStorage) {
            return
        }
        val msgId = prompt.messageId
        val rawText = prompt.rawText
        if (msgId != null && rawText != null) {
            translateMessage(
                messageId = msgId,
                rawText = rawText,
                allowMeteredDownload = allowMetered,
            )
        } else {
            downloadLanguagePack(prompt.sourceLanguage, allowMeteredOverride = allowMetered)
            downloadLanguagePack(prompt.targetLanguage, allowMeteredOverride = allowMetered)
        }
    }

    fun dismissPendingModelDownload() {
        _pendingDownloadPrompt.value = null
    }

    fun refreshDownloadedModels() {
        refreshDownloadedModelsAsync()
    }

    /** Returns the cached ML Kit language pack byte usage (zero-I/O). */
    fun cachedStorageBytes(): Long = governance?.cachedStorageBytes() ?: 0L

    /** Refreshes the cached ML Kit language pack byte usage snapshot off the UI thread. */
    suspend fun refreshStorageSnapshot(): Long {
        val downloaded = runCatching { engine.listDownloadedModels() }.getOrDefault(_downloadedModels.value)
        _downloadedModels.value = downloaded
        return governance?.refreshStorageSnapshot(downloadedModelCount = downloaded.size) ?: 0L
    }

    fun downloadLanguagePack(
        languageCode: String,
        allowMeteredOverride: Boolean = false,
    ) {
        val normalized = SupportedTranslationLanguages.normalizeCode(languageCode) ?: return
        if (governance?.hasSufficientFreeDisk() == false) {
            _packDownloadStates.update {
                it + (
                    normalized to LanguagePackDownloadState.Failed(
                        languageCode = normalized,
                        message = "Insufficient storage space",
                    )
                    )
            }
            return
        }
        val wifiOnly = wifiOnlyProvider() && !allowMeteredOverride
        _packDownloadStates.update { it + (normalized to LanguagePackDownloadState.Downloading(normalized)) }
        scope.launch {
            evictExcessModelsBeforeDownload(setOf(normalized))
            val result = engine.downloadModel(normalized, requireWifi = wifiOnly)
            result.fold(
                onSuccess = {
                    governance?.recordUsage(normalized)
                    _packDownloadStates.update { it + (normalized to LanguagePackDownloadState.Downloaded(normalized)) }
                    _downloadedModels.update { it + normalized }
                    val _ = governance?.refreshStorageSnapshot(downloadedModelCount = _downloadedModels.value.size)
                },
                onFailure = { err ->
                    _packDownloadStates.update {
                        it + (
                            normalized to LanguagePackDownloadState.Failed(
                                languageCode = normalized,
                                message = err.message?.takeIf { m -> m.isNotBlank() } ?: "Download failed",
                            )
                            )
                    }
                },
            )
        }
    }

    fun deleteLanguagePack(languageCode: String) {
        val normalized = SupportedTranslationLanguages.normalizeCode(languageCode) ?: return
        scope.launch {
            val result = engine.deleteModel(normalized)
            result.fold(
                onSuccess = {
                    governance?.removeUsage(normalized)
                    _downloadedModels.update { it - normalized }
                    _packDownloadStates.update { it - normalized }
                    val _ = governance?.refreshStorageSnapshot(downloadedModelCount = _downloadedModels.value.size)
                },
                onFailure = { err ->
                    _packDownloadStates.update {
                        it + (
                            normalized to LanguagePackDownloadState.Failed(
                                languageCode = normalized,
                                message = err.message?.takeIf { m -> m.isNotBlank() } ?: "Delete failed",
                            )
                            )
                    }
                },
            )
        }
    }

    /**
     * Evicts oldest unused non-target, non-pivot downloaded language packs until [bytesToFree] is
     * satisfied or no evictable packs remain. Never deletes `"en"` or the configured target language.
     */
    suspend fun reclaimUnusedLanguagePacks(bytesToFree: Long): PurgeResult {
        if (bytesToFree <= 0L) return PurgeResult()
        val beforeBytes = governance?.cachedStorageBytes() ?: 0L
        val downloaded = runCatching { engine.listDownloadedModels() }.getOrDefault(emptySet())
        val candidates = governance?.selectLowDiskEvictionCandidates(downloaded)
            ?: selectDefaultEvictionCandidates(downloaded)
        if (candidates.isEmpty()) return PurgeResult()

        var removedCount = 0
        var estimatedFreed = 0L
        val remainingDownloaded = LinkedHashSet(downloaded)
        for (victim in candidates) {
            if (estimatedFreed >= bytesToFree) break
            val deleted = engine.deleteModel(victim)
            if (deleted.isSuccess) {
                governance?.removeUsage(victim)
                val _ = remainingDownloaded.remove(victim)
                _downloadedModels.update { it - victim }
                _packDownloadStates.update { it - victim }
                removedCount++
                estimatedFreed += TranslationModelGovernance.ESTIMATED_BYTES_PER_PACK
            }
        }
        if (removedCount == 0) return PurgeResult()
        val afterBytes = governance?.refreshStorageSnapshot(downloadedModelCount = remainingDownloaded.size) ?: 0L
        val measuredFreed = (beforeBytes - afterBytes).coerceAtLeast(0L)
        val reportedFreed = if (measuredFreed > 0L) measuredFreed else estimatedFreed
        return PurgeResult(filesRemoved = removedCount, bytesFreed = reportedFreed)
    }

    /**
     * Synchronous bridge invoked by `AssetCacheManager.autoPurgeIfNeeded()` off `AssetCacheManager.lock`
     * on background maintenance threads. Uses a bounded timeout so Play Services stalls cannot hang sweeps.
     */
    fun reclaimUnusedLanguagePacksBlocking(bytesToFree: Long): PurgeResult {
        if (bytesToFree <= 0L) return PurgeResult()
        return runCatching {
            runBlocking(Dispatchers.IO) {
                withTimeoutOrNull(RECLAIM_TIMEOUT_MS) {
                    reclaimUnusedLanguagePacks(bytesToFree)
                } ?: PurgeResult()
            }
        }.getOrDefault(PurgeResult())
    }

    /**
     * Deletes all downloaded non-target, non-pivot ML Kit language packs (e.g., when clearing all
     * cached app data). Always preserves `"en"` and the user's configured target language.
     */
    suspend fun clearNonTargetLanguagePacks(): Int {
        val downloaded = runCatching { engine.listDownloadedModels() }.getOrDefault(emptySet())
        val candidates = governance?.selectLowDiskEvictionCandidates(downloaded)
            ?: selectDefaultEvictionCandidates(downloaded)
        if (candidates.isEmpty()) return 0
        var removedCount = 0
        val remainingDownloaded = LinkedHashSet(downloaded)
        for (victim in candidates) {
            val deleted = engine.deleteModel(victim)
            if (deleted.isSuccess) {
                governance?.removeUsage(victim)
                val _ = remainingDownloaded.remove(victim)
                _downloadedModels.update { it - victim }
                _packDownloadStates.update { it - victim }
                removedCount++
            }
        }
        val _ = governance?.refreshStorageSnapshot(downloadedModelCount = remainingDownloaded.size)
        return removedCount
    }

    fun close() {
        val jobsToCancel = synchronized(stateLock) {
            _sessionEpoch.value += 1L
            val snapshot = inFlightJobs.values.toList()
            inFlightJobs.clear()
            autoTranslatedIds.clear()
            snapshot
        }
        for (job in jobsToCancel) {
            job.cancel()
        }
        engine.close()
    }

    private fun applyMessageResult(
        messageId: Long,
        conversationId: String?,
        result: TranslationResult,
        expectedEpoch: Long,
    ) {
        var shouldRefreshModels = false
        synchronized(stateLock) {
            if (_sessionEpoch.value != expectedEpoch) return
            when (result) {
                is TranslationResult.Translated -> {
                    governance?.recordUsage(result.sourceLanguage, result.targetLanguage)
                    _messageStates.update {
                        it + (
                            messageId to MessageTranslationState.Translated(
                                translatedText = result.translatedText,
                                sourceLanguage = result.sourceLanguage,
                                targetLanguage = result.targetLanguage,
                                showingOriginal = false,
                            )
                            )
                    }
                    if (conversationId != null) {
                        _conversationDetectedLanguages.update { it + (conversationId to result.sourceLanguage) }
                    }
                    shouldRefreshModels = true
                }

                is TranslationResult.Skipped -> {
                    _messageStates.update { it - messageId }
                }

                is TranslationResult.ModelDownloadRequired -> {
                    _messageStates.update {
                        it + (messageId to MessageTranslationState.Error("Offline language pack required"))
                    }
                }

                is TranslationResult.Error -> {
                    _messageStates.update {
                        it + (messageId to MessageTranslationState.Error(result.message))
                    }
                }
            }
        }
        if (shouldRefreshModels) {
            refreshDownloadedModelsAsync()
        }
    }

    private suspend fun evictExcessModelsBeforeDownload(incomingLanguages: Set<String>) {
        val gov = governance ?: return
        val downloaded = runCatching { engine.listDownloadedModels() }.getOrDefault(emptySet())
        val victims = gov.selectEvictionCandidates(downloaded, incomingLanguages)
        for (victim in victims) {
            val deleted = engine.deleteModel(victim)
            if (deleted.isSuccess) {
                gov.removeUsage(victim)
                _downloadedModels.update { it - victim }
                _packDownloadStates.update { it - victim }
            }
        }
    }

    private fun selectDefaultEvictionCandidates(downloadedModels: Set<String>): List<String> {
        val target = SupportedTranslationLanguages.normalizeCode(targetLanguageProvider())
            ?: TranslationModelGovernance.ENGLISH_PIVOT_CODE
        val protectedSet = setOf(TranslationModelGovernance.ENGLISH_PIVOT_CODE, target)
        return downloadedModels
            .mapNotNull { SupportedTranslationLanguages.normalizeCode(it) }
            .filter { it !in protectedSet }
            .sorted()
    }

    private fun refreshDownloadedModelsAsync() {
        scope.launch {
            try {
                val downloaded = engine.listDownloadedModels()
                _downloadedModels.value = downloaded
                val _ = governance?.refreshStorageSnapshot(downloadedModelCount = downloaded.size)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        const val LOCAL_CONVERSATION_ID = "local"
        private const val RECLAIM_TIMEOUT_MS = 5_000L
        fun imConversationId(peerId: String): String = "im:$peerId"
        fun groupConversationId(groupId: String): String = "group:$groupId"
    }
}
