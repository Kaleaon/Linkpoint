package app.linkpoint.core

import app.linkpoint.core.benchmark.BenchmarkReporter
import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.FrustumCuller
import app.linkpoint.core.scene.Vec3
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

/**
 * Pure-JVM benchmark for [FrustumCuller.fromCamera], [FrustumCuller.intersectsSphere],
 * and [FrustumCuller.intersectsAabb] across deterministic batches of scene bounds.
 */
class FrustumCullerBenchmarkTest {

    @Test
    fun benchmarkFrustumCullerBuildAndBatchIntersection() {
        val poseCount = 16
        val poses = List(poseCount) { idx ->
            val angle = (idx * 2.0 * Math.PI / poseCount).toFloat()
            val eye = Vec3(128f + cos(angle) * 20f, 128f + sin(angle) * 20f, 28f)
            val center = Vec3(eye.x + cos(angle) * 32f, eye.y + sin(angle) * 32f, 24f)
            CameraPose(eye = eye, center = center, up = Vec3(0f, 0f, 1f), fovYDegrees = 60f)
        }

        val objectCount = 4_000
        val sphereX = FloatArray(objectCount)
        val sphereY = FloatArray(objectCount)
        val sphereZ = FloatArray(objectCount)
        val sphereR = FloatArray(objectCount)
        val aabbMinX = FloatArray(objectCount)
        val aabbMinY = FloatArray(objectCount)
        val aabbMinZ = FloatArray(objectCount)
        val aabbMaxX = FloatArray(objectCount)
        val aabbMaxY = FloatArray(objectCount)
        val aabbMaxZ = FloatArray(objectCount)

        // Deterministic spread across a 256x256x80 region so ~25-40% are inside the frustum.
        for (i in 0 until objectCount) {
            val x = ((i * 73) % 256).toFloat() + 0.5f
            val y = ((i * 137) % 256).toFloat() + 0.5f
            val z = ((i * 29) % 80).toFloat() + 2f
            val r = 0.5f + (i % 7) * 0.45f
            sphereX[i] = x
            sphereY[i] = y
            sphereZ[i] = z
            sphereR[i] = r
            aabbMinX[i] = x - r
            aabbMinY[i] = y - r
            aabbMinZ[i] = z - r
            aabbMaxX[i] = x + r
            aabbMaxY[i] = y + r
            aabbMaxZ[i] = z + r
        }

        val culler = FrustumCuller.fromCamera(poses.first(), aspect = 16f / 9f, near = 0.1f, far = 256f)

        // Warmup JIT
        repeat(8) {
            var vis = 0
            for (i in 0 until objectCount) {
                if (culler.intersectsSphere(sphereX[i], sphereY[i], sphereZ[i], sphereR[i])) vis++
                if (culler.intersectsAabb(
                        aabbMinX[i],
                        aabbMinY[i],
                        aabbMinZ[i],
                        aabbMaxX[i],
                        aabbMaxY[i],
                        aabbMaxZ[i],
                    )
                ) {
                    vis++
                }
            }
            assertTrue(vis > 0)
            repeat(500) { idx ->
                val _ = FrustumCuller.fromCamera(poses[idx % poseCount], aspect = 16f / 9f, near = 0.1f, far = 256f)
            }
        }

        // 40 samples so the reporter's nearest-rank p95 is the 38th sample, not the max
        // (at 15 samples p95 == max, so one scheduler/GC pause hard-fails the gate).
        // Each intersection sample repeats the 4,000-bound pass and is divided back down,
        // keeping the reported unit "ms per 4,000 bounds" comparable to the baseline
        // median while making a single pause a small fraction of a multi-ms sample
        // instead of 25-50x a ~50-135 us single pass.
        val samples = 40
        val intersectionPassesPerSample = 20
        val cameraBuildsPerSample = 2_000
        val buildSamplesNs = LongArray(samples)
        val sphereSamplesNs = LongArray(samples)
        val aabbSamplesNs = LongArray(samples)
        var visibleSpheresTotal = 0
        var visibleAabbsTotal = 0

        for (s in 0 until samples) {
            val t0 = System.nanoTime()
            var built = culler
            for (k in 0 until cameraBuildsPerSample) {
                built = FrustumCuller.fromCamera(poses[k % poseCount], aspect = 16f / 9f, near = 0.1f, far = 256f)
            }
            buildSamplesNs[s] = System.nanoTime() - t0

            val activeCuller = FrustumCuller.fromCamera(poses[s % poseCount], aspect = 16f / 9f, near = 0.1f, far = 256f)

            val t1 = System.nanoTime()
            var visS = 0
            repeat(intersectionPassesPerSample) {
                for (i in 0 until objectCount) {
                    if (activeCuller.intersectsSphere(sphereX[i], sphereY[i], sphereZ[i], sphereR[i])) visS++
                }
            }
            sphereSamplesNs[s] = (System.nanoTime() - t1) / intersectionPassesPerSample
            visibleSpheresTotal += visS

            val t2 = System.nanoTime()
            var visA = 0
            repeat(intersectionPassesPerSample) {
                for (i in 0 until objectCount) {
                    if (activeCuller.intersectsAabb(
                            aabbMinX[i],
                            aabbMinY[i],
                            aabbMinZ[i],
                            aabbMaxX[i],
                            aabbMaxY[i],
                            aabbMaxZ[i],
                        )
                    ) {
                        visA++
                    }
                }
            }
            aabbSamplesNs[s] = (System.nanoTime() - t2) / intersectionPassesPerSample
            visibleAabbsTotal += visA

            // Keep `built` live so JIT cannot eliminate the fromCamera loop.
            if (built.intersectsSphere(128f, 128f, 25f, 1f)) visibleSpheresTotal++
        }

        assertTrue("Expected visible spheres across samples", visibleSpheresTotal > 0)
        assertTrue("Expected visible AABBs across samples", visibleAabbsTotal > 0)

        BenchmarkReporter.recordNanos(
            suite = "FrustumCullerBenchmarkTest",
            metric = "from_camera_2000_builds",
            samplesNanos = buildSamplesNs,
            unit = "ms",
        )
        BenchmarkReporter.recordNanos(
            suite = "FrustumCullerBenchmarkTest",
            metric = "intersects_sphere_4000_bounds",
            samplesNanos = sphereSamplesNs,
            unit = "ms",
        )
        BenchmarkReporter.recordNanos(
            suite = "FrustumCullerBenchmarkTest",
            metric = "intersects_aabb_4000_bounds",
            samplesNanos = aabbSamplesNs,
            unit = "ms",
        )
    }
}
