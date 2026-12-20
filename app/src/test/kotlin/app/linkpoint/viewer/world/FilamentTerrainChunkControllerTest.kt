package app.linkpoint.viewer.world

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.model.TerrainInfo
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.terrain.Heightmap
import app.linkpoint.core.terrain.TerrainPatch
import app.linkpoint.core.terrain.TerrainRebuildThrottle
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class FilamentTerrainChunkControllerTest {
    private data class FakeFilamentChunk(
        val id: Int,
        val chunkIdx: Int,
        val vertexCount: Int,
        val indexCount: Int,
        var castShadows: Boolean,
    )

    private data class CompositionUploadCall(
        val info: TerrainInfo?,
        val gridX: Int,
        val gridY: Int,
        val startHeights: FloatArray?,
        val heightRanges: FloatArray?,
    )

    private class RecordingFilamentTerrainSink : FilamentTerrainChunkSink<FakeFilamentChunk> {
        private var nextId = 1
        val liveChunks = HashMap<Int, FakeFilamentChunk>()
        val uploadedChunkIndices = mutableListOf<Int>()
        val updatedChunkIndices = mutableListOf<Int>()
        val shadowToggleLog = mutableListOf<Pair<Int, Boolean>>()
        val destroyedIds = mutableListOf<Int>()
        val compositionUploads = mutableListOf<CompositionUploadCall>()
        var compositionUploadCount = 0

        override fun chunkVertexCount(chunk: FakeFilamentChunk): Int = chunk.vertexCount

        override fun chunkIndexCount(chunk: FakeFilamentChunk): Int = chunk.indexCount

        override fun updateChunkVertices(
            chunkIdx: Int,
            chunk: FakeFilamentChunk,
            face: MeshFace,
        ): Boolean {
            require(face.vertexCount <= 65535) { "Vertex count ${face.vertexCount} exceeds 16-bit USHORT" }
            updatedChunkIndices += chunkIdx
            return true
        }

        override fun uploadChunk(
            chunkIdx: Int,
            face: MeshFace,
            castShadows: Boolean,
        ): FakeFilamentChunk {
            require(face.vertexCount <= 65535) { "Vertex count ${face.vertexCount} exceeds 16-bit USHORT" }
            require(face.indices.all { it in 0 until face.vertexCount }) { "Indices out of bounds" }
            val chunk = FakeFilamentChunk(
                id = nextId++,
                chunkIdx = chunkIdx,
                vertexCount = face.vertexCount,
                indexCount = face.indices.size,
                castShadows = castShadows,
            )
            liveChunks[chunkIdx] = chunk
            uploadedChunkIndices += chunkIdx
            return chunk
        }

        override fun setChunkCastShadows(
            chunkIdx: Int,
            chunk: FakeFilamentChunk,
            castShadows: Boolean,
        ) {
            chunk.castShadows = castShadows
            shadowToggleLog += chunkIdx to castShadows
        }

        override fun destroyChunk(
            chunkIdx: Int,
            chunk: FakeFilamentChunk,
        ) {
            liveChunks.remove(chunkIdx)
            destroyedIds += chunk.id
        }

        override fun uploadComposition(
            heights: FloatArray,
            info: TerrainInfo?,
            gridX: Int,
            gridY: Int,
        ) {
            compositionUploadCount++
            compositionUploads += CompositionUploadCall(
                info = info,
                gridX = gridX,
                gridY = gridY,
                startHeights = info?.startHeights?.copyOf(),
                heightRanges = info?.heightRanges?.copyOf(),
            )
        }

        fun resetFrameCounters() {
            uploadedChunkIndices.clear()
            updatedChunkIndices.clear()
            shadowToggleLog.clear()
        }
    }

    private fun testTerrainInfo(): TerrainInfo = TerrainInfo(
        detailTextureIds = List(4) { FaceAppearance.NULL_ID },
        startHeights = floatArrayOf(10f, 12f, 11f, 13f),
        heightRanges = floatArrayOf(36f, 40f, 38f, 42f),
    )

    private fun populateFullHeightmap(): Heightmap {
        val h = Heightmap()
        for (py in 0 until Heightmap.PATCHES_PER_EDGE) {
            for (px in 0 until Heightmap.PATCHES_PER_EDGE) {
                val patchHeights = FloatArray(256) { idx ->
                    val lx = idx % 16
                    val ly = idx / 16
                    val x = px * 16 + lx
                    val y = py * 16 + ly
                    22f + 4f * sin(x * 0.06f) + 3f * cos(y * 0.08f)
                }
                h.put(TerrainPatch(px, py, patchHeights))
            }
        }
        return h
    }

    @Test
    fun enforcesPerFrameChunkBudgetNearestFirstAndConvergesAcrossFrames() {
        val h = populateFullHeightmap()
        val info = testTerrainInfo()
        val sink = RecordingFilamentTerrainSink()
        val budget = 6
        val controller = FilamentTerrainChunkController(
            sink = sink,
            throttle = TerrainRebuildThrottle(cooldownNanos = 1_000_000_000L),
            defaultMaxChunksPerFrame = budget,
        )

        val camX = 16f
        val camY = 16f
        val camZ = 25f
        val builtOrder = mutableListOf<Int>()
        var now = 0L
        var frames = 0
        while (frames < 20) {
            sink.resetFrameCounters()
            val result = controller.update(
                h = h,
                info = info,
                gridX = 1000,
                gridY = 1000,
                nowNanos = now,
                camX = camX,
                camY = camY,
                camZ = camZ,
                effectiveLodFactor = GraphicsPreset.ULTRA.lodFactor,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
            )
            assertTrue("Frame $frames rebuilt ${result.rebuiltChunks} > budget $budget", result.rebuiltChunks <= budget)
            builtOrder += sink.uploadedChunkIndices
            now += 16_666_667L
            frames++
            if (controller.pendingChunkCount == 0 && sink.liveChunks.size == TerrainChunkGrid.CHUNK_COUNT) break
        }

        assertEquals(TerrainChunkGrid.CHUNK_COUNT, sink.liveChunks.size)
        assertEquals(0, controller.pendingChunkCount)
        assertEquals(1, sink.compositionUploadCount)

        // Verify chunk (0, 0) was built first (distance = 0) and chunk (7, 7) was built last.
        assertEquals(TerrainChunkGrid.chunkIndex(0, 0), builtOrder.first())
        assertEquals(TerrainChunkGrid.chunkIndex(7, 7), builtOrder.last())

        // Verify per-chunk target strides converged across rings.
        assertEquals(TerrainLodPolicy.STEP_FULL, controller.appliedStepForChunk(TerrainChunkGrid.chunkIndex(0, 0)))
        assertEquals(TerrainLodPolicy.STEP_MEDIUM, controller.appliedStepForChunk(TerrainChunkGrid.chunkIndex(3, 0)))
        assertEquals(TerrainLodPolicy.STEP_COARSE, controller.appliedStepForChunk(TerrainChunkGrid.chunkIndex(7, 7)))

        // Transitioning FULL -> CONSERVE after cooldown must also drain within per-frame budget.
        now = TerrainLodPolicy.MIN_STRIDE_REBUILD_INTERVAL_NANOS + 100_000_000L
        var tierFrames = 0
        while (tierFrames < 20) {
            val result = controller.update(
                h = h,
                info = info,
                gridX = 1000,
                gridY = 1000,
                nowNanos = now,
                camX = camX,
                camY = camY,
                camZ = camZ,
                effectiveLodFactor = GraphicsPreset.ULTRA.lodFactor,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.CONSERVE,
            )
            assertTrue("Tier transition frame exceeded budget", result.rebuiltChunks <= budget)
            now += 16_666_667L
            tierFrames++
            if (controller.pendingChunkCount == 0 && result.rebuiltChunks == 0) break
        }
        for (idx in 0 until TerrainChunkGrid.CHUNK_COUNT) {
            assertEquals(TerrainLodPolicy.STEP_COARSE, controller.appliedStepForChunk(idx))
        }
    }

    @Test
    fun distanceGatedShadowsToggleWithoutBufferRebuildsAndSkipDistantShadowDirty() {
        val h = populateFullHeightmap()
        val info = testTerrainInfo()
        val sink = RecordingFilamentTerrainSink()
        val controller = FilamentTerrainChunkController(
            sink = sink,
            throttle = TerrainRebuildThrottle(cooldownNanos = 1_000_000_000L),
            defaultMaxChunksPerFrame = TerrainChunkGrid.CHUNK_COUNT,
            shadowRadiusMeters = TerrainLodPolicy.DEFAULT_SHADOW_CAST_DISTANCE_METERS,
        )

        // Initial build with camera at (16, 16, 25).
        val initial = controller.update(
            h = h,
            info = info,
            gridX = 1000,
            gridY = 1000,
            nowNanos = 0L,
            camX = 16f,
            camY = 16f,
            camZ = 25f,
            effectiveLodFactor = GraphicsPreset.ULTRA.lodFactor,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        )
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, initial.rebuiltChunks)
        assertTrue(initial.shadowDirty)

        // Near chunk (0, 0) casts shadows; far chunk (7, 7) disables shadow casting.
        val nearIdx = TerrainChunkGrid.chunkIndex(0, 0)
        val farIdx = TerrainChunkGrid.chunkIndex(7, 7)
        assertTrue(controller.castsShadowsForChunk(nearIdx))
        assertTrue(sink.liveChunks[nearIdx]!!.castShadows)
        assertFalse(controller.castsShadowsForChunk(farIdx))
        assertFalse(sink.liveChunks[farIdx]!!.castShadows)

        // Use a dedicated controller with shadowRadiusMeters = 50f so the shadow boundary (50m +/- 8m)
        // is strictly inside the near/mid and mid/far LOD ring boundaries (64m +/- 8m and 128m +/- 8m).
        val disjointSink = RecordingFilamentTerrainSink()
        val disjointController = FilamentTerrainChunkController(
            sink = disjointSink,
            throttle = TerrainRebuildThrottle(cooldownNanos = 1_000_000_000L),
            defaultMaxChunksPerFrame = TerrainChunkGrid.CHUNK_COUNT,
            shadowRadiusMeters = 50f,
        )
        val _ = disjointController.update(
            h = h,
            info = info,
            gridX = 1000,
            gridY = 1000,
            nowNanos = 0L,
            camX = 34f,
            camY = 16f,
            camZ = 25f,
            effectiveLodFactor = GraphicsPreset.ULTRA.lodFactor,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        )
        assertEquals(TerrainLodPolicy.STEP_MEDIUM, disjointController.appliedStepForChunk(TerrainChunkGrid.chunkIndex(5, 0)))
        assertFalse(disjointController.castsShadowsForChunk(TerrainChunkGrid.chunkIndex(5, 0)))
        assertTrue(disjointController.castsShadowsForChunk(TerrainChunkGrid.chunkIndex(2, 0)))

        disjointSink.resetFrameCounters()
        // Move camX from 34f -> 23f:
        // - Distant chunk (5, 0) [xStart = 160] goes from 126m -> 137m (> 136m): transitions STEP_MEDIUM -> STEP_COARSE!
        // - Shadow radius is 50m +/- 8m: no shadow-casting chunk rebuilds or toggles shadow state.
        val distantTransition = disjointController.update(
            h = h,
            info = info,
            gridX = 1000,
            gridY = 1000,
            nowNanos = 16_000_000L,
            camX = 23f,
            camY = 16f,
            camZ = 25f,
            effectiveLodFactor = GraphicsPreset.ULTRA.lodFactor,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        )
        assertTrue("Distant chunk should rebuild on LOD transition", distantTransition.rebuiltChunks > 0)
        assertEquals(TerrainLodPolicy.STEP_COARSE, disjointController.appliedStepForChunk(TerrainChunkGrid.chunkIndex(5, 0)))
        assertFalse(
            "Distant LOD transition beyond shadow radius must not set shadowDirty",
            distantTransition.shadowDirty,
        )

        // Now move camera so chunk (2, 0) [xStart = 64] toggles shadow casting without changing stride:
        // At camX = 23f, dist = 41m (casting = true, STEP_FULL).
        // At camX = 0f, dist = 64m (> 58m -> casting flips to false) while staying STEP_FULL (<= 72m).
        disjointSink.resetFrameCounters()
        val shadowOnlyToggle = disjointController.update(
            h = h,
            info = info,
            gridX = 1000,
            gridY = 1000,
            nowNanos = 32_000_000L,
            camX = 0f,
            camY = 16f,
            camZ = 25f,
            effectiveLodFactor = GraphicsPreset.ULTRA.lodFactor,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        )
        assertTrue("Shadow state change must report shadowDirty", shadowOnlyToggle.shadowDirty)
        assertFalse(disjointController.castsShadowsForChunk(TerrainChunkGrid.chunkIndex(2, 0)))
        assertTrue(
            "Chunk (2, 0) must toggle shadow casting via RenderableManager without rebuilding vertex buffers",
            disjointSink.shadowToggleLog.any { it == (TerrainChunkGrid.chunkIndex(2, 0) to false) },
        )
        assertFalse(
            "Chunk (2, 0) must not be re-uploaded on shadow-only toggle",
            disjointSink.uploadedChunkIndices.contains(TerrainChunkGrid.chunkIndex(2, 0)),
        )
    }

    @Test
    fun compositionReuploadsOnMetadataAndGridChangesWithoutHeightmapVersionBump() {
        val h = populateFullHeightmap()
        val sink = RecordingFilamentTerrainSink()
        val controller = FilamentTerrainChunkController(
            sink = sink,
            throttle = TerrainRebuildThrottle(cooldownNanos = 1_000_000_000L),
            defaultMaxChunksPerFrame = TerrainChunkGrid.CHUNK_COUNT,
        )

        // Initial build before RegionHandshake arrives (info == null).
        val initial = controller.update(
            h = h,
            info = null,
            gridX = 1000,
            gridY = 1000,
            nowNanos = 0L,
        )
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, initial.rebuiltChunks)
        assertEquals(1, sink.compositionUploadCount)
        assertEquals(null, sink.compositionUploads.last().info)

        // Repeat frame with identical null info and coordinates must stay idle.
        sink.resetFrameCounters()
        val idleNull = controller.update(
            h = h,
            info = null,
            gridX = 1000,
            gridY = 1000,
            nowNanos = 16_000_000L,
        )
        assertEquals(0, idleNull.rebuiltChunks)
        assertEquals(1, sink.compositionUploadCount)

        // RegionHandshake populates TerrainInfo without bumping Heightmap.version.
        val infoA = testTerrainInfo()
        val handshake = controller.update(
            h = h,
            info = infoA,
            gridX = 1000,
            gridY = 1000,
            nowNanos = 32_000_000L,
        )
        assertEquals(0, handshake.rebuiltChunks)
        assertEquals(2, sink.compositionUploadCount)
        assertEquals(infoA, sink.compositionUploads.last().info)
        assertEquals(1000, sink.compositionUploads.last().gridX)
        assertEquals(1000, sink.compositionUploads.last().gridY)

        // Subsequent frame with matching TerrainInfo and coordinates stays idle.
        val idleAfterHandshake = controller.update(
            h = h,
            info = testTerrainInfo(),
            gridX = 1000,
            gridY = 1000,
            nowNanos = 48_000_000L,
        )
        assertEquals(0, idleAfterHandshake.rebuiltChunks)
        assertEquals(2, sink.compositionUploadCount)

        // Changing startHeights triggers composition re-upload without rebuilding chunks.
        val infoStartChanged = TerrainInfo(
            detailTextureIds = List(4) { FaceAppearance.NULL_ID },
            startHeights = floatArrayOf(15f, 12f, 11f, 13f),
            heightRanges = floatArrayOf(36f, 40f, 38f, 42f),
        )
        val startChanged = controller.update(
            h = h,
            info = infoStartChanged,
            gridX = 1000,
            gridY = 1000,
            nowNanos = 64_000_000L,
        )
        assertEquals(0, startChanged.rebuiltChunks)
        assertEquals(3, sink.compositionUploadCount)
        assertEquals(15f, sink.compositionUploads.last().startHeights!![0], 0f)

        // Changing heightRanges (including via in-place array mutation) triggers composition re-upload.
        infoStartChanged.heightRanges[2] = 55f
        val rangeChanged = controller.update(
            h = h,
            info = infoStartChanged,
            gridX = 1000,
            gridY = 1000,
            nowNanos = 80_000_000L,
        )
        assertEquals(0, rangeChanged.rebuiltChunks)
        assertEquals(4, sink.compositionUploadCount)
        assertEquals(55f, sink.compositionUploads.last().heightRanges!![2], 0f)

        // Changing gridX triggers composition re-upload without rebuilding chunks.
        val gridXChanged = controller.update(
            h = h,
            info = infoStartChanged,
            gridX = 1001,
            gridY = 1000,
            nowNanos = 96_000_000L,
        )
        assertEquals(0, gridXChanged.rebuiltChunks)
        assertEquals(5, sink.compositionUploadCount)
        assertEquals(1001, sink.compositionUploads.last().gridX)
        assertEquals(1000, sink.compositionUploads.last().gridY)

        // Changing gridY triggers composition re-upload without rebuilding chunks.
        val gridYChanged = controller.update(
            h = h,
            info = infoStartChanged,
            gridX = 1001,
            gridY = 1002,
            nowNanos = 112_000_000L,
        )
        assertEquals(0, gridYChanged.rebuiltChunks)
        assertEquals(6, sink.compositionUploadCount)
        assertEquals(1001, sink.compositionUploads.last().gridX)
        assertEquals(1002, sink.compositionUploads.last().gridY)

        // Matching parameters again must stay idle.
        val idleAgain = controller.update(
            h = h,
            info = infoStartChanged,
            gridX = 1001,
            gridY = 1002,
            nowNanos = 128_000_000L,
        )
        assertEquals(0, idleAgain.rebuiltChunks)
        assertEquals(6, sink.compositionUploadCount)

        // reset() clears composition tracking so the next update re-uploads even with identical params.
        controller.reset()
        val afterReset = controller.update(
            h = h,
            info = infoStartChanged,
            gridX = 1001,
            gridY = 1002,
            nowNanos = 144_000_000L,
        )
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, afterReset.rebuiltChunks)
        assertEquals(7, sink.compositionUploadCount)
    }

    @Test
    fun clearingPopulatedHeightmapDestroysChunksOnceMarksShadowDirtyAndRebuildsNewRegion() {
        val h = populateFullHeightmap()
        val info = testTerrainInfo()
        val sink = RecordingFilamentTerrainSink()
        val controller = FilamentTerrainChunkController(
            sink = sink,
            throttle = TerrainRebuildThrottle(cooldownNanos = 1_000_000_000L),
            defaultMaxChunksPerFrame = TerrainChunkGrid.CHUNK_COUNT,
        )

        val initial = controller.update(
            h = h,
            info = info,
            gridX = 1000,
            gridY = 1000,
            nowNanos = 0L,
            camX = 16f,
            camY = 16f,
            camZ = 25f,
            effectiveLodFactor = GraphicsPreset.ULTRA.lodFactor,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        )
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, initial.rebuiltChunks)
        assertTrue(controller.hasBuiltChunks)
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, sink.liveChunks.size)
        assertEquals(1, sink.compositionUploadCount)

        // Clearing heightmap (e.g. region transition / session reset) destroys all chunks once and dirties shadows.
        h.clear()
        sink.resetFrameCounters()
        val cleared = controller.update(
            h = h,
            info = info,
            gridX = 1001,
            gridY = 1000,
            nowNanos = 16_000_000L,
            camX = 16f,
            camY = 16f,
            camZ = 25f,
            effectiveLodFactor = GraphicsPreset.ULTRA.lodFactor,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        )
        assertEquals(0, cleared.rebuiltChunks)
        assertTrue("Clearing active terrain chunks must report shadowDirty", cleared.shadowDirty)
        assertFalse(controller.hasBuiltChunks)
        assertEquals(0, controller.pendingChunkCount)
        assertTrue(sink.liveChunks.isEmpty())
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, sink.destroyedIds.size)
        for (idx in 0 until TerrainChunkGrid.CHUNK_COUNT) {
            assertEquals(0, controller.appliedStepForChunk(idx))
        }

        // Subsequent empty frames must stay no-ops without invalidating shadows again.
        val emptyRepeat = controller.update(
            h = h,
            info = info,
            gridX = 1001,
            gridY = 1000,
            nowNanos = 32_000_000L,
            camX = 16f,
            camY = 16f,
            camZ = 25f,
            effectiveLodFactor = GraphicsPreset.ULTRA.lodFactor,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        )
        assertEquals(0, emptyRepeat.rebuiltChunks)
        assertFalse("Repeated zero-patch frame must not report shadowDirty", emptyRepeat.shadowDirty)
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, sink.destroyedIds.size)

        // Incoming patches from the new region must rebuild immediately even within the old throttle cooldown.
        // Heightmap.clear() marks all patches dirty, so the full grid rebuilds cleanly on the next region.
        h.put(TerrainPatch(0, 0, FloatArray(256) { 30f }))
        sink.resetFrameCounters()
        val rebuilt = controller.update(
            h = h,
            info = info,
            gridX = 1001,
            gridY = 1000,
            nowNanos = 48_000_000L,
            camX = 16f,
            camY = 16f,
            camZ = 25f,
            effectiveLodFactor = GraphicsPreset.ULTRA.lodFactor,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        )
        assertEquals("New region must rebuild cleanly after clear", TerrainChunkGrid.CHUNK_COUNT, rebuilt.rebuiltChunks)
        assertTrue(rebuilt.shadowDirty)
        assertTrue(controller.hasBuiltChunks)
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, sink.liveChunks.size)
        assertEquals(2, sink.compositionUploadCount)
    }

    @Test
    fun clearingHeightmapMidDrainResetsPendingDirtyStateAndThrottle() {
        val h = populateFullHeightmap()
        val info = testTerrainInfo()
        val sink = RecordingFilamentTerrainSink()
        val budget = 6
        val controller = FilamentTerrainChunkController(
            sink = sink,
            throttle = TerrainRebuildThrottle(cooldownNanos = 1_000_000_000L),
            defaultMaxChunksPerFrame = budget,
        )

        val partial = controller.update(
            h = h,
            info = info,
            gridX = 1000,
            gridY = 1000,
            nowNanos = 0L,
            camX = 16f,
            camY = 16f,
            camZ = 25f,
            effectiveLodFactor = GraphicsPreset.ULTRA.lodFactor,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        )
        assertEquals(budget, partial.rebuiltChunks)
        assertEquals(TerrainChunkGrid.CHUNK_COUNT - budget, controller.pendingChunkCount)

        h.clear()
        val cleared = controller.update(
            h = h,
            info = info,
            gridX = 1002,
            gridY = 1000,
            nowNanos = 16_000_000L,
            camX = 16f,
            camY = 16f,
            camZ = 25f,
            effectiveLodFactor = GraphicsPreset.ULTRA.lodFactor,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        )
        assertEquals(0, cleared.rebuiltChunks)
        assertTrue(cleared.shadowDirty)
        assertFalse(controller.hasBuiltChunks)
        assertEquals(0, controller.pendingChunkCount)
        assertTrue(sink.liveChunks.isEmpty())
        assertEquals(budget, sink.destroyedIds.size)

        // New region patch arrives within the prior cooldown: consume clear's full-dirty mask so only
        // patch (0, 0) is dirty, proving both throttle reset and absence of stale pending chunks.
        val _ = h.consumeDirtyPatches()
        h.put(TerrainPatch(0, 0, FloatArray(256) { 28f }))
        val rebuilt = controller.update(
            h = h,
            info = info,
            gridX = 1002,
            gridY = 1000,
            nowNanos = 32_000_000L,
            camX = 16f,
            camY = 16f,
            camZ = 25f,
            effectiveLodFactor = GraphicsPreset.ULTRA.lodFactor,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        )
        assertTrue(rebuilt.rebuiltChunks in 1..4)
        assertEquals(0, controller.pendingChunkCount)
        assertEquals(rebuilt.rebuiltChunks, sink.liveChunks.size)
    }

    @Test
    fun runtimeShadowRadiusTighteningAndZeroDisablementToggleExistingChunksWithoutBufferRebuilds() {
        val h = populateFullHeightmap()
        val info = testTerrainInfo()
        val sink = RecordingFilamentTerrainSink()
        val controller = FilamentTerrainChunkController(
            sink = sink,
            throttle = TerrainRebuildThrottle(cooldownNanos = 1_000_000_000L),
            defaultMaxChunksPerFrame = TerrainChunkGrid.CHUNK_COUNT,
        )

        // Build all 64 chunks at default 96m shadow radius from camera (16, 16, 25).
        val initial = controller.update(
            h = h,
            info = info,
            gridX = 1000,
            gridY = 1000,
            nowNanos = 0L,
            camX = 16f,
            camY = 16f,
            camZ = 25f,
            effectiveLodFactor = GraphicsPreset.ULTRA.lodFactor,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
            shadowRadiusMeters = TerrainLodPolicy.DEFAULT_SHADOW_CAST_DISTANCE_METERS,
        )
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, initial.rebuiltChunks)
        assertTrue(initial.shadowDirty)

        // Chunk (0, 0) is at 0m (casts); chunk (2, 0) [xStart=64] is at 48m (casts at 96m).
        val nearIdx = TerrainChunkGrid.chunkIndex(0, 0)
        val midIdx = TerrainChunkGrid.chunkIndex(2, 0)
        assertTrue(controller.castsShadowsForChunk(nearIdx))
        assertTrue(controller.castsShadowsForChunk(midIdx))

        // Tighten runtime shadow radius to 32m (CONSERVE / Battery Saver):
        // chunk (2, 0) is at 48m > 32m + 8m = 40m so it stops casting without rebuilding buffers,
        // while chunk (0, 0) at 0m keeps casting.
        sink.resetFrameCounters()
        val tightened = controller.update(
            h = h,
            info = info,
            gridX = 1000,
            gridY = 1000,
            nowNanos = 16_000_000L,
            camX = 16f,
            camY = 16f,
            camZ = 25f,
            effectiveLodFactor = GraphicsPreset.ULTRA.lodFactor,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
            shadowRadiusMeters = TerrainLodPolicy.CONSERVE_SHADOW_CAST_DISTANCE_METERS,
        )
        assertEquals(0, tightened.rebuiltChunks)
        assertTrue("Tightening shadow radius must report shadowDirty", tightened.shadowDirty)
        assertTrue(controller.castsShadowsForChunk(nearIdx))
        assertFalse(controller.castsShadowsForChunk(midIdx))
        assertFalse(sink.liveChunks[midIdx]!!.castShadows)
        assertTrue(sink.uploadedChunkIndices.isEmpty())
        assertTrue(sink.updatedChunkIndices.isEmpty())

        // Disable shadows completely (shadowRadiusMeters = 0f): even chunk (0, 0) at 0m must
        // immediately disable shadow casting without 8m hysteresis leakage.
        sink.resetFrameCounters()
        val disabled = controller.update(
            h = h,
            info = info,
            gridX = 1000,
            gridY = 1000,
            nowNanos = 32_000_000L,
            camX = 16f,
            camY = 16f,
            camZ = 25f,
            effectiveLodFactor = GraphicsPreset.ULTRA.lodFactor,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
            shadowRadiusMeters = 0f,
        )
        assertEquals(0, disabled.rebuiltChunks)
        assertTrue("Disabling shadows must report shadowDirty", disabled.shadowDirty)
        for (idx in 0 until TerrainChunkGrid.CHUNK_COUNT) {
            assertFalse("Chunk $idx must not cast shadows at radius 0", controller.castsShadowsForChunk(idx))
            assertFalse("Sink chunk $idx must not cast shadows at radius 0", sink.liveChunks[idx]!!.castShadows)
        }
        assertTrue(sink.uploadedChunkIndices.isEmpty())

        // Subsequent frame at shadowRadiusMeters = 0f must stay clean (shadowDirty = false).
        sink.resetFrameCounters()
        val disabledSteady = controller.update(
            h = h,
            info = info,
            gridX = 1000,
            gridY = 1000,
            nowNanos = 48_000_000L,
            camX = 16f,
            camY = 16f,
            camZ = 25f,
            effectiveLodFactor = GraphicsPreset.ULTRA.lodFactor,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
            shadowRadiusMeters = 0f,
        )
        assertFalse(disabledSteady.shadowDirty)
        assertTrue(sink.shadowToggleLog.isEmpty())
    }

    @Test
    fun chunkBuildWithoutCameraRespectsZeroShadowRadius() {
        val h = populateFullHeightmap()
        val info = testTerrainInfo()
        val sink = RecordingFilamentTerrainSink()
        val controller = FilamentTerrainChunkController(
            sink = sink,
            throttle = TerrainRebuildThrottle(cooldownNanos = 1_000_000_000L),
            defaultMaxChunksPerFrame = TerrainChunkGrid.CHUNK_COUNT,
        )

        val result = controller.update(
            h = h,
            info = info,
            gridX = 1000,
            gridY = 1000,
            nowNanos = 0L,
            shadowRadiusMeters = 0f,
        )
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, result.rebuiltChunks)
        assertFalse("Building chunks with disabled shadows must not report shadowDirty", result.shadowDirty)
        for (idx in 0 until TerrainChunkGrid.CHUNK_COUNT) {
            assertFalse("Chunk $idx must not cast shadows when shadowRadiusMeters=0f", controller.castsShadowsForChunk(idx))
            assertFalse("Sink chunk $idx must not cast shadows when shadowRadiusMeters=0f", sink.liveChunks[idx]!!.castShadows)
        }
    }

    @Test
    fun throttlesChunkDrainingOnConstrainedTierAndCoercesNonPositiveBudgetToAtLeastOne() {
        val h = populateFullHeightmap()
        val info = testTerrainInfo()
        val sink = RecordingFilamentTerrainSink()
        val controller = FilamentTerrainChunkController(
            sink = sink,
            throttle = TerrainRebuildThrottle(cooldownNanos = 1_000_000_000L),
        )

        val constrainedBudget = FilamentTerrainChunkController.resolveMaxChunksPerFrame(
            deviceTier = DeviceTier.CONSTRAINED,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.BALANCED,
            batterySaverEnabled = false,
        )
        assertEquals(2, constrainedBudget)

        // Drain all 64 chunks at 2 chunks per frame -> takes exactly 32 frames.
        var now = 0L
        var frames = 0
        while (controller.pendingChunkCount > 0 || !controller.hasBuiltChunks) {
            val result = controller.update(
                h = h,
                info = info,
                gridX = 1000,
                gridY = 1000,
                nowNanos = now,
                camX = 16f,
                camY = 16f,
                camZ = 25f,
                effectiveLodFactor = GraphicsPreset.MID.lodFactor,
                budgetTier = AdaptiveFrameGovernor.BudgetTier.BALANCED,
                maxChunksPerFrame = constrainedBudget,
            )
            assertEquals(constrainedBudget, result.rebuiltChunks)
            now += 16_666_667L
            frames++
            if (frames > 40) break
        }
        assertEquals(TerrainChunkGrid.CHUNK_COUNT / constrainedBudget, frames)
        assertEquals(0, controller.pendingChunkCount)
        assertEquals(TerrainChunkGrid.CHUNK_COUNT, sink.liveChunks.size)

        // A non-positive maxChunksPerFrame still drains at least 1 chunk per frame.
        controller.reset()
        val clampedResult = controller.update(
            h = h,
            info = info,
            gridX = 1000,
            gridY = 1000,
            nowNanos = now,
            camX = 16f,
            camY = 16f,
            camZ = 25f,
            maxChunksPerFrame = 0,
        )
        assertEquals(1, clampedResult.rebuiltChunks)
        assertEquals(TerrainChunkGrid.CHUNK_COUNT - 1, controller.pendingChunkCount)
    }
}
