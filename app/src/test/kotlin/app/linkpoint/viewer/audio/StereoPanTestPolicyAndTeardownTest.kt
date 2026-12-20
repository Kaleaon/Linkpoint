package app.linkpoint.viewer.audio

import android.app.NotificationManager
import android.media.AudioManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
class StereoPanTestPolicyAndTeardownTest {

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

    private val audibleCfg = AudioSettings(
        masterMuted = false,
        masterVolume = 1.0f,
        soundOn = true,
        soundVolume = 0.8f,
    )

    @Test
    fun stereoPanTestSuppressedWhenBackgroundedVoiceOrRingingOrPolicyBlockedOrFocusDenied() {
        val dispatcher = StandardTestDispatcher()
        val testScope = TestScope(dispatcher)
        val policyBridge = FakePolicyBridge()
        val policyGate = SystemAudioPolicyGate(policyBridge)
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val activeJob = AtomicReference<Job?>(null)
        val activeFocusCleanup = AtomicReference<(() -> Unit)?>(null)
        val playInvocations = AtomicInteger(0)

        var inForeground = true
        var voiceOrRinging = false

        fun attempt(): Job? = SoundController.playStereoPanTest(
            cfg = audibleCfg,
            scope = testScope,
            activeJob = activeJob,
            dispatcher = dispatcher,
            policyGate = policyGate,
            audioFocusCoordinator = coordinator,
            isAppInForeground = { inForeground },
            isVoiceOrRingingActive = { voiceOrRinging },
            activeFocusCleanup = activeFocusCleanup,
        ) {
            val _ = playInvocations.incrementAndGet()
        }

        // Backgrounded
        inForeground = false
        assertNull(attempt())
        inForeground = true

        // Voice or ringing active
        voiceOrRinging = true
        assertNull(attempt())
        voiceOrRinging = false

        // Silent mode
        policyBridge.currentRingerMode = AudioManager.RINGER_MODE_SILENT
        assertNull(attempt())

        // Vibrate mode
        policyBridge.currentRingerMode = AudioManager.RINGER_MODE_VIBRATE
        assertNull(attempt())
        policyBridge.currentRingerMode = AudioManager.RINGER_MODE_NORMAL

        // Do Not Disturb
        policyBridge.interruptionFilter = NotificationManager.INTERRUPTION_FILTER_NONE
        assertNull(attempt())
        policyBridge.interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL

        // In-communication audio mode
        policyBridge.currentAudioMode = AudioManager.MODE_IN_COMMUNICATION
        assertNull(attempt())
        policyBridge.currentAudioMode = AudioManager.MODE_NORMAL

        assertEquals(0, focusBridge.tonePreviewRequestCount)

        // Focus denied
        focusBridge.nextTonePreviewResult = AudioManager.AUDIOFOCUS_REQUEST_FAILED
        assertNull(attempt())
        assertEquals(1, focusBridge.tonePreviewRequestCount)
        assertFalse(coordinator.isTonePreviewFocusActive)

        testScope.runCurrent()
        assertEquals(0, playInvocations.get())
    }

    @Test
    fun stereoPanTestAcquiresFocusDucksParcelMediaAndAbandonsOnCompletion() {
        val dispatcher = StandardTestDispatcher()
        val testScope = TestScope(dispatcher)
        val policyBridge = FakePolicyBridge()
        val policyGate = SystemAudioPolicyGate(policyBridge)
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val activeJob = AtomicReference<Job?>(null)
        val activeFocusCleanup = AtomicReference<(() -> Unit)?>(null)
        val gate = CompletableDeferred<Unit>()
        val playInvocations = AtomicInteger(0)

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertTrue(coordinator.isMediaFocusHeld)

        val job = SoundController.playStereoPanTest(
            cfg = audibleCfg,
            scope = testScope,
            activeJob = activeJob,
            dispatcher = dispatcher,
            policyGate = policyGate,
            audioFocusCoordinator = coordinator,
            isAppInForeground = { true },
            isVoiceOrRingingActive = { false },
            activeFocusCleanup = activeFocusCleanup,
        ) {
            val _ = playInvocations.incrementAndGet()
            gate.await()
        }

        assertNotNull(job)
        assertTrue(coordinator.isTonePreviewFocusActive)
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)
        assertEquals(1, focusBridge.tonePreviewRequestCount)

        testScope.runCurrent()
        assertEquals(1, playInvocations.get())
        assertTrue(job!!.isActive)

        val _ = gate.complete(Unit)
        testScope.runCurrent()
        assertTrue(job.isCompleted)
        assertFalse(coordinator.isTonePreviewFocusActive)
        assertEquals(1, focusBridge.tonePreviewAbandonCount)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
        assertNull(activeJob.get())
        assertNull(activeFocusCleanup.get())
    }

    @Test
    fun stereoPanTestCancelsAndAbandonsFocusOnceOnExplicitCancel() {
        val dispatcher = StandardTestDispatcher()
        val testScope = TestScope(dispatcher)
        val policyBridge = FakePolicyBridge()
        val policyGate = SystemAudioPolicyGate(policyBridge)
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val activeJob = AtomicReference<Job?>(null)
        val activeFocusCleanup = AtomicReference<(() -> Unit)?>(null)
        var cleanedUp = false

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))

        val job = SoundController.playStereoPanTest(
            cfg = audibleCfg,
            scope = testScope,
            activeJob = activeJob,
            dispatcher = dispatcher,
            policyGate = policyGate,
            audioFocusCoordinator = coordinator,
            isAppInForeground = { true },
            isVoiceOrRingingActive = { false },
            activeFocusCleanup = activeFocusCleanup,
        ) {
            try {
                awaitCancellation()
            } finally {
                cleanedUp = true
            }
        }

        assertNotNull(job)
        testScope.runCurrent()
        assertTrue(job!!.isActive)
        assertTrue(coordinator.isTonePreviewFocusActive)
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)

        // Explicit cancel synchronously releases focus and cancels the playback job.
        SoundController.cancelStereoPanTest(activeJob, activeFocusCleanup)
        assertFalse(coordinator.isTonePreviewFocusActive)
        assertEquals(1, focusBridge.tonePreviewAbandonCount)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)

        testScope.runCurrent()
        assertTrue(cleanedUp)
        assertTrue(job.isCancelled)
        assertEquals(1, focusBridge.tonePreviewAbandonCount)
        assertNull(activeJob.get())
        assertNull(activeFocusCleanup.get())
    }

    @Test
    fun stereoPanTestCancelsOnPermanentAndTransientFocusLoss() {
        // 1. Permanent AUDIOFOCUS_LOSS
        run {
            val dispatcher = StandardTestDispatcher()
            val testScope = TestScope(dispatcher)
            val focusBridge = FakeFocusBridge()
            val coordinator = AppAudioFocusCoordinator(focusBridge)
            val activeJob = AtomicReference<Job?>(null)
            val activeFocusCleanup = AtomicReference<(() -> Unit)?>(null)
            var cleanedUp = false

            assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))

            val job = SoundController.playStereoPanTest(
                cfg = audibleCfg,
                scope = testScope,
                activeJob = activeJob,
                dispatcher = dispatcher,
                audioFocusCoordinator = coordinator,
                activeFocusCleanup = activeFocusCleanup,
            ) {
                try {
                    awaitCancellation()
                } finally {
                    cleanedUp = true
                }
            }
            assertNotNull(job)
            testScope.runCurrent()
            assertTrue(job!!.isActive)

            focusBridge.dispatchTonePreviewFocusLoss(AudioManager.AUDIOFOCUS_LOSS)
            assertFalse(coordinator.isTonePreviewFocusActive)
            assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
            assertEquals(1, focusBridge.tonePreviewAbandonCount)

            testScope.runCurrent()
            assertTrue(cleanedUp)
            assertTrue(job.isCancelled)
            assertEquals(1, focusBridge.tonePreviewAbandonCount)
            assertNull(activeJob.get())
            assertNull(activeFocusCleanup.get())
        }

        // 2. Transient AUDIOFOCUS_LOSS_TRANSIENT
        run {
            val dispatcher = StandardTestDispatcher()
            val testScope = TestScope(dispatcher)
            val focusBridge = FakeFocusBridge()
            val coordinator = AppAudioFocusCoordinator(focusBridge)
            val activeJob = AtomicReference<Job?>(null)
            val activeFocusCleanup = AtomicReference<(() -> Unit)?>(null)
            var cleanedUp = false

            assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))

            val job = SoundController.playStereoPanTest(
                cfg = audibleCfg,
                scope = testScope,
                activeJob = activeJob,
                dispatcher = dispatcher,
                audioFocusCoordinator = coordinator,
                activeFocusCleanup = activeFocusCleanup,
            ) {
                try {
                    awaitCancellation()
                } finally {
                    cleanedUp = true
                }
            }
            assertNotNull(job)
            testScope.runCurrent()
            assertTrue(job!!.isActive)

            focusBridge.dispatchTonePreviewFocusLoss(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            assertFalse(coordinator.isTonePreviewFocusActive)
            assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)

            testScope.runCurrent()
            assertTrue(cleanedUp)
            assertTrue(job.isCancelled)
            assertNull(activeJob.get())
            assertNull(activeFocusCleanup.get())
        }
    }
}
