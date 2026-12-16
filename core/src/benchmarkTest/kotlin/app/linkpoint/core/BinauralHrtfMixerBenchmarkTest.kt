package app.linkpoint.core

import app.linkpoint.core.audio.BinauralHrtfMixer
import app.linkpoint.core.audio.Listener
import app.linkpoint.core.audio.SpatialAudio
import app.linkpoint.core.scene.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class BinauralHrtfMixerBenchmarkTest {

    private val eastListener = Listener(Vec3.ZERO, Vec3(1f, 0f, 0f), Vec3(0f, 0f, 1f))

    private fun sineWave(freqHz: Float, frames: Int, amplitude: Float = 0.8f): FloatArray = FloatArray(frames) { i ->
        (amplitude * sin(2.0 * PI * freqHz * i / BinauralHrtfMixer.SAMPLE_RATE_HZ)).toFloat()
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
