package app.linkpoint.viewer.world.gles

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.model.TerrainInfo
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.terrain.Heightmap
import app.linkpoint.core.terrain.TerrainComposition
import app.linkpoint.core.terrain.TerrainRebuildThrottle
import app.linkpoint.viewer.world.TerrainChunkGrid
import app.linkpoint.viewer.world.TerrainLodPolicy
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor

/**
 * GPU resource sink for [GlesTerrainChunkUpdater], allowing pure-Kotlin unit tests to exercise
 * dirty-chunk isolation, per-frame chunk budgeting, composition sub-rect uploads, and lifecycle
 * teardown without requiring a live EGL context.
 */
internal interface GlesTerrainChunkSink<T : Any> {
    fun chunkVertexCount(chunk: T): Int

    fun chunkIndexCount(chunk: T): Int

    fun updateChunkVertices(
        chunk: T,
        face: MeshFace,
    ): Boolean

    fun uploadChunk(face: MeshFace): T?

    fun destroyChunk(chunk: T)

    fun uploadComposition(
        size: Int,
        bytes: ByteArray,
        rect: TerrainComposition.DirtyRect,
        fullUpload: Boolean,
    ): Boolean
}

/**
 * Pure-Kotlin 8x8 dirty-chunk terrain controller for [GlesEnvironmentPasses].
 *
 * Partitions the 256x256 region heightmap into [TerrainChunkGrid.CHUNK_COUNT] (64) reusable chunks,
 * consumes dirty patch masks from [Heightmap.snapshotHeightsAndConsumeDirty], uploads only the
 * dirty bounding sub-rectangle of the composition texture when region parameters are unchanged,
 * and drains pending dirty chunks within a bounded per-frame chunk rebuild budget.
 */
internal class GlesTerrainChunkUpdater<T : Any>(
    private val sink: GlesTerrainChunkSink<T>,
    private val throttle: TerrainRebuildThrottle = TerrainRebuildThrottle(),
    private val defaultStep: Int = TerrainLodPolicy.STEP_FULL,
    private val defaultMaxChunksPerFrame: Int = DEFAULT_MAX_CHUNKS_PER_FRAME,
) {
    @PublishedApi
    internal val chunkSlots: ArrayList<T?> =
        ArrayList<T?>(TerrainChunkGrid.CHUNK_COUNT).apply {
            repeat(TerrainChunkGrid.CHUNK_COUNT) { add(null) }
        }

    private val pendingDirtyChunks = BooleanArray(TerrainChunkGrid.CHUNK_COUNT)
    private val attemptedThisFrame = BooleanArray(TerrainChunkGrid.CHUNK_COUNT)
    private val appliedSteps = IntArray(TerrainChunkGrid.CHUNK_COUNT)
    private val chunkMinZ = FloatArray(TerrainChunkGrid.CHUNK_COUNT) { Float.NaN }
    private val chunkMaxZ = FloatArray(TerrainChunkGrid.CHUNK_COUNT) { Float.NaN }
    private var pendingDirtyCount = 0
    private var drainCursor = 0
    private var builtChunkCount = 0
    private var hasBuiltAnyChunk = false

    private var appliedStep = TerrainLodPolicy.sanitizeStep(defaultStep)
    private var lastStrideRebuildNanos = 0L
    private var latestHeights: FloatArray? = null

    private val chunkScratch = HashMap<Int, MeshFace>()
    private var compValues: FloatArray? = null
    private var compBytes: ByteArray? = null
    private var hasUploadedComposition = false
    private var lastCompSize = 0
    private var lastCompHasInfo = false
    private var lastCompGridX = Int.MIN_VALUE
    private var lastCompGridY = Int.MIN_VALUE
    private val lastCompStartHeights = FloatArray(4)
    private val lastCompHeightRanges = FloatArray(4)

    val isReady: Boolean get() = builtChunkCount > 0
    val activeChunkCount: Int get() = builtChunkCount
    val pendingChunkCount: Int get() = pendingDirtyCount
    val currentStep: Int get() = appliedStep

    fun appliedStepForChunk(idx: Int): Int = appliedSteps[idx]

    /**
     * Advance dirty terrain chunk rebuilds and composition texture uploads.
     *
     * @return the number of terrain chunks uploaded to the GPU during this call (`0` when no
     *   geometry changed). Callers must invalidate their shadow cache whenever this is `> 0` or
     *   whenever [isReady] transitions from `true` to `false` after a zero-patch clear.
     */
    fun update(
        h: Heightmap,
        info: TerrainInfo?,
        gridX: Int,
        gridY: Int,
        nowNanos: Long,
        step: Int = defaultStep,
        maxChunksPerFrame: Int = defaultMaxChunksPerFrame,
        camX: Float = Float.NaN,
        camY: Float = Float.NaN,
        camZ: Float = Float.NaN,
        effectiveLodFactor: Float = Float.NaN,
        budgetTier: AdaptiveFrameGovernor.BudgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        minStep: Int = defaultStep,
    ): Int {
        if (h.patchCount == 0) {
            if (hasBuiltAnyChunk || builtChunkCount > 0 || pendingDirtyCount > 0) {
                clearChunks()
            }
            return 0
        }
        val budget = maxChunksPerFrame.coerceAtLeast(1)
        val hasCamera = camX.isFinite() && camY.isFinite()
        val useDistanceLod = hasCamera && effectiveLodFactor.isFinite()
        val effectiveStep =
            if (useDistanceLod) {
                TerrainLodPolicy.selectStep(effectiveLodFactor, budgetTier, minStep)
            } else {
                TerrainLodPolicy.sanitizeStep(step)
            }
        val strideChanged = hasBuiltAnyChunk && effectiveStep != appliedStep
        val versionRebuild = throttle.shouldRebuild(h, nowNanos)
        val n = Heightmap.SIZE
        val compUploadNeeded = !hasUploadedComposition || compositionParamsChanged(n, info, gridX, gridY)

        val strideAllowed =
            strideChanged &&
                (versionRebuild || nowNanos - lastStrideRebuildNanos >= TerrainLodPolicy.MIN_STRIDE_REBUILD_INTERVAL_NANOS)

        if (!hasBuiltAnyChunk || strideAllowed) {
            lastStrideRebuildNanos = nowNanos
            appliedStep = effectiveStep
        }

        if (hasBuiltAnyChunk) {
            for (idx in 0 until TerrainChunkGrid.CHUNK_COUNT) {
                if (chunkSlots[idx] == null) continue
                val target = targetStepForChunk(idx, useDistanceLod, camX, camY, camZ)
                if (target != appliedSteps[idx] && !pendingDirtyChunks[idx]) {
                    pendingDirtyChunks[idx] = true
                    pendingDirtyCount++
                }
            }
        }

        if (!versionRebuild && !strideAllowed && !compUploadNeeded && pendingDirtyCount == 0) {
            return 0
        }

        val heights: FloatArray =
            if (versionRebuild) {
                val (snapHeights, dirtyPatches) = h.snapshotHeightsAndConsumeDirty()
                latestHeights = snapHeights
                if (!hasBuiltAnyChunk) {
                    // Initial attach or post-reset rebuild: ensure every currently loaded patch is built
                    // even if another renderer consumed earlier dirty flags or only a single new patch arrived.
                    val patchesPerEdge = Heightmap.PATCHES_PER_EDGE
                    for (py in 0 until patchesPerEdge) {
                        for (px in 0 until patchesPerEdge) {
                            if (h.has(px, py)) dirtyPatches[py * patchesPerEdge + px] = true
                        }
                    }
                }
                val dirtyChunks = TerrainChunkGrid.dirtyChunksForPatches(dirtyPatches)
                markDirtyChunks(dirtyChunks)
                if (strideAllowed && !useDistanceLod) {
                    markAllBuiltChunksDirty()
                }
                updateCompositionTexture(
                    heights = snapHeights,
                    size = n,
                    info = info,
                    gridX = gridX,
                    gridY = gridY,
                    dirtyPatches = dirtyPatches,
                )
                snapHeights
            } else {
                val snapHeights =
                    if (strideAllowed || compUploadNeeded || latestHeights == null) {
                        h.snapshotHeights().also { latestHeights = it }
                    } else {
                        latestHeights ?: h.snapshotHeights().also { latestHeights = it }
                    }
                if (strideAllowed && !useDistanceLod) {
                    markAllBuiltChunksDirty()
                }
                if (compUploadNeeded) {
                    updateCompositionTexture(
                        heights = snapHeights,
                        size = n,
                        info = info,
                        gridX = gridX,
                        gridY = gridY,
                        dirtyPatches = null,
                    )
                }
                snapHeights
            }

        if (pendingDirtyCount == 0) return 0

        attemptedThisFrame.fill(false)
        var rebuiltCount = 0
        var attempts = 0
        while (rebuiltCount < budget && attempts < TerrainChunkGrid.CHUNK_COUNT && pendingDirtyCount > 0) {
            val idx = pickNextDirtyChunk(hasCamera, camX, camY, camZ)
            if (idx < 0) break
            attemptedThisFrame[idx] = true
            attempts++

            val cx = idx % TerrainChunkGrid.CHUNKS_PER_EDGE
            val cy = idx / TerrainChunkGrid.CHUNKS_PER_EDGE
            TerrainChunkGrid.computeChunkHeightRange(heights, cx, cy, chunkMinZ, chunkMaxZ, idx)
            val targetStep = targetStepForChunk(idx, useDistanceLod, camX, camY, camZ)
            if (rebuildChunk(idx, cx, cy, heights, targetStep)) {
                appliedSteps[idx] = targetStep
                pendingDirtyChunks[idx] = false
                pendingDirtyCount--
                rebuiltCount++
            }
        }
        if (rebuiltCount > 0) {
            hasBuiltAnyChunk = true
        }
        return rebuiltCount
    }

    inline fun forEachChunk(action: (T) -> Unit) {
        val slots = chunkSlots
        for (i in 0 until slots.size) {
            val chunk = slots[i]
            if (chunk != null) {
                action(chunk)
            }
        }
    }

    /** Drop all chunk handles and reset state after `EGL_CONTEXT_LOST` without issuing GL deletes. */
    fun handleContextLost() {
        for (i in 0 until chunkSlots.size) {
            chunkSlots[i] = null
        }
        resetState()
    }

    /** Destroy all active GPU chunk buffers and release scratch arrays. */
    fun destroy() {
        clearChunks()
        compValues = null
        compBytes = null
    }

    private fun clearChunks() {
        for (i in 0 until chunkSlots.size) {
            val chunk = chunkSlots[i]
            if (chunk != null) {
                sink.destroyChunk(chunk)
                chunkSlots[i] = null
            }
        }
        resetState()
    }

    private fun resetState() {
        builtChunkCount = 0
        hasBuiltAnyChunk = false
        pendingDirtyChunks.fill(false)
        attemptedThisFrame.fill(false)
        appliedSteps.fill(0)
        chunkMinZ.fill(Float.NaN)
        chunkMaxZ.fill(Float.NaN)
        pendingDirtyCount = 0
        drainCursor = 0
        latestHeights = null
        appliedStep = TerrainLodPolicy.sanitizeStep(defaultStep)
        lastStrideRebuildNanos = 0L
        chunkScratch.clear()
        throttle.reset()
        hasUploadedComposition = false
        lastCompSize = 0
        lastCompHasInfo = false
        lastCompGridX = Int.MIN_VALUE
        lastCompGridY = Int.MIN_VALUE
        lastCompStartHeights.fill(0f)
        lastCompHeightRanges.fill(0f)
    }

    private fun chunkDistance(idx: Int, camX: Float, camY: Float, camZ: Float): Float {
        val cx = idx % TerrainChunkGrid.CHUNKS_PER_EDGE
        val cy = idx / TerrainChunkGrid.CHUNKS_PER_EDGE
        val bounds = TerrainChunkGrid.chunkBounds(cx, cy)
        return TerrainLodPolicy.chunkDistance(
            bounds = bounds,
            camX = camX,
            camY = camY,
            camZ = camZ,
            minZ = chunkMinZ[idx],
            maxZ = chunkMaxZ[idx],
        )
    }

    private fun targetStepForChunk(
        idx: Int,
        useDistanceLod: Boolean,
        camX: Float,
        camY: Float,
        camZ: Float,
    ): Int {
        if (!useDistanceLod) return appliedStep
        val dist = chunkDistance(idx, camX, camY, camZ)
        val prev = appliedSteps[idx].takeIf { it != 0 }
        return TerrainLodPolicy.selectChunkStepForBase(
            distance = dist,
            baseStep = appliedStep,
            previousStep = prev,
        )
    }

    private fun pickNextDirtyChunk(hasCamera: Boolean, camX: Float, camY: Float, camZ: Float): Int {
        if (hasCamera) {
            var bestIdx = -1
            var bestDist = Float.POSITIVE_INFINITY
            for (idx in 0 until TerrainChunkGrid.CHUNK_COUNT) {
                if (!pendingDirtyChunks[idx] || attemptedThisFrame[idx]) continue
                val dist = chunkDistance(idx, camX, camY, camZ)
                if (dist < bestDist) {
                    bestDist = dist
                    bestIdx = idx
                }
            }
            return bestIdx
        }
        var scanned = 0
        while (scanned < TerrainChunkGrid.CHUNK_COUNT) {
            val idx = drainCursor
            drainCursor = (drainCursor + 1) % TerrainChunkGrid.CHUNK_COUNT
            scanned++
            if (pendingDirtyChunks[idx] && !attemptedThisFrame[idx]) return idx
        }
        return -1
    }

    private fun markDirtyChunks(dirtyChunks: BooleanArray) {
        for (idx in 0 until TerrainChunkGrid.CHUNK_COUNT) {
            if (dirtyChunks[idx] && !pendingDirtyChunks[idx]) {
                pendingDirtyChunks[idx] = true
                pendingDirtyCount++
            }
        }
    }

    private fun markAllBuiltChunksDirty() {
        for (idx in 0 until TerrainChunkGrid.CHUNK_COUNT) {
            if (chunkSlots[idx] != null && !pendingDirtyChunks[idx]) {
                pendingDirtyChunks[idx] = true
                pendingDirtyCount++
            }
        }
    }

    private fun rebuildChunk(
        idx: Int,
        cx: Int,
        cy: Int,
        heights: FloatArray,
        step: Int,
    ): Boolean {
        val bounds = TerrainChunkGrid.chunkBounds(cx, cy)
        val w = TerrainChunkGrid.chunkSampleWidth(bounds, step)
        val hSamples = TerrainChunkGrid.chunkSampleHeight(bounds, step)
        val vertCount = TerrainChunkGrid.chunkVertexCount(w, hSamples, includeSkirts = true)
        val indexCount = TerrainChunkGrid.chunkIndexCount(w, hSamples, includeSkirts = true)
        val shapeKey = (w shl 16) or hSamples
        val scratch =
            chunkScratch.getOrPut(shapeKey) {
                MeshFace(
                    0,
                    FloatArray(vertCount * 3),
                    FloatArray(vertCount * 3),
                    FloatArray(vertCount * 2),
                    TerrainChunkGrid.buildChunkIndices(w, hSamples, includeSkirts = true),
                )
            }
        TerrainChunkGrid.fillChunkVertices(
            heights = heights,
            cx = cx,
            cy = cy,
            pos = scratch.positions,
            nrm = scratch.normals,
            uv = scratch.uvs,
            step = step,
            includeSkirts = true,
        )

        val existing = chunkSlots[idx]
        if (existing != null &&
            sink.chunkVertexCount(existing) == vertCount &&
            sink.chunkIndexCount(existing) == indexCount
        ) {
            if (sink.updateChunkVertices(existing, scratch)) {
                return true
            }
        }

        val built = sink.uploadChunk(scratch) ?: return false
        if (existing != null) {
            sink.destroyChunk(existing)
        } else {
            builtChunkCount++
        }
        chunkSlots[idx] = built
        return true
    }

    private fun compositionParamsChanged(
        size: Int,
        info: TerrainInfo?,
        gridX: Int,
        gridY: Int,
    ): Boolean {
        if (lastCompSize != size) return true
        val hasInfo = info != null
        if (lastCompHasInfo != hasInfo) return true
        if (lastCompGridX != gridX || lastCompGridY != gridY) return true
        if (info != null) {
            for (i in 0..3) {
                if (lastCompStartHeights[i] != info.startHeights[i] ||
                    lastCompHeightRanges[i] != info.heightRanges[i]
                ) {
                    return true
                }
            }
        }
        return false
    }

    private fun recordCompositionParams(
        size: Int,
        info: TerrainInfo?,
        gridX: Int,
        gridY: Int,
    ) {
        hasUploadedComposition = true
        lastCompSize = size
        lastCompHasInfo = info != null
        lastCompGridX = gridX
        lastCompGridY = gridY
        if (info != null) {
            for (i in 0..3) {
                lastCompStartHeights[i] = info.startHeights[i]
                lastCompHeightRanges[i] = info.heightRanges[i]
            }
        } else {
            lastCompStartHeights.fill(0f)
            lastCompHeightRanges.fill(0f)
        }
    }

    private fun updateCompositionTexture(
        heights: FloatArray,
        size: Int,
        info: TerrainInfo?,
        gridX: Int,
        gridY: Int,
        dirtyPatches: BooleanArray?,
    ) {
        val sampleCount = size * size
        val valuesScratch =
            compValues?.takeIf { it.size == sampleCount }
                ?: FloatArray(sampleCount).also { compValues = it }
        val bytesScratch =
            compBytes?.takeIf { it.size == sampleCount }
                ?: ByteArray(sampleCount).also { compBytes = it }

        val fullUpload = !hasUploadedComposition || compositionParamsChanged(size, info, gridX, gridY) || dirtyPatches == null
        val rect =
            if (fullUpload) {
                TerrainComposition.DirtyRect(0, 0, size, size)
            } else {
                TerrainComposition.dirtyRectForPatches(dirtyPatches) ?: return
            }

        val values =
            if (info != null) {
                TerrainComposition.composeSubRect(
                    heights = heights,
                    size = size,
                    p =
                    TerrainComposition.Params(
                        info.startHeights,
                        info.heightRanges,
                        gridX * 256.0,
                        gridY * 256.0,
                    ),
                    rect = rect,
                    out = valuesScratch,
                )
            } else {
                val yEnd = rect.y + rect.height
                val xEnd = rect.x + rect.width
                for (j in rect.y until yEnd) {
                    val rowOffset = j * size
                    for (i in rect.x until xEnd) {
                        valuesScratch[rowOffset + i] = 1.5f
                    }
                }
                valuesScratch
            }

        val bytes = TerrainComposition.toSubRectBytes(values, size, rect, bytesScratch)
        if (sink.uploadComposition(
                size = size,
                bytes = bytes,
                rect = rect,
                fullUpload = fullUpload,
            )
        ) {
            recordCompositionParams(size, info, gridX, gridY)
        }
    }

    companion object {
        const val DEFAULT_MAX_CHUNKS_PER_FRAME = 8
        const val BALANCED_MAX_CHUNKS_PER_FRAME = 4
        const val CONSTRAINED_MAX_CHUNKS_PER_FRAME = 2

        /**
         * Pure-Kotlin policy resolving the per-frame terrain chunk rebuild budget from hardware
         * [deviceTier], OpenGL ES capability ([isEs3]), adaptive governor [budgetTier], and
         * [batterySaverEnabled].
         */
        fun resolveMaxChunksPerFrame(
            deviceTier: DeviceTier,
            isEs3: Boolean,
            budgetTier: AdaptiveFrameGovernor.BudgetTier,
            batterySaverEnabled: Boolean,
        ): Int = when {
            !isEs3 ||
                deviceTier == DeviceTier.CONSTRAINED ||
                batterySaverEnabled ||
                budgetTier == AdaptiveFrameGovernor.BudgetTier.CONSERVE -> CONSTRAINED_MAX_CHUNKS_PER_FRAME

            budgetTier == AdaptiveFrameGovernor.BudgetTier.BALANCED -> BALANCED_MAX_CHUNKS_PER_FRAME

            else -> DEFAULT_MAX_CHUNKS_PER_FRAME
        }
    }
}
