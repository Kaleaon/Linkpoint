package app.linkpoint.viewer.world

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.model.TerrainInfo
import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.FrustumCuller
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.terrain.Heightmap
import app.linkpoint.core.terrain.TerrainComposition
import app.linkpoint.core.terrain.TerrainPatch
import app.linkpoint.core.terrain.TerrainRebuildThrottle
import app.linkpoint.viewer.world.gles.GlesGeometryBuilder
import app.linkpoint.viewer.world.gles.GlesTerrainChunkSink
import app.linkpoint.viewer.world.gles.GlesTerrainChunkUpdater
import app.linkpoint.viewer.world.gles.isGlesTerrainChunkVisible
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class GlesTerrainChunkUpdaterTest {
    private data class FakeChunkHandle(
        val id: Int,
        val vertexCount: Int,
        val indexCount: Int,
        val lastPositions: FloatArray,
        val lastNormals: FloatArray,
        val lastUvs: FloatArray,
    )

    private data class CompositionUploadRecord(
        val size: Int,
        val rect: TerrainComposition.DirtyRect,
        val fullUpload: Boolean,
        val bytes: ByteArray,
    )

    private class RecordingTerrainSink : GlesTerrainChunkSink<FakeChunkHandle> {
        private var nextId = 1
        val liveHandles = LinkedHashSet<Int>()
        val destroyedHandles = mutableListOf<Int>()
        val updatedChunks = mutableListOf<Int>()
        val uploadedChunks = mutableListOf<Int>()
        val uploadAttemptedChunkIndices = mutableListOf<Int>()
        val compositionUploads = mutableListOf<CompositionUploadRecord>()
        var compositionUploadSucceeds = true
        var failUploadForChunk: (Int) -> Boolean = { false }
        var totalVerticesUploaded = 0
        var totalVertexBytesUploaded = 0L

        override fun chunkVertexCount(chunk: FakeChunkHandle): Int = chunk.vertexCount

        override fun chunkIndexCount(chunk: FakeChunkHandle): Int = chunk.indexCount

        override fun updateChunkVertices(
            chunk: FakeChunkHandle,
            face: MeshFace,
        ): Boolean {
            require(face.vertexCount <= 65535) { "Chunk vertex count ${face.vertexCount} exceeds 16-bit USHORT limit" }
            System.arraycopy(face.positions, 0, chunk.lastPositions, 0, face.positions.size)
            System.arraycopy(face.normals, 0, chunk.lastNormals, 0, face.normals.size)
            System.arraycopy(face.uvs, 0, chunk.lastUvs, 0, face.uvs.size)
            updatedChunks += chunk.id
            totalVerticesUploaded += face.vertexCount
            totalVertexBytesUploaded += face.vertexCount.toLong() * GlesGeometryBuilder.STATIC_STRIDE
            return true
        }

        override fun uploadChunk(face: MeshFace): FakeChunkHandle? {
            require(face.vertexCount <= 65535) { "Chunk vertex count ${face.vertexCount} exceeds 16-bit USHORT limit" }
            require(face.indices.all { it in 0 until face.vertexCount }) { "Chunk indices out of bounds" }
            val cx = face.positions[0].toInt() / TerrainChunkGrid.SAMPLES_PER_CHUNK
            val cy = face.positions[1].toInt() / TerrainChunkGrid.SAMPLES_PER_CHUNK
            val chunkIdx = TerrainChunkGrid.chunkIndex(cx, cy)
            uploadAttemptedChunkIndices += chunkIdx
            if (failUploadForChunk(chunkIdx)) {
                return null
            }
            val handle =
                FakeChunkHandle(
                    id = nextId++,
                    vertexCount = face.vertexCount,
                    indexCount = face.indices.size,
                    lastPositions = face.positions.copyOf(),
                    lastNormals = face.normals.copyOf(),
                    lastUvs = face.uvs.copyOf(),
                )
            liveHandles += handle.id
            uploadedChunks += handle.id
            totalVerticesUploaded += face.vertexCount
            totalVertexBytesUploaded += face.vertexCount.toLong() * GlesGeometryBuilder.STATIC_STRIDE
            return handle
        }

        override fun destroyChunk(chunk: FakeChunkHandle) {
            liveHandles.remove(chunk.id)
            destroyedHandles += chunk.id
        }

        override fun uploadComposition(
            size: Int,
            bytes: ByteArray,
            rect: TerrainComposition.DirtyRect,
            fullUpload: Boolean,
        ): Boolean {
            compositionUploads +=
                CompositionUploadRecord(
                    size = size,
                    rect = rect,
                    fullUpload = fullUpload,
                    bytes = bytes.copyOf(rect.sampleCount),
                )
            return compositionUploadSucceeds
        }

        fun resetFrameCounters() {
            updatedChunks.clear()
            uploadedChunks.clear()
            uploadAttemptedChunkIndices.clear()
            compositionUploads.clear()
            totalVerticesUploaded = 0
            totalVertexBytesUploaded = 0L
        }
    }

    private fun testTerrainInfo(
        startOffset: Float = 0f,
    ): TerrainInfo = TerrainInfo(
        detailTextureIds = List(4) { FaceAppearance.NULL_ID },
        startHeights = floatArrayOf(10f + startOffset, 12f + startOffset, 11f + startOffset, 13f + startOffset),
        heightRanges = floatArrayOf(36f, 40f, 38f, 42f),
    )

    private fun populateFullHeightmap(baseHeight: Float = 22f): Heightmap {
        val h = Heightmap()
        for (py in 0 until Heightmap.PATCHES_PER_EDGE) {
            for (px in 0 until Heightmap.PATCHES_PER_EDGE) {
                val patchHeights =
                    FloatArray(256) { idx ->
                        val lx = idx % 16
                        val ly = idx / 16
                        val x = px * 16 + lx
                        val y = py * 16 + ly
                        baseHeight + 4f * sin(x * 0.06f) + 3f * cos(y * 0.08f)
                    }
                h.put(TerrainPatch(px, py, patchHeights))
            }
        }
        return h
    }

    @Test
    fun singlePatchEditRebuildsOnlyDirtyChunksInPlaceAndUploadsDirtyCompositionSubRect() {
        val h = populateFullHeightmap()
        val info = testTerrainInfo()
        val sink = RecordingTerrainSink()
        val updater =
            GlesTerrainChunkUpdater(
                sink = sink,
                throttle = TerrainRebuildThrottle(cooldownNanos = 1_000_000_000L),
                defaultStep = TerrainLodPolicy.STEP_FULL,
                defaultMaxChunksPerFrame = TerrainChunkGrid.CHUNK_COUNT,
            )

        // Initial full build of all 64 chunks.
        val initialRebuilt = updater.update(h, info, gridX = 1000, gridY = 1000, nowNanos = 0L)
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, initialRebuilt)
        assertTrue(updater.isReady)
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, updater.activeChunkCount)
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, sink.liveHandles.size)
        assertEquals(1, sink.compositionUploads.size)
        assertTrue(sink.compositionUploads.single().fullUpload)
        assertEquals(TerrainComposition.DirtyRect(0, 0, 256, 256), sink.compositionUploads.single().rect)

        sink.resetFrameCounters()

        // Edit a single 16x16 patch (5, 6) after throttle cooldown.
        val px = 5
        val py = 6
        h.put(TerrainPatch(px, py, FloatArray(256) { 45f }))
        val expectedDirtyPatches = BooleanArray(Heightmap.PATCHES_PER_EDGE * Heightmap.PATCHES_PER_EDGE)
        expectedDirtyPatches[py * Heightmap.PATCHES_PER_EDGE + px] = true
        val expectedDirtyChunks = TerrainChunkGrid.dirtyChunksForPatches(expectedDirtyPatches)
        val expectedDirtyChunkCount = expectedDirtyChunks.count { it }
        assertTrue("Single patch must dirty 1..4 chunks", expectedDirtyChunkCount in 1..4)

        val rebuilt = updater.update(h, info, gridX = 1000, gridY = 1000, nowNanos = 2_000_000_000L)
        assertEquals("Only dirty chunks should rebuild", expectedDirtyChunkCount, rebuilt)
        assertEquals(
            "Same-stride edits must update VBOs in place without reallocating",
            0,
            sink.uploadedChunks.size,
        )
        assertEquals(expectedDirtyChunkCount, sink.updatedChunks.size)
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, sink.liveHandles.size)
        assertTrue(
            "Single-patch edit must upload <= 4,884 vertices (4 skirted 33x33 chunks), got ${sink.totalVerticesUploaded}",
            sink.totalVerticesUploaded <= 4_884,
        )
        assertTrue(
            "Single-patch edit must upload <= 156,288 bytes, got ${sink.totalVertexBytesUploaded}",
            sink.totalVertexBytesUploaded <= 4_884L * GlesGeometryBuilder.STATIC_STRIDE,
        )

        // Verify composition texture uploaded only the 16x16 dirty sub-rectangle and matches full compose.
        assertEquals(1, sink.compositionUploads.size)
        val compUpload = sink.compositionUploads.single()
        assertFalse("Partial patch edit must use sub-rect glTexSubImage2D", compUpload.fullUpload)
        assertEquals(TerrainComposition.DirtyRect(px * 16, py * 16, 16, 16), compUpload.rect)
        assertEquals(256, compUpload.bytes.size)

        val fullValues =
            TerrainComposition.compose(
                h.snapshotHeights(),
                Heightmap.SIZE,
                TerrainComposition.Params(info.startHeights, info.heightRanges, 1000.0 * 256.0, 1000.0 * 256.0),
            )
        val fullBytes = TerrainComposition.toBytes(fullValues)
        val expectedSubBytes =
            TerrainComposition.toSubRectBytes(
                fullValues,
                Heightmap.SIZE,
                compUpload.rect,
                ByteArray(compUpload.rect.sampleCount),
            )
        assertArrayEquals(expectedSubBytes, compUpload.bytes)
        // Double-check against fullBytes directly at the patch's coordinates.
        for (dy in 0 until 16) {
            for (dx in 0 until 16) {
                val expectedByte = fullBytes[(py * 16 + dy) * Heightmap.SIZE + (px * 16 + dx)]
                assertEquals(expectedByte, compUpload.bytes[dy * 16 + dx])
            }
        }
    }

    @Test
    fun initialAttachmentToAlreadyConsumedHeightmapMarksAllLoadedPatchesDirty() {
        val h = Heightmap()
        h.put(TerrainPatch(2, 3, FloatArray(256) { 28f }))
        h.put(TerrainPatch(3, 3, FloatArray(256) { 30f }))
        // Simulate another renderer already consuming the dirty patch flags.
        val consumed = h.consumeDirtyPatches()
        assertTrue(consumed.any { it })
        assertFalse(h.isPatchDirty(2, 3))
        assertFalse(h.isPatchDirty(3, 3))

        val sink = RecordingTerrainSink()
        val updater =
            GlesTerrainChunkUpdater(
                sink = sink,
                defaultStep = TerrainLodPolicy.STEP_FULL,
                defaultMaxChunksPerFrame = TerrainChunkGrid.CHUNK_COUNT,
            )
        val rebuilt = updater.update(h, testTerrainInfo(), gridX = 1000, gridY = 1000, nowNanos = 0L)
        assertTrue("Initial attach must build chunks for already-loaded patches", rebuilt > 0)
        assertTrue(updater.isReady)
        assertEquals(rebuilt, updater.activeChunkCount)
    }

    @Test
    fun perFrameChunkBudgetDrainsInitialLoadAndStrideChangesAcrossFrames() {
        val h = populateFullHeightmap()
        val info = testTerrainInfo()
        val sink = RecordingTerrainSink()
        val budget = 8
        val updater =
            GlesTerrainChunkUpdater(
                sink = sink,
                throttle = TerrainRebuildThrottle(cooldownNanos = 1_000_000_000L),
                defaultStep = TerrainLodPolicy.STEP_FULL,
                defaultMaxChunksPerFrame = budget,
            )

        var now = 0L
        var totalBuilt = 0
        for (frame in 1..8) {
            val rebuilt = updater.update(h, info, gridX = 1000, gridY = 1000, nowNanos = now, step = TerrainLodPolicy.STEP_FULL)
            assertEquals("Frame $frame must build exactly $budget chunks", budget, rebuilt)
            assertTrue("isReady must become true as soon as first chunk uploads", updater.isReady)
            totalBuilt += rebuilt
            assertEquals(TerrainChunkGrid.CHUNK_COUNT - totalBuilt, updater.pendingChunkCount)
            now += 16_666_667L
        }
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, updater.activeChunkCount)
        assertEquals(0, updater.pendingChunkCount)
        assertEquals(
            "Frame 9 with no dirty chunks must do zero work",
            0,
            updater.update(h, info, gridX = 1000, gridY = 1000, nowNanos = now, step = TerrainLodPolicy.STEP_FULL),
        )

        // Stride change before MIN_STRIDE_REBUILD_INTERVAL_NANOS is deferred.
        assertEquals(
            0,
            updater.update(h, info, gridX = 1000, gridY = 1000, nowNanos = 500_000_000L, step = TerrainLodPolicy.STEP_MEDIUM),
        )

        // Stride change after interval drains 8 chunks per frame, reallocating each chunk via uploadChunk.
        sink.resetFrameCounters()
        now = TerrainLodPolicy.MIN_STRIDE_REBUILD_INTERVAL_NANOS + 100_000_000L
        for (frame in 1..8) {
            val rebuilt =
                updater.update(
                    h,
                    info,
                    gridX = 1000,
                    gridY = 1000,
                    nowNanos = now,
                    step = TerrainLodPolicy.STEP_MEDIUM,
                )
            assertEquals("Stride transition frame $frame must respect budget", budget, rebuilt)
            now += 16_666_667L
        }
        assertEquals(TerrainLodPolicy.STEP_MEDIUM, updater.currentStep)
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, sink.uploadedChunks.size)
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, sink.destroyedHandles.size)
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, sink.liveHandles.size)
        assertEquals("Stride-only rebuild must not re-upload composition texture", 0, sink.compositionUploads.size)
    }

    @Test
    fun regionParameterChangeTriggersFullCompositionReupload() {
        val h = populateFullHeightmap()
        val infoA = testTerrainInfo(startOffset = 0f)
        val infoB = testTerrainInfo(startOffset = 5f)
        val sink = RecordingTerrainSink()
        val updater =
            GlesTerrainChunkUpdater(
                sink = sink,
                defaultMaxChunksPerFrame = TerrainChunkGrid.CHUNK_COUNT,
            )

        assertEquals(TerrainChunkGrid.CHUNK_COUNT, updater.update(h, infoA, gridX = 1000, gridY = 1000, nowNanos = 0L))
        sink.resetFrameCounters()

        // Changing startHeights without a heightmap version bump must still refresh full composition.
        assertEquals(0, updater.update(h, infoB, gridX = 1000, gridY = 1000, nowNanos = 100_000_000L))
        assertEquals(1, sink.compositionUploads.size)
        assertTrue(sink.compositionUploads.single().fullUpload)
        assertEquals(TerrainComposition.DirtyRect(0, 0, 256, 256), sink.compositionUploads.single().rect)
    }

    @Test
    fun destroyAndContextLostReleaseResourcesWithoutLeaking() {
        val h = populateFullHeightmap()
        val info = testTerrainInfo()
        val sink = RecordingTerrainSink()
        val updater =
            GlesTerrainChunkUpdater(
                sink = sink,
                defaultMaxChunksPerFrame = TerrainChunkGrid.CHUNK_COUNT,
            )

        assertEquals(TerrainChunkGrid.CHUNK_COUNT, updater.update(h, info, gridX = 1000, gridY = 1000, nowNanos = 0L))
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, sink.liveHandles.size)
        assertTrue(updater.isReady)

        // destroy() must delete every chunk handle.
        updater.destroy()
        assertFalse(updater.isReady)
        assertEquals(0, updater.activeChunkCount)
        assertEquals(0, sink.liveHandles.size)
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, sink.destroyedHandles.size)

        // Re-attaching after destroy rebuilds cleanly (even though dirty patches were already consumed).
        sink.destroyedHandles.clear()
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, updater.update(h, info, gridX = 1000, gridY = 1000, nowNanos = 1_000_000_000L))
        assertTrue(updater.isReady)

        // handleContextLost() drops handles without issuing GL delete calls, then rebuilds cleanly.
        updater.handleContextLost()
        assertFalse(updater.isReady)
        assertEquals(0, updater.activeChunkCount)
        assertEquals("handleContextLost must not call destroyChunk", 0, sink.destroyedHandles.size)

        assertEquals(TerrainChunkGrid.CHUNK_COUNT, updater.update(h, info, gridX = 1000, gridY = 1000, nowNanos = 2_000_000_000L))
        assertTrue(updater.isReady)
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, updater.activeChunkCount)
    }

    @Test
    fun chunkSeamsMatchAcrossAll64BoundariesAtAllStrides() {
        val h = populateFullHeightmap()
        val heights = h.snapshotHeights()
        for (step in listOf(TerrainLodPolicy.STEP_FULL, TerrainLodPolicy.STEP_MEDIUM, TerrainLodPolicy.STEP_COARSE)) {
            val meshes = Array(TerrainChunkGrid.CHUNK_COUNT) { idx ->
                val cx = idx % TerrainChunkGrid.CHUNKS_PER_EDGE
                val cy = idx / TerrainChunkGrid.CHUNKS_PER_EDGE
                TerrainChunkGrid.buildChunkMesh(heights, cx, cy, step = step)
            }
            for (cy in 0 until TerrainChunkGrid.CHUNKS_PER_EDGE) {
                for (cx in 0 until TerrainChunkGrid.CHUNKS_PER_EDGE) {
                    val b = TerrainChunkGrid.chunkBounds(cx, cy)
                    val w = (b.xEnd - b.xStart + step - 1) / step + 1
                    val hSamples = (b.yEnd - b.yStart + step - 1) / step + 1
                    val mesh = meshes[TerrainChunkGrid.chunkIndex(cx, cy)]
                    assertTrue("Chunk ($cx,$cy) step=$step exceeds skirted 33x33 USHORT limit", mesh.vertexCount <= 1221)

                    if (cx + 1 < TerrainChunkGrid.CHUNKS_PER_EDGE) {
                        val right = meshes[TerrainChunkGrid.chunkIndex(cx + 1, cy)]
                        val rb = TerrainChunkGrid.chunkBounds(cx + 1, cy)
                        val rw = (rb.xEnd - rb.xStart + step - 1) / step + 1
                        for (lj in 0 until hSamples) {
                            val lv = lj * w + (w - 1)
                            val rv = lj * rw
                            for (c in 0 until 3) {
                                assertEquals(mesh.positions[lv * 3 + c], right.positions[rv * 3 + c], 1e-6f)
                                assertEquals(mesh.normals[lv * 3 + c], right.normals[rv * 3 + c], 1e-6f)
                            }
                            for (c in 0 until 2) {
                                assertEquals(mesh.uvs[lv * 2 + c], right.uvs[rv * 2 + c], 1e-6f)
                            }
                        }
                    }
                    if (cy + 1 < TerrainChunkGrid.CHUNKS_PER_EDGE) {
                        val top = meshes[TerrainChunkGrid.chunkIndex(cx, cy + 1)]
                        for (li in 0 until w) {
                            val bv = (hSamples - 1) * w + li
                            val tv = li
                            for (c in 0 until 3) {
                                assertEquals(mesh.positions[bv * 3 + c], top.positions[tv * 3 + c], 1e-6f)
                                assertEquals(mesh.normals[bv * 3 + c], top.normals[tv * 3 + c], 1e-6f)
                            }
                            for (c in 0 until 2) {
                                assertEquals(mesh.uvs[bv * 2 + c], top.uvs[tv * 2 + c], 1e-6f)
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun singlePatchUpdateAvoidsFullRegionRebuildAndCutsVertexAndCompositionWork() {
        val h = populateFullHeightmap()
        val info = testTerrainInfo()
        val sink = RecordingTerrainSink()
        val updater =
            GlesTerrainChunkUpdater(
                sink = sink,
                throttle = TerrainRebuildThrottle(cooldownNanos = 0L),
                defaultStep = TerrainLodPolicy.STEP_FULL,
                defaultMaxChunksPerFrame = TerrainChunkGrid.CHUNK_COUNT,
            )
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, updater.update(h, info, gridX = 1000, gridY = 1000, nowNanos = 0L))

        val n = Heightmap.SIZE
        val fullVertCount = n * n
        val fullCompVals = FloatArray(n * n)
        val fullCompBytes = ByteArray(n * n)
        val compParams = TerrainComposition.Params(info.startHeights, info.heightRanges, 1000.0 * 256.0, 1000.0 * 256.0)

        // Verify single-patch dirty-chunk updates avoid full-region rebuilds across repeated edits.
        val patchHeights = FloatArray(256) { 35f }
        var chunkVerts = 0
        var chunkVertBytes = 0L
        var chunkCompBytes = 0
        for (iter in 0 until 25) {
            patchHeights[0] = 30f + iter
            h.put(TerrainPatch(4, 4, patchHeights))
            sink.resetFrameCounters()
            val rebuilt = updater.update(h, info, gridX = 1000, gridY = 1000, nowNanos = (iter + 10) * 1_000_000L)
            assertTrue("Regression: single-patch edit rebuilt $rebuilt chunks (> 4)", rebuilt in 1..4)
            assertEquals("Single-patch edit must not reallocate chunk VBOs", 0, sink.uploadedChunks.size)
            chunkVerts = sink.totalVerticesUploaded
            chunkVertBytes = sink.totalVertexBytesUploaded
            chunkCompBytes = sink.compositionUploads.single().bytes.size
        }

        // Compare against legacy full-region vertex/composition upload counts.
        val snap = h.snapshotHeights()
        val composed = TerrainComposition.compose(snap, n, compParams, fullCompVals)
        val fullBytes = TerrainComposition.toBytes(composed, fullCompBytes)
        val fullVertBytes = fullVertCount.toLong() * GlesGeometryBuilder.STATIC_STRIDE

        // Structural guarantees: >= 13x fewer vertices/bytes (with edge skirts) and 256x fewer composition bytes uploaded.
        assertEquals(65_536, fullVertCount)
        assertEquals(n * n, fullBytes.size)
        assertTrue(
            "Expected >= 13x vertex reduction: chunkVerts=$chunkVerts vs fullVertCount=$fullVertCount",
            fullVertCount / chunkVerts >= 13,
        )
        assertTrue(
            "Expected >= 13x vertex byte reduction: chunkVertBytes=$chunkVertBytes vs fullVertBytes=$fullVertBytes",
            fullVertBytes / chunkVertBytes >= 13L,
        )
        assertEquals(256, chunkCompBytes)
    }

    @Test
    fun initialAttachAndContextLossWithSingleConcurrentlyDirtyPatchStillBuildAllLoadedChunks() {
        val h = populateFullHeightmap()
        val info = testTerrainInfo()
        // Simulate another renderer (e.g. Filament) consuming all dirty patches before fallback.
        val consumed = h.consumeDirtyPatches()
        assertTrue(consumed.any { it })

        // A single new patch arrives right before GLES initial attach.
        h.put(TerrainPatch(5, 6, FloatArray(256) { 42f }))

        val sink = RecordingTerrainSink()
        val updater =
            GlesTerrainChunkUpdater(
                sink = sink,
                throttle = TerrainRebuildThrottle(cooldownNanos = 0L),
                defaultStep = TerrainLodPolicy.STEP_FULL,
                defaultMaxChunksPerFrame = TerrainChunkGrid.CHUNK_COUNT,
            )

        val initialRebuilt = updater.update(h, info, gridX = 1000, gridY = 1000, nowNanos = 0L)
        assertEquals(
            "Initial attach with a single concurrently dirty patch must still build all 64 loaded chunks",
            TerrainChunkGrid.CHUNK_COUNT,
            initialRebuilt,
        )
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, updater.activeChunkCount)
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, sink.liveHandles.size)

        // Simulate EGL context loss followed by a single new patch arriving before recovery update.
        updater.handleContextLost()
        assertFalse(updater.isReady)
        assertEquals(0, updater.activeChunkCount)
        h.put(TerrainPatch(1, 2, FloatArray(256) { 38f }))

        val recoveredRebuilt = updater.update(h, info, gridX = 1000, gridY = 1000, nowNanos = 1_000_000_000L)
        assertEquals(
            "Post-handleContextLost() with a single concurrently dirty patch must still build all 64 loaded chunks",
            TerrainChunkGrid.CHUNK_COUNT,
            recoveredRebuilt,
        )
        assertTrue(updater.isReady)
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, updater.activeChunkCount)
    }

    @Test
    fun failedInitialCompositionUploadDoesNotRecordParamsAndRetriesFullUpload() {
        val h = populateFullHeightmap()
        val info = testTerrainInfo()
        val sink = RecordingTerrainSink().apply { compositionUploadSucceeds = false }
        val updater =
            GlesTerrainChunkUpdater(
                sink = sink,
                throttle = TerrainRebuildThrottle(cooldownNanos = 0L),
                defaultStep = TerrainLodPolicy.STEP_FULL,
                defaultMaxChunksPerFrame = TerrainChunkGrid.CHUNK_COUNT,
            )

        // First update: composition upload fails (returns false).
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, updater.update(h, info, gridX = 1000, gridY = 1000, nowNanos = 0L))
        assertEquals(1, sink.compositionUploads.size)
        assertTrue(sink.compositionUploads.single().fullUpload)
        assertEquals(TerrainComposition.DirtyRect(0, 0, 256, 256), sink.compositionUploads.single().rect)

        // Subsequent update with a single dirty patch while upload still fails must still request fullUpload = true.
        sink.resetFrameCounters()
        h.put(TerrainPatch(5, 6, FloatArray(256) { 44f }))
        val dirtyRebuilt = updater.update(h, info, gridX = 1000, gridY = 1000, nowNanos = 1_000_000_000L)
        assertTrue(dirtyRebuilt in 1..4)
        assertEquals(1, sink.compositionUploads.size)
        assertTrue(
            "Retry after failed initial upload must still request fullUpload = true",
            sink.compositionUploads.single().fullUpload,
        )
        assertEquals(TerrainComposition.DirtyRect(0, 0, 256, 256), sink.compositionUploads.single().rect)

        // Subsequent update without any new patch retries fullUpload = true and succeeds once sink recovers.
        sink.resetFrameCounters()
        sink.compositionUploadSucceeds = true
        assertEquals(0, updater.update(h, info, gridX = 1000, gridY = 1000, nowNanos = 2_000_000_000L))
        assertEquals(1, sink.compositionUploads.size)
        assertTrue(
            "Retry without a new patch after failed upload must request fullUpload = true",
            sink.compositionUploads.single().fullUpload,
        )
        assertEquals(TerrainComposition.DirtyRect(0, 0, 256, 256), sink.compositionUploads.single().rect)

        // Once the full upload succeeded and params were recorded, a single patch edit uses sub-rect upload.
        sink.resetFrameCounters()
        h.put(TerrainPatch(3, 4, FloatArray(256) { 46f }))
        val subRectRebuilt = updater.update(h, info, gridX = 1000, gridY = 1000, nowNanos = 3_000_000_000L)
        assertTrue(subRectRebuilt in 1..4)
        assertEquals(1, sink.compositionUploads.size)
        assertFalse(
            "After a successful full upload, single patch edits must use partial sub-rect uploads",
            sink.compositionUploads.single().fullUpload,
        )
        assertEquals(TerrainComposition.DirtyRect(3 * 16, 4 * 16, 16, 16), sink.compositionUploads.single().rect)
    }

    @Test
    fun distanceLodRingsPrioritizeNearestChunksRespectEs2MinStepAndConverge() {
        val h = populateFullHeightmap()
        val info = testTerrainInfo()
        val sink = RecordingTerrainSink()
        val budget = 8
        val updater =
            GlesTerrainChunkUpdater(
                sink = sink,
                throttle = TerrainRebuildThrottle(cooldownNanos = 1_000_000_000L),
                defaultStep = TerrainLodPolicy.STEP_FULL,
                defaultMaxChunksPerFrame = budget,
            )

        // Camera at chunk (0, 0) corner: (16, 16, 25).
        val camX = 16f
        val camY = 16f
        val camZ = 25f
        var now = 0L
        var firstFrameNearBuilt = false
        for (frame in 1..8) {
            val rebuilt =
                updater.update(
                    h = h,
                    info = info,
                    gridX = 1000,
                    gridY = 1000,
                    nowNanos = now,
                    maxChunksPerFrame = budget,
                    camX = camX,
                    camY = camY,
                    camZ = camZ,
                    effectiveLodFactor = GraphicsPreset.ULTRA.lodFactor,
                    budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
                    minStep = TerrainLodPolicy.STEP_FULL,
                )
            assertEquals("Frame $frame must respect maxChunksPerFrame=$budget", budget, rebuilt)
            if (frame == 1) {
                // Chunk (0, 0) is nearest to camera and must be built on frame 1 at step = 1,
                // while far corner chunk (7, 7) must not be built yet.
                assertEquals(TerrainLodPolicy.STEP_FULL, updater.appliedStepForChunk(TerrainChunkGrid.chunkIndex(0, 0)))
                assertEquals(0, updater.appliedStepForChunk(TerrainChunkGrid.chunkIndex(7, 7)))
                firstFrameNearBuilt = true
            }
            now += 16_666_667L
        }
        assertTrue(firstFrameNearBuilt)
        assertEquals(0, updater.pendingChunkCount)
        assertEquals(TerrainLodPolicy.STEP_FULL, updater.appliedStepForChunk(TerrainChunkGrid.chunkIndex(0, 0)))
        assertEquals(TerrainLodPolicy.STEP_MEDIUM, updater.appliedStepForChunk(TerrainChunkGrid.chunkIndex(3, 0)))
        assertEquals(TerrainLodPolicy.STEP_COARSE, updater.appliedStepForChunk(TerrainChunkGrid.chunkIndex(7, 7)))

        // OpenGL ES 2.0 enforces minStep = 2 even directly under the camera.
        val es2Sink = RecordingTerrainSink()
        val es2Updater =
            GlesTerrainChunkUpdater(
                sink = es2Sink,
                throttle = TerrainRebuildThrottle(cooldownNanos = 1_000_000_000L),
                defaultStep = TerrainLodPolicy.STEP_MEDIUM,
                defaultMaxChunksPerFrame = TerrainChunkGrid.CHUNK_COUNT,
            )
        val es2Rebuilt =
            es2Updater.update(
                h = h,
                info = info,
                gridX = 1000,
                gridY = 1000,
                nowNanos = 0L,
                camX = camX,
                camY = camY,
                camZ = camZ,
                effectiveLodFactor = GraphicsPreset.ULTRA.lodFactor,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
                minStep = TerrainLodPolicy.STEP_MEDIUM,
            )
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, es2Rebuilt)
        assertEquals(TerrainLodPolicy.STEP_MEDIUM, es2Updater.appliedStepForChunk(TerrainChunkGrid.chunkIndex(0, 0)))
        assertEquals(TerrainLodPolicy.STEP_COARSE, es2Updater.appliedStepForChunk(TerrainChunkGrid.chunkIndex(7, 7)))
    }

    @Test
    fun resolveMaxChunksPerFrameScalesByTierEsVersionGovernorAndBatterySaver() {
        // FULL budget on ES 3.0 STANDARD/HIGH_END without Battery Saver -> 8 chunks/frame.
        assertEquals(
            GlesTerrainChunkUpdater.DEFAULT_MAX_CHUNKS_PER_FRAME,
            GlesTerrainChunkUpdater.resolveMaxChunksPerFrame(
                deviceTier = DeviceTier.STANDARD,
                isEs3 = true,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
                batterySaverEnabled = false,
            ),
        )
        assertEquals(
            GlesTerrainChunkUpdater.DEFAULT_MAX_CHUNKS_PER_FRAME,
            GlesTerrainChunkUpdater.resolveMaxChunksPerFrame(
                deviceTier = DeviceTier.HIGH_END,
                isEs3 = true,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
                batterySaverEnabled = false,
            ),
        )

        // BALANCED budget on ES 3.0 STANDARD/HIGH_END -> 4 chunks/frame.
        assertEquals(
            GlesTerrainChunkUpdater.BALANCED_MAX_CHUNKS_PER_FRAME,
            GlesTerrainChunkUpdater.resolveMaxChunksPerFrame(
                deviceTier = DeviceTier.STANDARD,
                isEs3 = true,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.BALANCED,
                batterySaverEnabled = false,
            ),
        )
        assertEquals(
            GlesTerrainChunkUpdater.BALANCED_MAX_CHUNKS_PER_FRAME,
            GlesTerrainChunkUpdater.resolveMaxChunksPerFrame(
                deviceTier = DeviceTier.HIGH_END,
                isEs3 = true,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.BALANCED,
                batterySaverEnabled = false,
            ),
        )

        // CONSTRAINED, ES 2.0, CONSERVE, or Battery Saver -> 2 chunks/frame.
        assertEquals(
            GlesTerrainChunkUpdater.CONSTRAINED_MAX_CHUNKS_PER_FRAME,
            GlesTerrainChunkUpdater.resolveMaxChunksPerFrame(
                deviceTier = DeviceTier.CONSTRAINED,
                isEs3 = true,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
                batterySaverEnabled = false,
            ),
        )
        assertEquals(
            GlesTerrainChunkUpdater.CONSTRAINED_MAX_CHUNKS_PER_FRAME,
            GlesTerrainChunkUpdater.resolveMaxChunksPerFrame(
                deviceTier = DeviceTier.HIGH_END,
                isEs3 = false,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
                batterySaverEnabled = false,
            ),
        )
        assertEquals(
            GlesTerrainChunkUpdater.CONSTRAINED_MAX_CHUNKS_PER_FRAME,
            GlesTerrainChunkUpdater.resolveMaxChunksPerFrame(
                deviceTier = DeviceTier.HIGH_END,
                isEs3 = true,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.CONSERVE,
                batterySaverEnabled = false,
            ),
        )
        assertEquals(
            GlesTerrainChunkUpdater.CONSTRAINED_MAX_CHUNKS_PER_FRAME,
            GlesTerrainChunkUpdater.resolveMaxChunksPerFrame(
                deviceTier = DeviceTier.HIGH_END,
                isEs3 = true,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
                batterySaverEnabled = true,
            ),
        )
    }

    @Test
    fun updaterRespectsTierScaledMaxChunksPerFrameBudget() {
        val h = populateFullHeightmap()
        val info = testTerrainInfo()
        val sink = RecordingTerrainSink()
        val updater =
            GlesTerrainChunkUpdater(
                sink = sink,
                throttle = TerrainRebuildThrottle(cooldownNanos = 1_000_000_000L),
                defaultStep = TerrainLodPolicy.STEP_FULL,
            )

        val balancedBudget =
            GlesTerrainChunkUpdater.resolveMaxChunksPerFrame(
                deviceTier = DeviceTier.STANDARD,
                isEs3 = true,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.BALANCED,
                batterySaverEnabled = false,
            )
        val constrainedBudget =
            GlesTerrainChunkUpdater.resolveMaxChunksPerFrame(
                deviceTier = DeviceTier.CONSTRAINED,
                isEs3 = true,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
                batterySaverEnabled = false,
            )

        val frame1 =
            updater.update(
                h = h,
                info = info,
                gridX = 1000,
                gridY = 1000,
                nowNanos = 0L,
                maxChunksPerFrame = balancedBudget,
            )
        assertEquals(4, frame1)
        assertEquals(TerrainChunkGrid.CHUNK_COUNT - 4, updater.pendingChunkCount)

        val frame2 =
            updater.update(
                h = h,
                info = info,
                gridX = 1000,
                gridY = 1000,
                nowNanos = 16_666_667L,
                maxChunksPerFrame = constrainedBudget,
            )
        assertEquals(2, frame2)
        assertEquals(TerrainChunkGrid.CHUNK_COUNT - 6, updater.pendingChunkCount)
    }

    @Test
    fun terrainChunkVisibilityCullsOffScreenAndOutOfRangeChunksAndFallsBackWhenCullerIsNull() {
        // Camera at region center looking east (+X) with a 100m draw distance.
        val eye = Vec3(128f, 128f, 30f)
        val pose =
            CameraPose(
                eye = eye,
                center = Vec3(148f, 128f, 30f),
                up = Vec3(0f, 0f, 1f),
                fovYDegrees = 60f,
            )
        val culler = FrustumCuller.fromCamera(pose = pose, aspect = 16f / 9f, near = 0.2f, far = 256f)
        val halfFlat = Vec3(16f, 16f, 1e-4f)

        // Chunk directly ahead within draw distance is visible.
        assertTrue(
            isGlesTerrainChunkVisible(
                boundsCenter = Vec3(176f, 128f, 22f),
                boundsHalfExtents = halfFlat,
                cameraX = eye.x,
                cameraY = eye.y,
                cameraZ = eye.z,
                frustumCuller = culler,
                maxDrawDistance = 100f,
            ),
        )

        // Chunk behind the camera is culled by frustum.
        assertFalse(
            isGlesTerrainChunkVisible(
                boundsCenter = Vec3(48f, 128f, 22f),
                boundsHalfExtents = halfFlat,
                cameraX = eye.x,
                cameraY = eye.y,
                cameraZ = eye.z,
                frustumCuller = culler,
                maxDrawDistance = 256f,
            ),
        )

        // Chunk ahead of camera but completely beyond maxDrawDistance is culled by distance.
        // Center at x=240 with halfX=16 -> closest edge x=224 -> 96m away from x=128 > 80m.
        assertFalse(
            isGlesTerrainChunkVisible(
                boundsCenter = Vec3(240f, 128f, 22f),
                boundsHalfExtents = halfFlat,
                cameraX = eye.x,
                cameraY = eye.y,
                cameraZ = eye.z,
                frustumCuller = culler,
                maxDrawDistance = 80f,
            ),
        )

        // Chunk whose center is beyond maxDrawDistance (112m) but whose near edge (96m) is inside
        // maxDrawDistance (100m) remains visible so edges never pop prematurely.
        assertTrue(
            isGlesTerrainChunkVisible(
                boundsCenter = Vec3(240f, 128f, 22f),
                boundsHalfExtents = halfFlat,
                cameraX = eye.x,
                cameraY = eye.y,
                cameraZ = eye.z,
                frustumCuller = culler,
                maxDrawDistance = 100f,
            ),
        )

        // Grazing flat chunk right at camera Z stays visible thanks to vertical padding.
        assertTrue(
            isGlesTerrainChunkVisible(
                boundsCenter = Vec3(176f, 128f, eye.z),
                boundsHalfExtents = halfFlat,
                cameraX = eye.x,
                cameraY = eye.y,
                cameraZ = eye.z,
                frustumCuller = culler,
                maxDrawDistance = 100f,
            ),
        )

        // Null frustumCuller + infinite draw distance (cubemap capture fallback) retains all 64 chunks.
        var cubemapVisibleCount = 0
        var normalVisibleCount = 0
        for (cy in 0 until TerrainChunkGrid.CHUNKS_PER_EDGE) {
            for (cx in 0 until TerrainChunkGrid.CHUNKS_PER_EDGE) {
                val center = Vec3(cx * 32f + 16f, cy * 32f + 16f, 22f)
                if (isGlesTerrainChunkVisible(
                        boundsCenter = center,
                        boundsHalfExtents = halfFlat,
                        cameraX = eye.x,
                        cameraY = eye.y,
                        cameraZ = eye.z,
                        frustumCuller = null,
                        maxDrawDistance = Float.POSITIVE_INFINITY,
                    )
                ) {
                    cubemapVisibleCount++
                }
                if (isGlesTerrainChunkVisible(
                        boundsCenter = center,
                        boundsHalfExtents = halfFlat,
                        cameraX = eye.x,
                        cameraY = eye.y,
                        cameraZ = eye.z,
                        frustumCuller = culler,
                        maxDrawDistance = 100f,
                    )
                ) {
                    normalVisibleCount++
                }
            }
        }
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, cubemapVisibleCount)
        assertTrue(
            "Expected frustum + distance culling to skip most chunks, drew $normalVisibleCount/64",
            normalVisibleCount in 1..24,
        )

        // Non-finite bounds conservatively return true.
        assertTrue(
            isGlesTerrainChunkVisible(
                boundsCenter = Vec3(Float.NaN, 128f, 22f),
                boundsHalfExtents = halfFlat,
                cameraX = eye.x,
                cameraY = eye.y,
                cameraZ = eye.z,
                frustumCuller = culler,
                maxDrawDistance = 50f,
            ),
        )
    }

    @Test
    fun clearingPopulatedHeightmapDestroysChunksOnceResetsReadinessAndRebuildsNewRegion() {
        val h = populateFullHeightmap()
        val info = testTerrainInfo()
        val sink = RecordingTerrainSink()
        val updater =
            GlesTerrainChunkUpdater(
                sink = sink,
                throttle = TerrainRebuildThrottle(cooldownNanos = 1_000_000_000L),
                defaultStep = TerrainLodPolicy.STEP_FULL,
                defaultMaxChunksPerFrame = TerrainChunkGrid.CHUNK_COUNT,
            )

        assertEquals(TerrainChunkGrid.CHUNK_COUNT, updater.update(h, info, gridX = 1000, gridY = 1000, nowNanos = 0L))
        assertTrue(updater.isReady)
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, updater.activeChunkCount)
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, sink.liveHandles.size)

        // Clearing heightmap destroys all chunk VBOs once and transitions isReady true -> false.
        h.clear()
        sink.resetFrameCounters()
        val hadTerrain = updater.isReady
        assertEquals(0, updater.update(h, info, gridX = 1001, gridY = 1000, nowNanos = 16_000_000L))
        assertTrue("Shadow cache invalidation requires hadTerrain && !isReady transition", hadTerrain && !updater.isReady)
        assertEquals(0, updater.activeChunkCount)
        assertEquals(0, updater.pendingChunkCount)
        assertTrue(sink.liveHandles.isEmpty())
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, sink.destroyedHandles.size)
        for (idx in 0 until TerrainChunkGrid.CHUNK_COUNT) {
            assertEquals(0, updater.appliedStepForChunk(idx))
        }

        // Repeated empty frames must stay no-ops without additional chunk destructions.
        val hadTerrainBeforeRepeat = updater.isReady
        assertEquals(0, updater.update(h, info, gridX = 1001, gridY = 1000, nowNanos = 32_000_000L))
        assertFalse(hadTerrainBeforeRepeat)
        assertFalse(updater.isReady)
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, sink.destroyedHandles.size)

        // Incoming patches from the new region rebuild immediately with a full composition upload.
        // Heightmap.clear() marks all patches dirty, so the full grid rebuilds cleanly on the next region.
        h.put(TerrainPatch(0, 0, FloatArray(256) { 30f }))
        sink.resetFrameCounters()
        val rebuilt = updater.update(h, info, gridX = 1001, gridY = 1000, nowNanos = 48_000_000L)
        assertEquals("New region must rebuild cleanly after clear", TerrainChunkGrid.CHUNK_COUNT, rebuilt)
        assertTrue(updater.isReady)
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, updater.activeChunkCount)
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, sink.liveHandles.size)
        assertEquals(1, sink.compositionUploads.size)
        assertTrue("First upload after zero-patch clear must be a full composition upload", sink.compositionUploads.single().fullUpload)
    }

    @Test
    fun clearingHeightmapMidDrainResetsPendingDirtyStateAndThrottle() {
        val h = populateFullHeightmap()
        val info = testTerrainInfo()
        val sink = RecordingTerrainSink()
        val budget = 8
        val updater =
            GlesTerrainChunkUpdater(
                sink = sink,
                throttle = TerrainRebuildThrottle(cooldownNanos = 1_000_000_000L),
                defaultStep = TerrainLodPolicy.STEP_FULL,
                defaultMaxChunksPerFrame = budget,
            )

        assertEquals(budget, updater.update(h, info, gridX = 1000, gridY = 1000, nowNanos = 0L))
        assertEquals(budget, updater.activeChunkCount)
        assertEquals(TerrainChunkGrid.CHUNK_COUNT - budget, updater.pendingChunkCount)

        h.clear()
        assertEquals(0, updater.update(h, info, gridX = 1002, gridY = 1000, nowNanos = 16_000_000L))
        assertFalse(updater.isReady)
        assertEquals(0, updater.activeChunkCount)
        assertEquals(0, updater.pendingChunkCount)
        assertTrue(sink.liveHandles.isEmpty())
        assertEquals(budget, sink.destroyedHandles.size)

        // New region patch arrives within the prior cooldown: consume clear's full-dirty mask so only
        // patch (0, 0) is dirty, proving both throttle reset and absence of stale pending chunks.
        val _ = h.consumeDirtyPatches()
        h.put(TerrainPatch(0, 0, FloatArray(256) { 28f }))
        val rebuilt = updater.update(h, info, gridX = 1002, gridY = 1000, nowNanos = 32_000_000L)
        assertTrue(rebuilt in 1..4)
        assertEquals(0, updater.pendingChunkCount)
        assertEquals(rebuilt, updater.activeChunkCount)
        assertEquals(rebuilt, sink.liveHandles.size)
    }

    @Test
    fun failingNearestChunkWithCameraIsSkippedWithinFrameAndRetriedNextFrame() {
        val h = populateFullHeightmap()
        val info = testTerrainInfo()
        val nearestIdx = TerrainChunkGrid.chunkIndex(0, 0)
        val sink = RecordingTerrainSink().apply {
            failUploadForChunk = { idx -> idx == nearestIdx }
        }
        val budget = 4
        val updater =
            GlesTerrainChunkUpdater(
                sink = sink,
                throttle = TerrainRebuildThrottle(cooldownNanos = 1_000_000_000L),
                defaultStep = TerrainLodPolicy.STEP_FULL,
                defaultMaxChunksPerFrame = budget,
            )

        val camX = 16f
        val camY = 16f
        val camZ = 25f
        val frame1Rebuilt =
            updater.update(
                h = h,
                info = info,
                gridX = 1000,
                gridY = 1000,
                nowNanos = 0L,
                maxChunksPerFrame = budget,
                camX = camX,
                camY = camY,
                camZ = camZ,
            )
        assertEquals("Other dirty chunks must still drain up to budget", budget, frame1Rebuilt)
        assertEquals(
            "Failing nearest chunk must be attempted only once in frame 1",
            1,
            sink.uploadAttemptedChunkIndices.count { it == nearestIdx },
        )
        assertEquals(
            "Frame 1 must attempt the failing chunk once plus budget succeeding chunks",
            budget + 1,
            sink.uploadAttemptedChunkIndices.size,
        )
        assertEquals(nearestIdx, sink.uploadAttemptedChunkIndices.first())
        assertEquals(0, updater.appliedStepForChunk(nearestIdx))
        assertEquals(budget, updater.activeChunkCount)
        assertEquals(TerrainChunkGrid.CHUNK_COUNT - budget, updater.pendingChunkCount)

        // Once upload recovers, the next frame retries the failed nearest chunk first and succeeds.
        sink.failUploadForChunk = { false }
        sink.resetFrameCounters()
        val frame2Rebuilt =
            updater.update(
                h = h,
                info = info,
                gridX = 1000,
                gridY = 1000,
                nowNanos = 16_666_667L,
                maxChunksPerFrame = budget,
                camX = camX,
                camY = camY,
                camZ = camZ,
            )
        assertEquals(budget, frame2Rebuilt)
        assertEquals(
            "Failed nearest chunk must remain dirty and be retried first on the next frame",
            nearestIdx,
            sink.uploadAttemptedChunkIndices.first(),
        )
        assertEquals(TerrainLodPolicy.STEP_FULL, updater.appliedStepForChunk(nearestIdx))
        assertEquals(budget * 2, updater.activeChunkCount)
        assertEquals(TerrainChunkGrid.CHUNK_COUNT - budget * 2, updater.pendingChunkCount)
    }

    @Test
    fun failingChunkWithoutCameraIsSkippedWithinFrameAndRetriedNextFrame() {
        val h = Heightmap()
        h.put(TerrainPatch(0, 0, FloatArray(256) { 24f }))
        h.put(TerrainPatch(4, 0, FloatArray(256) { 26f }))
        val expectedDirtyChunks = TerrainChunkGrid.dirtyChunksForPatches(
            BooleanArray(Heightmap.PATCHES_PER_EDGE * Heightmap.PATCHES_PER_EDGE).apply {
                this[0] = true
                this[4] = true
            },
        )
        val expectedDirtyCount = expectedDirtyChunks.count { it }
        assertTrue("Expected at least 2 dirty chunks", expectedDirtyCount >= 2)

        val failingIdx = TerrainChunkGrid.chunkIndex(0, 0)
        val info = testTerrainInfo()
        val sink = RecordingTerrainSink().apply {
            failUploadForChunk = { idx -> idx == failingIdx }
        }
        val updater =
            GlesTerrainChunkUpdater(
                sink = sink,
                throttle = TerrainRebuildThrottle(cooldownNanos = 1_000_000_000L),
                defaultStep = TerrainLodPolicy.STEP_FULL,
                defaultMaxChunksPerFrame = TerrainChunkGrid.CHUNK_COUNT,
            )

        // Frame 1 without camera (round-robin): failing chunk is attempted once, other dirty chunks succeed.
        val frame1Rebuilt = updater.update(h, info, gridX = 1000, gridY = 1000, nowNanos = 0L)
        assertEquals(expectedDirtyCount - 1, frame1Rebuilt)
        assertEquals(
            "Failing chunk must be attempted only once in round-robin mode",
            1,
            sink.uploadAttemptedChunkIndices.count { it == failingIdx },
        )
        assertEquals(expectedDirtyCount, sink.uploadAttemptedChunkIndices.size)
        assertEquals(1, updater.pendingChunkCount)
        assertEquals(0, updater.appliedStepForChunk(failingIdx))

        // Frame 2: once upload succeeds, the remaining dirty chunk retries and clears pendingDirtyCount.
        sink.failUploadForChunk = { false }
        sink.resetFrameCounters()
        val frame2Rebuilt = updater.update(h, info, gridX = 1000, gridY = 1000, nowNanos = 16_666_667L)
        assertEquals(1, frame2Rebuilt)
        assertEquals(listOf(failingIdx), sink.uploadAttemptedChunkIndices)
        assertEquals(0, updater.pendingChunkCount)
        assertEquals(TerrainLodPolicy.STEP_FULL, updater.appliedStepForChunk(failingIdx))
    }

    @Test
    fun allDirtyChunksFailingAttemptsEachChunkOnceAndRetriesNextFrame() {
        val h = Heightmap()
        h.put(TerrainPatch(5, 6, FloatArray(256) { 32f }))
        val expectedDirtyPatches = BooleanArray(Heightmap.PATCHES_PER_EDGE * Heightmap.PATCHES_PER_EDGE)
        expectedDirtyPatches[6 * Heightmap.PATCHES_PER_EDGE + 5] = true
        val expectedDirtyCount = TerrainChunkGrid.dirtyChunksForPatches(expectedDirtyPatches).count { it }
        assertTrue("Single patch must dirty 1..4 chunks", expectedDirtyCount in 1..4)

        val info = testTerrainInfo()
        val sink = RecordingTerrainSink().apply {
            failUploadForChunk = { true }
        }
        val updater =
            GlesTerrainChunkUpdater(
                sink = sink,
                throttle = TerrainRebuildThrottle(cooldownNanos = 1_000_000_000L),
                defaultStep = TerrainLodPolicy.STEP_FULL,
                defaultMaxChunksPerFrame = TerrainChunkGrid.CHUNK_COUNT,
            )

        // Frame 1 with camera: all dirty chunks fail, each attempted exactly once (not 64 times).
        val camRebuilt =
            updater.update(
                h = h,
                info = info,
                gridX = 1000,
                gridY = 1000,
                nowNanos = 0L,
                camX = 80f,
                camY = 96f,
                camZ = 30f,
            )
        assertEquals(0, camRebuilt)
        assertEquals(expectedDirtyCount, sink.uploadAttemptedChunkIndices.size)
        assertEquals(expectedDirtyCount, sink.uploadAttemptedChunkIndices.distinct().size)
        assertEquals(expectedDirtyCount, updater.pendingChunkCount)
        assertFalse(updater.isReady)

        // Frame 2 without camera: still failing, each dirty chunk attempted once again.
        sink.resetFrameCounters()
        val roundRobinRebuilt = updater.update(h, info, gridX = 1000, gridY = 1000, nowNanos = 16_666_667L)
        assertEquals(0, roundRobinRebuilt)
        assertEquals(expectedDirtyCount, sink.uploadAttemptedChunkIndices.size)
        assertEquals(expectedDirtyCount, sink.uploadAttemptedChunkIndices.distinct().size)
        assertEquals(expectedDirtyCount, updater.pendingChunkCount)
        assertFalse(updater.isReady)

        // Frame 3: uploads recover; all previously failed chunks succeed on retry.
        sink.failUploadForChunk = { false }
        sink.resetFrameCounters()
        val recoveredRebuilt = updater.update(h, info, gridX = 1000, gridY = 1000, nowNanos = 33_333_334L)
        assertEquals(expectedDirtyCount, recoveredRebuilt)
        assertEquals(expectedDirtyCount, sink.uploadAttemptedChunkIndices.size)
        assertEquals(0, updater.pendingChunkCount)
        assertTrue(updater.isReady)
        assertEquals(expectedDirtyCount, updater.activeChunkCount)
    }
}
