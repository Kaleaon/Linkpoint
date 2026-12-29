package app.linkpoint.viewer.voice

import android.app.NotificationManager
import android.media.AudioManager
import android.os.Build
import app.linkpoint.core.voice.IncomingVoiceCall
import app.linkpoint.viewer.IncomingCallAlertMode
import app.linkpoint.viewer.audio.AppAudioFocusCoordinator
import app.linkpoint.viewer.audio.MediaFocusState
import app.linkpoint.viewer.audio.SystemAudioPolicyGate
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.incomingCallAlertSnapshots
import app.linkpoint.viewer.resolveIncomingCallAlertMode
import app.linkpoint.viewer.resolveTelecomIncomingCall
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.Executor

@OptIn(ExperimentalCoroutinesApi::class)
class IncomingCallRingtoneAndRoutingTest {

    private class FakeRingtoneBridge : IncomingCallRingtoneController.RingtonePlayerBridge {
        var playCalls = 0
        var stopCalls = 0
        val activeTokens = LinkedHashSet<Long>()
        val stoppedTokens = mutableListOf<Long>()
        val playedUris = mutableListOf<String?>()
        var onPlay: ((Long) -> Unit)? = null
        var onStop: ((Long) -> Unit)? = null

        override fun play(token: Long, uriString: String?): Boolean {
            playCalls++
            playedUris += uriString
            onPlay?.invoke(token)
            val _ = activeTokens.add(token)
            return true
        }

        override fun stop(token: Long) {
            stoppedTokens += token
            if (activeTokens.remove(token)) {
                stopCalls++
                onStop?.invoke(token)
            }
        }
    }

    private class FakeFocusBridge : AppAudioFocusCoordinator.FocusBridge {
        var voiceRequestCount = 0
        var voiceAbandonCount = 0
        var ringtoneRequestCount = 0
        var ringtoneAbandonCount = 0
        var mediaRequestCount = 0
        var mediaAbandonCount = 0
        private val activeVoiceTokens = LinkedHashSet<Long>()
        private val activeRingtoneListeners = LinkedHashMap<Long, (Int) -> Unit>()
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
            val _ = activeRingtoneListeners.put(token, onFocusChange)
            return AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }

        override fun abandonRingtoneFocus(token: Long) {
            if (activeRingtoneListeners.remove(token) != null) {
                ringtoneAbandonCount++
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

        fun dispatchRingtoneFocusLoss(change: Int) {
            activeRingtoneListeners.values.lastOrNull()?.invoke(change)
        }
    }

    private fun sampleCall(callId: String = "call-1"): IncomingVoiceCall = IncomingVoiceCall(
        callId = callId,
        sessionId = UUID.randomUUID(),
        callerName = "Aria Lindqvist",
        sessionName = "Aria Lindqvist",
    )

    @Test
    fun `foreground ringtone ducks parcel media and restores it cleanly when stopped without accepting`() {
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val ringtoneBridge = FakeRingtoneBridge()
        val controller = IncomingCallRingtoneController(
            audioFocusCoordinator = coordinator,
            bridge = ringtoneBridge,
        )

        // Start parcel media first.
        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertTrue(coordinator.isMediaFocusHeld)

        // Incoming foreground call starts ringing -> ducks parcel media.
        controller.start("call-1")
        assertTrue(controller.isRinging.value)
        assertTrue(coordinator.isRingtoneFocusActive)
        assertEquals(1, ringtoneBridge.playCalls)
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)

        // Repeated start for the same call is idempotent.
        controller.start("call-1")
        assertEquals(1, ringtoneBridge.playCalls)

        // Stopping on silence / decline / timeout stops ringtone and restores parcel media.
        controller.stop()
        assertFalse(controller.isRinging.value)
        assertFalse(coordinator.isRingtoneFocusActive)
        assertEquals(1, ringtoneBridge.stopCalls)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
        assertTrue(coordinator.isMediaFocusHeld)

        // Repeated stop is idempotent.
        controller.stop()
        assertEquals(1, ringtoneBridge.stopCalls)
        assertEquals(1, focusBridge.ringtoneAbandonCount)
    }

    @Test
    fun `stopping ringtone when voice accepts keeps parcel media ducked`() {
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val ringtoneBridge = FakeRingtoneBridge()
        val controller = IncomingCallRingtoneController(
            audioFocusCoordinator = coordinator,
            bridge = ringtoneBridge,
        )

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        controller.start("call-accept")
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)

        // Voice takes over before ringtone abandons focus.
        val voiceOwner = Any()
        assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, coordinator.requestVoiceFocus(voiceOwner) {})
        controller.stop()

        assertFalse(controller.isRinging.value)
        assertTrue(coordinator.isVoiceFocusActive)
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)
    }

    @Test
    fun `external audio focus loss stops foreground ringtone`() {
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val ringtoneBridge = FakeRingtoneBridge()
        val controller = IncomingCallRingtoneController(
            audioFocusCoordinator = coordinator,
            bridge = ringtoneBridge,
        )

        controller.start("call-ext-loss")
        assertTrue(controller.isRinging.value)

        focusBridge.dispatchRingtoneFocusLoss(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertFalse(controller.isRinging.value)
        assertEquals(1, ringtoneBridge.stopCalls)
    }

    @Test
    fun `alert routing suppresses foreground ringtone and background notifications on DND or toggle off`() {
        val call = sampleCall("call-42")

        // Foreground + allowed -> foreground ringtone only.
        assertEquals(
            IncomingCallAlertMode.FOREGROUND_RINGTONE,
            resolveIncomingCallAlertMode(
                incoming = call,
                doNotDisturb = false,
                notifyIncomingVoiceCalls = true,
                appInForeground = true,
                silencedCallId = null,
            ),
        )

        // Background + allowed -> background CallStyle notification.
        assertEquals(
            IncomingCallAlertMode.BACKGROUND_NOTIFICATION,
            resolveIncomingCallAlertMode(
                incoming = call,
                doNotDisturb = false,
                notifyIncomingVoiceCalls = true,
                appInForeground = false,
                silencedCallId = null,
            ),
        )

        // Do Not Disturb suppresses both foreground ringing and background notifications.
        assertEquals(
            IncomingCallAlertMode.NONE,
            resolveIncomingCallAlertMode(
                incoming = call,
                doNotDisturb = true,
                notifyIncomingVoiceCalls = true,
                appInForeground = true,
                silencedCallId = null,
            ),
        )
        assertEquals(
            IncomingCallAlertMode.NONE,
            resolveIncomingCallAlertMode(
                incoming = call,
                doNotDisturb = true,
                notifyIncomingVoiceCalls = true,
                appInForeground = false,
                silencedCallId = null,
            ),
        )

        // Incoming Voice Calls toggle off suppresses both foreground ringing and background notifications.
        assertEquals(
            IncomingCallAlertMode.NONE,
            resolveIncomingCallAlertMode(
                incoming = call,
                doNotDisturb = false,
                notifyIncomingVoiceCalls = false,
                appInForeground = true,
                silencedCallId = null,
            ),
        )
        assertEquals(
            IncomingCallAlertMode.NONE,
            resolveIncomingCallAlertMode(
                incoming = call,
                doNotDisturb = false,
                notifyIncomingVoiceCalls = false,
                appInForeground = false,
                silencedCallId = null,
            ),
        )

        // Silence mutes the current call without dismissing it, while a new call rings again.
        assertEquals(
            IncomingCallAlertMode.NONE,
            resolveIncomingCallAlertMode(
                incoming = call,
                doNotDisturb = false,
                notifyIncomingVoiceCalls = true,
                appInForeground = true,
                silencedCallId = "call-42",
            ),
        )
        assertEquals(
            IncomingCallAlertMode.FOREGROUND_RINGTONE,
            resolveIncomingCallAlertMode(
                incoming = sampleCall("call-99"),
                doNotDisturb = false,
                notifyIncomingVoiceCalls = true,
                appInForeground = true,
                silencedCallId = "call-42",
            ),
        )

        // No incoming call -> NONE.
        assertEquals(
            IncomingCallAlertMode.NONE,
            resolveIncomingCallAlertMode(
                incoming = null,
                doNotDisturb = false,
                notifyIncomingVoiceCalls = true,
                appInForeground = true,
                silencedCallId = null,
            ),
        )
    }

    @Test
    fun `foreground ringtone under OS Silent Vibrate or DND neither plays audio nor ducks parcel music`() {
        val policyBridge = object : SystemAudioPolicyGate.PolicyBridge {
            var currentAudioMode: Int = AudioManager.MODE_NORMAL
            var currentRingerMode: Int = AudioManager.RINGER_MODE_NORMAL
            var interruptionFilter: Int = NotificationManager.INTERRUPTION_FILTER_ALL
            override fun getAudioMode(): Int = currentAudioMode
            override fun getRingerMode(): Int = currentRingerMode
            override fun getCurrentInterruptionFilter(): Int = interruptionFilter
            override fun isSoundEffectsEnabled(): Boolean = true
        }
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val ringtoneBridge = FakeRingtoneBridge()
        val controller = IncomingCallRingtoneController(
            audioFocusCoordinator = coordinator,
            bridge = ringtoneBridge,
            policyGate = SystemAudioPolicyGate(policyBridge),
        )

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertTrue(coordinator.isMediaFocusHeld)

        // OS Silent
        policyBridge.currentRingerMode = AudioManager.RINGER_MODE_SILENT
        controller.start("call-silent")
        // OS Vibrate
        policyBridge.currentRingerMode = AudioManager.RINGER_MODE_VIBRATE
        controller.start("call-vibrate")
        policyBridge.currentRingerMode = AudioManager.RINGER_MODE_NORMAL

        // OS Do Not Disturb
        for (filter in listOf(
            NotificationManager.INTERRUPTION_FILTER_NONE,
            NotificationManager.INTERRUPTION_FILTER_ALARMS,
            NotificationManager.INTERRUPTION_FILTER_PRIORITY,
        )) {
            policyBridge.interruptionFilter = filter
            controller.start("call-dnd-$filter")
        }

        assertFalse(controller.isRinging.value)
        assertFalse(coordinator.isRingtoneFocusActive)
        assertEquals(0, ringtoneBridge.playCalls)
        assertEquals(0, focusBridge.ringtoneRequestCount)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
        assertTrue(coordinator.isMediaFocusHeld)
    }

    @Test
    fun `foreground ringtone does not start when voice focus is already active`() {
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val ringtoneBridge = FakeRingtoneBridge()
        val controller = IncomingCallRingtoneController(
            audioFocusCoordinator = coordinator,
            bridge = ringtoneBridge,
        )

        val voiceOwner = Any()
        assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, coordinator.requestVoiceFocus(voiceOwner) {})
        controller.start("call-during-voice")

        assertFalse(controller.isRinging.value)
        assertFalse(coordinator.isRingtoneFocusActive)
        assertEquals(0, ringtoneBridge.playCalls)
        assertEquals(0, focusBridge.ringtoneRequestCount)
        assertTrue(coordinator.isVoiceFocusActive)
    }

    @Test
    fun `foreground ringtone is suppressed during MODE_RINGTONE and other non-normal audio modes without ducking parcel music`() {
        val policyBridge = object : SystemAudioPolicyGate.PolicyBridge {
            var currentAudioMode: Int = AudioManager.MODE_NORMAL
            override fun getAudioMode(): Int = currentAudioMode
            override fun getRingerMode(): Int = AudioManager.RINGER_MODE_NORMAL
            override fun getCurrentInterruptionFilter(): Int = NotificationManager.INTERRUPTION_FILTER_ALL
            override fun isSoundEffectsEnabled(): Boolean = true
        }
        val policyGate = SystemAudioPolicyGate(policyBridge)
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val ringtoneBridge = FakeRingtoneBridge()
        val controller = IncomingCallRingtoneController(
            audioFocusCoordinator = coordinator,
            bridge = ringtoneBridge,
            policyGate = policyGate,
        )

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertTrue(coordinator.isMediaFocusHeld)

        for (blockedMode in listOf(
            AudioManager.MODE_RINGTONE,
            AudioManager.MODE_IN_CALL,
            AudioManager.MODE_IN_COMMUNICATION,
            AudioManager.MODE_CALL_SCREENING,
        )) {
            policyBridge.currentAudioMode = blockedMode
            assertFalse("Expected audio mode $blockedMode to suppress incoming ringtone", policyGate.allowsIncomingRingtone())
            controller.start("call-mode-$blockedMode")
        }

        assertFalse(controller.isRinging.value)
        assertFalse(coordinator.isRingtoneFocusActive)
        assertEquals(0, ringtoneBridge.playCalls)
        assertEquals(0, focusBridge.ringtoneRequestCount)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
        assertTrue(coordinator.isMediaFocusHeld)

        // Normal mode allows incoming ringtone again.
        policyBridge.currentAudioMode = AudioManager.MODE_NORMAL
        assertTrue(policyGate.allowsIncomingRingtone())
        controller.start("call-mode-normal")
        assertTrue(controller.isRinging.value)
        assertEquals(1, ringtoneBridge.playCalls)
        controller.stop()
    }

    @Test
    fun `external permanent focus loss stops foreground ringtone and keeps parcel media paused until recovery`() {
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val ringtoneBridge = FakeRingtoneBridge()
        val controller = IncomingCallRingtoneController(
            audioFocusCoordinator = coordinator,
            bridge = ringtoneBridge,
        )

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(1, focusBridge.mediaRequestCount)

        controller.start("call-perm-loss")
        assertTrue(controller.isRinging.value)
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)

        // External app triggers AUDIOFOCUS_LOSS -> ringtone stops and parcel media stays PAUSED.
        focusBridge.dispatchRingtoneFocusLoss(AudioManager.AUDIOFOCUS_LOSS)
        assertFalse(controller.isRinging.value)
        assertFalse(coordinator.isRingtoneFocusActive)
        assertFalse(coordinator.isMediaFocusHeld)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertEquals(1, focusBridge.mediaRequestCount)
        assertEquals(1, ringtoneBridge.stopCalls)

        // Explicit user recovery restores parcel media focus.
        assertEquals(MediaFocusState.GAINED, coordinator.requestMediaFocusRecovery())
        assertEquals(2, focusBridge.mediaRequestCount)
        assertTrue(coordinator.isMediaFocusHeld)
    }

    @Test
    fun `superseded ringtone start orphan cleanup preserves newer ringtone playback and focus`() {
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val ringtoneBridge = FakeRingtoneBridge()
        val controller = IncomingCallRingtoneController(
            audioFocusCoordinator = coordinator,
            bridge = ringtoneBridge,
        )

        var firstToken = -1L
        ringtoneBridge.onPlay = { token ->
            if (firstToken == -1L) {
                firstToken = token
                // Simulate a second incoming call interleaving while the first call is in bridge.play().
                controller.start("call-second")
            }
        }

        controller.start("call-first")

        assertTrue(controller.isRinging.value)
        assertTrue(coordinator.isRingtoneFocusActive)
        assertFalse(firstToken in ringtoneBridge.activeTokens)
        assertEquals(1, ringtoneBridge.activeTokens.size)

        controller.stop()
        assertFalse(controller.isRinging.value)
        assertFalse(coordinator.isRingtoneFocusActive)
        assertTrue(ringtoneBridge.activeTokens.isEmpty())
    }

    @Test
    fun `start runs bridge play off caller thread and stops cleanly when canceled mid-start`() {
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val ringtoneBridge = FakeRingtoneBridge()
        val playEntered = java.util.concurrent.CountDownLatch(1)
        val allowPlayFinish = java.util.concurrent.CountDownLatch(1)
        val stoppedAfterPlay = java.util.concurrent.CountDownLatch(1)
        val playThreadName = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val callerThreadName = Thread.currentThread().name

        ringtoneBridge.onPlay = {
            playThreadName.set(Thread.currentThread().name)
            playEntered.countDown()
            assertTrue(allowPlayFinish.await(5, java.util.concurrent.TimeUnit.SECONDS))
        }
        ringtoneBridge.onStop = {
            stoppedAfterPlay.countDown()
        }

        val executor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "incoming-ringtone-io-test")
        }
        val ioDispatcher = executor.asCoroutineDispatcher()
        val controllerScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + ioDispatcher)
        try {
            val controller = IncomingCallRingtoneController(
                audioFocusCoordinator = coordinator,
                bridge = ringtoneBridge,
                scope = controllerScope,
                ioDispatcher = ioDispatcher,
            )

            controller.start("call-async-cancel")
            assertTrue("bridge.play should start on IO dispatcher", playEntered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(
                "bridge.play must execute off caller thread",
                playThreadName.get() != null && playThreadName.get() != callerThreadName,
            )

            // Stop while bridge.play is still in flight on IO.
            controller.stop()
            allowPlayFinish.countDown()

            assertTrue(
                "Canceled mid-start ringtone must stop immediately",
                stoppedAfterPlay.await(5, java.util.concurrent.TimeUnit.SECONDS),
            )
            assertFalse(controller.isRinging.value)
            assertFalse(coordinator.isRingtoneFocusActive)
            assertTrue("Canceled mid-start ringtone must stop immediately", ringtoneBridge.activeTokens.isEmpty())
            assertEquals(1, focusBridge.ringtoneAbandonCount)
        } finally {
            controllerScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            ioDispatcher.close()
            val _ = executor.shutdownNow()
        }
    }

    @Test
    fun `foreground ringtone forwards custom URI, falls back to null default, and suppresses silent without acquiring focus`() {
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val ringtoneBridge = FakeRingtoneBridge()
        var configuredUri: String? = "content://media/internal/audio/media/77"
        val controller = IncomingCallRingtoneController(
            audioFocusCoordinator = coordinator,
            bridge = ringtoneBridge,
            ringtoneUriProvider = { configuredUri },
        )

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))

        // Custom URI is passed through to the ringtone bridge.
        controller.start("call-custom")
        assertTrue(controller.isRinging.value)
        assertEquals(listOf("content://media/internal/audio/media/77"), ringtoneBridge.playedUris)
        controller.stop()

        // Null URI falls back to default ringtone.
        configuredUri = null
        controller.start("call-default")
        assertTrue(controller.isRinging.value)
        assertNull(ringtoneBridge.playedUris.last())
        controller.stop()

        val focusRequestsBeforeSilent = focusBridge.ringtoneRequestCount
        val playCallsBeforeSilent = ringtoneBridge.playCalls

        // Silent sentinel suppresses playback and skips ringtone audio focus acquisition & media ducking.
        configuredUri = Prefs.NOTIFICATION_TONE_SILENT
        controller.start("call-silent-pref")
        assertFalse(controller.isRinging.value)
        assertFalse(coordinator.isRingtoneFocusActive)
        assertEquals(playCallsBeforeSilent, ringtoneBridge.playCalls)
        assertEquals(focusRequestsBeforeSilent, focusBridge.ringtoneRequestCount)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
    }

    @Test
    fun `alert routing defers foreground handoff while policy cache is cold without delaying cancel or silence`() {
        val call = sampleCall("call-warmup")

        assertEquals(
            IncomingCallAlertMode.PENDING_POLICY_WARMUP,
            resolveIncomingCallAlertMode(
                incoming = call,
                doNotDisturb = false,
                notifyIncomingVoiceCalls = true,
                appInForeground = true,
                silencedCallId = null,
                audioPolicyWarm = false,
            ),
        )
        assertEquals(
            IncomingCallAlertMode.NONE,
            resolveIncomingCallAlertMode(
                incoming = null,
                doNotDisturb = false,
                notifyIncomingVoiceCalls = true,
                appInForeground = true,
                silencedCallId = null,
                audioPolicyWarm = false,
            ),
        )
        assertEquals(
            IncomingCallAlertMode.NONE,
            resolveIncomingCallAlertMode(
                incoming = call,
                doNotDisturb = false,
                notifyIncomingVoiceCalls = true,
                appInForeground = true,
                silencedCallId = call.callId,
                audioPolicyWarm = false,
            ),
        )
        assertEquals(
            IncomingCallAlertMode.NONE,
            resolveIncomingCallAlertMode(
                incoming = call,
                doNotDisturb = true,
                notifyIncomingVoiceCalls = true,
                appInForeground = true,
                silencedCallId = null,
                audioPolicyWarm = false,
            ),
        )
    }

    @Test
    fun `resuming from background with cold cache keeps notification until warmup completes then rings`() = runTest {
        val pendingRefreshTasks = ArrayList<Runnable>()
        val manualExecutor = Executor { runnable ->
            val _ = pendingRefreshTasks.add(runnable)
        }
        val policyBridge = SystemAudioPolicyGate.AndroidPolicyBridge(
            audioModeProvider = { AudioManager.MODE_NORMAL },
            ringerModeProvider = { AudioManager.RINGER_MODE_NORMAL },
            interruptionFilterProvider = { NotificationManager.INTERRUPTION_FILTER_ALL },
            soundEffectsEnabledProvider = { true },
            clockMs = { 1_000L },
            ttlMs = 2_000L,
            refreshExecutor = manualExecutor,
            sdkInt = Build.VERSION_CODES.S,
        )
        val policyGate = SystemAudioPolicyGate(policyBridge)
        val focusBridge = FakeFocusBridge()
        val focusCoordinator = AppAudioFocusCoordinator(focusBridge)
        val ringtoneBridge = FakeRingtoneBridge()
        val ringtoneController = IncomingCallRingtoneController(
            audioFocusCoordinator = focusCoordinator,
            bridge = ringtoneBridge,
            policyGate = policyGate,
        )

        val incomingCall = MutableStateFlow<IncomingVoiceCall?>(sampleCall("call-bg-resume"))
        val doNotDisturb = MutableStateFlow(false)
        val notifyIncoming = MutableStateFlow(true)
        val appInForeground = MutableStateFlow(false)
        val silencedCallId = MutableStateFlow<String?>(null)

        var notificationVisible = false
        var dismissCount = 0

        val job = launch {
            incomingCallAlertSnapshots(
                incomingCall = incomingCall,
                doNotDisturb = doNotDisturb,
                notifyIncomingVoiceCalls = notifyIncoming,
                appInForeground = appInForeground,
                silencedIncomingCallId = silencedCallId,
                audioPolicyState = policyGate.policyState,
            ).collect { snap ->
                val mode = resolveIncomingCallAlertMode(
                    incoming = snap.incoming,
                    doNotDisturb = snap.doNotDisturb,
                    notifyIncomingVoiceCalls = snap.notifyIncomingVoiceCalls,
                    appInForeground = snap.appInForeground,
                    silencedCallId = snap.silencedCallId,
                    audioPolicyWarm = snap.audioPolicyState.isCacheWarm,
                )
                when (mode) {
                    IncomingCallAlertMode.FOREGROUND_RINGTONE -> {
                        notificationVisible = false
                        dismissCount++
                        snap.incoming?.let { ringtoneController.start(it.callId) }
                    }

                    IncomingCallAlertMode.PENDING_POLICY_WARMUP -> {
                        ringtoneController.stop()
                    }

                    IncomingCallAlertMode.BACKGROUND_NOTIFICATION -> {
                        ringtoneController.stop()
                        if (snap.incoming != null) {
                            notificationVisible = true
                        }
                    }

                    IncomingCallAlertMode.NONE -> {
                        ringtoneController.stop()
                        notificationVisible = false
                        dismissCount++
                    }
                }
            }
        }

        // Backgrounded with incoming call -> notification is visible, ringtone is stopped.
        policyGate.invalidateCachedState()
        runCurrent()
        assertTrue(notificationVisible)
        assertFalse(ringtoneController.isRinging.value)
        assertEquals(0, ringtoneBridge.playCalls)

        // Resume to foreground while policy cache is cold -> notification stays visible, no premature start.
        appInForeground.value = true
        policyGate.warmUpAsync()
        runCurrent()
        assertTrue(notificationVisible)
        assertEquals(0, dismissCount)
        assertFalse(ringtoneController.isRinging.value)
        assertEquals(0, ringtoneBridge.playCalls)
        assertEquals(0, focusBridge.ringtoneRequestCount)

        // Background warmup completes -> notification dismissed and foreground ringtone starts.
        assertEquals(1, pendingRefreshTasks.size)
        pendingRefreshTasks.removeAt(0).run()
        runCurrent()
        assertFalse(notificationVisible)
        assertEquals(1, dismissCount)
        assertTrue(ringtoneController.isRinging.value)
        assertEquals(1, ringtoneBridge.playCalls)
        assertEquals(1, focusBridge.ringtoneRequestCount)

        job.cancel()
        ringtoneController.stop()
    }

    @Test
    fun `resuming from background under OS Silent or DND dismisses notification once warm without ringing`() = runTest {
        var ringerMode = AudioManager.RINGER_MODE_SILENT
        var interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL
        val pendingRefreshTasks = ArrayList<Runnable>()
        val manualExecutor = Executor { runnable ->
            val _ = pendingRefreshTasks.add(runnable)
        }
        val policyBridge = SystemAudioPolicyGate.AndroidPolicyBridge(
            audioModeProvider = { AudioManager.MODE_NORMAL },
            ringerModeProvider = { ringerMode },
            interruptionFilterProvider = { interruptionFilter },
            soundEffectsEnabledProvider = { true },
            clockMs = { 1_000L },
            ttlMs = 2_000L,
            refreshExecutor = manualExecutor,
            sdkInt = Build.VERSION_CODES.S,
        )
        val policyGate = SystemAudioPolicyGate(policyBridge)
        val focusBridge = FakeFocusBridge()
        val focusCoordinator = AppAudioFocusCoordinator(focusBridge)
        val ringtoneBridge = FakeRingtoneBridge()
        val ringtoneController = IncomingCallRingtoneController(
            audioFocusCoordinator = focusCoordinator,
            bridge = ringtoneBridge,
            policyGate = policyGate,
        )

        assertEquals(MediaFocusState.GAINED, focusCoordinator.setMediaPlaybackWanted(true))

        val incomingCall = MutableStateFlow<IncomingVoiceCall?>(sampleCall("call-bg-silent"))
        val doNotDisturb = MutableStateFlow(false)
        val notifyIncoming = MutableStateFlow(true)
        val appInForeground = MutableStateFlow(false)
        val silencedCallId = MutableStateFlow<String?>(null)

        var notificationVisible = false

        val job = launch {
            incomingCallAlertSnapshots(
                incomingCall = incomingCall,
                doNotDisturb = doNotDisturb,
                notifyIncomingVoiceCalls = notifyIncoming,
                appInForeground = appInForeground,
                silencedIncomingCallId = silencedCallId,
                audioPolicyState = policyGate.policyState,
            ).collect { snap ->
                val mode = resolveIncomingCallAlertMode(
                    incoming = snap.incoming,
                    doNotDisturb = snap.doNotDisturb,
                    notifyIncomingVoiceCalls = snap.notifyIncomingVoiceCalls,
                    appInForeground = snap.appInForeground,
                    silencedCallId = snap.silencedCallId,
                    audioPolicyWarm = snap.audioPolicyState.isCacheWarm,
                )
                when (mode) {
                    IncomingCallAlertMode.FOREGROUND_RINGTONE -> {
                        notificationVisible = false
                        snap.incoming?.let { ringtoneController.start(it.callId) }
                    }

                    IncomingCallAlertMode.PENDING_POLICY_WARMUP -> {
                        ringtoneController.stop()
                    }

                    IncomingCallAlertMode.BACKGROUND_NOTIFICATION -> {
                        ringtoneController.stop()
                        if (snap.incoming != null) {
                            notificationVisible = true
                        }
                    }

                    IncomingCallAlertMode.NONE -> {
                        ringtoneController.stop()
                        notificationVisible = false
                    }
                }
            }
        }

        policyGate.invalidateCachedState()
        runCurrent()
        assertTrue(notificationVisible)

        // Foreground resume under OS Silent -> waits until warm, then dismisses without ringing or focus.
        appInForeground.value = true
        policyGate.warmUpAsync()
        runCurrent()
        assertTrue(notificationVisible)

        pendingRefreshTasks.removeAt(0).run()
        runCurrent()
        assertFalse(notificationVisible)
        assertFalse(ringtoneController.isRinging.value)
        assertEquals(0, ringtoneBridge.playCalls)
        assertEquals(0, focusBridge.ringtoneRequestCount)
        assertEquals(MediaFocusState.GAINED, focusCoordinator.mediaFocusState.value)

        // Repeat with OS DND blocking alerts on a subsequent background -> foreground cycle.
        appInForeground.value = false
        policyGate.invalidateCachedState()
        runCurrent()
        assertTrue(notificationVisible)

        ringerMode = AudioManager.RINGER_MODE_NORMAL
        interruptionFilter = NotificationManager.INTERRUPTION_FILTER_PRIORITY
        appInForeground.value = true
        policyGate.warmUpAsync()
        runCurrent()
        assertTrue(notificationVisible)

        pendingRefreshTasks.removeAt(0).run()
        runCurrent()
        assertFalse(notificationVisible)
        assertFalse(ringtoneController.isRinging.value)
        assertEquals(0, ringtoneBridge.playCalls)
        assertEquals(0, focusBridge.ringtoneRequestCount)
        assertEquals(MediaFocusState.GAINED, focusCoordinator.mediaFocusState.value)

        job.cancel()
        ringtoneController.stop()
    }

    @Test
    fun `policy update to Silent or cellular audio mode stops active foreground ringtone immediately`() = runTest {
        var ringerMode = AudioManager.RINGER_MODE_NORMAL
        val pendingRefreshTasks = ArrayList<Runnable>()
        val manualExecutor = Executor { runnable ->
            val _ = pendingRefreshTasks.add(runnable)
        }
        var onPolicyChangedCallback: (() -> Unit)? = null
        var onAudioModeChangedCallback: ((Int) -> Unit)? = null
        val fakeObserverHandle = object : SystemAudioPolicyGate.AndroidPolicyBridge.ObserverHandle {
            override fun register(
                onPolicyChanged: () -> Unit,
                onAudioModeChanged: (Int) -> Unit,
            ) {
                onPolicyChangedCallback = onPolicyChanged
                onAudioModeChangedCallback = onAudioModeChanged
            }

            override fun unregister() {
                onPolicyChangedCallback = null
                onAudioModeChangedCallback = null
            }
        }
        val policyBridge = SystemAudioPolicyGate.AndroidPolicyBridge(
            audioModeProvider = { AudioManager.MODE_NORMAL },
            ringerModeProvider = { ringerMode },
            interruptionFilterProvider = { NotificationManager.INTERRUPTION_FILTER_ALL },
            soundEffectsEnabledProvider = { true },
            clockMs = { 1_000L },
            ttlMs = 2_000L,
            refreshExecutor = manualExecutor,
            sdkInt = Build.VERSION_CODES.S,
            observerHandle = fakeObserverHandle,
        )
        val policyGate = SystemAudioPolicyGate(policyBridge)
        policyGate.startObserving()
        policyGate.warmUpAsync()
        pendingRefreshTasks.removeAt(0).run()

        val focusBridge = FakeFocusBridge()
        val focusCoordinator = AppAudioFocusCoordinator(focusBridge)
        val ringtoneBridge = FakeRingtoneBridge()
        val ringtoneController = IncomingCallRingtoneController(
            audioFocusCoordinator = focusCoordinator,
            bridge = ringtoneBridge,
            policyGate = policyGate,
        )

        val incomingCall = MutableStateFlow<IncomingVoiceCall?>(sampleCall("call-live-mute"))
        val doNotDisturb = MutableStateFlow(false)
        val notifyIncoming = MutableStateFlow(true)
        val appInForeground = MutableStateFlow(true)
        val silencedCallId = MutableStateFlow<String?>(null)

        val job = launch {
            incomingCallAlertSnapshots(
                incomingCall = incomingCall,
                doNotDisturb = doNotDisturb,
                notifyIncomingVoiceCalls = notifyIncoming,
                appInForeground = appInForeground,
                silencedIncomingCallId = silencedCallId,
                audioPolicyState = policyGate.policyState,
            ).collect { snap ->
                val mode = resolveIncomingCallAlertMode(
                    incoming = snap.incoming,
                    doNotDisturb = snap.doNotDisturb,
                    notifyIncomingVoiceCalls = snap.notifyIncomingVoiceCalls,
                    appInForeground = snap.appInForeground,
                    silencedCallId = snap.silencedCallId,
                    audioPolicyWarm = snap.audioPolicyState.isCacheWarm,
                )
                if (mode == IncomingCallAlertMode.FOREGROUND_RINGTONE && snap.incoming != null) {
                    ringtoneController.start(snap.incoming.callId)
                } else {
                    ringtoneController.stop()
                }
            }
        }

        runCurrent()
        assertTrue(ringtoneController.isRinging.value)
        assertEquals(1, ringtoneBridge.playCalls)

        // User mutes phone to Silent while ringing -> stops promptly.
        ringerMode = AudioManager.RINGER_MODE_SILENT
        onPolicyChangedCallback?.invoke()
        pendingRefreshTasks.removeAt(0).run()
        runCurrent()
        assertFalse(ringtoneController.isRinging.value)
        assertFalse(focusCoordinator.isRingtoneFocusActive)
        assertEquals(1, ringtoneBridge.stopCalls)

        // Restoring normal ringer mode resumes ringing.
        ringerMode = AudioManager.RINGER_MODE_NORMAL
        onPolicyChangedCallback?.invoke()
        pendingRefreshTasks.removeAt(0).run()
        runCurrent()
        assertTrue(ringtoneController.isRinging.value)
        assertEquals(2, ringtoneBridge.playCalls)

        // Live API 31+ cellular call audio mode change stops ringing immediately without extra IPC.
        onAudioModeChangedCallback?.invoke(AudioManager.MODE_IN_COMMUNICATION)
        runCurrent()
        assertFalse(ringtoneController.isRinging.value)
        assertFalse(focusCoordinator.isRingtoneFocusActive)
        assertEquals(2, ringtoneBridge.stopCalls)
        assertEquals(0, pendingRefreshTasks.size)

        job.cancel()
        ringtoneController.stop()
    }

    @Test
    fun `external transient focus loss stops foreground ringtone and defers parcel media restore until gain`() {
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val ringtoneBridge = FakeRingtoneBridge()
        val controller = IncomingCallRingtoneController(
            audioFocusCoordinator = coordinator,
            bridge = ringtoneBridge,
        )

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(1, focusBridge.mediaRequestCount)

        controller.start("call-transient-loss")
        assertTrue(controller.isRinging.value)
        assertEquals(MediaFocusState.DUCKED, coordinator.mediaFocusState.value)

        // External AUDIOFOCUS_LOSS_TRANSIENT stops ringtone without stealing media focus back.
        focusBridge.dispatchRingtoneFocusLoss(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertFalse(controller.isRinging.value)
        assertFalse(coordinator.isRingtoneFocusActive)
        assertFalse(coordinator.isMediaFocusHeld)
        assertEquals(1, ringtoneBridge.stopCalls)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertEquals(1, focusBridge.mediaRequestCount)
        assertEquals(0, focusBridge.ringtoneAbandonCount)

        // Delayed AUDIOFOCUS_GAIN abandons the parked ringtone token and restores parcel media.
        focusBridge.dispatchRingtoneFocusLoss(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(1, focusBridge.ringtoneAbandonCount)
        assertTrue(coordinator.isMediaFocusHeld)
        assertEquals(2, focusBridge.mediaRequestCount)
        assertEquals(MediaFocusState.GAINED, coordinator.mediaFocusState.value)
        assertFalse(controller.isRinging.value)
    }

    @Test
    fun `external transient focus loss escalating to permanent loss keeps parcel media paused until recovery`() {
        val focusBridge = FakeFocusBridge()
        val coordinator = AppAudioFocusCoordinator(focusBridge)
        val ringtoneBridge = FakeRingtoneBridge()
        val controller = IncomingCallRingtoneController(
            audioFocusCoordinator = coordinator,
            bridge = ringtoneBridge,
        )

        assertEquals(MediaFocusState.GAINED, coordinator.setMediaPlaybackWanted(true))
        controller.start("call-transient-to-perm")
        assertTrue(controller.isRinging.value)

        focusBridge.dispatchRingtoneFocusLoss(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertFalse(controller.isRinging.value)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertEquals(0, focusBridge.ringtoneAbandonCount)

        // Escalation to AUDIOFOCUS_LOSS abandons parked token and requires explicit recovery.
        focusBridge.dispatchRingtoneFocusLoss(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(1, focusBridge.ringtoneAbandonCount)
        assertEquals(MediaFocusState.PAUSED, coordinator.mediaFocusState.value)
        assertEquals(MediaFocusState.PAUSED, coordinator.setMediaPlaybackWanted(true))
        assertEquals(1, focusBridge.mediaRequestCount)

        assertEquals(MediaFocusState.GAINED, coordinator.requestMediaFocusRecovery())
        assertEquals(2, focusBridge.mediaRequestCount)
        assertTrue(coordinator.isMediaFocusHeld)
    }

    @Test
    fun `resolveTelecomIncomingCall suppresses incoming call on DND, alert toggle off, or matching silence`() {
        val call = sampleCall("call-telecom-1")

        // Allowed when DND is off, alerts are enabled, and call is not silenced.
        assertEquals(
            call,
            resolveTelecomIncomingCall(
                incoming = call,
                doNotDisturb = false,
                notifyIncomingVoiceCalls = true,
                silencedCallId = null,
            ),
        )

        // Silencing a different call ID does not suppress this call.
        assertEquals(
            call,
            resolveTelecomIncomingCall(
                incoming = call,
                doNotDisturb = false,
                notifyIncomingVoiceCalls = true,
                silencedCallId = "call-other",
            ),
        )

        // Null incoming call stays null.
        assertNull(
            resolveTelecomIncomingCall(
                incoming = null,
                doNotDisturb = false,
                notifyIncomingVoiceCalls = true,
                silencedCallId = null,
            ),
        )

        // Do Not Disturb suppresses Telecom incoming call registration.
        assertNull(
            resolveTelecomIncomingCall(
                incoming = call,
                doNotDisturb = true,
                notifyIncomingVoiceCalls = true,
                silencedCallId = null,
            ),
        )

        // Incoming voice call alerts toggle off suppresses Telecom incoming call registration.
        assertNull(
            resolveTelecomIncomingCall(
                incoming = call,
                doNotDisturb = false,
                notifyIncomingVoiceCalls = false,
                silencedCallId = null,
            ),
        )

        // Matching silencedCallId suppresses Telecom incoming call registration.
        assertNull(
            resolveTelecomIncomingCall(
                incoming = call,
                doNotDisturb = false,
                notifyIncomingVoiceCalls = true,
                silencedCallId = "call-telecom-1",
            ),
        )
    }
}
