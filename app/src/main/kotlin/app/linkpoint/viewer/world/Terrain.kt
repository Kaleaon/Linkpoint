package app.linkpoint.viewer.world

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.env.DynamicSH
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.model.TerrainInfo
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.GltfMaterial
import app.linkpoint.core.scene.MaterialFetcher
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.RenderTierPolicy
import app.linkpoint.core.scene.TextureSlot
import app.linkpoint.core.scene.TextureTransform
import app.linkpoint.core.terrain.Heightmap
import app.linkpoint.core.terrain.TerrainComposition
import app.linkpoint.core.terrain.TerrainRebuildThrottle
import app.linkpoint.viewer.MemoryTrimTier
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor
import app.linkpoint.viewer.world.shared.TextureColorSpace
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.MaterialInstance
import com.google.android.filament.RenderableManager
import com.google.android.filament.Scene
import com.google.android.filament.Texture
import com.google.android.filament.TextureSampler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Shared power-of-two terrain stride selection policy used by both Filament ([TerrainRenderer])
 * and OpenGL ES ([app.linkpoint.viewer.world.gles.GlesEnvironmentPasses]).
 */
internal object TerrainLodPolicy {
    const val STEP_FULL = 1
    const val STEP_MEDIUM = 2
    const val STEP_COARSE = 4
    const val MIN_STRIDE_REBUILD_INTERVAL_NANOS = 2_000_000_000L

    /** Maximum distance (m) from camera to chunk AABB for full 1m resolution (`step = 1`). */
    const val NEAR_RING_MAX_DISTANCE_METERS = 64f

    /** Maximum distance (m) from camera to chunk AABB for medium 2m resolution (`step = 2`). */
    const val MID_RING_MAX_DISTANCE_METERS = 128f

    /** Hysteresis margin (m) around ring transitions to prevent repeated rebuilds on small camera motion. */
    const val RING_HYSTERESIS_METERS = 8f

    /** Default maximum distance (m) from camera to chunk AABB for terrain shadow casting. */
    const val DEFAULT_SHADOW_CAST_DISTANCE_METERS = 96f

    /** Fraction of effective draw distance used to cap terrain shadow casting, matching scene objects. */
    const val SHADOW_CAST_DRAW_DISTANCE_FACTOR = 0.65f

    /** Maximum terrain shadow-casting radius (m) under [AdaptiveFrameGovernor.BudgetTier.BALANCED]. */
    const val BALANCED_SHADOW_CAST_DISTANCE_METERS = 64f

    /** Maximum terrain shadow-casting radius (m) on [DeviceTier.CONSTRAINED] hardware. */
    const val CONSTRAINED_SHADOW_CAST_DISTANCE_METERS = 48f

    /** Maximum terrain shadow-casting radius (m) under [AdaptiveFrameGovernor.BudgetTier.CONSERVE] or Battery Saver. */
    const val CONSERVE_SHADOW_CAST_DISTANCE_METERS = 32f

    /** Hysteresis margin (m) around the shadow-casting cutoff distance. */
    const val SHADOW_CAST_HYSTERESIS_METERS = 8f

    fun sanitizeStep(step: Int): Int = when {
        step <= STEP_FULL -> STEP_FULL
        step <= STEP_MEDIUM -> STEP_MEDIUM
        else -> STEP_COARSE
    }

    /**
     * Select power-of-two terrain sample stride (`1`, `2`, or `4`) from [effectiveLodFactor] and
     * [budgetTier], clamped to at least [minStep] (e.g. `2` on OpenGL ES 2.0 for 16-bit index safety).
     */
    fun selectStep(
        effectiveLodFactor: Float,
        budgetTier: AdaptiveFrameGovernor.BudgetTier,
        minStep: Int = STEP_FULL,
    ): Int {
        val lodStep = when {
            effectiveLodFactor < 0.85f -> STEP_COARSE
            effectiveLodFactor < 1.5f -> STEP_MEDIUM
            else -> STEP_FULL
        }
        val tierStep = when (budgetTier) {
            AdaptiveFrameGovernor.BudgetTier.FULL -> STEP_FULL
            AdaptiveFrameGovernor.BudgetTier.BALANCED -> STEP_MEDIUM
            AdaptiveFrameGovernor.BudgetTier.CONSERVE -> STEP_COARSE
        }
        return sanitizeStep(maxOf(lodStep, tierStep, minStep))
    }

    /**
     * Compute Euclidean distance from the camera to a chunk's axis-aligned bounding box.
     * Uses 3D distance when [camZ], [minZ], and [maxZ] are finite, otherwise 2D XY distance.
     */
    fun chunkDistance(
        bounds: TerrainChunkGrid.ChunkBounds,
        camX: Float,
        camY: Float,
        camZ: Float = Float.NaN,
        minZ: Float = Float.NaN,
        maxZ: Float = Float.NaN,
    ): Float {
        val dx = when {
            camX < bounds.xStart -> bounds.xStart - camX
            camX > bounds.xEnd -> camX - bounds.xEnd
            else -> 0f
        }
        val dy = when {
            camY < bounds.yStart -> bounds.yStart - camY
            camY > bounds.yEnd -> camY - bounds.yEnd
            else -> 0f
        }
        val dz = if (camZ.isFinite() && minZ.isFinite() && maxZ.isFinite()) {
            when {
                camZ < minZ -> minZ - camZ
                camZ > maxZ -> camZ - maxZ
                else -> 0f
            }
        } else {
            0f
        }
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    /**
     * Select a per-chunk power-of-two stride (`1`, `2`, or `4`) from camera [distance] to the
     * chunk bounding box, [effectiveLodFactor], [budgetTier], and [minStep], applying hysteresis
     * around ring boundaries relative to [previousStep].
     */
    fun selectChunkStep(
        distance: Float,
        effectiveLodFactor: Float,
        budgetTier: AdaptiveFrameGovernor.BudgetTier,
        minStep: Int = STEP_FULL,
        previousStep: Int? = null,
        nearMaxMeters: Float = NEAR_RING_MAX_DISTANCE_METERS,
        midMaxMeters: Float = MID_RING_MAX_DISTANCE_METERS,
        hysteresisMeters: Float = RING_HYSTERESIS_METERS,
    ): Int {
        val baseStep = selectStep(effectiveLodFactor, budgetTier, minStep)
        return selectChunkStepForBase(
            distance = distance,
            baseStep = baseStep,
            previousStep = previousStep,
            nearMaxMeters = nearMaxMeters,
            midMaxMeters = midMaxMeters,
            hysteresisMeters = hysteresisMeters,
        )
    }

    /**
     * Select a per-chunk stride given a precomputed [baseStep] floor and camera [distance],
     * applying hysteresis relative to [previousStep].
     */
    fun selectChunkStepForBase(
        distance: Float,
        baseStep: Int,
        previousStep: Int? = null,
        nearMaxMeters: Float = NEAR_RING_MAX_DISTANCE_METERS,
        midMaxMeters: Float = MID_RING_MAX_DISTANCE_METERS,
        hysteresisMeters: Float = RING_HYSTERESIS_METERS,
    ): Int {
        val safeBase = sanitizeStep(baseStep)
        val safeDist = if (distance.isFinite()) distance.coerceAtLeast(0f) else 0f
        val safeHyst = hysteresisMeters.coerceAtLeast(0f)
        val distanceStep = if (previousStep == null) {
            when {
                safeDist <= nearMaxMeters -> STEP_FULL
                safeDist <= midMaxMeters -> STEP_MEDIUM
                else -> STEP_COARSE
            }
        } else {
            val prev = sanitizeStep(previousStep)
            val nearCoarsen = nearMaxMeters + safeHyst
            val nearRefine = (nearMaxMeters - safeHyst).coerceAtLeast(0f)
            val midCoarsen = midMaxMeters + safeHyst
            val midRefine = (midMaxMeters - safeHyst).coerceAtLeast(nearMaxMeters)
            when (prev) {
                STEP_FULL -> when {
                    safeDist > midCoarsen -> STEP_COARSE
                    safeDist > nearCoarsen -> STEP_MEDIUM
                    else -> STEP_FULL
                }

                STEP_MEDIUM -> when {
                    safeDist > midCoarsen -> STEP_COARSE
                    safeDist < nearRefine -> STEP_FULL
                    else -> STEP_MEDIUM
                }

                else -> when {
                    safeDist < nearRefine -> STEP_FULL
                    safeDist < midRefine -> STEP_MEDIUM
                    else -> STEP_COARSE
                }
            }
        }
        return sanitizeStep(maxOf(distanceStep, safeBase))
    }

    /**
     * Resolve the runtime terrain shadow-casting radius (m) from [drawDistanceMeters], hardware
     * [deviceTier], adaptive governor [budgetTier], [batterySaverEnabled], and [shadowsEnabled].
     *
     * Returns `0f` when shadows are disabled or [drawDistanceMeters] is non-finite or non-positive.
     */
    fun resolveShadowRadiusMeters(
        drawDistanceMeters: Float,
        deviceTier: DeviceTier,
        budgetTier: AdaptiveFrameGovernor.BudgetTier,
        batterySaverEnabled: Boolean,
        shadowsEnabled: Boolean,
    ): Float {
        if (!shadowsEnabled || !drawDistanceMeters.isFinite() || drawDistanceMeters <= 0f) {
            return 0f
        }
        val baseRadius = minOf(
            drawDistanceMeters * SHADOW_CAST_DRAW_DISTANCE_FACTOR,
            DEFAULT_SHADOW_CAST_DISTANCE_METERS,
        )
        val tierCap = when {
            batterySaverEnabled || budgetTier == AdaptiveFrameGovernor.BudgetTier.CONSERVE ->
                CONSERVE_SHADOW_CAST_DISTANCE_METERS

            deviceTier == DeviceTier.CONSTRAINED ->
                CONSTRAINED_SHADOW_CAST_DISTANCE_METERS

            budgetTier == AdaptiveFrameGovernor.BudgetTier.BALANCED ->
                BALANCED_SHADOW_CAST_DISTANCE_METERS

            else -> DEFAULT_SHADOW_CAST_DISTANCE_METERS
        }
        return minOf(baseRadius, tierCap).coerceAtLeast(0f)
    }

    /**
     * Determine whether a terrain chunk at [distance] from the camera should cast shadows into
     * directional and spot shadow maps, with hysteresis relative to [previouslyCasting].
     */
    fun shouldCastShadows(
        distance: Float,
        previouslyCasting: Boolean? = null,
        shadowRadiusMeters: Float = DEFAULT_SHADOW_CAST_DISTANCE_METERS,
        hysteresisMeters: Float = SHADOW_CAST_HYSTERESIS_METERS,
    ): Boolean {
        if (!shadowRadiusMeters.isFinite() || shadowRadiusMeters <= 0f) return false
        val safeDist = if (distance.isFinite()) distance.coerceAtLeast(0f) else 0f
        val safeHyst = if (hysteresisMeters.isFinite()) hysteresisMeters.coerceAtLeast(0f) else 0f
        return when (previouslyCasting) {
            null -> safeDist <= shadowRadiusMeters
            true -> safeDist <= shadowRadiusMeters + safeHyst
            false -> safeDist < (shadowRadiusMeters - safeHyst).coerceAtLeast(0f)
        }
    }
}

/**
 * Pure-Kotlin 8x8 chunk partitioning and mesh construction for a 256x256 region heightmap.
 * Each chunk covers a 2x2 block of 16x16 simulator patches (at most 33x33 surface vertices plus
 * downward edge skirts, guaranteeing 16-bit USHORT index buffers) and computes central-difference
 * normals across the full 256x256 height array so adjacent chunk seams share identical normals.
 */
internal object TerrainChunkGrid {
    const val CHUNKS_PER_EDGE = 8
    const val CHUNK_COUNT = CHUNKS_PER_EDGE * CHUNKS_PER_EDGE
    const val PATCHES_PER_CHUNK = 2
    const val SAMPLES_PER_CHUNK = 32

    /** Minimum downward skirt drop (m) so flat coastal terrain does not leak beneath shallow water. */
    const val MIN_SKIRT_DEPTH_METERS = 0.25f

    /** Base downward skirt drop per sample stride (m). */
    const val SKIRT_BASE_DROP_PER_STEP_METERS = 0.25f

    /** Maximum downward skirt drop (m) to seal steep height-gradient cracks without deep overhang. */
    const val MAX_SKIRT_DEPTH_METERS = 4.0f

    data class ChunkBounds(
        val cx: Int,
        val cy: Int,
        val xStart: Int,
        val xEnd: Int,
        val yStart: Int,
        val yEnd: Int,
    ) {
        val width: Int get() = xEnd - xStart + 1
        val height: Int get() = yEnd - yStart + 1
        val vertexCount: Int get() = width * height
        val triangleCount: Int get() = (width - 1) * (height - 1) * 2
    }

    fun chunkIndex(cx: Int, cy: Int): Int = cy * CHUNKS_PER_EDGE + cx

    fun chunkBounds(cx: Int, cy: Int): ChunkBounds {
        require(cx in 0 until CHUNKS_PER_EDGE && cy in 0 until CHUNKS_PER_EDGE) {
            "Chunk ($cx, $cy) out of bounds"
        }
        val maxSample = Heightmap.SIZE - 1
        val xStart = cx * SAMPLES_PER_CHUNK
        val yStart = cy * SAMPLES_PER_CHUNK
        val xEnd = minOf(xStart + SAMPLES_PER_CHUNK, maxSample)
        val yEnd = minOf(yStart + SAMPLES_PER_CHUNK, maxSample)
        return ChunkBounds(cx, cy, xStart, xEnd, yStart, yEnd)
    }

    fun chunkSampleWidth(bounds: ChunkBounds, step: Int): Int {
        val stride = TerrainLodPolicy.sanitizeStep(step)
        return (bounds.xEnd - bounds.xStart + stride - 1) / stride + 1
    }

    fun chunkSampleHeight(bounds: ChunkBounds, step: Int): Int {
        val stride = TerrainLodPolicy.sanitizeStep(step)
        return (bounds.yEnd - bounds.yStart + stride - 1) / stride + 1
    }

    fun chunkVertexCount(w: Int, h: Int, includeSkirts: Boolean = true): Int = w * h + if (includeSkirts) 2 * (w + h) else 0

    fun chunkIndexCount(w: Int, h: Int, includeSkirts: Boolean = true): Int = (w - 1) * (h - 1) * 6 + if (includeSkirts) 12 * (w + h - 2) else 0

    /**
     * Map a 16x16 dirty-patch mask to the 8x8 dirty-chunk mask, including adjacent chunks whose
     * shared border vertices or central-difference normals depend on any sample in the dirty patch.
     */
    fun dirtyChunksForPatches(dirtyPatches: BooleanArray): BooleanArray {
        val dirtyChunks = BooleanArray(CHUNK_COUNT)
        val patchesPerEdge = Heightmap.PATCHES_PER_EDGE
        for (py in 0 until patchesPerEdge) {
            for (px in 0 until patchesPerEdge) {
                if (!dirtyPatches[py * patchesPerEdge + px]) continue
                val cx = px / PATCHES_PER_CHUNK
                val cy = py / PATCHES_PER_CHUNK
                dirtyChunks[chunkIndex(cx, cy)] = true

                val leftEdge = (px and 1) == 0 && cx > 0
                val rightEdge = (px and 1) == 1 && cx < CHUNKS_PER_EDGE - 1
                val bottomEdge = (py and 1) == 0 && cy > 0
                val topEdge = (py and 1) == 1 && cy < CHUNKS_PER_EDGE - 1

                if (leftEdge) dirtyChunks[chunkIndex(cx - 1, cy)] = true
                if (rightEdge) dirtyChunks[chunkIndex(cx + 1, cy)] = true
                if (bottomEdge) dirtyChunks[chunkIndex(cx, cy - 1)] = true
                if (topEdge) dirtyChunks[chunkIndex(cx, cy + 1)] = true
                if (leftEdge && bottomEdge) dirtyChunks[chunkIndex(cx - 1, cy - 1)] = true
                if (leftEdge && topEdge) dirtyChunks[chunkIndex(cx - 1, cy + 1)] = true
                if (rightEdge && bottomEdge) dirtyChunks[chunkIndex(cx + 1, cy - 1)] = true
            }
        }
        return dirtyChunks
    }

    /**
     * Build counter-clockwise triangle indices (seen from above) for a chunk grid of [w] x [h]
     * surface vertices, optionally appending outward-facing CCW downward edge skirt strips along
     * all four chunk borders.
     */
    internal fun buildChunkIndices(
        w: Int,
        h: Int,
        includeSkirts: Boolean = true,
    ): IntArray {
        val idx = IntArray(chunkIndexCount(w, h, includeSkirts))
        var t = 0
        for (lj in 0 until h - 1) {
            for (li in 0 until w - 1) {
                val a = lj * w + li
                val b = a + 1
                val c = a + w
                val d = c + 1
                // Counter-clockwise seen from above.
                idx[t++] = a
                idx[t++] = b
                idx[t++] = d
                idx[t++] = a
                idx[t++] = d
                idx[t++] = c
            }
        }
        if (includeSkirts) {
            val southSkirtStart = w * h
            val northSkirtStart = southSkirtStart + w
            val westSkirtStart = northSkirtStart + w
            val eastSkirtStart = westSkirtStart + h

            // South edge (lj = 0, outward normal -Y): CCW outward triangles (t0, b0, b1), (t0, b1, t1).
            for (li in 0 until w - 1) {
                val t0 = li
                val t1 = li + 1
                val b0 = southSkirtStart + li
                val b1 = b0 + 1
                idx[t++] = t0
                idx[t++] = b0
                idx[t++] = b1
                idx[t++] = t0
                idx[t++] = b1
                idx[t++] = t1
            }

            // North edge (lj = h - 1, outward normal +Y): CCW outward triangles (t0, t1, b1), (t0, b1, b0).
            val northRow = (h - 1) * w
            for (li in 0 until w - 1) {
                val t0 = northRow + li
                val t1 = t0 + 1
                val b0 = northSkirtStart + li
                val b1 = b0 + 1
                idx[t++] = t0
                idx[t++] = t1
                idx[t++] = b1
                idx[t++] = t0
                idx[t++] = b1
                idx[t++] = b0
            }

            // West edge (li = 0, outward normal -X): CCW outward triangles (t0, t1, b1), (t0, b1, b0).
            for (lj in 0 until h - 1) {
                val t0 = lj * w
                val t1 = (lj + 1) * w
                val b0 = westSkirtStart + lj
                val b1 = b0 + 1
                idx[t++] = t0
                idx[t++] = t1
                idx[t++] = b1
                idx[t++] = t0
                idx[t++] = b1
                idx[t++] = b0
            }

            // East edge (li = w - 1, outward normal +X): CCW outward triangles (t0, b0, b1), (t0, b1, t1).
            val eastCol = w - 1
            for (lj in 0 until h - 1) {
                val t0 = lj * w + eastCol
                val t1 = (lj + 1) * w + eastCol
                val b0 = eastSkirtStart + lj
                val b1 = b0 + 1
                idx[t++] = t0
                idx[t++] = b0
                idx[t++] = b1
                idx[t++] = t0
                idx[t++] = b1
                idx[t++] = t1
            }
        }
        return idx
    }

    private fun computeSkirtDrop(
        heights: FloatArray,
        n: Int,
        i: Int,
        j: Int,
        stride: Int,
        alongX: Boolean,
    ): Float {
        val baseDrop = (SKIRT_BASE_DROP_PER_STEP_METERS * stride).coerceIn(
            MIN_SKIRT_DEPTH_METERS,
            MAX_SKIRT_DEPTH_METERS,
        )
        val centerH = heights[j * n + i]
        var maxLocalDrop = 0f
        if (alongX) {
            val rowOffset = j * n
            val startX = maxOf(i - stride, 0)
            val endX = minOf(i + stride, n - 1)
            for (sx in startX..endX) {
                val drop = centerH - heights[rowOffset + sx]
                if (drop > maxLocalDrop) maxLocalDrop = drop
            }
            val jDown = maxOf(j - 1, 0)
            val jUp = minOf(j + 1, n - 1)
            val dropDown = centerH - heights[jDown * n + i]
            val dropUp = centerH - heights[jUp * n + i]
            if (dropDown > maxLocalDrop) maxLocalDrop = dropDown
            if (dropUp > maxLocalDrop) maxLocalDrop = dropUp
        } else {
            val startY = maxOf(j - stride, 0)
            val endY = minOf(j + stride, n - 1)
            for (sy in startY..endY) {
                val drop = centerH - heights[sy * n + i]
                if (drop > maxLocalDrop) maxLocalDrop = drop
            }
            val rowOffset = j * n
            val iLeft = maxOf(i - 1, 0)
            val iRight = minOf(i + 1, n - 1)
            val dropLeft = centerH - heights[rowOffset + iLeft]
            val dropRight = centerH - heights[rowOffset + iRight]
            if (dropLeft > maxLocalDrop) maxLocalDrop = dropLeft
            if (dropRight > maxLocalDrop) maxLocalDrop = dropRight
        }
        return maxOf(baseDrop, maxLocalDrop + 0.1f).coerceIn(
            MIN_SKIRT_DEPTH_METERS,
            MAX_SKIRT_DEPTH_METERS,
        )
    }

    /**
     * Populate world positions, central-difference normals (sampled from the full 256x256
     * [heights] grid so chunk seams match), and global UVs into caller-supplied scratch arrays
     * at power-of-two sample stride [step] (`1`, `2`, or `4`).
     *
     * When [includeSkirts] is `true`, appends `2 * (w + h)` downward edge skirt vertices after the
     * `w * h` surface grid vertices, copying each border vertex's exact central-difference normal
     * and UV so skirts blend smoothly without dark self-shadowing bands.
     */
    fun fillChunkVertices(
        heights: FloatArray,
        cx: Int,
        cy: Int,
        pos: FloatArray,
        nrm: FloatArray,
        uv: FloatArray,
        step: Int = TerrainLodPolicy.STEP_FULL,
        includeSkirts: Boolean = true,
    ) {
        val n = Heightmap.SIZE
        val invMax = 1f / (n - 1f)
        val stride = TerrainLodPolicy.sanitizeStep(step)
        val bounds = chunkBounds(cx, cy)
        val w = (bounds.xEnd - bounds.xStart + stride - 1) / stride + 1
        val h = (bounds.yEnd - bounds.yStart + stride - 1) / stride + 1

        var v = 0
        for (lj in 0 until h) {
            val j = minOf(bounds.yStart + lj * stride, bounds.yEnd)
            val jDown = maxOf(j - 1, 0)
            val jUp = minOf(j + 1, n - 1)
            val dySpan = (jUp - jDown).toFloat()
            val rowOffset = j * n
            val downOffset = jDown * n
            val upOffset = jUp * n
            for (li in 0 until w) {
                val i = minOf(bounds.xStart + li * stride, bounds.xEnd)
                val iLeft = maxOf(i - 1, 0)
                val iRight = minOf(i + 1, n - 1)
                val hl = heights[rowOffset + iLeft]
                val hr = heights[rowOffset + iRight]
                val hd = heights[downOffset + i]
                val hu = heights[upOffset + i]
                val dx = (hr - hl) / (iRight - iLeft)
                val dy = (hu - hd) / dySpan
                val len = sqrt(dx * dx + dy * dy + 1f)

                val v3 = v * 3
                pos[v3] = i.toFloat()
                pos[v3 + 1] = j.toFloat()
                pos[v3 + 2] = heights[rowOffset + i]
                nrm[v3] = -dx / len
                nrm[v3 + 1] = -dy / len
                nrm[v3 + 2] = 1f / len

                val v2 = v * 2
                uv[v2] = i * invMax
                uv[v2 + 1] = j * invMax
                v++
            }
        }

        if (!includeSkirts) return

        // Append South, North, West, East downward skirt vertices reusing border normals and UVs.
        // South (lj = 0)
        val southJ = bounds.yStart
        for (li in 0 until w) {
            val i = minOf(bounds.xStart + li * stride, bounds.xEnd)
            val srcVert = li
            val drop = computeSkirtDrop(heights, n, i, southJ, stride, alongX = true)
            copySkirtVertex(pos, nrm, uv, srcVert, v++, drop)
        }
        // North (lj = h - 1)
        val northJ = bounds.yEnd
        val northRow = (h - 1) * w
        for (li in 0 until w) {
            val i = minOf(bounds.xStart + li * stride, bounds.xEnd)
            val srcVert = northRow + li
            val drop = computeSkirtDrop(heights, n, i, northJ, stride, alongX = true)
            copySkirtVertex(pos, nrm, uv, srcVert, v++, drop)
        }
        // West (li = 0)
        val westI = bounds.xStart
        for (lj in 0 until h) {
            val j = minOf(bounds.yStart + lj * stride, bounds.yEnd)
            val srcVert = lj * w
            val drop = computeSkirtDrop(heights, n, westI, j, stride, alongX = false)
            copySkirtVertex(pos, nrm, uv, srcVert, v++, drop)
        }
        // East (li = w - 1)
        val eastI = bounds.xEnd
        val eastCol = w - 1
        for (lj in 0 until h) {
            val j = minOf(bounds.yStart + lj * stride, bounds.yEnd)
            val srcVert = lj * w + eastCol
            val drop = computeSkirtDrop(heights, n, eastI, j, stride, alongX = false)
            copySkirtVertex(pos, nrm, uv, srcVert, v++, drop)
        }
    }

    private fun copySkirtVertex(
        pos: FloatArray,
        nrm: FloatArray,
        uv: FloatArray,
        srcVert: Int,
        dstVert: Int,
        drop: Float,
    ) {
        val s3 = srcVert * 3
        val d3 = dstVert * 3
        pos[d3] = pos[s3]
        pos[d3 + 1] = pos[s3 + 1]
        pos[d3 + 2] = pos[s3 + 2] - drop
        nrm[d3] = nrm[s3]
        nrm[d3 + 1] = nrm[s3 + 1]
        nrm[d3 + 2] = nrm[s3 + 2]
        val s2 = srcVert * 2
        val d2 = dstVert * 2
        uv[d2] = uv[s2]
        uv[d2 + 1] = uv[s2 + 1]
    }

    /**
     * Build one chunk's [MeshFace] with world positions, global UVs matching the 256x256
     * composition texture, central-difference normals sampled from the full [heights] grid, and
     * optional downward edge skirts at power-of-two sample stride [step] (`1`, `2`, or `4`).
     */
    fun buildChunkMesh(
        heights: FloatArray,
        cx: Int,
        cy: Int,
        step: Int = TerrainLodPolicy.STEP_FULL,
        includeSkirts: Boolean = true,
    ): MeshFace {
        val stride = TerrainLodPolicy.sanitizeStep(step)
        val bounds = chunkBounds(cx, cy)
        val w = (bounds.xEnd - bounds.xStart + stride - 1) / stride + 1
        val h = (bounds.yEnd - bounds.yStart + stride - 1) / stride + 1
        val vertCount = chunkVertexCount(w, h, includeSkirts)
        val pos = FloatArray(vertCount * 3)
        val nrm = FloatArray(vertCount * 3)
        val uv = FloatArray(vertCount * 2)
        fillChunkVertices(heights, cx, cy, pos, nrm, uv, stride, includeSkirts)

        val idx = buildChunkIndices(w, h, includeSkirts)
        return MeshFace(0, pos, nrm, uv, idx)
    }

    /**
     * Compute the surface height range (`[minZ, maxZ]`) for chunk ([cx], [cy]) from [heights]
     * and write it into [outMinZ]/[outMaxZ] at [chunkIdx].
     */
    fun computeChunkHeightRange(
        heights: FloatArray,
        cx: Int,
        cy: Int,
        outMinZ: FloatArray,
        outMaxZ: FloatArray,
        chunkIdx: Int,
    ) {
        val n = Heightmap.SIZE
        val bounds = chunkBounds(cx, cy)
        var minZ = Float.POSITIVE_INFINITY
        var maxZ = Float.NEGATIVE_INFINITY
        for (j in bounds.yStart..bounds.yEnd) {
            val rowOffset = j * n
            for (i in bounds.xStart..bounds.xEnd) {
                val z = heights[rowOffset + i]
                if (z < minZ) minZ = z
                if (z > maxZ) maxZ = z
            }
        }
        outMinZ[chunkIdx] = minZ
        outMaxZ[chunkIdx] = maxZ
    }
}

/**
 * Outcome of one [TerrainRenderer.update] or [FilamentTerrainChunkController.update] frame.
 *
 * @property rebuiltChunks Number of terrain chunks rebuilt or updated in place this frame.
 * @property shadowDirty True only when a shadow-casting chunk was rebuilt or any chunk toggled
 *   its shadow-casting state, avoiding projector shadow invalidation on distant LOD transitions.
 */
data class TerrainUpdateResult(
    val rebuiltChunks: Int,
    val shadowDirty: Boolean,
)

/**
 * Alternates between two persistent native-order direct [ByteBuffer]s for asynchronous Filament
 * composition texture uploads so CPU writes never race with an in-flight `Texture.setImage`.
 */
internal class TerrainCompositionUploadBuffers {
    private var buffers: Array<ByteBuffer>? = null
    private var nextIndex: Int = 0

    fun nextBuffer(byteCount: Int): ByteBuffer {
        var pair = buffers
        if (pair == null || pair[0].capacity() < byteCount) {
            pair = arrayOf(
                ByteBuffer.allocateDirect(byteCount).order(ByteOrder.nativeOrder()),
                ByteBuffer.allocateDirect(byteCount).order(ByteOrder.nativeOrder()),
            )
            buffers = pair
            nextIndex = 0
        }
        val buf = pair[nextIndex]
        nextIndex = nextIndex xor 1
        buf.clear()
        buf.limit(byteCount)
        return buf
    }

    fun clear() {
        buffers = null
        nextIndex = 0
    }
}

/**
 * Pure-Kotlin ownership holder for [TerrainRenderer]'s lit and chunk material instances.
 *
 * When [useLitMaterial] is `true`, [chunkInstance] aliases [litInstance] and [destroy] only
 * destroys [litInstance] once. When [useLitMaterial] is `false` (software OpenGL ES),
 * [chunkInstance] is a dedicated caller-owned unlit instance created via [createUnlitInstance]
 * — never borrowed from [Materials]'s evictable face cache — so cache eviction/trim cannot
 * destroy it while [TerrainRenderer] is alive, and [destroy] unregisters and destroys both
 * instances cleanly.
 */
internal class TerrainMaterialOwnership<T : Any>(
    val useLitMaterial: Boolean,
    val litInstance: T,
    createUnlitInstance: () -> T,
) {
    val chunkInstance: T = if (useLitMaterial) litInstance else createUnlitInstance()

    val ownsDedicatedChunkInstance: Boolean
        get() = chunkInstance !== litInstance

    inline fun destroy(
        unregisterLit: (T) -> Unit,
        unregisterUnlit: (T) -> Unit,
        destroyInstance: (T) -> Unit,
    ) {
        unregisterLit(litInstance)
        destroyInstance(litInstance)
        if (chunkInstance !== litInstance) {
            unregisterUnlit(chunkInstance)
            destroyInstance(chunkInstance)
        }
    }
}

/**
 * The region's ground: a 256 x 256 height grid partitioned into an 8 x 8 grid of frustum-culled
 * lit chunks sharing one PBR terrain [MaterialInstance].
 */
class TerrainRenderer(
    private val engine: Engine,
    private val scene: Scene,
    private val materials: Materials,
    private val textures: GpuTextures,
    private val materialFetcher: MaterialFetcher? = null,
    private val textureFetcher: TextureFetcher? = null,
    deviceTier: DeviceTier = DeviceTier.STANDARD,
    maxTextureDimension: Int = TERRAIN_PBR_ARRAY_DIMENSION,
    private val textureDestroyer: FilamentTextureDestroyer? = null,
    private val useLitMaterial: Boolean = true,
) {
    private val pbrState = TerrainPbrLayerState()
    private var pbrArrayDimension: Int = resolveTerrainPbrArrayDimension(deviceTier, maxTextureDimension)
    private val sliceCache = TerrainPbrSliceCache(
        dim = pbrArrayDimension,
        maxEntries = resolveTerrainPbrSliceCacheMaxEntries(deviceTier),
    )
    private val uploadedSliceIds = HashSet<UUID>(16)
    private var lastTextureCapabilityUrl: String? = null
    private val chunkEntities = IntArray(TerrainChunkGrid.CHUNK_COUNT)
    private val chunkFaces = arrayOfNulls<GpuFace>(TerrainChunkGrid.CHUNK_COUNT)
    private val chunkInScene = BooleanArray(TerrainChunkGrid.CHUNK_COUNT)
    private val chunkVisibilityBatch = EntityBatchBuffer(initialCapacity = TerrainChunkGrid.CHUNK_COUNT)
    private var composition: Texture? = null
    private var compositionValues: FloatArray? = null
    private var compositionBytes: ByteArray? = null
    private val compositionUploadBuffers = TerrainCompositionUploadBuffers()
    private val defaultDetailArray: Texture
    private val defaultNormalArray: Texture
    private val defaultMrArray: Texture
    private val defaultEmissiveArray: Texture
    private val pbrArrayUploader: TerrainPbrArrayUploader<Texture>
    private val materialOwnership = TerrainMaterialOwnership(
        useLitMaterial = useLitMaterial,
        litInstance = materials.terrain.createInstance(),
        createUnlitInstance = { materials.createUnlitTerrainInstance() },
    )
    private val instance: MaterialInstance
        get() = materialOwnership.litInstance
    private val chunkMaterialInstance: MaterialInstance
        get() = materialOwnership.chunkInstance
    private val clampSampler = TextureSampler(
        TextureSampler.MinFilter.LINEAR,
        TextureSampler.MagFilter.LINEAR,
        TextureSampler.WrapMode.CLAMP_TO_EDGE,
    )
    private val rebuildThrottle = TerrainRebuildThrottle()
    private val chunkController = FilamentTerrainChunkController(
        sink = object : FilamentTerrainChunkSink<GpuFace> {
            override fun chunkVertexCount(chunk: GpuFace): Int = chunk.vertexCount

            override fun chunkIndexCount(chunk: GpuFace): Int = chunk.indexCount

            override fun updateChunkVertices(
                chunkIdx: Int,
                chunk: GpuFace,
                face: MeshFace,
            ): Boolean {
                val existingEntity = chunkEntities[chunkIdx]
                if (existingEntity == 0) return false
                val existingFace = chunk
                val scratch = face
                val updatedBounds = Geometry.updateVertices(engine, existingFace, scratch)
                if (updatedBounds != null) {
                    val rm = engine.renderableManager
                    val ri = rm.getInstance(existingEntity)
                    if (ri != 0) {
                        rm.setAxisAlignedBoundingBox(ri, updatedBounds)
                    }
                }
                return true
            }

            override fun uploadChunk(
                chunkIdx: Int,
                face: MeshFace,
                castShadows: Boolean,
            ): GpuFace {
                val newFace = Geometry.upload(engine, face)
                val e = EntityManager.get().create()
                RenderableManager.Builder(1)
                    .boundingBox(newFace.bounds)
                    .geometry(0, RenderableManager.PrimitiveType.TRIANGLES, newFace.vb, newFace.ib, 0, newFace.indexCount)
                    .material(0, chunkMaterialInstance)
                    .culling(true)
                    // Spot and directional shadows: terrain shadow casting is distance-gated
                    // per chunk; receiveShadows stays enabled on lit hardware GPUs and off on
                    // software OpenGL ES unlit fallback.
                    .castShadows(castShadows)
                    .receiveShadows(useLitMaterial)
                    .build(engine, e)
                chunkEntities[chunkIdx] = e
                chunkFaces[chunkIdx] = newFace
                if (visible) {
                    scene.addEntity(e)
                    chunkInScene[chunkIdx] = true
                }
                return newFace
            }

            override fun setChunkCastShadows(
                chunkIdx: Int,
                chunk: GpuFace,
                castShadows: Boolean,
            ) {
                val e = chunkEntities[chunkIdx]
                if (e == 0) return
                val rm = engine.renderableManager
                val ri = rm.getInstance(e)
                if (ri != 0) {
                    rm.setCastShadows(ri, castShadows)
                }
            }

            override fun destroyChunk(chunkIdx: Int, chunk: GpuFace) {
                val e = chunkEntities[chunkIdx]
                if (e != 0) {
                    if (chunkInScene[chunkIdx]) {
                        scene.remove(e)
                        chunkInScene[chunkIdx] = false
                    }
                    engine.destroyEntity(e)
                    EntityManager.get().destroy(e)
                    chunkEntities[chunkIdx] = 0
                }
                chunk.destroy(engine)
                chunkFaces[chunkIdx] = null
            }

            override fun uploadComposition(
                heights: FloatArray,
                info: TerrainInfo?,
                gridX: Int,
                gridY: Int,
            ) {
                uploadCompositionTexture(heights, info, gridX, gridY)
            }
        },
        throttle = rebuildThrottle,
    )
    private var visible = true
    private var triplanarEnabled = false

    val isVisibleInScene: Boolean get() = chunkInScene.any { it }

    fun setTriplanarEnabled(enabled: Boolean) {
        if (triplanarEnabled == enabled) return
        triplanarEnabled = enabled
        instance.setParameter("uUseTriplanar", if (enabled) 1f else 0f)
    }

    private var appliedUnderwaterCausticsStrength: Float = 0f

    /**
     * Pushes tier-gated procedural underwater caustics uniforms onto `terrain.mat`.
     * When [strength] is `<= 0.001f`, zeroes `uUnderwaterCausticsStrength` once and skips all
     * subsequent JNI parameter updates so low-end / battery-saver tiers pay zero overhead.
     */
    fun updateUnderwaterCaustics(
        strength: Float,
        timeSeconds: Float,
        colorR: Float,
        colorG: Float,
        colorB: Float,
    ) {
        if (strength <= 0.001f) {
            if (appliedUnderwaterCausticsStrength > 0f) {
                instance.setParameter("uUnderwaterCausticsStrength", 0f)
                appliedUnderwaterCausticsStrength = 0f
            }
            return
        }
        instance.setParameter("uUnderwaterCausticsStrength", strength)
        instance.setParameter("uUnderwaterCausticsTime", timeSeconds)
        instance.setParameter("uUnderwaterCausticsColor", colorR, colorG, colorB)
        appliedUnderwaterCausticsStrength = strength
    }

    fun setVisible(show: Boolean) {
        visible = show
        chunkVisibilityBatch.clear()
        for (idx in 0 until TerrainChunkGrid.CHUNK_COUNT) {
            val e = chunkEntities[idx]
            if (e == 0) continue
            if (show && !chunkInScene[idx]) {
                chunkVisibilityBatch.add(e)
                chunkInScene[idx] = true
            } else if (!show && chunkInScene[idx]) {
                chunkVisibilityBatch.add(e)
                chunkInScene[idx] = false
            }
        }
        if (show) {
            chunkVisibilityBatch.flush { entities -> scene.addEntities(entities) }
        } else {
            chunkVisibilityBatch.flush { entities -> scene.removeEntities(entities) }
        }
    }

    init {
        defaultDetailArray = createSolidLayerArrayTexture(255, 255, 255, 255, srgb = true)
        defaultNormalArray = createSolidLayerArrayTexture(128, 128, 255, 255)
        defaultMrArray = createSolidLayerArrayTexture(255, 255, 255, 255)
        defaultEmissiveArray = createSolidLayerArrayTexture(255, 255, 255, 255, srgb = true)
        pbrArrayUploader = TerrainPbrArrayUploader(
            dim = pbrArrayDimension,
            supportsRgba8Mipmaps = textures.supportsRgba8Mipmaps,
            supportsSrgb8A8Mipmaps = resolveTerrainSrgbArrayMipmappable(
                supportsSrgb8A8 = textures.supportsSrgb8A8,
                supportsSrgb8A8Mipmaps = textures.supportsSrgb8A8Mipmaps,
                supportsRgba8Mipmaps = textures.supportsRgba8Mipmaps,
            ),
            stagingPool = createTerrainPbrStagingPool(deviceTier),
            createTexture = { dim, mipPlan ->
                createArrayTexture(dim, mipPlan, Texture.InternalFormat.RGBA8)
            },
            createSrgbTexture = { dim, mipPlan ->
                val format = if (textures.supportsSrgb8A8) {
                    Texture.InternalFormat.SRGB8_A8
                } else {
                    Texture.InternalFormat.RGBA8
                }
                createArrayTexture(dim, mipPlan, format)
            },
            bindTexture = { paramName, tex ->
                instance.setParameter(paramName, tex, materials.sampler)
            },
            uploadSlice = { tex, layer, dim, buf, executor, callback ->
                tex.uploadImage(
                    engine,
                    0,
                    0,
                    0,
                    layer,
                    dim,
                    dim,
                    1,
                    buf,
                    Texture.Format.RGBA,
                    Texture.Type.UBYTE,
                    executor,
                    callback,
                )
            },
            generateMipmaps = { tex -> tex.generateMipmaps(engine) },
            destroyTexture = { tex ->
                if (textureDestroyer != null) textureDestroyer.destroyImmediately(tex) else engine.destroyTexture(tex)
            },
        )
        instance.setParameter("uComposition", materials.white, clampSampler)
        for (i in 0..3) {
            val c = pbrState.appliedFallbacks[i]
            instance.setParameter("uFallback$i", c[0], c[1], c[2])
            instance.setParameter("uBaseColorFactor$i", 1f, 1f, 1f)
            instance.setParameter("uEmissiveFactor$i", 0f, 0f, 0f)
            instance.setParameter("uBaseXform$i", 1f, 0f, 0f, 1f)
            instance.setParameter("uNormalXform$i", 1f, 0f, 0f, 1f)
            instance.setParameter("uMrXform$i", 1f, 0f, 0f, 1f)
            instance.setParameter("uOcclusionXform$i", 1f, 0f, 0f, 1f)
            instance.setParameter("uEmissiveXform$i", 1f, 0f, 0f, 1f)
        }
        instance.setParameter("uDetailArray", defaultDetailArray, materials.sampler)
        instance.setParameter("uNormalArray", defaultNormalArray, materials.sampler)
        instance.setParameter("uMrArray", defaultMrArray, materials.sampler)
        instance.setParameter("uEmissiveArray", defaultEmissiveArray, materials.sampler)
        instance.setParameter("uDetailUse", 0f, 0f, 0f, 0f)
        instance.setParameter("uNormalUse", 0f, 0f, 0f, 0f)
        instance.setParameter("uMrUse", 0f, 0f, 0f, 0f)
        instance.setParameter("uOcclusionUse", 0f, 0f, 0f, 0f)
        instance.setParameter("uEmissiveUse", 0f, 0f, 0f, 0f)
        instance.setParameter(
            "uRoughnessFactors",
            TERRAIN_LEGACY_ROUGHNESS,
            TERRAIN_LEGACY_ROUGHNESS,
            TERRAIN_LEGACY_ROUGHNESS,
            TERRAIN_LEGACY_ROUGHNESS,
        )
        instance.setParameter(
            "uMetallicFactors",
            TERRAIN_LEGACY_METALLIC,
            TERRAIN_LEGACY_METALLIC,
            TERRAIN_LEGACY_METALLIC,
            TERRAIN_LEGACY_METALLIC,
        )
        instance.setParameter("uNormalScales", 1f, 1f, 1f, 1f)
        instance.setParameter("uOcclusionStrengths", 0f, 0f, 0f, 0f)
        instance.setParameter("uBaseOffset01", 0f, 0f, 0f, 0f)
        instance.setParameter("uBaseOffset23", 0f, 0f, 0f, 0f)
        instance.setParameter("uNormalOffset01", 0f, 0f, 0f, 0f)
        instance.setParameter("uNormalOffset23", 0f, 0f, 0f, 0f)
        instance.setParameter("uMrOffset01", 0f, 0f, 0f, 0f)
        instance.setParameter("uMrOffset23", 0f, 0f, 0f, 0f)
        instance.setParameter("uOcclusionOffset01", 0f, 0f, 0f, 0f)
        instance.setParameter("uOcclusionOffset23", 0f, 0f, 0f, 0f)
        instance.setParameter("uEmissiveOffset01", 0f, 0f, 0f, 0f)
        instance.setParameter("uEmissiveOffset23", 0f, 0f, 0f, 0f)
        instance.setParameter("uTileScale", 256f / TerrainComposition.DETAIL_TILE_METRES)
        instance.setParameter("uUseTriplanar", 0f)
        instance.setParameter("uUnderwaterCausticsStrength", 0f)
        instance.setParameter("uUnderwaterCausticsTime", 0f)
        instance.setParameter("uUnderwaterCausticsColor", 0f, 0f, 0f)
        materials.registerTerrainInstance(instance)
        if (materialOwnership.ownsDedicatedChunkInstance) {
            materials.registerUnlitTerrainInstance(chunkMaterialInstance)
        }
    }

    private fun createArrayTexture(
        dim: Int,
        mipPlan: GpuTextures.Companion.UncompressedMipPlan,
        format: Texture.InternalFormat,
    ): Texture = Texture.Builder()
        .width(dim)
        .height(dim)
        .depth(4)
        .levels(mipPlan.levels)
        .sampler(Texture.Sampler.SAMPLER_2D_ARRAY)
        .format(format)
        .usage(Texture.Usage.DEFAULT or mipPlan.usage)
        .build(engine)

    private fun createSolidLayerArrayTexture(
        r: Int,
        g: Int,
        b: Int,
        a: Int,
        srgb: Boolean = false,
    ): Texture {
        val format = if (srgb && textures.supportsSrgb8A8) {
            Texture.InternalFormat.SRGB8_A8
        } else {
            Texture.InternalFormat.RGBA8
        }
        val tex = Texture.Builder()
            .width(1)
            .height(1)
            .depth(4)
            .levels(1)
            .sampler(Texture.Sampler.SAMPLER_2D_ARRAY)
            .format(format)
            .build(engine)
        val buf = ByteBuffer.allocateDirect(4 * 4).order(ByteOrder.nativeOrder())
        for (layer in 0..3) {
            buf.put(r.toByte())
            buf.put(g.toByte())
            buf.put(b.toByte())
            buf.put(a.toByte())
        }
        buf.flip()
        tex.uploadImage(engine, 0, 0, 0, 0, 1, 1, 4, buf, Texture.Format.RGBA, Texture.Type.UBYTE)
        return tex
    }

    private fun retireTexture(tex: Texture) {
        if (textureDestroyer != null) {
            textureDestroyer.enqueue(tex)
        } else if (safeTextureNativeObject(tex) != 0L) {
            engine.destroyTexture(tex)
        }
    }

    private fun releasePbrArrayTextures() {
        val aliveInstance = safeMaterialNativeObject(instance) != 0L
        val detached = pbrArrayUploader.detachArrays()
        releaseTerrainPbrArrays(
            state = pbrState,
            detailArray = detached.detail,
            normalArray = detached.normal,
            mrArray = detached.mr,
            emissiveArray = detached.emissive,
            rebindDetailDefault = {
                if (aliveInstance && safeTextureNativeObject(defaultDetailArray) != 0L) {
                    instance.setParameter("uDetailArray", defaultDetailArray, materials.sampler)
                }
            },
            rebindNormalDefault = {
                if (aliveInstance && safeTextureNativeObject(defaultNormalArray) != 0L) {
                    instance.setParameter("uNormalArray", defaultNormalArray, materials.sampler)
                }
            },
            rebindMrDefault = {
                if (aliveInstance && safeTextureNativeObject(defaultMrArray) != 0L) {
                    instance.setParameter("uMrArray", defaultMrArray, materials.sampler)
                }
            },
            rebindEmissiveDefault = {
                if (aliveInstance && safeTextureNativeObject(defaultEmissiveArray) != 0L) {
                    instance.setParameter("uEmissiveArray", defaultEmissiveArray, materials.sampler)
                }
            },
            resetDetailUse = {
                if (aliveInstance) {
                    instance.setParameter("uDetailUse", 0f, 0f, 0f, 0f)
                }
            },
            resetNormalUse = {
                if (aliveInstance) {
                    instance.setParameter("uNormalUse", 0f, 0f, 0f, 0f)
                }
            },
            resetMrUse = {
                if (aliveInstance) {
                    instance.setParameter("uMrUse", 0f, 0f, 0f, 0f)
                }
            },
            resetEmissiveUse = {
                if (aliveInstance) {
                    instance.setParameter("uEmissiveUse", 0f, 0f, 0f, 0f)
                }
            },
            retireTexture = ::retireTexture,
            resetOcclusionUse = {
                if (aliveInstance) {
                    instance.setParameter("uOcclusionUse", 0f, 0f, 0f, 0f)
                }
            },
        )
    }

    /**
     * Trim terrain PBR staging caches and, under [MemoryTrimTier.AGGRESSIVE], release the PBR
     * normal, metallic-roughness, and occlusion array textures after safely rebinding defaults.
     */
    fun trimMemory(tier: MemoryTrimTier) {
        trimMemory(aggressive = tier.isAggressive)
    }

    /**
     * Trim terrain PBR staging caches and, when [aggressive] is true, release the PBR normal and
     * metallic-roughness array textures after safely rebinding defaults.
     */
    fun trimMemory(aggressive: Boolean) {
        sliceCache.trim()
        pbrArrayUploader.trimStagingPool()
        pbrArrayUploader.clearCpuSlices()
        if (aggressive) {
            releasePbrArrayTextures()
        }
    }

    /**
     * Update terrain PBR array resolution and slice cache capacity for a runtime [DeviceTier] or
     * [maxTextureDimension] change. Retires oversized/mismatched array textures cleanly so active
     * layers re-upload at the target resolution on subsequent [updateDetail] calls.
     */
    @JvmOverloads
    fun updateDeviceTier(
        tier: DeviceTier,
        maxTextureDimension: Int = TERRAIN_PBR_ARRAY_DIMENSION,
    ) {
        val nextDim = resolveTerrainPbrArrayDimension(tier, maxTextureDimension)
        val nextCacheEntries = resolveTerrainPbrSliceCacheMaxEntries(tier)
        val dimChanged = sliceCache.updateConfig(nextDim, nextCacheEntries)
        pbrArrayDimension = nextDim
        pbrArrayUploader.updateDimension(nextDim)
        pbrArrayUploader.updateStagingLimits(tier)
        if (dimChanged) {
            pbrArrayUploader.trimStagingPool()
            releasePbrArrayTextures()
        }
    }

    /** Record all texture UUIDs currently bound to terrain detail and PBR material channels. */
    fun collectActiveTextures(out: MutableSet<UUID>) {
        pbrState.collectActiveTextures(out)
    }

    /** Bind legacy diffuse or glTF 2.0 PBR terrain channels as they finish downloading. */
    fun updateDetail(
        info: TerrainInfo?,
        textureCapabilityUrl: String? = null,
        pbrEnabled: Boolean = true,
    ) {
        if (textureCapabilityUrl != lastTextureCapabilityUrl) {
            lastTextureCapabilityUrl = textureCapabilityUrl
            sliceCache.clearRetryBackoffs()
        }
        if (info == null) return
        val expectedSliceBytes = pbrArrayDimension * pbrArrayDimension * 4
        uploadedSliceIds.clear()
        try {
            reconcileTerrainPbrLayers(
                info = info,
                state = pbrState,
                pbrEnabled = pbrEnabled,
                requestMaterial = { id -> val _ = materialFetcher?.request(id) },
                peekMaterial = { id -> materialFetcher?.peek(id) },
                resolveDetailSlice = { id ->
                    sliceCache.requestOrGet(id, textureFetcher)
                        ?.takeIf { it.size == expectedSliceBytes }
                        ?.also { uploadedSliceIds += id }
                },
                resolveNormalSlice = { id ->
                    sliceCache.requestOrGet(id, textureFetcher)
                        ?.takeIf { it.size == expectedSliceBytes }
                        ?.also { uploadedSliceIds += id }
                },
                resolveMrSlice = { id ->
                    sliceCache.requestOrGet(id, textureFetcher)
                        ?.takeIf { it.size == expectedSliceBytes }
                        ?.also { uploadedSliceIds += id }
                },
                resolveOcclusionSlice = { id ->
                    sliceCache.requestOrGet(id, textureFetcher)
                        ?.takeIf { it.size == expectedSliceBytes }
                        ?.also { uploadedSliceIds += id }
                },
                resolveEmissiveSlice = { id ->
                    sliceCache.requestOrGet(id, textureFetcher)
                        ?.takeIf { it.size == expectedSliceBytes }
                        ?.also { uploadedSliceIds += id }
                },
                uploadDetailSlice = { slot, rgba -> pbrArrayUploader.uploadDetailSlice(slot, rgba) },
                uploadNormalSlice = { slot, rgba -> pbrArrayUploader.uploadNormalSlice(slot, rgba) },
                uploadMrSlice = { slot, rgba -> pbrArrayUploader.uploadMrSlice(slot, rgba) },
                uploadOcclusionSlice = { slot, rgba -> pbrArrayUploader.uploadOcclusionSlice(slot, rgba) },
                uploadEmissiveSlice = { slot, rgba -> pbrArrayUploader.uploadEmissiveSlice(slot, rgba) },
                updateDetailUse = { applied ->
                    instance.setParameter(
                        "uDetailUse",
                        resolveTerrainSrgbUseFlag(applied[0], textures.supportsSrgb8A8),
                        resolveTerrainSrgbUseFlag(applied[1], textures.supportsSrgb8A8),
                        resolveTerrainSrgbUseFlag(applied[2], textures.supportsSrgb8A8),
                        resolveTerrainSrgbUseFlag(applied[3], textures.supportsSrgb8A8),
                    )
                },
                updateNormalUse = { applied ->
                    instance.setParameter(
                        "uNormalUse",
                        if (applied[0]) 1f else 0f,
                        if (applied[1]) 1f else 0f,
                        if (applied[2]) 1f else 0f,
                        if (applied[3]) 1f else 0f,
                    )
                },
                updateMrUse = { applied ->
                    instance.setParameter(
                        "uMrUse",
                        if (applied[0]) 1f else 0f,
                        if (applied[1]) 1f else 0f,
                        if (applied[2]) 1f else 0f,
                        if (applied[3]) 1f else 0f,
                    )
                },
                updateEmissiveUse = { applied ->
                    instance.setParameter(
                        "uEmissiveUse",
                        resolveTerrainSrgbUseFlag(applied[0], textures.supportsSrgb8A8),
                        resolveTerrainSrgbUseFlag(applied[1], textures.supportsSrgb8A8),
                        resolveTerrainSrgbUseFlag(applied[2], textures.supportsSrgb8A8),
                        resolveTerrainSrgbUseFlag(applied[3], textures.supportsSrgb8A8),
                    )
                },
                updateFallbackColor = { slot, r, g, b -> instance.setParameter("uFallback$slot", r, g, b) },
                updateBaseColorFactor = { slot, r, g, b -> instance.setParameter("uBaseColorFactor$slot", r, g, b) },
                updateEmissiveFactor = { slot, r, g, b -> instance.setParameter("uEmissiveFactor$slot", r, g, b) },
                updateRoughnessFactors = { f -> instance.setParameter("uRoughnessFactors", f[0], f[1], f[2], f[3]) },
                updateMetallicFactors = { f -> instance.setParameter("uMetallicFactors", f[0], f[1], f[2], f[3]) },
                updateNormalScales = { f -> instance.setParameter("uNormalScales", f[0], f[1], f[2], f[3]) },
                updateOcclusionStrengths = { f -> instance.setParameter("uOcclusionStrengths", f[0], f[1], f[2], f[3]) },
                updateOcclusionUse = { f -> instance.setParameter("uOcclusionUse", f[0], f[1], f[2], f[3]) },
                updateBaseTransform = { slot, xf -> instance.setParameter("uBaseXform$slot", xf.m00, xf.m01, xf.m10, xf.m11) },
                updateBaseOffsets = { xfs ->
                    instance.setParameter("uBaseOffset01", xfs[0].offsetU, xfs[0].offsetV, xfs[1].offsetU, xfs[1].offsetV)
                    instance.setParameter("uBaseOffset23", xfs[2].offsetU, xfs[2].offsetV, xfs[3].offsetU, xfs[3].offsetV)
                },
                updateNormalTransform = { slot, xf -> instance.setParameter("uNormalXform$slot", xf.m00, xf.m01, xf.m10, xf.m11) },
                updateNormalOffsets = { xfs ->
                    instance.setParameter("uNormalOffset01", xfs[0].offsetU, xfs[0].offsetV, xfs[1].offsetU, xfs[1].offsetV)
                    instance.setParameter("uNormalOffset23", xfs[2].offsetU, xfs[2].offsetV, xfs[3].offsetU, xfs[3].offsetV)
                },
                updateMrTransform = { slot, xf -> instance.setParameter("uMrXform$slot", xf.m00, xf.m01, xf.m10, xf.m11) },
                updateMrOffsets = { xfs ->
                    instance.setParameter("uMrOffset01", xfs[0].offsetU, xfs[0].offsetV, xfs[1].offsetU, xfs[1].offsetV)
                    instance.setParameter("uMrOffset23", xfs[2].offsetU, xfs[2].offsetV, xfs[3].offsetU, xfs[3].offsetV)
                },
                updateOcclusionTransform = { slot, xf -> instance.setParameter("uOcclusionXform$slot", xf.m00, xf.m01, xf.m10, xf.m11) },
                updateOcclusionOffsets = { xfs ->
                    instance.setParameter("uOcclusionOffset01", xfs[0].offsetU, xfs[0].offsetV, xfs[1].offsetU, xfs[1].offsetV)
                    instance.setParameter("uOcclusionOffset23", xfs[2].offsetU, xfs[2].offsetV, xfs[3].offsetU, xfs[3].offsetV)
                },
                updateEmissiveTransform = { slot, xf -> instance.setParameter("uEmissiveXform$slot", xf.m00, xf.m01, xf.m10, xf.m11) },
                updateEmissiveOffsets = { xfs ->
                    instance.setParameter("uEmissiveOffset01", xfs[0].offsetU, xfs[0].offsetV, xfs[1].offsetU, xfs[1].offsetV)
                    instance.setParameter("uEmissiveOffset23", xfs[2].offsetU, xfs[2].offsetV, xfs[3].offsetU, xfs[3].offsetV)
                },
                onUnbindTexture = { textures.touch(it) },
                hasMrCompanionSlice = { slot -> pbrArrayUploader.hasMrRgbSlice(slot) },
                hasOcclusionCompanionSlice = { slot -> pbrArrayUploader.hasOccAlphaSlice(slot) },
            )
            sliceCache.evictAll(uploadedSliceIds)
        } finally {
            uploadedSliceIds.clear()
        }
        val aliveInstance = safeMaterialNativeObject(instance) != 0L
        releaseUnusedSecondaryTerrainPbrArrays(
            state = pbrState,
            uploader = pbrArrayUploader,
            pbrEnabled = pbrEnabled,
            rebindNormalDefault = {
                if (aliveInstance && safeTextureNativeObject(defaultNormalArray) != 0L) {
                    instance.setParameter("uNormalArray", defaultNormalArray, materials.sampler)
                }
            },
            rebindMrDefault = {
                if (aliveInstance && safeTextureNativeObject(defaultMrArray) != 0L) {
                    instance.setParameter("uMrArray", defaultMrArray, materials.sampler)
                }
            },
            rebindEmissiveDefault = {
                if (aliveInstance && safeTextureNativeObject(defaultEmissiveArray) != 0L) {
                    instance.setParameter("uEmissiveArray", defaultEmissiveArray, materials.sampler)
                }
            },
            resetNormalUse = {
                if (aliveInstance) {
                    instance.setParameter("uNormalUse", 0f, 0f, 0f, 0f)
                }
            },
            resetMrUse = {
                if (aliveInstance) {
                    instance.setParameter("uMrUse", 0f, 0f, 0f, 0f)
                }
            },
            resetOcclusionUse = {
                if (aliveInstance) {
                    instance.setParameter("uOcclusionUse", 0f, 0f, 0f, 0f)
                }
            },
            resetEmissiveUse = {
                if (aliveInstance) {
                    instance.setParameter("uEmissiveUse", 0f, 0f, 0f, 0f)
                }
            },
            retireTexture = ::retireTexture,
        )
        pbrArrayUploader.flushDirtyMipmaps()
    }

    /** Rebind all terrain detail and PBR array samplers with the updated [Materials.sampler]. */
    fun rebindDetailSamplers() {
        if (safeMaterialNativeObject(instance) == 0L) return
        rebindTerrainArraySamplers(
            detailArray = pbrArrayUploader.detailArrayTex,
            defaultDetailArray = defaultDetailArray,
            normalArray = pbrArrayUploader.normalArrayTex,
            defaultNormalArray = defaultNormalArray,
            mrArray = pbrArrayUploader.mrArrayTex,
            defaultMrArray = defaultMrArray,
            emissiveArray = pbrArrayUploader.emissiveArrayTex,
            defaultEmissiveArray = defaultEmissiveArray,
            isTextureAlive = {
                safeTextureNativeObject(it) != 0L && textureDestroyer?.isPendingDestroy(it) != true
            },
            bindSampler = { paramName, tex ->
                instance.setParameter(paramName, tex, materials.sampler)
            },
        )
    }

    /** Reset cached PBR slices, resolved materials, and bound detail/PBR uniforms for a live texture/material flush. */
    fun resetPbrCaches() {
        resetTerrainPbrCaches(
            state = pbrState,
            onUnbindTexture = { textures.touch(it) },
            resetSliceCache = { sliceCache.reset() },
            isMaterialAlive = { safeMaterialNativeObject(instance) != 0L },
            setFloat3 = { name, x, y, z -> instance.setParameter(name, x, y, z) },
            setFloat4 = { name, x, y, z, w -> instance.setParameter(name, x, y, z, w) },
        )
    }

    /**
     * Hook retained for [GpuTextures.onBeforeDestroyTexture] callers. Terrain detail and emissive
     * layers now upload into [TerrainRenderer]-owned `uDetailArray`/`uEmissiveArray` textures
     * rather than binding [GpuTextures]-owned per-slot textures directly.
     */
    fun onBeforeDestroyTexture(oldTexture: Texture, replacement: Texture?) = Unit

    /**
     * Rebuild dirty terrain chunks (budgeted per frame, nearest-to-camera first), update
     * composition texture when new patches arrive, and toggle per-chunk shadow casting by distance.
     */
    fun update(
        h: Heightmap,
        info: TerrainInfo?,
        gridX: Int,
        gridY: Int,
        nowNanos: Long,
        step: Int = TerrainLodPolicy.STEP_FULL,
        camX: Float = Float.NaN,
        camY: Float = Float.NaN,
        camZ: Float = Float.NaN,
        effectiveLodFactor: Float = Float.NaN,
        budgetTier: AdaptiveFrameGovernor.BudgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        minStep: Int = TerrainLodPolicy.STEP_FULL,
        maxChunksPerFrame: Int = FilamentTerrainChunkController.DEFAULT_MAX_CHUNKS_PER_FRAME,
        shadowRadiusMeters: Float = TerrainLodPolicy.DEFAULT_SHADOW_CAST_DISTANCE_METERS,
    ): TerrainUpdateResult = chunkController.update(
        h = h,
        info = info,
        gridX = gridX,
        gridY = gridY,
        nowNanos = nowNanos,
        step = step,
        camX = camX,
        camY = camY,
        camZ = camZ,
        effectiveLodFactor = effectiveLodFactor,
        budgetTier = budgetTier,
        minStep = minStep,
        maxChunksPerFrame = maxChunksPerFrame,
        shadowRadiusMeters = shadowRadiusMeters,
    )

    private fun uploadCompositionTexture(
        heights: FloatArray,
        info: TerrainInfo?,
        gridX: Int,
        gridY: Int,
    ) {
        val n = Heightmap.SIZE
        val sampleCount = n * n
        val valuesScratch = compositionValues?.takeIf { it.size == sampleCount }
            ?: FloatArray(sampleCount).also { compositionValues = it }
        val bytesScratch = compositionBytes?.takeIf { it.size == sampleCount }
            ?: ByteArray(sampleCount).also { compositionBytes = it }
        val values = if (info != null) {
            TerrainComposition.compose(
                heights,
                n,
                TerrainComposition.Params(info.startHeights, info.heightRanges, gridX * 256.0, gridY * 256.0),
                valuesScratch,
            )
        } else {
            valuesScratch.fill(1.5f)
            valuesScratch
        }
        val bytes = TerrainComposition.toBytes(values, bytesScratch)
        val tex = composition ?: Texture.Builder()
            .width(n)
            .height(n)
            .levels(1)
            .sampler(Texture.Sampler.SAMPLER_2D)
            .format(Texture.InternalFormat.R8)
            .build(engine)
            .also { created ->
                composition = created
                instance.setParameter("uComposition", created, clampSampler)
            }
        val buf = compositionUploadBuffers.nextBuffer(bytes.size)
        for (j in n - 1 downTo 0) {
            buf.put(bytes, j * n, n)
        }
        buf.flip()
        tex.uploadImage(engine, 0, buf.duplicate().order(ByteOrder.nativeOrder()), Texture.Format.R, Texture.Type.UBYTE)
    }

    fun destroy() {
        chunkController.reset()
        compositionValues = null
        compositionBytes = null
        compositionUploadBuffers.clear()
        materialOwnership.destroy(
            unregisterLit = { materials.unregisterTerrainInstance(it) },
            unregisterUnlit = { materials.unregisterUnlitTerrainInstance(it) },
            destroyInstance = { engine.destroyMaterialInstance(it) },
        )
        composition?.let { engine.destroyTexture(it) }
        composition = null
        pbrArrayUploader.destroy()
        engine.destroyTexture(defaultDetailArray)
        engine.destroyTexture(defaultNormalArray)
        engine.destroyTexture(defaultMrArray)
        engine.destroyTexture(defaultEmissiveArray)
        sliceCache.clear()
        lastTextureCapabilityUrl = null
        pbrState.clearAll { textures.touch(it) }
    }
}

/**
 * GPU resource sink for [FilamentTerrainChunkController], allowing pure-Kotlin JVM unit tests to
 * verify per-chunk LOD rings, camera-prioritized budgeted draining, and distance-gated shadow
 * toggling without requiring a live Filament native engine.
 */
internal interface FilamentTerrainChunkSink<T : Any> {
    fun chunkVertexCount(chunk: T): Int

    fun chunkIndexCount(chunk: T): Int

    fun updateChunkVertices(
        chunkIdx: Int,
        chunk: T,
        face: MeshFace,
    ): Boolean

    fun uploadChunk(
        chunkIdx: Int,
        face: MeshFace,
        castShadows: Boolean,
    ): T?

    fun setChunkCastShadows(
        chunkIdx: Int,
        chunk: T,
        castShadows: Boolean,
    )

    fun destroyChunk(
        chunkIdx: Int,
        chunk: T,
    )

    fun uploadComposition(
        heights: FloatArray,
        info: TerrainInfo?,
        gridX: Int,
        gridY: Int,
    )
}

/**
 * Pure-Kotlin per-chunk LOD, budgeted rebuild, and distance-gated shadow controller for Filament
 * [TerrainRenderer].
 */
internal class FilamentTerrainChunkController<T : Any>(
    private val sink: FilamentTerrainChunkSink<T>,
    private val throttle: TerrainRebuildThrottle = TerrainRebuildThrottle(),
    private val defaultMaxChunksPerFrame: Int = DEFAULT_MAX_CHUNKS_PER_FRAME,
    private val shadowRadiusMeters: Float = TerrainLodPolicy.DEFAULT_SHADOW_CAST_DISTANCE_METERS,
) {
    private val chunks = arrayOfNulls<Any>(TerrainChunkGrid.CHUNK_COUNT)
    private val appliedSteps = IntArray(TerrainChunkGrid.CHUNK_COUNT)
    private val chunkCastShadows = BooleanArray(TerrainChunkGrid.CHUNK_COUNT)
    private val chunkShadowInitialized = BooleanArray(TerrainChunkGrid.CHUNK_COUNT)
    private val chunkMinZ = FloatArray(TerrainChunkGrid.CHUNK_COUNT) { Float.NaN }
    private val chunkMaxZ = FloatArray(TerrainChunkGrid.CHUNK_COUNT) { Float.NaN }
    private val pendingDirtyChunks = BooleanArray(TerrainChunkGrid.CHUNK_COUNT)
    private var pendingDirtyCount = 0
    private var drainCursor = 0
    private var hasBuiltAnyChunk = false
    private var appliedBaseStep = TerrainLodPolicy.STEP_FULL
    private var lastBaseStepChangeNanos = 0L
    private var latestHeights: FloatArray? = null
    private val chunkUpdateScratch = HashMap<Int, MeshFace>(4)
    private var hasUploadedComposition = false
    private var lastCompHasInfo = false
    private var lastCompGridX = Int.MIN_VALUE
    private var lastCompGridY = Int.MIN_VALUE
    private val lastCompStartHeights = FloatArray(4)
    private val lastCompHeightRanges = FloatArray(4)

    val pendingChunkCount: Int get() = pendingDirtyCount
    val hasBuiltChunks: Boolean get() = hasBuiltAnyChunk

    fun appliedStepForChunk(idx: Int): Int = appliedSteps[idx]

    fun castsShadowsForChunk(idx: Int): Boolean = chunkCastShadows[idx]

    @Suppress("UNCHECKED_CAST")
    private fun chunkAt(idx: Int): T? = chunks[idx] as T?

    fun update(
        h: Heightmap,
        info: TerrainInfo?,
        gridX: Int,
        gridY: Int,
        nowNanos: Long,
        step: Int = TerrainLodPolicy.STEP_FULL,
        camX: Float = Float.NaN,
        camY: Float = Float.NaN,
        camZ: Float = Float.NaN,
        effectiveLodFactor: Float = Float.NaN,
        budgetTier: AdaptiveFrameGovernor.BudgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        minStep: Int = TerrainLodPolicy.STEP_FULL,
        maxChunksPerFrame: Int = defaultMaxChunksPerFrame,
        shadowRadiusMeters: Float = this.shadowRadiusMeters,
    ): TerrainUpdateResult {
        if (h.patchCount == 0) {
            if (hasBuiltAnyChunk || pendingDirtyCount > 0) {
                val hadBuiltChunks = hasBuiltAnyChunk
                reset()
                return TerrainUpdateResult(rebuiltChunks = 0, shadowDirty = hadBuiltChunks)
            }
            return TerrainUpdateResult(rebuiltChunks = 0, shadowDirty = false)
        }

        val budget = maxChunksPerFrame.coerceAtLeast(1)
        val hasCamera = camX.isFinite() && camY.isFinite()
        val useDistanceLod = hasCamera && effectiveLodFactor.isFinite()
        val requestedBaseStep = if (useDistanceLod) {
            TerrainLodPolicy.selectStep(effectiveLodFactor, budgetTier, minStep)
        } else {
            TerrainLodPolicy.sanitizeStep(step)
        }

        val versionRebuild = throttle.shouldRebuild(h, nowNanos)
        val compUploadNeeded = !hasUploadedComposition || compositionParamsChanged(info, gridX, gridY)
        val baseStepChanged = hasBuiltAnyChunk && requestedBaseStep != appliedBaseStep
        val baseStepAllowed = !hasBuiltAnyChunk ||
            (
                baseStepChanged &&
                    (
                        versionRebuild ||
                            nowNanos - lastBaseStepChangeNanos >= TerrainLodPolicy.MIN_STRIDE_REBUILD_INTERVAL_NANOS
                        )
                )
        if (baseStepAllowed) {
            appliedBaseStep = requestedBaseStep
            lastBaseStepChangeNanos = nowNanos
        }

        // Mark built chunks dirty if their target per-chunk stride changed.
        if (hasBuiltAnyChunk) {
            for (idx in 0 until TerrainChunkGrid.CHUNK_COUNT) {
                val applied = appliedSteps[idx]
                if (applied == 0) continue
                val target = targetStepForChunk(idx, useDistanceLod, camX, camY, camZ)
                if (target != applied) {
                    markChunkDirty(idx)
                }
            }
        }

        // Toggle shadow casting on built chunks purely via RenderableManager without rebuilding buffers.
        var shadowDirty = false
        val shadowsAllowedWithoutCamera = shadowRadiusMeters.isFinite() && shadowRadiusMeters > 0f
        if (hasBuiltAnyChunk) {
            for (idx in 0 until TerrainChunkGrid.CHUNK_COUNT) {
                val existing = chunkAt(idx) ?: continue
                val desiredCast = if (hasCamera) {
                    val dist = chunkDistance(idx, camX, camY, camZ)
                    val prevCast = if (chunkShadowInitialized[idx]) chunkCastShadows[idx] else null
                    TerrainLodPolicy.shouldCastShadows(
                        distance = dist,
                        previouslyCasting = prevCast,
                        shadowRadiusMeters = shadowRadiusMeters,
                    )
                } else {
                    shadowsAllowedWithoutCamera
                }
                if (!chunkShadowInitialized[idx] || desiredCast != chunkCastShadows[idx]) {
                    sink.setChunkCastShadows(idx, existing, desiredCast)
                    chunkCastShadows[idx] = desiredCast
                    chunkShadowInitialized[idx] = true
                    shadowDirty = true
                }
            }
        }

        if (!versionRebuild && !compUploadNeeded && pendingDirtyCount == 0) {
            return TerrainUpdateResult(rebuiltChunks = 0, shadowDirty = shadowDirty)
        }

        val heights: FloatArray = if (versionRebuild) {
            val (snapHeights, dirtyPatches) = h.snapshotHeightsAndConsumeDirty()
            latestHeights = snapHeights
            if (!hasBuiltAnyChunk) {
                val patchesPerEdge = Heightmap.PATCHES_PER_EDGE
                for (py in 0 until patchesPerEdge) {
                    for (px in 0 until patchesPerEdge) {
                        if (h.has(px, py)) dirtyPatches[py * patchesPerEdge + px] = true
                    }
                }
            }
            sink.uploadComposition(snapHeights, info, gridX, gridY)
            recordCompositionParams(info, gridX, gridY)
            val dirtyChunks = TerrainChunkGrid.dirtyChunksForPatches(dirtyPatches)
            for (idx in 0 until TerrainChunkGrid.CHUNK_COUNT) {
                if (dirtyChunks[idx]) {
                    markChunkDirty(idx)
                }
            }
            snapHeights
        } else {
            val snapHeights = latestHeights ?: h.snapshotHeights().also { latestHeights = it }
            if (compUploadNeeded) {
                sink.uploadComposition(snapHeights, info, gridX, gridY)
                recordCompositionParams(info, gridX, gridY)
            }
            snapHeights
        }

        if (pendingDirtyCount == 0) {
            return TerrainUpdateResult(rebuiltChunks = 0, shadowDirty = shadowDirty)
        }

        var rebuiltCount = 0
        while (rebuiltCount < budget && pendingDirtyCount > 0) {
            val idx = pickNextDirtyChunk(hasCamera, camX, camY, camZ)
            if (idx < 0) break

            val cx = idx % TerrainChunkGrid.CHUNKS_PER_EDGE
            val cy = idx / TerrainChunkGrid.CHUNKS_PER_EDGE
            TerrainChunkGrid.computeChunkHeightRange(heights, cx, cy, chunkMinZ, chunkMaxZ, idx)
            val targetStep = targetStepForChunk(idx, useDistanceLod, camX, camY, camZ)
            val desiredCast = if (hasCamera) {
                val dist = chunkDistance(idx, camX, camY, camZ)
                val prevCast = if (chunkShadowInitialized[idx]) chunkCastShadows[idx] else null
                TerrainLodPolicy.shouldCastShadows(
                    distance = dist,
                    previouslyCasting = prevCast,
                    shadowRadiusMeters = shadowRadiusMeters,
                )
            } else {
                shadowsAllowedWithoutCamera
            }

            if (rebuildChunk(idx, cx, cy, heights, targetStep, desiredCast)) {
                val prevInitialized = chunkShadowInitialized[idx]
                val prevCast = chunkCastShadows[idx]
                appliedSteps[idx] = targetStep
                chunkCastShadows[idx] = desiredCast
                chunkShadowInitialized[idx] = true
                pendingDirtyChunks[idx] = false
                pendingDirtyCount--
                rebuiltCount++
                hasBuiltAnyChunk = true
                if (desiredCast || (prevInitialized && prevCast != desiredCast)) {
                    shadowDirty = true
                }
            } else {
                break
            }
        }

        return TerrainUpdateResult(rebuiltChunks = rebuiltCount, shadowDirty = shadowDirty)
    }

    fun reset() {
        for (idx in 0 until TerrainChunkGrid.CHUNK_COUNT) {
            val existing = chunkAt(idx)
            if (existing != null) {
                sink.destroyChunk(idx, existing)
                chunks[idx] = null
            }
        }
        appliedSteps.fill(0)
        chunkCastShadows.fill(false)
        chunkShadowInitialized.fill(false)
        chunkMinZ.fill(Float.NaN)
        chunkMaxZ.fill(Float.NaN)
        pendingDirtyChunks.fill(false)
        pendingDirtyCount = 0
        drainCursor = 0
        hasBuiltAnyChunk = false
        appliedBaseStep = TerrainLodPolicy.STEP_FULL
        lastBaseStepChangeNanos = 0L
        latestHeights = null
        chunkUpdateScratch.clear()
        hasUploadedComposition = false
        lastCompHasInfo = false
        lastCompGridX = Int.MIN_VALUE
        lastCompGridY = Int.MIN_VALUE
        lastCompStartHeights.fill(0f)
        lastCompHeightRanges.fill(0f)
        throttle.reset()
    }

    private fun compositionParamsChanged(
        info: TerrainInfo?,
        gridX: Int,
        gridY: Int,
    ): Boolean {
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
        info: TerrainInfo?,
        gridX: Int,
        gridY: Int,
    ) {
        hasUploadedComposition = true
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

    private fun markChunkDirty(idx: Int) {
        if (!pendingDirtyChunks[idx]) {
            pendingDirtyChunks[idx] = true
            pendingDirtyCount++
        }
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
        if (!useDistanceLod) return appliedBaseStep
        val dist = chunkDistance(idx, camX, camY, camZ)
        val prev = appliedSteps[idx].takeIf { it != 0 }
        return TerrainLodPolicy.selectChunkStepForBase(
            distance = dist,
            baseStep = appliedBaseStep,
            previousStep = prev,
        )
    }

    private fun pickNextDirtyChunk(hasCamera: Boolean, camX: Float, camY: Float, camZ: Float): Int {
        if (hasCamera) {
            var bestIdx = -1
            var bestDist = Float.POSITIVE_INFINITY
            for (idx in 0 until TerrainChunkGrid.CHUNK_COUNT) {
                if (!pendingDirtyChunks[idx]) continue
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
            if (pendingDirtyChunks[idx]) return idx
        }
        return -1
    }

    private fun rebuildChunk(
        idx: Int,
        cx: Int,
        cy: Int,
        heights: FloatArray,
        step: Int,
        castShadows: Boolean,
    ): Boolean {
        val bounds = TerrainChunkGrid.chunkBounds(cx, cy)
        val w = TerrainChunkGrid.chunkSampleWidth(bounds, step)
        val hSamples = TerrainChunkGrid.chunkSampleHeight(bounds, step)
        val vertCount = TerrainChunkGrid.chunkVertexCount(w, hSamples, includeSkirts = true)
        val indexCount = TerrainChunkGrid.chunkIndexCount(w, hSamples, includeSkirts = true)
        val existing = chunkAt(idx)
        if (existing != null &&
            sink.chunkVertexCount(existing) == vertCount &&
            sink.chunkIndexCount(existing) == indexCount
        ) {
            val shapeKey = (w shl 16) or hSamples
            val scratch = chunkUpdateScratch.getOrPut(shapeKey) {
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
            if (sink.updateChunkVertices(idx, existing, scratch)) {
                if (!chunkShadowInitialized[idx] || chunkCastShadows[idx] != castShadows) {
                    sink.setChunkCastShadows(idx, existing, castShadows)
                }
                return true
            }
        }

        if (existing != null) {
            sink.destroyChunk(idx, existing)
            chunks[idx] = null
        }
        val meshFace = TerrainChunkGrid.buildChunkMesh(heights, cx, cy, step = step, includeSkirts = true)
        val built = sink.uploadChunk(idx, meshFace, castShadows) ?: return false
        chunks[idx] = built
        return true
    }

    companion object {
        const val DEFAULT_MAX_CHUNKS_PER_FRAME = 8
        const val BALANCED_MAX_CHUNKS_PER_FRAME = 4
        const val CONSTRAINED_MAX_CHUNKS_PER_FRAME = 2

        /**
         * Pure-Kotlin policy resolving the per-frame Filament terrain chunk rebuild budget from
         * hardware [deviceTier], adaptive governor [budgetTier], and [batterySaverEnabled].
         */
        fun resolveMaxChunksPerFrame(
            deviceTier: DeviceTier,
            budgetTier: AdaptiveFrameGovernor.BudgetTier,
            batterySaverEnabled: Boolean,
        ): Int = when {
            deviceTier == DeviceTier.CONSTRAINED ||
                batterySaverEnabled ||
                budgetTier == AdaptiveFrameGovernor.BudgetTier.CONSERVE -> CONSTRAINED_MAX_CHUNKS_PER_FRAME

            budgetTier == AdaptiveFrameGovernor.BudgetTier.BALANCED -> BALANCED_MAX_CHUNKS_PER_FRAME

            else -> DEFAULT_MAX_CHUNKS_PER_FRAME
        }
    }
}

internal val TERRAIN_DETAIL_COLOR_SPACE: TextureColorSpace = TextureColorSpace.SRGB
internal val TERRAIN_PBR_DATA_COLOR_SPACE: TextureColorSpace = TextureColorSpace.LINEAR
internal const val TERRAIN_LEGACY_ROUGHNESS: Float = 0.9f
internal const val TERRAIN_LEGACY_METALLIC: Float = 0.0f
internal const val TERRAIN_PBR_ARRAY_DIMENSION: Int = RenderTierPolicy.STANDARD_TERRAIN_PBR_ARRAY_DIMENSION
internal const val TERRAIN_PBR_ARRAY_DIMENSION_CONSTRAINED: Int = RenderTierPolicy.CONSTRAINED_TERRAIN_PBR_ARRAY_DIMENSION
internal const val TERRAIN_PBR_SLICE_CACHE_MAX_ENTRIES: Int = RenderTierPolicy.STANDARD_MAX_TERRAIN_PBR_SLICE_CACHE_ENTRIES
internal const val TERRAIN_PBR_SLICE_CACHE_MAX_ENTRIES_CONSTRAINED: Int =
    RenderTierPolicy.CONSTRAINED_MAX_TERRAIN_PBR_SLICE_CACHE_ENTRIES
internal const val TERRAIN_PBR_STAGING_MAX_SLAB_BYTES: Int = 1 * 1024 * 1024
internal const val TERRAIN_PBR_STAGING_MAX_TOTAL_BYTES: Long = 4L * 1024L * 1024L
internal const val TERRAIN_PBR_STAGING_MAX_SLAB_BYTES_CONSTRAINED: Int =
    TERRAIN_PBR_ARRAY_DIMENSION_CONSTRAINED * TERRAIN_PBR_ARRAY_DIMENSION_CONSTRAINED * 4
internal const val TERRAIN_PBR_STAGING_MAX_TOTAL_BYTES_CONSTRAINED: Long =
    TERRAIN_PBR_STAGING_MAX_SLAB_BYTES_CONSTRAINED.toLong() * 4L
private val TERRAIN_DIRECT_CALLBACK_EXECUTOR = Executor { runnable -> runnable.run() }

/**
 * Resolve effective terrain PBR enablement by gating the user PBR setting against the active
 * adaptive budget's [allowSecondaryMaterialMaps] flag (false under `BudgetTier.CONSERVE`) and
 * Battery Saver.
 */
internal fun resolveTerrainPbrEnabled(
    pbrMaterialsEnabled: Boolean,
    allowSecondaryMaterialMaps: Boolean,
    batterySaverEnabled: Boolean,
): Boolean = pbrMaterialsEnabled && allowSecondaryMaterialMaps && !batterySaverEnabled

internal fun resolveTerrainPbrArrayDimension(
    deviceTier: DeviceTier,
    maxTextureDimension: Int,
): Int {
    val tierDim = RenderTierPolicy.forTier(deviceTier).terrainPbrArrayDimension
    return if (maxTextureDimension <= TERRAIN_PBR_ARRAY_DIMENSION_CONSTRAINED) {
        minOf(tierDim, TERRAIN_PBR_ARRAY_DIMENSION_CONSTRAINED)
    } else {
        tierDim
    }
}

internal fun resolveTerrainPbrSliceCacheMaxEntries(
    deviceTier: DeviceTier,
): Int = RenderTierPolicy.forTier(deviceTier).maxTerrainPbrSliceCacheEntries

internal fun resolveTerrainPbrStagingLimits(
    deviceTier: DeviceTier,
): Pair<Int, Long> = when (deviceTier) {
    DeviceTier.CONSTRAINED ->
        TERRAIN_PBR_STAGING_MAX_SLAB_BYTES_CONSTRAINED to TERRAIN_PBR_STAGING_MAX_TOTAL_BYTES_CONSTRAINED

    DeviceTier.STANDARD,
    DeviceTier.HIGH_END,
    -> TERRAIN_PBR_STAGING_MAX_SLAB_BYTES to TERRAIN_PBR_STAGING_MAX_TOTAL_BYTES
}

internal fun createTerrainPbrStagingPool(
    deviceTier: DeviceTier = DeviceTier.STANDARD,
): NativeBufferPool {
    val (maxSlabBytes, maxTotalBytes) = resolveTerrainPbrStagingLimits(deviceTier)
    return NativeBufferPool(
        minSlabBytes = NativeBufferPool.DEFAULT_MIN_SLAB_BYTES,
        maxRetainedSlabBytes = maxSlabBytes,
        maxTotalRetainedBytes = maxTotalBytes,
    )
}

internal fun resolveTerrainPbrArrayMipPlan(
    dim: Int = TERRAIN_PBR_ARRAY_DIMENSION,
    supportsRgba8Mipmaps: Boolean,
): GpuTextures.Companion.UncompressedMipPlan {
    val requestedLevels = (floor(log2(dim.coerceAtLeast(1).toDouble())).toInt() + 1).coerceAtLeast(1)
    return GpuTextures.resolveUncompressedMipPlan(
        requestedLevels = requestedLevels,
        formatMipmappable = supportsRgba8Mipmaps,
    )
}

internal fun resolveTerrainSrgbArrayMipmappable(
    supportsSrgb8A8: Boolean,
    supportsSrgb8A8Mipmaps: Boolean,
    supportsRgba8Mipmaps: Boolean,
): Boolean = if (supportsSrgb8A8) supportsSrgb8A8Mipmaps else supportsRgba8Mipmaps

/**
 * Resolve the per-layer `uDetailUse` / `uEmissiveUse` uniform value for `terrain.mat`:
 * - `0f` when no texture is bound to the layer
 * - `1f` when the GPU supports hardware `SRGB8_A8` decoding
 * - `2f` when the array fell back to linear `RGBA8` and `terrain.mat` must run `srgbToLinear`.
 */
internal fun resolveTerrainSrgbUseFlag(
    applied: Boolean,
    supportsSrgb8A8: Boolean,
): Float = when {
    !applied -> 0f
    supportsSrgb8A8 -> 1f
    else -> 2f
}

internal data class DetachedTerrainArrays<T : Any>(
    val detail: T?,
    val normal: T?,
    val mr: T?,
    val emissive: T?,
)

/**
 * Coordinates lazy creation, callback-released [NativeBufferPool] staging uploads, batched
 * `generateMipmaps` calls, and teardown for Filament's 2D-array terrain detail (sRGB),
 * normal (linear), metallic-roughness + occlusion (linear), and emissive (sRGB) textures.
 */
internal class TerrainPbrArrayUploader<T : Any>(
    dim: Int = TERRAIN_PBR_ARRAY_DIMENSION,
    private val supportsRgba8Mipmaps: Boolean,
    private val supportsSrgb8A8Mipmaps: Boolean = supportsRgba8Mipmaps,
    internal val stagingPool: NativeBufferPool = createTerrainPbrStagingPool(),
    private val createTexture: (dim: Int, mipPlan: GpuTextures.Companion.UncompressedMipPlan) -> T,
    private val createSrgbTexture: (dim: Int, mipPlan: GpuTextures.Companion.UncompressedMipPlan) -> T = createTexture,
    private val bindTexture: (paramName: String, texture: T) -> Unit,
    private val uploadSlice: (
        texture: T,
        layer: Int,
        dim: Int,
        buffer: ByteBuffer,
        callbackExecutor: Executor,
        callback: Runnable,
    ) -> Unit,
    private val generateMipmaps: (texture: T) -> Unit,
    private val destroyTexture: (texture: T) -> Unit,
) {
    var dim: Int = dim
        private set

    var mipPlan: GpuTextures.Companion.UncompressedMipPlan =
        resolveTerrainPbrArrayMipPlan(dim = dim, supportsRgba8Mipmaps = supportsRgba8Mipmaps)
        private set

    var srgbMipPlan: GpuTextures.Companion.UncompressedMipPlan =
        resolveTerrainPbrArrayMipPlan(dim = dim, supportsRgba8Mipmaps = supportsSrgb8A8Mipmaps)
        private set

    var detailArrayTex: T? = null
        private set
    var normalArrayTex: T? = null
        private set
    var mrArrayTex: T? = null
        private set
    var emissiveArrayTex: T? = null
        private set

    private var detailArrayDirty = false
    private var normalArrayDirty = false
    private var mrArrayDirty = false
    private var emissiveArrayDirty = false
    private val mrRgbSlices = arrayOfNulls<ByteArray>(4)
    private val occAlphaSlices = arrayOfNulls<ByteArray>(4)

    val mrRgbSliceCount: Int get() = mrRgbSlices.count { it != null }
    val occAlphaSliceCount: Int get() = occAlphaSlices.count { it != null }

    fun hasMrRgbSlice(slot: Int): Boolean = slot in 0..3 && mrRgbSlices[slot]?.size == dim * dim * 4

    fun hasOccAlphaSlice(slot: Int): Boolean = slot in 0..3 && occAlphaSlices[slot]?.size == dim * dim * 4

    fun updateDimension(newDim: Int) {
        if (newDim == dim) return
        dim = newDim
        mipPlan = resolveTerrainPbrArrayMipPlan(dim = newDim, supportsRgba8Mipmaps = supportsRgba8Mipmaps)
        srgbMipPlan = resolveTerrainPbrArrayMipPlan(dim = newDim, supportsRgba8Mipmaps = supportsSrgb8A8Mipmaps)
        mrRgbSlices.fill(null)
        occAlphaSlices.fill(null)
    }

    fun updateStagingLimits(deviceTier: DeviceTier) {
        val (maxSlabBytes, maxTotalBytes) = resolveTerrainPbrStagingLimits(deviceTier)
        stagingPool.resize(
            newMaxTotalRetainedBytes = maxTotalBytes,
            newMaxRetainedSlabBytes = maxSlabBytes,
        )
    }

    fun clearCpuSlices() {
        mrRgbSlices.fill(null)
        occAlphaSlices.fill(null)
    }

    fun trimStagingPool() {
        stagingPool.clear()
    }

    /**
     * Detach selected secondary PBR array textures (`normalArrayTex`, `mrArrayTex`,
     * `emissiveArrayTex`) while leaving `detailArrayTex` bound and intact.
     */
    fun detachSecondaryArrays(
        detachNormal: Boolean = true,
        detachMr: Boolean = true,
        detachEmissive: Boolean = true,
    ): DetachedTerrainArrays<T> {
        val detachedNormal = if (detachNormal) {
            normalArrayTex.also {
                normalArrayTex = null
                normalArrayDirty = false
            }
        } else {
            null
        }
        val detachedMr = if (detachMr) {
            mrArrayTex.also {
                mrArrayTex = null
                mrArrayDirty = false
                mrRgbSlices.fill(null)
                occAlphaSlices.fill(null)
            }
        } else {
            null
        }
        val detachedEmissive = if (detachEmissive) {
            emissiveArrayTex.also {
                emissiveArrayTex = null
                emissiveArrayDirty = false
            }
        } else {
            null
        }
        return DetachedTerrainArrays(
            detail = null,
            normal = detachedNormal,
            mr = detachedMr,
            emissive = detachedEmissive,
        )
    }

    fun detachArrays(): DetachedTerrainArrays<T> {
        val detached = DetachedTerrainArrays(
            detail = detailArrayTex,
            normal = normalArrayTex,
            mr = mrArrayTex,
            emissive = emissiveArrayTex,
        )
        detailArrayTex = null
        normalArrayTex = null
        mrArrayTex = null
        emissiveArrayTex = null
        detailArrayDirty = false
        normalArrayDirty = false
        mrArrayDirty = false
        emissiveArrayDirty = false
        mrRgbSlices.fill(null)
        occAlphaSlices.fill(null)
        return detached
    }

    fun uploadDetailSlice(slot: Int, rgba: ByteArray) {
        if (rgba.size != dim * dim * 4) return
        val tex = ensureArrayTexture(detailArrayTex, 255, 255, 255, 255, "uDetailArray", srgb = true)
        detailArrayTex = tex
        uploadPooledSlice(tex, slot, rgba.size) { buf ->
            val _ = buf.put(rgba)
        }
        detailArrayDirty = true
    }

    fun uploadNormalSlice(slot: Int, rgba: ByteArray) {
        if (rgba.size != dim * dim * 4) return
        val tex = ensureArrayTexture(normalArrayTex, 128, 128, 255, 255, "uNormalArray", srgb = false)
        normalArrayTex = tex
        uploadPooledSlice(tex, slot, rgba.size) { buf ->
            val _ = buf.put(rgba)
        }
        normalArrayDirty = true
    }

    fun uploadMrSlice(slot: Int, rgba: ByteArray) {
        if (rgba.size != dim * dim * 4) return
        mrRgbSlices[slot] = rgba
        uploadCompositedMrSlice(slot)
    }

    fun uploadOcclusionSlice(slot: Int, rgba: ByteArray) {
        if (rgba.size != dim * dim * 4) return
        occAlphaSlices[slot] = rgba
        uploadCompositedMrSlice(slot)
    }

    fun uploadEmissiveSlice(slot: Int, rgba: ByteArray) {
        if (rgba.size != dim * dim * 4) return
        val tex = ensureArrayTexture(emissiveArrayTex, 255, 255, 255, 255, "uEmissiveArray", srgb = true)
        emissiveArrayTex = tex
        uploadPooledSlice(tex, slot, rgba.size) { buf ->
            val _ = buf.put(rgba)
        }
        emissiveArrayDirty = true
    }

    private fun uploadCompositedMrSlice(slot: Int) {
        val expectedBytes = dim * dim * 4
        val tex = ensureArrayTexture(mrArrayTex, 255, 255, 255, 255, "uMrArray", srgb = false)
        mrArrayTex = tex
        val mr = mrRgbSlices[slot]?.takeIf { it.size == expectedBytes }
        val occ = occAlphaSlices[slot]?.takeIf { it.size == expectedBytes }
        uploadPooledSlice(tex, slot, expectedBytes) { buf ->
            if (occ == null && mr != null) {
                val _ = buf.put(mr)
            } else {
                val white = 0xFF.toByte()
                val pixelCount = dim * dim
                for (p in 0 until pixelCount) {
                    val base = p * 4
                    val _ = buf.put(mr?.get(base) ?: white)
                    val _ = buf.put(mr?.get(base + 1) ?: white)
                    val _ = buf.put(mr?.get(base + 2) ?: white)
                    val _ = buf.put(occ?.get(base) ?: white)
                }
            }
        }
        mrArrayDirty = true
    }

    fun flushDirtyMipmaps() {
        if (srgbMipPlan.generateGpuMipmaps) {
            if (detailArrayDirty) {
                detailArrayTex?.let(generateMipmaps)
            }
            if (emissiveArrayDirty) {
                emissiveArrayTex?.let(generateMipmaps)
            }
        }
        if (mipPlan.generateGpuMipmaps) {
            if (normalArrayDirty) {
                normalArrayTex?.let(generateMipmaps)
            }
            if (mrArrayDirty) {
                mrArrayTex?.let(generateMipmaps)
            }
        }
        detailArrayDirty = false
        normalArrayDirty = false
        mrArrayDirty = false
        emissiveArrayDirty = false
    }

    fun destroy() {
        detailArrayTex?.let(destroyTexture)
        detailArrayTex = null
        normalArrayTex?.let(destroyTexture)
        normalArrayTex = null
        mrArrayTex?.let(destroyTexture)
        mrArrayTex = null
        emissiveArrayTex?.let(destroyTexture)
        emissiveArrayTex = null
        detailArrayDirty = false
        normalArrayDirty = false
        mrArrayDirty = false
        emissiveArrayDirty = false
        mrRgbSlices.fill(null)
        occAlphaSlices.fill(null)
        stagingPool.clear()
    }

    private fun ensureArrayTexture(
        existing: T?,
        r: Int,
        g: Int,
        b: Int,
        a: Int,
        paramName: String,
        srgb: Boolean,
    ): T {
        if (existing != null) return existing
        val created = if (srgb) createSrgbTexture(dim, srgbMipPlan) else createTexture(dim, mipPlan)
        val sliceBytes = dim * dim * 4
        val rb = r.toByte()
        val gb = g.toByte()
        val bb = b.toByte()
        val ab = a.toByte()
        for (layer in 0..3) {
            uploadPooledSlice(created, layer, sliceBytes) { buf ->
                for (p in 0 until dim * dim) {
                    val _ = buf.put(rb)
                    val _ = buf.put(gb)
                    val _ = buf.put(bb)
                    val _ = buf.put(ab)
                }
            }
        }
        bindTexture(paramName, created)
        return created
    }

    private inline fun uploadPooledSlice(
        tex: T,
        layer: Int,
        byteCount: Int,
        fill: (ByteBuffer) -> Unit,
    ) {
        val buf = stagingPool.acquire(byteCount)
        val released = AtomicBoolean(false)
        val releaseOnce = Runnable {
            if (released.compareAndSet(false, true)) {
                stagingPool.release(buf)
            }
        }
        try {
            fill(buf)
            val _ = buf.flip()
            uploadSlice(tex, layer, dim, buf, TERRAIN_DIRECT_CALLBACK_EXECUTOR, releaseOnce)
        } catch (err: Throwable) {
            releaseOnce.run()
            throw err
        }
    }
}
private val TERRAIN_IDENTITY_TRANSFORM = TextureTransform()
private val TERRAIN_LINEAR_FALLBACK_COLORS: Array<FloatArray> = Array(4) {
    linearizeTerrainFallbackColor(TerrainComposition.FALLBACK_COLORS[it])
}

/**
 * Exact 2D affine UV transform `p' = M * p + offset`, representing the composition of a region
 * terrain transform followed by a glTF `KHR_texture_transform` without losing non-commutative
 * rotation and unequal-scale ordering.
 */
internal data class TerrainAffineTransform(
    val m00: Float = 1f,
    val m01: Float = 0f,
    val m10: Float = 0f,
    val m11: Float = 1f,
    val offsetU: Float = 0f,
    val offsetV: Float = 0f,
) {
    fun applyUv(u: Float, v: Float): Pair<Float, Float> = (m00 * u + m01 * v + offsetU) to (m10 * u + m11 * v + offsetV)

    fun applyGrad(du: Float, dv: Float): Pair<Float, Float> = (m00 * du + m01 * dv) to (m10 * du + m11 * dv)

    companion object {
        val IDENTITY = TerrainAffineTransform()

        fun fromTextureTransform(transform: TextureTransform): TerrainAffineTransform {
            if (transform == TERRAIN_IDENTITY_TRANSFORM) return IDENTITY
            val cs = cos(transform.rotation.toDouble()).toFloat()
            val sn = sin(transform.rotation.toDouble()).toFloat()
            return TerrainAffineTransform(
                m00 = transform.scaleU * cs,
                m01 = transform.scaleV * sn,
                m10 = -transform.scaleU * sn,
                m11 = transform.scaleV * cs,
                offsetU = transform.offsetU,
                offsetV = transform.offsetV,
            )
        }
    }
}

internal fun composeTerrainTransform(
    regionTransform: TextureTransform,
    slotTransform: TextureTransform,
): TerrainAffineTransform {
    if (regionTransform == TERRAIN_IDENTITY_TRANSFORM) {
        return TerrainAffineTransform.fromTextureTransform(slotTransform)
    }
    if (slotTransform == TERRAIN_IDENTITY_TRANSFORM) {
        return TerrainAffineTransform.fromTextureTransform(regionTransform)
    }
    val a = TerrainAffineTransform.fromTextureTransform(regionTransform)
    val b = TerrainAffineTransform.fromTextureTransform(slotTransform)
    return TerrainAffineTransform(
        m00 = b.m00 * a.m00 + b.m01 * a.m10,
        m01 = b.m00 * a.m01 + b.m01 * a.m11,
        m10 = b.m10 * a.m00 + b.m11 * a.m10,
        m11 = b.m10 * a.m01 + b.m11 * a.m11,
        offsetU = b.m00 * a.offsetU + b.m01 * a.offsetV + b.offsetU,
        offsetV = b.m10 * a.offsetU + b.m11 * a.offsetV + b.offsetV,
    )
}

internal fun resampleRgba8Slice(
    srcRgba: ByteArray,
    srcWidth: Int,
    srcHeight: Int,
    dstDim: Int = TERRAIN_PBR_ARRAY_DIMENSION,
    flipVertical: Boolean = false,
): ByteArray {
    val dstBytes = dstDim * dstDim * 4
    if (srcWidth == dstDim && srcHeight == dstDim && srcRgba.size >= dstBytes) {
        if (!flipVertical) {
            return if (srcRgba.size == dstBytes) srcRgba else srcRgba.copyOf(dstBytes)
        }
        val out = ByteArray(dstBytes)
        val rowBytes = dstDim * 4
        for (dy in 0 until dstDim) {
            val sy = dstDim - 1 - dy
            val _ = srcRgba.copyInto(
                destination = out,
                destinationOffset = dy * rowBytes,
                startIndex = sy * rowBytes,
                endIndex = (sy + 1) * rowBytes,
            )
        }
        return out
    }
    val out = ByteArray(dstBytes)
    if (srcWidth <= 0 || srcHeight <= 0 || srcRgba.size < srcWidth * srcHeight * 4) return out
    val scaleX = srcWidth.toFloat() / dstDim.toFloat()
    val scaleY = srcHeight.toFloat() / dstDim.toFloat()
    for (dy in 0 until dstDim) {
        val rawSy = (dy * scaleY).toInt().coerceIn(0, srcHeight - 1)
        val sy = if (flipVertical) srcHeight - 1 - rawSy else rawSy
        val srcRow = sy * srcWidth
        val dstRow = dy * dstDim
        for (dx in 0 until dstDim) {
            val sx = (dx * scaleX).toInt().coerceIn(0, srcWidth - 1)
            val s = (srcRow + sx) * 4
            val d = (dstRow + dx) * 4
            out[d] = srcRgba[s]
            out[d + 1] = srcRgba[s + 1]
            out[d + 2] = srcRgba[s + 2]
            out[d + 3] = srcRgba[s + 3]
        }
    }
    return out
}

internal class TerrainPbrSliceCache(
    dim: Int = TERRAIN_PBR_ARRAY_DIMENSION,
    maxEntries: Int = TERRAIN_PBR_SLICE_CACHE_MAX_ENTRIES,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val clockNanos: () -> Long = System::nanoTime,
    private val initialBackoffNanos: Long = INITIAL_RETRY_BACKOFF_NANOS,
    private val maxBackoffNanos: Long = MAX_RETRY_BACKOFF_NANOS,
    private val fetchTexture: suspend (TextureFetcher, UUID, Int) -> TextureData? = { fetcher, id, targetMaxDimension ->
        fetcher.awaitTexture(id, targetMaxDimension = targetMaxDimension)
    },
    private val onJobSettled: (UUID) -> Unit = {},
    private val resample: (
        srcRgba: ByteArray,
        srcWidth: Int,
        srcHeight: Int,
        dstDim: Int,
        flipVertical: Boolean,
    ) -> ByteArray = ::resampleRgba8Slice,
) {
    private data class FailureBackoff(
        val attempts: Int,
        val retryAtNanos: Long,
    )

    @Volatile
    private var dim: Int = dim

    @Volatile
    private var maxEntries: Int = maxEntries

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val stateLock = Any()
    private val generation = AtomicLong(0L)
    private val ready = ConcurrentHashMap<UUID, ByteArray>()
    private val inFlight = ConcurrentHashMap<UUID, Long>()
    private val retryAfter = ConcurrentHashMap<UUID, FailureBackoff>()

    val currentDim: Int get() = dim
    val currentMaxEntries: Int get() = maxEntries
    val readyCount: Int get() = ready.size
    val failedCount: Int get() = retryAfter.size
    val inFlightCount: Int get() = inFlight.size

    fun requestOrGet(id: UUID, fetcher: TextureFetcher?): ByteArray? {
        if (fetcher == null) return ready[id]
        val targetDim = dim
        return requestOrGet(id) { fetchTexture(fetcher, it, targetDim) }
    }

    fun requestOrGet(id: UUID, fetch: suspend (UUID) -> TextureData?): ByteArray? {
        ready[id]?.let { return it }
        val backoff = retryAfter[id]
        if (backoff != null && (clockNanos() - backoff.retryAtNanos) < 0L) return null
        val requestGen = generation.get()
        val targetDim = dim
        if (inFlight.putIfAbsent(id, requestGen) != null) return null
        if (generation.get() != requestGen) {
            val _ = inFlight.remove(id, requestGen)
            return null
        }
        val _ = scope.launch {
            try {
                val data = fetch(id)
                if (generation.get() != requestGen) return@launch
                val level0 = data?.levels?.firstOrNull()
                if (data != null && level0 != null && !data.pixelFormat.isCompressed) {
                    val resampled = resample(level0, data.width, data.height, targetDim, !data.isTopDown)
                    synchronized(stateLock) {
                        if (generation.get() != requestGen) return@synchronized
                        val cap = maxEntries.coerceAtLeast(1)
                        while (ready.size >= cap) {
                            val oldest = ready.keys.firstOrNull { it != id } ?: break
                            val _ = ready.remove(oldest)
                        }
                        ready[id] = resampled
                        val _ = retryAfter.remove(id)
                    }
                } else {
                    synchronized(stateLock) {
                        if (generation.get() == requestGen) {
                            recordFailure(id)
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                synchronized(stateLock) {
                    if (generation.get() == requestGen) {
                        recordFailure(id)
                    }
                }
            } finally {
                val _ = inFlight.remove(id, requestGen)
                onJobSettled(id)
            }
        }
        return null
    }

    internal suspend fun awaitIdle() {
        scope.coroutineContext.job.children.toList().forEach { it.join() }
    }

    /**
     * Non-destructive runtime trim: clears cached slices and retry backoff markers and cancels
     * in-flight child downloads while keeping the parent [CoroutineScope] active for future requests.
     */
    fun trim() {
        synchronized(stateLock) {
            val _ = generation.incrementAndGet()
            ready.clear()
            inFlight.clear()
            retryAfter.clear()
        }
        scope.coroutineContext.cancelChildren()
    }

    fun reset() {
        trim()
    }

    /** Evict specific cached slices (e.g. immediately after uploading them into GPU texture arrays). */
    fun evictAll(ids: Collection<UUID>) {
        if (ids.isEmpty()) return
        synchronized(stateLock) {
            for (id in ids) {
                val _ = ready.remove(id)
            }
        }
    }

    /**
     * Update target slice dimension and entry cap. Returns true when [newDim] changed (in which
     * case existing cached slices and in-flight downloads are trimmed so callers re-upload at the
     * new resolution).
     */
    fun updateConfig(newDim: Int, newMaxEntries: Int): Boolean {
        val dimChanged = newDim != dim
        val cap = newMaxEntries.coerceAtLeast(1)
        dim = newDim
        maxEntries = cap
        if (dimChanged) {
            trim()
        } else {
            synchronized(stateLock) {
                while (ready.size > cap) {
                    val oldest = ready.keys.firstOrNull() ?: break
                    val _ = ready.remove(oldest)
                }
            }
        }
        return dimChanged
    }

    private fun recordFailure(id: UUID) {
        val safeInitial = initialBackoffNanos.coerceAtLeast(1L)
        val safeMax = maxBackoffNanos.coerceAtLeast(safeInitial)
        val now = clockNanos()
        val _ = retryAfter.compute(id) { _, prev ->
            val attempts = (prev?.attempts ?: 0) + 1
            val shift = (attempts - 1).coerceAtMost(30)
            val delay = try {
                Math.multiplyExact(safeInitial, 1L shl shift).coerceAtMost(safeMax)
            } catch (_: ArithmeticException) {
                safeMax
            }
            FailureBackoff(attempts = attempts, retryAtNanos = now + delay)
        }
    }

    /** Clear pending retry cooldowns (e.g. when texture capability becomes ready or changes). */
    fun clearRetryBackoffs() {
        retryAfter.clear()
    }

    /** Permanently cancel the coroutine scope and drop all cached and in-flight state. */
    fun clear() {
        synchronized(stateLock) {
            val _ = generation.incrementAndGet()
            ready.clear()
            inFlight.clear()
            retryAfter.clear()
        }
        scope.cancel()
    }

    companion object {
        const val INITIAL_RETRY_BACKOFF_NANOS: Long = 1_000_000_000L
        const val MAX_RETRY_BACKOFF_NANOS: Long = 60_000_000_000L
    }
}

/**
 * Unbind terrain detail and PBR array samplers to default textures, reset applied flags and shader
 * use uniforms, and retire the old array textures in strict unbind-before-retire order.
 */
internal inline fun <T : Any> releaseTerrainPbrArrays(
    state: TerrainPbrLayerState,
    normalArray: T?,
    mrArray: T?,
    rebindNormalDefault: () -> Unit,
    rebindMrDefault: () -> Unit,
    resetNormalUse: () -> Unit,
    resetMrUse: () -> Unit,
    retireTexture: (T) -> Unit,
    detailArray: T? = null,
    rebindDetailDefault: () -> Unit = {},
    resetDetailUse: () -> Unit = {},
    emissiveArray: T? = null,
    rebindEmissiveDefault: () -> Unit = {},
    resetEmissiveUse: () -> Unit = {},
    occlusionArray: T? = null,
    rebindOcclusionDefault: () -> Unit = {},
    resetOcclusionUse: () -> Unit = {},
) {
    var detailChanged = false
    var normalChanged = false
    var mrChanged = false
    var occlusionChanged = false
    var emissiveChanged = false
    for (i in 0..3) {
        if (state.detailApplied[i]) {
            state.detailApplied[i] = false
            detailChanged = true
        }
        if (state.normalApplied[i]) {
            state.normalApplied[i] = false
            normalChanged = true
        }
        if (state.mrApplied[i]) {
            state.mrApplied[i] = false
            mrChanged = true
        }
        if (state.occlusionApplied[i] || state.appliedOcclusionUse[i] != 0f) {
            state.occlusionApplied[i] = false
            state.appliedOcclusionUse[i] = 0f
            occlusionChanged = true
        }
        if (state.emissiveApplied[i]) {
            state.emissiveApplied[i] = false
            emissiveChanged = true
        }
    }
    if (detailArray != null) {
        rebindDetailDefault()
    }
    if (normalArray != null) {
        rebindNormalDefault()
    }
    if (mrArray != null) {
        rebindMrDefault()
    }
    if (occlusionArray != null) {
        rebindOcclusionDefault()
    }
    if (emissiveArray != null) {
        rebindEmissiveDefault()
    }
    if (detailChanged || detailArray != null) {
        resetDetailUse()
    }
    if (normalChanged || normalArray != null) {
        resetNormalUse()
    }
    if (mrChanged || mrArray != null) {
        resetMrUse()
    }
    if (occlusionChanged || occlusionArray != null) {
        resetOcclusionUse()
    }
    if (emissiveChanged || emissiveArray != null) {
        resetEmissiveUse()
    }
    if (detailArray != null) {
        retireTexture(detailArray)
    }
    if (normalArray != null) {
        retireTexture(normalArray)
    }
    if (mrArray != null) {
        retireTexture(mrArray)
    }
    if (occlusionArray != null) {
        retireTexture(occlusionArray)
    }
    if (emissiveArray != null) {
        retireTexture(emissiveArray)
    }
}

/**
 * Detach, rebind to defaults, and retire any secondary PBR array textures (`normalArrayTex`,
 * `mrArrayTex`, `emissiveArrayTex`) that are no longer needed because [pbrEnabled] is `false` or
 * all four terrain slots for that channel are cleared. Keeps `detailArrayTex` bound and intact.
 */
internal inline fun <T : Any> releaseUnusedSecondaryTerrainPbrArrays(
    state: TerrainPbrLayerState,
    uploader: TerrainPbrArrayUploader<T>,
    pbrEnabled: Boolean,
    rebindNormalDefault: () -> Unit,
    rebindMrDefault: () -> Unit,
    rebindEmissiveDefault: () -> Unit,
    resetNormalUse: () -> Unit,
    resetMrUse: () -> Unit,
    resetOcclusionUse: () -> Unit,
    resetEmissiveUse: () -> Unit,
    retireTexture: (T) -> Unit,
) {
    val releaseNormal = (!pbrEnabled || state.normalApplied.none { it }) && uploader.normalArrayTex != null
    val releaseMr = (
        !pbrEnabled ||
            (state.mrApplied.none { it } && state.occlusionApplied.none { it })
        ) && uploader.mrArrayTex != null
    val releaseEmissive = (!pbrEnabled || state.emissiveApplied.none { it }) && uploader.emissiveArrayTex != null
    if (!releaseNormal && !releaseMr && !releaseEmissive) return

    val detached = uploader.detachSecondaryArrays(
        detachNormal = releaseNormal,
        detachMr = releaseMr,
        detachEmissive = releaseEmissive,
    )
    if (releaseNormal) {
        for (i in 0..3) {
            state.normalApplied[i] = false
        }
    }
    if (releaseMr) {
        for (i in 0..3) {
            state.mrApplied[i] = false
            state.occlusionApplied[i] = false
            state.appliedOcclusionUse[i] = 0f
        }
    }
    if (releaseEmissive) {
        for (i in 0..3) {
            state.emissiveApplied[i] = false
        }
    }
    if (detached.normal != null) {
        rebindNormalDefault()
    }
    if (detached.mr != null) {
        rebindMrDefault()
    }
    if (detached.emissive != null) {
        rebindEmissiveDefault()
    }
    if (detached.normal != null) {
        resetNormalUse()
    }
    if (detached.mr != null) {
        resetMrUse()
        resetOcclusionUse()
    }
    if (detached.emissive != null) {
        resetEmissiveUse()
    }
    detached.normal?.let(retireTexture)
    detached.mr?.let(retireTexture)
    detached.emissive?.let(retireTexture)
}

internal class TerrainPbrLayerState {
    val detailApplied = BooleanArray(4)
    val detailIds = arrayOfNulls<UUID>(4)

    val normalApplied = BooleanArray(4)
    val normalIds = arrayOfNulls<UUID>(4)

    val mrApplied = BooleanArray(4)
    val mrIds = arrayOfNulls<UUID>(4)

    val occlusionApplied = BooleanArray(4)
    val occlusionIds = arrayOfNulls<UUID>(4)

    val emissiveApplied = BooleanArray(4)
    val emissiveIds = arrayOfNulls<UUID>(4)

    val activeMaterialIds = arrayOfNulls<UUID>(4)
    val resolvedMaterials = arrayOfNulls<GltfMaterial>(4)

    val appliedFallbacks = Array(4) { TERRAIN_LINEAR_FALLBACK_COLORS[it].copyOf() }
    val appliedBaseColorFactors = Array(4) { floatArrayOf(1f, 1f, 1f) }
    val appliedEmissiveFactors = Array(4) { floatArrayOf(0f, 0f, 0f) }
    val appliedRoughness = FloatArray(4) { TERRAIN_LEGACY_ROUGHNESS }
    val appliedMetallic = FloatArray(4) { TERRAIN_LEGACY_METALLIC }
    val appliedNormalScale = FloatArray(4) { 1f }
    val appliedOcclusionStrength = FloatArray(4) { 0f }
    val appliedOcclusionUse = FloatArray(4) { 0f }
    val appliedBaseTransforms = Array(4) { TerrainAffineTransform.IDENTITY }
    val appliedNormalTransforms = Array(4) { TerrainAffineTransform.IDENTITY }
    val appliedMrTransforms = Array(4) { TerrainAffineTransform.IDENTITY }
    val appliedOcclusionTransforms = Array(4) { TerrainAffineTransform.IDENTITY }
    val appliedEmissiveTransforms = Array(4) { TerrainAffineTransform.IDENTITY }
    val appliedRegionTransforms = Array(4) { TERRAIN_IDENTITY_TRANSFORM }
    val appliedTransformMaterials = arrayOfNulls<GltfMaterial>(4)

    fun collectActiveTextures(out: MutableSet<UUID>) {
        for (i in 0..3) {
            if (detailApplied[i]) {
                detailIds[i]?.let { out += it }
            }
            if (normalApplied[i]) {
                normalIds[i]?.let { out += it }
            }
            if (mrApplied[i]) {
                mrIds[i]?.let { out += it }
            }
            if (occlusionApplied[i]) {
                occlusionIds[i]?.let { out += it }
            }
            if (emissiveApplied[i]) {
                emissiveIds[i]?.let { out += it }
            }
        }
    }

    fun clearAll(onUnbindTexture: (UUID) -> Unit = {}) {
        for (i in 0..3) {
            if (detailApplied[i]) detailIds[i]?.let(onUnbindTexture)
            if (normalApplied[i]) normalIds[i]?.let(onUnbindTexture)
            if (mrApplied[i]) mrIds[i]?.let(onUnbindTexture)
            if (occlusionApplied[i]) occlusionIds[i]?.let(onUnbindTexture)
            if (emissiveApplied[i]) emissiveIds[i]?.let(onUnbindTexture)
            detailApplied[i] = false
            detailIds[i] = null
            normalApplied[i] = false
            normalIds[i] = null
            mrApplied[i] = false
            mrIds[i] = null
            occlusionApplied[i] = false
            occlusionIds[i] = null
            emissiveApplied[i] = false
            emissiveIds[i] = null
            appliedEmissiveFactors[i].fill(0f)
            appliedOcclusionUse[i] = 0f
            appliedOcclusionTransforms[i] = TerrainAffineTransform.IDENTITY
            appliedEmissiveTransforms[i] = TerrainAffineTransform.IDENTITY
            activeMaterialIds[i] = null
            resolvedMaterials[i] = null
            appliedRegionTransforms[i] = TERRAIN_IDENTITY_TRANSFORM
            appliedTransformMaterials[i] = null
        }
    }
}

internal fun resolveTerrainEmissiveFactor(
    emissive: FloatArray,
    emissiveStrength: Float,
): FloatArray {
    val strength = emissiveStrength.takeIf { it.isFinite() }?.coerceAtLeast(0f) ?: 1f
    return floatArrayOf(
        (emissive.getOrElse(0) { 0f }.takeIf { it.isFinite() }?.coerceAtLeast(0f) ?: 0f) * strength,
        (emissive.getOrElse(1) { 0f }.takeIf { it.isFinite() }?.coerceAtLeast(0f) ?: 0f) * strength,
        (emissive.getOrElse(2) { 0f }.takeIf { it.isFinite() }?.coerceAtLeast(0f) ?: 0f) * strength,
    )
}

internal inline fun reconcileTerrainSlice(
    slot: Int,
    desiredId: UUID?,
    applied: BooleanArray,
    ids: Array<UUID?>,
    resolveSlice: (UUID) -> ByteArray?,
    uploadSlice: (slot: Int, rgba: ByteArray) -> Unit,
    onUnbindTexture: (UUID) -> Unit,
): Boolean {
    var changed = false
    if (desiredId == null) {
        if (applied[slot]) {
            ids[slot]?.let(onUnbindTexture)
            applied[slot] = false
            changed = true
        }
        ids[slot] = null
        return changed
    }
    if (ids[slot] != desiredId) {
        if (applied[slot]) {
            ids[slot]?.let(onUnbindTexture)
            applied[slot] = false
            changed = true
        }
        ids[slot] = desiredId
    }
    if (!applied[slot]) {
        val slice = resolveSlice(desiredId)
        if (slice != null) {
            uploadSlice(slot, slice)
            applied[slot] = true
            changed = true
        }
    }
    return changed
}

internal inline fun applyTerrainTransform(
    slot: Int,
    desired: TerrainAffineTransform,
    applied: Array<TerrainAffineTransform>,
    updateTransform: (slot: Int, transform: TerrainAffineTransform) -> Unit,
): Boolean {
    val prev = applied[slot]
    if (prev == desired) return false
    applied[slot] = desired
    updateTransform(slot, desired)
    return prev.offsetU != desired.offsetU || prev.offsetV != desired.offsetV
}

internal inline fun reconcileTerrainPbrLayers(
    info: TerrainInfo,
    state: TerrainPbrLayerState,
    requestMaterial: (UUID) -> Unit,
    peekMaterial: (UUID) -> GltfMaterial?,
    resolveDetailSlice: (UUID) -> ByteArray?,
    resolveNormalSlice: (UUID) -> ByteArray?,
    resolveMrSlice: (UUID) -> ByteArray?,
    uploadDetailSlice: (slot: Int, rgba: ByteArray) -> Unit,
    uploadNormalSlice: (slot: Int, rgba: ByteArray) -> Unit,
    uploadMrSlice: (slot: Int, rgba: ByteArray) -> Unit,
    updateDetailUse: (BooleanArray) -> Unit,
    updateNormalUse: (BooleanArray) -> Unit,
    updateMrUse: (BooleanArray) -> Unit,
    updateFallbackColor: (slot: Int, r: Float, g: Float, b: Float) -> Unit,
    updateBaseColorFactor: (slot: Int, r: Float, g: Float, b: Float) -> Unit,
    updateRoughnessFactors: (FloatArray) -> Unit,
    updateMetallicFactors: (FloatArray) -> Unit,
    updateNormalScales: (FloatArray) -> Unit,
    updateOcclusionStrengths: (FloatArray) -> Unit,
    updateBaseTransform: (slot: Int, transform: TerrainAffineTransform) -> Unit,
    updateBaseOffsets: (Array<TerrainAffineTransform>) -> Unit,
    updateNormalTransform: (slot: Int, transform: TerrainAffineTransform) -> Unit,
    updateNormalOffsets: (Array<TerrainAffineTransform>) -> Unit,
    updateMrTransform: (slot: Int, transform: TerrainAffineTransform) -> Unit,
    updateMrOffsets: (Array<TerrainAffineTransform>) -> Unit,
    onUnbindTexture: (UUID) -> Unit = {},
    resolveOcclusionSlice: (UUID) -> ByteArray? = { null },
    uploadOcclusionSlice: (slot: Int, rgba: ByteArray) -> Unit = { _, _ -> },
    updateOcclusionUse: (FloatArray) -> Unit = {},
    updateOcclusionTransform: (slot: Int, transform: TerrainAffineTransform) -> Unit = { _, _ -> },
    updateOcclusionOffsets: (Array<TerrainAffineTransform>) -> Unit = {},
    resolveEmissiveSlice: (UUID) -> ByteArray? = { null },
    uploadEmissiveSlice: (slot: Int, rgba: ByteArray) -> Unit = { _, _ -> },
    updateEmissiveUse: (BooleanArray) -> Unit = {},
    updateEmissiveFactor: (slot: Int, r: Float, g: Float, b: Float) -> Unit = { _, _, _, _ -> },
    updateEmissiveTransform: (slot: Int, transform: TerrainAffineTransform) -> Unit = { _, _ -> },
    updateEmissiveOffsets: (Array<TerrainAffineTransform>) -> Unit = {},
    pbrEnabled: Boolean = true,
    hasMrCompanionSlice: (slot: Int) -> Boolean = { true },
    hasOcclusionCompanionSlice: (slot: Int) -> Boolean = { true },
) {
    var detailUseChanged = false
    var normalUseChanged = false
    var mrUseChanged = false
    var occlusionUseChanged = false
    var emissiveUseChanged = false
    var roughnessChanged = false
    var metallicChanged = false
    var normalScaleChanged = false
    var occlusionChanged = false
    var baseOffsetsChanged = false
    var normalOffsetsChanged = false
    var mrOffsetsChanged = false
    var occlusionOffsetsChanged = false
    var emissiveOffsetsChanged = false

    for (i in 0..3) {
        val rawMatId = if (pbrEnabled) {
            info.materialIds.getOrNull(i)?.takeIf { it != FaceAppearance.NULL_ID }
        } else {
            null
        }
        if (state.activeMaterialIds[i] != rawMatId) {
            state.activeMaterialIds[i] = rawMatId
            state.resolvedMaterials[i] = null
        }
        val mat: GltfMaterial? = if (rawMatId != null) {
            state.resolvedMaterials[i] ?: run {
                requestMaterial(rawMatId)
                peekMaterial(rawMatId)?.also { state.resolvedMaterials[i] = it }
            }
        } else {
            null
        }
        val regionXform = info.materialTransforms.getOrNull(i) ?: TERRAIN_IDENTITY_TRANSFORM

        val desiredDetailId: UUID?
        val desiredFallbackR: Float
        val desiredFallbackG: Float
        val desiredFallbackB: Float
        val desiredFactorR: Float
        val desiredFactorG: Float
        val desiredFactorB: Float
        val desiredEmissiveR: Float
        val desiredEmissiveG: Float
        val desiredEmissiveB: Float
        val desiredRoughness: Float
        val desiredMetallic: Float
        val desiredNormalScale: Float
        val desiredOcclusion: Float
        val desiredNormalId: UUID?
        val desiredMrId: UUID?
        val desiredOccId: UUID?
        val desiredEmissiveId: UUID?
        val desiredBaseXform: TerrainAffineTransform
        val desiredNormalXform: TerrainAffineTransform
        val desiredMrXform: TerrainAffineTransform
        val desiredOccXform: TerrainAffineTransform
        val desiredEmissiveXform: TerrainAffineTransform

        if (mat != null) {
            val matBaseTex = mat.textures[TextureSlot.BASE_COLOR]?.takeIf { it != FaceAppearance.NULL_ID }
            if (matBaseTex != null) {
                desiredDetailId = matBaseTex
                val defFb = TERRAIN_LINEAR_FALLBACK_COLORS[i]
                desiredFallbackR = defFb[0]
                desiredFallbackG = defFb[1]
                desiredFallbackB = defFb[2]
                desiredFactorR = mat.baseColor.getOrElse(0) { 1f }
                desiredFactorG = mat.baseColor.getOrElse(1) { 1f }
                desiredFactorB = mat.baseColor.getOrElse(2) { 1f }
            } else {
                desiredDetailId = null
                desiredFallbackR = mat.baseColor.getOrElse(0) { 1f }
                desiredFallbackG = mat.baseColor.getOrElse(1) { 1f }
                desiredFallbackB = mat.baseColor.getOrElse(2) { 1f }
                desiredFactorR = 1f
                desiredFactorG = 1f
                desiredFactorB = 1f
            }
            val emissiveFactor = resolveTerrainEmissiveFactor(mat.emissive, mat.emissiveStrength)
            desiredEmissiveR = emissiveFactor[0]
            desiredEmissiveG = emissiveFactor[1]
            desiredEmissiveB = emissiveFactor[2]
            desiredRoughness = mat.roughnessFactor
            desiredMetallic = mat.metallicFactor
            desiredNormalScale = mat.normalScale
            desiredNormalId = mat.textures[TextureSlot.NORMAL]?.takeIf { it != FaceAppearance.NULL_ID }
            desiredMrId = mat.textures[TextureSlot.METALLIC_ROUGHNESS]?.takeIf { it != FaceAppearance.NULL_ID }
            desiredOccId = mat.textures[TextureSlot.OCCLUSION]?.takeIf { it != FaceAppearance.NULL_ID }
            desiredEmissiveId = mat.textures[TextureSlot.EMISSIVE]?.takeIf { it != FaceAppearance.NULL_ID }
            desiredOcclusion = if (desiredOccId != null) mat.occlusionStrength else 0f
            if (state.appliedTransformMaterials[i] !== mat || state.appliedRegionTransforms[i] != regionXform) {
                desiredBaseXform = composeTerrainTransform(regionXform, mat.transforms[TextureSlot.BASE_COLOR] ?: TERRAIN_IDENTITY_TRANSFORM)
                desiredNormalXform = composeTerrainTransform(regionXform, mat.transforms[TextureSlot.NORMAL] ?: TERRAIN_IDENTITY_TRANSFORM)
                desiredMrXform = composeTerrainTransform(regionXform, mat.transforms[TextureSlot.METALLIC_ROUGHNESS] ?: TERRAIN_IDENTITY_TRANSFORM)
                desiredOccXform = composeTerrainTransform(regionXform, mat.transforms[TextureSlot.OCCLUSION] ?: TERRAIN_IDENTITY_TRANSFORM)
                desiredEmissiveXform = composeTerrainTransform(regionXform, mat.transforms[TextureSlot.EMISSIVE] ?: TERRAIN_IDENTITY_TRANSFORM)
                state.appliedTransformMaterials[i] = mat
                state.appliedRegionTransforms[i] = regionXform
            } else {
                desiredBaseXform = state.appliedBaseTransforms[i]
                desiredNormalXform = state.appliedNormalTransforms[i]
                desiredMrXform = state.appliedMrTransforms[i]
                desiredOccXform = state.appliedOcclusionTransforms[i]
                desiredEmissiveXform = state.appliedEmissiveTransforms[i]
            }
        } else {
            desiredDetailId = info.detailTextureIds.getOrNull(i)?.takeIf { it != FaceAppearance.NULL_ID }
            val defFb = TERRAIN_LINEAR_FALLBACK_COLORS[i]
            desiredFallbackR = defFb[0]
            desiredFallbackG = defFb[1]
            desiredFallbackB = defFb[2]
            desiredFactorR = 1f
            desiredFactorG = 1f
            desiredFactorB = 1f
            desiredEmissiveR = 0f
            desiredEmissiveG = 0f
            desiredEmissiveB = 0f
            desiredRoughness = TERRAIN_LEGACY_ROUGHNESS
            desiredMetallic = TERRAIN_LEGACY_METALLIC
            desiredNormalScale = 1f
            desiredOcclusion = 0f
            desiredNormalId = null
            desiredMrId = null
            desiredOccId = null
            desiredEmissiveId = null
            desiredBaseXform = TerrainAffineTransform.IDENTITY
            desiredNormalXform = TerrainAffineTransform.IDENTITY
            desiredMrXform = TerrainAffineTransform.IDENTITY
            desiredOccXform = TerrainAffineTransform.IDENTITY
            desiredEmissiveXform = TerrainAffineTransform.IDENTITY
            state.appliedTransformMaterials[i] = null
            state.appliedRegionTransforms[i] = TERRAIN_IDENTITY_TRANSFORM
        }

        val curFb = state.appliedFallbacks[i]
        if (curFb[0] != desiredFallbackR || curFb[1] != desiredFallbackG || curFb[2] != desiredFallbackB) {
            curFb[0] = desiredFallbackR
            curFb[1] = desiredFallbackG
            curFb[2] = desiredFallbackB
            updateFallbackColor(i, desiredFallbackR, desiredFallbackG, desiredFallbackB)
        }
        val curFactor = state.appliedBaseColorFactors[i]
        if (curFactor[0] != desiredFactorR || curFactor[1] != desiredFactorG || curFactor[2] != desiredFactorB) {
            curFactor[0] = desiredFactorR
            curFactor[1] = desiredFactorG
            curFactor[2] = desiredFactorB
            updateBaseColorFactor(i, desiredFactorR, desiredFactorG, desiredFactorB)
        }
        val curEmissive = state.appliedEmissiveFactors[i]
        if (curEmissive[0] != desiredEmissiveR || curEmissive[1] != desiredEmissiveG || curEmissive[2] != desiredEmissiveB) {
            curEmissive[0] = desiredEmissiveR
            curEmissive[1] = desiredEmissiveG
            curEmissive[2] = desiredEmissiveB
            updateEmissiveFactor(i, desiredEmissiveR, desiredEmissiveG, desiredEmissiveB)
        }
        if (state.appliedRoughness[i] != desiredRoughness) {
            state.appliedRoughness[i] = desiredRoughness
            roughnessChanged = true
        }
        if (state.appliedMetallic[i] != desiredMetallic) {
            state.appliedMetallic[i] = desiredMetallic
            metallicChanged = true
        }
        if (state.appliedNormalScale[i] != desiredNormalScale) {
            state.appliedNormalScale[i] = desiredNormalScale
            normalScaleChanged = true
        }
        if (state.appliedOcclusionStrength[i] != desiredOcclusion) {
            state.appliedOcclusionStrength[i] = desiredOcclusion
            occlusionChanged = true
        }
        if (applyTerrainTransform(i, desiredBaseXform, state.appliedBaseTransforms, updateBaseTransform)) {
            baseOffsetsChanged = true
        }
        if (applyTerrainTransform(i, desiredNormalXform, state.appliedNormalTransforms, updateNormalTransform)) {
            normalOffsetsChanged = true
        }
        if (applyTerrainTransform(i, desiredMrXform, state.appliedMrTransforms, updateMrTransform)) {
            mrOffsetsChanged = true
        }
        if (applyTerrainTransform(i, desiredOccXform, state.appliedOcclusionTransforms, updateOcclusionTransform)) {
            occlusionOffsetsChanged = true
        }
        if (applyTerrainTransform(i, desiredEmissiveXform, state.appliedEmissiveTransforms, updateEmissiveTransform)) {
            emissiveOffsetsChanged = true
        }

        // Reconcile sRGB detail / baseColor slice for layer i.
        if (reconcileTerrainSlice(i, desiredDetailId, state.detailApplied, state.detailIds, resolveDetailSlice, uploadDetailSlice, onUnbindTexture)) {
            detailUseChanged = true
        }

        // Reconcile linear normal map slice for layer i.
        if (reconcileTerrainSlice(i, desiredNormalId, state.normalApplied, state.normalIds, resolveNormalSlice, uploadNormalSlice, onUnbindTexture)) {
            normalUseChanged = true
        }

        // Reconcile linear metallic-roughness-AO map slice for layer i.
        val mrChanged = reconcileTerrainSlice(i, desiredMrId, state.mrApplied, state.mrIds, resolveMrSlice, uploadMrSlice, onUnbindTexture)
        if (mrChanged) {
            mrUseChanged = true
            // If MR just uploaded after a moderate trim cleared occAlphaSlices, invalidate
            // occlusionApplied so the companion occlusion channel re-fetches and composites cleanly.
            if (state.mrApplied[i] && state.occlusionApplied[i] && !hasOcclusionCompanionSlice(i)) {
                state.occlusionApplied[i] = false
            }
        }

        // Reconcile ambient occlusion for layer i:
        // 0 = none, 1 = packed ORM (reuses uMrArray mr.r), 2 = separate uMrArray.a slice.
        val isPackedOrm = desiredOccId != null &&
            desiredMrId != null &&
            desiredOccId == desiredMrId &&
            desiredOccXform == desiredMrXform
        val separateOccId = if (desiredOccId != null && !isPackedOrm) desiredOccId else null
        val occChanged = reconcileTerrainSlice(i, separateOccId, state.occlusionApplied, state.occlusionIds, resolveOcclusionSlice, uploadOcclusionSlice, onUnbindTexture)
        if (occChanged && state.occlusionApplied[i] && state.mrApplied[i] && !hasMrCompanionSlice(i)) {
            // Separate occlusion just uploaded after a moderate trim cleared mrRgbSlices; re-fetch
            // the companion MR channel so RGB is not left overwritten with white.
            state.mrApplied[i] = false
            mrUseChanged = true
            val _ = reconcileTerrainSlice(i, desiredMrId, state.mrApplied, state.mrIds, resolveMrSlice, uploadMrSlice, onUnbindTexture)
        }
        val desiredOcclusionUse = when {
            desiredOcclusion <= 0f || desiredOccId == null -> 0f
            isPackedOrm && state.mrApplied[i] -> 1f
            !isPackedOrm && state.occlusionApplied[i] -> 2f
            else -> 0f
        }
        if (state.appliedOcclusionUse[i] != desiredOcclusionUse) {
            state.appliedOcclusionUse[i] = desiredOcclusionUse
            occlusionUseChanged = true
        }

        // Reconcile sRGB emissive map slice for layer i.
        if (reconcileTerrainSlice(i, desiredEmissiveId, state.emissiveApplied, state.emissiveIds, resolveEmissiveSlice, uploadEmissiveSlice, onUnbindTexture)) {
            emissiveUseChanged = true
        }
    }

    if (detailUseChanged) updateDetailUse(state.detailApplied)
    if (normalUseChanged) updateNormalUse(state.normalApplied)
    if (mrUseChanged) updateMrUse(state.mrApplied)
    if (occlusionUseChanged) updateOcclusionUse(state.appliedOcclusionUse)
    if (emissiveUseChanged) updateEmissiveUse(state.emissiveApplied)
    if (roughnessChanged) updateRoughnessFactors(state.appliedRoughness)
    if (metallicChanged) updateMetallicFactors(state.appliedMetallic)
    if (normalScaleChanged) updateNormalScales(state.appliedNormalScale)
    if (occlusionChanged) updateOcclusionStrengths(state.appliedOcclusionStrength)
    if (baseOffsetsChanged) updateBaseOffsets(state.appliedBaseTransforms)
    if (normalOffsetsChanged) updateNormalOffsets(state.appliedNormalTransforms)
    if (mrOffsetsChanged) updateMrOffsets(state.appliedMrTransforms)
    if (occlusionOffsetsChanged) updateOcclusionOffsets(state.appliedOcclusionTransforms)
    if (emissiveOffsetsChanged) updateEmissiveOffsets(state.appliedEmissiveTransforms)
}

internal fun resetTerrainPbrCaches(
    state: TerrainPbrLayerState,
    onUnbindTexture: (UUID) -> Unit = {},
    resetSliceCache: () -> Unit = {},
    isMaterialAlive: () -> Boolean = { true },
    setFloat3: (name: String, x: Float, y: Float, z: Float) -> Unit,
    setFloat4: (name: String, x: Float, y: Float, z: Float, w: Float) -> Unit,
) {
    resetSliceCache()
    state.clearAll(onUnbindTexture)
    if (!isMaterialAlive()) return
    for (i in 0..3) {
        setFloat3("uEmissiveFactor$i", 0f, 0f, 0f)
        setFloat4("uOcclusionXform$i", 1f, 0f, 0f, 1f)
        setFloat4("uEmissiveXform$i", 1f, 0f, 0f, 1f)
    }
    setFloat4("uOcclusionOffset01", 0f, 0f, 0f, 0f)
    setFloat4("uOcclusionOffset23", 0f, 0f, 0f, 0f)
    setFloat4("uEmissiveOffset01", 0f, 0f, 0f, 0f)
    setFloat4("uEmissiveOffset23", 0f, 0f, 0f, 0f)
    setFloat4("uDetailUse", 0f, 0f, 0f, 0f)
    setFloat4("uNormalUse", 0f, 0f, 0f, 0f)
    setFloat4("uMrUse", 0f, 0f, 0f, 0f)
    setFloat4("uOcclusionUse", 0f, 0f, 0f, 0f)
    setFloat4("uEmissiveUse", 0f, 0f, 0f, 0f)
}

internal fun linearizeTerrainFallbackColor(srgb: FloatArray): FloatArray = floatArrayOf(
    DynamicSH.srgbToLinear(srgb[0].toDouble()).toFloat(),
    DynamicSH.srgbToLinear(srgb[1].toDouble()).toFloat(),
    DynamicSH.srgbToLinear(srgb[2].toDouble()).toFloat(),
)

internal fun <T : Any> rebindTerrainArraySamplers(
    detailArray: T?,
    defaultDetailArray: T,
    normalArray: T?,
    defaultNormalArray: T,
    mrArray: T?,
    defaultMrArray: T,
    emissiveArray: T?,
    defaultEmissiveArray: T,
    isTextureAlive: (T) -> Boolean = { true },
    bindSampler: (paramName: String, texture: T) -> Unit,
) {
    val activeDetail = detailArray?.takeIf(isTextureAlive) ?: defaultDetailArray
    if (isTextureAlive(activeDetail)) bindSampler("uDetailArray", activeDetail)
    val activeNormal = normalArray?.takeIf(isTextureAlive) ?: defaultNormalArray
    if (isTextureAlive(activeNormal)) bindSampler("uNormalArray", activeNormal)
    val activeMr = mrArray?.takeIf(isTextureAlive) ?: defaultMrArray
    if (isTextureAlive(activeMr)) bindSampler("uMrArray", activeMr)
    val activeEmissive = emissiveArray?.takeIf(isTextureAlive) ?: defaultEmissiveArray
    if (isTextureAlive(activeEmissive)) bindSampler("uEmissiveArray", activeEmissive)
}
