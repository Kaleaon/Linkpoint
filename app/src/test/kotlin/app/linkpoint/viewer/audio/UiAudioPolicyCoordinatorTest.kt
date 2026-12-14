package app.linkpoint.viewer.audio

import android.app.NotificationManager
import android.media.AudioManager
import app.linkpoint.viewer.theme.NavChrome
import app.linkpoint.viewer.ui.components.UiInteractionSound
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

    private class FakeSystemAudioBridge : UiAudioPolicyCoordinator.SystemAudioBridge {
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
        var invalidateCount: Int = 0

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

        override fun requestTransientFocus(): Int {
            focusRequestCount++
            if (throwOnRequestFocus) error("requestAudioFocus failed")
            return nextFocusResult
        }

        override fun abandonTransientFocus() {
            focusAbandonCount++
            if (throwOnAbandonFocus) error("abandonAudioFocusRequest failed")
        }

        override fun invalidateCachedState() {
            invalidateCount++
        }
    }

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
            val coordinator = UiAudioPolicyCoordinator(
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
        val coordinator = UiAudioPolicyCoordinator(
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
        val coordinator = UiAudioPolicyCoordinator(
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
            val coordinator = UiAudioPolicyCoordinator(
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
            val coordinator = UiAudioPolicyCoordinator(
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
    fun androidSystemAudioBridgeCachesStateWithinTtlRefreshesInBackgroundAndInvalidatesOnBackground() {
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

        val bridge = UiAudioPolicyCoordinator.AndroidSystemAudioBridge(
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
        )
        val coordinator = UiAudioPolicyCoordinator(
            bridge = bridge,
            isAppInForeground = { true },
            isVoiceActive = { false },
        )

        // Initial check populates cache with a single query snapshot.
        assertTrue(coordinator.canPlayInteraction(0.7f, userInitiated = false))
        assertEquals(1, queryCount.get())

        // Repeated checks within TTL reuse cached snapshot with zero additional IPC queries.
        now += 1_500L
        ringerMode = AudioManager.RINGER_MODE_SILENT
        assertTrue(coordinator.canPlayInteraction(0.7f, userInitiated = false))
        assertTrue(coordinator.canPlay(UiSoundEffect.IM_RECEIVED, 0.7f))
        assertEquals(1, queryCount.get())
        assertEquals(0, pendingRefreshTasks.size)

        // Past TTL: returns cached snapshot without blocking and schedules one background refresh.
        now += 500L
        assertTrue(coordinator.canPlay(UiSoundEffect.IM_RECEIVED, 0.7f))
        assertEquals(1, queryCount.get())
        assertEquals(1, pendingRefreshTasks.size)

        // Background refresh runs -> updated ringer mode takes effect.
        pendingRefreshTasks.removeAt(0).run()
        assertEquals(2, queryCount.get())
        assertFalse(coordinator.canPlay(UiSoundEffect.IM_RECEIVED, 0.7f))

        // abandonFocusOnBackground invalidates cached state so next foreground check queries fresh OS state.
        ringerMode = AudioManager.RINGER_MODE_NORMAL
        soundEffects = false
        coordinator.abandonFocusOnBackground()
        assertTrue(coordinator.canPlay(UiSoundEffect.IM_RECEIVED, 0.7f))
        assertFalse(coordinator.canPlayInteraction(0.7f, userInitiated = false))
        assertEquals(3, queryCount.get())
    }

    @Test
    fun respectsVolumeThresholdAndUiMuteIndependentlyOfWorldMasterMute() = withTempDir { dir ->
        runTest {
            val bridge = FakeSystemAudioBridge()
            val coordinator = UiAudioPolicyCoordinator(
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
            val coordinator = UiAudioPolicyCoordinator(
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
            val coordinator = UiAudioPolicyCoordinator(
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
            val coordinator = UiAudioPolicyCoordinator(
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
            val coordinator = UiAudioPolicyCoordinator(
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
    fun viewerHostAndSoundScreenWirePolicyCoordinatorContracts() {
        val rootDir = listOf(File("."), File("..")).first {
            File(it, "app/src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt").exists()
        }
        val viewerHostSrc = File(rootDir, "app/src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt").readText()
        assertTrue(viewerHostSrc.contains("isAppInForeground = { appInForeground.value }"))
        assertTrue(viewerHostSrc.contains("uiSounds.onAppBackgrounded()"))
        assertTrue(
            viewerHostSrc.contains("onPlayAlertSound = { record -> foregroundAlertRouter.onNotificationPresented(record) }"),
        )
        assertTrue(viewerHostSrc.contains("uiSoundPolicy.canPlay("))
        assertTrue(viewerHostSrc.contains("uiSounds.play(effect)"))
        assertTrue(viewerHostSrc.contains("uiSoundPolicy.recordPlayed(effect.category)"))

        val soundScreenSrc = File(rootDir, "app/src/main/kotlin/app/linkpoint/viewer/ui/SoundScreen.kt").readText()
        assertTrue(soundScreenSrc.contains("host.uiSounds.playPreview(UiSoundEffect.IM_RECEIVED)"))
        assertTrue(soundScreenSrc.contains("host.uiSounds.playPreview(UiSoundEffect.TELEPORT)"))
        assertTrue(soundScreenSrc.contains("userInitiated = true"))
    }
}
