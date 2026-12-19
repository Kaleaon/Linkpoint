package app.linkpoint.viewer.world

import app.linkpoint.core.terrain.Heightmap
import app.linkpoint.viewer.world.gles.GlesTerrainGrid
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.sin

class TerrainBufferReuseTest {

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app/$relPath"))
        val file = candidates.firstOrNull { it.isFile }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun fillChunkVerticesMatchesBuildChunkMeshBitForBitAcrossAllChunkShapes() {
        val n = Heightmap.SIZE
        val heights = FloatArray(n * n) { idx ->
            val x = idx % n
            val y = idx / n
            18f + 5f * sin(x * 0.08f) + 3.5f * cos(y * 0.06f)
        }
        // Interior (33x33), right-edge (32x33), top-edge (33x32), and corner (32x32) chunks.
        val coords = listOf(2 to 3, 7 to 3, 2 to 7, 7 to 7)
        for ((cx, cy) in coords) {
            val bounds = TerrainChunkGrid.chunkBounds(cx, cy)
            val reference = TerrainChunkGrid.buildChunkMesh(heights, cx, cy)
            val pos = FloatArray(bounds.vertexCount * 3)
            val nrm = FloatArray(bounds.vertexCount * 3)
            val uv = FloatArray(bounds.vertexCount * 2)
            TerrainChunkGrid.fillChunkVertices(heights, cx, cy, pos, nrm, uv)

            assertArrayEquals("positions mismatch for chunk ($cx, $cy)", reference.positions, pos, 0f)
            assertArrayEquals("normals mismatch for chunk ($cx, $cy)", reference.normals, nrm, 0f)
            assertArrayEquals("uvs mismatch for chunk ($cx, $cy)", reference.uvs, uv, 0f)
        }
    }

    @Test
    fun compositionUploadBuffersAlternateAndReuseDirectPair() {
        val pair = TerrainCompositionUploadBuffers()
        val byteCount = Heightmap.SIZE * Heightmap.SIZE

        val b0 = pair.nextBuffer(byteCount)
        val b1 = pair.nextBuffer(byteCount)
        val b2 = pair.nextBuffer(byteCount)
        val b3 = pair.nextBuffer(byteCount)

        assertTrue(b0.isDirect)
        assertTrue(b1.isDirect)
        assertEquals(ByteOrder.nativeOrder(), b0.order())
        assertEquals(ByteOrder.nativeOrder(), b1.order())
        assertEquals(byteCount, b0.limit())
        assertEquals(byteCount, b1.limit())
        assertNotSame("Double buffer must alternate between two distinct ByteBuffers", b0, b1)
        assertSame("Third upload must reuse first buffer", b0, b2)
        assertSame("Fourth upload must reuse second buffer", b1, b3)

        // Clearing releases the retained pair so subsequent calls allocate fresh buffers.
        pair.clear()
        val afterClear = pair.nextBuffer(byteCount)
        assertNotSame(b0, afterClear)
        assertNotSame(b1, afterClear)
    }

    @Test
    fun sliceUploadBufferPoolIsolatesConcurrentUploadsAndRecyclesAfterCallback() {
        val pool = TerrainSliceUploadBufferPool(maxPooledBuffers = 2)
        val sliceSize = 64

        // Concurrent in-flight leases (e.g. normal + metallic-roughness uploads on the same frame)
        // must never alias the same underlying DirectByteBuffer memory.
        val normalLease = pool.lease(sliceSize)
        val mrLease = pool.lease(sliceSize)
        val thirdLease = pool.lease(sliceSize)

        assertTrue(normalLease.buffer.isDirect)
        assertTrue(mrLease.buffer.isDirect)
        assertEquals(ByteOrder.nativeOrder(), normalLease.buffer.order())
        assertEquals(ByteOrder.nativeOrder(), mrLease.buffer.order())
        assertNotSame(normalLease.buffer, mrLease.buffer)
        assertNotSame(normalLease.buffer, thirdLease.buffer)
        assertNotSame(mrLease.buffer, thirdLease.buffer)

        // Writing MR bytes into mrLease must not corrupt normalLease while it is still in flight.
        val normalBytes = ByteArray(sliceSize) { 0x11 }
        val mrBytes = ByteArray(sliceSize) { 0x55 }
        normalLease.buffer.put(normalBytes)
        normalLease.buffer.flip()
        mrLease.buffer.put(mrBytes)
        mrLease.buffer.flip()

        val observedNormal = ByteArray(sliceSize)
        normalLease.buffer.duplicate().get(observedNormal)
        assertArrayEquals(
            "In-flight normal slice bytes must remain isolated from concurrent MR writes",
            normalBytes,
            observedNormal,
        )

        // Completing normalLease returns it to the pool; duplicate release must be idempotent.
        normalLease.release.run()
        normalLease.release.run()
        val reused = pool.lease(sliceSize)
        assertSame("Completed lease must be recycled once its callback runs", normalLease.buffer, reused.buffer)

        // Pool respects maxPooledBuffers = 2 when three leases complete.
        reused.release.run()
        mrLease.release.run()
        thirdLease.release.run()
        val a = pool.lease(sliceSize)
        val b = pool.lease(sliceSize)
        val c = pool.lease(sliceSize)
        assertNotSame(a.buffer, b.buffer)
        assertNotSame(a.buffer, c.buffer)
        assertNotSame(b.buffer, c.buffer)

        // Late completion callbacks from before clear() must not repopulate the pool.
        pool.clear()
        a.release.run()
        b.release.run()
        c.release.run()
        val postClear = pool.lease(sliceSize)
        assertNotSame(a.buffer, postClear.buffer)
        assertNotSame(b.buffer, postClear.buffer)
        assertNotSame(c.buffer, postClear.buffer)
    }

    @Test
    fun glesTerrainGridPreservesEs3FullAndEs2SubsampledLayoutsAndInPlaceUpdates() {
        val n = Heightmap.SIZE
        val heights1 = FloatArray(n * n) { idx ->
            val x = idx % n
            val y = idx / n
            20f + 4f * sin(x * 0.05f) + 2f * cos(y * 0.07f)
        }
        val heights2 = FloatArray(n * n) { idx ->
            val x = idx % n
            val y = idx / n
            30f - 3f * cos(x * 0.04f) + 5f * sin(y * 0.06f)
        }

        for (isEs3 in listOf(true, false)) {
            val step = GlesTerrainGrid.gridStep(isEs3)
            val cols = GlesTerrainGrid.gridCols(n, isEs3)
            if (isEs3) {
                assertEquals(1, step)
                assertEquals(256, cols)
            } else {
                assertEquals(2, step)
                assertEquals(128, cols)
                assertTrue("ES 2.0 vertex count must stay within 16-bit USHORT range", cols * cols <= 65535)
            }

            val vertCount = cols * cols
            val pos = FloatArray(vertCount * 3)
            val nrm = FloatArray(vertCount * 3)
            val uv = FloatArray(vertCount * 2)
            GlesTerrainGrid.fillVertices(heights1, n, step, cols, pos, nrm, uv)

            // Verify static indices are within bounds and match expected triangle count.
            val indices = GlesTerrainGrid.buildIndices(cols)
            assertEquals((cols - 1) * (cols - 1) * 6, indices.size)
            for (index in indices) {
                assertTrue("Index out of range: $index", index in 0 until vertCount)
            }

            // Update the same arrays in place with heights2 and verify equivalence to fresh fill.
            GlesTerrainGrid.fillVertices(heights2, n, step, cols, pos, nrm, uv)
            val freshPos = FloatArray(vertCount * 3)
            val freshNrm = FloatArray(vertCount * 3)
            val freshUv = FloatArray(vertCount * 2)
            GlesTerrainGrid.fillVertices(heights2, n, step, cols, freshPos, freshNrm, freshUv)

            assertArrayEquals("In-place positions mismatch (isEs3=$isEs3)", freshPos, pos, 0f)
            assertArrayEquals("In-place normals mismatch (isEs3=$isEs3)", freshNrm, nrm, 0f)
            assertArrayEquals("In-place uvs mismatch (isEs3=$isEs3)", freshUv, uv, 0f)
        }
    }

    @Test
    fun bothRenderersWirePersistentBuffersAndThrottleCleanupContracts() {
        val filamentSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/Terrain.kt")
        assertTrue(filamentSrc.contains("TerrainRebuildThrottle()"))
        assertTrue(filamentSrc.contains("TerrainCompositionUploadBuffers()"))
        assertTrue(filamentSrc.contains("Geometry.updateVertices(engine, existingFace, scratch)"))
        assertTrue(filamentSrc.contains("rm.setAxisAlignedBoundingBox(ri, updatedBounds)"))
        assertTrue(filamentSrc.contains("compositionUploadBuffers.clear()"))

        val glesSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesEnvironmentPasses.kt")
        assertTrue(glesSrc.contains("TerrainRebuildThrottle()"))
        assertTrue(glesSrc.contains("dynamicUsage = true"))
        assertTrue(glesSrc.contains("GlesGeometryBuilder.updateStaticVertices("))
        assertTrue(glesSrc.contains("GLES20.glTexSubImage2D("))
        assertTrue(glesSrc.contains("terrainCompUploadBuffer = null"))
        assertFalse(
            "GlesEnvironmentPasses must not bypass cooldown on every isComplete frame",
            glesSrc.contains("&& !h.isComplete"),
        )
    }
}
