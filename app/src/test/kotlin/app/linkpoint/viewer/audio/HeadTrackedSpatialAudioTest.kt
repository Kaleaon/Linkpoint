package app.linkpoint.viewer.audio

import android.content.ContextWrapper
import android.os.Build
import app.linkpoint.core.audio.ChannelSpatialState
import app.linkpoint.core.audio.SoundFetcher
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.sqrt

/**
 * Verifies 5.1 VBAP panning math, Android 13+ Spatializer activation gating, multichannel routing
 * when head-tracking earbuds are active, stereo fallback when unavailable or disabled, and
 * Audio Settings UI wiring.
 */
class HeadTrackedSpatialAudioTest {
    @Test
    fun `5_1 VBAP panning places cardinal directions accurately with constant energy`() {
        val gains = FloatArray(Spatial51Panning.CHANNEL_COUNT)

        // Straight ahead -> 100% FC
        Spatial51Panning.computeGains(
            ChannelSpatialState(Vec3.ZERO, relativeRight = 0f, relativeForward = 5f, relativeUp = 0f, distanceMeters = 5f, attenuation = 0.8f),
            gains,
        )
        assertEquals(0.8f, gains[Spatial51Panning.CH_FC], 1e-4f)
        assertEquals(0f, gains[Spatial51Panning.CH_FL], 1e-4f)
        assertEquals(0f, gains[Spatial51Panning.CH_FR], 1e-4f)
        assertEquals(0f, gains[Spatial51Panning.CH_LFE], 1e-4f)

        // Directly right (+90 deg) -> between FR (+30) and BR (+120)
        Spatial51Panning.computeGains(
            ChannelSpatialState(Vec3.ZERO, relativeRight = 5f, relativeForward = 0f, relativeUp = 0f, distanceMeters = 5f, attenuation = 1f),
            gains,
        )
        assertTrue(gains[Spatial51Panning.CH_FR] > 0.4f)
        assertTrue(gains[Spatial51Panning.CH_BR] > 0.7f)
        assertEquals(0f, gains[Spatial51Panning.CH_FL], 1e-4f)
        assertEquals(0f, gains[Spatial51Panning.CH_BL], 1e-4f)
        val rightEnergy = sqrt(gains.sumOf { (it * it).toDouble() }).toFloat()
        assertEquals(1f, rightEnergy, 1e-4f)

        // Directly left (-90 deg) -> symmetric between FL and BL
        Spatial51Panning.computeGains(
            ChannelSpatialState(Vec3.ZERO, relativeRight = -5f, relativeForward = 0f, relativeUp = 0f, distanceMeters = 5f, attenuation = 1f),
            gains,
        )
        assertTrue(gains[Spatial51Panning.CH_FL] > 0.4f)
        assertTrue(gains[Spatial51Panning.CH_BL] > 0.7f)
        assertEquals(0f, gains[Spatial51Panning.CH_FR], 1e-4f)
        assertEquals(0f, gains[Spatial51Panning.CH_BR], 1e-4f)

        // Straight behind (180 deg) -> equal BL and BR
        Spatial51Panning.computeGains(
            ChannelSpatialState(Vec3.ZERO, relativeRight = 0f, relativeForward = -6f, relativeUp = 0f, distanceMeters = 6f, attenuation = 0.5f),
            gains,
        )
        assertEquals(gains[Spatial51Panning.CH_BL], gains[Spatial51Panning.CH_BR], 1e-4f)
        assertTrue(gains[Spatial51Panning.CH_BL] > 0.3f)
        assertEquals(0f, gains[Spatial51Panning.CH_FC], 1e-4f)

        // Zero distance / overhead -> omnidirectional blend without NaN
        Spatial51Panning.computeGains(
            ChannelSpatialState(Vec3.ZERO, relativeRight = 0f, relativeForward = 0f, relativeUp = 2f, distanceMeters = 2f, attenuation = 1f),
            gains,
        )
        assertTrue(gains.all { it.isFinite() && it >= 0f })
        assertEquals(gains[Spatial51Panning.CH_FL], gains[Spatial51Panning.CH_FR], 1e-4f)
        assertEquals(0f, gains[Spatial51Panning.CH_LFE], 1e-4f)
    }

    @Test
    fun `SpatializerStatus requires OS support, availability, system enable, head tracker, multichannel, and user toggle`() {
        val active =
            SpatializerStatus(
                supportedByOs = true,
                isAvailable = true,
                isEnabled = true,
                isHeadTrackerAvailable = true,
                canSpatializeMultichannel = true,
                userPreferenceEnabled = true,
            )
        assertTrue(active.isActive)
        assertFalse(active.copy(supportedByOs = false).isActive)
        assertFalse(active.copy(isAvailable = false).isActive)
        assertFalse(active.copy(isEnabled = false).isActive)
        assertFalse(active.copy(isHeadTrackerAvailable = false).isActive)
        assertFalse(active.copy(canSpatializeMultichannel = false).isActive)
        assertFalse(active.copy(userPreferenceEnabled = false).isActive)
    }

    @Test
    fun `AndroidSoundBackend routes nearby 3D sounds to SpatialAudioEngine when active and falls back to stereo when unavailable`() {
        val harness = SpatialTestHarness(initialSpatialActive = true, maxSpatialVoices = 2)
        try {
            val id1 = UUID.randomUUID()
            val id2 = UUID.randomUUID()
            val id3 = UUID.randomUUID()
            val ogg = fakeOggVorbis(sampleRate = 44_100, channels = 1, totalSamples = 44_100L)
            harness.seedSound(id1, ogg)
            harness.seedSound(id2, ogg)
            harness.seedSound(id3, ogg)

            // Play 2 channels -> both should route to the 5.1 spatial audio engine, not SoundPool.
            harness.backend.play(1, id1, loop = true, left = 0.5f, right = 0.5f)
            harness.backend.setChannelSpatial(
                1,
                ChannelSpatialState(Vec3(105f, 100f, 30f), relativeRight = 3f, relativeForward = 4f, relativeUp = 0f, distanceMeters = 5f, attenuation = 0.6f),
            )
            harness.backend.play(2, id2, loop = true, left = 0.3f, right = 0.7f)
            harness.drainAll()

            assertEquals(2, harness.spatialEngine.startedVoices.size)
            assertEquals(0, harness.pool.loadedCount.get())
            assertTrue(
                "Expected spatial position update to reach SpatialAudioEngine",
                harness.spatialEngine.updatedSpatials.any { it.first == 1 && it.second.relativeRight == 3f },
            )

            // 3rd channel exceeds maxSpatialVoices (2) -> seamlessly falls back to stereo SoundPool.
            harness.backend.play(3, id3, loop = false, left = 0.4f, right = 0.4f)
            harness.drainAll()
            assertEquals(2, harness.spatialEngine.startedVoices.size)
            assertEquals(1, harness.pool.loadedCount.get())

            // Disable Head-Tracked Spatial Audio -> stops spatial voices and notifies onFinished for re-routing.
            harness.backend.setSpatialAudioEnabled(false)
            harness.drainAll()
            assertTrue(harness.spatialEngine.stopAllCalled)
            assertTrue(1 in harness.finishedChannels)
            assertTrue(2 in harness.finishedChannels)

            // New play while disabled uses stereo fallback, never spatial engine.
            harness.backend.play(4, id1, loop = true, left = 0.5f, right = 0.5f)
            harness.drainAll()
            assertEquals(2, harness.spatialEngine.startedVoices.size)
            assertTrue(harness.pool.loadedCount.get() >= 2)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `AndroidSoundBackend falls back to stereo when SpatialAudioEngine refuses to start a voice`() {
        val harness = SpatialTestHarness(initialSpatialActive = true, maxSpatialVoices = 4)
        try {
            val id = UUID.randomUUID()
            harness.seedSound(id, fakeOggVorbis(sampleRate = 44_100, channels = 1, totalSamples = 44_100L))
            harness.spatialEngine.nextStartSucceeds = false

            harness.backend.play(1, id, loop = false, left = 0.6f, right = 0.4f)
            harness.drainAll()

            assertEquals(1, harness.pool.loadedCount.get())
        } finally {
            harness.close()
        }
    }

    @Test
    fun `AndroidSoundBackend routes non-spatial HUD channels to legacy SoundPool instead of active SpatialAudioEngine and does not interrupt them on Spatializer toggle`() {
        val harness = SpatialTestHarness(initialSpatialActive = false, maxSpatialVoices = 4)
        try {
            val hudId = UUID.randomUUID()
            val worldId = UUID.randomUUID()
            val ogg = fakeOggVorbis(sampleRate = 44_100, channels = 1, totalSamples = 44_100L)
            harness.seedSound(hudId, ogg)
            harness.seedSound(worldId, ogg)

            // Start a looping non-spatial HUD channel while Spatializer is inactive.
            harness.backend.play(1, hudId, loop = true, left = 0.9f, right = 0.9f, nonSpatial = true)
            harness.drainAll()
            assertEquals(0, harness.spatialEngine.startedVoices.size)
            assertEquals(1, harness.pool.loadedCount.get())

            // Activate Spatializer: the looping non-spatial HUD channel must NOT be dropped/rerouted.
            harness.spatialMonitor.setActiveForTest(true)
            harness.drainAll()
            assertFalse("Looping non-spatial HUD channel must not be interrupted when Spatializer activates", 1 in harness.finishedChannels)

            // A new non-spatial HUD channel started while Spatializer is active also stays off SpatialAudioEngine.
            harness.backend.play(2, worldId, loop = false, left = 0.8f, right = 0.8f, nonSpatial = true)
            harness.drainAll()
            assertEquals(0, harness.spatialEngine.startedVoices.size)
            assertEquals(2, harness.pool.loadedCount.get())

            // Meanwhile, a normal spatial channel still uses SpatialAudioEngine.
            harness.backend.play(3, worldId, loop = true, left = 0.5f, right = 0.5f, nonSpatial = false)
            harness.drainAll()
            assertEquals(listOf(3 to worldId), harness.spatialEngine.startedVoices.toList())
        } finally {
            harness.close()
        }
    }

    @Test
    fun `API 32 platform factories return UnsupportedSpatializerMonitor and NoOpSpatialAudioEngine while API 33 creates AndroidSpatialAudioEngine`() {
        val monitor32 =
            createPlatformSpatializerMonitor(
                context = ContextWrapper(null),
                sdkInt = Build.VERSION_CODES.S_V2,
            )
        try {
            assertTrue(
                "Expected UnsupportedSpatializerMonitor on API 32, got ${monitor32::class.simpleName}",
                monitor32 is UnsupportedSpatializerMonitor,
            )
            assertFalse(monitor32.status.value.supportedByOs)
            assertFalse(monitor32.status.value.isActive)
        } finally {
            monitor32.release()
        }

        val engineBudget = 4L * 1024L * 1024L
        val engine32 =
            createPlatformSpatialAudioEngine(
                maxPcmCacheBytes = engineBudget,
                sdkInt = Build.VERSION_CODES.S_V2,
            )
        try {
            assertTrue(
                "Expected NoOpSpatialAudioEngine on API 32, got ${engine32::class.simpleName}",
                engine32 is NoOpSpatialAudioEngine,
            )
            assertEquals(0, engine32.maxVoices)
        } finally {
            engine32.release()
        }

        val engine33 =
            createPlatformSpatialAudioEngine(
                maxPcmCacheBytes = engineBudget,
                sdkInt = Build.VERSION_CODES.TIRAMISU,
            )
        try {
            assertTrue(
                "Expected AndroidSpatialAudioEngine on API 33, got ${engine33::class.simpleName}",
                engine33 is AndroidSpatialAudioEngine,
            )
            assertTrue("Expected positive maxVoices on API 33", engine33.maxVoices > 0)
            assertEquals(engineBudget, (engine33 as AndroidSpatialAudioEngine).maxPcmCacheBytesLimit)
        } finally {
            engine33.release()
        }
    }

    @Test
    fun `AndroidSoundBackend allocates 100 percent of PCM cache budget to binaural playback on API 32`() {
        val dir = Files.createTempDirectory("spatial-api32-budget-test").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val scheduler = SimpleCallbackScheduler()
        val ioExecutor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "SpatialApi32BudgetIo").apply { isDaemon = true }
            }
        val initialBudget = 12L * 1024L * 1024L
        val resizedBudget = 18L * 1024L * 1024L
        val monitor32 =
            createPlatformSpatializerMonitor(
                context = ContextWrapper(null),
                sdkInt = Build.VERSION_CODES.S_V2,
            )
        val engine32 =
            createPlatformSpatialAudioEngine(
                maxPcmCacheBytes =
                AndroidSoundBackend.partitionPcmCacheBudget(
                    totalMaxPcmCacheBytes = initialBudget,
                    hasSpatialEngine = true,
                ).second,
                sdkInt = Build.VERSION_CODES.S_V2,
            )
        val sounds =
            SoundFetcher(
                http =
                object : Http {
                    override suspend fun get(
                        url: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse = HttpResponse(404, ByteArray(0))

                    override suspend fun post(
                        url: String,
                        body: ByteArray,
                        contentType: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse = HttpResponse(405, ByteArray(0))
                },
                scope = scope,
                capability = { "https://example.invalid/asset" },
            )
        val backend =
            AndroidSoundBackend(
                dir = dir,
                sounds = sounds,
                poolFactory = { MinimalPoolHandle() },
                playerFactory = { MinimalPlayerHandle() },
                callbackScheduler = scheduler,
                ioExecutor = ioExecutor,
                shutdownIoExecutorOnRelease = true,
                spatializerMonitor = monitor32,
                spatialAudioEngine = engine32,
                maxPcmCacheBytes = initialBudget,
            )
        try {
            assertEquals(0, engine32.maxVoices)
            assertEquals(initialBudget, backend.maxPcmCacheBytesLimit)

            backend.updateCacheLimits(resizedBudget)
            assertEquals(resizedBudget, backend.maxPcmCacheBytesLimit)
        } finally {
            backend.release()
            val _ = runCatching { ioExecutor.awaitTermination(5, TimeUnit.SECONDS) }
            scheduler.awaitTermination()
            scope.cancel()
            val _ = dir.deleteRecursively()
        }
    }

    @Test
    fun `SoundScreen exposes Head-Tracked Spatial Audio toggle with live earbud status`() {
        val screenFile =
            listOf(
                File("src/main/kotlin/app/linkpoint/viewer/ui/SoundScreen.kt"),
                File("app/src/main/kotlin/app/linkpoint/viewer/ui/SoundScreen.kt"),
            ).first { it.exists() }
        val src = screenFile.readText()
        assertTrue(src.contains("sound_head_tracked_spatial_switch"))
        assertTrue(src.contains("world_sound_head_tracked_spatial_audio"))
        assertTrue(src.contains("host.soundController.spatializerStatus.collectAsState()"))
        assertTrue(src.contains("headTrackedSpatialAudio = on"))
    }

    // ---- Test doubles ----

    private class FakeSpatializerMonitor(
        initialActive: Boolean,
    ) : SpatializerMonitor {
        private val _status =
            MutableStateFlow(
                SpatializerStatus(
                    supportedByOs = true,
                    isAvailable = initialActive,
                    isEnabled = initialActive,
                    isHeadTrackerAvailable = initialActive,
                    canSpatializeMultichannel = initialActive,
                    userPreferenceEnabled = true,
                ),
            )
        override val status: StateFlow<SpatializerStatus> = _status.asStateFlow()

        @Volatile private var onActiveChanged: (Boolean) -> Unit = {}

        fun setActiveForTest(active: Boolean) {
            val prev = _status.value
            val next = prev.copy(
                isAvailable = active,
                isEnabled = active,
                isHeadTrackerAvailable = active,
                canSpatializeMultichannel = active,
            )
            _status.value = next
            if (prev.isActive != next.isActive) {
                onActiveChanged(next.isActive)
            }
        }

        override fun setUserPreferenceEnabled(enabled: Boolean) {
            val prev = _status.value
            val next = prev.copy(userPreferenceEnabled = enabled)
            _status.value = next
            if (prev.isActive != next.isActive) {
                onActiveChanged(next.isActive)
            }
        }

        override fun setOnActiveChanged(listener: (Boolean) -> Unit) {
            onActiveChanged = listener
        }

        override fun release() = Unit
    }

    private class FakeSpatialAudioEngine(
        override val maxVoices: Int,
    ) : SpatialAudioEngine {
        val startedVoices = CopyOnWriteArrayList<Pair<Int, UUID>>()
        val updatedSpatials = CopyOnWriteArrayList<Pair<Int, ChannelSpatialState>>()
        val stoppedVoices = CopyOnWriteArrayList<Int>()
        val trimMemoryCalls = CopyOnWriteArrayList<Boolean>()

        @Volatile var stopAllCalled = false

        @Volatile var nextStartSucceeds = true

        @Volatile private var onFinished: (Int) -> Unit = {}

        override fun setOnVoiceFinished(listener: (Int) -> Unit) {
            onFinished = listener
        }

        override fun startVoice(
            channel: Int,
            soundId: UUID,
            oggFile: File,
            loop: Boolean,
            initialSpatial: ChannelSpatialState,
        ): Boolean {
            if (!nextStartSucceeds) {
                nextStartSucceeds = true
                return false
            }
            startedVoices += channel to soundId
            updatedSpatials += channel to initialSpatial
            return true
        }

        override fun updateSpatial(
            channel: Int,
            spatial: ChannelSpatialState,
        ) {
            updatedSpatials += channel to spatial
        }

        override fun stopVoice(channel: Int) {
            stoppedVoices += channel
        }

        override fun stopAllVoices() {
            stopAllCalled = true
        }

        override fun clearCache() = Unit

        override fun trimMemory(aggressive: Boolean) {
            trimMemoryCalls += aggressive
        }

        override fun release() = Unit
    }

    private class SpatialTestHarness(
        initialSpatialActive: Boolean,
        maxSpatialVoices: Int,
    ) {
        val dir: File = Files.createTempDirectory("spatial-audio-test").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        private val soundPayloads = HashMap<UUID, ByteArray>()
        private val fakeHttp =
            object : Http {
                override suspend fun get(
                    url: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse {
                    val idStr = url.substringAfter("sound_id=").substringBefore('&')
                    val bytes = soundPayloads[UUID.fromString(idStr)]
                    return if (bytes != null) HttpResponse(200, bytes) else HttpResponse(404, ByteArray(0))
                }

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(405, ByteArray(0))
            }
        val sounds =
            SoundFetcher(
                http = fakeHttp,
                scope = scope,
                capability = { "https://example.invalid/asset" },
            )
        val pool = MinimalPoolHandle()
        val spatialMonitor = FakeSpatializerMonitor(initialSpatialActive)
        val spatialEngine = FakeSpatialAudioEngine(maxSpatialVoices)
        val scheduler = SimpleCallbackScheduler()
        val ioExecutor: ExecutorService =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "SpatialTestIo").apply { isDaemon = true }
            }
        val finishedChannels = CopyOnWriteArrayList<Int>()
        val backend =
            AndroidSoundBackend(
                dir = dir,
                sounds = sounds,
                poolFactory = { pool },
                playerFactory = { MinimalPlayerHandle() },
                callbackScheduler = scheduler,
                ioExecutor = ioExecutor,
                shutdownIoExecutorOnRelease = true,
                spatializerMonitor = spatialMonitor,
                spatialAudioEngine = spatialEngine,
            ).also { b ->
                b.onFinished = { ch -> finishedChannels += ch }
            }

        init {
            scheduler.waitForIdle()
        }

        fun seedSound(
            id: UUID,
            bytes: ByteArray,
        ) {
            soundPayloads[id] = bytes
            sounds.request(id)
            assertNotNull(sounds.peek(id))
        }

        fun drainAll() {
            repeat(3) {
                val latch = CountDownLatch(1)
                ioExecutor.execute { latch.countDown() }
                assertTrue(latch.await(5, TimeUnit.SECONDS))
                scheduler.waitForIdle()
            }
        }

        fun close() {
            backend.release()
            val _ = runCatching { ioExecutor.awaitTermination(5, TimeUnit.SECONDS) }
            scheduler.awaitTermination()
            scope.cancel()
            val _ = dir.deleteRecursively()
        }
    }

    private class MinimalPoolHandle : AndroidSoundBackend.PoolHandle {
        val loadedCount = AtomicInteger(0)
        private val nextSampleId = AtomicInteger(1)
        private val listener = AtomicReference<((Int, Int) -> Unit)?>(null)

        override fun setOnLoadCompleteListener(listener: (sampleId: Int, status: Int) -> Unit) {
            this.listener.set(listener)
        }

        override fun load(path: String): Int {
            loadedCount.incrementAndGet()
            val id = nextSampleId.getAndIncrement()
            listener.get()?.invoke(id, 0)
            return id
        }

        override fun unload(sampleId: Int) = Unit

        override fun play(
            sampleId: Int,
            left: Float,
            right: Float,
            loop: Boolean,
        ): Int = sampleId + 100

        override fun setVolume(
            streamId: Int,
            left: Float,
            right: Float,
        ) = Unit

        override fun stop(streamId: Int) = Unit

        override fun release() = Unit
    }

    private class MinimalPlayerHandle : AndroidSoundBackend.PlayerHandle {
        override fun setDataSource(path: String) = Unit

        override fun setLooping(loop: Boolean) = Unit

        override fun setVolume(
            left: Float,
            right: Float,
        ) = Unit

        override fun setOnPreparedListener(listener: () -> Unit) = Unit

        override fun setOnCompletionListener(listener: () -> Unit) = Unit

        override fun setOnErrorListener(listener: (what: Int, extra: Int) -> Unit) = Unit

        override fun prepareAsync() = Unit

        override fun start() = Unit

        override fun stopResetRelease() = Unit
    }

    private class SimpleCallbackScheduler : AndroidSoundBackend.CallbackScheduler {
        private val executor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "SpatialTestCallback").apply { isDaemon = true }
            }

        override fun post(action: Runnable) {
            if (!executor.isShutdown) {
                val _ = runCatching { executor.execute(action) }
            }
        }

        override fun postDelayed(
            action: Runnable,
            delayMs: Long,
        ) = Unit

        override fun removeCallbacks(action: Runnable) = Unit

        override fun shutdown() {
            executor.shutdown()
        }

        fun waitForIdle() {
            if (executor.isShutdown) return
            val latch = CountDownLatch(1)
            executor.execute { latch.countDown() }
            assertTrue(latch.await(5, TimeUnit.SECONDS))
        }

        fun awaitTermination() {
            val _ = runCatching { executor.awaitTermination(5, TimeUnit.SECONDS) }
        }
    }

    private fun fakeOggVorbis(
        sampleRate: Int,
        channels: Int,
        totalSamples: Long,
    ): ByteArray {
        val page1 = ByteArray(28 + 30)
        page1[0] = 'O'.code.toByte()
        page1[1] = 'g'.code.toByte()
        page1[2] = 'g'.code.toByte()
        page1[3] = 'S'.code.toByte()
        page1[26] = 1
        page1[27] = 30
        val p = 28
        page1[p] = 1
        "vorbis".forEachIndexed { idx, ch -> page1[p + 1 + idx] = ch.code.toByte() }
        page1[p + 11] = channels.toByte()
        page1[p + 12] = (sampleRate and 0xFF).toByte()
        page1[p + 13] = ((sampleRate ushr 8) and 0xFF).toByte()
        page1[p + 14] = ((sampleRate ushr 16) and 0xFF).toByte()
        page1[p + 15] = ((sampleRate ushr 24) and 0xFF).toByte()

        val page2 = ByteArray(28)
        page2[0] = 'O'.code.toByte()
        page2[1] = 'g'.code.toByte()
        page2[2] = 'g'.code.toByte()
        page2[3] = 'S'.code.toByte()
        page2[5] = 0x04
        for (i in 0 until 8) {
            page2[6 + i] = ((totalSamples ushr (i * 8)) and 0xFFL).toByte()
        }
        return page1 + page2
    }
}
