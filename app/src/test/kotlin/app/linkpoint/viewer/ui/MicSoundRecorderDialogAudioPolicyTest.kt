package app.linkpoint.viewer.ui

import android.Manifest
import android.app.NotificationManager
import android.media.AudioManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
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
import app.linkpoint.viewer.audio.SystemAudioPolicyGate
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.LocalUiAudioFeedback
import app.linkpoint.viewer.ui.components.UiInteractionSound
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp", application = TestLinkpointApp::class)
class MicSoundRecorderDialogAudioPolicyTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: TestLinkpointApp

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
    }

    private class FakePolicyBridge : SystemAudioPolicyGate.PolicyBridge {
        var currentAudioMode: Int = AudioManager.MODE_NORMAL
        var currentRingerMode: Int = AudioManager.RINGER_MODE_NORMAL
        var interruptionFilter: Int = NotificationManager.INTERRUPTION_FILTER_ALL
        var soundEffectsEnabled: Boolean = true

        override fun getAudioMode(): Int = currentAudioMode

        override fun getRingerMode(): Int = currentRingerMode

        override fun getCurrentInterruptionFilter(): Int = interruptionFilter

        override fun isSoundEffectsEnabled(): Boolean = soundEffectsEnabled
    }

    private class FakeFocusBridge : AppAudioFocusCoordinator.FocusBridge {
        val micCaptureRequestCount = AtomicInteger(0)
        val micCaptureAbandonCount = AtomicInteger(0)
        val tonePreviewRequestCount = AtomicInteger(0)
        val tonePreviewAbandonCount = AtomicInteger(0)

        @Volatile
        var nextMicCaptureResult: Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED

        @Volatile
        var nextTonePreviewResult: Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED

        private val activeMicCaptureListeners = LinkedHashMap<Long, (Int) -> Unit>()
        private val activeTonePreviewListeners = LinkedHashMap<Long, (Int) -> Unit>()
        private val activeMediaTokens = LinkedHashSet<Long>()

        override fun requestVoiceFocus(token: Long, onFocusChange: (Int) -> Unit): Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED

        override fun abandonVoiceFocus(token: Long) = Unit

        override fun requestRingtoneFocus(token: Long, onFocusChange: (Int) -> Unit): Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED

        override fun abandonRingtoneFocus(token: Long) = Unit

        @Synchronized
        override fun requestMicCaptureFocus(token: Long, onFocusChange: (Int) -> Unit): Int {
            val _ = micCaptureRequestCount.incrementAndGet()
            if (nextMicCaptureResult == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                val _ = activeMicCaptureListeners.put(token, onFocusChange)
            }
            return nextMicCaptureResult
        }

        @Synchronized
        override fun abandonMicCaptureFocus(token: Long) {
            if (activeMicCaptureListeners.remove(token) != null) {
                val _ = micCaptureAbandonCount.incrementAndGet()
            }
        }

        @Synchronized
        override fun requestTonePreviewFocus(token: Long, onFocusChange: (Int) -> Unit): Int {
            val _ = tonePreviewRequestCount.incrementAndGet()
            if (nextTonePreviewResult == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                val _ = activeTonePreviewListeners.put(token, onFocusChange)
            }
            return nextTonePreviewResult
        }

        @Synchronized
        override fun abandonTonePreviewFocus(token: Long) {
            if (activeTonePreviewListeners.remove(token) != null) {
                val _ = tonePreviewAbandonCount.incrementAndGet()
            }
        }

        @Synchronized
        override fun requestMediaFocus(token: Long, onFocusChange: (Int) -> Unit): Int {
            val _ = activeMediaTokens.add(token)
            return AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }

        @Synchronized
        override fun abandonMediaFocus(token: Long) {
            val _ = activeMediaTokens.remove(token)
        }

        fun dispatchMicCaptureFocusLoss(change: Int) {
            val listener = synchronized(this) { activeMicCaptureListeners.values.lastOrNull() }
            listener?.invoke(change)
        }

        fun dispatchTonePreviewFocusLoss(change: Int) {
            val listener = synchronized(this) { activeTonePreviewListeners.values.lastOrNull() }
            listener?.invoke(change)
        }
    }

    private class FakeAudioRecordHandle(
        private val holdUntilStopped: Boolean = true,
    ) : MicCaptureAudioHandle {
        val started = AtomicBoolean(false)
        val stopped = AtomicBoolean(false)
        val released = AtomicBoolean(false)
        val firstChunkRead = CountDownLatch(1)
        val releasedLatch = CountDownLatch(1)
        private val readCount = AtomicInteger(0)
        private val releaseWaitLatch = CountDownLatch(1)

        override fun startRecording() {
            started.set(true)
        }

        override fun read(buffer: ShortArray, offsetInShorts: Int, sizeInShorts: Int): Int {
            val idx = readCount.getAndIncrement()
            if (idx == 0) {
                val count = minOf(512, sizeInShorts)
                for (i in 0 until count) {
                    buffer[offsetInShorts + i] = ((i % 64) * 200).toShort()
                }
                firstChunkRead.countDown()
                return count
            }
            if (!holdUntilStopped) {
                return -1
            }
            val _ = releaseWaitLatch.await(10, TimeUnit.MILLISECONDS)
            return 0
        }

        override fun stop() {
            stopped.set(true)
            releaseWaitLatch.countDown()
        }

        override fun release() {
            released.set(true)
            releaseWaitLatch.countDown()
            releasedLatch.countDown()
        }
    }

    private class FakeAudioTrackHandle(
        override val isInitialized: Boolean = true,
        private val throwOnPlay: Exception? = null,
        private val holdPlayback: Boolean = false,
    ) : MicPlaybackAudioHandle {
        val played = AtomicBoolean(false)
        val stopped = AtomicBoolean(false)
        val released = AtomicBoolean(false)
        val enteredPlayLatch = CountDownLatch(1)
        val releasedLatch = CountDownLatch(1)
        private val releaseWaitLatch = CountDownLatch(1)

        override fun play() {
            enteredPlayLatch.countDown()
            throwOnPlay?.let { throw it }
            played.set(true)
        }

        override fun write(audioData: ShortArray, offsetInShorts: Int, sizeInShorts: Int): Int {
            if (holdPlayback) {
                val _ = releaseWaitLatch.await(10, TimeUnit.MILLISECONDS)
                return minOf(1, sizeInShorts)
            }
            return sizeInShorts
        }

        override fun stop() {
            stopped.set(true)
            releaseWaitLatch.countDown()
        }

        override fun release() {
            released.set(true)
            releaseWaitLatch.countDown()
            releasedLatch.countDown()
        }
    }

    private class FakeAudioFactory : MicRecorderAudioFactory {
        val createdRecords = CopyOnWriteArrayList<FakeAudioRecordHandle>()
        val createdTracks = CopyOnWriteArrayList<FakeAudioTrackHandle>()

        @Volatile
        var nextRecordFactory: () -> MicCaptureAudioHandle = { FakeAudioRecordHandle() }

        @Volatile
        var nextTrackFactory: () -> MicPlaybackAudioHandle = { FakeAudioTrackHandle() }

        override fun createRecorder(sampleRateHz: Int): MicCaptureAudioHandle {
            val handle = nextRecordFactory()
            if (handle is FakeAudioRecordHandle) {
                val _ = createdRecords.add(handle)
            }
            return handle
        }

        override fun createPlayer(sampleRateHz: Int): MicPlaybackAudioHandle {
            val handle = nextTrackFactory()
            if (handle is FakeAudioTrackHandle) {
                val _ = createdTracks.add(handle)
            }
            return handle
        }
    }

    private class TestLifecycleOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply {
            currentState = Lifecycle.State.RESUMED
        }

        override val lifecycle: Lifecycle
            get() = registry
    }

    @Test
    fun startRecordingBlockedByVoiceRingingAudioModeAndDeniedFocus() {
        val policyBridge = FakePolicyBridge()
        val policyGate = SystemAudioPolicyGate(policyBridge)
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val factory = FakeAudioFactory()
        var voiceOrRinging = true

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                MicSoundRecorderDialog(
                    host = app.host,
                    onRecorded = { _, _ -> },
                    onDismiss = {},
                    audioFocusCoordinator = coordinator,
                    systemAudioPolicyGate = policyGate,
                    isVoiceOrRingingActive = { voiceOrRinging },
                    audioFactory = factory,
                )
            }
        }
        composeRule.waitForIdle()

        // Active voice/ringing blocks recording before creating AudioRecord or requesting focus
        val _ = composeRule.onNodeWithTag("mic_record_start_btn").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("mic_record_error")
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.inventory_preview_status_voice_or_call_active))
        assertEquals(0, factory.createdRecords.size)
        assertEquals(0, focusBridge.micCaptureRequestCount.get())

        // Non-normal audio mode blocks recording before creating AudioRecord or requesting focus
        voiceOrRinging = false
        policyBridge.currentAudioMode = AudioManager.MODE_IN_COMMUNICATION
        val _ = composeRule.onNodeWithTag("mic_record_start_btn").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("mic_record_error")
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.inventory_preview_status_voice_or_call_active))
        assertEquals(0, factory.createdRecords.size)
        assertEquals(0, focusBridge.micCaptureRequestCount.get())

        // Denied mic capture focus blocks recording before creating AudioRecord
        policyBridge.currentAudioMode = AudioManager.MODE_NORMAL
        focusBridge.nextMicCaptureResult = AudioManager.AUDIOFOCUS_REQUEST_FAILED
        val _ = composeRule.onNodeWithTag("mic_record_start_btn").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("mic_record_error")
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.inventory_preview_status_audio_focus_denied))
        assertEquals(0, factory.createdRecords.size)
        assertEquals(1, focusBridge.micCaptureRequestCount.get())
        assertFalse(coordinator.isMicCaptureFocusActive)
    }

    @Test
    fun startRecordingPausesParcelMediaAndStopsCleanlyOnFocusLoss() {
        val policyBridge = FakePolicyBridge()
        val policyGate = SystemAudioPolicyGate(policyBridge)
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val factory = FakeAudioFactory()

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                MicSoundRecorderDialog(
                    host = app.host,
                    onRecorded = { _, _ -> },
                    onDismiss = {},
                    audioFocusCoordinator = coordinator,
                    systemAudioPolicyGate = policyGate,
                    isVoiceOrRingingActive = { false },
                    audioFactory = factory,
                )
            }
        }
        composeRule.waitForIdle()

        // Start recording -> parcel media pauses while mic capture focus is held
        val _ = composeRule.onNodeWithTag("mic_record_start_btn").performClick()
        // Recorder/player creation runs on the IO dispatcher; waitForIdle does
        // not wait for it, so synchronize on the factory recording the handle.
        composeRule.waitUntil(timeoutMillis = 5_000L) { factory.createdRecords.size >= 1 }
        assertEquals(1, factory.createdRecords.size)
        val firstRecord = factory.createdRecords.first()
        assertTrue(firstRecord.firstChunkRead.await(5, TimeUnit.SECONDS))
        assertTrue(coordinator.isMicCaptureFocusActive)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)

        // AUDIOFOCUS_LOSS stops recording, releases AudioRecord, abandons focus, keeps parcel media paused
        focusBridge.dispatchMicCaptureFocusLoss(AudioManager.AUDIOFOCUS_LOSS)
        assertTrue(firstRecord.releasedLatch.await(5, TimeUnit.SECONDS))
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("mic_record_start_btn").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(firstRecord.stopped.get())
        assertTrue(firstRecord.released.get())
        assertFalse(coordinator.isMicCaptureFocusActive)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)

        // Re-acquire media focus after permanent external loss, start recording again, then test AUDIOFOCUS_LOSS_TRANSIENT
        val _ = coordinator.setMediaPlaybackWanted(false)
        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        val _ = composeRule.onNodeWithTag("mic_record_start_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) { factory.createdRecords.size >= 2 }
        assertEquals(2, factory.createdRecords.size)
        val secondRecord = factory.createdRecords[1]
        assertTrue(secondRecord.firstChunkRead.await(5, TimeUnit.SECONDS))
        assertTrue(coordinator.isMicCaptureFocusActive)

        focusBridge.dispatchMicCaptureFocusLoss(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertTrue(secondRecord.releasedLatch.await(5, TimeUnit.SECONDS))
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("mic_record_start_btn").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(secondRecord.stopped.get())
        assertTrue(secondRecord.released.get())
        assertFalse(coordinator.isMicCaptureFocusActive)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
    }

    @Test
    fun startPlaybackBlockedByVoiceSilentVibrateDndAudioModeAndDeniedFocus() {
        val policyBridge = FakePolicyBridge()
        val policyGate = SystemAudioPolicyGate(policyBridge)
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val factory = FakeAudioFactory()
        var voiceOrRinging = false

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                MicSoundRecorderDialog(
                    host = app.host,
                    onRecorded = { _, _ -> },
                    onDismiss = {},
                    audioFocusCoordinator = coordinator,
                    systemAudioPolicyGate = policyGate,
                    isVoiceOrRingingActive = { voiceOrRinging },
                    audioFactory = factory,
                )
            }
        }
        composeRule.waitForIdle()

        // Capture a clip so Play Preview button appears
        val _ = composeRule.onNodeWithTag("mic_record_start_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) { factory.createdRecords.size >= 1 }
        assertTrue(factory.createdRecords.first().firstChunkRead.await(5, TimeUnit.SECONDS))
        val _ = composeRule.onNodeWithTag("mic_record_stop_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("mic_record_play_btn").fetchSemanticsNodes().isNotEmpty()
        }
        val focusRequestsAfterRecord = focusBridge.tonePreviewRequestCount.get()

        // Active voice/ringing blocks playback
        voiceOrRinging = true
        val _ = composeRule.onNodeWithTag("mic_record_play_btn").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("mic_record_error")
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.inventory_preview_status_voice_or_call_active))
        assertEquals(0, factory.createdTracks.size)
        voiceOrRinging = false

        // Silent mode blocks playback
        policyBridge.currentRingerMode = AudioManager.RINGER_MODE_SILENT
        val _ = composeRule.onNodeWithTag("mic_record_play_btn").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("mic_record_error")
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.inventory_preview_status_system_policy_blocked))
        assertEquals(0, factory.createdTracks.size)

        // Vibrate mode blocks playback
        policyBridge.currentRingerMode = AudioManager.RINGER_MODE_VIBRATE
        val _ = composeRule.onNodeWithTag("mic_record_play_btn").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("mic_record_error")
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.inventory_preview_status_system_policy_blocked))
        assertEquals(0, factory.createdTracks.size)
        policyBridge.currentRingerMode = AudioManager.RINGER_MODE_NORMAL

        // Do Not Disturb blocks playback
        policyBridge.interruptionFilter = NotificationManager.INTERRUPTION_FILTER_NONE
        val _ = composeRule.onNodeWithTag("mic_record_play_btn").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("mic_record_error")
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.inventory_preview_status_system_policy_blocked))
        assertEquals(0, factory.createdTracks.size)
        policyBridge.interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL

        // Non-normal audio mode blocks playback
        policyBridge.currentAudioMode = AudioManager.MODE_IN_CALL
        val _ = composeRule.onNodeWithTag("mic_record_play_btn").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("mic_record_error")
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.inventory_preview_status_voice_or_call_active))
        assertEquals(0, factory.createdTracks.size)
        assertEquals(focusRequestsAfterRecord, focusBridge.tonePreviewRequestCount.get())
        policyBridge.currentAudioMode = AudioManager.MODE_NORMAL

        // Denied focus blocks playback before creating AudioTrack
        focusBridge.nextTonePreviewResult = AudioManager.AUDIOFOCUS_REQUEST_FAILED
        val _ = composeRule.onNodeWithTag("mic_record_play_btn").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("mic_record_error")
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.inventory_preview_status_audio_focus_denied))
        assertEquals(0, factory.createdTracks.size)
        assertEquals(focusRequestsAfterRecord + 1, focusBridge.tonePreviewRequestCount.get())
    }

    @Test
    fun startPlaybackRecoversFromUninitializedAudioTrackAndPlaybackExceptions() {
        val policyBridge = FakePolicyBridge()
        val policyGate = SystemAudioPolicyGate(policyBridge)
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val factory = FakeAudioFactory()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                MicSoundRecorderDialog(
                    host = app.host,
                    onRecorded = { _, _ -> },
                    onDismiss = {},
                    audioFocusCoordinator = coordinator,
                    systemAudioPolicyGate = policyGate,
                    isVoiceOrRingingActive = { false },
                    audioFactory = factory,
                )
            }
        }
        composeRule.waitForIdle()

        // Capture a short clip
        val _ = composeRule.onNodeWithTag("mic_record_start_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) { factory.createdRecords.size >= 1 }
        assertTrue(factory.createdRecords.first().firstChunkRead.await(5, TimeUnit.SECONDS))
        val _ = composeRule.onNodeWithTag("mic_record_stop_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("mic_record_play_btn").fetchSemanticsNodes().isNotEmpty()
        }

        // Case 1: AudioTrack fails STATE_INITIALIZED check
        factory.nextTrackFactory = { FakeAudioTrackHandle(isInitialized = false) }
        val _ = composeRule.onNodeWithTag("mic_record_play_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("mic_record_error").fetchSemanticsNodes().isNotEmpty()
        }
        val uninitTrack = factory.createdTracks.first()
        assertTrue(uninitTrack.releasedLatch.await(5, TimeUnit.SECONDS))
        assertFalse(uninitTrack.played.get())
        assertFalse(uninitTrack.stopped.get())
        assertTrue(uninitTrack.released.get())
        assertFalse(coordinator.isTonePreviewFocusActive)
        val _ = composeRule.onNodeWithTag("mic_record_error")
            .assertTextContains(app.getString(R.string.upload_mic_unavailable))

        // Case 2: AudioTrack.play() throws an exception
        factory.nextTrackFactory = {
            FakeAudioTrackHandle(
                isInitialized = true,
                throwOnPlay = IllegalStateException("AudioTrack play failed"),
            )
        }
        val _ = composeRule.onNodeWithTag("mic_record_play_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            factory.createdTracks.size == 2 && factory.createdTracks[1].released.get() && !coordinator.isTonePreviewFocusActive
        }
        composeRule.waitForIdle()
        val throwingTrack = factory.createdTracks[1]
        assertTrue(throwingTrack.released.get())
        assertFalse(coordinator.isTonePreviewFocusActive)
        val _ = composeRule.onNodeWithTag("mic_record_error")
            .assertIsDisplayed()
            .assertTextContains(app.getString(R.string.upload_mic_unavailable))
    }

    @Test
    fun startPlaybackDucksAndRestoresParcelMediaAndStopsOnFocusLoss() {
        val policyBridge = FakePolicyBridge()
        val policyGate = SystemAudioPolicyGate(policyBridge)
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val factory = FakeAudioFactory()

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                MicSoundRecorderDialog(
                    host = app.host,
                    onRecorded = { _, _ -> },
                    onDismiss = {},
                    audioFocusCoordinator = coordinator,
                    systemAudioPolicyGate = policyGate,
                    isVoiceOrRingingActive = { false },
                    audioFactory = factory,
                )
            }
        }
        composeRule.waitForIdle()

        // Capture a short clip -> parcel media restores to GAINED after stop
        val _ = composeRule.onNodeWithTag("mic_record_start_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) { factory.createdRecords.size >= 1 }
        assertTrue(factory.createdRecords.first().firstChunkRead.await(5, TimeUnit.SECONDS))
        val _ = composeRule.onNodeWithTag("mic_record_stop_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("mic_record_play_btn").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)

        // Normal playback completion releases track and restores parcel media
        factory.nextTrackFactory = { FakeAudioTrackHandle(holdPlayback = false) }
        val _ = composeRule.onNodeWithTag("mic_record_play_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            factory.createdTracks.size == 1 && factory.createdTracks[0].released.get() && !coordinator.isTonePreviewFocusActive
        }
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)

        // Holding playback stops on AUDIOFOCUS_LOSS and pauses parcel media
        factory.nextTrackFactory = { FakeAudioTrackHandle(holdPlayback = true) }
        val _ = composeRule.onNodeWithTag("mic_record_play_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) { factory.createdTracks.size >= 2 }
        val lossTrack = factory.createdTracks[1]
        assertTrue(lossTrack.enteredPlayLatch.await(5, TimeUnit.SECONDS))
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)

        focusBridge.dispatchTonePreviewFocusLoss(AudioManager.AUDIOFOCUS_LOSS)
        assertTrue(lossTrack.releasedLatch.await(5, TimeUnit.SECONDS))
        composeRule.waitForIdle()
        assertTrue(lossTrack.stopped.get())
        assertTrue(lossTrack.released.get())
        assertFalse(coordinator.isTonePreviewFocusActive)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)

        // Re-acquire media focus after permanent external loss, start playback, and stop on AUDIOFOCUS_LOSS_TRANSIENT
        val _ = coordinator.setMediaPlaybackWanted(false)
        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        val _ = composeRule.onNodeWithTag("mic_record_play_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) { factory.createdTracks.size >= 3 }
        val transientTrack = factory.createdTracks[2]
        assertTrue(transientTrack.enteredPlayLatch.await(5, TimeUnit.SECONDS))
        assertTrue(coordinator.isTonePreviewFocusActive)

        focusBridge.dispatchTonePreviewFocusLoss(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertTrue(transientTrack.releasedLatch.await(5, TimeUnit.SECONDS))
        composeRule.waitForIdle()
        assertTrue(transientTrack.stopped.get())
        assertTrue(transientTrack.released.get())
        assertFalse(coordinator.isTonePreviewFocusActive)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
    }

    @Test
    fun lifecyclePauseStopAndDisposalStopActiveRecordingAndPlayback() {
        val policyBridge = FakePolicyBridge()
        val policyGate = SystemAudioPolicyGate(policyBridge)
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val factory = FakeAudioFactory()
        val lifecycleOwner = TestLifecycleOwner()
        var showDialog by mutableStateOf(true)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                    if (showDialog) {
                        MicSoundRecorderDialog(
                            host = app.host,
                            onRecorded = { _, _ -> },
                            onDismiss = {},
                            audioFocusCoordinator = coordinator,
                            systemAudioPolicyGate = policyGate,
                            isVoiceOrRingingActive = { false },
                            audioFactory = factory,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Active recording stops on ON_PAUSE
        val _ = composeRule.onNodeWithTag("mic_record_start_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) { factory.createdRecords.size >= 1 }
        val rec1 = factory.createdRecords[0]
        assertTrue(rec1.firstChunkRead.await(5, TimeUnit.SECONDS))
        assertTrue(coordinator.isMicCaptureFocusActive)

        composeRule.runOnIdle {
            lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        }
        assertTrue(rec1.releasedLatch.await(5, TimeUnit.SECONDS))
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("mic_record_start_btn").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(rec1.stopped.get())
        assertTrue(rec1.released.get())
        assertFalse(coordinator.isMicCaptureFocusActive)

        // Resume, capture a clip, start holding playback, and verify ON_STOP stops playback immediately
        composeRule.runOnIdle {
            lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        val _ = composeRule.onNodeWithTag("mic_record_start_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) { factory.createdRecords.size >= 2 }
        val rec2 = factory.createdRecords[1]
        assertTrue(rec2.firstChunkRead.await(5, TimeUnit.SECONDS))
        val _ = composeRule.onNodeWithTag("mic_record_stop_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("mic_record_play_btn").fetchSemanticsNodes().isNotEmpty()
        }

        factory.nextTrackFactory = { FakeAudioTrackHandle(holdPlayback = true) }
        val _ = composeRule.onNodeWithTag("mic_record_play_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) { factory.createdTracks.size >= 1 }
        val track1 = factory.createdTracks[0]
        assertTrue(track1.enteredPlayLatch.await(5, TimeUnit.SECONDS))
        assertTrue(coordinator.isTonePreviewFocusActive)

        composeRule.runOnIdle {
            lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        }
        assertTrue(track1.releasedLatch.await(5, TimeUnit.SECONDS))
        composeRule.waitUntil(timeoutMillis = 5_000L) { !coordinator.isTonePreviewFocusActive }
        composeRule.waitForIdle()
        assertTrue(track1.stopped.get())
        assertTrue(track1.released.get())
        assertFalse(coordinator.isTonePreviewFocusActive)

        // Resume, start playback again, and verify dialog disposal releases AudioTrack and focus
        composeRule.runOnIdle {
            lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        val _ = composeRule.onNodeWithTag("mic_record_play_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) { factory.createdTracks.size >= 2 }
        val track2 = factory.createdTracks[1]
        assertTrue(track2.enteredPlayLatch.await(5, TimeUnit.SECONDS))
        assertTrue(coordinator.isTonePreviewFocusActive)

        showDialog = false
        composeRule.waitForIdle()
        assertTrue(track2.releasedLatch.await(5, TimeUnit.SECONDS))
        composeRule.waitUntil(timeoutMillis = 5_000L) { !coordinator.isTonePreviewFocusActive }
        assertTrue(track2.stopped.get())
        assertTrue(track2.released.get())
        assertFalse(coordinator.isTonePreviewFocusActive)
    }

    @Test
    fun transportButtonsEmitZeroButtonTapCues() {
        val policyBridge = FakePolicyBridge()
        val policyGate = SystemAudioPolicyGate(policyBridge)
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val factory = FakeAudioFactory()
        val capturedSounds = mutableListOf<UiInteractionSound>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { capturedSounds += it }) {
                    MicSoundRecorderDialog(
                        host = app.host,
                        onRecorded = { _, _ -> },
                        onDismiss = {},
                        audioFocusCoordinator = coordinator,
                        systemAudioPolicyGate = policyGate,
                        isVoiceOrRingingActive = { false },
                        audioFactory = factory,
                    )
                }
            }
        }
        composeRule.waitForIdle()
        capturedSounds.clear()

        // Tap mic_record_start_btn
        val _ = composeRule.onNodeWithTag("mic_record_start_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) { factory.createdRecords.size >= 1 }
        assertTrue(factory.createdRecords.first().firstChunkRead.await(5, TimeUnit.SECONDS))

        // Tap mic_record_stop_btn
        val _ = composeRule.onNodeWithTag("mic_record_stop_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("mic_record_play_btn").fetchSemanticsNodes().isNotEmpty()
        }

        // Tap mic_record_play_btn (play) and tap again (stop preview)
        factory.nextTrackFactory = { FakeAudioTrackHandle(holdPlayback = true) }
        val _ = composeRule.onNodeWithTag("mic_record_play_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) { factory.createdTracks.size >= 1 }
        val track = factory.createdTracks.first()
        assertTrue(track.enteredPlayLatch.await(5, TimeUnit.SECONDS))
        val _ = composeRule.onNodeWithTag("mic_record_play_btn").performClick()
        assertTrue(track.releasedLatch.await(5, TimeUnit.SECONDS))
        composeRule.waitForIdle()

        assertFalse(
            "Transport buttons must not emit BUTTON_TAP cues, got: $capturedSounds",
            capturedSounds.contains(UiInteractionSound.BUTTON_TAP),
        )
        assertEquals(emptyList<UiInteractionSound>(), capturedSounds)
    }
}
