package app.linkpoint.viewer.world

import app.linkpoint.core.terrain.Heightmap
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
            val vertCount = TerrainChunkGrid.chunkVertexCount(bounds.width, bounds.height)
            val pos = FloatArray(vertCount * 3)
            val nrm = FloatArray(vertCount * 3)
            val uv = FloatArray(vertCount * 2)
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
