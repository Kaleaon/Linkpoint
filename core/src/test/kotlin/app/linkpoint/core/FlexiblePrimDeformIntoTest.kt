package app.linkpoint.core

import app.linkpoint.core.scene.FlexibleParams
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.PrimVolume
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.computeSmoothNormals
import app.linkpoint.core.scene.computeSmoothNormalsInto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.management.ManagementFactory

class FlexiblePrimDeformIntoTest {

    @Test
    fun `deformFaceInto produces bit-for-bit identical positions and normals to deformFace`() {
        val prims = listOf(
            PrimVolume.build(PrimParams()).faces,
            PrimVolume.build(PrimParams(profileCurve = 0x01, pathCurve = 16)).faces,
            PrimVolume.build(PrimParams(profileCurve = 0x05, pathCurve = 32)).faces,
        )
        val paramSets = listOf(
            FlexibleParams(softness = 0, gravity = 0.3f, drag = 2.0f, wind = 0.0f, tension = 1.0f, force = Vec3.ZERO),
            FlexibleParams(softness = 2, gravity = 1.2f, drag = 1.5f, wind = 2.5f, tension = 0.8f, force = Vec3(0.4f, -0.3f, 0.2f)),
            FlexibleParams(softness = 3, gravity = -0.5f, drag = 0.5f, wind = 4.0f, tension = 0.25f, force = Vec3(-1.0f, 0.75f, -0.5f)),
        )
        val times = floatArrayOf(0f, 0.37f, 1.85f, 12.42f)

        // Intentionally use oversized scratch buffers filled with sentinel garbage to verify bounds handling.
        val maxVerts = prims.flatten().maxOf { it.vertexCount }
        val scratchPos = FloatArray((maxVerts + 17) * 3) { Float.NaN }
        val scratchNrm = FloatArray((maxVerts + 23) * 3) { 999f }

        for (faces in prims) {
            for (flex in paramSets) {
                for (t in times) {
                    for (face in faces) {
                        val expected = flex.deformFace(face, t)
                        val written = flex.deformFaceInto(face, t, scratchPos, scratchNrm)
                        assertEquals(face.vertexCount, written)
                        val floatCount = written * 3
                        for (i in 0 until floatCount) {
                            assertEquals(
                                "Position mismatch at float $i for flex=$flex t=$t",
                                expected.positions[i].toRawBits(),
                                scratchPos[i].toRawBits(),
                            )
                            assertEquals(
                                "Normal mismatch at float $i for flex=$flex t=$t",
                                expected.normals[i].toRawBits(),
                                scratchNrm[i].toRawBits(),
                            )
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `computeSmoothNormalsInto matches computeSmoothNormals bit-for-bit with and without fallbacks`() {
        // Includes a valid triangle and a degenerate zero-area triangle to exercise fallback paths.
        val positions = floatArrayOf(
            0f, 0f, 0f,
            1f, 0f, 0f,
            0f, 1f, 0f,
            2f, 2f, 2f,
            2f, 2f, 2f,
            2f, 2f, 2f,
        )
        val indices = intArrayOf(0, 1, 2, 3, 4, 5)
        val fallbackNormals = floatArrayOf(
            0f, 0f, 1f,
            0f, 0f, 1f,
            0f, 0f, 1f,
            0.3f, 0.4f, 0.5f,
            -0.2f, 0.8f, 0.1f,
            0f, 0f, 0f,
        )

        val expectedNoFb = computeSmoothNormals(positions, indices)
        val outNoFb = FloatArray(positions.size + 12) { -42f }
        computeSmoothNormalsInto(positions, indices, outNoFb, vertexCount = positions.size / 3)
        for (i in expectedNoFb.indices) {
            assertEquals(expectedNoFb[i].toRawBits(), outNoFb[i].toRawBits())
        }

        val expectedWithFb = computeSmoothNormals(positions, indices, fallbackNormals = fallbackNormals)
        val outWithFb = FloatArray(positions.size + 12) { 77f }
        computeSmoothNormalsInto(
            positions = positions,
            indices = indices,
            outNormals = outWithFb,
            vertexCount = positions.size / 3,
            fallbackNormals = fallbackNormals,
        )
        for (i in expectedWithFb.indices) {
            assertEquals(expectedWithFb[i].toRawBits(), outWithFb[i].toRawBits())
        }
    }

    @Test
    fun `deformFaceInto handles empty face and allocates zero heap bytes in steady state`() {
        val emptyFace = MeshFace(
            faceIndex = 0,
            positions = FloatArray(0),
            normals = FloatArray(0),
            uvs = FloatArray(0),
            indices = IntArray(0),
        )
        val flex = FlexibleParams(softness = 2, gravity = 0.5f, drag = 1.5f, wind = 1.8f, tension = 1.0f)
        assertEquals(0, flex.deformFaceInto(emptyFace, 1.0f, FloatArray(0), FloatArray(0)))

        val face = PrimVolume.build(PrimParams()).faces.first()
        val scratchPos = FloatArray(face.vertexCount * 3)
        val scratchNrm = FloatArray(face.vertexCount * 3)

        // Warm up JIT past tier-3/4 thresholds so one-time compilation/profiling hooks don't skew measurement.
        for (i in 0 until 2000) {
            val _ = flex.deformFaceInto(face, i * 0.016f, scratchPos, scratchNrm)
        }

        val bean = ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean ?: return
        if (!bean.isThreadAllocatedMemorySupported) return
        val tid = Thread.currentThread().threadId()
        // Warm up ThreadMXBean probe and measure self-allocation overhead.
        bean.getThreadAllocatedBytes(tid)
        val probeA = bean.getThreadAllocatedBytes(tid)
        val probeB = bean.getThreadAllocatedBytes(tid)
        val overhead = (probeB - probeA).coerceAtLeast(0L)
        val before = bean.getThreadAllocatedBytes(tid)
        var acc = 0f
        for (i in 0 until 500) {
            val _ = flex.deformFaceInto(face, i * 0.016f, scratchPos, scratchNrm)
            acc += scratchPos[0] + scratchNrm[2]
        }
        val allocated = (bean.getThreadAllocatedBytes(tid) - before - overhead).coerceAtLeast(0L)
        assertTrue("Expected non-NaN checksum, got $acc", acc.isFinite())
        assertEquals("Steady-state deformFaceInto must perform zero heap allocations", 0L, allocated)
    }
}
