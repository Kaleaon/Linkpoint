package app.linkpoint.viewer.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.chat.ChatTranslationEngine
import app.linkpoint.core.chat.TranslationResult
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.chat.ChatTranslationController
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class ChatTranslationPreviewRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class ControllablePreviewEngine(
        private val onTranslate: suspend (attempt: Int, text: String, targetLanguage: String) -> TranslationResult,
    ) : ChatTranslationEngine {
        val translateCalls = AtomicInteger(0)

        override suspend fun identifyLanguage(text: String): String = "en"

        override suspend fun isModelDownloaded(languageCode: String): Boolean = true

        override suspend fun translate(
            text: String,
            targetLanguage: String,
            sourceLanguageHint: String?,
            allowDownload: Boolean,
            requireWifi: Boolean,
        ): TranslationResult {
            val attempt = translateCalls.incrementAndGet()
            return onTranslate(attempt, text, targetLanguage)
        }

        override suspend fun listDownloadedModels(): Set<String> = setOf("en", "es")

        override suspend fun downloadModel(
            languageCode: String,
            requireWifi: Boolean,
        ): Result<Unit> = Result.success(Unit)

        override suspend fun deleteModel(languageCode: String): Result<Unit> = Result.success(Unit)

        override fun clearCache() = Unit

        override fun close() = Unit
    }

    private fun installTestEngine(
        controller: ChatTranslationController,
        engine: ChatTranslationEngine,
    ) {
        val field = ChatTranslationController::class.java.getDeclaredField("engine")
        field.isAccessible = true
        field.set(controller, engine)
    }

    @Test
    fun resetSessionStateRestartsOutgoingPreviewForUnchangedDraft() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val firstStarted = CompletableDeferred<Unit>()
        val firstRelease = CompletableDeferred<Unit>()
        val secondCompleted = CompletableDeferred<Unit>()
        val engine = ControllablePreviewEngine { attempt, text, target ->
            if (attempt == 1) {
                val _ = firstStarted.complete(Unit)
                withContext(NonCancellable) {
                    firstRelease.await()
                }
                TranslationResult.Translated("[stale->$target] $text", "en", target)
            } else {
                val result = TranslationResult.Translated("[fresh->$target] $text", "en", target)
                val _ = secondCompleted.complete(Unit)
                result
            }
        }
        installTestEngine(host.chatTranslationController, engine)

        var latestPreview = OutgoingTranslationPreviewState()
        composeRule.setContent {
            latestPreview = rememberOutgoingTranslationPreview(
                host = host,
                enabled = true,
                draftText = "Meet at the plaza",
                replyLanguageCode = "es",
                isLocalChat = true,
            )
        }

        composeRule.mainClock.advanceTimeBy(300L)
        composeRule.waitForIdle()
        runBlocking {
            withTimeout(5_000L) { firstStarted.await() }
        }

        // Simulate clearActiveGridCachesLocked() calling resetSessionState() mid-translation.
        host.chatTranslationController.resetSessionState()
        val _ = firstRelease.complete(Unit)

        composeRule.mainClock.advanceTimeBy(300L)
        composeRule.waitForIdle()
        runBlocking {
            withTimeout(5_000L) { secondCompleted.await() }
        }
        composeRule.waitForIdle()

        assertEquals(2, engine.translateCalls.get())
        assertEquals("[fresh->es] Meet at the plaza", latestPreview.translatedText)
        assertFalse(latestPreview.isLoading)
        assertFalse(latestPreview.isExcluded)
        assertNull(latestPreview.errorMessage)
    }

    @Test
    fun resetSessionStateWithDisabledOrBlankDraftClearsPreviewWithoutTranslating() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val engine = ControllablePreviewEngine { _, text, target ->
            TranslationResult.Translated("[$target] $text", "en", target)
        }
        installTestEngine(host.chatTranslationController, engine)

        var disabledPreview = OutgoingTranslationPreviewState(translatedText = "stale")
        var blankPreview = OutgoingTranslationPreviewState(translatedText = "stale")
        composeRule.setContent {
            disabledPreview = rememberOutgoingTranslationPreview(
                host = host,
                enabled = false,
                draftText = "Hello",
                replyLanguageCode = "es",
                isLocalChat = true,
            )
            blankPreview = rememberOutgoingTranslationPreview(
                host = host,
                enabled = true,
                draftText = "   ",
                replyLanguageCode = "es",
                isLocalChat = true,
            )
        }

        composeRule.mainClock.advanceTimeBy(300L)
        composeRule.waitForIdle()

        host.chatTranslationController.resetSessionState()
        composeRule.mainClock.advanceTimeBy(300L)
        composeRule.waitForIdle()

        assertEquals(0, engine.translateCalls.get())
        assertEquals(OutgoingTranslationPreviewState(), disabledPreview)
        assertEquals(OutgoingTranslationPreviewState(), blankPreview)
    }
}
