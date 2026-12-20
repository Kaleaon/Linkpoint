package app.linkpoint.viewer.world

import app.linkpoint.core.benchmark.BenchmarkReporter
import app.linkpoint.viewer.world.gles.GlesDrawItem
import app.linkpoint.viewer.world.gles.RetainedGlesDrawCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

/**
 * Opt-in wall-clock microbenchmark comparing tiered camera distance re-sorting against full
 * rebuilds in [RetainedGlesDrawCache].
 * Run explicitly via `./gradlew :app:benchmarkTest`.
 */
class RetainedGlesDrawCacheTieringBenchmarkTest {
    private fun translationMatrix(
        x: Float,
        y: Float = 0f,
        z: Float = 0f,
    ): FloatArray = floatArrayOf(
        1f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        x, y, z, 1f,
    )

    @Test
    fun microbenchmarkTieredResortReducesLatencyAcross1000And2500Objects() {
        for (objectCount in listOf(1000, 2500)) {
            val matrices =
                Array(objectCount) { idx ->
                    val angle = idx * 0.37f
                    val radius = 2f + (idx % 60) * 0.75f
                    translationMatrix(
                        x = cos(angle) * radius,
                        y = (idx % 15) * 0.5f,
                        z = sin(angle) * radius,
                    )
                }

            fun buildSceneItems(
                camX: Float,
                camY: Float,
                camZ: Float,
            ): List<GlesDrawItem<String>> {
                val out = ArrayList<GlesDrawItem<String>>(objectCount)
                for (idx in 0 until objectCount) {
                    val m = matrices[idx]
                    val dx = m[12] - camX
                    val dy = m[13] - camY
                    val dz = m[14] - camZ
                    val isTransparent = (idx % 5) == 0 // 20% transparent, 80% opaque
                    out +=
                        GlesDrawItem(
                            localId = idx.toLong() + 1L,
                            mesh = "mesh_$idx",
                            modelMatrix = m,
                            textureGlId = (idx % 64) + 1,
                            colorR = 1f,
                            colorG = 1f,
                            colorB = 1f,
                            colorA = if (isTransparent) 0.5f else 1f,
                            isTransparent = isTransparent,
                            distSq = dx * dx + dy * dy + dz * dz,
                        )
                }
                return out
            }

            val steps = 15 // 15 * 0.5 m = 7.5 m (< 8.0 m coarse radius)
            val baselineCache =
                RetainedGlesDrawCache<String>(
                    cameraCellMeters = 0.5f,
                    opaqueResortDistanceMeters = 0.5f,
                    fullRebuildDistanceMeters = 0.5f,
                )
            val tieredCache = RetainedGlesDrawCache<String>()

            // Warmup both caches.
            val _ = baselineCache.getOrRebuild(1L, true, 0f, 0f, 0f, false) { buildSceneItems(0f, 0f, 0f) }
            val _ = tieredCache.getOrRebuild(1L, true, 0f, 0f, 0f, false) { buildSceneItems(0f, 0f, 0f) }
            for (w in 1..5) {
                val x = w * 0.5f
                val _ = baselineCache.getOrRebuild(1L, true, x, 0f, 0f, false) { buildSceneItems(x, 0f, 0f) }
                val _ = tieredCache.getOrRebuild(1L, true, x, 0f, 0f, false) { buildSceneItems(x, 0f, 0f) }
            }

            // Reset caches for timed measurement.
            baselineCache.clear()
            tieredCache.clear()
            val _ = baselineCache.getOrRebuild(1L, true, 0f, 0f, 0f, false) { buildSceneItems(0f, 0f, 0f) }
            val _ = tieredCache.getOrRebuild(1L, true, 0f, 0f, 0f, false) { buildSceneItems(0f, 0f, 0f) }

            val baseRebuildsBefore = baselineCache.rebuildCount
            val tieredRebuildsBefore = tieredCache.rebuildCount

            val baselineStartNs = System.nanoTime()
            for (step in 1..steps) {
                val camX = step * 0.5f
                val _ = baselineCache.getOrRebuild(1L, true, camX, 0f, 0f, false) { buildSceneItems(camX, 0f, 0f) }
            }
            val baselineElapsedNs = System.nanoTime() - baselineStartNs

            val tieredStepNs = LongArray(steps)
            val tieredStartNs = System.nanoTime()
            val firstStepStart = System.nanoTime()
            var lastTieredBuckets =
                tieredCache.getOrRebuild(1L, true, 0.5f, 0f, 0f, false) {
                    error("Tiered cache must not rebuild on 0.5 m step")
                }
            tieredStepNs[0] = System.nanoTime() - firstStepStart
            for (step in 2..steps) {
                val camX = step * 0.5f
                val stepStart = System.nanoTime()
                lastTieredBuckets =
                    tieredCache.getOrRebuild(1L, true, camX, 0f, 0f, false) {
                        error("Tiered cache must not rebuild on 0.5 m step $step")
                    }
                tieredStepNs[step - 1] = System.nanoTime() - stepStart
            }
            val tieredElapsedNs = System.nanoTime() - tieredStartNs

            assertEquals(steps.toLong(), baselineCache.rebuildCount - baseRebuildsBefore)
            assertEquals(0L, tieredCache.rebuildCount - tieredRebuildsBefore)
            for (i in 1 until lastTieredBuckets.transparent.size) {
                assertTrue(lastTieredBuckets.transparent[i - 1].distSq >= lastTieredBuckets.transparent[i].distSq)
            }
            BenchmarkReporter.recordNanos(
                suite = "RetainedGlesDrawCacheTieringBenchmarkTest",
                metric = "tiered_resort_${objectCount}_objs",
                samplesNanos = tieredStepNs,
                unit = "ms",
            )
            assertTrue(
                "Expected tiered re-sort (${tieredElapsedNs}ns) to be faster than full rebuild (${baselineElapsedNs}ns) for $objectCount objects",
                tieredElapsedNs < baselineElapsedNs,
            )
        }
    }
}
