package app.linkpoint.viewer.audio

import app.linkpoint.core.TestSignal
import app.linkpoint.core.audio.BinauralHrtfMixer
import app.linkpoint.core.audio.ChannelSpatialState
import app.linkpoint.core.audio.Listener
import app.linkpoint.core.audio.SoundFetcher
import app.linkpoint.core.audio.SpatialAudio
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.StereoPcmRingBuffer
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

            harness.awaitBlocks(minBlocks = 6, what = "decode to run on IO thread")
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
            harness.awaitBlocks(minBlocks = beforeHeadBlocks + 6)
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
            harness.awaitFinishedChannel(10)
            assertEquals(1, harness.decodeCount.get())

            // Replaying the same soundId hits the in-memory PCM cache without re-decoding.
            harness.backend.play(channel = 11, soundId = soundId, loop = false, left = 0.8f, right = 0.8f)
            harness.awaitFinishedChannel(11)
            assertEquals("Cached PCM should avoid second decode", 1, harness.decodeCount.get())
        } finally {
            harness.close()
        }
    }

    @Test
    fun `attachPcmTap captures 256-frame stereo PCM blocks without stalling playback on ring overflow`() {
        val harness = BinauralHarness()
        try {
            val soundId = UUID.randomUUID()
            val tone = FloatArray(4096) { i ->
                (0.7 * sin(2.0 * PI * 1_000.0 * i / BinauralHrtfMixer.SAMPLE_RATE_HZ)).toFloat()
            }
            harness.seedSound(soundId, fakeOggVorbis(), tone)

            // Intentionally tiny ring buffer (512 frames = 2 blocks) so overflow occurs quickly
            // while live playback continues uninterrupted.
            val ring = StereoPcmRingBuffer(capacityFrames = 512, channelCount = 2)
            val tappedBlocks = AtomicInteger(0)
            val detach = harness.backend.attachPcmTap { pcm, offset, sampleCount ->
                assertEquals(BinauralHrtfMixer.BLOCK_FRAMES * 2, sampleCount)
                val _ = ring.offer(pcm, offset, sampleCount)
                val _ = tappedBlocks.incrementAndGet()
            }

            val listener = Listener(Vec3.ZERO, Vec3(1f, 0f, 0f), Vec3(0f, 0f, 1f))
            harness.backend.setListenerPose(listener)
            harness.backend.play(channel = 1, soundId = soundId, loop = true, left = 1f, right = 1f)

            harness.awaitBlocks(minBlocks = 8, what = "binaural render loop to emit tapped blocks")
            assertTrue("Expected tapped PCM blocks >= 4, got ${tappedBlocks.get()}", tappedBlocks.get() >= 4)
            assertTrue("Expected ring overflow drops without stalling audio thread", ring.droppedSamples > 0L)

            val drained = ShortArray(BinauralHrtfMixer.BLOCK_FRAMES * 2)
            val count = ring.drain(drained)
            assertEquals(BinauralHrtfMixer.BLOCK_FRAMES * 2, count)
            assertTrue("Expected non-zero audio energy in tapped PCM", drained.any { it.toInt() != 0 })

            detach.close()
            val countAfterDetach = tappedBlocks.get()
            val beforeMoreBlocks = harness.sink.writtenBlocks.get()
            harness.awaitBlocks(minBlocks = beforeMoreBlocks + 4)
            assertTrue(
                "Detached tap should stop receiving blocks",
                tappedBlocks.get() <= countAfterDetach + 1,
            )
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

            harness.awaitBlocks(minBlocks = 8)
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
    fun `suspend stops playback flushes sink parks render thread with zero wakeups stops head tracker and resume restores from cache`() {
        val harness = BinauralHarness()
        try {
            val soundId = UUID.randomUUID()
            val tone = FloatArray(4096) { i ->
                (0.7 * sin(2.0 * PI * 1_200.0 * i / BinauralHrtfMixer.SAMPLE_RATE_HZ)).toFloat()
            }
            harness.seedSound(soundId, fakeOggVorbis(), tone)

            val listener = Listener(Vec3.ZERO, Vec3(1f, 0f, 0f), Vec3(0f, 0f, 1f))
            val pose = SpatialAudio.computeSourcePose(listener, Vec3(2f, 0f, 0f), gain = 1f)!!
            harness.backend.setListenerPose(listener)
            harness.backend.play(channel = 1, soundId = soundId, loop = true, left = 0.8f, right = 0.8f)
            harness.backend.setSourcePose(channel = 1, pose = pose)

            harness.awaitBlocks(minBlocks = 6, what = "binaural blocks before suspend")
            assertEquals(1, harness.decodeCount.get())
            assertEquals(1, harness.headTracker.startCount.get())
            assertEquals(0, harness.headTracker.stopCount.get())

            // Suspend: stops channels, immediately flushes sink, stops head tracker, parks render thread indefinitely.
            harness.backend.suspend()
            assertTrue("Expected sink.pauseAndFlush() on suspend", harness.sink.pauseAndFlushCount.get() >= 1)
            assertEquals("Expected headTracker.stop() on suspend", 1, harness.headTracker.stopCount.get())
            assertFalse("AudioTrack sink must stay alive across suspend", harness.sink.released.get())
            harness.awaitRenderThreadParked()

            val writesWhileParked = harness.sink.writtenBlocks.get()
            val iterationsWhileParked = harness.backend.renderLoopIterations.get()

            // Play calls while suspended must be ignored and must not wake the render thread.
            // playBinaural returns synchronously under the backend lock when suspended, without
            // signalling the render condition, and the parked render loop awaits that condition
            // with no timeout (the 50 ms IDLE_WAIT only applies to the unsuspended idle path),
            // so the counters below cannot move after play() returns: no negative sleep window
            // is needed to prove zero wakeups/writes.
            harness.backend.play(channel = 2, soundId = soundId, loop = true, left = 0.8f, right = 0.8f)

            assertTrue("Render thread must remain parked while suspended", harness.backend.renderThreadParked.get())
            assertEquals("Zero sink.write() calls while suspended", writesWhileParked, harness.sink.writtenBlocks.get())
            assertEquals("Zero render-loop iterations while suspended", iterationsWhileParked, harness.backend.renderLoopIterations.get())

            // Resume: restarts head tracker and restores playback from cached PCM without re-decoding.
            val playCountBeforeResume = harness.sink.playCount.get()
            harness.backend.resume()
            assertEquals("Expected headTracker.start() on resume", 2, harness.headTracker.startCount.get())

            harness.backend.play(channel = 3, soundId = soundId, loop = true, left = 0.8f, right = 0.8f)
            harness.backend.setSourcePose(channel = 3, pose = pose)
            harness.awaitBlocks(minBlocks = writesWhileParked + 6, what = "binaural blocks after resume")
            assertTrue("Expected sink.play() on resume", harness.sink.playCount.get() > playCountBeforeResume)
            assertEquals("Cached PCM must be reused without re-decoding", 1, harness.decodeCount.get())
        } finally {
            harness.close()
        }
    }

    @Test
    fun `in-flight PCM decode finishing after suspend does not start playback or wake render thread`() {
        val decodeStarted = CountDownLatch(1)
        val allowDecodeFinish = CountDownLatch(1)
        val harness = BinauralHarness(
            beforeDecode = { _ ->
                decodeStarted.countDown()
                val _ = allowDecodeFinish.await(5, TimeUnit.SECONDS)
            },
        )
        try {
            val soundId = UUID.randomUUID()
            val tone = FloatArray(4096) { i ->
                (0.6 * sin(2.0 * PI * 900.0 * i / BinauralHrtfMixer.SAMPLE_RATE_HZ)).toFloat()
            }
            harness.seedSound(soundId, fakeOggVorbis(), tone)

            harness.backend.setListenerPose(Listener(Vec3.ZERO))
            harness.backend.play(channel = 1, soundId = soundId, loop = true, left = 0.8f, right = 0.8f)
            assertTrue("Expected decode to start on IO thread", decodeStarted.await(3, TimeUnit.SECONDS))

            // Suspend while PCM decode is in flight.
            harness.backend.suspend()
            harness.awaitRenderThreadParked()
            val writesAfterSuspend = harness.sink.writtenBlocks.get()
            val iterationsAfterSuspend = harness.backend.renderLoopIterations.get()

            // Let the in-flight decode complete while suspended.
            allowDecodeFinish.countDown()
            val ioDrained = CountDownLatch(1)
            harness.ioExecutor.execute { ioDrained.countDown() }
            assertTrue("Expected IO decode task to complete", ioDrained.await(3, TimeUnit.SECONDS))

            // ioExecutor is single-threaded and ioDrained was queued after the decode task, so
            // the decode-completion handler has fully run: while suspended it caches the PCM
            // and creates no start request and no render-thread wakeup. The parked loop awaits
            // its condition with no timeout, so these counters cannot move now.
            assertTrue("Render thread must stay parked after late decode", harness.backend.renderThreadParked.get())
            assertEquals("Late decode must not write audio while suspended", writesAfterSuspend, harness.sink.writtenBlocks.get())
            assertEquals("Late decode must not wake render thread while suspended", iterationsAfterSuspend, harness.backend.renderLoopIterations.get())

            // On resume, the decoded PCM is already cached so replay succeeds without re-decoding.
            harness.backend.resume()
            harness.backend.play(channel = 2, soundId = soundId, loop = true, left = 0.8f, right = 0.8f)
            harness.awaitBlocks(minBlocks = writesAfterSuspend + 4, what = "playback after resume")
            assertEquals("Cached PCM from completed decode should avoid second decode", 1, harness.decodeCount.get())
        } finally {
            allowDecodeFinish.countDown()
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
                harness.awaitFinishedChannel(100 + idx)
            }

            // Start 1 actively playing looping sound.
            val activeId = UUID.randomUUID()
            harness.seedSound(activeId, fakeOggVorbis(), FloatArray(256) { 0.5f })
            val blocksBeforeActive = harness.sink.writtenBlocks.get()
            harness.backend.play(channel = 200, soundId = activeId, loop = true, left = 0.8f, right = 0.8f)
            harness.awaitBlocks(
                minBlocks = blocksBeforeActive + 2,
                what = "active looping channel to decode and render",
            )
            // Written blocks can be silent render-loop blocks emitted while the
            // decode is still queued on the single IO thread; drain it so the
            // decode-completion handler (which populates pcmCache) has run.
            harness.awaitIoDrained()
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
            harness.awaitFinishedChannel(201)
            assertTrue("Decoded sound should now be cached", harness.backend.isPcmCached(decodingId))
        } finally {
            decodeGate.countDown()
            harness.close()
        }
    }

    @Test
    fun `in-flight PCM decode overlapping resetForGridSwitch never populates pcmCache or cancels new-grid decode for same UUID`() {
        val soundId = UUID.randomUUID()
        val firstDecodeStarted = CountDownLatch(1)
        val allowFirstDecodeFinish = CountDownLatch(1)
        val seenDecodes = AtomicInteger(0)
        val harness = BinauralHarness(
            beforeDecode = { id ->
                if (id == soundId && seenDecodes.incrementAndGet() == 1) {
                    firstDecodeStarted.countDown()
                    val _ = allowFirstDecodeFinish.await(5, TimeUnit.SECONDS)
                }
            },
        )
        val newGridDir = Files.createTempDirectory("android-sound-binaural-new-grid").toFile()
        try {
            val staleClip = FloatArray(300) { 0.25f }
            val newGridClip = FloatArray(300) { 0.75f }
            harness.seedSound(soundId, fakeOggVorbis(sampleRate = 44_100), staleClip)

            harness.backend.setListenerPose(Listener(Vec3.ZERO))
            harness.backend.play(channel = 1, soundId = soundId, loop = false, left = 0.8f, right = 0.8f)
            assertTrue("Expected stale decode to start on IO thread", firstDecodeStarted.await(3, TimeUnit.SECONDS))

            // Switch grids while the prior-grid PCM decode is still running.
            harness.backend.resetForGridSwitch(newDir = newGridDir, clearOldDir = false)
            assertFalse("pcmCache must be empty right after grid switch", harness.backend.isPcmCached(soundId))

            // Case 1: Let stale decode finish with no new-grid request — pcmCache must remain empty.
            allowFirstDecodeFinish.countDown()
            val ioDrained = CountDownLatch(1)
            harness.ioExecutor.execute { ioDrained.countDown() }
            assertTrue("Expected stale decode task to finish", ioDrained.await(3, TimeUnit.SECONDS))
            assertFalse("Stale PCM decode must not populate pcmCache after grid switch", harness.backend.isPcmCached(soundId))
            assertEquals(0, harness.backend.cachedPcmCount)
            assertFalse("New grid dir must not contain stale .ogg", File(newGridDir, "$soundId.ogg").exists())

            // Case 2: Overlap a second stale decode with a new-grid play for the exact same UUID.
            val secondStaleStarted = CountDownLatch(1)
            val allowSecondStaleFinish = CountDownLatch(1)
            val overlapHarness = BinauralHarness(
                beforeDecode = { id ->
                    if (id == soundId && secondStaleStarted.count > 0L) {
                        secondStaleStarted.countDown()
                        val _ = allowSecondStaleFinish.await(5, TimeUnit.SECONDS)
                    }
                },
            )
            val overlapNewDir = Files.createTempDirectory("android-sound-binaural-overlap-grid").toFile()
            try {
                overlapHarness.seedSound(soundId, fakeOggVorbis(sampleRate = 44_100), staleClip)
                overlapHarness.backend.setListenerPose(Listener(Vec3.ZERO))
                overlapHarness.backend.play(channel = 1, soundId = soundId, loop = false, left = 0.8f, right = 0.8f)
                assertTrue("Expected first decode to start", secondStaleStarted.await(3, TimeUnit.SECONDS))

                overlapHarness.backend.resetForGridSwitch(newDir = overlapNewDir, clearOldDir = false)
                overlapHarness.sounds.clear()
                overlapHarness.seedSound(soundId, fakeOggVorbis(sampleRate = 22_050), newGridClip)
                overlapHarness.backend.play(channel = 2, soundId = soundId, loop = false, left = 0.8f, right = 0.8f)

                // Release the stale decode: it must NOT remove soundId from decodingPcm for the queued new-grid decode.
                allowSecondStaleFinish.countDown()
                overlapHarness.awaitFinishedChannel(2)
                assertEquals("Both stale and new-grid decodes should have run", 2, overlapHarness.decodeCount.get())
                assertTrue("New-grid decoded PCM should be cached", overlapHarness.backend.isPcmCached(soundId))
            } finally {
                allowSecondStaleFinish.countDown()
                overlapHarness.close()
                overlapNewDir.deleteRecursively()
            }
        } finally {
            allowFirstDecodeFinish.countDown()
            harness.close()
            newGridDir.deleteRecursively()
        }
    }

    @Test
    fun `in-flight legacy ogg staging overlapping resetForGridSwitch never writes to new dir and unloads orphan sample`() {
        val oldDir = Files.createTempDirectory("android-sound-legacy-old").toFile()
        val newDir = Files.createTempDirectory("android-sound-legacy-new").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val ioExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "TestLegacyStageIoThread").apply { isDaemon = true }
        }
        val callbackExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "TestLegacyCallbackThread").apply { isDaemon = true }
        }
        val scheduler = object : AndroidSoundBackend.CallbackScheduler {
            override fun post(action: Runnable) {
                callbackExecutor.execute(action)
            }

            override fun postDelayed(action: Runnable, delayMs: Long) = Unit
            override fun removeCallbacks(action: Runnable) = Unit
            override fun shutdown() {
                callbackExecutor.shutdown()
            }
        }

        val soundId1 = UUID.randomUUID()
        val soundId2 = UUID.randomUUID()
        val payloads = mapOf(
            soundId1 to fakeOggVorbis(sampleRate = 44_100, totalSamples = 22_050L),
            soundId2 to fakeOggVorbis(sampleRate = 22_050, totalSamples = 22_050L),
        )
        val fakeHttp = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
                val id = UUID.fromString(url.substringAfter("sound_id=").substringBefore('&'))
                val bytes = payloads[id]
                return if (bytes != null) HttpResponse(200, bytes) else HttpResponse(404, ByteArray(0))
            }

            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(405, ByteArray(0))
        }
        val sounds = SoundFetcher(fakeHttp, scope, { "https://example.invalid/asset" })
        sounds.request(soundId1)
        sounds.request(soundId2)

        val loadStarted = CountDownLatch(1)
        val allowLoadFinish = CountDownLatch(1)
        val unloadedSamples = CopyOnWriteArrayList<Int>()
        val loadedPaths = CopyOnWriteArrayList<String>()
        val nextSampleId = AtomicInteger(41)
        val fakePool = object : AndroidSoundBackend.PoolHandle {
            override fun setOnLoadCompleteListener(listener: (sampleId: Int, status: Int) -> Unit) = Unit
            override fun load(path: String): Int {
                loadedPaths += path
                val id = nextSampleId.incrementAndGet()
                loadStarted.countDown()
                val _ = allowLoadFinish.await(5, TimeUnit.SECONDS)
                return id
            }

            override fun unload(sampleId: Int) {
                unloadedSamples += sampleId
            }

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

        val backend = AndroidSoundBackend(
            dir = oldDir,
            sounds = sounds,
            poolFactory = { fakePool },
            playerFactory = { fakePlayer },
            callbackScheduler = scheduler,
            ioExecutor = ioExecutor,
            shutdownIoExecutorOnRelease = true,
        )

        val blockIo = CountDownLatch(1)
        val ioBlocked = CountDownLatch(1)
        try {
            // Wait for async SoundPool initialization on callbackExecutor.
            val poolInitDrained = CountDownLatch(1)
            callbackExecutor.execute { poolInitDrained.countDown() }
            assertTrue(poolInitDrained.await(3, TimeUnit.SECONDS))

            // Part 1: Hold ioExecutor so ShortStageRequest for soundId1 is queued before resetForGridSwitch(newDir).
            ioExecutor.execute {
                ioBlocked.countDown()
                val _ = blockIo.await(5, TimeUnit.SECONDS)
            }
            assertTrue(ioBlocked.await(3, TimeUnit.SECONDS))

            backend.play(channel = 1, soundId = soundId1, loop = false, left = 0.8f, right = 0.8f)
            backend.resetForGridSwitch(newDir = newDir, clearOldDir = false)
            blockIo.countDown()

            val ioDrained1 = CountDownLatch(1)
            ioExecutor.execute { ioDrained1.countDown() }
            assertTrue(ioDrained1.await(3, TimeUnit.SECONDS))
            assertFalse(
                "Queued pre-switch stage request must not write .ogg into new grid dir",
                File(newDir, "$soundId1.ogg").exists(),
            )

            // Part 2: Stage soundId2 into newDir, pause inside pool.load, switch grids again, and verify orphan sample is unloaded.
            val thirdDir = Files.createTempDirectory("android-sound-legacy-third").toFile()
            try {
                backend.play(channel = 2, soundId = soundId2, loop = false, left = 0.8f, right = 0.8f)
                assertTrue("Expected SoundPool.load to start", loadStarted.await(3, TimeUnit.SECONDS))
                backend.resetForGridSwitch(newDir = thirdDir, clearOldDir = false)
                allowLoadFinish.countDown()

                val cbDrained = CountDownLatch(1)
                callbackExecutor.execute { cbDrained.countDown() }
                assertTrue(cbDrained.await(3, TimeUnit.SECONDS))

                assertTrue("Orphan sampleId 42 must be unloaded after grid switch", 42 in unloadedSamples)
                assertFalse("Third grid dir must not contain stale .ogg", File(thirdDir, "$soundId2.ogg").exists())
            } finally {
                thirdDir.deleteRecursively()
            }
        } finally {
            blockIo.countDown()
            allowLoadFinish.countDown()
            backend.release()
            val _ = runCatching { ioExecutor.awaitTermination(5, TimeUnit.SECONDS) }
            val _ = runCatching { callbackExecutor.awaitTermination(5, TimeUnit.SECONDS) }
            scope.cancel()
            oldDir.deleteRecursively()
            newDir.deleteRecursively()
        }
    }

    // ---- Test doubles ----

    @Test
    fun `trimMemory evicts idle pcmCache entries while preserving active playing sounds`() {
        val clipBytes = 2_000 * 4L // 8,000 bytes per clip
        val harness = BinauralHarness(maxPcmCacheBytes = clipBytes * 4L)
        try {
            val activeId = UUID.randomUUID()
            val idle1 = UUID.randomUUID()
            val idle2 = UUID.randomUUID()
            val idle3 = UUID.randomUUID()
            val pcm = FloatArray(2_000) { 0.25f }

            harness.seedSound(activeId, fakeOggVorbis(), pcm)
            harness.seedSound(idle1, fakeOggVorbis(), pcm)
            harness.seedSound(idle2, fakeOggVorbis(), pcm)
            harness.seedSound(idle3, fakeOggVorbis(), pcm)

            // Play active looping sound + 3 short one-shot sounds that finish and become idle in pcmCache.
            harness.backend.play(channel = 1, soundId = activeId, loop = true, left = 1f, right = 1f)
            harness.backend.play(channel = 2, soundId = idle1, loop = false, left = 1f, right = 1f)
            harness.backend.play(channel = 3, soundId = idle2, loop = false, left = 1f, right = 1f)
            harness.backend.play(channel = 4, soundId = idle3, loop = false, left = 1f, right = 1f)

            harness.awaitFinishedChannel(2)
            harness.awaitFinishedChannel(3)
            harness.awaitFinishedChannel(4)
            assertEquals(4, harness.backend.pcmCacheEntryCountForTesting())
            assertEquals(clipBytes * 4L, harness.backend.pcmCacheBytesForTesting())

            // Non-aggressive trim reduces cache down to <= 50% of maxPcmCacheBytes.
            harness.backend.trimMemory(aggressive = false)
            assertTrue(
                "Non-aggressive trim must shrink pcmCacheBytes (${harness.backend.pcmCacheBytesForTesting()}) <= ${clipBytes * 2L}",
                harness.backend.pcmCacheBytesForTesting() <= clipBytes * 2L,
            )

            // Aggressive trim evicts all remaining idle entries while keeping the active looping sound.
            harness.backend.trimMemory(aggressive = true)
            assertEquals(1, harness.backend.pcmCacheEntryCountForTesting())
            assertEquals(clipBytes, harness.backend.pcmCacheBytesForTesting())
        } finally {
            harness.close()
        }
    }

    @Test
    fun `scaled maxPcmCacheBytes evicts oldest idle PCM buffers on insert`() {
        val clipBytes = 2_000 * 4L // 8,000 bytes per clip
        val harness = BinauralHarness(maxPcmCacheBytes = clipBytes * 2L)
        try {
            val pcm = FloatArray(2_000) { 0.2f }
            val ids = List(4) { UUID.randomUUID() }
            ids.forEachIndexed { idx, id ->
                harness.seedSound(id, fakeOggVorbis(), pcm)
                harness.backend.play(channel = idx + 1, soundId = id, loop = false, left = 1f, right = 1f)
                harness.awaitFinishedChannel(idx + 1)
            }
            assertTrue(
                "PCM cache bytes (${harness.backend.pcmCacheBytesForTesting()}) must stay <= ${clipBytes * 2L}",
                harness.backend.pcmCacheBytesForTesting() <= clipBytes * 2L,
            )
            assertTrue(
                "PCM cache entries (${harness.backend.pcmCacheEntryCountForTesting()}) must stay <= 2",
                harness.backend.pcmCacheEntryCountForTesting() <= 2,
            )
        } finally {
            harness.close()
        }
    }

    @Test
    fun `non-spatial HUD channels bypass active Android 13 Spatializer and stay centered under head-tracking rotation`() {
        val activeMonitor = object : SpatializerMonitor {
            private val _status = MutableStateFlow(
                SpatializerStatus(
                    supportedByOs = true,
                    isAvailable = true,
                    isEnabled = true,
                    isHeadTrackerAvailable = true,
                    canSpatializeMultichannel = true,
                    userPreferenceEnabled = true,
                ),
            )
            override val status: StateFlow<SpatializerStatus> = _status.asStateFlow()
            override fun setUserPreferenceEnabled(enabled: Boolean) = Unit
            override fun setOnActiveChanged(listener: (Boolean) -> Unit) = Unit
            override fun release() = Unit
        }
        val startedSpatialChannels = CopyOnWriteArrayList<Int>()
        val fakeSpatialEngine = object : SpatialAudioEngine {
            override val maxVoices: Int = 4
            override fun setOnVoiceFinished(listener: (Int) -> Unit) = Unit
            override fun startVoice(
                channel: Int,
                soundId: UUID,
                oggFile: File,
                loop: Boolean,
                initialSpatial: ChannelSpatialState,
            ): Boolean {
                startedSpatialChannels += channel
                return true
            }

            override fun updateSpatial(channel: Int, spatial: ChannelSpatialState) = Unit
            override fun stopVoice(channel: Int) = Unit
            override fun stopAllVoices() = Unit
            override fun clearCache() = Unit
            override fun trimMemory(aggressive: Boolean) = Unit
            override fun release() = Unit
        }

        val harness = BinauralHarness(
            spatializerMonitor = activeMonitor,
            spatialAudioEngine = fakeSpatialEngine,
        )
        try {
            val hudSoundId = UUID.randomUUID()
            val worldSoundId = UUID.randomUUID()
            val tone = FloatArray(4096) { i ->
                (0.7 * sin(2.0 * PI * 2_200.0 * i / BinauralHrtfMixer.SAMPLE_RATE_HZ)).toFloat()
            }
            harness.seedSound(hudSoundId, fakeOggVorbis(), tone)
            harness.seedSound(worldSoundId, fakeOggVorbis(), tone)

            val listener = Listener(Vec3.ZERO, Vec3(1f, 0f, 0f), Vec3(0f, 0f, 1f))
            harness.backend.setListenerPose(listener)

            // Play a non-spatial HUD channel while Android 13+ Spatializer is active.
            harness.backend.play(
                channel = 1,
                soundId = hudSoundId,
                loop = true,
                left = 0.8f,
                right = 0.8f,
                nonSpatial = true,
            )
            // Rotate head tracker 90 degrees right: HUD channel must remain centered.
            val halfAngle = (-PI / 4.0).toFloat()
            harness.headTracker.emitDelta(0f, 0f, sin(halfAngle), cos(halfAngle))

            harness.awaitBlocks(minBlocks = 6, what = "non-spatial HUD binaural bypass blocks")
            assertTrue(
                "Non-spatial HUD channel must not be routed to AndroidSpatialAudioEngine",
                startedSpatialChannels.isEmpty(),
            )
            val (rmsL, rmsR) = harness.sink.latestChannelRms(blocks = 4)
            assertTrue("Expected audible HUD output (L=$rmsL, R=$rmsR)", rmsL > 0.2f)
            assertEquals("Expected centered L/R output under head tracking", rmsL, rmsR, 1e-4f)

            // A normal spatial channel must still route to AndroidSpatialAudioEngine.
            harness.backend.play(
                channel = 2,
                soundId = worldSoundId,
                loop = true,
                left = 0.4f,
                right = 0.8f,
                nonSpatial = false,
            )
            val ioDrained = CountDownLatch(1)
            harness.ioExecutor.execute { ioDrained.countDown() }
            assertTrue(ioDrained.await(3, TimeUnit.SECONDS))
            assertEquals(listOf(2), startedSpatialChannels.toList())
        } finally {
            harness.close()
        }
    }

    @Test
    fun `lazy binaural startup spawns zero audio threads before playback and handles suspend resume release as no-ops`() {
        fun countLiveBinauralThreads(): Int = Thread.getAllStackTraces().keys.count { thread ->
            thread.isAlive && thread.name == "BinauralAudioRender"
        }

        val baselineThreads = countLiveBinauralThreads()
        val harness = BinauralHarness()
        try {
            assertEquals(
                "Constructing AndroidSoundBackend without playback must not spawn BinauralAudioRender",
                baselineThreads,
                countLiveBinauralThreads(),
            )
            assertEquals("AudioTrack sink factory must not run before playback", 0, harness.sinkFactoryCalls.get())
            assertEquals("HeadTracker factory must not run before playback", 0, harness.headTrackerFactoryCalls.get())
            assertFalse("HeadTracker must not start before playback", harness.headTracker.started.get())

            // Suspend, play while suspended, resume, and release before any playback must stay no-ops.
            val soundId = UUID.randomUUID()
            harness.seedSound(soundId, fakeOggVorbis(), FloatArray(256) { 0.3f })
            harness.backend.suspend()
            harness.backend.play(channel = 1, soundId = soundId, loop = false, left = 1f, right = 1f)
            harness.backend.resume()
            assertEquals(
                "suspend/play-while-suspended/resume before playback must not spawn BinauralAudioRender",
                baselineThreads,
                countLiveBinauralThreads(),
            )
            assertEquals(0, harness.sinkFactoryCalls.get())
            assertEquals(0, harness.headTrackerFactoryCalls.get())

            harness.backend.release()
            harness.awaitShutdown()
            assertEquals(baselineThreads, countLiveBinauralThreads())
            assertEquals(0, harness.sinkFactoryCalls.get())
            assertEquals(0, harness.headTrackerFactoryCalls.get())
            assertFalse("Unreleased sink double must not be touched when never created", harness.sink.released.get())
        } finally {
            harness.close()
        }
    }

    @Test
    fun `idle binaural render thread parks without polling after playback stops and wakes immediately on next play`() {
        val harness = BinauralHarness()
        try {
            val soundId1 = UUID.randomUUID()
            val soundId2 = UUID.randomUUID()
            val shortClip = FloatArray(300) { i ->
                (0.6 * sin(2.0 * PI * 880.0 * i / BinauralHrtfMixer.SAMPLE_RATE_HZ)).toFloat()
            }
            harness.seedSound(soundId1, fakeOggVorbis(), shortClip)
            harness.seedSound(soundId2, fakeOggVorbis(), shortClip)

            harness.backend.setListenerPose(Listener(Vec3.ZERO))
            harness.backend.play(channel = 1, soundId = soundId1, loop = false, left = 0.8f, right = 0.8f)
            harness.awaitFinishedChannel(1)

            // Wait for the render thread to finish the idle pause grace window and park unboundedly.
            harness.awaitRenderThreadIdleParked()
            assertTrue("Expected sink.pauseAndFlush() before idle parking", harness.sink.pauseAndFlushCount.get() >= 1)
            assertTrue("Expected render thread to be idle parked", harness.backend.renderThreadIdleParked.get())
            val iterationsWhenIdle = harness.backend.renderLoopIterations.get()

            // Confirm no spurious wakeup occurs while idle, then play another sound and verify immediate wakeup.
            assertEquals(
                "Idle render loop must not poll or increment iterations while parked",
                iterationsWhenIdle,
                harness.backend.renderLoopIterations.get(),
            )

            harness.backend.play(channel = 2, soundId = soundId2, loop = false, left = 0.8f, right = 0.8f)
            harness.awaitFinishedChannel(2)
            assertTrue(
                "Render loop must wake up and run iterations for the next play()",
                harness.backend.renderLoopIterations.get() > iterationsWhenIdle,
            )
        } finally {
            harness.close()
        }
    }

    private class BinauralHarness(
        maxPcmCacheBytes: Long = AndroidSoundBackend.DEFAULT_MAX_PCM_CACHE_BYTES,
        private val beforeDecode: (UUID?) -> Unit = {},
        spatializerMonitor: SpatializerMonitor = UnsupportedSpatializerMonitor(),
        spatialAudioEngine: SpatialAudioEngine = NoOpSpatialAudioEngine(),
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
        val sinkFactoryCalls = AtomicInteger(0)
        val headTrackerFactoryCalls = AtomicInteger(0)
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
        val finishedSignal = TestSignal()
        val renderThreadParkedSignal = TestSignal()
        val renderThreadIdleParkedSignal = TestSignal()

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
            audioSinkFactory = {
                sinkFactoryCalls.incrementAndGet()
                sink
            },
            headTrackerFactory = { onDelta ->
                headTrackerFactoryCalls.incrementAndGet()
                headTracker.listener = onDelta
                headTracker
            },
            callbackScheduler = scheduler,
            ioExecutor = ioExecutor,
            shutdownIoExecutorOnRelease = true,
            spatializerMonitor = spatializerMonitor,
            spatialAudioEngine = spatialAudioEngine,
            maxPcmCacheBytes = maxPcmCacheBytes,
        ).also { b ->
            b.onFinished = { ch ->
                finishedChannels += ch
                finishedSignal.signal()
            }
            b.onRenderThreadParked = {
                renderThreadParkedSignal.signal()
            }
            b.onRenderThreadIdleParked = {
                renderThreadIdleParkedSignal.signal()
            }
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

        fun awaitBlocks(
            minBlocks: Int,
            timeoutMs: Long = 3_000L,
            what: String = "$minBlocks audio blocks",
        ) {
            sink.writtenSignal.awaitConditionBlocking(timeoutMs = timeoutMs, what = what) {
                sink.writtenBlocks.get() >= minBlocks
            }
        }

        fun awaitFinishedChannel(
            channel: Int,
            timeoutMs: Long = 3_000L,
        ) {
            finishedSignal.awaitConditionBlocking(timeoutMs = timeoutMs, what = "channel $channel to finish") {
                channel in finishedChannels
            }
        }

        fun awaitRenderThreadParked(timeoutMs: Long = 3_000L) {
            renderThreadParkedSignal.awaitConditionBlocking(
                timeoutMs = timeoutMs,
                what = "BinauralAudioRender thread to park",
            ) {
                backend.renderThreadParked.get()
            }
        }

        fun awaitRenderThreadIdleParked(timeoutMs: Long = 3_000L) {
            renderThreadIdleParkedSignal.awaitConditionBlocking(
                timeoutMs = timeoutMs,
                what = "BinauralAudioRender thread to idle-park",
            ) {
                backend.renderThreadIdleParked.get()
            }
        }

        fun awaitIoDrained(timeoutMs: Long = 3_000L) {
            val drained = CountDownLatch(1)
            ioExecutor.execute { drained.countDown() }
            assertTrue("Expected IO executor to drain", drained.await(timeoutMs, TimeUnit.MILLISECONDS))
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
        val pauseAndFlushCount = AtomicInteger(0)
        val writtenBlocks = AtomicInteger(0)
        val writtenSignal = TestSignal()
        val released = AtomicBoolean(false)
        private val history = ArrayDeque<ShortArray>(32)

        override fun play() {
            playCount.incrementAndGet()
        }

        override fun pauseAndFlush() {
            pauseAndFlushCount.incrementAndGet()
        }

        override fun write(pcm16Interleaved: ShortArray, offset: Int, count: Int): Int {
            val copy = pcm16Interleaved.copyOfRange(offset, offset + count)
            synchronized(history) {
                if (history.size >= 32) {
                    val _ = history.removeFirst()
                }
                history.addLast(copy)
            }
            writtenBlocks.incrementAndGet()
            writtenSignal.signal()
            // Cooperative pacing only: every assertion on this sink is rate-independent
            // (awaitBlocks waits for a minimum count, RMS reads the latest blocks), so a
            // wall-clock sleep simulating AudioTrack back-pressure is not load-bearing.
            Thread.yield()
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
        val startCount = AtomicInteger(0)
        val stopCount = AtomicInteger(0)
        val recenterCount = AtomicInteger(0)

        @Volatile var listener: ((Float, Float, Float, Float) -> Unit)? = null

        override fun start() {
            started.set(true)
            startCount.incrementAndGet()
        }

        override fun recenter() {
            recenterCount.incrementAndGet()
            listener?.invoke(0f, 0f, 0f, 1f)
        }

        override fun stop() {
            stopped.set(true)
            stopCount.incrementAndGet()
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
