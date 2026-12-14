package app.linkpoint.viewer.world

import app.linkpoint.core.terrain.Heightmap
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class TerrainChunkGridTest {

    @Test
    fun chunkGridCoversFullRegionWithUshortIndexLimits() {
        var totalQuads = 0
        for (cy in 0 until TerrainChunkGrid.CHUNKS_PER_EDGE) {
            for (cx in 0 until TerrainChunkGrid.CHUNKS_PER_EDGE) {
                val b = TerrainChunkGrid.chunkBounds(cx, cy)
                assertTrue("width <= 33", b.width <= 33)
                assertTrue("height <= 33", b.height <= 33)
                assertTrue("vertexCount fits USHORT (<= 65535)", b.vertexCount <= 1089)
                assertTrue("triangleCount <= 2048", b.triangleCount <= 2048)
                val expectedXEnd = if (cx == TerrainChunkGrid.CHUNKS_PER_EDGE - 1) 255 else (cx + 1) * 32
                val expectedYEnd = if (cy == TerrainChunkGrid.CHUNKS_PER_EDGE - 1) 255 else (cy + 1) * 32
                assertEquals(cx * 32, b.xStart)
                assertEquals(expectedXEnd, b.xEnd)
                assertEquals(cy * 32, b.yStart)
                assertEquals(expectedYEnd, b.yEnd)
                totalQuads += (b.width - 1) * (b.height - 1)
            }
        }
        assertEquals(255 * 255, totalQuads)
    }

    @Test
    fun adjacentChunksShareIdenticalSeamPositionsUvsAndNormals() {
        val n = Heightmap.SIZE
        val heights = FloatArray(n * n) { idx ->
            val x = idx % n
            val y = idx / n
            22f + 6f * sin(x * 0.07f) + 4f * cos(y * 0.09f) + 0.03f * x * y / n
        }

        // Verify vertical seam between chunk (2, 3) and chunk (3, 3) at x = 96.
        val leftMesh = TerrainChunkGrid.buildChunkMesh(heights, 2, 3)
        val rightMesh = TerrainChunkGrid.buildChunkMesh(heights, 3, 3)
        val leftBounds = TerrainChunkGrid.chunkBounds(2, 3)
        val rightBounds = TerrainChunkGrid.chunkBounds(3, 3)
        assertEquals(leftBounds.xEnd, rightBounds.xStart)
        for (lj in 0 until leftBounds.height) {
            val leftVert = lj * leftBounds.width + (leftBounds.width - 1)
            val rightVert = lj * rightBounds.width
            for (c in 0 until 3) {
                assertEquals(leftMesh.positions[leftVert * 3 + c], rightMesh.positions[rightVert * 3 + c], 1e-6f)
                assertEquals(leftMesh.normals[leftVert * 3 + c], rightMesh.normals[rightVert * 3 + c], 1e-6f)
            }
            for (c in 0 until 2) {
                assertEquals(leftMesh.uvs[leftVert * 2 + c], rightMesh.uvs[rightVert * 2 + c], 1e-6f)
            }
        }

        // Verify horizontal seam between chunk (2, 3) and chunk (2, 4) at y = 128.
        val topMesh = TerrainChunkGrid.buildChunkMesh(heights, 2, 4)
        val topBounds = TerrainChunkGrid.chunkBounds(2, 4)
        assertEquals(leftBounds.yEnd, topBounds.yStart)
        for (li in 0 until leftBounds.width) {
            val bottomVert = (leftBounds.height - 1) * leftBounds.width + li
            val topVert = li
            for (c in 0 until 3) {
                assertEquals(leftMesh.positions[bottomVert * 3 + c], topMesh.positions[topVert * 3 + c], 1e-6f)
                assertEquals(leftMesh.normals[bottomVert * 3 + c], topMesh.normals[topVert * 3 + c], 1e-6f)
            }
            for (c in 0 until 2) {
                assertEquals(leftMesh.uvs[bottomVert * 2 + c], topMesh.uvs[topVert * 2 + c], 1e-6f)
            }
        }
    }

    @Test
    fun dirtyChunksForPatchesMatchesExactNormalAndVertexDependencies() {
        val patchesPerEdge = Heightmap.PATCHES_PER_EDGE
        val n = Heightmap.SIZE
        for (py in 0 until patchesPerEdge) {
            for (px in 0 until patchesPerEdge) {
                val dirtyPatches = BooleanArray(patchesPerEdge * patchesPerEdge)
                dirtyPatches[py * patchesPerEdge + px] = true
                val actual = TerrainChunkGrid.dirtyChunksForPatches(dirtyPatches)

                // Brute-force check which chunks read any sample inside patch (px, py)
                // for either vertex height or central-difference normal calculation.
                val pxStart = px * 16
                val pxEnd = pxStart + 15
                val pyStart = py * 16
                val pyEnd = pyStart + 15
                val expected = BooleanArray(TerrainChunkGrid.CHUNK_COUNT)
                for (cy in 0 until TerrainChunkGrid.CHUNKS_PER_EDGE) {
                    for (cx in 0 until TerrainChunkGrid.CHUNKS_PER_EDGE) {
                        val b = TerrainChunkGrid.chunkBounds(cx, cy)
                        var affected = false
                        outer@ for (j in b.yStart..b.yEnd) {
                            val jDown = maxOf(j - 1, 0)
                            val jUp = minOf(j + 1, n - 1)
                            for (i in b.xStart..b.xEnd) {
                                val iLeft = maxOf(i - 1, 0)
                                val iRight = minOf(i + 1, n - 1)
                                val hitsCenter = i in pxStart..pxEnd && j in pyStart..pyEnd
                                val hitsHoriz = (iLeft in pxStart..pxEnd || iRight in pxStart..pxEnd) && j in pyStart..pyEnd
                                val hitsVert = i in pxStart..pxEnd && (jDown in pyStart..pyEnd || jUp in pyStart..pyEnd)
                                if (hitsCenter || hitsHoriz || hitsVert) {
                                    affected = true
                                    break@outer
                                }
                            }
                        }
                        expected[TerrainChunkGrid.chunkIndex(cx, cy)] = affected
                    }
                }
                assertArrayEquals("Dirty chunk mask mismatch for patch ($px, $py)", expected, actual)
                assertTrue("Single patch should dirty at most 4 chunks", actual.count { it } <= 4)
            }
        }
    }
}
