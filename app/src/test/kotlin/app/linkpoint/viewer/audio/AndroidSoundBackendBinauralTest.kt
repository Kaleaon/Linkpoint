package app.linkpoint.viewer.audio

import app.linkpoint.core.audio.BinauralHrtfMixer
import app.linkpoint.core.audio.Listener
import app.linkpoint.core.audio.SoundFetcher
import app.linkpoint.core.audio.SpatialAudio
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class AndroidSoundBackendBinauralTest {

    @Test
    fun `decodes ogg assets off caller thread and renders 3D binaural stereo PCM with head tracking`() {
        val harness = BinauralHarness()
        try {
            val soundId = UUID.randomUUID()
            val tone = FloatArray(4096) { i ->
                (0.75 * sin(2.0 * PI * 2_500.0 * i / BinauralHrtfMixer.SAMPLE_RATE_HZ)).toFloat()
            }
            harness.seedSound(soundId, fakeOggVorbis(), tone)

            val listener = Listener(Vec3.ZERO, Vec3(1f, 0f, 0f), Vec3(0f, 0f, 1f))
            val rightPose = SpatialAudio.computeSourcePose(listener, Vec3(0f, -3f, 0f), gain = 1f)!!

            harness.backend.setListenerPose(listener)
            harness.backend.play(channel = 1, soundId = soundId, loop = true, left = 0f, right = 1f)
            harness.backend.setSourcePose(channel = 1, pose = rightPose)

            assertTrue("Expected decode to run on IO thread", harness.waitForBlocks(minBlocks = 6))
            assertEquals(1, harness.decodeCount.get())
            assertEquals("TestBinauralIoThread", harness.lastDecodeThread.get())
            assertTrue("HeadTracker should have started", harness.headTracker.started.get())
            assertTrue("Stereo AudioTrack sink should be playing", harness.sink.playCount.get() >= 1)

            // Right-side source must be louder in the right ear.
            val (l1, r1) = harness.sink.latestChannelRms(blocks = 4)
            assertTrue("Expected right ear louder for right-side source (L=$l1, R=$r1)", r1 > l1 * 1.3f)

            // Now move source straight ahead (+X) and rotate head 90 deg right via HeadTracker:
            // sound must shift into the left ear!
            val frontPose = SpatialAudio.computeSourcePose(listener, Vec3(3f, 0f, 0f), gain = 1f)!!
            harness.backend.setSourcePose(channel = 1, pose = frontPose)
            val halfAngle = (-PI / 4.0).toFloat()
            harness.headTracker.emitDelta(0f, 0f, sin(halfAngle), cos(halfAngle))

            val beforeHeadBlocks = harness.sink.writtenBlocks.get()
            assertTrue(harness.waitForBlocks(minBlocks = beforeHeadBlocks + 6))
            val (l2, r2) = harness.sink.latestChannelRms(blocks = 4)
            assertTrue("Expected head rotation right to shift front sound to left ear (L=$l2, R=$r2)", l2 > r2 * 1.25f)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `one-shot source completes and invokes onFinished while caching decoded PCM for replay`() {
        val harness = BinauralHarness()
        try {
            val soundId = UUID.randomUUID()
            val shortClip = FloatArray(300) { i ->
                (0.6 * sin(2.0 * PI * 880.0 * i / BinauralHrtfMixer.SAMPLE_RATE_HZ)).toFloat()
            }
            harness.seedSound(soundId, fakeOggVorbis(), shortClip)

            harness.backend.setListenerPose(Listener(Vec3.ZERO))
            harness.backend.play(channel = 10, soundId = soundId, loop = false, left = 0.8f, right = 0.8f)
            assertTrue("Expected channel 10 to finish", harness.waitForFinishedChannel(10))
            assertEquals(1, harness.decodeCount.get())

            // Replaying the same soundId hits the in-memory PCM cache without re-decoding.
            harness.backend.play(channel = 11, soundId = soundId, loop = false, left = 0.8f, right = 0.8f)
            assertTrue("Expected channel 11 to finish", harness.waitForFinishedChannel(11))
            assertEquals("Cached PCM should avoid second decode", 1, harness.decodeCount.get())
        } finally {
            harness.close()
        }
    }

    @Test
    fun `mixes 16 simultaneous looping 3D sources into single stereo AudioTrack sink and releases cleanly`() {
        val harness = BinauralHarness()
        try {
            val listener = Listener(Vec3.ZERO, Vec3(1f, 0f, 0f), Vec3(0f, 0f, 1f))
            harness.backend.setListenerPose(listener)

            for (i in 0 until 16) {
                val id = UUID.randomUUID()
                val clip = FloatArray(2048) { s ->
                    (0.4 * sin(2.0 * PI * (300.0 + i * 70.0) * s / BinauralHrtfMixer.SAMPLE_RATE_HZ)).toFloat()
                }
                harness.seedSound(id, fakeOggVorbis(), clip)
                val angle = (2.0 * PI * i / 16.0).toFloat()
                val pos = Vec3(cos(angle) * 3f, sin(angle) * 3f, 0f)
                val pose = SpatialAudio.computeSourcePose(listener, pos, gain = 0.7f)!!
                harness.backend.play(i + 1, id, loop = true, left = 0.5f, right = 0.5f)
                harness.backend.setSourcePose(i + 1, pose)
            }

            assertTrue(harness.waitForBlocks(minBlocks = 8))
            val (l, r) = harness.sink.latestChannelRms(blocks = 4)
            assertTrue("Expected audible stereo mix across 16 sources (L=$l, R=$r)", l > 0.05f && r > 0.05f)

            harness.backend.resetForGridSwitch()
            assertTrue("HeadTracker should recenter on grid switch", harness.headTracker.recenterCount.get() >= 1)

            harness.backend.release()
            harness.awaitShutdown()
            assertTrue("AudioTrack sink must be released", harness.sink.released.get())
            assertTrue("HeadTracker must be stopped", harness.headTracker.stopped.get())
        } finally {
            harness.close()
        }
    }

    @Test
    fun `resampleLinear accurately converts 22050 Hz mono PCM to 44100 Hz`() {
        val input = FloatArray(100) { i -> i / 100f }
        val resampled = OggVorbisPcmDecoder.resampleLinear(input, srcRateHz = 22_050, dstRateHz = 44_100)
        assertEquals(200, resampled.size)
        assertEquals(0f, resampled[0], 1e-4f)
        assertEquals(0.005f, resampled[1], 1e-4f)
        assertEquals(0.5f, resampled[100], 1e-3f)
        assertFalse(resampled.any { !it.isFinite() })
    }

    @Test
    fun `trimMemory evicts idle pcmCache entries down to 50 percent on normal and all idle on aggressive while protecting playing and decoding sounds`() {
        val decodeGate = CountDownLatch(1)
        val decodeStarted = CountDownLatch(1)
        val decodingId = UUID.randomUUID()
        val harness = BinauralHarness(
            beforeDecode = { id ->
                if (id == decodingId) {
                    decodeStarted.countDown()
                    val _ = decodeGate.await(3, TimeUnit.SECONDS)
                }
            },
        )
        try {
            harness.backend.setListenerPose(Listener(Vec3.ZERO))
            val clip = FloatArray(256) { 0.25f } // 1024 bytes each

            // Populate 4 idle cached sounds by playing short one-shots to completion.
            val idleIds = List(4) { UUID.randomUUID() }
            idleIds.forEachIndexed { idx, id ->
                harness.seedSound(id, fakeOggVorbis(), clip)
                harness.backend.play(channel = 100 + idx, soundId = id, loop = false, left = 0.8f, right = 0.8f)
                assertTrue("Expected idle sound $idx to finish", harness.waitForFinishedChannel(100 + idx))
            }

            // Start 1 actively playing looping sound.
            val activeId = UUID.randomUUID()
            harness.seedSound(activeId, fakeOggVorbis(), FloatArray(256) { 0.5f })
            val blocksBeforeActive = harness.sink.writtenBlocks.get()
            harness.backend.play(channel = 200, soundId = activeId, loop = true, left = 0.8f, right = 0.8f)
            assertTrue(
                "Expected active looping channel to decode and render",
                harness.waitForBlocks(minBlocks = blocksBeforeActive + 2),
            )
            assertTrue("Expected active sound to be cached before trim", harness.backend.isPcmCached(activeId))
            assertEquals(5, harness.backend.cachedPcmCount)

            // Normal trim evicts oldest idle entries down to <= 50% of cached bytes while keeping activeId.
            val bytesBeforeNormal = harness.backend.cachedPcmBytes
            harness.backend.trimMemory(aggressive = false)
            assertTrue(
                "Expected normal trim to reduce cached bytes (${harness.backend.cachedPcmBytes}) to <= ${bytesBeforeNormal / 2L}",
                harness.backend.cachedPcmBytes <= bytesBeforeNormal / 2L,
            )
            assertTrue("Active playing sound must remain cached", harness.backend.isPcmCached(activeId))
            assertFalse("Eldest idle sound must be evicted first", harness.backend.isPcmCached(idleIds[0]))

            // Start a sound that stays in decodingPcm while aggressive trim runs.
            harness.seedSound(decodingId, fakeOggVorbis(), clip)
            harness.backend.play(channel = 201, soundId = decodingId, loop = false, left = 0.8f, right = 0.8f)
            assertTrue("Expected decoding sound to enter decoder", decodeStarted.await(3, TimeUnit.SECONDS))

            // Aggressive trim evicts all remaining idle entries but keeps activeId intact and does not break decodingId.
            harness.backend.trimMemory(aggressive = true)
            assertTrue("Active playing sound must survive aggressive trim", harness.backend.isPcmCached(activeId))
            for (idleId in idleIds) {
                assertFalse("Idle sound $idleId must be evicted on aggressive trim", harness.backend.isPcmCached(idleId))
            }

            // Release the decoder gate and confirm decodingId completes cleanly.
            decodeGate.countDown()
            assertTrue("Expected decoding channel 201 to finish after trim", harness.waitForFinishedChannel(201))
            assertTrue("Decoded sound should now be cached", harness.backend.isPcmCached(decodingId))
        } finally {
            decodeGate.countDown()
            harness.close()
        }
    }

    // ---- Test doubles ----

    private class BinauralHarness(
        private val beforeDecode: (UUID?) -> Unit = {},
    ) {
        val dir: File = Files.createTempDirectory("android-sound-binaural-test").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        private val soundPayloads = HashMap<UUID, ByteArray>()
        private val decodedClips = HashMap<Int, FloatArray>()
        private val payloadHashToId = HashMap<Int, UUID>()
        val decodeCount = AtomicInteger(0)
        val lastDecodeThread = AtomicReference<String?>(null)

        private val fakeHttp = object : Http {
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

        val sounds = SoundFetcher(
            http = fakeHttp,
            scope = scope,
            capability = { "https://example.invalid/asset" },
        )

        val sink = FakeStereoAudioSink()
        val headTracker = FakeHeadTracker()
        val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
            Thread(r, "TestBinauralIoThread").apply { isDaemon = true }
        }
        private val scheduler = object : AndroidSoundBackend.CallbackScheduler {
            override fun post(action: Runnable) = action.run()
            override fun postDelayed(action: Runnable, delayMs: Long) = Unit
            override fun removeCallbacks(action: Runnable) = Unit
            override fun shutdown() = Unit
        }

        val finishedChannels = CopyOnWriteArrayList<Int>()

        val backend = AndroidSoundBackend(
            dir = dir,
            sounds = sounds,
            pcmDecoder = AndroidSoundBackend.PcmDecoder { bytes, _ ->
                decodeCount.incrementAndGet()
                lastDecodeThread.set(Thread.currentThread().name)
                val key = bytes?.contentHashCode() ?: return@PcmDecoder null
                beforeDecode(payloadHashToId[key])
                decodedClips[key]
            },
            audioSinkFactory = { sink },
            headTrackerFactory = { onDelta ->
                headTracker.listener = onDelta
                headTracker
            },
            callbackScheduler = scheduler,
            ioExecutor = ioExecutor,
            shutdownIoExecutorOnRelease = true,
        ).also { b ->
            b.onFinished = { ch -> finishedChannels += ch }
        }

        fun seedSound(id: UUID, oggBytes: ByteArray, decodedPcm: FloatArray) {
            // Make bytes unique per soundId so contentHashCode maps cleanly in fake decoder.
            val tagged = oggBytes.copyOf(oggBytes.size + 16)
            val bb = ByteBuffer.wrap(tagged, oggBytes.size, 16)
            bb.putLong(id.mostSignificantBits)
            bb.putLong(id.leastSignificantBits)
            soundPayloads[id] = tagged
            val hash = tagged.contentHashCode()
            payloadHashToId[hash] = id
            decodedClips[hash] = decodedPcm
            sounds.request(id)
            assertNotNull("Expected SoundFetcher to cache $id", sounds.peek(id))
        }

        fun waitForBlocks(minBlocks: Int, timeoutMs: Long = 3_000L): Boolean {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                if (sink.writtenBlocks.get() >= minBlocks) return true
                Thread.sleep(5)
            }
            return sink.writtenBlocks.get() >= minBlocks
        }

        fun waitForFinishedChannel(channel: Int, timeoutMs: Long = 3_000L): Boolean {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                if (channel in finishedChannels) return true
                Thread.sleep(5)
            }
            return channel in finishedChannels
        }

        fun awaitShutdown() {
            assertTrue(ioExecutor.awaitTermination(5, TimeUnit.SECONDS))
        }

        fun close() {
            backend.release()
            val _ = runCatching { awaitShutdown() }
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    private class FakeStereoAudioSink : AndroidSoundBackend.StereoAudioSink {
        override val bufferFrames: Int = BinauralHrtfMixer.BLOCK_FRAMES * 4
        val playCount = AtomicInteger(0)
        val writtenBlocks = AtomicInteger(0)
        val released = AtomicBoolean(false)
        private val history = ArrayDeque<ShortArray>(32)

        override fun play() {
            playCount.incrementAndGet()
        }

        override fun pauseAndFlush() = Unit

        override fun write(pcm16Interleaved: ShortArray, offset: Int, count: Int): Int {
            val copy = pcm16Interleaved.copyOfRange(offset, offset + count)
            synchronized(history) {
                if (history.size >= 32) {
                    val _ = history.removeFirst()
                }
                history.addLast(copy)
            }
            writtenBlocks.incrementAndGet()
            Thread.sleep(2)
            return count
        }

        override fun stopAndRelease() {
            released.set(true)
        }

        fun latestChannelRms(blocks: Int): Pair<Float, Float> {
            val snapshot = synchronized(history) {
                history.toList().takeLast(blocks)
            }
            var sumL = 0.0
            var sumR = 0.0
            var frames = 0
            for (blk in snapshot) {
                var i = 0
                while (i + 1 < blk.size) {
                    val l = blk[i] / 32767.0
                    val r = blk[i + 1] / 32767.0
                    sumL += l * l
                    sumR += r * r
                    frames++
                    i += 2
                }
            }
            val denom = frames.coerceAtLeast(1)
            return sqrt(sumL / denom).toFloat() to sqrt(sumR / denom).toFloat()
        }
    }

    private class FakeHeadTracker : AndroidSoundBackend.HeadTrackerHandle {
        val started = AtomicBoolean(false)
        val stopped = AtomicBoolean(false)
        val recenterCount = AtomicInteger(0)

        @Volatile var listener: ((Float, Float, Float, Float) -> Unit)? = null

        override fun start() {
            started.set(true)
        }

        override fun recenter() {
            recenterCount.incrementAndGet()
            listener?.invoke(0f, 0f, 0f, 1f)
        }

        override fun stop() {
            stopped.set(true)
        }

        fun emitDelta(qx: Float, qy: Float, qz: Float, qw: Float) {
            listener?.invoke(qx, qy, qz, qw)
        }
    }

    private fun fakeOggVorbis(
        sampleRate: Int = 44_100,
        channels: Int = 1,
        totalSamples: Long = 44_100L,
    ): ByteArray {
        val idHeader = ByteArray(30)
        val idBuf = ByteBuffer.wrap(idHeader).order(ByteOrder.LITTLE_ENDIAN)
        idBuf.put(1)
        idBuf.put("vorbis".toByteArray(Charsets.US_ASCII))
        idBuf.putInt(0)
        idBuf.put(channels.toByte())
        idBuf.putInt(sampleRate)
        idBuf.putInt(0)
        idBuf.putInt(96_000)
        idBuf.putInt(0)
        idBuf.put(((11 shl 4) or 8).toByte())
        idBuf.put(1)

        val page0 = ByteArray(28 + idHeader.size)
        val p0 = ByteBuffer.wrap(page0).order(ByteOrder.LITTLE_ENDIAN)
        p0.put("OggS".toByteArray(Charsets.US_ASCII))
        p0.put(0)
        p0.put(0x02)
        p0.putLong(0L)
        p0.putInt(1)
        p0.putInt(0)
        p0.putInt(0)
        p0.put(1)
        p0.put(idHeader.size.toByte())
        p0.put(idHeader)

        val page1 = ByteArray(28)
        val p1 = ByteBuffer.wrap(page1).order(ByteOrder.LITTLE_ENDIAN)
        p1.put("OggS".toByteArray(Charsets.US_ASCII))
        p1.put(0)
        p1.put(0x04)
        p1.putLong(totalSamples)
        p1.putInt(1)
        p1.putInt(1)
        p1.putInt(0)
        p1.put(0)

        return page0 + page1
    }
}
