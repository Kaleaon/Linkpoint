package app.linkpoint.viewer.audio

import android.content.Context
import android.media.AudioManager
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.viewer.MemoryBudgetProfile
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.media.ActiveExoPlayerRegistry
import app.linkpoint.viewer.media.MediaPlayerFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class ParcelAudioCacheResetTest {

    private class FakeFocusBridge : AppAudioFocusCoordinator.FocusBridge {
        var voiceRequestCount: Int = 0
        var voiceAbandonCount: Int = 0
        var ringtoneRequestCount: Int = 0
        var ringtoneAbandonCount: Int = 0
        var mediaRequestCount: Int = 0
        var mediaAbandonCount: Int = 0
        var nextMediaResult: Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        var nextVoiceResult: Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        var nextRingtoneResult: Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        val activeMediaTokens = LinkedHashMap<Long, (Int) -> Unit>()
        val activeVoiceTokens = LinkedHashMap<Long, (Int) -> Unit>()
        val activeRingtoneTokens = LinkedHashMap<Long, (Int) -> Unit>()

        override fun requestVoiceFocus(
            token: Long,
            onFocusChange: (Int) -> Unit,
        ): Int {
            voiceRequestCount++
            if (nextVoiceResult == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                val _ = activeVoiceTokens.put(token, onFocusChange)
            }
            return nextVoiceResult
        }

        override fun abandonVoiceFocus(token: Long) {
            if (activeVoiceTokens.remove(token) != null) {
                voiceAbandonCount++
            }
        }

        override fun requestRingtoneFocus(
            token: Long,
            onFocusChange: (Int) -> Unit,
        ): Int {
            ringtoneRequestCount++
            if (nextRingtoneResult == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                val _ = activeRingtoneTokens.put(token, onFocusChange)
            }
            return nextRingtoneResult
        }

        override fun abandonRingtoneFocus(token: Long) {
            if (activeRingtoneTokens.remove(token) != null) {
                ringtoneAbandonCount++
            }
        }

        override fun requestMediaFocus(
            token: Long,
            onFocusChange: (Int) -> Unit,
        ): Int {
            mediaRequestCount++
            if (nextMediaResult == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                val _ = activeMediaTokens.put(token, onFocusChange)
            }
            return nextMediaResult
        }

        override fun abandonMediaFocus(token: Long) {
            if (activeMediaTokens.remove(token) != null) {
                mediaAbandonCount++
            }
        }
    }

    private fun testMediaPlayerFactory(): MediaPlayerFactory = MediaPlayerFactory(
        deviceTierProvider = { DeviceTier.STANDARD },
        memoryBudgetProvider = {
            MemoryBudgetProfile.forDevice(512L * 1024L * 1024L, 6L * 1024L * 1024L * 1024L)
        },
        registry = ActiveExoPlayerRegistry(),
    )

    private data class ParcelHarness(
        val player: ParcelAudioPlayer,
        val coordinator: AppAudioFocusCoordinator,
        val bridge: FakeFocusBridge,
        val mainScheduler: TestCoroutineScheduler,
        val scope: CoroutineScope,
    ) {
        fun drainMain() {
            mainScheduler.runCurrent()
        }

        fun close() {
            player.release()
            scope.cancel()
        }
    }

    private fun createParcelHarness(
        musicVolume: Float = 0.8f,
        mediaVolume: Float = 0.6f,
        customMusicUrl: String = "https://radio.example/live.mp3",
    ): ParcelHarness {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = Prefs(context)
        prefs.customMusicUrl = customMusicUrl
        val mainScheduler = TestCoroutineScheduler()
        val mainDispatcher = StandardTestDispatcher(mainScheduler)
        val ioDispatcher = StandardTestDispatcher(TestCoroutineScheduler())
        val scope = CoroutineScope(SupervisorJob() + mainDispatcher)
        val session = ViewerSession(UrlConnectionHttp(), scope)
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)
        val settings = MutableStateFlow(
            AudioSettings(
                masterMuted = false,
                masterVolume = 1.0f,
                musicOn = true,
                musicVolume = musicVolume,
                mediaOn = true,
                mediaVolume = mediaVolume,
            ),
        )
        val player = ParcelAudioPlayer(
            context = context,
            session = session,
            prefs = prefs,
            scope = scope,
            settings = settings,
            audioFocusCoordinator = coordinator,
            mediaPlayerFactory = testMediaPlayerFactory(),
            ioDispatcher = ioDispatcher,
            mainDispatcher = mainDispatcher,
        )
        return ParcelHarness(
            player = player,
            coordinator = coordinator,
            bridge = bridge,
            mainScheduler = mainScheduler,
            scope = scope,
        )
    }

    @Test
    fun streamPlayerReleaseForCacheResetPreservesUrlAndAllowsReconnect() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val ioDispatcher = StandardTestDispatcher(TestCoroutineScheduler())
        val mainDispatcher = StandardTestDispatcher(TestCoroutineScheduler())
        val scope = CoroutineScope(SupervisorJob() + mainDispatcher)
        val statuses = mutableListOf<StreamStatus>()
        try {
            val stream = StreamPlayer(
                context = context,
                scope = scope,
                mediaPlayerFactory = testMediaPlayerFactory(),
                ioDispatcher = ioDispatcher,
                mainDispatcher = mainDispatcher,
            ) { status, _, _ ->
                val _ = statuses.add(status)
            }

            stream.update(
                url = "https://radio.example/stream.mp3",
                play = true,
                loop = true,
                volume = 0.75f,
            )
            assertTrue(stream.canReconnect)
            assertEquals(0.75f, stream.volume, 0.0001f)
            assertEquals(listOf(StreamStatus.IDLE, StreamStatus.PREPARING), statuses)

            stream.releaseForCacheReset()
            assertTrue("releaseForCacheReset must keep canReconnect true", stream.canReconnect)
            assertEquals(0.75f, stream.volume, 0.0001f)
            assertEquals(listOf(StreamStatus.IDLE, StreamStatus.PREPARING, StreamStatus.IDLE), statuses)

            stream.reconnect()
            assertEquals(
                listOf(StreamStatus.IDLE, StreamStatus.PREPARING, StreamStatus.IDLE, StreamStatus.PREPARING),
                statuses,
            )

            // Explicit release clears requestedUrl so reconnect is a no-op.
            stream.release()
            assertFalse("release must clear requestedUrl", stream.canReconnect)
            val statusCountAfterRelease = statuses.size
            stream.reconnect()
            assertEquals(statusCountAfterRelease, statuses.size)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun streamPlayerPausedStreamStaysStoppedAcrossCacheResetAndReconnect() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val ioDispatcher = StandardTestDispatcher(TestCoroutineScheduler())
        val mainDispatcher = StandardTestDispatcher(TestCoroutineScheduler())
        val scope = CoroutineScope(SupervisorJob() + mainDispatcher)
        val statuses = mutableListOf<StreamStatus>()
        try {
            val stream = StreamPlayer(
                context = context,
                scope = scope,
                mediaPlayerFactory = testMediaPlayerFactory(),
                ioDispatcher = ioDispatcher,
                mainDispatcher = mainDispatcher,
            ) { status, _, _ ->
                val _ = statuses.add(status)
            }

            stream.update(
                url = "https://radio.example/stream.mp3",
                play = false,
                loop = true,
                volume = 0.5f,
            )
            assertFalse(stream.canReconnect)
            assertEquals(listOf(StreamStatus.IDLE, StreamStatus.PAUSED), statuses)

            stream.releaseForCacheReset()
            assertFalse(stream.canReconnect)
            assertEquals(listOf(StreamStatus.IDLE, StreamStatus.PAUSED, StreamStatus.IDLE), statuses)

            stream.reconnect()
            assertEquals(listOf(StreamStatus.IDLE, StreamStatus.PAUSED, StreamStatus.IDLE), statuses)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun parcelAudioCacheResetRestoresFocusAndRestartsActiveStream() {
        val harness = createParcelHarness(musicVolume = 0.8f)
        try {
            harness.drainMain()
            assertEquals(StreamStatus.PREPARING, harness.player.state.value.music)
            assertTrue(harness.player.music.canReconnect)
            assertEquals(1, harness.bridge.mediaRequestCount)
            assertEquals(1, harness.bridge.activeMediaTokens.size)

            harness.player.releaseActivePlayersForCacheReset()
            harness.drainMain()
            assertEquals(StreamStatus.IDLE, harness.player.state.value.music)
            assertTrue(harness.player.music.canReconnect)
            assertEquals(1, harness.bridge.mediaAbandonCount)
            assertTrue(harness.bridge.activeMediaTokens.isEmpty())

            harness.player.reconnectActiveStreams()
            harness.drainMain()
            assertEquals(2, harness.bridge.mediaRequestCount)
            assertEquals(1, harness.bridge.activeMediaTokens.size)
            assertEquals(0.8f, harness.player.music.volume, 0.0001f)
            assertEquals(StreamStatus.PREPARING, harness.player.state.value.music)
        } finally {
            harness.close()
        }
    }

    @Test
    fun parcelAudioPausedStreamDoesNotAcquireFocusOrRestartOnReconnect() {
        val harness = createParcelHarness(musicVolume = 0.8f)
        try {
            harness.drainMain()
            assertEquals(1, harness.bridge.mediaRequestCount)

            harness.player.pauseFromMediaControls()
            harness.drainMain()
            assertFalse(harness.player.music.canReconnect)
            assertTrue(harness.bridge.activeMediaTokens.isEmpty())

            harness.player.releaseActivePlayersForCacheReset()
            harness.drainMain()
            val requestsBeforeReconnect = harness.bridge.mediaRequestCount

            harness.player.reconnectActiveStreams()
            harness.drainMain()
            assertEquals(requestsBeforeReconnect, harness.bridge.mediaRequestCount)
            assertTrue(harness.bridge.activeMediaTokens.isEmpty())
            assertEquals(StreamStatus.IDLE, harness.player.state.value.music)
        } finally {
            harness.close()
        }
    }

    @Test
    fun parcelAudioSkipsReconnectWhenFocusIsPausedByExternalApp() {
        val harness = createParcelHarness(musicVolume = 0.8f)
        try {
            harness.drainMain()
            assertEquals(StreamStatus.PREPARING, harness.player.state.value.music)
            assertTrue(harness.player.music.canReconnect)

            harness.player.releaseActivePlayersForCacheReset()
            harness.drainMain()
            assertEquals(StreamStatus.IDLE, harness.player.state.value.music)

            // Simulate an external app holding exclusive audio focus so request is denied -> PAUSED.
            harness.bridge.nextMediaResult = AudioManager.AUDIOFOCUS_REQUEST_FAILED
            harness.player.reconnectActiveStreams()
            harness.drainMain()

            assertEquals(MediaFocusState.PAUSED, harness.coordinator.mediaFocusState.value)
            assertEquals(StreamStatus.IDLE, harness.player.state.value.music)
            assertTrue(harness.bridge.activeMediaTokens.isEmpty())
        } finally {
            harness.close()
        }
    }

    @Test
    fun parcelAudioReconnectsAtDuckedVolumeWhenVoiceHoldsFocus() {
        val harness = createParcelHarness(musicVolume = 0.8f, mediaVolume = 0.6f)
        try {
            harness.drainMain()
            assertEquals(0.8f, harness.player.music.volume, 0.0001f)

            // Voice becomes active before cache reset, moving media focus to DUCKED.
            val voiceFocusResult = harness.coordinator.requestVoiceFocus(owner = Any()) { }
            assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, voiceFocusResult)
            harness.drainMain()
            assertEquals(MediaFocusState.DUCKED, harness.coordinator.mediaFocusState.value)

            // Release for cache reset: even though coordinator resets state while media is unwanted,
            // ParcelAudioPlayer must stay suspended until reconnectActiveStreams().
            harness.player.releaseActivePlayersForCacheReset()
            harness.drainMain()
            assertEquals(StreamStatus.IDLE, harness.player.state.value.music)
            assertTrue(harness.player.music.canReconnect)

            // Reconnect while voice still holds focus -> restores DUCKED focus and applies ducked volume.
            harness.player.reconnectActiveStreams()
            harness.drainMain()
            assertEquals(MediaFocusState.DUCKED, harness.coordinator.mediaFocusState.value)
            assertEquals(
                0.8f * AppAudioFocusCoordinator.DUCK_VOLUME_MULTIPLIER,
                harness.player.music.volume,
                0.0001f,
            )
            assertEquals(
                0.6f * AppAudioFocusCoordinator.DUCK_VOLUME_MULTIPLIER,
                harness.player.media.volume,
                0.0001f,
            )
            assertEquals(StreamStatus.PREPARING, harness.player.state.value.music)
        } finally {
            harness.close()
        }
    }

    @Test
    fun parcelAudioExplicitReleaseClearsUrlsSoFutureReconnectDoesNotRestart() {
        val harness = createParcelHarness(musicVolume = 0.8f)
        try {
            harness.drainMain()
            assertTrue(harness.player.music.canReconnect)

            harness.player.release()
            harness.drainMain()
            assertFalse(harness.player.music.canReconnect)
            assertEquals(StreamStatus.IDLE, harness.player.state.value.music)
            val requestsBeforeReconnect = harness.bridge.mediaRequestCount

            harness.player.reconnectActiveStreams()
            harness.drainMain()
            assertEquals(requestsBeforeReconnect, harness.bridge.mediaRequestCount)
            assertEquals(StreamStatus.IDLE, harness.player.state.value.music)
        } finally {
            harness.close()
        }
    }
}
