package app.linkpoint.viewer.audio

import app.linkpoint.core.model.MediaState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ParcelAudioPlayerOverrideTest {

    @Test
    fun simulatorPlayingStopsInOneTapAndResumesOnNextTap() {
        // Simulator commands PLAY while override is FOLLOW_SIMULATOR -> playing
        assertTrue(
            ParcelMediaOverrideLogic.shouldPlayMedia(
                connected = true,
                mediaOn = true,
                hasAudioMedia = true,
                simulatorState = MediaState.PLAYING,
                override = MediaUserOverride.FOLLOW_SIMULATOR,
            ),
        )

        // One tap on "Stop Media" transitions to FORCE_STOP and halts playback
        val stoppedOverride = ParcelMediaOverrideLogic.nextOverrideForToggle(
            currentlyPlaying = true,
            simulatorState = MediaState.PLAYING,
        )
        assertEquals(MediaUserOverride.FORCE_STOP, stoppedOverride)
        assertFalse(
            ParcelMediaOverrideLogic.shouldPlayMedia(
                connected = true,
                mediaOn = true,
                hasAudioMedia = true,
                simulatorState = MediaState.PLAYING,
                override = stoppedOverride,
            ),
        )

        // Next tap on "Play Media" transitions back to FOLLOW_SIMULATOR and resumes playback
        val resumedOverride = ParcelMediaOverrideLogic.nextOverrideForToggle(
            currentlyPlaying = false,
            simulatorState = MediaState.PLAYING,
        )
        assertEquals(MediaUserOverride.FOLLOW_SIMULATOR, resumedOverride)
        assertTrue(
            ParcelMediaOverrideLogic.shouldPlayMedia(
                connected = true,
                mediaOn = true,
                hasAudioMedia = true,
                simulatorState = MediaState.PLAYING,
                override = resumedOverride,
            ),
        )
    }

    @Test
    fun residentManualPlayWhileSimulatorStoppedAndSubsequentStop() {
        val playOverride = ParcelMediaOverrideLogic.nextOverrideForToggle(
            currentlyPlaying = false,
            simulatorState = MediaState.STOPPED,
        )
        assertEquals(MediaUserOverride.FORCE_PLAY, playOverride)
        assertTrue(
            ParcelMediaOverrideLogic.shouldPlayMedia(
                connected = true,
                mediaOn = true,
                hasAudioMedia = true,
                simulatorState = MediaState.STOPPED,
                override = playOverride,
            ),
        )

        // Reconciling while simulator stays STOPPED on the same URL preserves FORCE_PLAY
        assertEquals(
            MediaUserOverride.FORCE_PLAY,
            ParcelMediaOverrideLogic.reconcileOverride(
                currentOverride = MediaUserOverride.FORCE_PLAY,
                previousMediaUrl = "https://stream.example/a.mp3",
                currentMediaUrl = "https://stream.example/a.mp3",
                simulatorState = MediaState.STOPPED,
            ),
        )

        // Tapping Stop while simulator is STOPPED returns to FOLLOW_SIMULATOR and stops playback
        val stopOverride = ParcelMediaOverrideLogic.nextOverrideForToggle(
            currentlyPlaying = true,
            simulatorState = MediaState.STOPPED,
        )
        assertEquals(MediaUserOverride.FOLLOW_SIMULATOR, stopOverride)
        assertFalse(
            ParcelMediaOverrideLogic.shouldPlayMedia(
                connected = true,
                mediaOn = true,
                hasAudioMedia = true,
                simulatorState = MediaState.STOPPED,
                override = stopOverride,
            ),
        )
    }

    @Test
    fun forceStopResetsOnUrlChangeAndOnSimulatorStopOrUnload() {
        // URL change resets FORCE_STOP to FOLLOW_SIMULATOR
        assertEquals(
            MediaUserOverride.FOLLOW_SIMULATOR,
            ParcelMediaOverrideLogic.reconcileOverride(
                currentOverride = MediaUserOverride.FORCE_STOP,
                previousMediaUrl = "https://stream.example/a.mp3",
                currentMediaUrl = "https://stream.example/b.mp3",
                simulatorState = MediaState.PLAYING,
            ),
        )

        // Simulator STOP command resets FORCE_STOP to FOLLOW_SIMULATOR
        assertEquals(
            MediaUserOverride.FOLLOW_SIMULATOR,
            ParcelMediaOverrideLogic.reconcileOverride(
                currentOverride = MediaUserOverride.FORCE_STOP,
                previousMediaUrl = "https://stream.example/a.mp3",
                currentMediaUrl = "https://stream.example/a.mp3",
                simulatorState = MediaState.STOPPED,
            ),
        )

        // Simulator UNLOAD command (URL cleared + STOPPED) resets FORCE_STOP to FOLLOW_SIMULATOR
        assertEquals(
            MediaUserOverride.FOLLOW_SIMULATOR,
            ParcelMediaOverrideLogic.reconcileOverride(
                currentOverride = MediaUserOverride.FORCE_STOP,
                previousMediaUrl = "https://stream.example/a.mp3",
                currentMediaUrl = null,
                simulatorState = MediaState.STOPPED,
            ),
        )

        // FORCE_STOP persists while simulator stays PLAYING on the same URL
        assertEquals(
            MediaUserOverride.FORCE_STOP,
            ParcelMediaOverrideLogic.reconcileOverride(
                currentOverride = MediaUserOverride.FORCE_STOP,
                previousMediaUrl = "https://stream.example/a.mp3",
                currentMediaUrl = "https://stream.example/a.mp3",
                simulatorState = MediaState.PLAYING,
            ),
        )
    }

    @Test
    fun masterMuteOrDisconnectedBlocksMediaRegardlessOfOverride() {
        assertFalse(
            ParcelMediaOverrideLogic.shouldPlayMedia(
                connected = true,
                mediaOn = false, // effectiveMediaOn is false when masterMuted is true
                hasAudioMedia = true,
                simulatorState = MediaState.PLAYING,
                override = MediaUserOverride.FORCE_PLAY,
            ),
        )
        assertFalse(
            ParcelMediaOverrideLogic.shouldPlayMedia(
                connected = false,
                mediaOn = true,
                hasAudioMedia = true,
                simulatorState = MediaState.PLAYING,
                override = MediaUserOverride.FORCE_PLAY,
            ),
        )
    }

    @Test
    fun parcelAudioStateIsMediaPlayingReflectsLivePlayback() {
        assertFalse(ParcelAudioState().isMediaPlaying)
        assertTrue(ParcelAudioState(mediaWanted = true).isMediaPlaying)
        assertTrue(ParcelAudioState(mediaStatus = StreamStatus.PLAYING).isMediaPlaying)
        assertTrue(ParcelAudioState(mediaStatus = StreamStatus.PREPARING).isMediaPlaying)
        assertFalse(ParcelAudioState(mediaWanted = false, mediaStatus = StreamStatus.PAUSED).isMediaPlaying)
    }

    @Test
    fun meteredGatePausesParcelMusicAndMediaUntilUserOverrides() {
        // Data saver active with no user override -> gate blocks both music and audio media
        val blocked = ParcelAudioPlaybackControlLogic.isMeteredGateBlocking(
            dataSaverActive = true,
            meteredOverrideActive = false,
        )
        assertTrue(blocked)
        assertFalse(
            ParcelAudioPlaybackControlLogic.shouldPlayMusic(
                allowMusicHere = true,
                effectiveMusicOn = true,
                effectiveMusicUrl = "https://radio.example/stream.mp3",
                stoppedMusicUrl = null,
                meteredBlocked = blocked,
            ),
        )
        assertFalse(
            ParcelMediaOverrideLogic.shouldPlayMedia(
                connected = true,
                mediaOn = true,
                hasAudioMedia = true,
                simulatorState = MediaState.PLAYING,
                override = MediaUserOverride.FOLLOW_SIMULATOR,
                meteredBlocked = blocked,
            ),
        )

        // User taps "Play anyway" (session-scoped override) -> gate lifts for both music and media
        val unblockedByOverride = ParcelAudioPlaybackControlLogic.isMeteredGateBlocking(
            dataSaverActive = true,
            meteredOverrideActive = true,
        )
        assertFalse(unblockedByOverride)
        assertTrue(
            ParcelAudioPlaybackControlLogic.shouldPlayMusic(
                allowMusicHere = true,
                effectiveMusicOn = true,
                effectiveMusicUrl = "https://radio.example/stream.mp3",
                stoppedMusicUrl = null,
                meteredBlocked = unblockedByOverride,
            ),
        )
        assertTrue(
            ParcelMediaOverrideLogic.shouldPlayMedia(
                connected = true,
                mediaOn = true,
                hasAudioMedia = true,
                simulatorState = MediaState.PLAYING,
                override = MediaUserOverride.FOLLOW_SIMULATOR,
                meteredBlocked = unblockedByOverride,
            ),
        )

        // Returning to Wi-Fi (dataSaverActive = false) -> gate lifts even without override
        assertFalse(
            ParcelAudioPlaybackControlLogic.isMeteredGateBlocking(
                dataSaverActive = false,
                meteredOverrideActive = false,
            ),
        )
    }
}
