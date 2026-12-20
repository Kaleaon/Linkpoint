package app.linkpoint.viewer

import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.chat.ChatTranslationEngine
import app.linkpoint.core.chat.TranslationResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.net.AutoReconnectController
import app.linkpoint.core.net.BasicNetworkMonitor
import app.linkpoint.core.net.ReconnectAttemptResult
import app.linkpoint.viewer.chat.ChatTranslationController
import app.linkpoint.viewer.chat.MessageTranslationState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class ChatTranslationReconnectResetRobolectricTest {

    private class StubTranslationEngine : ChatTranslationEngine {
        var clearCacheCalls = 0
        var releaseTranslatorsCalls = 0

        /** Completed by the first [releaseTranslators] call, the last step of a reset. */
        val releaseTranslatorsSignal = CompletableDeferred<Unit>()

        override suspend fun identifyLanguage(text: String): String = "es"

        override suspend fun isModelDownloaded(languageCode: String): Boolean = true

        override suspend fun translate(
            text: String,
            targetLanguage: String,
            sourceLanguageHint: String?,
            allowDownload: Boolean,
            requireWifi: Boolean,
        ): TranslationResult = TranslationResult.Translated(
            translatedText = "[es->$targetLanguage] $text",
            sourceLanguage = "es",
            targetLanguage = targetLanguage,
        )

        override suspend fun listDownloadedModels(): Set<String> = setOf("en", "es")

        override suspend fun downloadModel(
            languageCode: String,
            requireWifi: Boolean,
        ): Result<Unit> = Result.success(Unit)

        override suspend fun deleteModel(languageCode: String): Result<Unit> = Result.success(Unit)

        override fun clearCache() {
            clearCacheCalls++
        }

        override fun releaseTranslators() {
            releaseTranslatorsCalls++
            val _ = releaseTranslatorsSignal.complete(Unit)
        }

        override fun close() = Unit
    }

    private fun installStubEngine(controller: ChatTranslationController): StubTranslationEngine {
        val stub = StubTranslationEngine()
        val field = ChatTranslationController::class.java.getDeclaredField("engine")
        field.isAccessible = true
        field.set(controller, stub)
        return stub
    }

    @Suppress("UNCHECKED_CAST")
    private fun emitNotice(session: ViewerSession, notice: ViewerNotice) {
        val field = ViewerSession::class.java.getDeclaredField("_notices")
        field.isAccessible = true
        val flow = field.get(session) as MutableSharedFlow<ViewerNotice>
        assertTrue(flow.tryEmit(notice))
    }

    private fun seedTranslationState(controller: ChatTranslationController, messageId: Long) {
        controller.translateMessage(
            messageId = messageId,
            rawText = "Hola mundo",
            conversationId = ChatTranslationController.LOCAL_CONVERSATION_ID,
        )
        runBlocking {
            withTimeout(5_000L) {
                val _ = controller.messageStates.first { it[messageId] is MessageTranslationState.Translated }
            }
        }
        assertNotNull(controller.messageStates.value[messageId])
        assertEquals(
            "es",
            controller.conversationDetectedLanguages.value[ChatTranslationController.LOCAL_CONVERSATION_ID],
        )
    }

    @Test
    fun cancelLoginResetsChatTranslationSessionState() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val stub = installStubEngine(host.chatTranslationController)

        seedTranslationState(host.chatTranslationController, messageId = 101L)
        val epochBefore = host.chatTranslationController.sessionEpoch.value

        host.cancelLogin()

        assertEquals(epochBefore + 1L, host.chatTranslationController.sessionEpoch.value)
        assertTrue(host.chatTranslationController.messageStates.value.isEmpty())
        assertTrue(host.chatTranslationController.conversationDetectedLanguages.value.isEmpty())
        assertEquals(1, stub.clearCacheCalls)
        assertEquals(1, stub.releaseTranslatorsCalls)
    }

    @Test
    fun kickedDisconnectNoticeResetsChatTranslationSessionState() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val stub = installStubEngine(host.chatTranslationController)

        seedTranslationState(host.chatTranslationController, messageId = 102L)
        val epochBefore = host.chatTranslationController.sessionEpoch.value

        emitNotice(host.session, ViewerNotice.Disconnected(reason = "Kicked by administrator", kicked = true))

        runBlocking {
            withTimeout(5_000L) {
                val _ = host.chatTranslationController.sessionEpoch.first { it > epochBefore }
                // Engine cleanup runs after the epoch is published; wait for it
                // to finish before asserting the stub call counts.
                stub.releaseTranslatorsSignal.await()
            }
        }

        assertTrue(
            "messageStates not cleared after kicked reset: " +
                "keys=${host.chatTranslationController.messageStates.value.keys} " +
                "epoch=${host.chatTranslationController.sessionEpoch.value} (before=$epochBefore)",
            host.chatTranslationController.messageStates.value.isEmpty(),
        )
        assertTrue(
            "conversationDetectedLanguages not cleared after kicked reset: " +
                "${host.chatTranslationController.conversationDetectedLanguages.value}",
            host.chatTranslationController.conversationDetectedLanguages.value.isEmpty(),
        )
        assertEquals(1, stub.clearCacheCalls)
        assertEquals(1, stub.releaseTranslatorsCalls)
    }

    @Test
    fun disablingAutoReconnectWhileDisconnectedResetsChatTranslationSessionState() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val stub = installStubEngine(host.chatTranslationController)
        assertEquals(ConnectionState.DISCONNECTED, host.session.state.value)

        seedTranslationState(host.chatTranslationController, messageId = 103L)
        val epochBefore = host.chatTranslationController.sessionEpoch.value

        host.setAutoReconnect(false)

        assertEquals(epochBefore + 1L, host.chatTranslationController.sessionEpoch.value)
        assertTrue(host.chatTranslationController.messageStates.value.isEmpty())
        assertTrue(host.chatTranslationController.conversationDetectedLanguages.value.isEmpty())
        assertEquals(1, stub.clearCacheCalls)
        assertEquals(1, stub.releaseTranslatorsCalls)
    }

    @Test
    fun terminalAutoReconnectCallbacksResetChatTranslationSessionState() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val stub = StubTranslationEngine()
            val controller = ChatTranslationController(
                engine = stub,
                scope = scope,
                targetLanguageProvider = { "en" },
                wifiOnlyProvider = { true },
                isMeteredNetworkProvider = { false },
            )

            // 1. onNeedsMfa
            seedTranslationState(controller, messageId = 201L)
            val epochBeforeMfa = controller.sessionEpoch.value
            val mfaResult = awaitReconnectAttempt(
                userWantsConnected = MutableStateFlow(true),
                connectionState = MutableStateFlow(ConnectionState.DISCONNECTED),
                loginUiState = MutableStateFlow<LoginUi>(LoginUi.NeedsMfa("MFA required")),
                onNeedsMfa = { controller.resetSessionState() },
                onPermanentFailure = {},
                onTimeoutCleanup = {},
                timeoutMs = 200L,
            )
            assertEquals(ReconnectAttemptResult.ABORT, mfaResult)
            assertEquals(epochBeforeMfa + 1L, controller.sessionEpoch.value)
            assertTrue(controller.messageStates.value.isEmpty())

            // 2. onPermanentFailure
            seedTranslationState(controller, messageId = 202L)
            val epochBeforePerm = controller.sessionEpoch.value
            val permResult = awaitReconnectAttempt(
                userWantsConnected = MutableStateFlow(true),
                connectionState = MutableStateFlow(ConnectionState.DISCONNECTED),
                loginUiState = MutableStateFlow<LoginUi>(
                    LoginUi.Failed(message = "Bad credentials", code = "bad_credentials"),
                ),
                onNeedsMfa = {},
                onPermanentFailure = { controller.resetSessionState() },
                onTimeoutCleanup = {},
                timeoutMs = 200L,
            )
            assertEquals(ReconnectAttemptResult.ABORT, permResult)
            assertEquals(epochBeforePerm + 1L, controller.sessionEpoch.value)
            assertTrue(controller.messageStates.value.isEmpty())

            // 3. onExhausted
            seedTranslationState(controller, messageId = 203L)
            val epochBeforeExhausted = controller.sessionEpoch.value
            val exhausted = CompletableDeferred<Unit>()
            val reconnectController = AutoReconnectController(
                scope = scope,
                networkMonitor = BasicNetworkMonitor(initialOnline = true),
                maxAttempts = 1,
                baseDelayMs = 1L,
                maxDelayMs = 1L,
            )
            val started = reconnectController.start(
                shouldContinue = { true },
                attemptReconnect = { ReconnectAttemptResult.RETRY },
                onExhausted = {
                    controller.resetSessionState()
                    val _ = exhausted.complete(Unit)
                },
            )
            assertTrue(started)
            withTimeout(5_000L) { exhausted.await() }
            assertEquals(epochBeforeExhausted + 1L, controller.sessionEpoch.value)
            assertTrue(controller.messageStates.value.isEmpty())
            assertEquals(3, stub.clearCacheCalls)
            assertEquals(3, stub.releaseTranslatorsCalls)
        } finally {
            scope.cancel()
        }
    }
}
