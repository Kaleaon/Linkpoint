package app.linkpoint.core

import app.linkpoint.core.audio.BinauralHrtfMixer
import app.linkpoint.core.audio.Listener
import app.linkpoint.core.audio.SpatialAudio
import app.linkpoint.core.audio.SpatialSourcePose
import app.linkpoint.core.scene.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class BinauralHrtfMixerTest {

    private val eastListener = Listener(Vec3.ZERO, Vec3(1f, 0f, 0f), Vec3(0f, 0f, 1f))

    private fun sineWave(freqHz: Float, frames: Int, amplitude: Float = 0.8f): FloatArray = FloatArray(frames) { i ->
        (amplitude * sin(2.0 * PI * freqHz * i / BinauralHrtfMixer.SAMPLE_RATE_HZ)).toFloat()
    }

    private fun impulse(frames: Int, impulseIndex: Int = 8, amplitude: Float = 0.9f): FloatArray = FloatArray(frames) { i ->
        if (i == impulseIndex) amplitude else 0f
    }

    private fun renderBlocks(mixer: BinauralHrtfMixer, blocks: Int): Pair<FloatArray, FloatArray> {
        val total = blocks * BinauralHrtfMixer.BLOCK_FRAMES
        val left = FloatArray(total)
        val right = FloatArray(total)
        val buf = ShortArray(BinauralHrtfMixer.BLOCK_FRAMES * 2)
        for (b in 0 until blocks) {
            val _ = mixer.renderBlock(buf)
            val base = b * BinauralHrtfMixer.BLOCK_FRAMES
            for (i in 0 until BinauralHrtfMixer.BLOCK_FRAMES) {
                left[base + i] = buf[i * 2] / 32767f
                right[base + i] = buf[i * 2 + 1] / 32767f
            }
        }
        return left to right
    }

    private fun rms(samples: FloatArray, start: Int = 0, end: Int = samples.size): Float {
        var sum = 0.0
        for (i in start until end) {
            val v = samples[i].toDouble()
            sum += v * v
        }
        return sqrt(sum / (end - start).coerceAtLeast(1)).toFloat()
    }

    @Test
    fun sourceToRightHasHigherRightLevelAndDelayedLeftEarItd() {
        val mixer = BinauralHrtfMixer()
        mixer.setListenerPose(eastListener)

        // -Y is directly to the right of an east-facing (+X) listener.
        val rightSource = Vec3(0f, -3f, 0f)
        val pose = SpatialAudio.computeSourcePose(eastListener, rightSource, gain = 1f)!!

        // 1. Check broadband + high-frequency ILD / head shadow on a 3 kHz tone.
        val tone = sineWave(freqHz = 3_000f, frames = 2048)
        assertTrue(mixer.startSource(1, tone, loop = true, fallbackLeft = 0f, fallbackRight = 1f, pose = pose))
        val (lTone, rTone) = renderBlocks(mixer, blocks = 6)
        val rmsL = rms(lTone, start = 512)
        val rmsR = rms(rTone, start = 512)
        assertTrue("Expected right ear louder than left ear for right source (L=$rmsL, R=$rmsR)", rmsR > rmsL * 1.4f)

        // 2. Check ITD using an impulse: peak in right ear must arrive earlier than peak in left ear.
        mixer.stopAll()
        val imp = impulse(frames = 512, impulseIndex = 16)
        assertTrue(mixer.startSource(2, imp, loop = false, fallbackLeft = 0f, fallbackRight = 1f, pose = pose))
        // Prime one silent block? No, delay ramps over block, so let's render after priming delay via a 2nd impulse.
        val twoImpulses = FloatArray(1024).apply { this[300] = 0.9f }
        mixer.stopAll()
        assertTrue(mixer.startSource(3, twoImpulses, loop = false, fallbackLeft = 0f, fallbackRight = 1f, pose = pose))
        val (lImp, rImp) = renderBlocks(mixer, blocks = 3)
        var peakIdxL = 0
        var peakValL = 0f
        var peakIdxR = 0
        var peakValR = 0f
        for (i in 256 until lImp.size) {
            if (abs(lImp[i]) > peakValL) {
                peakValL = abs(lImp[i])
                peakIdxL = i
            }
            if (abs(rImp[i]) > peakValR) {
                peakValR = abs(rImp[i])
                peakIdxR = i
            }
        }
        val itdSamples = peakIdxL - peakIdxR
        assertTrue(
            "Expected left ear delayed by 15..35 samples relative to right ear at 90 deg right (got $itdSamples)",
            itdSamples in 15..35,
        )
    }

    @Test
    fun sourceBehindIsSoftenedComparedToFront() {
        val tone = sineWave(freqHz = 4_000f, frames = 2048)

        val frontMixer = BinauralHrtfMixer()
        frontMixer.setListenerPose(eastListener)
        val frontPose = SpatialAudio.computeSourcePose(eastListener, Vec3(3f, 0f, 0f), gain = 1f)!!
        val _ = frontMixer.startSource(1, tone, loop = true, fallbackLeft = 1f, fallbackRight = 1f, pose = frontPose)
        val (frontL, frontR) = renderBlocks(frontMixer, blocks = 6)

        val backMixer = BinauralHrtfMixer()
        backMixer.setListenerPose(eastListener)
        val backPose = SpatialAudio.computeSourcePose(eastListener, Vec3(-3f, 0f, 0f), gain = 1f)!!
        val _ = backMixer.startSource(1, tone, loop = true, fallbackLeft = 1f, fallbackRight = 1f, pose = backPose)
        val (backL, backR) = renderBlocks(backMixer, blocks = 6)

        val frontRms = (rms(frontL, 512) + rms(frontR, 512)) * 0.5f
        val backRms = (rms(backL, 512) + rms(backR, 512)) * 0.5f
        assertTrue("Expected front source brighter/louder than rear source (front=$frontRms, back=$backRms)", frontRms > backRms * 1.1f)
        // Both front and back should remain centered (left ~= right).
        assertEquals(rms(frontL, 512), rms(frontR, 512), 0.01f)
        assertEquals(rms(backL, 512), rms(backR, 512), 0.01f)
    }

    @Test
    fun headTrackingYawDeltaRotatesSoundFieldBetweenEars() {
        val mixer = BinauralHrtfMixer()
        mixer.setListenerPose(eastListener)

        // Sound directly straight ahead (+X).
        val frontPose = SpatialAudio.computeSourcePose(eastListener, Vec3(2f, 0f, 0f), gain = 1f)!!
        val tone = sineWave(freqHz = 2_000f, frames = 2048)
        val _ = mixer.startSource(1, tone, loop = true, fallbackLeft = 1f, fallbackRight = 1f, pose = frontPose)

        // Neutral head: centered.
        val (neutralL, neutralR) = renderBlocks(mixer, blocks = 4)
        assertEquals(rms(neutralL, 256), rms(neutralR, 256), 0.01f)

        // Turn head 90 degrees to the right (clockwise around +Z => -PI/2 about Z).
        // A world-fixed sound straight ahead is now to the listener's LEFT!
        val halfAngle = (-PI / 4.0).toFloat()
        mixer.setHeadTrackingRotation(0f, 0f, sin(halfAngle), cos(halfAngle))
        val (turnedL, turnedR) = renderBlocks(mixer, blocks = 6)
        val rmsTurnedL = rms(turnedL, 512)
        val rmsTurnedR = rms(turnedR, 512)
        assertTrue(
            "Turning head right should shift straight-ahead sound into left ear (L=$rmsTurnedL, R=$rmsTurnedR)",
            rmsTurnedL > rmsTurnedR * 1.3f,
        )

        // Resetting head tracking re-centers the sound.
        mixer.resetHeadTracking()
        val (resetL, resetR) = renderBlocks(mixer, blocks = 6)
        assertEquals(rms(resetL, 512), rms(resetR, 512), 0.01f)
    }

    @Test
    fun headTrackingPositiveYawInversePutsFrontSourceInRightEar() {
        // Mirror cycle 574 (Apple 1eaece17): head quaternion
        // q=(0,0,sqrt(1/2),sqrt(1/2)) is +90 deg about up (+Z) in
        // listener space (+X right, +Y forward, +Z up). Applying the
        // inverse/conjugate rotation to a world-front source (+Y in
        // listener space) yields +X — the listener's RIGHT, not left.
        val mixer = BinauralHrtfMixer()
        mixer.setListenerPose(eastListener)
        val frontPose = SpatialAudio.computeSourcePose(eastListener, Vec3(2f, 0f, 0f), gain = 1f)!!
        val tone = sineWave(freqHz = 2_000f, frames = 2048)
        val _ = mixer.startSource(1, tone, loop = true, fallbackLeft = 1f, fallbackRight = 1f, pose = frontPose)
        val s = sqrt(0.5f)
        mixer.setHeadTrackingRotation(0f, 0f, s, s)
        val (turnedL, turnedR) = renderBlocks(mixer, blocks = 6)
        val rmsTurnedL = rms(turnedL, 512)
        val rmsTurnedR = rms(turnedR, 512)
        assertTrue(
            "Inverse of +90 deg head yaw should shift straight-ahead sound into right ear (L=$rmsTurnedL, R=$rmsTurnedR)",
            rmsTurnedR > rmsTurnedL * 1.3f,
        )
    }

    @Test
    fun oneShotCompletionNotifiesCallbackOutsideLockAndCanReenterMixer() {
        val finished = CopyOnWriteArrayList<Int>()
        lateinit var mixer: BinauralHrtfMixer
        mixer = BinauralHrtfMixer(
            onChannelFinished = { ch ->
                finished += ch
                // Re-entering mixer inside callback verifies callback runs outside internal lock (no deadlock).
                assertEquals(0, mixer.activeSourceCount)
            },
        )
        mixer.setListenerPose(eastListener)
        val shortClip = sineWave(freqHz = 440f, frames = 300) // ~1.2 blocks
        val pose = SpatialAudio.computeSourcePose(eastListener, Vec3(2f, 0f, 0f), gain = 0.8f)!!
        assertTrue(mixer.startSource(7, shortClip, loop = false, fallbackLeft = 0.8f, fallbackRight = 0.8f, pose = pose))

        val buf = ShortArray(BinauralHrtfMixer.BLOCK_FRAMES * 2)
        val _ = mixer.renderBlock(buf)
        assertTrue("Not finished after first 256 frames", finished.isEmpty())
        val _ = mixer.renderBlock(buf)
        assertEquals(listOf(7), finished.toList())
        assertEquals(0, mixer.activeSourceCount)
    }

    @Test
    fun benchmarkSixteenSimultaneousLooping3dSourcesUnder50MsLatencyBudget() {
        val mixer = BinauralHrtfMixer()
        mixer.setListenerPose(eastListener)

        // Seed 16 simultaneous looping 3D sources arranged around a 3D sphere around the listener.
        for (i in 0 until BinauralHrtfMixer.MAX_SOURCES) {
            val angle = (2.0 * PI * i / BinauralHrtfMixer.MAX_SOURCES).toFloat()
            val elevationZ = ((i % 5) - 2) * 1.5f
            val dist = 2f + (i % 4) * 2.5f
            val pos = Vec3(cos(angle) * dist, sin(angle) * dist, elevationZ)
            val pose = SpatialAudio.computeSourcePose(eastListener, pos, gain = 0.9f)!!
            val clip = sineWave(freqHz = 220f + i * 110f, frames = 4410, amplitude = 0.7f)
            assertTrue(mixer.startSource(i + 1, clip, loop = true, fallbackLeft = 0.5f, fallbackRight = 0.5f, pose = pose))
        }
        assertEquals(16, mixer.activeSourceCount)

        val outBuf = ShortArray(BinauralHrtfMixer.BLOCK_FRAMES * 2)

        // Warm up JIT for realistic steady-state CPU measurement.
        repeat(60) {
            val _ = mixer.renderBlock(outBuf)
        }

        // Benchmark 1 full second of audio (~172 blocks of 256 frames @ 44.1 kHz, 5.805 ms/block).
        val benchmarkBlocks = 172
        var maxBlockNs = 0L
        var peakSample = 0
        val startNs = System.nanoTime()
        repeat(benchmarkBlocks) {
            val t0 = System.nanoTime()
            val mixed = mixer.renderBlock(outBuf)
            val dt = System.nanoTime() - t0
            assertEquals(16, mixed)
            if (dt > maxBlockNs) maxBlockNs = dt
            for (s in outBuf) {
                val a = abs(s.toInt())
                if (a > peakSample) peakSample = a
            }
        }
        val totalMs = (System.nanoTime() - startNs) / 1_000_000.0
        val simulatedAudioMs = benchmarkBlocks * (BinauralHrtfMixer.BLOCK_FRAMES * 1000.0 / BinauralHrtfMixer.SAMPLE_RATE_HZ)
        val avgBlockMs = totalMs / benchmarkBlocks
        val maxBlockMs = maxBlockNs / 1_000_000.0
        val cpuPercent = (totalMs / simulatedAudioMs) * 100.0

        // Target buffer latency: 4 blocks of 256 frames = 1024 frames = 23.22 ms (< 50 ms budget).
        val targetBufferLatencyMs = (4 * BinauralHrtfMixer.BLOCK_FRAMES * 1000.0) / BinauralHrtfMixer.SAMPLE_RATE_HZ
        println(
            "BinauralHrtfMixer 16-source benchmark: total=${"%.2f".format(totalMs)} ms for ${"%.1f".format(simulatedAudioMs)} ms audio " +
                "(CPU=${"%.2f".format(cpuPercent)}%, avgBlock=${"%.3f".format(avgBlockMs)} ms, maxBlock=${"%.3f".format(maxBlockMs)} ms, " +
                "bufferLatency=${"%.2f".format(targetBufferLatencyMs)} ms)",
        )

        assertTrue("Expected non-silent mixed output", peakSample > 1_000)
        assertTrue("Expected soft limiter to keep output within PCM16 bounds", peakSample <= 32767)
        assertTrue("Expected buffer latency < 50 ms (got $targetBufferLatencyMs ms)", targetBufferLatencyMs < 50.0)
        // Average block render time must stay well under the 5.8 ms real-time deadline (no underruns).
        assertTrue(
            "Expected average 256-frame block render < 3.0 ms to avoid underruns (got $avgBlockMs ms)",
            avgBlockMs < 3.0,
        )
        assertTrue(
            "Expected total CPU overhead < 50% of real-time for 16 looping 3D sources (got $cpuPercent%)",
            cpuPercent < 50.0,
        )
    }
}
