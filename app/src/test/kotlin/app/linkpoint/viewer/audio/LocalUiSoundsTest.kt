package app.linkpoint.viewer.audio

import android.app.NotificationManager
import android.media.AudioManager
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.viewer.AlertEventClassifier
import app.linkpoint.viewer.BackgroundNotificationChannel
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.theme.NavChrome
import app.linkpoint.viewer.toNotificationChannel
import app.linkpoint.viewer.ui.components.UiInteractionSound
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class LocalUiSoundsTest {

    private data class PlayCall(
        val sampleId: Int,
        val leftVolume: Float,
        val rightVolume: Float,
        val streamId: Int,
    )

    private class FakeUiSoundPoolHandle(
        var autoCompleteOnLoad: Boolean = true,
        var loadStatus: Int = 0,
        var failLoadWithZero: Boolean = false,
        var throwOnLoad: Exception? = null,
        var onLoad: (() -> Unit)? = null,
    ) : UiSoundPoolHandle {
        private var listener: ((sampleId: Int, status: Int) -> Unit)? = null
        private val nextSampleId = AtomicInteger(1)
        private val nextStreamId = AtomicInteger(100)

        val loadedPaths = CopyOnWriteArrayList<String>()
        val loadedSampleIds = CopyOnWriteArrayList<Int>()
        val unloadedSampleIds = CopyOnWriteArrayList<Int>()
        val playCalls = CopyOnWriteArrayList<PlayCall>()
        val stoppedStreams = CopyOnWriteArrayList<Int>()
        val releaseCount = AtomicInteger(0)

        override fun setOnLoadCompleteListener(listener: (sampleId: Int, status: Int) -> Unit) {
            this.listener = listener
        }

        override fun load(path: String): Int {
            throwOnLoad?.let { throw it }
            loadedPaths += path
            onLoad?.invoke()
            if (failLoadWithZero) return 0
            val id = nextSampleId.getAndIncrement()
            loadedSampleIds += id
            if (autoCompleteOnLoad) {
                listener?.invoke(id, loadStatus)
            }
            return id
        }

        override fun unload(sampleId: Int): Boolean {
            unloadedSampleIds += sampleId
            return true
        }

        fun completeLoad(sampleId: Int, status: Int = 0) {
            listener?.invoke(sampleId, status)
        }

        override fun play(sampleId: Int, leftVolume: Float, rightVolume: Float): Int {
            val streamId = nextStreamId.getAndIncrement()
            playCalls += PlayCall(sampleId, leftVolume, rightVolume, streamId)
            return streamId
        }

        override fun stop(streamId: Int) {
            stoppedStreams += streamId
        }

        override fun release() {
            val _ = releaseCount.incrementAndGet()
        }
    }

    private class FakeUiCustomTonePlayer(
        private val throwOnPrepare: Exception? = null,
        private val throwOnStart: Exception? = null,
        private val onPrepare: ((FakeUiCustomTonePlayer, String) -> Unit)? = null,
    ) : UiCustomTonePlayer {
        var preparedUri: String? = null
        var startCount: Int = 0
        var leftVolume: Float = -1f
        var rightVolume: Float = -1f
        var stopCount: Int = 0
        var releaseCount: Int = 0
        private var completionListener: (() -> Unit)? = null
        private var errorListener: ((what: Int, extra: Int) -> Boolean)? = null

        override fun setVolume(leftVolume: Float, rightVolume: Float) {
            this.leftVolume = leftVolume
            this.rightVolume = rightVolume
        }

        override fun setOnCompletionListener(listener: () -> Unit) {
            completionListener = listener
        }

        override fun setOnErrorListener(listener: (what: Int, extra: Int) -> Boolean) {
            errorListener = listener
        }

        override fun prepare(uri: String) {
            preparedUri = uri
            onPrepare?.invoke(this, uri)
            throwOnPrepare?.let { throw it }
        }

        override fun start() {
            throwOnStart?.let { throw it }
            startCount++
        }

        override fun stop() {
            stopCount++
        }

        override fun release() {
            releaseCount++
        }

        fun simulateCompletion() {
            completionListener?.invoke()
        }

        fun simulateError(what: Int = 1, extra: Int = -1004) {
            val _ = errorListener?.invoke(what, extra)
        }
    }

    private class FakeSystemAudioBridge(
        var interruptionFilter: Int = NotificationManager.INTERRUPTION_FILTER_ALL,
        var currentRingerMode: Int = AudioManager.RINGER_MODE_NORMAL,
        var currentAudioMode: Int = AudioManager.MODE_NORMAL,
        var soundEffectsOn: Boolean = true,
    ) : SystemAudioPolicyGate.PolicyBridge,
        AppAudioFocusCoordinator.FocusBridge {
        var focusRequestCount = 0
        var focusAbandonCount = 0
        var invalidateCachedStateCount = 0
        private val activeUiChimeTokens = LinkedHashSet<Long>()

        override fun getAudioMode(): Int = currentAudioMode
        override fun getRingerMode(): Int = currentRingerMode
        override fun getCurrentInterruptionFilter(): Int = interruptionFilter
        override fun isSoundEffectsEnabled(): Boolean = soundEffectsOn
        override fun invalidateCachedState() {
            invalidateCachedStateCount++
        }
        override fun requestVoiceFocus(
            token: Long,
            onFocusChange: (Int) -> Unit,
        ): Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        override fun abandonVoiceFocus(token: Long) = Unit
        override fun requestRingtoneFocus(
            token: Long,
            onFocusChange: (Int) -> Unit,
        ): Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        override fun abandonRingtoneFocus(token: Long) = Unit
        override fun requestMediaFocus(
            token: Long,
            onFocusChange: (Int) -> Unit,
        ): Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        override fun abandonMediaFocus(token: Long) = Unit
        override fun requestUiChimeFocus(token: Long): Int {
            focusRequestCount++
            val _ = activeUiChimeTokens.add(token)
            return AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }

        override fun abandonUiChimeFocus(token: Long) {
            if (activeUiChimeTokens.remove(token)) {
                focusAbandonCount++
            }
        }
    }

    private class FakeClock(var nowMs: Long = 1_000L) {
        fun advance(deltaMs: Long) {
            nowMs += deltaMs
        }
    }

    private fun resolveFile(appRel: String, rootRel: String): File = listOf(File(appRel), File(rootRel)).first { it.exists() }

    private fun withTempDir(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("local_ui_sounds_test").toFile()
        try {
            block(dir)
        } finally {
            val _ = dir.deleteRecursively()
        }
    }

    @Test
    fun `each UiSoundEffect is synthesized and loaded once across repeated plays`() = withTempDir { dir ->
        val dispatcher = StandardTestDispatcher()
        val testScope = TestScope(dispatcher)
        val settings = MutableStateFlow(AudioSettings(masterVolume = 1.0f, uiSoundsVolume = 0.7f))
        val pool = FakeUiSoundPoolHandle(autoCompleteOnLoad = true)
        val clock = FakeClock()
        val synthCounts = HashMap<UiSoundEffect, Int>()

        val sounds = LocalUiSounds(
            scope = testScope,
            settings = settings,
            cacheDir = dir,
            poolFactory = { pool },
            clockMs = { clock.nowMs },
            ioDispatcher = dispatcher,
            synthesizer = { effect ->
                synthCounts[effect] = (synthCounts[effect] ?: 0) + 1
                LocalUiSounds.synthesize(effect)
            },
        )

        for (effect in UiSoundEffect.entries) {
            assertTrue(sounds.play(effect))
            testScope.advanceUntilIdle()
            clock.advance(1_000L)
            assertTrue(sounds.play(effect))
            testScope.advanceUntilIdle()
            clock.advance(1_000L)
        }

        assertEquals(UiSoundEffect.entries.size, pool.loadedPaths.size)
        for (effect in UiSoundEffect.entries) {
            assertEquals("Effect $effect should synthesize only once", 1, synthCounts[effect])
        }
        assertEquals(UiSoundEffect.entries.size * 2, pool.playCalls.size)
        sounds.release()
    }

    @Test
    fun `encodeMonoWav writes valid 44-byte RIFF WAVE mono PCM header and samples`() {
        val pcm = shortArrayOf(0, 1234, -5678, 32767, -32767, 42)
        val wav = LocalUiSounds.encodeMonoWav(pcm)

        assertEquals(LocalUiSounds.WAV_HEADER_BYTES + pcm.size * 2, wav.size)
        val buf = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)

        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals(36 + pcm.size * 2, buf.getInt(4))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(wav, 12, 4, Charsets.US_ASCII))
        assertEquals(16, buf.getInt(16))
        assertEquals(1.toShort(), buf.getShort(20)) // PCM
        assertEquals(1.toShort(), buf.getShort(22)) // mono
        assertEquals(44_100, buf.getInt(24))
        assertEquals(44_100 * 1 * 2, buf.getInt(28))
        assertEquals(2.toShort(), buf.getShort(32))
        assertEquals(16.toShort(), buf.getShort(34))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))
        assertEquals(pcm.size * 2, buf.getInt(40))

        for (i in pcm.indices) {
            assertEquals(pcm[i], buf.getShort(LocalUiSounds.WAV_HEADER_BYTES + i * 2))
        }
    }

    @Test
    fun `per-effect cooldown drops rapid duplicates and allows playback once elapsed`() = withTempDir { dir ->
        val dispatcher = StandardTestDispatcher()
        val testScope = TestScope(dispatcher)
        val settings = MutableStateFlow(AudioSettings())
        val pool = FakeUiSoundPoolHandle(autoCompleteOnLoad = true)
        val clock = FakeClock(1_000L)

        for (effect in UiSoundEffect.entries) {
            val cd = LocalUiSounds.cooldownMsFor(effect)
            assertTrue("Cooldown for $effect ($cd ms) must be in 150..300 ms", cd in 150L..300L)
        }

        val sounds = LocalUiSounds(
            scope = testScope,
            settings = settings,
            cacheDir = dir,
            poolFactory = { pool },
            clockMs = { clock.nowMs },
            ioDispatcher = dispatcher,
            synthesizer = LocalUiSounds::synthesize,
        )

        val cooldown = LocalUiSounds.cooldownMsFor(UiSoundEffect.IM_RECEIVED)
        assertTrue(sounds.play(UiSoundEffect.IM_RECEIVED))
        testScope.advanceUntilIdle()
        assertEquals(1, pool.playCalls.size)

        // Inside cooldown window -> dropped
        clock.advance(cooldown - 1L)
        assertFalse(sounds.play(UiSoundEffect.IM_RECEIVED))
        assertEquals(1, pool.playCalls.size)

        // Different effect has independent cooldown -> allowed
        assertTrue(sounds.play(UiSoundEffect.CHAT_MESSAGE))
        testScope.advanceUntilIdle()
        assertEquals(2, pool.playCalls.size)

        // Exact cooldown boundary -> allowed
        clock.advance(1L)
        assertTrue(sounds.play(UiSoundEffect.IM_RECEIVED))
        assertEquals(3, pool.playCalls.size)
        sounds.release()
    }

    @Test
    fun `concurrent streams are capped at MAX_UI_STREAMS and recover after stream end time`() = withTempDir { dir ->
        val dispatcher = StandardTestDispatcher()
        val testScope = TestScope(dispatcher)
        val settings = MutableStateFlow(AudioSettings())
        val pool = FakeUiSoundPoolHandle(autoCompleteOnLoad = true)
        val clock = FakeClock(1_000L)

        val sounds = LocalUiSounds(
            scope = testScope,
            settings = settings,
            cacheDir = dir,
            poolFactory = { pool },
            clockMs = { clock.nowMs },
            ioDispatcher = dispatcher,
            synthesizer = LocalUiSounds::synthesize,
        )

        // Pre-warm 4 effects cleanly spaced out so all are loaded in SoundPool.
        val effects = listOf(
            UiSoundEffect.CHAT_MESSAGE, // 45 ms
            UiSoundEffect.ALERT, // 160 ms
            UiSoundEffect.TELEPORT, // 420 ms
            UiSoundEffect.IM_RECEIVED, // 290 ms
        )
        for (effect in effects) {
            assertTrue(sounds.play(effect))
            testScope.advanceUntilIdle()
            clock.advance(1_000L)
        }
        pool.playCalls.clear()

        // Trigger all 4 at the same timestamp -> only first 3 play.
        val results = effects.map { sounds.play(it) }
        assertEquals(listOf(true, true, true, false), results)
        assertEquals(LocalUiSounds.MAX_UI_STREAMS, pool.playCalls.size)

        // Before shortest stream (CHAT_MESSAGE = 45 ms) finishes -> still capped.
        clock.advance(44L)
        assertFalse(sounds.play(UiSoundEffect.IM_RECEIVED))
        assertEquals(LocalUiSounds.MAX_UI_STREAMS, pool.playCalls.size)

        // At 45 ms CHAT_MESSAGE ends -> slot opens and IM_RECEIVED plays.
        clock.advance(1L)
        assertTrue(sounds.play(UiSoundEffect.IM_RECEIVED))
        assertEquals(LocalUiSounds.MAX_UI_STREAMS + 1, pool.playCalls.size)
        sounds.release()
    }

    @Test
    fun `calls during initial load coalesce into one playback and respect mute or release`() = withTempDir { dir ->
        val dispatcher = StandardTestDispatcher()
        val testScope = TestScope(dispatcher)
        val settings = MutableStateFlow(AudioSettings(masterVolume = 1.0f, uiSoundsVolume = 0.8f))
        val pool = FakeUiSoundPoolHandle(autoCompleteOnLoad = false)
        val clock = FakeClock(1_000L)
        val synthCount = AtomicInteger(0)

        val sounds = LocalUiSounds(
            scope = testScope,
            settings = settings,
            cacheDir = dir,
            poolFactory = { pool },
            clockMs = { clock.nowMs },
            ioDispatcher = dispatcher,
            synthesizer = { effect ->
                val _ = synthCount.incrementAndGet()
                LocalUiSounds.synthesize(effect)
            },
        )

        // Burst of 5 calls while IM_RECEIVED is still loading -> coalesced into 1 synthesis & 1 play.
        repeat(5) { assertTrue(sounds.play(UiSoundEffect.IM_RECEIVED)) }
        testScope.advanceUntilIdle()
        assertEquals(1, synthCount.get())
        assertEquals(1, pool.loadedSampleIds.size)
        assertEquals(0, pool.playCalls.size)

        pool.completeLoad(pool.loadedSampleIds[0], status = 0)
        assertEquals(1, pool.playCalls.size)

        // Mute UI sounds while TELEPORT is loading -> pending playback is cancelled on load complete.
        assertTrue(sounds.play(UiSoundEffect.TELEPORT))
        testScope.advanceUntilIdle()
        assertEquals(2, pool.loadedSampleIds.size)
        settings.value = settings.value.copy(uiSoundsOn = false)
        pool.completeLoad(pool.loadedSampleIds[1], status = 0)
        assertEquals(1, pool.playCalls.size)

        // Re-enable UI sounds and release while ALERT is loading -> pending playback is cancelled.
        settings.value = settings.value.copy(uiSoundsOn = true)
        assertTrue(sounds.play(UiSoundEffect.ALERT))
        testScope.advanceUntilIdle()
        assertEquals(3, pool.loadedSampleIds.size)
        sounds.release()
        pool.completeLoad(pool.loadedSampleIds[2], status = 0)
        assertEquals(1, pool.playCalls.size)
    }

    @Test
    fun `volume changes scale SoundPool playback without re-synthesizing and mute drops calls`() = withTempDir { dir ->
        val dispatcher = StandardTestDispatcher()
        val testScope = TestScope(dispatcher)
        val settings = MutableStateFlow(AudioSettings(masterVolume = 0.5f, uiSoundsVolume = 0.4f))
        val pool = FakeUiSoundPoolHandle(autoCompleteOnLoad = true)
        val clock = FakeClock(1_000L)
        val synthCount = AtomicInteger(0)

        val sounds = LocalUiSounds(
            scope = testScope,
            settings = settings,
            cacheDir = dir,
            poolFactory = { pool },
            clockMs = { clock.nowMs },
            ioDispatcher = dispatcher,
            synthesizer = { effect ->
                val _ = synthCount.incrementAndGet()
                LocalUiSounds.synthesize(effect)
            },
        )

        assertTrue(sounds.play(UiSoundEffect.SNAPSHOT_SHUTTER))
        testScope.advanceUntilIdle()
        assertEquals(1, pool.playCalls.size)
        assertEquals(0.4f, pool.playCalls[0].leftVolume, 0.001f)
        assertEquals(0.4f, pool.playCalls[0].rightVolume, 0.001f)

        // Change UI volume without re-synthesizing (independent of masterVolume).
        clock.advance(500L)
        settings.value = AudioSettings(masterVolume = 0.2f, uiSoundsVolume = 0.9f)
        assertTrue(sounds.play(UiSoundEffect.SNAPSHOT_SHUTTER))
        assertEquals(1, synthCount.get())
        assertEquals(2, pool.playCalls.size)
        assertEquals(0.9f, pool.playCalls[1].leftVolume, 0.001f)
        assertEquals(0.9f, pool.playCalls[1].rightVolume, 0.001f)

        // Mute via uiSoundsOn = false and zero UI volume drops calls; world masterMuted does not.
        clock.advance(500L)
        settings.value = settings.value.copy(masterMuted = false, uiSoundsOn = false)
        assertFalse(sounds.play(UiSoundEffect.SNAPSHOT_SHUTTER))
        settings.value = settings.value.copy(uiSoundsOn = true, uiSoundsVolume = 0f)
        assertFalse(sounds.play(UiSoundEffect.SNAPSHOT_SHUTTER))
        assertEquals(2, pool.playCalls.size)

        clock.advance(500L)
        settings.value = settings.value.copy(masterMuted = true, uiSoundsOn = true, uiSoundsVolume = 0.6f)
        assertTrue(sounds.play(UiSoundEffect.SNAPSHOT_SHUTTER))
        assertEquals(3, pool.playCalls.size)
        assertEquals(0.6f, pool.playCalls[2].leftVolume, 0.001f)
        assertEquals(0.6f, pool.playCalls[2].rightVolume, 0.001f)
        sounds.release()
    }

    @Test
    fun `disk write and SoundPool load failures fail safely and clear pending state`() = withTempDir { dir ->
        val dispatcher = StandardTestDispatcher()
        val testScope = TestScope(dispatcher)
        val settings = MutableStateFlow(AudioSettings())

        // 1) Cache path is an existing regular file so mkdirs fails.
        val blockedDir = File(dir, "not_a_dir").apply { writeText("occupied") }
        val poolForDiskErr = FakeUiSoundPoolHandle(autoCompleteOnLoad = true)
        val diskErrSounds = LocalUiSounds(
            scope = testScope,
            settings = settings,
            cacheDir = blockedDir,
            poolFactory = { poolForDiskErr },
            clockMs = { 1_000L },
            ioDispatcher = dispatcher,
            synthesizer = LocalUiSounds::synthesize,
        )
        assertTrue(diskErrSounds.play(UiSoundEffect.ALERT))
        testScope.advanceUntilIdle()
        assertEquals(0, poolForDiskErr.playCalls.size)
        diskErrSounds.release()

        // 2) SoundPool.load returns error status != 0, then succeeds on retry.
        val poolForLoadErr = FakeUiSoundPoolHandle(autoCompleteOnLoad = true, loadStatus = -1)
        val loadErrSounds = LocalUiSounds(
            scope = testScope,
            settings = settings,
            cacheDir = File(dir, "valid_cache"),
            poolFactory = { poolForLoadErr },
            clockMs = { 1_000L },
            ioDispatcher = dispatcher,
            synthesizer = LocalUiSounds::synthesize,
        )
        assertTrue(loadErrSounds.play(UiSoundEffect.FRIEND_ONLINE))
        testScope.advanceUntilIdle()
        assertEquals(0, poolForLoadErr.playCalls.size)

        // Retry after load failure succeeds cleanly because pending/loading state was cleared.
        poolForLoadErr.loadStatus = 0
        assertTrue(loadErrSounds.play(UiSoundEffect.FRIEND_ONLINE))
        testScope.advanceUntilIdle()
        assertEquals(1, poolForLoadErr.playCalls.size)
        loadErrSounds.release()
    }

    @Test
    fun `release is idempotent, stops active streams, and ignores later plays`() = withTempDir { dir ->
        val dispatcher = StandardTestDispatcher()
        val testScope = TestScope(dispatcher)
        val settings = MutableStateFlow(AudioSettings())
        val pool = FakeUiSoundPoolHandle(autoCompleteOnLoad = true)
        val clock = FakeClock(1_000L)

        val sounds = LocalUiSounds(
            scope = testScope,
            settings = settings,
            cacheDir = dir,
            poolFactory = { pool },
            clockMs = { clock.nowMs },
            ioDispatcher = dispatcher,
            synthesizer = LocalUiSounds::synthesize,
        )

        assertTrue(sounds.play(UiSoundEffect.IM_RECEIVED))
        assertTrue(sounds.play(UiSoundEffect.TELEPORT))
        testScope.advanceUntilIdle()
        assertEquals(2, pool.playCalls.size)
        val activeStreamIds = pool.playCalls.map { it.streamId }

        sounds.release()
        sounds.release()

        assertEquals(1, pool.releaseCount.get())
        assertEquals(activeStreamIds, pool.stoppedStreams)

        clock.advance(5_000L)
        assertFalse(sounds.play(UiSoundEffect.IM_RECEIVED))
        assertFalse(sounds.play(UiSoundEffect.ALERT))
        testScope.advanceUntilIdle()
        assertEquals(2, pool.playCalls.size)
    }

    @Test
    fun `scope completion invokes release when wired via invokeOnCompletion`() = withTempDir { dir ->
        val dispatcher = StandardTestDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val settings = MutableStateFlow(AudioSettings())
        val pool = FakeUiSoundPoolHandle(autoCompleteOnLoad = true)
        val sounds = LocalUiSounds(
            scope = scope,
            settings = settings,
            cacheDir = dir,
            poolFactory = { pool },
            clockMs = { 1_000L },
            ioDispatcher = dispatcher,
            synthesizer = LocalUiSounds::synthesize,
        )
        val _ = scope.coroutineContext[kotlinx.coroutines.Job]?.invokeOnCompletion {
            sounds.release()
        }

        assertTrue(sounds.play(UiSoundEffect.IM_RECEIVED))
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, pool.playCalls.size)

        scope.cancel()
        assertEquals(1, pool.releaseCount.get())
    }

    @Test
    fun `playInteraction routes pack-aware cues through SoundPool with caching and dynamic volume`() = withTempDir { dir ->
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val settings = MutableStateFlow(
            AudioSettings(
                masterMuted = false,
                masterVolume = 1.0f,
                uiSoundsOn = true,
                uiSoundsVolume = 0.8f,
                uiInteractionSoundsOn = true,
                uiPackAudioThemeEnabled = true,
            ),
        )
        var now = 1_000L
        val pool = FakeUiSoundPoolHandle(autoCompleteOnLoad = true)
        val sounds = LocalUiSounds(
            scope = scope,
            settings = settings,
            cacheDir = dir,
            poolFactory = { pool },
            clockMs = { now },
            ioDispatcher = dispatcher,
            synthesizer = LocalUiSounds::synthesize,
        )

        sounds.playInteraction(UiInteractionSound.BUTTON_TAP, NavChrome.PIP_BOY)
        scope.advanceUntilIdle()
        assertEquals(1, pool.loadedPaths.size)
        assertTrue(
            pool.loadedPaths.single().endsWith(
                "interaction_retro_console_button_tap_v${LocalUiSounds.SYNTH_CACHE_VERSION}.wav",
            ),
        )
        assertEquals(0, sounds.interactionCueCacheSize())
        assertEquals(1, pool.playCalls.size)
        assertEquals(0.8f, pool.playCalls.last().leftVolume, 0.001f)

        // Second tap after rate-limit interval reuses loaded SoundPool sample with updated volume.
        now += 100L
        settings.value = settings.value.copy(uiSoundsVolume = 0.4f)
        sounds.playInteraction(UiInteractionSound.BUTTON_TAP, NavChrome.PIP_BOY)
        assertEquals(1, pool.loadedPaths.size)
        assertEquals(2, pool.playCalls.size)
        assertEquals(0.4f, pool.playCalls.last().leftVolume, 0.001f)

        // Release stops active streams and ignores subsequent interaction cues.
        sounds.release()
        now += 100L
        sounds.playInteraction(UiInteractionSound.TAB_SWITCH, NavChrome.LCARS_SPLIT_FRAME)
        scope.advanceUntilIdle()
        assertEquals(1, pool.loadedPaths.size)
        assertEquals(2, pool.playCalls.size)
    }

    @Test
    fun `playInteraction rate-limits rapid slider ticks before querying policy bridge`() = withTempDir { dir ->
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val settings = MutableStateFlow(AudioSettings(uiSoundsOn = true, uiInteractionSoundsOn = true))
        var now = 1_000L
        val bridgeQueries = AtomicInteger(0)
        val coordinator = UiAudioPolicyCoordinator(
            policyGate = SystemAudioPolicyGate(
                object : SystemAudioPolicyGate.PolicyBridge {
                    override fun getAudioMode(): Int {
                        val _ = bridgeQueries.incrementAndGet()
                        return AudioManager.MODE_NORMAL
                    }

                    override fun getRingerMode(): Int = AudioManager.RINGER_MODE_NORMAL
                    override fun getCurrentInterruptionFilter(): Int = NotificationManager.INTERRUPTION_FILTER_ALL
                    override fun isSoundEffectsEnabled(): Boolean = true
                },
            ),
            audioFocusCoordinator = AppAudioFocusCoordinator(FakeSystemAudioBridge()),
            isAppInForeground = { true },
            isVoiceActive = { false },
        )
        val pool = FakeUiSoundPoolHandle(autoCompleteOnLoad = true)
        val sounds = LocalUiSounds(
            scope = scope,
            settings = settings,
            cacheDir = dir,
            policyCoordinator = coordinator,
            poolFactory = { pool },
            clockMs = { now },
            ioDispatcher = dispatcher,
        )

        // First tick passes rate limiter and stages/loads sample.
        sounds.playInteraction(UiInteractionSound.SLIDER_DETENT, NavChrome.PIP_BOY)
        scope.advanceUntilIdle()
        val queriesAfterFirst = bridgeQueries.get()
        assertTrue(queriesAfterFirst > 0)

        // Rapid slider ticks within 35 ms window exit before touching policyCoordinator / bridge.
        repeat(10) { step ->
            now = 1_000L + step + 1L
            sounds.playInteraction(UiInteractionSound.SLIDER_DETENT, NavChrome.PIP_BOY)
        }
        assertEquals(queriesAfterFirst, bridgeQueries.get())
        assertEquals(1, pool.playCalls.size)

        // After 35 ms window elapses, tick queries policy once and plays.
        now = 1_035L
        sounds.playInteraction(UiInteractionSound.SLIDER_DETENT, NavChrome.PIP_BOY)
        assertEquals(queriesAfterFirst + 1, bridgeQueries.get())
        assertEquals(2, pool.playCalls.size)
        sounds.release()
    }

    @Test
    fun `pending interaction policy check runs outside lock and releases inFlightPlays when rejected`() = withTempDir { dir ->
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val settings = MutableStateFlow(AudioSettings(uiSoundsOn = true, uiInteractionSoundsOn = true))
        var now = 1_000L
        var soundEffectsEnabled = true
        var reentrantCallSucceeded = false
        var soundsRef: LocalUiSounds? = null
        val coordinator = UiAudioPolicyCoordinator(
            policyGate = SystemAudioPolicyGate(
                object : SystemAudioPolicyGate.PolicyBridge {
                    override fun getAudioMode(): Int = AudioManager.MODE_NORMAL
                    override fun getRingerMode(): Int = AudioManager.RINGER_MODE_NORMAL
                    override fun getCurrentInterruptionFilter(): Int = NotificationManager.INTERRUPTION_FILTER_ALL
                    override fun isSoundEffectsEnabled(): Boolean {
                        // Verify LocalUiSounds.lock is NOT held during policy check by re-entering on a background thread.
                        if (!soundEffectsEnabled) {
                            val t = Thread {
                                val _ = soundsRef?.play(UiSoundEffect.CHAT_MESSAGE)
                                reentrantCallSucceeded = true
                            }
                            t.start()
                            t.join(2_000L)
                        }
                        return soundEffectsEnabled
                    }
                },
            ),
            audioFocusCoordinator = AppAudioFocusCoordinator(FakeSystemAudioBridge()),
            isAppInForeground = { true },
            isVoiceActive = { false },
        )
        val pool = FakeUiSoundPoolHandle(autoCompleteOnLoad = false)
        val sounds = LocalUiSounds(
            scope = scope,
            settings = settings,
            cacheDir = dir,
            policyCoordinator = coordinator,
            poolFactory = { pool },
            clockMs = { now },
            ioDispatcher = dispatcher,
        )
        soundsRef = sounds

        // Queue interaction load while sound effects are enabled.
        sounds.playInteraction(UiInteractionSound.BUTTON_TAP, NavChrome.PIP_BOY)
        scope.advanceUntilIdle()
        assertEquals(1, pool.loadedSampleIds.size)

        // Disable sound effects before load completes -> unlocked policy check rejects and releases inFlightPlays.
        soundEffectsEnabled = false
        pool.completeLoad(pool.loadedSampleIds.single(), status = 0)
        assertTrue("Policy check during pending load must run outside LocalUiSounds.lock", reentrantCallSucceeded)
        assertEquals(0, pool.playCalls.size)

        // Re-enable sound effects and verify MAX_UI_STREAMS capacity was not leaked by the rejected play.
        soundEffectsEnabled = true
        now += 100L
        repeat(LocalUiSounds.MAX_UI_STREAMS) { idx ->
            now += 20L
            sounds.playInteraction(UiInteractionSound.BUTTON_TAP, NavChrome.PIP_BOY)
            assertEquals(idx + 1, pool.playCalls.size)
        }
        sounds.release()
    }

    @Test
    fun `switching active UiAudioProfile unloads ready samples immediately and defers still-loading samples`() = withTempDir { dir ->
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val settings = MutableStateFlow(
            AudioSettings(uiSoundsOn = true, uiInteractionSoundsOn = true, uiPackAudioThemeEnabled = true),
        )
        var now = 1_000L
        val pool = FakeUiSoundPoolHandle(autoCompleteOnLoad = false)
        val sounds = LocalUiSounds(
            scope = scope,
            settings = settings,
            cacheDir = dir,
            poolFactory = { pool },
            clockMs = { now },
            ioDispatcher = dispatcher,
        )

        // Load two cues in RETRO_CONSOLE: BUTTON_TAP finishes loading, DRAWER_OPEN stays in-flight.
        sounds.playInteraction(UiInteractionSound.BUTTON_TAP, NavChrome.PIP_BOY)
        sounds.playInteraction(UiInteractionSound.DRAWER_OPEN, NavChrome.PIP_BOY)
        scope.advanceUntilIdle()
        assertEquals(2, pool.loadedSampleIds.size)
        val readyRetroId = pool.loadedSampleIds[0]
        val loadingRetroId = pool.loadedSampleIds[1]
        pool.completeLoad(readyRetroId, status = 0)
        assertEquals(1, pool.playCalls.size)

        // Switch active profile to TACTICAL_SCIFI: ready RETRO sample unloads immediately, loading one waits.
        now += 100L
        sounds.playInteraction(UiInteractionSound.TAB_SWITCH, NavChrome.LCARS_SPLIT_FRAME)
        assertEquals(listOf(readyRetroId), pool.unloadedSampleIds.toList())

        // Once the deferred RETRO sample finishes loading, it unloads cleanly without playing.
        pool.completeLoad(loadingRetroId, status = 0)
        assertEquals(listOf(readyRetroId, loadingRetroId), pool.unloadedSampleIds.toList())
        assertEquals(1, pool.playCalls.size)

        // New TACTICAL_SCIFI sample loads and plays normally.
        scope.advanceUntilIdle()
        assertEquals(3, pool.loadedSampleIds.size)
        pool.completeLoad(pool.loadedSampleIds[2], status = 0)
        assertEquals(2, pool.playCalls.size)
        sounds.release()
    }

    @Test
    fun `reuses valid mono WAV files on disk and prunes stale tmp and legacy stereo WAVs once`() = withTempDir { dir ->
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val settings = MutableStateFlow(AudioSettings())

        // Seed cacheDir with a stale .tmp file, an unversioned valid mono WAV, an outdated
        // versioned WAV, and a legacy 2-channel stereo WAV.
        val staleTmp = File(dir, "im_received.wav.12345.tmp").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val unversionedMonoWav = File(dir, "chat_message.wav").apply {
            writeBytes(LocalUiSounds.encodeMonoWav(shortArrayOf(100, -100, 200, -200)))
        }
        val outdatedVersionWav = File(dir, "teleport_v0.wav").apply {
            writeBytes(LocalUiSounds.encodeMonoWav(shortArrayOf(100, -100, 200, -200)))
        }
        val legacyStereoWav = File(dir, "alert_v${LocalUiSounds.SYNTH_CACHE_VERSION}.wav").apply {
            val monoWav = LocalUiSounds.encodeMonoWav(shortArrayOf(100, -100, 200, -200))
            // Patch channel count at offset 22 to 2 (stereo) and blockAlign/byteRate accordingly.
            val buf = ByteBuffer.wrap(monoWav).order(ByteOrder.LITTLE_ENDIAN)
            buf.putShort(22, 2.toShort())
            buf.putInt(28, LocalUiSounds.SAMPLE_RATE * 2 * 2)
            buf.putShort(32, 4.toShort())
            writeBytes(monoWav)
        }
        assertTrue(LocalUiSounds.isValidMonoWavFile(unversionedMonoWav))
        assertTrue(LocalUiSounds.isValidMonoWavFile(outdatedVersionWav))
        assertFalse(LocalUiSounds.isValidMonoWavFile(legacyStereoWav))

        // First instance prunes stale files and writes valid mono WAV for IM_RECEIVED.
        val pool1 = FakeUiSoundPoolHandle(autoCompleteOnLoad = true)
        val synthCount1 = AtomicInteger(0)
        val sounds1 = LocalUiSounds(
            scope = scope,
            settings = settings,
            cacheDir = dir,
            poolFactory = { pool1 },
            clockMs = { 1_000L },
            ioDispatcher = dispatcher,
            synthesizer = { effect ->
                val _ = synthCount1.incrementAndGet()
                LocalUiSounds.synthesize(effect)
            },
        )
        assertTrue(sounds1.play(UiSoundEffect.IM_RECEIVED))
        scope.advanceUntilIdle()
        assertEquals(1, synthCount1.get())
        assertFalse("Stale .tmp file must be pruned", staleTmp.exists())
        assertFalse("Unversioned WAV must be pruned", unversionedMonoWav.exists())
        assertFalse("Outdated versioned WAV must be pruned", outdatedVersionWav.exists())
        assertFalse("Legacy stereo WAV must be pruned", legacyStereoWav.exists())
        val cachedMonoWav = File(dir, "im_received_v${LocalUiSounds.SYNTH_CACHE_VERSION}.wav")
        assertTrue(LocalUiSounds.isValidMonoWavFile(cachedMonoWav))
        val originalBytes = cachedMonoWav.readBytes()
        sounds1.release()

        // Second instance on the same cacheDir reuses cached mono WAV without re-synthesizing.
        val pool2 = FakeUiSoundPoolHandle(autoCompleteOnLoad = true)
        val synthCount2 = AtomicInteger(0)
        val sounds2 = LocalUiSounds(
            scope = scope,
            settings = settings,
            cacheDir = dir,
            poolFactory = { pool2 },
            clockMs = { 2_000L },
            ioDispatcher = dispatcher,
            synthesizer = { effect ->
                val _ = synthCount2.incrementAndGet()
                LocalUiSounds.synthesize(effect)
            },
        )
        assertTrue(sounds2.play(UiSoundEffect.IM_RECEIVED))
        scope.advanceUntilIdle()
        assertEquals("Valid mono WAV on disk must be reused without synthesis", 0, synthCount2.get())
        assertEquals(1, pool2.playCalls.size)
        assertTrue(originalBytes.contentEquals(cachedMonoWav.readBytes()))
        sounds2.release()
    }

    @Test
    fun `LocalUiSounds avoids AudioTrack and Thread sleep and ViewerHost wires cacheDir and release`() {
        val localUiSoundsSrc = resolveFile(
            "src/main/kotlin/app/linkpoint/viewer/audio/LocalUiSounds.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/audio/LocalUiSounds.kt",
        ).readText()

        assertFalse("LocalUiSounds must not use AudioTrack", localUiSoundsSrc.contains("AudioTrack"))
        assertFalse("LocalUiSounds must not call Thread.sleep", localUiSoundsSrc.contains("Thread.sleep"))
        assertTrue(
            "LocalUiSounds must configure USAGE_ASSISTANCE_SONIFICATION",
            localUiSoundsSrc.contains("USAGE_ASSISTANCE_SONIFICATION"),
        )
        assertTrue(
            "LocalUiSounds must configure CONTENT_TYPE_SONIFICATION",
            localUiSoundsSrc.contains("CONTENT_TYPE_SONIFICATION"),
        )

        val viewerHostSrc = resolveFile(
            "src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt",
        ).readText()

        assertTrue(
            "ViewerHost must pass ui_sounds cache directory to LocalUiSounds",
            viewerHostSrc.contains("\"ui_sounds\""),
        )
        assertTrue(
            "ViewerHost must release uiSounds on scope completion",
            viewerHostSrc.contains("uiSounds.release()"),
        )
        assertTrue(
            "ViewerHost must wire notificationToneProvider into LocalUiSounds",
            viewerHostSrc.contains("notificationToneProvider = { channel -> notificationToneUris.value[channel] }"),
        )
        assertTrue(
            "ViewerHost must forward AlertBackgroundChannel to playUiSound for custom/silent per-channel tones",
            viewerHostSrc.contains("channel = channel?.toNotificationChannel()"),
        )
        val groupChatClassification = AlertEventClassifier.classifyGroupChat(
            GroupChatEntry(
                id = 1L,
                groupId = UUID.randomUUID(),
                fromId = UUID.randomUUID(),
                fromName = "Member",
                text = "Hello group",
                outgoing = false,
                timestampMs = 1_000L,
            ),
        )
        assertEquals(
            BackgroundNotificationChannel.GROUP_CHAT,
            groupChatClassification?.backgroundChannel?.toNotificationChannel(),
        )
    }

    @Test
    fun `notificationChannelFor maps all notification effects and leaves non-notification effects procedural`() {
        assertEquals(BackgroundNotificationChannel.PRIVATE_IM, LocalUiSounds.notificationChannelFor(UiSoundEffect.IM_RECEIVED))
        assertEquals(BackgroundNotificationChannel.GROUP_CHAT, LocalUiSounds.notificationChannelFor(UiSoundEffect.GROUP_NOTICE))
        assertEquals(BackgroundNotificationChannel.LOCAL_CHAT, LocalUiSounds.notificationChannelFor(UiSoundEffect.CHAT_MESSAGE))
        assertEquals(BackgroundNotificationChannel.INVENTORY_OFFERS, LocalUiSounds.notificationChannelFor(UiSoundEffect.OFFER_RECEIVED))
        assertEquals(BackgroundNotificationChannel.WORLD_ALERTS, LocalUiSounds.notificationChannelFor(UiSoundEffect.FRIEND_ONLINE))
        assertEquals(BackgroundNotificationChannel.WORLD_ALERTS, LocalUiSounds.notificationChannelFor(UiSoundEffect.ALERT))
        assertNull(LocalUiSounds.notificationChannelFor(UiSoundEffect.PAYMENT))
        assertNull(LocalUiSounds.notificationChannelFor(UiSoundEffect.INVENTORY_UNPACKED))
        assertNull(LocalUiSounds.notificationChannelFor(UiSoundEffect.TELEPORT))
        assertNull(LocalUiSounds.notificationChannelFor(UiSoundEffect.SNAPSHOT_SHUTTER))
    }

    @Test
    fun `custom tones play via MediaPlayer adapter with category volume, focus lease, DND gate, and channel override`() = withTempDir { dir ->
        val dispatcher = StandardTestDispatcher()
        val testScope = TestScope(dispatcher)
        val settings = MutableStateFlow(AudioSettings(uiSoundsOn = true, uiSoundsVolume = 0.65f))
        val bridge = FakeSystemAudioBridge()
        val coordinator = UiAudioPolicyCoordinator(
            policyGate = SystemAudioPolicyGate(bridge),
            audioFocusCoordinator = AppAudioFocusCoordinator(bridge),
            isAppInForeground = { true },
            isVoiceActive = { false },
        )
        val pool = FakeUiSoundPoolHandle(autoCompleteOnLoad = true)
        val clock = FakeClock(1_000L)
        val createdPlayers = CopyOnWriteArrayList<FakeUiCustomTonePlayer>()
        val tones = mutableMapOf<BackgroundNotificationChannel, String?>(
            BackgroundNotificationChannel.PRIVATE_IM to "content://media/internal/audio/media/10",
            BackgroundNotificationChannel.GROUP_CHAT to "content://media/internal/audio/media/20",
            BackgroundNotificationChannel.LOCAL_CHAT to "content://media/internal/audio/media/30",
            BackgroundNotificationChannel.INVENTORY_OFFERS to "content://media/internal/audio/media/40",
            BackgroundNotificationChannel.WORLD_ALERTS to "content://media/internal/audio/media/50",
        )

        val sounds = LocalUiSounds(
            scope = testScope,
            settings = settings,
            cacheDir = dir,
            policyCoordinator = coordinator,
            poolFactory = { pool },
            clockMs = { clock.nowMs },
            ioDispatcher = dispatcher,
            synthesizer = LocalUiSounds::synthesize,
            notificationToneProvider = { ch -> tones[ch] },
            customTonePlayerFactory = { FakeUiCustomTonePlayer().also { createdPlayers += it } },
        )

        // Private IM uses PRIVATE_IM custom URI and acquires focus.
        assertTrue(sounds.play(UiSoundEffect.IM_RECEIVED))
        testScope.runCurrent()
        assertEquals(1, createdPlayers.size)
        assertEquals("content://media/internal/audio/media/10", createdPlayers[0].preparedUri)
        assertEquals(0.65f, createdPlayers[0].leftVolume, 0.001f)
        assertEquals(0.65f, createdPlayers[0].rightVolume, 0.001f)
        assertTrue(coordinator.isFocusHeld)
        assertEquals(0, pool.playCalls.size)

        // Completion releases player and abandons focus.
        createdPlayers[0].simulateCompletion()
        assertEquals(1, createdPlayers[0].releaseCount)
        assertFalse(coordinator.isFocusHeld)

        // Group chat message overrides IM_RECEIVED onto GROUP_CHAT custom URI.
        clock.advance(500L)
        assertTrue(sounds.play(UiSoundEffect.IM_RECEIVED, channel = BackgroundNotificationChannel.GROUP_CHAT))
        testScope.runCurrent()
        assertEquals(2, createdPlayers.size)
        assertEquals("content://media/internal/audio/media/20", createdPlayers[1].preparedUri)
        createdPlayers[1].simulateCompletion()

        // Remaining categories play their configured custom URIs.
        clock.advance(500L)
        assertTrue(sounds.play(UiSoundEffect.CHAT_MESSAGE))
        testScope.runCurrent()
        assertEquals("content://media/internal/audio/media/30", createdPlayers.last().preparedUri)
        createdPlayers.last().simulateCompletion()

        clock.advance(500L)
        assertTrue(sounds.play(UiSoundEffect.OFFER_RECEIVED))
        testScope.runCurrent()
        assertEquals("content://media/internal/audio/media/40", createdPlayers.last().preparedUri)
        createdPlayers.last().simulateCompletion()

        clock.advance(500L)
        assertTrue(sounds.play(UiSoundEffect.ALERT))
        testScope.runCurrent()
        assertEquals("content://media/internal/audio/media/50", createdPlayers.last().preparedUri)
        createdPlayers.last().simulateCompletion()

        // OS DND suppresses custom tone without creating a player or acquiring focus.
        clock.advance(500L)
        val playersBeforeDnd = createdPlayers.size
        val focusBeforeDnd = bridge.focusRequestCount
        bridge.interruptionFilter = NotificationManager.INTERRUPTION_FILTER_NONE
        assertFalse(sounds.play(UiSoundEffect.IM_RECEIVED))
        testScope.runCurrent()
        assertEquals(playersBeforeDnd, createdPlayers.size)
        assertEquals(focusBeforeDnd, bridge.focusRequestCount)

        // Non-notification effects stay on procedural SoundPool even when all 5 channels have custom URIs.
        bridge.interruptionFilter = NotificationManager.INTERRUPTION_FILTER_ALL
        clock.advance(500L)
        assertTrue(sounds.play(UiSoundEffect.PAYMENT))
        assertTrue(sounds.play(UiSoundEffect.TELEPORT))
        assertTrue(sounds.play(UiSoundEffect.SNAPSHOT_SHUTTER))
        testScope.advanceUntilIdle()
        assertEquals(playersBeforeDnd, createdPlayers.size)
        assertEquals(3, pool.playCalls.size)
        sounds.release()
    }

    @Test
    fun `silent channel suppresses foreground playback without acquiring audio focus or touching players`() = withTempDir { dir ->
        val dispatcher = StandardTestDispatcher()
        val testScope = TestScope(dispatcher)
        val settings = MutableStateFlow(AudioSettings(uiSoundsOn = true, uiSoundsVolume = 0.8f))
        val bridge = FakeSystemAudioBridge()
        val coordinator = UiAudioPolicyCoordinator(
            policyGate = SystemAudioPolicyGate(bridge),
            audioFocusCoordinator = AppAudioFocusCoordinator(bridge),
            isAppInForeground = { true },
            isVoiceActive = { false },
        )
        val pool = FakeUiSoundPoolHandle(autoCompleteOnLoad = true)
        val createdPlayers = CopyOnWriteArrayList<FakeUiCustomTonePlayer>()

        val sounds = LocalUiSounds(
            scope = testScope,
            settings = settings,
            cacheDir = dir,
            policyCoordinator = coordinator,
            poolFactory = { pool },
            clockMs = { 1_000L },
            ioDispatcher = dispatcher,
            synthesizer = LocalUiSounds::synthesize,
            notificationToneProvider = { ch ->
                if (ch == BackgroundNotificationChannel.LOCAL_CHAT) Prefs.NOTIFICATION_TONE_SILENT else null
            },
            customTonePlayerFactory = { FakeUiCustomTonePlayer().also { createdPlayers += it } },
        )

        assertFalse(sounds.play(UiSoundEffect.CHAT_MESSAGE))
        testScope.advanceUntilIdle()

        assertEquals(0, bridge.focusRequestCount)
        assertFalse(coordinator.isFocusHeld)
        assertEquals(0, createdPlayers.size)
        assertEquals(0, pool.playCalls.size)

        // Default channel (PRIVATE_IM -> null) still plays procedural SoundPool chime.
        assertTrue(sounds.play(UiSoundEffect.IM_RECEIVED))
        testScope.advanceUntilIdle()
        assertEquals(1, pool.playCalls.size)
        assertEquals(0, createdPlayers.size)
        sounds.release()
    }

    @Test
    fun `custom tone caps concurrency to one, enforces 4s timeout, and releases on background or release`() = withTempDir { dir ->
        val dispatcher = StandardTestDispatcher()
        val testScope = TestScope(dispatcher)
        val settings = MutableStateFlow(AudioSettings(uiSoundsOn = true, uiSoundsVolume = 0.7f))
        val bridge = FakeSystemAudioBridge()
        val coordinator = UiAudioPolicyCoordinator(
            policyGate = SystemAudioPolicyGate(bridge),
            audioFocusCoordinator = AppAudioFocusCoordinator(bridge),
            isAppInForeground = { true },
            isVoiceActive = { false },
        )
        val pool = FakeUiSoundPoolHandle(autoCompleteOnLoad = true)
        val clock = FakeClock(1_000L)
        val createdPlayers = CopyOnWriteArrayList<FakeUiCustomTonePlayer>()

        val sounds = LocalUiSounds(
            scope = testScope,
            settings = settings,
            cacheDir = dir,
            policyCoordinator = coordinator,
            poolFactory = { pool },
            clockMs = { clock.nowMs },
            ioDispatcher = dispatcher,
            synthesizer = LocalUiSounds::synthesize,
            notificationToneProvider = { "content://media/internal/audio/media/99" },
            customTonePlayerFactory = { FakeUiCustomTonePlayer().also { createdPlayers += it } },
        )

        // 1) Concurrency cap: second alert stops and releases first player before starting.
        assertTrue(sounds.play(UiSoundEffect.IM_RECEIVED))
        testScope.runCurrent()
        assertEquals(1, createdPlayers.size)
        assertEquals(0, createdPlayers[0].releaseCount)

        clock.advance(500L)
        assertTrue(sounds.play(UiSoundEffect.ALERT))
        testScope.runCurrent()
        assertEquals(2, createdPlayers.size)
        assertEquals(1, createdPlayers[0].stopCount)
        assertEquals(1, createdPlayers[0].releaseCount)
        assertEquals(0, createdPlayers[1].releaseCount)
        assertTrue(coordinator.isFocusHeld)

        // 2) 4-second timeout stops and releases long custom tone and abandons focus.
        testScope.advanceTimeBy(LocalUiSounds.MAX_CUSTOM_TONE_DURATION_MS - 1L)
        testScope.runCurrent()
        assertEquals(0, createdPlayers[1].releaseCount)
        assertTrue(coordinator.isFocusHeld)

        testScope.advanceTimeBy(1L)
        testScope.runCurrent()
        assertEquals(1, createdPlayers[1].stopCount)
        assertEquals(1, createdPlayers[1].releaseCount)
        assertFalse(coordinator.isFocusHeld)

        // 3) onAppBackgrounded stops and releases active custom player immediately.
        clock.advance(500L)
        assertTrue(sounds.play(UiSoundEffect.IM_RECEIVED))
        testScope.runCurrent()
        assertEquals(3, createdPlayers.size)
        assertTrue(coordinator.isFocusHeld)

        sounds.onAppBackgrounded()
        assertEquals(1, createdPlayers[2].stopCount)
        assertEquals(1, createdPlayers[2].releaseCount)
        assertFalse(coordinator.isFocusHeld)

        // 4) release() stops and releases active custom player immediately.
        clock.advance(500L)
        assertTrue(sounds.play(UiSoundEffect.IM_RECEIVED))
        testScope.runCurrent()
        assertEquals(4, createdPlayers.size)
        sounds.release()
        assertEquals(1, createdPlayers[3].stopCount)
        assertEquals(1, createdPlayers[3].releaseCount)
        assertFalse(coordinator.isFocusHeld)
    }

    @Test
    fun `custom tone load or playback failure releases player and focus lease and falls back to procedural chime`() = withTempDir { dir ->
        val dispatcher = StandardTestDispatcher()
        val testScope = TestScope(dispatcher)
        val settings = MutableStateFlow(AudioSettings(uiSoundsOn = true, uiSoundsVolume = 0.75f))
        val bridge = FakeSystemAudioBridge()
        val coordinator = UiAudioPolicyCoordinator(
            policyGate = SystemAudioPolicyGate(bridge),
            audioFocusCoordinator = AppAudioFocusCoordinator(bridge),
            isAppInForeground = { true },
            isVoiceActive = { false },
        )
        val pool = FakeUiSoundPoolHandle(autoCompleteOnLoad = true)
        val clock = FakeClock(1_000L)
        val createdPlayers = CopyOnWriteArrayList<FakeUiCustomTonePlayer>()
        var failPrepare = true

        val sounds = LocalUiSounds(
            scope = testScope,
            settings = settings,
            cacheDir = dir,
            policyCoordinator = coordinator,
            poolFactory = { pool },
            clockMs = { clock.nowMs },
            ioDispatcher = dispatcher,
            synthesizer = LocalUiSounds::synthesize,
            notificationToneProvider = { "content://media/external/deleted_ringtone" },
            customTonePlayerFactory = {
                val player = FakeUiCustomTonePlayer(
                    throwOnPrepare = if (failPrepare) IllegalStateException("File missing") else null,
                )
                createdPlayers += player
                player
            },
        )

        // 1) Prepare failure releases player + focus lease and falls back to SoundPool chime.
        assertTrue(sounds.play(UiSoundEffect.IM_RECEIVED))
        testScope.advanceUntilIdle()
        assertEquals(1, createdPlayers.size)
        assertEquals(1, createdPlayers[0].releaseCount)
        assertEquals(1, pool.playCalls.size)
        assertFalse(coordinator.isFocusHeld)
        assertEquals(0, coordinator.activeLeases)

        // 2) Asynchronous MediaPlayer error releases player + focus lease and falls back to SoundPool chime.
        failPrepare = false
        clock.advance(500L)
        assertTrue(sounds.play(UiSoundEffect.ALERT))
        testScope.runCurrent()
        assertEquals(2, createdPlayers.size)
        assertTrue(coordinator.isFocusHeld)

        createdPlayers[1].simulateError()
        testScope.advanceUntilIdle()
        assertEquals(1, createdPlayers[1].releaseCount)
        assertEquals(2, pool.playCalls.size)
        assertFalse(coordinator.isFocusHeld)
        assertEquals(0, coordinator.activeLeases)
        sounds.release()
    }

    @Test
    fun `early onError during prepare releases once, skips start, and runs procedural fallback`() = withTempDir { dir ->
        val dispatcher = StandardTestDispatcher()
        val testScope = TestScope(dispatcher)
        val settings = MutableStateFlow(AudioSettings(uiSoundsOn = true, uiSoundsVolume = 0.75f))
        val bridge = FakeSystemAudioBridge()
        val coordinator = UiAudioPolicyCoordinator(
            policyGate = SystemAudioPolicyGate(bridge),
            audioFocusCoordinator = AppAudioFocusCoordinator(bridge),
            isAppInForeground = { true },
            isVoiceActive = { false },
        )
        val pool = FakeUiSoundPoolHandle(autoCompleteOnLoad = true)
        val createdPlayers = CopyOnWriteArrayList<FakeUiCustomTonePlayer>()

        val sounds = LocalUiSounds(
            scope = testScope,
            settings = settings,
            cacheDir = dir,
            policyCoordinator = coordinator,
            poolFactory = { pool },
            clockMs = { 1_000L },
            ioDispatcher = dispatcher,
            synthesizer = LocalUiSounds::synthesize,
            notificationToneProvider = { "content://media/external/broken_tone" },
            customTonePlayerFactory = {
                FakeUiCustomTonePlayer(
                    onPrepare = { player, _ -> player.simulateError() },
                ).also { createdPlayers += it }
            },
        )

        assertTrue(sounds.play(UiSoundEffect.IM_RECEIVED))
        testScope.advanceUntilIdle()

        assertEquals(1, createdPlayers.size)
        assertEquals("start() must not be called after early onError", 0, createdPlayers[0].startCount)
        assertEquals("Player must be released exactly once", 1, createdPlayers[0].releaseCount)
        assertEquals("Procedural fallback must play once", 1, pool.playCalls.size)
        assertFalse(coordinator.isFocusHeld)
        assertEquals(0, coordinator.activeLeases)
        sounds.release()
    }

    @Test
    fun `backgrounding during prepare aborts before start and releases player and focus without fallback`() = withTempDir { dir ->
        val dispatcher = StandardTestDispatcher()
        val testScope = TestScope(dispatcher)
        val settings = MutableStateFlow(AudioSettings(uiSoundsOn = true, uiSoundsVolume = 0.75f))
        val bridge = FakeSystemAudioBridge()
        val coordinator = UiAudioPolicyCoordinator(
            policyGate = SystemAudioPolicyGate(bridge),
            audioFocusCoordinator = AppAudioFocusCoordinator(bridge),
            isAppInForeground = { true },
            isVoiceActive = { false },
        )
        val pool = FakeUiSoundPoolHandle(autoCompleteOnLoad = true)
        val createdPlayers = CopyOnWriteArrayList<FakeUiCustomTonePlayer>()
        lateinit var sounds: LocalUiSounds

        sounds = LocalUiSounds(
            scope = testScope,
            settings = settings,
            cacheDir = dir,
            policyCoordinator = coordinator,
            poolFactory = { pool },
            clockMs = { 1_000L },
            ioDispatcher = dispatcher,
            synthesizer = LocalUiSounds::synthesize,
            notificationToneProvider = { "content://media/external/slow_tone" },
            customTonePlayerFactory = {
                FakeUiCustomTonePlayer(
                    onPrepare = { _, _ -> sounds.onAppBackgrounded() },
                ).also { createdPlayers += it }
            },
        )

        assertTrue(sounds.play(UiSoundEffect.IM_RECEIVED))
        testScope.advanceUntilIdle()

        assertEquals(1, createdPlayers.size)
        assertEquals("start() must not be called after backgrounding during prepare()", 0, createdPlayers[0].startCount)
        assertEquals("Player must be released exactly once", 1, createdPlayers[0].releaseCount)
        assertEquals("No procedural fallback should play after backgrounding", 0, pool.playCalls.size)
        assertFalse(coordinator.isFocusHeld)
        assertEquals(0, coordinator.activeLeases)
        sounds.release()
    }

    @Test
    fun `exception from start clears active tone, releases once, and runs procedural fallback`() = withTempDir { dir ->
        val dispatcher = StandardTestDispatcher()
        val testScope = TestScope(dispatcher)
        val settings = MutableStateFlow(AudioSettings(uiSoundsOn = true, uiSoundsVolume = 0.75f))
        val bridge = FakeSystemAudioBridge()
        val coordinator = UiAudioPolicyCoordinator(
            policyGate = SystemAudioPolicyGate(bridge),
            audioFocusCoordinator = AppAudioFocusCoordinator(bridge),
            isAppInForeground = { true },
            isVoiceActive = { false },
        )
        val pool = FakeUiSoundPoolHandle(autoCompleteOnLoad = true)
        val createdPlayers = CopyOnWriteArrayList<FakeUiCustomTonePlayer>()

        val sounds = LocalUiSounds(
            scope = testScope,
            settings = settings,
            cacheDir = dir,
            policyCoordinator = coordinator,
            poolFactory = { pool },
            clockMs = { 1_000L },
            ioDispatcher = dispatcher,
            synthesizer = LocalUiSounds::synthesize,
            notificationToneProvider = { "content://media/external/start_fail_tone" },
            customTonePlayerFactory = {
                FakeUiCustomTonePlayer(
                    throwOnStart = IllegalStateException("AudioTrack init failed"),
                ).also { createdPlayers += it }
            },
        )

        assertTrue(sounds.play(UiSoundEffect.ALERT))
        testScope.advanceUntilIdle()

        assertEquals(1, createdPlayers.size)
        assertEquals(0, createdPlayers[0].startCount)
        assertEquals(1, createdPlayers[0].releaseCount)
        assertEquals(1, pool.playCalls.size)
        assertFalse(coordinator.isFocusHeld)
        assertEquals(0, coordinator.activeLeases)
        sounds.release()
    }

    @Test
    fun keywordAlertPlaysAtEffectiveUiVolumeWhenWorldEventsCategoryIsMuted() {
        val dispatcher = StandardTestDispatcher()
        val testScope = TestScope(dispatcher)
        val dir = Files.createTempDirectory("ui-sounds-keyword-test").toFile()
        val pool = FakeUiSoundPoolHandle()
        val settings = MutableStateFlow(
            AudioSettings(
                uiSoundsOn = true,
                uiSoundsVolume = 0.65f,
                worldEventSoundsOn = false,
            ),
        )
        val sounds = LocalUiSounds(
            scope = testScope,
            settings = settings,
            cacheDir = dir,
            poolFactory = { pool },
            ioDispatcher = dispatcher,
            synthesizer = LocalUiSounds::synthesize,
        )

        // Regular WORLD_EVENTS chime stays muted when worldEventSoundsOn = false.
        assertFalse(sounds.play(UiSoundEffect.FRIEND_ONLINE))
        testScope.advanceUntilIdle()
        assertTrue(pool.playCalls.isEmpty())

        // KEYWORD_ALERT bypasses WORLD_EVENTS mute and uses effectiveUiVolume.
        assertTrue(sounds.play(UiSoundEffect.KEYWORD_ALERT))
        testScope.advanceUntilIdle()
        assertEquals(1, pool.playCalls.size)
        assertEquals(0.65f, pool.playCalls.single().leftVolume, 0.001f)
        assertEquals(0.65f, pool.playCalls.single().rightVolume, 0.001f)

        // Turning off global uiSoundsOn still silences KEYWORD_ALERT.
        settings.value = settings.value.copy(uiSoundsOn = false)
        assertFalse(sounds.play(UiSoundEffect.KEYWORD_ALERT))
        testScope.advanceUntilIdle()
        assertEquals(1, pool.playCalls.size)

        sounds.release()
    }

    @Test
    fun `cold start concurrent synthesis serializes cache pruning before temp file writes`() = withTempDir { dir ->
        val staleTmpFiles = (1..24).map { idx ->
            File(dir, "stale_$idx.tmp").apply { writeText("stale-$idx") }
        }
        val staleOldWav = File(dir, "legacy_v1.wav").apply { writeBytes(ByteArray(16)) }

        val effectCount = UiSoundEffect.entries.size
        val loadedLatch = CountDownLatch(effectCount)
        val pool = FakeUiSoundPoolHandle(
            autoCompleteOnLoad = true,
            onLoad = { loadedLatch.countDown() },
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val settings = MutableStateFlow(AudioSettings(masterVolume = 1.0f, uiSoundsVolume = 0.7f))
        val sounds = LocalUiSounds(
            scope = scope,
            settings = settings,
            cacheDir = dir,
            poolFactory = { pool },
            clockMs = { 1_000L },
            ioDispatcher = Dispatchers.IO,
            synthesizer = LocalUiSounds::synthesize,
        )

        // Each effect gets its own cooldown bucket. Several effects share a default
        // bucket, and with the fixed clock a worker delayed until a bucket-mate has
        // synthesized, loaded, and played is cooldown-rejected by play() before it
        // ever stages its own synthesis, so its sample never loads. That coupling is
        // not what this test measures (cache pruning versus temp-file writes), and
        // cooldown behaviour is covered by its own tests.
        val isolatedBuckets = mapOf(
            UiSoundEffect.IM_RECEIVED to UiSoundCooldownBucket.PRIVATE_IM,
            UiSoundEffect.CHAT_MESSAGE to UiSoundCooldownBucket.LOCAL_CHAT,
            UiSoundEffect.GROUP_NOTICE to UiSoundCooldownBucket.IM_AND_GROUPS,
            UiSoundEffect.OFFER_RECEIVED to UiSoundCooldownBucket.INVENTORY_AND_COMMERCE,
            UiSoundEffect.PAYMENT to UiSoundCooldownBucket.DEBIT_ALERT,
            UiSoundEffect.INVENTORY_UNPACKED to UiSoundCooldownBucket.EVENT_REMINDER,
            UiSoundEffect.TELEPORT to UiSoundCooldownBucket.WORLD_EVENTS,
            UiSoundEffect.SNAPSHOT_SHUTTER to UiSoundCooldownBucket.CAMERA_AND_UI,
            UiSoundEffect.FRIEND_ONLINE to UiSoundCooldownBucket.MCP_APPROVAL,
            UiSoundEffect.ALERT to UiSoundCooldownBucket.ALERT,
            UiSoundEffect.KEYWORD_ALERT to UiSoundCooldownBucket.KEYWORD_ALERT,
        )
        assertEquals(UiSoundEffect.entries.toSet(), isolatedBuckets.keys)
        assertEquals(effectCount, isolatedBuckets.values.toSet().size)

        try {
            val startGate = CountDownLatch(1)
            val playResults = ConcurrentHashMap<UiSoundEffect, Boolean>()
            val workers = UiSoundEffect.entries.map { effect ->
                Thread {
                    val _ = startGate.await(5, TimeUnit.SECONDS)
                    playResults[effect] = sounds.play(
                        effect,
                        userInitiated = true,
                        cooldownBucket = isolatedBuckets.getValue(effect),
                    )
                }.apply { start() }
            }
            startGate.countDown()
            for (worker in workers) {
                worker.join(15_000L)
            }

            val allLoaded = loadedLatch.await(30, TimeUnit.SECONDS)
            val loadedNames = pool.loadedPaths.map { File(it).name }
            val missingEffects = UiSoundEffect.entries.filter { effect ->
                loadedNames.none { name -> name.startsWith("${effect.name.lowercase(Locale.US)}_v") }
            }
            val dirListing = dir.listFiles()?.map { it.name }?.sorted().orEmpty()
            assertTrue(
                "All $effectCount concurrent effects must synthesize, rename, and load without losing .tmp files; " +
                    "missing=$missingEffects playResults=$playResults loaded=$loadedNames " +
                    "latchRemaining=${loadedLatch.count} dir=$dirListing",
                allLoaded,
            )
            assertEquals(
                "Every concurrent play() must be accepted for staging; playResults=$playResults",
                UiSoundEffect.entries.associateWith { true },
                playResults.toMap(),
            )
            assertEquals(effectCount, pool.loadedPaths.size)
            for (path in pool.loadedPaths) {
                assertTrue("Loaded WAV file must exist: $path", File(path).isFile)
            }
            for (stale in staleTmpFiles) {
                assertFalse("Stale temp file ${stale.name} should be pruned", stale.exists())
            }
            assertFalse("Stale versioned WAV should be pruned", staleOldWav.exists())
            val remainingTmp = dir.listFiles()?.filter { it.name.endsWith(".tmp") }.orEmpty()
            assertTrue("No .tmp files should remain after synthesis, found $remainingTmp", remainingTmp.isEmpty())
        } finally {
            sounds.release()
            scope.cancel()
        }
    }

    @Test
    fun `cooldown buckets isolate GROUP_CHAT from PRIVATE_IM and RADAR_ALERTS from high-priority alerts`() = withTempDir { dir ->
        val dispatcher = StandardTestDispatcher()
        val testScope = TestScope(dispatcher)
        val settings = MutableStateFlow(AudioSettings(masterVolume = 1.0f, uiSoundsVolume = 0.7f))
        val pool = FakeUiSoundPoolHandle(autoCompleteOnLoad = true)
        val clock = FakeClock(nowMs = 10_000L)
        val sounds = LocalUiSounds(
            scope = testScope,
            settings = settings,
            cacheDir = dir,
            poolFactory = { pool },
            clockMs = { clock.nowMs },
            ioDispatcher = dispatcher,
            synthesizer = LocalUiSounds::synthesize,
        )

        // Warm up IM_RECEIVED and ALERT samples so subsequent plays hit the immediate SoundPool path.
        assertTrue(sounds.play(UiSoundEffect.IM_RECEIVED, cooldownBucket = UiSoundCooldownBucket.IM_AND_GROUPS))
        testScope.advanceUntilIdle()
        assertTrue(sounds.play(UiSoundEffect.ALERT, cooldownBucket = UiSoundCooldownBucket.RADAR_ALERT))
        testScope.advanceUntilIdle()
        assertEquals(2, pool.playCalls.size)

        // Advance past warmup stream durations and cooldowns before testing isolated buckets.
        clock.advance(500L)

        // Same-bucket GROUP_CHAT is throttled within 200ms, while PRIVATE_IM plays immediately.
        assertTrue(
            sounds.play(
                UiSoundEffect.IM_RECEIVED,
                channel = BackgroundNotificationChannel.GROUP_CHAT,
                cooldownBucket = UiSoundCooldownBucket.IM_AND_GROUPS,
            ),
        )
        clock.advance(50L)
        assertFalse(
            sounds.play(
                UiSoundEffect.IM_RECEIVED,
                channel = BackgroundNotificationChannel.GROUP_CHAT,
                cooldownBucket = UiSoundCooldownBucket.IM_AND_GROUPS,
            ),
        )
        assertTrue(
            sounds.play(
                UiSoundEffect.IM_RECEIVED,
                channel = BackgroundNotificationChannel.PRIVATE_IM,
                cooldownBucket = UiSoundCooldownBucket.PRIVATE_IM,
            ),
        )
        assertEquals(4, pool.playCalls.size)

        // Advance past IM stream durations before testing 4 concurrent ALERT-family buckets (<= MAX_UI_STREAMS).
        clock.advance(500L)

        // Same-bucket RADAR_ALERTS is throttled within 250ms, while DEBIT_ALERT, MCP_APPROVAL,
        // and WORLD_ALERTS (ALERT) all play immediately.
        assertTrue(
            sounds.play(
                UiSoundEffect.ALERT,
                channel = BackgroundNotificationChannel.RADAR_ALERTS,
                cooldownBucket = UiSoundCooldownBucket.RADAR_ALERT,
            ),
        )
        clock.advance(50L)
        assertFalse(
            sounds.play(
                UiSoundEffect.ALERT,
                channel = BackgroundNotificationChannel.RADAR_ALERTS,
                cooldownBucket = UiSoundCooldownBucket.RADAR_ALERT,
            ),
        )
        assertTrue(
            sounds.play(
                UiSoundEffect.ALERT,
                channel = BackgroundNotificationChannel.WORLD_ALERTS,
                cooldownBucket = UiSoundCooldownBucket.DEBIT_ALERT,
            ),
        )
        assertTrue(
            sounds.play(
                UiSoundEffect.ALERT,
                channel = BackgroundNotificationChannel.MCP_APPROVALS,
                cooldownBucket = UiSoundCooldownBucket.MCP_APPROVAL,
            ),
        )
        // Advance past the 160ms RADAR_ALERT stream duration while staying within its 250ms cooldown.
        clock.advance(120L)
        assertFalse(
            sounds.play(
                UiSoundEffect.ALERT,
                channel = BackgroundNotificationChannel.RADAR_ALERTS,
                cooldownBucket = UiSoundCooldownBucket.RADAR_ALERT,
            ),
        )
        assertTrue(
            sounds.play(
                UiSoundEffect.ALERT,
                channel = BackgroundNotificationChannel.WORLD_ALERTS,
                cooldownBucket = UiSoundCooldownBucket.ALERT,
            ),
        )
        assertEquals(8, pool.playCalls.size)

        sounds.release()
    }

    @Test
    fun `custom notification tones honor isolated cooldown buckets without cross-channel suppression`() = withTempDir { dir ->
        val dispatcher = StandardTestDispatcher()
        val testScope = TestScope(dispatcher)
        val settings = MutableStateFlow(AudioSettings(masterVolume = 1.0f, uiSoundsVolume = 0.7f))
        val pool = FakeUiSoundPoolHandle(autoCompleteOnLoad = true)
        val clock = FakeClock(nowMs = 20_000L)
        val createdPlayers = mutableListOf<FakeUiCustomTonePlayer>()
        val toneUris = mapOf(
            BackgroundNotificationChannel.RADAR_ALERTS to "content://tones/radar",
            BackgroundNotificationChannel.WORLD_ALERTS to "content://tones/world",
            BackgroundNotificationChannel.MCP_APPROVALS to "content://tones/mcp",
        )
        val sounds = LocalUiSounds(
            scope = testScope,
            settings = settings,
            cacheDir = dir,
            poolFactory = { pool },
            clockMs = { clock.nowMs },
            ioDispatcher = dispatcher,
            synthesizer = LocalUiSounds::synthesize,
            notificationToneProvider = { channel -> toneUris[channel] },
            customTonePlayerFactory = { FakeUiCustomTonePlayer().also { createdPlayers += it } },
        )

        assertTrue(
            sounds.play(
                UiSoundEffect.ALERT,
                channel = BackgroundNotificationChannel.RADAR_ALERTS,
                cooldownBucket = UiSoundCooldownBucket.RADAR_ALERT,
            ),
        )
        testScope.advanceUntilIdle()
        assertEquals(1, createdPlayers.size)
        assertEquals("content://tones/radar", createdPlayers.last().preparedUri)

        // Rapid second RADAR_ALERTS tone within 250ms is debounced.
        clock.advance(50L)
        assertFalse(
            sounds.play(
                UiSoundEffect.ALERT,
                channel = BackgroundNotificationChannel.RADAR_ALERTS,
                cooldownBucket = UiSoundCooldownBucket.RADAR_ALERT,
            ),
        )

        // DEBIT_ALERT, MCP_APPROVAL, and WORLD_ALERTS custom tones all play immediately within 250ms.
        assertTrue(
            sounds.play(
                UiSoundEffect.ALERT,
                channel = BackgroundNotificationChannel.WORLD_ALERTS,
                cooldownBucket = UiSoundCooldownBucket.DEBIT_ALERT,
            ),
        )
        testScope.advanceUntilIdle()
        assertEquals(2, createdPlayers.size)
        assertEquals("content://tones/world", createdPlayers.last().preparedUri)

        assertTrue(
            sounds.play(
                UiSoundEffect.ALERT,
                channel = BackgroundNotificationChannel.MCP_APPROVALS,
                cooldownBucket = UiSoundCooldownBucket.MCP_APPROVAL,
            ),
        )
        testScope.advanceUntilIdle()
        assertEquals(3, createdPlayers.size)
        assertEquals("content://tones/mcp", createdPlayers.last().preparedUri)

        assertTrue(
            sounds.play(
                UiSoundEffect.ALERT,
                channel = BackgroundNotificationChannel.WORLD_ALERTS,
                cooldownBucket = UiSoundCooldownBucket.ALERT,
            ),
        )
        testScope.advanceUntilIdle()
        assertEquals(4, createdPlayers.size)
        assertEquals("content://tones/world", createdPlayers.last().preparedUri)

        sounds.release()
    }

    @Test
    fun `stop halts active streams cancels pending loads releases custom tones and clears focus without invalidating policy cache`() = withTempDir { dir ->
        val dispatcher = StandardTestDispatcher()
        val testScope = TestScope(dispatcher)
        val settings = MutableStateFlow(AudioSettings(masterVolume = 1.0f, uiSoundsVolume = 0.8f))
        val pool = FakeUiSoundPoolHandle(autoCompleteOnLoad = false)
        val clock = FakeClock(nowMs = 30_000L)
        val bridge = FakeSystemAudioBridge()
        val policyGate = SystemAudioPolicyGate(bridge)
        val focusCoordinator = AppAudioFocusCoordinator(bridge)
        val policyCoordinator = UiAudioPolicyCoordinator(
            policyGate = policyGate,
            audioFocusCoordinator = focusCoordinator,
            isAppInForeground = { true },
            isVoiceActive = { false },
        )
        val createdPlayers = mutableListOf<FakeUiCustomTonePlayer>()
        val sounds = LocalUiSounds(
            scope = testScope,
            settings = settings,
            cacheDir = dir,
            poolFactory = { pool },
            clockMs = { clock.nowMs },
            ioDispatcher = dispatcher,
            synthesizer = LocalUiSounds::synthesize,
            policyCoordinator = policyCoordinator,
            notificationToneProvider = { channel ->
                if (channel == BackgroundNotificationChannel.PRIVATE_IM) "content://tones/im" else null
            },
            customTonePlayerFactory = { FakeUiCustomTonePlayer().also { createdPlayers += it } },
        )

        // Start an active SoundPool stream (TELEPORT) plus a pending load (SNAPSHOT_SHUTTER).
        assertTrue(sounds.play(UiSoundEffect.TELEPORT))
        testScope.runCurrent()
        assertEquals(1, pool.loadedSampleIds.size)
        pool.completeLoad(pool.loadedSampleIds[0])
        assertEquals(1, pool.playCalls.size)
        val activeStreamId = pool.playCalls.single().streamId

        assertTrue(sounds.play(UiSoundEffect.SNAPSHOT_SHUTTER))
        testScope.runCurrent()
        assertEquals(2, pool.loadedSampleIds.size)
        val pendingSampleId = pool.loadedSampleIds[1]

        // Start an active custom tone (PRIVATE_IM) with a held UI chime focus lease.
        assertTrue(sounds.play(UiSoundEffect.IM_RECEIVED, channel = BackgroundNotificationChannel.PRIVATE_IM))
        testScope.runCurrent()
        assertEquals(1, createdPlayers.size)
        val customPlayer = createdPlayers.single()
        assertEquals(1, customPlayer.startCount)
        assertTrue(policyCoordinator.isFocusHeld)
        assertTrue(policyCoordinator.activeLeases > 0)

        // Preempt via stop() (as on voice CONNECTING/CONNECTED or FOREGROUND_RINGTONE).
        sounds.stop()

        assertTrue(activeStreamId in pool.stoppedStreams)
        assertEquals(1, customPlayer.stopCount)
        assertEquals(1, customPlayer.releaseCount)
        assertFalse(policyCoordinator.isFocusHeld)
        assertEquals(0, policyCoordinator.activeLeases)
        // Policy cache MUST NOT be invalidated during foreground call/ringtone preemption.
        assertEquals(0, bridge.invalidateCachedStateCount)

        // Late SoundPool load completion after stop() must not play.
        pool.completeLoad(pendingSampleId)
        assertEquals(1, pool.playCalls.size)

        // Background transition invalidates cached policy state.
        sounds.onAppBackgrounded()
        assertEquals(1, bridge.invalidateCachedStateCount)

        sounds.release()
    }

    @Test
    fun `custom tone teardown is idempotent under concurrent completion error backgrounding stop and release`() = withTempDir { dir ->
        fun verifySingleTeardown(teardown: (LocalUiSounds, FakeUiCustomTonePlayer) -> Unit) {
            val dispatcher = StandardTestDispatcher()
            val testScope = TestScope(dispatcher)
            val settings = MutableStateFlow(AudioSettings(masterVolume = 1.0f, uiSoundsVolume = 0.8f))
            val pool = FakeUiSoundPoolHandle(autoCompleteOnLoad = true)
            val clock = FakeClock(nowMs = 40_000L)
            val createdPlayers = mutableListOf<FakeUiCustomTonePlayer>()
            val sounds = LocalUiSounds(
                scope = testScope,
                settings = settings,
                cacheDir = dir,
                poolFactory = { pool },
                clockMs = { clock.nowMs },
                ioDispatcher = dispatcher,
                synthesizer = LocalUiSounds::synthesize,
                notificationToneProvider = { "content://tones/im" },
                customTonePlayerFactory = { FakeUiCustomTonePlayer().also { createdPlayers += it } },
            )

            assertTrue(sounds.play(UiSoundEffect.IM_RECEIVED, channel = BackgroundNotificationChannel.PRIVATE_IM))
            testScope.runCurrent()
            val player = createdPlayers.single()
            assertEquals(1, player.startCount)

            teardown(sounds, player)
            assertEquals(1, player.stopCount)
            assertEquals(1, player.releaseCount)

            sounds.release()
            assertEquals(1, player.stopCount)
            assertEquals(1, player.releaseCount)
        }

        // onAppBackgrounded racing with onCompletion and onError
        verifySingleTeardown { sounds, player ->
            sounds.onAppBackgrounded()
            player.simulateCompletion()
            player.simulateError()
        }

        // onCompletion racing with onAppBackgrounded
        verifySingleTeardown { sounds, player ->
            player.simulateCompletion()
            sounds.onAppBackgrounded()
        }

        // stop() racing with onCompletion and onError
        verifySingleTeardown { sounds, player ->
            sounds.stop()
            player.simulateCompletion()
            player.simulateError()
        }

        // release() racing with onCompletion and onError
        verifySingleTeardown { sounds, player ->
            sounds.release()
            player.simulateCompletion()
            player.simulateError()
        }
    }
}
