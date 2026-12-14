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
        var mediaRequestCount: Int = 0
        var mediaAbandonCount: Int = 0
        var nextVoiceResult: Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        var nextMediaResult: Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        val callLog: MutableList<String> = mutableListOf()

        private var voiceListener: ((Int) -> Unit)? = null
        private var mediaListener: ((Int) -> Unit)? = null

        override fun requestVoiceFocus(onFocusChange: (Int) -> Unit): Int {
            voiceRequestCount++
            callLog += "requestVoice"
            if (nextVoiceResult == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                voiceListener = onFocusChange
            }
            return nextVoiceResult
        }

        override fun abandonVoiceFocus() {
            voiceAbandonCount++
            callLog += "abandonVoice"
            voiceListener = null
        }

        override fun requestMediaFocus(onFocusChange: (Int) -> Unit): Int {
            mediaRequestCount++
            callLog += "requestMedia"
            if (nextMediaResult == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                mediaListener = onFocusChange
            }
            return nextMediaResult
        }

        override fun abandonMediaFocus() {
            mediaAbandonCount++
            callLog += "abandonMedia"
            mediaListener = null
        }

        fun dispatchVoiceFocusChange(change: Int) {
            voiceListener?.invoke(change)
        }

        fun dispatchMediaFocusChange(change: Int) {
            mediaListener?.invoke(change)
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
    }
}
