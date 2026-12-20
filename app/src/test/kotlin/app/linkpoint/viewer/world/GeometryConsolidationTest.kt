package app.linkpoint.viewer.world

import app.linkpoint.core.scene.MeshFace
import app.linkpoint.viewer.world.shared.PackedFilamentMeshFace
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger

class GeometryConsolidationTest {

    private fun sampleFace(
        faceIndex: Int,
        vertexCount: Int,
        indices: IntArray,
        joints: IntArray? = null,
        weights: FloatArray? = null,
    ): MeshFace = MeshFace(
        faceIndex = faceIndex,
        positions = FloatArray(vertexCount * 3) { it.toFloat() },
        normals = FloatArray(vertexCount * 3) { if (it % 3 == 2) 1f else 0f },
        uvs = FloatArray(vertexCount * 2) { (it % 5) * 0.25f },
        indices = indices,
        skinJoints = joints,
        skinWeights = weights,
    )

    @Test
    fun `STRIDE is 28 bytes and FLOAT2 UV packing preserves full precision and clamps non-finite values to zero`() {
        assertEquals(28, Geometry.STRIDE)

        val samples = floatArrayOf(
            0f,
            0.001f,
            0.125f,
            0.25f,
            0.3333f,
            0.5f,
            0.75f,
            0.999f,
            1.0f,
            -1.5f,
            4.25f,
            -20.5f,
            256.5f,
            12345f / 65535f,
            65534f / 65535f,
        )
        for (sample in samples) {
            assertEquals("FLOAT2 sanitize mismatch for $sample", sample, Geometry.sanitizeUv(sample), 0f)
        }

        // Non-finite UVs must clamp to 0f rather than emitting NaN or +/-Infinity.
        assertEquals(0f, Geometry.sanitizeUv(Float.NaN), 0f)
        assertEquals(0f, Geometry.sanitizeUv(Float.POSITIVE_INFINITY), 0f)
        assertEquals(0f, Geometry.sanitizeUv(Float.NEGATIVE_INFINITY), 0f)

        val uvBuf = ByteBuffer.allocateDirect(24).order(ByteOrder.nativeOrder())
        Geometry.putUvFloat2(uvBuf, -20.5f, 256.5f)
        Geometry.putUvFloat2(uvBuf, 12345f / 65535f, 65534f / 65535f)
        Geometry.putUvFloat2(uvBuf, Float.NaN, Float.NEGATIVE_INFINITY)
        uvBuf.flip()
        assertEquals(-20.5f, uvBuf.getFloat(), 0f)
        assertEquals(256.5f, uvBuf.getFloat(), 0f)
        assertEquals(12345f / 65535f, uvBuf.getFloat(), 0f)
        assertEquals(65534f / 65535f, uvBuf.getFloat(), 0f)
        assertEquals(0f, uvBuf.getFloat(), 0f)
        assertEquals(0f, uvBuf.getFloat(), 0f)
    }

    @Test
    fun `static and dynamic packing write 28-byte vertices with exact FLOAT2 UVs at offsets 20 and 24`() {
        val positions = floatArrayOf(
            0f, 0f, 0f,
            1f, 0f, 0f,
            0f, 1f, 0f,
        )
        val normals = floatArrayOf(
            0f, 0f, 1f,
            0f, 0f, 1f,
            0f, 0f, 1f,
        )
        val meshU = 12345f / 65535f
        val meshV = 65534f / 65535f
        val uvs = floatArrayOf(
            -20.5f,
            256.5f,
            meshU,
            meshV,
            Float.NaN,
            Float.POSITIVE_INFINITY,
        )
        val indices = intArrayOf(0, 1, 2)
        val dynamicOut = ByteBuffer.allocateDirect(3 * Geometry.STRIDE).order(ByteOrder.nativeOrder())
        val bounds = FloatArray(6)

        Geometry.packDynamicVerticesInto(
            vertexCount = 3,
            positions = positions,
            normals = normals,
            uvs = uvs,
            indices = indices,
            out = dynamicOut,
            outBoundsMinMax = bounds,
        )

        val staticFace = MeshFace(
            faceIndex = 0,
            positions = positions,
            normals = normals,
            uvs = uvs,
            indices = indices,
        )
        val staticOut = Geometry.packStaticFace(staticFace).vertexBuffer

        for (out in listOf(dynamicOut, staticOut)) {
            assertEquals(3 * 28, out.remaining())
            assertEquals(-20.5f, out.getFloat(0 * Geometry.STRIDE + 20), 0f)
            assertEquals(256.5f, out.getFloat(0 * Geometry.STRIDE + 24), 0f)
            assertEquals(meshU, out.getFloat(1 * Geometry.STRIDE + 20), 0f)
            assertEquals(meshV, out.getFloat(1 * Geometry.STRIDE + 24), 0f)
            assertEquals(0.0f, out.getFloat(2 * Geometry.STRIDE + 20), 0f)
            assertEquals(0.0f, out.getFloat(2 * Geometry.STRIDE + 24), 0f)
        }
    }

    @Test
    fun `consolidated index packing offsets multi-face indices with USHORT when combined vertices fit in 16 bits`() {
        val f0 = sampleFace(faceIndex = 0, vertexCount = 4, indices = intArrayOf(0, 1, 2, 0, 2, 3))
        val f1 = sampleFace(faceIndex = 1, vertexCount = 3, indices = intArrayOf(0, 1, 2))
        val f2 = sampleFace(faceIndex = 2, vertexCount = 5, indices = intArrayOf(0, 2, 4, 1, 3, 4))
        val faces = listOf(f0, f1, f2)

        val plan = Geometry.computeConsolidatedLayout(
            vertexCounts = intArrayOf(4, 3, 5),
            indexCounts = intArrayOf(6, 3, 6),
        )
        assertEquals(12, plan.totalVertices)
        assertEquals(15, plan.totalIndices)
        assertFalse(plan.useUintIndices)
        assertArrayEquals(intArrayOf(0, 4, 7), plan.faceBaseVertices)
        assertArrayEquals(intArrayOf(0, 6, 9), plan.faceIndexOffsets)

        val buf = ByteBuffer.allocateDirect(plan.totalIndices * 2).order(ByteOrder.nativeOrder())
        Geometry.packConsolidatedIndicesInto(faces, plan, buf)
        buf.flip()

        val actual = IntArray(plan.totalIndices) { buf.getShort().toInt() and 0xFFFF }
        assertArrayEquals(
            intArrayOf(
                0, 1, 2, 0, 2, 3, // face 0 (+0)
                4, 5, 6, // face 1 (+4)
                7, 9, 11, 8, 10, 11, // face 2 (+7)
            ),
            actual,
        )
    }

    @Test
    fun `consolidated index packing promotes USHORT to UINT when total combined vertices exceed 65535`() {
        // Each face individually has <= 65535 vertices (USHORT), including indices > 32767,
        // but combined total (40_000 + 30_000 = 70_000) exceeds 65535 and must promote to UINT.
        val plan = Geometry.computeConsolidatedLayout(
            vertexCounts = intArrayOf(40_000, 30_000),
            indexCounts = intArrayOf(3, 3),
        )
        assertEquals(70_000, plan.totalVertices)
        assertEquals(6, plan.totalIndices)
        assertTrue(plan.useUintIndices)
        assertArrayEquals(intArrayOf(0, 40_000), plan.faceBaseVertices)
        assertArrayEquals(intArrayOf(0, 3), plan.faceIndexOffsets)

        // Verify raw MeshFace packing path.
        val rawFaces = listOf(
            sampleFace(faceIndex = 0, vertexCount = 40_000, indices = intArrayOf(0, 35_000, 39_999)),
            sampleFace(faceIndex = 1, vertexCount = 30_000, indices = intArrayOf(0, 15_000, 29_999)),
        )
        val rawOut = ByteBuffer.allocateDirect(plan.totalIndices * 4).order(ByteOrder.nativeOrder())
        Geometry.packConsolidatedIndicesInto(rawFaces, plan, rawOut)
        rawOut.flip()
        val rawActual = IntArray(plan.totalIndices) { rawOut.getInt() }
        assertArrayEquals(intArrayOf(0, 35_000, 39_999, 40_000, 55_000, 69_999), rawActual)

        // Verify pre-packed PackedFilamentMeshFace widening path (unsigned 16-bit shorts > 32767
        // must NOT sign-extend when promoted to UINT!).
        val ib0 = ByteBuffer.allocateDirect(3 * 2).order(ByteOrder.nativeOrder()).apply {
            putShort(0.toShort())
            putShort(35_000.toShort())
            putShort(39_999.toShort())
            flip()
        }
        val ib1 = ByteBuffer.allocateDirect(3 * 2).order(ByteOrder.nativeOrder()).apply {
            putShort(0.toShort())
            putShort(15_000.toShort())
            putShort(29_999.toShort())
            flip()
        }
        val packedFaces = listOf(
            PackedFilamentMeshFace(
                faceIndex = 0,
                vertexCount = 40_000,
                indexCount = 3,
                isGpuSkinned = false,
                useUintIndices = false,
                vertexBuffer = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder()),
                skinBuffer = null,
                indexBuffer = ib0,
                boundsCenter = floatArrayOf(0f, 0f, 0f),
                boundsHalfExtents = floatArrayOf(1f, 1f, 1f),
            ),
            PackedFilamentMeshFace(
                faceIndex = 1,
                vertexCount = 30_000,
                indexCount = 3,
                isGpuSkinned = false,
                useUintIndices = false,
                vertexBuffer = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder()),
                skinBuffer = null,
                indexBuffer = ib1,
                boundsCenter = floatArrayOf(0f, 0f, 0f),
                boundsHalfExtents = floatArrayOf(1f, 1f, 1f),
            ),
        )
        val packedOut = ByteBuffer.allocateDirect(plan.totalIndices * 4).order(ByteOrder.nativeOrder())
        Geometry.packConsolidatedPackedIndicesInto(packedFaces, plan, packedOut)
        packedOut.flip()
        val packedActual = IntArray(plan.totalIndices) { packedOut.getInt() }
        assertArrayEquals(intArrayOf(0, 35_000, 39_999, 40_000, 55_000, 69_999), packedActual)
    }

    @Test
    fun `consolidated skin packing concatenates multiple faces with clamped bone indices and normalized weights`() {
        val f0 = sampleFace(
            faceIndex = 0,
            vertexCount = 2,
            indices = intArrayOf(0, 1, 0),
            joints = intArrayOf(1, 2, 3, 4, 10, 20, 30, 40),
            weights = floatArrayOf(1f, 0f, 0f, 0f, 0.5f, 0.5f, 0f, 0f),
        )
        val f1 = sampleFace(
            faceIndex = 1,
            vertexCount = 1,
            indices = intArrayOf(0, 0, 0),
            joints = intArrayOf(99, 5, 0, 0),
            weights = floatArrayOf(0.25f, 0.75f, 0f, 0f),
        )
        val out = ByteBuffer.allocateDirect(3 * Geometry.SKIN_STRIDE).order(ByteOrder.nativeOrder())
        Geometry.packConsolidatedSkinInto(listOf(f0, f1), maxBoneIndex = 31, out = out)
        out.flip()

        assertEquals(3 * Geometry.SKIN_STRIDE, out.remaining())
        // Face 1 vertex 0 is at consolidated vertex index 2; joint 99 clamped to 31.
        val v2Base = 2 * Geometry.SKIN_STRIDE
        assertEquals(31, out.get(v2Base).toInt() and 0xFF)
        assertEquals(5, out.get(v2Base + 1).toInt() and 0xFF)
        val wSum = (out.get(v2Base + 4).toInt() and 0xFF) +
            (out.get(v2Base + 5).toInt() and 0xFF) +
            (out.get(v2Base + 6).toInt() and 0xFF) +
            (out.get(v2Base + 7).toInt() and 0xFF)
        assertEquals(255, wSum)
    }

    @Test
    fun `SharedGpuBufferHandle destroys shared buffers exactly once after last face retires in BoundedGpuGeometryCache`() {
        val destroyCount = AtomicInteger(0)
        val handle = SharedGpuBufferHandle(initialRefCount = 3) {
            val _ = destroyCount.incrementAndGet()
        }

        data class FakeSharedFace(
            val id: Int,
            val vertexCount: Int,
            val indexCount: Int,
            val useUint: Boolean,
            val bufferHandle: SharedGpuBufferHandle,
        ) {
            private var destroyed = false
            fun estimatedBytes(): Long = GpuFace.estimatedGpuBytes(vertexCount, indexCount, isGpuSkinned = false, useUintIndices = useUint)
            fun destroy() {
                if (destroyed) return
                destroyed = true
                val _ = bufferHandle.release()
            }
        }

        val face0 = FakeSharedFace(0, 40_000, 120_000, useUint = true, bufferHandle = handle)
        val face1 = FakeSharedFace(1, 20_000, 60_000, useUint = true, bufferHandle = handle)
        val face2 = FakeSharedFace(2, 10_000, 30_000, useUint = true, bufferHandle = handle)
        val faces = listOf(face0, face1, face2)

        val cache = BoundedGpuGeometryCache<String, FakeSharedFace>(
            maxEntries = 4,
            maxEstimatedBytes = 64L * 1024L * 1024L,
            estimateFaceBytes = FakeSharedFace::estimatedBytes,
        )
        cache["mesh-a"] = faces

        // Cache byte accounting equals exact total consolidated buffer bytes without double-counting.
        val expectedTotalBytes = 70_000L * 28L + 210_000L * 4L
        assertEquals(expectedTotalBytes, cache.totalEstimatedBytes)

        // Evict all entries, keeping face0 active while face1 and face2 retire.
        cache.evictAll()
        val firstSweep = cache.sweepPending(activeFaces = setOf(face0)) { it.destroy() }
        assertEquals(2, firstSweep)
        assertEquals(1, handle.activeReferences)
        assertFalse("Shared buffers must remain alive while face0 is active", handle.isDestroyed)
        assertEquals(0, destroyCount.get())

        // Once face0 leaves the active set, shared buffers are destroyed exactly once.
        val secondSweep = cache.sweepPending(activeFaces = emptySet()) { it.destroy() }
        assertEquals(1, secondSweep)
        assertEquals(0, handle.activeReferences)
        assertTrue(handle.isDestroyed)
        assertEquals(1, destroyCount.get())

        // Redundant destroy/release calls remain idempotent.
        face0.destroy()
        assertFalse(handle.release())
        assertEquals(1, destroyCount.get())
    }
}
