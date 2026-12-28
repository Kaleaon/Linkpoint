package app.linkpoint.viewer.world

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.media.MediaCodec
import android.media.MediaFormat
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.audio.BinauralHrtfMixer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ViewportVideoAudioTest {

    // -------------------------------------------------------------------------
    // StereoPcmRingBuffer tests
    // -------------------------------------------------------------------------

    @Test
    fun ringBufferHandlesWrapAroundAndPreservesStereoOrder() {
        val ring = StereoPcmRingBuffer(capacityFrames = 8, channelCount = 2)
        assertEquals(8, ring.capacityFrames)
        assertEquals(16, ring.capacitySamples)

        val first = ShortArray(12) { (it + 1).toShort() } // 6 stereo frames
        assertEquals(12, ring.offer(first))
        assertEquals(6, ring.availableFrames())

        val out1 = ShortArray(8) // drain 4 frames -> leaves 2 frames at indices 8..11
        assertEquals(8, ring.drain(out1))
        assertArrayEquals(shortArrayOf(1, 2, 3, 4, 5, 6, 7, 8), out1)

        val second = ShortArray(12) { (100 + it).toShort() } // 6 stereo frames -> wraps around!
        assertEquals(12, ring.offer(second))
        assertEquals(8, ring.availableFrames())
        assertEquals(0L, ring.droppedSamples)

        val out2 = ShortArray(16)
        assertEquals(16, ring.drain(out2))
        assertArrayEquals(
            shortArrayOf(9, 10, 11, 12, 100, 101, 102, 103, 104, 105, 106, 107, 108, 109, 110, 111),
            out2,
        )
        assertEquals(0, ring.availableSamples())
    }

    @Test
    fun ringBufferDropsExcessSamplesOnOverflowWithoutBlockingOrMisaligningChannels() {
        val ring = StereoPcmRingBuffer(capacityFrames = 4, channelCount = 2)
        val input = ShortArray(12) { i ->
            // Left channel = positive (10, 20, ...), Right channel = negative (-10, -20, ...)
            val frame = (i / 2) + 1
            if (i % 2 == 0) (frame * 10).toShort() else (-frame * 10).toShort()
        }

        // Only 4 frames (8 samples) fit; 2 frames (4 samples) must be dropped cleanly.
        val accepted = ring.offer(input)
        assertEquals(8, accepted)
        assertEquals(4L, ring.droppedSamples)
        assertEquals(2L, ring.droppedFrames)

        // Offering again while full drops all samples immediately without blocking.
        assertEquals(0, ring.offer(input))
        assertEquals(16L, ring.droppedSamples)

        val drained = ShortArray(8)
        assertEquals(8, ring.drain(drained))
        for (frame in 0 until 4) {
            assertTrue("Left channel must stay positive", drained[frame * 2] > 0)
            assertTrue("Right channel must stay negative", drained[frame * 2 + 1] < 0)
            assertEquals(-drained[frame * 2].toInt(), drained[frame * 2 + 1].toInt())
        }
    }

    // -------------------------------------------------------------------------
    // AudioFramePacer & VideoTimestampNormalizer tests
    // -------------------------------------------------------------------------

    @Test
    fun audioFramePacerPacesSilenceWhenTapIsIdleAndTransitionsToRealPcm() {
        val originNs = 10_000_000_000L
        val pacer = AudioFramePacer(
            sampleRateHz = BinauralHrtfMixer.SAMPLE_RATE_HZ,
            channelCount = 2,
            clockOriginNanos = originNs,
            minSilenceChunkFrames = 256,
        )
        val ring = StereoPcmRingBuffer(capacityFrames = 4096)
        val tap = ringAsTap(ring)
        val scratch = ShortArray(1024 * 2)

        // At t = 0, no frames are due yet.
        assertEquals(0, pacer.nextBlock(tap, nowNanos = originNs, dest = scratch))

        // At t = +10 ms (~441 frames), tap is empty -> emits 441 silent stereo frames.
        scratch.fill(777)
        val silentFrames = pacer.nextBlock(tap, nowNanos = originNs + 10_000_000L, dest = scratch)
        assertEquals(441, silentFrames)
        for (i in 0 until silentFrames * 2) {
            assertEquals("Expected zeroed silence sample at $i", 0.toShort(), scratch[i])
        }
        assertEquals(10_000L, pacer.nextPresentationTimeUs())

        // Now real 3D PCM arrives at t = +16 ms (256 frames of non-zero audio).
        val realBlock = ShortArray(256 * 2) { 1234 }
        val _ = ring.offer(realBlock)
        val realFrames = pacer.nextBlock(tap, nowNanos = originNs + 16_000_000L, dest = scratch)
        assertEquals(256, realFrames)
        assertEquals(1234.toShort(), scratch[0])
        assertEquals(1234.toShort(), scratch[511])
        assertEquals(697L, pacer.totalFramesFed)
    }

    @Test
    fun audioFramePacerPadsSilenceCatchUpAfterLongIdleGapBeforeResumedPcm() {
        val originNs = 5_000_000_000L
        val pacer = AudioFramePacer(
            sampleRateHz = BinauralHrtfMixer.SAMPLE_RATE_HZ,
            channelCount = 2,
            clockOriginNanos = originNs,
        )
        val ring = StereoPcmRingBuffer(capacityFrames = 4096)
        val tap = ringAsTap(ring)
        val scratch = ShortArray(2048 * 2)

        // Real sound arrives at t = +100 ms (4410 frames) after silence gap.
        val realBlock = ShortArray(256 * 2) { 555 }
        val _ = ring.offer(realBlock)

        // First call pads silence to catch up close to 100 ms, preserving real PCM for after the gap.
        val pad1 = pacer.nextBlock(tap, nowNanos = originNs + 100_000_000L, dest = scratch)
        assertTrue("Expected silence catch-up pad", pad1 > 0)
        assertEquals(0.toShort(), scratch[0])

        // Drain remaining catch-up pad until real PCM is emitted.
        var sawReal = false
        for (step in 0 until 8) {
            val n = pacer.nextBlock(tap, nowNanos = originNs + 100_000_000L, dest = scratch)
            if (n > 0 && scratch[0] == 555.toShort()) {
                sawReal = true
                break
            }
        }
        assertTrue("Expected real PCM to be delivered after catch-up silence", sawReal)
        // Real PCM must land within 25 ms of the 100 ms elapsed mark.
        val ptsUs = pacer.nextPresentationTimeUs()
        assertTrue("Expected audio PTS near 100ms, got ${ptsUs}us", ptsUs in 80_000L..115_000L)
    }

    @Test
    fun videoTimestampNormalizerAnchorsToSharedOriginAndStaysMonotonic() {
        val originNs = 50_000_000_000L // 50s uptime
        val normalizer = VideoTimestampNormalizer(clockOriginNanos = originNs)

        val t1 = normalizer.normalize(rawPtsUs = 50_016_000L, nowNanos = 50_016_000_000L)
        val t2 = normalizer.normalize(rawPtsUs = 50_049_000L, nowNanos = 50_049_000_000L)
        val t3 = normalizer.normalize(rawPtsUs = 50_049_000L, nowNanos = 50_050_000_000L) // duplicate timestamp

        assertEquals(16_000L, t1)
        assertEquals(49_000L, t2)
        assertEquals(49_001L, t3)
    }

    // -------------------------------------------------------------------------
    // ViewportVideoRecorder dual-track integration tests
    // -------------------------------------------------------------------------

    @Test
    fun dualTrackMuxerGatesStartUntilBothFormatsArriveAndFlushesEarlySamples() {
        val (context, provider) = setupFakeMediaStore()
        val destFile = File.createTempFile("linkpoint_dual_track_dst_", ".mp4")
        provider.openFileBehavior = {
            ParcelFileDescriptor.open(destFile, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE)
        }

        val clockNs = AtomicLong(1_000_000_000L)
        val videoEosSignaled = CountDownLatch(1)
        val audioFormatEmitted = CountDownLatch(1)
        val videoStep = AtomicInteger(0)
        val tempFile = File.createTempFile("linkpoint_dual_track_src_", ".mp4")
        val surface = FakeSurfaceHandle()
        val swapChain = FakeSwapChainHandle()
        val muxer = RecordingMuxerHandle(tempFile)
        val tapClosed = AtomicBoolean(false)

        val ring = StereoPcmRingBuffer(capacityFrames = 4096)
        val _ = ring.offer(ShortArray(256 * 2) { 321 })
        val tap = object : VideoAudioPcmTap {
            override val sampleRateHz: Int = BinauralHrtfMixer.SAMPLE_RATE_HZ
            override val channelCount: Int = 2
            override fun drainInterleavedPcm16(dest: ShortArray, offset: Int, maxSamples: Int): Int = ring.drain(dest, offset, maxSamples)

            override fun close() {
                tapClosed.set(true)
            }
        }

        val audioCodec = FakeAudioCodecHandle(
            onFormatChanged = { audioFormatEmitted.countDown() },
        )
        val videoCodec = FakeVideoCodecHandle(
            onSignalEos = { videoEosSignaled.countDown() },
            onDequeue = { info ->
                when (videoStep.getAndIncrement()) {
                    0 -> {
                        // Wait until audio has ALREADY emitted its format + an early sample!
                        assertTrue("Expected audio format first", audioFormatEmitted.await(5, TimeUnit.SECONDS))
                        // Muxer MUST NOT have started yet because video format hasn't arrived.
                        assertEquals("Muxer must wait for video format before starting", 0, muxer.startCalls.get())
                        MediaCodec.INFO_OUTPUT_FORMAT_CHANGED
                    }

                    1 -> {
                        info.set(0, 4, 1_016_000L, 0)
                        0
                    }

                    2 -> {
                        assertTrue("Expected stop() to signal video EOS", videoEosSignaled.await(5, TimeUnit.SECONDS))
                        info.set(0, 0, 1_050_000L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        1
                    }

                    else -> MediaCodec.INFO_TRY_AGAIN_LATER
                }
            },
        )

        val includeAudioSeen = AtomicBoolean(false)
        val worker = newTestWorker()
        val recorder = ViewportVideoRecorder(
            context = context,
            backend = object : VideoRecordingBackend {
                override fun createSession(
                    resolution: VideoResolution,
                    targetFps: Int,
                    cacheDir: File,
                    bitrateBps: Int,
                ): VideoEncoderSession = throw AssertionError("Expected 5-arg createSession")

                override fun createSession(
                    resolution: VideoResolution,
                    targetFps: Int,
                    cacheDir: File,
                    bitrateBps: Int,
                    includeAudio: Boolean,
                ): VideoEncoderSession {
                    includeAudioSeen.set(includeAudio)
                    return VideoEncoderSession(videoCodec, surface, swapChain, muxer, tempFile, audioCodec)
                }
            },
            worker = worker,
            freeDiskBytesProvider = { 1024L * 1024L * 1024L },
            audioTapProvider = VideoAudioPcmTapProvider { tap },
            clockNanos = { clockNs.get() },
        )

        try {
            assertTrue(recorder.start(VideoResolution.HD_720P, audioMode = VideoAudioMode.WORLD_AUDIO))
            assertTrue(includeAudioSeen.get())
            clockNs.addAndGet(30_000_000L)
            recorder.recordEncodedFrameForTest(clockNs.get())
            recorder.stop(VideoStopReason.USER_STOPPED)
            val _ = worker.submit {}.get(5, TimeUnit.SECONDS)

            assertEquals(2, muxer.tracksAdded.size)
            assertEquals(1, muxer.startCalls.get())
            assertTrue("Expected both audio and video samples muxed", muxer.samplesByTrack[0]?.isNotEmpty() == true)
            assertTrue("Expected both audio and video samples muxed", muxer.samplesByTrack[1]?.isNotEmpty() == true)
            assertEquals(1, videoCodec.stopCalls.get())
            assertEquals(1, videoCodec.releaseCalls.get())
            assertEquals(1, audioCodec.stopCalls.get())
            assertEquals(1, audioCodec.releaseCalls.get())
            assertTrue("Audio tap must be closed on release", tapClosed.get())
            assertEquals(1, muxer.stopCalls.get())
            assertEquals(1, muxer.releaseCalls.get())
            assertEquals(VideoRecordingState.IDLE, recorder.state.value.state)
            assertNotNull(recorder.state.value.lastSavedClip)
            assertNull(recorder.state.value.errorMessage)
        } finally {
            recorder.destroy()
            val _ = tempFile.delete()
            val _ = destFile.delete()
        }
    }

    @Test
    fun silentRegionWithZeroSoundSourcesPacesSilenceAndSavesWithoutHanging() {
        val (context, provider) = setupFakeMediaStore()
        val destFile = File.createTempFile("linkpoint_silent_region_dst_", ".mp4")
        provider.openFileBehavior = {
            ParcelFileDescriptor.open(destFile, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE)
        }

        val clockNs = AtomicLong(2_000_000_000L)
        val videoEosSignaled = CountDownLatch(1)
        val videoStep = AtomicInteger(0)
        val tempFile = File.createTempFile("linkpoint_silent_region_src_", ".mp4")
        val surface = FakeSurfaceHandle()
        val swapChain = FakeSwapChainHandle()
        val muxer = RecordingMuxerHandle(tempFile)
        val audioCodec = FakeAudioCodecHandle()
        val videoCodec = FakeVideoCodecHandle(
            onSignalEos = { videoEosSignaled.countDown() },
            onDequeue = { info ->
                when (videoStep.getAndIncrement()) {
                    0 -> MediaCodec.INFO_OUTPUT_FORMAT_CHANGED

                    1 -> {
                        // Advance clock by 20 ms while tap stays completely empty (0 active 3D sources).
                        clockNs.addAndGet(20_000_000L)
                        info.set(0, 4, 2_020_000L, 0)
                        0
                    }

                    2 -> {
                        assertTrue(videoEosSignaled.await(5, TimeUnit.SECONDS))
                        info.set(0, 0, 2_040_000L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        1
                    }

                    else -> MediaCodec.INFO_TRY_AGAIN_LATER
                }
            },
        )

        // Empty ring buffer simulates AndroidSoundBackend parked with activeSourceCount == 0.
        val emptyTap = ringAsTap(StereoPcmRingBuffer(capacityFrames = 1024))
        val worker = newTestWorker()
        val recorder = ViewportVideoRecorder(
            context = context,
            backend = object : VideoRecordingBackend {
                override fun createSession(
                    resolution: VideoResolution,
                    targetFps: Int,
                    cacheDir: File,
                    bitrateBps: Int,
                ): VideoEncoderSession = throw AssertionError("Expected 5-arg createSession")

                override fun createSession(
                    resolution: VideoResolution,
                    targetFps: Int,
                    cacheDir: File,
                    bitrateBps: Int,
                    includeAudio: Boolean,
                ): VideoEncoderSession = VideoEncoderSession(videoCodec, surface, swapChain, muxer, tempFile, audioCodec)
            },
            worker = worker,
            freeDiskBytesProvider = { 1024L * 1024L * 1024L },
            audioTapProvider = VideoAudioPcmTapProvider { emptyTap },
            clockNanos = { clockNs.get() },
        )

        try {
            assertTrue(recorder.start(VideoResolution.HD_720P, audioMode = VideoAudioMode.WORLD_AUDIO))
            // Advance clock by 20 ms while tap stays completely empty (0 active 3D sources).
            clockNs.addAndGet(20_000_000L)
            recorder.recordEncodedFrameForTest(clockNs.get())
            recorder.stop(VideoStopReason.USER_STOPPED)
            val _ = worker.submit {}.get(5, TimeUnit.SECONDS)

            assertEquals("Muxer must start cleanly in silence", 1, muxer.startCalls.get())
            assertEquals("Both video and audio tracks must be added", 2, muxer.tracksAdded.size)
            assertTrue("Silence PCM frames must be fed to audio codec", audioCodec.queuedNonEmptyInputBytes.get() > 0)
            assertTrue("Audio EOS must be queued on stop", audioCodec.eosInputQueued.get())
            assertEquals(VideoRecordingState.IDLE, recorder.state.value.state)
            assertNotNull(recorder.state.value.lastSavedClip)
        } finally {
            recorder.destroy()
            val _ = tempFile.delete()
            val _ = destFile.delete()
        }
    }

    @Test
    fun muteModeSkipsAudioEncoderAndTapAndProducesVideoOnlyClip() {
        val (context, provider) = setupFakeMediaStore()
        val destFile = File.createTempFile("linkpoint_mute_dst_", ".mp4")
        provider.openFileBehavior = {
            ParcelFileDescriptor.open(destFile, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE)
        }

        val eosSignaled = CountDownLatch(1)
        val step = AtomicInteger(0)
        val tempFile = File.createTempFile("linkpoint_mute_src_", ".mp4")
        val muxer = RecordingMuxerHandle(tempFile)
        val videoCodec = FakeVideoCodecHandle(
            onSignalEos = { eosSignaled.countDown() },
            onDequeue = { info ->
                when (step.getAndIncrement()) {
                    0 -> MediaCodec.INFO_OUTPUT_FORMAT_CHANGED

                    1 -> {
                        info.set(0, 4, 1_000L, 0)
                        0
                    }

                    2 -> {
                        assertTrue(eosSignaled.await(5, TimeUnit.SECONDS))
                        info.set(0, 0, 2_000L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        1
                    }

                    else -> MediaCodec.INFO_TRY_AGAIN_LATER
                }
            },
        )
        val includeAudioRequested = AtomicBoolean(true)
        val tapOpened = AtomicBoolean(false)
        val worker = newTestWorker()
        val recorder = ViewportVideoRecorder(
            context = context,
            backend = object : VideoRecordingBackend {
                override fun createSession(
                    resolution: VideoResolution,
                    targetFps: Int,
                    cacheDir: File,
                    bitrateBps: Int,
                ): VideoEncoderSession = throw AssertionError("Expected 5-arg createSession")

                override fun createSession(
                    resolution: VideoResolution,
                    targetFps: Int,
                    cacheDir: File,
                    bitrateBps: Int,
                    includeAudio: Boolean,
                ): VideoEncoderSession {
                    includeAudioRequested.set(includeAudio)
                    return VideoEncoderSession(videoCodec, FakeSurfaceHandle(), FakeSwapChainHandle(), muxer, tempFile, audioCodec = null)
                }
            },
            worker = worker,
            freeDiskBytesProvider = { 1024L * 1024L * 1024L },
            audioTapProvider = VideoAudioPcmTapProvider {
                tapOpened.set(true)
                ringAsTap(StereoPcmRingBuffer())
            },
        )

        try {
            assertTrue(recorder.start(VideoResolution.HD_720P, audioMode = VideoAudioMode.MUTE))
            assertFalse("Mute mode must not request audio encoder", includeAudioRequested.get())
            assertFalse("Mute mode must not open audio tap", tapOpened.get())
            recorder.recordEncodedFrameForTest(1_000_000_000L)
            recorder.stop(VideoStopReason.USER_STOPPED)
            val _ = worker.submit {}.get(5, TimeUnit.SECONDS)

            assertEquals(1, muxer.tracksAdded.size)
            assertEquals(1, muxer.startCalls.get())
            assertEquals(VideoRecordingState.IDLE, recorder.state.value.state)
            assertNotNull(recorder.state.value.lastSavedClip)
        } finally {
            recorder.destroy()
            val _ = tempFile.delete()
            val _ = destFile.delete()
        }
    }

    @Test
    fun aacEncoderInitFailureFallsBackToVideoOnlyWithoutAbortingRecording() {
        val (context, provider) = setupFakeMediaStore()
        val destFile = File.createTempFile("linkpoint_aac_fallback_dst_", ".mp4")
        provider.openFileBehavior = {
            ParcelFileDescriptor.open(destFile, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE)
        }

        val eosSignaled = CountDownLatch(1)
        val step = AtomicInteger(0)
        val tempFile = File.createTempFile("linkpoint_aac_fallback_src_", ".mp4")
        val muxer = RecordingMuxerHandle(tempFile)
        val videoCodec = FakeVideoCodecHandle(
            onSignalEos = { eosSignaled.countDown() },
            onDequeue = { info ->
                when (step.getAndIncrement()) {
                    0 -> MediaCodec.INFO_OUTPUT_FORMAT_CHANGED

                    1 -> {
                        info.set(0, 4, 1_000L, 0)
                        0
                    }

                    2 -> {
                        assertTrue(eosSignaled.await(5, TimeUnit.SECONDS))
                        info.set(0, 0, 2_000L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        1
                    }

                    else -> MediaCodec.INFO_TRY_AGAIN_LATER
                }
            },
        )
        val tapOpened = AtomicBoolean(false)
        val worker = newTestWorker()
        val recorder = ViewportVideoRecorder(
            context = context,
            backend = object : VideoRecordingBackend {
                override fun createSession(
                    resolution: VideoResolution,
                    targetFps: Int,
                    cacheDir: File,
                    bitrateBps: Int,
                ): VideoEncoderSession = throw AssertionError("Expected 5-arg createSession")

                override fun createSession(
                    resolution: VideoResolution,
                    targetFps: Int,
                    cacheDir: File,
                    bitrateBps: Int,
                    includeAudio: Boolean,
                ): VideoEncoderSession {
                    assertTrue(includeAudio)
                    // Simulate AAC encoder init failure -> audioCodec = null fallback.
                    return VideoEncoderSession(videoCodec, FakeSurfaceHandle(), FakeSwapChainHandle(), muxer, tempFile, audioCodec = null)
                }
            },
            worker = worker,
            freeDiskBytesProvider = { 1024L * 1024L * 1024L },
            audioTapProvider = VideoAudioPcmTapProvider {
                tapOpened.set(true)
                ringAsTap(StereoPcmRingBuffer())
            },
        )

        try {
            assertTrue(recorder.start(VideoResolution.HD_720P, audioMode = VideoAudioMode.WORLD_AUDIO))
            assertFalse("Tap should not stay open when AAC encoder failed", tapOpened.get())
            recorder.recordEncodedFrameForTest(1_000_000_000L)
            recorder.stop(VideoStopReason.USER_STOPPED)
            val _ = worker.submit {}.get(5, TimeUnit.SECONDS)

            assertEquals(1, muxer.tracksAdded.size)
            assertEquals(1, muxer.startCalls.get())
            assertEquals(VideoRecordingState.IDLE, recorder.state.value.state)
            assertNotNull(recorder.state.value.lastSavedClip)
            assertNull(recorder.state.value.errorMessage)
        } finally {
            recorder.destroy()
            val _ = tempFile.delete()
            val _ = destFile.delete()
        }
    }

    @Test
    fun combinedVideoAndAudioBytesTriggerMaxFileSizeAutoStopAndReleaseBothCodecs() {
        val (context, provider) = setupFakeMediaStore()
        val destFile = File.createTempFile("linkpoint_size_cap_dst_", ".mp4")
        provider.openFileBehavior = {
            ParcelFileDescriptor.open(destFile, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE)
        }

        val clockNs = AtomicLong(1_000_000_000L)
        val autoStopDispatched = CountDownLatch(1)
        val videoEosSignaled = CountDownLatch(1)
        val videoStep = AtomicInteger(0)
        val tempFile = File.createTempFile("linkpoint_size_cap_src_", ".mp4")
        val muxer = RecordingMuxerHandle(tempFile)
        val audioCodec = FakeAudioCodecHandle(outputSampleSize = 6)
        val videoCodec = FakeVideoCodecHandle(
            onSignalEos = { videoEosSignaled.countDown() },
            onDequeue = { info ->
                when (videoStep.getAndIncrement()) {
                    0 -> MediaCodec.INFO_OUTPUT_FORMAT_CHANGED

                    1 -> {
                        clockNs.addAndGet(20_000_000L)
                        info.set(0, 6, 1_020_000L, 0) // 6 video + 6 audio = 12 >= maxTempFileBytes (10)
                        0
                    }

                    2 -> {
                        assertTrue(videoEosSignaled.await(5, TimeUnit.SECONDS))
                        info.set(0, 0, 1_040_000L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        1
                    }

                    else -> MediaCodec.INFO_TRY_AGAIN_LATER
                }
            },
        )
        val worker = newTestWorker()
        lateinit var recorder: ViewportVideoRecorder
        recorder = ViewportVideoRecorder(
            context = context,
            backend = object : VideoRecordingBackend {
                override fun createSession(
                    resolution: VideoResolution,
                    targetFps: Int,
                    cacheDir: File,
                    bitrateBps: Int,
                ): VideoEncoderSession = throw AssertionError("Expected 5-arg createSession")

                override fun createSession(
                    resolution: VideoResolution,
                    targetFps: Int,
                    cacheDir: File,
                    bitrateBps: Int,
                    includeAudio: Boolean,
                ): VideoEncoderSession = VideoEncoderSession(
                    videoCodec,
                    FakeSurfaceHandle(),
                    FakeSwapChainHandle(),
                    muxer,
                    tempFile,
                    audioCodec,
                )
            },
            worker = worker,
            maxTempFileBytes = 10L,
            freeDiskBytesProvider = { 1024L * 1024L * 1024L },
            dispatchAutoStop = { action ->
                try {
                    action()
                } finally {
                    autoStopDispatched.countDown()
                }
            },
            audioTapProvider = VideoAudioPcmTapProvider { ringAsTap(StereoPcmRingBuffer()) },
            clockNanos = { clockNs.get() },
        )

        try {
            assertTrue(recorder.start(VideoResolution.HD_720P, audioMode = VideoAudioMode.WORLD_AUDIO))
            recorder.recordEncodedFrameForTest(clockNs.get())
            assertTrue("Expected MAX_FILE_SIZE_REACHED auto-stop", autoStopDispatched.await(5, TimeUnit.SECONDS))
            val _ = worker.submit {}.get(5, TimeUnit.SECONDS)

            assertEquals(VideoRecordingState.IDLE, recorder.state.value.state)
            assertEquals(VideoStopReason.MAX_FILE_SIZE_REACHED, recorder.state.value.lastStopReason)
            assertEquals(1, videoCodec.releaseCalls.get())
            assertEquals(1, audioCodec.releaseCalls.get())
        } finally {
            recorder.destroy()
            val _ = tempFile.delete()
            val _ = destFile.delete()
        }
    }

    // -------------------------------------------------------------------------
    // Test helpers & fakes
    // -------------------------------------------------------------------------

    private fun ringAsTap(ring: StereoPcmRingBuffer): VideoAudioPcmTap = object : VideoAudioPcmTap {
        override val sampleRateHz: Int = BinauralHrtfMixer.SAMPLE_RATE_HZ
        override val channelCount: Int = 2
        override fun drainInterleavedPcm16(dest: ShortArray, offset: Int, maxSamples: Int): Int = ring.drain(dest, offset, maxSamples)

        override fun close() {
            ring.clear()
        }
    }

    private fun newTestWorker() = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "LinkpointVideoAudioTest").apply { isDaemon = true }
    }

    private class FakeSurfaceHandle : VideoSurfaceHandle {
        val releaseCalls = AtomicInteger(0)
        override fun release() {
            val _ = releaseCalls.incrementAndGet()
        }
    }

    private class FakeSwapChainHandle : VideoSwapChainHandle {
        override val filamentSwapChain: com.google.android.filament.SwapChain? = null
        val destroyCalls = AtomicInteger(0)
        override fun destroy(flushAfter: Boolean) {
            val _ = destroyCalls.incrementAndGet()
        }
    }

    private class RecordingMuxerHandle(
        private val file: File,
    ) : VideoMuxerHandle {
        val tracksAdded = CopyOnWriteArrayList<MediaFormat>()
        val startCalls = AtomicInteger(0)
        val stopCalls = AtomicInteger(0)
        val releaseCalls = AtomicInteger(0)
        val samplesByTrack = mutableMapOf<Int, MutableList<Long>>()

        override fun addTrack(format: MediaFormat): Int {
            tracksAdded.add(format)
            val idx = tracksAdded.size - 1
            samplesByTrack[idx] = mutableListOf()
            return idx
        }

        override fun start() {
            val _ = startCalls.incrementAndGet()
        }

        override fun writeSampleData(
            trackIndex: Int,
            byteBuf: ByteBuffer,
            bufferInfo: MediaCodec.BufferInfo,
        ) {
            assertTrue("Muxer must be started before writeSampleData", startCalls.get() == 1)
            val bytes = ByteArray(bufferInfo.size)
            val dup = byteBuf.duplicate()
            dup.position(bufferInfo.offset)
            dup.limit(bufferInfo.offset + bufferInfo.size)
            dup.get(bytes)
            FileOutputStream(file, true).use { it.write(bytes) }
            samplesByTrack.getOrPut(trackIndex) { mutableListOf() }.add(bufferInfo.presentationTimeUs)
        }

        override fun stop() {
            val _ = stopCalls.incrementAndGet()
        }

        override fun release() {
            val _ = releaseCalls.incrementAndGet()
        }
    }

    private class FakeVideoCodecHandle(
        private val onDequeue: (MediaCodec.BufferInfo) -> Int,
        private val onSignalEos: () -> Unit = {},
    ) : VideoCodecHandle {
        val stopCalls = AtomicInteger(0)
        val releaseCalls = AtomicInteger(0)
        override val outputFormat: MediaFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 1280, 720)
        private val sampleBytes = byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55, 0x66)

        override fun dequeueOutputBuffer(bufferInfo: MediaCodec.BufferInfo, timeoutUs: Long): Int = onDequeue(bufferInfo)

        override fun getOutputBuffer(index: Int): ByteBuffer = ByteBuffer.wrap(sampleBytes.copyOf())

        override fun releaseOutputBuffer(index: Int, render: Boolean) = Unit

        override fun signalEndOfInputStream() {
            onSignalEos()
        }

        override fun stop() {
            val _ = stopCalls.incrementAndGet()
        }

        override fun release() {
            val _ = releaseCalls.incrementAndGet()
        }
    }

    private class FakeAudioCodecHandle(
        private val outputSampleSize: Int = 4,
        private val onFormatChanged: () -> Unit = {},
    ) : AudioCodecHandle {
        val stopCalls = AtomicInteger(0)
        val releaseCalls = AtomicInteger(0)
        val queuedNonEmptyInputBytes = AtomicInteger(0)
        val eosInputQueued = AtomicBoolean(false)

        private val inputBuf = ByteBuffer.allocate(8192).order(ByteOrder.LITTLE_ENDIAN)
        private val pendingOutputPts = ArrayDeque<Pair<Long, Boolean>>()
        private var formatEmitted = false
        private var eosOutputEmitted = false

        override val outputFormat: MediaFormat = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC,
            BinauralHrtfMixer.SAMPLE_RATE_HZ,
            2,
        )

        override fun dequeueInputBuffer(timeoutUs: Long): Int = if (eosInputQueued.get()) -1 else 0

        override fun getInputBuffer(index: Int): ByteBuffer = inputBuf

        override fun queueInputBuffer(
            index: Int,
            offset: Int,
            size: Int,
            presentationTimeUs: Long,
            flags: Int,
        ) {
            if (size > 0) {
                val _ = queuedNonEmptyInputBytes.addAndGet(size)
                pendingOutputPts.addLast(presentationTimeUs to false)
            }
            if ((flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                eosInputQueued.set(true)
                pendingOutputPts.addLast(presentationTimeUs to true)
            }
        }

        override fun dequeueOutputBuffer(bufferInfo: MediaCodec.BufferInfo, timeoutUs: Long): Int {
            if (eosOutputEmitted) return MediaCodec.INFO_TRY_AGAIN_LATER
            if (pendingOutputPts.isEmpty()) return MediaCodec.INFO_TRY_AGAIN_LATER
            if (!formatEmitted) {
                formatEmitted = true
                onFormatChanged()
                return MediaCodec.INFO_OUTPUT_FORMAT_CHANGED
            }
            val (ptsUs, isEos) = pendingOutputPts.removeFirst()
            if (isEos) {
                eosOutputEmitted = true
                bufferInfo.set(0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            } else {
                bufferInfo.set(0, outputSampleSize, ptsUs, 0)
            }
            return 0
        }

        override fun getOutputBuffer(index: Int): ByteBuffer = ByteBuffer.wrap(ByteArray(outputSampleSize) { 0x5A })

        override fun releaseOutputBuffer(index: Int, render: Boolean) = Unit

        override fun stop() {
            val _ = stopCalls.incrementAndGet()
        }

        override fun release() {
            val _ = releaseCalls.incrementAndGet()
        }
    }

    private class FakeMediaStoreProvider : ContentProvider() {
        var openFileBehavior: ((Uri) -> ParcelFileDescriptor?)? = null
        private var nextId = 100L

        override fun onCreate(): Boolean = true

        override fun insert(uri: Uri, values: ContentValues?): Uri = ContentUris.withAppendedId(uri, nextId++)

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? = openFileBehavior?.invoke(uri)

        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 1

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 1

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null

        override fun getType(uri: Uri): String = ViewportVideoMediaStore.MIME_VIDEO_MP4
    }

    private fun setupFakeMediaStore(): Pair<Context, FakeMediaStoreProvider> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val provider = Robolectric.setupContentProvider(FakeMediaStoreProvider::class.java, MediaStore.AUTHORITY)
        return context to provider
    }
}
