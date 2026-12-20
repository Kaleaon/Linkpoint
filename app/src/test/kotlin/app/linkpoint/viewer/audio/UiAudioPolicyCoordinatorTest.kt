package app.linkpoint.viewer.audio

import android.app.NotificationManager
import android.media.AudioManager
import android.os.Build
import app.linkpoint.viewer.theme.NavChrome
import app.linkpoint.viewer.ui.components.UiInteractionSound
import app.linkpoint.viewer.voice.VoiceAudioFocusController
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class UiAudioPolicyCoordinatorTest {

    private class FakeSystemAudioBridge :
        SystemAudioPolicyGate.PolicyBridge,
        AppAudioFocusCoordinator.FocusBridge {
        var currentAudioMode: Int = AudioManager.MODE_NORMAL
        var currentRingerMode: Int = AudioManager.RINGER_MODE_NORMAL
        var interruptionFilter: Int = NotificationManager.INTERRUPTION_FILTER_ALL
        var soundEffectsEnabled: Boolean = true
        var nextFocusResult: Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED

        var throwOnGetAudioMode: Boolean = false
        var throwOnGetRingerMode: Boolean = false
        var throwOnGetInterruptionFilter: Boolean = false
        var throwOnIsSoundEffectsEnabled: Boolean = false
        var throwOnRequestFocus: Boolean = false
        var throwOnAbandonFocus: Boolean = false

        var focusRequestCount: Int = 0
        var focusAbandonCount: Int = 0
        var mediaRequestCount: Int = 0
        var mediaAbandonCount: Int = 0
        var invalidateCount: Int = 0
        var lastSpokenReadoutFocusChangeListener: ((Int) -> Unit)? = null

        override fun getAudioMode(): Int {
            if (throwOnGetAudioMode) error("AudioManager mode query failed")
            return currentAudioMode
        }

        override fun getRingerMode(): Int {
            if (throwOnGetRingerMode) error("AudioManager ringer query failed")
            return currentRingerMode
        }

        override fun getCurrentInterruptionFilter(): Int {
            if (throwOnGetInterruptionFilter) error("NotificationManager DND query failed")
            return interruptionFilter
        }

        override fun isSoundEffectsEnabled(): Boolean {
            if (throwOnIsSoundEffectsEnabled) error("Settings.System query failed")
            return soundEffectsEnabled
        }

        private val activeUiChimeTokens = LinkedHashSet<Long>()
        private val activeMediaTokens = LinkedHashSet<Long>()

        override fun requestVoiceFocus(
            token: Long,
            onFocusChange: (Int) -> Unit,
        ): Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED

        override fun abandonVoiceFocus(token: Long) = Unit

        override fun requestSpokenReadoutFocus(
            token: Long,
            onFocusChange: (Int) -> Unit,
        ): Int {
            lastSpokenReadoutFocusChangeListener = onFocusChange
            return AudioManager.AUDIOFOCUS_REQUEST_GRANTED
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

        override fun requestUiChimeFocus(token: Long): Int {
            focusRequestCount++
            if (throwOnRequestFocus) error("requestAudioFocus failed")
            if (nextFocusResult == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                val _ = activeUiChimeTokens.add(token)
            }
            return nextFocusResult
        }

        override fun abandonUiChimeFocus(token: Long) {
            if (activeUiChimeTokens.remove(token)) {
                focusAbandonCount++
                if (throwOnAbandonFocus) error("abandonAudioFocusRequest failed")
            }
        }

        override fun invalidateCachedState() {
            invalidateCount++
        }
    }

    private fun createCoordinator(
        bridge: FakeSystemAudioBridge,
        audioFocusCoordinator: AppAudioFocusCoordinator = AppAudioFocusCoordinator(bridge),
        isAppInForeground: () -> Boolean,
        isVoiceActive: () -> Boolean,
    ): UiAudioPolicyCoordinator = UiAudioPolicyCoordinator(
        policyGate = SystemAudioPolicyGate(bridge),
        audioFocusCoordinator = audioFocusCoordinator,
        isAppInForeground = isAppInForeground,
        isVoiceActive = isVoiceActive,
    )

    private class FakeUiSoundPoolHandle(
        var throwOnPlay: Throwable? = null,
    ) : UiSoundPoolHandle {
        private var listener: ((sampleId: Int, status: Int) -> Unit)? = null
        private val nextSampleId = AtomicInteger(1)
        private val nextStreamId = AtomicInteger(100)

        val loadedPaths = CopyOnWriteArrayList<String>()
        val unloadedSampleIds = CopyOnWriteArrayList<Int>()
        val playedStreamIds = CopyOnWriteArrayList<Int>()
        val stoppedStreams = CopyOnWriteArrayList<Int>()

        override fun setOnLoadCompleteListener(listener: (sampleId: Int, status: Int) -> Unit) {
            this.listener = listener
        }

        override fun load(path: String): Int {
            loadedPaths += path
            val id = nextSampleId.getAndIncrement()
            listener?.invoke(id, 0)
            return id
        }

        override fun unload(sampleId: Int): Boolean {
            unloadedSampleIds += sampleId
            return true
        }

        override fun play(sampleId: Int, leftVolume: Float, rightVolume: Float): Int {
            throwOnPlay?.let { throw it }
            val streamId = nextStreamId.getAndIncrement()
            playedStreamIds += streamId
            return streamId
        }

        override fun stop(streamId: Int) {
            stoppedStreams += streamId
        }

        override fun release() = Unit
    }

    private fun withTempDir(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("ui_audio_policy_test").toFile()
        try {
            block(dir)
        } finally {
            val _ = dir.deleteRecursively()
        }
    }

    @Test
    fun suppressesAllChimesWhenBackgroundedWithZeroWritesAndZeroFocusRequests() = withTempDir { dir ->
        runTest {
            val bridge = FakeSystemAudioBridge()
            var inForeground = false
            val coordinator = createCoordinator(
                bridge = bridge,
                isAppInForeground = { inForeground },
                isVoiceActive = { false },
            )
            val pool = FakeUiSoundPoolHandle()
            val dispatcher = StandardTestDispatcher(testScheduler)
            val sounds = LocalUiSounds(
                scope = this,
                settings = MutableStateFlow(AudioSettings(uiSoundsOn = true, uiSoundsVolume = 0.7f)),
                cacheDir = dir,
                policyCoordinator = coordinator,
                poolFactory = { pool },
                clockMs = { testScheduler.currentTime },
                ioDispatcher = dispatcher,
            )

            assertFalse(sounds.play(UiSoundEffect.IM_RECEIVED))
            assertFalse(sounds.play(UiSoundEffect.FRIEND_ONLINE))
            assertFalse(sounds.play(UiSoundEffect.ALERT))
            assertFalse(sounds.play(UiSoundEffect.TELEPORT))
            assertFalse(sounds.play(UiSoundEffect.TELEPORT, userInitiated = true))
            advanceUntilIdle()

            assertEquals(0, pool.loadedPaths.size)
            assertEquals(0, pool.playedStreamIds.size)
            assertEquals(0, bridge.focusRequestCount)
            assertEquals(0, bridge.focusAbandonCount)

            // Returns to foreground -> cues play normally.
            inForeground = true
            assertTrue(sounds.play(UiSoundEffect.IM_RECEIVED))
            advanceUntilIdle()

            assertEquals(1, pool.playedStreamIds.size)
            assertEquals(1, bridge.focusRequestCount)
            assertEquals(1, bridge.focusAbandonCount)
        }
    }

    @Test
    fun suppressesAutomaticChimesInSilentAndVibrateRingerModes() {
        val bridge = FakeSystemAudioBridge()
        val coordinator = createCoordinator(
            bridge = bridge,
            isAppInForeground = { true },
            isVoiceActive = { false },
        )

        bridge.currentRingerMode = AudioManager.RINGER_MODE_SILENT
        assertFalse(coordinator.canPlay(UiSoundEffect.IM_RECEIVED, 0.7f))
        assertNull(coordinator.acquireFocusLease(UiSoundEffect.IM_RECEIVED, 0.7f))

        bridge.currentRingerMode = AudioManager.RINGER_MODE_VIBRATE
        assertFalse(coordinator.canPlay(UiSoundEffect.ALERT, 0.7f))
        assertNull(coordinator.acquireFocusLease(UiSoundEffect.ALERT, 0.7f))
        assertEquals(0, bridge.focusRequestCount)

        bridge.currentRingerMode = AudioManager.RINGER_MODE_NORMAL
        assertTrue(coordinator.canPlay(UiSoundEffect.IM_RECEIVED, 0.7f))
    }

    @Test
    fun suppressesAutomaticChimesUnderOsDoNotDisturbAndAllowsAllOrUnknown() {
        val bridge = FakeSystemAudioBridge()
        val coordinator = createCoordinator(
            bridge = bridge,
            isAppInForeground = { true },
            isVoiceActive = { false },
        )

        for (blockedFilter in listOf(
            NotificationManager.INTERRUPTION_FILTER_NONE,
            NotificationManager.INTERRUPTION_FILTER_ALARMS,
            NotificationManager.INTERRUPTION_FILTER_PRIORITY,
        )) {
            bridge.interruptionFilter = blockedFilter
            assertFalse(
                "Expected DND filter $blockedFilter to block UI chimes",
                coordinator.canPlay(UiSoundEffect.IM_RECEIVED, 0.7f),
            )
            assertNull(coordinator.acquireFocusLease(UiSoundEffect.IM_RECEIVED, 0.7f))
        }
        assertEquals(0, bridge.focusRequestCount)

        bridge.interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL
        assertTrue(coordinator.canPlay(UiSoundEffect.IM_RECEIVED, 0.7f))

        bridge.interruptionFilter = NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        assertTrue(coordinator.canPlay(UiSoundEffect.IM_RECEIVED, 0.7f))
    }

    @Test
    fun suppressesChimesWithoutRequestingFocusWhenVoiceOrCallAudioIsActive() = withTempDir { dir ->
        runTest {
            val bridge = FakeSystemAudioBridge()
            var voiceActive = true
            val coordinator = createCoordinator(
                bridge = bridge,
                isAppInForeground = { true },
                isVoiceActive = { voiceActive },
            )
            val pool = FakeUiSoundPoolHandle()
            val dispatcher = StandardTestDispatcher(testScheduler)
            val sounds = LocalUiSounds(
                scope = this,
                settings = MutableStateFlow(AudioSettings(uiSoundsOn = true, uiSoundsVolume = 0.7f)),
                cacheDir = dir,
                policyCoordinator = coordinator,
                poolFactory = { pool },
                clockMs = { testScheduler.currentTime },
                ioDispatcher = dispatcher,
            )

            // In-app WebRTC voice CONNECTING / CONNECTED.
            assertFalse(sounds.play(UiSoundEffect.IM_RECEIVED))
            assertFalse(sounds.play(UiSoundEffect.IM_RECEIVED, userInitiated = true))
            advanceUntilIdle()
            assertEquals(0, pool.playedStreamIds.size)
            assertEquals(0, bridge.focusRequestCount)

            // Voice idle, but Android AudioManager is in call / communication / ringtone mode.
            voiceActive = false
            for (blockedMode in listOf(
                AudioManager.MODE_IN_COMMUNICATION,
                AudioManager.MODE_IN_CALL,
                AudioManager.MODE_RINGTONE,
            )) {
                bridge.currentAudioMode = blockedMode
                assertFalse(sounds.play(UiSoundEffect.ALERT))
                assertFalse(sounds.play(UiSoundEffect.TELEPORT, userInitiated = true))
            }
            advanceUntilIdle()
            assertEquals(0, pool.playedStreamIds.size)
            assertEquals(0, bridge.focusRequestCount)

            // Normal mode restores playback.
            bridge.currentAudioMode = AudioManager.MODE_NORMAL
            assertTrue(sounds.play(UiSoundEffect.TELEPORT))
            advanceUntilIdle()
            assertEquals(1, pool.playedStreamIds.size)
            assertEquals(1, bridge.focusRequestCount)
            assertEquals(1, bridge.focusAbandonCount)
        }
    }

    @Test
    fun soundEffectsDisabledBlocksPassiveInteractionsButAllowsPreviewsAndViewerEventChimes() = withTempDir { dir ->
        runTest {
            val bridge = FakeSystemAudioBridge().apply {
                soundEffectsEnabled = false
            }
            var inForeground = true
            var voiceActive = false
            val coordinator = createCoordinator(
                bridge = bridge,
                isAppInForeground = { inForeground },
                isVoiceActive = { voiceActive },
            )
            val pool = FakeUiSoundPoolHandle()
            val dispatcher = StandardTestDispatcher(testScheduler)
            val sounds = LocalUiSounds(
                scope = this,
                settings = MutableStateFlow(
                    AudioSettings(uiSoundsOn = true, uiSoundsVolume = 0.7f, uiInteractionSoundsOn = true),
                ),
                cacheDir = dir,
                policyCoordinator = coordinator,
                poolFactory = { pool },
                clockMs = { testScheduler.currentTime },
                ioDispatcher = dispatcher,
            )

            // Passive interaction cues are suppressed when OS touch sounds are disabled.
            assertFalse(coordinator.canPlayInteraction(0.7f, userInitiated = false))
            sounds.playInteraction(UiInteractionSound.BUTTON_TAP, NavChrome.PIP_BOY)
            advanceUntilIdle()
            assertEquals(0, pool.playedStreamIds.size)
            assertEquals(0, bridge.focusRequestCount)

            // User-initiated interaction previews bypass OS touch sounds when foregrounded and not in a call.
            assertTrue(coordinator.canPlayInteraction(0.7f, userInitiated = true))
            sounds.playInteraction(UiInteractionSound.DRAWER_OPEN, NavChrome.PIP_BOY, userInitiated = true)
            advanceUntilIdle()
            assertEquals(1, pool.playedStreamIds.size)

            // Viewer event chimes (IM, teleport, alert) are not gated by OS touch sounds.
            assertTrue(coordinator.canPlay(UiSoundEffect.IM_RECEIVED, 0.7f))
            assertTrue(sounds.play(UiSoundEffect.IM_RECEIVED))
            advanceUntilIdle()
            assertEquals(2, pool.playedStreamIds.size)
            assertEquals(1, bridge.focusRequestCount)
            assertEquals(1, bridge.focusAbandonCount)

            // Still blocked during a call, in background, or in silent/DND mode even when userInitiated = true.
            voiceActive = true
            assertFalse(coordinator.canPlayInteraction(0.7f, userInitiated = true))
            assertFalse(sounds.play(UiSoundEffect.TELEPORT, userInitiated = true))
            voiceActive = false
            inForeground = false
            assertFalse(coordinator.canPlayInteraction(0.7f, userInitiated = true))
            assertFalse(sounds.play(UiSoundEffect.TELEPORT, userInitiated = true))
            inForeground = true
            bridge.currentRingerMode = AudioManager.RINGER_MODE_SILENT
            assertFalse(coordinator.canPlay(UiSoundEffect.TELEPORT, 0.7f))
            assertFalse(coordinator.canPlayInteraction(0.7f, userInitiated = true))
            advanceUntilIdle()
            assertEquals(2, pool.playedStreamIds.size)
            assertEquals(1, bridge.focusRequestCount)
        }
    }

    @Test
    fun androidSystemAudioBridgeFailsClosedOnColdCacheWarmsUpAsyncAndInvalidatesOnBackground() {
        var now = 1_000L
        var audioMode = AudioManager.MODE_NORMAL
        var ringerMode = AudioManager.RINGER_MODE_NORMAL
        var interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL
        var soundEffects = true
        val queryCount = AtomicInteger(0)
        val pendingRefreshTasks = ArrayList<Runnable>()
        val manualExecutor = Executor { runnable ->
            val _ = pendingRefreshTasks.add(runnable)
        }

        val bridge = SystemAudioPolicyGate.AndroidPolicyBridge(
            audioModeProvider = {
                val _ = queryCount.incrementAndGet()
                audioMode
            },
            ringerModeProvider = { ringerMode },
            interruptionFilterProvider = { interruptionFilter },
            soundEffectsEnabledProvider = { soundEffects },
            clockMs = { now },
            ttlMs = 2_000L,
            refreshExecutor = manualExecutor,
            sdkInt = Build.VERSION_CODES.Q,
        )
        val policyGate = SystemAudioPolicyGate(bridge)
        val coordinator = UiAudioPolicyCoordinator(
            policyGate = policyGate,
            audioFocusCoordinator = AppAudioFocusCoordinator(FakeSystemAudioBridge()),
            isAppInForeground = { true },
            isVoiceActive = { false },
        )

        // Cold cache read fails closed without running synchronous IPC and schedules one background refresh.
        assertFalse(coordinator.canPlayInteraction(0.7f, userInitiated = false))
        assertFalse(policyGate.allowsTonePreview())
        assertFalse(policyGate.allowsIncomingRingtone())
        assertEquals(0, queryCount.get())
        assertEquals(1, pendingRefreshTasks.size)

        // Background warmup runs -> real OS snapshot populates cache.
        pendingRefreshTasks.removeAt(0).run()
        assertEquals(1, queryCount.get())
        assertTrue(coordinator.canPlayInteraction(0.7f, userInitiated = false))
        assertTrue(policyGate.allowsTonePreview())
        assertTrue(policyGate.allowsIncomingRingtone())

        // Repeated checks within TTL reuse cached snapshot with zero additional IPC queries.
        now += 1_500L
        ringerMode = AudioManager.RINGER_MODE_SILENT
        assertTrue(coordinator.canPlayInteraction(0.7f, userInitiated = false))
        assertTrue(coordinator.canPlay(UiSoundEffect.IM_RECEIVED, 0.7f))
        assertEquals(1, queryCount.get())
        assertEquals(0, pendingRefreshTasks.size)

        // Past TTL on API 26-30: audioMode check returns cached snapshot without blocking and schedules one refresh.
        now += 500L
        assertTrue(coordinator.canPlay(UiSoundEffect.IM_RECEIVED, 0.7f))
        assertEquals(1, queryCount.get())
        assertEquals(1, pendingRefreshTasks.size)

        // Background refresh runs -> updated ringer mode takes effect.
        pendingRefreshTasks.removeAt(0).run()
        assertEquals(2, queryCount.get())
        assertFalse(coordinator.canPlay(UiSoundEffect.IM_RECEIVED, 0.7f))

        // abandonFocusOnBackground invalidates cached state; foreground warmUpAsync refreshes without main-thread IPC.
        ringerMode = AudioManager.RINGER_MODE_NORMAL
        soundEffects = false
        coordinator.abandonFocusOnBackground()
        policyGate.warmUpAsync()
        assertEquals(2, queryCount.get())
        assertEquals(1, pendingRefreshTasks.size)
        pendingRefreshTasks.removeAt(0).run()
        assertEquals(3, queryCount.get())
        assertTrue(coordinator.canPlay(UiSoundEffect.IM_RECEIVED, 0.7f))
        assertFalse(coordinator.canPlayInteraction(0.7f, userInitiated = false))
    }

    @Test
    fun androidPolicyBridgeObserverInvalidationUpdatesImmediatelyOnApi31WithoutTtlPolling() {
        var now = 1_000L
        var audioMode = AudioManager.MODE_NORMAL
        var ringerMode = AudioManager.RINGER_MODE_NORMAL
        var interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL
        var soundEffects = true
        val queryCount = AtomicInteger(0)
        val pendingRefreshTasks = ArrayList<Runnable>()
        val manualExecutor = Executor { runnable ->
            val _ = pendingRefreshTasks.add(runnable)
        }

        var registerCount = 0
        var unregisterCount = 0
        var onPolicyChangedCallback: (() -> Unit)? = null
        var onAudioModeChangedCallback: ((Int) -> Unit)? = null
        val fakeObserverHandle = object : SystemAudioPolicyGate.AndroidPolicyBridge.ObserverHandle {
            override fun register(
                onPolicyChanged: () -> Unit,
                onAudioModeChanged: (Int) -> Unit,
            ) {
                registerCount++
                onPolicyChangedCallback = onPolicyChanged
                onAudioModeChangedCallback = onAudioModeChanged
            }

            override fun unregister() {
                unregisterCount++
                onPolicyChangedCallback = null
                onAudioModeChangedCallback = null
            }
        }

        val bridge = SystemAudioPolicyGate.AndroidPolicyBridge(
            audioModeProvider = {
                val _ = queryCount.incrementAndGet()
                audioMode
            },
            ringerModeProvider = { ringerMode },
            interruptionFilterProvider = { interruptionFilter },
            soundEffectsEnabledProvider = { soundEffects },
            clockMs = { now },
            ttlMs = 2_000L,
            refreshExecutor = manualExecutor,
            sdkInt = Build.VERSION_CODES.S,
            observerHandle = fakeObserverHandle,
        )
        val policyGate = SystemAudioPolicyGate(bridge)

        // startObserving() is idempotent.
        policyGate.startObserving()
        policyGate.startObserving()
        assertEquals(1, registerCount)

        // Warm up cache asynchronously.
        policyGate.warmUpAsync()
        assertEquals(1, pendingRefreshTasks.size)
        pendingRefreshTasks.removeAt(0).run()
        assertEquals(1, queryCount.get())
        assertTrue(policyGate.allowsUiChime())
        assertTrue(policyGate.allowsTonePreview())
        assertTrue(policyGate.allowsIncomingRingtone())

        // OS Silent broadcast invalidates immediately without waiting for TTL.
        ringerMode = AudioManager.RINGER_MODE_SILENT
        onPolicyChangedCallback?.invoke()
        assertEquals(1, pendingRefreshTasks.size)
        pendingRefreshTasks.removeAt(0).run()
        assertEquals(2, queryCount.get())
        assertFalse(policyGate.allowsUiChime())
        assertFalse(policyGate.allowsTonePreview())
        assertFalse(policyGate.allowsIncomingRingtone())

        // OS DND change invalidates immediately.
        ringerMode = AudioManager.RINGER_MODE_NORMAL
        interruptionFilter = NotificationManager.INTERRUPTION_FILTER_PRIORITY
        onPolicyChangedCallback?.invoke()
        pendingRefreshTasks.removeAt(0).run()
        assertFalse(policyGate.allowsUiChime())
        assertFalse(policyGate.allowsIncomingRingtone())

        // OS touch-sound ContentObserver change updates immediately.
        interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL
        soundEffects = false
        onPolicyChangedCallback?.invoke()
        pendingRefreshTasks.removeAt(0).run()
        assertFalse(policyGate.allowsUiChime(respectSoundEffectsSetting = true))
        assertTrue(policyGate.allowsUiChime(respectSoundEffectsSetting = false))
        assertTrue(policyGate.allowsTonePreview())

        // API 31+ OnModeChangedListener updates cached audioMode immediately without extra IPC query.
        val queriesBeforeModeEvent = queryCount.get()
        onAudioModeChangedCallback?.invoke(AudioManager.MODE_RINGTONE)
        assertFalse(policyGate.isAudioModeNormal())
        assertFalse(policyGate.allowsIncomingRingtone())
        assertFalse(policyGate.allowsUiChime(respectSoundEffectsSetting = false))
        assertEquals(queriesBeforeModeEvent, queryCount.get())

        onAudioModeChangedCallback?.invoke(AudioManager.MODE_NORMAL)
        assertTrue(policyGate.isAudioModeNormal())
        assertTrue(policyGate.allowsIncomingRingtone())

        // On API 31+, advancing past ttlMs does NOT trigger fallback TTL polling.
        now += 10_000L
        assertTrue(policyGate.allowsIncomingRingtone())
        assertEquals(0, pendingRefreshTasks.size)

        // stopObserving() is idempotent.
        policyGate.stopObserving()
        policyGate.stopObserving()
        assertEquals(1, unregisterCount)
    }

    @Test
    fun androidPolicyBridgeApi26To30UsesBoundedTtlOnlyForAudioMode() {
        var now = 1_000L
        val queryCount = AtomicInteger(0)
        val pendingRefreshTasks = ArrayList<Runnable>()
        val manualExecutor = Executor { runnable ->
            val _ = pendingRefreshTasks.add(runnable)
        }

        val bridge = SystemAudioPolicyGate.AndroidPolicyBridge(
            audioModeProvider = {
                val _ = queryCount.incrementAndGet()
                AudioManager.MODE_NORMAL
            },
            ringerModeProvider = { AudioManager.RINGER_MODE_NORMAL },
            interruptionFilterProvider = { NotificationManager.INTERRUPTION_FILTER_ALL },
            soundEffectsEnabledProvider = { true },
            clockMs = { now },
            ttlMs = 2_000L,
            refreshExecutor = manualExecutor,
            sdkInt = Build.VERSION_CODES.Q,
        )
        val policyGate = SystemAudioPolicyGate(bridge)
        policyGate.warmUpAsync()
        pendingRefreshTasks.removeAt(0).run()
        assertEquals(1, queryCount.get())

        // Advance past TTL: non-mode queries rely on observers and do NOT trigger TTL polling.
        now += 5_000L
        assertTrue(policyGate.isRingerModeAudible())
        assertTrue(policyGate.isInterruptionFilterAllowed())
        assertTrue(policyGate.isSoundEffectsEnabled())
        assertEquals(0, pendingRefreshTasks.size)

        // audioMode read past TTL on API 26-30 triggers bounded fallback refresh.
        assertTrue(policyGate.isAudioModeNormal())
        assertEquals(1, pendingRefreshTasks.size)
        pendingRefreshTasks.removeAt(0).run()
        assertEquals(2, queryCount.get())
    }

    @Test
    fun voiceCallEndRefreshesPolicyGateImmediatelyWithoutWaitingForTtl() {
        val now = 1_000L
        var osAudioMode = AudioManager.MODE_NORMAL
        val pendingRefreshTasks = ArrayList<Runnable>()
        val manualExecutor = Executor { runnable ->
            val _ = pendingRefreshTasks.add(runnable)
        }

        val policyBridge = SystemAudioPolicyGate.AndroidPolicyBridge(
            audioModeProvider = { osAudioMode },
            ringerModeProvider = { AudioManager.RINGER_MODE_NORMAL },
            interruptionFilterProvider = { NotificationManager.INTERRUPTION_FILTER_ALL },
            soundEffectsEnabledProvider = { true },
            clockMs = { now },
            ttlMs = 2_000L,
            refreshExecutor = manualExecutor,
            sdkInt = Build.VERSION_CODES.Q,
        )
        val policyGate = SystemAudioPolicyGate(policyBridge)
        policyGate.warmUpAsync()
        pendingRefreshTasks.removeAt(0).run()
        assertTrue(policyGate.allowsUiChime())

        val voiceBridge = object : VoiceAudioFocusController.AudioBridge {
            override fun getMode(): Int = osAudioMode
            override fun setMode(mode: Int) {
                osAudioMode = mode
            }
            override fun isSpeakerphoneOn(): Boolean = false
            override fun setSpeakerphoneOn(on: Boolean) = Unit
            override fun requestAudioFocus(onFocusChange: (Int) -> Unit): Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            override fun abandonAudioFocus() = Unit
            override fun getAvailableCommunicationDeviceTypes(): List<Int> = emptyList()
            override fun setCommunicationDeviceByType(type: Int): Boolean = false
            override fun clearCommunicationDevice() = Unit
            override fun registerCommunicationDeviceListener(onChanged: (Int?) -> Unit) = Unit
            override fun unregisterCommunicationDeviceListener() = Unit
            override fun getAvailableOutputDeviceTypes(): List<Int> = emptyList()
            override fun isBluetoothScoAvailableOffCall(): Boolean = false
            override fun startBluetoothSco() = Unit
            override fun stopBluetoothSco() = Unit
            override fun setBluetoothScoOn(on: Boolean) = Unit
            override fun registerAudioDeviceCallback(onDevicesChanged: () -> Unit) = Unit
            override fun unregisterAudioDeviceCallback() = Unit
            override fun registerAudioBecomingNoisyReceiver(onNoisy: () -> Unit) = Unit
            override fun unregisterAudioBecomingNoisyReceiver() = Unit
            override fun registerScoStateReceiver(onScoState: (Int, Boolean) -> Unit) = Unit
            override fun unregisterScoStateReceiver() = Unit
        }
        val focusController = VoiceAudioFocusController(
            bridge = voiceBridge,
            sdkInt = Build.VERSION_CODES.Q,
            onFocusSuspended = {},
            onFocusRestored = {},
            onAudioModeChanged = { policyGate.warmUpAsync() },
        )

        // Starting voice call sets MODE_IN_COMMUNICATION and refreshes policy gate immediately.
        assertTrue(focusController.acquire())
        assertEquals(1, pendingRefreshTasks.size)
        pendingRefreshTasks.removeAt(0).run()
        assertFalse(policyGate.allowsUiChime())

        // Ending voice call restores MODE_NORMAL and refreshes policy gate without advancing clock/TTL.
        focusController.release()
        assertEquals(1, pendingRefreshTasks.size)
        pendingRefreshTasks.removeAt(0).run()
        assertTrue(policyGate.allowsUiChime())
    }

    @Test
    fun respectsVolumeThresholdAndUiMuteIndependentlyOfWorldMasterMute() = withTempDir { dir ->
        runTest {
            val bridge = FakeSystemAudioBridge()
            val coordinator = createCoordinator(
                bridge = bridge,
                isAppInForeground = { true },
                isVoiceActive = { false },
            )
            val settings = MutableStateFlow(AudioSettings(uiSoundsOn = true, uiSoundsVolume = 0.001f, masterVolume = 1f))
            val pool = FakeUiSoundPoolHandle()
            val dispatcher = StandardTestDispatcher(testScheduler)
            val sounds = LocalUiSounds(
                scope = this,
                settings = settings,
                cacheDir = dir,
                policyCoordinator = coordinator,
                poolFactory = { pool },
                clockMs = { testScheduler.currentTime },
                ioDispatcher = dispatcher,
            )

            // At threshold (<= 0.001f) -> suppressed.
            assertFalse(sounds.play(UiSoundEffect.IM_RECEIVED, userInitiated = true))
            // UI sounds disabled -> suppressed.
            settings.value = AudioSettings(masterMuted = false, uiSoundsOn = false, uiSoundsVolume = 0.8f)
            assertFalse(sounds.play(UiSoundEffect.IM_RECEIVED))
            advanceUntilIdle()

            assertEquals(0, pool.playedStreamIds.size)
            assertEquals(0, bridge.focusRequestCount)

            // World master muted with UI sounds enabled -> UI chimes stay active.
            settings.value = AudioSettings(masterMuted = true, uiSoundsOn = true, uiSoundsVolume = 0.8f)
            assertTrue(sounds.play(UiSoundEffect.IM_RECEIVED))
            advanceUntilIdle()

            assertEquals(1, pool.playedStreamIds.size)
            assertEquals(1, bridge.focusRequestCount)
            assertEquals(1, bridge.focusAbandonCount)
        }
    }

    @Test
    fun overlappingChimesShareSingleTransientFocusLeaseAndAbandonOnceAfterLastCompletes() = withTempDir { dir ->
        runTest {
            val bridge = FakeSystemAudioBridge()
            val coordinator = createCoordinator(
                bridge = bridge,
                isAppInForeground = { true },
                isVoiceActive = { false },
            )
            val pool = FakeUiSoundPoolHandle()
            val dispatcher = StandardTestDispatcher(testScheduler)
            val sounds = LocalUiSounds(
                scope = this,
                settings = MutableStateFlow(AudioSettings(uiSoundsOn = true, uiSoundsVolume = 0.7f)),
                cacheDir = dir,
                policyCoordinator = coordinator,
                poolFactory = { pool },
                clockMs = { testScheduler.currentTime },
                ioDispatcher = dispatcher,
            )

            // IM_RECEIVED = 290ms + 80ms = 370ms; FRIEND_ONLINE = 230ms + 80ms = 310ms.
            assertTrue(sounds.play(UiSoundEffect.IM_RECEIVED))
            assertTrue(sounds.play(UiSoundEffect.FRIEND_ONLINE))
            runCurrent()

            // Both overlapping chimes share a single transient focus request.
            assertEquals(1, bridge.focusRequestCount)
            assertEquals(0, bridge.focusAbandonCount)
            assertTrue(coordinator.isFocusHeld)
            assertEquals(2, coordinator.activeLeases)

            // Shorter chime (FRIEND_ONLINE) completes -> focus remains held for IM_RECEIVED.
            advanceTimeBy(LocalUiSounds.durationMsFor(UiSoundEffect.FRIEND_ONLINE) + LocalUiSounds.TAIL_PADDING_MS)
            runCurrent()
            assertEquals(1, bridge.focusRequestCount)
            assertEquals(0, bridge.focusAbandonCount)
            assertTrue(coordinator.isFocusHeld)
            assertEquals(1, coordinator.activeLeases)

            // Longer chime (IM_RECEIVED) completes -> focus abandoned exactly once.
            advanceUntilIdle()
            assertEquals(1, bridge.focusRequestCount)
            assertEquals(1, bridge.focusAbandonCount)
            assertFalse(coordinator.isFocusHeld)
            assertEquals(0, coordinator.activeLeases)
        }
    }

    @Test
    fun skipsPlaybackWithoutFocusLeakWhenRequestAudioFocusIsFailedOrDelayed() = withTempDir { dir ->
        runTest {
            val bridge = FakeSystemAudioBridge()
            val coordinator = createCoordinator(
                bridge = bridge,
                isAppInForeground = { true },
                isVoiceActive = { false },
            )
            val pool = FakeUiSoundPoolHandle()
            val dispatcher = StandardTestDispatcher(testScheduler)
            val sounds = LocalUiSounds(
                scope = this,
                settings = MutableStateFlow(AudioSettings(uiSoundsOn = true, uiSoundsVolume = 0.7f)),
                cacheDir = dir,
                policyCoordinator = coordinator,
                poolFactory = { pool },
                clockMs = { testScheduler.currentTime },
                ioDispatcher = dispatcher,
            )

            bridge.nextFocusResult = AudioManager.AUDIOFOCUS_REQUEST_FAILED
            assertTrue(sounds.play(UiSoundEffect.IM_RECEIVED))
            advanceUntilIdle()

            bridge.nextFocusResult = AudioManager.AUDIOFOCUS_REQUEST_DELAYED
            assertTrue(sounds.play(UiSoundEffect.TELEPORT))
            advanceUntilIdle()

            assertEquals(0, pool.playedStreamIds.size)
            assertEquals(2, bridge.focusRequestCount)
            assertEquals(0, bridge.focusAbandonCount)
            assertFalse(coordinator.isFocusHeld)
            assertEquals(0, coordinator.activeLeases)
        }
    }

    @Test
    fun backgroundTransitionCancelsActiveChimeAndAbandonsFocusExactlyOnce() = withTempDir { dir ->
        runTest {
            val bridge = FakeSystemAudioBridge()
            var inForeground = true
            val coordinator = createCoordinator(
                bridge = bridge,
                isAppInForeground = { inForeground },
                isVoiceActive = { false },
            )
            val pool = FakeUiSoundPoolHandle()
            val dispatcher = StandardTestDispatcher(testScheduler)
            val sounds = LocalUiSounds(
                scope = this,
                settings = MutableStateFlow(AudioSettings(uiSoundsOn = true, uiSoundsVolume = 0.7f)),
                cacheDir = dir,
                policyCoordinator = coordinator,
                poolFactory = { pool },
                clockMs = { testScheduler.currentTime },
                ioDispatcher = dispatcher,
            )

            assertTrue(sounds.play(UiSoundEffect.TELEPORT))
            runCurrent()
            assertEquals(1, pool.playedStreamIds.size)
            assertEquals(1, bridge.focusRequestCount)
            assertTrue(coordinator.isFocusHeld)

            // App moves to background mid-chime -> stops stream, cancels timer, and abandons focus once.
            inForeground = false
            sounds.onAppBackgrounded()
            advanceUntilIdle()

            assertEquals(pool.playedStreamIds.toList(), pool.stoppedStreams.toList())
            assertFalse(coordinator.isFocusHeld)
            assertEquals(0, coordinator.activeLeases)
            assertEquals(1, bridge.focusAbandonCount)
            assertEquals(1, bridge.invalidateCount)
        }
    }

    @Test
    fun failsSafeWhenBridgeQueriesOrSoundPoolPlaybackThrow() = withTempDir { dir ->
        runTest {
            val bridge = FakeSystemAudioBridge().apply {
                throwOnGetAudioMode = true
                throwOnGetRingerMode = true
                throwOnGetInterruptionFilter = true
                throwOnIsSoundEffectsEnabled = true
            }
            val coordinator = createCoordinator(
                bridge = bridge,
                isAppInForeground = { true },
                isVoiceActive = { false },
            )

            // Throwing system service queries fall back safely without throwing on caller thread.
            assertTrue(coordinator.canPlay(UiSoundEffect.IM_RECEIVED, 0.7f))

            // Throwing requestTransientFocus returns null and does not leak focus.
            bridge.throwOnRequestFocus = true
            assertNull(coordinator.acquireFocusLease(UiSoundEffect.IM_RECEIVED, 0.7f))
            assertFalse(coordinator.isFocusHeld)

            // Throwing SoundPool.play still releases transient focus lease immediately.
            bridge.throwOnRequestFocus = false
            val pool = FakeUiSoundPoolHandle(throwOnPlay = IllegalStateException("SoundPool failure"))
            val dispatcher = StandardTestDispatcher(testScheduler)
            val sounds = LocalUiSounds(
                scope = this,
                settings = MutableStateFlow(AudioSettings(uiSoundsOn = true, uiSoundsVolume = 0.7f)),
                cacheDir = dir,
                policyCoordinator = coordinator,
                poolFactory = { pool },
                clockMs = { testScheduler.currentTime },
                ioDispatcher = dispatcher,
            )
            assertTrue(sounds.play(UiSoundEffect.ALERT))
            advanceUntilIdle()

            assertFalse(coordinator.isFocusHeld)
            assertEquals(0, coordinator.activeLeases)
            assertEquals(1, bridge.focusAbandonCount)

            // Double-releasing a lease is strictly idempotent.
            val lease = coordinator.acquireFocusLease(UiSoundEffect.ALERT, 0.7f)
            assertNotNull(lease)
            coordinator.releaseFocusLease(lease!!)
            coordinator.releaseFocusLease(lease)
            assertEquals(2, bridge.focusAbandonCount)
        }
    }

    @Test
    fun uiChimeCoMixesWithActiveParcelMusicKeepingMediaGainedWithoutExternalFocusRequest() = withTempDir { dir ->
        runTest {
            val bridge = FakeSystemAudioBridge()
            val focusCoordinator = AppAudioFocusCoordinator(bridge)
            assertEquals(MediaFocusState.GAINED, focusCoordinator.setMediaPlaybackWanted(true))
            assertTrue(focusCoordinator.isMediaFocusHeld)

            val coordinator = createCoordinator(
                bridge = bridge,
                audioFocusCoordinator = focusCoordinator,
                isAppInForeground = { true },
                isVoiceActive = { false },
            )
            val pool = FakeUiSoundPoolHandle()
            val dispatcher = StandardTestDispatcher(testScheduler)
            val sounds = LocalUiSounds(
                scope = this,
                settings = MutableStateFlow(AudioSettings(uiSoundsOn = true, uiSoundsVolume = 0.7f)),
                cacheDir = dir,
                policyCoordinator = coordinator,
                poolFactory = { pool },
                clockMs = { testScheduler.currentTime },
                ioDispatcher = dispatcher,
            )

            sounds.play(UiSoundEffect.IM_RECEIVED)
            runCurrent()
            assertEquals(1, pool.playedStreamIds.size)
            assertEquals(0, bridge.focusRequestCount)
            assertEquals(MediaFocusState.GAINED, focusCoordinator.mediaFocusState.value)
            assertTrue(focusCoordinator.isMediaFocusHeld)

            advanceUntilIdle()
            assertEquals(0, bridge.focusRequestCount)
            assertEquals(0, bridge.focusAbandonCount)
            assertEquals(MediaFocusState.GAINED, focusCoordinator.mediaFocusState.value)
        }
    }

    @Test
    fun suppressesUiChimesWhileIncomingCallRingtoneFocusIsActive() = withTempDir { dir ->
        runTest {
            val bridge = FakeSystemAudioBridge()
            val focusCoordinator = AppAudioFocusCoordinator(bridge)
            val ringtoneOwner = Any()
            assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, focusCoordinator.requestRingtoneFocus(ringtoneOwner) {})
            assertTrue(focusCoordinator.isRingtoneFocusActive)

            val coordinator = createCoordinator(
                bridge = bridge,
                audioFocusCoordinator = focusCoordinator,
                isAppInForeground = { true },
                isVoiceActive = { false },
            )
            val pool = FakeUiSoundPoolHandle()
            val dispatcher = StandardTestDispatcher(testScheduler)
            val sounds = LocalUiSounds(
                scope = this,
                settings = MutableStateFlow(AudioSettings(uiSoundsOn = true, uiSoundsVolume = 0.7f)),
                cacheDir = dir,
                policyCoordinator = coordinator,
                poolFactory = { pool },
                clockMs = { testScheduler.currentTime },
                ioDispatcher = dispatcher,
            )

            sounds.play(UiSoundEffect.IM_RECEIVED)
            sounds.play(UiSoundEffect.ALERT, userInitiated = true)
            advanceUntilIdle()

            assertEquals(0, pool.playedStreamIds.size)
            assertEquals(0, bridge.focusRequestCount)
            focusCoordinator.abandonRingtoneFocus(ringtoneOwner)
        }
    }

    @Test
    fun suppressesUiInteractionsAndChimesWhileSpokenReadoutFocusIsActiveOrTransientlyLost() = withTempDir { dir ->
        runTest {
            val bridge = FakeSystemAudioBridge()
            val focusCoordinator = AppAudioFocusCoordinator(bridge)
            val readoutOwner = Any()
            assertEquals(
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
                focusCoordinator.requestSpokenReadoutFocus(readoutOwner) {},
            )
            assertTrue(focusCoordinator.isSpokenReadoutFocusActive)
            assertTrue(focusCoordinator.hasHigherThanMediaFocus)

            val coordinator = createCoordinator(
                bridge = bridge,
                audioFocusCoordinator = focusCoordinator,
                isAppInForeground = { true },
                isVoiceActive = { false },
            )
            val pool = FakeUiSoundPoolHandle()
            val dispatcher = StandardTestDispatcher(testScheduler)
            val sounds = LocalUiSounds(
                scope = this,
                settings = MutableStateFlow(
                    AudioSettings(uiSoundsOn = true, uiSoundsVolume = 0.7f, uiInteractionSoundsOn = true),
                ),
                cacheDir = dir,
                policyCoordinator = coordinator,
                poolFactory = { pool },
                clockMs = { testScheduler.currentTime },
                ioDispatcher = dispatcher,
            )

            // Active spoken readout focus suppresses both passive and user-initiated interaction cues and chimes.
            assertFalse(coordinator.canPlayInteraction(0.7f, userInitiated = false))
            assertFalse(coordinator.canPlayInteraction(0.7f, userInitiated = true))
            assertFalse(coordinator.canPlay(UiSoundEffect.IM_RECEIVED, 0.7f))
            assertFalse(coordinator.canPlay(UiSoundEffect.ALERT, 0.7f, userInitiated = true))
            sounds.playInteraction(UiInteractionSound.BUTTON_TAP, NavChrome.PIP_BOY)
            sounds.playInteraction(UiInteractionSound.DRAWER_OPEN, NavChrome.PIP_BOY, userInitiated = true)
            assertFalse(sounds.play(UiSoundEffect.IM_RECEIVED))
            assertFalse(sounds.play(UiSoundEffect.ALERT, userInitiated = true))
            advanceUntilIdle()

            assertEquals(0, pool.playedStreamIds.size)
            assertEquals(0, bridge.focusRequestCount)

            // Transient loss of spoken readout focus keeps higher-priority suppression active until abandoned.
            val listener = bridge.lastSpokenReadoutFocusChangeListener
            assertNotNull(listener)
            listener!!.invoke(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            assertFalse(focusCoordinator.isSpokenReadoutFocusActive)
            assertTrue(focusCoordinator.hasHigherThanMediaFocus)

            advanceTimeBy(1_000L)
            assertFalse(coordinator.canPlayInteraction(0.7f, userInitiated = false))
            assertFalse(coordinator.canPlayInteraction(0.7f, userInitiated = true))
            assertFalse(coordinator.canPlay(UiSoundEffect.IM_RECEIVED, 0.7f))
            assertFalse(coordinator.canPlay(UiSoundEffect.ALERT, 0.7f, userInitiated = true))
            sounds.playInteraction(UiInteractionSound.BUTTON_TAP, NavChrome.PIP_BOY)
            sounds.playInteraction(UiInteractionSound.DRAWER_OPEN, NavChrome.PIP_BOY, userInitiated = true)
            assertFalse(sounds.play(UiSoundEffect.IM_RECEIVED))
            assertFalse(sounds.play(UiSoundEffect.ALERT, userInitiated = true))
            advanceUntilIdle()

            assertEquals(0, pool.playedStreamIds.size)
            assertEquals(0, bridge.focusRequestCount)

            // Abandoning spoken readout focus restores both interaction cues (without focus lease) and chimes.
            focusCoordinator.abandonSpokenReadoutFocus(readoutOwner)
            assertFalse(focusCoordinator.isSpokenReadoutFocusActive)
            assertFalse(focusCoordinator.hasHigherThanMediaFocus)

            advanceTimeBy(1_000L)
            assertTrue(coordinator.canPlayInteraction(0.7f, userInitiated = false))
            assertTrue(coordinator.canPlayInteraction(0.7f, userInitiated = true))
            assertTrue(coordinator.canPlay(UiSoundEffect.IM_RECEIVED, 0.7f))
            sounds.playInteraction(UiInteractionSound.BUTTON_TAP, NavChrome.PIP_BOY)
            advanceUntilIdle()

            assertEquals(1, pool.playedStreamIds.size)
            assertEquals(0, bridge.focusRequestCount)

            assertTrue(sounds.play(UiSoundEffect.IM_RECEIVED))
            advanceUntilIdle()

            assertEquals(2, pool.playedStreamIds.size)
            assertEquals(1, bridge.focusRequestCount)
            assertEquals(1, bridge.focusAbandonCount)
        }
    }

    @Test
    fun userInitiatedPreviewBypassesSoundEffectsDisabledButNeverSilentVibrateOrDnd() {
        val bridge = FakeSystemAudioBridge().apply { soundEffectsEnabled = false }
        val coordinator = createCoordinator(
            bridge = bridge,
            isAppInForeground = { true },
            isVoiceActive = { false },
        )

        assertTrue(coordinator.canPlay(UiSoundEffect.IM_RECEIVED, 0.7f, userInitiated = true))

        bridge.currentRingerMode = AudioManager.RINGER_MODE_SILENT
        assertFalse(coordinator.canPlay(UiSoundEffect.IM_RECEIVED, 0.7f, userInitiated = true))

        bridge.currentRingerMode = AudioManager.RINGER_MODE_VIBRATE
        assertFalse(coordinator.canPlay(UiSoundEffect.IM_RECEIVED, 0.7f, userInitiated = true))

        bridge.currentRingerMode = AudioManager.RINGER_MODE_NORMAL
        bridge.interruptionFilter = NotificationManager.INTERRUPTION_FILTER_PRIORITY
        assertFalse(coordinator.canPlay(UiSoundEffect.IM_RECEIVED, 0.7f, userInitiated = true))
    }

    @Test
    fun inFlightSnapshotPreservesNewerApi31AudioModeWhileApplyingFreshRingerAndDnd() {
        val now = 1_000L
        var audioMode = AudioManager.MODE_NORMAL
        var ringerMode = AudioManager.RINGER_MODE_NORMAL
        var interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL
        var soundEffects = true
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

        var onAudioModeQuery: (() -> Unit)? = null
        val bridge = SystemAudioPolicyGate.AndroidPolicyBridge(
            audioModeProvider = {
                val readMode = audioMode
                onAudioModeQuery?.invoke()
                readMode
            },
            ringerModeProvider = { ringerMode },
            interruptionFilterProvider = { interruptionFilter },
            soundEffectsEnabledProvider = { soundEffects },
            clockMs = { now },
            ttlMs = 2_000L,
            refreshExecutor = manualExecutor,
            sdkInt = Build.VERSION_CODES.S,
            observerHandle = fakeObserverHandle,
        )
        val policyGate = SystemAudioPolicyGate(bridge)
        policyGate.startObserving()

        // Warm up cache initially.
        assertFalse(policyGate.policyState.value.isCacheWarm)
        policyGate.warmUpAsync()
        pendingRefreshTasks.removeAt(0).run()
        assertTrue(policyGate.policyState.value.isCacheWarm)
        assertEquals(1L, policyGate.policyState.value.revision)
        assertTrue(policyGate.allowsIncomingRingtone())

        // Trigger a background refresh whose querySnapshot() reads stale MODE_NORMAL while
        // onAudioModeChanged(MODE_IN_COMMUNICATION) arrives mid-query.
        ringerMode = AudioManager.RINGER_MODE_SILENT
        interruptionFilter = NotificationManager.INTERRUPTION_FILTER_PRIORITY
        soundEffects = false
        var injectedModeChange = false
        onAudioModeQuery = {
            if (!injectedModeChange) {
                injectedModeChange = true
                onAudioModeChangedCallback?.invoke(AudioManager.MODE_IN_COMMUNICATION)
            }
        }

        onPolicyChangedCallback?.invoke()
        assertEquals(1, pendingRefreshTasks.size)
        pendingRefreshTasks.removeAt(0).run()

        // Newer MODE_IN_COMMUNICATION must survive, while fresh ringer/DND/soundEffects are applied.
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, policyGate.audioMode())
        assertFalse(policyGate.isAudioModeNormal())
        assertFalse(policyGate.isRingerModeAudible())
        assertFalse(policyGate.isInterruptionFilterAllowed())
        assertFalse(policyGate.isSoundEffectsEnabled())
        assertFalse(policyGate.allowsIncomingRingtone())
        assertTrue(policyGate.policyState.value.isCacheWarm)
        assertEquals(3L, policyGate.policyState.value.revision)

        // Also verify cold-cache warmup preserves an in-flight onAudioModeChanged(MODE_IN_COMMUNICATION).
        policyGate.invalidateCachedState()
        assertFalse(policyGate.policyState.value.isCacheWarm)
        audioMode = AudioManager.MODE_NORMAL
        ringerMode = AudioManager.RINGER_MODE_NORMAL
        interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL
        soundEffects = true
        injectedModeChange = false
        onAudioModeQuery = {
            if (!injectedModeChange) {
                injectedModeChange = true
                audioMode = AudioManager.MODE_IN_COMMUNICATION
                onAudioModeChangedCallback?.invoke(AudioManager.MODE_IN_COMMUNICATION)
            }
        }

        policyGate.warmUpAsync()
        assertEquals(1, pendingRefreshTasks.size)
        pendingRefreshTasks.removeAt(0).run()

        assertTrue(policyGate.policyState.value.isCacheWarm)
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, policyGate.audioMode())
        assertTrue(policyGate.isRingerModeAudible())
        assertTrue(policyGate.isInterruptionFilterAllowed())
        assertFalse(policyGate.allowsIncomingRingtone())
    }

    @Test
    fun invalidateCachedStateDuringInFlightSnapshotDiscardsStaleSnapshotAndResetsReadinessToCold() {
        val now = 1_000L
        val pendingRefreshTasks = ArrayList<Runnable>()
        val manualExecutor = Executor { runnable ->
            val _ = pendingRefreshTasks.add(runnable)
        }

        var onQuery: (() -> Unit)? = null
        val bridge = SystemAudioPolicyGate.AndroidPolicyBridge(
            audioModeProvider = {
                onQuery?.invoke()
                AudioManager.MODE_NORMAL
            },
            ringerModeProvider = { AudioManager.RINGER_MODE_NORMAL },
            interruptionFilterProvider = { NotificationManager.INTERRUPTION_FILTER_ALL },
            soundEffectsEnabledProvider = { true },
            clockMs = { now },
            ttlMs = 2_000L,
            refreshExecutor = manualExecutor,
            sdkInt = Build.VERSION_CODES.S,
        )
        val policyGate = SystemAudioPolicyGate(bridge)

        // Start a warmup and invalidate while querySnapshot() is in flight.
        var invalidatedDuringQuery = false
        onQuery = {
            if (!invalidatedDuringQuery) {
                invalidatedDuringQuery = true
                policyGate.invalidateCachedState()
            }
        }

        policyGate.warmUpAsync()
        assertEquals(1, pendingRefreshTasks.size)
        pendingRefreshTasks.removeAt(0).run()

        // Stale snapshot must be discarded and readiness must remain cold.
        assertFalse(policyGate.policyState.value.isCacheWarm)
        assertEquals(0L, policyGate.policyState.value.revision)
        assertFalse(policyGate.allowsIncomingRingtone())
        // Cold read triggered a new background refresh; drain it to warm up cleanly.
        assertEquals(1, pendingRefreshTasks.size)
        onQuery = null
        pendingRefreshTasks.removeAt(0).run()

        assertTrue(policyGate.policyState.value.isCacheWarm)
        assertEquals(1L, policyGate.policyState.value.revision)
        assertTrue(policyGate.allowsIncomingRingtone())
    }

    @Test
    fun viewerHostAndSoundScreenWirePolicyCoordinatorContracts() {
        val rootDir = listOf(File("."), File("..")).first {
            File(it, "app/src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt").exists()
        }
        val viewerHostSrc = File(rootDir, "app/src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt").readText()
        assertTrue(viewerHostSrc.contains("isAppInForeground = { appInForeground.value }"))
        assertTrue(viewerHostSrc.contains("uiSounds.onAppBackgrounded()"))
        assertTrue(viewerHostSrc.contains("notificationTonePreview.stop()"))
        assertTrue(viewerHostSrc.contains("policyGate = systemAudioPolicyGate"))
        assertTrue(viewerHostSrc.contains("audioFocusCoordinator = audioFocusCoordinator"))
        assertTrue(viewerHostSrc.contains("incomingCallRingtone.isRinging.value"))
        assertTrue(viewerHostSrc.contains("audioFocusCoordinator.isRingtoneFocusActive"))
        assertTrue(
            viewerHostSrc.contains("onPlayAlertSound = { record -> foregroundAlertRouter.onNotificationPresented(record) }"),
        )
        assertTrue(viewerHostSrc.contains("uiSoundPolicy.canPlay("))
        assertTrue(viewerHostSrc.contains("uiSounds.play("))
        assertTrue(viewerHostSrc.contains("uiSoundPolicy.recordPlayed(cooldownBucket)"))
        assertTrue(viewerHostSrc.contains("systemAudioPolicyGate.startObserving()"))
        assertTrue(viewerHostSrc.contains("systemAudioPolicyGate.stopObserving()"))
        assertTrue(viewerHostSrc.contains("systemAudioPolicyGate.warmUpAsync()"))
        assertTrue(viewerHostSrc.contains("onAudioModeChanged = { systemAudioPolicyGate.warmUpAsync() }"))

        val soundScreenSrc = File(rootDir, "app/src/main/kotlin/app/linkpoint/viewer/ui/SoundScreen.kt").readText()
        assertTrue(soundScreenSrc.contains("host.uiSounds.playPreview(UiSoundEffect.IM_RECEIVED)"))
        assertTrue(soundScreenSrc.contains("host.uiSounds.playPreview(UiSoundEffect.TELEPORT)"))
        assertTrue(soundScreenSrc.contains("host.previewNotificationTone(channel)"))
        assertTrue(soundScreenSrc.contains("host.stopNotificationTonePreview()"))
        assertTrue(soundScreenSrc.contains("Lifecycle.Event.ON_PAUSE"))
        assertTrue(soundScreenSrc.contains("userInitiated = true"))

        val notifSettingsSrc = File(
            rootDir,
            "app/src/main/kotlin/app/linkpoint/viewer/ui/NotificationsAndConnectionSettingsSection.kt",
        ).readText()
        assertTrue(notifSettingsSrc.contains("host.previewNotificationTone(channel)"))
        assertTrue(notifSettingsSrc.contains("host.stopNotificationTonePreview()"))
        assertTrue(notifSettingsSrc.contains("Lifecycle.Event.ON_PAUSE"))
        assertFalse(notifSettingsSrc.contains("RingtoneManager.getRingtone"))
    }

    @Test
    fun suppressesChimesInteractionCuesAndLeasesWhileDictationFocusIsActive() {
        val bridge = FakeSystemAudioBridge()
        val focusCoordinator = AppAudioFocusCoordinator(bridge)
        val policyCoordinator = createCoordinator(
            bridge = bridge,
            audioFocusCoordinator = focusCoordinator,
            isAppInForeground = { true },
            isVoiceActive = { false },
        )

        assertTrue(policyCoordinator.canPlay(UiSoundEffect.IM_RECEIVED, 0.7f))
        assertTrue(policyCoordinator.canPlayInteraction(0.7f, userInitiated = false))
        assertTrue(policyCoordinator.canPlayInteraction(0.7f, userInitiated = true))

        val dictationOwner = Any()
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            focusCoordinator.requestDictationFocus(dictationOwner) {},
        )
        assertTrue(focusCoordinator.isDictationFocusActive)

        assertFalse(policyCoordinator.canPlay(UiSoundEffect.IM_RECEIVED, 0.7f))
        assertFalse(policyCoordinator.canPlay(UiSoundEffect.ALERT, 0.7f, userInitiated = true))
        assertFalse(policyCoordinator.canPlayInteraction(0.7f, userInitiated = false))
        assertFalse(policyCoordinator.canPlayInteraction(0.7f, userInitiated = true))
        assertNull(policyCoordinator.acquireFocusLease(UiSoundEffect.IM_RECEIVED, 0.7f))
        assertNull(focusCoordinator.acquireUiChimeLease())
        assertEquals(0, bridge.focusRequestCount)

        focusCoordinator.abandonDictationFocus(dictationOwner)
        assertFalse(focusCoordinator.isDictationFocusActive)
        assertTrue(policyCoordinator.canPlay(UiSoundEffect.IM_RECEIVED, 0.7f))
        assertTrue(policyCoordinator.canPlayInteraction(0.7f, userInitiated = false))
        val lease = policyCoordinator.acquireFocusLease(UiSoundEffect.IM_RECEIVED, 0.7f)
        assertNotNull(lease)
        policyCoordinator.releaseFocusLease(lease!!)
    }
}
