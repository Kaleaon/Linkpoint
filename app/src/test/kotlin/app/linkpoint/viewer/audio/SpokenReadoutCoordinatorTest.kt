package app.linkpoint.viewer.audio

import android.media.AudioManager
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConferenceChatEntry
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.RadarPresenceEvent
import app.linkpoint.core.model.RadarPresenceTransition
import app.linkpoint.core.model.RadarPresenceZone
import app.linkpoint.core.model.ScriptDialog
import app.linkpoint.viewer.AlertBackgroundChannel
import app.linkpoint.viewer.AlertClassification
import app.linkpoint.viewer.AlertPriority
import app.linkpoint.viewer.PrivacyShieldRedactedSpokenStrings
import app.linkpoint.viewer.RadarAlertStrings
import app.linkpoint.viewer.chat.ChatTranslationController
import app.linkpoint.viewer.chat.MessageTranslationState
import app.linkpoint.viewer.ui.SystemDialogMoment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import java.util.UUID

class SpokenReadoutCoordinatorTest {

    private data class SpokenUtterance(
        val utteranceId: String,
        val text: String,
        val localeTag: String?,
        val volume: Float,
        val speechRate: Float,
        val onDone: (String) -> Unit,
        val onError: (String, Int) -> Unit,
    )

    private class FakeTtsEngine(
        var initStatus: SpokenReadoutEngineStatus = SpokenReadoutEngineStatus.READY,
        var supportedLanguageTags: Set<String> = setOf("en", "es", "fr", "ja"),
        var speakResult: Boolean = true,
    ) : SpokenReadoutTtsEngine {
        val spoken = mutableListOf<SpokenUtterance>()
        var initCalls = 0
        var stopCount = 0
        var shutdownCount = 0

        override fun initialize(onReady: (SpokenReadoutEngineStatus) -> Unit) {
            initCalls++
            onReady(initStatus)
        }

        override fun isLanguageAvailable(localeTag: String): Boolean {
            val normalized = localeTag.trim().lowercase(Locale.ROOT)
            val lang = Locale.forLanguageTag(localeTag).language.lowercase(Locale.ROOT)
            return normalized in supportedLanguageTags || lang in supportedLanguageTags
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
            if (initStatus != SpokenReadoutEngineStatus.READY || !speakResult) {
                return false
            }
            spoken += SpokenUtterance(
                utteranceId = utteranceId,
                text = text,
                localeTag = localeTag,
                volume = volume,
                speechRate = speechRate,
                onDone = onDone,
                onError = onError,
            )
            return true
        }

        fun completeLatest() {
            val latest = spoken.lastOrNull() ?: return
            latest.onDone(latest.utteranceId)
        }

        override fun stop() {
            stopCount++
        }

        override fun shutdown() {
            shutdownCount++
        }
    }

    private class FakeFocusBridge : AppAudioFocusCoordinator.FocusBridge {
        var spokenRequestCount = 0
        var spokenAbandonCount = 0
        var mediaRequestCount = 0
        var mediaAbandonCount = 0
        var nextSpokenResult: Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        private val activeSpokenCallbacks = LinkedHashMap<Long, (Int) -> Unit>()

        override fun requestVoiceFocus(token: Long, onFocusChange: (Int) -> Unit): Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED

        override fun abandonVoiceFocus(token: Long) = Unit

        override fun requestSpokenReadoutFocus(token: Long, onFocusChange: (Int) -> Unit): Int {
            spokenRequestCount++
            if (nextSpokenResult == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                val _ = activeSpokenCallbacks.put(token, onFocusChange)
            }
            return nextSpokenResult
        }

        override fun abandonSpokenReadoutFocus(token: Long) {
            if (activeSpokenCallbacks.remove(token) != null) {
                spokenAbandonCount++
            }
        }

        override fun requestMediaFocus(token: Long, onFocusChange: (Int) -> Unit): Int {
            mediaRequestCount++
            return AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }

        override fun abandonMediaFocus(token: Long) {
            mediaAbandonCount++
        }
    }

    private fun classification(
        priority: AlertPriority,
        effect: UiSoundEffect = UiSoundEffect.CHAT_MESSAGE,
        respectDoNotDisturb: Boolean = true,
    ): AlertClassification = AlertClassification(
        soundEffect = effect,
        priority = priority,
        backgroundChannel = AlertBackgroundChannel.LOCAL_CHAT,
        respectDoNotDisturb = respectDoNotDisturb,
    )

    private fun enabledSettings(
        headsetOnly: Boolean = false,
        localChat: Boolean = true,
        privateIm: Boolean = true,
        groupChat: Boolean = true,
        radarAlerts: Boolean = true,
        scriptDialogs: Boolean = true,
        masterMuted: Boolean = false,
    ): AudioSettings = AudioSettings(
        masterMuted = masterMuted,
        spokenReadoutEnabled = true,
        spokenReadoutVolume = 0.85f,
        spokenReadoutRate = 1.15f,
        spokenReadoutHeadsetOnly = headsetOnly,
        spokenReadoutLocalChat = localChat,
        spokenReadoutPrivateIm = privateIm,
        spokenReadoutGroupChat = groupChat,
        spokenReadoutRadarAlerts = radarAlerts,
        spokenReadoutScriptDialogs = scriptDialogs,
    )

    private fun createCoordinator(
        tts: FakeTtsEngine = FakeTtsEngine(),
        focusBridge: FakeFocusBridge = FakeFocusBridge(),
        settings: () -> AudioSettings = { enabledSettings() },
        voiceActive: () -> Boolean = { false },
        dnd: () -> Boolean = { false },
        mutedIds: () -> Set<UUID> = { emptySet() },
        privacyShield: () -> Boolean = { false },
        headsetConnected: () -> Boolean = { true },
        translations: () -> Map<Long, MessageTranslationState> = { emptyMap() },
        detectedLanguages: () -> Map<String, String> = { emptyMap() },
        redactedSpokenStrings: () -> PrivacyShieldRedactedSpokenStrings =
            { PrivacyShieldRedactedSpokenStrings() },
        clockMs: () -> Long = { 10_000L },
    ): Triple<SpokenReadoutCoordinator, FakeTtsEngine, AppAudioFocusCoordinator> {
        val focus = AppAudioFocusCoordinator(focusBridge)
        val coordinator = SpokenReadoutCoordinator(
            engine = tts,
            audioFocusCoordinator = focus,
            settingsProvider = settings,
            isVoiceOrRingingActive = voiceActive,
            isDoNotDisturb = dnd,
            mutedIdsProvider = mutedIds,
            isPrivacyShieldActive = privacyShield,
            isHeadsetConnected = headsetConnected,
            translationStatesProvider = translations,
            detectedLanguagesProvider = detectedLanguages,
            radarStringsProvider = { RadarAlertStrings() },
            redactedSpokenStringsProvider = redactedSpokenStrings,
            clockMs = clockMs,
        )
        return Triple(coordinator, tts, focus)
    }

    @Test
    fun priorityQueueOrdersCriticalAndHighBeforeNormalAndLow() {
        val tts = FakeTtsEngine()
        val (coordinator, _, _) = createCoordinator(tts = tts)

        // First item starts speaking immediately so subsequent items queue up.
        coordinator.onAlertEvent(
            SpokenAlertEvent.Chat(
                entry = ChatEntry(
                    id = 1L,
                    kind = ChatKind.LOCAL,
                    fromId = UUID.randomUUID(),
                    fromName = "Alice",
                    text = "First local",
                    timestampMs = 1_000L,
                ),
                classification = classification(AlertPriority.NORMAL),
            ),
        )
        assertEquals(1, tts.spoken.size)

        // Queue a LOW local chat, NORMAL group chat, HIGH private IM, and CRITICAL script dialog.
        coordinator.onAlertEvent(
            SpokenAlertEvent.Chat(
                entry = ChatEntry(
                    id = 2L,
                    kind = ChatKind.LOCAL,
                    fromId = UUID.randomUUID(),
                    fromName = "Bob",
                    text = "Low local",
                    timestampMs = 1_100L,
                ),
                classification = classification(AlertPriority.LOW),
            ),
        )
        coordinator.onAlertEvent(
            SpokenAlertEvent.GroupChat(
                entry = GroupChatEntry(
                    id = 3L,
                    groupId = UUID.randomUUID(),
                    fromId = UUID.randomUUID(),
                    fromName = "Cara",
                    text = "Group hello",
                    timestampMs = 1_200L,
                ),
                classification = classification(AlertPriority.NORMAL, UiSoundEffect.IM_RECEIVED),
            ),
        )
        coordinator.onAlertEvent(
            SpokenAlertEvent.Chat(
                entry = ChatEntry(
                    id = 4L,
                    kind = ChatKind.IM,
                    fromId = UUID.randomUUID(),
                    fromName = "Dana",
                    text = "Urgent IM",
                    timestampMs = 1_300L,
                ),
                classification = classification(AlertPriority.HIGH, UiSoundEffect.IM_RECEIVED),
            ),
        )
        coordinator.onAlertEvent(
            SpokenAlertEvent.ScriptDialogAlert(
                dialog = ScriptDialog(
                    objectId = UUID.randomUUID(),
                    objectName = "Teleporter",
                    ownerName = "Eve Resident",
                    message = "Choose destination",
                    channel = 42,
                    imageId = UUID.randomUUID(),
                    buttons = listOf("Lobby", "Roof"),
                ),
                classification = classification(AlertPriority.CRITICAL, UiSoundEffect.ALERT, respectDoNotDisturb = false),
            ),
        )

        tts.completeLatest()
        assertTrue(tts.spoken[1].text.contains("Teleporter"))
        tts.completeLatest()
        assertTrue(tts.spoken[2].text.contains("Dana"))
        tts.completeLatest()
        assertTrue(tts.spoken[3].text.contains("Cara"))
        tts.completeLatest()
        assertTrue(tts.spoken[4].text.contains("Bob"))
        tts.completeLatest()
        assertFalse(coordinator.state.value.isSpeaking)
    }

    @Test
    fun rapidConsecutiveMessagesFromSameSenderAreCoalesced() {
        val tts = FakeTtsEngine()
        var clock = 10_000L
        val (coordinator, _, _) = createCoordinator(tts = tts, clockMs = { clock })

        // Occupy the active utterance slot.
        coordinator.onAlertEvent(
            SpokenAlertEvent.Chat(
                entry = ChatEntry(id = 1L, kind = ChatKind.LOCAL, fromId = UUID.randomUUID(), fromName = "Host", text = "Intro", timestampMs = clock),
                classification = classification(AlertPriority.NORMAL),
            ),
        )

        val senderId = UUID.randomUUID()
        clock += 500L
        coordinator.onAlertEvent(
            SpokenAlertEvent.Chat(
                entry = ChatEntry(id = 2L, kind = ChatKind.LOCAL, fromId = senderId, fromName = "Alex", text = "Hey", timestampMs = clock),
                classification = classification(AlertPriority.NORMAL),
            ),
        )
        clock += 1_000L
        coordinator.onAlertEvent(
            SpokenAlertEvent.Chat(
                entry = ChatEntry(id = 3L, kind = ChatKind.LOCAL, fromId = senderId, fromName = "Alex", text = "Are you coming?", timestampMs = clock),
                classification = classification(AlertPriority.NORMAL),
            ),
        )

        assertEquals(1, coordinator.state.value.queueDepth)
        tts.completeLatest()
        assertTrue(tts.spoken[1].text.contains("Hey"))
        assertTrue(tts.spoken[1].text.contains("Are you coming?"))
    }

    @Test
    fun burstLoadCapsQueueDepthAndDropsStaleLowPriorityLocalChat() {
        val tts = FakeTtsEngine()
        var clock = 10_000L
        val (coordinator, _, _) = createCoordinator(tts = tts, clockMs = { clock })

        // Active utterance.
        coordinator.onAlertEvent(
            SpokenAlertEvent.Chat(
                entry = ChatEntry(id = 1L, kind = ChatKind.IM, fromId = UUID.randomUUID(), fromName = "Lead", text = "Active", timestampMs = clock),
                classification = classification(AlertPriority.HIGH, UiSoundEffect.IM_RECEIVED),
            ),
        )

        // Enqueue 12 distinct local chat messages -> bounded to DEFAULT_MAX_QUEUE_DEPTH.
        for (i in 1..12) {
            clock += 100L
            coordinator.onAlertEvent(
                SpokenAlertEvent.Chat(
                    entry = ChatEntry(
                        id = (100 + i).toLong(),
                        kind = ChatKind.LOCAL,
                        fromId = UUID.randomUUID(),
                        fromName = "User$i",
                        text = "Message $i",
                        timestampMs = clock,
                    ),
                    classification = classification(AlertPriority.LOW),
                ),
            )
        }
        assertTrue(coordinator.state.value.queueDepth <= SpokenReadoutCoordinator.DEFAULT_MAX_QUEUE_DEPTH)

        // Advance clock past stale TTL so low-priority local chat expires before playback.
        clock += SpokenReadoutCoordinator.DEFAULT_STALE_LOW_PRIORITY_AGE_MS + 1_000L
        tts.completeLatest()
        assertEquals(1, tts.spoken.size)
        assertFalse(coordinator.state.value.isSpeaking)
    }

    @Test
    fun longUtterancesAreTruncatedCleanly() {
        val longText = "word ".repeat(100)
        val truncated = SpokenReadoutFormatter.truncate(longText, maxChars = 80)
        assertTrue(truncated.length <= 80)
        assertTrue(truncated.endsWith("…"))
    }

    @Test
    fun privacyShieldRedactsSenderNamesAndMessageBodies() {
        val tts = FakeTtsEngine()
        val (coordinator, _, _) = createCoordinator(
            tts = tts,
            privacyShield = { true },
        )

        // Private IMs are suppressed completely under Privacy Shield.
        coordinator.onAlertEvent(
            SpokenAlertEvent.Chat(
                entry = ChatEntry(
                    id = 10L,
                    kind = ChatKind.IM,
                    fromId = UUID.randomUUID(),
                    fromName = "SecretSender",
                    text = "My secret password is 1234",
                    timestampMs = 5_000L,
                ),
                classification = classification(AlertPriority.HIGH, UiSoundEffect.IM_RECEIVED),
            ),
        )
        assertEquals(0, tts.spoken.size)

        // Local chat is redacted to a generic notice with no sender name or message body.
        coordinator.onAlertEvent(
            SpokenAlertEvent.Chat(
                entry = ChatEntry(
                    id = 11L,
                    kind = ChatKind.LOCAL,
                    fromId = UUID.randomUUID(),
                    fromName = "SecretSender",
                    text = "My secret password is 1234",
                    timestampMs = 5_500L,
                ),
                classification = classification(AlertPriority.NORMAL, UiSoundEffect.CHAT_MESSAGE),
            ),
        )
        assertEquals(1, tts.spoken.size)
        assertFalse(tts.spoken[0].text.contains("SecretSender"))
        assertFalse(tts.spoken[0].text.contains("password"))
        assertEquals("New local message", tts.spoken[0].text)
    }

    @Test
    fun privacyShieldSpokenRedactionUsesLocalizedStringsProvider() {
        val tts = FakeTtsEngine()
        val (coordinator, _, _) = createCoordinator(
            tts = tts,
            privacyShield = { true },
            redactedSpokenStrings = {
                PrivacyShieldRedactedSpokenStrings(localMessage = "Mensaje local nuevo")
            },
        )

        coordinator.onAlertEvent(
            SpokenAlertEvent.Chat(
                entry = ChatEntry(
                    id = 12L,
                    kind = ChatKind.LOCAL,
                    fromId = UUID.randomUUID(),
                    fromName = "SecretSender",
                    text = "My secret password is 1234",
                    timestampMs = 6_000L,
                ),
                classification = classification(AlertPriority.NORMAL, UiSoundEffect.CHAT_MESSAGE),
            ),
        )
        assertEquals(1, tts.spoken.size)
        assertEquals("Mensaje local nuevo", tts.spoken[0].text)
    }

    @Test
    fun headsetOnlyGateBlocksSpeakerOutputAndAllowsHeadsetOutput() {
        val tts = FakeTtsEngine()
        var headsetConnected = false
        val (coordinator, _, _) = createCoordinator(
            tts = tts,
            settings = { enabledSettings(headsetOnly = true) },
            headsetConnected = { headsetConnected },
        )

        coordinator.onAlertEvent(
            SpokenAlertEvent.Chat(
                entry = ChatEntry(id = 1L, kind = ChatKind.LOCAL, fromId = UUID.randomUUID(), fromName = "Sam", text = "Blocked", timestampMs = 1_000L),
                classification = classification(AlertPriority.NORMAL),
            ),
        )
        assertEquals(0, tts.spoken.size)

        headsetConnected = true
        coordinator.onAlertEvent(
            SpokenAlertEvent.Chat(
                entry = ChatEntry(id = 2L, kind = ChatKind.LOCAL, fromId = UUID.randomUUID(), fromName = "Sam", text = "Allowed", timestampMs = 2_000L),
                classification = classification(AlertPriority.NORMAL),
            ),
        )
        assertEquals(1, tts.spoken.size)
        assertTrue(tts.spoken[0].text.contains("Allowed"))
    }

    @Test
    fun dictationListeningStopsSpeechImmediatelyAndSuppressesUntilIdle() {
        val tts = FakeTtsEngine()
        val focusBridge = FakeFocusBridge()
        val (coordinator, _, focus) = createCoordinator(tts = tts, focusBridge = focusBridge)

        coordinator.onAlertEvent(
            SpokenAlertEvent.Chat(
                entry = ChatEntry(id = 1L, kind = ChatKind.LOCAL, fromId = UUID.randomUUID(), fromName = "Mia", text = "Speaking now", timestampMs = 1_000L),
                classification = classification(AlertPriority.NORMAL),
            ),
        )
        assertTrue(coordinator.state.value.isSpeaking)
        assertTrue(focus.isSpokenReadoutFocusActive)

        coordinator.onDictationStateChanged(listening = true)
        assertFalse(coordinator.state.value.isSpeaking)
        assertTrue(coordinator.state.value.isSuppressedByDictation)
        assertEquals(1, tts.stopCount)
        assertFalse(focus.isSpokenReadoutFocusActive)

        // Incoming alerts while dictating are suppressed.
        coordinator.onAlertEvent(
            SpokenAlertEvent.Chat(
                entry = ChatEntry(id = 2L, kind = ChatKind.IM, fromId = UUID.randomUUID(), fromName = "Mia", text = "During dictation", timestampMs = 2_000L),
                classification = classification(AlertPriority.HIGH, UiSoundEffect.IM_RECEIVED),
            ),
        )
        assertEquals(1, tts.spoken.size)

        // Once dictation returns to idle, new alerts speak again.
        coordinator.onDictationStateChanged(listening = false)
        assertFalse(coordinator.state.value.isSuppressedByDictation)
        coordinator.onAlertEvent(
            SpokenAlertEvent.Chat(
                entry = ChatEntry(id = 3L, kind = ChatKind.IM, fromId = UUID.randomUUID(), fromName = "Mia", text = "After dictation", timestampMs = 3_000L),
                classification = classification(AlertPriority.HIGH, UiSoundEffect.IM_RECEIVED),
            ),
        )
        assertEquals(2, tts.spoken.size)
    }

    @Test
    fun voiceOrRingtonePreemptsSpokenReadoutImmediatelyAndRestoresMediaAfterNormalFinish() {
        val tts = FakeTtsEngine()
        val focusBridge = FakeFocusBridge()
        var voiceActive = false
        val (coordinator, _, focus) = createCoordinator(
            tts = tts,
            focusBridge = focusBridge,
            voiceActive = { voiceActive },
        )

        // Parcel media is playing.
        assertEquals(MediaFocusState.GAINED, focus.setMediaPlaybackWanted(true))

        // Spoken readout starts -> parcel media ducks.
        coordinator.onAlertEvent(
            SpokenAlertEvent.Chat(
                entry = ChatEntry(id = 1L, kind = ChatKind.LOCAL, fromId = UUID.randomUUID(), fromName = "Kai", text = "Hello", timestampMs = 1_000L),
                classification = classification(AlertPriority.NORMAL),
            ),
        )
        assertEquals(MediaFocusState.DUCKED, focus.mediaFocusState.value)

        // Utterance finishes -> parcel media restores to GAINED.
        tts.completeLatest()
        assertEquals(MediaFocusState.GAINED, focus.mediaFocusState.value)

        // Start another utterance, then voice becomes active -> stops immediately.
        coordinator.onAlertEvent(
            SpokenAlertEvent.Chat(
                entry = ChatEntry(id = 2L, kind = ChatKind.LOCAL, fromId = UUID.randomUUID(), fromName = "Kai", text = "Second", timestampMs = 2_000L),
                classification = classification(AlertPriority.NORMAL),
            ),
        )
        assertTrue(coordinator.state.value.isSpeaking)
        voiceActive = true
        coordinator.onVoiceOrRingtoneBecameActive()
        assertFalse(coordinator.state.value.isSpeaking)
        assertTrue(tts.stopCount >= 1)
    }

    @Test
    fun scriptDialogAndTextBoxPromptsAreFormattedConciselyWithChoices() {
        val tts = FakeTtsEngine()
        val (coordinator, _, _) = createCoordinator(tts = tts)

        val dialogMoment = SystemDialogMoment.ScriptDialogPrompt(
            dialog = ScriptDialog(
                objectId = UUID.randomUUID(),
                objectName = "Security Terminal",
                ownerName = "Admin Bot",
                message = "Select access level",
                channel = 99,
                imageId = UUID.randomUUID(),
                buttons = listOf("Guest", "Member", "Admin"),
            ),
        )
        coordinator.enqueueScriptDialogMoment(dialogMoment)
        assertEquals(1, tts.spoken.size)
        assertTrue(tts.spoken[0].text.contains("Security Terminal"))
        assertTrue(tts.spoken[0].text.contains("Select access level"))
        assertTrue(tts.spoken[0].text.contains("Guest"))
        assertTrue(tts.spoken[0].text.contains("Member"))
        assertTrue(tts.spoken[0].text.contains("Admin"))
        tts.completeLatest()

        val textBoxDialog = ScriptDialog(
            objectId = UUID.randomUUID(),
            objectName = "Tip Jar",
            ownerName = "DJ Nova",
            message = "Enter your song request",
            channel = 100,
            imageId = UUID.randomUUID(),
            buttons = listOf("!!llTextBox!!"),
        )
        coordinator.onAlertEvent(
            SpokenAlertEvent.ScriptDialogAlert(
                dialog = textBoxDialog,
                classification = classification(AlertPriority.HIGH, UiSoundEffect.ALERT),
            ),
        )
        assertEquals(2, tts.spoken.size)
        assertTrue(tts.spoken[1].text.contains("Tip Jar"))
        assertTrue(tts.spoken[1].text.contains("Enter your song request"))
        assertFalse(tts.spoken[1].text.contains("!!llTextBox!!"))
    }

    @Test
    fun translationAndDetectedLanguageRouteTextAndLocaleToTts() {
        val tts = FakeTtsEngine(supportedLanguageTags = setOf("en", "es", "fr"))
        val peerId = UUID.randomUUID()
        val translations = mutableMapOf<Long, MessageTranslationState>(
            101L to MessageTranslationState.Translated(
                translatedText = "Hola desde el mundo",
                sourceLanguage = "en",
                targetLanguage = "es",
            ),
        )
        val detectedLanguages = mutableMapOf(
            ChatTranslationController.imConversationId(peerId.toString()) to "fr",
            ChatTranslationController.LOCAL_CONVERSATION_ID to "zh", // unsupported by fake TTS
        )
        val (coordinator, _, _) = createCoordinator(
            tts = tts,
            translations = { translations },
            detectedLanguages = { detectedLanguages },
        )

        // 1. Translated message speaks translatedText in targetLanguage ("es").
        coordinator.onAlertEvent(
            SpokenAlertEvent.Chat(
                entry = ChatEntry(
                    id = 101L,
                    kind = ChatKind.LOCAL,
                    fromId = UUID.randomUUID(),
                    fromName = "Liam",
                    text = "Hello from the world",
                    timestampMs = 1_000L,
                ),
                classification = classification(AlertPriority.NORMAL),
            ),
        )
        assertTrue(tts.spoken[0].text.contains("Hola desde el mundo"))
        assertEquals("es", tts.spoken[0].localeTag)
        tts.completeLatest()

        // 2. Untranslated IM uses conversationDetectedLanguages[imConversationId] ("fr").
        coordinator.onAlertEvent(
            SpokenAlertEvent.Chat(
                entry = ChatEntry(
                    id = 102L,
                    kind = ChatKind.IM,
                    fromId = peerId,
                    fromName = "Chloe",
                    text = "Bonjour tout le monde",
                    timestampMs = 2_000L,
                ),
                classification = classification(AlertPriority.HIGH, UiSoundEffect.IM_RECEIVED),
            ),
        )
        assertTrue(tts.spoken[1].text.contains("Bonjour tout le monde"))
        assertEquals("fr", tts.spoken[1].localeTag)
        tts.completeLatest()

        // 3. Unsupported detected language ("zh") falls back to default locale (null tag) and records missing tag.
        coordinator.onAlertEvent(
            SpokenAlertEvent.Chat(
                entry = ChatEntry(
                    id = 103L,
                    kind = ChatKind.LOCAL,
                    fromId = UUID.randomUUID(),
                    fromName = "Mei",
                    text = "Ni hao",
                    timestampMs = 3_000L,
                ),
                classification = classification(AlertPriority.NORMAL),
            ),
        )
        assertNull(tts.spoken[2].localeTag)
        assertNotNull(coordinator.state.value.lastMissingLocaleTag)
    }

    @Test
    fun skipAndMuteControlsAdvanceAndSuppressReadout() {
        val tts = FakeTtsEngine()
        val (coordinator, _, _) = createCoordinator(tts = tts)

        coordinator.onAlertEvent(
            SpokenAlertEvent.Chat(
                entry = ChatEntry(id = 1L, kind = ChatKind.LOCAL, fromId = UUID.randomUUID(), fromName = "A", text = "First", timestampMs = 1_000L),
                classification = classification(AlertPriority.NORMAL),
            ),
        )
        coordinator.onAlertEvent(
            SpokenAlertEvent.Chat(
                entry = ChatEntry(id = 2L, kind = ChatKind.LOCAL, fromId = UUID.randomUUID(), fromName = "B", text = "Second", timestampMs = 1_100L),
                classification = classification(AlertPriority.NORMAL),
            ),
        )

        // Skip advances immediately to "B: Second".
        coordinator.skipCurrent()
        assertEquals(2, tts.spoken.size)
        assertTrue(tts.spoken[1].text.contains("Second"))

        // Mute stops current speech and blocks new speech until unmuted.
        assertTrue(coordinator.toggleMuted())
        assertTrue(coordinator.state.value.isMuted)
        assertFalse(coordinator.state.value.isSpeaking)
        coordinator.onAlertEvent(
            SpokenAlertEvent.Chat(
                entry = ChatEntry(id = 3L, kind = ChatKind.IM, fromId = UUID.randomUUID(), fromName = "C", text = "Muted", timestampMs = 2_000L),
                classification = classification(AlertPriority.HIGH, UiSoundEffect.IM_RECEIVED),
            ),
        )
        assertEquals(2, tts.spoken.size)

        assertFalse(coordinator.toggleMuted())
        coordinator.onAlertEvent(
            SpokenAlertEvent.Chat(
                entry = ChatEntry(id = 4L, kind = ChatKind.IM, fromId = UUID.randomUUID(), fromName = "C", text = "Unmuted", timestampMs = 3_000L),
                classification = classification(AlertPriority.HIGH, UiSoundEffect.IM_RECEIVED),
            ),
        )
        assertEquals(3, tts.spoken.size)
    }

    @Test
    fun unavailableTtsDegradesGracefullyWithoutThrowing() {
        val tts = FakeTtsEngine(initStatus = SpokenReadoutEngineStatus.UNAVAILABLE)
        val (coordinator, _, _) = createCoordinator(tts = tts)

        coordinator.onAlertEvent(
            SpokenAlertEvent.Chat(
                entry = ChatEntry(id = 1L, kind = ChatKind.LOCAL, fromId = UUID.randomUUID(), fromName = "Zoe", text = "Hello", timestampMs = 1_000L),
                classification = classification(AlertPriority.NORMAL),
            ),
        )
        assertEquals(SpokenReadoutEngineStatus.UNAVAILABLE, coordinator.state.value.engineStatus)
        assertTrue(coordinator.state.value.isEngineDegraded)
        assertEquals(0, tts.spoken.size)
        assertFalse(coordinator.state.value.isSpeaking)
    }

    @Test
    fun conferenceChatAndRadarPresenceEventsAreSpokenWhenChannelsEnabled() {
        val tts = FakeTtsEngine()
        val (coordinator, _, _) = createCoordinator(tts = tts)

        coordinator.onAlertEvent(
            SpokenAlertEvent.ConferenceChat(
                entry = ConferenceChatEntry(
                    id = 10L,
                    sessionId = UUID.randomUUID(),
                    fromId = UUID.randomUUID(),
                    fromName = "Nora",
                    text = "Conference starting",
                    timestampMs = 1_000L,
                ),
                classification = classification(AlertPriority.NORMAL, UiSoundEffect.IM_RECEIVED),
            ),
        )
        assertTrue(tts.spoken[0].text.contains("Conference starting"))
        tts.completeLatest()

        coordinator.onAlertEvent(
            SpokenAlertEvent.RadarPresence(
                event = RadarPresenceEvent(
                    avatarId = UUID.randomUUID(),
                    displayName = "Orion",
                    zone = RadarPresenceZone.CHAT_RANGE,
                    transition = RadarPresenceTransition.ENTER,
                    distanceMeters = 12.0,
                    timestampMs = 2_000L,
                ),
                classification = classification(AlertPriority.LOW, UiSoundEffect.ALERT),
            ),
        )
        assertEquals(2, tts.spoken.size)
        assertTrue(tts.spoken[1].text.contains("Orion"))
    }
}
