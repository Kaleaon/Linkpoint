package app.linkpoint.viewer.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConferenceChatEntry
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.RadarPresenceEvent
import app.linkpoint.core.model.ScriptDialog
import app.linkpoint.viewer.AlertClassification
import app.linkpoint.viewer.AlertPriority
import app.linkpoint.viewer.PrivacyShieldPolicy
import app.linkpoint.viewer.PrivacyShieldRedactedSpokenStrings
import app.linkpoint.viewer.RadarAlertFormatter
import app.linkpoint.viewer.RadarAlertStrings
import app.linkpoint.viewer.chat.ChatTranslationController
import app.linkpoint.viewer.chat.MessageTranslationState
import app.linkpoint.viewer.ui.SystemDialogMoment
import app.linkpoint.viewer.voice.VoiceAudioRoutingState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Lifecycle & availability status of the backing Android `TextToSpeech` engine. */
enum class SpokenReadoutEngineStatus {
    UNINITIALIZED,
    INITIALIZING,
    READY,
    UNAVAILABLE,
    LANGUAGE_MISSING,
}

/** Observable state snapshot for UI settings notices, quick toggles, and `ViewerService` controls. */
data class SpokenReadoutState(
    val engineStatus: SpokenReadoutEngineStatus = SpokenReadoutEngineStatus.UNINITIALIZED,
    val isSpeaking: Boolean = false,
    val isMuted: Boolean = false,
    val isSuppressedByDictation: Boolean = false,
    val queueDepth: Int = 0,
    val activeLocaleTag: String? = null,
    val lastMissingLocaleTag: String? = null,
) {
    val isEngineDegraded: Boolean
        get() = engineStatus == SpokenReadoutEngineStatus.UNAVAILABLE ||
            engineStatus == SpokenReadoutEngineStatus.LANGUAGE_MISSING
}

/**
 * Classified alert event forwarded from [app.linkpoint.viewer.ForegroundAlertRouter] to
 * [SpokenReadoutCoordinator].
 */
sealed class SpokenAlertEvent {
    abstract val classification: AlertClassification

    data class Chat(
        val entry: ChatEntry,
        override val classification: AlertClassification,
    ) : SpokenAlertEvent()

    data class GroupChat(
        val entry: GroupChatEntry,
        override val classification: AlertClassification,
    ) : SpokenAlertEvent()

    data class ConferenceChat(
        val entry: ConferenceChatEntry,
        override val classification: AlertClassification,
    ) : SpokenAlertEvent()

    data class RadarPresence(
        val event: RadarPresenceEvent,
        override val classification: AlertClassification,
    ) : SpokenAlertEvent()

    data class ScriptDialogAlert(
        val dialog: ScriptDialog,
        override val classification: AlertClassification,
    ) : SpokenAlertEvent()
}

/** Pure speech request queued into [SpokenReadoutCoordinator]. */
data class SpokenReadoutItem(
    val channel: SpokenReadoutChannel,
    val priority: AlertPriority,
    val rawText: String,
    val senderId: UUID? = null,
    val senderName: String? = null,
    val messageId: Long? = null,
    val conversationId: String? = null,
    val soundEffect: UiSoundEffect? = null,
    val respectDoNotDisturb: Boolean = true,
    val enqueuedAtMs: Long = System.currentTimeMillis(),
    val explicitLocaleTag: String? = null,
)

/** Resolved speech text and optional BCP-47 locale tag after querying [ChatTranslationController]. */
data class ResolvedSpokenText(
    val text: String,
    val localeTag: String?,
    val missingRequestedLocaleTag: String? = null,
)

/**
 * Pure translation and locale selector for spoken readout.
 *
 * - If [messageId] has a [MessageTranslationState.Translated] entry (and is not showing original),
 *   speaks `translatedText` in `targetLanguage` when supported by the TTS engine.
 * - Otherwise speaks [rawText] using [conversationDetectedLanguages] for [conversationId] when
 *   supported by the TTS engine.
 */
object SpokenReadoutLocaleResolver {
    fun resolve(
        rawText: String,
        messageId: Long?,
        conversationId: String?,
        explicitLocaleTag: String?,
        translationStates: Map<Long, MessageTranslationState>,
        detectedLanguages: Map<String, String>,
        isLanguageSupported: (String) -> Boolean,
    ): ResolvedSpokenText {
        val translated = messageId?.let { translationStates[it] as? MessageTranslationState.Translated }
        val textToSpeak: String
        val requestedTag: String?
        if (translated != null && !translated.showingOriginal && translated.translatedText.isNotBlank()) {
            textToSpeak = translated.translatedText
            requestedTag = translated.targetLanguage.trim().takeIf { it.isNotEmpty() }
        } else {
            textToSpeak = rawText
            requestedTag = explicitLocaleTag?.trim()?.takeIf { it.isNotEmpty() }
                ?: conversationId?.let { detectedLanguages[it] }?.trim()?.takeIf { it.isNotEmpty() }
        }
        if (requestedTag == null) {
            return ResolvedSpokenText(text = textToSpeak, localeTag = null)
        }
        return if (isLanguageSupported(requestedTag)) {
            ResolvedSpokenText(text = textToSpeak, localeTag = requestedTag)
        } else {
            ResolvedSpokenText(
                text = textToSpeak,
                localeTag = null,
                missingRequestedLocaleTag = requestedTag,
            )
        }
    }
}

/** Pure, concise spoken phrasing and truncation helpers for chat, radar, and `llDialog` prompts. */
object SpokenReadoutFormatter {
    const val DEFAULT_MAX_UTTERANCE_CHARS: Int = 240
    private const val MAX_INLINE_DIALOG_CHOICES: Int = 4
    private val WHITESPACE_REGEX = Regex("\\s+")

    fun normalize(text: String): String = text.replace(WHITESPACE_REGEX, " ").trim()

    fun truncate(
        text: String,
        maxChars: Int = DEFAULT_MAX_UTTERANCE_CHARS,
    ): String {
        val cleaned = normalize(text)
        if (cleaned.length <= maxChars) return cleaned
        if (maxChars <= 1) return "…"
        val budget = maxChars - 1
        val lastSpace = cleaned.lastIndexOf(' ', startIndex = budget)
        val cut = if (lastSpace >= budget / 2) lastSpace else budget
        return cleaned.substring(0, cut).trimEnd() + "…"
    }

    fun formatSenderBody(
        senderName: String?,
        body: String,
        maxChars: Int = DEFAULT_MAX_UTTERANCE_CHARS,
    ): String {
        val cleanBody = normalize(body)
        if (cleanBody.isEmpty()) return ""
        val cleanSender = senderName?.let(::normalize)?.takeIf { it.isNotEmpty() }
        val combined = if (cleanSender != null) "$cleanSender: $cleanBody" else cleanBody
        return truncate(combined, maxChars)
    }

    /**
     * Formats a [ScriptDialog] (`llDialog` or `llTextBox`) into a concise spoken announcement with
     * object name, message text, and available choices.
     */
    fun formatScriptDialog(
        dialog: ScriptDialog,
        maxChars: Int = DEFAULT_MAX_UTTERANCE_CHARS,
    ): String {
        val objectName = normalize(dialog.objectName).ifEmpty { "Scripted object" }
        val message = normalize(dialog.message)
        val choicesSummary = when {
            dialog.isTextBox -> "Text reply requested."

            dialog.visibleButtons.isEmpty() -> ""

            dialog.visibleButtons.size <= MAX_INLINE_DIALOG_CHOICES -> {
                val labels = dialog.visibleButtons.map(::normalize).filter { it.isNotEmpty() }
                if (labels.isEmpty()) "" else "Choices: ${labels.joinToString(", ")}."
            }

            else -> {
                val labels = dialog.visibleButtons.map(::normalize).filter { it.isNotEmpty() }
                if (labels.isEmpty()) {
                    ""
                } else {
                    "${labels.size} choices including ${labels.take(3).joinToString(", ")}."
                }
            }
        }
        val parts = buildList {
            add("Dialog from $objectName.")
            if (message.isNotEmpty()) {
                add(if (message.endsWith('.') || message.endsWith('!') || message.endsWith('?')) message else "$message.")
            }
            if (choicesSummary.isNotEmpty()) {
                add(choicesSummary)
            }
        }
        return truncate(parts.joinToString(" "), maxChars)
    }

    /** Formats a [SystemDialogMoment.ScriptDialogPrompt] surfaced by `SystemDialogQueueBuilder`. */
    fun formatScriptDialogMoment(
        moment: SystemDialogMoment.ScriptDialogPrompt,
        maxChars: Int = DEFAULT_MAX_UTTERANCE_CHARS,
    ): String = formatScriptDialog(moment.dialog, maxChars)
}

/** Injectable TTS engine abstraction so [SpokenReadoutCoordinator] stays JVM-testable. */
interface SpokenReadoutTtsEngine {
    fun initialize(onReady: (SpokenReadoutEngineStatus) -> Unit)
    fun isLanguageAvailable(localeTag: String): Boolean
    fun speak(
        utteranceId: String,
        text: String,
        localeTag: String?,
        volume: Float,
        speechRate: Float,
        onDone: (String) -> Unit,
        onError: (String, Int) -> Unit,
    ): Boolean
    fun stop()
    fun shutdown()
}

/**
 * Non-blocking Android [TextToSpeech] implementation.
 *
 * Initializes the system TTS service on [initDispatcher] (never blocking the main thread), configures
 * `USAGE_ASSISTANCE_ACCESSIBILITY` + `CONTENT_TYPE_SPEECH`, and degrades cleanly to
 * [SpokenReadoutEngineStatus.UNAVAILABLE] or [SpokenReadoutEngineStatus.LANGUAGE_MISSING] when no
 * TTS engine or language pack is installed.
 */
class AndroidSpokenReadoutTtsEngine(
    private val appContext: Context,
    private val scope: CoroutineScope,
    private val initDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : SpokenReadoutTtsEngine {
    private val lock = Any()
    private var tts: TextToSpeech? = null
    private var initialized = false
    private var initializing = false
    private var shutDown = false
    private val pendingCallbacks = mutableListOf<(SpokenReadoutEngineStatus) -> Unit>()
    private val doneCallbacks = ConcurrentHashMap<String, (String) -> Unit>()
    private val errorCallbacks = ConcurrentHashMap<String, (String, Int) -> Unit>()

    override fun initialize(onReady: (SpokenReadoutEngineStatus) -> Unit) {
        val shouldStart = synchronized(lock) {
            if (shutDown) {
                onReady(SpokenReadoutEngineStatus.UNAVAILABLE)
                return
            }
            if (initialized) {
                val engine = tts
                val status = if (engine != null) SpokenReadoutEngineStatus.READY else SpokenReadoutEngineStatus.UNAVAILABLE
                onReady(status)
                return
            }
            pendingCallbacks += onReady
            if (initializing) {
                false
            } else {
                initializing = true
                true
            }
        }
        if (!shouldStart) return

        val _ = scope.launch(initDispatcher) {
            var instance: TextToSpeech? = null
            try {
                instance = TextToSpeech(appContext) { status ->
                    handleInitResult(instance, status)
                }
            } catch (_: RuntimeException) {
                handleInitResult(null, TextToSpeech.ERROR)
            }
        }
    }

    private fun handleInitResult(
        instance: TextToSpeech?,
        status: Int,
    ) {
        val callbacks: List<(SpokenReadoutEngineStatus) -> Unit>
        val resolvedStatus: SpokenReadoutEngineStatus
        var shutdownOrphan = false
        synchronized(lock) {
            initializing = false
            callbacks = pendingCallbacks.toList()
            pendingCallbacks.clear()
            if (shutDown || instance == null || status != TextToSpeech.SUCCESS) {
                shutdownOrphan = instance != null
                tts = null
                initialized = false
                resolvedStatus = SpokenReadoutEngineStatus.UNAVAILABLE
            } else {
                tts = instance
                initialized = true
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val _ = runCatching { instance.setAudioAttributes(attrs) }
                val _ = runCatching {
                    instance.setOnUtteranceProgressListener(
                        object : UtteranceProgressListener() {
                            override fun onStart(utteranceId: String?) = Unit

                            override fun onDone(utteranceId: String?) {
                                val id = utteranceId ?: return
                                val _ = errorCallbacks.remove(id)
                                doneCallbacks.remove(id)?.invoke(id)
                            }

                            @Deprecated("Deprecated in Android API 21")
                            override fun onError(utteranceId: String?) {
                                val id = utteranceId ?: return
                                val _ = doneCallbacks.remove(id)
                                errorCallbacks.remove(id)?.invoke(id, TextToSpeech.ERROR)
                            }

                            override fun onError(
                                utteranceId: String?,
                                errorCode: Int,
                            ) {
                                val id = utteranceId ?: return
                                val _ = doneCallbacks.remove(id)
                                errorCallbacks.remove(id)?.invoke(id, errorCode)
                            }
                        },
                    )
                }
                val defaultLangStatus = runCatching {
                    instance.isLanguageAvailable(Locale.getDefault())
                }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
                resolvedStatus = if (
                    defaultLangStatus == TextToSpeech.LANG_MISSING_DATA ||
                    defaultLangStatus == TextToSpeech.LANG_NOT_SUPPORTED
                ) {
                    SpokenReadoutEngineStatus.LANGUAGE_MISSING
                } else {
                    SpokenReadoutEngineStatus.READY
                }
            }
        }
        if (shutdownOrphan && instance != null) {
            val _ = runCatching { instance.shutdown() }
        }
        for (cb in callbacks) {
            cb(resolvedStatus)
        }
    }

    override fun isLanguageAvailable(localeTag: String): Boolean {
        val engine = synchronized(lock) { tts } ?: return false
        val locale = Locale.forLanguageTag(localeTag)
        if (locale.language.isNullOrBlank()) return false
        val availability = runCatching { engine.isLanguageAvailable(locale) }
            .getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        return availability == TextToSpeech.LANG_AVAILABLE ||
            availability == TextToSpeech.LANG_COUNTRY_AVAILABLE ||
            availability == TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE
    }

    override fun speak(
        utteranceId: String,
        text: String,
        localeTag: String?,
        volume: Float,
        speechRate: Float,
        onDone: (String) -> Unit,
        onError: (String, Int) -> Unit,
    ): Boolean {
        val engine = synchronized(lock) { tts } ?: return false
        doneCallbacks[utteranceId] = onDone
        errorCallbacks[utteranceId] = onError
        val targetLocale = localeTag?.let { Locale.forLanguageTag(it) }?.takeIf { !it.language.isNullOrBlank() }
            ?: Locale.getDefault()
        val _ = runCatching { engine.setLanguage(targetLocale) }
        val _ = runCatching { engine.setSpeechRate(speechRate.coerceIn(0.5f, 2.0f)) }
        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume.coerceIn(0f, 1f))
        }
        val result = runCatching {
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
        }.getOrDefault(TextToSpeech.ERROR)
        if (result != TextToSpeech.SUCCESS) {
            val _ = doneCallbacks.remove(utteranceId)
            val _ = errorCallbacks.remove(utteranceId)
            return false
        }
        return true
    }

    override fun stop() {
        val engine = synchronized(lock) { tts }
        doneCallbacks.clear()
        errorCallbacks.clear()
        if (engine != null) {
            val _ = runCatching { engine.stop() }
        }
    }

    override fun shutdown() {
        val engine: TextToSpeech?
        synchronized(lock) {
            shutDown = true
            initialized = false
            initializing = false
            pendingCallbacks.clear()
            engine = tts
            tts = null
        }
        doneCallbacks.clear()
        errorCallbacks.clear()
        if (engine != null) {
            val _ = runCatching {
                engine.stop()
                engine.shutdown()
            }
        }
    }
}

/** Detects whether any wired, USB, hearing aid, or Bluetooth headset/earbud output is connected. */
object AndroidHeadsetRouteDetector {
    fun isHeadsetOutputConnected(
        context: Context,
        voiceRoutingState: StateFlow<VoiceAudioRoutingState>? = null,
    ): Boolean {
        if (voiceRoutingState?.value?.isHeadsetActive == true) return true
        val am = context.getSystemService(AudioManager::class.java) ?: return false
        val outputs = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull() ?: return false
        return outputs.any { isHeadsetDeviceType(it.type) }
    }

    internal fun isHeadsetDeviceType(deviceType: Int): Boolean {
        if (
            deviceType == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
            deviceType == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            deviceType == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
            deviceType == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
            deviceType == AudioDeviceInfo.TYPE_USB_HEADSET ||
            deviceType == AudioDeviceInfo.TYPE_HEARING_AID
        ) {
            return true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && deviceType == AudioDeviceInfo.TYPE_BLE_HEADSET) {
            return true
        }
        return false
    }
}

/**
 * Priority-aware commute spoken readout coordinator owned by [app.linkpoint.viewer.ViewerHost].
 *
 * Coordinates incoming chat, instant messages, group/conference chat, radar alerts, and `llDialog`
 * / `llTextBox` prompts with:
 * - [AppAudioFocusCoordinator]'s spoken readout lane (`USAGE_ASSISTANCE_ACCESSIBILITY`,
 *   `CONTENT_TYPE_SPEECH`, `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`) for parcel/external media ducking.
 * - Immediate interruption & suppression while [app.linkpoint.viewer.voice.ChatVoiceDictationController]
 *   is listening, or when WebRTC/Telecom voice or an incoming ringtone is active.
 * - [PrivacyShieldPolicy] redaction/suppression, DND rules, muted sender lists, and headset-only gating.
 * - Bounded backlog depth, stale low-priority local chat dropping, rapid same-sender coalescing,
 *   and word-boundary utterance truncation.
 * - [ChatTranslationController] translated text & detected conversation locale routing.
 */
class SpokenReadoutCoordinator(
    private val engine: SpokenReadoutTtsEngine,
    private val audioFocusCoordinator: AppAudioFocusCoordinator,
    private val settingsProvider: () -> AudioSettings,
    private val isVoiceOrRingingActive: () -> Boolean = { false },
    private val isDoNotDisturb: () -> Boolean = { false },
    private val mutedIdsProvider: () -> Set<UUID> = { emptySet() },
    private val isPrivacyShieldActive: () -> Boolean = { false },
    private val isHeadsetConnected: () -> Boolean = { true },
    private val translationStatesProvider: () -> Map<Long, MessageTranslationState> = { emptyMap() },
    private val detectedLanguagesProvider: () -> Map<String, String> = { emptyMap() },
    private val radarStringsProvider: () -> RadarAlertStrings = { RadarAlertStrings() },
    private val redactedSpokenStringsProvider: () -> PrivacyShieldRedactedSpokenStrings =
        { PrivacyShieldRedactedSpokenStrings() },
    private val canShowRadarNames: () -> Boolean = { true },
    private val canShowRadarLocation: () -> Boolean = { true },
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val maxQueueDepth: Int = DEFAULT_MAX_QUEUE_DEPTH,
    private val coalesceWindowMs: Long = DEFAULT_COALESCE_WINDOW_MS,
    private val staleLowPriorityAgeMs: Long = DEFAULT_STALE_LOW_PRIORITY_AGE_MS,
    private val maxUtteranceChars: Int = SpokenReadoutFormatter.DEFAULT_MAX_UTTERANCE_CHARS,
) {
    private data class QueuedUtterance(
        val id: String,
        val channel: SpokenReadoutChannel,
        val priority: AlertPriority,
        val senderKey: String?,
        val senderName: String?,
        val bodyText: String,
        val spokenText: String,
        val localeTag: String?,
        val enqueuedAtMs: Long,
        val redacted: Boolean,
    )

    private val lock = Any()
    private val focusOwner = Any()
    private val utteranceSeq = AtomicLong(0L)
    private val released = AtomicBoolean(false)

    private val queue = ArrayList<QueuedUtterance>()
    private var activeUtterance: QueuedUtterance? = null
    private var engineStatus: SpokenReadoutEngineStatus = SpokenReadoutEngineStatus.UNINITIALIZED
    private var sessionMuted: Boolean = false
    private var dictationListening: Boolean = false
    private var focusHeld: Boolean = false
    private var lastMissingLocaleTag: String? = null

    private val _state = MutableStateFlow(SpokenReadoutState())
    val state: StateFlow<SpokenReadoutState> = _state.asStateFlow()

    /** Lazily warms up the TTS engine in the background when Commute Mode is enabled. */
    fun warmUpIfEnabled() {
        if (released.get()) return
        if (!settingsProvider().spokenReadoutEnabled) return
        ensureEngineInitialized()
    }

    /** Notifies the coordinator that [AudioSettings] changed (e.g. Commute Mode toggled off). */
    fun onSettingsChanged(settings: AudioSettings) {
        if (released.get()) return
        if (!settings.spokenReadoutEnabled) {
            stopAndClearInternal(abandonFocus = true)
        } else {
            ensureEngineInitialized()
        }
    }

    /** Converts a classified [SpokenAlertEvent] from `ForegroundAlertRouter` and enqueues it. */
    fun onAlertEvent(event: SpokenAlertEvent) {
        val now = clockMs()
        val item = when (event) {
            is SpokenAlertEvent.Chat -> {
                val channel = when (event.entry.kind) {
                    ChatKind.LOCAL -> SpokenReadoutChannel.LOCAL_CHAT
                    ChatKind.IM, ChatKind.OBJECT_IM -> SpokenReadoutChannel.PRIVATE_IM
                    ChatKind.SYSTEM -> return
                }
                val convId = when (event.entry.kind) {
                    ChatKind.LOCAL -> ChatTranslationController.LOCAL_CONVERSATION_ID

                    ChatKind.IM, ChatKind.OBJECT_IM -> {
                        val peerKey = (event.entry.sessionId ?: event.entry.fromId)?.toString()
                        peerKey?.let(ChatTranslationController::imConversationId)
                    }

                    ChatKind.SYSTEM -> null
                }
                SpokenReadoutItem(
                    channel = channel,
                    priority = event.classification.priority,
                    rawText = event.entry.text,
                    senderId = event.entry.fromId,
                    senderName = event.entry.fromName,
                    messageId = event.entry.id,
                    conversationId = convId,
                    soundEffect = event.classification.soundEffect,
                    respectDoNotDisturb = event.classification.respectDoNotDisturb,
                    enqueuedAtMs = now,
                )
            }

            is SpokenAlertEvent.GroupChat -> SpokenReadoutItem(
                channel = SpokenReadoutChannel.GROUP_CHAT,
                priority = event.classification.priority,
                rawText = event.entry.text,
                senderId = event.entry.fromId,
                senderName = event.entry.fromName,
                messageId = event.entry.id,
                conversationId = ChatTranslationController.groupConversationId(event.entry.groupId.toString()),
                soundEffect = event.classification.soundEffect,
                respectDoNotDisturb = event.classification.respectDoNotDisturb,
                enqueuedAtMs = now,
            )

            is SpokenAlertEvent.ConferenceChat -> SpokenReadoutItem(
                channel = SpokenReadoutChannel.PRIVATE_IM,
                priority = event.classification.priority,
                rawText = event.entry.text,
                senderId = event.entry.fromId,
                senderName = event.entry.fromName,
                messageId = event.entry.id,
                conversationId = ChatTranslationController.imConversationId(event.entry.sessionId.toString()),
                soundEffect = event.classification.soundEffect,
                respectDoNotDisturb = event.classification.respectDoNotDisturb,
                enqueuedAtMs = now,
            )

            is SpokenAlertEvent.RadarPresence -> {
                val formatted = RadarAlertFormatter.formatMessage(
                    event = event.event,
                    canShowNames = canShowRadarNames(),
                    canShowLocation = canShowRadarLocation(),
                    strings = radarStringsProvider(),
                )
                SpokenReadoutItem(
                    channel = SpokenReadoutChannel.RADAR_ALERTS,
                    priority = event.classification.priority,
                    rawText = formatted,
                    senderId = event.event.avatarId,
                    senderName = null,
                    soundEffect = event.classification.soundEffect,
                    respectDoNotDisturb = event.classification.respectDoNotDisturb,
                    enqueuedAtMs = now,
                )
            }

            is SpokenAlertEvent.ScriptDialogAlert -> SpokenReadoutItem(
                channel = SpokenReadoutChannel.SCRIPT_DIALOGS,
                priority = event.classification.priority,
                rawText = SpokenReadoutFormatter.formatScriptDialog(event.dialog, maxUtteranceChars),
                senderId = event.dialog.objectId,
                senderName = null,
                soundEffect = event.classification.soundEffect,
                respectDoNotDisturb = event.classification.respectDoNotDisturb,
                enqueuedAtMs = now,
            )
        }
        enqueue(item)
    }

    /** Convenience helper for enqueueing a [SystemDialogMoment.ScriptDialogPrompt] directly. */
    fun enqueueScriptDialogMoment(
        moment: SystemDialogMoment.ScriptDialogPrompt,
        priority: AlertPriority = AlertPriority.HIGH,
    ) {
        enqueue(
            SpokenReadoutItem(
                channel = SpokenReadoutChannel.SCRIPT_DIALOGS,
                priority = priority,
                rawText = SpokenReadoutFormatter.formatScriptDialogMoment(moment, maxUtteranceChars),
                senderId = moment.dialog.objectId,
                senderName = null,
                soundEffect = UiSoundEffect.ALERT,
                respectDoNotDisturb = true,
                enqueuedAtMs = clockMs(),
            ),
        )
    }

    /** Enqueues a single [SpokenReadoutItem] subject to policy, coalescing, and backlog bounds. */
    fun enqueue(item: SpokenReadoutItem) {
        if (released.get()) return
        val settings = settingsProvider()
        if (!settings.spokenReadoutEnabled) return
        if (!settings.isSpokenReadoutChannelEnabled(item.channel)) return
        if (isDoNotDisturb() && item.respectDoNotDisturb) return
        if (item.senderId != null && item.senderId in mutedIdsProvider()) return
        if (settings.spokenReadoutHeadsetOnly && !isHeadsetConnected()) return
        if (isVoiceOrRingingActive() || audioFocusCoordinator.isVoiceFocusActive || audioFocusCoordinator.isRingtoneFocusActive) {
            return
        }

        val privacyActive = isPrivacyShieldActive()
        val spokenText: String
        val bodyText: String
        val localeTag: String?
        val senderKey: String?
        val senderName: String?
        var missingLocale: String? = null

        if (privacyActive) {
            val redactedStrings = redactedSpokenStringsProvider()
            val redacted = PrivacyShieldPolicy.redactSpokenReadout(
                channel = item.channel,
                soundEffect = item.soundEffect,
                privacyShieldActive = true,
                redactedLocalMessage = redactedStrings.localMessage,
                redactedGroupMessage = redactedStrings.groupMessage,
                redactedRadarMessage = redactedStrings.radarMessage,
                redactedDialogMessage = redactedStrings.dialogMessage,
            ) ?: return
            spokenText = SpokenReadoutFormatter.truncate(redacted, maxUtteranceChars)
            bodyText = spokenText
            localeTag = null
            senderKey = null
            senderName = null
        } else {
            val resolved = SpokenReadoutLocaleResolver.resolve(
                rawText = item.rawText,
                messageId = item.messageId,
                conversationId = item.conversationId,
                explicitLocaleTag = item.explicitLocaleTag,
                translationStates = translationStatesProvider(),
                detectedLanguages = detectedLanguagesProvider(),
                isLanguageSupported = { tag -> engine.isLanguageAvailable(tag) },
            )
            missingLocale = resolved.missingRequestedLocaleTag
            bodyText = SpokenReadoutFormatter.normalize(resolved.text)
            if (bodyText.isEmpty()) return
            spokenText = SpokenReadoutFormatter.formatSenderBody(
                senderName = item.senderName,
                body = bodyText,
                maxChars = maxUtteranceChars,
            )
            if (spokenText.isEmpty()) return
            localeTag = resolved.localeTag
            senderName = item.senderName?.let(SpokenReadoutFormatter::normalize)?.takeIf { it.isNotEmpty() }
            senderKey = when {
                item.senderId != null -> "${item.channel.name}:${item.senderId}"
                senderName != null -> "${item.channel.name}:$senderName"
                else -> null
            }
        }

        val shouldInit: Boolean
        val shouldDrain: Boolean
        synchronized(lock) {
            if (sessionMuted || dictationListening) return
            if (missingLocale != null) {
                lastMissingLocaleTag = missingLocale
            }
            val now = item.enqueuedAtMs
            pruneStaleLowPriorityLocked(now)

            val coalesced = if (!privacyActive && senderKey != null) {
                tryCoalesceLocked(
                    senderKey = senderKey,
                    channel = item.channel,
                    incomingBody = bodyText,
                    incomingPriority = item.priority,
                    incomingLocaleTag = localeTag,
                    nowMs = now,
                )
            } else {
                false
            }

            if (!coalesced) {
                val candidate = QueuedUtterance(
                    id = "sr-${utteranceSeq.incrementAndGet()}",
                    channel = item.channel,
                    priority = item.priority,
                    senderKey = senderKey,
                    senderName = senderName,
                    bodyText = bodyText,
                    spokenText = spokenText,
                    localeTag = localeTag,
                    enqueuedAtMs = now,
                    redacted = privacyActive,
                )
                if (!makeRoomForLocked(candidate.priority)) {
                    publishStateLocked()
                    return
                }
                insertByPriorityLocked(candidate)
            }

            shouldInit = engineStatus == SpokenReadoutEngineStatus.UNINITIALIZED
            shouldDrain = engineStatus == SpokenReadoutEngineStatus.READY && activeUtterance == null
            publishStateLocked()
        }

        if (shouldInit) {
            ensureEngineInitialized()
        } else if (shouldDrain) {
            drainNext()
        }
    }

    /**
     * Immediately interrupts any active utterance when dictation starts (`listening = true`) and
     * suppresses new utterances until dictation returns to idle (`listening = false`).
     */
    fun onDictationStateChanged(listening: Boolean) {
        if (released.get()) return
        val shouldStop: Boolean
        val shouldAbandonFocus: Boolean
        synchronized(lock) {
            if (dictationListening == listening) return
            dictationListening = listening
            if (listening) {
                shouldStop = activeUtterance != null
                activeUtterance = null
                shouldAbandonFocus = focusHeld
                focusHeld = false
            } else {
                shouldStop = false
                shouldAbandonFocus = false
            }
            publishStateLocked()
        }
        if (shouldStop) {
            engine.stop()
        }
        if (shouldAbandonFocus) {
            audioFocusCoordinator.abandonSpokenReadoutFocus(focusOwner)
        }
    }

    /** Immediately stops active readout and releases focus when voice or an incoming ringtone starts. */
    fun onVoiceOrRingtoneBecameActive() {
        if (released.get()) return
        val shouldStop: Boolean
        val shouldAbandonFocus: Boolean
        synchronized(lock) {
            shouldStop = activeUtterance != null
            activeUtterance = null
            shouldAbandonFocus = focusHeld
            focusHeld = false
            publishStateLocked()
        }
        if (shouldStop) {
            engine.stop()
        }
        if (shouldAbandonFocus) {
            audioFocusCoordinator.abandonSpokenReadoutFocus(focusOwner)
        }
    }

    /** Skips the currently spoken utterance and advances to the next queued item, if any. */
    fun skipCurrent() {
        if (released.get()) return
        val hadActive: Boolean
        val hasMore: Boolean
        val shouldAbandonFocus: Boolean
        synchronized(lock) {
            hadActive = activeUtterance != null
            activeUtterance = null
            hasMore = queue.isNotEmpty() && !sessionMuted && !dictationListening
            shouldAbandonFocus = !hasMore && focusHeld
            if (shouldAbandonFocus) {
                focusHeld = false
            }
            publishStateLocked()
        }
        if (hadActive) {
            engine.stop()
        }
        if (hasMore) {
            drainNext()
        } else if (shouldAbandonFocus) {
            audioFocusCoordinator.abandonSpokenReadoutFocus(focusOwner)
        }
    }

    /** Toggles transient mute/pause for spoken readout (used by notification & quick controls). */
    fun toggleMuted(): Boolean {
        val next = synchronized(lock) { !sessionMuted }
        setMuted(next)
        return next
    }

    /** Sets transient mute/pause state, immediately silencing active playback when muted. */
    fun setMuted(muted: Boolean) {
        if (released.get()) return
        val shouldStop: Boolean
        val shouldAbandonFocus: Boolean
        synchronized(lock) {
            if (sessionMuted == muted) return
            sessionMuted = muted
            if (muted) {
                shouldStop = activeUtterance != null
                activeUtterance = null
                queue.clear()
                shouldAbandonFocus = focusHeld
                focusHeld = false
            } else {
                shouldStop = false
                shouldAbandonFocus = false
            }
            publishStateLocked()
        }
        if (shouldStop) {
            engine.stop()
        }
        if (shouldAbandonFocus) {
            audioFocusCoordinator.abandonSpokenReadoutFocus(focusOwner)
        }
    }

    /** Stops active playback and clears any pending utterances. */
    fun clearQueue() {
        stopAndClearInternal(abandonFocus = true)
    }

    /** Releases TTS resources and abandons audio focus cleanly. Idempotent. */
    fun release() {
        if (!released.compareAndSet(false, true)) return
        val shouldAbandonFocus: Boolean
        synchronized(lock) {
            activeUtterance = null
            queue.clear()
            shouldAbandonFocus = focusHeld
            focusHeld = false
            publishStateLocked()
        }
        engine.shutdown()
        if (shouldAbandonFocus) {
            audioFocusCoordinator.abandonSpokenReadoutFocus(focusOwner)
        }
    }

    private fun stopAndClearInternal(abandonFocus: Boolean) {
        val shouldStop: Boolean
        val shouldAbandon: Boolean
        synchronized(lock) {
            shouldStop = activeUtterance != null
            activeUtterance = null
            queue.clear()
            shouldAbandon = abandonFocus && focusHeld
            if (shouldAbandon) {
                focusHeld = false
            }
            publishStateLocked()
        }
        if (shouldStop) {
            engine.stop()
        }
        if (shouldAbandon) {
            audioFocusCoordinator.abandonSpokenReadoutFocus(focusOwner)
        }
    }

    private fun ensureEngineInitialized() {
        val shouldCallInit = synchronized(lock) {
            if (engineStatus != SpokenReadoutEngineStatus.UNINITIALIZED) {
                false
            } else {
                engineStatus = SpokenReadoutEngineStatus.INITIALIZING
                publishStateLocked()
                true
            }
        }
        if (!shouldCallInit) return

        engine.initialize { status ->
            if (released.get()) return@initialize
            val shouldDrain = synchronized(lock) {
                engineStatus = status
                publishStateLocked()
                status == SpokenReadoutEngineStatus.READY &&
                    activeUtterance == null &&
                    queue.isNotEmpty() &&
                    !sessionMuted &&
                    !dictationListening
            }
            if (shouldDrain) {
                drainNext()
            }
        }
    }

    private fun drainNext() {
        if (released.get()) return
        val settings = settingsProvider()
        val blocked = !settings.spokenReadoutEnabled ||
            (settings.spokenReadoutHeadsetOnly && !isHeadsetConnected()) ||
            isVoiceOrRingingActive() ||
            audioFocusCoordinator.isVoiceFocusActive ||
            audioFocusCoordinator.isRingtoneFocusActive

        if (blocked) {
            val shouldAbandon = synchronized(lock) {
                val had = focusHeld
                focusHeld = false
                activeUtterance = null
                publishStateLocked()
                had
            }
            if (shouldAbandon) {
                audioFocusCoordinator.abandonSpokenReadoutFocus(focusOwner)
            }
            return
        }

        val next: QueuedUtterance
        val needFocus: Boolean
        synchronized(lock) {
            if (
                engineStatus != SpokenReadoutEngineStatus.READY ||
                activeUtterance != null ||
                sessionMuted ||
                dictationListening
            ) {
                return
            }
            pruneStaleLowPriorityLocked(clockMs())
            if (queue.isEmpty()) {
                val shouldAbandon = focusHeld
                focusHeld = false
                publishStateLocked()
                if (shouldAbandon) {
                    // Abandon outside lock below
                } else {
                    return
                }
                next = QueuedUtterance(
                    id = "",
                    channel = SpokenReadoutChannel.LOCAL_CHAT,
                    priority = AlertPriority.LOW,
                    senderKey = null,
                    senderName = null,
                    bodyText = "",
                    spokenText = "",
                    localeTag = null,
                    enqueuedAtMs = 0L,
                    redacted = false,
                )
                needFocus = false
            } else {
                next = queue.removeAt(0)
                activeUtterance = next
                needFocus = !focusHeld
                publishStateLocked()
            }
        }

        if (next.id.isEmpty()) {
            audioFocusCoordinator.abandonSpokenReadoutFocus(focusOwner)
            return
        }

        if (needFocus) {
            val result = audioFocusCoordinator.requestSpokenReadoutFocus(focusOwner) { change ->
                onAudioFocusChange(change)
            }
            if (result != android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                synchronized(lock) {
                    if (activeUtterance?.id == next.id) {
                        activeUtterance = null
                    }
                    publishStateLocked()
                }
                return
            }
            var abandonSuperseded = false
            synchronized(lock) {
                if (activeUtterance?.id != next.id || sessionMuted || dictationListening) {
                    // Superseded while acquiring focus.
                    focusHeld = false
                    publishStateLocked()
                    abandonSuperseded = true
                } else {
                    focusHeld = true
                }
            }
            if (abandonSuperseded) {
                audioFocusCoordinator.abandonSpokenReadoutFocus(focusOwner)
                return
            }
        }

        val started = engine.speak(
            utteranceId = next.id,
            text = next.spokenText,
            localeTag = next.localeTag,
            volume = settings.effectiveSpokenReadoutVolume,
            speechRate = settings.effectiveSpokenReadoutRate,
            onDone = { completedId -> onUtteranceCompleted(completedId) },
            onError = { failedId, _ -> onUtteranceCompleted(failedId) },
        )
        if (!started) {
            onUtteranceCompleted(next.id)
        }
    }

    private fun onUtteranceCompleted(utteranceId: String) {
        val shouldDrainNext: Boolean
        val shouldAbandonFocus: Boolean
        synchronized(lock) {
            if (activeUtterance?.id != utteranceId) return
            activeUtterance = null
            val canContinue = !released.get() && !sessionMuted && !dictationListening && queue.isNotEmpty()
            shouldDrainNext = canContinue
            shouldAbandonFocus = !canContinue && focusHeld
            if (shouldAbandonFocus) {
                focusHeld = false
            }
            publishStateLocked()
        }
        if (shouldDrainNext) {
            drainNext()
        } else if (shouldAbandonFocus) {
            audioFocusCoordinator.abandonSpokenReadoutFocus(focusOwner)
        }
    }

    private fun onAudioFocusChange(focusChange: Int) {
        if (
            focusChange != android.media.AudioManager.AUDIOFOCUS_LOSS &&
            focusChange != android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
        ) {
            return
        }
        val shouldStop: Boolean
        val shouldAbandon: Boolean
        synchronized(lock) {
            shouldStop = activeUtterance != null
            activeUtterance = null
            shouldAbandon = focusHeld
            focusHeld = false
            publishStateLocked()
        }
        if (shouldStop) {
            engine.stop()
        }
        if (shouldAbandon) {
            audioFocusCoordinator.abandonSpokenReadoutFocus(
                owner = focusOwner,
                externalLoss = focusChange == android.media.AudioManager.AUDIOFOCUS_LOSS,
                transientExternalLoss = focusChange == android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            )
        }
    }

    private fun pruneStaleLowPriorityLocked(nowMs: Long) {
        if (staleLowPriorityAgeMs <= 0L) return
        val iterator = queue.iterator()
        while (iterator.hasNext()) {
            val item = iterator.next()
            if (item.priority == AlertPriority.LOW && nowMs - item.enqueuedAtMs > staleLowPriorityAgeMs) {
                iterator.remove()
            }
        }
    }

    private fun tryCoalesceLocked(
        senderKey: String,
        channel: SpokenReadoutChannel,
        incomingBody: String,
        incomingPriority: AlertPriority,
        incomingLocaleTag: String?,
        nowMs: Long,
    ): Boolean {
        if (coalesceWindowMs <= 0L) return false
        for (i in queue.indices.reversed()) {
            val existing = queue[i]
            if (existing.redacted) continue
            if (existing.senderKey == senderKey &&
                existing.channel == channel &&
                nowMs - existing.enqueuedAtMs <= coalesceWindowMs
            ) {
                val mergedBody = "${existing.bodyText}. $incomingBody"
                val mergedSpoken = SpokenReadoutFormatter.formatSenderBody(
                    senderName = existing.senderName,
                    body = mergedBody,
                    maxChars = maxUtteranceChars,
                )
                val mergedPriority = if (incomingPriority.ordinal > existing.priority.ordinal) {
                    incomingPriority
                } else {
                    existing.priority
                }
                val updated = existing.copy(
                    priority = mergedPriority,
                    bodyText = mergedBody,
                    spokenText = mergedSpoken,
                    localeTag = incomingLocaleTag ?: existing.localeTag,
                    enqueuedAtMs = nowMs,
                )
                val _ = queue.removeAt(i)
                insertByPriorityLocked(updated)
                return true
            }
        }
        return false
    }

    private fun makeRoomForLocked(incomingPriority: AlertPriority): Boolean {
        if (queue.size < maxQueueDepth) return true
        // Prefer dropping the oldest LOW priority item under burst load.
        val oldestLowIndex = queue.indexOfFirst { it.priority == AlertPriority.LOW }
        if (oldestLowIndex >= 0) {
            val _ = queue.removeAt(oldestLowIndex)
            return true
        }
        // Otherwise drop the oldest item with priority <= incomingPriority.
        val lowestPriority = queue.minByOrNull { it.priority.ordinal }?.priority ?: return false
        if (incomingPriority.ordinal < lowestPriority.ordinal) {
            return false
        }
        val dropIndex = queue.indexOfFirst { it.priority == lowestPriority }
        if (dropIndex >= 0) {
            val _ = queue.removeAt(dropIndex)
            return true
        }
        return false
    }

    private fun insertByPriorityLocked(item: QueuedUtterance) {
        val insertIndex = queue.indexOfFirst { it.priority.ordinal < item.priority.ordinal }
        if (insertIndex < 0) {
            val _ = queue.add(item)
        } else {
            queue.add(insertIndex, item)
        }
    }

    private fun publishStateLocked() {
        _state.value = SpokenReadoutState(
            engineStatus = engineStatus,
            isSpeaking = activeUtterance != null,
            isMuted = sessionMuted,
            isSuppressedByDictation = dictationListening,
            queueDepth = queue.size,
            activeLocaleTag = activeUtterance?.localeTag,
            lastMissingLocaleTag = lastMissingLocaleTag,
        )
    }

    companion object {
        const val DEFAULT_MAX_QUEUE_DEPTH: Int = 16
        const val DEFAULT_COALESCE_WINDOW_MS: Long = 4_000L
        const val DEFAULT_STALE_LOW_PRIORITY_AGE_MS: Long = 15_000L
    }
}
