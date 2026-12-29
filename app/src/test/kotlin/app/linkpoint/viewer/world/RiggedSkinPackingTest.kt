package app.linkpoint.viewer.world

import app.linkpoint.viewer.world.shared.PackedFilamentMeshFace
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

class RiggedSkinPackingTest {

    private fun readJoints(buf: ByteBuffer, vertexIndex: Int): IntArray {
        val base = vertexIndex * Geometry.SKIN_STRIDE
        return intArrayOf(
            buf.get(base).toInt() and 0xFF,
            buf.get(base + 1).toInt() and 0xFF,
            buf.get(base + 2).toInt() and 0xFF,
            buf.get(base + 3).toInt() and 0xFF,
        )
    }

    private fun readWeights(buf: ByteBuffer, vertexIndex: Int): IntArray {
        val base = vertexIndex * Geometry.SKIN_STRIDE + 4
        return intArrayOf(
            buf.get(base).toInt() and 0xFF,
            buf.get(base + 1).toInt() and 0xFF,
            buf.get(base + 2).toInt() and 0xFF,
            buf.get(base + 3).toInt() and 0xFF,
        )
    }

    @Test
    fun `SKIN_STRIDE is 8 bytes (4 ubyte indices + 4 normalized ubyte weights)`() {
        assertEquals(8, Geometry.SKIN_STRIDE)
        assertEquals(28, Geometry.STRIDE)
    }

    @Test
    fun `equal weights round with largest-remainder method and deterministic slot tie-breaking`() {
        val buf = Geometry.packSkinBuffer(
            vertexCount = 4,
            joints = intArrayOf(
                0, 1, 2, 3,
                4, 5, 6, 7,
                8, 9, 10, 11,
                12, 13, 14, 15,
            ),
            weights = floatArrayOf(
                0.25f, 0.25f, 0.25f, 0.25f, // 63.75 each -> +1 to slots 0, 1, 2
                0.5f, 0.5f, 0f, 0f, // 127.5, 127.5 -> +1 to slot 0
                1f / 3f, 1f / 3f, 1f / 3f, 0f, // 85.0 each -> exact (85, 85, 85, 0)
                0f, 0.5f, 0f, 0.5f, // 0, 127.5, 0, 127.5 -> +1 to slot 1
            ),
            maxBoneIndex = 51,
        )

        assertEquals(4 * Geometry.SKIN_STRIDE, buf.capacity())
        assertEquals(4 * Geometry.SKIN_STRIDE, buf.remaining())

        assertArrayEquals(intArrayOf(64, 64, 64, 63), readWeights(buf, 0))
        assertArrayEquals(intArrayOf(128, 127, 0, 0), readWeights(buf, 1))
        assertArrayEquals(intArrayOf(85, 85, 85, 0), readWeights(buf, 2))
        assertArrayEquals(intArrayOf(0, 128, 0, 127), readWeights(buf, 3))
        for (v in 0 until 4) {
            assertEquals("Vertex $v weights must sum to 255", 255, readWeights(buf, v).sum())
        }
    }

    @Test
    fun `skewed and unnormalized weights normalize and sum to 255 within 1 ulp of ubyte8`() {
        val cases = listOf(
            floatArrayOf(0.7f, 0.2f, 0.08f, 0.02f),
            floatArrayOf(3f, 1f, 0f, 0f),
            floatArrayOf(0.333f, 0.333f, 0.333f, 0.001f),
            floatArrayOf(0.001f, 0.002f, 0.003f, 0.994f),
            floatArrayOf(10f, 20f, 30f, 40f),
            floatArrayOf(0f, 0f, 1f, 0f),
            floatArrayOf(-0.25f, 0.6f, 0.4f, -0.1f), // negative weights clamped to 0 before normalization
        )
        val joints = IntArray(cases.size * 4) { it % 4 }
        val weights = FloatArray(cases.size * 4)
        for (i in cases.indices) {
            cases[i].copyInto(weights, destinationOffset = i * 4)
        }

        val buf = Geometry.packSkinBuffer(cases.size, joints, weights, maxBoneIndex = 20)
        assertEquals(cases.size * Geometry.SKIN_STRIDE, buf.capacity())
        assertEquals(cases.size * Geometry.SKIN_STRIDE, buf.remaining())

        for (i in cases.indices) {
            val q = readWeights(buf, i)
            assertEquals("Case $i weights must sum to 255", 255, q.sum())
            val clamped = cases[i].map { it.coerceAtLeast(0f) }
            val sum = clamped.sum()
            for (slot in 0 until 4) {
                assertTrue("Case $i slot $slot must be in 0..255", q[slot] in 0..255)
                val expected = clamped[slot] / sum
                val decoded = q[slot] / 255f
                assertTrue(
                    "Case $i slot $slot error too large: expected=$expected decoded=$decoded",
                    abs(expected - decoded) <= 1f / 255f + 1e-5f,
                )
            }
        }
    }

    @Test
    fun `zero, negative, non-finite, and missing weights fall back to (255, 0, 0, 0)`() {
        val buf = Geometry.packSkinBuffer(
            vertexCount = 6,
            joints = intArrayOf(
                0, 1, 2, 3,
                0, 1, 2, 3,
                0, 1, 2, 3,
                0, 1, 2, 3,
                0, 1, 2, 3,
                0, 1, 2, 3,
            ),
            weights = floatArrayOf(
                0f, 0f, 0f, 0f,
                -1f, -2f, -3f, -4f,
                Float.NaN, 0.5f, 0.5f, 0f,
                Float.POSITIVE_INFINITY, 0.25f, 0.25f, 0.5f,
                0.5f, Float.NEGATIVE_INFINITY, 0.5f, 0f,
                1e-7f, 0f, 0f, 0f, // below 1e-5 epsilon
            ),
            maxBoneIndex = 32,
        )

        for (v in 0 until 6) {
            assertArrayEquals("Vertex $v must fall back to (255, 0, 0, 0)", intArrayOf(255, 0, 0, 0), readWeights(buf, v))
        }

        val nullBuf = Geometry.packSkinBuffer(vertexCount = 2, joints = null, weights = null, maxBoneIndex = 10)
        assertEquals(2 * Geometry.SKIN_STRIDE, nullBuf.capacity())
        for (v in 0 until 2) {
            assertArrayEquals(intArrayOf(0, 0, 0, 0), readJoints(nullBuf, v))
            assertArrayEquals(intArrayOf(255, 0, 0, 0), readWeights(nullBuf, v))
        }
    }

    @Test
    fun `joint indices are clamped to valid range and maxBoneIndex is capped at 255`() {
        val buf = Geometry.packSkinBuffer(
            vertexCount = 2,
            joints = intArrayOf(
                -5,
                0,
                25,
                99,
                -1,
                128,
                255,
                400,
            ),
            weights = floatArrayOf(
                0.25f,
                0.25f,
                0.25f,
                0.25f,
                0.25f,
                0.25f,
                0.25f,
                0.25f,
            ),
            maxBoneIndex = 51,
        )
        assertArrayEquals(intArrayOf(0, 0, 25, 51), readJoints(buf, 0))
        assertArrayEquals(intArrayOf(0, 51, 51, 51), readJoints(buf, 1))

        val highCapBuf = Geometry.packSkinBuffer(
            vertexCount = 1,
            joints = intArrayOf(-10, 100, 255, 999),
            weights = floatArrayOf(0.25f, 0.25f, 0.25f, 0.25f),
            maxBoneIndex = 500,
        )
        assertArrayEquals(intArrayOf(0, 100, 255, 255), readJoints(highCapBuf, 0))
    }

    @Test
    fun `GpuFace estimatedGpuBytes and PackedFilamentMeshFace byteSize reflect 8-byte skin stride`() {
        val vertexCount = 100
        val indexCount = 300

        val staticBytes = GpuFace.estimatedGpuBytes(vertexCount, indexCount, isGpuSkinned = false)
        val skinnedBytes = GpuFace.estimatedGpuBytes(vertexCount, indexCount, isGpuSkinned = true)

        assertEquals(100L * Geometry.STRIDE + 300L * 2L, staticBytes)
        assertEquals(100L * (Geometry.STRIDE + Geometry.SKIN_STRIDE) + 300L * 2L, skinnedBytes)
        assertEquals(100L * 36L + 600L, skinnedBytes)

        // Large mesh (> 65535 vertices) uses 4-byte uint32 indices.
        val largeSkinnedBytes = GpuFace.estimatedGpuBytes(70_000, 210_000, isGpuSkinned = true)
        assertEquals(70_000L * 36L + 210_000L * 4L, largeSkinnedBytes)

        val skinBuf = Geometry.packSkinBuffer(vertexCount, joints = null, weights = null, maxBoneIndex = 51)
        val packed = PackedFilamentMeshFace(
            faceIndex = 0,
            vertexCount = vertexCount,
            indexCount = indexCount,
            isGpuSkinned = true,
            useUintIndices = false,
            vertexBuffer = ByteBuffer.allocateDirect(vertexCount * Geometry.STRIDE).order(ByteOrder.nativeOrder()),
            skinBuffer = skinBuf,
            indexBuffer = ByteBuffer.allocateDirect(indexCount * 2).order(ByteOrder.nativeOrder()),
            boundsCenter = floatArrayOf(0f, 0f, 0f),
            boundsHalfExtents = floatArrayOf(1f, 1f, 1f),
        )
        assertEquals(vertexCount * 8, skinBuf.capacity())
        assertEquals(
            vertexCount.toLong() * 28L + vertexCount.toLong() * 8L + indexCount.toLong() * 2L + 112L,
            packed.byteSize,
        )
    }
}
