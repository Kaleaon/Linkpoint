package app.linkpoint.core

import app.linkpoint.core.scene.FlexibleParams
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.PrimVolume
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.computeSmoothNormals
import app.linkpoint.core.scene.computeSmoothNormalsInto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.management.ManagementFactory
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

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
        val rotations = listOf(
            Quat.IDENTITY,
            Quat(1f, 0f, 0f, 0f), // 180° around X
            Quat(0f, sin(PI.toFloat() / 4f), 0f, cos(PI.toFloat() / 4f)), // 90° around Y
            Quat.aroundZ(1.1f),
        )

        // Intentionally use oversized scratch buffers filled with sentinel garbage to verify bounds handling.
        val maxVerts = prims.flatten().maxOf { it.vertexCount }
        val scratchPos = FloatArray((maxVerts + 17) * 3) { Float.NaN }
        val scratchNrm = FloatArray((maxVerts + 23) * 3) { 999f }

        for (faces in prims) {
            for (flex in paramSets) {
                for (t in times) {
                    for (rot in rotations) {
                        for (face in faces) {
                            val expected = flex.deformFace(face, t, worldRot = rot)
                            val written = flex.deformFaceInto(face, t, scratchPos, scratchNrm, worldRot = rot)
                            assertEquals(face.vertexCount, written)
                            val floatCount = written * 3
                            for (i in 0 until floatCount) {
                                assertEquals(
                                    "Position mismatch at float $i for flex=$flex t=$t rot=$rot",
                                    expected.positions[i].toRawBits(),
                                    scratchPos[i].toRawBits(),
                                )
                                assertEquals(
                                    "Normal mismatch at float $i for flex=$flex t=$t rot=$rot",
                                    expected.normals[i].toRawBits(),
                                    scratchNrm[i].toRawBits(),
                                )
                            }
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

        val bean = ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean ?: return
        if (!bean.isThreadAllocatedMemorySupported) return
        if (!bean.isThreadAllocatedMemoryEnabled) {
            bean.isThreadAllocatedMemoryEnabled = true
        }

        val face = PrimVolume.build(PrimParams()).faces.first()
        val scratchPos = FloatArray(face.vertexCount * 3)
        val scratchNrm = FloatArray(face.vertexCount * 3)
        val nonIdentityRot = Quat(0.25f, -0.5f, 0.4f, 0.728011f).normalized()

        // Warm up JIT past tier-3/4 thresholds so one-time compilation/profiling hooks don't skew measurement.
        for (i in 0 until 10_000) {
            val _ = flex.deformFaceInto(face, i * 0.016f, scratchPos, scratchNrm, worldRot = nonIdentityRot)
        }

        val tid = Thread.currentThread().threadId()
        // Warm up ThreadMXBean probe and calibrate self-allocation overhead across consecutive samples.
        var probeOverhead = Long.MAX_VALUE
        var probePrev = bean.getThreadAllocatedBytes(tid)
        repeat(16) {
            val probeNext = bean.getThreadAllocatedBytes(tid)
            val delta = (probeNext - probePrev).coerceAtLeast(0L)
            if (delta < probeOverhead) {
                probeOverhead = delta
            }
            probePrev = probeNext
        }

        val windowCount = 5
        val iterationsPerWindow = 500
        val windowDeltas = LongArray(windowCount)
        var acc = 0f
        for (w in 0 until windowCount) {
            val baseTick = w * iterationsPerWindow
            val before = bean.getThreadAllocatedBytes(tid)
            for (i in 0 until iterationsPerWindow) {
                val _ = flex.deformFaceInto(
                    face,
                    (baseTick + i) * 0.016f,
                    scratchPos,
                    scratchNrm,
                    worldRot = nonIdentityRot,
                )
                acc += scratchPos[0] + scratchNrm[2]
            }
            val after = bean.getThreadAllocatedBytes(tid)
            windowDeltas[w] = (after - before - probeOverhead).coerceAtLeast(0L)
        }
        assertTrue("Expected non-NaN checksum, got $acc", acc.isFinite())
        val minAllocated = windowDeltas.min()
        assertEquals(
            "Steady-state deformFaceInto must perform zero heap allocations " +
                "(min=$minAllocated, windows=${windowDeltas.contentToString()}, probeOverhead=$probeOverhead)",
            0L,
            minAllocated,
        )
    }

    private fun makeSpineTestFace(): MeshFace = MeshFace(
        faceIndex = 0,
        // Vertex 0: anchored base at z=-0.5, Vertex 1: free tip at z=+0.5, Vertex 2: side vertex at tip
        positions = floatArrayOf(
            0f, 0f, -0.5f,
            0f, 0f, 0.5f,
            0.1f, 0f, 0.5f,
        ),
        normals = floatArrayOf(
            0f, 1f, 0f,
            0f, 1f, 0f,
            0f, 1f, 0f,
        ),
        uvs = floatArrayOf(0f, 0f, 0f, 1f, 1f, 1f),
        indices = intArrayOf(0, 1, 2),
    )

    @Test
    fun `inverted prim rotated 180 degrees around X droops toward world minus Z`() {
        val face = makeSpineTestFace()
        val flex = FlexibleParams(softness = 2, gravity = 1.5f, drag = 1.0f, wind = 0f, tension = 1.0f)
        val rot180X = Quat(1f, 0f, 0f, 0f)

        val deformed = flex.deformFace(face, timeSeconds = 0f, worldRot = rot180X)
        // Base vertex at z=-0.5 must stay anchored.
        assertEquals(0f, deformed.positions[0], 1e-6f)
        assertEquals(0f, deformed.positions[1], 1e-6f)
        assertEquals(-0.5f, deformed.positions[2], 1e-6f)

        // Tip local displacement must be in local +Z so that after 180° X rotation it droops toward world -Z.
        val localTipDelta = Vec3(
            deformed.positions[3] - face.positions[3],
            deformed.positions[4] - face.positions[4],
            deformed.positions[5] - face.positions[5],
        )
        assertEquals(0f, localTipDelta.x, 1e-5f)
        assertEquals(0f, localTipDelta.y, 1e-5f)
        assertTrue("Expected positive local +Z droop, got ${localTipDelta.z}", localTipDelta.z > 0.05f)

        val worldTipDelta = rot180X.rotate(localTipDelta)
        assertEquals(0f, worldTipDelta.x, 1e-5f)
        assertEquals(0f, worldTipDelta.y, 1e-5f)
        assertTrue("Expected world -Z droop, got ${worldTipDelta.z}", worldTipDelta.z < -0.05f)
    }

    @Test
    fun `horizontal prim rotated 90 degrees around Y bends laterally toward world minus Z`() {
        val face = makeSpineTestFace()
        val flex = FlexibleParams(softness = 2, gravity = 2.0f, drag = 1.0f, wind = 0f, tension = 1.0f)
        val halfAngle = (PI / 4.0).toFloat()
        val rot90Y = Quat(0f, sin(halfAngle), 0f, cos(halfAngle))

        val deformed = flex.deformFace(face, timeSeconds = 0f, worldRot = rot90Y)
        val localTipDelta = Vec3(
            deformed.positions[3] - face.positions[3],
            deformed.positions[4] - face.positions[4],
            deformed.positions[5] - face.positions[5],
        )
        // Gravity is perpendicular to the horizontal spine: must bend laterally (local +X), not compress local Z.
        assertTrue("Expected lateral local +X bend, got ${localTipDelta.x}", localTipDelta.x > 0.1f)
        assertEquals(0f, localTipDelta.y, 1e-5f)
        assertEquals("Horizontal prim must not compress along its local Z spine", 0f, localTipDelta.z, 1e-5f)

        val worldTipDelta = rot90Y.rotate(localTipDelta)
        assertEquals(0f, worldTipDelta.x, 1e-5f)
        assertEquals(0f, worldTipDelta.y, 1e-5f)
        assertTrue("Expected world -Z sag, got ${worldTipDelta.z}", worldTipDelta.z < -0.1f)
    }

    @Test
    fun `prims at different yaw angles sway in the same world wind direction`() {
        val face = makeSpineTestFace()
        val flex = FlexibleParams(softness = 2, gravity = 0f, drag = 1.0f, wind = 2.5f, tension = 1.0f)
        val worldWindDir = Vec3(1f, 0f, 0f)
        val time = 0.65f
        val rotA = Quat.IDENTITY
        val rotB = Quat.aroundZ((PI / 2.0).toFloat()) // 90° yaw
        val rotC = Quat.aroundZ((PI * 1.35).toFloat()) // 243° yaw

        fun worldTipDisplacement(rot: Quat): Vec3 {
            val d = flex.deformFace(face, timeSeconds = time, windDir = worldWindDir, worldRot = rot)
            val localDelta = Vec3(
                d.positions[3] - face.positions[3],
                d.positions[4] - face.positions[4],
                d.positions[5] - face.positions[5],
            )
            return rot.rotate(localDelta)
        }

        val worldA = worldTipDisplacement(rotA)
        val worldB = worldTipDisplacement(rotB)
        val worldC = worldTipDisplacement(rotC)

        assertTrue("Expected non-zero wind sway along world +X, got $worldA", kotlin.math.abs(worldA.x) > 0.1f)
        assertEquals(worldA.x, worldB.x, 1e-4f)
        assertEquals(worldA.y, worldB.y, 1e-4f)
        assertEquals(worldA.z, worldB.z, 1e-4f)
        assertEquals(worldA.x, worldC.x, 1e-4f)
        assertEquals(worldA.y, worldC.y, 1e-4f)
        assertEquals(worldA.z, worldC.z, 1e-4f)
    }

    @Test
    fun `unnormalized and degenerate zero quaternions are handled safely`() {
        val face = makeSpineTestFace()
        val flex = FlexibleParams(softness = 2, gravity = 1.5f, drag = 1.0f, wind = 1.0f, tension = 1.0f)

        val unitRot = Quat(0f, sin((PI / 4.0).toFloat()), 0f, cos((PI / 4.0).toFloat()))
        val scaledRot = Quat(unitRot.x * 3.5f, unitRot.y * 3.5f, unitRot.z * 3.5f, unitRot.w * 3.5f)
        val fromUnit = flex.deformFace(face, timeSeconds = 0.5f, worldRot = unitRot)
        val fromScaled = flex.deformFace(face, timeSeconds = 0.5f, worldRot = scaledRot)
        for (i in fromUnit.positions.indices) {
            assertEquals(fromUnit.positions[i], fromScaled.positions[i], 1e-5f)
        }

        val fromIdentity = flex.deformFace(face, timeSeconds = 0.5f, worldRot = Quat.IDENTITY)
        val fromZero = flex.deformFace(face, timeSeconds = 0.5f, worldRot = Quat(0f, 0f, 0f, 0f))
        for (i in fromIdentity.positions.indices) {
            assertEquals(fromIdentity.positions[i], fromZero.positions[i], 1e-6f)
        }
    }
}
