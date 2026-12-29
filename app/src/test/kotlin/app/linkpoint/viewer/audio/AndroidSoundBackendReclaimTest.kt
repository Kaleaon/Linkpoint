package app.linkpoint.viewer.audio

import app.linkpoint.core.audio.SoundFetcher
import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.cache.CacheBucket
import app.linkpoint.core.cache.DiskSpacePolicy
import app.linkpoint.core.cache.PurgeReason
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class AndroidSoundBackendReclaimTest {
    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("linkpoint-sound-reclaim-test").toFile()
    }

    @After
    fun tearDown() {
        val _ = tempRoot.deleteRecursively()
    }

    private fun dummyHttp(): Http = object : Http {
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
        ): HttpResponse = HttpResponse(404, ByteArray(0))
    }

    private fun immediateScheduler(): AndroidSoundBackend.CallbackScheduler = object : AndroidSoundBackend.CallbackScheduler {
        override fun post(action: Runnable) {
            action.run()
        }

        override fun postDelayed(action: Runnable, delayMs: Long) {
            action.run()
        }

        override fun removeCallbacks(action: Runnable) = Unit

        override fun shutdown() = Unit
    }

    private fun noopSink(): AndroidSoundBackend.StereoAudioSink = object : AndroidSoundBackend.StereoAudioSink {
        override val bufferFrames: Int = 1024
        override fun play() = Unit
        override fun pauseAndFlush() = Unit
        override fun write(pcm16Interleaved: ShortArray, offset: Int, count: Int): Int = count
        override fun stopAndRelease() = Unit
    }

    private fun noopHeadTracker(): AndroidSoundBackend.HeadTrackerHandle = object : AndroidSoundBackend.HeadTrackerHandle {
        override fun start() = Unit
        override fun recenter() = Unit
        override fun stop() = Unit
    }

    private fun writeStagedOgg(dir: File, id: UUID, sizeBytes: Int, lastModifiedMs: Long): File = File(dir, "$id.ogg").apply {
        writeBytes(ByteArray(sizeBytes) { 0x4F })
        val _ = setLastModified(lastModifiedMs)
    }

    @Test
    fun reclaimStagedSoundsEvictsOldestIdleFilesAndUpdatesStagedBytesUsed() {
        val stageDir = File(tempRoot, "stage-lru").apply { mkdirs() }
        val oldestId = UUID.randomUUID()
        val middleId = UUID.randomUUID()
        val newestId = UUID.randomUUID()
        val oldestFile = writeStagedOgg(stageDir, oldestId, 4096, 1_000L)
        val middleFile = writeStagedOgg(stageDir, middleId, 4096, 2_000L)
        val newestFile = writeStagedOgg(stageDir, newestId, 4096, 3_000L)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val io = Executors.newSingleThreadExecutor()
        val fetcher = SoundFetcher(dummyHttp(), scope, { null })
        val backend = AndroidSoundBackend(
            dir = stageDir,
            sounds = fetcher,
            pcmDecoder = AndroidSoundBackend.PcmDecoder { _, _ -> FloatArray(64) },
            audioSinkFactory = ::noopSink,
            headTrackerFactory = { noopHeadTracker() },
            callbackScheduler = immediateScheduler(),
            ioExecutor = io,
            shutdownIoExecutorOnRelease = true,
        )
        try {
            assertEquals(12_288L, backend.stagedBytesUsed())

            // Reclaim 6 KiB -> must evict oldest + middle (8 KiB total) and keep newest.
            val result = backend.reclaimStagedBytes(6_000L)
            assertEquals(2, result.filesRemoved)
            assertEquals(8_192L, result.bytesFreed)
            assertFalse("Oldest staged sound should be deleted", oldestFile.exists())
            assertFalse("Second-oldest staged sound should be deleted", middleFile.exists())
            assertTrue("Newest staged sound should survive", newestFile.exists())
            assertEquals(4_096L, backend.stagedBytesUsed())
        } finally {
            backend.release()
            scope.cancel()
        }
    }

    @Test
    fun reclaimStagedSoundsSkipsPlayingAndDecodingSounds() {
        val stageDir = File(tempRoot, "stage-busy-binaural").apply { mkdirs() }
        val decodingId = UUID.randomUUID()
        val playingId = UUID.randomUUID()
        val idleId = UUID.randomUUID()

        val decodingFile = writeStagedOgg(stageDir, decodingId, 4096, 1_000L)
        val playingFile = writeStagedOgg(stageDir, playingId, 4096, 2_000L)
        val idleFile = writeStagedOgg(stageDir, idleId, 4096, 3_000L)

        val decodeStarted = CountDownLatch(1)
        val allowDecodeFinish = CountDownLatch(1)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val io = Executors.newFixedThreadPool(2)
        val fetcher = SoundFetcher(dummyHttp(), scope, { null })
        val backend = AndroidSoundBackend(
            dir = stageDir,
            sounds = fetcher,
            pcmDecoder = AndroidSoundBackend.PcmDecoder { _, stagedFile ->
                if (stagedFile?.name == "$decodingId.ogg") {
                    decodeStarted.countDown()
                    val _ = allowDecodeFinish.await(5, TimeUnit.SECONDS)
                }
                FloatArray(2048) { 0.1f }
            },
            audioSinkFactory = ::noopSink,
            headTrackerFactory = { noopHeadTracker() },
            callbackScheduler = immediateScheduler(),
            ioExecutor = io,
            shutdownIoExecutorOnRelease = true,
        )
        try {
            // Start playing playingId (looping) and decodingId (blocked inside PcmDecoder).
            backend.play(channel = 1, soundId = playingId, loop = true, left = 0.5f, right = 0.5f)
            backend.play(channel = 2, soundId = decodingId, loop = false, left = 0.5f, right = 0.5f)
            assertTrue("Decoder should start for decodingId", decodeStarted.await(3, TimeUnit.SECONDS))

            // Request more bytes than all files combined: only idleId may be reclaimed.
            val result = backend.reclaimStagedBytes(64_000L)
            assertEquals(1, result.filesRemoved)
            assertEquals(4_096L, result.bytesFreed)
            assertTrue("Actively decoding sound must not be deleted", decodingFile.exists())
            assertTrue("Actively playing sound must not be deleted", playingFile.exists())
            assertFalse("Idle staged sound should be deleted", idleFile.exists())
            assertEquals(8_192L, backend.stagedBytesUsed())
        } finally {
            allowDecodeFinish.countDown()
            backend.release()
            scope.cancel()
        }
    }

    @Test
    fun reclaimStagedSoundsSkipsSoundPoolStagingSamples() {
        val stageDir = File(tempRoot, "stage-busy-pool").apply { mkdirs() }
        val stagingId = UUID.randomUUID()
        val idleId = UUID.randomUUID()
        val stagingFile = writeStagedOgg(stageDir, stagingId, 4096, 1_000L)
        val idleFile = writeStagedOgg(stageDir, idleId, 4096, 2_000L)

        val loadStarted = CountDownLatch(1)
        val allowLoadFinish = CountDownLatch(1)
        val nextSampleId = AtomicInteger(1)
        val fakePool = object : AndroidSoundBackend.PoolHandle {
            override fun setOnLoadCompleteListener(listener: (sampleId: Int, status: Int) -> Unit) = Unit
            override fun load(path: String): Int {
                // Hold inside load() so stagingId remains in stagingSamples during reclaimStagedBytes().
                loadStarted.countDown()
                val _ = allowLoadFinish.await(5, TimeUnit.SECONDS)
                return nextSampleId.getAndIncrement()
            }

            override fun unload(sampleId: Int) = Unit
            override fun play(sampleId: Int, left: Float, right: Float, loop: Boolean): Int = 1
            override fun setVolume(streamId: Int, left: Float, right: Float) = Unit
            override fun stop(streamId: Int) = Unit
            override fun release() = Unit
        }
        val fakePlayer = object : AndroidSoundBackend.PlayerHandle {
            override fun setDataSource(path: String) = Unit
            override fun setLooping(loop: Boolean) = Unit
            override fun setVolume(left: Float, right: Float) = Unit
            override fun setOnPreparedListener(listener: () -> Unit) = Unit
            override fun setOnCompletionListener(listener: () -> Unit) = Unit
            override fun setOnErrorListener(listener: (what: Int, extra: Int) -> Unit) = Unit
            override fun prepareAsync() = Unit
            override fun start() = Unit
            override fun stopResetRelease() = Unit
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val io = Executors.newSingleThreadExecutor()
        val fetcher = SoundFetcher(dummyHttp(), scope, { null })
        val backend = AndroidSoundBackend(
            dir = stageDir,
            sounds = fetcher,
            poolFactory = { fakePool },
            playerFactory = { fakePlayer },
            callbackScheduler = immediateScheduler(),
            ioExecutor = io,
            shutdownIoExecutorOnRelease = true,
        )
        try {
            // Seed stagingId into stagingSamples by starting playback against the fake SoundPool.
            backend.play(channel = 1, soundId = stagingId, loop = false, left = 0.5f, right = 0.5f)
            assertTrue("SoundPool.load should start", loadStarted.await(3, TimeUnit.SECONDS))
            // Stop the channel so only stagingSamples protects stagingId.
            backend.stop(channel = 1)

            val result = backend.reclaimStagedBytes(64_000L)
            assertEquals(1, result.filesRemoved)
            assertEquals(4_096L, result.bytesFreed)
            assertTrue("Sound currently loading in SoundPool (stagingSamples) must not be deleted", stagingFile.exists())
            assertFalse("Idle staged sound should be deleted", idleFile.exists())
            assertEquals(4_096L, backend.stagedBytesUsed())
        } finally {
            allowLoadFinish.countDown()
            backend.release()
            scope.cancel()
        }
    }

    @Test
    fun autoPurgeReclaimsStagedSoundsInTier2BeforeTier3EvictsTexturesOrGltf() {
        val cacheRoot = File(tempRoot, "tier2-integration")
        val stageDir = File(tempRoot, "sound_stage").apply { mkdirs() }
        val staged1 = writeStagedOgg(stageDir, UUID.randomUUID(), 12 * 1024, 1_000L)
        val staged2 = writeStagedOgg(stageDir, UUID.randomUUID(), 12 * 1024, 2_000L)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val io = Executors.newSingleThreadExecutor()
        val fetcher = SoundFetcher(dummyHttp(), scope, { null })
        val backend = AndroidSoundBackend(
            dir = stageDir,
            sounds = fetcher,
            pcmDecoder = AndroidSoundBackend.PcmDecoder { _, _ -> FloatArray(64) },
            audioSinkFactory = ::noopSink,
            headTrackerFactory = { noopHeadTracker() },
            callbackScheduler = immediateScheduler(),
            ioExecutor = io,
            shutdownIoExecutorOnRelease = true,
        )
        try {
            // Free = 10 KiB, minFree = 24 KiB, headroom = 4 KiB -> deficit = 18 KiB.
            // Two 12 KiB staged .ogg files (24 KiB) satisfy the deficit in Tier 2.
            val simulatedFree = AtomicLong(10L * 1024L)
            val manager = AssetCacheManager(
                initialRootDir = cacheRoot,
                initialTotalLimitBytes = 512L * 1024L,
                initialPolicy = DiskSpacePolicy(
                    minFreeDiskBytes = 24L * 1024L,
                    highWaterRatio = 0.90f,
                    lowWaterRatio = 0.75f,
                    maxAssetAgeMs = 0L,
                    autoPurgeEnabled = true,
                ),
                externalBytesProvider = { bucket ->
                    if (bucket == CacheBucket.SOUNDS) backend.stagedBytesUsed() else 0L
                },
                externalReclaimer = { bucket, bytesToFree ->
                    if (bucket == CacheBucket.SOUNDS) backend.reclaimStagedBytes(bytesToFree) else app.linkpoint.core.cache.PurgeResult()
                },
                freeSpaceProvider = { simulatedFree.get() },
            )

            val now = 5_000_000L
            val texPayload = ByteArray(16 * 1024) { 0x2A }
            val gltfPayload = ByteArray(16 * 1024) { 0x3B }
            assertTrue(manager.textures.putImmediate("scene_tex", texPayload, timestampMs = now - 10_000L))
            assertTrue(manager.gltfAssets.putImmediate("avatar_gltf", gltfPayload, timestampMs = now - 5_000L))

            val summary = manager.autoPurgeIfNeeded(nowMs = now)
            assertEquals(PurgeReason.LOW_DISK_SPACE, summary.reason)
            assertEquals(2, summary.filesRemoved)
            assertEquals(24L * 1024L, summary.bytesFreed)
            assertFalse(staged1.exists())
            assertFalse(staged2.exists())
            assertEquals(0L, backend.stagedBytesUsed())
            assertArrayEquals("TEXTURES must survive when Tier 2 staged sounds satisfy deficit", texPayload, manager.textures.get("scene_tex"))
            assertArrayEquals("GLTF_ASSETS must survive when Tier 2 staged sounds satisfy deficit", gltfPayload, manager.gltfAssets.get("avatar_gltf"))
        } finally {
            backend.release()
            scope.cancel()
        }
    }
}
