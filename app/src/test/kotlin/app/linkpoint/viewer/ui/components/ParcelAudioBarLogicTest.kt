package app.linkpoint.viewer.ui.components

import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.audio.AudioSettings
import app.linkpoint.viewer.audio.ParcelAudioState
import app.linkpoint.viewer.audio.StreamMeta
import app.linkpoint.viewer.audio.StreamStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ParcelAudioBarLogicTest {

    @Test
    fun resolveStreamTitleFollowsNowPlayingThenStationThenHostThenFallback() {
        val fallback = "No parcel music stream configured"

        assertEquals(
            "DJ Luna - Midnight Synth",
            ParcelAudioBarLogic.resolveStreamTitle(
                ParcelAudioState(
                    activeMusicUrl = "https://radio.example.com:8000/live",
                    musicMeta = StreamMeta(
                        nowPlaying = "DJ Luna - Midnight Synth",
                        station = "Neon Radio",
                    ),
                ),
                fallback,
            ),
        )

        assertEquals(
            "Neon Radio",
            ParcelAudioBarLogic.resolveStreamTitle(
                ParcelAudioState(
                    activeMusicUrl = "https://radio.example.com:8000/live",
                    musicMeta = StreamMeta(station = "Neon Radio"),
                ),
                fallback,
            ),
        )

        assertEquals(
            "radio.example.com",
            ParcelAudioBarLogic.resolveStreamTitle(
                ParcelAudioState(
                    activeMusicUrl = "https://radio.example.com:8000/live",
                ),
                fallback,
            ),
        )

        assertEquals(
            "not a valid uri",
            ParcelAudioBarLogic.resolveStreamTitle(
                ParcelAudioState(activeMusicUrl = "not a valid uri"),
                fallback,
            ),
        )

        assertEquals(
            fallback,
            ParcelAudioBarLogic.resolveStreamTitle(ParcelAudioState(), fallback),
        )
    }

    @Test
    fun resolveStatusBadgeAndToneCoverAllStreamAndMuteStates() {
        val unmuted = AudioSettings(masterMuted = false, musicOn = true)
        val musicMuted = AudioSettings(masterMuted = false, musicOn = false)
        val masterMuted = AudioSettings(masterMuted = true, musicOn = true)

        assertEquals(
            ParcelAudioBadge.LIVE,
            ParcelAudioBarLogic.resolveStatusBadge(
                ParcelAudioState(activeMusicUrl = "https://stream.test/live", music = StreamStatus.PLAYING),
                unmuted,
            ),
        )
        assertEquals(StatusBadgeTone.POSITIVE, ParcelAudioBarLogic.resolveBadgeTone(ParcelAudioBadge.LIVE, false))

        assertEquals(
            ParcelAudioBadge.BUFFERING,
            ParcelAudioBarLogic.resolveStatusBadge(
                ParcelAudioState(activeMusicUrl = "https://stream.test/live", music = StreamStatus.PREPARING),
                unmuted,
            ),
        )
        assertEquals(StatusBadgeTone.PRIMARY, ParcelAudioBarLogic.resolveBadgeTone(ParcelAudioBadge.BUFFERING, false))

        assertEquals(
            ParcelAudioBadge.PAUSED,
            ParcelAudioBarLogic.resolveStatusBadge(
                ParcelAudioState(activeMusicUrl = "https://stream.test/live", music = StreamStatus.PAUSED),
                unmuted,
            ),
        )
        assertEquals(StatusBadgeTone.NEUTRAL, ParcelAudioBarLogic.resolveBadgeTone(ParcelAudioBadge.PAUSED, false))

        assertEquals(
            ParcelAudioBadge.PAUSED,
            ParcelAudioBarLogic.resolveStatusBadge(
                ParcelAudioState(activeMusicUrl = "https://stream.test/live", meteredPaused = true),
                unmuted,
            ),
        )
        assertEquals(StatusBadgeTone.WARNING, ParcelAudioBarLogic.resolveBadgeTone(ParcelAudioBadge.PAUSED, true))

        assertEquals(
            ParcelAudioBadge.ERROR,
            ParcelAudioBarLogic.resolveStatusBadge(
                ParcelAudioState(activeMusicUrl = "https://stream.test/live", music = StreamStatus.ERROR),
                unmuted,
            ),
        )
        assertEquals(StatusBadgeTone.ERROR, ParcelAudioBarLogic.resolveBadgeTone(ParcelAudioBadge.ERROR, false))

        assertEquals(
            ParcelAudioBadge.STOPPED,
            ParcelAudioBarLogic.resolveStatusBadge(
                ParcelAudioState(music = StreamStatus.IDLE),
                unmuted,
            ),
        )
        assertEquals(
            ParcelAudioBadge.PAUSED,
            ParcelAudioBarLogic.resolveStatusBadge(
                ParcelAudioState(activeMusicUrl = "https://stream.test/live", music = StreamStatus.PLAYING),
                musicMuted,
            ),
        )
        assertEquals(
            ParcelAudioBadge.STOPPED,
            ParcelAudioBarLogic.resolveStatusBadge(
                ParcelAudioState(activeMusicUrl = null, music = StreamStatus.IDLE),
                masterMuted,
            ),
        )
    }

    @Test
    fun resolvePrimaryActionAndEnabledStateFollowPlaybackAndRecoveryRules() {
        val active = AudioSettings(masterMuted = false, musicOn = true)
        val muted = AudioSettings(masterMuted = false, musicOn = false)

        assertFalse(ParcelAudioBarLogic.isPrimaryActionEnabled(ParcelAudioState()))

        val playing = ParcelAudioState(activeMusicUrl = "https://stream.test/live", music = StreamStatus.PLAYING)
        assertTrue(ParcelAudioBarLogic.isPrimaryActionEnabled(playing))
        assertEquals(ParcelAudioPrimaryAction.PAUSE, ParcelAudioBarLogic.resolvePrimaryAction(playing, active))
        assertEquals(ParcelAudioPrimaryAction.PLAY, ParcelAudioBarLogic.resolvePrimaryAction(playing, muted))

        val error = ParcelAudioState(activeMusicUrl = "https://stream.test/live", music = StreamStatus.ERROR)
        assertTrue(ParcelAudioBarLogic.isPrimaryActionEnabled(error))
        assertEquals(ParcelAudioPrimaryAction.RETRY, ParcelAudioBarLogic.resolvePrimaryAction(error, active))

        val metered = ParcelAudioState(activeMusicUrl = "https://stream.test/live", meteredPaused = true)
        assertTrue(ParcelAudioBarLogic.isPrimaryActionEnabled(metered))
        assertEquals(ParcelAudioPrimaryAction.ALLOW_METERED, ParcelAudioBarLogic.resolvePrimaryAction(metered, active))
    }

    @Test
    fun shouldShowParcelAudioBarHidesWhenImeOpenOnConstrainedHeights() {
        val configured = ParcelAudioState(activeMusicUrl = "https://stream.test/live")
        assertTrue(
            ParcelAudioBarLogic.shouldShowParcelAudioBar(
                imeVisible = false,
                availableHeightDp = 500.dp,
                audioState = configured,
            ),
        )
        assertFalse(
            ParcelAudioBarLogic.shouldShowParcelAudioBar(
                imeVisible = true,
                availableHeightDp = 640.dp,
                audioState = configured,
            ),
        )
        assertTrue(
            ParcelAudioBarLogic.shouldShowParcelAudioBar(
                imeVisible = true,
                availableHeightDp = 720.dp,
                audioState = configured,
            ),
        )
    }

    @Test
    fun shouldShowParcelAudioBarHidesWhenNoStreamConfigured() {
        // Declutter slice 1 (#2444): no permanent no-stream music bar.
        assertFalse(ParcelAudioBarLogic.hasConfiguredStream(ParcelAudioState()))
        assertFalse(
            ParcelAudioBarLogic.shouldShowParcelAudioBar(
                imeVisible = false,
                availableHeightDp = 900.dp,
                audioState = ParcelAudioState(),
            ),
        )
        assertTrue(
            ParcelAudioBarLogic.hasConfiguredStream(
                ParcelAudioState(musicUrl = "https://stream.test/parcel"),
            ),
        )
        assertTrue(
            ParcelAudioBarLogic.hasConfiguredStream(
                ParcelAudioState(customMusicUrl = "https://stream.test/custom"),
            ),
        )
        assertTrue(
            ParcelAudioBarLogic.hasConfiguredStream(
                ParcelAudioState(music = StreamStatus.ERROR),
            ),
        )
        assertTrue(
            ParcelAudioBarLogic.hasConfiguredStream(
                ParcelAudioState(meteredPaused = true),
            ),
        )
        assertTrue(
            ParcelAudioBarLogic.hasConfiguredStream(
                ParcelAudioState(music = StreamStatus.PLAYING),
            ),
        )
    }

    @Test
    fun volumePercentClampsAndRounds() {
        assertEquals(0, ParcelAudioBarLogic.volumePercent(-0.2f))
        assertEquals(60, ParcelAudioBarLogic.volumePercent(0.6f))
        assertEquals(100, ParcelAudioBarLogic.volumePercent(1.4f))
    }
}
