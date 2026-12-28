package app.linkpoint.viewer.ui

import android.Manifest
import android.app.Application
import android.media.AudioManager
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.audio.AppAudioFocusCoordinator
import app.linkpoint.viewer.audio.MediaFocusState
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class MicSoundRecorderDialogComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
    }

    private class TestLifecycleOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply {
            currentState = Lifecycle.State.RESUMED
        }

        override val lifecycle: Lifecycle
            get() = registry
    }

    private class FakeFocusBridge : AppAudioFocusCoordinator.FocusBridge {
        var micCaptureRequestCount = 0
        var micCaptureAbandonCount = 0
        var tonePreviewRequestCount = 0
        var tonePreviewAbandonCount = 0
        var mediaRequestCount = 0
        var mediaAbandonCount = 0
        val activeMicCaptureTokens = LinkedHashMap<Long, (Int) -> Unit>()
        val activeTonePreviewTokens = LinkedHashMap<Long, (Int) -> Unit>()
        val activeMediaTokens = LinkedHashMap<Long, (Int) -> Unit>()

        override fun requestVoiceFocus(
            token: Long,
            onFocusChange: (Int) -> Unit,
        ): Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED

        override fun abandonVoiceFocus(token: Long) = Unit

        override fun requestMicCaptureFocus(
            token: Long,
            onFocusChange: (Int) -> Unit,
        ): Int {
            micCaptureRequestCount++
            val _ = activeMicCaptureTokens.put(token, onFocusChange)
            return AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }

        override fun abandonMicCaptureFocus(token: Long) {
            if (activeMicCaptureTokens.remove(token) != null) {
                micCaptureAbandonCount++
            }
        }

        override fun requestTonePreviewFocus(
            token: Long,
            onFocusChange: (Int) -> Unit,
        ): Int {
            tonePreviewRequestCount++
            val _ = activeTonePreviewTokens.put(token, onFocusChange)
            return AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }

        override fun abandonTonePreviewFocus(token: Long) {
            if (activeTonePreviewTokens.remove(token) != null) {
                tonePreviewAbandonCount++
            }
        }

        override fun requestMediaFocus(
            token: Long,
            onFocusChange: (Int) -> Unit,
        ): Int {
            mediaRequestCount++
            val _ = activeMediaTokens.put(token, onFocusChange)
            return AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }

        override fun abandonMediaFocus(token: Long) {
            if (activeMediaTokens.remove(token) != null) {
                mediaAbandonCount++
            }
        }

        fun dispatchMicCaptureFocusChange(change: Int) {
            activeMicCaptureTokens.values.lastOrNull()?.invoke(change)
        }

        fun dispatchTonePreviewFocusChange(change: Int) {
            activeTonePreviewTokens.values.lastOrNull()?.invoke(change)
        }
    }

    private class BlockingFakeRecorder : MicCaptureAudioHandle {
        val firstChunkCaptured = CountDownLatch(1)
        val stopLatch = CountDownLatch(1)
        val stopped = AtomicBoolean(false)
        val released = AtomicBoolean(false)
        private val readCount = AtomicInteger(0)

        override fun startRecording() = Unit

        override fun read(
            buffer: ShortArray,
            offsetInShorts: Int,
            sizeInShorts: Int,
        ): Int {
            if (stopped.get()) return 0
            val call = readCount.incrementAndGet()
            if (call == 1) {
                val count = minOf(sizeInShorts, 1024)
                for (i in 0 until count) {
                    buffer[offsetInShorts + i] = ((i % 32) * 500).toShort()
                }
                firstChunkCaptured.countDown()
                return count
            }
            val _ = stopLatch.await(5, TimeUnit.SECONDS)
            return 0
        }

        override fun stop() {
            stopped.set(true)
            stopLatch.countDown()
        }

        override fun release() {
            released.set(true)
        }
    }

    private class BlockingFakePlayer : MicPlaybackAudioHandle {
        val playStarted = CountDownLatch(1)
        val stopLatch = CountDownLatch(1)
        val stopped = AtomicBoolean(false)
        val released = AtomicBoolean(false)

        override fun play() {
            playStarted.countDown()
        }

        override fun write(
            audioData: ShortArray,
            offsetInShorts: Int,
            sizeInShorts: Int,
        ): Int {
            if (stopped.get()) return 0
            val _ = stopLatch.await(5, TimeUnit.SECONDS)
            return 0
        }

        override fun stop() {
            stopped.set(true)
            stopLatch.countDown()
        }

        override fun release() {
            released.set(true)
        }
    }

    @Test
    fun onPauseStopsCaptureReleasesFocusAndPreservesCapturedPcm() {
        val lifecycleOwner = TestLifecycleOwner()
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)
        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))

        val fakeRecorder = BlockingFakeRecorder()
        val fakePlayer = BlockingFakePlayer()
        val factory = object : MicRecorderAudioFactory {
            override fun createRecorder(sampleRateHz: Int): MicCaptureAudioHandle = fakeRecorder
            override fun createPlayer(sampleRateHz: Int): MicPlaybackAudioHandle = fakePlayer
        }

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                MicSoundRecorderDialog(
                    onRecorded = { _, _ -> },
                    onDismiss = {},
                    audioFocusCoordinator = coordinator,
                    audioFactory = factory,
                    ioDispatcher = Dispatchers.IO,
                )
            }
        }

        val _ = composeRule.onNodeWithTag("mic_record_start_btn").performClick()
        assertTrue("Expected first PCM chunk to be captured", fakeRecorder.firstChunkCaptured.await(5, TimeUnit.SECONDS))
        assertTrue(coordinator.isMicCaptureFocusActive)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)

        // Backgrounding via ON_PAUSE stops capture, releases focus, and preserves already-captured PCM.
        composeRule.runOnUiThread {
            lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            shadowOf(Looper.getMainLooper()).idle()
            fakeRecorder.released.get() && !coordinator.isMicCaptureFocusActive
        }
        composeRule.waitForIdle()

        assertTrue(fakeRecorder.stopped.get())
        assertTrue(fakeRecorder.released.get())
        assertEquals(1, bridge.micCaptureAbandonCount)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
        // Already-captured PCM is preserved so Use Recording & Play Preview are available.
        val _ = composeRule.onNodeWithTag("mic_record_use_btn").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("mic_record_play_btn").assertIsDisplayed()

        // Resume, start preview playback, then pause -> stops playback and releases tone preview focus.
        composeRule.runOnUiThread {
            lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        val _ = composeRule.onNodeWithTag("mic_record_play_btn").performClick()
        assertTrue("Expected preview playback to start", fakePlayer.playStarted.await(5, TimeUnit.SECONDS))
        assertTrue(coordinator.isTonePreviewFocusActive)

        composeRule.runOnUiThread {
            lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            shadowOf(Looper.getMainLooper()).idle()
            fakePlayer.released.get() && !coordinator.isTonePreviewFocusActive
        }
        composeRule.waitForIdle()
        assertTrue(fakePlayer.stopped.get())
        assertEquals(1, bridge.tonePreviewAbandonCount)
    }

    @Test
    fun externalAudioFocusLossStopsCapturePreservesPcmAndNeverRestoresParcelMedia() {
        val lifecycleOwner = TestLifecycleOwner()
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)
        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))

        val fakeRecorder = BlockingFakeRecorder()
        val factory = object : MicRecorderAudioFactory {
            override fun createRecorder(sampleRateHz: Int): MicCaptureAudioHandle = fakeRecorder
            override fun createPlayer(sampleRateHz: Int): MicPlaybackAudioHandle = BlockingFakePlayer()
        }

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                MicSoundRecorderDialog(
                    onRecorded = { _, _ -> },
                    onDismiss = {},
                    audioFocusCoordinator = coordinator,
                    audioFactory = factory,
                    ioDispatcher = Dispatchers.IO,
                )
            }
        }

        val _ = composeRule.onNodeWithTag("mic_record_start_btn").performClick()
        assertTrue(fakeRecorder.firstChunkCaptured.await(5, TimeUnit.SECONDS))
        assertTrue(coordinator.isMicCaptureFocusActive)

        // Simulate external permanent AUDIOFOCUS_LOSS.
        bridge.dispatchMicCaptureFocusChange(AudioManager.AUDIOFOCUS_LOSS)

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            shadowOf(Looper.getMainLooper()).idle()
            fakeRecorder.released.get() && !coordinator.isMicCaptureFocusActive
        }
        composeRule.waitForIdle()

        // Parcel media must remain PAUSED and NOT re-requested after external AUDIOFOCUS_LOSS.
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertFalse(coordinator.isMediaFocusHeld)
        assertEquals(1, bridge.mediaRequestCount)
        // Captured PCM is preserved cleanly.
        val _ = composeRule.onNodeWithTag("mic_record_use_btn").assertIsDisplayed()
    }

    @Test
    fun securityExceptionDuringRecorderCreationMapsToPermissionDeniedAndReleasesFocus() {
        val lifecycleOwner = TestLifecycleOwner()
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)
        val factory = object : MicRecorderAudioFactory {
            override fun createRecorder(sampleRateHz: Int): MicCaptureAudioHandle = throw SecurityException("Revoked RECORD_AUDIO")

            override fun createPlayer(sampleRateHz: Int): MicPlaybackAudioHandle = BlockingFakePlayer()
        }

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                MicSoundRecorderDialog(
                    onRecorded = { _, _ -> },
                    onDismiss = {},
                    audioFocusCoordinator = coordinator,
                    audioFactory = factory,
                    ioDispatcher = Dispatchers.IO,
                )
            }
        }

        val _ = composeRule.onNodeWithTag("mic_record_start_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            bridge.micCaptureAbandonCount == 1
        }
        composeRule.waitForIdle()

        assertFalse(coordinator.isMicCaptureFocusActive)
        val _ = composeRule.onNodeWithTag("mic_record_error")
            .assertIsDisplayed()
            .assertTextEquals(app.getString(R.string.upload_mic_permission_denied))
    }

    @Test
    fun illegalArgumentExceptionDuringRecorderCreationMapsToMicUnavailableAndReleasesFocus() {
        val lifecycleOwner = TestLifecycleOwner()
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)
        val factory = object : MicRecorderAudioFactory {
            override fun createRecorder(sampleRateHz: Int): MicCaptureAudioHandle = throw IllegalArgumentException("Unsupported audio config")

            override fun createPlayer(sampleRateHz: Int): MicPlaybackAudioHandle = BlockingFakePlayer()
        }

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                MicSoundRecorderDialog(
                    onRecorded = { _, _ -> },
                    onDismiss = {},
                    audioFocusCoordinator = coordinator,
                    audioFactory = factory,
                    ioDispatcher = Dispatchers.IO,
                )
            }
        }

        val _ = composeRule.onNodeWithTag("mic_record_start_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            bridge.micCaptureAbandonCount == 1
        }
        composeRule.waitForIdle()

        assertFalse(coordinator.isMicCaptureFocusActive)
        val _ = composeRule.onNodeWithTag("mic_record_error")
            .assertIsDisplayed()
            .assertTextEquals(app.getString(R.string.upload_mic_unavailable))
    }

    @Test
    fun playbackUnsupportedOperationAndIllegalStateSurfaceMicUnavailableAndReleaseFocus() {
        val lifecycleOwner = TestLifecycleOwner()
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)
        val fakeRecorder = BlockingFakeRecorder()
        val playbackAttempt = AtomicInteger(0)
        val failingPlayTrackReleased = AtomicBoolean(false)

        val factory = object : MicRecorderAudioFactory {
            override fun createRecorder(sampleRateHz: Int): MicCaptureAudioHandle = fakeRecorder

            override fun createPlayer(sampleRateHz: Int): MicPlaybackAudioHandle = if (playbackAttempt.incrementAndGet() == 1) {
                throw UnsupportedOperationException("AudioTrack.Builder.build() failed")
            } else {
                object : MicPlaybackAudioHandle {
                    override fun play(): Unit = throw IllegalStateException("AudioTrack.play() uninitialized")

                    override fun write(
                        audioData: ShortArray,
                        offsetInShorts: Int,
                        sizeInShorts: Int,
                    ): Int = 0

                    override fun stop() = Unit

                    override fun release() {
                        failingPlayTrackReleased.set(true)
                    }
                }
            }
        }

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                MicSoundRecorderDialog(
                    onRecorded = { _, _ -> },
                    onDismiss = {},
                    audioFocusCoordinator = coordinator,
                    audioFactory = factory,
                    ioDispatcher = Dispatchers.IO,
                )
            }
        }

        // Record a short clip so Play Preview becomes available.
        val _ = composeRule.onNodeWithTag("mic_record_start_btn").performClick()
        assertTrue(fakeRecorder.firstChunkCaptured.await(5, TimeUnit.SECONDS))
        val _ = composeRule.onNodeWithTag("mic_record_stop_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            fakeRecorder.released.get() && !coordinator.isMicCaptureFocusActive
        }
        composeRule.waitForIdle()

        // First playback attempt: UnsupportedOperationException from AudioTrack.Builder.build().
        val _ = composeRule.onNodeWithTag("mic_record_play_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            bridge.tonePreviewAbandonCount == 1
        }
        composeRule.waitForIdle()
        assertFalse(coordinator.isTonePreviewFocusActive)
        val _ = composeRule.onNodeWithTag("mic_record_error")
            .assertIsDisplayed()
            .assertTextEquals(app.getString(R.string.upload_mic_unavailable))

        // Second playback attempt: IllegalStateException from track.play() still releases handle & focus.
        val _ = composeRule.onNodeWithTag("mic_record_play_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            bridge.tonePreviewAbandonCount == 2 && failingPlayTrackReleased.get()
        }
        composeRule.waitForIdle()
        assertFalse(coordinator.isTonePreviewFocusActive)
        assertTrue(failingPlayTrackReleased.get())
        val _ = composeRule.onNodeWithTag("mic_record_error")
            .assertIsDisplayed()
            .assertTextEquals(app.getString(R.string.upload_mic_unavailable))
    }

    @Test
    fun externalAudioFocusLossDuringPreviewStopsPlaybackAndNeverRestoresParcelMedia() {
        val lifecycleOwner = TestLifecycleOwner()
        val bridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(bridge)
        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))

        val fakeRecorder = BlockingFakeRecorder()
        val fakePlayer = BlockingFakePlayer()
        val factory = object : MicRecorderAudioFactory {
            override fun createRecorder(sampleRateHz: Int): MicCaptureAudioHandle = fakeRecorder
            override fun createPlayer(sampleRateHz: Int): MicPlaybackAudioHandle = fakePlayer
        }

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                MicSoundRecorderDialog(
                    onRecorded = { _, _ -> },
                    onDismiss = {},
                    audioFocusCoordinator = coordinator,
                    audioFactory = factory,
                    ioDispatcher = Dispatchers.IO,
                )
            }
        }

        // Capture a short clip and stop normally so parcel media restores.
        val _ = composeRule.onNodeWithTag("mic_record_start_btn").performClick()
        assertTrue(fakeRecorder.firstChunkCaptured.await(5, TimeUnit.SECONDS))
        val _ = composeRule.onNodeWithTag("mic_record_stop_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            fakeRecorder.released.get() && coordinator.isMediaFocusHeld
        }
        composeRule.waitForIdle()
        val mediaRequestsBeforePreview = bridge.mediaRequestCount

        // Start playback preview, then lose focus permanently.
        val _ = composeRule.onNodeWithTag("mic_record_play_btn").performClick()
        assertTrue(fakePlayer.playStarted.await(5, TimeUnit.SECONDS))
        assertTrue(coordinator.isTonePreviewFocusActive)

        bridge.dispatchTonePreviewFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            shadowOf(Looper.getMainLooper()).idle()
            fakePlayer.released.get() && !coordinator.isTonePreviewFocusActive
        }
        composeRule.waitForIdle()

        assertTrue(fakePlayer.stopped.get())
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertFalse(coordinator.isMediaFocusHeld)
        assertEquals(mediaRequestsBeforePreview, bridge.mediaRequestCount)
    }
}
