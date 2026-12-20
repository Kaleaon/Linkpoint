package app.linkpoint.viewer.audio

import android.media.AudioManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AppAudioFocusCoordinatorTest {

    private class FakeFocusBridge : AppAudioFocusCoordinator.FocusBridge {
        var voiceRequestCount: Int = 0
        var voiceAbandonCount: Int = 0
        var ringtoneRequestCount: Int = 0
        var ringtoneAbandonCount: Int = 0
        var micCaptureRequestCount: Int = 0
        var micCaptureAbandonCount: Int = 0
        var dictationRequestCount: Int = 0
        var dictationAbandonCount: Int = 0
        var tonePreviewRequestCount: Int = 0
        var tonePreviewAbandonCount: Int = 0
        var spokenReadoutRequestCount: Int = 0
        var spokenReadoutAbandonCount: Int = 0
        var uiChimeRequestCount: Int = 0
        var uiChimeAbandonCount: Int = 0
        var mediaRequestCount: Int = 0
        var mediaAbandonCount: Int = 0
        var nextVoiceResult: Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        var nextRingtoneResult: Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        var nextMicCaptureResult: Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        var nextDictationResult: Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        var nextTonePreviewResult: Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        var nextSpokenReadoutResult: Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        var nextUiChimeResult: Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        var nextMediaResult: Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        val callLog: MutableList<String> = mutableListOf()
        val activeVoiceTokens = LinkedHashMap<Long, (Int) -> Unit>()
        val activeRingtoneTokens = LinkedHashMap<Long, (Int) -> Unit>()
        val activeMicCaptureTokens = LinkedHashMap<Long, (Int) -> Unit>()
        val activeDictationTokens = LinkedHashMap<Long, (Int) -> Unit>()
        val activeTonePreviewTokens = LinkedHashMap<Long, (Int) -> Unit>()
        val activeSpokenReadoutTokens = LinkedHashMap<Long, (Int) -> Unit>()
        val activeUiChimeTokens = LinkedHashSet<Long>()
        val activeMediaTokens = LinkedHashMap<Long, (Int) -> Unit>()
        val abandonedVoiceTokens = mutableListOf<Long>()
        val abandonedRingtoneTokens = mutableListOf<Long>()
        val abandonedMicCaptureTokens = mutableListOf<Long>()
        val abandonedDictationTokens = mutableListOf<Long>()
        val abandonedTonePreviewTokens = mutableListOf<Long>()
        val abandonedSpokenReadoutTokens = mutableListOf<Long>()
        val abandonedUiChimeTokens = mutableListOf<Long>()
        val abandonedMediaTokens = mutableListOf<Long>()

        var onVoiceRequest: ((Long) -> Unit)? = null
        var onRingtoneRequest: ((Long) -> Unit)? = null
        var onTonePreviewRequest: ((Long) -> Unit)? = null
        var onUiChimeRequest: ((Long) -> Unit)? = null
        var onMediaRequest: ((Long) -> Unit)? = null

        override fun requestVoiceFocus(
            token: Long,
            onFocusChange: (Int) -> Unit,
        ): Int {
            voiceRequestCount++
            callLog += "requestVoice"
            onVoiceRequest?.invoke(token)
            if (nextVoiceResult == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                val _ = activeVoiceTokens.put(token, onFocusChange)
            }
            return nextVoiceResult
        }

        override fun abandonVoiceFocus(token: Long) {
            abandonedVoiceTokens += token
            if (activeVoiceTokens.remove(token) != null) {
                voiceAbandonCount++
                callLog += "abandonVoice"
            }
        }

        override fun requestRingtoneFocus(
            token: Long,
            onFocusChange: (Int) -> Unit,
        ): Int {
            ringtoneRequestCount++
            callLog += "requestRingtone"
            onRingtoneRequest?.invoke(token)
            if (nextRingtoneResult == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                val _ = activeRingtoneTokens.put(token, onFocusChange)
            }
            return nextRingtoneResult
        }

        override fun abandonRingtoneFocus(token: Long) {
            abandonedRingtoneTokens += token
            if (activeRingtoneTokens.remove(token) != null) {
                ringtoneAbandonCount++
                callLog += "abandonRingtone"
            }
        }

        override fun requestMicCaptureFocus(
            token: Long,
            onFocusChange: (Int) -> Unit,
        ): Int {
            micCaptureRequestCount++
            callLog += "requestMicCapture"
            if (nextMicCaptureResult == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                val _ = activeMicCaptureTokens.put(token, onFocusChange)
            }
            return nextMicCaptureResult
        }

        override fun abandonMicCaptureFocus(token: Long) {
            abandonedMicCaptureTokens += token
            if (activeMicCaptureTokens.remove(token) != null) {
                micCaptureAbandonCount++
                callLog += "abandonMicCapture"
            }
        }

        override fun requestDictationFocus(
            token: Long,
            onFocusChange: (Int) -> Unit,
        ): Int {
            dictationRequestCount++
            callLog += "requestDictation"
            if (nextDictationResult == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                val _ = activeDictationTokens.put(token, onFocusChange)
            }
            return nextDictationResult
        }

        override fun abandonDictationFocus(token: Long) {
            abandonedDictationTokens += token
            if (activeDictationTokens.remove(token) != null) {
                dictationAbandonCount++
                callLog += "abandonDictation"
            }
        }

        override fun requestTonePreviewFocus(
            token: Long,
            onFocusChange: (Int) -> Unit,
        ): Int {
            tonePreviewRequestCount++
            callLog += "requestTonePreview"
            onTonePreviewRequest?.invoke(token)
            if (nextTonePreviewResult == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                val _ = activeTonePreviewTokens.put(token, onFocusChange)
            }
            return nextTonePreviewResult
        }

        override fun abandonTonePreviewFocus(token: Long) {
            abandonedTonePreviewTokens += token
            if (activeTonePreviewTokens.remove(token) != null) {
                tonePreviewAbandonCount++
                callLog += "abandonTonePreview"
            }
        }

        override fun requestSpokenReadoutFocus(
            token: Long,
            onFocusChange: (Int) -> Unit,
        ): Int {
            spokenReadoutRequestCount++
            callLog += "requestSpokenReadout"
            if (nextSpokenReadoutResult == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                val _ = activeSpokenReadoutTokens.put(token, onFocusChange)
            }
            return nextSpokenReadoutResult
        }

        override fun abandonSpokenReadoutFocus(token: Long) {
            abandonedSpokenReadoutTokens += token
            if (activeSpokenReadoutTokens.remove(token) != null) {
                spokenReadoutAbandonCount++
                callLog += "abandonSpokenReadout"
            }
        }

        override fun requestUiChimeFocus(token: Long): Int {
            uiChimeRequestCount++
            callLog += "requestUiChime"
            onUiChimeRequest?.invoke(token)
            if (nextUiChimeResult == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                val _ = activeUiChimeTokens.add(token)
            }
            return nextUiChimeResult
        }

        override fun abandonUiChimeFocus(token: Long) {
            abandonedUiChimeTokens += token
            if (activeUiChimeTokens.remove(token)) {
                uiChimeAbandonCount++
                callLog += "abandonUiChime"
            }
        }

        override fun requestMediaFocus(
            token: Long,
            onFocusChange: (Int) -> Unit,
        ): Int {
            mediaRequestCount++
            callLog += "requestMedia"
            onMediaRequest?.invoke(token)
            if (nextMediaResult == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                val _ = activeMediaTokens.put(token, onFocusChange)
            }
            return nextMediaResult
        }

        override fun abandonMediaFocus(token: Long) {
            abandonedMediaTokens += token
            if (activeMediaTokens.remove(token) != null) {
                mediaAbandonCount++
                callLog += "abandonMedia"
            }
        }

        fun dispatchVoiceFocusChange(change: Int) {
            activeVoiceTokens.values.lastOrNull()?.invoke(change)
        }

        fun dispatchRingtoneFocusChange(change: Int) {
            activeRingtoneTokens.values.lastOrNull()?.invoke(change)
        }

        fun dispatchMicCaptureFocusChange(change: Int) {
            activeMicCaptureTokens.values.lastOrNull()?.invoke(change)
        }

        fun dispatchDictationFocusChange(change: Int) {
            activeDictationTokens.values.lastOrNull()?.invoke(change)
        }

        fun dispatchTonePreviewFocusChange(change: Int) {
            activeTonePreviewTokens.values.lastOrNull()?.invoke(change)
        }

        fun dispatchMediaFocusChange(change: Int) {
            activeMediaTokens.values.lastOrNull()?.invoke(change)
        }
    }

    @Test
    fun voicePriorityBlocksMediaGainAndRestoresMediaOnNormalRelease() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)
        val voiceOwner = Any()
        val voiceChanges = mutableListOf<Int>()

        // Parcel music starts while voice is idle -> acquires shared media focus.
        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertTrue(coordinator.isMediaFocusHeld)
        assertEquals(1, bridge.mediaRequestCount)

        // Voice session acquires focus -> abandons media focus, ducks parcel audio, acquires voice.
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestVoiceFocus(voiceOwner) { voiceChanges += it },
        )
        assertTrue(coordinator.isVoiceFocusActive)
        assertFalse(coordinator.isMediaFocusHeld)
        assertEquals(1, bridge.mediaAbandonCount)
        assertEquals(1, bridge.voiceRequestCount)
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)

        // Starting/reconnecting parcel streams during voice never requests Android AUDIOFOCUS_GAIN.
        assertEquals(MediaFocusState.DUCKED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(MediaFocusState.DUCKED, coordinator.requestMediaFocusRecovery())
        assertEquals(1, bridge.mediaRequestCount)
        assertTrue(voiceChanges.isEmpty())

        // Normal voice release restores parcel media focus to GAINED.
        coordinator.abandonVoiceFocus(voiceOwner, externalLoss = false)
        assertFalse(coordinator.isVoiceFocusActive)
        assertTrue(coordinator.isMediaFocusHeld)
        assertEquals(2, bridge.mediaRequestCount)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
    }

    @Test
    fun parcelMusicAndMediaShareSingleMediaFocusGrantWhenVoiceIsIdle() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)

        // Music starts -> requests media focus once.
        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(1, bridge.mediaRequestCount)

        // Parcel audio media also starts -> reuses the same media focus grant without re-requesting.
        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(1, bridge.mediaRequestCount)
        assertEquals(0, bridge.mediaAbandonCount)
        assertTrue(coordinator.isMediaFocusHeld)

        // Both streams stop -> abandons media focus cleanly.
        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(false))
        assertEquals(1, bridge.mediaAbandonCount)
        assertFalse(coordinator.isMediaFocusHeld)
    }

    @Test
    fun externalFocusChangesWhenVoiceIdleDuckPauseResumeAndRespectPermanentLoss() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(1, bridge.mediaRequestCount)

        // Transient ducking -> DUCKED, then GAIN -> GAINED.
        bridge.dispatchMediaFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)
        bridge.dispatchMediaFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)

        // Transient loss -> PAUSED, then GAIN -> GAINED.
        bridge.dispatchMediaFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        bridge.dispatchMediaFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)

        // Permanent loss -> PAUSED and abandons media focus.
        bridge.dispatchMediaFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertFalse(coordinator.isMediaFocusHeld)
        assertEquals(1, bridge.mediaAbandonCount)

        // Subsequent passive re-applies with wanted=true do not steal focus back from external app.
        assertEquals(MediaFocusState.PAUSED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(1, bridge.mediaRequestCount)

        // Explicit user-initiated recovery re-acquires media focus when voice is idle.
        assertEquals(MediaFocusState.GAINED, coordinator.requestMediaFocusRecovery())
        assertEquals(2, bridge.mediaRequestCount)
        assertTrue(coordinator.isMediaFocusHeld)
    }

    @Test
    fun externalVoicePermanentLossPausesParcelMediaWithoutStealingFocusBack() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)
        val voiceOwner = Any()
        var lastVoiceChange: Int? = null

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestVoiceFocus(voiceOwner) { lastVoiceChange = it },
        )
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)

        // External app triggers AUDIOFOCUS_LOSS on voice.
        bridge.dispatchVoiceFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        coordinator.abandonVoiceFocus(voiceOwner, externalLoss = true)

        assertEquals(AudioManager.AUDIOFOCUS_LOSS, lastVoiceChange)
        assertFalse(coordinator.isVoiceFocusActive)
        assertFalse(coordinator.isMediaFocusHeld)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        // Media focus was NOT re-requested on external loss.
        assertEquals(1, bridge.mediaRequestCount)
    }

    @Test
    fun staleOwnerAbandonVoiceFocusDoesNotClearActiveVoiceOrRestoreMedia() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)
        val ownerA = Any()
        val ownerB = Any()

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(1, bridge.mediaRequestCount)

        // Owner A acquires voice focus, then Owner B takes over voice focus.
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestVoiceFocus(ownerA) {},
        )
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestVoiceFocus(ownerB) {},
        )
        val abandonCountBeforeStale = bridge.voiceAbandonCount
        assertTrue(coordinator.isVoiceFocusActive)
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)

        // Stale Owner A finishes closing and calls abandonVoiceFocus -> must be ignored.
        coordinator.abandonVoiceFocus(ownerA, externalLoss = false)
        assertTrue(coordinator.isVoiceFocusActive)
        assertFalse(coordinator.isMediaFocusHeld)
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)
        assertEquals(abandonCountBeforeStale, bridge.voiceAbandonCount)
        assertEquals(1, bridge.mediaRequestCount)

        // Active Owner B releases -> voice focus is abandoned and parcel media restores.
        coordinator.abandonVoiceFocus(ownerB, externalLoss = false)
        assertFalse(coordinator.isVoiceFocusActive)
        assertTrue(coordinator.isMediaFocusHeld)
        assertEquals(abandonCountBeforeStale + 1, bridge.voiceAbandonCount)
        assertEquals(2, bridge.mediaRequestCount)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
    }

    @Test
    fun failedVoiceFocusRequestPausesParcelMediaUntilExplicitRecovery() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)
        val voiceOwner = Any()

        // Parcel music is playing before voice join attempt.
        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(1, bridge.mediaRequestCount)
        assertTrue(coordinator.isMediaFocusHeld)

        // External phone call causes Android to deny voice focus.
        bridge.nextVoiceResult = AudioManager.AUDIOFOCUS_REQUEST_FAILED
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_FAILED,
            coordinator.requestVoiceFocus(voiceOwner) {},
        )
        assertFalse(coordinator.isVoiceFocusActive)
        assertFalse(coordinator.isMediaFocusHeld)
        assertEquals(1, bridge.mediaAbandonCount)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)

        // ParcelAudioPlayer re-observing mediaFocusState calls setMediaPlaybackWanted(true);
        // coordinator must keep parcel media PAUSED without re-requesting AUDIOFOCUS_GAIN.
        assertEquals(MediaFocusState.PAUSED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(1, bridge.mediaRequestCount)
        assertFalse(coordinator.isMediaFocusHeld)

        // Explicit user-initiated recovery restores parcel media focus once external call ends.
        assertEquals(MediaFocusState.GAINED, coordinator.requestMediaFocusRecovery())
        assertEquals(2, bridge.mediaRequestCount)
        assertTrue(coordinator.isMediaFocusHeld)
    }

    @Test
    fun repeatedRequestVoiceFocusAbandonsPriorRequestBeforeRequestingNewOne() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)
        val voiceOwner = Any()

        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestVoiceFocus(voiceOwner) {},
        )
        assertEquals(listOf("requestVoice"), bridge.callLog)

        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestVoiceFocus(voiceOwner) {},
        )
        assertEquals(listOf("requestVoice", "abandonVoice", "requestVoice"), bridge.callLog)
        assertEquals(1, bridge.voiceAbandonCount)
        assertEquals(2, bridge.voiceRequestCount)
    }

    @Test
    fun streamPlayerDisablesAutomaticExoFocusAndKeepsBecomingNoisyEnabled() {
        val rootDir = listOf(File("."), File("..")).first {
            File(it, "app/src/main/kotlin/app/linkpoint/viewer/audio/StreamPlayer.kt").exists()
        }
        val src = File(rootDir, "app/src/main/kotlin/app/linkpoint/viewer/audio/StreamPlayer.kt").readText()
        assertTrue(src.contains(".setAudioAttributes(audioAttrs, false)"))
        assertTrue(src.contains(".setHandleAudioBecomingNoisy(true)"))
        assertTrue(src.contains("PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY"))
        assertTrue(src.contains("onAudioBecomingNoisy()"))
    }

    @Test
    fun mediaAudioBecomingNoisyAbandonsFocusStaysPausedAcrossPassiveUpdatesAndVoiceReleaseUntilRecovery() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)
        val voiceOwner = Any()

        // Active parcel playback acquires shared AUDIOFOCUS_GAIN.
        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertTrue(coordinator.isMediaFocusHeld)
        assertEquals(1, bridge.mediaRequestCount)
        assertEquals(0, bridge.mediaAbandonCount)

        // Headphones disconnect -> abandons media focus and transitions to PAUSED.
        coordinator.onMediaAudioBecomingNoisy()
        assertFalse(coordinator.isMediaFocusHeld)
        assertEquals(1, bridge.mediaAbandonCount)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)

        // Second noisy callback (e.g. both music & media streams firing) is a no-op without double-abandoning.
        coordinator.onMediaAudioBecomingNoisy()
        assertFalse(coordinator.isMediaFocusHeld)
        assertEquals(1, bridge.mediaAbandonCount)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)

        // Passive setMediaPlaybackWanted(true) re-applies keep media PAUSED and do not re-request focus.
        assertEquals(MediaFocusState.PAUSED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(1, bridge.mediaRequestCount)
        assertFalse(coordinator.isMediaFocusHeld)

        // Starting and releasing a voice call does not un-pause or restart parcel audio aloud.
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestVoiceFocus(voiceOwner) {},
        )
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertEquals(MediaFocusState.PAUSED, coordinator.setMediaPlaybackWanted(true))
        coordinator.abandonVoiceFocus(voiceOwner, externalLoss = false)
        assertFalse(coordinator.isVoiceFocusActive)
        assertFalse(coordinator.isMediaFocusHeld)
        assertEquals(1, bridge.mediaRequestCount)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)

        // Explicit user recovery restores AUDIOFOCUS_GAIN and transitions to GAINED.
        assertEquals(MediaFocusState.GAINED, coordinator.requestMediaFocusRecovery())
        assertEquals(2, bridge.mediaRequestCount)
        assertTrue(coordinator.isMediaFocusHeld)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
    }

    @Test
    fun mediaAudioBecomingNoisyIsNoOpWhenMediaNotWanted() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)

        coordinator.onMediaAudioBecomingNoisy()

        assertFalse(coordinator.isMediaFocusHeld)
        assertEquals(0, bridge.mediaRequestCount)
        assertEquals(0, bridge.mediaAbandonCount)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
    }

    @Test
    fun mediaAudioBecomingNoisyDuringActiveVoiceStaysPausedAfterVoiceRelease() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)
        val voiceOwner = Any()

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestVoiceFocus(voiceOwner) {},
        )
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)
        assertEquals(1, bridge.mediaAbandonCount)

        // Noisy disconnect while ducked during voice call marks permanent pause without double-abandoning.
        coordinator.onMediaAudioBecomingNoisy()
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertEquals(1, bridge.mediaAbandonCount)
        assertEquals(MediaFocusState.PAUSED, coordinator.setMediaPlaybackWanted(true))

        // Voice release sees mediaLostPermanently == true and keeps media PAUSED.
        coordinator.abandonVoiceFocus(voiceOwner, externalLoss = false)
        assertFalse(coordinator.isMediaFocusHeld)
        assertEquals(1, bridge.mediaRequestCount)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)

        // Explicit recovery resumes parcel media once user taps play/reconnect.
        assertEquals(MediaFocusState.GAINED, coordinator.requestMediaFocusRecovery())
        assertTrue(coordinator.isMediaFocusHeld)
        assertEquals(2, bridge.mediaRequestCount)
    }

    @Test
    fun uiChimeGrantsInternalCoMixLeaseWhileParcelMediaHeldWithoutDucking() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertTrue(coordinator.isMediaFocusHeld)

        val lease1 = coordinator.acquireUiChimeLease()
        val lease2 = coordinator.acquireUiChimeLease()
        assertTrue(lease1 != null && !lease1.externalFocus)
        assertTrue(lease2 != null && !lease2.externalFocus)
        assertEquals(0, bridge.uiChimeRequestCount)
        assertEquals(0, bridge.uiChimeAbandonCount)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
        assertTrue(coordinator.isMediaFocusHeld)
        assertEquals(2, coordinator.activeUiChimeLeases)

        coordinator.releaseUiChimeLease(lease1!!)
        assertEquals(1, coordinator.activeUiChimeLeases)
        coordinator.releaseUiChimeLease(lease2!!)
        assertEquals(0, coordinator.activeUiChimeLeases)
        assertEquals(0, bridge.uiChimeRequestCount)
        assertEquals(0, bridge.uiChimeAbandonCount)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
    }

    @Test
    fun uiChimeAcquiresAndReleasesExternalTransientFocusWhenParcelMediaIdle() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)

        assertFalse(coordinator.isMediaFocusHeld)
        val lease1 = coordinator.acquireUiChimeLease()
        val lease2 = coordinator.acquireUiChimeLease()
        assertTrue(lease1 != null && lease1.externalFocus)
        assertTrue(lease2 != null && lease2.externalFocus)
        assertEquals(1, bridge.uiChimeRequestCount)
        assertEquals(0, bridge.uiChimeAbandonCount)
        assertTrue(coordinator.isUiChimeExternalFocusHeld)
        assertEquals(2, coordinator.activeUiChimeLeases)

        coordinator.releaseUiChimeLease(lease1!!)
        assertEquals(0, bridge.uiChimeAbandonCount)
        assertTrue(coordinator.isUiChimeExternalFocusHeld)

        coordinator.releaseUiChimeLease(lease2!!)
        assertEquals(1, bridge.uiChimeAbandonCount)
        assertFalse(coordinator.isUiChimeExternalFocusHeld)
        assertEquals(0, coordinator.activeUiChimeLeases)
    }

    @Test
    fun enforcesStrictPriorityVoiceOverRingtoneOverTonePreviewOverParcelMediaAndBlocksUiChimes() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)
        val voiceOwner = Any()
        val ringtoneOwner = Any()
        val previewOwner = Any()
        val ringtoneChanges = mutableListOf<Int>()
        val previewChanges = mutableListOf<Int>()

        // Parcel media starts first.
        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertTrue(coordinator.isMediaFocusHeld)

        // Tone preview overrides parcel media and blocks UI chimes.
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestTonePreviewFocus(previewOwner) { previewChanges += it },
        )
        assertTrue(coordinator.isTonePreviewFocusActive)
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)
        assertEquals(null, coordinator.acquireUiChimeLease())
        assertEquals(0, bridge.uiChimeRequestCount)

        // Ringtone preempts tone preview and notifies preview listener; UI chimes stay blocked.
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestRingtoneFocus(ringtoneOwner) { ringtoneChanges += it },
        )
        assertFalse(coordinator.isTonePreviewFocusActive)
        assertTrue(coordinator.isRingtoneFocusActive)
        assertEquals(listOf(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT), previewChanges)
        assertEquals(AudioManager.AUDIOFOCUS_REQUEST_FAILED, coordinator.requestTonePreviewFocus(previewOwner) {})
        assertEquals(null, coordinator.acquireUiChimeLease())

        // Voice preempts ringtone and notifies ringtone listener; ringtone & preview are denied while voice is active.
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestVoiceFocus(voiceOwner) {},
        )
        assertTrue(coordinator.isVoiceFocusActive)
        assertFalse(coordinator.isRingtoneFocusActive)
        assertEquals(listOf(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT), ringtoneChanges)
        assertEquals(AudioManager.AUDIOFOCUS_REQUEST_FAILED, coordinator.requestRingtoneFocus(ringtoneOwner) {})
        assertEquals(AudioManager.AUDIOFOCUS_REQUEST_FAILED, coordinator.requestTonePreviewFocus(previewOwner) {})
        assertEquals(null, coordinator.acquireUiChimeLease())
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)

        // Releasing voice restores parcel media to GAINED.
        coordinator.abandonVoiceFocus(voiceOwner, externalLoss = false)
        assertFalse(coordinator.isVoiceFocusActive)
        assertTrue(coordinator.isMediaFocusHeld)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
    }

    @Test
    fun externalRingtonePermanentLossPausesParcelMediaUntilExplicitRecovery() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)
        val ringtoneOwner = Any()
        var lastChange: Int? = null

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(1, bridge.mediaRequestCount)

        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestRingtoneFocus(ringtoneOwner) { lastChange = it },
        )
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)

        // External app triggers AUDIOFOCUS_LOSS during active ringtone.
        bridge.dispatchRingtoneFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        coordinator.abandonRingtoneFocus(ringtoneOwner, externalLoss = true)

        assertEquals(AudioManager.AUDIOFOCUS_LOSS, lastChange)
        assertFalse(coordinator.isRingtoneFocusActive)
        assertFalse(coordinator.isMediaFocusHeld)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertEquals(1, bridge.mediaRequestCount)

        // Passive re-applies keep parcel media PAUSED without stealing focus back.
        assertEquals(MediaFocusState.PAUSED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(1, bridge.mediaRequestCount)

        // Explicit recovery re-acquires media focus.
        assertEquals(MediaFocusState.GAINED, coordinator.requestMediaFocusRecovery())
        assertEquals(2, bridge.mediaRequestCount)
        assertTrue(coordinator.isMediaFocusHeld)
    }

    @Test
    fun externalTonePreviewPermanentLossPausesParcelMediaUntilExplicitRecovery() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)
        val previewOwner = Any()
        var lastChange: Int? = null

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(1, bridge.mediaRequestCount)

        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestTonePreviewFocus(previewOwner) { lastChange = it },
        )
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)

        // External app triggers AUDIOFOCUS_LOSS during active tone preview.
        bridge.dispatchTonePreviewFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        coordinator.abandonTonePreviewFocus(previewOwner, externalLoss = true)

        assertEquals(AudioManager.AUDIOFOCUS_LOSS, lastChange)
        assertFalse(coordinator.isTonePreviewFocusActive)
        assertFalse(coordinator.isMediaFocusHeld)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertEquals(1, bridge.mediaRequestCount)

        // Passive re-applies keep parcel media PAUSED without stealing focus back.
        assertEquals(MediaFocusState.PAUSED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(1, bridge.mediaRequestCount)

        // Explicit recovery re-acquires media focus.
        assertEquals(MediaFocusState.GAINED, coordinator.requestMediaFocusRecovery())
        assertEquals(2, bridge.mediaRequestCount)
        assertTrue(coordinator.isMediaFocusHeld)
    }

    @Test
    fun supersededConcurrentRequestsOnAllLanesAbandonOnlyOwnTokenAndPreserveNewerGrant() {
        // 1. Voice lane
        run {
            val bridge = FakeFocusBridge()
            val coordinator = AppAudioFocusCoordinator(bridge)
            val owner1 = Any()
            val owner2 = Any()
            var nestedResult = AudioManager.AUDIOFOCUS_REQUEST_FAILED
            var firstToken = -1L
            bridge.onVoiceRequest = { token ->
                if (firstToken == -1L) {
                    firstToken = token
                    nestedResult = coordinator.requestVoiceFocus(owner2) {}
                }
            }
            val outerResult = coordinator.requestVoiceFocus(owner1) {}
            assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, nestedResult)
            assertEquals(AudioManager.AUDIOFOCUS_REQUEST_FAILED, outerResult)
            assertTrue(coordinator.isVoiceFocusActive)
            assertEquals(1, bridge.activeVoiceTokens.size)
            assertFalse(firstToken in bridge.activeVoiceTokens)
            assertTrue(firstToken in bridge.abandonedVoiceTokens)
        }

        // 2. Ringtone lane
        run {
            val bridge = FakeFocusBridge()
            val coordinator = AppAudioFocusCoordinator(bridge)
            val owner1 = Any()
            val owner2 = Any()
            var nestedResult = AudioManager.AUDIOFOCUS_REQUEST_FAILED
            var firstToken = -1L
            bridge.onRingtoneRequest = { token ->
                if (firstToken == -1L) {
                    firstToken = token
                    nestedResult = coordinator.requestRingtoneFocus(owner2) {}
                }
            }
            val outerResult = coordinator.requestRingtoneFocus(owner1) {}
            assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, nestedResult)
            assertEquals(AudioManager.AUDIOFOCUS_REQUEST_FAILED, outerResult)
            assertTrue(coordinator.isRingtoneFocusActive)
            assertEquals(1, bridge.activeRingtoneTokens.size)
            assertFalse(firstToken in bridge.activeRingtoneTokens)
            assertTrue(firstToken in bridge.abandonedRingtoneTokens)
        }

        // 3. Tone preview lane
        run {
            val bridge = FakeFocusBridge()
            val coordinator = AppAudioFocusCoordinator(bridge)
            val owner1 = Any()
            val owner2 = Any()
            var nestedResult = AudioManager.AUDIOFOCUS_REQUEST_FAILED
            var firstToken = -1L
            bridge.onTonePreviewRequest = { token ->
                if (firstToken == -1L) {
                    firstToken = token
                    nestedResult = coordinator.requestTonePreviewFocus(owner2) {}
                }
            }
            val outerResult = coordinator.requestTonePreviewFocus(owner1) {}
            assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, nestedResult)
            assertEquals(AudioManager.AUDIOFOCUS_REQUEST_FAILED, outerResult)
            assertTrue(coordinator.isTonePreviewFocusActive)
            assertEquals(1, bridge.activeTonePreviewTokens.size)
            assertFalse(firstToken in bridge.activeTonePreviewTokens)
            assertTrue(firstToken in bridge.abandonedTonePreviewTokens)
        }

        // 4. UI chime lane: concurrent idle callers share one active OS token instead of dropping the earlier chime
        run {
            val bridge = FakeFocusBridge()
            val coordinator = AppAudioFocusCoordinator(bridge)
            var nestedLease: AppAudioFocusCoordinator.UiChimeFocusLease? = null
            var firstToken = -1L
            bridge.onUiChimeRequest = { token ->
                if (firstToken == -1L) {
                    firstToken = token
                    nestedLease = coordinator.acquireUiChimeLease()
                }
            }
            val outerLease = coordinator.acquireUiChimeLease()
            assertTrue(nestedLease != null && nestedLease!!.externalFocus)
            assertTrue(outerLease != null && outerLease.externalFocus)
            assertTrue(coordinator.isUiChimeExternalFocusHeld)
            assertEquals(2, coordinator.activeUiChimeLeases)
            assertEquals(1, bridge.activeUiChimeTokens.size)
            assertFalse(firstToken in bridge.activeUiChimeTokens)
            assertTrue(firstToken in bridge.abandonedUiChimeTokens)

            coordinator.releaseUiChimeLease(outerLease!!)
            assertTrue(coordinator.isUiChimeExternalFocusHeld)
            assertEquals(1, coordinator.activeUiChimeLeases)
            assertEquals(1, bridge.activeUiChimeTokens.size)

            coordinator.releaseUiChimeLease(nestedLease!!)
            assertFalse(coordinator.isUiChimeExternalFocusHeld)
            assertEquals(0, coordinator.activeUiChimeLeases)
            assertTrue(bridge.activeUiChimeTokens.isEmpty())
        }

        // 4b. UI chime lane preempted mid-request by abandonUiChimeFocus still rejects the late caller
        run {
            val bridge = FakeFocusBridge()
            val coordinator = AppAudioFocusCoordinator(bridge)
            var requestedToken = -1L
            bridge.onUiChimeRequest = { token ->
                requestedToken = token
                coordinator.abandonUiChimeFocus()
            }
            val lease = coordinator.acquireUiChimeLease()
            assertEquals(null, lease)
            assertFalse(coordinator.isUiChimeExternalFocusHeld)
            assertEquals(0, coordinator.activeUiChimeLeases)
            assertTrue(bridge.activeUiChimeTokens.isEmpty())
            assertTrue(requestedToken in bridge.abandonedUiChimeTokens)
        }

        // 5. Media lane
        run {
            val bridge = FakeFocusBridge()
            val coordinator = AppAudioFocusCoordinator(bridge)
            var nestedState: MediaFocusState? = null
            var firstToken = -1L
            bridge.onMediaRequest = { token ->
                if (firstToken == -1L) {
                    firstToken = token
                    nestedState = coordinator.requestMediaFocusRecovery()
                }
            }
            val outerState = coordinator.setMediaPlaybackWanted(true)
            assertEquals(MediaFocusState.GAINED, nestedState)
            assertEquals(MediaFocusState.GAINED, outerState)
            assertTrue(coordinator.isMediaFocusHeld)
            assertEquals(1, bridge.activeMediaTokens.size)
            assertFalse(firstToken in bridge.activeMediaTokens)
            assertTrue(firstToken in bridge.abandonedMediaTokens)
        }
    }

    @Test
    fun transientVoiceFocusLossKeepsParcelMediaPausedAcrossReassertionsUntilVoiceGain() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)
        val voiceOwner = Any()
        val voiceChanges = mutableListOf<Int>()

        // Parcel media starts, then voice acquires focus and ducks parcel media.
        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(1, bridge.mediaRequestCount)
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestVoiceFocus(voiceOwner) { voiceChanges += it },
        )
        assertTrue(coordinator.isVoiceFocusActive)
        assertFalse(coordinator.isMediaFocusHeld)
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)

        // External phone call or navigation prompt triggers AUDIOFOCUS_LOSS_TRANSIENT on voice.
        bridge.dispatchVoiceFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(listOf(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT), voiceChanges)
        assertTrue(coordinator.isVoiceFocusActive)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)

        // Ringtones, tone previews, and UI chimes remain blocked during transient voice suspension.
        assertEquals(AudioManager.AUDIOFOCUS_REQUEST_FAILED, coordinator.requestRingtoneFocus(Any()) {})
        assertEquals(AudioManager.AUDIOFOCUS_REQUEST_FAILED, coordinator.requestTonePreviewFocus(Any()) {})
        assertEquals(null, coordinator.acquireUiChimeLease())
        assertEquals(0, bridge.ringtoneRequestCount)
        assertEquals(0, bridge.tonePreviewRequestCount)
        assertEquals(0, bridge.uiChimeRequestCount)

        // Passive setMediaPlaybackWanted(true), explicit recovery, and false->true toggle all stay PAUSED
        // and never request Android AUDIOFOCUS_GAIN for media.
        assertEquals(MediaFocusState.PAUSED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertEquals(MediaFocusState.PAUSED, coordinator.requestMediaFocusRecovery())
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(false))
        assertEquals(MediaFocusState.PAUSED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertEquals(1, bridge.mediaRequestCount)
        assertFalse(coordinator.isMediaFocusHeld)

        // Android returns voice focus -> clears transient suspension and restores DUCKED state.
        bridge.dispatchVoiceFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(
            listOf(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_GAIN),
            voiceChanges,
        )
        assertTrue(coordinator.isVoiceFocusActive)
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)
        assertEquals(MediaFocusState.DUCKED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(1, bridge.mediaRequestCount)

        // Normal voice release restores parcel media to GAINED.
        coordinator.abandonVoiceFocus(voiceOwner, externalLoss = false)
        assertFalse(coordinator.isVoiceFocusActive)
        assertTrue(coordinator.isMediaFocusHeld)
        assertEquals(2, bridge.mediaRequestCount)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
    }

    @Test
    fun transientVoiceFocusLossClearedByAbandonVoiceFocusRestoresParcelMediaToGained() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)
        val voiceOwner = Any()

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestVoiceFocus(voiceOwner) {},
        )
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)

        // Voice is transiently suspended -> parcel media pauses.
        bridge.dispatchVoiceFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertTrue(coordinator.isVoiceFocusActive)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertEquals(MediaFocusState.PAUSED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(1, bridge.mediaRequestCount)

        // Normal voice abandonment clears transient suspension and restores parcel media to GAINED.
        coordinator.abandonVoiceFocus(voiceOwner, externalLoss = false)
        assertFalse(coordinator.isVoiceFocusActive)
        assertTrue(coordinator.isMediaFocusHeld)
        assertEquals(2, bridge.mediaRequestCount)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
    }

    @Test
    fun transientVoiceSuspensionClearedByCanDuckAndPreservesPermanentMediaLossOnVoiceGain() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)
        val voiceOwner = Any()

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestVoiceFocus(voiceOwner) {},
        )

        // AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK clears transient suspension and returns to DUCKED.
        bridge.dispatchVoiceFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        bridge.dispatchVoiceFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)
        assertEquals(MediaFocusState.DUCKED, coordinator.setMediaPlaybackWanted(true))

        // Noisy disconnect during transient suspension sets mediaLostPermanently; subsequent
        // AUDIOFOCUS_GAIN on voice must not un-pause parcel media.
        bridge.dispatchVoiceFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        coordinator.onMediaAudioBecomingNoisy()
        bridge.dispatchVoiceFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertEquals(MediaFocusState.PAUSED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(1, bridge.mediaRequestCount)

        // Releasing voice also keeps parcel media PAUSED until explicit user recovery.
        coordinator.abandonVoiceFocus(voiceOwner, externalLoss = false)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertEquals(1, bridge.mediaRequestCount)
        assertEquals(MediaFocusState.GAINED, coordinator.requestMediaFocusRecovery())
        assertEquals(2, bridge.mediaRequestCount)
    }

    @Test
    fun requestVoiceFocusAndReleaseClearTransientVoiceSuspension() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)
        val owner1 = Any()
        val owner2 = Any()

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestVoiceFocus(owner1) {},
        )
        bridge.dispatchVoiceFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)

        // Fresh requestVoiceFocus clears transient suspension and returns parcel media to DUCKED.
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestVoiceFocus(owner2) {},
        )
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)
        assertEquals(MediaFocusState.DUCKED, coordinator.setMediaPlaybackWanted(true))

        // release() during transient suspension clears all state cleanly.
        bridge.dispatchVoiceFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        coordinator.release()
        assertFalse(coordinator.isVoiceFocusActive)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertTrue(coordinator.isMediaFocusHeld)
    }

    @Test
    fun transientRingtoneLossParksTokenKeepsParcelMediaPausedAndResumesOnGain() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)
        val ringtoneOwner = Any()
        val ringtoneChanges = mutableListOf<Int>()

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(1, bridge.mediaRequestCount)
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestRingtoneFocus(ringtoneOwner) { change ->
                ringtoneChanges += change
                if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                    coordinator.abandonRingtoneFocus(
                        owner = ringtoneOwner,
                        externalLoss = false,
                        transientExternalLoss = true,
                    )
                }
            },
        )
        assertTrue(coordinator.isRingtoneFocusActive)
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)

        // External AUDIOFOCUS_LOSS_TRANSIENT stops ringtone, parks token, and keeps parcel media PAUSED.
        bridge.dispatchRingtoneFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(listOf(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT), ringtoneChanges)
        assertFalse(coordinator.isRingtoneFocusActive)
        assertFalse(coordinator.isMediaFocusHeld)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertEquals(1, bridge.mediaRequestCount)
        assertEquals(0, bridge.ringtoneAbandonCount)
        assertEquals(1, bridge.activeRingtoneTokens.size)

        // Passive setMediaPlaybackWanted(true) keeps media PAUSED without stealing focus back.
        assertEquals(MediaFocusState.PAUSED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(1, bridge.mediaRequestCount)
        assertEquals(null, coordinator.acquireUiChimeLease())

        // Android returns focus -> abandons parked ringtone token and restores parcel media to GAINED.
        bridge.dispatchRingtoneFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(listOf(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT), ringtoneChanges)
        assertEquals(1, bridge.ringtoneAbandonCount)
        assertTrue(bridge.activeRingtoneTokens.isEmpty())
        assertTrue(coordinator.isMediaFocusHeld)
        assertEquals(2, bridge.mediaRequestCount)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
    }

    @Test
    fun transientTonePreviewLossParksTokenKeepsParcelMediaPausedAndResumesOnGain() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)
        val previewOwner = Any()
        val previewChanges = mutableListOf<Int>()

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(1, bridge.mediaRequestCount)
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestTonePreviewFocus(previewOwner) { change ->
                previewChanges += change
                if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                    coordinator.abandonTonePreviewFocus(
                        owner = previewOwner,
                        externalLoss = false,
                        transientExternalLoss = true,
                    )
                }
            },
        )
        assertTrue(coordinator.isTonePreviewFocusActive)
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)

        // External AUDIOFOCUS_LOSS_TRANSIENT stops preview, parks token, and keeps parcel media PAUSED.
        bridge.dispatchTonePreviewFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(listOf(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT), previewChanges)
        assertFalse(coordinator.isTonePreviewFocusActive)
        assertFalse(coordinator.isMediaFocusHeld)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertEquals(1, bridge.mediaRequestCount)
        assertEquals(0, bridge.tonePreviewAbandonCount)
        assertEquals(1, bridge.activeTonePreviewTokens.size)

        // Passive re-apply stays PAUSED without requesting media focus.
        assertEquals(MediaFocusState.PAUSED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(1, bridge.mediaRequestCount)

        // Android returns focus -> abandons parked preview token and restores parcel media to GAINED.
        bridge.dispatchTonePreviewFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(listOf(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT), previewChanges)
        assertEquals(1, bridge.tonePreviewAbandonCount)
        assertTrue(bridge.activeTonePreviewTokens.isEmpty())
        assertTrue(coordinator.isMediaFocusHeld)
        assertEquals(2, bridge.mediaRequestCount)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
    }

    @Test
    fun parkedToneTokensEscalatedToPermanentLossAbandonAndRequireExplicitMediaRecovery() {
        // Ringtone parked token escalates to AUDIOFOCUS_LOSS.
        run {
            val bridge = FakeFocusBridge()
            val coordinator = AppAudioFocusCoordinator(bridge)
            val ringtoneOwner = Any()

            assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
            assertEquals(
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
                coordinator.requestRingtoneFocus(ringtoneOwner) { change ->
                    if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        coordinator.abandonRingtoneFocus(ringtoneOwner, transientExternalLoss = true)
                    }
                },
            )
            bridge.dispatchRingtoneFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            assertEquals(1, bridge.activeRingtoneTokens.size)
            assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)

            bridge.dispatchRingtoneFocusChange(AudioManager.AUDIOFOCUS_LOSS)
            assertEquals(1, bridge.ringtoneAbandonCount)
            assertTrue(bridge.activeRingtoneTokens.isEmpty())
            assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
            assertEquals(MediaFocusState.PAUSED, coordinator.setMediaPlaybackWanted(true))
            assertEquals(1, bridge.mediaRequestCount)

            assertEquals(MediaFocusState.GAINED, coordinator.requestMediaFocusRecovery())
            assertEquals(2, bridge.mediaRequestCount)
            assertTrue(coordinator.isMediaFocusHeld)
        }

        // Tone preview parked token escalates to AUDIOFOCUS_LOSS.
        run {
            val bridge = FakeFocusBridge()
            val coordinator = AppAudioFocusCoordinator(bridge)
            val previewOwner = Any()

            assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
            assertEquals(
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
                coordinator.requestTonePreviewFocus(previewOwner) { change ->
                    if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        coordinator.abandonTonePreviewFocus(previewOwner, transientExternalLoss = true)
                    }
                },
            )
            bridge.dispatchTonePreviewFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            assertEquals(1, bridge.activeTonePreviewTokens.size)
            assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)

            bridge.dispatchTonePreviewFocusChange(AudioManager.AUDIOFOCUS_LOSS)
            assertEquals(1, bridge.tonePreviewAbandonCount)
            assertTrue(bridge.activeTonePreviewTokens.isEmpty())
            assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
            assertEquals(MediaFocusState.PAUSED, coordinator.setMediaPlaybackWanted(true))
            assertEquals(1, bridge.mediaRequestCount)

            assertEquals(MediaFocusState.GAINED, coordinator.requestMediaFocusRecovery())
            assertEquals(2, bridge.mediaRequestCount)
            assertTrue(coordinator.isMediaFocusHeld)
        }
    }

    @Test
    fun parkedToneTokensAreAbandonedWhenMediaStopsNoisyOrNewLaneRequestStarts() {
        // Stopping parcel media abandons parked ringtone token immediately.
        run {
            val bridge = FakeFocusBridge()
            val coordinator = AppAudioFocusCoordinator(bridge)
            val owner = Any()
            assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
            assertEquals(
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
                coordinator.requestRingtoneFocus(owner) { change ->
                    if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        coordinator.abandonRingtoneFocus(owner, transientExternalLoss = true)
                    }
                },
            )
            bridge.dispatchRingtoneFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            assertEquals(1, bridge.activeRingtoneTokens.size)

            assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(false))
            assertEquals(1, bridge.ringtoneAbandonCount)
            assertTrue(bridge.activeRingtoneTokens.isEmpty())
        }

        // Noisy disconnect abandons parked tone preview token immediately.
        run {
            val bridge = FakeFocusBridge()
            val coordinator = AppAudioFocusCoordinator(bridge)
            val owner = Any()
            assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
            assertEquals(
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
                coordinator.requestTonePreviewFocus(owner) { change ->
                    if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        coordinator.abandonTonePreviewFocus(owner, transientExternalLoss = true)
                    }
                },
            )
            bridge.dispatchTonePreviewFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            assertEquals(1, bridge.activeTonePreviewTokens.size)

            coordinator.onMediaAudioBecomingNoisy()
            assertEquals(1, bridge.tonePreviewAbandonCount)
            assertTrue(bridge.activeTonePreviewTokens.isEmpty())
            assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        }

        // New voice, ringtone, or tone preview request abandons parked ringtone token immediately.
        run {
            val bridge = FakeFocusBridge()
            val coordinator = AppAudioFocusCoordinator(bridge)
            val ringtoneOwner = Any()
            val previewOwner = Any()
            assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
            assertEquals(
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
                coordinator.requestRingtoneFocus(ringtoneOwner) { change ->
                    if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        coordinator.abandonRingtoneFocus(ringtoneOwner, transientExternalLoss = true)
                    }
                },
            )
            bridge.dispatchRingtoneFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            assertEquals(1, bridge.activeRingtoneTokens.size)

            // Starting a tone preview abandons the parked ringtone token.
            assertEquals(
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
                coordinator.requestTonePreviewFocus(previewOwner) { change ->
                    if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        coordinator.abandonTonePreviewFocus(previewOwner, transientExternalLoss = true)
                    }
                },
            )
            assertEquals(1, bridge.ringtoneAbandonCount)
            assertTrue(bridge.activeRingtoneTokens.isEmpty())

            // Transient loss on preview parks preview token; starting voice abandons it.
            bridge.dispatchTonePreviewFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            assertEquals(1, bridge.activeTonePreviewTokens.size)
            val voiceOwner = Any()
            assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, coordinator.requestVoiceFocus(voiceOwner) {})
            assertEquals(1, bridge.tonePreviewAbandonCount)
            assertTrue(bridge.activeTonePreviewTokens.isEmpty())
            coordinator.abandonVoiceFocus(voiceOwner)
            assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
        }

        // Transient loss without mediaWanted abandons immediately without parking.
        run {
            val bridge = FakeFocusBridge()
            val coordinator = AppAudioFocusCoordinator(bridge)
            val owner = Any()
            assertEquals(
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
                coordinator.requestRingtoneFocus(owner) { change ->
                    if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        coordinator.abandonRingtoneFocus(owner, transientExternalLoss = true)
                    }
                },
            )
            bridge.dispatchRingtoneFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            assertEquals(1, bridge.ringtoneAbandonCount)
            assertTrue(bridge.activeRingtoneTokens.isEmpty())
        }
    }

    @Test
    fun internalLanePreemptionDoesNotParkPreemptedToneOrBlockMediaRestore() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)
        val voiceOwner = Any()
        val ringtoneOwner = Any()
        val previewOwner = Any()

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestTonePreviewFocus(previewOwner) { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                    coordinator.abandonTonePreviewFocus(previewOwner, transientExternalLoss = true)
                }
            },
        )
        // Ringtone preempts preview -> preview listener calls abandon with transientExternalLoss=true,
        // which must be a no-op because owner was already cleared.
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestRingtoneFocus(ringtoneOwner) { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                    coordinator.abandonRingtoneFocus(ringtoneOwner, transientExternalLoss = true)
                }
            },
        )
        assertEquals(1, bridge.tonePreviewAbandonCount)
        assertTrue(bridge.activeTonePreviewTokens.isEmpty())
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)

        // Voice preempts ringtone -> ringtone listener's abandon is also a no-op.
        assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, coordinator.requestVoiceFocus(voiceOwner) {})
        assertEquals(1, bridge.ringtoneAbandonCount)
        assertTrue(bridge.activeRingtoneTokens.isEmpty())
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)

        // Releasing voice restores parcel media to GAINED immediately.
        coordinator.abandonVoiceFocus(voiceOwner)
        assertTrue(coordinator.isMediaFocusHeld)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
    }

    @Test
    fun telecomVoiceHoldPausesParcelMediaAndResumesToDuckedAndGained() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)

        // Start parcel media -> GAINED.
        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
        assertEquals(1, bridge.mediaRequestCount)

        // Telecom voice activates -> parcel media ducks without raw voice focus request.
        coordinator.setTelecomVoiceActive(true)
        assertTrue(coordinator.isTelecomVoiceActive)
        assertFalse(coordinator.isTelecomVoiceHeld)
        assertEquals(0, bridge.voiceRequestCount)
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)

        // Telecom call placed on hold (e.g., interrupting cellular call) -> parcel media pauses.
        coordinator.setTelecomVoiceHeld(true)
        assertTrue(coordinator.isTelecomVoiceHeld)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)

        // Re-applying media wanted or recovery while held stays PAUSED and never requests raw media focus.
        assertEquals(MediaFocusState.PAUSED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(MediaFocusState.PAUSED, coordinator.requestMediaFocusRecovery())
        assertEquals(1, bridge.mediaRequestCount)

        // Telecom call resumes -> parcel media returns to DUCKED (still under active Telecom voice).
        coordinator.setTelecomVoiceHeld(false)
        assertFalse(coordinator.isTelecomVoiceHeld)
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)

        // Telecom voice ends while held -> clears hold flag and restores parcel media to GAINED.
        coordinator.setTelecomVoiceHeld(true)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        coordinator.setTelecomVoiceActive(false)
        assertFalse(coordinator.isTelecomVoiceActive)
        assertFalse(coordinator.isTelecomVoiceHeld)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
        assertEquals(2, bridge.mediaRequestCount)
    }

    @Test
    fun telecomVoiceHoldIgnoredWhenInactiveAndClearedOnRelease() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        coordinator.setTelecomVoiceHeld(true)
        assertFalse(coordinator.isTelecomVoiceHeld)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)

        coordinator.setTelecomVoiceActive(true)
        coordinator.setTelecomVoiceHeld(true)
        assertTrue(coordinator.isTelecomVoiceHeld)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)

        coordinator.release()
        assertFalse(coordinator.isTelecomVoiceActive)
        assertFalse(coordinator.isTelecomVoiceHeld)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
    }

    @Test
    fun releaseClearsTelecomVoiceActiveSoSubsequentMediaAndRingtoneRequestsSucceed() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)
        val ringtoneOwner = Any()

        coordinator.setTelecomVoiceActive(true)
        assertTrue(coordinator.isTelecomVoiceActive)
        assertTrue(coordinator.isVoiceFocusActive)
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_FAILED,
            coordinator.requestRingtoneFocus(ringtoneOwner) {},
        )

        coordinator.release()
        assertFalse(coordinator.isTelecomVoiceActive)
        assertFalse(coordinator.isVoiceFocusActive)

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertTrue(coordinator.isMediaFocusHeld)
        assertEquals(1, bridge.mediaRequestCount)

        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestRingtoneFocus(ringtoneOwner) {},
        )
        assertTrue(coordinator.isRingtoneFocusActive)
        assertEquals(1, bridge.ringtoneRequestCount)
    }

    @Test
    fun setTelecomVoiceActivePreemptionOrderNotifiesListenersBeforeAbandoningBridgeTokens() {
        // Active ringtone -> listener notified before ringtone token is abandoned.
        run {
            val bridge = FakeFocusBridge()
            val coordinator = AppAudioFocusCoordinator(bridge)
            assertEquals(
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
                coordinator.requestRingtoneFocus(Any()) { change ->
                    bridge.callLog += "ringtoneListener:$change"
                },
            )
            bridge.callLog.clear()

            coordinator.setTelecomVoiceActive(true)
            assertTrue(coordinator.isTelecomVoiceActive)
            assertFalse(coordinator.isRingtoneFocusActive)
            assertEquals(
                listOf(
                    "ringtoneListener:${AudioManager.AUDIOFOCUS_LOSS_TRANSIENT}",
                    "abandonRingtone",
                ),
                bridge.callLog,
            )
        }

        // Active tone preview -> listener notified before tone preview token is abandoned.
        run {
            val bridge = FakeFocusBridge()
            val coordinator = AppAudioFocusCoordinator(bridge)
            assertEquals(
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
                coordinator.requestTonePreviewFocus(Any()) { change ->
                    bridge.callLog += "tonePreviewListener:$change"
                },
            )
            bridge.callLog.clear()

            coordinator.setTelecomVoiceActive(true)
            assertTrue(coordinator.isTelecomVoiceActive)
            assertFalse(coordinator.isTonePreviewFocusActive)
            assertEquals(
                listOf(
                    "tonePreviewListener:${AudioManager.AUDIOFOCUS_LOSS_TRANSIENT}",
                    "abandonTonePreview",
                ),
                bridge.callLog,
            )
        }

        // Active external UI chime -> abandoned cleanly.
        run {
            val bridge = FakeFocusBridge()
            val coordinator = AppAudioFocusCoordinator(bridge)
            assertTrue(coordinator.acquireUiChimeLease() != null)
            bridge.callLog.clear()

            coordinator.setTelecomVoiceActive(true)
            assertFalse(coordinator.isUiChimeFocusHeld)
            assertEquals(listOf("abandonUiChime"), bridge.callLog)
        }

        // Active media -> abandoned and ducked.
        run {
            val bridge = FakeFocusBridge()
            val coordinator = AppAudioFocusCoordinator(bridge)
            assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
            bridge.callLog.clear()

            coordinator.setTelecomVoiceActive(true)
            assertFalse(coordinator.isMediaFocusHeld)
            assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)
            assertEquals(listOf("abandonMedia"), bridge.callLog)
        }

        // Active non-telecom voice -> previous voice token abandoned.
        run {
            val bridge = FakeFocusBridge()
            val coordinator = AppAudioFocusCoordinator(bridge)
            assertEquals(
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
                coordinator.requestVoiceFocus(Any()) {},
            )
            bridge.callLog.clear()

            coordinator.setTelecomVoiceActive(true)
            assertTrue(coordinator.isTelecomVoiceActive)
            assertEquals(listOf("abandonVoice"), bridge.callLog)
        }
    }

    @Test
    fun requestVoiceFocusPreemptionOrderNotifiesListenersBeforeAbandoningAndRequesting() {
        // Active ringtone -> listener notified, ringtone abandoned, then voice requested.
        run {
            val bridge = FakeFocusBridge()
            val coordinator = AppAudioFocusCoordinator(bridge)
            assertEquals(
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
                coordinator.requestRingtoneFocus(Any()) { change ->
                    bridge.callLog += "ringtoneListener:$change"
                },
            )
            bridge.callLog.clear()

            assertEquals(
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
                coordinator.requestVoiceFocus(Any()) {},
            )
            assertEquals(
                listOf(
                    "ringtoneListener:${AudioManager.AUDIOFOCUS_LOSS_TRANSIENT}",
                    "abandonRingtone",
                    "requestVoice",
                ),
                bridge.callLog,
            )
        }

        // Active tone preview -> listener notified, tone preview abandoned, then voice requested.
        run {
            val bridge = FakeFocusBridge()
            val coordinator = AppAudioFocusCoordinator(bridge)
            assertEquals(
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
                coordinator.requestTonePreviewFocus(Any()) { change ->
                    bridge.callLog += "tonePreviewListener:$change"
                },
            )
            bridge.callLog.clear()

            assertEquals(
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
                coordinator.requestVoiceFocus(Any()) {},
            )
            assertEquals(
                listOf(
                    "tonePreviewListener:${AudioManager.AUDIOFOCUS_LOSS_TRANSIENT}",
                    "abandonTonePreview",
                    "requestVoice",
                ),
                bridge.callLog,
            )
        }

        // Active external UI chime -> abandoned before voice request.
        run {
            val bridge = FakeFocusBridge()
            val coordinator = AppAudioFocusCoordinator(bridge)
            assertTrue(coordinator.acquireUiChimeLease() != null)
            bridge.callLog.clear()

            assertEquals(
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
                coordinator.requestVoiceFocus(Any()) {},
            )
            assertEquals(listOf("abandonUiChime", "requestVoice"), bridge.callLog)
        }

        // Active media -> abandoned before voice request.
        run {
            val bridge = FakeFocusBridge()
            val coordinator = AppAudioFocusCoordinator(bridge)
            assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
            bridge.callLog.clear()

            assertEquals(
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
                coordinator.requestVoiceFocus(Any()) {},
            )
            assertEquals(listOf("abandonMedia", "requestVoice"), bridge.callLog)
        }
    }

    @Test
    fun requestRingtoneFocusPreemptionOrderNotifiesTonePreviewBeforeAbandoningAndRequesting() {
        // Active tone preview -> listener notified, tone preview abandoned, then ringtone requested.
        run {
            val bridge = FakeFocusBridge()
            val coordinator = AppAudioFocusCoordinator(bridge)
            assertEquals(
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
                coordinator.requestTonePreviewFocus(Any()) { change ->
                    bridge.callLog += "tonePreviewListener:$change"
                },
            )
            bridge.callLog.clear()

            assertEquals(
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
                coordinator.requestRingtoneFocus(Any()) {},
            )
            assertEquals(
                listOf(
                    "tonePreviewListener:${AudioManager.AUDIOFOCUS_LOSS_TRANSIENT}",
                    "abandonTonePreview",
                    "requestRingtone",
                ),
                bridge.callLog,
            )
        }

        // Active external UI chime -> abandoned before ringtone request.
        run {
            val bridge = FakeFocusBridge()
            val coordinator = AppAudioFocusCoordinator(bridge)
            assertTrue(coordinator.acquireUiChimeLease() != null)
            bridge.callLog.clear()

            assertEquals(
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
                coordinator.requestRingtoneFocus(Any()) {},
            )
            assertEquals(listOf("abandonUiChime", "requestRingtone"), bridge.callLog)
        }

        // Active media -> abandoned before ringtone request.
        run {
            val bridge = FakeFocusBridge()
            val coordinator = AppAudioFocusCoordinator(bridge)
            assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
            bridge.callLog.clear()

            assertEquals(
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
                coordinator.requestRingtoneFocus(Any()) {},
            )
            assertEquals(listOf("abandonMedia", "requestRingtone"), bridge.callLog)
        }

        // Replacing prior ringtone owner -> prior ringtone abandoned before new ringtone request.
        run {
            val bridge = FakeFocusBridge()
            val coordinator = AppAudioFocusCoordinator(bridge)
            assertEquals(
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
                coordinator.requestRingtoneFocus(Any()) {},
            )
            bridge.callLog.clear()

            assertEquals(
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
                coordinator.requestRingtoneFocus(Any()) {},
            )
            assertEquals(listOf("abandonRingtone", "requestRingtone"), bridge.callLog)
        }
    }

    @Test
    fun requestTonePreviewFocusPreemptionOrderPreservesSameOwnerGuardAndAbandonOrder() {
        // Parked ringtone -> abandoned before tone preview request.
        run {
            val bridge = FakeFocusBridge()
            val coordinator = AppAudioFocusCoordinator(bridge)
            val ringtoneOwner = Any()
            assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
            assertEquals(
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
                coordinator.requestRingtoneFocus(ringtoneOwner) { change ->
                    if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        coordinator.abandonRingtoneFocus(ringtoneOwner, transientExternalLoss = true)
                    }
                },
            )
            bridge.dispatchRingtoneFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            bridge.callLog.clear()

            assertEquals(
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
                coordinator.requestTonePreviewFocus(Any()) {},
            )
            assertEquals(listOf("abandonRingtone", "requestTonePreview"), bridge.callLog)
        }

        // Active external UI chime -> abandoned before tone preview request.
        run {
            val bridge = FakeFocusBridge()
            val coordinator = AppAudioFocusCoordinator(bridge)
            assertTrue(coordinator.acquireUiChimeLease() != null)
            bridge.callLog.clear()

            assertEquals(
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
                coordinator.requestTonePreviewFocus(Any()) {},
            )
            assertEquals(listOf("abandonUiChime", "requestTonePreview"), bridge.callLog)
        }

        // Active media -> abandoned before tone preview request.
        run {
            val bridge = FakeFocusBridge()
            val coordinator = AppAudioFocusCoordinator(bridge)
            assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
            bridge.callLog.clear()

            assertEquals(
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
                coordinator.requestTonePreviewFocus(Any()) {},
            )
            assertEquals(listOf("abandonMedia", "requestTonePreview"), bridge.callLog)
        }

        // Different tone preview owner -> notifies prior listener before abandoning prior token and requesting new one.
        run {
            val bridge = FakeFocusBridge()
            val coordinator = AppAudioFocusCoordinator(bridge)
            val owner1 = Any()
            val owner2 = Any()
            assertEquals(
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
                coordinator.requestTonePreviewFocus(owner1) { change ->
                    bridge.callLog += "tonePreviewListener:$change"
                },
            )
            bridge.callLog.clear()

            assertEquals(
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
                coordinator.requestTonePreviewFocus(owner2) {},
            )
            assertEquals(
                listOf(
                    "tonePreviewListener:${AudioManager.AUDIOFOCUS_LOSS_TRANSIENT}",
                    "abandonTonePreview",
                    "requestTonePreview",
                ),
                bridge.callLog,
            )
        }

        // Same tone preview owner -> does not self-notify, still abandons prior token before requesting new one.
        run {
            val bridge = FakeFocusBridge()
            val coordinator = AppAudioFocusCoordinator(bridge)
            val owner = Any()
            assertEquals(
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
                coordinator.requestTonePreviewFocus(owner) { change ->
                    bridge.callLog += "tonePreviewListener:$change"
                },
            )
            bridge.callLog.clear()

            assertEquals(
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
                coordinator.requestTonePreviewFocus(owner) {},
            )
            assertEquals(listOf("abandonTonePreview", "requestTonePreview"), bridge.callLog)
        }
    }

    @Test
    fun spokenReadoutDucksParcelMediaPreemptsUiChimesAndRestoresMediaOnRelease() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)
        val readoutOwner = Any()

        // While media is idle, a UI chime acquires an external transient token.
        val chimeLease = coordinator.acquireUiChimeLease()
        assertTrue(chimeLease != null)
        assertTrue(bridge.activeUiChimeTokens.isNotEmpty())

        // Spoken readout acquires focus -> preempts and abandons the UI chime token.
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestSpokenReadoutFocus(readoutOwner) {},
        )
        assertTrue(coordinator.isSpokenReadoutFocusActive)
        assertTrue(bridge.activeUiChimeTokens.isEmpty())

        // UI chimes are blocked while spoken readout is active.
        assertTrue(coordinator.acquireUiChimeLease() == null)
        coordinator.abandonSpokenReadoutFocus(readoutOwner)
        assertFalse(coordinator.isSpokenReadoutFocusActive)

        // Now start parcel media -> GAINED.
        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertTrue(coordinator.isMediaFocusHeld)

        // Spoken readout acquires focus -> ducks parcel media and blocks UI chimes.
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestSpokenReadoutFocus(readoutOwner) {},
        )
        assertTrue(coordinator.isSpokenReadoutFocusActive)
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)
        assertTrue(coordinator.acquireUiChimeLease() == null)

        // Normal readout release restores parcel media to GAINED.
        coordinator.abandonSpokenReadoutFocus(readoutOwner)
        assertFalse(coordinator.isSpokenReadoutFocusActive)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
        assertTrue(coordinator.isMediaFocusHeld)
    }

    @Test
    fun spokenReadoutIsPreemptedByVoiceTelecomRingtoneAndTonePreview() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)
        val readoutOwner = Any()
        val readoutLosses = mutableListOf<Int>()

        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestSpokenReadoutFocus(readoutOwner) { readoutLosses += it },
        )
        assertTrue(coordinator.isSpokenReadoutFocusActive)

        // Voice preempts spoken readout and notifies loss.
        val voiceOwner = Any()
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestVoiceFocus(voiceOwner) {},
        )
        assertFalse(coordinator.isSpokenReadoutFocusActive)
        assertEquals(listOf(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT), readoutLosses)
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_FAILED,
            coordinator.requestSpokenReadoutFocus(readoutOwner) {},
        )
        coordinator.abandonVoiceFocus(voiceOwner)

        // Telecom voice also preempts spoken readout.
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestSpokenReadoutFocus(readoutOwner) { readoutLosses += it },
        )
        coordinator.setTelecomVoiceActive(active = true)
        assertFalse(coordinator.isSpokenReadoutFocusActive)
        assertEquals(2, readoutLosses.size)
        coordinator.setTelecomVoiceActive(active = false)

        // Foreground ringtone preempts spoken readout.
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestSpokenReadoutFocus(readoutOwner) { readoutLosses += it },
        )
        val ringtoneOwner = Any()
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestRingtoneFocus(ringtoneOwner) {},
        )
        assertFalse(coordinator.isSpokenReadoutFocusActive)
        coordinator.abandonRingtoneFocus(ringtoneOwner)

        // Tone preview preempts spoken readout.
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestSpokenReadoutFocus(readoutOwner) { readoutLosses += it },
        )
        val previewOwner = Any()
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestTonePreviewFocus(previewOwner) {},
        )
        assertFalse(coordinator.isSpokenReadoutFocusActive)
        coordinator.abandonTonePreviewFocus(previewOwner)
    }

    @Test
    fun micCapturePausesMediaPreemptsLowerLanesAndRestoresMediaOnNormalRelease() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)

        // Start parcel media first.
        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertTrue(coordinator.isMediaFocusHeld)

        // Start tone preview (ducks parcel media).
        val previewOwner = Any()
        val previewLosses = mutableListOf<Int>()
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestTonePreviewFocus(previewOwner) { previewLosses += it },
        )
        assertTrue(coordinator.isTonePreviewFocusActive)
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)

        // Request mic capture -> preempts tone preview and pauses parcel media.
        val micOwner = Any()
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestMicCaptureFocus(micOwner) {},
        )
        assertTrue(coordinator.isMicCaptureFocusActive)
        assertFalse(coordinator.isTonePreviewFocusActive)
        assertEquals(listOf(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT), previewLosses)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertFalse(coordinator.isMediaFocusHeld)

        // Lower-priority lanes (tone preview, spoken readout, UI chime) are blocked while mic capture is active.
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_FAILED,
            coordinator.requestTonePreviewFocus(Any()) {},
        )
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_FAILED,
            coordinator.requestSpokenReadoutFocus(Any()) {},
        )
        assertTrue(coordinator.acquireUiChimeLease() == null)
        assertEquals(MediaFocusState.PAUSED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(MediaFocusState.PAUSED, coordinator.requestMediaFocusRecovery())

        // Normal mic capture abandon restores parcel media to GAINED.
        coordinator.abandonMicCaptureFocus(micOwner)
        assertFalse(coordinator.isMicCaptureFocusActive)
        assertEquals(1, bridge.micCaptureAbandonCount)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
        assertTrue(coordinator.isMediaFocusHeld)
    }

    @Test
    fun micCapturePreemptsSpokenReadoutAndUiChimesAndIsDeniedOrPreemptedByVoiceAndRingtone() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)

        // Active spoken readout is preempted by mic capture.
        val readoutOwner = Any()
        val readoutLosses = mutableListOf<Int>()
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestSpokenReadoutFocus(readoutOwner) { readoutLosses += it },
        )
        val micOwner = Any()
        val micLosses = mutableListOf<Int>()
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestMicCaptureFocus(micOwner) { micLosses += it },
        )
        assertFalse(coordinator.isSpokenReadoutFocusActive)
        assertEquals(listOf(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT), readoutLosses)

        // Voice preempts active mic capture and denies new mic capture requests.
        val voiceOwner = Any()
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestVoiceFocus(voiceOwner) {},
        )
        assertFalse(coordinator.isMicCaptureFocusActive)
        assertEquals(listOf(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT), micLosses)
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_FAILED,
            coordinator.requestMicCaptureFocus(Any()) {},
        )
        coordinator.abandonVoiceFocus(voiceOwner)

        // Telecom voice denies mic capture.
        coordinator.setTelecomVoiceActive(active = true)
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_FAILED,
            coordinator.requestMicCaptureFocus(Any()) {},
        )
        coordinator.setTelecomVoiceActive(active = false)

        // UI chime external lease is preempted by mic capture.
        val chimeLease = coordinator.acquireUiChimeLease()
        assertTrue(chimeLease != null)
        assertTrue(coordinator.isUiChimeExternalFocusHeld)
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestMicCaptureFocus(micOwner) { micLosses += it },
        )
        assertFalse(coordinator.isUiChimeFocusHeld)
        assertEquals(1, bridge.uiChimeAbandonCount)

        // Ringtone preempts active mic capture and denies new mic capture requests.
        val ringtoneOwner = Any()
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestRingtoneFocus(ringtoneOwner) {},
        )
        assertFalse(coordinator.isMicCaptureFocusActive)
        assertEquals(2, micLosses.size)
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_FAILED,
            coordinator.requestMicCaptureFocus(Any()) {},
        )
        coordinator.abandonRingtoneFocus(ringtoneOwner)
    }

    @Test
    fun micCaptureExternalLossNeverRestoresParcelMediaAndTransientLossParksUntilGain() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        val micOwner = Any()
        val micChanges = mutableListOf<Int>()
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestMicCaptureFocus(micOwner) { micChanges += it },
        )
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)

        // External permanent AUDIOFOCUS_LOSS must never restore parcel media on abandon.
        bridge.dispatchMicCaptureFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(listOf(AudioManager.AUDIOFOCUS_LOSS), micChanges)
        coordinator.abandonMicCaptureFocus(micOwner, externalLoss = true)
        assertFalse(coordinator.isMicCaptureFocusActive)
        assertFalse(coordinator.isMediaFocusHeld)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertEquals(1, bridge.mediaRequestCount)

        // Recover media, start capture again, then simulate transient loss.
        assertEquals(MediaFocusState.GAINED, coordinator.requestMediaFocusRecovery())
        assertEquals(2, bridge.mediaRequestCount)
        val micOwner2 = Any()
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestMicCaptureFocus(micOwner2) {},
        )
        bridge.dispatchMicCaptureFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        coordinator.abandonMicCaptureFocus(micOwner2, externalLoss = false, transientExternalLoss = true)
        assertFalse(coordinator.isMicCaptureFocusActive)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertEquals(2, bridge.mediaRequestCount)

        // Once Android delivers AUDIOFOCUS_GAIN for the parked token, parcel media restores.
        bridge.dispatchMicCaptureFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
        assertTrue(coordinator.isMediaFocusHeld)
        assertEquals(3, bridge.mediaRequestCount)
    }

    @Test
    fun releaseAbandonsHeldMicCaptureFocusCleanly() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)

        val micOwner = Any()
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestMicCaptureFocus(micOwner) {},
        )
        assertTrue(coordinator.isMicCaptureFocusActive)
        assertEquals(1, bridge.micCaptureRequestCount)

        coordinator.release()
        assertFalse(coordinator.isMicCaptureFocusActive)
        assertEquals(1, bridge.micCaptureAbandonCount)

        // Idempotent second release does not double-abandon.
        coordinator.release()
        assertEquals(1, bridge.micCaptureAbandonCount)
    }

    @Test
    fun overlayLeaseAcquiresAudioFocusWhenParcelIdleAndAbandonsOnRelease() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)

        assertFalse(coordinator.isOverlayMediaFocusActive)
        assertEquals(0, coordinator.activeOverlayMediaLeases)
        assertFalse(coordinator.isMediaFocusHeld)

        val lease = coordinator.acquireOverlayMediaLease()
        assertTrue(coordinator.isOverlayMediaFocusActive)
        assertEquals(1, coordinator.activeOverlayMediaLeases)
        assertTrue(coordinator.isMediaFocusHeld)
        assertEquals(1, bridge.mediaRequestCount)
        assertEquals(MediaFocusState.GAINED, coordinator.overlayMediaFocusState.value)

        coordinator.releaseOverlayMediaLease(lease)
        assertFalse(coordinator.isOverlayMediaFocusActive)
        assertEquals(0, coordinator.activeOverlayMediaLeases)
        assertFalse(coordinator.isMediaFocusHeld)
        assertEquals(1, bridge.mediaAbandonCount)
        assertEquals(MediaFocusState.GAINED, coordinator.overlayMediaFocusState.value)

        // Idempotent second release does not double-abandon.
        coordinator.releaseOverlayMediaLease(lease)
        assertEquals(1, bridge.mediaAbandonCount)
    }

    @Test
    fun overlayLeasePausesParcelAudioWhileActiveAndRestoresOnRelease() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertTrue(coordinator.isMediaFocusHeld)
        assertEquals(1, bridge.mediaRequestCount)

        // Acquiring an overlay lease pauses parcel background streams and reuses held AUDIOFOCUS_GAIN.
        val lease = coordinator.acquireOverlayMediaLease()
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertEquals(MediaFocusState.GAINED, coordinator.overlayMediaFocusState.value)
        assertTrue(coordinator.isMediaFocusHeld)
        assertEquals(1, bridge.mediaRequestCount)

        // Parcel playback remaining wanted or requesting recovery stays paused while overlay is active.
        assertEquals(MediaFocusState.PAUSED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(MediaFocusState.PAUSED, coordinator.requestMediaFocusRecovery())

        // Releasing the overlay lease restores parcel background streams without dropping focus.
        coordinator.releaseOverlayMediaLease(lease)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
        assertTrue(coordinator.isMediaFocusHeld)
        assertEquals(0, bridge.mediaAbandonCount)
    }

    @Test
    fun overlayLeaseYieldsToHigherLanesAndRestoresWhenHigherLanesEnd() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        val lease = coordinator.acquireOverlayMediaLease()
        assertEquals(MediaFocusState.GAINED, coordinator.overlayMediaFocusState.value)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)

        // 1. WebRTC voice ducks overlay and keeps parcel paused.
        val voiceOwner = Any()
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestVoiceFocus(voiceOwner) {},
        )
        assertEquals(MediaFocusState.DUCKED, coordinator.overlayMediaFocusState.value)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertFalse(coordinator.isMediaFocusHeld)
        coordinator.abandonVoiceFocus(voiceOwner)
        assertEquals(MediaFocusState.GAINED, coordinator.overlayMediaFocusState.value)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertTrue(coordinator.isMediaFocusHeld)

        // 2. Telecom voice ducks overlay, pauses on hold, and restores on call end.
        coordinator.setTelecomVoiceActive(true)
        assertEquals(MediaFocusState.DUCKED, coordinator.overlayMediaFocusState.value)
        coordinator.setTelecomVoiceHeld(true)
        assertEquals(MediaFocusState.PAUSED, coordinator.overlayMediaFocusState.value)
        coordinator.setTelecomVoiceHeld(false)
        assertEquals(MediaFocusState.DUCKED, coordinator.overlayMediaFocusState.value)
        coordinator.setTelecomVoiceActive(false)
        assertEquals(MediaFocusState.GAINED, coordinator.overlayMediaFocusState.value)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)

        // 3. Foreground ringtone ducks overlay and restores on abandon.
        val ringtoneOwner = Any()
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestRingtoneFocus(ringtoneOwner) {},
        )
        assertEquals(MediaFocusState.DUCKED, coordinator.overlayMediaFocusState.value)
        coordinator.abandonRingtoneFocus(ringtoneOwner)
        assertEquals(MediaFocusState.GAINED, coordinator.overlayMediaFocusState.value)

        // 4. Mic capture pauses overlay and restores on abandon.
        val micOwner = Any()
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestMicCaptureFocus(micOwner) {},
        )
        assertEquals(MediaFocusState.PAUSED, coordinator.overlayMediaFocusState.value)
        coordinator.abandonMicCaptureFocus(micOwner)
        assertEquals(MediaFocusState.GAINED, coordinator.overlayMediaFocusState.value)

        // 5. Notification tone preview ducks overlay and restores on abandon.
        val toneOwner = Any()
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestTonePreviewFocus(toneOwner) {},
        )
        assertEquals(MediaFocusState.DUCKED, coordinator.overlayMediaFocusState.value)
        coordinator.abandonTonePreviewFocus(toneOwner)
        assertEquals(MediaFocusState.GAINED, coordinator.overlayMediaFocusState.value)

        // 6. Spoken readout ducks overlay and restores on abandon.
        val spokenOwner = Any()
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestSpokenReadoutFocus(spokenOwner) {},
        )
        assertEquals(MediaFocusState.DUCKED, coordinator.overlayMediaFocusState.value)
        coordinator.abandonSpokenReadoutFocus(spokenOwner)
        assertEquals(MediaFocusState.GAINED, coordinator.overlayMediaFocusState.value)

        // Releasing overlay lease restores parcel audio.
        coordinator.releaseOverlayMediaLease(lease)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
    }

    @Test
    fun overlayLeaseIsReferenceCountedAcrossMultipleOverlays() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        val lease1 = coordinator.acquireOverlayMediaLease()
        val lease2 = coordinator.acquireOverlayMediaLease()
        assertEquals(2, coordinator.activeOverlayMediaLeases)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertEquals(1, bridge.mediaRequestCount)

        // Releasing first lease keeps overlay active and parcel paused.
        coordinator.releaseOverlayMediaLease(lease1)
        assertEquals(1, coordinator.activeOverlayMediaLeases)
        assertTrue(coordinator.isOverlayMediaFocusActive)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)

        // Releasing second lease restores parcel audio.
        coordinator.releaseOverlayMediaLease(lease2)
        assertEquals(0, coordinator.activeOverlayMediaLeases)
        assertFalse(coordinator.isOverlayMediaFocusActive)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
    }

    @Test
    fun overlayLeaseHandlesExternalFocusLossAndNoisyDisconnectWithoutAutoResume() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        val lease = coordinator.acquireOverlayMediaLease()
        assertEquals(MediaFocusState.GAINED, coordinator.overlayMediaFocusState.value)

        // External transient duck -> gain.
        bridge.dispatchMediaFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertEquals(MediaFocusState.DUCKED, coordinator.overlayMediaFocusState.value)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        bridge.dispatchMediaFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(MediaFocusState.GAINED, coordinator.overlayMediaFocusState.value)

        // External permanent AUDIOFOCUS_LOSS pauses both overlay and parcel media without auto-resume.
        bridge.dispatchMediaFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(MediaFocusState.PAUSED, coordinator.overlayMediaFocusState.value)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertFalse(coordinator.isMediaFocusHeld)

        // Releasing the overlay lease must NOT auto-resume parcel media after permanent loss.
        coordinator.releaseOverlayMediaLease(lease)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertFalse(coordinator.isMediaFocusHeld)

        // Explicit new overlay lease + noisy disconnect pauses both and abandons focus.
        val lease2 = coordinator.acquireOverlayMediaLease()
        assertEquals(MediaFocusState.GAINED, coordinator.overlayMediaFocusState.value)
        assertTrue(coordinator.isMediaFocusHeld)

        coordinator.onOverlayMediaAudioBecomingNoisy()
        assertEquals(MediaFocusState.PAUSED, coordinator.overlayMediaFocusState.value)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertFalse(coordinator.isMediaFocusHeld)

        // Explicit user recovery re-acquires focus for overlay.
        assertEquals(MediaFocusState.GAINED, coordinator.requestOverlayMediaFocusRecovery())
        assertTrue(coordinator.isMediaFocusHeld)
        coordinator.releaseOverlayMediaLease(lease2)
    }

    @Test
    fun dictationPausesMediaPreemptsLowerLanesAndRestoresMediaOnNormalRelease() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)

        // Start parcel media first.
        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertTrue(coordinator.isMediaFocusHeld)

        // Start tone preview (ducks parcel media).
        val previewOwner = Any()
        val previewLosses = mutableListOf<Int>()
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestTonePreviewFocus(previewOwner) { previewLosses += it },
        )
        assertTrue(coordinator.isTonePreviewFocusActive)
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)

        // Request dictation -> preempts tone preview and pauses parcel media.
        val dictationOwner = Any()
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestDictationFocus(dictationOwner) {},
        )
        assertTrue(coordinator.isDictationFocusActive)
        assertTrue(coordinator.hasHigherThanMediaFocus)
        assertFalse(coordinator.isTonePreviewFocusActive)
        assertEquals(listOf(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT), previewLosses)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertFalse(coordinator.isMediaFocusHeld)

        // Lower-priority lanes (tone preview, spoken readout, UI chime) are blocked while dictation is active.
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_FAILED,
            coordinator.requestTonePreviewFocus(Any()) {},
        )
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_FAILED,
            coordinator.requestSpokenReadoutFocus(Any()) {},
        )
        assertTrue(coordinator.acquireUiChimeLease() == null)
        assertEquals(MediaFocusState.PAUSED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(MediaFocusState.PAUSED, coordinator.requestMediaFocusRecovery())

        // Normal dictation abandon restores parcel media to GAINED.
        coordinator.abandonDictationFocus(dictationOwner)
        assertFalse(coordinator.isDictationFocusActive)
        assertFalse(coordinator.hasHigherThanMediaFocus)
        assertEquals(1, bridge.dictationAbandonCount)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
        assertTrue(coordinator.isMediaFocusHeld)
    }

    @Test
    fun dictationPreemptsSpokenReadoutAndUiChimesAndIsDeniedOrPreemptedByVoiceAndRingtone() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)

        // Active spoken readout is preempted by dictation.
        val readoutOwner = Any()
        val readoutLosses = mutableListOf<Int>()
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestSpokenReadoutFocus(readoutOwner) { readoutLosses += it },
        )
        val dictationOwner = Any()
        val dictationLosses = mutableListOf<Int>()
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestDictationFocus(dictationOwner) { dictationLosses += it },
        )
        assertFalse(coordinator.isSpokenReadoutFocusActive)
        assertEquals(listOf(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT), readoutLosses)

        // Voice preempts active dictation and denies new dictation requests.
        val voiceOwner = Any()
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestVoiceFocus(voiceOwner) {},
        )
        assertFalse(coordinator.isDictationFocusActive)
        assertEquals(listOf(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT), dictationLosses)
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_FAILED,
            coordinator.requestDictationFocus(Any()) {},
        )
        coordinator.abandonVoiceFocus(voiceOwner)

        // Telecom voice denies dictation.
        coordinator.setTelecomVoiceActive(active = true)
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_FAILED,
            coordinator.requestDictationFocus(Any()) {},
        )
        coordinator.setTelecomVoiceActive(active = false)

        // UI chime external lease is preempted by dictation.
        val chimeLease = coordinator.acquireUiChimeLease()
        assertTrue(chimeLease != null)
        assertTrue(coordinator.isUiChimeExternalFocusHeld)
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestDictationFocus(dictationOwner) { dictationLosses += it },
        )
        assertFalse(coordinator.isUiChimeFocusHeld)
        assertEquals(1, bridge.uiChimeAbandonCount)

        // Ringtone preempts active dictation and denies new dictation requests.
        val ringtoneOwner = Any()
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestRingtoneFocus(ringtoneOwner) {},
        )
        assertFalse(coordinator.isDictationFocusActive)
        assertEquals(2, dictationLosses.size)
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_FAILED,
            coordinator.requestDictationFocus(Any()) {},
        )
        coordinator.abandonRingtoneFocus(ringtoneOwner)
    }

    @Test
    fun dictationExternalLossNeverRestoresParcelMediaAndTransientLossParksUntilGain() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        val dictationOwner = Any()
        val dictationChanges = mutableListOf<Int>()
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestDictationFocus(dictationOwner) { dictationChanges += it },
        )
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)

        // External permanent AUDIOFOCUS_LOSS must never restore parcel media on abandon.
        bridge.dispatchDictationFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(listOf(AudioManager.AUDIOFOCUS_LOSS), dictationChanges)
        coordinator.abandonDictationFocus(dictationOwner, externalLoss = true)
        assertFalse(coordinator.isDictationFocusActive)
        assertFalse(coordinator.isMediaFocusHeld)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertEquals(1, bridge.mediaRequestCount)

        // Recover media, start dictation again, then simulate transient loss.
        assertEquals(MediaFocusState.GAINED, coordinator.requestMediaFocusRecovery())
        assertEquals(2, bridge.mediaRequestCount)
        val dictationOwner2 = Any()
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestDictationFocus(dictationOwner2) {},
        )
        bridge.dispatchDictationFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        coordinator.abandonDictationFocus(dictationOwner2, externalLoss = false, transientExternalLoss = true)
        assertFalse(coordinator.isDictationFocusActive)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertEquals(2, bridge.mediaRequestCount)

        // Once Android delivers AUDIOFOCUS_GAIN for the parked token, parcel media restores.
        bridge.dispatchDictationFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
        assertTrue(coordinator.isMediaFocusHeld)
        assertEquals(3, bridge.mediaRequestCount)
    }

    @Test
    fun releaseAbandonsHeldDictationFocusCleanly() {
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)

        val dictationOwner = Any()
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            coordinator.requestDictationFocus(dictationOwner) {},
        )
        assertTrue(coordinator.isDictationFocusActive)
        assertEquals(1, bridge.dictationRequestCount)

        coordinator.release()
        assertFalse(coordinator.isDictationFocusActive)
        assertEquals(1, bridge.dictationAbandonCount)

        // Idempotent second release does not double-abandon.
        coordinator.release()
        assertEquals(1, bridge.dictationAbandonCount)
    }
}
