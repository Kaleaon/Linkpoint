package app.linkpoint.viewer.chat

import app.linkpoint.core.MemoryTrimTier
import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.chat.ChatTranslationEngine
import app.linkpoint.core.chat.LanguagePackDownloadState
import app.linkpoint.core.chat.TranslationResult
import app.linkpoint.core.chat.TranslationSkipReason
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeChatTranslationEngine : ChatTranslationEngine {
    val downloadedModels = LinkedHashSet<String>(setOf("en", "es"))
    var requireModelDownload = false
    var failTranslationWith: String? = null
    var failModelDownloadWith: String? = null
    var detectedLanguage: String = "es"
    var translateCalls = 0
    var clearCacheCalls = 0
    var releaseTranslatorsCalls = 0
    val trimMemoryCalls = mutableListOf<Boolean>()
    var lastAllowDownload: Boolean? = null
    var lastRequireWifi: Boolean? = null
    var onTranslate: (suspend (text: String, targetLanguage: String, allowDownload: Boolean) -> TranslationResult?)? = null

    override suspend fun identifyLanguage(text: String): String? = detectedLanguage

    override suspend fun isModelDownloaded(languageCode: String): Boolean = languageCode in downloadedModels

    override suspend fun translate(
        text: String,
        targetLanguage: String,
        sourceLanguageHint: String?,
        allowDownload: Boolean,
        requireWifi: Boolean,
    ): TranslationResult {
        translateCalls++
        lastAllowDownload = allowDownload
        lastRequireWifi = requireWifi
        onTranslate?.invoke(text, targetLanguage, allowDownload)?.let { return it }
        failTranslationWith?.let { return TranslationResult.Error(it) }
        val src = sourceLanguageHint ?: detectedLanguage
        if (src == targetLanguage) {
            return TranslationResult.Skipped(TranslationSkipReason.SAME_LANGUAGE)
        }
        if (requireModelDownload && !allowDownload) {
            return TranslationResult.ModelDownloadRequired(
                sourceLanguage = src,
                targetLanguage = targetLanguage,
                estimatedSizeMb = 30,
            )
        }
        if (requireModelDownload && allowDownload) {
            downloadedModels += src
            downloadedModels += targetLanguage
        }
        return TranslationResult.Translated(
            translatedText = "[$src->$targetLanguage] $text",
            sourceLanguage = src,
            targetLanguage = targetLanguage,
        )
    }

    override suspend fun listDownloadedModels(): Set<String> = downloadedModels.toSet()

    override suspend fun downloadModel(
        languageCode: String,
        requireWifi: Boolean,
    ): Result<Unit> {
        failModelDownloadWith?.let { return Result.failure(IllegalStateException(it)) }
        downloadedModels += languageCode
        return Result.success(Unit)
    }

    override suspend fun deleteModel(languageCode: String): Result<Unit> {
        downloadedModels.remove(languageCode)
        return Result.success(Unit)
    }

    override fun clearCache() {
        clearCacheCalls++
    }

    override fun trimMemory(aggressive: Boolean) {
        trimMemoryCalls += aggressive
    }

    override fun releaseTranslators() {
        releaseTranslatorsCalls++
    }

    override fun close() = Unit
}

@OptIn(ExperimentalCoroutinesApi::class)
class ChatTranslationControllerTest {

    private fun createController(
        engine: FakeChatTranslationEngine,
        scope: TestScope,
        targetLanguage: () -> String = { "en" },
        wifiOnly: () -> Boolean = { true },
        isMetered: () -> Boolean = { false },
        governance: TranslationModelGovernance? = null,
        maxMessageStates: Int = ChatTranslationController.DEFAULT_MAX_MESSAGE_STATES,
        maxConversationDetectedLanguages: Int = ChatTranslationController.DEFAULT_MAX_CONVERSATION_DETECTED_LANGUAGES,
    ): ChatTranslationController = ChatTranslationController(
        engine = engine,
        scope = scope,
        targetLanguageProvider = targetLanguage,
        wifiOnlyProvider = wifiOnly,
        isMeteredNetworkProvider = isMetered,
        governance = governance,
        maxMessageStates = maxMessageStates,
        maxConversationDetectedLanguages = maxConversationDetectedLanguages,
    )

    @Test
    fun onDemandTranslateAndToggleShowOriginal() = runTest {
        val engine = FakeChatTranslationEngine()
        val controller = createController(engine, this)

        controller.translateMessage(
            messageId = 42L,
            rawText = "Hola mundo",
            conversationId = ChatTranslationController.LOCAL_CONVERSATION_ID,
        )
        advanceUntilIdle()

        val state = controller.messageStates.value[42L] as? MessageTranslationState.Translated
        assertNotNull(state)
        assertEquals("[es->en] Hola mundo", state?.translatedText)
        assertEquals("es", state?.sourceLanguage)
        assertFalse(state?.showingOriginal ?: true)
        assertEquals("es", controller.conversationDetectedLanguages.value[ChatTranslationController.LOCAL_CONVERSATION_ID])

        controller.toggleShowOriginal(42L)
        val toggled = controller.messageStates.value[42L] as? MessageTranslationState.Translated
        assertTrue(toggled?.showingOriginal ?: false)

        controller.toggleShowOriginal(42L)
        val backToTranslated = controller.messageStates.value[42L] as? MessageTranslationState.Translated
        assertFalse(backToTranslated?.showingOriginal ?: true)
    }

    @Test
    fun autoTranslateSkipsOutgoingSystemAndSlashCommands() = runTest {
        val engine = FakeChatTranslationEngine()
        val controller = createController(engine, this)

        controller.autoTranslateIncoming(
            conversationId = "local",
            messageId = 1L,
            rawText = "Hola",
            isOutgoing = true,
        )
        controller.autoTranslateIncoming(
            conversationId = "local",
            messageId = 2L,
            rawText = "Region restart in 5 minutes",
            isOutgoing = false,
            isSystemMessage = true,
        )
        controller.autoTranslateIncoming(
            conversationId = "local",
            messageId = 3L,
            rawText = "/tp Sandbox 128 128 30",
            isOutgoing = false,
        )
        advanceUntilIdle()

        assertEquals(0, engine.translateCalls)
        assertTrue(controller.messageStates.value.isEmpty())
    }

    @Test
    fun meteredWifiOnlyPromptsBeforeDownloadingModel() = runTest {
        val engine = FakeChatTranslationEngine().apply {
            requireModelDownload = true
            detectedLanguage = "ja"
        }
        val controller = createController(
            engine = engine,
            scope = this,
            wifiOnly = { true },
            isMetered = { true },
        )

        controller.translateMessage(messageId = 7L, rawText = "こんにちは")
        advanceUntilIdle()

        val prompt = controller.pendingDownloadPrompt.value
        assertNotNull(prompt)
        assertEquals("ja", prompt?.sourceLanguage)
        assertEquals("en", prompt?.targetLanguage)
        assertTrue(prompt?.isMeteredConnection ?: false)
        assertTrue(prompt?.wifiOnlyEnabled ?: false)
        assertNull(controller.messageStates.value[7L])

        controller.confirmPendingModelDownload(allowMetered = true)
        advanceUntilIdle()

        assertNull(controller.pendingDownloadPrompt.value)
        val translated = controller.messageStates.value[7L] as? MessageTranslationState.Translated
        assertNotNull(translated)
        assertEquals("[ja->en] こんにちは", translated?.translatedText)
    }

    @Test
    fun outgoingTranslationRespectsRlvaGestureAndSlashExclusions() = runTest {
        val engine = FakeChatTranslationEngine().apply {
            detectedLanguage = "en"
        }
        val controller = createController(engine, this)

        val slash = controller.translateOutgoing(text = "/home", replyTargetLanguage = "es")
        assertTrue(slash is TranslationResult.Skipped)

        val rlva = controller.translateOutgoing(
            text = "Hello friend",
            replyTargetLanguage = "es",
            isRlvaRestricted = true,
        )
        assertTrue(rlva is TranslationResult.Skipped)

        val gesture = controller.translateOutgoing(
            text = "/wave",
            replyTargetLanguage = "es",
            matchesGestureTrigger = true,
        )
        assertTrue(gesture is TranslationResult.Skipped)

        val normal = controller.translateOutgoing(
            text = "See you at the plaza",
            replyTargetLanguage = "es",
        )
        assertTrue(normal is TranslationResult.Translated)
        assertEquals("[en->es] See you at the plaza", (normal as TranslationResult.Translated).translatedText)
    }

    @Test
    fun downloadAndDeleteLanguagePacksUpdateStateFlows() = runTest(StandardTestDispatcher()) {
        val engine = FakeChatTranslationEngine()
        val controller = createController(engine, this)

        controller.refreshDownloadedModels()
        advanceUntilIdle()
        assertEquals(setOf("en", "es"), controller.downloadedModels.value)

        controller.downloadLanguagePack("ja")
        advanceUntilIdle()
        assertTrue("ja" in controller.downloadedModels.value)
        assertEquals(
            LanguagePackDownloadState.Downloaded("ja"),
            controller.packDownloadStates.value["ja"],
        )

        controller.deleteLanguagePack("ja")
        advanceUntilIdle()
        assertFalse("ja" in controller.downloadedModels.value)
        assertNull(controller.packDownloadStates.value["ja"])
    }

    @Test
    fun translationErrorSurfacesFallbackErrorState() = runTest {
        val engine = FakeChatTranslationEngine().apply {
            failTranslationWith = "Offline model unavailable"
        }
        val controller = createController(engine, this)

        controller.translateMessage(messageId = 99L, rawText = "Bonjour")
        advanceUntilIdle()

        val state = controller.messageStates.value[99L] as? MessageTranslationState.Error
        assertNotNull(state)
        assertEquals("Offline model unavailable", state?.message)
    }

    @Test
    fun unmeteredWifiWithLowFreeDiskSkipsAutoDownloadAndSurfacesLowStoragePrompt() = runTest {
        val engine = FakeChatTranslationEngine().apply {
            requireModelDownload = true
            detectedLanguage = "ja"
        }
        val governance = TranslationModelGovernance(
            targetLanguageProvider = { "en" },
            maxModelsProvider = { 4 },
            freeDiskBytesProvider = { 128L * AssetCacheManager.BYTES_PER_MIB },
            minFreeDiskBytesProvider = { 512L * AssetCacheManager.BYTES_PER_MIB },
        )
        val controller = createController(
            engine = engine,
            scope = this,
            wifiOnly = { true },
            isMetered = { false },
            governance = governance,
        )

        controller.autoTranslateIncoming(
            conversationId = ChatTranslationController.LOCAL_CONVERSATION_ID,
            messageId = 101L,
            rawText = "こんにちは",
            isOutgoing = false,
        )
        advanceUntilIdle()

        val prompt = controller.pendingDownloadPrompt.value
        assertNotNull(prompt)
        assertTrue(prompt?.isLowStorage ?: false)
        assertEquals("ja", prompt?.sourceLanguage)
        assertEquals(false, engine.lastAllowDownload)
        assertFalse("ja" in engine.downloadedModels)
    }

    @Test
    fun downloadingPackAtTierCapEvictsOldestNonTargetPackAndProtectsTargetAndEnglish() = runTest(StandardTestDispatcher()) {
        val engine = FakeChatTranslationEngine().apply {
            downloadedModels.clear()
            downloadedModels.addAll(listOf("en", "es", "fr"))
        }
        val store = InMemoryTranslationModelLruStore(
            mapOf(
                "en" to 100L,
                "es" to 200L,
                "fr" to 300L,
            ),
        )
        val governance = TranslationModelGovernance(
            targetLanguageProvider = { "es" },
            maxModelsProvider = { 3 },
            freeDiskBytesProvider = { 4L * AssetCacheManager.BYTES_PER_GIB },
            minFreeDiskBytesProvider = { 256L * AssetCacheManager.BYTES_PER_MIB },
            lruStore = store,
            clockMs = { 400L },
        )
        val controller = createController(
            engine = engine,
            scope = this,
            targetLanguage = { "es" },
            governance = governance,
        )

        controller.downloadLanguagePack("ja")
        advanceUntilIdle()

        // Cap is 3: en (pivot) and es (target) are protected, so fr is evicted to make room for ja.
        assertEquals(setOf("en", "es", "ja"), engine.downloadedModels)
        assertFalse("fr" in controller.downloadedModels.value)
        assertTrue("ja" in controller.downloadedModels.value)
        assertEquals(400L, governance.lastUsedSnapshot()["ja"])
    }

    @Test
    fun reclaimAndClearNonTargetLanguagePacksProtectTargetAndEnglishPivot() = runTest {
        val engine = FakeChatTranslationEngine().apply {
            downloadedModels.clear()
            downloadedModels.addAll(listOf("en", "es", "fr", "de"))
        }
        val store = InMemoryTranslationModelLruStore(
            mapOf(
                "en" to 100L,
                "es" to 200L,
                "de" to 300L,
                "fr" to 400L,
            ),
        )
        val governance = TranslationModelGovernance(
            targetLanguageProvider = { "es" },
            maxModelsProvider = { 4 },
            lruStore = store,
        )
        governance.setCachedStorageBytesForTest(4L * TranslationModelGovernance.ESTIMATED_BYTES_PER_PACK)
        val controller = createController(
            engine = engine,
            scope = this,
            targetLanguage = { "es" },
            governance = governance,
        )

        val reclaimed = controller.reclaimUnusedLanguagePacks(
            bytesToFree = TranslationModelGovernance.ESTIMATED_BYTES_PER_PACK,
        )
        assertEquals(1, reclaimed.filesRemoved)
        assertTrue(reclaimed.bytesFreed > 0L)
        // Oldest evictable is "de"; "en" and "es" must remain untouched.
        assertEquals(setOf("en", "es", "fr"), engine.downloadedModels)

        val cleared = controller.clearNonTargetLanguagePacks()
        assertEquals(1, cleared)
        assertEquals(setOf("en", "es"), engine.downloadedModels)
    }

    @Test
    fun resetSessionStateClearsTransientFlowsPreservesDownloadedModelsAndClearsEngineCache() = runTest {
        val engine = FakeChatTranslationEngine()
        var metered = false
        val controller = createController(
            engine = engine,
            scope = this,
            wifiOnly = { true },
            isMetered = { metered },
        )

        controller.downloadLanguagePack("ja")
        advanceUntilIdle()
        assertTrue("ja" in controller.downloadedModels.value)
        assertEquals(
            LanguagePackDownloadState.Downloaded("ja"),
            controller.packDownloadStates.value["ja"],
        )

        controller.autoTranslateIncoming(
            conversationId = ChatTranslationController.LOCAL_CONVERSATION_ID,
            messageId = 10L,
            rawText = "Hola mundo",
            isOutgoing = false,
        )
        advanceUntilIdle()
        assertNotNull(controller.messageStates.value[10L])
        assertEquals("es", controller.conversationDetectedLanguages.value[ChatTranslationController.LOCAL_CONVERSATION_ID])

        engine.requireModelDownload = true
        engine.detectedLanguage = "de"
        metered = true
        controller.translateMessage(messageId = 11L, rawText = "Guten Tag")
        advanceUntilIdle()
        assertNotNull(controller.pendingDownloadPrompt.value)

        controller.resetSessionState()

        assertTrue(controller.messageStates.value.isEmpty())
        assertTrue(controller.conversationDetectedLanguages.value.isEmpty())
        assertNull(controller.pendingDownloadPrompt.value)
        assertEquals(1, engine.clearCacheCalls)
        assertEquals(1, engine.releaseTranslatorsCalls)
        assertTrue("ja" in controller.downloadedModels.value)
        assertEquals(
            LanguagePackDownloadState.Downloaded("ja"),
            controller.packDownloadStates.value["ja"],
        )

        // autoTranslatedIds was cleared, so messageId 10L can be auto-translated again in a new session.
        engine.requireModelDownload = false
        engine.detectedLanguage = "es"
        metered = false
        val callsBefore = engine.translateCalls
        controller.autoTranslateIncoming(
            conversationId = ChatTranslationController.LOCAL_CONVERSATION_ID,
            messageId = 10L,
            rawText = "Hola de nuevo",
            isOutgoing = false,
        )
        advanceUntilIdle()
        assertEquals(callsBefore + 1, engine.translateCalls)
        assertNotNull(controller.messageStates.value[10L])
    }

    @Test
    fun resetSessionStateCancelsInFlightJobsAndDropsLateCompletions() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var cancelled = false
        val engine = FakeChatTranslationEngine().apply {
            onTranslate = { text, target, _ ->
                if (text == "cancellable") {
                    val _ = started.complete(Unit)
                    try {
                        release.await()
                    } finally {
                        cancelled = true
                    }
                    TranslationResult.Translated("late", "es", target)
                } else {
                    withContext(NonCancellable) {
                        release.await()
                    }
                    TranslationResult.Translated("stale", "es", target)
                }
            }
        }
        val controller = createController(engine, this)

        controller.translateMessage(
            messageId = 1L,
            rawText = "cancellable",
            conversationId = ChatTranslationController.LOCAL_CONVERSATION_ID,
        )
        controller.autoTranslateIncoming(
            conversationId = ChatTranslationController.imConversationId("peer-1"),
            messageId = 2L,
            rawText = "non-cancellable",
            isOutgoing = false,
        )
        runCurrent()
        started.await()

        controller.resetSessionState()
        val _ = release.complete(Unit)
        advanceUntilIdle()

        assertTrue("In-flight translation job must be cancelled on resetSessionState", cancelled)
        assertTrue(controller.messageStates.value.isEmpty())
        assertTrue(controller.conversationDetectedLanguages.value.isEmpty())
        assertNull(controller.pendingDownloadPrompt.value)
    }

    @Test
    fun staleJobFinallyDoesNotRemoveNewSessionJobWithSameMessageId() = runTest {
        val firstStarted = CompletableDeferred<Unit>()
        val firstRelease = CompletableDeferred<Unit>()
        val secondStarted = CompletableDeferred<Unit>()
        val secondRelease = CompletableDeferred<Unit>()
        var secondCancelled = false
        val engine = FakeChatTranslationEngine().apply {
            onTranslate = { text, target, _ ->
                if (text == "grid-a") {
                    val _ = firstStarted.complete(Unit)
                    withContext(NonCancellable) {
                        firstRelease.await()
                    }
                    TranslationResult.Translated("stale-a", "es", target)
                } else {
                    val _ = secondStarted.complete(Unit)
                    try {
                        secondRelease.await()
                    } finally {
                        secondCancelled = true
                    }
                    TranslationResult.Translated("fresh-b", "es", target)
                }
            }
        }
        val controller = createController(engine, this)

        controller.translateMessage(messageId = 7L, rawText = "grid-a")
        runCurrent()
        firstStarted.await()

        controller.resetSessionState()

        controller.translateMessage(messageId = 7L, rawText = "grid-b")
        runCurrent()
        secondStarted.await()

        // Let the stale job finish and run its finally block while the new job for messageId 7L is active.
        val _ = firstRelease.complete(Unit)
        runCurrent()

        // A subsequent reset must still find and cancel the new job for messageId 7L.
        controller.resetSessionState()
        advanceUntilIdle()

        assertTrue("New session job must remain tracked and be cancelled by subsequent reset", secondCancelled)
        assertTrue(controller.messageStates.value.isEmpty())
    }

    @Test
    fun resetSessionStateDropsLateTranslateOutgoingPromptAndResult() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val engine = FakeChatTranslationEngine().apply {
            onTranslate = { _, target, _ ->
                val _ = started.complete(Unit)
                withContext(NonCancellable) {
                    release.await()
                }
                TranslationResult.ModelDownloadRequired(
                    sourceLanguage = "en",
                    targetLanguage = target,
                    estimatedSizeMb = 30,
                )
            }
        }
        val controller = createController(
            engine = engine,
            scope = this,
            wifiOnly = { true },
            isMetered = { true },
        )

        val deferred = async {
            controller.translateOutgoing(text = "Hello there", replyTargetLanguage = "ja")
        }
        runCurrent()
        started.await()

        controller.resetSessionState()
        val _ = release.complete(Unit)
        val result = deferred.await()

        assertTrue(result is TranslationResult.Skipped)
        assertNull(controller.pendingDownloadPrompt.value)
    }

    @Test
    fun resetSessionStateAndCloseIncrementObservableSessionEpoch() = runTest {
        val engine = FakeChatTranslationEngine()
        val controller = createController(engine, this)

        assertEquals(0L, controller.sessionEpoch.value)

        controller.resetSessionState()
        assertEquals(1L, controller.sessionEpoch.value)

        controller.resetSessionState()
        assertEquals(2L, controller.sessionEpoch.value)

        controller.close()
        assertEquals(3L, controller.sessionEpoch.value)
    }

    @Test
    fun translateOutgoingSucceedsInNewEpochAfterResetSkipsInFlightAttempt() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var callIndex = 0
        val engine = FakeChatTranslationEngine().apply {
            detectedLanguage = "en"
            onTranslate = { text, target, _ ->
                val attempt = ++callIndex
                if (attempt == 1) {
                    val _ = started.complete(Unit)
                    withContext(NonCancellable) {
                        release.await()
                    }
                    TranslationResult.Translated("[stale->$target] $text", "en", target)
                } else {
                    TranslationResult.Translated("[fresh->$target] $text", "en", target)
                }
            }
        }
        val controller = createController(engine, this)
        val initialEpoch = controller.sessionEpoch.value

        val firstDeferred = async {
            controller.translateOutgoing(text = "Hello world", replyTargetLanguage = "es")
        }
        runCurrent()
        started.await()

        controller.resetSessionState()
        assertEquals(initialEpoch + 1L, controller.sessionEpoch.value)

        val _ = release.complete(Unit)
        val firstResult = firstDeferred.await()
        assertEquals(TranslationResult.Skipped(TranslationSkipReason.BLANK), firstResult)

        val retryResult = controller.translateOutgoing(text = "Hello world", replyTargetLanguage = "es")
        assertTrue(retryResult is TranslationResult.Translated)
        assertEquals(
            "[fresh->es] Hello world",
            (retryResult as TranslationResult.Translated).translatedText,
        )
    }

    @Test
    fun messageStatesAutoTranslatedIdsAndDetectedLanguagesStayWithinConfiguredCaps() = runTest {
        val engine = FakeChatTranslationEngine()
        val controller = createController(
            engine = engine,
            scope = this,
            maxMessageStates = 3,
            maxConversationDetectedLanguages = 2,
        )

        for (i in 1L..6L) {
            controller.autoTranslateIncoming(
                conversationId = ChatTranslationController.imConversationId("peer-$i"),
                messageId = i,
                rawText = "Hola $i",
                isOutgoing = false,
            )
            advanceUntilIdle()
        }

        assertEquals(3, controller.messageStates.value.size)
        assertEquals(setOf(4L, 5L, 6L), controller.messageStates.value.keys)
        assertEquals(3, controller.autoTranslatedIdCount())

        assertEquals(2, controller.conversationDetectedLanguages.value.size)
        assertEquals(
            setOf(
                ChatTranslationController.imConversationId("peer-5"),
                ChatTranslationController.imConversationId("peer-6"),
            ),
            controller.conversationDetectedLanguages.value.keys,
        )

        // Evicted oldest messageId (1L) is no longer blocked by autoTranslatedIds if seen again.
        val callsBefore = engine.translateCalls
        controller.autoTranslateIncoming(
            conversationId = ChatTranslationController.LOCAL_CONVERSATION_ID,
            messageId = 1L,
            rawText = "Hola de nuevo",
            isOutgoing = false,
        )
        advanceUntilIdle()
        assertEquals(callsBefore + 1, engine.translateCalls)
        assertEquals(setOf(5L, 6L, 1L), controller.messageStates.value.keys)
        assertEquals(3, controller.autoTranslatedIdCount())
    }

    @Test
    fun trimMemoryForwardsTierToEngineAndPrunesCachedStatesOnAggressivePressure() = runTest {
        val engine = FakeChatTranslationEngine()
        val controller = createController(engine, this)

        controller.autoTranslateIncoming(
            conversationId = ChatTranslationController.LOCAL_CONVERSATION_ID,
            messageId = 10L,
            rawText = "Hola mundo",
            isOutgoing = false,
        )
        advanceUntilIdle()
        assertEquals(1, controller.messageStates.value.size)

        controller.trimMemory(MemoryTrimTier.NORMAL)
        assertEquals(listOf(false), engine.trimMemoryCalls)
        assertEquals(1, controller.messageStates.value.size)

        controller.trimMemory(MemoryTrimTier.AGGRESSIVE)
        assertEquals(listOf(false, true), engine.trimMemoryCalls)
        assertTrue(controller.messageStates.value.isEmpty())
        assertEquals(0, controller.autoTranslatedIdCount())
    }
}
