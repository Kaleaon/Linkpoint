package app.linkpoint.core

import app.linkpoint.core.benchmark.BenchmarkReporter
import app.linkpoint.core.scene.AvatarBodyMesh
import app.linkpoint.core.scene.AvatarMotionPose
import app.linkpoint.core.scene.AvatarRig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM benchmark for [AvatarBodyMesh.skinFor] across deterministic posed avatar frames.
 */
class AvatarBodyMeshSkinningBenchmarkTest {

    @Test
    fun benchmarkAvatarBodyMeshSkinningAcrossPosedFrames() {
        val motions = AvatarMotionPose.entries
        val frameCount = 10
        val poses = List(frameCount) { idx ->
            val motion = motions[idx % motions.size]
            val phase = (idx * 0.17f) % 1.0f
            AvatarRig.computePose(1.8f, idx * 0.3f, motion, phase)
        }

        // Verify bind faces and skinned output sanity before timing.
        val sanityFaces = AvatarBodyMesh.skinFor(poses.first())
        assertEquals(4, sanityFaces.size)
        assertTrue(sanityFaces.all { it.vertexCount > 20 })

        // Warmup JIT
        repeat(5) {
            for (pose in poses) {
                val skinned = AvatarBodyMesh.skinFor(pose)
                assertEquals(4, skinned.size)
            }
        }

        val samples = 15
        val batchSamplesNs = LongArray(samples)
        var checksum = 0f

        for (s in 0 until samples) {
            val t0 = System.nanoTime()
            for (pose in poses) {
                val skinned = AvatarBodyMesh.skinFor(pose)
                checksum += skinned[0].positions[0]
            }
            batchSamplesNs[s] = System.nanoTime() - t0
        }

        assertTrue("Expected finite skinning checksum", checksum.isFinite())

        BenchmarkReporter.recordNanos(
            suite = "AvatarBodyMeshSkinningBenchmarkTest",
            metric = "skin_system_avatar_10_frames",
            samplesNanos = batchSamplesNs,
            unit = "ms",
        )
    }
}
