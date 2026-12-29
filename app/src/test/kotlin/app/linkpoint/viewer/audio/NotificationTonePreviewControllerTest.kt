package app.linkpoint.viewer.audio

import android.app.NotificationManager
import android.media.AudioManager
import app.linkpoint.viewer.data.Prefs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NotificationTonePreviewControllerTest {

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
        var voiceRequestCount = 0
        var voiceAbandonCount = 0
        var ringtoneRequestCount = 0
        var ringtoneAbandonCount = 0
        var tonePreviewRequestCount = 0
        var tonePreviewAbandonCount = 0
        var mediaRequestCount = 0
        var mediaAbandonCount = 0
        var nextTonePreviewResult = AudioManager.AUDIOFOCUS_REQUEST_GRANTED

        private val activeVoiceTokens = LinkedHashSet<Long>()
        private val activeRingtoneTokens = LinkedHashSet<Long>()
        private val activeTonePreviewListeners = LinkedHashMap<Long, (Int) -> Unit>()
        private val activeMediaTokens = LinkedHashSet<Long>()

        override fun requestVoiceFocus(
            token: Long,
            onFocusChange: (Int) -> Unit,
        ): Int {
            voiceRequestCount++
            val _ = activeVoiceTokens.add(token)
            return AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }

        override fun abandonVoiceFocus(token: Long) {
            if (activeVoiceTokens.remove(token)) {
                voiceAbandonCount++
            }
        }

        override fun requestRingtoneFocus(
            token: Long,
            onFocusChange: (Int) -> Unit,
        ): Int {
            ringtoneRequestCount++
            val _ = activeRingtoneTokens.add(token)
            return AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }

        override fun abandonRingtoneFocus(token: Long) {
            if (activeRingtoneTokens.remove(token)) {
                ringtoneAbandonCount++
            }
        }

        override fun requestTonePreviewFocus(
            token: Long,
            onFocusChange: (Int) -> Unit,
        ): Int {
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

        override fun requestMediaFocus(
            token: Long,
            onFocusChange: (Int) -> Unit,
        ): Int {
            mediaRequestCount++
            val _ = activeMediaTokens.add(token)
            return AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }

        override fun abandonMediaFocus(token: Long) {
            if (activeMediaTokens.remove(token)) {
                mediaAbandonCount++
            }
        }

        fun dispatchTonePreviewFocusLoss(change: Int) {
            activeTonePreviewListeners.values.lastOrNull()?.invoke(change)
        }
    }

    private class FakeTonePreviewBridge : NotificationTonePreviewController.TonePreviewPlayerBridge {
        var playCalls = 0
        var stopCalls = 0
        var lastPlayedUri: String? = null
        var currentlyPlaying = false
        var playResult = true
        val activeTokens = LinkedHashMap<Long, String?>()
        val stoppedTokens = mutableListOf<Long>()
        var onPlay: ((Long, String?) -> Unit)? = null
        var onStop: ((Long) -> Unit)? = null

        override fun play(
            token: Long,
            uriString: String?,
        ): Boolean {
            playCalls++
            lastPlayedUri = uriString
            onPlay?.invoke(token, uriString)
            if (playResult) {
                val _ = activeTokens.put(token, uriString)
                currentlyPlaying = true
            }
            return playResult
        }

        override fun stop(token: Long) {
            stoppedTokens += token
            if (activeTokens.remove(token) != null) {
                stopCalls++
                currentlyPlaying = activeTokens.isNotEmpty()
                onStop?.invoke(token)
            }
        }

        override fun isPlaying(token: Long): Boolean = currentlyPlaying && token in activeTokens
    }

    @Test
    fun previewAcquiresFocusDucksParcelMediaAndRestoresWhenPlaybackCompletes() = runTest {
        val policyBridge = FakePolicyBridge()
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val playerBridge = FakeTonePreviewBridge()
        val controller = NotificationTonePreviewController(
            scope = this,
            policyGate = SystemAudioPolicyGate(policyBridge),
            audioFocusCoordinator = coordinator,
            isAppInForeground = { true },
            isVoiceOrRingingActive = { false },
            bridge = playerBridge,
            pollIntervalMs = 100L,
            maxPreviewDurationMs = 1_000L,
        )

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertTrue(coordinator.isMediaFocusHeld)

        assertTrue(controller.preview("content://media/internal/audio/media/42"))
        assertTrue(controller.isPreviewing.value)
        assertTrue(coordinator.isTonePreviewFocusActive)
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)
        assertEquals(1, playerBridge.playCalls)
        assertEquals("content://media/internal/audio/media/42", playerBridge.lastPlayedUri)

        // Tone finishes playing -> completion monitor stops preview and restores parcel media.
        playerBridge.currentlyPlaying = false
        advanceTimeBy(150L)
        runCurrent()

        assertFalse(controller.isPreviewing.value)
        assertFalse(coordinator.isTonePreviewFocusActive)
        assertEquals(1, focusBridge.tonePreviewAbandonCount)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
        assertTrue(coordinator.isMediaFocusHeld)
    }

    @Test
    fun suppressesPreviewUnderOsSilentVibrateDndCallModeVoiceOrRingingWithoutDuckingParcelMedia() = runTest {
        val policyBridge = FakePolicyBridge()
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val playerBridge = FakeTonePreviewBridge()
        var voiceOrRinging = false
        val controller = NotificationTonePreviewController(
            scope = this,
            policyGate = SystemAudioPolicyGate(policyBridge),
            audioFocusCoordinator = coordinator,
            isAppInForeground = { true },
            isVoiceOrRingingActive = { voiceOrRinging },
            bridge = playerBridge,
        )

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))

        // OS Silent
        policyBridge.currentRingerMode = AudioManager.RINGER_MODE_SILENT
        assertFalse(controller.preview(null))
        // OS Vibrate
        policyBridge.currentRingerMode = AudioManager.RINGER_MODE_VIBRATE
        assertFalse(controller.preview(null))
        policyBridge.currentRingerMode = AudioManager.RINGER_MODE_NORMAL

        // OS Do Not Disturb
        for (filter in listOf(
            NotificationManager.INTERRUPTION_FILTER_NONE,
            NotificationManager.INTERRUPTION_FILTER_ALARMS,
            NotificationManager.INTERRUPTION_FILTER_PRIORITY,
        )) {
            policyBridge.interruptionFilter = filter
            assertFalse(controller.preview(null))
        }
        policyBridge.interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL

        // Android call / communication / ringtone audio modes
        for (mode in listOf(
            AudioManager.MODE_IN_CALL,
            AudioManager.MODE_IN_COMMUNICATION,
            AudioManager.MODE_RINGTONE,
        )) {
            policyBridge.currentAudioMode = mode
            assertFalse(controller.preview(null))
        }
        policyBridge.currentAudioMode = AudioManager.MODE_NORMAL

        // In-app voice call or incoming call ringing
        voiceOrRinging = true
        assertFalse(controller.preview(null))
        voiceOrRinging = false

        assertEquals(0, playerBridge.playCalls)
        assertEquals(0, focusBridge.tonePreviewRequestCount)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
        assertTrue(coordinator.isMediaFocusHeld)

        // Explicit user-initiated tone preview bypasses SOUND_EFFECTS_ENABLED when OS allows alerts.
        policyBridge.soundEffectsEnabled = false
        assertTrue(controller.preview(null))
        assertEquals(1, playerBridge.playCalls)
        assertEquals(1, focusBridge.tonePreviewRequestCount)
        controller.stop()
    }

    @Test
    fun stopAndPreemptionByVoiceOrRingtoneImmediatelyStopPreviewAndReleaseFocus() = runTest {
        val policyBridge = FakePolicyBridge()
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val playerBridge = FakeTonePreviewBridge()
        val controller = NotificationTonePreviewController(
            scope = this,
            policyGate = SystemAudioPolicyGate(policyBridge),
            audioFocusCoordinator = coordinator,
            isAppInForeground = { true },
            isVoiceOrRingingActive = { false },
            bridge = playerBridge,
        )

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))

        // Explicit stop (e.g. ON_PAUSE, background, or launchTonePicker) stops playback and restores parcel media.
        assertTrue(controller.preview("content://tone/1"))
        assertTrue(controller.isPreviewing.value)
        controller.stop()
        assertFalse(controller.isPreviewing.value)
        assertFalse(coordinator.isTonePreviewFocusActive)
        assertEquals(1, playerBridge.stopCalls)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)

        // Preemption by incoming call ringtone stops active preview immediately.
        assertTrue(controller.preview("content://tone/2"))
        assertTrue(controller.isPreviewing.value)
        val ringtoneOwner = Any()
        assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, coordinator.requestRingtoneFocus(ringtoneOwner) {})
        assertFalse(controller.isPreviewing.value)
        assertFalse(coordinator.isTonePreviewFocusActive)
        assertTrue(coordinator.isRingtoneFocusActive)
        assertEquals(2, playerBridge.stopCalls)
        coordinator.abandonRingtoneFocus(ringtoneOwner)

        // Preemption by voice call stops active preview immediately.
        assertTrue(controller.preview("content://tone/3"))
        assertTrue(controller.isPreviewing.value)
        val voiceOwner = Any()
        assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, coordinator.requestVoiceFocus(voiceOwner) {})
        assertFalse(controller.isPreviewing.value)
        assertFalse(coordinator.isTonePreviewFocusActive)
        assertTrue(coordinator.isVoiceFocusActive)
        assertEquals(3, playerBridge.stopCalls)
        coordinator.abandonVoiceFocus(voiceOwner)

        // External focus loss also stops active preview immediately.
        assertTrue(controller.preview("content://tone/4"))
        focusBridge.dispatchTonePreviewFocusLoss(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertFalse(controller.isPreviewing.value)
        assertEquals(4, playerBridge.stopCalls)
    }

    @Test
    fun silentNotificationToneSentinelDoesNotPlayOrAcquireFocus() = runTest {
        val policyBridge = FakePolicyBridge()
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val playerBridge = FakeTonePreviewBridge()
        val controller = NotificationTonePreviewController(
            scope = this,
            policyGate = SystemAudioPolicyGate(policyBridge),
            audioFocusCoordinator = coordinator,
            isAppInForeground = { true },
            isVoiceOrRingingActive = { false },
            bridge = playerBridge,
        )

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertFalse(controller.preview(Prefs.NOTIFICATION_TONE_SILENT))
        assertFalse(controller.isPreviewing.value)
        assertFalse(coordinator.isTonePreviewFocusActive)
        assertEquals(0, playerBridge.playCalls)
        assertEquals(0, focusBridge.tonePreviewRequestCount)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
    }

    @Test
    fun externalPermanentFocusLossDuringPreviewStopsPreviewAndKeepsParcelMediaPausedUntilRecovery() = runTest {
        val policyBridge = FakePolicyBridge()
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val playerBridge = FakeTonePreviewBridge()
        val controller = NotificationTonePreviewController(
            scope = this,
            policyGate = SystemAudioPolicyGate(policyBridge),
            audioFocusCoordinator = coordinator,
            isAppInForeground = { true },
            isVoiceOrRingingActive = { false },
            bridge = playerBridge,
        )

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(1, focusBridge.mediaRequestCount)

        assertTrue(controller.preview("content://tone/external-loss"))
        assertTrue(controller.isPreviewing.value)
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)

        // External app takes AUDIOFOCUS_LOSS -> preview stops and parcel media stays PAUSED.
        focusBridge.dispatchTonePreviewFocusLoss(AudioManager.AUDIOFOCUS_LOSS)
        assertFalse(controller.isPreviewing.value)
        assertFalse(coordinator.isTonePreviewFocusActive)
        assertFalse(coordinator.isMediaFocusHeld)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertEquals(1, focusBridge.mediaRequestCount)
        assertEquals(1, playerBridge.stopCalls)

        // Explicit user recovery restores parcel media focus.
        assertEquals(MediaFocusState.GAINED, coordinator.requestMediaFocusRecovery())
        assertEquals(2, focusBridge.mediaRequestCount)
        assertTrue(coordinator.isMediaFocusHeld)
    }

    @Test
    fun supersededPreviewOrphanCleanupDoesNotStopNewerPreviewOrAbandonNewerFocus() = runTest {
        val policyBridge = FakePolicyBridge()
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val playerBridge = FakeTonePreviewBridge()
        val controller = NotificationTonePreviewController(
            scope = this,
            policyGate = SystemAudioPolicyGate(policyBridge),
            audioFocusCoordinator = coordinator,
            isAppInForeground = { true },
            isVoiceOrRingingActive = { false },
            bridge = playerBridge,
        )

        var nestedStarted = false
        var firstToken = -1L
        playerBridge.onPlay = { token, uri ->
            if (uri == "content://tone/first") {
                firstToken = token
                // Simulate a newer preview() interleaving while the first preview is in bridge.play().
                nestedStarted = controller.preview("content://tone/second")
            }
        }

        val firstResult = controller.preview("content://tone/first")
        assertFalse(firstResult)
        assertTrue(nestedStarted)
        assertTrue(controller.isPreviewing.value)
        assertTrue(coordinator.isTonePreviewFocusActive)
        assertFalse(firstToken in playerBridge.activeTokens)
        assertEquals(1, playerBridge.activeTokens.size)
        assertEquals("content://tone/second", playerBridge.activeTokens.values.single())

        controller.stop()
        assertFalse(controller.isPreviewing.value)
        assertFalse(coordinator.isTonePreviewFocusActive)
        assertTrue(playerBridge.activeTokens.isEmpty())
    }

    @Test
    fun previewRunsBridgePlayOffCallerThreadAndStopsCleanlyWhenCanceledMidStart() {
        val policyBridge = FakePolicyBridge()
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val playerBridge = FakeTonePreviewBridge()
        val playEntered = java.util.concurrent.CountDownLatch(1)
        val allowPlayFinish = java.util.concurrent.CountDownLatch(1)
        val stoppedAfterPlay = java.util.concurrent.CountDownLatch(1)
        val playThreadName = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val callerThreadName = Thread.currentThread().name

        playerBridge.onPlay = { _, _ ->
            playThreadName.set(Thread.currentThread().name)
            playEntered.countDown()
            assertTrue(allowPlayFinish.await(5, java.util.concurrent.TimeUnit.SECONDS))
        }
        playerBridge.onStop = { _ ->
            stoppedAfterPlay.countDown()
        }

        val executor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "tone-preview-io-test")
        }
        val ioDispatcher = executor.asCoroutineDispatcher()
        val controllerScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + ioDispatcher)
        try {
            val controller = NotificationTonePreviewController(
                scope = controllerScope,
                policyGate = SystemAudioPolicyGate(policyBridge),
                audioFocusCoordinator = coordinator,
                isAppInForeground = { true },
                isVoiceOrRingingActive = { false },
                bridge = playerBridge,
                ioDispatcher = ioDispatcher,
            )

            assertTrue(controller.preview("content://tone/async-cancel"))
            assertTrue("bridge.play should start on IO dispatcher", playEntered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(
                "bridge.play must execute off caller thread",
                playThreadName.get() != null && playThreadName.get() != callerThreadName,
            )

            // Cancel while bridge.play is still in flight on IO.
            controller.stop()
            allowPlayFinish.countDown()

            assertTrue(
                "Canceled mid-start preview must stop ringtone immediately",
                stoppedAfterPlay.await(5, java.util.concurrent.TimeUnit.SECONDS),
            )
            assertFalse(controller.isPreviewing.value)
            assertFalse(coordinator.isTonePreviewFocusActive)
            assertTrue("Canceled mid-start preview must stop ringtone immediately", playerBridge.activeTokens.isEmpty())
            assertEquals(1, focusBridge.tonePreviewAbandonCount)
        } finally {
            controllerScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            ioDispatcher.close()
            val _ = executor.shutdownNow()
        }
    }

    @Test
    fun externalTransientFocusLossDuringPreviewStopsPreviewAndDefersParcelMediaRestoreUntilGain() = runTest {
        val policyBridge = FakePolicyBridge()
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val playerBridge = FakeTonePreviewBridge()
        val controller = NotificationTonePreviewController(
            scope = this,
            policyGate = SystemAudioPolicyGate(policyBridge),
            audioFocusCoordinator = coordinator,
            isAppInForeground = { true },
            isVoiceOrRingingActive = { false },
            bridge = playerBridge,
        )

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(1, focusBridge.mediaRequestCount)

        assertTrue(controller.preview("content://tone/transient-loss"))
        assertTrue(controller.isPreviewing.value)
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)

        // External AUDIOFOCUS_LOSS_TRANSIENT stops preview and keeps parcel media PAUSED.
        focusBridge.dispatchTonePreviewFocusLoss(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertFalse(controller.isPreviewing.value)
        assertFalse(coordinator.isTonePreviewFocusActive)
        assertFalse(coordinator.isMediaFocusHeld)
        assertEquals(1, playerBridge.stopCalls)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertEquals(1, focusBridge.mediaRequestCount)
        assertEquals(0, focusBridge.tonePreviewAbandonCount)

        // Delayed AUDIOFOCUS_GAIN abandons the parked preview token and restores parcel media.
        focusBridge.dispatchTonePreviewFocusLoss(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(1, focusBridge.tonePreviewAbandonCount)
        assertTrue(coordinator.isMediaFocusHeld)
        assertEquals(2, focusBridge.mediaRequestCount)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
        assertFalse(controller.isPreviewing.value)
    }

    @Test
    fun externalTransientFocusLossEscalatingToPermanentLossDuringPreviewKeepsParcelMediaPausedUntilRecovery() = runTest {
        val policyBridge = FakePolicyBridge()
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val playerBridge = FakeTonePreviewBridge()
        val controller = NotificationTonePreviewController(
            scope = this,
            policyGate = SystemAudioPolicyGate(policyBridge),
            audioFocusCoordinator = coordinator,
            isAppInForeground = { true },
            isVoiceOrRingingActive = { false },
            bridge = playerBridge,
        )

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertTrue(controller.preview("content://tone/transient-to-perm"))
        assertTrue(controller.isPreviewing.value)

        focusBridge.dispatchTonePreviewFocusLoss(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertFalse(controller.isPreviewing.value)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertEquals(0, focusBridge.tonePreviewAbandonCount)

        // Escalation to AUDIOFOCUS_LOSS abandons parked token and requires explicit recovery.
        focusBridge.dispatchTonePreviewFocusLoss(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(1, focusBridge.tonePreviewAbandonCount)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertEquals(MediaFocusState.PAUSED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(1, focusBridge.mediaRequestCount)

        assertEquals(MediaFocusState.GAINED, coordinator.requestMediaFocusRecovery())
        assertEquals(2, focusBridge.mediaRequestCount)
        assertTrue(coordinator.isMediaFocusHeld)
    }
}
