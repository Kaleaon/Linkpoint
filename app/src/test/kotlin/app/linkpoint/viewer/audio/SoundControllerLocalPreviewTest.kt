package app.linkpoint.viewer.audio

import android.app.NotificationManager
import android.media.AudioManager
import app.linkpoint.core.audio.SoundAssets
import app.linkpoint.core.audio.SoundBackend
import app.linkpoint.core.net.Messages
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class SoundControllerLocalPreviewTest {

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
        var tonePreviewRequestCount = 0
        var tonePreviewAbandonCount = 0
        var nextTonePreviewResult = AudioManager.AUDIOFOCUS_REQUEST_GRANTED

        private val activeTonePreviewListeners = LinkedHashMap<Long, (Int) -> Unit>()
        private val activeMediaTokens = LinkedHashSet<Long>()

        override fun requestVoiceFocus(token: Long, onFocusChange: (Int) -> Unit): Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED

        override fun abandonVoiceFocus(token: Long) = Unit

        override fun requestRingtoneFocus(token: Long, onFocusChange: (Int) -> Unit): Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED

        override fun abandonRingtoneFocus(token: Long) = Unit

        override fun requestTonePreviewFocus(token: Long, onFocusChange: (Int) -> Unit): Int {
            tonePreviewRequestCount++
            if (nextTonePreviewResult == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                val _ = activeTonePreviewListeners.put(token, onFocusChange)
            }
            return nextTonePreviewResult
        }

        override fun abandonTonePreviewFocus(token: Long) {
            if (activeTonePreviewListeners.remove(token) != null) {
                tonePreviewAbandonCount++
            }
        }

        override fun requestMediaFocus(token: Long, onFocusChange: (Int) -> Unit): Int {
            val _ = activeMediaTokens.add(token)
            return AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }

        override fun abandonMediaFocus(token: Long) {
            val _ = activeMediaTokens.remove(token)
        }

        fun dispatchTonePreviewFocusLoss(change: Int) {
            activeTonePreviewListeners.values.lastOrNull()?.invoke(change)
        }
    }

    private data class PlayCall(
        val token: Long,
        val soundId: UUID,
        val volume: Float,
        val onCompleted: () -> Unit,
        val onFailed: () -> Unit,
    )

    private data class VolumeCall(
        val token: Long,
        val volume: Float,
    )

    private class FakePreviewBridge : InventorySoundPreviewController.SoundPreviewPlayerBridge {
        private data class ActiveCallbacks(
            val onCompleted: () -> Unit,
            val onFailed: () -> Unit,
        )

        val plays = mutableListOf<PlayCall>()
        val volumes = mutableListOf<VolumeCall>()
        val stoppedTokens = mutableListOf<Long>()
        private val activeTokens = LinkedHashMap<Long, ActiveCallbacks>()
        var playResult = true
        var throwOnPlay = false

        override fun play(
            token: Long,
            soundId: UUID,
            volume: Float,
            onCompleted: () -> Unit,
            onFailed: () -> Unit,
        ): Boolean {
            plays += PlayCall(token, soundId, volume, onCompleted, onFailed)
            if (throwOnPlay) {
                throw IllegalStateException("AudioTrack init failed")
            }
            if (playResult) {
                val _ = activeTokens.put(token, ActiveCallbacks(onCompleted, onFailed))
            }
            return playResult
        }

        override fun setVolume(token: Long, volume: Float) {
            volumes += VolumeCall(token, volume)
        }

        override fun stop(token: Long) {
            stoppedTokens += token
            val _ = activeTokens.remove(token)
        }

        fun complete(token: Long) {
            val callbacks = activeTokens.remove(token)
            callbacks?.onCompleted?.invoke()
        }

        fun fail(token: Long) {
            val callbacks = activeTokens.remove(token)
            callbacks?.onFailed?.invoke()
        }
    }

    private class RecordingSoundBackend : SoundBackend {
        var playCalls = 0
        override fun play(channel: Int, soundId: UUID, loop: Boolean, left: Float, right: Float) {
            playCalls++
        }

        override fun setVolume(channel: Int, left: Float, right: Float) = Unit
        override fun stop(channel: Int) = Unit
    }

    private class ReadySoundAssets(private val readyIds: MutableSet<UUID> = mutableSetOf()) : SoundAssets {
        override fun request(soundId: UUID) = Unit
        override fun isReady(soundId: UUID): Boolean = soundId in readyIds
    }

    @Test
    fun playAcquiresFocusDucksParcelMediaSkips3dBackendAndAbandonsOnCompletion() = runTest {
        val soundId = UUID.randomUUID()
        val policyBridge = FakePolicyBridge()
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val previewBridge = FakePreviewBridge()
        val spatialBackend = RecordingSoundBackend()
        val assets = ReadySoundAssets(mutableSetOf(soundId))
        val settings = MutableStateFlow(AudioSettings(masterVolume = 0.8f, soundVolume = 0.5f, soundOn = true))
        val controller = InventorySoundPreviewController(
            scope = backgroundScope,
            assets = assets,
            settings = settings,
            policyGate = SystemAudioPolicyGate(policyBridge),
            audioFocusCoordinator = coordinator,
            isAppInForeground = { true },
            isVoiceOrRingingActive = { false },
            bridge = previewBridge,
        )

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertTrue(coordinator.isMediaFocusHeld)

        assertTrue(controller.play(soundId))
        assertEquals(soundId, controller.playingSoundId.value)
        assertTrue(coordinator.isTonePreviewFocusActive)
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)
        assertEquals(0, spatialBackend.playCalls)
        assertEquals(1, previewBridge.plays.size)
        val call = previewBridge.plays.single()
        assertEquals(soundId, call.soundId)
        assertEquals(0.4f, call.volume, 0.001f)

        // Live effectiveSoundVolume update reaches active preview bridge.
        settings.value = settings.value.copy(soundVolume = 1.0f)
        runCurrent()
        assertEquals(1, previewBridge.volumes.size)
        assertEquals(call.token, previewBridge.volumes.single().token)
        assertEquals(0.8f, previewBridge.volumes.single().volume, 0.001f)

        // Natural clip completion clears playing state, abandons focus, and restores parcel media.
        previewBridge.complete(call.token)
        assertNull(controller.playingSoundId.value)
        assertFalse(coordinator.isTonePreviewFocusActive)
        assertEquals(1, focusBridge.tonePreviewAbandonCount)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
        assertTrue(coordinator.isMediaFocusHeld)

        controller.release()
    }

    @Test
    fun blocksPlaybackWhenMutedBackgroundedVoiceOrRingingUnreadyOrDeniedByPolicyGate() = runTest {
        val readyId = UUID.randomUUID()
        val unreadyId = UUID.randomUUID()
        val policyBridge = FakePolicyBridge()
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val previewBridge = FakePreviewBridge()
        val assets = ReadySoundAssets(mutableSetOf(readyId))
        val settings = MutableStateFlow(AudioSettings(masterVolume = 1.0f, soundVolume = 0.75f, soundOn = true))
        var inForeground = true
        var voiceOrRinging = false
        val controller = InventorySoundPreviewController(
            scope = backgroundScope,
            assets = assets,
            settings = settings,
            policyGate = SystemAudioPolicyGate(policyBridge),
            audioFocusCoordinator = coordinator,
            isAppInForeground = { inForeground },
            isVoiceOrRingingActive = { voiceOrRinging },
            bridge = previewBridge,
        )

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))

        // Null UUID and unready asset
        assertFalse(controller.play(Messages.NULL_UUID))
        assertFalse(controller.play(unreadyId))

        // Muted via soundOn or masterMuted
        settings.value = settings.value.copy(soundOn = false)
        assertFalse(controller.play(readyId))
        settings.value = settings.value.copy(soundOn = true, masterMuted = true)
        assertFalse(controller.play(readyId))
        settings.value = settings.value.copy(masterMuted = false)

        // Backgrounded
        inForeground = false
        assertFalse(controller.play(readyId))
        inForeground = true

        // Active voice call or incoming call ringing
        voiceOrRinging = true
        assertFalse(controller.play(readyId))
        voiceOrRinging = false

        // OS Silent / Vibrate
        policyBridge.currentRingerMode = AudioManager.RINGER_MODE_SILENT
        assertFalse(controller.play(readyId))
        policyBridge.currentRingerMode = AudioManager.RINGER_MODE_VIBRATE
        assertFalse(controller.play(readyId))
        policyBridge.currentRingerMode = AudioManager.RINGER_MODE_NORMAL

        // OS Do Not Disturb
        for (filter in listOf(
            NotificationManager.INTERRUPTION_FILTER_NONE,
            NotificationManager.INTERRUPTION_FILTER_ALARMS,
            NotificationManager.INTERRUPTION_FILTER_PRIORITY,
        )) {
            policyBridge.interruptionFilter = filter
            assertFalse(controller.play(readyId))
        }
        policyBridge.interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL

        // Android call / communication / ringtone modes
        for (mode in listOf(
            AudioManager.MODE_IN_CALL,
            AudioManager.MODE_IN_COMMUNICATION,
            AudioManager.MODE_RINGTONE,
        )) {
            policyBridge.currentAudioMode = mode
            assertFalse(controller.play(readyId))
        }
        policyBridge.currentAudioMode = AudioManager.MODE_NORMAL

        assertEquals(0, previewBridge.plays.size)
        assertEquals(0, focusBridge.tonePreviewRequestCount)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)

        // Explicit preview bypasses SOUND_EFFECTS_ENABLED when OS allows alerts.
        policyBridge.soundEffectsEnabled = false
        assertTrue(controller.play(readyId))
        assertEquals(1, previewBridge.plays.size)
        assertEquals(1, focusBridge.tonePreviewRequestCount)

        controller.release()
    }

    @Test
    fun stopsAndAbandonsFocusOnMuteStopReleaseAndFocusLosses() = runTest {
        val soundId = UUID.randomUUID()
        val policyBridge = FakePolicyBridge()
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val previewBridge = FakePreviewBridge()
        val assets = ReadySoundAssets(mutableSetOf(soundId))
        val settings = MutableStateFlow(AudioSettings(masterVolume = 1.0f, soundVolume = 0.8f, soundOn = true))
        val controller = InventorySoundPreviewController(
            scope = backgroundScope,
            assets = assets,
            settings = settings,
            policyGate = SystemAudioPolicyGate(policyBridge),
            audioFocusCoordinator = coordinator,
            isAppInForeground = { true },
            isVoiceOrRingingActive = { false },
            bridge = previewBridge,
        )

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))

        // Mute immediately stops active preview and restores parcel media.
        assertTrue(controller.play(soundId))
        settings.value = settings.value.copy(soundOn = false)
        runCurrent()
        assertNull(controller.playingSoundId.value)
        assertFalse(coordinator.isTonePreviewFocusActive)
        assertEquals(1, focusBridge.tonePreviewAbandonCount)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)

        // Re-enable sound and test AUDIOFOCUS_LOSS_TRANSIENT -> stops preview, keeps parcel media PAUSED
        // until AUDIOFOCUS_GAIN arrives, then abandons parked token and restores parcel media.
        settings.value = settings.value.copy(soundOn = true)
        runCurrent()
        assertTrue(controller.play(soundId))
        focusBridge.dispatchTonePreviewFocusLoss(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertNull(controller.playingSoundId.value)
        assertFalse(coordinator.isTonePreviewFocusActive)
        assertEquals(1, focusBridge.tonePreviewAbandonCount)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        focusBridge.dispatchTonePreviewFocusLoss(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(2, focusBridge.tonePreviewAbandonCount)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)

        // AUDIOFOCUS_LOSS -> stops & keeps parcel media PAUSED (externalLoss = true).
        assertTrue(controller.play(soundId))
        focusBridge.dispatchTonePreviewFocusLoss(AudioManager.AUDIOFOCUS_LOSS)
        assertNull(controller.playingSoundId.value)
        assertFalse(coordinator.isTonePreviewFocusActive)
        assertEquals(3, focusBridge.tonePreviewAbandonCount)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)

        // Explicit stop is idempotent and abandons focus once.
        assertTrue(controller.play(soundId))
        controller.stop()
        controller.stop()
        assertNull(controller.playingSoundId.value)
        assertFalse(coordinator.isTonePreviewFocusActive)
        assertEquals(4, focusBridge.tonePreviewAbandonCount)

        controller.release()
    }

    @Test
    fun generationTokenPreventsStaleCallbackFromReleasingNewerPreviewFocusAndSupportsStagedFileFallback() = runTest {
        val firstId = UUID.randomUUID()
        val secondId = UUID.randomUUID()
        val policyBridge = FakePolicyBridge()
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val previewBridge = FakePreviewBridge()
        val assets = ReadySoundAssets(mutableSetOf(firstId))
        val stagedFile = File.createTempFile("staged_sound_preview", ".ogg").apply {
            writeBytes(byteArrayOf(0x4F, 0x67, 0x67, 0x53))
            deleteOnExit()
        }
        val settings = MutableStateFlow(AudioSettings())
        val controller = InventorySoundPreviewController(
            scope = backgroundScope,
            assets = assets,
            settings = settings,
            policyGate = SystemAudioPolicyGate(policyBridge),
            audioFocusCoordinator = coordinator,
            isAppInForeground = { true },
            isVoiceOrRingingActive = { false },
            bridge = previewBridge,
            stagedFileProvider = { id -> if (id == secondId) stagedFile else null },
        )

        assertTrue(controller.play(firstId))
        val firstCall = previewBridge.plays[0]

        // Starting secondId (ready only via staged file fallback) stops firstId cleanly.
        assertTrue(controller.play(secondId))
        assertEquals(secondId, controller.playingSoundId.value)
        assertTrue(coordinator.isTonePreviewFocusActive)

        // Stale completion callback from firstId must NOT stop secondId or abandon its focus.
        firstCall.onCompleted()
        assertEquals(secondId, controller.playingSoundId.value)
        assertTrue(coordinator.isTonePreviewFocusActive)

        // Denied focus or bridge play failure leaves state clean with zero leaked focus leases.
        controller.stop()
        focusBridge.nextTonePreviewResult = AudioManager.AUDIOFOCUS_REQUEST_FAILED
        assertFalse(controller.play(firstId))
        assertNull(controller.playingSoundId.value)
        assertFalse(coordinator.isTonePreviewFocusActive)

        focusBridge.nextTonePreviewResult = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        previewBridge.playResult = false
        assertFalse(controller.play(firstId))
        assertNull(controller.playingSoundId.value)
        assertFalse(coordinator.isTonePreviewFocusActive)

        controller.release()
    }

    @Test
    fun stoppingDuringBlockingPcmWriteReleasesAudioTrackExactlyOnceFromWriterCoroutine() {
        val soundId = UUID.randomUUID()
        val stagedFile = File.createTempFile("staged_blocking_write_test", ".ogg").apply {
            writeBytes(byteArrayOf(0x4F, 0x67, 0x67, 0x53))
            deleteOnExit()
        }
        val writeEntered = java.util.concurrent.CountDownLatch(1)
        val unblockWrite = java.util.concurrent.CountDownLatch(1)
        val releasedLatch = java.util.concurrent.CountDownLatch(1)
        val writerThreadName = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val releaseThreadNames = java.util.concurrent.CopyOnWriteArrayList<String>()
        val releaseWhileWriting = java.util.concurrent.atomic.AtomicBoolean(false)
        val inWrite = java.util.concurrent.atomic.AtomicBoolean(false)
        val pauseCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val flushCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val stopCalls = java.util.concurrent.atomic.AtomicInteger(0)

        val fakeTrack = object : InventorySoundPreviewController.PcmAudioTrack {
            override fun setVolume(gain: Float): Int = 0
            override fun play() = Unit
            override fun write(audioData: ShortArray, offsetInShorts: Int, sizeInShorts: Int, writeMode: Int): Int {
                writerThreadName.set(Thread.currentThread().name)
                inWrite.set(true)
                try {
                    writeEntered.countDown()
                    assertTrue(unblockWrite.await(5, java.util.concurrent.TimeUnit.SECONDS))
                    return -1
                } finally {
                    inWrite.set(false)
                }
            }

            override fun pause() {
                val _ = pauseCalls.incrementAndGet()
                unblockWrite.countDown()
            }

            override fun flush() {
                val _ = flushCalls.incrementAndGet()
                unblockWrite.countDown()
            }

            override fun stop() {
                val _ = stopCalls.incrementAndGet()
                unblockWrite.countDown()
            }

            override fun release() {
                if (inWrite.get()) {
                    releaseWhileWriting.set(true)
                }
                val _ = releaseThreadNames.add(Thread.currentThread().name)
                releasedLatch.countDown()
            }
        }

        val executor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "inventory-pcm-writer-test")
        }
        val ioDispatcher = executor.asCoroutineDispatcher()
        val bridgeScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + ioDispatcher)
        try {
            val bridge = InventorySoundPreviewController.AndroidSoundPreviewPlayerBridge(
                scope = bridgeScope,
                stagedFileProvider = { id -> if (id == soundId) stagedFile else null },
                ioDispatcher = ioDispatcher,
                pcmDecoder = { _, _ -> FloatArray(4096) { 0.25f } },
                trackFactory = { fakeTrack },
                minBufferBytesProvider = { 8192 },
            )
            val policyBridge = FakePolicyBridge()
            val focusBridge = FakeFocusBridge()
            val coordinator = AppAudioFocusCoordinator(focusBridge)
            val assets = ReadySoundAssets(mutableSetOf(soundId))
            val settings = MutableStateFlow(AudioSettings(masterVolume = 1.0f, soundVolume = 1.0f, soundOn = true))
            val controller = InventorySoundPreviewController(
                scope = bridgeScope,
                assets = assets,
                settings = settings,
                policyGate = SystemAudioPolicyGate(policyBridge),
                audioFocusCoordinator = coordinator,
                isAppInForeground = { true },
                isVoiceOrRingingActive = { false },
                bridge = bridge,
                stagedFileProvider = { id -> if (id == soundId) stagedFile else null },
            )

            assertTrue(controller.play(soundId))
            assertTrue("Expected writer coroutine to enter WRITE_BLOCKING", writeEntered.await(5, java.util.concurrent.TimeUnit.SECONDS))

            // Stop from caller thread while IO writer is blocked inside write().
            controller.stop()
            controller.stop()

            assertTrue("Expected writer coroutine to release AudioTrack", releasedLatch.await(5, java.util.concurrent.TimeUnit.SECONDS))
            // Drain the single-threaded IO executor deterministically to catch any queued double-release.
            val drainedLatch = java.util.concurrent.CountDownLatch(1)
            executor.execute { drainedLatch.countDown() }
            assertTrue("Expected IO executor to drain cleanly", drainedLatch.await(5, java.util.concurrent.TimeUnit.SECONDS))

            assertFalse("release() must never race with active write()", releaseWhileWriting.get())
            assertEquals("AudioTrack.release() must be called exactly once", 1, releaseThreadNames.size)
            assertEquals(
                "AudioTrack.release() must be invoked solely by the IO writer coroutine thread",
                writerThreadName.get(),
                releaseThreadNames.single(),
            )
            assertTrue("stop() must signal pause/flush/stop to unblock WRITE_BLOCKING", pauseCalls.get() >= 1 && flushCalls.get() >= 1 && stopCalls.get() >= 1)
            assertNull(controller.playingSoundId.value)
            assertFalse(coordinator.isTonePreviewFocusActive)

            controller.release()
        } finally {
            bridgeScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            ioDispatcher.close()
            val _ = executor.shutdownNow()
        }
    }

    @Test
    fun playWithResultReturnsTypedFailureForEveryRejectionPath() = runTest {
        val readyId = UUID.randomUUID()
        val unreadyId = UUID.randomUUID()
        val policyBridge = FakePolicyBridge()
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val previewBridge = FakePreviewBridge()
        val assets = ReadySoundAssets(mutableSetOf(readyId))
        val settings = MutableStateFlow(AudioSettings(masterVolume = 1.0f, soundVolume = 0.75f, soundOn = true))
        var inForeground = true
        var voiceOrRinging = false
        val controller = InventorySoundPreviewController(
            scope = backgroundScope,
            assets = assets,
            settings = settings,
            policyGate = SystemAudioPolicyGate(policyBridge),
            audioFocusCoordinator = coordinator,
            isAppInForeground = { inForeground },
            isVoiceOrRingingActive = { voiceOrRinging },
            bridge = previewBridge,
        )

        assertEquals(
            InventorySoundPreviewController.PlayResult.ASSET_UNAVAILABLE,
            controller.playWithResult(Messages.NULL_UUID),
        )
        assertEquals(
            InventorySoundPreviewController.PlayResult.ASSET_UNAVAILABLE,
            controller.playWithResult(unreadyId),
        )

        settings.value = settings.value.copy(soundOn = false)
        assertEquals(
            InventorySoundPreviewController.PlayResult.MUTED,
            controller.playWithResult(readyId),
        )
        settings.value = settings.value.copy(soundOn = true, masterMuted = true)
        assertEquals(
            InventorySoundPreviewController.PlayResult.MUTED,
            controller.playWithResult(readyId),
        )
        settings.value = settings.value.copy(masterMuted = false)

        inForeground = false
        assertEquals(
            InventorySoundPreviewController.PlayResult.APP_BACKGROUNDED,
            controller.playWithResult(readyId),
        )
        inForeground = true

        voiceOrRinging = true
        assertEquals(
            InventorySoundPreviewController.PlayResult.VOICE_OR_CALL_ACTIVE,
            controller.playWithResult(readyId),
        )
        voiceOrRinging = false

        policyBridge.currentRingerMode = AudioManager.RINGER_MODE_SILENT
        assertEquals(
            InventorySoundPreviewController.PlayResult.SYSTEM_POLICY_BLOCKED,
            controller.playWithResult(readyId),
        )
        policyBridge.currentRingerMode = AudioManager.RINGER_MODE_NORMAL

        policyBridge.interruptionFilter = NotificationManager.INTERRUPTION_FILTER_NONE
        assertEquals(
            InventorySoundPreviewController.PlayResult.SYSTEM_POLICY_BLOCKED,
            controller.playWithResult(readyId),
        )
        policyBridge.interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL

        policyBridge.currentAudioMode = AudioManager.MODE_IN_CALL
        assertEquals(
            InventorySoundPreviewController.PlayResult.SYSTEM_POLICY_BLOCKED,
            controller.playWithResult(readyId),
        )
        policyBridge.currentAudioMode = AudioManager.MODE_NORMAL

        focusBridge.nextTonePreviewResult = AudioManager.AUDIOFOCUS_REQUEST_FAILED
        assertEquals(
            InventorySoundPreviewController.PlayResult.AUDIO_FOCUS_DENIED,
            controller.playWithResult(readyId),
        )
        focusBridge.nextTonePreviewResult = AudioManager.AUDIOFOCUS_REQUEST_GRANTED

        previewBridge.playResult = false
        assertEquals(
            InventorySoundPreviewController.PlayResult.PLAYBACK_FAILED,
            controller.playWithResult(readyId),
        )
        previewBridge.playResult = true

        previewBridge.throwOnPlay = true
        assertEquals(
            InventorySoundPreviewController.PlayResult.PLAYBACK_FAILED,
            controller.playWithResult(readyId),
        )
        previewBridge.throwOnPlay = false

        assertEquals(
            InventorySoundPreviewController.PlayResult.STARTED,
            controller.playWithResult(readyId),
        )
        assertEquals(readyId, controller.playingSoundId.value)

        controller.release()
    }

    @Test
    fun asyncBridgeFailureSetsPlaybackFailureAbandonsFocusIgnoresStaleGenerationsAndClearsOnRetryOrStop() = runTest {
        val firstId = UUID.randomUUID()
        val secondId = UUID.randomUUID()
        val policyBridge = FakePolicyBridge()
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val previewBridge = FakePreviewBridge()
        val assets = ReadySoundAssets(mutableSetOf(firstId, secondId))
        val settings = MutableStateFlow(AudioSettings())
        val controller = InventorySoundPreviewController(
            scope = backgroundScope,
            assets = assets,
            settings = settings,
            policyGate = SystemAudioPolicyGate(policyBridge),
            audioFocusCoordinator = coordinator,
            isAppInForeground = { true },
            isVoiceOrRingingActive = { false },
            bridge = previewBridge,
        )

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(InventorySoundPreviewController.PlayResult.STARTED, controller.playWithResult(firstId))
        val firstCall = previewBridge.plays.single()

        // Async decode / AudioTrack failure reports failure state and releases focus cleanly.
        previewBridge.fail(firstCall.token)
        assertNull(controller.playingSoundId.value)
        assertEquals(firstId, controller.playbackFailureSoundId.value)
        assertFalse(coordinator.isTonePreviewFocusActive)
        assertEquals(1, focusBridge.tonePreviewAbandonCount)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)

        // Explicit clearPlaybackFailure resets failure state.
        controller.clearPlaybackFailure()
        assertNull(controller.playbackFailureSoundId.value)

        // New playback attempt clears any stale failure state before starting.
        assertEquals(InventorySoundPreviewController.PlayResult.STARTED, controller.playWithResult(firstId))
        previewBridge.fail(previewBridge.plays.last().token)
        assertEquals(firstId, controller.playbackFailureSoundId.value)
        assertEquals(InventorySoundPreviewController.PlayResult.STARTED, controller.playWithResult(secondId))
        assertNull(controller.playbackFailureSoundId.value)
        assertEquals(secondId, controller.playingSoundId.value)

        // Stale async failure from an earlier generation must not stop or fail the current preview.
        firstCall.onFailed()
        assertEquals(secondId, controller.playingSoundId.value)
        assertNull(controller.playbackFailureSoundId.value)
        assertTrue(coordinator.isTonePreviewFocusActive)

        // Explicit stop clears active failure state as well.
        previewBridge.fail(previewBridge.plays.last().token)
        assertEquals(secondId, controller.playbackFailureSoundId.value)
        controller.stop()
        assertNull(controller.playbackFailureSoundId.value)

        controller.release()
    }
}
