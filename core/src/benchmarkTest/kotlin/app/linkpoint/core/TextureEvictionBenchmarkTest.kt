package app.linkpoint.core

import app.linkpoint.core.benchmark.BenchmarkReporter
import app.linkpoint.core.image.TextureEviction
import app.linkpoint.core.image.TextureLruTracker
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class TextureEvictionBenchmarkTest {
    private fun id(n: Int) = UUID(0L, n.toLong())

    @Test
    fun benchmarkTrackerVsStatelessSelectVictims() {
        val budget = TextureEviction.DEFAULT_BUDGET_BYTES // 256 MiB
        val uploadsPerFrame = 8
        val measureFrames = 40
        val warmupFrames = 10

        data class BenchResult(
            val label: String,
            val metricName: String,
            val baselineUsPerUpload: Double,
            val trackerUsPerUpload: Double,
            val trackerFrameUsPerUpload: DoubleArray,
            val speedup: Double,
        )

        fun runCase(
            label: String,
            metricName: String,
            residentCount: Int,
            atCap: Boolean,
        ): BenchResult {
            val perTexBytes = if (atCap) {
                (budget / residentCount.toLong()).coerceAtLeast(1024L)
            } else {
                (budget / (residentCount.toLong() * 2L)).coerceAtLeast(1024L)
            }
            val totalUploads = measureFrames * uploadsPerFrame

            fun runBaseline(frames: Int): Long {
                val lastUsed = HashMap<UUID, Long>(residentCount * 2)
                val bytes = HashMap<UUID, Long>(residentCount * 2)
                val usedThisFrame = HashSet<UUID>()
                var frame = 0L
                var nextId = 1
                for (i in 0 until residentCount) {
                    if (i % 50 == 0) frame++
                    val uid = id(nextId++)
                    lastUsed[uid] = frame
                    bytes[uid] = perTexBytes
                }

                var sink = 0L
                val startNs = System.nanoTime()
                repeat(frames) {
                    usedThisFrame.clear()
                    frame++
                    repeat(uploadsPerFrame) {
                        val entries = lastUsed.keys.map { TextureEviction.Entry(it, bytes[it] ?: 0L, lastUsed[it] ?: 0L) }
                        val victims = TextureEviction.selectVictims(entries, perTexBytes, budget, usedThisFrame)
                        for (v in victims) {
                            val _ = lastUsed.remove(v)
                            val _ = bytes.remove(v)
                            sink++
                        }
                        if (atCap) {
                            val uid = id(nextId++)
                            lastUsed[uid] = frame
                            bytes[uid] = perTexBytes
                            usedThisFrame += uid
                        }
                    }
                }
                val elapsedNs = System.nanoTime() - startNs
                if (sink == Long.MIN_VALUE) println(sink)
                return elapsedNs
            }

            fun runTracker(frames: Int): Pair<Long, DoubleArray> {
                val tracker = TextureLruTracker()
                var nextId = 1
                for (i in 0 until residentCount) {
                    if (i % 50 == 0) tracker.beginFrame()
                    tracker.recordInsert(id(nextId++), perTexBytes, markUsedThisFrame = false)
                }

                var sink = 0L
                val frameUsPerUpload = DoubleArray(frames)
                var totalNs = 0L
                for (frameIdx in 0 until frames) {
                    val frameStartNs = System.nanoTime()
                    tracker.beginFrame()
                    repeat(uploadsPerFrame) {
                        tracker.evictFor(perTexBytes, budget) { sink++ }
                        if (atCap) {
                            tracker.recordInsert(id(nextId++), perTexBytes, markUsedThisFrame = true)
                        }
                    }
                    val frameNs = System.nanoTime() - frameStartNs
                    totalNs += frameNs
                    frameUsPerUpload[frameIdx] = frameNs.toDouble() / uploadsPerFrame / 1_000.0
                }
                if (sink == Long.MIN_VALUE) println(sink)
                return totalNs to frameUsPerUpload
            }

            // JIT warmup
            val _ = runBaseline(warmupFrames)
            val _ = runTracker(warmupFrames)

            val baselineNs = runBaseline(measureFrames)
            val (trackerNs, trackerFrameUsPerUpload) = runTracker(measureFrames)
            val baselineUs = baselineNs.toDouble() / totalUploads / 1_000.0
            val trackerUs = trackerNs.toDouble() / totalUploads / 1_000.0
            val speedup = baselineNs.toDouble() / trackerNs.coerceAtLeast(1L).toDouble()
            return BenchResult(label, metricName, baselineUs, trackerUs, trackerFrameUsPerUpload, speedup)
        }

        val results = listOf(
            runCase("T=500 under-budget", "tracker_t500_under_budget", residentCount = 500, atCap = false),
            runCase("T=500 at-256MiB-cap", "tracker_t500_at_cap", residentCount = 500, atCap = true),
            runCase("T=2000 under-budget", "tracker_t2000_under_budget", residentCount = 2_000, atCap = false),
            runCase("T=2000 at-256MiB-cap", "tracker_t2000_at_cap", residentCount = 2_000, atCap = true),
        )

        for (r in results) {
            BenchmarkReporter.recordSamples(
                suite = "TextureEvictionBenchmarkTest",
                metric = r.metricName,
                unit = "us/upload",
                samples = r.trackerFrameUsPerUpload,
            )
        }

        val t2000AtCap = results.first { it.label == "T=2000 at-256MiB-cap" }
        val t2000Under = results.first { it.label == "T=2000 under-budget" }
        assertTrue(
            "Expected >= 10x speedup at T=2000 at-cap, got ${t2000AtCap.speedup}x " +
                "(baseline=${t2000AtCap.baselineUsPerUpload} us, tracker=${t2000AtCap.trackerUsPerUpload} us)",
            t2000AtCap.speedup >= 10.0,
        )
        assertTrue(
            "Expected >= 10x speedup at T=2000 under-budget, got ${t2000Under.speedup}x " +
                "(baseline=${t2000Under.baselineUsPerUpload} us, tracker=${t2000Under.trackerUsPerUpload} us)",
            t2000Under.speedup >= 10.0,
        )
    }
}
