package app.linkpoint.viewer.chat

import android.content.Context
import app.linkpoint.core.chat.ChatAiCapabilityStatus
import app.linkpoint.core.chat.ChatDigestMessage
import app.linkpoint.core.chat.ChatDigestRequest
import app.linkpoint.core.chat.ChatDigestResult
import app.linkpoint.core.chat.ChatDigestTier
import app.linkpoint.core.chat.ChatIntelligenceEngine
import app.linkpoint.core.chat.ExtractiveChatDigestEngine
import app.linkpoint.core.chat.SecondLifeSmartReplyRanker
import app.linkpoint.core.chat.SmartReplyResult
import com.google.android.gms.tasks.Task
import com.google.common.util.concurrent.ListenableFuture
import com.google.mlkit.genai.common.DownloadCallback
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.summarization.Summarization
import com.google.mlkit.genai.summarization.SummarizationRequest
import com.google.mlkit.genai.summarization.Summarizer
import com.google.mlkit.genai.summarization.SummarizerOptions
import com.google.mlkit.nl.smartreply.SmartReply
import com.google.mlkit.nl.smartreply.SmartReplyGenerator
import com.google.mlkit.nl.smartreply.SmartReplySuggestionResult
import com.google.mlkit.nl.smartreply.TextMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Abstraction over ML Kit GenAI Summarization (AICore) so Tier 1 summarization and fallback
 * behavior can be unit-tested deterministically on JVM/Robolectric without AICore hardware.
 */
internal interface GenAiSummarizerBackend {
    suspend fun checkFeatureStatus(): ChatAiCapabilityStatus

    suspend fun downloadFeatureIfSupported(): Boolean

    suspend fun summarizeConversation(transcript: String): String?

    fun close() {}
}

/**
 * Abstraction over ML Kit Smart Reply so timeout, fallback, and SL ranking can be tested on JVM.
 */
internal interface MlKitSmartReplyBackend {
    suspend fun suggestReplies(messages: List<ChatDigestMessage>): List<String>

    fun close() {}
}

internal class AndroidGenAiSummarizerBackend(
    private val context: Context,
) : GenAiSummarizerBackend {
    private val lock = Any()
    private var summarizer: Summarizer? = null

    private fun getOrCreateClient(): Summarizer = synchronized(lock) {
        summarizer ?: Summarization.getClient(
            SummarizerOptions.builder(context.applicationContext)
                .setInputType(SummarizerOptions.InputType.CONVERSATION)
                .setOutputType(SummarizerOptions.OutputType.THREE_BULLETS)
                .setLanguage(SummarizerOptions.Language.ENGLISH)
                .setLongInputAutoTruncationEnabled(true)
                .build(),
        ).also { summarizer = it }
    }

    override suspend fun checkFeatureStatus(): ChatAiCapabilityStatus = try {
        val status = getOrCreateClient().checkFeatureStatus().awaitListenableCancellable()
        when (status) {
            FeatureStatus.AVAILABLE -> ChatAiCapabilityStatus.AVAILABLE
            FeatureStatus.DOWNLOADABLE -> ChatAiCapabilityStatus.DOWNLOADABLE
            FeatureStatus.DOWNLOADING -> ChatAiCapabilityStatus.DOWNLOADING
            else -> ChatAiCapabilityStatus.UNAVAILABLE
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        ChatAiCapabilityStatus.UNAVAILABLE
    }

    override suspend fun downloadFeatureIfSupported(): Boolean = try {
        val client = getOrCreateClient()
        val callback = object : DownloadCallback {
            override fun onDownloadStarted(bytesToDownload: Long) = Unit

            override fun onDownloadFailed(e: GenAiException) = Unit

            override fun onDownloadProgress(totalBytesDownloaded: Long) = Unit

            override fun onDownloadCompleted() = Unit
        }
        client.downloadFeature(callback).awaitListenableCancellable()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        false
    }

    override suspend fun summarizeConversation(transcript: String): String? = try {
        val request = SummarizationRequest.builder(transcript).build()
        val result = getOrCreateClient().runInference(request).awaitListenableCancellable()
        result?.summary?.trim()?.takeIf { it.isNotEmpty() }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    }

    override fun close() {
        val toClose = synchronized(lock) {
            val existing = summarizer
            summarizer = null
            existing
        }
        val _ = runCatching { toClose?.close() }
    }
}

internal class AndroidMlKitSmartReplyBackend : MlKitSmartReplyBackend {
    private val lock = Any()
    private var generator: SmartReplyGenerator? = null

    private fun getOrCreateGenerator(): SmartReplyGenerator = synchronized(lock) {
        generator ?: SmartReply.getClient().also { generator = it }
    }

    override suspend fun suggestReplies(messages: List<ChatDigestMessage>): List<String> {
        val conversation = messages
            .filter { !it.isSystem && it.text.isNotBlank() }
            .takeLast(MAX_SMART_REPLY_CONTEXT_TURNS)
            .map { msg ->
                if (msg.isOutgoing) {
                    TextMessage.createForLocalUser(msg.text, msg.timestampMs)
                } else {
                    TextMessage.createForRemoteUser(
                        msg.text,
                        msg.timestampMs,
                        msg.senderName.ifBlank { "resident" },
                    )
                }
            }
        if (conversation.isEmpty()) return emptyList()
        return try {
            val result = getOrCreateGenerator().suggestReplies(conversation).awaitTaskCancellable()
            if (result.status != SmartReplySuggestionResult.STATUS_SUCCESS) {
                emptyList()
            } else {
                result.suggestions.mapNotNull { it.text.trim().takeIf { t -> t.isNotEmpty() } }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            emptyList()
        }
    }

    override fun close() {
        val toClose = synchronized(lock) {
            val existing = generator
            generator = null
            existing
        }
        val _ = runCatching { toClose?.close() }
    }

    companion object {
        private const val MAX_SMART_REPLY_CONTEXT_TURNS = 10
    }
}

/**
 * Two-tier on-device [ChatIntelligenceEngine]:
 * - **Tier 1 (AICore / Gemini Nano)**: Uses ML Kit GenAI Summarization when available on the device,
 *   guarded behind runtime capability checks and [ChatAiModelGovernance].
 * - **Tier 2 (Universal Fallback)**: Deterministic [ExtractiveChatDigestEngine] on all `minSdk = 29`
 *   devices whenever AICore is unavailable, downloading, or fails.
 * - **Smart Reply**: Runs ML Kit Smart Reply within a strict 250 ms latency budget and merges with
 *   [SecondLifeSmartReplyRanker] for Second Life context awareness.
 */
class MlKitChatIntelligenceEngine internal constructor(
    private val summarizerBackend: GenAiSummarizerBackend,
    private val smartReplyBackend: MlKitSmartReplyBackend,
    private val governance: ChatAiModelGovernance? = null,
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val smartReplyTimeoutMs: Long = ChatIntelligenceEngine.SMART_REPLY_TIMEOUT_MS,
    private val nativeMlKitAllowedProvider: () -> Boolean = { true },
) : ChatIntelligenceEngine {
    constructor(
        context: Context,
        governance: ChatAiModelGovernance? = null,
        computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
        nativeMlKitAllowedProvider: () -> Boolean = { true },
    ) : this(
        summarizerBackend = AndroidGenAiSummarizerBackend(context.applicationContext),
        smartReplyBackend = AndroidMlKitSmartReplyBackend(),
        governance = governance,
        computeDispatcher = computeDispatcher,
        smartReplyTimeoutMs = ChatIntelligenceEngine.SMART_REPLY_TIMEOUT_MS,
        nativeMlKitAllowedProvider = nativeMlKitAllowedProvider,
    )

    private fun isNativeMlKitAllowed(): Boolean = nativeMlKitAllowedProvider() && (governance?.isNativeMlKitAllowed() != false)

    override suspend fun checkSummarizerCapability(): ChatAiCapabilityStatus = withContext(computeDispatcher) {
        if (!isNativeMlKitAllowed()) {
            governance?.updateCachedCapability(ChatAiCapabilityStatus.UNAVAILABLE)
            return@withContext ChatAiCapabilityStatus.UNAVAILABLE
        }
        val status = try {
            summarizerBackend.checkFeatureStatus()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            ChatAiCapabilityStatus.UNAVAILABLE
        }
        governance?.updateCachedCapability(status)
        status
    }

    override suspend fun summarize(
        request: ChatDigestRequest,
        allowTier1Download: Boolean,
    ): ChatDigestResult = withContext(computeDispatcher) {
        val fallback = ExtractiveChatDigestEngine.summarize(request)
        if (fallback.messageCount == 0 || !isNativeMlKitAllowed()) {
            return@withContext fallback
        }

        val capability = checkSummarizerCapability()
        val tier1Ready = when (capability) {
            ChatAiCapabilityStatus.AVAILABLE -> true

            ChatAiCapabilityStatus.DOWNLOADABLE -> {
                if (allowTier1Download && (governance?.canDownloadModel() != false)) {
                    summarizerBackend.downloadFeatureIfSupported() &&
                        checkSummarizerCapability() == ChatAiCapabilityStatus.AVAILABLE
                } else {
                    false
                }
            }

            ChatAiCapabilityStatus.DOWNLOADING,
            ChatAiCapabilityStatus.UNAVAILABLE,
            -> false
        }

        if (!tier1Ready) {
            return@withContext fallback
        }

        val transcript = formatConversationForGenAi(request)
        val rawSummary = try {
            summarizerBackend.summarizeConversation(transcript)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
        val parsedBullets = rawSummary?.let { ExtractiveChatDigestEngine.parseBullets(it, request.maxBullets) }
            .orEmpty()
        if (parsedBullets.isEmpty()) {
            return@withContext fallback
        }

        fallback.copy(
            bullets = parsedBullets,
            tier = ChatDigestTier.AICORE_GENAI,
        )
    }

    override suspend fun suggestReplies(
        recentMessages: List<ChatDigestMessage>,
        selfDisplayName: String?,
        maxSuggestions: Int,
    ): SmartReplyResult = withContext(computeDispatcher) {
        val nonSystem = recentMessages.filter { !it.isSystem && it.text.isNotBlank() }
        val latest = nonSystem.lastOrNull()
        if (latest == null || latest.isOutgoing) {
            return@withContext SmartReplyResult(
                suggestions = emptyList(),
                usedMlKit = false,
                timedOut = false,
            )
        }

        if (!isNativeMlKitAllowed()) {
            val ranked = SecondLifeSmartReplyRanker.rank(
                recentMessages = nonSystem,
                mlKitSuggestions = emptyList(),
                selfDisplayName = selfDisplayName,
                maxSuggestions = maxSuggestions,
            )
            return@withContext SmartReplyResult(
                suggestions = ranked,
                usedMlKit = false,
                timedOut = false,
            )
        }

        var timedOut = false
        val mlKitRaw = withTimeoutOrNull(smartReplyTimeoutMs.coerceAtLeast(1L)) {
            try {
                smartReplyBackend.suggestReplies(nonSystem)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                emptyList()
            }
        }
        if (mlKitRaw == null) {
            timedOut = true
        }
        val mlKitList = mlKitRaw.orEmpty()
        val ranked = SecondLifeSmartReplyRanker.rank(
            recentMessages = nonSystem,
            mlKitSuggestions = mlKitList,
            selfDisplayName = selfDisplayName,
            maxSuggestions = maxSuggestions,
        )
        SmartReplyResult(
            suggestions = ranked,
            usedMlKit = mlKitList.isNotEmpty(),
            timedOut = timedOut,
        )
    }

    override fun trimMemory(aggressive: Boolean) {
        summarizerBackend.close()
        smartReplyBackend.close()
    }

    override fun close() {
        summarizerBackend.close()
        smartReplyBackend.close()
    }

    private fun formatConversationForGenAi(request: ChatDigestRequest): String {
        val sb = StringBuilder()
        for (msg in request.messages.filter { !it.isSystem && it.text.isNotBlank() }.takeLast(MAX_GENAI_TURNS)) {
            val speaker = msg.senderName.trim().ifEmpty { "Resident" }
            val line = "$speaker: ${msg.text.trim()}\n"
            if (sb.length + line.length > MAX_GENAI_INPUT_CHARS) break
            sb.append(line)
        }
        return sb.toString().trim()
    }

    companion object {
        private const val MAX_GENAI_TURNS = 60
        private const val MAX_GENAI_INPUT_CHARS = 8_000
    }
}

private val DIRECT_EXECUTOR = Executor { command -> command.run() }

private suspend fun <T> ListenableFuture<T>.awaitListenableCancellable(): T = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation {
        val _ = cancel(true)
    }
    addListener(
        {
            if (!cont.isActive) return@addListener
            try {
                cont.resume(get())
            } catch (e: Throwable) {
                val cause = e.cause ?: e
                if (cause is CancellationException) {
                    val _ = cont.cancel(cause)
                } else {
                    cont.resumeWithException(cause)
                }
            }
        },
        DIRECT_EXECUTOR,
    )
}

private suspend fun <T> Task<T>.awaitTaskCancellable(): T = suspendCancellableCoroutine { cont ->
    val _ = addOnSuccessListener { result ->
        if (cont.isActive) {
            cont.resume(result)
        }
    }
    val _ = addOnFailureListener { error ->
        if (cont.isActive) {
            cont.resumeWithException(error)
        }
    }
    val _ = addOnCanceledListener {
        if (cont.isActive) {
            val _ = cont.cancel()
        }
    }
}
